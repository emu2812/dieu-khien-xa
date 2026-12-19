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
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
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

    /** MainActivity: đổi hồ sơ quyền xong gọi để viền màu cập nhật ngay. */
    public static void refreshProfileUi() {
        HostService h = instance;
        if (h != null) {
            h.cachedProfile = h.readProfile();
            h.updateBorderOverlay();
        }
    }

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
        if (h != null && h.hostProfile() != PROFILE_FULL) {
            fileStatus = "Hồ sơ quyền \"" + profileName(h.hostProfile())
                    + "\" đang chặn truyền file — đổi sang Toàn quyền trong mục Thêm";
        } else if (h != null && h.fileTransfer != null) h.fileTransfer.sendFile(uri);
        else fileStatus = "Chưa chia sẻ màn hình — không gửi được file";
    }

    /** Called from MainActivity (SAF tree picker) while hosting. */
    public static void sendFolder(Uri treeUri) {
        HostService h = instance;
        if (h != null && h.hostProfile() != PROFILE_FULL) {
            fileStatus = "Hồ sơ quyền \"" + profileName(h.hostProfile())
                    + "\" đang chặn truyền file — đổi sang Toàn quyền trong mục Thêm";
        } else if (h != null && h.fileTransfer != null) h.fileTransfer.sendFolder(treeUri);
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
    // Đợt 6 (v11): hồ sơ quyền host. 0=Chỉ xem, 1=Hỗ trợ, 2=Toàn quyền
    // (mặc định). MainActivity lưu SharedPreferences "host_profile";
    // đọc lại mỗi lệnh nên đổi giữa phiên có hiệu lực ngay.
    public static final int PROFILE_VIEW = 0;
    public static final int PROFILE_SUPPORT = 1;
    public static final int PROFILE_FULL = 2;
    public static final String KEY_HOST_PROFILE = "host_profile";
    private final java.util.Map<String, Long> blockNoticeAt =
            new java.util.HashMap<>();
    // Đợt 6 (v11): khung hình ô lưới 0x05. Trạng thái lưới chỉ đụng
    // từ luồng chụp (onFrame), trừ needFullFrame đặt từ luồng WS.
    private volatile boolean needFullFrame = true;
    private int[] lastCellHashes;
    private int lastGridCols, lastGridRows, lastSentW, lastSentH;
    private long lastFullFrameAt;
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
    private final BlockingQueue<byte[]> micQueue = new ArrayBlockingQueue<>(6); // ~0,6s, đỡ trễ tiếng

    // Bitmap/buffer tái dùng trên luồng chụp (10.2): trước đây mỗi khung
    // cấp phát bitmap toàn màn hình + bản cắt + bản thu nhỏ + JPEG trung
    // gian, GC chạy liên tục gây khựng hình và hao pin.
    private Bitmap captureBitmap;
    private Bitmap scaledBitmap;
    private Canvas scaledCanvas;
    private final Paint scalePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Rect srcRect = new Rect();
    private final Rect dstRect = new Rect();
    // Buffer JPEG lộ mảng trong để gửi thẳng len byte, khỏi toByteArray copy.
    private static final class JpegBuffer extends ByteArrayOutputStream {
        JpegBuffer(int cap) { super(cap); }
        byte[] raw() { return buf; }
    }
    private final JpegBuffer jpegOut = new JpegBuffer(128 * 1024);
    private final java.util.Map<Long, Bitmap> cellBitmaps = new java.util.HashMap<>();
    private final Canvas cellCanvas = new Canvas();
    private int[] cellPixels;
    private long lastWakeRenewAt;
    private volatile int cachedProfile = PROFILE_FULL;
    private SharedPreferences.OnSharedPreferenceChangeListener profileListener;
    private final java.util.concurrent.atomic.AtomicBoolean lsBusy =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private int screenW, screenH, densityDpi;
    private volatile boolean stopping;
    private long lastFrameAt;
    private boolean frameRetryScheduled;
    private final int[] cellHashBuf = new int[48];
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
        needFullFrame = true;
        lastCellHashes = null;
        lastFullFrameAt = 0;
        chatLog = "";
        clipboardSync = new ClipboardSync(this, new ClipboardSync.Sender() {
            @Override public boolean connected() {
                return peerOn && peerApproved && hostProfile() == PROFILE_FULL;
            }
            @Override public void sendText(String json) { sendJson(json); }
        });
        clipboardSync.start();
        cachedProfile = readProfile();
        profileListener = (sp, key) -> {
            if (KEY_HOST_PROFILE.equals(key)) {
                cachedProfile = readProfile();
                updateBorderOverlay();
            }
        };
        getSharedPreferences("dieukhienxa", MODE_PRIVATE)
                .registerOnSharedPreferenceChangeListener(profileListener);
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
            long now = System.currentTimeMillis();
            if (active == wakeLockActive && wakeLock.isHeld()
                    && (!active || now - lastWakeRenewAt < 5 * 60_000)) return;
            if (wakeLock.isHeld()) wakeLock.release();
            wakeLockActive = active;
            lastWakeRenewAt = now;
            // Có hạn 30 phút, gia hạn khi đang gửi hình: phiên kẹt/mất
            // sự kiện ngắt không giữ CPU vô hạn hao pin.
            if (active) wakeLock.acquire(30 * 60_000);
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

        // 3 ảnh đệm: acquireLatestImage bỏ khung cũ, nhà sản xuất ít bị
        // chặn hơn khi nén JPEG chậm một nhịp.
        imageReader = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 3);
        virtualDisplay = projection.createVirtualDisplay(
                "DieuKhienXa", screenW, screenH, densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.getSurface(), null, captureHandler);
        imageReader.setOnImageAvailableListener(reader -> onFrame(), captureHandler);
    }

    private void onFrame() {
        if (stopping || imageReader == null) return;
        Image image = null;
        try {
            long now = System.currentTimeMillis();
            if (!peerOn || !peerApproved || blankOn || ws == null || !ws.isOpen()) {
                image = imageReader.acquireLatestImage();
                return;
            }
            long waitMs = qualityGapMs - (now - lastFrameAt);
            if (waitMs > 0) {
                // Chưa lấy ảnh khỏi hàng đợi: khung cuối cùng trước khi
                // màn hình tĩnh không bị nuốt mất (trước đây lấy rồi bỏ,
                // phía xem kẹt hình cũ). Hẹn đúng nhịp rồi lấy khung mới nhất.
                if (!frameRetryScheduled && captureHandler != null) {
                    frameRetryScheduled = true;
                    captureHandler.postDelayed(() -> {
                        frameRetryScheduled = false;
                        onFrame();
                    }, waitMs);
                }
                return;
            }
            image = imageReader.acquireLatestImage();
            if (image == null) return;
            now = System.currentTimeMillis();
            lastFrameAt = now;
            if (now - lastWakeRenewAt > 5 * 60_000) updateWakeLock(true);

            int frameW = image.getWidth(), frameH = image.getHeight();
            if (frameW > 0 && frameH > 0
                    && (frameW != screenW || frameH != screenH)) {
                // Xoay màn hình/đổi kích thước: cập nhật kích thước thật
                // để tọa độ chạm không lệch, báo lại cho phía xem.
                screenW = frameW;
                screenH = frameH;
                lastFrameHash = 0;
                needFullFrame = true; // đổi kích thước: khung đầy đủ (v11)
                if (peerApproved) sendInfo();
            }
            Image.Plane plane = image.getPlanes()[0];
            ByteBuffer buffer = plane.getBuffer();
            int pixelStride = plane.getPixelStride();
            int rowStride = plane.getRowStride();
            int rowPadding = rowStride - pixelStride * frameW;
            // Màn hình tĩnh: băm mẫu thẳng từ bộ đệm ảnh, giống khung
            // trước thì bỏ qua TRƯỚC khi tạo/copy bitmap nào (trước đây
            // copy toàn màn hình rồi mới biết tĩnh). Khung đầy đủ định
            // kỳ 30 giây làm nhịp sống/đồng bộ lại ô lưới.
            int hash = sampleHashBuffer(buffer, frameW, frameH, rowStride, pixelStride);
            if (hash == lastFrameHash && !needFullFrame
                    && now - lastFullFrameAt < 30_000) {
                scheduleStaticFullFrame(now);
                return;
            }
            lastFrameHash = hash;
            int capW = frameW + rowPadding / pixelStride;
            if (captureBitmap == null || captureBitmap.getWidth() != capW
                    || captureBitmap.getHeight() != frameH) {
                if (captureBitmap != null) captureBitmap.recycle();
                captureBitmap = Bitmap.createBitmap(capW, frameH,
                        Bitmap.Config.ARGB_8888);
            }
            buffer.position(0);
            captureBitmap.copyPixelsFromBuffer(buffer);
            int targetW = Math.min(frameW, qualityMaxW);
            int targetH = targetW == frameW ? frameH
                    : Math.max(1, frameH * targetW / frameW);
            if (targetW == frameW && rowPadding == 0) {
                // Không thu nhỏ, không đệm hàng: dùng thẳng bitmap chụp,
                // bỏ một lần copy toàn khung và không cấp phát bitmap co.
                sendFrameGrid(captureBitmap, now);
            } else {
                if (scaledBitmap == null || scaledBitmap.getWidth() != targetW
                        || scaledBitmap.getHeight() != targetH) {
                    if (scaledBitmap != null) scaledBitmap.recycle();
                    scaledBitmap = Bitmap.createBitmap(targetW, targetH,
                            Bitmap.Config.ARGB_8888);
                    scaledCanvas = new Canvas(scaledBitmap);
                }
                srcRect.set(0, 0, frameW, frameH);
                dstRect.set(0, 0, targetW, targetH);
                scaledCanvas.drawBitmap(captureBitmap, srcRect, dstRect, scalePaint);
                sendFrameGrid(scaledBitmap, now);
            }
        } catch (Exception ignored) {
        } finally {
            if (image != null) image.close();
        }
    }

    private boolean staticFullScheduled;

    /** Màn hình tĩnh hẳn thì không có ảnh mới để kích hoạt khung đầy
     *  đủ định kỳ 30 giây: hẹn giờ gửi lại khung đầy đủ từ bitmap đã
     *  chụp gần nhất, phía xem mất ô lưới vẫn tự đồng bộ lại. */
    private void scheduleStaticFullFrame(long now) {
        if (staticFullScheduled || captureHandler == null) return;
        staticFullScheduled = true;
        long delay = Math.max(1000, 30_000 - (now - lastFullFrameAt));
        captureHandler.postDelayed(() -> {
            staticFullScheduled = false;
            if (stopping || !peerOn || !peerApproved || blankOn
                    || ws == null || !ws.isOpen()) return;
            Bitmap bmp = scaledBitmap != null ? scaledBitmap : captureBitmap;
            if (bmp == null || bmp.isRecycled()) return;
            needFullFrame = true;
            sendFrameGrid(bmp, System.currentTimeMillis());
        }, delay);
    }

    /** Băm mẫu 32x32 điểm thẳng từ bộ đệm RGBA, không cần bitmap. */
    private static int sampleHashBuffer(ByteBuffer buf, int w, int h,
                                        int rowStride, int pixelStride) {
        int hash = w * 31 + h;
        int limit = buf.capacity();
        for (int gy = 0; gy < 32; gy++) {
            int y = Math.min(h - 1, (gy * h) / 32);
            int rowOff = y * rowStride;
            for (int gx = 0; gx < 32; gx++) {
                int x = Math.min(w - 1, (gx * w) / 32);
                int off = rowOff + x * pixelStride;
                hash = hash * 31 + (off + 4 <= limit ? buf.getInt(off) : 0);
            }
        }
        return hash;
    }

    private static void putU16le(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >> 8) & 0xFF);
    }

    /** Băm mẫu 12x12 điểm trong một ô từ mảng pixel lấy hàng loạt
     *  (getPixel từng điểm là hàng nghìn lần gọi JNI mỗi khung). */
    private static int cellHash(int[] px, int w, int x0, int y0, int x1, int y1) {
        int hash = (x1 - x0) * 31 + (y1 - y0);
        for (int gy = 0; gy < 12; gy++) {
            int y = y0 + Math.min(y1 - y0 - 1, (gy * (y1 - y0)) / 12);
            int rowOff = y * w;
            for (int gx = 0; gx < 12; gx++) {
                int x = x0 + Math.min(x1 - x0 - 1, (gx * (x1 - x0)) / 12);
                hash = hash * 31 + px[rowOff + x];
            }
        }
        return hash;
    }

    /**
     * Khung hình ô lưới (v11): chia khung đã thu nhỏ thành lưới khoảng
     * 4x4 tới 8x6 tùy kích thước, chỉ gửi ô thay đổi dạng binary 0x05
     * + [cols u8][rows u8][index u16 LE][x u16][y u16][w u16][h u16]
     * [frameW u16][frameH u16] + JPEG của ô. Gửi khung đầy đủ 0x01
     * khi: người mới vào/đổi chất lượng/đổi kích thước (needFullFrame
     * hoặc kích thước/lưới khác khung trước), định kỳ mỗi ~5 giây, và
     * khi quá nửa số ô đổi (gửi đầy đủ gọn hơn). Đi qua cùng
     * WsClient.sendBinary như khung 0x01 nên mã hóa đầu-cuối giữ nguyên.
     * Chỉ gọi từ luồng chụp.
     */
    private void sendFrameGrid(Bitmap bitmap, long now) {
        int w = bitmap.getWidth(), h = bitmap.getHeight();
        int cols = Math.max(4, Math.min(8, Math.round(w / 200f)));
        int rows = Math.max(4, Math.min(6, Math.round(h / 200f)));
        cols = Math.min(cols, Math.max(1, w));
        rows = Math.min(rows, Math.max(1, h));
        if (cellPixels == null || cellPixels.length < w * h) {
            cellPixels = new int[w * h];
        }
        bitmap.getPixels(cellPixels, 0, w, 0, 0, w, h);
        int[] hashes = cellHashBuf;
        for (int r = 0; r < rows; r++) {
            int y0 = r * h / rows, y1 = (r + 1) * h / rows;
            for (int c = 0; c < cols; c++) {
                int x0 = c * w / cols, x1 = (c + 1) * w / cols;
                hashes[r * cols + c] = cellHash(cellPixels, w, x0, y0, x1, y1);
            }
        }
        int cellCount = cols * rows;
        boolean sameGrid = lastCellHashes != null
                && cols == lastGridCols && rows == lastGridRows
                && w == lastSentW && h == lastSentH;
        // lastCellHashes là bản sao riêng (không dùng chung buffer tính
        // hiện tại, nếu không so sánh sẽ luôn bằng nhau).
        int changed = 0;
        if (sameGrid) {
            for (int i = 0; i < cellCount; i++) {
                if (hashes[i] != lastCellHashes[i]) changed++;
            }
        }
        boolean full = needFullFrame || !sameGrid
                || now - lastFullFrameAt >= 30_000
                || changed * 2 > cellCount;
        if (!full && changed == 0) {
            // Tĩnh và chưa tới mốc khung đầy đủ định kỳ: không gửi gì.
            return;
        }
        if (full) {
            // Ghi byte loại trước rồi nén nối vào: một lần copy duy nhất
            // khi toByteArray, không mảng JPEG trung gian + mảng tin.
            jpegOut.reset();
            jpegOut.write(0x01);
            bitmap.compress(Bitmap.CompressFormat.JPEG, qualityJpeg, jpegOut);
            ws.sendBinary(jpegOut.raw(), jpegOut.size());
            lastFullFrameAt = now;
            needFullFrame = false;
        } else {
            for (int r = 0; r < rows; r++) {
                int y0 = r * h / rows, y1 = (r + 1) * h / rows;
                for (int c = 0; c < cols; c++) {
                    int idx = r * cols + c;
                    if (hashes[idx] == lastCellHashes[idx]) continue;
                    int x0 = c * w / cols, x1 = (c + 1) * w / cols;
                    int cw = x1 - x0, ch = y1 - y0;
                    long cellKey = ((long) cw << 32) | (ch & 0xFFFFFFFFL);
                    Bitmap cell = cellBitmaps.get(cellKey);
                    if (cell == null) {
                        if (cellBitmaps.size() >= 6) {
                            for (Bitmap old : cellBitmaps.values()) old.recycle();
                            cellBitmaps.clear();
                        }
                        cell = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888);
                        cellBitmaps.put(cellKey, cell);
                    }
                    cellCanvas.setBitmap(cell);
                    srcRect.set(x0, y0, x1, y1);
                    dstRect.set(0, 0, cw, ch);
                    cellCanvas.drawBitmap(bitmap, srcRect, dstRect, null);
                    jpegOut.reset();
                    for (int k = 0; k < 17; k++) jpegOut.write(0);
                    cell.compress(Bitmap.CompressFormat.JPEG, qualityJpeg, jpegOut);
                    byte[] msg = jpegOut.raw();
                    msg[0] = 0x05;
                    msg[1] = (byte) cols;
                    msg[2] = (byte) rows;
                    putU16le(msg, 3, idx);
                    putU16le(msg, 5, x0);
                    putU16le(msg, 7, y0);
                    putU16le(msg, 9, x1 - x0);
                    putU16le(msg, 11, y1 - y0);
                    putU16le(msg, 13, w);
                    putU16le(msg, 15, h);
                    ws.sendBinary(msg, jpegOut.size());
                }
            }
        }
        if (lastCellHashes == null || lastCellHashes.length < cellCount) {
            lastCellHashes = new int[48];
        }
        System.arraycopy(hashes, 0, lastCellHashes, 0, cellCount);
        lastGridCols = cols;
        lastGridRows = rows;
        lastSentW = w;
        lastSentH = h;
        lastSentFrameAt = now;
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
                            if (hostProfile() == PROFILE_FULL) {
                                fileTransfer.handleChunk(data);
                            } else {
                                notifyBlocked("file", "truyền file");
                            }
                        } else if (data[0] == 0x04) {
                            queueMicAudio(data);
                        }
                    }
                    @Override public void onClosed(String reason) {
                        peerOn = false;
                        peerApproved = false;
                        needFullFrame = true;
                        updateBorderOverlay();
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
                long sessionStart = System.currentTimeMillis();
                try {
                    ws.connect(); // blocks until closed
                    // Chỉ reset backoff khi phiên sống đủ lâu: máy chủ
                    // đóng ngay lặp lại mà reset 500ms là nối lại dồn dập
                    // hao pin/mạng vô hạn.
                    if (System.currentTimeMillis() - sessionStart > 30_000) {
                        backoff = 500;
                    }
                } catch (Exception e) {
                    if (!stopping) status = "Không kết nối được: " + e.getMessage();
                }
                if (stopping) break;
                refreshNotification();
                // Giãn ngẫu nhiên ±25%: nhiều máy cùng rớt mạng không
                // dồn dập nối lại cùng một nhịp; trần 15 giây như viewer.
                long sleepMs = backoff + (long) (backoff
                        * (Math.random() * 0.5 - 0.25));
                try { Thread.sleep(Math.max(250, sleepMs)); }
                catch (InterruptedException e) { break; }
                backoff = Math.min(15000, Math.max(1000, backoff * 2));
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

    /** Hồ sơ quyền hiện tại (v11), đọc từ cache: trước đây đọc
     *  SharedPreferences cho từng lệnh/chunk file/gói tiếng. */
    private int hostProfile() { return cachedProfile; }

    private int readProfile() {
        try {
            int p = getSharedPreferences("dieukhienxa", MODE_PRIVATE)
                    .getInt(KEY_HOST_PROFILE, PROFILE_FULL);
            return (p >= PROFILE_VIEW && p <= PROFILE_FULL) ? p : PROFILE_FULL;
        } catch (Exception e) {
            return PROFILE_FULL;
        }
    }

    private static String profileName(int p) {
        switch (p) {
            case PROFILE_VIEW: return "Chỉ xem";
            case PROFILE_SUPPORT: return "Hỗ trợ";
            default: return "Toàn quyền";
        }
    }

    /**
     * Báo cho viewer biết lệnh bị hồ sơ quyền chặn, qua chat hệ thống.
     * Chống spam: mỗi loại lệnh tối đa một tin mỗi 10 giây (chạm/vuốt
     * gửi liên tục không làm ngập chat).
     */
    private void notifyBlocked(String category, String what) {
        long now = System.currentTimeMillis();
        synchronized (blockNoticeAt) {
            Long last = blockNoticeAt.get(category);
            if (last != null && now - last < 10_000) return;
            blockNoticeAt.put(category, now);
        }
        systemChat("Hồ sơ quyền \"" + profileName(hostProfile())
                + "\" của máy kia không cho phép " + what + ".");
    }

    /** Viền màu quanh màn hình khi đang có phiên (v11); không vẽ được thì thôi. */
    private void updateBorderOverlay() {
        try {
            ControlAccessibilityService svc = ControlAccessibilityService.get();
            if (svc == null) return;
            if (running && peerApproved) {
                int color;
                switch (hostProfile()) {
                    case PROFILE_VIEW:
                        color = android.graphics.Color.rgb(37, 99, 235); break;
                    case PROFILE_SUPPORT:
                        color = android.graphics.Color.rgb(234, 88, 12); break;
                    default:
                        color = android.graphics.Color.rgb(220, 38, 38); break;
                }
                svc.showBorderOverlay(color);
            } else {
                svc.hideBorderOverlay();
            }
        } catch (Exception ignored) { }
    }

    /** Báo hồ sơ quyền hạn chế cho viewer mới vào (chat hệ thống). */
    private void announceProfile() {
        int p = hostProfile();
        if (p == PROFILE_VIEW) {
            systemChat("Hồ sơ quyền: Chỉ xem — bạn xem hình/nghe tiếng/chat "
                    + "được, không điều khiển/file/clipboard/lệnh hệ thống.");
        } else if (p == PROFILE_SUPPORT) {
            systemChat("Hồ sơ quyền: Hỗ trợ — bạn điều khiển + chat được, "
                    + "không file/clipboard/lệnh hệ thống.");
        }
    }

    private synchronized void resolveAccept(boolean accept) {
        if (!pendingAccept) return;
        pendingAccept = false;
        if (accept) {
            peerApproved = true;
            updateWakeLock(true);
            lastFrameHash = 0;
            needFullFrame = true; // người mới vào: khung đầy đủ (v11)
            status = "Máy khác đang điều khiển điện thoại này ("
                    + Math.max(1, viewers) + " người xem)";
            sendJson("{\"t\":\"accepted\"}");
            sendInfo();
            announceProfile();
        } else {
            peerApproved = false;
            status = "Đã từ chối máy xin kết nối — đang chờ kết nối (mã " + code + ")";
            sendJson("{\"t\":\"rejected\"}");
        }
        updateBorderOverlay();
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
        String t = Json.type(json);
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
                        announceProfile();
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
                        announceProfile();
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
                if (peerApproved) {
                    lastFrameHash = 0;
                    needFullFrame = true; // người mới vào: khung đầy đủ (v11)
                }
                updateBorderOverlay();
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
                if (hostProfile() != PROFILE_FULL) {
                    notifyBlocked("clip", "đồng bộ clipboard");
                    break;
                }
                String clip = Json.str(json, "s");
                if (clip != null && clipboardSync != null) clipboardSync.receive(clip);
                break;
            }
            case "quality": {
                String q = Json.str(json, "q");
                if ("smooth".equals(q)) {
                    qualityMaxW = 960; qualityJpeg = 45; qualityGapMs = 67;
                } else if ("sharp".equals(q)) {
                    qualityMaxW = 1920; qualityJpeg = 75; qualityGapMs = 100;
                } else {
                    qualityMaxW = 1280; qualityJpeg = 60; qualityGapMs = 83;
                }
                lastFrameHash = 0; // đổi chất lượng: gửi ngay khung mới
                needFullFrame = true;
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
                if (hostProfile() != PROFILE_FULL) {
                    if (Json.bool(json, "on")) {
                        notifyBlocked("sys", "khóa nhập tại máy");
                    }
                    break;
                }
                // Android không cho app thường khóa cảm ứng/phím của máy.
                if (Json.bool(json, "on")) {
                    systemChat("Điện thoại Android không khóa được cảm ứng/phím "
                            + "tại máy (hệ điều hành không cho phép). "
                            + "Muốn chặn điều khiển từ xa, dùng chế độ Chỉ xem.");
                }
                break;
            case "blank": {
                if (Json.bool(json, "on") && hostProfile() != PROFILE_FULL) {
                    notifyBlocked("sys", "phủ đen màn hình");
                    break;
                }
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
                if (hostProfile() != PROFILE_FULL) {
                    notifyBlocked("sys", "lệnh hệ thống");
                    break;
                }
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
                if (msg != null && msg.length() > 2000) {
                    msg = msg.substring(0, 2000);
                }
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
                if (!peerApproved) break;
                if (hostProfile() != PROFILE_FULL) {
                    notifyBlocked("file", "duyệt file máy kia");
                } else if (!viewOnly) sendLsResult(Json.str(json, "path"));
                break;
            case "getfile":
                if (!peerApproved) break;
                if (hostProfile() != PROFILE_FULL) {
                    notifyBlocked("file", "tải file từ máy kia");
                } else if (!viewOnly) sendRemoteFile(Json.str(json, "path"));
                break;
            case "file-begin":
            case "file-end":
            case "file-cancel":
            case "file-done":
            case "file-have":
                if (!peerApproved || fileTransfer == null) break;
                if (hostProfile() != PROFILE_FULL) {
                    // file-done/file-have là phản hồi cho file máy này gửi;
                    // hồ sơ hạn chế chặn cả hai chiều nên bỏ qua lặng lẽ,
                    // chỉ báo khi viewer chủ động mở truyền file.
                    if ("file-begin".equals(t)) {
                        notifyBlocked("file", "truyền file");
                    }
                    break;
                }
                fileTransfer.handleText(json);
                break;
            case "err": {
                String m = Json.str(json, "m");
                status = "Lỗi: " + (m == null ? "máy chủ từ chối" : m);
                break;
            }
            case "pong":
                break;
            default:
                if (!peerApproved || viewOnly) break;
                if (hostProfile() == PROFILE_VIEW) {
                    notifyBlocked("control", "điều khiển chạm/phím/gõ chữ");
                    break;
                }
                executeControl(t, json);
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
        if (!lsBusy.compareAndSet(false, true)) return;
        new Thread(() -> {
          try {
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
            int listed = 0;
            for (File f : children) {
                if (++listed > 500) break; // trần danh sách, tránh JSON khổng lồ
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
          } finally {
            lsBusy.set(false);
          }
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
            if (!"Chưa bật quyền trợ năng — chưa điều khiển được".equals(status)) {
                status = "Chưa bật quyền trợ năng — chưa điều khiển được";
            }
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
                    case "scrollleft":
                        svc.swipe(screenW * 0.3f, screenH / 2f,
                                screenW * 0.7f, screenH / 2f, 250); break;
                    case "scrollright":
                        svc.swipe(screenW * 0.7f, screenH / 2f,
                                screenW * 0.3f, screenH / 2f, 250); break;
                    case "middle":
                        svc.longTap(screenW / 2f, screenH / 2f); break;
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
                byte[] msg = new byte[3201]; // 0x03 + 100ms PCM16 16kHz mono
                msg[0] = 0x03;
                while (audioOn && !stopping) {
                    AudioRecord rec = audioRecord;
                    if (rec == null) break;
                    int n = rec.read(msg, 1, 3200);
                    // Im lặng (không nhạc/không tiếng): không gửi PCM
                    // toàn số 0 mỗi 100ms, đỡ mạng/pin phía nghe.
                    if (n > 0 && isSilentPcm(msg, 1, n)) continue;
                    if (n > 0 && peerOn && ws != null && ws.isOpen()) {
                        // sendBinary đồng bộ (mã hóa/copy vào khung) nên
                        // tái dùng buffer an toàn; gói ngắn hiếm mới cắt.
                        ws.sendBinary(n == 3200 ? msg
                                : java.util.Arrays.copyOf(msg, n + 1));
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

    /** PCM16 im lặng/gần im lặng: biên độ mẫu đều dưới ngưỡng nhỏ. */
    private static boolean isSilentPcm(byte[] b, int off, int len) {
        for (int i = off; i + 1 < off + len; i += 2) {
            int sample = (b[i] & 0xFF) | (b[i + 1] << 8);
            if (sample > 64 || sample < -64) return false;
        }
        return true;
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
        // Giữ nguyên mảng gói (byte đầu là loại), phát từ offset 1:
        // khỏi copy PCM mỗi 100ms.
        if (!micQueue.offer(data)) {
            micQueue.poll();
            micQueue.offer(data);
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
                        if (t != null) t.write(chunk, 1, chunk.length - 1);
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
        if (profileListener != null) {
            try {
                getSharedPreferences("dieukhienxa", MODE_PRIVATE)
                        .unregisterOnSharedPreferenceChangeListener(profileListener);
            } catch (Exception ignored) { }
            profileListener = null;
        }
        ControlAccessibilityService svc = ControlAccessibilityService.get();
        if (svc != null) {
            svc.hideBlankOverlay();
            svc.hideBorderOverlay();
        }
        stopAudio();
        stopMicPlayback();
        if (fileTransfer != null) fileTransfer.shutdown();
        if (captureBitmap != null) { captureBitmap.recycle(); captureBitmap = null; }
        if (scaledBitmap != null) { scaledBitmap.recycle(); scaledBitmap = null; }
        for (Bitmap cell : cellBitmaps.values()) cell.recycle();
        cellBitmaps.clear();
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
