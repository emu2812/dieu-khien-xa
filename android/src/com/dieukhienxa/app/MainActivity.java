package com.dieukhienxa.app;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.PowerManager;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.security.SecureRandom;

public class MainActivity extends Activity {

    private static final int REQ_CAPTURE = 1001;
    private static final int REQ_FILE = 1002;
    private final SecureRandom random = new SecureRandom();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private TextView codeView, passView, hostStatus, modeView;
    private Button startBtn, stopBtn, accessBtn, sendFileBtn, newCodeBtn, saveFixedBtn, batteryBtn;
    private EditText codeInput, passInput, fixedCodeInput, fixedPassInput;
    private Switch fixedSwitch;
    private LinearLayout fixedBox;
    private String code, pass;
    private boolean fixedMode;
    private boolean suppressSwitchEvent;

    private static final String PREFS = "dieukhienxa";
    private static final String KEY_FIXED_ON = "fixed_on";
    private static final String KEY_FIXED_CODE = "fixed_code";
    private static final String KEY_FIXED_PASS = "fixed_pass";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        loadCodes();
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

    private SharedPreferences prefs() {
        return getSharedPreferences(PREFS, MODE_PRIVATE);
    }

    private static boolean validFixedCode(String c) {
        return c != null && c.matches("\\d{6}");
    }

    private static boolean validFixedPass(String p) {
        return p != null && p.matches("\\d{4,8}");
    }

    // Mã cố định đã lưu thì dùng lại mọi lần mở app; chưa có thì mã ngẫu nhiên.
    private void loadCodes() {
        SharedPreferences sp = prefs();
        String fc = sp.getString(KEY_FIXED_CODE, "");
        String fp = sp.getString(KEY_FIXED_PASS, "");
        fixedMode = sp.getBoolean(KEY_FIXED_ON, false)
                && validFixedCode(fc) && validFixedPass(fp);
        if (fixedMode) {
            code = fc;
            pass = fp;
        } else {
            regenerateCodes();
        }
    }

    // Kiểm tra + lưu mã cố định từ ô nhập; đúng thì áp dụng ngay làm mã chờ kết nối.
    private boolean applyFixedFromInputs() {
        String fc = fixedCodeInput.getText().toString().trim();
        String fp = fixedPassInput.getText().toString().trim();
        if (!validFixedCode(fc)) {
            toast("Mã cố định phải gồm đúng 6 chữ số");
            fixedCodeInput.requestFocus();
            return false;
        }
        if (!validFixedPass(fp)) {
            toast("Mật khẩu cố định phải gồm 4 đến 8 chữ số");
            fixedPassInput.requestFocus();
            return false;
        }
        prefs().edit()
                .putBoolean(KEY_FIXED_ON, true)
                .putString(KEY_FIXED_CODE, fc)
                .putString(KEY_FIXED_PASS, fp)
                .apply();
        fixedMode = true;
        code = fc;
        pass = fp;
        refreshCodeViews();
        return true;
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

        modeView = label("", 15, true);
        modeView.setGravity(Gravity.CENTER);
        root.addView(modeView, lp(8));
        refreshCodeViews();

        fixedSwitch = new Switch(this);
        fixedSwitch.setText("Dùng mã cố định");
        fixedSwitch.setTextSize(16);
        fixedSwitch.setChecked(fixedMode);
        root.addView(fixedSwitch, lp(16));

        fixedBox = new LinearLayout(this);
        fixedBox.setOrientation(LinearLayout.VERTICAL);
        fixedBox.setVisibility(fixedMode ? View.VISIBLE : View.GONE);
        fixedCodeInput = new EditText(this);
        fixedCodeInput.setHint("Mã cố định 6 số");
        fixedCodeInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        fixedCodeInput.setTextSize(20);
        fixedBox.addView(fixedCodeInput, lp(8));
        fixedPassInput = new EditText(this);
        fixedPassInput.setHint("Mật khẩu cố định 4-8 số");
        fixedPassInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        fixedPassInput.setTextSize(20);
        fixedBox.addView(fixedPassInput, lp(8));
        saveFixedBtn = button("Lưu mã cố định");
        saveFixedBtn.setOnClickListener(v -> {
            if (HostService.running) {
                toast("Hãy bấm Dừng trước khi đổi mã cố định");
                return;
            }
            if (applyFixedFromInputs()) {
                toast("Đã lưu mã cố định — mọi lần mở app đều dùng mã này");
            }
        });
        fixedBox.addView(saveFixedBtn, lp(8));
        root.addView(fixedBox);
        if (fixedMode) {
            fixedCodeInput.setText(code);
            fixedPassInput.setText(pass);
        }
        fixedSwitch.setOnCheckedChangeListener((btn, checked) -> {
            if (suppressSwitchEvent) return;
            if (HostService.running) {
                toast("Hãy bấm Dừng trước khi đổi chế độ mã");
                suppressSwitchEvent = true;
                fixedSwitch.setChecked(fixedMode);
                suppressSwitchEvent = false;
                return;
            }
            fixedBox.setVisibility(checked ? View.VISIBLE : View.GONE);
            if (checked) {
                // Chưa lưu thì vẫn dùng mã hiện tại; bấm Lưu mới áp dụng mã cố định.
                if (fixedCodeInput.getText().toString().trim().isEmpty()) {
                    fixedCodeInput.setText(code);
                }
                if (fixedPassInput.getText().toString().trim().isEmpty()) {
                    fixedPassInput.setText(pass);
                }
                toast("Nhập mã cố định rồi bấm Lưu mã cố định");
            } else {
                prefs().edit().putBoolean(KEY_FIXED_ON, false).apply();
                fixedMode = false;
                regenerateCodes();
                refreshCodeViews();
                toast("Đã tắt mã cố định — dùng mã ngẫu nhiên");
            }
        });

        root.addView(label("Lưu ý: Android bắt xác nhận chia sẻ màn hình mỗi lần "
                + "bấm Bắt đầu, kể cả khi dùng mã cố định. App không tự phát "
                + "màn hình sau khi khởi động lại điện thoại.", 13, false), lp(12));

        newCodeBtn = button("Đổi mã mới");
        newCodeBtn.setOnClickListener(v -> {
            if (HostService.running) {
                toast("Hãy bấm Dừng trước khi đổi mã");
                return;
            }
            if (fixedMode) {
                toast("Đang dùng mã cố định — tắt công tắc mã cố định để đổi mã ngẫu nhiên");
                return;
            }
            regenerateCodes();
            refreshCodeViews();
        });
        root.addView(newCodeBtn, lp(16));
        refreshCodeViews();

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

        root.addView(label("Chạy nền: khi đã bấm Bắt đầu, app giữ kết nối kể cả "
                + "khi đóng app khỏi danh sách gần đây hoặc tắt màn hình. "
                + "Để hệ thống không giết app chạy nền, hãy cho phép app bỏ qua "
                + "tối ưu pin:", 13, false), lp(20));
        batteryBtn = button("Cho phép chạy nền (bỏ qua tối ưu pin)");
        batteryBtn.setOnClickListener(v -> requestBatteryExemption());
        root.addView(batteryBtn, lp(8));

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
        passInput.setHint("Mật khẩu 4-8 số");
        passInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        passInput.setTextSize(22);
        root.addView(passInput, lp(12));

        Button connectBtn = button("Kết nối điều khiển");
        connectBtn.setOnClickListener(v -> {
            String c = codeInput.getText().toString().trim();
            String p = passInput.getText().toString().trim();
            if (!validFixedCode(c) || !validFixedPass(p)) {
                toast("Mã phải đủ 6 số, mật khẩu từ 4 đến 8 số");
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
        if (modeView != null) {
            modeView.setText(fixedMode
                    ? "Đang dùng: MÃ CỐ ĐỊNH (giữ nguyên mọi lần mở app)"
                    : "Đang dùng: mã ngẫu nhiên (đổi mỗi lần mở app)");
        }
        if (newCodeBtn != null) newCodeBtn.setEnabled(!fixedMode);
    }

    private void startHost() {
        if (fixedSwitch != null && fixedSwitch.isChecked() && !applyFixedFromInputs()) {
            return;
        }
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
            if (batteryBtn != null) {
                batteryBtn.setText(batteryExempt()
                        ? "Chạy nền: ĐÃ BỎ QUA TỐI ƯU PIN ✓"
                        : "Cho phép chạy nền (bỏ qua tối ưu pin)");
            }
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

    private boolean batteryExempt() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Exception e) {
            return false;
        }
    }

    private void requestBatteryExemption() {
        if (batteryExempt()) {
            toast("App đã được bỏ qua tối ưu pin — chạy nền ổn");
            return;
        }
        try {
            Intent i = new Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(
                        Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                toast("Tìm “Điều Khiển Xa” rồi chọn Không tối ưu");
            } catch (Exception e2) {
                toast("Máy này không mở được cài đặt tối ưu pin");
            }
        }
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(statusTicker);
        super.onDestroy();
    }
}
