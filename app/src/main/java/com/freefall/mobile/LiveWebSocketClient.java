package com.freefall.mobile;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;

import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Zero-dependency RFC 6455 WebSocket client over TLS (SSLSocketFactory).
 *
 * Supports masked client text/binary frames, fragmented server frames,
 * ping/pong keepalive and a clean close handshake. JSON/binary payloads are
 * delivered to a Listener on a dedicated background reader thread.
 */
public final class LiveWebSocketClient {
    private static final String WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private static final int OPCODE_CONT = 0x0;
    private static final int OPCODE_TEXT = 0x1;
    private static final int OPCODE_BINARY = 0x2;
    private static final int OPCODE_CLOSE = 0x8;
    private static final int OPCODE_PING = 0x9;
    private static final int OPCODE_PONG = 0xA;

    public interface Listener {
        void onOpen();
        void onText(String text);
        void onBinary(byte[] data);
        void onPong(byte[] data);
        void onClose(int code, String reason);
        void onError(Throwable error);
    }

    private final URI uri;
    private final String host;
    private final int port;
    private final String target;
    private final int connectTimeoutMs;
    private final SecureRandom random = new SecureRandom();
    private final Object sendLock = new Object();

    private volatile Listener listener;
    private volatile boolean closed = false;
    private volatile boolean opened = false;
    private volatile Socket socket;
    private OutputStream out;
    private InputStream in;
    private Thread readerThread;

    private static final class Frame {
        final int opcode;
        final boolean fin;
        final byte[] payload;

        Frame(int opcode, boolean fin, byte[] payload) {
            this.opcode = opcode;
            this.fin = fin;
            this.payload = payload;
        }
    }

    public LiveWebSocketClient(String url, int connectTimeoutMs) throws Exception {
        this.uri = new URI(url);
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"wss".equals(scheme)) {
            throw new IllegalArgumentException("only wss:// URLs are supported");
        }
        this.host = uri.getHost();
        if (host == null || host.isEmpty()) {
            throw new IllegalArgumentException("missing WebSocket host");
        }
        this.port = uri.getPort() > 0 ? uri.getPort() : 443;
        String path = uri.getRawPath();
        if (path == null || path.isEmpty()) {
            path = "/";
        }
        if (uri.getRawQuery() != null && !uri.getRawQuery().isEmpty()) {
            path += "?" + uri.getRawQuery();
        }
        this.target = path;
        this.connectTimeoutMs = Math.max(1000, connectTimeoutMs);
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public boolean isClosed() {
        return closed;
    }

    public boolean isOpen() {
        return opened && !closed;
    }

    /** Connects TLS, performs the HTTP Upgrade handshake and starts reading. */
    public void connect() throws Exception {
        SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
        SSLSocket ssl = (SSLSocket) factory.createSocket();
        try {
            ssl.setSoTimeout(0);
            ssl.connect(new InetSocketAddress(host, port), connectTimeoutMs);
            SSLParameters params = ssl.getSSLParameters();
            params.setEndpointIdentificationAlgorithm("HTTPS");
            ssl.setSSLParameters(params);
            ssl.startHandshake();
        } catch (Exception e) {
            try {
                ssl.close();
            } catch (Exception ignored) {
            }
            throw e;
        }
        socket = ssl;
        in = new BufferedInputStream(ssl.getInputStream());
        out = ssl.getOutputStream();

        String key = randomWebSocketKey();
        String request = "GET " + target + " HTTP/1.1\r\n"
                + "Host: " + host + (port == 443 ? "" : ":" + port) + "\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Key: " + key + "\r\n"
                + "Sec-WebSocket-Version: 13\r\n"
                + "User-Agent: SkyPilot/1.0.0\r\n"
                + "\r\n";
        synchronized (sendLock) {
            out.write(request.getBytes(StandardCharsets.US_ASCII));
            out.flush();
        }

        String statusLine = readHttpLine(in);
        if (statusLine == null || !statusLine.contains(" 101 ")) {
            throw new IOException("WebSocket upgrade failed: "
                    + (statusLine == null ? "no response" : statusLine));
        }
        String acceptHeader = null;
        String header;
        while ((header = readHttpLine(in)) != null && !header.isEmpty()) {
            int colon = header.indexOf(':');
            if (colon > 0) {
                String name = header.substring(0, colon).trim();
                String value = header.substring(colon + 1).trim();
                if ("sec-websocket-accept".equalsIgnoreCase(name)) {
                    acceptHeader = value;
                }
            }
        }
        String expected = Base64.getEncoder().encodeToString(
                MessageDigest.getInstance("SHA-1")
                        .digest((key + WS_GUID).getBytes(StandardCharsets.US_ASCII)));
        if (acceptHeader == null || !expected.equals(acceptHeader.trim())) {
            throw new IOException("invalid Sec-WebSocket-Accept header");
        }

        opened = true;
        Listener l = listener;
        if (l != null) {
            l.onOpen();
        }
        readerThread = new Thread(this::readLoop, "skypilot-ws-reader");
        readerThread.setDaemon(true);
        readerThread.start();
    }

    private String randomWebSocketKey() {
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    private static String readHttpLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                buf.write(b);
            }
            if (buf.size() > 16384) {
                throw new IOException("WebSocket HTTP header too large");
            }
        }
        if (b == -1 && buf.size() == 0) {
            return null;
        }
        return buf.toString(StandardCharsets.UTF_8.name());
    }

    // ------------------------------------------------------------- sending

    public void sendText(String text) throws IOException {
        if (closed) {
            throw new IOException("WebSocket is closed");
        }
        sendFrame(OPCODE_TEXT, text == null ? new byte[0]
                : text.getBytes(StandardCharsets.UTF_8));
    }

    public void sendPing(byte[] payload) throws IOException {
        if (closed) {
            return;
        }
        sendFrame(OPCODE_PING, payload == null ? new byte[0] : payload);
    }

    public void close() {
        closeInternal(1000, "normal");
    }

    public void close(int code, String reason) {
        closeInternal(code, reason);
    }

    private void closeInternal(int code, String reason) {
        if (closed) {
            return;
        }
        closed = true;
        try {
            if (out != null) {
                byte[] reasonBytes = reason == null ? new byte[0]
                        : reason.getBytes(StandardCharsets.UTF_8);
                byte[] payload = new byte[2 + reasonBytes.length];
                payload[0] = (byte) ((code >> 8) & 0xFF);
                payload[1] = (byte) (code & 0xFF);
                System.arraycopy(reasonBytes, 0, payload, 2, reasonBytes.length);
                sendFrameLocked(OPCODE_CLOSE, payload);
            }
        } catch (Exception ignored) {
        }
        Socket s = socket;
        if (s != null) {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }

    private void sendFrame(int opcode, byte[] payload) throws IOException {
        synchronized (sendLock) {
            sendFrameLocked(opcode, payload);
        }
    }

    private void sendFrameLocked(int opcode, byte[] payload) throws IOException {
        if (out == null) {
            throw new IOException("WebSocket is not connected");
        }
        byte[] data = payload == null ? new byte[0] : payload;
        ByteArrayOutputStream frame = new ByteArrayOutputStream(data.length + 14);
        frame.write(0x80 | (opcode & 0x0F)); // FIN + opcode
        int len = data.length;
        if (len <= 125) {
            frame.write(0x80 | len); // MASK bit set (clients must mask)
        } else if (len <= 65535) {
            frame.write(0x80 | 126);
            frame.write((len >> 8) & 0xFF);
            frame.write(len & 0xFF);
        } else {
            frame.write(0x80 | 127);
            long l = len;
            for (int i = 7; i >= 0; i--) {
                frame.write((int) ((l >> (8 * i)) & 0xFF));
            }
        }
        byte[] mask = new byte[4];
        random.nextBytes(mask);
        frame.write(mask, 0, 4);
        byte[] masked = new byte[len];
        for (int i = 0; i < len; i++) {
            masked[i] = (byte) (data[i] ^ mask[i & 3]);
        }
        frame.write(masked, 0, masked.length);
        out.write(frame.toByteArray());
        out.flush();
    }

    // ------------------------------------------------------------- receiving

    private void readLoop() {
        ByteArrayOutputStream fragments = new ByteArrayOutputStream();
        int fragmentOpcode = -1;
        try {
            while (!closed) {
                Frame frame = readFrame();
                if (frame == null) {
                    break;
                }
                if (frame.opcode == OPCODE_PING) {
                    try {
                        sendFrame(OPCODE_PONG, frame.payload);
                    } catch (IOException ignored) {
                    }
                    continue;
                }
                if (frame.opcode == OPCODE_PONG) {
                    Listener l = listener;
                    if (l != null) {
                        l.onPong(frame.payload);
                    }
                    continue;
                }
                if (frame.opcode == OPCODE_CLOSE) {
                    int code = 1000;
                    String reason = "";
                    if (frame.payload.length >= 2) {
                        code = ((frame.payload[0] & 0xFF) << 8) | (frame.payload[1] & 0xFF);
                        if (frame.payload.length > 2) {
                            reason = new String(frame.payload, 2,
                                    frame.payload.length - 2, StandardCharsets.UTF_8);
                        }
                    }
                    closed = true;
                    try {
                        synchronized (sendLock) {
                            sendFrameLocked(OPCODE_CLOSE, frame.payload);
                        }
                    } catch (Exception ignored) {
                    }
                    closeSocketQuietly();
                    Listener l = listener;
                    if (l != null) {
                        l.onClose(code, reason);
                    }
                    return;
                }
                if (frame.opcode == OPCODE_TEXT || frame.opcode == OPCODE_BINARY) {
                    fragments.reset();
                    fragmentOpcode = frame.opcode;
                    fragments.write(frame.payload);
                    if (frame.fin) {
                        deliver(fragmentOpcode, fragments.toByteArray());
                        fragmentOpcode = -1;
                    }
                } else if (frame.opcode == OPCODE_CONT) {
                    if (fragmentOpcode != -1) {
                        fragments.write(frame.payload);
                        if (frame.fin) {
                            deliver(fragmentOpcode, fragments.toByteArray());
                            fragmentOpcode = -1;
                        }
                    }
                }
            }
            if (!closed) {
                closed = true;
                Listener l = listener;
                if (l != null) {
                    l.onClose(1006, "connection closed");
                }
            }
        } catch (SocketTimeoutException e) {
            if (!closed) {
                closed = true;
                Listener l = listener;
                if (l != null) {
                    l.onClose(1006, "read timeout");
                }
            }
        } catch (Throwable e) {
            if (!closed) {
                closed = true;
                Listener l = listener;
                if (l != null) {
                    l.onError(e);
                    l.onClose(1006, e.getMessage() == null ? "error" : e.getMessage());
                }
            }
        } finally {
            closeSocketQuietly();
        }
    }

    private void deliver(int opcode, byte[] data) {
        Listener l = listener;
        if (l == null) {
            return;
        }
        if (opcode == OPCODE_BINARY) {
            l.onBinary(data);
        } else {
            l.onText(new String(data, StandardCharsets.UTF_8));
        }
    }

    private Frame readFrame() throws IOException {
        int b1 = in.read();
        if (b1 == -1) {
            return null;
        }
        int b2 = readByte();
        boolean fin = (b1 & 0x80) != 0;
        int opcode = b1 & 0x0F;
        boolean masked = (b2 & 0x80) != 0;
        long len = b2 & 0x7F;
        if (len == 126) {
            len = ((long) readByte() << 8) | readByte();
        } else if (len == 127) {
            len = 0;
            for (int i = 0; i < 8; i++) {
                len = (len << 8) | readByte();
            }
        }
        if (len < 0 || len > 32L * 1024L * 1024L) {
            throw new IOException("WebSocket frame too large: " + len);
        }
        byte[] mask = null;
        if (masked) {
            mask = new byte[4];
            readFully(mask);
        }
        byte[] payload = new byte[(int) len];
        readFully(payload);
        if (masked) {
            for (int i = 0; i < payload.length; i++) {
                payload[i] = (byte) (payload[i] ^ mask[i & 3]);
            }
        }
        return new Frame(opcode, fin, payload);
    }

    private int readByte() throws IOException {
        int b = in.read();
        if (b == -1) {
            throw new IOException("unexpected end of WebSocket stream");
        }
        return b;
    }

    private void readFully(byte[] buffer) throws IOException {
        int offset = 0;
        while (offset < buffer.length) {
            int n = in.read(buffer, offset, buffer.length - offset);
            if (n < 0) {
                throw new IOException("unexpected end of WebSocket frame");
            }
            offset += n;
        }
    }

    private void closeSocketQuietly() {
        Socket s = socket;
        if (s != null) {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }
}
