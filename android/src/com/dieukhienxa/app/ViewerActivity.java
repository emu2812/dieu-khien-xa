package com.dieukhienxa.app;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Viewer mode: shows the remote JPEG stream full-screen and turns
 * touches into protocol commands. Tap = tap, quick drag = swipe,
 * hold-then-drag = down/move/up.
 */
public class ViewerActivity extends Activity {

    private String code, pass;
    private WsClient ws;
    private Thread wsThread;
    private volatile boolean stopping;
    private volatile boolean peerOn;
    private volatile int remoteW = 0, remoteH = 0;

    private ImageView screen;
    private TextView statusView;
    private EditText textInput;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final AtomicBoolean decoding = new AtomicBoolean(false);

    // Touch state
    private float downX, downY;
    private long downAt;
    private boolean holdMode;
    private boolean movedFar;
    private final Runnable holdChecker = () -> {
        if (!holdMode && !movedFar) {
            holdMode = true;
            sendDown(downX, downY);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        code = getIntent().getStringExtra("code");
        pass = getIntent().getStringExtra("pass");
        buildUi();
        connectLoop();
    }

    private Button smallBtn(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setTextSize(13);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        b.setLayoutParams(p);
        return b;
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);

        statusView = new TextView(this);
        statusView.setTextColor(Color.WHITE);
        statusView.setTextSize(14);
        statusView.setPadding(24, 16, 24, 8);
        statusView.setText("Đang kết nối mã " + code + "…");
        root.addView(statusView);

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
        root.addView(frame);
        screen.setOnTouchListener(this::onScreenTouch);

        LinearLayout row1 = new LinearLayout(this);
        row1.addView(smallBtn("◀ Back", v -> sendBtn("back")));
        row1.addView(smallBtn("⌂ Home", v -> sendBtn("home")));
        row1.addView(smallBtn("▣ Gần đây", v -> sendBtn("recents")));
        row1.addView(smallBtn("Chuột phải", v -> sendBtn("right")));
        row1.addView(smallBtn("Cuộn ↑", v -> sendBtn("scrollup")));
        row1.addView(smallBtn("Cuộn ↓", v -> sendBtn("scrolldown")));
        root.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        textInput = new EditText(this);
        textInput.setHint("Gõ chữ gửi sang máy kia");
        textInput.setTextColor(Color.WHITE);
        textInput.setHintTextColor(Color.GRAY);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 3f);
        textInput.setLayoutParams(tp);
        row2.addView(textInput);
        row2.addView(smallBtn("Gửi chữ", v -> {
            String s = textInput.getText().toString();
            if (!s.isEmpty()) {
                send("{\"t\":\"text\",\"s\":\"" + Json.esc(s) + "\"}");
                textInput.setText("");
            }
        }));
        row2.addView(smallBtn("Enter", v -> sendKey("Enter")));
        row2.addView(smallBtn("⌫", v -> sendKey("Backspace")));
        root.addView(row2);

        setContentView(root);
    }

    // ---------- connection ----------

    private void connectLoop() {
        wsThread = new Thread(() -> {
            int backoff = 2000;
            while (!stopping) {
                String path = "/ws?role=viewer&code=" + code + "&pass=" + pass;
                ws = new WsClient(HostService.SERVER_HOST, path, new WsClient.Listener() {
                    @Override public void onOpen() {
                        setStatus("Đã nối máy chủ, đang chờ máy kia (mã " + code + ")…");
                    }
                    @Override public void onText(String text) { handleText(text); }
                    @Override public void onBinary(byte[] data) { showFrame(data); }
                    @Override public void onClosed(String reason) {
                        peerOn = false;
                        if (!stopping) setStatus(reason + " — tự kết nối lại…");
                    }
                });
                try {
                    ws.connect();
                    backoff = 2000;
                } catch (Exception e) {
                    if (!stopping) setStatus("Không kết nối được: " + e.getMessage());
                }
                if (stopping) break;
                try { Thread.sleep(backoff); } catch (InterruptedException e) { break; }
                backoff = Math.min(15000, backoff * 2);
            }
        }, "dkx-viewer-ws");
        wsThread.setDaemon(true);
        wsThread.start();
    }

    private void handleText(String json) {
        String t = Json.str(json, "t");
        if (t == null) return;
        switch (t) {
            case "peer":
                peerOn = Json.bool(json, "on");
                setStatus(peerOn ? "Đang điều khiển máy kia"
                        : "Máy kia chưa vào / đã thoát — đang chờ…");
                break;
            case "info": {
                remoteW = (int) Json.num(json, "w", 0);
                remoteH = (int) Json.num(json, "h", 0);
                String name = Json.str(json, "name");
                setStatus("Đang điều khiển: " + (name == null ? "máy kia" : name)
                        + " (" + remoteW + "×" + remoteH + ")");
                break;
            }
            case "err": {
                String m = Json.str(json, "m");
                setStatus("Lỗi: " + (m == null ? "sai mã/mật khẩu" : m));
                ui.post(() -> Toast.makeText(this,
                        "Lỗi: " + (m == null ? "sai mã hoặc mật khẩu" : m),
                        Toast.LENGTH_LONG).show());
                break;
            }
            default:
                break;
        }
    }

    private void showFrame(byte[] jpeg) {
        if (!decoding.compareAndSet(false, true)) return; // drop frame if busy
        Bitmap bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
        if (bmp == null) {
            decoding.set(false);
            return;
        }
        if (remoteW == 0) { remoteW = bmp.getWidth(); remoteH = bmp.getHeight(); }
        ui.post(() -> {
            screen.setImageBitmap(bmp);
            decoding.set(false);
        });
    }

    private void setStatus(String s) {
        ui.post(() -> statusView.setText(s));
    }

    // ---------- sending ----------

    private void send(String json) {
        WsClient c = ws;
        if (c != null && c.isOpen()) c.sendText(json);
    }

    private void sendBtn(String b) { send("{\"t\":\"btn\",\"b\":\"" + b + "\"}"); }
    private void sendKey(String k) { send("{\"t\":\"key\",\"k\":\"" + k + "\"}"); }

    private String pt(String t, float nx, float ny) {
        return String.format(Locale.US, "{\"t\":\"%s\",\"x\":%.4f,\"y\":%.4f}", t, nx, ny);
    }

    private void sendDown(float viewX, float viewY) {
        float[] n = normalize(viewX, viewY);
        if (n != null) send(pt("down", n[0], n[1]));
    }

    /** Map a touch point in the ImageView to normalized 0..1 remote coords. */
    private float[] normalize(float vx, float vy) {
        int vw = screen.getWidth(), vh = screen.getHeight();
        if (vw == 0 || vh == 0 || remoteW == 0 || remoteH == 0) return null;
        float scale = Math.min((float) vw / remoteW, (float) vh / remoteH);
        float dispW = remoteW * scale, dispH = remoteH * scale;
        float offX = (vw - dispW) / 2f, offY = (vh - dispH) / 2f;
        float nx = (vx - offX) / dispW;
        float ny = (vy - offY) / dispH;
        nx = Math.max(0f, Math.min(1f, nx));
        ny = Math.max(0f, Math.min(1f, ny));
        return new float[]{nx, ny};
    }

    private boolean onScreenTouch(View v, MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX(); downY = e.getY();
                downAt = System.currentTimeMillis();
                holdMode = false;
                movedFar = false;
                ui.postDelayed(holdChecker, 400);
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = e.getX() - downX, dy = e.getY() - downY;
                if (Math.hypot(dx, dy) > 24) movedFar = true;
                if (holdMode) {
                    float[] n = normalize(e.getX(), e.getY());
                    if (n != null) send(pt("move", n[0], n[1]));
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                ui.removeCallbacks(holdChecker);
                long dur = System.currentTimeMillis() - downAt;
                float[] a = normalize(downX, downY);
                float[] b = normalize(e.getX(), e.getY());
                if (a == null || b == null) return true;
                if (holdMode) {
                    send(pt("up", b[0], b[1]));
                } else if (movedFar) {
                    send(String.format(Locale.US,
                            "{\"t\":\"swipe\",\"x1\":%.4f,\"y1\":%.4f,\"x2\":%.4f,\"y2\":%.4f,\"ms\":%d}",
                            a[0], a[1], b[0], b[1], Math.max(80, Math.min(1500, dur))));
                } else {
                    send(pt("tap", b[0], b[1]));
                }
                holdMode = false;
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                ui.removeCallbacks(holdChecker);
                if (holdMode) {
                    float[] b = normalize(e.getX(), e.getY());
                    if (b != null) send(pt("up", b[0], b[1]));
                    holdMode = false;
                }
                return true;
            default:
                return false;
        }
    }

    @Override
    protected void onDestroy() {
        stopping = true;
        ui.removeCallbacks(holdChecker);
        if (ws != null) ws.close();
        if (wsThread != null) wsThread.interrupt();
        super.onDestroy();
    }
}
