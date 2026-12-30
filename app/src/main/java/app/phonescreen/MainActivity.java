package app.phonescreen;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

/** Starts and stops sharing, and shows the address to open on the laptop. */
public class MainActivity extends Activity {
    private static final int ASK_FOR_SCREEN = 1;
    private static final int REFRESH_MS = 2000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refresh = this::refresh;
    private AlertDialog question;
    private String asked;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.main);
        show(R.id.control_panel, ControlService.POSSIBLE);
        findViewById(R.id.main).setOnClickListener(view -> {
            if (ScreenService.instance == null) askForScreen();
            else stopService(new Intent(this, ScreenService.class));
        });
        findViewById(R.id.open_settings).setOnClickListener(
                view -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        findViewById(R.id.open_app_info).setOnClickListener(
                view -> startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", getPackageName(), null))));
        // Open straight into Android's screen-permission dialog on a fresh start.
        if (state == null && ScreenService.instance == null) askForScreen();
    }

    private void askForScreen() {
        MediaProjectionManager projections = getSystemService(MediaProjectionManager.class);
        // From Android 14 on, ask for the whole screen, not for a single app.
        Intent request = Build.VERSION.SDK_INT >= 34
                ? projections.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                : projections.createScreenCaptureIntent();
        startActivityForResult(request, ASK_FOR_SCREEN);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request != ASK_FOR_SCREEN || result != RESULT_OK || data == null) return;
        startForegroundService(new Intent(this, ScreenService.class)
                .putExtra(ScreenService.EXTRA_RESULT, result)
                .putExtra(ScreenService.EXTRA_PERMISSION, data));
    }

    @Override
    protected void onStart() {
        super.onStart();
        ScreenService.onChange = refresh;
        refresh();
    }

    @Override
    protected void onStop() {
        ScreenService.onChange = null;
        handler.removeCallbacks(refresh);
        super.onStop();
    }

    private void refresh() {
        handler.removeCallbacks(refresh);
        handler.postDelayed(refresh, REFRESH_MS); // the Wi-Fi address can change at any time

        ScreenService service = ScreenService.instance;
        String address = service == null ? null : service.address();
        TextView message = findViewById(R.id.message);
        TextView status = findViewById(R.id.status);
        message.setText(service == null ? R.string.intro : address == null ? R.string.no_network : R.string.open_this);
        show(R.id.address, address != null);
        show(R.id.status, address != null);
        ((TextView) findViewById(R.id.address)).setText(address);
        if (service != null) status.setText(service.isConnected() ? R.string.connected : R.string.waiting);
        ((Button) findViewById(R.id.main)).setText(service == null ? R.string.start : R.string.stop);

        boolean control = ControlService.instance != null;
        ((TextView) findViewById(R.id.control)).setText(control ? R.string.control_on : R.string.control_off);
        show(R.id.open_settings, !control);
        show(R.id.restricted, !control && Build.VERSION.SDK_INT >= 33);
        show(R.id.open_app_info, !control && Build.VERSION.SDK_INT >= 33);
        ask(service == null ? null : service.question());
    }

    private void show(int id, boolean visible) {
        findViewById(id).setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    private void ask(String number) {
        if (java.util.Objects.equals(number, asked)) return;
        asked = number;
        if (question != null) question.dismiss();
        question = null;
        if (number == null) return;
        View view = getLayoutInflater().inflate(R.layout.question, null);
        ((TextView) view.findViewById(R.id.number)).setText(number);
        question = new AlertDialog.Builder(this)
                .setView(view)
                .setCancelable(false)
                .setPositiveButton(R.string.yes, (dialog, which) -> answer(true))
                .setNegativeButton(R.string.no, (dialog, which) -> answer(false))
                .show();
    }

    private void answer(boolean yes) {
        if (ScreenService.instance != null) ScreenService.instance.answer(yes);
    }
}
