package app.phonescreen;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A tiny web server: a few fixed files and one WebSocket, for browsers in the local network. */
class WebServer {
    interface Handler {
        /** The file to serve at this path, or null. */
        byte[] file(String path);

        void opened(Connection connection);

        void message(Connection connection, String text);

        void closed(Connection connection);
    }

    private static final int FIRST_PORT = 8080;
    private static final int LAST_PORT = 8090;
    private static final int MAX_CONNECTIONS = 24;
    private static final int MAX_HEADER = 16 * 1024;
    private static final int MAX_MESSAGE = 64 * 1024;
    private static final int REQUEST_TIMEOUT_MS = 10_000;
    private static final int SILENCE_MS = 10_000; // then ask the browser whether it is still there
    // A plain address, never a name: other websites can't point their name at the phone.
    private static final Pattern HOST = Pattern.compile("(localhost|\\d{1,3}(\\.\\d{1,3}){3})(:\\d+)?");
    private static final Pattern VISITOR = Pattern.compile("(?:^|;\\s*)phone_screen=([0-9a-f]{64})(?:;|$)");

    private final Handler handler;
    private final Predicate<Socket> allowed;
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
    private final ServerSocket server;

    WebServer(Handler handler, Predicate<Socket> allowed) throws IOException {
        this.handler = handler;
        this.allowed = allowed;
        this.server = listen();
        new Thread(this::accept, "web-server").start();
    }

    int port() {
        return server.getLocalPort();
    }

    void stop() {
        closeQuietly(server);
        for (Socket socket : sockets) closeQuietly(socket);
    }

    private static ServerSocket listen() throws IOException {
        for (int port = FIRST_PORT; ; port++) {
            ServerSocket socket = new ServerSocket();
            try {
                socket.setReuseAddress(true);
                socket.bind(new InetSocketAddress("0.0.0.0", port));
                return socket;
            } catch (IOException taken) {
                socket.close();
                if (port == LAST_PORT) throw taken;
            }
        }
    }

    private void accept() {
        while (!server.isClosed()) {
            try {
                Socket socket = server.accept();
                if (sockets.size() >= MAX_CONNECTIONS || !allowed.test(socket)) {
                    socket.close();
                    continue;
                }
                sockets.add(socket);
                new Thread(() -> serve(socket), "web-client").start();
            } catch (IOException stopped) {
                // Either the server was stopped, or one visitor gave up.
            }
        }
    }

    private void serve(Socket socket) {
        try {
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(REQUEST_TIMEOUT_MS);
            DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(socket.getInputStream()));
            String[] lines = readHeader(in).split("\r\n");
            String[] request = lines[0].split(" ");
            Map<String, String> headers = new HashMap<>();
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                if (colon > 0) {
                    headers.put(lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT), lines[i].substring(colon + 1).trim());
                }
            }
            String host = headers.getOrDefault("host", "");
            if (request.length < 2 || !request[0].equals("GET") || !HOST.matcher(host).matches()) {
                respond(socket, "400 Bad Request", "text/plain", new byte[0], null);
                return;
            }
            Matcher cookie = VISITOR.matcher(headers.getOrDefault("cookie", ""));
            String visitor = cookie.find() ? cookie.group(1) : null;
            String path = request[1].split("\\?")[0];
            if (path.equals("/live")) {
                String key = headers.get("sec-websocket-key");
                if (key == null || visitor == null || !("http://" + host).equals(headers.get("origin"))) {
                    respond(socket, "403 Forbidden", "text/plain", new byte[0], null);
                    return;
                }
                live(socket, in, key, visitor);
                return;
            }
            byte[] file = handler.file(path.equals("/") ? "/index.html" : path);
            if (file == null) respond(socket, "404 Not Found", "text/plain", new byte[0], null);
            else respond(socket, "200 OK", contentType(path), file, visitor == null ? newVisitor() : null);
        } catch (IOException | GeneralSecurityException gone) {
            // The browser went away or sent something that isn't a request.
        } finally {
            sockets.remove(socket);
            closeQuietly(socket);
        }
    }

    private static String readHeader(DataInputStream in) throws IOException {
        ByteArrayOutputStream header = new ByteArrayOutputStream();
        int matched = 0;
        while (matched < 4) {
            int b = in.read();
            if (b < 0 || header.size() > MAX_HEADER) throw new EOFException();
            header.write(b);
            matched = b == "\r\n\r\n".charAt(matched) ? matched + 1 : b == '\r' ? 1 : 0;
        }
        return header.toString("ISO-8859-1").trim();
    }

    private static String contentType(String path) {
        if (path.endsWith(".js")) return "text/javascript; charset=utf-8";
        if (path.endsWith(".css")) return "text/css; charset=utf-8";
        return "text/html; charset=utf-8";
    }

    /** The browser keeps this random id, so the phone recognizes a laptop it has accepted before. */
    private static String newVisitor() {
        byte[] id = new byte[32];
        new SecureRandom().nextBytes(id);
        StringBuilder text = new StringBuilder();
        for (byte b : id) text.append(String.format("%02x", b));
        return text.toString();
    }

    private static void respond(Socket socket, String status, String type, byte[] body, String visitor) throws IOException {
        String header = "HTTP/1.1 " + status + "\r\n"
                + "Content-Type: " + type + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Content-Security-Policy: default-src 'self'; img-src 'self' blob: data:; frame-ancestors 'none'\r\n"
                + "X-Content-Type-Options: nosniff\r\n"
                + "Cache-Control: no-cache\r\n"
                + (visitor == null ? "" : "Set-Cookie: phone_screen=" + visitor
                + "; Path=/; Max-Age=31536000; HttpOnly; SameSite=Strict\r\n")
                + "Connection: close\r\n\r\n";
        OutputStream out = socket.getOutputStream();
        out.write(header.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    // -- WebSocket ------------------------------------------------------------------
    private void live(Socket socket, DataInputStream in, String key, String visitor)
            throws IOException, GeneralSecurityException {
        byte[] digest = MessageDigest.getInstance("SHA-1")
                .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.ISO_8859_1));
        socket.getOutputStream().write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + Base64.getEncoder().encodeToString(digest) + "\r\n\r\n")
                .getBytes(StandardCharsets.ISO_8859_1));
        socket.setSoTimeout(SILENCE_MS);
        Connection connection = new Connection(socket, visitor);
        handler.opened(connection);
        try {
            ByteArrayOutputStream message = new ByteArrayOutputStream();
            boolean pinged = false;
            while (true) {
                int first;
                try {
                    first = in.readUnsignedByte();
                    pinged = false;
                } catch (SocketTimeoutException silence) {
                    if (pinged) return;
                    connection.write(9, null, new byte[0], 0);
                    pinged = true;
                    continue;
                }
                int second = in.readUnsignedByte();
                long length = second & 0x7f;
                if (length == 126) length = in.readUnsignedShort();
                else if (length == 127) length = in.readLong();
                if ((second & 0x80) == 0 || length < 0 || length + message.size() > MAX_MESSAGE) return;
                byte[] mask = new byte[4];
                in.readFully(mask);
                byte[] data = new byte[(int) length];
                in.readFully(data);
                for (int i = 0; i < data.length; i++) data[i] ^= mask[i & 3];

                int kind = first & 0x0f;
                if (kind == 8) return;
                if (kind == 9) connection.write(10, null, data, data.length);
                if (kind > 2) continue;
                message.write(data);
                if ((first & 0x80) != 0) {
                    handler.message(connection, message.toString("UTF-8"));
                    message.reset();
                }
            }
        } finally {
            handler.closed(connection);
        }
    }

    /** One open page. */
    static class Connection {
        final String visitor;
        private final Socket socket;

        private Connection(Socket socket, String visitor) {
            this.socket = socket;
            this.visitor = visitor;
        }

        void send(String text) {
            byte[] data = text.getBytes(StandardCharsets.UTF_8);
            sendOrClose(1, null, data, data.length);
        }

        void send(byte[] prefix, byte[] data, int length) {
            sendOrClose(2, prefix, data, length);
        }

        /** Codes from 4000 up tell the page why. */
        void close(int code) {
            sendOrClose(8, null, new byte[]{(byte) (code >> 8), (byte) code}, 2);
            closeQuietly(socket);
        }

        private void sendOrClose(int kind, byte[] prefix, byte[] data, int length) {
            try {
                write(kind, prefix, data, length);
            } catch (IOException gone) {
                closeQuietly(socket); // ends the reading thread, which reports it
            }
        }

        private synchronized void write(int kind, byte[] prefix, byte[] data, int length) throws IOException {
            int total = length + (prefix == null ? 0 : prefix.length);
            ByteArrayOutputStream head = new ByteArrayOutputStream(24);
            head.write(0x80 | kind);
            if (total < 126) {
                head.write(total);
            } else if (total < 65536) {
                head.write(126);
                head.write(total >> 8);
                head.write(total);
            } else {
                head.write(127);
                for (int shift = 56; shift >= 0; shift -= 8) head.write((int) ((long) total >> shift));
            }
            if (prefix != null) head.write(prefix);
            OutputStream out = socket.getOutputStream();
            head.writeTo(out);
            out.write(data, 0, length);
            out.flush();
        }
    }

    private static void closeQuietly(java.io.Closeable closeable) {
        try {
            closeable.close();
        } catch (IOException ignored) {
            // Nothing left to do.
        }
    }
}
