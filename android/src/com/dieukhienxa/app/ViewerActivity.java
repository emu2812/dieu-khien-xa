package com.dieukhienxa.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.net.Uri;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Build;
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
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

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
    private WsClient ws;
    private Thread wsThread;
    private volatile boolean stopping;
    private volatile boolean peerOn;
    private volatile int remoteW = 0, remoteH = 0;

    private static final int REQ_FILE = 2001;

    private ImageView screen;
    private TextView statusView;
    private TextView fileStatusView;
    private Button audioBtn;
    private FileTransfer fileTransfer;
    private volatile boolean remoteAudio;
    private volatile boolean audioOn;
    private AudioTrack audioTrack;
    private Thread audioThread;
    private final BlockingQueue<byte[]> audioQueue = new ArrayBlockingQueue<>(12);
    private EditText textInput;
    // Đợt 1 (v6)
    private ClipboardSync clipboardSync;
    private TextView latencyView, chatLogView;
    private EditText chatInput;
    private Button qualityBtn, viewOnlyBtn, lockInputBtn, blankBtn;
    private volatile boolean viewOnlyOn, lockInputOn, blankOn;
    private int qualityIdx = 1; // 0 smooth, 1 auto, 2 sharp
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable pingLoop = new Runnable() {
        @Override public void run() {
            if (stopping) return;
            if (peerOn) {
                send("{\"t\":\"ping2\",\"ts\":" + System.currentTimeMillis() + "}");
            }
            ui.postDelayed(this, 3000);
        }
    };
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
        fileTransfer = new FileTransfer(this, new FileTransfer.Sender() {
            @Override public boolean sendText(String json) {
                WsClient c = ws;
                if (c == null || !c.isOpen()) return false;
                c.sendText(json);
                return true;
            }
            @Override public boolean sendBinary(byte[] data) {
                WsClient c = ws;
                if (c == null || !c.isOpen()) return false;
                c.sendBinary(data);
                return true;
            }
        }, s -> ui.post(() -> fileStatusView.setText(s)));
        clipboardSync = new ClipboardSync(this, new ClipboardSync.Sender() {
            @Override public boolean connected() { return peerOn; }
            @Override public void sendText(String json) { send(json); }
        });
        clipboardSync.start();
        buildUi();
        startKeepAliveService();
        connectLoop();
        ui.postDelayed(pingLoop, 3000);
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

        LinearLayout row3 = new LinearLayout(this);
        row3.addView(smallBtn("📁 Gửi file", v -> pickFile()));
        audioBtn = smallBtn("🔊 Bật tiếng", v -> toggleAudio());
        row3.addView(audioBtn);
        latencyView = new TextView(this);
        latencyView.setTextColor(Color.rgb(147, 197, 253));
        latencyView.setTextSize(13);
        latencyView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams latP = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        latencyView.setLayoutParams(latP);
        row3.addView(latencyView);
        root.addView(row3);

        LinearLayout row4 = new LinearLayout(this);
        qualityBtn = smallBtn("Chất lượng: Tự động", v -> cycleQuality());
        row4.addView(qualityBtn);
        viewOnlyBtn = smallBtn("👁 Chỉ xem: Tắt", v -> {
            viewOnlyOn = !viewOnlyOn;
            send("{\"t\":\"viewonly\",\"on\":" + viewOnlyOn + "}");
            viewOnlyBtn.setText(viewOnlyOn ? "👁 Chỉ xem: BẬT" : "👁 Chỉ xem: Tắt");
        });
        row4.addView(viewOnlyBtn);
        lockInputBtn = smallBtn("Khóa nhập máy kia: Tắt", v -> {
            lockInputOn = !lockInputOn;
            send("{\"t\":\"lockinput\",\"on\":" + lockInputOn + "}");
            lockInputBtn.setText(lockInputOn
                    ? "Khóa nhập máy kia: BẬT" : "Khóa nhập máy kia: Tắt");
        });
        row4.addView(lockInputBtn);
        blankBtn = smallBtn("Màn hình đen: Tắt", v -> {
            blankOn = !blankOn;
            send("{\"t\":\"blank\",\"on\":" + blankOn + "}");
            blankBtn.setText(blankOn ? "Màn hình đen: BẬT" : "Màn hình đen: Tắt");
        });
        row4.addView(blankBtn);
        root.addView(row4);

        LinearLayout row5 = new LinearLayout(this);
        row5.addView(smallBtn("🔒 Khóa máy kia", v -> confirmSys("lock",
                "Khóa màn hình máy kia?")));
        row5.addView(smallBtn("Khởi động lại máy kia", v -> confirmSys("restart",
                "Khởi động lại máy kia? Phiên điều khiển sẽ ngắt.")));
        row5.addView(smallBtn("Tắt máy kia", v -> confirmSys("shutdown",
                "Tắt máy kia? Phiên điều khiển sẽ ngắt.")));
        root.addView(row5);

        chatLogView = new TextView(this);
        chatLogView.setTextColor(Color.WHITE);
        chatLogView.setTextSize(13);
        chatLogView.setPadding(24, 4, 24, 4);
        ScrollView chatScroll = new ScrollView(this);
        chatScroll.addView(chatLogView);
        LinearLayout.LayoutParams chatP = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 140);
        chatScroll.setLayoutParams(chatP);
        root.addView(chatScroll);

        LinearLayout rowChat = new LinearLayout(this);
        chatInput = new EditText(this);
        chatInput.setHint("Nhắn tin cho máy kia");
        chatInput.setTextColor(Color.WHITE);
        chatInput.setHintTextColor(Color.GRAY);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 3f);
        chatInput.setLayoutParams(cp);
        rowChat.addView(chatInput);
        rowChat.addView(smallBtn("💬 Gửi", v -> sendChat()));
        root.addView(rowChat);

        fileStatusView = new TextView(this);
        fileStatusView.setTextColor(Color.rgb(147, 197, 253));
        fileStatusView.setTextSize(13);
        fileStatusView.setPadding(24, 4, 24, 12);
        root.addView(fileStatusView);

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
                    @Override public void onBinary(byte[] data) { handleBinary(data); }
                    @Override public void onClosed(String reason) {
                        peerOn = false;
                        stopAudioPlayback();
                        if (fileTransfer != null) fileTransfer.cancelAll();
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
                if (!peerOn) {
                    stopAudioPlayback();
                    if (fileTransfer != null) fileTransfer.cancelAll();
                }
                setStatus(peerOn ? "Đang điều khiển máy kia"
                        : "Máy kia chưa vào / đã thoát — đang chờ…");
                break;
            case "file-begin":
            case "file-end":
            case "file-cancel":
            case "file-done":
                if (fileTransfer != null) fileTransfer.handleText(json);
                break;
            case "info": {
                remoteW = (int) Json.num(json, "w", 0);
                remoteH = (int) Json.num(json, "h", 0);
                String name = Json.str(json, "name");
                remoteAudio = Json.bool(json, "audio");
                setStatus("Đang điều khiển: " + (name == null ? "máy kia" : name)
                        + " (" + remoteW + "×" + remoteH + ")"
                        + (remoteAudio ? "" : " — máy kia không phát được tiếng"));
                break;
            }
            case "clip": {
                String clip = Json.str(json, "s");
                if (clip != null && clipboardSync != null) clipboardSync.receive(clip);
                break;
            }
            case "pong2": {
                long ts = (long) Json.num(json, "ts", 0);
                if (ts > 0) {
                    long ms = System.currentTimeMillis() - ts;
                    ui.post(() -> latencyView.setText("Độ trễ: " + ms + " ms"));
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
                setStatus("Máy kia đã chấp nhận — đang điều khiển");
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

    private void handleBinary(byte[] data) {
        if (data.length == 0) return;
        switch (data[0]) {
            case 0x01: showFrame(data, 1); break;
            case 0x02: if (fileTransfer != null) fileTransfer.handleChunk(data); break;
            case 0x03: queueAudio(data); break;
            default:
                // Legacy v1 frame without type byte (raw JPEG starts 0xFF).
                if ((data[0] & 0xFF) == 0xFF) showFrame(data, 0);
                break;
        }
    }

    private void showFrame(byte[] jpeg, int offset) {
        if (!decoding.compareAndSet(false, true)) return; // drop frame if busy
        Bitmap bmp = BitmapFactory.decodeByteArray(jpeg, offset, jpeg.length - offset);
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
        ViewerService.updateStatus(s);
    }

    // Foreground service nhẹ: xuống nền vẫn giữ kết nối/tiếng/nhận file,
    // thông báo thường trực chạm vào quay lại màn hình này.
    private void startKeepAliveService() {
        try {
            Intent svc = new Intent(this, ViewerService.class);
            svc.putExtra(ViewerService.EXTRA_CODE, code);
            svc.putExtra(ViewerService.EXTRA_PASS, pass);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc);
            else startService(svc);
        } catch (Exception ignored) { }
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

    // ---------- đợt 1 (v6): chất lượng, hệ thống, chat ----------

    private void cycleQuality() {
        qualityIdx = (qualityIdx + 1) % 3;
        String q = qualityIdx == 0 ? "smooth" : qualityIdx == 2 ? "sharp" : "auto";
        String label = qualityIdx == 0 ? "Mượt" : qualityIdx == 2 ? "Rõ nét" : "Tự động";
        qualityBtn.setText("Chất lượng: " + label);
        send("{\"t\":\"quality\",\"q\":\"" + q + "\"}");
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

    private void appendChat(String line) {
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
        if (!peerOn) {
            Toast.makeText(this, "Chưa kết nối được máy kia", Toast.LENGTH_LONG).show();
            return;
        }
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        startActivityForResult(i, REQ_FILE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE && resultCode == RESULT_OK && data != null) {
            Uri uri = data.getData();
            if (uri != null) fileTransfer.sendFile(uri);
        }
    }

    // ---------- audio playback ----------

    private void toggleAudio() {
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
        ui.post(() -> audioBtn.setText("🔇 Tắt tiếng"));
        audioThread = new Thread(() -> {
            while (audioOn) {
                try {
                    byte[] chunk = audioQueue.take();
                    AudioTrack t = audioTrack;
                    if (t != null) t.write(chunk, 0, chunk.length);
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
        if (was) ui.post(() -> audioBtn.setText("🔊 Bật tiếng"));
    }

    private void queueAudio(byte[] data) {
        if (!audioOn || data.length < 2) return;
        byte[] pcm = new byte[data.length - 1];
        System.arraycopy(data, 1, pcm, 0, pcm.length);
        if (!audioQueue.offer(pcm)) {
            audioQueue.poll(); // drop oldest, keep latency low
            audioQueue.offer(pcm);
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
        if (fileTransfer != null) fileTransfer.cancelAll();
        ui.removeCallbacks(holdChecker);
        if (ws != null) ws.close();
        if (wsThread != null) wsThread.interrupt();
        super.onDestroy();
    }
}
