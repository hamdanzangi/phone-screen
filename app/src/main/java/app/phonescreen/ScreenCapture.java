package app.phonescreen;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.os.Handler;
import android.os.HandlerThread;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/** Turns the phone's screen into JPEG pictures, only as fast as the laptop can draw them. */
class ScreenCapture {
    private static final int LONG_SIDE = 1600;
    private static final int MIN_INTERVAL_MS = 30;
    private static final int STILL_MS = 250;
    private static final int QUALITY = 70;
    private static final int QUALITY_SLOW = 45;
    private static final int QUALITY_STILL = 92;
    private static final int SLOW_MS = 200;

    private final LaptopLink link;
    private final HandlerThread thread = new HandlerThread("capture");
    private final Handler handler;
    private final Picture jpeg = new Picture();
    private final Runnable sendNew = () -> send(false);
    private final Runnable sendStill = () -> send(true);
    private VirtualDisplay display;
    private ImageReader reader;
    private Image latest;
    private boolean fresh; // latest has not been sent yet
    private boolean rough; // latest was sent, but at lower quality
    private long sentAt;
    private Bitmap padded;
    private Bitmap exact;

    ScreenCapture(LaptopLink link) {
        this.link = link;
        thread.start();
        handler = new Handler(thread.getLooper());
    }

    /** Called once per permission from Android, then resize() for every rotation. */
    void start(MediaProjection projection, int screenWidth, int screenHeight, int density) {
        handler.post(() -> {
            reader = newReader(screenWidth, screenHeight);
            display = projection.createVirtualDisplay("Phone Screen", reader.getWidth(), reader.getHeight(), density,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, null);
        });
    }

    void resize(int screenWidth, int screenHeight, int density) {
        handler.post(() -> {
            if (display == null) return;
            ImageReader previous = reader;
            reader = newReader(screenWidth, screenHeight);
            display.resize(reader.getWidth(), reader.getHeight(), density);
            display.setSurface(reader.getSurface());
            dropLatest();
            previous.close();
        });
    }

    private ImageReader newReader(int screenWidth, int screenHeight) {
        double scale = Math.min(1, (double) LONG_SIDE / Math.max(screenWidth, screenHeight));
        int width = (int) Math.round(screenWidth * scale / 2) * 2;
        int height = (int) Math.round(screenHeight * scale / 2) * 2;
        ImageReader created = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 4);
        created.setOnImageAvailableListener(this::onImage, handler);
        return created;
    }

    private void onImage(ImageReader source) {
        if (source != reader) return;
        Image image = source.acquireLatestImage();
        if (image == null) return;
        dropLatest();
        latest = image;
        fresh = true;
        send(false);
    }

    private void dropLatest() {
        if (latest != null) latest.close();
        latest = null;
        fresh = rough = false;
    }

    /** The laptop has drawn a picture. */
    void readyForPicture() {
        handler.post(sendNew);
    }

    /** A laptop just connected and has no picture at all yet. */
    void sendAgain() {
        handler.post(() -> {
            fresh = latest != null;
            send(false);
        });
    }

    private void send(boolean still) {
        if (latest == null || !(still ? rough && !fresh : fresh) || !link.wantsPicture()) {
            if (still && rough) handler.postDelayed(sendStill, STILL_MS);
            return;
        }
        long wait = sentAt + MIN_INTERVAL_MS - System.currentTimeMillis();
        handler.removeCallbacks(sendNew);
        if (wait > 0) {
            handler.postDelayed(sendNew, wait);
            return;
        }
        sentAt = System.currentTimeMillis();
        jpeg.reset();
        Bitmap bitmap = toBitmap(latest);
        bitmap.compress(Bitmap.CompressFormat.JPEG,
                still ? QUALITY_STILL : link.delay() > SLOW_MS ? QUALITY_SLOW : QUALITY, jpeg);
        fresh = false;
        rough = !still;
        handler.removeCallbacks(sendStill);
        if (rough) handler.postDelayed(sendStill, STILL_MS);
        link.sendPicture(jpeg.bytes(), jpeg.size(), bitmap.getWidth(), bitmap.getHeight());
    }

    /** Rows in the image can be longer than the picture is wide. */
    private Bitmap toBitmap(Image image) {
        Image.Plane plane = image.getPlanes()[0];
        int width = image.getWidth();
        int height = image.getHeight();
        int rowWidth = plane.getRowStride() / plane.getPixelStride();
        padded = sized(padded, rowWidth, height);
        ByteBuffer pixels = plane.getBuffer();
        pixels.rewind();
        if (pixels.remaining() < padded.getByteCount()) {
            ByteBuffer whole = ByteBuffer.allocateDirect(padded.getByteCount()); // the last row was cut short
            whole.put(pixels);
            whole.rewind();
            pixels = whole;
        }
        padded.copyPixelsFromBuffer(pixels);
        if (rowWidth == width) return padded;
        exact = sized(exact, width, height);
        new Canvas(exact).drawBitmap(padded, 0, 0, null);
        return exact;
    }

    private static Bitmap sized(Bitmap bitmap, int width, int height) {
        if (bitmap != null && bitmap.getWidth() == width && bitmap.getHeight() == height) return bitmap;
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
    }

    void stop() {
        handler.post(() -> {
            if (display != null) display.release();
            dropLatest();
            if (reader != null) reader.close();
            thread.quit();
        });
    }

    private static class Picture extends ByteArrayOutputStream {
        Picture() {
            super(512 * 1024);
        }

        byte[] bytes() {
            return buf;
        }
    }
}
