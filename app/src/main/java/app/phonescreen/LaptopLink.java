package app.phonescreen;

import org.json.JSONException;
import org.json.JSONObject;

import java.nio.ByteBuffer;
import java.security.SecureRandom;

/**
 * The conversation with the laptop's browser: who may connect, pictures out, mouse and keys in.
 *
 * <p>A new laptop has to be accepted on the phone once. Both show the same number, so that nobody
 * else in the network can slip in with a request at the same moment.
 */
class LaptopLink implements WebServer.Handler {
    interface Phone {
        byte[] file(String path);

        boolean isKnown(String visitor);

        void remember(String visitor);

        /** The question on the phone or the connected laptop changed. */
        void changed();

        /** There is room for another picture. */
        void readyForPicture();

        boolean canControl();

        /** False in the version that only shows the screen. */
        boolean controlPossible();

        void touch(String action, float x, float y);

        void press(String button);

        void type(String text);

        /** The laptop asked to end the sharing. */
        void stopSharing();
    }

    // Close codes the page knows about
    static final int REFUSED = 4403;
    static final int REPLACED = 4409;
    static final int BUSY = 4423;
    private static final int MAX_ON_THE_WAY = 2; // pictures sent but not yet drawn

    private final Phone phone;
    private final SecureRandom random = new SecureRandom();
    private WebServer.Connection laptop;
    private WebServer.Connection asking;
    private String number;
    private int sent;
    private int drawn;
    private long lastSentAt;
    private volatile long delay;

    LaptopLink(Phone phone) {
        this.phone = phone;
    }

    synchronized boolean isConnected() {
        return laptop != null;
    }

    /** The number to compare, while a new laptop is waiting for an answer; else null. */
    synchronized String question() {
        return number;
    }

    void answer(boolean yes) {
        WebServer.Connection connection;
        synchronized (this) {
            connection = asking;
            asking = null;
            number = null;
        }
        if (connection != null && yes) {
            phone.remember(connection.visitor);
            accept(connection);
        } else if (connection != null) {
            connection.close(REFUSED);
        }
        phone.changed();
    }

    @Override
    public byte[] file(String path) {
        return phone.file(path);
    }

    @Override
    public void opened(WebServer.Connection connection) {
        if (phone.isKnown(connection.visitor)) {
            accept(connection);
            phone.changed();
            return;
        }
        String shown;
        synchronized (this) {
            shown = asking == null ? String.valueOf(10 + random.nextInt(90)) : null;
            if (shown != null) {
                asking = connection;
                number = shown;
            }
        }
        if (shown == null) {
            connection.close(BUSY);
            return;
        }
        connection.send("{\"t\":\"ask\",\"number\":\"" + shown + "\"}");
        phone.changed();
    }

    private void accept(WebServer.Connection connection) {
        WebServer.Connection previous;
        synchronized (this) {
            previous = laptop;
            laptop = connection;
            sent = drawn = 0;
            delay = 0;
        }
        if (previous != null) previous.close(REPLACED);
        sendState();
        phone.readyForPicture();
    }

    /** Tell the page whether mouse and keyboard work. */
    void sendState() {
        WebServer.Connection connection = connected();
        if (connection != null) connection.send("{\"t\":\"ok\",\"control\":" + phone.canControl()
                + ",\"possible\":" + phone.controlPossible() + "}");
    }

    private synchronized WebServer.Connection connected() {
        return laptop;
    }

    synchronized boolean wantsPicture() {
        return laptop != null && sent - drawn < MAX_ON_THE_WAY;
    }

    /** How long the last picture took to get there and be drawn, in ms. */
    long delay() {
        return delay;
    }

    void sendPicture(byte[] jpeg, int length, int width, int height) {
        WebServer.Connection connection;
        byte[] prefix;
        synchronized (this) {
            if (laptop == null) return;
            connection = laptop;
            prefix = ByteBuffer.allocate(8).putShort((short) width).putShort((short) height).putInt(++sent).array();
            lastSentAt = System.nanoTime();
        }
        connection.send(prefix, jpeg, length);
    }

    @Override
    public void message(WebServer.Connection connection, String text) {
        if (connection != connected()) return;
        try {
            JSONObject message = new JSONObject(text);
            switch (message.getString("t")) {
                case "drawn" -> {
                    synchronized (this) {
                        int number = message.getInt("n");
                        if (number <= drawn || number > sent) return;
                        drawn = number;
                        if (number == sent) delay = (System.nanoTime() - lastSentAt) / 1_000_000;
                    }
                    phone.readyForPicture();
                }
                case "touch" -> phone.touch(message.getString("a"), fraction(message, "x"), fraction(message, "y"));
                case "press" -> phone.press(message.getString("k"));
                case "type" -> phone.type(message.getString("s"));
                case "stop" -> phone.stopSharing();
                default -> {
                    // Something a newer page knows and this app doesn't.
                }
            }
        } catch (JSONException malformed) {
            // Ignore it. Not logged, because it could contain typed text.
        }
    }

    private static float fraction(JSONObject message, String key) throws JSONException {
        double value = message.getDouble(key);
        if (Double.isNaN(value)) throw new JSONException(key);
        return (float) Math.max(0, Math.min(1, value));
    }

    @Override
    public void closed(WebServer.Connection connection) {
        synchronized (this) {
            if (connection == asking) {
                asking = null;
                number = null;
            }
            if (connection == laptop) laptop = null;
            else connection = null;
        }
        if (connection != null) phone.touch("cancel", 0, 0); // never leave a finger down
        phone.changed();
    }
}
