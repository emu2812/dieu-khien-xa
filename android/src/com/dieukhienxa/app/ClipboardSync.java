package com.dieukhienxa.app;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;

import java.nio.charset.StandardCharsets;

/**
 * Clipboard văn bản hai chiều (giao thức v6): clipboard máy mình đổi
 * trong lúc kết nối thì gửi {"t":"clip"} sang máy kia; nhận clip thì
 * đặt vào clipboard máy mình. Chống vòng lặp bằng nhớ nội dung vừa
 * đặt/vừa gửi. Tối đa 100KB.
 *
 * Lưu ý: Android 10+ chặn đọc clipboard khi app ở nền, nên phía host
 * chỉ gửi được clipboard khi app đang hiện trên màn hình; nhận và đặt
 * clipboard vẫn hoạt động.
 */
final class ClipboardSync implements ClipboardManager.OnPrimaryClipChangedListener {

    interface Sender {
        boolean connected();
        void sendText(String json);
    }

    private static final int MAX_BYTES = 100 * 1024;

    private final ClipboardManager cm;
    private final Sender sender;
    private volatile String lastContent;
    private boolean listening;

    ClipboardSync(Context ctx, Sender sender) {
        this.cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
        this.sender = sender;
    }

    void start() {
        if (cm != null && !listening) {
            try {
                cm.addPrimaryClipChangedListener(this);
                listening = true;
            } catch (Exception ignored) { }
        }
    }

    void stop() {
        if (cm != null && listening) {
            try { cm.removePrimaryClipChangedListener(this); }
            catch (Exception ignored) { }
            listening = false;
        }
    }

    @Override
    public void onPrimaryClipChanged() {
        if (!sender.connected()) return;
        String s = readText();
        if (s == null || s.isEmpty() || s.equals(lastContent)) return;
        if (s.length() > MAX_BYTES
                || s.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) return;
        lastContent = s;
        sender.sendText("{\"t\":\"clip\",\"s\":\"" + Json.esc(s) + "\"}");
    }

    private String readText() {
        try {
            if (cm == null || !cm.hasPrimaryClip()) return null;
            ClipData clip = cm.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) return null;
            CharSequence cs = clip.getItemAt(0).getText();
            return cs == null ? null : cs.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /** Nhận clip từ máy kia: đặt vào clipboard máy mình. */
    void receive(String s) {
        if (s == null || s.isEmpty() || s.equals(lastContent)) return;
        if (s.length() > MAX_BYTES
                || s.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) return;
        lastContent = s;
        try {
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("dkx", s));
        } catch (Exception ignored) { }
    }
}
