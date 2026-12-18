package com.dieukhienxa.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Protocol v2 file transfer, shared by host and viewer.
 * Send: file-begin, 0x02 chunks (256KB) with 8-char transfer id, file-end.
 * Receive: reassemble chunks to a temp file, save into Downloads, reply
 * file-done. file-cancel discards the partial file.
 */
final class FileTransfer {

    interface Sender {
        boolean sendText(String json);
        boolean sendBinary(byte[] data);
    }

    interface Listener {
        void onStatus(String s);
    }

    private static final int CHUNK = 256 * 1024;
    private static final String ID_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    private final Context ctx;
    private final Sender sender;
    private final Listener listener;
    private final SecureRandom random = new SecureRandom();

    private static final class Receiving {
        String name;
        long size;
        long got;
        File tmp;
        FileOutputStream out;
    }

    private final Map<String, Receiving> receiving = new ConcurrentHashMap<>();
    private final Map<String, String> awaitingDone = new ConcurrentHashMap<>();

    FileTransfer(Context ctx, Sender sender, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.sender = sender;
        this.listener = listener;
    }

    private void status(String s) {
        if (listener != null) listener.onStatus(s);
    }

    private String newId() {
        StringBuilder sb = new StringBuilder(8);
        for (int i = 0; i < 8; i++) sb.append(ID_CHARS.charAt(random.nextInt(ID_CHARS.length())));
        return sb.toString();
    }

    // ---------- sending ----------

    void sendFile(final Uri uri) {
        Thread t = new Thread(() -> doSend(uri), "dkx-file-send");
        t.setDaemon(true);
        t.start();
    }

    private void doSend(Uri uri) {
        String name = "file";
        long size = -1;
        ContentResolver cr = ctx.getContentResolver();
        try (Cursor c = cr.query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE},
                null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int si = c.getColumnIndex(OpenableColumns.SIZE);
                if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni);
                if (si >= 0 && !c.isNull(si)) size = c.getLong(si);
            }
        } catch (Exception ignored) { }
        name = sanitize(name);

        String id = newId();
        awaitingDone.put(id, name);
        if (!sender.sendText("{\"t\":\"file-begin\",\"id\":\"" + id
                + "\",\"name\":\"" + Json.esc(name) + "\",\"size\":" + Math.max(0, size) + "}")) {
            awaitingDone.remove(id);
            status("Chưa kết nối — không gửi được file " + name);
            return;
        }
        long sent = 0;
        int lastPct = -1;
        try (InputStream in = cr.openInputStream(uri)) {
            if (in == null) throw new IllegalStateException("không mở được file");
            byte[] buf = new byte[CHUNK];
            int n;
            while ((n = readFully(in, buf)) > 0) {
                byte[] msg = new byte[1 + 8 + n];
                msg[0] = 0x02;
                System.arraycopy(id.getBytes(StandardCharsets.US_ASCII), 0, msg, 1, 8);
                System.arraycopy(buf, 0, msg, 9, n);
                if (!sender.sendBinary(msg)) throw new IllegalStateException("mất kết nối");
                sent += n;
                if (size > 0) {
                    int pct = (int) (sent * 100 / size);
                    if (pct != lastPct) {
                        lastPct = pct;
                        status("Đang gửi " + name + "… " + pct + "%");
                    }
                } else {
                    status("Đang gửi " + name + "… " + human(sent));
                }
            }
            sender.sendText("{\"t\":\"file-end\",\"id\":\"" + id + "\"}");
            status("Đã gửi xong " + name + ", chờ máy kia xác nhận…");
        } catch (Exception e) {
            awaitingDone.remove(id);
            sender.sendText("{\"t\":\"file-cancel\",\"id\":\"" + id + "\"}");
            status("Gửi file " + name + " thất bại: " + e.getMessage());
        }
    }

    private static int readFully(InputStream in, byte[] buf) throws Exception {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) break;
            off += n;
        }
        return off;
    }

    // ---------- receiving ----------

    /** Returns true if the text message belonged to file transfer. */
    boolean handleText(String json) {
        String t = Json.str(json, "t");
        if (t == null) return false;
        switch (t) {
            case "file-begin": {
                String id = Json.str(json, "id");
                if (id == null) return true;
                Receiving r = new Receiving();
                r.name = sanitize(Json.str(json, "name"));
                r.size = (long) Json.num(json, "size", 0);
                try {
                    r.tmp = File.createTempFile("dkx-", ".part", ctx.getCacheDir());
                    r.out = new FileOutputStream(r.tmp);
                    receiving.put(id, r);
                    status("Đang nhận " + r.name + " (" + human(r.size) + ")…");
                } catch (Exception e) {
                    sender.sendText(doneJson(id, false));
                    status("Không nhận được " + r.name + ": " + e.getMessage());
                }
                return true;
            }
            case "file-end": {
                String id = Json.str(json, "id");
                Receiving r = id == null ? null : receiving.remove(id);
                if (r == null) return true;
                boolean ok = false;
                String where = "";
                try {
                    r.out.close();
                    where = saveToDownloads(r.tmp, r.name);
                    ok = true;
                } catch (Exception e) {
                    status("Lưu file " + r.name + " thất bại: " + e.getMessage());
                } finally {
                    //noinspection ResultOfMethodCallIgnored
                    r.tmp.delete();
                }
                sender.sendText(doneJson(id, ok));
                if (ok) status("Đã nhận file " + r.name + " — lưu ở " + where);
                return true;
            }
            case "file-cancel": {
                String id = Json.str(json, "id");
                Receiving r = id == null ? null : receiving.remove(id);
                if (r != null) {
                    try { r.out.close(); } catch (Exception ignored) { }
                    //noinspection ResultOfMethodCallIgnored
                    r.tmp.delete();
                    status("Máy kia đã hủy gửi " + r.name);
                }
                return true;
            }
            case "file-done": {
                String id = Json.str(json, "id");
                String name = id == null ? null : awaitingDone.remove(id);
                boolean ok = Json.bool(json, "ok");
                status(ok
                        ? "Máy kia đã nhận xong file " + (name == null ? "" : name) + " ✓"
                        : "Máy kia báo lỗi khi nhận file " + (name == null ? "" : name));
                return true;
            }
            default:
                return false;
        }
    }

    /** Binary chunk: 0x02 + 8-byte id + data. */
    void handleChunk(byte[] data) {
        if (data.length < 9) return;
        String id = new String(data, 1, 8, StandardCharsets.US_ASCII);
        Receiving r = receiving.get(id);
        if (r == null) return;
        try {
            r.out.write(data, 9, data.length - 9);
            r.got += data.length - 9;
            if (r.size > 0) {
                status("Đang nhận " + r.name + "… " + (r.got * 100 / r.size) + "%");
            }
        } catch (Exception e) {
            receiving.remove(id);
            try { r.out.close(); } catch (Exception ignored) { }
            //noinspection ResultOfMethodCallIgnored
            r.tmp.delete();
            sender.sendText(doneJson(id, false));
            status("Nhận file " + r.name + " thất bại: " + e.getMessage());
        }
    }

    /** Peer left / disconnect: drop partial receives. */
    void cancelAll() {
        for (Receiving r : receiving.values()) {
            try { r.out.close(); } catch (Exception ignored) { }
            //noinspection ResultOfMethodCallIgnored
            r.tmp.delete();
        }
        receiving.clear();
        awaitingDone.clear();
    }

    private String doneJson(String id, boolean ok) {
        return "{\"t\":\"file-done\",\"id\":\"" + id + "\",\"ok\":" + ok + "}";
    }

    private String saveToDownloads(File tmp, String name) throws Exception {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Downloads.DISPLAY_NAME, name);
            String mime = mimeOf(name);
            if (mime != null) v.put(MediaStore.Downloads.MIME_TYPE, mime);
            v.put(MediaStore.Downloads.IS_PENDING, 1);
            ContentResolver cr = ctx.getContentResolver();
            Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (uri == null) throw new IllegalStateException("MediaStore từ chối");
            try (InputStream in = new FileInputStream(tmp);
                 OutputStream out = cr.openOutputStream(uri)) {
                if (out == null) throw new IllegalStateException("không mở được nơi lưu");
                copy(in, out);
            } catch (Exception e) {
                cr.delete(uri, null, null);
                throw e;
            }
            v.clear();
            v.put(MediaStore.Downloads.IS_PENDING, 0);
            cr.update(uri, v, null, null);
            return "thư mục Downloads";
        }
        // API 26-28: public Downloads if writable, else app folder.
        File dir = Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS);
        if (dir == null || (!dir.exists() && !dir.mkdirs()) || !dir.canWrite()) {
            dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        }
        if (dir == null) throw new IllegalStateException("không có thư mục lưu");
        File dest = uniqueFile(dir, name);
        try (InputStream in = new FileInputStream(tmp);
             OutputStream out = new FileOutputStream(dest)) {
            copy(in, out);
        }
        return dest.getAbsolutePath();
    }

    private static void copy(InputStream in, OutputStream out) throws Exception {
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }

    private static File uniqueFile(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; i < 1000; i++) {
            f = new File(dir, base + " (" + i + ")" + ext);
            if (!f.exists()) return f;
        }
        return f;
    }

    static String sanitize(String name) {
        if (name == null || name.trim().isEmpty()) return "file";
        String s = name.replace('\\', '_').replace('/', '_').trim();
        if (s.equals(".") || s.equals("..")) return "file";
        return s.length() > 180 ? s.substring(0, 180) : s;
    }

    private static String mimeOf(String name) {
        int dot = name.lastIndexOf('.');
        if (dot < 0) return null;
        String ext = name.substring(dot + 1).toLowerCase(Locale.US);
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
    }

    static String human(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024)
            return String.format(Locale.US, "%.1f MB", bytes / 1048576.0);
        return String.format(Locale.US, "%.2f GB", bytes / 1073741824.0);
    }
}
