package com.dieukhienxa.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

/**
 * Sau khi khởi động lại điện thoại: nếu đang bật mã cố định, nhắc người dùng
 * mở app và xác nhận chia sẻ màn hình. Android bắt buộc xác nhận
 * MediaProjection mỗi lần bắt đầu nên KHÔNG tự phát màn hình được.
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !"android.intent.action.QUICKBOOT_POWERON".equals(action)
                && !"com.htc.intent.action.QUICKBOOT_POWERON".equals(action)) {
            return;
        }
        SharedPreferences sp = context.getSharedPreferences("dieukhienxa",
                Context.MODE_PRIVATE);
        boolean fixedOn = sp.getBoolean("fixed_on", false);
        String code = sp.getString("fixed_code", "");
        String pass = sp.getString("fixed_pass", "");
        if (!fixedOn || code == null || !code.matches("\\d{6}")
                || pass == null || !pass.matches("\\d{4,8}")) {
            return;
        }
        NotificationManager nm = (NotificationManager)
                context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(
                    "boot", "Điều Khiển Xa sẵn sàng",
                    NotificationManager.IMPORTANCE_DEFAULT));
        }
        Intent open = new Intent(context, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(context, 10, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(context, "boot")
                : new Notification.Builder(context);
        Notification n = b
                .setContentTitle("Điều Khiển Xa sẵn sàng")
                .setContentText("Chạm để mở và xác nhận chia sẻ màn hình (mã cố định "
                        + code + "). Android bắt xác nhận mỗi lần, app không tự "
                        + "phát màn hình sau khởi động lại được.")
                .setStyle(new Notification.BigTextStyle().bigText(
                        "Chạm để mở và xác nhận chia sẻ màn hình (mã cố định "
                                + code + "). Android bắt xác nhận mỗi lần, app "
                                + "không tự phát màn hình sau khởi động lại được."))
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        try { nm.notify(10, n); } catch (Exception ignored) { }
    }
}
