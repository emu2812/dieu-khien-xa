package com.dieukhienxa.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileInputStream;
import java.io.BufferedOutputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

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
        OutputStream out;
        int lastPct = -1;
        boolean expectingResume; // đã báo file-have, chờ file-begin offset/chunk
    }

    // Gửi tuần tự từng file/thư mục, tránh nhiều luồng tranh băng thông.
    private final ExecutorService sendExec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "dkx-file-send");
        t.setDaemon(true);
        return t;
    });
    // id đang gửi -> phần máy kia đã có (file-have) để gửi nối tiếp.
    private final Map<String, Long> haveById = new ConcurrentHashMap<>();
    private final Map<String, CountDownLatch> haveLatch = new ConcurrentHashMap<>();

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
        sendExec.execute(() -> doSend(uri));
    }

    /** Gửi file cục bộ (quản lý file từ xa: máy kia xin tải file này). */
    void sendLocalFile(final File file) {
        sendExec.execute(() -> doSendLocal(file, sanitize(file.getName()), false));
    }

    /** Gửi thư mục SAF: nén zip đệ quy rồi gửi như file thường. */
    void sendFolder(final Uri treeUri) {
        sendExec.execute(() -> {
            try {
                String rootName = treeDisplayName(treeUri);
                File zip = new File(ctx.getCacheDir(),
                        sanitize(rootName) + "-" + System.currentTimeMillis() + ".zip");
                status("Đang nén thư mục " + rootName + "…");
                int[] count = {0};
                try (ZipOutputStream zos = new ZipOutputStream(
                        new BufferedOutputStream(new FileOutputStream(zip), CHUNK))) {
                    // Nén mức nhanh nhất: thư mục hay chứa ảnh/video vốn
                    // đã nén, nén kỹ chỉ tốn CPU/pin mà không nhỏ hơn bao nhiêu.
                    zos.setLevel(java.util.zip.Deflater.BEST_SPEED);
                    String rootDoc = DocumentsContract.getTreeDocumentId(treeUri);
                    zipTree(treeUri, rootDoc, rootName, zos, count);
                }
                if (count[0] == 0) {
                    //noinspection ResultOfMethodCallIgnored
                    zip.delete();
                    status("Thư mục " + rootName + " trống — không gửi");
                    return;
                }
                status("Đã nén " + count[0] + " file trong " + rootName
                        + " (" + human(zip.length()) + "), đang gửi…");
                doSendLocal(zip, sanitize(rootName) + ".zip", true);
            } catch (Exception e) {
                status("Nén/gửi thư mục thất bại: " + e.getMessage());
            }
        });
    }

    private String treeDisplayName(Uri treeUri) {
        try {
            String docId = DocumentsContract.getTreeDocumentId(treeUri);
            Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
            try (Cursor c = ctx.getContentResolver().query(docUri,
                    new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME},
                    null, null, null)) {
                if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getString(0);
            }
        } catch (Exception ignored) { }
        return "thu-muc";
    }

    private void zipTree(Uri treeUri, String docId, String path,
                         ZipOutputStream zos, int[] count) throws Exception {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId);
        ContentResolver cr = ctx.getContentResolver();
        try (Cursor c = cr.query(children, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null)) {
            if (c == null) return;
            while (c.moveToNext()) {
                String childId = c.getString(0);
                String childName = sanitize(c.getString(1));
                String mime = c.getString(2);
                String childPath = path + "/" + childName;
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    zipTree(treeUri, childId, childPath, zos, count);
                } else {
                    if (count[0] >= 10000) return;
                    Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId);
                    try (InputStream in = cr.openInputStream(docUri)) {
                        if (in == null) continue;
                        zos.putNextEntry(new ZipEntry(childPath));
                        copy(in, zos);
                        zos.closeEntry();
                        count[0]++;
                    } catch (Exception e) {
                        status("Bỏ qua file không đọc được: " + childPath);
                    }
                }
            }
        }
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

        sendStream(name, size, () -> {
            InputStream in = cr.openInputStream(uri);
            if (in == null) throw new IllegalStateException("không mở được file");
            return in;
        });
    }

    private void doSendLocal(File file, String name, boolean deleteAfter) {
        try {
            sendStream(name, file.length(), () -> new FileInputStream(file));
        } finally {
            if (deleteAfter) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            }
        }
    }

    private interface StreamOpener { InputStream open() throws Exception; }

    private void sendStream(String name, long size, StreamOpener opener) {
        String id = newId();
        awaitingDone.put(id, name);
        CountDownLatch latch = new CountDownLatch(1);
        haveLatch.put(id, latch);
        if (!sender.sendText("{\"t\":\"file-begin\",\"id\":\"" + id
                + "\",\"name\":\"" + Json.esc(name) + "\",\"size\":" + Math.max(0, size) + "}")) {
            awaitingDone.remove(id);
            haveLatch.remove(id);
            status("Chưa kết nối — không gửi được file " + name);
            return;
        }
        // Chờ máy kia báo phần đã nhận dở (file-have) để gửi nối tiếp.
        long offset = 0;
        try {
            if (latch.await(900, TimeUnit.MILLISECONDS)) {
                Long have = haveById.get(id);
                if (have != null && have > 0 && (size <= 0 || have < size)) offset = have;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            haveLatch.remove(id);
            haveById.remove(id);
        }
        if (offset > 0) {
            status("Gửi nối tiếp " + name + " từ " + human(offset)
                    + " / " + human(size) + "…");
            sender.sendText("{\"t\":\"file-begin\",\"id\":\"" + id
                    + "\",\"name\":\"" + Json.esc(name) + "\",\"size\":"
                    + Math.max(0, size) + ",\"offset\":" + offset + "}");
        }
        long sent = offset;
        int lastPct = -1;
        try (InputStream in = opener.open()) {
            skipFully(in, offset);
            // Đọc thẳng vào mảng tin và tái dùng: sendBinary đồng bộ
            // (mã hóa/copy vào khung WebSocket) nên an toàn, khỏi cấp
            // phát + copy 256KB cho mỗi chunk file lớn.
            byte[] msg = new byte[1 + 8 + CHUNK];
            msg[0] = 0x02;
            System.arraycopy(id.getBytes(StandardCharsets.US_ASCII), 0, msg, 1, 8);
            int n;
            while ((n = readFullyAt(in, msg, 9, CHUNK)) > 0) {
                byte[] outMsg = n == CHUNK ? msg
                        : java.util.Arrays.copyOf(msg, 9 + n);
                if (!sender.sendBinary(outMsg)) throw new IllegalStateException("mất kết nối");
                sent += n;
                if (size > 0) {
                    int pct = (int) (sent * 100 / size);
                    if (pct != lastPct) {
                        lastPct = pct;
                        status("Đang gửi " + name + "… " + pct + "%");
                    }
                } else if (sent / (4 * 1024 * 1024) != lastPct) {
                    lastPct = (int) (sent / (4 * 1024 * 1024));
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

    private static int readFullyAt(InputStream in, byte[] buf,
                                   int start, int len) throws Exception {
        int off = 0;
        while (off < len) {
            int n = in.read(buf, start + off, len - off);
            if (n < 0) break;
            off += n;
        }
        return off;
    }

    private static void skipFully(InputStream in, long bytes) throws Exception {
        long left = bytes;
        while (left > 0) {
            long skipped = in.skip(left);
            if (skipped <= 0) {
                if (in.read() < 0) break;
                skipped = 1;
            }
            left -= skipped;
        }
    }

    // ---------- receiving ----------

    /** File nhận dở giữ bền trong bộ nhớ app để gửi nối tiếp lần sau. */
    private File partialFile(String name, long size) {
        File dir = new File(ctx.getFilesDir(), "dkx-partial");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return new File(dir, sanitize(name) + "__" + size + ".part");
    }

    /** Returns true if the text message belonged to file transfer. */
    boolean handleText(String json) {
        String t = Json.type(json);
        if (t == null) return false;
        switch (t) {
            case "file-begin": {
                String id = Json.str(json, "id");
                if (id == null) return true;
                String name = sanitize(Json.str(json, "name"));
                long size = (long) Json.num(json, "size", 0);
                if (size < 0 || size > 4L * 1024 * 1024 * 1024) {
                    sender.sendText(doneJson(id, false));
                    status("Từ chối nhận " + name + ": dung lượng khai báo bất thường");
                    return true;
                }
                long offset = (long) Json.num(json, "offset", 0);
                Receiving existing = receiving.get(id);
                if (existing != null && offset > 0) {
                    // Gửi nối tiếp: giữ phần đã có, nhận tiếp từ offset.
                    existing.expectingResume = false;
                    status("Nhận nối tiếp " + name + " từ " + human(existing.got)
                            + " / " + human(size) + "…");
                    return true;
                }
                Receiving old = receiving.remove(id);
                if (old != null && old.out != null) {
                    try { old.out.close(); } catch (Exception ignored) { }
                }
                Receiving r = new Receiving();
                r.name = name;
                r.size = size;
                try {
                    r.tmp = partialFile(name, size);
                    long have = r.tmp.exists() ? r.tmp.length() : 0;
                    if (have > 0 && size > 0 && have < size && offset == 0) {
                        // Đã nhận dở lần trước: báo file-have, chờ gửi tiếp.
                        r.got = have;
                        r.out = new BufferedOutputStream(new FileOutputStream(r.tmp, true), CHUNK);
                        r.expectingResume = true;
                        receiving.put(id, r);
                        sender.sendText("{\"t\":\"file-have\",\"id\":\"" + id
                                + "\",\"have\":" + have + "}");
                        status("Đã có sẵn " + human(have) + " của " + name
                                + " — chờ máy kia gửi nối tiếp…");
                    } else {
                        if (have >= size && size > 0) {
                            // Phần dở cũ không khớp dung lượng: bỏ, nhận lại từ đầu.
                            //noinspection ResultOfMethodCallIgnored
                            r.tmp.delete();
                        }
                        r.got = 0;
                        r.out = new BufferedOutputStream(new FileOutputStream(r.tmp, false), CHUNK);
                        receiving.put(id, r);
                        status("Đang nhận " + r.name + " (" + human(r.size) + ")…");
                    }
                } catch (Exception e) {
                    sender.sendText(doneJson(id, false));
                    status("Không nhận được " + r.name + ": " + e.getMessage());
                }
                return true;
            }
            case "file-have": {
                String id = Json.str(json, "id");
                if (id != null) {
                    haveById.put(id, (long) Json.num(json, "have", 0));
                    CountDownLatch latch = haveLatch.get(id);
                    if (latch != null) latch.countDown();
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
                    if (r.size > 0 && r.got < r.size) {
                        // Chưa đủ: giữ phần dở để lần sau gửi nối tiếp.
                        sender.sendText("{\"t\":\"file-have\",\"id\":\"" + id
                                + "\",\"have\":" + r.got + "}");
                        status("Nhận chưa đủ " + r.name + " (" + human(r.got)
                                + " / " + human(r.size)
                                + ") — đã giữ phần dở, gửi lại sẽ nối tiếp");
                    } else {
                        where = saveToDownloads(r.tmp, r.name);
                        ok = true;
                        //noinspection ResultOfMethodCallIgnored
                        r.tmp.delete();
                    }
                } catch (Exception e) {
                    status("Lưu file " + r.name + " thất bại: " + e.getMessage());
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
                    // Giữ phần đã nhận để lần gửi sau nối tiếp.
                    status("Máy kia đã hủy gửi " + r.name
                            + " — đã giữ phần nhận dở để nối tiếp");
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
            if (r.expectingResume) {
                // Máy gửi cũ không nối tiếp, gửi lại từ đầu: xóa phần dở.
                r.expectingResume = false;
                r.out.close();
                r.out = new BufferedOutputStream(new FileOutputStream(r.tmp, false), CHUNK);
                r.got = 0;
            }
            if (r.size > 0 && r.got + (data.length - 9) > r.size) {
                throw new IllegalStateException("dữ liệu vượt dung lượng khai báo");
            }
            r.out.write(data, 9, data.length - 9);
            r.got += data.length - 9;
            if (r.size > 0) {
                int pct = (int) (r.got * 100 / r.size);
                if (pct != r.lastPct) { // khỏi cập nhật giao diện mỗi chunk
                    r.lastPct = pct;
                    status("Đang nhận " + r.name + "… " + pct + "%");
                }
            }
        } catch (Exception e) {
            receiving.remove(id);
            try { r.out.close(); } catch (Exception ignored) { }
            sender.sendText(doneJson(id, false));
            status("Nhận file " + r.name + " thất bại: " + e.getMessage());
        }
    }

    /** Hủy hẳn (service/activity đóng): dừng cả luồng gửi, khỏi rò thread. */
    void shutdown() {
        cancelAll();
        sendExec.shutdownNow();
        haveLatch.clear();
        haveById.clear();
    }

    /** Peer left / disconnect: đóng luồng, GIỮ file nhận dở để nối tiếp. */
    void cancelAll() {
        for (Receiving r : receiving.values()) {
            try { r.out.close(); } catch (Exception ignored) { }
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
        byte[] buf = new byte[256 * 1024];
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
        String s = name.replace('\\', '_').replace('/', '_')
                .replaceAll("[\\u0000-\\u001F\\u007F]", "_").trim();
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
