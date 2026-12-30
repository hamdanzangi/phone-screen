package app.phonescreen;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.view.Display;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Runs while the screen is shared, also when another app is in front. */
public class ScreenService extends Service implements LaptopLink.Phone, DisplayManager.DisplayListener {
    static final String EXTRA_RESULT = "result";
    static final String EXTRA_PERMISSION = "permission";
    private static final String CHANNEL = "sharing";
    private static final String KNOWN = "known_laptops";

    static ScreenService instance;
    /** Told on the main thread when something changed that the app shows. */
    static Runnable onChange;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Point screen = new Point();
    private MediaProjection projection;
    private ScreenCapture capture;
    private WebServer server;
    private LaptopLink link;
    private SharedPreferences settings;
    private PowerManager.WakeLock screenOn;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (projection != null || intent == null) return START_NOT_STICKY;
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(1, notification());
        }
        settings = getSharedPreferences("laptops", MODE_PRIVATE);
        MediaProjectionManager projections = getSystemService(MediaProjectionManager.class);
        Intent permission = intent.getParcelableExtra(EXTRA_PERMISSION);
        projection = permission == null ? null
                : projections.getMediaProjection(intent.getIntExtra(EXTRA_RESULT, 0), permission);
        if (projection == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        projection.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                stopSelf(); // stopped from the status bar, or the phone was locked
            }
        }, main);
        screenOn = getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK, "PhoneScreen:connected");
        screenOn.setReferenceCounted(false);

        link = new LaptopLink(this);
        capture = new ScreenCapture(link);
        readScreenSize();
        capture.start(projection, screen.x, screen.y, getResources().getDisplayMetrics().densityDpi);
        getSystemService(DisplayManager.class).registerDisplayListener(this, main);
        try {
            server = new WebServer(link, socket -> LocalNetwork.addresses().contains(socket.getLocalAddress()));
        } catch (IOException noFreePort) {
            stopSelf();
            return START_NOT_STICKY;
        }
        instance = this;
        changed();
        return START_NOT_STICKY;
    }

    private Notification notification() {
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, getString(R.string.app_name), NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.icon_foreground)
                .setContentTitle(getString(R.string.sharing))
                .setContentIntent(open)
                .setOngoing(true)
                .build();
    }

    @Override
    public void onDestroy() {
        instance = null;
        getSystemService(DisplayManager.class).unregisterDisplayListener(this);
        if (server != null) server.stop();
        if (capture != null) capture.stop();
        if (projection != null) projection.stop();
        if (screenOn != null) screenOn.release();
        if (onChange != null) onChange.run();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // -- what the app shows ----------------------------------------------------------
    /** What to type into the laptop's browser, or null without a network. */
    String address() {
        List<InetAddress> addresses = LocalNetwork.addresses();
        return addresses.isEmpty() ? null : addresses.get(0).getHostAddress() + ":" + server.port();
    }

    boolean isConnected() {
        return link.isConnected();
    }

    String question() {
        return link.question();
    }

    void answer(boolean yes) {
        new Thread(() -> link.answer(yes)).start(); // talks to the network
    }

    /** Called by ControlService when the person turns it on or off. */
    static void controlChanged() {
        ScreenService service = instance;
        if (service == null) return;
        new Thread(service.link::sendState).start();
        service.changed();
    }

    // -- screen size -------------------------------------------------------------------
    @SuppressWarnings("deprecation") // the replacement needs a visible window
    private boolean readScreenSize() {
        Point size = new Point();
        getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY).getRealSize(size);
        if (size.equals(screen)) return false;
        screen.set(size.x, size.y);
        return true;
    }

    private void updateScreenSize() {
        if (capture != null && readScreenSize()) {
            capture.resize(screen.x, screen.y, getResources().getDisplayMetrics().densityDpi);
        }
    }

    @Override
    public void onDisplayChanged(int id) {
        if (id == Display.DEFAULT_DISPLAY) updateScreenSize();
    }

    /** Since Android 12 the size we can read is still the old one in onDisplayChanged. It is right here. */
    @Override
    public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        updateScreenSize();
    }

    @Override
    public void onDisplayAdded(int id) {
    }

    @Override
    public void onDisplayRemoved(int id) {
    }

    // -- LaptopLink.Phone: called from network threads ----------------------------------
    @Override
    public byte[] file(String path) {
        if (!Set.of("/index.html", "/app.js", "/style.css").contains(path)) return null;
        try (InputStream in = getAssets().open(path.substring(1))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
            return out.toByteArray();
        } catch (IOException missing) {
            return null;
        }
    }

    @Override
    public boolean isKnown(String visitor) {
        return settings.getStringSet(KNOWN, Collections.emptySet()).contains(visitor);
    }

    @Override
    public void remember(String visitor) {
        Set<String> known = new HashSet<>(settings.getStringSet(KNOWN, Collections.emptySet()));
        known.add(visitor);
        settings.edit().putStringSet(KNOWN, known).apply();
    }

    @Override
    public void changed() {
        main.post(() -> {
            if (instance != this) return;
            if (link.isConnected()) screenOn.acquire();
            else screenOn.release();
            if (link.isConnected()) capture.sendAgain();
            if (onChange != null) onChange.run();
        });
    }

    @Override
    public void readyForPicture() {
        capture.readyForPicture();
    }

    @Override
    public boolean canControl() {
        return ControlService.instance != null;
    }

    @Override
    public boolean controlPossible() {
        return ControlService.POSSIBLE;
    }

    @Override
    public void stopSharing() {
        main.post(this::stopSelf); // the phone's own notification and button still stop it too
    }

    @Override
    public void touch(String action, float x, float y) {
        control(control -> control.touch(action, x * (screen.x - 1), y * (screen.y - 1)));
    }

    @Override
    public void press(String button) {
        control(control -> control.press(button));
    }

    @Override
    public void type(String text) {
        control(control -> control.type(text));
    }

    private void control(java.util.function.Consumer<ControlService> action) {
        main.post(() -> {
            if (ControlService.instance != null) action.accept(ControlService.instance);
        });
    }
}
