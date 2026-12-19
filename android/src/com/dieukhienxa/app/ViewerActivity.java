package com.dieukhienxa.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.Manifest;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.net.Uri;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.pdf.PdfDocument;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.print.PageRange;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintDocumentInfo;
import android.print.PrintManager;
import android.text.InputType;
import android.text.TextUtils;
import android.view.inputmethod.EditorInfo;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ListView;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Viewer mode: shows the remote JPEG stream full-screen and turns
 * touches into protocol commands. Tap = tap, quick drag = swipe,
 * hold-then-drag = down/move/up.
 */
public class ViewerActivity extends Activity {

    private String code, pass;
    // Đợt 4 (v9): vào bằng link mời một lần (không có pass; pass chỉ
    // nhận qua invite-ok để suy khóa trong bộ nhớ, không hiện/lưu).
    private String invite;
    // Vai trò nhiều người xem: người vào đầu điều khiển, người sau chỉ xem.
    private volatile boolean control = true;
    private volatile boolean roleKnown;
    private volatile int viewersCount;
    private volatile boolean remoteEnc;
    private volatile boolean encOnSent;
    private final List<Button> controlBtns = new ArrayList<>();
    private volatile Bitmap lastFrame;
    // Đợt 6 (v11): khung ghép ô lưới 0x05 — bitmap giữ khung trước,
    // ô thay đổi vẽ đè đúng vị trí; khung đầy đủ 0x01 vẽ đè toàn bộ.
    // Chỉ đụng từ luồng WS (handleBinary), UI chỉ hiển thị.
    private Bitmap composite;
    private Canvas compositeCanvas;
    // Hộp thư khung hình (10.2): luồng mạng chỉ bỏ gói vào hàng đợi,
    // luồng giải mã riêng xử lý. Giải mã không kịp thì bỏ khung/ô cũ
    // và xin khung đầy đủ, thay vì để khung cũ xếp hàng trong socket
    // làm hình trễ dần (lỗi kinh điển của app điều khiển từ xa).
    private final java.util.concurrent.ArrayBlockingQueue<byte[]> frameQueue =
            new java.util.concurrent.ArrayBlockingQueue<>(48); // đủ một đợt ô lưới
    private Thread decodeThread;
    private volatile long lastFullRequestAt;
    private final BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
    private Bitmap decodeReuse;
    private final float[] rectBuf = new float[4];
    private final float[] normA = new float[2];
    private final float[] normB = new float[2];
    private volatile String lastStatusText = "";
    private long lastMoveSentAt;
    private float pendingMoveX, pendingMoveY;
    private boolean hasPendingMove;
    private final Runnable moveSender = () -> {
        if (!hasPendingMove) return;
        hasPendingMove = false;
        lastMoveSentAt = System.currentTimeMillis();
        send(pt("move", pendingMoveX, pendingMoveY));
    };

    /** Gửi move tối đa ~60 gói/giây, giữ điểm mới nhất (tọa độ 0..1). */
    private void sendMoveCoalesced(float nx, float ny) {
        long nowMs = System.currentTimeMillis();
        if (nowMs - lastMoveSentAt >= 16) {
            hasPendingMove = false;
            lastMoveSentAt = nowMs;
            send(pt("move", nx, ny));
        } else {
            pendingMoveX = nx;
            pendingMoveY = ny;
            if (!hasPendingMove) {
                hasPendingMove = true;
                ui.postDelayed(moveSender, 16 - (nowMs - lastMoveSentAt));
            }
        }
    }

    private boolean trackpadActive() {
        return trackpadOn && "pc".equals(peerKind);
    }

    /** Con trỏ vẽ tại chỗ: hình chụp máy tính không có con trỏ hệ thống. */
    private void updateCursorView() {
        if (cursorView == null || screen == null) return;
        boolean show = trackpadActive() && peerOn && control;
        cursorView.setVisibility(show ? View.VISIBLE : View.GONE);
        if (!show) return;
        float[] r = displayedRect();
        if (r == null) { cursorView.setVisibility(View.GONE); return; }
        float x = zoomTx + (r[0] + cursorX * r[2]) * zoomScale;
        float y = zoomTy + (r[1] + cursorY * r[3]) * zoomScale;
        cursorView.setX(x - cursorView.getWidth() / 2f);
        cursorView.setY(y - cursorView.getHeight() / 2f);
    }
    private final AtomicBoolean frameUiPending = new AtomicBoolean(false);
    private long lastFrameUiAt;
    private String lastZoomText = "";
    private String lastLatencyText = "";
    private long lastTileCountedAt;
    private WsClient ws;
    private Thread wsThread;
    private volatile boolean stopping;
    private volatile boolean peerOn;
    private volatile int remoteW = 0, remoteH = 0;

    private static final int REQ_FILE = 2001;
    private static final int REQ_FOLDER = 2002;
    private static final int REQ_MIC = 2003;

    private ImageView screen;
    private TextView statusView;
    private TextView fileStatusView;
    private Button audioBtn;
    private FileTransfer fileTransfer;
    private volatile boolean remoteAudio;
    private volatile boolean audioOn;
    private AudioTrack audioTrack;
    private Thread audioThread;
    private final BlockingQueue<byte[]> audioQueue = new ArrayBlockingQueue<>(8); // ~0,8s, đỡ trễ
    private EditText textInput;
    // Đợt 1 (v6)
    private ClipboardSync clipboardSync;
    private TextView latencyView, chatLogView;
    private EditText chatInput;
    private Button qualityBtn, viewOnlyBtn, lockInputBtn, blankBtn;
    // Đợt 2 (v7): thu phóng/xoay, micro, chọn màn hình
    private Button zoomBtn, rotateBtn, micBtn, screenBtn, trackpadBtn;
    // Trackpad (11.0): điện thoại điều khiển máy tính như Chrome Remote
    // Desktop — vuốt di con trỏ tương đối, chạm bấm, hai ngón cuộn,
    // chạm hai ngón chuột phải, chụm thu phóng. Chỉ áp dụng khi máy
    // kia là pc; điện thoại vẫn chạm trực tiếp như cũ.
    private boolean trackpadOn = true;
    private volatile String peerKind = "";
    private float cursorX = 0.5f, cursorY = 0.5f;
    private View cursorView;
    private float lastTouchX, lastTouchY;
    private boolean trackpadDragging;
    private boolean doubleTapCandidate;
    private long lastTapUpAt;
    private float lastTapX, lastTapY;
    private long lastMoveEventAt;
    private boolean directDragging;
    private LinearLayout keyboardBox;
    private LinearLayout topRowRef, essentialRowRef;
    private Button exitFsBtn;
    private boolean fullscreenOn;
    private Button essentialBtn1, essentialBtn2, essentialBtn3;
    private int twoFingerMode; // 0 chưa rõ, 1 chụm thu phóng, 2 cuộn hai ngón
    private float twoStartDist, twoStartCx, twoStartCy;
    private float twoLastCx, twoLastCy;
    private long twoDownAt;
    private float scrollAccX, scrollAccY;
    private final Rect tileDst = new Rect();
    private float zoomScale = 1f, zoomTx = 0f, zoomTy = 0f;
    private boolean pinching;
    private float pinchStartDist, pinchStartScale, pinchFocusX, pinchFocusY;
    private float pinchStartTx, pinchStartTy;
    private boolean panning;
    private float panStartX, panStartY, panStartTx, panStartTy;
    private boolean landscape;
    private volatile boolean micOn;
    private AudioRecord micRecord;
    private Thread micThread;
    private volatile int remoteScreens = 1;
    private int currentScreen = 0;
    private volatile boolean viewOnlyOn, lockInputOn, blankOn;
    // Đợt 3 (v8): duyệt file máy kia
    private AlertDialog browseDialog;
    private ListView browseList;
    private TextView browsePathView;
    private Button browseParentBtn;
    private String browsePath = "";
    private boolean browseAtRoot = true;
    private final List<String> browseNames = new ArrayList<>();
    private final List<Boolean> browseDirs = new ArrayList<>();
    private int qualityIdx = 1; // 0 smooth, 1 auto, 2 sharp (mức đang áp dụng)
    // Chất lượng tự động (9.2): đo độ trễ EMA + fps khung nhận, đổi mức
    // có chống dao động. qualityManual=false là tự động (mặc định).
    private boolean qualityManual;
    private volatile long framesReceived;
    private long qualityEvalAt;
    private long qualityEvalFrames;
    private long qualityCooldownUntil;
    private double latencyEmaMs = -1;
    private int qualityCandidate = -1;
    private int qualityCandidateStreak;
    private double lastFps;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable pingLoop = new Runnable() {
        @Override public void run() {
            if (stopping) return;
            if (peerOn) {
                send("{\"t\":\"ping2\",\"ts\":" + System.currentTimeMillis() + "}");
            }
            ViewerService.renewWakeLock();
            ViewerService.updateStatus(lastStatusText);
            ui.postDelayed(this, 3000);
        }
    };

    // Touch state
    private float downX, downY;
    private long downAt;
    private boolean holdMode;
    private boolean movedFar;
    private final Runnable holdChecker = () -> {
        if (control && !holdMode && !movedFar) {
            holdMode = true;
            if (trackpadActive()) {
                trackpadDragging = true;
                send(pt("down", cursorX, cursorY));
            } else {
                sendDown(downX, downY);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        code = getIntent().getStringExtra("code");
        pass = getIntent().getStringExtra("pass");
        invite = getIntent().getStringExtra("invite");
        fileTransfer = new FileTransfer(this, new FileTransfer.Sender() {
            @Override public boolean sendText(String json) {
                // Chỉ-xem bị máy chủ chặn file: không gửi gì lên host.
                if (!control) return false;
                WsClient c = ws;
                if (c == null || !c.isOpen()) return false;
                c.sendText(json);
                return true;
            }
            @Override public boolean sendBinary(byte[] data) {
                if (!control) return false;
                WsClient c = ws;
                if (c == null || !c.isOpen()) return false;
                c.sendBinary(data);
                return true;
            }
        }, s -> ui.post(() -> fileStatusView.setText(s)));
        clipboardSync = new ClipboardSync(this, new ClipboardSync.Sender() {
            @Override public boolean connected() { return peerOn && control; }
            @Override public void sendText(String json) { send(json); }
        });
        clipboardSync.start();
        decodeOpts.inMutable = true;
        decodeOpts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        decodeThread = new Thread(() -> {
            while (!stopping) {
                byte[] data;
                try { data = frameQueue.take(); }
                catch (InterruptedException e) { break; }
                if (data.length == 0) continue;
                if (data[0] == 0x01) { framesReceived++; showFrame(data, 1); }
                else if (data[0] == 0x05) showTile(data);
                else if ((data[0] & 0xFF) == 0xFF) {
                    framesReceived++; showFrame(data, 0);
                }
            }
        }, "dkx-viewer-decode");
        decodeThread.setDaemon(true);
        decodeThread.start();
        trackpadOn = getSharedPreferences("dieukhienxa", MODE_PRIVATE)
                .getBoolean("trackpad_mode", true);
        buildUi();
        startKeepAliveService();
        connectLoop();
        ui.postDelayed(pingLoop, 3000);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** Nút chữ phẳng trên nền đen: không hộp, không emoji. */
    private Button smallBtn(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTextColor(Color.WHITE);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(6), dp(10), dp(6), dp(10));
        StateListDrawable bg = new StateListDrawable();
        GradientDrawable pressed = new GradientDrawable();
        pressed.setColor(Color.rgb(38, 38, 38));
        pressed.setCornerRadius(dp(10));
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(Color.TRANSPARENT);
        normal.setCornerRadius(dp(10));
        bg.addState(new int[]{android.R.attr.state_pressed}, pressed);
        bg.addState(new int[]{}, normal);
        b.setBackground(bg);
        b.setStateListAnimator(null);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        b.setLayoutParams(p);
        return b;
    }

    private EditText darkInput(String hint) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setTextSize(15);
        e.setTextColor(Color.WHITE);
        e.setHintTextColor(Color.rgb(120, 120, 120));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.rgb(28, 28, 30));
        bg.setCornerRadius(dp(12));
        e.setBackground(bg);
        e.setPadding(dp(14), dp(12), dp(14), dp(12));
        return e;
    }

    /** Nút điều khiển máy kia: bị khóa khi chỉ-xem (v9). */
    private Button ctrlBtn(String s, View.OnClickListener l) {
        Button b = smallBtn(s, l);
        controlBtns.add(b);
        return b;
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);

        // 10.1: mặc định chỉ màn hình máy kia + một hàng duy nhất
        // (trạng thái ngắn + Thêm + Ngắt). Mọi nút phím/ô gõ chữ và
        // phần phụ nằm sau nút Thêm, bấm mới hiện.
        LinearLayout moreBox = new LinearLayout(this);
        moreBox.setOrientation(LinearLayout.VERTICAL);
        moreBox.setVisibility(View.GONE);

        LinearLayout topRow = new LinearLayout(this);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        statusView = new TextView(this);
        statusView.setTextColor(Color.rgb(163, 163, 163));
        statusView.setTextSize(13);
        statusView.setSingleLine(true);
        statusView.setEllipsize(TextUtils.TruncateAt.END);
        statusView.setPadding(dp(8), dp(4), dp(6), dp(4));
        statusView.setText(invite != null
                ? "Đang vào bằng link mời (mã " + code + ")…"
                : "Đang kết nối mã " + code + "…");
        topRow.addView(statusView, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button fsBtn = smallBtn("Toàn màn hình", btn -> setFullscreen(true));
        fsBtn.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        topRow.addView(fsBtn);
        Button moreBtn = smallBtn("Thêm", btn -> {
            boolean show = moreBox.getVisibility() != View.VISIBLE;
            moreBox.setVisibility(show ? View.VISIBLE : View.GONE);
            ((Button) btn).setText(show ? "Thu gọn" : "Thêm");
        });
        moreBtn.setTextColor(Color.rgb(163, 163, 163));
        moreBtn.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        topRow.addView(moreBtn);
        topRowRef = topRow;
        topRow.setPadding(dp(8), dp(2), dp(8), dp(6));

        // Vai trò (điều khiển/chỉ xem) gộp vào dòng trạng thái ở trên,
        // không còn banner riêng chiếm chiều cao màn hình.

        root.addView(topRow);
        FrameLayout frame = new FrameLayout(this);
        LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        frame.setLayoutParams(fp);
        screen = new ImageView(this);
        screen.setScaleType(ImageView.ScaleType.FIT_CENTER);
        screen.setBackgroundColor(Color.BLACK);
        frame.addView(screen, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        cursorView = new View(this);
        GradientDrawable cursorBg = new GradientDrawable();
        cursorBg.setShape(GradientDrawable.OVAL);
        cursorBg.setColor(Color.argb(200, 37, 99, 235));
        cursorBg.setStroke(dp(2), Color.WHITE);
        cursorView.setBackground(cursorBg);
        cursorView.setVisibility(View.GONE);
        frame.addView(cursorView, new FrameLayout.LayoutParams(dp(18), dp(18)));
        screen.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, orr, ob) ->
                updateCursorView());
        exitFsBtn = smallBtn("Thoát toàn màn hình", btn -> setFullscreen(false));
        exitFsBtn.setVisibility(View.GONE);
        GradientDrawable exitBg = new GradientDrawable();
        exitBg.setColor(Color.argb(180, 0, 0, 0));
        exitBg.setCornerRadius(dp(999));
        exitFsBtn.setBackground(exitBg);
        exitFsBtn.setPadding(dp(14), dp(10), dp(14), dp(10));
        FrameLayout.LayoutParams exitP = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        exitP.setMargins(0, dp(8), dp(8), 0);
        frame.addView(exitFsBtn, exitP);
        root.addView(frame);
        screen.setOnTouchListener(this::onScreenTouch);

        // Hàng nút cần thiết: luôn hiện, không giấu trong Thêm.
        LinearLayout essentialRow = new LinearLayout(this);
        // Ba nút đầu đổi theo loại máy kia: điện thoại là Quay lại/
        // Trang chủ/Gần đây; máy tính là Chuột phải/Cuộn lên/Cuộn xuống
        // (nút điện thoại trên máy tính chỉ là Back trình duyệt/Win/Win+Tab,
        // ít dùng hơn hẳn khi điều khiển bằng trackpad).
        essentialBtn1 = ctrlBtn("Quay lại", v -> sendBtn(
                "pc".equals(peerKind) ? "right" : "back"));
        essentialBtn2 = ctrlBtn("Trang chủ", v -> sendBtn(
                "pc".equals(peerKind) ? "scrollup" : "home"));
        essentialBtn3 = ctrlBtn("Gần đây", v -> sendBtn(
                "pc".equals(peerKind) ? "scrolldown" : "recents"));
        essentialRow.addView(essentialBtn1);
        essentialRow.addView(essentialBtn2);
        essentialRow.addView(essentialBtn3);
        essentialRow.addView(ctrlBtn("Gửi file", v -> pickFile()));
        audioBtn = ctrlBtn("Bật tiếng", v -> toggleAudio());
        essentialRow.addView(audioBtn);
        essentialRow.addView(smallBtn("Ngắt", btn -> finish()));
        essentialRowRef = essentialRow;
        root.addView(essentialRow);

        // Hàng gõ chữ là nút quan trọng khi điều khiển máy tính:
        // hiện sẵn (không giấu trong Thêm) khi máy kia là pc.
        keyboardBox = new LinearLayout(this);
        keyboardBox.setOrientation(LinearLayout.VERTICAL);
        keyboardBox.setVisibility(View.GONE);
        LinearLayout row2 = new LinearLayout(this);
        textInput = darkInput("Gõ chữ tiếng Việt rồi bấm Gửi");
        textInput.setSingleLine(true);
        textInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        textInput.setImeOptions(EditorInfo.IME_ACTION_SEND);
        textInput.setOnEditorActionListener((tv, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendTypedText();
                return true;
            }
            return false;
        });
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 3f);
        textInput.setLayoutParams(tp);
        row2.addView(textInput);
        row2.addView(ctrlBtn("Gửi", v -> sendTypedText()));
        row2.addView(ctrlBtn("Enter", v -> sendKey("Enter")));
        row2.addView(ctrlBtn("⌫", v -> sendKey("Backspace")));
        keyboardBox.addView(row2);
        LinearLayout rowKeys = new LinearLayout(this);
        rowKeys.addView(ctrlBtn("Ctrl+C", v -> sendKey("ctrl+c")));
        rowKeys.addView(ctrlBtn("Ctrl+V", v -> sendKey("ctrl+v")));
        rowKeys.addView(ctrlBtn("Ctrl+A", v -> sendKey("ctrl+a")));
        rowKeys.addView(ctrlBtn("Tab", v -> sendKey("Tab")));
        rowKeys.addView(ctrlBtn("Esc", v -> sendKey("Escape")));
        rowKeys.addView(ctrlBtn("←", v -> sendKey("ArrowLeft")));
        rowKeys.addView(ctrlBtn("→", v -> sendKey("ArrowRight")));
        keyboardBox.addView(rowKeys);
        root.addView(keyboardBox);

        LinearLayout row3 = new LinearLayout(this);
        latencyView = new TextView(this);
        latencyView.setTextColor(Color.rgb(163, 163, 163));
        latencyView.setTextSize(13);
        latencyView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams latP = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        latencyView.setLayoutParams(latP);
        row3.addView(latencyView);
        moreBox.addView(row3);

        LinearLayout row4 = new LinearLayout(this);
        qualityBtn = ctrlBtn("Chất lượng: Tự động", v -> cycleQuality());
        row4.addView(qualityBtn);
        viewOnlyBtn = ctrlBtn("Chỉ xem: Tắt", v -> {
            viewOnlyOn = !viewOnlyOn;
            send("{\"t\":\"viewonly\",\"on\":" + viewOnlyOn + "}");
            viewOnlyBtn.setText(viewOnlyOn ? "Chỉ xem: Bật" : "Chỉ xem: Tắt");
        });
        row4.addView(viewOnlyBtn);
        lockInputBtn = ctrlBtn("Khóa nhập: Tắt", v -> {
            lockInputOn = !lockInputOn;
            send("{\"t\":\"lockinput\",\"on\":" + lockInputOn + "}");
            lockInputBtn.setText(lockInputOn
                    ? "Khóa nhập: Bật" : "Khóa nhập: Tắt");
        });
        row4.addView(lockInputBtn);
        blankBtn = ctrlBtn("Màn hình đen: Tắt", v -> {
            blankOn = !blankOn;
            send("{\"t\":\"blank\",\"on\":" + blankOn + "}");
            blankBtn.setText(blankOn ? "Màn hình đen: Bật" : "Màn hình đen: Tắt");
        });
        row4.addView(blankBtn);
        moreBox.addView(row4);

        LinearLayout row5 = new LinearLayout(this);
        row5.addView(ctrlBtn("Khóa máy", v -> confirmSys("lock",
                "Khóa màn hình máy kia?")));
        row5.addView(ctrlBtn("Khởi động lại", v -> confirmSys("restart",
                "Khởi động lại máy kia? Phiên điều khiển sẽ ngắt.")));
        row5.addView(ctrlBtn("Tắt máy", v -> confirmSys("shutdown",
                "Tắt máy kia? Phiên điều khiển sẽ ngắt.")));
        moreBox.addView(row5);

        LinearLayout row6 = new LinearLayout(this);
        zoomBtn = smallBtn("Thu phóng 1x", v -> resetZoom());
        row6.addView(zoomBtn);
        rotateBtn = smallBtn("Xoay ngang", v -> toggleRotate());
        row6.addView(rotateBtn);
        micBtn = ctrlBtn("Bật micro", v -> toggleMic());
        row6.addView(micBtn);
        screenBtn = ctrlBtn("Màn hình 1/1", v -> cycleScreen());
        screenBtn.setEnabled(false);
        row6.addView(screenBtn);
        row6.addView(ctrlBtn("Gửi thư mục", v -> pickFolder()));
        moreBox.addView(row6);

        LinearLayout row7 = new LinearLayout(this);
        trackpadBtn = smallBtn(trackpadOn ? "Trackpad: Bật" : "Trackpad: Tắt", v -> {
            trackpadOn = !trackpadOn;
            getSharedPreferences("dieukhienxa", MODE_PRIVATE).edit()
                    .putBoolean("trackpad_mode", trackpadOn).apply();
            trackpadBtn.setText(trackpadOn ? "Trackpad: Bật" : "Trackpad: Tắt");
            updateCursorView();
            Toast.makeText(this, trackpadOn
                    ? "Trackpad: vuốt di con trỏ, chạm bấm, hai ngón cuộn"
                    : "Chạm trực tiếp như cũ", Toast.LENGTH_SHORT).show();
        });
        row7.addView(trackpadBtn);
        row7.addView(ctrlBtn("Duyệt file", v -> openBrowser()));
        row7.addView(smallBtn("In", v -> printFrame()));
        moreBox.addView(row7);

        chatLogView = new TextView(this);
        chatLogView.setTextColor(Color.rgb(212, 212, 212));
        chatLogView.setTextSize(13);
        chatLogView.setPadding(dp(16), dp(2), dp(16), dp(2));
        ScrollView chatScroll = new ScrollView(this);
        chatScroll.addView(chatLogView);
        LinearLayout.LayoutParams chatP = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(72));
        chatScroll.setLayoutParams(chatP);
        moreBox.addView(chatScroll);

        LinearLayout rowChat = new LinearLayout(this);
        chatInput = darkInput("Nhắn tin");
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 3f);
        chatInput.setLayoutParams(cp);
        rowChat.addView(chatInput);
        rowChat.addView(smallBtn("Gửi", v -> sendChat()));
        moreBox.addView(rowChat);

        fileStatusView = new TextView(this);
        fileStatusView.setTextColor(Color.rgb(163, 163, 163));
        fileStatusView.setTextSize(13);
        fileStatusView.setPadding(dp(16), dp(2), dp(16), dp(6));
        moreBox.addView(fileStatusView);
        root.addView(moreBox);

        setContentView(root);
    }

    // ---------- connection ----------

    private void connectLoop() {
        if (invite == null && (pass == null || pass.isEmpty())) {
            // Mở lại từ thông báo sau khi phiên link mời đã mất:
            // không còn token/mật khẩu, phải xin link mới.
            setStatus("Phiên link mời đã kết thúc — hãy xin link mới "
                    + "rồi dán vào ô mã ở màn hình chính");
            return;
        }
        wsThread = new Thread(() -> {
            int backoff = 500;
            while (!stopping) {
                // v9: vào bằng link mời thì gửi invite=<token>, không
                // cần pass; máy chủ trả invite-ok để suy khóa mã hóa.
                String path = invite != null
                        ? "/ws?role=viewer&code=" + code + "&invite=" + invite
                        : "/ws?role=viewer&code=" + code + "&pass=" + pass;
                ws = new WsClient(HostService.SERVER_HOST, path, new WsClient.Listener() {
                    @Override public void onOpen() {
                        setStatus(invite != null
                                ? "Đã nối máy chủ bằng link mời, đang chờ máy kia…"
                                : "Đã nối máy chủ, đang chờ máy kia (mã " + code + ")…");
                    }
                    @Override public void onText(String text) { handleText(text); }
                    @Override public void onBinary(byte[] data) { handleBinary(data); }
                    @Override public void onClosed(String reason) {
                        peerOn = false;
                        stopAudioPlayback();
                        stopMic();
                        if (fileTransfer != null) fileTransfer.cancelAll();
                        if (!stopping) {
                            setStatus(invite != null
                                    ? reason + " — link mời chỉ dùng một lần, "
                                            + "hãy xin link mới để vào lại"
                                    : reason + " — tự kết nối lại…");
                        }
                    }
                });
                if (invite == null) ws.setEncryption(code, pass);
                ws.setSendEncryptionEnabled(control);
                long sessionStart = System.currentTimeMillis();
                try {
                    ws.connect();
                    if (System.currentTimeMillis() - sessionStart > 30_000) {
                        backoff = 500;
                    }
                } catch (Exception e) {
                    if (!stopping) {
                        setStatus(invite != null
                                ? "Không kết nối được: " + e.getMessage()
                                        + " — link mời chỉ dùng một lần, "
                                        + "hãy xin link mới"
                                : "Không kết nối được: " + e.getMessage());
                    }
                }
                if (stopping) break;
                if (invite != null) {
                    // Token đã dùng: không tự kết nối lại bằng link cũ.
                    if (!stopping) {
                        ui.post(() -> Toast.makeText(ViewerActivity.this,
                                "Đã đứt kết nối. Link mời chỉ dùng một lần — "
                                        + "hãy xin link mới để vào lại.",
                                Toast.LENGTH_LONG).show());
                    }
                    break;
                }
                long sleepMs = backoff + (long) (backoff
                        * (Math.random() * 0.5 - 0.25));
                try { Thread.sleep(Math.max(250, sleepMs)); }
                catch (InterruptedException e) { break; }
                backoff = Math.min(15000, Math.max(1000, backoff * 2));
            }
        }, "dkx-viewer-ws");
        wsThread.setDaemon(true);
        wsThread.start();
    }

    private void handleText(String json) {
        String t = Json.type(json);
        if (t == null) return;
        switch (t) {
            case "role": {
                // v9: máy chủ cấp vai trò + số người xem; thăng quyền
                // khi người điều khiển rời đi.
                boolean newControl = Json.bool(json, "control");
                int n = (int) Json.num(json, "viewers", viewersCount);
                if (n > 0) viewersCount = n;
                boolean wasControl = control;
                boolean firstRole = !roleKnown;
                control = newControl;
                roleKnown = true;
                if (ws != null) ws.setSendEncryptionEnabled(control);
                ui.post(this::applyRoleUi);
                if (!control) {
                    stopMic();
                    setStatus("Bạn đang CHỈ XEM máy kia (" + viewersCount
                            + " người xem) — người vào trước đang điều khiển");
                } else if (!wasControl && !firstRole) {
                    maybeSendEncOn();
                    setStatus("Bạn đã được thăng quyền điều khiển máy kia ("
                            + viewersCount + " người xem)");
                    ui.post(() -> Toast.makeText(this,
                            "Bạn đã được quyền điều khiển",
                            Toast.LENGTH_LONG).show());
                } else {
                    maybeSendEncOn();
                    setStatus("Bạn đang điều khiển máy kia ("
                            + viewersCount + " người xem)");
                }
                break;
            }
            case "invite-ok":
                // WsClient đã đặt khóa mã hóa từ code+pass trong bộ nhớ;
                // ở đây tuyệt đối không hiện/lưu pass.
                setStatus("Đã vào bằng link mời một lần — đang chờ máy kia…");
                break;
            case "peer":
                peerOn = Json.bool(json, "on");
                int peerViewers = (int) Json.num(json, "viewers", 0);
                if (peerViewers > 0) {
                    viewersCount = peerViewers;
                    if (roleKnown) ui.post(this::applyRoleUi);
                }
                if (!peerOn) {
                    ui.post(this::updateCursorView);
                    if (ws != null) ws.resetEncryption();
                    encOnSent = false;
                    resetQualityMeasurement();
                    stopAudioPlayback();
                    stopMic();
                    if (fileTransfer != null) fileTransfer.cancelAll();
                }
                setStatus(peerOn
                        ? (control ? "Đang điều khiển máy kia"
                                : "Đang chỉ xem máy kia")
                                + (viewersCount > 0
                                        ? " (" + viewersCount + " người xem)" : "")
                        : "Máy kia chưa vào / đã thoát — đang chờ…");
                break;
            case "file-begin":
            case "file-end":
            case "file-cancel":
            case "file-done":
            case "file-have":
                if (fileTransfer != null) fileTransfer.handleText(json);
                break;
            case "mic":
                setStatus(Json.bool(json, "on")
                        ? "Máy kia đang bật micro nói sang"
                        : "Máy kia đã tắt micro");
                break;
            case "info": {
                remoteW = (int) Json.num(json, "w", 0);
                remoteH = (int) Json.num(json, "h", 0);
                String name = Json.str(json, "name");
                remoteAudio = Json.bool(json, "audio");
                String kind = Json.str(json, "kind");
                if (kind != null) peerKind = kind;
                ui.post(this::applyPeerKindUi);
                remoteEnc = Json.bool(json, "enc");
                // Chỉ người điều khiển mới gửi enc-on (máy chủ chặn
                // enc-on của chỉ-xem). Chưa biết vai trò thì chờ role;
                // máy chủ cũ không gửi role thì sau 1,5 giây gửi như cũ.
                if (remoteEnc && roleKnown) {
                    maybeSendEncOn();
                } else if (remoteEnc) {
                    ui.postDelayed(() -> {
                        if (!roleKnown && control) maybeSendEncOn();
                    }, 1500);
                }
                if (control && !qualityManual) applyQuality(1, true);
                remoteScreens = Math.max(1, (int) Json.num(json, "screens", 1));
                if (currentScreen >= remoteScreens) currentScreen = 0;
                ui.post(this::updateScreenBtn);
                setStatus((control ? "Đang điều khiển: " : "Đang chỉ xem: ")
                        + peerKindLabel()
                        + (name == null ? "" : " · " + name)
                        + " (" + remoteW + "×" + remoteH + ")"
                        + (viewersCount > 0
                                ? " — " + viewersCount + " người xem" : "")
                        + (remoteAudio ? "" : " — máy kia không phát được tiếng"));
                break;
            }
            case "ls-result":
                showLsResult(json);
                break;
            case "clip": {
                String clip = Json.str(json, "s");
                if (clip != null && clipboardSync != null) clipboardSync.receive(clip);
                break;
            }
            case "pong2": {
                long ts = (long) Json.num(json, "ts", 0);
                if (ts > 0) {
                    long ms = Math.max(0, System.currentTimeMillis() - ts);
                    latencyEmaMs = latencyEmaMs < 0 ? ms
                            : latencyEmaMs * 0.65 + ms * 0.35;
                    evaluateAutoQuality();
                    final long shownMs = Math.round(latencyEmaMs);
                    final double shownFps = lastFps;
                    String lt = "Độ trễ: " + shownMs + " ms • "
                            + String.format(Locale.US, "%.0f", shownFps)
                            + " hình/s";
                    if (!lt.equals(lastLatencyText)) {
                        lastLatencyText = lt;
                        ui.post(() -> latencyView.setText(lt));
                    }
                }
                break;
            }
            case "chat": {
                String msg = Json.str(json, "s");
                if (msg != null && !msg.isEmpty()) appendChat("Máy kia: " + msg);
                break;
            }
            case "wait-accept":
            case "ask":
                setStatus("Đang chờ máy kia chấp nhận…");
                break;
            case "accepted":
                setStatus(control
                        ? "Máy kia đã chấp nhận — đang điều khiển"
                        : "Máy kia đã chấp nhận — bạn đang chỉ xem");
                break;
            case "rejected":
                stopping = true;
                setStatus("Máy kia đã từ chối kết nối");
                ui.post(() -> {
                    Toast.makeText(this, "Máy kia đã từ chối kết nối",
                            Toast.LENGTH_LONG).show();
                    finish();
                });
                if (ws != null) ws.close();
                break;
            case "err": {
                String m = Json.str(json, "m");
                String shown = m == null
                        ? (invite != null
                                ? "link mời sai/hết hạn/đã dùng — xin link mới"
                                : "sai mã/mật khẩu")
                        : m + (invite != null
                                ? " — hãy xin link mời mới" : "");
                setStatus("Lỗi: " + shown);
                ui.post(() -> Toast.makeText(this, "Lỗi: " + shown,
                        Toast.LENGTH_LONG).show());
                break;
            }
            default:
                break;
        }
    }

    // ---------- Duyệt file máy kia (v8) ----------
    private void openBrowser() {
        if (!control) {
            Toast.makeText(this, "Bạn đang chỉ xem — không duyệt file máy kia được",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        if (!peerOn) {
            Toast.makeText(this, "Chưa kết nối máy kia", Toast.LENGTH_SHORT).show();
            return;
        }
        if (browseDialog == null) {
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(32, 16, 32, 16);
            browsePathView = new TextView(this);
            browsePathView.setTextSize(13);
            box.addView(browsePathView);
            browseParentBtn = new Button(this);
            browseParentBtn.setText("Thư mục cha");
            browseParentBtn.setOnClickListener(v -> {
                String parent = parentPath(browsePath);
                if (parent != null) requestLs(parent);
            });
            box.addView(browseParentBtn);
            browseList = new ListView(this);
            browseList.setOnItemClickListener((parent, view, pos, id) -> {
                if (pos < 0 || pos >= browseNames.size()) return;
                String child = joinPath(browsePath, browseNames.get(pos));
                if (browseDirs.get(pos)) {
                    requestLs(child);
                } else {
                    send("{\"t\":\"getfile\",\"path\":\""
                            + Json.esc(child) + "\"}");
                    fileStatusView.setText("Đang tải về: " + browseNames.get(pos));
                    Toast.makeText(this, "Đang tải về " + browseNames.get(pos),
                            Toast.LENGTH_SHORT).show();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 900);
            box.addView(browseList, lp);
            browseDialog = new AlertDialog.Builder(this)
                    .setTitle("File trên máy kia")
                    .setView(box)
                    .setNegativeButton("Đóng", null)
                    .create();
        }
        browseDialog.show();
        browsePathView.setText("Đang tải danh sách…");
        requestLs(browsePath);
        ui.postDelayed(() -> {
            if (browseDialog != null && browseDialog.isShowing()
                    && browsePathView.getText().toString()
                            .startsWith("Đang tải danh sách")) {
                browsePathView.setText("Máy kia chưa trả danh sách — "
                        + "có thể app máy kia còn bản cũ chưa hỗ trợ duyệt file.");
            }
        }, 6000);
    }

    private void requestLs(String path) {
        send("{\"t\":\"ls\",\"path\":\""
                + Json.esc(path == null ? "" : path) + "\"}");
    }

    private static String joinPath(String dir, String name) {
        if (dir == null || dir.isEmpty()) return name;
        return dir.endsWith("/") || dir.endsWith("\\") ? dir + name : dir + "/" + name;
    }

    private static String parentPath(String path) {
        if (path == null || path.isEmpty()) return null;
        String p = path.replace('\\', '/');
        while (p.length() > 1 && p.endsWith("/")) p = p.substring(0, p.length() - 1);
        int i = p.lastIndexOf('/');
        if (i < 0) return null;
        if (i == 0) return "/";
        // Đường dẫn Windows dạng C:/... : cha của C:/X là C:/
        if (i == 2 && p.charAt(1) == ':') return p.substring(0, 3);
        return p.substring(0, i);
    }

    private void showLsResult(String json) {
        ui.post(() -> {
            try {
                JSONObject o = new JSONObject(json);
                browsePath = o.optString("path", "");
                browseAtRoot = o.optBoolean("root", false);
                String err = o.optString("err", "");
                browseNames.clear();
                browseDirs.clear();
                List<String> labels = new ArrayList<>();
                JSONArray items = o.optJSONArray("items");
                if (items != null) {
                    for (int i = 0; i < items.length(); i++) {
                        JSONObject it = items.getJSONObject(i);
                        String name = it.optString("name", "");
                        boolean dir = it.optBoolean("dir", false);
                        long size = it.optLong("size", 0);
                        browseNames.add(name);
                        browseDirs.add(dir);
                        labels.add(dir ? name + " /"
                                : name + "  (" + humanSize(size) + ")");
                    }
                }
                if (browseDialog != null && browseDialog.isShowing()) {
                    browsePathView.setText((browsePath.isEmpty() ? "(mặc định)" : browsePath)
                            + (err.isEmpty() ? "" : "\n" + err)
                            + (labels.isEmpty() && err.isEmpty() ? "\n(thư mục trống)" : ""));
                    browseParentBtn.setEnabled(!browseAtRoot
                            && parentPath(browsePath) != null);
                    browseList.setAdapter(new ArrayAdapter<>(this,
                            android.R.layout.simple_list_item_1, labels));
                }
            } catch (Exception e) {
                if (browsePathView != null) {
                    browsePathView.setText("Không đọc được danh sách file máy kia");
                }
            }
        });
    }

    private static String humanSize(long n) {
        if (n < 1024) return n + " B";
        if (n < 1024 * 1024) return String.format(Locale.US, "%.1f KB", n / 1024.0);
        if (n < 1024L * 1024 * 1024) {
            return String.format(Locale.US, "%.1f MB", n / 1048576.0);
        }
        return String.format(Locale.US, "%.2f GB", n / 1073741824.0);
    }

    private void handleBinary(byte[] data) {
        if (data.length == 0) return;
        switch (data[0]) {
            case 0x01:
            case 0x05:
                offerFrame(data);
                break;
            case 0x02: if (fileTransfer != null) fileTransfer.handleChunk(data); break;
            case 0x03: queueAudio(data); break;
            case 0x04: queueMicAudio(data); break;
            default:
                // Legacy v1 frame without type byte (raw JPEG starts 0xFF).
                if ((data[0] & 0xFF) == 0xFF) offerFrame(data);
                break;
        }
    }

    /** Bỏ gói hình vào hộp thư; đầy nghĩa là giải mã chậm hơn mạng:
     *  vứt hết gói cũ, giữ gói mới nhất và xin khung đầy đủ đồng bộ lại
     *  (ô lưới bị vứt sẽ được khung đầy đủ lấp). */
    private void offerFrame(byte[] data) {
        // Khung đầy đủ thay thế mọi ô cũ đang chờ: bỏ hàng đợi cũ để
        // hình không trễ sau mạng yếu.
        if (data.length > 0 && data[0] == 0x01 && frameQueue.size() > 4) {
            frameQueue.clear();
        }
        if (frameQueue.offer(data)) return;
        frameQueue.clear();
        frameQueue.offer(data);
        long now = System.currentTimeMillis();
        if (control && peerOn && now - lastFullRequestAt > 2000) {
            lastFullRequestAt = now;
            String q = qualityIdx == 0 ? "smooth" : qualityIdx == 2 ? "sharp" : "auto";
            send("{\"t\":\"quality\",\"q\":\"" + q + "\"}");
        }
    }

    /** Giải mã JPEG tái dùng bitmap cũ (inBitmap), khỏi cấp phát mỗi khung. */
    private Bitmap decodeJpeg(byte[] data, int off, int len) {
        decodeOpts.inBitmap = decodeReuse;
        Bitmap bmp = null;
        try {
            bmp = BitmapFactory.decodeByteArray(data, off, len, decodeOpts);
        } catch (IllegalArgumentException e) {
            bmp = null; // bitmap tái dùng không hợp kích thước/cấu hình
        }
        if (bmp == null && decodeReuse != null) {
            decodeOpts.inBitmap = null;
            bmp = BitmapFactory.decodeByteArray(data, off, len, decodeOpts);
        }
        if (bmp != null) decodeReuse = bmp;
        return bmp;
    }

    private static int u16le(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    /** Đảm bảo bitmap ghép đúng kích thước khung; đổi kích thước thì tạo mới. */
    private boolean ensureComposite(int w, int h) {
        if (w <= 0 || h <= 0) return false;
        if (composite == null || composite.getWidth() != w
                || composite.getHeight() != h) {
            composite = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            compositeCanvas = new Canvas(composite);
            compositeCanvas.drawColor(Color.BLACK);
        }
        return true;
    }

    /** Hiện bitmap ghép lên ImageView, gộp nhiều ô thành một lần vẽ UI. */
    private void postFrameToUi() {
        if (!frameUiPending.compareAndSet(false, true)) return;
        // Gộp vẽ UI tối đa ~60 lần/giây: nhiều ô cùng khung không
        // invalidate liên tục gây khựng giao diện.
        long wait = 16 - (System.currentTimeMillis() - lastFrameUiAt);
        Runnable draw = () -> {
            frameUiPending.set(false);
            lastFrameUiAt = System.currentTimeMillis();
            Bitmap bmp = composite;
            if (bmp != null && screen != null) {
                screen.setImageBitmap(bmp);
                screen.invalidate();
                updateCursorView();
            }
        };
        if (wait > 0) ui.postDelayed(draw, wait);
        else ui.post(draw);
    }

    private void showFrame(byte[] jpeg, int offset) {
        Bitmap bmp = decodeJpeg(jpeg, offset, jpeg.length - offset);
        if (bmp == null) return;
        // Tỉ lệ khung thật quyết định tọa độ (xoay máy kia/đổi màn hình
        // làm info cũ lệch tỉ lệ); kích thước đã co theo chất lượng vẫn
        // giữ nguyên tỉ lệ màn hình gốc.
        remoteW = bmp.getWidth(); remoteH = bmp.getHeight();
        if (!ensureComposite(remoteW, remoteH)) return;
        compositeCanvas.drawBitmap(bmp, 0, 0, null);
        // bmp là bitmap tái dùng cho khung sau, không recycle.
        lastFrame = composite; // khung mới nhất để in (v9)
        postFrameToUi();
    }

    /**
     * Ô lưới thay đổi (v11): 0x05 + [cols u8][rows u8][index u16 LE]
     * [x u16][y u16][w u16][h u16][frameW u16][frameH u16] + JPEG ô.
     * Ghép lên bitmap giữ khung trước đúng vị trí x/y/w/h trong khung
     * frameW x frameH; chưa có khung nền (mất khung đầy đủ đầu) thì
     * nền đen, khung đầy đủ định kỳ ~5 giây sẽ lấp đầy. Tọa độ chạm/
     * thu phóng theo remoteW/remoteH = frameW/frameH như khung đầy đủ.
     */
    private void showTile(byte[] data) {
        if (data.length < 18) return; // 17 byte tiêu đề + ít nhất 1 byte JPEG
        int x = u16le(data, 5), y = u16le(data, 7);
        int w = u16le(data, 9), h = u16le(data, 11);
        int frameW = u16le(data, 13), frameH = u16le(data, 15);
        if (w <= 0 || h <= 0 || x < 0 || y < 0
                || x + w > frameW || y + h > frameH
                || frameW > 4096 || frameH > 4096
                || !ensureComposite(frameW, frameH)) return;
        Bitmap tile = decodeJpeg(data, 17, data.length - 17);
        if (tile == null) return;
        remoteW = frameW; remoteH = frameH;
        tileDst.set(x, y, x + w, y + h);
        compositeCanvas.drawBitmap(tile, null, tileDst, null);
        // tile tái dùng cho ô sau, không recycle.
        lastFrame = composite;
        // Nhiều ô của cùng một khung đến sát nhau: chỉ đếm ~1 khung
        // mỗi 40ms cho bộ đo fps/chất lượng tự động khỏi phồng số.
        long now = System.currentTimeMillis();
        if (now - lastTileCountedAt >= 40) {
            lastTileCountedAt = now;
            framesReceived++;
        }
        postFrameToUi();
    }

    private String peerKindLabel() {
        if ("pc".equals(peerKind)) return "Máy tính";
        if ("phone".equals(peerKind)) return "Điện thoại";
        if ("web".equals(peerKind)) return "Trình duyệt web";
        return "Thiết bị";
    }

    /** Toàn màn hình: ẩn hàng trạng thái/nút/gõ chữ + thanh hệ thống,
     *  chỉ còn màn hình máy kia và nút thoát nổi góc trên. */
    private void setFullscreen(boolean on) {
        fullscreenOn = on;
        if (topRowRef != null) topRowRef.setVisibility(on ? View.GONE : View.VISIBLE);
        if (essentialRowRef != null) {
            essentialRowRef.setVisibility(on ? View.GONE : View.VISIBLE);
        }
        if (keyboardBox != null && on) keyboardBox.setVisibility(View.GONE);
        if (exitFsBtn != null) exitFsBtn.setVisibility(on ? View.VISIBLE : View.GONE);
        View decor = getWindow().getDecorView();
        if (on) {
            decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        } else {
            decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
            applyPeerKindUi();
        }
    }

    private void setStatus(String s) {
        if (s.equals(lastStatusText)) return;
        lastStatusText = s;
        ui.post(() -> statusView.setText(s));
        ViewerService.updateStatus(s);
    }

    // Foreground service nhẹ: xuống nền vẫn giữ kết nối/tiếng/nhận file,
    // thông báo thường trực chạm vào quay lại màn hình này.
    private void startKeepAliveService() {
        try {
            Intent svc = new Intent(this, ViewerService.class);
            svc.putExtra(ViewerService.EXTRA_CODE, code);
            // Vào bằng link mời: không có/không lưu mật khẩu.
            if (invite == null && pass != null) {
                svc.putExtra(ViewerService.EXTRA_PASS, pass);
            }
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc);
            else startService(svc);
        } catch (Exception ignored) { }
    }

    // ---------- sending ----------

    private void send(String json) {
        WsClient c = ws;
        if (c == null || !c.isOpen()) return;
        if (!control) {
            // Chỉ-xem (v9): máy chủ chỉ cho chat/ping2/ping, và phải
            // đi dạng thường (gói enc bị chặn). Mọi lệnh khác bỏ tại đây
            // kể cả khi nút chưa kịp khóa.
            String t = Json.type(json);
            if ("chat".equals(t) || "ping2".equals(t) || "ping".equals(t)) {
                c.sendPlainText(json);
            }
            return;
        }
        c.sendText(json);
    }

    /** Gửi enc-on một lần khi là người điều khiển và máy kia hỗ trợ mã hóa. */
    private void maybeSendEncOn() {
        if (control && remoteEnc && !encOnSent && ws != null) {
            encOnSent = true;
            ws.sendEncOnAndEnable();
        }
    }

    /** Cập nhật banner vai trò + khóa/mở nút điều khiển theo quyền (v9). */
    private void applyRoleUi() {
        // 10.1: vai trò hiện ngay trên dòng trạng thái duy nhất.
        setStatus(control
                ? "Đang điều khiển · " + viewersCount + " người xem"
                : "Chỉ xem · " + viewersCount
                        + " người xem (chat vẫn gửi được)");
        updateCursorView();
        for (Button b : controlBtns) b.setEnabled(control);
        if (textInput != null) textInput.setEnabled(control);
        if (control) updateScreenBtn();
        if (!control && browseDialog != null && browseDialog.isShowing()) {
            browseDialog.dismiss();
        }
    }

    // ---------- In khung hình hiện tại (v9) ----------
    private void printFrame() {
        Bitmap frame = lastFrame;
        if (frame == null) {
            Toast.makeText(this, "Chưa có hình máy kia để in",
                    Toast.LENGTH_LONG).show();
            return;
        }
        final Bitmap toPrint = frame.copy(Bitmap.Config.ARGB_8888, false);
        if (toPrint == null) {
            Toast.makeText(this, "Không chuẩn bị được hình để in",
                    Toast.LENGTH_LONG).show();
            return;
        }
        PrintManager pm = (PrintManager) getSystemService(PRINT_SERVICE);
        if (pm == null) {
            Toast.makeText(this, "Máy này không có dịch vụ in",
                    Toast.LENGTH_LONG).show();
            return;
        }
        pm.print("Điều Khiển Xa — màn hình máy kia",
                new PrintDocumentAdapter() {
                    @Override
                    public void onLayout(PrintAttributes oldAttrs,
                                         PrintAttributes newAttrs,
                                         CancellationSignal signal,
                                         LayoutResultCallback callback,
                                         Bundle extras) {
                        if (signal.isCanceled()) {
                            callback.onLayoutCancelled();
                            return;
                        }
                        PrintDocumentInfo info = new PrintDocumentInfo.Builder(
                                "dieu-khien-xa-man-hinh.pdf")
                                .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                                .setPageCount(1)
                                .build();
                        callback.onLayoutFinished(info, true);
                    }

                    @Override
                    public void onWrite(PageRange[] pages,
                                        ParcelFileDescriptor destination,
                                        CancellationSignal signal,
                                        WriteResultCallback callback) {
                        PdfDocument doc = new PdfDocument();
                        try {
                            // A4 ngang/dọc theo tỉ lệ khung hình, 72dpi điểm.
                            boolean landscapePage =
                                    toPrint.getWidth() >= toPrint.getHeight();
                            int pageW = landscapePage ? 842 : 595;
                            int pageH = landscapePage ? 595 : 842;
                            PdfDocument.Page page = doc.startPage(
                                    new PdfDocument.PageInfo.Builder(
                                            pageW, pageH, 1).create());
                            Canvas canvas = page.getCanvas();
                            canvas.drawColor(Color.WHITE);
                            float scale = Math.min(
                                    (float) pageW / toPrint.getWidth(),
                                    (float) pageH / toPrint.getHeight());
                            float dw = toPrint.getWidth() * scale;
                            float dh = toPrint.getHeight() * scale;
                            RectF dst = new RectF((pageW - dw) / 2f,
                                    (pageH - dh) / 2f,
                                    (pageW + dw) / 2f, (pageH + dh) / 2f);
                            canvas.drawBitmap(toPrint, null, dst, null);
                            doc.finishPage(page);
                            try (java.io.FileOutputStream out =
                                         new java.io.FileOutputStream(
                                                 destination.getFileDescriptor())) {
                                doc.writeTo(out);
                            }
                            callback.onWriteFinished(
                                    new PageRange[]{PageRange.ALL_PAGES});
                        } catch (Exception e) {
                            callback.onWriteFailed(
                                    "Không in được: " + e.getMessage());
                        } finally {
                            doc.close();
                        }
                    }
                }, null);
    }

    private void sendTypedText() {
        String s = textInput.getText().toString();
        if (!s.isEmpty()) {
            send("{\"t\":\"text\",\"s\":\"" + Json.esc(s) + "\"}");
            textInput.setText("");
        }
    }

    /** Đổi nút chính + hàng gõ chữ theo loại máy kia (pc/điện thoại). */
    private void applyPeerKindUi() {
        boolean pc = "pc".equals(peerKind);
        if (essentialBtn1 != null) {
            essentialBtn1.setText(pc ? "Chuột phải" : "Quay lại");
            essentialBtn2.setText(pc ? "Cuộn ↑" : "Trang chủ");
            essentialBtn3.setText(pc ? "Cuộn ↓" : "Gần đây");
        }
        if (keyboardBox != null) {
            keyboardBox.setVisibility(pc && !fullscreenOn ? View.VISIBLE : View.GONE);
        }
        updateCursorView();
    }

    private void sendBtn(String b) { send("{\"t\":\"btn\",\"b\":\"" + b + "\"}"); }
    private void sendKey(String k) { send("{\"t\":\"key\",\"k\":\"" + k + "\"}"); }

    private String pt(String t, float nx, float ny) {
        // Gói chạm gửi liên tục: ghép chuỗi tay thay String.format.
        return "{\"t\":\"" + t + "\",\"x\":" + Math.round(nx * 10000) / 10000.0
                + ",\"y\":" + Math.round(ny * 10000) / 10000.0 + "}";
    }

    private void sendDown(float viewX, float viewY) {
        float[] n = normalize(viewX, viewY, normA);
        if (n != null) send(pt("down", n[0], n[1]));
    }

    /** Hình chữ nhật hình máy kia đang hiện trong ImageView (FIT_CENTER). */
    private float[] displayedRect() {
        int vw = screen.getWidth(), vh = screen.getHeight();
        if (vw == 0 || vh == 0 || remoteW == 0 || remoteH == 0) return null;
        float scale = Math.min((float) vw / remoteW, (float) vh / remoteH);
        float dispW = remoteW * scale, dispH = remoteH * scale;
        rectBuf[0] = (vw - dispW) / 2f;
        rectBuf[1] = (vh - dispH) / 2f;
        rectBuf[2] = dispW;
        rectBuf[3] = dispH;
        return rectBuf;
    }

    /** Map a touch point in the ImageView to normalized 0..1 remote coords. */
    private float[] normalize(float vx, float vy, float[] out) {
        // Đảo biến đổi thu phóng (pivot 0,0): điểm chạm -> tọa độ gốc.
        vx = (vx - zoomTx) / zoomScale;
        vy = (vy - zoomTy) / zoomScale;
        float[] r = displayedRect();
        if (r == null) return null;
        float nx = (vx - r[0]) / r[2];
        float ny = (vy - r[1]) / r[3];
        // Chạm vào viền đen ngoài hình không phải chạm mép màn hình máy
        // kia: bỏ qua thay vì kẹp về mép (trước đây dễ bấm nhầm mép).
        if (nx < 0f || nx > 1f || ny < 0f || ny > 1f) return null;
        out[0] = nx;
        out[1] = ny;
        return out;
    }


    /** Như normalize nhưng kẹp về mép: dùng khi đang kéo dở, ngón tay
     *  trượt ra viền đen vẫn giữ được nét kéo ở mép màn hình máy kia. */
    private float[] normalizeClamped(float vx, float vy, float[] out) {
        vx = (vx - zoomTx) / zoomScale;
        vy = (vy - zoomTy) / zoomScale;
        float[] r = displayedRect();
        if (r == null) return null;
        out[0] = Math.max(0f, Math.min(1f, (vx - r[0]) / r[2]));
        out[1] = Math.max(0f, Math.min(1f, (vy - r[1]) / r[3]));
        return out;
    }

    /**
     * Trackpad máy tính: một ngón vuốt di con trỏ tương đối (có gia tốc
     * nhẹ theo tốc độ vuốt), chạm bấm tại con trỏ, giữ rồi kéo để kéo
     * thả, hai ngón vuốt cuộn, chạm hai ngón chuột phải, chụm hai ngón
     * thu phóng hình. Phân biệt cuộn/chụm bằng độ đổi khoảng cách hai
     * ngón: khoảng cách đổi rõ là chụm, tâm hai ngón đi mà khoảng cách
     * giữ nguyên là cuộn.
     */
    private boolean onTrackpadTouch(MotionEvent e) {
        float density = getResources().getDisplayMetrics().density;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = lastTouchX = e.getX();
                downY = lastTouchY = e.getY();
                downAt = System.currentTimeMillis();
                holdMode = false;
                movedFar = false;
                trackpadDragging = false;
                twoFingerMode = 0;
                lastMoveEventAt = e.getEventTime();
                // Chạm đúp rồi kéo = kéo thả (như trackpad laptop):
                // lần chạm hai trong 350ms gần vị trí cũ, kéo đi là
                // giữ chuột trái kéo theo; thả ngay vẫn là bấm đúp.
                doubleTapCandidate = downAt - lastTapUpAt < 350
                        && Math.hypot(e.getX() - lastTapX,
                                e.getY() - lastTapY) < 48f * density;
                ui.postDelayed(holdChecker, 300);
                return true;
            case MotionEvent.ACTION_POINTER_DOWN: {
                ui.removeCallbacks(holdChecker);
                if (trackpadDragging) {
                    send(pt("up", cursorX, cursorY));
                    trackpadDragging = false;
                    holdMode = false;
                }
                pinching = false;
                twoFingerMode = 0;
                twoStartDist = Math.max(1f, pointerDist(e));
                twoStartCx = twoLastCx = (e.getX(0) + e.getX(1)) / 2f;
                twoStartCy = twoLastCy = (e.getY(0) + e.getY(1)) / 2f;
                twoDownAt = System.currentTimeMillis();
                scrollAccX = 0f;
                scrollAccY = 0f;
                pinchStartScale = zoomScale;
                pinchFocusX = twoStartCx;
                pinchFocusY = twoStartCy;
                pinchStartTx = zoomTx;
                pinchStartTy = zoomTy;
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (e.getPointerCount() >= 2) {
                    float dist = Math.max(1f, pointerDist(e));
                    float cx = (e.getX(0) + e.getX(1)) / 2f;
                    float cy = (e.getY(0) + e.getY(1)) / 2f;
                    if (twoFingerMode == 0) {
                        float distChange = Math.abs(dist - twoStartDist);
                        float centerMove = (float) Math.hypot(
                                cx - twoStartCx, cy - twoStartCy);
                        if (distChange > 24f * density
                                && distChange > centerMove * 0.7f) {
                            twoFingerMode = 1;
                            pinching = true;
                            pinchStartDist = twoStartDist;
                        } else if (centerMove > 14f * density) {
                            twoFingerMode = 2;
                        }
                    }
                    if (twoFingerMode == 1) {
                        float factor = dist / pinchStartDist;
                        float newScale = Math.max(1f,
                                Math.min(5f, pinchStartScale * factor));
                        float ratio = newScale / pinchStartScale;
                        zoomTx = pinchFocusX - (pinchFocusX - pinchStartTx) * ratio;
                        zoomTy = pinchFocusY - (pinchFocusY - pinchStartTy) * ratio;
                        zoomScale = newScale;
                        applyZoom();
                    } else if (twoFingerMode == 2) {
                        // Vuốt hai ngón lên = cuộn xuống (nội dung đi theo
                        // ngón), xuống = cuộn lên; ngang tương tự.
                        scrollAccY += cy - twoLastCy;
                        scrollAccX += cx - twoLastCx;
                        float step = 24f * density;
                        while (scrollAccY <= -step) {
                            sendBtn("scrolldown");
                            scrollAccY += step;
                        }
                        while (scrollAccY >= step) {
                            sendBtn("scrollup");
                            scrollAccY -= step;
                        }
                        while (scrollAccX <= -step) {
                            sendBtn("scrollright");
                            scrollAccX += step;
                        }
                        while (scrollAccX >= step) {
                            sendBtn("scrollleft");
                            scrollAccX -= step;
                        }
                    }
                    twoLastCx = cx;
                    twoLastCy = cy;
                    return true;
                }
                if (Math.hypot(e.getX() - downX, e.getY() - downY)
                        > 10f * density) {
                    movedFar = true;
                    ui.removeCallbacks(holdChecker);
                    if (doubleTapCandidate && !trackpadDragging) {
                        trackpadDragging = true;
                        holdMode = true;
                        send(pt("down", cursorX, cursorY));
                    }
                }
                if (!movedFar) {
                    lastTouchX = e.getX();
                    lastTouchY = e.getY();
                    lastMoveEventAt = e.getEventTime();
                    return true;
                }
                float[] r = displayedRect();
                if (r == null || r[2] <= 0 || r[3] <= 0) return true;
                // Đi qua mọi điểm lịch sử của sự kiện (màn hình tần số
                // cao gộp nhiều điểm vào một ACTION_MOVE): bỏ qua là
                // mất quãng đường và con trỏ giật. Gia tốc theo vận
                // tốc thật (dp/ms) nên máy 60Hz hay 120Hz cảm giác như nhau:
                // vuốt chậm chính xác từng pixel, vuốt nhanh đi xa.
                for (int i = 0; i <= e.getHistorySize(); i++) {
                    float hx = i < e.getHistorySize()
                            ? e.getHistoricalX(i) : e.getX();
                    float hy = i < e.getHistorySize()
                            ? e.getHistoricalY(i) : e.getY();
                    long ht = i < e.getHistorySize()
                            ? e.getHistoricalEventTime(i) : e.getEventTime();
                    float dx = hx - lastTouchX;
                    float dy = hy - lastTouchY;
                    lastTouchX = hx;
                    lastTouchY = hy;
                    long dt = Math.max(1, ht - lastMoveEventAt);
                    lastMoveEventAt = ht;
                    float vel = (float) Math.hypot(dx, dy) / density / dt;
                    float gain = 1.25f + Math.min(1.35f, vel * 0.9f);
                    cursorX = Math.max(0f, Math.min(1f,
                            cursorX + dx * gain / (r[2] * zoomScale)));
                    cursorY = Math.max(0f, Math.min(1f,
                            cursorY + dy * gain / (r[3] * zoomScale)));
                }
                updateCursorView();
                sendMoveCoalesced(cursorX, cursorY);
                return true;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                long dur = System.currentTimeMillis() - twoDownAt;
                float centerMove = (float) Math.hypot(
                        twoLastCx - twoStartCx, twoLastCy - twoStartCy);
                if (twoFingerMode == 0 && dur < 350
                        && centerMove < 14f * density) {
                    // Chạm hai ngón: chuột phải tại con trỏ.
                    send(pt("move", cursorX, cursorY));
                    sendBtn("right");
                }
                pinching = false;
                twoFingerMode = 0;
                downAt = 0;
                movedFar = true;
                return true;
            }
            case MotionEvent.ACTION_UP: {
                ui.removeCallbacks(holdChecker);
                ui.removeCallbacks(moveSender);
                hasPendingMove = false;
                if (downAt == 0) return true;
                if (trackpadDragging) {
                    send(pt("up", cursorX, cursorY));
                    trackpadDragging = false;
                } else if (!movedFar) {
                    send(pt("tap", cursorX, cursorY));
                    lastTapUpAt = System.currentTimeMillis();
                    lastTapX = e.getX();
                    lastTapY = e.getY();
                } else {
                    // Vuốt xong: chốt vị trí con trỏ cuối cùng.
                    send(pt("move", cursorX, cursorY));
                }
                holdMode = false;
                doubleTapCandidate = false;
                downAt = 0;
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                ui.removeCallbacks(holdChecker);
                ui.removeCallbacks(moveSender);
                hasPendingMove = false;
                doubleTapCandidate = false;
                if (trackpadDragging) {
                    send(pt("up", cursorX, cursorY));
                    trackpadDragging = false;
                }
                pinching = false;
                twoFingerMode = 0;
                holdMode = false;
                downAt = 0;
                return true;
            default:
                return false;
        }
    }

    private boolean onScreenTouch(View v, MotionEvent e) {
        if (trackpadActive() && control) return onTrackpadTouch(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_POINTER_DOWN: {
                // Ngón thứ hai: bắt đầu chụm thu phóng, hủy chạm/vuốt đang dở.
                ui.removeCallbacks(holdChecker);
                if (holdMode || directDragging) {
                    float[] b = normalizeClamped(e.getX(0), e.getY(0), normA);
                    if (b != null) send(pt("up", b[0], b[1]));
                    holdMode = false;
                    directDragging = false;
                }
                panning = false;
                pinching = true;
                pinchStartDist = Math.max(1f, pointerDist(e));
                pinchStartScale = zoomScale;
                pinchFocusX = (e.getX(0) + e.getX(1)) / 2f;
                pinchFocusY = (e.getY(0) + e.getY(1)) / 2f;
                pinchStartTx = zoomTx;
                pinchStartTy = zoomTy;
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (pinching && e.getPointerCount() >= 2) {
                    float factor = pointerDist(e) / pinchStartDist;
                    float newScale = Math.max(1f, Math.min(5f, pinchStartScale * factor));
                    float ratio = newScale / pinchStartScale;
                    // Giữ điểm giữa hai ngón cố định trên hình.
                    zoomTx = pinchFocusX - (pinchFocusX - pinchStartTx) * ratio;
                    zoomTy = pinchFocusY - (pinchFocusY - pinchStartTy) * ratio;
                    zoomScale = newScale;
                    applyZoom();
                    return true;
                }
                if (panning) {
                    zoomTx = panStartTx + (e.getX() - panStartX);
                    zoomTy = panStartTy + (e.getY() - panStartY);
                    applyZoom();
                    return true;
                }
                float dx = e.getX() - downX, dy = e.getY() - downY;
                float slop = 10f * getResources().getDisplayMetrics().density;
                if (Math.hypot(dx, dy) > slop) {
                    movedFar = true;
                    ui.removeCallbacks(holdChecker);
                    if (zoomScale > 1.01f && !holdMode) {
                        // Đã phóng to: kéo một ngón để xem vùng khác.
                        panning = true;
                        panStartX = e.getX(); panStartY = e.getY();
                        panStartTx = zoomTx; panStartTy = zoomTy;
                        return true;
                    }
                    if (control && !holdMode && !directDragging
                            && downAt != 0) {
                        // Vuốt trực tiếp theo ngón tay thật: gửi down
                        // ngay khi qua ngưỡng rồi move theo từng điểm,
                        // thay vì chờ thả mới gửi một đường thẳng swipe
                        // (mất cong, mất quán tính, vẽ/mở khóa sai nét).
                        float[] a = normalize(downX, downY, normA);
                        if (a != null) {
                            directDragging = true;
                            send(pt("down", a[0], a[1]));
                        }
                    }
                }
                if (holdMode || directDragging) {
                    float[] n = normalizeClamped(e.getX(), e.getY(), normA);
                    if (n != null) sendMoveCoalesced(n[0], n[1]);
                }
                return true;
            }
            case MotionEvent.ACTION_POINTER_UP:
                if (e.getPointerCount() <= 2) {
                    pinching = false;
                    // Tránh chạm/vuốt ma sau khi thả ngón chụm.
                    downAt = 0;
                    movedFar = true;
                }
                return true;
            case MotionEvent.ACTION_DOWN:
                downX = e.getX(); downY = e.getY();
                downAt = System.currentTimeMillis();
                holdMode = false;
                movedFar = false;
                panning = false;
                directDragging = false;
                // Chỉ-xem: không giữ-chạm; chụm/kéo thu phóng vẫn được.
                if (control) ui.postDelayed(holdChecker, 400);
                return true;
            case MotionEvent.ACTION_UP: {
                ui.removeCallbacks(holdChecker);
                if (pinching || panning || downAt == 0) {
                    pinching = false;
                    panning = false;
                    return true;
                }
                if (!control) return true; // chỉ-xem: không tap/vuốt lên máy kia
                long dur = System.currentTimeMillis() - downAt;
                ui.removeCallbacks(moveSender);
                hasPendingMove = false;
                float[] a = normalize(downX, downY, normA);
                float[] b = normalizeClamped(e.getX(), e.getY(), normB);
                if (a == null || b == null) {
                    directDragging = false;
                    return true;
                }
                if (holdMode || directDragging) {
                    send(pt("up", b[0], b[1]));
                } else if (movedFar) {
                    send(String.format(Locale.US,
                            "{\"t\":\"swipe\",\"x1\":%.4f,\"y1\":%.4f,\"x2\":%.4f,\"y2\":%.4f,\"ms\":%d}",
                            a[0], a[1], b[0], b[1], Math.max(80, Math.min(1500, dur))));
                } else {
                    // Chạm tại điểm đặt ngón xuống, không phải điểm
                    // nhấc lên (ngón hay trượt nhẹ lúc thả).
                    send(pt("tap", a[0], a[1]));
                }
                holdMode = false;
                directDragging = false;
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                ui.removeCallbacks(holdChecker);
                pinching = false;
                panning = false;
                ui.removeCallbacks(moveSender);
                hasPendingMove = false;
                if (holdMode || directDragging) {
                    float[] b = normalizeClamped(e.getX(), e.getY(), normA);
                    if (b != null) send(pt("up", b[0], b[1]));
                    holdMode = false;
                    directDragging = false;
                }
                return true;
            default:
                return false;
        }
    }

    private float pointerDist(MotionEvent e) {
        return (float) Math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1));
    }

    private void applyZoom() {
        int vw = screen.getWidth(), vh = screen.getHeight();
        if (zoomScale <= 1.01f) {
            zoomScale = 1f;
            zoomTx = 0f;
            zoomTy = 0f;
        } else {
            float[] r = displayedRect();
            if (r == null) {
                zoomTx = Math.max(vw * (1f - zoomScale), Math.min(0f, zoomTx));
                zoomTy = Math.max(vh * (1f - zoomScale), Math.min(0f, zoomTy));
            } else {
                // Kẹp theo đúng hình đang hiện (kể cả viền đen FIT_CENTER)
                // để kéo tới được mọi mép hình, không kẹt/lệch khi tỉ lệ
                // màn hình hai máy khác nhau hoặc vừa xoay.
                float scaledW = r[2] * zoomScale, scaledH = r[3] * zoomScale;
                zoomTx = scaledW <= vw
                        ? (vw - scaledW) / 2f - r[0] * zoomScale
                        : Math.max(vw - (r[0] + r[2]) * zoomScale,
                                Math.min(-r[0] * zoomScale, zoomTx));
                zoomTy = scaledH <= vh
                        ? (vh - scaledH) / 2f - r[1] * zoomScale
                        : Math.max(vh - (r[1] + r[3]) * zoomScale,
                                Math.min(-r[1] * zoomScale, zoomTy));
            }
        }
        screen.setPivotX(0f);
        screen.setPivotY(0f);
        screen.setScaleX(zoomScale);
        screen.setScaleY(zoomScale);
        screen.setTranslationX(zoomTx);
        screen.setTranslationY(zoomTy);
        String zt = String.format(Locale.US, "Thu phóng %.1fx", zoomScale);
        if (!zt.equals(lastZoomText)) {
            lastZoomText = zt;
            zoomBtn.setText(zt);
        }
        updateCursorView();
    }

    private void resetZoom() {
        zoomScale = 1f;
        zoomTx = 0f;
        zoomTy = 0f;
        applyZoom();
    }

    private void toggleRotate() {
        landscape = !landscape;
        setRequestedOrientation(landscape
                ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        rotateBtn.setText(landscape ? "Xoay dọc" : "Xoay ngang");
    }

    // ---------- đợt 2 (v7): micro, chọn màn hình ----------

    private void updateScreenBtn() {
        screenBtn.setText("Màn hình " + (currentScreen + 1) + "/" + remoteScreens);
        screenBtn.setEnabled(control && remoteScreens > 1);
    }

    private void cycleScreen() {
        if (remoteScreens <= 1) {
            Toast.makeText(this, "Máy kia chỉ có một màn hình", Toast.LENGTH_LONG).show();
            return;
        }
        currentScreen = (currentScreen + 1) % remoteScreens;
        send("{\"t\":\"screen\",\"i\":" + currentScreen + "}");
        updateScreenBtn();
        setStatus("Đã chuyển sang màn hình " + (currentScreen + 1)
                + "/" + remoteScreens + " của máy kia");
    }

    private void toggleMic() {
        if (!control) {
            Toast.makeText(this, "Bạn đang chỉ xem — không bật micro được",
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (micOn) {
            send("{\"t\":\"mic\",\"on\":false}");
            stopMic();
            return;
        }
        if (!peerOn) {
            Toast.makeText(this, "Chưa kết nối được máy kia", Toast.LENGTH_LONG).show();
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        startMic();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_MIC && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startMic();
        } else if (requestCode == REQ_MIC) {
            Toast.makeText(this, "Chưa cho phép micro — không nói sang máy kia được",
                    Toast.LENGTH_LONG).show();
        }
    }

    private synchronized void startMic() {
        if (micOn) return;
        try {
            int minBuf = AudioRecord.getMinBufferSize(16000,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            micRecord = new AudioRecord(MediaRecorder.AudioSource.MIC, 16000,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(minBuf, 6400));
            if (micRecord.getState() != AudioRecord.STATE_INITIALIZED) {
                micRecord.release();
                micRecord = null;
                Toast.makeText(this, "Không mở được micro", Toast.LENGTH_LONG).show();
                return;
            }
            micRecord.startRecording();
            micOn = true;
            send("{\"t\":\"mic\",\"on\":true}");
            ui.post(() -> micBtn.setText("Tắt micro"));
            micThread = new Thread(() -> {
                byte[] msg = new byte[3201]; // 0x04 + 100ms PCM16 16kHz mono
                msg[0] = 0x04;
                while (micOn && !stopping) {
                    AudioRecord rec = micRecord;
                    if (rec == null) break;
                    int n = rec.read(msg, 1, 3200);
                    if (n > 0 && isSilentPcm(msg, 1, n)) continue;
                    if (n > 0 && control) {
                        WsClient c = ws;
                        if (c != null && c.isOpen()) {
                            c.sendBinary(n == 3200 ? msg
                                    : java.util.Arrays.copyOf(msg, n + 1));
                        }
                    } else if (n < 0) {
                        break;
                    }
                }
            }, "dkx-viewer-mic");
            micThread.setDaemon(true);
            micThread.start();
        } catch (Exception e) {
            micOn = false;
            Toast.makeText(this, "Không mở được micro: " + e.getMessage(),
                    Toast.LENGTH_LONG).show();
        }
    }

    private synchronized void stopMic() {
        boolean was = micOn;
        micOn = false;
        if (micRecord != null) {
            try { micRecord.stop(); } catch (Exception ignored) { }
            try { micRecord.release(); } catch (Exception ignored) { }
            micRecord = null;
        }
        if (micThread != null) {
            micThread.interrupt();
            micThread = null;
        }
        if (was) ui.post(() -> micBtn.setText("Bật micro"));
    }

    private static boolean isSilentPcm(byte[] b, int off, int len) {
        for (int i = off; i + 1 < off + len; i += 2) {
            int sample = (b[i] & 0xFF) | (b[i + 1] << 8);
            if (sample > 64 || sample < -64) return false;
        }
        return true;
    }

    /** Tiếng micro máy kia gửi sang (0x04): phát ra loa máy này. */
    private void queueMicAudio(byte[] data) {
        if (data.length < 2) return;
        if (!audioOn) startAudioPlayback();
        queueAudio(data);
    }

    // ---------- đợt 1 (v6): chất lượng, hệ thống, chat ----------

    private void cycleQuality() {
        // Tự động -> Mượt (tay) -> Rõ nét (tay) -> Tự động...
        if (!qualityManual) {
            qualityManual = true;
            applyQuality(0, true);
        } else if (qualityIdx == 0) {
            applyQuality(2, true);
        } else {
            qualityManual = false;
            resetQualityMeasurement();
            applyQuality(1, true);
        }
    }

    private void resetQualityMeasurement() {
        qualityEvalAt = System.currentTimeMillis();
        qualityEvalFrames = framesReceived;
        qualityCooldownUntil = 0;
        latencyEmaMs = -1;
        qualityCandidate = -1;
        qualityCandidateStreak = 0;
        lastFps = 0;
    }

    private void applyQuality(int idx, boolean force) {
        if (!force && idx == qualityIdx) return;
        qualityIdx = idx;
        String q = idx == 0 ? "smooth" : idx == 2 ? "sharp" : "auto";
        String label = idx == 0 ? "Mượt" : idx == 2 ? "Rõ nét" : "Cân bằng";
        if (control && peerOn) {
            send("{\"t\":\"quality\",\"q\":\"" + q + "\"}");
        }
        ui.post(() -> qualityBtn.setText(qualityManual
                ? "Chất lượng: " + label + " (tay)"
                : "Chất lượng: Tự động (" + label + ")"));
    }

    /**
     * Tự chọn chất lượng theo độ trễ EMA + fps khung nhận, chống dao
     * động bằng ngưỡng trễ hai chiều, cần 2 lần đo liên tiếp cùng hướng
     * và nghỉ 9 giây sau mỗi lần đổi. Màn hình tĩnh fps thấp nhưng độ
     * trễ thấp thì không hạ chất lượng oan.
     */
    private void evaluateAutoQuality() {
        if (qualityManual || !control || !peerOn || latencyEmaMs < 0) return;
        long now = System.currentTimeMillis();
        if (qualityEvalAt == 0) {
            qualityEvalAt = now;
            qualityEvalFrames = framesReceived;
            return;
        }
        double elapsedSec = (now - qualityEvalAt) / 1000.0;
        if (elapsedSec < 2.5) return;
        lastFps = Math.max(0, framesReceived - qualityEvalFrames) / elapsedSec;
        qualityEvalAt = now;
        qualityEvalFrames = framesReceived;
        int desired;
        if (latencyEmaMs > 350 || (latencyEmaMs > 220 && lastFps < 5)) {
            desired = 0; // trễ cao: ưu tiên mượt
        } else if (latencyEmaMs < 120
                && (lastFps >= 9 || qualityIdx == 2 && lastFps >= 6
                        || lastFps < 2)) {
            desired = 2; // mạng tốt (hoặc màn hình tĩnh): rõ nét
        } else if (qualityIdx == 0 && latencyEmaMs > 180) {
            desired = 0; // chưa đủ tốt để rời Mượt
        } else if (qualityIdx == 2 && latencyEmaMs < 200) {
            desired = 2; // chưa đủ xấu để rời Rõ nét
        } else {
            desired = 1;
        }
        if (desired == qualityIdx || now < qualityCooldownUntil) {
            qualityCandidate = -1;
            qualityCandidateStreak = 0;
            return;
        }
        if (desired == qualityCandidate) qualityCandidateStreak++;
        else {
            qualityCandidate = desired;
            qualityCandidateStreak = 1;
        }
        if (qualityCandidateStreak >= 2) {
            qualityCandidate = -1;
            qualityCandidateStreak = 0;
            qualityCooldownUntil = now + 9000;
            applyQuality(desired, false);
        }
    }

    private void confirmSys(String action, String question) {
        if (!peerOn) {
            Toast.makeText(this, "Chưa kết nối được máy kia", Toast.LENGTH_LONG).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setMessage(question)
                .setPositiveButton("Đồng ý", (d, w) ->
                        send("{\"t\":\"sys\",\"a\":\"" + action + "\"}"))
                .setNegativeButton("Hủy", null)
                .show();
    }

    private void appendChat(String rawLine) {
        final String line = rawLine.length() > 2000
                ? rawLine.substring(0, 2000) : rawLine;
        ui.post(() -> {
            CharSequence cur = chatLogView.getText();
            String next = cur.length() == 0 ? line : cur + "\n" + line;
            if (next.length() > 4000) next = next.substring(next.length() - 4000);
            chatLogView.setText(next);
        });
    }

    private void sendChat() {
        String s = chatInput.getText().toString().trim();
        if (s.isEmpty()) return;
        send("{\"t\":\"chat\",\"s\":\"" + Json.esc(s) + "\"}");
        appendChat("Tôi: " + s);
        chatInput.setText("");
    }

    // ---------- file transfer ----------

    private void pickFile() {
        if (!control) {
            Toast.makeText(this, "Bạn đang chỉ xem — không gửi file được",
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (!peerOn) {
            Toast.makeText(this, "Chưa kết nối được máy kia", Toast.LENGTH_LONG).show();
            return;
        }
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(i, REQ_FILE);
    }

    private void pickFolder() {
        if (!control) {
            Toast.makeText(this, "Bạn đang chỉ xem — không gửi thư mục được",
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (!peerOn) {
            Toast.makeText(this, "Chưa kết nối được máy kia", Toast.LENGTH_LONG).show();
            return;
        }
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        startActivityForResult(i, REQ_FOLDER);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;
        if (requestCode == REQ_FOLDER) {
            Uri uri = data.getData();
            if (uri != null) fileTransfer.sendFolder(uri);
            return;
        }
        if (requestCode == REQ_FILE) {
            ClipData clip = data.getClipData();
            if (clip != null && clip.getItemCount() > 0) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri uri = clip.getItemAt(i).getUri();
                    if (uri != null) fileTransfer.sendFile(uri);
                }
            } else {
                Uri uri = data.getData();
                if (uri != null) fileTransfer.sendFile(uri);
            }
        }
    }

    // ---------- audio playback ----------

    private void toggleAudio() {
        if (!control && !audioOn) {
            Toast.makeText(this,
                    "Bạn đang chỉ xem — tiếng do người điều khiển bật/tắt",
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (audioOn) {
            send("{\"t\":\"audio\",\"on\":false}");
            stopAudioPlayback();
            return;
        }
        if (!peerOn) {
            Toast.makeText(this, "Chưa kết nối được máy kia", Toast.LENGTH_LONG).show();
            return;
        }
        if (!remoteAudio) {
            Toast.makeText(this, "Máy kia không phát được tiếng", Toast.LENGTH_LONG).show();
            return;
        }
        startAudioPlayback();
        send("{\"t\":\"audio\",\"on\":true}");
    }

    private synchronized void startAudioPlayback() {
        if (audioOn) return;
        int minBuf = AudioTrack.getMinBufferSize(16000,
                AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        audioTrack = new AudioTrack(
                new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(16000)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                Math.max(minBuf, 16000), // ~0.5s buffer
                AudioTrack.MODE_STREAM,
                AudioManager.AUDIO_SESSION_ID_GENERATE);
        audioQueue.clear();
        audioTrack.play();
        audioOn = true;
        ui.post(() -> audioBtn.setText("Tắt tiếng"));
        audioThread = new Thread(() -> {
            while (audioOn) {
                try {
                    byte[] chunk = audioQueue.take();
                    AudioTrack t = audioTrack;
                    if (t != null) t.write(chunk, 1, chunk.length - 1);
                } catch (InterruptedException e) {
                    break;
                } catch (Exception ignored) { }
            }
        }, "dkx-viewer-audio");
        audioThread.setDaemon(true);
        audioThread.start();
    }

    private synchronized void stopAudioPlayback() {
        boolean was = audioOn;
        audioOn = false;
        if (audioThread != null) {
            audioThread.interrupt();
            audioThread = null;
        }
        if (audioTrack != null) {
            try { audioTrack.stop(); } catch (Exception ignored) { }
            try { audioTrack.release(); } catch (Exception ignored) { }
            audioTrack = null;
        }
        audioQueue.clear();
        if (was) ui.post(() -> audioBtn.setText("Bật tiếng"));
    }

    private void queueAudio(byte[] data) {
        if (!audioOn || data.length < 2) return;
        // Giữ nguyên mảng gói, phát từ offset 1: khỏi copy PCM mỗi gói.
        if (!audioQueue.offer(data)) {
            audioQueue.poll(); // drop oldest, keep latency low
            audioQueue.offer(data);
        }
    }

    @Override
    protected void onDestroy() {
        if (!isFinishing()) {
            // Hệ thống thu hồi activity khi ở nền: giữ phiên + service chạy
            // tiếp, mở lại từ thông báo sẽ vào lại màn hình điều khiển.
            super.onDestroy();
            return;
        }
        stopping = true;
        ui.removeCallbacks(pingLoop);
        if (clipboardSync != null) clipboardSync.stop();
        try { stopService(new Intent(this, ViewerService.class)); }
        catch (Exception ignored) { }
        stopAudioPlayback();
        stopMic();
        if (fileTransfer != null) fileTransfer.shutdown();
        ui.removeCallbacks(holdChecker);
        ui.removeCallbacks(moveSender);
        if (decodeThread != null) decodeThread.interrupt();
        frameQueue.clear();
        if (ws != null) ws.close();
        if (wsThread != null) wsThread.interrupt();
        super.onDestroy();
    }
}
