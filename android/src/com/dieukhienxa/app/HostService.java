package com.dieukhienxa.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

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

    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private HandlerThread captureThread;
    private Handler captureHandler;
    private WsClient ws;
    private Thread wsThread;
    private PowerManager.WakeLock wakeLock;

    private int screenW, screenH, densityDpi;
    private volatile boolean stopping;
    private long lastFrameAt;

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && "stop".equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (running) return START_STICKY;
        stopping = false;
        startForegroundWithNotification();
        running = true;
        peerOn = false;
        status = "Đang kết nối máy chủ…";
        acquireWakeLock();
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

    private void startForegroundWithNotification() {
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
        Notification n = b.setContentTitle("Điều Khiển Xa đang chia sẻ màn hình")
                .setContentText("Mã " + code + " — chạm để mở, hoặc bấm Dừng")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentIntent(pi)
                .addAction(new Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(
                                this, android.R.drawable.ic_menu_close_clear_cancel),
                        "Dừng", stopPi).build())
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(1, n);
        }
    }

    private void acquireWakeLock() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dkx:host");
            wakeLock.acquire();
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
            if (!peerOn || ws == null || !ws.isOpen()) return;
            if (now - lastFrameAt < 83) return; // ~12 fps
            lastFrameAt = now;

            Image.Plane plane = image.getPlanes()[0];
            ByteBuffer buffer = plane.getBuffer();
            int pixelStride = plane.getPixelStride();
            int rowStride = plane.getRowStride();
            int rowPadding = rowStride - pixelStride * screenW;
            Bitmap bitmap = Bitmap.createBitmap(
                    screenW + rowPadding / pixelStride, screenH, Bitmap.Config.ARGB_8888);
            bitmap.copyPixelsFromBuffer(buffer);
            if (rowPadding > 0) {
                Bitmap cropped = Bitmap.createBitmap(bitmap, 0, 0, screenW, screenH);
                bitmap.recycle();
                bitmap = cropped;
            }
            if (bitmap.getWidth() > 1280) {
                int w = 1280;
                int h = Math.max(1, bitmap.getHeight() * w / bitmap.getWidth());
                Bitmap scaled = Bitmap.createScaledBitmap(bitmap, w, h, true);
                bitmap.recycle();
                bitmap = scaled;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            bitmap.compress(Bitmap.CompressFormat.JPEG, 60, out);
            bitmap.recycle();
            ws.sendBinary(out.toByteArray());
        } catch (Exception ignored) {
        } finally {
            if (image != null) image.close();
        }
    }

    private void connectWs() {
        wsThread = new Thread(() -> {
            while (!stopping) {
                String path = "/ws?role=host&code=" + code + "&pass=" + pass;
                ws = new WsClient(SERVER_HOST, path, new WsClient.Listener() {
                    @Override public void onOpen() {
                        status = "Đang chờ máy khác kết nối (mã " + code + ")";
                    }
                    @Override public void onText(String text) { handleCommand(text); }
                    @Override public void onBinary(byte[] data) { }
                    @Override public void onClosed(String reason) {
                        peerOn = false;
                        if (!stopping) status = reason + " — đang kết nối lại…";
                    }
                });
                try {
                    ws.connect(); // blocks until closed
                } catch (Exception e) {
                    if (!stopping) status = "Không kết nối được: " + e.getMessage();
                }
                if (stopping) break;
                try { Thread.sleep(3000); } catch (InterruptedException e) { break; }
            }
        }, "dkx-host-ws");
        wsThread.setDaemon(true);
        wsThread.start();
    }

    private void handleCommand(String json) {
        String t = Json.str(json, "t");
        if (t == null) return;
        switch (t) {
            case "peer":
                peerOn = Json.bool(json, "on");
                status = peerOn ? "Máy khác đang điều khiển điện thoại này"
                        : "Đang chờ máy khác kết nối (mã " + code + ")";
                if (peerOn && ws != null) {
                    ws.sendText("{\"t\":\"info\",\"w\":" + screenW + ",\"h\":" + screenH
                            + ",\"name\":\"" + Json.esc(Build.MODEL)
                            + "\",\"kind\":\"phone\"}");
                }
                break;
            case "err": {
                String m = Json.str(json, "m");
                status = "Lỗi: " + (m == null ? "máy chủ từ chối" : m);
                break;
            }
            case "pong":
                break;
            default:
                executeControl(t, json);
                break;
        }
    }

    private void executeControl(String t, String json) {
        ControlAccessibilityService svc = ControlAccessibilityService.get();
        if (svc == null) {
            status = "Chưa bật quyền trợ năng — chưa điều khiển được";
            return;
        }
        float x = (float) Json.num(json, "x", 0) * screenW;
        float y = (float) Json.num(json, "y", 0) * screenH;
        switch (t) {
            case "tap": svc.tap(x, y); break;
            case "swipe":
                svc.swipe(
                        (float) Json.num(json, "x1", 0) * screenW,
                        (float) Json.num(json, "y1", 0) * screenH,
                        (float) Json.num(json, "x2", 0) * screenW,
                        (float) Json.num(json, "y2", 0) * screenH,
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

    @Override
    public void onDestroy() {
        stopping = true;
        running = false;
        peerOn = false;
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
