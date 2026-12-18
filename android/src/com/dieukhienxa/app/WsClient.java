package com.dieukhienxa.app;

import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Minimal WebSocket client (RFC 6455) over TLS, no external libraries.
 * Client frames are masked as required. Supports fragmented messages,
 * ping -> pong, close, and large payloads (16/64-bit lengths).
 */
public final class WsClient {

    public interface Listener {
        void onOpen();
        void onText(String text);
        void onBinary(byte[] data);
        void onClosed(String reason);
    }

    private final String host;
    private final String path;
    private final Listener listener;
    private final SecureRandom random = new SecureRandom();
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final Object sendLock = new Object();

    private Socket socket;
    private InputStream in;
    private OutputStream out;
    private Thread pingThread;

    public WsClient(String host, String path, Listener listener) {
        this.host = host;
        this.path = path;
        this.listener = listener;
    }

    /** Blocking connect + handshake; call from a background thread. */
    public void connect() throws IOException {
        SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
        SSLSocket ssl = (SSLSocket) factory.createSocket(host, 443);
        ssl.setSoTimeout(15000);
        ssl.startHandshake();
        socket = ssl;
        in = socket.getInputStream();
        out = socket.getOutputStream();

        byte[] keyBytes = new byte[16];
        random.nextBytes(keyBytes);
        String key = Base64.encodeToString(keyBytes, Base64.NO_WRAP);
        String req = "GET " + path + " HTTP/1.1\r\n"
                + "Host: " + host + "\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Key: " + key + "\r\n"
                + "Sec-WebSocket-Version: 13\r\n"
                + "\r\n";
        out.write(req.getBytes(StandardCharsets.US_ASCII));
        out.flush();

        String headers = readHttpHeaders(in);
        if (!headers.contains(" 101")) {
            throw new IOException("Máy chủ từ chối WebSocket: "
                    + headers.split("\r\n")[0]);
        }
        socket.setSoTimeout(0);
        closed.set(false);
        listener.onOpen();
        startAppPing();
        readLoop();
    }

    private String readHttpHeaders(InputStream input) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int matched = 0;
        byte[] end = {'\r', '\n', '\r', '\n'};
        int b;
        while ((b = input.read()) != -1) {
            buf.write(b);
            if (b == end[matched]) {
                matched++;
                if (matched == 4) break;
            } else {
                matched = (b == '\r') ? 1 : 0;
            }
            if (buf.size() > 65536) throw new IOException("Header quá lớn");
        }
        return new String(buf.toByteArray(), StandardCharsets.US_ASCII);
    }

    private void startAppPing() {
        pingThread = new Thread(() -> {
            while (!closed.get()) {
                try { Thread.sleep(20000); } catch (InterruptedException e) { return; }
                if (!closed.get()) sendText("{\"t\":\"ping\"}");
            }
        }, "ws-ping");
        pingThread.setDaemon(true);
        pingThread.start();
    }

    public boolean isOpen() {
        return !closed.get() && socket != null && socket.isConnected() && !socket.isClosed();
    }

    public void sendText(String text) {
        sendFrame(0x1, text.getBytes(StandardCharsets.UTF_8));
    }

    public void sendBinary(byte[] data) {
        sendFrame(0x2, data);
    }

    private void sendFrame(int opcode, byte[] payload) {
        if (closed.get() || out == null) return;
        synchronized (sendLock) {
            try {
                ByteArrayOutputStream frame = new ByteArrayOutputStream(payload.length + 14);
                frame.write(0x80 | opcode);
                long len = payload.length;
                if (len < 126) {
                    frame.write(0x80 | (int) len);
                } else if (len <= 0xFFFF) {
                    frame.write(0x80 | 126);
                    frame.write((int) (len >> 8) & 0xFF);
                    frame.write((int) len & 0xFF);
                } else {
                    frame.write(0x80 | 127);
                    for (int i = 7; i >= 0; i--) frame.write((int) (len >> (8 * i)) & 0xFF);
                }
                byte[] mask = new byte[4];
                random.nextBytes(mask);
                frame.write(mask);
                for (int i = 0; i < payload.length; i++) {
                    frame.write(payload[i] ^ mask[i % 4]);
                }
                out.write(frame.toByteArray());
                out.flush();
            } catch (IOException e) {
                closeInternal("Gửi lỗi: " + e.getMessage());
            }
        }
    }

    private void readLoop() {
        ByteArrayOutputStream fragments = null;
        int fragmentOpcode = -1;
        try {
            while (!closed.get()) {
                int b0 = in.read();
                if (b0 == -1) break;
                int b1 = readByte();
                boolean fin = (b0 & 0x80) != 0;
                int opcode = b0 & 0x0F;
                boolean masked = (b1 & 0x80) != 0;
                long len = b1 & 0x7F;
                if (len == 126) {
                    len = ((long) readByte() << 8) | readByte();
                } else if (len == 127) {
                    len = 0;
                    for (int i = 0; i < 8; i++) len = (len << 8) | readByte();
                }
                if (len < 0 || len > 64L * 1024 * 1024) throw new IOException("Frame quá lớn");
                byte[] mask = null;
                if (masked) {
                    mask = readFully(4);
                }
                byte[] payload = readFully((int) len);
                if (masked) {
                    for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i % 4];
                }

                switch (opcode) {
                    case 0x9: // ping -> pong with same payload
                        sendFrame(0xA, payload);
                        break;
                    case 0xA: // pong: ignore
                        break;
                    case 0x8: // close
                        closeInternal("Máy chủ đóng kết nối");
                        return;
                    case 0x1:
                    case 0x2:
                        if (fin) {
                            deliver(opcode, payload);
                        } else {
                            fragments = new ByteArrayOutputStream();
                            fragments.write(payload);
                            fragmentOpcode = opcode;
                        }
                        break;
                    case 0x0: // continuation
                        if (fragments != null) {
                            fragments.write(payload);
                            if (fin) {
                                deliver(fragmentOpcode, fragments.toByteArray());
                                fragments = null;
                                fragmentOpcode = -1;
                            }
                        }
                        break;
                    default:
                        break;
                }
            }
            closeInternal("Kết nối đã đóng");
        } catch (IOException e) {
            closeInternal("Mất kết nối: " + e.getMessage());
        }
    }

    private void deliver(int opcode, byte[] payload) {
        if (opcode == 0x1) {
            listener.onText(new String(payload, StandardCharsets.UTF_8));
        } else if (opcode == 0x2) {
            listener.onBinary(payload);
        }
    }

    private int readByte() throws IOException {
        int b = in.read();
        if (b == -1) throw new IOException("EOF");
        return b;
    }

    private byte[] readFully(int n) throws IOException {
        byte[] buf = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(buf, off, n - off);
            if (r == -1) throw new IOException("EOF giữa frame");
            off += r;
        }
        return buf;
    }

    public void close() {
        if (!closed.get()) {
            try { sendFrame(0x8, new byte[0]); } catch (Exception ignored) { }
        }
        closeInternal("Đã đóng");
    }

    private void closeInternal(String reason) {
        if (!closed.compareAndSet(false, true)) return;
        if (pingThread != null) pingThread.interrupt();
        try { if (socket != null) socket.close(); } catch (IOException ignored) { }
        listener.onClosed(reason);
    }
}
