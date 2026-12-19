package com.dieukhienxa.app;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Path;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * Executes remote control commands on this phone: gestures via
 * dispatchGesture (including continued strokes for hold-drag),
 * global actions, and text insertion into the focused field.
 * Coordinates arrive normalized 0..1; HostService scales them to pixels.
 */
public class ControlAccessibilityService extends AccessibilityService {

    private static volatile ControlAccessibilityService instance;

    public static ControlAccessibilityService get() { return instance; }
    public static boolean isEnabled() { return instance != null; }

    // Continued-stroke state for down/move/up.
    private GestureDescription.StrokeDescription currentStroke;
    private float lastX, lastY;
    private boolean strokeBusy;
    private float pendingX, pendingY;
    private boolean hasPendingMove;
    private boolean pendingUp;

    @Override
    protected void onServiceConnected() {
        instance = this;
    }

    @Override
    public void onDestroy() {
        hideBlankOverlay();
        hideBorderOverlay();
        if (instance == this) instance = null;
        super.onDestroy();
    }

    /** Khóa màn hình (giao thức v6 sys lock); Android 9+ mới có global action này. */
    public boolean lockScreen() {
        if (Build.VERSION.SDK_INT < 28) return false;
        try {
            return performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
        } catch (Exception e) {
            return false;
        }
    }

    // ---- Màn hình đen riêng tư (v6 blank): overlay đen toàn màn hình
    // qua cửa sổ trợ năng. Không chạm được qua overlay (NOT_TOUCHABLE)
    // để người cầm máy vẫn thao tác được; HostService tạm dừng gửi hình
    // khi bật blank vì MediaProjection chụp cả overlay.
    private View blankView;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public void showBlankOverlay() {
        mainHandler.post(() -> {
            if (blankView != null) return;
            try {
                WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
                if (wm == null) return;
                View v = new View(this);
                v.setBackgroundColor(Color.BLACK);
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                        PixelFormat.OPAQUE);
                lp.gravity = Gravity.TOP | Gravity.START;
                wm.addView(v, lp);
                blankView = v;
            } catch (Exception ignored) { }
        });
    }

    public void hideBlankOverlay() {
        mainHandler.post(() -> {
            if (blankView == null) return;
            try {
                WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
                if (wm != null) wm.removeView(blankView);
            } catch (Exception ignored) { }
            blankView = null;
        });
    }

    // ---- Viền màu quanh màn hình (v11): báo đang có người xem/điều
    // khiển từ xa. Overlay trợ năng mỏng, không chặn chạm, trong suốt
    // ở giữa. Không vẽ được (chưa bật trợ năng/máy chặn) thì bỏ qua
    // lặng lẽ. Lưu ý MediaProjection chụp cả viền nên phía xem cũng
    // thấy viền này ở mép khung hình.
    private View borderView;
    private int borderColor;

    public void showBorderOverlay(int color) {
        mainHandler.post(() -> {
            try {
                WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
                if (wm == null) return;
                if (borderView != null) {
                    if (borderColor == color) return;
                    try { wm.removeView(borderView); } catch (Exception ignored) { }
                    borderView = null;
                }
                View v = new View(this);
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(Color.TRANSPARENT);
                int strokePx = Math.max(4, Math.round(
                        3f * getResources().getDisplayMetrics().density));
                bg.setStroke(strokePx, color);
                v.setBackground(bg);
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                        PixelFormat.TRANSLUCENT);
                lp.gravity = Gravity.TOP | Gravity.START;
                wm.addView(v, lp);
                borderView = v;
                borderColor = color;
            } catch (Exception ignored) { }
        });
    }

    public void hideBorderOverlay() {
        mainHandler.post(() -> {
            if (borderView == null) return;
            try {
                WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
                if (wm != null) wm.removeView(borderView);
            } catch (Exception ignored) { }
            borderView = null;
        });
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) { }

    @Override
    public void onInterrupt() { }

    public void tap(float x, float y) {
        Path p = new Path();
        p.moveTo(x, y);
        dispatch(new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, 60))
                .build(), null);
    }

    public void longTap(float x, float y) {
        Path p = new Path();
        p.moveTo(x, y);
        dispatch(new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, 600))
                .build(), null);
    }

    public void swipe(float x1, float y1, float x2, float y2, long ms) {
        Path p = new Path();
        p.moveTo(x1, y1);
        p.lineTo(x2, y2);
        long dur = Math.max(50, Math.min(2000, ms));
        dispatch(new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, dur))
                .build(), null);
    }

    public synchronized void down(float x, float y) {
        lastX = x; lastY = y;
        hasPendingMove = false;
        pendingUp = false;
        Path p = new Path();
        p.moveTo(x, y);
        currentStroke = new GestureDescription.StrokeDescription(p, 0, 1, true);
        strokeBusy = true;
        dispatch(new GestureDescription.Builder().addStroke(currentStroke).build(),
                strokeCallback());
    }

    public synchronized void move(float x, float y) {
        if (currentStroke == null) return; // hover (chuot di qua) khong phai cham
        if (strokeBusy) {
            pendingX = x; pendingY = y; hasPendingMove = true;
            return;
        }
        continueTo(x, y, true);
    }

    public synchronized void up(float x, float y) {
        if (currentStroke == null) { tap(x, y); return; }
        if (strokeBusy) {
            pendingX = x; pendingY = y; pendingUp = true; hasPendingMove = false;
            return;
        }
        continueTo(x, y, false);
    }

    private void continueTo(float x, float y, boolean willContinue) {
        Path p = new Path();
        p.moveTo(lastX, lastY);
        p.lineTo(x, y);
        lastX = x; lastY = y;
        // 16ms thay 50ms: mỗi đoạn vuốt 50ms là trần 20 điểm/giây,
        // kéo thấy rõ độ trễ và giật bậc thang.
        currentStroke = currentStroke.continueStroke(p, 0, 16, willContinue);
        strokeBusy = true;
        final boolean last = !willContinue;
        dispatch(new GestureDescription.Builder().addStroke(currentStroke).build(),
                new GestureResultCallback() {
                    @Override public void onCompleted(GestureDescription g) { afterStroke(last); }
                    @Override public void onCancelled(GestureDescription g) { afterStroke(last); }
                });
    }

    private GestureResultCallback strokeCallback() {
        return new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription g) { afterStroke(false); }
            @Override public void onCancelled(GestureDescription g) { afterStroke(false); }
        };
    }

    private synchronized void afterStroke(boolean finished) {
        strokeBusy = false;
        if (finished) {
            currentStroke = null;
            hasPendingMove = false;
            pendingUp = false;
            return;
        }
        if (pendingUp) {
            pendingUp = false;
            continueTo(pendingX, pendingY, false);
        } else if (hasPendingMove) {
            hasPendingMove = false;
            continueTo(pendingX, pendingY, true);
        }
    }

    private void dispatch(GestureDescription gesture, GestureResultCallback cb) {
        try { dispatchGesture(gesture, cb, null); }
        catch (Exception ignored) { }
    }

    public void globalButton(String b) {
        switch (b) {
            case "back": performGlobalAction(GLOBAL_ACTION_BACK); break;
            case "home": performGlobalAction(GLOBAL_ACTION_HOME); break;
            case "recents": performGlobalAction(GLOBAL_ACTION_RECENTS); break;
            default: break;
        }
    }

    /** Insert text into the focused editable field; fallback: clipboard paste. */
    public void insertText(String s) {
        AccessibilityNodeInfo node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (node != null && node.isEditable()) {
            CharSequence cur = node.getText();
            String existing = cur == null ? "" : cur.toString();
            // Some fields expose hint text as getText(); only append when
            // there is a real selection/caret inside existing text.
            int selStart = node.getTextSelectionStart();
            String next;
            CharSequence hint = Build.VERSION.SDK_INT >= 26
                    ? node.getHintText() : null;
            if (selStart >= 0 && selStart <= existing.length()) {
                int selEnd = Math.min(existing.length(),
                        Math.max(selStart, node.getTextSelectionEnd()));
                next = existing.substring(0, selStart) + s + existing.substring(selEnd);
            } else if (hint != null && existing.contentEquals(hint)) {
                // Ô trống lộ chữ gợi ý qua getText(): không nối vào gợi ý,
                // giữ nguyên dấu tiếng Việt của chữ gửi sang.
                next = s;
            } else {
                next = existing + s;
            }
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, next);
            if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                // Đặt con trỏ ngay sau chữ vừa chèn (SET_TEXT hay đưa
                // con trỏ về đầu, gõ tiếp là chữ nhảy lên trước).
                int caret = (selStart >= 0 && selStart <= existing.length()
                        && !(hint != null && existing.contentEquals(hint)))
                        ? selStart + s.length() : next.length();
                Bundle sel = new Bundle();
                sel.putInt(AccessibilityNodeInfo
                        .ACTION_ARGUMENT_SELECTION_START_INT, caret);
                sel.putInt(AccessibilityNodeInfo
                        .ACTION_ARGUMENT_SELECTION_END_INT, caret);
                node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel);
                node.recycle();
                return;
            }
            node.recycle();
        }
        pasteText(s);
    }

    private static int prevGrapheme(String s, int end) {
        java.text.BreakIterator it =
                java.text.BreakIterator.getCharacterInstance();
        it.setText(s);
        int prev = it.preceding(end);
        return prev == java.text.BreakIterator.DONE ? Math.max(0, end - 1) : prev;
    }

    private void pasteText(String s) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("dkx", s));
        AccessibilityNodeInfo node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (node != null) {
            node.performAction(AccessibilityNodeInfo.ACTION_PASTE);
            node.recycle();
        }
    }

    public void specialKey(String k) {
        switch (k) {
            case "Backspace": {
                AccessibilityNodeInfo node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                if (node != null && node.isEditable()) {
                    CharSequence cur = node.getText();
                    String existing = cur == null ? "" : cur.toString();
                    int selStart = node.getTextSelectionStart();
                    int selEnd = node.getTextSelectionEnd();
                    String next = null;
                    if (selStart >= 0 && selEnd > selStart && selEnd <= existing.length()) {
                        next = existing.substring(0, selStart) + existing.substring(selEnd);
                    } else if (selStart > 0 && selStart <= existing.length()) {
                        // Xóa trọn một ký tự hiển thị (dấu tổ hợp tiếng
                        // Việt/emoji), không cắt nửa cặp surrogate/dấu.
                        int from = prevGrapheme(existing, selStart);
                        next = existing.substring(0, from) + existing.substring(selStart);
                    } else if (!existing.isEmpty()) {
                        int from = prevGrapheme(existing, existing.length());
                        next = existing.substring(0, from);
                    }
                    if (next != null) {
                        Bundle args = new Bundle();
                        args.putCharSequence(
                                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, next);
                        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
                    }
                    node.recycle();
                }
                break;
            }
            case "Enter": {
                AccessibilityNodeInfo node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                boolean done = false;
                if (node != null) {
                    if (android.os.Build.VERSION.SDK_INT >= 30) {
                        done = node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
                    }
                    node.recycle();
                }
                if (!done) insertText("\n");
                break;
            }
            case "Delete": {
                // Xóa xuôi một ký tự hiển thị sau con trỏ.
                AccessibilityNodeInfo node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                if (node != null && node.isEditable()) {
                    CharSequence cur = node.getText();
                    String existing = cur == null ? "" : cur.toString();
                    int selStart = node.getTextSelectionStart();
                    int selEnd = node.getTextSelectionEnd();
                    String next = null;
                    int caret = -1;
                    if (selStart >= 0 && selEnd > selStart
                            && selEnd <= existing.length()) {
                        next = existing.substring(0, selStart)
                                + existing.substring(selEnd);
                        caret = selStart;
                    } else if (selStart >= 0 && selStart < existing.length()) {
                        java.text.BreakIterator it = java.text.BreakIterator
                                .getCharacterInstance();
                        it.setText(existing);
                        int to = it.following(selStart);
                        if (to == java.text.BreakIterator.DONE) {
                            to = existing.length();
                        }
                        next = existing.substring(0, selStart)
                                + existing.substring(to);
                        caret = selStart;
                    }
                    if (next != null) {
                        Bundle args = new Bundle();
                        args.putCharSequence(AccessibilityNodeInfo
                                .ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, next);
                        if (node.performAction(
                                AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                            Bundle sel = new Bundle();
                            sel.putInt(AccessibilityNodeInfo
                                    .ACTION_ARGUMENT_SELECTION_START_INT, caret);
                            sel.putInt(AccessibilityNodeInfo
                                    .ACTION_ARGUMENT_SELECTION_END_INT, caret);
                            node.performAction(
                                    AccessibilityNodeInfo.ACTION_SET_SELECTION, sel);
                        }
                    }
                    node.recycle();
                }
                break;
            }
            case "Escape":
                performGlobalAction(GLOBAL_ACTION_BACK);
                break;
            default:
                break;
        }
    }
}
