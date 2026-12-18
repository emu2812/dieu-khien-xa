package com.dieukhienxa.app;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.security.SecureRandom;

public class MainActivity extends Activity {

    private static final int REQ_CAPTURE = 1001;
    private static final int REQ_FILE = 1002;
    private final SecureRandom random = new SecureRandom();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private TextView codeView, passView, hostStatus;
    private Button startBtn, stopBtn, accessBtn, sendFileBtn;
    private EditText codeInput, passInput;
    private String code, pass;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        regenerateCodes();
        buildUi();
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 7);
        }
        ui.post(statusTicker);
    }

    private void regenerateCodes() {
        code = String.format("%06d", random.nextInt(1000000));
        pass = String.format("%04d", random.nextInt(10000));
    }

    private TextView label(String s, int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(Color.rgb(17, 24, 39));
        return t;
    }

    private Button button(String s) {
        Button b = new Button(this);
        b.setText(s);
        b.setTextSize(16);
        return b;
    }

    private LinearLayout.LayoutParams lp(int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = top;
        return p;
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(48, 48, 48, 48);
        scroll.addView(root);

        TextView title = label("Điều Khiển Xa", 28, true);
        root.addView(title);
        root.addView(label("Điều khiển hai chiều điện thoại Android ↔ máy tính Windows, kiểu UltraViewer.", 14, false), lp(8));

        // ---- Host section ----
        root.addView(label("A. Cho máy khác điều khiển điện thoại này", 19, true), lp(56));
        root.addView(label("Đọc mã và mật khẩu này cho máy kia nhập:", 14, false), lp(12));

        codeView = label("", 44, true);
        codeView.setGravity(Gravity.CENTER);
        codeView.setLetterSpacing(0.15f);
        root.addView(codeView, lp(8));
        passView = label("", 30, true);
        passView.setGravity(Gravity.CENTER);
        passView.setLetterSpacing(0.15f);
        root.addView(passView, lp(4));
        refreshCodeViews();

        Button newCodeBtn = button("Đổi mã mới");
        newCodeBtn.setOnClickListener(v -> {
            if (HostService.running) {
                toast("Hãy bấm Dừng trước khi đổi mã");
                return;
            }
            regenerateCodes();
            refreshCodeViews();
        });
        root.addView(newCodeBtn, lp(16));

        accessBtn = button("1. Bật quyền trợ năng (để máy kia chạm/vuốt được)");
        accessBtn.setOnClickListener(v -> {
            toast("Tìm “Điều Khiển Xa” rồi bật lên");
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        });
        root.addView(accessBtn, lp(16));

        startBtn = button("2. Bắt đầu chia sẻ màn hình");
        startBtn.setOnClickListener(v -> startHost());
        root.addView(startBtn, lp(12));

        stopBtn = button("Dừng chia sẻ");
        stopBtn.setOnClickListener(v -> {
            stopService(new Intent(this, HostService.class));
            toast("Đã dừng");
        });
        root.addView(stopBtn, lp(12));

        sendFileBtn = button("📁 Gửi file sang máy kia");
        sendFileBtn.setOnClickListener(v -> {
            if (!HostService.running || !HostService.peerOn) {
                toast("Máy kia chưa kết nối");
                return;
            }
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_FILE);
        });
        root.addView(sendFileBtn, lp(12));

        hostStatus = label("", 15, false);
        root.addView(hostStatus, lp(16));

        // ---- Viewer section ----
        root.addView(label("B. Điều khiển máy khác", 19, true), lp(64));
        root.addView(label("Nhập mã và mật khẩu hiển thị trên máy kia:", 14, false), lp(12));

        codeInput = new EditText(this);
        codeInput.setHint("Mã 6 số");
        codeInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        codeInput.setTextSize(22);
        root.addView(codeInput, lp(12));

        passInput = new EditText(this);
        passInput.setHint("Mật khẩu 4 số");
        passInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        passInput.setTextSize(22);
        root.addView(passInput, lp(12));

        Button connectBtn = button("Kết nối điều khiển");
        connectBtn.setOnClickListener(v -> {
            String c = codeInput.getText().toString().trim();
            String p = passInput.getText().toString().trim();
            if (c.length() != 6 || p.length() != 4) {
                toast("Mã phải đủ 6 số, mật khẩu đủ 4 số");
                return;
            }
            Intent i = new Intent(this, ViewerActivity.class);
            i.putExtra("code", c);
            i.putExtra("pass", p);
            startActivity(i);
        });
        root.addView(connectBtn, lp(16));

        setContentView(scroll);
    }

    private void refreshCodeViews() {
        codeView.setText("Mã: " + code);
        passView.setText("Mật khẩu: " + pass);
    }

    private void startHost() {
        // Optional: lets the other side hear this phone (API 29+).
        // Denied is fine — screen sharing still works without audio.
        if (Build.VERSION.SDK_INT >= 29
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 8);
        }
        if (!ControlAccessibilityService.isEnabled()) {
            toast("Chưa bật quyền trợ năng — máy kia sẽ chỉ xem được, không chạm được");
        }
        MediaProjectionManager mpm =
                (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE) {
            if (resultCode == RESULT_OK && data != null) {
                Uri uri = data.getData();
                if (uri != null) HostService.sendFile(uri);
            }
            return;
        }
        if (requestCode != REQ_CAPTURE) return;
        if (resultCode != RESULT_OK || data == null) {
            toast("Bạn chưa cho phép chia sẻ màn hình");
            return;
        }
        HostService.code = code;
        HostService.pass = pass;
        HostService.projectionResultCode = resultCode;
        HostService.projectionData = data;
        Intent svc = new Intent(this, HostService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc);
        else startService(svc);
        toast("Đang chia sẻ — đọc mã cho máy kia");
    }

    private final Runnable statusTicker = new Runnable() {
        @Override public void run() {
            boolean access = ControlAccessibilityService.isEnabled();
            accessBtn.setText(access
                    ? "1. Quyền trợ năng: ĐÃ BẬT ✓"
                    : "1. Bật quyền trợ năng (để máy kia chạm/vuốt được)");
            startBtn.setEnabled(!HostService.running);
            stopBtn.setEnabled(HostService.running);
            sendFileBtn.setEnabled(HostService.running && HostService.peerOn);
            if (HostService.running) {
                hostStatus.setText("Trạng thái: " + HostService.status
                        + (HostService.fileStatus.isEmpty()
                                ? "" : "\n" + HostService.fileStatus));
            } else {
                hostStatus.setText("Trạng thái: chưa chia sẻ");
            }
            ui.postDelayed(this, 1000);
        }
    };

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(statusTicker);
        super.onDestroy();
    }
}
