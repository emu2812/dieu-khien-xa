package com.dieukhienxa.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * Foreground service nhẹ giữ phiên viewer sống khi app xuống nền:
 * kết nối, tiếng và nhận file (chạy trong ViewerActivity) tiếp tục,
 * thông báo thường trực chạm vào quay lại màn hình điều khiển.
 */
public class ViewerService extends Service {

    public static final String EXTRA_CODE = "code";
    public static final String EXTRA_PASS = "pass";
    private static final int NOTIF_ID = 2;
    private static volatile ViewerService instance;
    private static volatile String lastText = "";

    private String code = "";
    private String pass = "";
    private String shownText = null;
    private long lastShownAt;
    private boolean channelReady;
    private long lastWakeRenewAt;
    private PowerManager.WakeLock wakeLock;

    /** ViewerActivity gọi để cập nhật dòng trạng thái trên thông báo. */
    public static void updateStatus(String text) {
        lastText = text == null ? "" : text;
        ViewerService s = instance;
        if (s != null) s.showNotification();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && "stop".equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null) {
            String c = intent.getStringExtra(EXTRA_CODE);
            String p = intent.getStringExtra(EXTRA_PASS);
            if (c != null) code = c;
            if (p != null) pass = p;
        }
        instance = this;
        acquireWakeLock();
        showNotification();
        return START_STICKY;
    }

    private void showNotification() {
        // Chỉ vẽ lại thông báo khi chữ đổi và cách lần trước >1 giây:
        // trước đây mỗi cập nhật trạng thái đều tạo kênh + startForeground
        // + gia hạn wakelock, tốn CPU và làm thông báo nhấp nháy.
        long now = System.currentTimeMillis();
        if (lastText.equals(shownText) && now - lastShownAt < 60_000) return;
        if (now - lastShownAt < 1000 && shownText != null) return;
        shownText = lastText;
        lastShownAt = now;
        acquireWakeLock();
        NotificationManager nm = (NotificationManager)
                getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= 26 && !channelReady) {
            channelReady = true;
            nm.createNotificationChannel(new NotificationChannel(
                    "viewer", "Điều Khiển Xa đang điều khiển",
                    NotificationManager.IMPORTANCE_LOW));
        }
        Intent open = new Intent(this, ViewerActivity.class);
        open.putExtra("code", code);
        if (pass != null && !pass.isEmpty()) open.putExtra("pass", pass);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 2, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String text = lastText.isEmpty()
                ? "Đang điều khiển máy mã " + code + " — chạm để quay lại"
                : lastText + " (mã " + code + ") — chạm để quay lại";
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, "viewer")
                : new Notification.Builder(this);
        Notification n = b.setContentTitle("Điều Khiển Xa đang điều khiển máy khác")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (Exception e) {
            // Một số hãng/ROM chặt type: vẫn cố giữ foreground không type.
            try { startForeground(NOTIF_ID, n); } catch (Exception ignored) { }
        }
    }

    /** ViewerActivity gọi định kỳ: gia hạn wakelock 15 phút khi sắp hết,
     *  phiên nền dài không bị CPU ngủ cắt kết nối, cũng không giữ vô hạn. */
    public static void renewWakeLock() {
        ViewerService s = instance;
        if (s != null) s.acquireWakeLock();
    }

    private void acquireWakeLock() {
        long now = System.currentTimeMillis();
        if (wakeLock != null && wakeLock.isHeld()
                && now - lastWakeRenewAt < 5 * 60_000) return;
        lastWakeRenewAt = now;
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.acquire(15 * 60_000);
                return;
            }
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dkx:viewer");
            wakeLock.setReferenceCounted(false);
            // Có hạn 15 phút, gia hạn khi có cập nhật trạng thái: phiên
            // nền giữ được kết nối mà không giữ CPU vô hạn nếu app kẹt.
            wakeLock.acquire(15 * 60_000);
        } catch (Exception ignored) { }
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // Vuốt app khỏi danh sách gần đây: giữ phiên điều khiển chạy nền,
        // người dùng quay lại bằng thông báo thường trực.
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        lastText = "";
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Exception ignored) { }
        super.onDestroy();
    }
}
