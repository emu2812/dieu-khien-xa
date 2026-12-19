package com.dieukhienxa.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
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
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Map;

public class MainActivity extends Activity {

    private static final int REQ_CAPTURE = 1001;
    private static final int REQ_FILE = 1002;
    private static final int REQ_FOLDER = 1003;
    private final SecureRandom random = new SecureRandom();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private TextView codeView, passView, hostStatus, modeView, securityStatus, securitySummary;
    private Button startBtn, stopBtn, accessBtn, sendFileBtn, sendFolderBtn, newCodeBtn, saveFixedBtn, batteryBtn;
    // Đợt 4 (v9)
    private Button inviteBtn, historyBtn;
    private int lastInviteSeq, lastHistorySeq;
    private Button updateBtn, installUpdateBtn;
    private TextView updateStatus;
    private long latestVersionCode;
    private String latestVersionName = "", latestUrl = "";
    private boolean updateBusy;
    private EditText codeInput, passInput, fixedCodeInput, fixedPassInput;
    private Switch fixedSwitch, askSwitch;
    // Đợt 1 (v6)
    private ImageView qrView;
    private TextView qrLinkView, hostChatLog;
    private LinearLayout acceptRow, hostChatBox, addressBox;
    private EditText hostChatInput, addrNameInput;
    private EditText wolMacInput;
    private TextView wolStatus;
    private String lastQrKey = "";
    private String lastChatShown = "\u0000";
    private String lastHostStatusShown = "\u0000";
    private String lastBatteryShown = "\u0000";
    private static final java.util.regex.Pattern INVITE_PATTERN =
            java.util.regex.Pattern.compile("invite=([0-9]{6}-[A-Za-z0-9]{10})");
    private LinearLayout fixedBox;
    private LinearLayout hostSection, viewerSection;
    private String code, pass;
    private boolean fixedMode;
    private boolean suppressSwitchEvent;

    private static final String PREFS = "dieukhienxa";
    private static final String KEY_FIXED_ON = "fixed_on";
    private static final String KEY_FIXED_CODE = "fixed_code";
    private static final String KEY_FIXED_PASS = "fixed_pass";
    private static final String KEY_ASK_ACCEPT = "ask_accept";
    private static final String KEY_ADDRESS_BOOK = "address_book";
    private static final String KEY_WOL_MAC = "wol_mac";
    // Đợt 6 (v11): trạng thái online danh bạ (mã -> online), kiểm tra
    // nền qua POST /api/online khi mở màn hình chính/đổi danh bạ.
    private final Map<String, Boolean> onlineMap = new HashMap<>();
    private long lastOnlineCheckAt;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Color.WHITE);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        loadCodes();
        buildUi();
        // 11.2: không xin quyền ngay khi mở app. Quyền thông báo/micro
        // chỉ xin đúng lúc bắt đầu chia sẻ/kết nối, từng hộp một.
        ui.post(statusTicker);
        checkAddressBookOnline();
        checkUpdate(true); // kiểm tra lặng lẽ, chỉ báo khi có bản mới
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

    // ---- Hệ thiết kế 10.3: trắng sạch, một màu nhấn, không hộp lồng ----
    static final int INK = Color.rgb(17, 17, 17);
    static final int MUTED = Color.rgb(138, 138, 138);
    static final int ACCENT = Color.rgb(37, 99, 235);
    static final int FILL = Color.rgb(245, 245, 245);

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private TextView label(String s, int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(INK);
        return t;
    }

    private TextView muted(String s, int sp) {
        TextView t = label(s, sp, false);
        t.setTextColor(MUTED);
        return t;
    }

    /** Nút chữ phẳng: không hộp, màu nhấn. */
    private Button button(String s) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTextColor(ACCENT);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(4), dp(10), dp(4), dp(10));
        b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_pressed}, rounded(FILL, 10));
        bg.addState(new int[]{}, rounded(Color.TRANSPARENT, 10));
        b.setBackground(bg);
        b.setStateListAnimator(null);
        return b;
    }

    /** Nút chính duy nhất mỗi khối: to, toàn bề ngang, màu nhấn. */
    private Button primaryButton(String s) {
        Button b = button(s);
        b.setTextSize(17);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(Color.WHITE);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(16), dp(16), dp(16), dp(16));
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_pressed},
                rounded(Color.rgb(29, 78, 216), 14));
        bg.addState(new int[]{}, rounded(ACCENT, 14));
        b.setBackground(bg);
        return b;
    }

    private EditText input(String hint) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setTextSize(17);
        e.setTextColor(INK);
        e.setHintTextColor(MUTED);
        e.setBackground(rounded(FILL, 12));
        e.setPadding(dp(16), dp(14), dp(16), dp(14));
        e.setSingleLine(true);
        e.setFocusable(true);
        e.setFocusableInTouchMode(true);
        e.setSelectAllOnFocus(true);
        e.setMinHeight(dp(56));
        e.setOnClickListener(v -> {
            e.requestFocus();
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager)
                            getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(e,
                    android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
        });
        return e;
    }

    private LinearLayout.LayoutParams lp(int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(top);
        return p;
    }

    // Một nút "Thêm" duy nhất cho mỗi khối: bấm mới hiện phần phụ.
    private LinearLayout collapsible(LinearLayout root, String title) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setVisibility(View.GONE);
        attachCollapsible(root, title, box);
        return box;
    }

    private void attachCollapsible(LinearLayout root, String title,
                                   LinearLayout box) {
        Button head = button(title);
        head.setTextColor(MUTED);
        head.setTextSize(14);
        head.setGravity(Gravity.CENTER);
        head.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        head.setOnClickListener(v -> {
            boolean show = box.getVisibility() != View.VISIBLE;
            box.setVisibility(show ? View.VISIBLE : View.GONE);
            head.setText(show ? "Thu gọn" : title);
        });
        root.addView(head, lp(4));
        root.addView(box);
    }

    private void tintSwitch(Switch sw) {
        sw.setTextColor(INK);
        sw.setThumbTintList(new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{Color.WHITE, Color.WHITE}));
        sw.setTrackTintList(new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{ACCENT, Color.rgb(209, 209, 209)}));
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.WHITE);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);
        root.setPadding(dp(24), dp(20), dp(24), dp(32));
        scroll.addView(root);

        TextView title = label("Điều Khiển Xa", 22, true);

        // ---- Cập nhật ----
        LinearLayout updateRow = new LinearLayout(this);
        updateRow.addView(title);
        updateRow.setOrientation(LinearLayout.HORIZONTAL);
        updateRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView versionView = muted("  v" + currentVersionName(), 13);
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        updateRow.addView(versionView, vp);
        updateBtn = button("Cập nhật");
        // Nút cập nhật là nút quan trọng: viên thuốc nền xám, chữ đậm,
        // vùng chạm cao, nhìn thấy ngay cạnh tên app + phiên bản.
        updateBtn.setTypeface(Typeface.DEFAULT_BOLD);
        updateBtn.setTextSize(15);
        updateBtn.setPadding(dp(16), dp(10), dp(16), dp(10));
        updateBtn.setMinHeight(dp(48));
        updateBtn.setMinimumHeight(dp(48));
        StateListDrawable updBg = new StateListDrawable();
        updBg.addState(new int[]{android.R.attr.state_pressed},
                rounded(Color.rgb(229, 231, 235), 999));
        updBg.addState(new int[]{}, rounded(FILL, 999));
        updateBtn.setBackground(updBg);
        updateBtn.setOnClickListener(v -> checkUpdate(false));
        updateRow.addView(updateBtn);
        root.addView(updateRow, lp(0));
        updateStatus = muted("", 13);
        updateStatus.setVisibility(View.GONE);
        root.addView(updateStatus, lp(2));
        installUpdateBtn = primaryButton("Cài bản mới");
        installUpdateBtn.setVisibility(View.GONE);
        installUpdateBtn.setOnClickListener(v -> downloadAndInstall());
        root.addView(installUpdateBtn, lp(8));

        hostSection = new LinearLayout(this);
        hostSection.setOrientation(LinearLayout.VERTICAL);
        root.addView(hostSection);
        viewerSection = new LinearLayout(this);
        viewerSection.setOrientation(LinearLayout.VERTICAL);
        root.addView(viewerSection);

        // ---- Host section ----
        hostSection.addView(label("Máy của tôi", 20, true), lp(28));

        TextView codeCap = muted("Mã", 13);
        codeCap.setGravity(Gravity.CENTER);
        hostSection.addView(codeCap, lp(16));
        codeView = label("", 44, true);
        codeView.setGravity(Gravity.CENTER);
        codeView.setLetterSpacing(0.12f);
        hostSection.addView(codeView, lp(2));
        TextView passCap = muted("Mật khẩu", 13);
        passCap.setGravity(Gravity.CENTER);
        hostSection.addView(passCap, lp(14));
        passView = label("", 24, true);
        passView.setGravity(Gravity.CENTER);
        passView.setLetterSpacing(0.12f);
        hostSection.addView(passView, lp(2));

        modeView = muted("", 12);
        modeView.setGravity(Gravity.CENTER);
        modeView.setVisibility(View.GONE);
        hostSection.addView(modeView, lp(8));
        refreshCodeViews();

        LinearLayout hostMore = new LinearLayout(this);
        hostMore.setOrientation(LinearLayout.VERTICAL);
        hostMore.setVisibility(View.GONE);
        LinearLayout qrBox = hostMore;
        qrView = new ImageView(this);
        LinearLayout.LayoutParams qrP = new LinearLayout.LayoutParams(dp(220), dp(220));
        qrP.topMargin = dp(16);
        qrP.gravity = Gravity.CENTER_HORIZONTAL;
        qrView.setLayoutParams(qrP);
        qrView.setBackgroundColor(Color.WHITE);
        qrBox.addView(qrView);
        qrLinkView = muted("", 12);
        qrBox.addView(qrLinkView, lp(4));
        Button copyLinkBtn = button("Sao chép link");
        copyLinkBtn.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager)
                    getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("dkx", connectLink()));
                toast("Đã sao chép link kết nối");
            }
        });
        qrBox.addView(copyLinkBtn, lp(6));
        refreshQr();

        LinearLayout fixedSection = new LinearLayout(this);
        fixedSection.setOrientation(LinearLayout.VERTICAL);
        hostSection.addView(fixedSection);
        fixedSection.addView(label("Bảo mật", 15, true), lp(20));
        fixedSwitch = new Switch(this);
        fixedSwitch.setText("Mã cố định");
        fixedSwitch.setTextSize(16);
        tintSwitch(fixedSwitch);
        fixedSwitch.setChecked(fixedMode);
        fixedSection.addView(fixedSwitch, lp(6));

        fixedBox = new LinearLayout(this);
        fixedBox.setOrientation(LinearLayout.VERTICAL);
        fixedBox.setVisibility(fixedMode ? View.VISIBLE : View.GONE);
        fixedCodeInput = input("Mã cố định 6 số");
        fixedCodeInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        fixedCodeInput.setTextSize(17);
        fixedBox.addView(fixedCodeInput, lp(8));
        fixedPassInput = input("Đặt mật khẩu cố định 4-8 số");
        fixedPassInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        fixedPassInput.setTextSize(17);
        fixedBox.addView(fixedPassInput, lp(8));
        saveFixedBtn = button("Lưu mã và mật khẩu");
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
        Button changePassBtn = button("Đổi mật khẩu");
        changePassBtn.setOnClickListener(v -> {
            if (HostService.running) {
                toast("Hãy bấm Dừng trước khi đổi mật khẩu");
                return;
            }
            String np = String.format("%06d", random.nextInt(1000000));
            fixedPassInput.setText(np);
            if (fixedMode) {
                if (applyFixedFromInputs()) {
                    toast("Đã đổi và lưu mật khẩu mới — tắt/mở app vẫn giữ nguyên");
                }
            } else {
                pass = np;
                refreshCodeViews();
                toast("Đã đổi mật khẩu phiên này — bật Mã cố định rồi Lưu để giữ khi mở lại");
            }
        });
        fixedBox.addView(changePassBtn, lp(8));
        fixedSection.addView(fixedBox);
        securityStatus = muted("", 13);
        securityStatus.setGravity(Gravity.CENTER);
        fixedSection.addView(securityStatus, lp(8));
        securitySummary = muted("", 13);
        securitySummary.setGravity(Gravity.CENTER);
        fixedSection.addView(securitySummary, lp(4));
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

        askSwitch = new Switch(this);
        askSwitch.setText("Hỏi trước khi cho vào");
        askSwitch.setTextSize(16);
        tintSwitch(askSwitch);
        askSwitch.setChecked(prefs().getBoolean(KEY_ASK_ACCEPT, false));
        askSwitch.setOnCheckedChangeListener((btn, checked) -> {
            prefs().edit().putBoolean(KEY_ASK_ACCEPT, checked).apply();
            refreshSecuritySummary();
            toast(checked
                    ? "Bật: máy kia vào phải chờ bạn bấm Chấp nhận"
                    : "Tắt: ai có mã + mật khẩu là vào thẳng");
        });
        hostMore.addView(askSwitch, lp(8));

        // Đợt 6 (v11): hồ sơ quyền cho người kết nối vào máy này.
        hostMore.addView(muted("Quyền người kết nối", 13), lp(20));
        RadioGroup profileGroup = new RadioGroup(this);
        profileGroup.setOrientation(RadioGroup.VERTICAL);
        String[] profileNames = {"Chỉ xem", "Hỗ trợ", "Toàn quyền"};
        for (int i = 0; i < profileNames.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setText(profileNames[i]);
            rb.setTextSize(16);
            rb.setTextColor(INK);
            rb.setButtonTintList(ColorStateList.valueOf(ACCENT));
            rb.setId(i + 1); // id = hồ sơ + 1 (0 là id không hợp lệ)
            profileGroup.addView(rb);
        }
        int curProfile = prefs().getInt(HostService.KEY_HOST_PROFILE,
                HostService.PROFILE_FULL);
        if (curProfile < HostService.PROFILE_VIEW
                || curProfile > HostService.PROFILE_FULL) {
            curProfile = HostService.PROFILE_FULL;
        }
        profileGroup.check(curProfile + 1);
        TextView profileDesc = muted("", 12);
        profileDesc.setText(profileDescription(curProfile));
        profileGroup.setOnCheckedChangeListener((group, checkedId) -> {
            int profile = checkedId - 1;
            prefs().edit().putInt(HostService.KEY_HOST_PROFILE, profile).apply();
            profileDesc.setText(profileDescription(profile));
            refreshSecuritySummary();
            HostService.refreshProfileUi();
            toast("Hồ sơ quyền: " + profileNames[profile]
                    + " (áp dụng ngay, kể cả phiên đang chạy)");
        });
        hostMore.addView(profileGroup, lp(4));
        hostMore.addView(profileDesc, lp(2));
        refreshSecuritySummary();
        refreshCodeViews();

        newCodeBtn = button("Đổi mã");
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
        hostMore.addView(newCodeBtn, lp(10));
        refreshCodeViews();

        accessBtn = button("Bật trợ năng");
        accessBtn.setOnClickListener(v -> {
            toast("Tìm “Điều Khiển Xa” rồi bật lên");
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        });
        hostSection.addView(accessBtn, lp(20));

        startBtn = primaryButton("Bắt đầu");
        startBtn.setOnClickListener(v -> startHost());
        hostSection.addView(startBtn, lp(20));

        stopBtn = primaryButton("Dừng");
        stopBtn.setOnClickListener(v -> {
            stopService(new Intent(this, HostService.class));
            toast("Đã dừng");
        });
        hostSection.addView(stopBtn, lp(20));

        attachCollapsible(hostSection, "Thêm", hostMore);
        sendFileBtn = button("Gửi file");
        sendFileBtn.setOnClickListener(v -> {
            if (!HostService.running || !HostService.peerOn) {
                toast("Máy kia chưa kết nối");
                return;
            }
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            startActivityForResult(i, REQ_FILE);
        });
        hostMore.addView(sendFileBtn, lp(8));

        sendFolderBtn = button("Gửi thư mục");
        sendFolderBtn.setOnClickListener(v -> {
            if (!HostService.running || !HostService.peerOn) {
                toast("Máy kia chưa kết nối");
                return;
            }
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE),
                    REQ_FOLDER);
        });
        hostMore.addView(sendFolderBtn, lp(6));

        // Đợt 4 (v9): link hỗ trợ một lần + lịch sử kết nối (chỉ khi đang chia sẻ).
        inviteBtn = button("Link hỗ trợ một lần");
        inviteBtn.setOnClickListener(v -> {
            if (!HostService.running) {
                toast("Hãy bấm Bắt đầu chia sẻ màn hình trước");
                return;
            }
            toast("Đang tạo link hỗ trợ một lần…");
            HostService.requestInvite();
        });
        hostMore.addView(inviteBtn, lp(6));
        historyBtn = button("Lịch sử");
        historyBtn.setOnClickListener(v -> {
            if (!HostService.running) {
                toast("Hãy bấm Bắt đầu chia sẻ màn hình trước");
                return;
            }
            toast("Đang tải lịch sử kết nối…");
            HostService.requestHistory();
        });
        hostMore.addView(historyBtn, lp(6));
        lastInviteSeq = HostService.inviteSeq;
        lastHistorySeq = HostService.historySeq;

        batteryBtn = button("Chạy nền");
        batteryBtn.setOnClickListener(v -> requestBatteryExemption());
        hostMore.addView(batteryBtn, lp(6));

        hostStatus = muted("", 13);
        hostStatus.setGravity(Gravity.CENTER);
        hostSection.addView(hostStatus, lp(10));

        acceptRow = new LinearLayout(this);
        acceptRow.setOrientation(LinearLayout.HORIZONTAL);
        acceptRow.setVisibility(View.GONE);
        Button acceptBtn = primaryButton("Chấp nhận");
        acceptBtn.setOnClickListener(v -> HostService.answerAccept(true));
        LinearLayout.LayoutParams accP = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        acceptRow.addView(acceptBtn, accP);
        Button rejectBtn = button("Từ chối");
        rejectBtn.setOnClickListener(v -> HostService.answerAccept(false));
        LinearLayout.LayoutParams rejP = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        acceptRow.addView(rejectBtn, rejP);
        hostSection.addView(acceptRow, lp(12));

        hostChatBox = new LinearLayout(this);
        hostChatBox.setOrientation(LinearLayout.VERTICAL);
        hostChatBox.setVisibility(View.GONE);
        hostChatBox.addView(muted("Chat", 13), lp(16));
        hostChatLog = label("", 15, false);
        hostChatBox.addView(hostChatLog, lp(8));
        LinearLayout hostChatRow = new LinearLayout(this);
        hostChatRow.setOrientation(LinearLayout.HORIZONTAL);
        hostChatInput = input("Nhắn tin");
        LinearLayout.LayoutParams hcp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 3f);
        hostChatRow.addView(hostChatInput, hcp);
        Button hostChatSend = button("Gửi");
        hostChatSend.setOnClickListener(v -> {
            String text = hostChatInput.getText().toString();
            if (!text.trim().isEmpty()) {
                HostService.sendChat(text);
                hostChatInput.setText("");
            }
        });
        hostChatRow.addView(hostChatSend);
        hostChatBox.addView(hostChatRow, lp(8));
        hostMore.addView(hostChatBox);

        // ---- Viewer section ----
        viewerSection.addView(label("Hỗ trợ người khác", 20, true), lp(36));

        codeInput = input("Mã 6 số hoặc link mời");
        codeInput.setGravity(Gravity.CENTER);
        codeInput.setTextSize(20);
        // Không khóa bàn phím số: ô này còn nhận link mời dán vào (v9).
        codeInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        codeInput.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT);
        codeInput.setTextSize(19);
        viewerSection.addView(codeInput, lp(12));

        passInput = input("Mật khẩu");
        passInput.setGravity(Gravity.CENTER);
        passInput.setTextSize(20);
        passInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        passInput.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        passInput.setTextSize(19);
        viewerSection.addView(passInput, lp(10));

        Button connectBtn = primaryButton("Kết nối");
        connectBtn.setOnClickListener(v -> {
            String c = codeInput.getText().toString().trim();
            String p = passInput.getText().toString().trim();
            // Đợt 4 (v9): dán link mời/token dạng <mã>-<10 ký tự> thì
            // tách mã + token, kết nối không cần mật khẩu.
            String token = parseInviteToken(c);
            if (token != null) {
                Intent i = new Intent(this, ViewerActivity.class);
                i.putExtra("code", token.substring(0, 6));
                i.putExtra("invite", token);
                startActivity(i);
                return;
            }
            if (!validFixedCode(c) || !validFixedPass(p)) {
                toast("Mã phải đủ 6 số, mật khẩu từ 4 đến 8 số — "
                        + "hoặc dán link mời một lần vào ô mã");
                return;
            }
            Intent i = new Intent(this, ViewerActivity.class);
            i.putExtra("code", c);
            i.putExtra("pass", p);
            startActivity(i);
        });
        viewerSection.addView(connectBtn, lp(14));

        // Danh bạ: chỉ các máy đã lưu hiện sẵn (bấm là nối); ô đặt tên
        // + nút lưu thu vào Thêm cùng Wake-on-LAN/link phụ.
        addressBox = new LinearLayout(this);
        addressBox.setOrientation(LinearLayout.VERTICAL);
        viewerSection.addView(addressBox, lp(10));
        rebuildAddressBook();

        LinearLayout wolSection = collapsible(viewerSection, "Thêm");
        addrNameInput = input("Tên máy");
        wolSection.addView(addrNameInput, lp(6));
        Button saveAddrBtn = button("Lưu vào danh bạ");
        saveAddrBtn.setOnClickListener(v -> saveAddress());
        wolSection.addView(saveAddrBtn, lp(6));
        wolSection.addView(muted("Đánh thức máy tính", 13), lp(20));
        wolMacInput = input("Địa chỉ MAC");
        wolMacInput.setText(prefs().getString(KEY_WOL_MAC, ""));
        wolSection.addView(wolMacInput, lp(8));
        Button wolBtn = button("Đánh thức");
        wolBtn.setOnClickListener(v -> wakeOnLan());
        wolSection.addView(wolBtn, lp(8));
        wolStatus = muted("", 13);
        wolSection.addView(wolStatus, lp(6));
        Button openWebBtn = button("Trang web");
        openWebBtn.setOnClickListener(v -> startActivity(new Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://" + HostService.SERVER_HOST + "/"))));
        wolSection.addView(openWebBtn, lp(8));
        Button copyWinBtn = button("Link tải Windows");
        copyWinBtn.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager)
                    getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("dkx",
                        "https://" + HostService.SERVER_HOST + "/tai-windows"));
                toast("Đã sao chép link tải Windows");
            }
        });
        wolSection.addView(copyWinBtn, lp(6));

        setContentView(scroll);
    }

    private void refreshSecuritySummary() {
        if (securitySummary == null) return;
        String[] names = {"Chỉ xem", "Hỗ trợ", "Toàn quyền"};
        int profile = prefs().getInt(HostService.KEY_HOST_PROFILE,
                HostService.PROFILE_FULL);
        if (profile < 0 || profile > 2) profile = HostService.PROFILE_FULL;
        boolean ask = prefs().getBoolean(KEY_ASK_ACCEPT, false);
        securitySummary.setText("Quyền: " + names[profile]
                + " · Hỏi chấp nhận: " + (ask ? "Bật" : "Tắt")
                + " (đổi trong Thêm)");
    }

    private void refreshCodeViews() {
        codeView.setText(code);
        passView.setText(pass);
        if (modeView != null) {
            modeView.setText(fixedMode ? "Mã cố định" : "Mã ngẫu nhiên");
            modeView.setVisibility(View.VISIBLE);
        }
        if (securityStatus != null) {
            securityStatus.setText(fixedMode
                    ? "Đã lưu trên máy này — tắt/mở app vẫn giữ nguyên mã và mật khẩu"
                    : "Chưa lưu cố định — mã và mật khẩu đổi mỗi lần mở app");
        }
        if (newCodeBtn != null) newCodeBtn.setEnabled(!fixedMode);
        refreshQr();
    }

    private String connectLink() {
        return "https://" + HostService.SERVER_HOST
                + "/#code=" + code + "&pass=" + pass;
    }

    // Vẽ QR link kết nối (bộ mã hóa tự viết QrCode, không thư viện ngoài).
    private void refreshQr() {
        if (qrView == null) return;
        String link = connectLink();
        if (link.equals(lastQrKey)) return;
        lastQrKey = link;
        if (qrLinkView != null) qrLinkView.setText(link);
        boolean[][] matrix = QrCode.encode(link);
        if (matrix == null) {
            qrView.setImageBitmap(null);
            if (qrLinkView != null) {
                qrLinkView.setText(link + "\n(Link quá dài, không vẽ được QR — "
                        + "dùng nút Sao chép link)");
            }
            return;
        }
        int n = matrix.length;
        int quiet = 4;
        int scale = Math.max(1, 560 / (n + quiet * 2));
        int px = (n + quiet * 2) * scale;
        Bitmap bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        canvas.drawColor(Color.WHITE);
        Paint paint = new Paint();
        paint.setColor(Color.BLACK);
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                if (matrix[y][x]) {
                    canvas.drawRect((x + quiet) * scale, (y + quiet) * scale,
                            (x + quiet + 1) * scale, (y + quiet + 1) * scale, paint);
                }
            }
        }
        qrView.setImageBitmap(bmp);
    }

    /**
     * Tách token mời một lần (v9) từ link dán vào
     * (…/#invite=123456-AbCdEfGhIj) hoặc token trần dạng
     * <mã 6 số>-<10 ký tự>. Không khớp thì trả null.
     */
    static String parseInviteToken(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        java.util.regex.Matcher m = INVITE_PATTERN.matcher(s);
        if (m.find()) return m.group(1);
        if (s.matches("[0-9]{6}-[A-Za-z0-9]{10}")) return s;
        return null;
    }

    private static String profileDescription(int profile) {
        switch (profile) {
            case HostService.PROFILE_VIEW:
                return "Người kia chỉ xem hình/nghe tiếng/chat — không điều "
                        + "khiển, file, clipboard, lệnh hệ thống.";
            case HostService.PROFILE_SUPPORT:
                return "Người kia điều khiển + chat được — không file, "
                        + "clipboard, lệnh hệ thống.";
            default:
                return "Người kia dùng mọi chức năng như hiện tại.";
        }
    }

    /**
     * Danh bạ online (v11): hỏi máy chủ từng máy đã lưu có đang chờ
     * kết nối không, trên luồng nền, không chặn giao diện. Lỗi mạng/
     * offline thì chấm xám. Gọi khi mở màn hình chính và khi danh bạ đổi.
     */
    private void checkAddressBookOnline() {
        String cur = prefs().getString(KEY_ADDRESS_BOOK, "");
        if (cur.isEmpty()) return;
        lastOnlineCheckAt = System.currentTimeMillis();
        new Thread(() -> {
            for (String line : cur.split("\n")) {
                String[] parts = line.split("\t", -1);
                if (parts.length != 3) continue;
                boolean online = queryOnline(parts[1], parts[2]);
                boolean changed;
                synchronized (onlineMap) {
                    Boolean prev = onlineMap.put(parts[1], online);
                    changed = prev == null || prev != online;
                }
                if (changed) ui.post(this::rebuildAddressBook);
            }
        }, "dkx-online").start();
    }

    private boolean queryOnline(String code, String pass) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL("https://" + HostService.SERVER_HOST
                    + "/api/online").openConnection();
            c.setConnectTimeout(5000);
            c.setReadTimeout(5000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("User-Agent", "DieuKhienXa-Android");
            String body = "{\"code\":\"" + Json.esc(code)
                    + "\",\"pass\":\"" + Json.esc(pass) + "\"}";
            try (OutputStream out = c.getOutputStream()) {
                out.write(body.getBytes(StandardCharsets.UTF_8));
            }
            if (c.getResponseCode() != 200) return false;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(
                    c.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    sb.append(line);
                    if (sb.length() > 65536) {
                        throw new Exception("thông tin phiên bản quá lớn");
                    }
                }
            }
            return Json.bool(sb.toString(), "online");
        } catch (Exception e) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    // ---- Danh bạ thiết bị (lưu cục bộ: tên \t mã \t mật khẩu mỗi dòng) ----
    private void saveAddress() {
        String name = addrNameInput.getText().toString()
                .replace("\t", " ").replace("\n", " ").trim();
        String c = codeInput.getText().toString().trim();
        String p = passInput.getText().toString().trim();
        if (name.isEmpty()) {
            toast("Nhập tên máy trước đã");
            addrNameInput.requestFocus();
            return;
        }
        if (!validFixedCode(c) || !validFixedPass(p)) {
            toast("Mã phải đủ 6 số, mật khẩu từ 4 đến 8 số");
            return;
        }
        String cur = prefs().getString(KEY_ADDRESS_BOOK, "");
        StringBuilder sb = new StringBuilder();
        if (!cur.isEmpty()) {
            for (String line : cur.split("\n")) {
                String[] parts = line.split("\t", -1);
                if (parts.length == 3 && parts[1].equals(c)) continue; // ghi đè cùng mã
                if (sb.length() > 0) sb.append("\n");
                sb.append(line);
            }
        }
        if (sb.length() > 0) sb.append("\n");
        sb.append(name).append("\t").append(c).append("\t").append(p);
        prefs().edit().putString(KEY_ADDRESS_BOOK, sb.toString()).apply();
        addrNameInput.setText("");
        rebuildAddressBook();
        checkAddressBookOnline();
        toast("Đã lưu vào danh bạ: " + name);
    }

    private void rebuildAddressBook() {
        if (addressBox == null) return;
        addressBox.removeAllViews();
        String cur = prefs().getString(KEY_ADDRESS_BOOK, "");
        if (cur.isEmpty()) return;
        for (String line : cur.split("\n")) {
            final String[] parts = line.split("\t", -1);
            if (parts.length != 3) continue;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            Boolean online;
            synchronized (onlineMap) {
                online = onlineMap.get(parts[1]);
            }
            Button entry = button("●  " + parts[0]);
            entry.setTextColor(Boolean.TRUE.equals(online)
                    ? INK : MUTED);
            entry.setOnClickListener(v -> {
                codeInput.setText(parts[1]);
                passInput.setText(parts[2]);
                Intent i = new Intent(this, ViewerActivity.class);
                i.putExtra("code", parts[1]);
                i.putExtra("pass", parts[2]);
                startActivity(i);
            });
            LinearLayout.LayoutParams ep = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            row.addView(entry, ep);
            Button del = button("Xóa");
            del.setTextColor(MUTED);
            del.setTextSize(14);
            del.setOnClickListener(v -> {
                String now = prefs().getString(KEY_ADDRESS_BOOK, "");
                StringBuilder sb = new StringBuilder();
                for (String l : now.split("\n")) {
                    String[] pp = l.split("\t", -1);
                    if (pp.length == 3 && pp[1].equals(parts[1])) continue;
                    if (sb.length() > 0) sb.append("\n");
                    sb.append(l);
                }
                prefs().edit().putString(KEY_ADDRESS_BOOK, sb.toString()).apply();
                synchronized (onlineMap) {
                    onlineMap.remove(parts[1]);
                }
                rebuildAddressBook();
                checkAddressBookOnline();
                toast("Đã xóa khỏi danh bạ: " + parts[0]);
            });
            row.addView(del);
            addressBox.addView(row, lp(2));
        }
    }

    // ---------- Wake-on-LAN (v8) ----------
    private void wakeOnLan() {
        String raw = wolMacInput.getText().toString().trim();
        String hex = raw.replace(":", "").replace("-", "")
                .replace(".", "").replace(" ", "");
        if (!hex.matches("[0-9a-fA-F]{12}")) {
            toast("Địa chỉ MAC phải gồm 12 ký tự hex, ví dụ AA:BB:CC:DD:EE:FF");
            wolMacInput.requestFocus();
            return;
        }
        prefs().edit().putString(KEY_WOL_MAC, raw).apply();
        byte[] mac = new byte[6];
        for (int i = 0; i < 6; i++) {
            mac[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        wolStatus.setText("Đang gửi gói đánh thức tới " + raw + "…");
        new Thread(() -> {
            WifiManager.MulticastLock lock = null;
            try {
                try {
                    WifiManager wifi = (WifiManager) getApplicationContext()
                            .getSystemService(Context.WIFI_SERVICE);
                    if (wifi != null) {
                        lock = wifi.createMulticastLock("dkx-wol");
                        lock.setReferenceCounted(false);
                        lock.acquire();
                    }
                } catch (Exception ignored) { }
                byte[] packet = new byte[102];
                for (int i = 0; i < 6; i++) packet[i] = (byte) 0xFF;
                for (int i = 6; i < 102; i++) packet[i] = mac[(i - 6) % 6];
                InetAddress broadcast = InetAddress.getByName("255.255.255.255");
                try (DatagramSocket socket = new DatagramSocket()) {
                    socket.setBroadcast(true);
                    DatagramPacket dp = new DatagramPacket(
                            packet, packet.length, broadcast, 9);
                    for (int i = 0; i < 3; i++) {
                        socket.send(dp);
                        Thread.sleep(150);
                    }
                }
                ui.post(() -> wolStatus.setText("Đã gửi gói đánh thức tới " + raw
                        + ". Chờ máy tính khởi động rồi kết nối như thường."));
            } catch (Exception e) {
                ui.post(() -> wolStatus.setText(
                        "Gửi gói đánh thức thất bại: " + e.getMessage()));
            } finally {
                try { if (lock != null && lock.isHeld()) lock.release(); }
                catch (Exception ignored) { }
            }
        }, "dkx-wol").start();
    }

    private boolean pendingStartHost;

    private void startHost() {
        if (fixedSwitch != null && fixedSwitch.isChecked() && !applyFixedFromInputs()) {
            return;
        }
        pendingStartHost = true;
        continueStartHost();
    }

    // Xin quyền từng hộp một, đúng ngữ cảnh: thông báo (để hiện trạng
    // thái chạy nền) -> micro (tiếng máy này, không bắt buộc) -> hộp
    // chia sẻ màn hình của hệ thống. Từ chối quyền phụ vẫn chia sẻ được.
    private void continueStartHost() {
        if (!pendingStartHost) return;
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
                && !prefs().getBoolean("asked_notif", false)) {
            prefs().edit().putBoolean("asked_notif", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 7);
            return;
        }
        if (Build.VERSION.SDK_INT >= 29
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED
                && !prefs().getBoolean("asked_audio", false)) {
            prefs().edit().putBoolean("asked_audio", true).apply();
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 8);
            return;
        }
        pendingStartHost = false;
        if (!ControlAccessibilityService.isEnabled()) {
            toast("Chưa bật quyền trợ năng — máy kia sẽ chỉ xem được, không chạm được");
        }
        MediaProjectionManager mpm =
                (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
            int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 7 || requestCode == 8) continueStartHost();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FOLDER) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                HostService.sendFolder(data.getData());
            }
            return;
        }
        if (requestCode == REQ_FILE) {
            if (resultCode == RESULT_OK && data != null) {
                ClipData clip = data.getClipData();
                if (clip != null && clip.getItemCount() > 0) {
                    for (int i = 0; i < clip.getItemCount(); i++) {
                        Uri uri = clip.getItemAt(i).getUri();
                        if (uri != null) HostService.sendFile(uri);
                    }
                } else if (data.getData() != null) {
                    HostService.sendFile(data.getData());
                }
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

    @Override
    protected void onPause() {
        super.onPause();
        // Xuống nền thì dừng vòng trạng thái 1 giây: không vẽ giao
        // diện không ai nhìn, đỡ pin. onResume chạy lại ngay.
        ui.removeCallbacks(statusTicker);
    }

    @Override
    protected void onResume() {
        super.onResume();
        ui.removeCallbacks(statusTicker);
        ui.post(statusTicker);
        if (System.currentTimeMillis() - lastOnlineCheckAt > 20_000) {
            checkAddressBookOnline();
        }
    }

    private final Runnable statusTicker = new Runnable() {
        @Override public void run() {
            boolean access = ControlAccessibilityService.isEnabled();
            // Chỉ đổi visibility khi thật sự đổi: setVisibility mỗi giây
            // gây đo/vẽ lại giao diện vô ích.
            int accessVis = access ? View.GONE : View.VISIBLE;
            if (accessBtn.getVisibility() != accessVis) {
                accessBtn.setVisibility(accessVis);
            }
            int startVis = HostService.running ? View.GONE : View.VISIBLE;
            if (startBtn.getVisibility() != startVis) {
                startBtn.setVisibility(startVis);
            }
            int stopVis = HostService.running ? View.VISIBLE : View.GONE;
            if (stopBtn.getVisibility() != stopVis) {
                stopBtn.setVisibility(stopVis);
            }
            sendFileBtn.setEnabled(HostService.running && HostService.peerApproved);
            if (sendFolderBtn != null) sendFolderBtn.setEnabled(
                    HostService.running && HostService.peerApproved);
            if (inviteBtn != null) inviteBtn.setEnabled(HostService.running);
            if (historyBtn != null) historyBtn.setEnabled(HostService.running);
            if (HostService.inviteSeq != lastInviteSeq) {
                lastInviteSeq = HostService.inviteSeq;
                showInviteDialog();
            }
            if (HostService.historySeq != lastHistorySeq) {
                lastHistorySeq = HostService.historySeq;
                showHistoryDialog();
            }
            if (acceptRow != null) {
                int acceptVis = HostService.pendingAccept
                        ? View.VISIBLE : View.GONE;
                if (acceptRow.getVisibility() != acceptVis) {
                    acceptRow.setVisibility(acceptVis);
                }
            }
            if (hostChatBox != null) {
                // Chat nằm trong Thêm; khối Thêm đóng/mở quyết định hiện.
                hostChatBox.setVisibility(View.VISIBLE);
                if (!HostService.chatLog.equals(lastChatShown)) {
                    lastChatShown = HostService.chatLog;
                    hostChatLog.setText(HostService.chatLog.isEmpty()
                            ? "(chưa có tin nhắn)" : HostService.chatLog);
                }
            }
            if (batteryBtn != null) {
                String batteryText = batteryExempt()
                        ? "Chạy nền: đã bật"
                        : "Cho phép chạy nền (bỏ qua tối ưu pin)";
                if (!batteryText.equals(lastBatteryShown)) {
                    lastBatteryShown = batteryText;
                    batteryBtn.setText(batteryText);
                }
            }
            int hostVis = HostService.running ? View.VISIBLE : View.GONE;
            if (hostStatus.getVisibility() != hostVis) {
                hostStatus.setVisibility(hostVis);
            }
            if (HostService.running) {
                String hostText = HostService.status
                        + "\nĐang xem: " + HostService.viewers
                        + (HostService.fileStatus.isEmpty()
                                ? "" : "\n" + HostService.fileStatus);
                if (!hostText.equals(lastHostStatusShown)) {
                    lastHostStatusShown = hostText;
                    hostStatus.setText(hostText);
                }
            }
            ui.postDelayed(this, 1000);
        }
    };

    // Đợt 4 (v9): hộp thoại link hỗ trợ một lần + lịch sử kết nối.
    private void showInviteDialog() {
        final String link = HostService.inviteLink;
        if (link == null || link.isEmpty() || isFinishing()) return;
        new AlertDialog.Builder(this)
                .setTitle("Link hỗ trợ một lần")
                .setMessage(link + "\n\n" + HostService.inviteExpText
                        + ". Người nhận mở link bằng trình duyệt là vào "
                        + "xem/điều khiển ngay, không cần cài app. Đứt kết "
                        + "nối là link hết dùng — tạo link mới nếu cần.")
                .setPositiveButton("Sao chép link", (d, w) -> {
                    ClipboardManager cm = (ClipboardManager)
                            getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("dkx-invite", link));
                        toast("Đã sao chép link hỗ trợ một lần");
                    }
                })
                .setNeutralButton("Chia sẻ…", (d, w) -> {
                    Intent share = new Intent(Intent.ACTION_SEND);
                    share.setType("text/plain");
                    share.putExtra(Intent.EXTRA_TEXT,
                            "Mở link này để hỗ trợ điều khiển máy của tôi "
                                    + "(dùng một lần, trong 30 phút): " + link);
                    try {
                        startActivity(Intent.createChooser(share,
                                "Gửi link hỗ trợ một lần"));
                    } catch (Exception e) {
                        toast("Không mở được chia sẻ — hãy sao chép link");
                    }
                })
                .setNegativeButton("Đóng", null)
                .show();
    }

    private void showHistoryDialog() {
        if (isFinishing()) return;
        new AlertDialog.Builder(this)
                .setTitle("Lịch sử")
                .setMessage(HostService.historyText.isEmpty()
                        ? "Chưa có sự kiện nào cho mã này."
                        : HostService.historyText)
                .setPositiveButton("Đóng", null)
                .show();
    }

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


    // ---- Cập nhật app (giao thức v5) ----
    private static final String VERSION_URL =
            "https://dieu-khien-xa.nguyenhailinh140101.workers.dev/api/version";

    private long currentVersionCode() {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            if (Build.VERSION.SDK_INT >= 28) return pi.getLongVersionCode();
            return pi.versionCode;
        } catch (Exception e) {
            return 0;
        }
    }

    private String currentVersionName() {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            return pi.versionName == null ? "?" : pi.versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    // silent=true: tự kiểm tra khi mở app, chỉ hiện khi có bản mới, lỗi thì im lặng.
    private void checkUpdate(boolean silent) {
        if (updateBusy) return;
        updateBusy = true;
        if (!silent) {
            updateBtn.setEnabled(false);
            updateStatus.setVisibility(View.VISIBLE);
            updateStatus.setText("Đang kiểm tra cập nhật…");
        }
        new Thread(() -> {
            String error = null;
            long code = 0;
            String name = "", url = "";
            try {
                String body = httpGet(VERSION_URL);
                int i = body.indexOf("\"android\"");
                String part = i >= 0 ? body.substring(i) : body;
                code = (long) Json.num(part, "versionCode", 0);
                name = Json.str(part, "versionName");
                url = Json.str(part, "url");
                if (code <= 0 || url == null || url.isEmpty()) {
                    error = "Máy chủ chưa có thông tin phiên bản";
                }
            } catch (Exception e) {
                error = "Không kiểm tra được cập nhật (mạng?): " + e.getMessage();
            }
            final String fError = error;
            final long fCode = code;
            final String fName = name == null ? "" : name;
            final String fUrl = url == null ? "" : url;
            ui.post(() -> {
                updateBusy = false;
                updateBtn.setEnabled(true);
                if (fError != null) {
                    if (!silent) { updateStatus.setVisibility(View.VISIBLE); updateStatus.setText(fError); }
                    return;
                }
                if (fCode > currentVersionCode()) {
                    latestVersionCode = fCode;
                    latestVersionName = fName;
                    latestUrl = fUrl;
                    updateStatus.setVisibility(View.VISIBLE);
                    updateStatus.setText("Có bản mới " + fName
                            + " (bạn đang dùng " + currentVersionName() + ").");
                    installUpdateBtn.setText("Tải và cài đặt bản mới " + fName);
                    installUpdateBtn.setVisibility(View.VISIBLE);
                    updateBtn.setText("Có bản mới " + fName);
                } else {
                    installUpdateBtn.setVisibility(View.GONE);
                    updateBtn.setText("Cập nhật");
                    if (!silent) {
                        updateStatus.setVisibility(View.VISIBLE);
                        updateStatus.setText("Đang dùng bản mới nhất ("
                                + currentVersionName() + ").");
                    }
                }
            });
        }).start();
    }

    private String httpGet(String urlStr) throws Exception {
        HttpURLConnection c = openFollowingRedirects(urlStr);
        try {
            int status = c.getResponseCode();
            if (status != 200) throw new Exception("máy chủ trả mã " + status);
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(
                    c.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) sb.append(line);
            }
            return sb.toString();
        } finally {
            c.disconnect();
        }
    }

    private HttpURLConnection openFollowingRedirects(String urlStr) throws Exception {
        String current = urlStr;
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection c =
                    (HttpURLConnection) new URL(current).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(30000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", "DieuKhienXa-Android");
            int status = c.getResponseCode();
            if (status == 301 || status == 302 || status == 303
                    || status == 307 || status == 308) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null || loc.isEmpty()) {
                    throw new Exception("chuyển hướng thiếu địa chỉ");
                }
                current = new URL(new URL(current), loc).toString();
                continue;
            }
            return c;
        }
        throw new Exception("chuyển hướng quá nhiều lần");
    }

    private void downloadAndInstall() {
        if (updateBusy || latestUrl.isEmpty()) return;
        if (Build.VERSION.SDK_INT >= 26
                && !getPackageManager().canRequestPackageInstalls()) {
            updateStatus.setText("Cần cho phép app cài đặt bản cập nhật: "
                    + "bật \u201cCho phép từ nguồn này\u201d rồi quay lại bấm "
                    + "\u201cTải và cài đặt bản mới\u201d lần nữa.");
            try {
                Intent i = new Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
                i.setData(Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Exception e) {
                toast("Mở Cài đặt > Ứng dụng > Điều Khiển Xa > "
                        + "Cài đặt ứng dụng không rõ nguồn gốc rồi cho phép");
            }
            return;
        }
        updateBusy = true;
        updateBtn.setEnabled(false);
        installUpdateBtn.setEnabled(false);
        updateStatus.setText("Đang tải bản mới " + latestVersionName + "… 0%");
        final String url = latestUrl;
        new Thread(() -> {
            String error = null;
            try {
                File dir = ApkProvider.updateDir(this);
                File tmp = new File(dir, ApkProvider.APK_NAME + ".tmp");
                File dst = new File(dir, ApkProvider.APK_NAME);
                HttpURLConnection c = openFollowingRedirects(url);
                try {
                    int status = c.getResponseCode();
                    if (status != 200) {
                        throw new Exception("máy chủ trả mã " + status);
                    }
                    long total = c.getContentLengthLong();
                    long done = 0;
                    int lastPct = -1;
                    try (InputStream in = c.getInputStream();
                         FileOutputStream out = new FileOutputStream(tmp)) {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            done += n;
                            if (done > 64L * 1024 * 1024) {
                                throw new Exception("file cập nhật quá lớn");
                            }
                            out.write(buf, 0, n);
                            if (total > 0) {
                                int pct = (int) (done * 100 / total);
                                if (pct != lastPct) {
                                    lastPct = pct;
                                    final int p = pct;
                                    ui.post(() -> updateStatus.setText(
                                            "Đang tải bản mới " + latestVersionName
                                                    + "… " + p + "%"));
                                }
                            }
                        }
                    }
                    if (total > 0 && done != total) {
                        throw new Exception("tải thiếu dữ liệu (" + done
                                + "/" + total + " byte), thử lại");
                    }
                } finally {
                    c.disconnect();
                }
                if (dst.exists() && !dst.delete()) {
                    throw new Exception("không ghi đè được file cũ");
                }
                if (!tmp.renameTo(dst)) {
                    throw new Exception("không lưu được file đã tải");
                }
                // Kiểm tra file tải về đúng app này và mới hơn bản đang
                // dùng trước khi mở trình cài (cài đè giữ nguyên dữ liệu).
                PackageInfo info = getPackageManager()
                        .getPackageArchiveInfo(dst.getAbsolutePath(), 0);
                if (info == null || !getPackageName().equals(info.packageName)) {
                    throw new Exception("file tải về không đúng ứng dụng");
                }
                long vc = Build.VERSION.SDK_INT >= 28
                        ? info.getLongVersionCode() : info.versionCode;
                if (vc <= currentVersionCode()) {
                    throw new Exception("file tải về không mới hơn bản đang dùng");
                }
            } catch (Exception e) {
                error = "Tải bản mới thất bại: " + e.getMessage();
            }
            final String fError = error;
            ui.post(() -> {
                updateBusy = false;
                updateBtn.setEnabled(true);
                installUpdateBtn.setEnabled(true);
                if (fError != null) {
                    updateStatus.setText(fError);
                    return;
                }
                updateStatus.setText("Đã tải xong bản " + latestVersionName
                        + ", đang mở trình cài đặt…");
                Intent i = new Intent(Intent.ACTION_VIEW);
                i.setDataAndType(ApkProvider.apkUri(),
                        "application/vnd.android.package-archive");
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    startActivity(i);
                } catch (Exception e) {
                    updateStatus.setText("Không mở được trình cài đặt: "
                            + e.getMessage());
                }
            });
        }).start();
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
