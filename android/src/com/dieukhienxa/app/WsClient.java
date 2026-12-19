package com.dieukhienxa.app;

import android.util.Base64;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Collections;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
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
    private final ReentrantLock sendLock = new ReentrantLock();
    private final byte[] maskBuf = new byte[4]; // chỉ đụng khi giữ sendLock
    private byte[] frameBuf = new byte[64 * 1024]; // tái dùng, chỉ đụng khi giữ sendLock
    // Cipher tạo mới mỗi gói rất tốn (gói hình/tiếng/chạm liên tục):
    // mỗi luồng giữ một Cipher riêng, init lại mỗi lần dùng.
    private final ThreadLocal<Cipher> cipherLocal = new ThreadLocal<>();

    // Mã hóa đầu-cuối AES-256-GCM (v8): khóa SHA-256("dkx1:"+code+":"+pass).
    // Chỉ bật sau bắt tay enc/enc-on; ping/pong với máy chủ giữ nguyên dạng thường.
    private volatile SecretKeySpec encKey;
    private final AtomicBoolean encActive = new AtomicBoolean(false);
    // Đợt 4 (v9): viewer chỉ-xem bị máy chủ chặn gói enc, nên phía gửi
    // phải tắt mã hóa (chat/ping2 đi dạng thường) trong khi phía nhận
    // vẫn giải mã hình/tiếng/chat máy chủ phát tới. Được thăng quyền
    // điều khiển thì bật lại.
    private final AtomicBoolean sendEncEnabled = new AtomicBoolean(true);

    private Socket socket;
    private InputStream in;
    private OutputStream out;
    private Thread pingThread;

    public WsClient(String host, String path, Listener listener) {
        this.host = host;
        this.path = path;
        this.listener = listener;
    }

    /** Đặt khóa mã hóa suy từ mã kết nối + mật khẩu (chưa bật cho tới bắt tay). */
    public void setEncryption(String code, String pass) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(
                    ("dkx1:" + code + ":" + pass).getBytes(StandardCharsets.UTF_8));
            encKey = new SecretKeySpec(hash, "AES");
        } catch (Exception e) {
            encKey = null;
        }
    }

    public boolean encryptionActive() { return encActive.get(); }

    /** Viewer: gửi enc-on dạng thường rồi bật mã hóa cho mọi tin sau đó. */
    public void sendEncOnAndEnable() {
        if (encKey == null) return;
        sendLock.lock();
        try {
            byte[] m = "{\"t\":\"enc-on\"}".getBytes(StandardCharsets.UTF_8);
            sendFrameLocked(0x1, m, m.length);
            encActive.set(true);
        } finally {
            sendLock.unlock();
        }
    }

    /** Máy kia ngắt: tắt mã hóa để phiên sau bắt tay lại từ đầu. */
    public void resetEncryption() { encActive.set(false); }

    /** Chỉ-xem: tắt mã hóa phía gửi; được điều khiển: bật lại. */
    public void setSendEncryptionEnabled(boolean enabled) {
        sendEncEnabled.set(enabled);
    }

    /**
     * Gửi text dạng thường, không mã hóa kể cả khi mã hóa đang bật.
     * Dùng cho tin máy chủ chặn lại xử lý (invite/history, v9) và
     * chat/ping2 của viewer chỉ-xem (máy chủ chặn gói enc của họ).
     */
    public void sendPlainText(String text) {
        sendFrame(0x1, text.getBytes(StandardCharsets.UTF_8));
    }

    private Cipher cipher() throws Exception {
        Cipher c = cipherLocal.get();
        if (c == null) {
            c = Cipher.getInstance("AES/GCM/NoPadding");
            cipherLocal.set(c);
        }
        return c;
    }

    private byte[] encCrypt(int mode, byte[] nonce, byte[] data,
                            int off, int len) throws Exception {
        Cipher c = cipher();
        c.init(mode, encKey, new GCMParameterSpec(128, nonce));
        return c.doFinal(data, off, len);
    }

    /** Bọc [prefix]+nonce12+ciphertext; null nếu lỗi (bỏ tin, không gửi thường). */
    private byte[] encryptPayload(byte[] plain, int prefix) {
        return encryptPayload(plain, plain.length, prefix);
    }

    private byte[] encryptPayload(byte[] plain, int len, int prefix) {
        if (encKey == null) return null;
        try {
            byte[] nonce = new byte[12];
            random.nextBytes(nonce);
            byte[] ct = encCrypt(Cipher.ENCRYPT_MODE, nonce, plain, 0, len);
            byte[] out = new byte[prefix + 12 + ct.length];
            System.arraycopy(nonce, 0, out, prefix, 12);
            System.arraycopy(ct, 0, out, prefix + 12, ct.length);
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    /** Giải mã nonce12+ciphertext nằm tại offset off, không copy trung gian. */
    private byte[] decryptPayload(byte[] data, int off) {
        if (encKey == null || data == null || data.length - off <= 12) return null;
        try {
            byte[] nonce = Arrays.copyOfRange(data, off, off + 12);
            return encCrypt(Cipher.DECRYPT_MODE, nonce, data,
                    off + 12, data.length - off - 12);
        } catch (Exception e) {
            return null;
        }
    }

    /** Blocking connect + handshake; call from a background thread. */
    public void connect() throws IOException {
        if (closed.get()) throw new IOException("Đã đóng trước khi kết nối");
        SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
        SSLSocket ssl = (SSLSocket) factory.createSocket();
        // TCP_NODELAY: gói chạm/phím nhỏ không bị Nagle giữ chờ gom gói
        // (đây là độ trễ chạm cảm nhận được). KeepAlive để NAT không cắt
        // phiên chờ lâu. Timeout kết nối 10 giây thay vì treo vô hạn.
        ssl.setTcpNoDelay(true);
        ssl.setKeepAlive(true);
        ssl.connect(new InetSocketAddress(host, 443), 10000);
        // SNI + kiểm chứng tên miền: SSLSocket mặc định không kiểm
        // hostname, máy chủ giả mạo chứng chỉ hợp lệ của miền khác vẫn qua.
        SSLParameters params = ssl.getSSLParameters();
        params.setServerNames(Collections.singletonList(new SNIHostName(host)));
        params.setEndpointIdentificationAlgorithm("HTTPS");
        ssl.setSSLParameters(params);
        ssl.setSoTimeout(15000);
        socket = ssl;
        ssl.startHandshake();
        if (closed.get()) { // close() gọi giữa lúc bắt tay: không hồi sinh
            try { ssl.close(); } catch (IOException ignored) { }
            throw new IOException("Đã đóng khi đang kết nối");
        }
        in = new BufferedInputStream(socket.getInputStream(), 65536);
        out = new BufferedOutputStream(socket.getOutputStream(), 65536);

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
        // Hạn đọc 45 giây: ping 20 giây luôn có pong trả về, nên im
        // lặng quá 45 giây là kết nối nửa chết (đổi Wi-Fi/4G, NAT cắt)
        // — ném timeout để phía gọi tự nối lại thay vì treo vô hạn.
        socket.setSoTimeout(45_000);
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
        // ping/invite/history là tin cho máy chủ, giữ dạng thường để máy
        // chủ chặn lại xử lý (v9); tin ngang hàng còn lại mã hóa khi đã bật.
        String t = Json.type(text);
        if (encActive.get() && sendEncEnabled.get()
                && !"ping".equals(t) && !"invite".equals(t)
                && !"history".equals(t)) {
            byte[] wrapped = encryptPayload(text.getBytes(StandardCharsets.UTF_8), 0);
            if (wrapped != null) {
                sendFrame(0x1, ("{\"t\":\"enc\",\"d\":\""
                        + Base64.encodeToString(wrapped, Base64.NO_WRAP) + "\"}")
                        .getBytes(StandardCharsets.UTF_8));
            }
            return; // đã bật mã hóa mà mã hóa lỗi: bỏ tin, không rò dạng thường
        }
        sendFrame(0x1, text.getBytes(StandardCharsets.UTF_8));
    }

    public void sendBinary(byte[] data) { sendBinary(data, data.length); }

    /** Gửi len byte đầu của data (buffer tái dùng của phía gọi, đồng bộ). */
    public void sendBinary(byte[] data, int len) {
        // Đang mã hóa mà phía gửi bị tắt (chỉ-xem): bỏ binary, không gửi thường.
        if (encActive.get() && !sendEncEnabled.get()) return;
        if (encActive.get()) {
            byte[] msg = encryptPayload(data, len, 1);
            if (msg != null) {
                msg[0] = (byte) 0xEE;
                sendFrame(0x2, msg, msg.length);
            }
            return;
        }
        sendFrame(0x2, data, len);
    }

    private void sendFrame(int opcode, byte[] payload) {
        sendFrame(opcode, payload, payload.length);
    }

    private void sendFrame(int opcode, byte[] payload, int len) {
        sendLock.lock();
        try {
            sendFrameLocked(opcode, payload, len);
        } finally {
            sendLock.unlock();
        }
    }

    /** Dựng khung vào đúng một mảng rồi ghi một lần (không ByteArrayOutputStream,
     *  không ghi từng byte, không copy thêm). Chỉ gọi khi giữ sendLock. */
    private void sendFrameLocked(int opcode, byte[] payload, int len) {
        if (closed.get() || out == null) return;
        try {
            int headerLen = len < 126 ? 6 : len <= 0xFFFF ? 8 : 14;
            if (frameBuf.length < headerLen + len) {
                frameBuf = new byte[headerLen + len];
            }
            byte[] frame = frameBuf;
            frame[0] = (byte) (0x80 | opcode);
            int i = 1;
            if (len < 126) {
                frame[i++] = (byte) (0x80 | len);
            } else if (len <= 0xFFFF) {
                frame[i++] = (byte) (0x80 | 126);
                frame[i++] = (byte) (len >> 8);
                frame[i++] = (byte) len;
            } else {
                frame[i++] = (byte) (0x80 | 127);
                for (int k = 7; k >= 0; k--) frame[i++] = (byte) (len >>> (8 * k));
            }
            random.nextBytes(maskBuf);
            System.arraycopy(maskBuf, 0, frame, i, 4);
            i += 4;
            // Mask theo khối 8 byte (mẫu mask 4 byte lặp hai lần).
            long mask8 = ((long) (maskBuf[0] & 0xFF) << 56)
                    | ((long) (maskBuf[1] & 0xFF) << 48)
                    | ((long) (maskBuf[2] & 0xFF) << 40)
                    | ((long) (maskBuf[3] & 0xFF) << 32)
                    | ((long) (maskBuf[0] & 0xFF) << 24)
                    | ((long) (maskBuf[1] & 0xFF) << 16)
                    | ((long) (maskBuf[2] & 0xFF) << 8)
                    | (maskBuf[3] & 0xFF);
            int j = 0;
            for (; j + 8 <= len; j += 8) {
                long v = ((long) (payload[j] & 0xFF) << 56)
                        | ((long) (payload[j + 1] & 0xFF) << 48)
                        | ((long) (payload[j + 2] & 0xFF) << 40)
                        | ((long) (payload[j + 3] & 0xFF) << 32)
                        | ((long) (payload[j + 4] & 0xFF) << 24)
                        | ((long) (payload[j + 5] & 0xFF) << 16)
                        | ((long) (payload[j + 6] & 0xFF) << 8)
                        | (payload[j + 7] & 0xFF);
                v ^= mask8;
                for (int k = 7; k >= 0; k--) {
                    frame[i + j + (7 - k)] = (byte) (v >>> (8 * k));
                }
            }
            for (; j < len; j++) {
                frame[i + j] = (byte) (payload[j] ^ maskBuf[j & 3]);
            }
            out.write(frame, 0, headerLen + len);
            out.flush();
        } catch (IOException e) {
            closeInternal("Gửi lỗi: " + e.getMessage());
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
                        // Trần tổng phân mảnh: máy chủ/gói hỏng không
                        // làm phình bộ nhớ vô hạn (trước đây không trần).
                        if (fragments != null
                                && fragments.size() > 64 * 1024 * 1024) {
                            throw new IOException("Message phân mảnh quá lớn");
                        }
                        break;
                    case 0x0: // continuation
                        if (fragments != null) {
                            if (fragments.size() + payload.length
                                    > 64 * 1024 * 1024) {
                                throw new IOException("Message phân mảnh quá lớn");
                            }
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
            String text = new String(payload, StandardCharsets.UTF_8);
            String t = Json.type(text);
            if ("enc".equals(t)) {
                String d = Json.str(text, "d");
                if (d == null) return;
                byte[] plain;
                try {
                    plain = decryptPayload(Base64.decode(d, Base64.DEFAULT), 0);
                } catch (Exception e) {
                    return;
                }
                if (plain == null) return; // sai khóa/hỏng: bỏ tin, không xử lý
                deliver(0x1, plain);
                return;
            }
            if ("enc-on".equals(t)) {
                if (encKey != null) encActive.set(true);
                return; // bắt tay nội bộ, không chuyển lên trên
            }
            if ("invite-ok".equals(t)) {
                // Vào bằng link mời một lần (v9): máy chủ trả code+pass
                // chỉ để suy khóa mã hóa trong bộ nhớ — không hiện,
                // không lưu, không ghi log. Vẫn chuyển lên trên để giao
                // diện báo trạng thái (phía trên không được hiện pass).
                String c = Json.str(text, "code");
                String p = Json.str(text, "pass");
                if (c != null && p != null) setEncryption(c, p);
            }
            listener.onText(text);
        } else if (opcode == 0x2) {
            if (payload.length > 0 && payload[0] == (byte) 0xEE) {
                byte[] plain = decryptPayload(payload, 1);
                if (plain == null) return;
                listener.onBinary(plain);
                return;
            }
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
            // Gửi khung close chỉ khi lấy được khóa ngay: close() hay gọi
            // từ luồng giao diện (onDestroy), chờ khóa đang ghi file lớn
            // sẽ treo giao diện/ANR. Không lấy được thì đóng socket thẳng.
            boolean locked = false;
            try { locked = sendLock.tryLock(100, TimeUnit.MILLISECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            if (locked) {
                try { sendFrameLocked(0x8, new byte[0], 0); }
                catch (Exception ignored) { }
                finally { sendLock.unlock(); }
            }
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
