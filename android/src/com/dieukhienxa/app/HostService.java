package com.dieukhienxa.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.Manifest;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.net.Uri;
import android.content.SharedPreferences;
import android.os.Looper;
import android.os.PowerManager;
import android.util.DisplayMetrics;
import android.widget.Toast;
import android.view.WindowManager;

import android.os.Environment;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.nio.ByteBuffer;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;

/**
 * Host mode: captures the screen (MediaProjection + VirtualDisplay +
 * ImageReader), sends JPEG frames over WebSocket, executes incoming
 * control commands through the accessibility service.
 */
public class HostService extends Service {

    public static final String SERVER_HOST = "dieu-khien-xa.nguyenhailinh140101.workers.dev";

    // Set by MainActivity before starting the service.
    public static volatile String code;
    public static volatile String pass;
    public static volatile int projectionResultCode;
    public static volatile Intent projectionData;

    // Status read by MainActivity.
    public static volatile boolean running;
    public static volatile boolean peerOn;
    public static volatile String status = "";
    public static volatile String fileStatus = "";
    // Đợt 1 (v6): hỏi chấp nhận + chat, MainActivity đọc/hiển thị.
    public static volatile boolean pendingAccept;
    public static volatile String chatLog = "";
    // Đợt 4 (v9): nhiều người xem, link mời một lần, lịch sử kết nối.
    // MainActivity đọc các trường này (seq tăng mỗi lần có kết quả mới
    // để hiện hộp thoại đúng một lần).
    public static volatile int viewers;
    public static volatile String inviteLink = "";
    public static volatile String inviteExpText = "";
    public static volatile int inviteSeq;
    public static volatile String historyText = "";
    public static volatile int historySeq;
    private static volatile HostService instance;

    /** MainActivity: chấp nhận/từ chối viewer đang chờ. */
    public static void answerAccept(boolean accept) {
        HostService h = instance;
        if (h != null) h.resolveAccept(accept);
    }

    /** MainActivity: gửi tin nhắn chat sang máy kia khi đang chia sẻ. */
    public static void sendChat(String text) {
        HostService h = instance;
        if (h == null || text == null || text.trim().isEmpty()) return;
        String s = text.trim();
        appendChat("Tôi: " + s);
        h.sendJson("{\"t\":\"chat\",\"s\":\"" + Json.esc(s) + "\"}");
    }

    static synchronized void appendChat(String line) {
        String log = chatLog.isEmpty() ? line : chatLog + "\n" + line;
        if (log.length() > 4000) log = log.substring(log.length() - 4000);
        chatLog = log;
    }

    /**
     * MainActivity: xin máy chủ cấp link hỗ trợ một lần (v9).
     * Tin {"t":"invite"} phải đi dạng thường để máy chủ chặn lại,
     * kể cả khi mã hóa đầu-cuối đang bật.
     */
    public static void requestInvite() {
        HostService h = instance;
        if (h == null || h.ws == null || !h.ws.isOpen()) {
            status = "Chưa kết nối máy chủ — chưa tạo được link mời";
            return;
        }
        status = "Đang tạo link hỗ trợ một lần…";
        h.ws.sendPlainText("{\"t\":\"invite\"}");
    }

    /** MainActivity: xin lịch sử kết nối của mã này (v9, tin dạng thường). */
    public static void requestHistory() {
        HostService h = instance;
        if (h == null || h.ws == null || !h.ws.isOpen()) {
            status = "Chưa kết nối máy chủ — chưa xem được lịch sử";
            return;
        }
        status = "Đang tải lịch sử kết nối…";
        h.ws.sendPlainText("{\"t\":\"history\"}");
    }

    /** Called from MainActivity (SAF picker) while hosting. */
    public static void sendFile(Uri uri) {
        HostService h = instance;
        if (h != null && h.fileTransfer != null) h.fileTransfer.sendFile(uri);
        else fileStatus = "Chưa chia sẻ màn hình — không gửi được file";
    }

    /** Called from MainActivity (SAF tree picker) while hosting. */
    public static void sendFolder(Uri treeUri) {
        HostService h = instance;
        if (h != null && h.fileTransfer != null) h.fileTransfer.sendFolder(treeUri);
        else fileStatus = "Chưa chia sẻ màn hình — không gửi được thư mục";
    }

    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private HandlerThread captureThread;
    private Handler captureHandler;
    private WsClient ws;
    private Thread wsThread;
    private PowerManager.WakeLock wakeLock;

    private FileTransfer fileTransfer;
    private ClipboardSync clipboardSync;
    // Đợt 1 (v6)
    public static volatile boolean peerApproved;
    private volatile boolean viewOnly;
    private volatile boolean blankOn;
    private volatile int qualityMaxW = 1280;
    private volatile int qualityJpeg = 60;
    private volatile long qualityGapMs = 83;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private AudioRecord audioRecord;
    private Thread audioThread;
    private volatile boolean audioOn;
    // Đợt 2 (v7): phát tiếng micro máy kia gửi sang (0x04) ra loa.
    private AudioTrack micTrack;
    private Thread micThread;
    private volatile boolean micPlaying;
    private final BlockingQueue<byte[]> micQueue = new ArrayBlockingQueue<>(12);

    private int screenW, screenH, densityDpi;
    private volatile boolean stopping;
    private long lastFrameAt;
    private long lastSentFrameAt;
    private int lastFrameHash;
    private boolean wakeLockActive;

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && "stop".equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null && "accept".equals(intent.getAction())) {
            if (!running) { stopSelf(); return START_NOT_STICKY; }
            resolveAccept(true);
            return START_STICKY;
        }
        if (intent != null && "reject".equals(intent.getAction())) {
            if (!running) { stopSelf(); return START_NOT_STICKY; }
            resolveAccept(false);
            return START_STICKY;
        }
        if (running) return START_STICKY;
        stopping = false;
        instance = this;
        fileStatus = "";
        fileTransfer = new FileTransfer(this, new FileTransfer.Sender() {
            @Override public boolean sendText(String json) {
                WsClient c = ws;
                if (c == null || !c.isOpen()) return false;
                c.sendText(json);
                return true;
            }
            @Override public boolean sendBinary(byte[] data) {
                WsClient c = ws;
                if (c == null || !c.isOpen()) return false;
                c.sendBinary(data);
                return true;
            }
        }, s -> fileStatus = s);
        startForegroundWithNotification();
        running = true;
        peerOn = false;
        peerApproved = false;
        pendingAccept = false;
        viewers = 0;
        inviteLink = "";
        inviteExpText = "";
        viewOnly = false;
        blankOn = false;
        chatLog = "";
        clipboardSync = new ClipboardSync(this, new ClipboardSync.Sender() {
            @Override public boolean connected() { return peerOn && peerApproved; }
            @Override public void sendText(String json) { sendJson(json); }
        });
        clipboardSync.start();
        status = "Đang kết nối máy chủ…";
        updateWakeLock(false);
        try {
            setupCapture();
        } catch (Exception e) {
            status = "Lỗi chia sẻ màn hình: " + e.getMessage();
            stopSelf();
            return START_NOT_STICKY;
        }
        connectWs();
        return START_STICKY;
    }

    private Notification buildNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(
                    "host", "Điều Khiển Xa", NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, HostService.class).setAction("stop");
        PendingIntent stopPi = PendingIntent.getService(this, 1, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, "host")
                : new Notification.Builder(this);
        String state = pendingAccept ? "Có máy đang xin kết nối — chờ bạn chấp nhận"
                : peerOn ? "Đang có " + Math.max(1, viewers) + " người xem"
                : "Đang chờ kết nối";
        b.setContentTitle("Điều Khiển Xa đang chia sẻ màn hình")
                .setContentText("Mã " + code + " — " + state
                        + ". Chạy nền kể cả khi đóng app/tắt màn hình; bấm Dừng để tắt")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentIntent(pi)
                .setOngoing(true);
        if (pendingAccept) {
            Intent acc = new Intent(this, HostService.class).setAction("accept");
            PendingIntent accPi = PendingIntent.getService(this, 2, acc,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Intent rej = new Intent(this, HostService.class).setAction("reject");
            PendingIntent rejPi = PendingIntent.getService(this, 3, rej,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            b.addAction(new Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(
                            this, android.R.drawable.ic_menu_add),
                    "Chấp nhận", accPi).build());
            b.addAction(new Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(
                            this, android.R.drawable.ic_menu_close_clear_cancel),
                    "Từ chối", rejPi).build());
        }
        b.addAction(new Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(
                        this, android.R.drawable.ic_menu_close_clear_cancel),
                "Dừng", stopPi).build());
        return b.build();
    }

    private void startForegroundWithNotification() {
        Notification n = buildNotification();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(1, n);
        }
    }

    private void refreshNotification() {
        try {
            NotificationManager nm = (NotificationManager)
                    getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && running) nm.notify(1, buildNotification());
        } catch (Exception ignored) { }
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // Đóng app khỏi danh sách gần đây: vẫn chạy nền chờ/điều khiển,
        // chỉ dừng khi người dùng bấm Dừng trên thông báo hoặc trong app.
        super.onTaskRemoved(rootIntent);
    }

    /**
     * Có người điều khiển: giữ CPU để hình/phím không khựng khi tắt màn
     * hình. Chưa có người: chỉ giữ từng đợt 60 giây cho kết nối chờ/nối
     * lại, tránh wakelock vô hạn hao pin cả ngày (foreground service vẫn
     * giữ tiến trình + thông báo thường trực).
     */
    private synchronized void updateWakeLock(boolean active) {
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager)
                        getSystemService(Context.POWER_SERVICE);
                if (pm == null) return;
                wakeLock = pm.newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK, "dkx:host");
                wakeLock.setReferenceCounted(false);
            }
            if (active == wakeLockActive && wakeLock.isHeld()) return;
            if (wakeLock.isHeld()) wakeLock.release();
            wakeLockActive = active;
            if (active) wakeLock.acquire();
            else wakeLock.acquire(60_000);
        } catch (Exception ignored) { }
    }

    private void setupCapture() {
        WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        screenW = dm.widthPixels;
        screenH = dm.heightPixels;
        densityDpi = dm.densityDpi;

        MediaProjectionManager mpm =
                (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(projectionResultCode, projectionData);
        if (projection == null) throw new IllegalStateException("Không lấy được quyền màn hình");

        captureThread = new HandlerThread("dkx-capture");
        captureThread.start();
        captureHandler = new Handler(captureThread.getLooper());

        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() {
                if (!stopping) {
                    status = "Chia sẻ màn hình đã bị dừng";
                    stopSelf();
                }
            }
        }, captureHandler);

        imageReader = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 2);
        virtualDisplay = projection.createVirtualDisplay(
                "DieuKhienXa", screenW, screenH, densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.getSurface(), null, captureHandler);
        imageReader.setOnImageAvailableListener(reader -> onFrame(), captureHandler);
    }

    private void onFrame() {
        Image image = null;
        try {
            image = imageReader.acquireLatestImage();
            if (image == null) return;
            long now = System.currentTimeMillis();
            if (!peerOn || !peerApproved || blankOn || ws == null || !ws.isOpen()) return;
            if (now - lastFrameAt < qualityGapMs) return;
            lastFrameAt = now;

            int frameW = image.getWidth(), frameH = image.getHeight();
            if (frameW > 0 && frameH > 0
                    && (frameW != screenW || frameH != screenH)) {
                // Xoay màn hình/đổi kích thước: cập nhật kích thước thật
                // để tọa độ chạm không lệch, báo lại cho phía xem.
                screenW = frameW;
                screenH = frameH;
                lastFrameHash = 0;
                if (peerApproved) sendInfo();
            }
            Image.Plane plane = image.getPlanes()[0];
            ByteBuffer buffer = plane.getBuffer();
            int pixelStride = plane.getPixelStride();
            int rowStride = plane.getRowStride();
            int rowPadding = rowStride - pixelStride * frameW;
            Bitmap bitmap = Bitmap.createBitmap(
                    frameW + rowPadding / pixelStride, frameH, Bitmap.Config.ARGB_8888);
            bitmap.copyPixelsFromBuffer(buffer);
            if (rowPadding > 0) {
                Bitmap cropped = Bitmap.createBitmap(bitmap, 0, 0, frameW, frameH);
                bitmap.recycle();
                bitmap = cropped;
            }
            // Màn hình tĩnh: lấy mẫu 16x16 điểm, giống khung trước thì
            // bỏ qua nén/gửi (đỡ CPU + mạng + pin), chỉ gửi lại mỗi
            // 4 giây làm nhịp sống để phía xem biết vẫn còn hình.
            int hash = sampleHash(bitmap);
            if (hash == lastFrameHash && now - lastSentFrameAt < 4000) {
                bitmap.recycle();
                return;
            }
            lastFrameHash = hash;
            if (bitmap.getWidth() > qualityMaxW) {
                int w = qualityMaxW;
                int h = Math.max(1, bitmap.getHeight() * w / bitmap.getWidth());
                Bitmap scaled = Bitmap.createScaledBitmap(bitmap, w, h, true);
                bitmap.recycle();
                bitmap = scaled;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            bitmap.compress(Bitmap.CompressFormat.JPEG, qualityJpeg, out);
            bitmap.recycle();
            byte[] jpeg = out.toByteArray();
            byte[] msg = new byte[jpeg.length + 1];
            msg[0] = 0x01;
            System.arraycopy(jpeg, 0, msg, 1, jpeg.length);
            ws.sendBinary(msg);
            lastSentFrameAt = now;
        } catch (Exception ignored) {
        } finally {
            if (image != null) image.close();
        }
    }

    private static int sampleHash(Bitmap bmp) {
        int w = bmp.getWidth(), h = bmp.getHeight();
        int hash = w * 31 + h;
        for (int gy = 0; gy < 16; gy++) {
            int y = Math.min(h - 1, (gy * h) / 16);
            for (int gx = 0; gx < 16; gx++) {
                int x = Math.min(w - 1, (gx * w) / 16);
                hash = hash * 31 + bmp.getPixel(x, y);
            }
        }
        return hash;
    }

    private void connectWs() {
        wsThread = new Thread(() -> {
            int backoff = 500;
            while (!stopping) {
                String path = "/ws?role=host&code=" + code + "&pass=" + pass;
                ws = new WsClient(SERVER_HOST, path, new WsClient.Listener() {
                    @Override public void onOpen() {
                        status = "Đang chờ máy khác kết nối (mã " + code + ")";
                        refreshNotification();
                    }
                    @Override public void onText(String text) { handleCommand(text); }
                    @Override public void onBinary(byte[] data) {
                        if (!peerApproved || data.length == 0) return;
                        if (data[0] == 0x02 && fileTransfer != null) {
                            fileTransfer.handleChunk(data);
                        } else if (data[0] == 0x04) {
                            queueMicAudio(data);
                        }
                    }
                    @Override public void onClosed(String reason) {
                        peerOn = false;
                        peerApproved = false;
                        pendingAccept = false;
                        viewers = 0;
                        stopAudio();
                        stopMicPlayback();
                        if (fileTransfer != null) fileTransfer.cancelAll();
                        updateWakeLock(false);
                    if (!stopping) status = reason + " — đang kết nối lại…";
                    }
                });
                ws.setEncryption(code, pass);
                try {
                    ws.connect(); // blocks until closed
                    backoff = 500;
                } catch (Exception e) {
                    if (!stopping) status = "Không kết nối được: " + e.getMessage();
                }
                if (stopping) break;
                refreshNotification();
                try { Thread.sleep(backoff); } catch (InterruptedException e) { break; }
                backoff = Math.min(30000, Math.max(1000, backoff * 2));
            }
        }, "dkx-host-ws");
        wsThread.setDaemon(true);
        wsThread.start();
    }

    private void sendJson(String json) {
        WsClient c = ws;
        if (c != null && c.isOpen()) c.sendText(json);
    }

    private void sendInfo() {
        sendJson("{\"t\":\"info\",\"w\":" + screenW + ",\"h\":" + screenH
                + ",\"name\":\"" + Json.esc(Build.MODEL)
                + "\",\"kind\":\"phone\",\"audio\":" + audioCapable()
                + ",\"screens\":1,\"enc\":true}");
    }

    private boolean askAcceptEnabled() {
        try {
            SharedPreferences sp = getSharedPreferences("dieukhienxa", MODE_PRIVATE);
            return sp.getBoolean("ask_accept", false);
        } catch (Exception e) {
            return false;
        }
    }

    private synchronized void resolveAccept(boolean accept) {
        if (!pendingAccept) return;
        pendingAccept = false;
        if (accept) {
            peerApproved = true;
            updateWakeLock(true);
            lastFrameHash = 0;
            status = "Máy khác đang điều khiển điện thoại này ("
                    + Math.max(1, viewers) + " người xem)";
            sendJson("{\"t\":\"accepted\"}");
            sendInfo();
        } else {
            peerApproved = false;
            status = "Đã từ chối máy xin kết nối — đang chờ kết nối (mã " + code + ")";
            sendJson("{\"t\":\"rejected\"}");
        }
        refreshNotification();
    }

    private static String formatTime(long epochMs) {
        return new SimpleDateFormat("HH:mm:ss dd/MM/yyyy", Locale.US)
                .format(new Date(epochMs));
    }

    /** Tên sự kiện lịch sử (v9) -> tiếng Việt; tên lạ giữ nguyên để không mất tin. */
    private static String historyEventVi(String ev) {
        if (ev == null) return "Sự kiện";
        String e = ev.toLowerCase(Locale.US);
        if (e.contains("host") && (e.contains("join") || e.contains("on")
                || e.contains("connect"))) return "Máy này bắt đầu chia sẻ";
        if (e.contains("host")) return "Máy này ngừng chia sẻ";
        if (e.contains("viewer") && (e.contains("leave") || e.contains("off")
                || e.contains("disconnect") || e.contains("out"))) {
            return "Người xem rời đi";
        }
        if (e.contains("viewer")) return "Người xem vào";
        if (e.contains("invite") && (e.contains("use") || e.contains("used")
                || e.contains("redeem"))) return "Link mời đã được dùng";
        if (e.contains("invite")) return "Đã tạo link mời một lần";
        if (e.contains("pass") || e.contains("auth") || e.contains("fail")
                || e.contains("wrong") || e.contains("reject")) {
            return "Thử kết nối sai mật khẩu";
        }
        return ev;
    }

    /** history-result (v9) -> danh sách chữ cho hộp thoại, mới nhất trước. */
    private static String formatHistory(String json) {
        try {
            JSONObject o = new JSONObject(json);
            JSONArray items = o.optJSONArray("items");
            if (items == null || items.length() == 0) {
                return "Chưa có sự kiện nào cho mã này.";
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < items.length(); i++) {
                JSONObject it = items.getJSONObject(i);
                long ts = it.optLong("ts", 0);
                if (sb.length() > 0) sb.append("\n");
                sb.append(ts > 0 ? formatTime(ts) : "(không rõ giờ)")
                        .append(" — ")
                        .append(historyEventVi(it.optString("ev", "")));
                String via = it.optString("via", "");
                if ("invite".equals(via)) sb.append(" (qua link mời)");
                else if ("direct".equals(via)) sb.append(" (trực tiếp)");
                if (it.has("viewers")) {
                    sb.append(" • ").append(it.optInt("viewers", 0))
                            .append(" người xem");
                }
            }
            return sb.toString();
        } catch (Exception e) {
            return "Không đọc được lịch sử kết nối máy chủ trả về.";
        }
    }

    private void systemChat(String text) {
        sendJson("{\"t\":\"chat\",\"s\":\"[Hệ thống] " + Json.esc(text) + "\"}");
    }

    private void handleCommand(String json) {
        String t = Json.str(json, "t");
        if (t == null) return;
        switch (t) {
            case "peer": {
                // v9: peer on:true gửi mỗi khi một viewer vào (kèm
                // viewers + via direct|invite); peer on:false chỉ khi
                // viewer cuối cùng rời, nên không đặt lại mã hóa giữa phiên.
                boolean on = Json.bool(json, "on");
                String via = Json.str(json, "via");
                if (on) {
                    peerOn = true;
                    viewers = Math.max(1, (int) Json.num(json, "viewers", 1));
                    String viaText = "invite".equals(via)
                            ? "qua link mời một lần" : "trực tiếp (mã + mật khẩu)";
                    if (peerApproved) {
                        // Người xem thêm vào giữa phiên: không hỏi lại,
                        // gửi info để người mới nhận hình/vai trò.
                        status = "Có thêm người vào xem " + viaText
                                + " — đang có " + viewers + " người xem";
                        mainHandler.post(() -> Toast.makeText(this,
                                "👀 Có người vào xem " + viaText + " ("
                                        + viewers + " người xem)",
                                Toast.LENGTH_LONG).show());
                        sendInfo();
                    } else if (pendingAccept) {
                        status = "Có máy xin kết nối " + viaText + " ("
                                + viewers + " người đang chờ) — "
                                + "bấm Chấp nhận hoặc Từ chối";
                        sendJson("{\"t\":\"wait-accept\"}");
                    } else if (askAcceptEnabled()) {
                        peerApproved = false;
                        pendingAccept = true;
                        status = "Có máy xin kết nối " + viaText
                                + " — bấm Chấp nhận hoặc Từ chối";
                        sendJson("{\"t\":\"wait-accept\"}");
                        mainHandler.post(() -> Toast.makeText(this,
                                "Có máy xin điều khiển điện thoại này " + viaText
                                        + " — mở app hoặc thông báo để "
                                        + "Chấp nhận/Từ chối",
                                Toast.LENGTH_LONG).show());
                    } else {
                        peerApproved = true;
                        status = "Máy khác đang điều khiển điện thoại này ("
                                + viewers + " người xem, vào " + viaText + ")";
                        mainHandler.post(() -> Toast.makeText(this,
                                "👀 Có người vào xem " + viaText + " ("
                                        + viewers + " người xem)",
                                Toast.LENGTH_LONG).show());
                        sendInfo();
                    }
                } else {
                    peerOn = false;
                    viewers = 0;
                    peerApproved = false;
                    pendingAccept = false;
                    viewOnly = false;
                    if (ws != null) ws.resetEncryption();
                    if (blankOn) {
                        blankOn = false;
                        ControlAccessibilityService svc = ControlAccessibilityService.get();
                        if (svc != null) svc.hideBlankOverlay();
                    }
                    status = "Đang chờ máy khác kết nối (mã " + code + ")";
                    stopAudio();
                    stopMicPlayback();
                    if (fileTransfer != null) fileTransfer.cancelAll();
                }
                updateWakeLock(peerApproved);
                if (peerApproved) lastFrameHash = 0;
                refreshNotification();
                break;
            }
            case "invite-link": {
                // Máy chủ cấp link hỗ trợ một lần (v9); MainActivity
                // hiện hộp thoại kèm nút sao chép/chia sẻ khi seq đổi.
                String url = Json.str(json, "url");
                String token = Json.str(json, "token");
                long exp = (long) Json.num(json, "exp", 0);
                inviteLink = url != null ? url
                        : "https://" + SERVER_HOST + "/#invite=" + token;
                inviteExpText = exp > 0
                        ? "Hết hạn lúc " + formatTime(exp)
                                + " (dùng một lần, trong 30 phút)"
                        : "Dùng một lần, trong 30 phút";
                inviteSeq++;
                status = "Đã tạo link hỗ trợ một lần — gửi cho người cần hỗ trợ";
                mainHandler.post(() -> Toast.makeText(this,
                        "🔗 Đã tạo link hỗ trợ một lần — mở app để sao chép/chia sẻ",
                        Toast.LENGTH_LONG).show());
                break;
            }
            case "history-result":
                historyText = formatHistory(json);
                historySeq++;
                status = peerOn
                        ? "Đang có " + Math.max(1, viewers) + " người xem"
                        : "Đang chờ máy khác kết nối (mã " + code + ")";
                break;
            case "audio":
                if (!peerApproved) break;
                if (Json.bool(json, "on")) startAudio();
                else stopAudio();
                break;
            case "mic":
                if (!peerApproved) break;
                if (Json.bool(json, "on")) {
                    status = "Máy kia đang bật micro nói sang điện thoại này";
                    mainHandler.post(() -> Toast.makeText(this,
                            "🎤 Máy kia đang nói sang điện thoại này",
                            Toast.LENGTH_LONG).show());
                } else {
                    status = "Máy khác đang điều khiển điện thoại này";
                    stopMicPlayback();
                }
                break;
            case "screen":
                // Điện thoại chỉ một màn hình, bỏ qua yêu cầu chọn màn hình.
                break;
            case "clip": {
                if (!peerApproved) break;
                String clip = Json.str(json, "s");
                if (clip != null && clipboardSync != null) clipboardSync.receive(clip);
                break;
            }
            case "quality": {
                String q = Json.str(json, "q");
                if ("smooth".equals(q)) {
                    qualityMaxW = 960; qualityJpeg = 45; qualityGapMs = 67;
                } else if ("sharp".equals(q)) {
                    qualityMaxW = 1920; qualityJpeg = 75; qualityGapMs = 125;
                } else {
                    qualityMaxW = 1280; qualityJpeg = 60; qualityGapMs = 83;
                }
                lastFrameHash = 0; // đổi chất lượng: gửi ngay khung mới
                break;
            }
            case "ping2": {
                long ts = (long) Json.num(json, "ts", 0);
                sendJson("{\"t\":\"pong2\",\"ts\":" + ts + "}");
                break;
            }
            case "viewonly":
                viewOnly = Json.bool(json, "on");
                status = viewOnly
                        ? "Máy kia đang chỉ xem (điều khiển đã khóa)"
                        : "Máy khác đang điều khiển điện thoại này";
                break;
            case "lockinput":
                // Android không cho app thường khóa cảm ứng/phím của máy.
                if (Json.bool(json, "on")) {
                    systemChat("Điện thoại Android không khóa được cảm ứng/phím "
                            + "tại máy (hệ điều hành không cho phép). "
                            + "Muốn chặn điều khiển từ xa, dùng chế độ Chỉ xem.");
                }
                break;
            case "blank": {
                blankOn = Json.bool(json, "on");
                ControlAccessibilityService svc = ControlAccessibilityService.get();
                if (blankOn) {
                    if (svc != null) {
                        svc.showBlankOverlay();
                        systemChat("Màn hình điện thoại đã phủ đen. Hình gửi sang "
                                + "tạm dừng (Android chụp cả lớp phủ đen nên không "
                                + "vừa đen tại máy vừa xem trực tiếp được); "
                                + "tắt Màn hình đen để xem tiếp.");
                    } else {
                        blankOn = false;
                        systemChat("Chưa bật quyền trợ năng nên không phủ đen "
                                + "màn hình điện thoại được.");
                    }
                } else if (svc != null) {
                    svc.hideBlankOverlay();
                }
                break;
            }
            case "sys": {
                String a = Json.str(json, "a");
                if ("lock".equals(a)) {
                    ControlAccessibilityService svc = ControlAccessibilityService.get();
                    boolean ok = svc != null && svc.lockScreen();
                    systemChat(ok ? "Đã khóa màn hình điện thoại."
                            : "Không khóa được màn hình (cần Android 9+ "
                                    + "và quyền trợ năng đã bật).");
                } else if ("restart".equals(a) || "shutdown".equals(a)
                        || "wake".equals(a)) {
                    systemChat("Android không cho app khởi động lại/tắt/đánh thức "
                            + "điện thoại từ xa.");
                }
                break;
            }
            case "chat": {
                String msg = Json.str(json, "s");
                if (msg != null && !msg.isEmpty()) {
                    appendChat("Máy kia: " + msg);
                    final String shown = msg;
                    mainHandler.post(() -> Toast.makeText(this,
                            "💬 " + shown, Toast.LENGTH_LONG).show());
                    status = "💬 Máy kia: " + msg;
                }
                break;
            }
            case "ls":
                if (peerApproved && !viewOnly) sendLsResult(Json.str(json, "path"));
                break;
            case "getfile":
                if (peerApproved && !viewOnly) sendRemoteFile(Json.str(json, "path"));
                break;
            case "file-begin":
            case "file-end":
            case "file-cancel":
            case "file-done":
            case "file-have":
                if (peerApproved && fileTransfer != null) fileTransfer.handleText(json);
                break;
            case "err": {
                String m = Json.str(json, "m");
                status = "Lỗi: " + (m == null ? "máy chủ từ chối" : m);
                break;
            }
            case "pong":
                break;
            default:
                if (peerApproved && !viewOnly) executeControl(t, json);
                break;
        }
    }

    // ---------- Quản lý file từ xa (v8) ----------
    // Vùng cho phép duyệt/tải: bộ nhớ trong, Downloads công cộng, thư mục app.
    // Đường dẫn ngoài vùng (kể cả .. thoát ra) đều bị chặn theo canonical path.
    private List<File> allowedRoots() {
        List<File> roots = new ArrayList<>();
        try {
            File dl = Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS);
            if (dl != null) roots.add(dl);
        } catch (Exception ignored) { }
        try {
            File ext = Environment.getExternalStorageDirectory();
            if (ext != null) roots.add(ext);
        } catch (Exception ignored) { }
        try {
            File appExt = getExternalFilesDir(null);
            if (appExt != null) roots.add(appExt);
        } catch (Exception ignored) { }
        roots.add(getFilesDir());
        return roots;
    }

    private File resolveAllowed(String path) {
        try {
            if (path == null || path.trim().isEmpty()) {
                File firstReadable = null;
                for (File root : allowedRoots()) {
                    if (root == null || !root.isDirectory()) continue;
                    File[] kids = root.listFiles();
                    if (kids == null) continue;
                    if (firstReadable == null) firstReadable = root;
                    if (kids.length > 0) return root.getCanonicalFile();
                }
                if (firstReadable != null) return firstReadable.getCanonicalFile();
                return getFilesDir().getCanonicalFile();
            }
            File target = new File(path).getCanonicalFile();
            for (File root : allowedRoots()) {
                if (root == null) continue;
                String rp = root.getCanonicalPath();
                String tp = target.getPath();
                if (tp.equals(rp) || tp.startsWith(rp + File.separator)) return target;
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    /** true khi thư mục cha nằm ngoài vùng cho phép (không lên nữa được). */
    private boolean isAllowedRoot(File dir) {
        try {
            File parent = dir.getCanonicalFile().getParentFile();
            if (parent == null) return true;
            String pp = parent.getCanonicalPath();
            for (File root : allowedRoots()) {
                if (root == null) continue;
                String rp = root.getCanonicalPath();
                if (pp.equals(rp) || pp.startsWith(rp + File.separator)) return false;
            }
            return true;
        } catch (Exception e) {
            return true;
        }
    }

    private void sendLsResult(String path) {
        new Thread(() -> {
            File dir = resolveAllowed(path);
            if (dir == null || !dir.isDirectory()) {
                sendJson("{\"t\":\"ls-result\",\"path\":\""
                        + Json.esc(path == null ? "" : path)
                        + "\",\"items\":[],\"err\":\""
                        + "Thư mục không tồn tại hoặc ngoài vùng cho phép\"}");
                return;
            }
            File[] children = dir.listFiles();
            StringBuilder sb = new StringBuilder();
            sb.append("{\"t\":\"ls-result\",\"path\":\"")
                    .append(Json.esc(dir.getPath()))
                    .append("\",\"root\":").append(isAllowedRoot(dir))
                    .append(",\"items\":[");
            if (children == null) {
                sb.append("],\"err\":\"Không đọc được thư mục này "
                        + "(Android chặn quyền bộ nhớ)\"}");
                sendJson(sb.toString());
                return;
            }
            Arrays.sort(children, Comparator
                    .comparing((File f) -> !f.isDirectory())
                    .thenComparing(f -> f.getName().toLowerCase()));
            boolean first = true;
            for (File f : children) {
                if (!first) sb.append(',');
                first = false;
                sb.append("{\"name\":\"").append(Json.esc(f.getName()))
                        .append("\",\"dir\":").append(f.isDirectory())
                        .append(",\"size\":")
                        .append(f.isDirectory() ? 0 : f.length())
                        .append('}');
            }
            sb.append("]}");
            sendJson(sb.toString());
        }, "dkx-ls").start();
    }

    private void sendRemoteFile(String path) {
        File f = resolveAllowed(path);
        if (f == null || !f.isFile() || fileTransfer == null) {
            systemChat("Không tải được file yêu cầu: không tồn tại "
                    + "hoặc ngoài vùng cho phép.");
            return;
        }
        fileTransfer.sendLocalFile(f);
    }

    private static float clamp01(float v) {
        if (Float.isNaN(v)) return 0f;
        return Math.max(0f, Math.min(1f, v));
    }

    private void executeControl(String t, String json) {
        ControlAccessibilityService svc = ControlAccessibilityService.get();
        if (svc == null) {
            status = "Chưa bật quyền trợ năng — chưa điều khiển được";
            return;
        }
        float x = clamp01((float) Json.num(json, "x", 0)) * Math.max(0, screenW - 1);
        float y = clamp01((float) Json.num(json, "y", 0)) * Math.max(0, screenH - 1);
        switch (t) {
            case "tap": svc.tap(x, y); break;
            case "swipe":
                svc.swipe(
                        clamp01((float) Json.num(json, "x1", 0)) * Math.max(0, screenW - 1),
                        clamp01((float) Json.num(json, "y1", 0)) * Math.max(0, screenH - 1),
                        clamp01((float) Json.num(json, "x2", 0)) * Math.max(0, screenW - 1),
                        clamp01((float) Json.num(json, "y2", 0)) * Math.max(0, screenH - 1),
                        (long) Json.num(json, "ms", 300));
                break;
            case "down": svc.down(x, y); break;
            case "move": svc.move(x, y); break;
            case "up": svc.up(x, y); break;
            case "btn": {
                String b = Json.str(json, "b");
                if (b == null) break;
                switch (b) {
                    case "back": case "home": case "recents":
                        svc.globalButton(b); break;
                    case "right": svc.longTap(screenW / 2f, screenH / 2f); break;
                    case "scrollup":
                        svc.swipe(screenW / 2f, screenH * 0.35f,
                                screenW / 2f, screenH * 0.7f, 250); break;
                    case "scrolldown":
                        svc.swipe(screenW / 2f, screenH * 0.7f,
                                screenW / 2f, screenH * 0.35f, 250); break;
                    default: break;
                }
                break;
            }
            case "key": {
                String k = Json.str(json, "k");
                if (k != null) svc.specialKey(k);
                break;
            }
            case "text": {
                String s = Json.str(json, "s");
                if (s != null && !s.isEmpty()) svc.insertText(s);
                break;
            }
            default: break;
        }
    }

    private boolean audioCapable() {
        return Build.VERSION.SDK_INT >= 29
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    private synchronized void startAudio() {
        if (audioOn || !audioCapable() || projection == null) return;
        try {
            AudioPlaybackCaptureConfiguration config =
                    new AudioPlaybackCaptureConfiguration.Builder(projection)
                            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                            .addMatchingUsage(AudioAttributes.USAGE_GAME)
                            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                            .build();
            AudioFormat format = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(16000)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build();
            int minBuf = AudioRecord.getMinBufferSize(16000,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            audioRecord = new AudioRecord.Builder()
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(Math.max(minBuf, 6400))
                    .setAudioPlaybackCaptureConfig(config)
                    .build();
            if (audioRecord.getState() != AudioRecord.STATE_INITIALIZED) {
                audioRecord.release();
                audioRecord = null;
                return;
            }
            audioRecord.startRecording();
            audioOn = true;
            audioThread = new Thread(() -> {
                byte[] buf = new byte[3200]; // 100ms of 16kHz mono PCM16
                while (audioOn && !stopping) {
                    int n = audioRecord.read(buf, 0, buf.length);
                    if (n > 0 && peerOn && ws != null && ws.isOpen()) {
                        byte[] msg = new byte[n + 1];
                        msg[0] = 0x03;
                        System.arraycopy(buf, 0, msg, 1, n);
                        ws.sendBinary(msg);
                    } else if (n < 0) {
                        break;
                    }
                }
            }, "dkx-host-audio");
            audioThread.setDaemon(true);
            audioThread.start();
        } catch (Exception e) {
            audioOn = false;
            if (audioRecord != null) {
                try { audioRecord.release(); } catch (Exception ignored) { }
                audioRecord = null;
            }
        }
    }

    private synchronized void stopAudio() {
        audioOn = false;
        if (audioRecord != null) {
            try { audioRecord.stop(); } catch (Exception ignored) { }
            try { audioRecord.release(); } catch (Exception ignored) { }
            audioRecord = null;
        }
        if (audioThread != null) {
            audioThread.interrupt();
            audioThread = null;
        }
    }

    private void queueMicAudio(byte[] data) {
        if (data.length < 2) return;
        startMicPlayback();
        byte[] pcm = new byte[data.length - 1];
        System.arraycopy(data, 1, pcm, 0, pcm.length);
        if (!micQueue.offer(pcm)) {
            micQueue.poll();
            micQueue.offer(pcm);
        }
    }

    private synchronized void startMicPlayback() {
        if (micPlaying) return;
        try {
            int minBuf = AudioTrack.getMinBufferSize(16000,
                    AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            micTrack = new AudioTrack(
                    new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build(),
                    new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(16000)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build(),
                    Math.max(minBuf, 16000),
                    AudioTrack.MODE_STREAM,
                    AudioManager.AUDIO_SESSION_ID_GENERATE);
            micQueue.clear();
            micTrack.play();
            micPlaying = true;
            micThread = new Thread(() -> {
                while (micPlaying && !stopping) {
                    try {
                        byte[] chunk = micQueue.take();
                        AudioTrack t = micTrack;
                        if (t != null) t.write(chunk, 0, chunk.length);
                    } catch (InterruptedException e) {
                        break;
                    } catch (Exception ignored) { }
                }
            }, "dkx-host-mic");
            micThread.setDaemon(true);
            micThread.start();
        } catch (Exception e) {
            micPlaying = false;
        }
    }

    private synchronized void stopMicPlayback() {
        micPlaying = false;
        if (micThread != null) {
            micThread.interrupt();
            micThread = null;
        }
        if (micTrack != null) {
            try { micTrack.stop(); } catch (Exception ignored) { }
            try { micTrack.release(); } catch (Exception ignored) { }
            micTrack = null;
        }
        micQueue.clear();
    }

    @Override
    public void onDestroy() {
        stopping = true;
        running = false;
        instance = null;
        pendingAccept = false;
        peerApproved = false;
        if (clipboardSync != null) clipboardSync.stop();
        ControlAccessibilityService svc = ControlAccessibilityService.get();
        if (svc != null) svc.hideBlankOverlay();
        stopAudio();
        stopMicPlayback();
        if (fileTransfer != null) fileTransfer.cancelAll();
        peerOn = false;
        viewers = 0;
        status = "";
        if (ws != null) ws.close();
        if (wsThread != null) wsThread.interrupt();
        try { if (virtualDisplay != null) virtualDisplay.release(); } catch (Exception ignored) { }
        try { if (imageReader != null) imageReader.close(); } catch (Exception ignored) { }
        try { if (projection != null) projection.stop(); } catch (Exception ignored) { }
        if (captureThread != null) captureThread.quitSafely();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        super.onDestroy();
    }
}
