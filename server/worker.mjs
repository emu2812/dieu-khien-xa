// Điều Khiển Xa — Cloudflare Worker + Durable Object relay.
// Giao thức: xem ../PROTOCOL.md. Không lưu khung hình, không log pass.

const PAGE = `<!DOCTYPE html>
<html lang="vi">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no">
<title>Điều Khiển Xa</title>
<style>
  * { box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
  body { margin:0; font-family: system-ui, -apple-system, "Segoe UI", Roboto, sans-serif;
         background:#0f172a; color:#e2e8f0; }
  header { padding:14px 16px 6px; text-align:center; }
  h1 { margin:0; font-size:24px; letter-spacing:.5px; }
  .sub { color:#94a3b8; font-size:13px; margin-top:4px; }
  main { max-width:980px; margin:0 auto; padding:10px 12px 28px; }
  .card { background:#1e293b; border:1px solid #334155; border-radius:14px; padding:14px; margin-bottom:12px; }
  .row { display:flex; gap:10px; flex-wrap:wrap; align-items:flex-end; }
  label { display:block; font-size:13px; color:#94a3b8; margin-bottom:5px; }
  input[type=text], input[type=tel] { background:#0f172a; color:#f1f5f9; border:1px solid #475569;
    border-radius:10px; padding:12px; font-size:20px; letter-spacing:3px; text-align:center; width:150px; }
  input#txt { width:100%; font-size:16px; letter-spacing:0; text-align:left; }
  button { background:#334155; color:#f1f5f9; border:1px solid #475569; border-radius:10px;
    padding:11px 14px; font-size:15px; cursor:pointer; min-height:44px; }
  button:active { background:#475569; }
  button.primary { background:#2563eb; border-color:#2563eb; font-weight:600; padding:12px 22px; }
  button.danger { background:#7f1d1d; border-color:#991b1b; }
  button:disabled { opacity:.45; cursor:default; }
  #status { font-size:14px; margin-top:10px; min-height:20px; }
  .dot { display:inline-block; width:10px; height:10px; border-radius:50%; background:#64748b;
    margin-right:7px; vertical-align:middle; }
  .dot.on { background:#22c55e; } .dot.wait { background:#eab308; } .dot.err { background:#ef4444; }
  #screenWrap { background:#020617; border:1px solid #334155; border-radius:14px; overflow:hidden;
    display:flex; align-items:center; justify-content:center; min-height:220px; touch-action:none;
    user-select:none; -webkit-user-select:none; position:relative; }
  #screen { max-width:100%; max-height:72vh; display:none; pointer-events:none; }
  #placeholder { color:#64748b; text-align:center; padding:44px 18px; font-size:15px; line-height:1.6; }
  #peerInfo { font-size:13px; color:#94a3b8; margin-top:8px; min-height:17px; }
  .btns { display:flex; gap:8px; flex-wrap:wrap; margin-top:10px; }
  .btns button { flex:1 1 auto; }
  .keys button { padding:9px 10px; font-size:14px; min-height:40px; }
  .dl { display:flex; gap:10px; flex-wrap:wrap; }
  .dl a { flex:1 1 200px; text-align:center; background:#0f766e; color:#fff; text-decoration:none;
    border-radius:10px; padding:13px; font-weight:600; font-size:15px; }
  .hint { color:#94a3b8; font-size:13px; line-height:1.55; }
  h2 { font-size:16px; margin:0 0 10px; }
  .bar { height:10px; background:#0f172a; border:1px solid #475569; border-radius:6px;
    overflow:hidden; margin-top:8px; display:none; }
  .bar > div { height:100%; width:0%; background:#22c55e; transition:width .2s; }
  #fileStatus { font-size:14px; margin-top:8px; min-height:20px; line-height:1.5; }
  body.dragover #screenWrap { outline:3px dashed #22c55e; outline-offset:-3px; }
</style>
</head>
<body>
<header>
  <h1>Điều Khiển Xa</h1>
  <div class="sub">Điều khiển trực tiếp điện thoại Android và máy tính Windows ngay trên trang web này, không cần cài thêm gì ở phía điều khiển</div>
</header>
<main>
  <div class="card">
    <div class="row">
      <div><label for="code">Mã kết nối (6 số)</label>
        <input id="code" type="tel" inputmode="numeric" maxlength="6" placeholder="000000" autocomplete="off"></div>
      <div><label for="pass">Mật khẩu (4-8 số)</label>
        <input id="pass" type="tel" inputmode="numeric" maxlength="8" placeholder="0000" autocomplete="off"></div>
      <button id="btnConnect" class="primary">Kết nối và điều khiển</button>
      <button id="btnDisconnect" class="danger" disabled>Ngắt</button>
    </div>
    <div id="status"><span class="dot" id="dot"></span><span id="statusText">Chưa kết nối. Mở app trên máy cần điều khiển, lấy mã và mật khẩu rồi nhập vào đây.</span></div>
    <div id="peerInfo"></div>
  </div>

  <div id="screenWrap" tabindex="0">
    <div id="placeholder">Màn hình máy kia sẽ hiện ở đây.<br>Di chuột là con trỏ máy kia đi theo, click/kéo/lăn chuột như dùng trực tiếp. Click vào màn hình rồi gõ bàn phím trực tiếp.</div>
    <img id="screen" alt="Màn hình máy được điều khiển" draggable="false">
  </div>

  <div class="card">
    <div class="btns">
      <button data-btn="back">◀ Quay lại</button>
      <button data-btn="home">⌂ Màn hình chính</button>
      <button data-btn="recents">▦ Ứng dụng gần đây</button>
    </div>
    <div class="btns">
      <button data-btn="right">Chuột phải</button>
      <button data-btn="middle">Chuột giữa</button>
      <button data-btn="scrollup">Cuộn lên</button>
      <button data-btn="scrolldown">Cuộn xuống</button>
    </div>
    <div class="row" style="margin-top:12px">
      <div style="flex:1 1 220px"><label for="txt">Gõ văn bản gửi sang máy kia</label>
        <input id="txt" type="text" placeholder="Nhập chữ rồi bấm Gửi chữ" autocomplete="off"></div>
      <button id="btnText" class="primary">Gửi chữ</button>
    </div>
    <div class="btns keys" id="keyBtns"></div>
    <div class="hint" style="margin-top:10px">Mẹo: khi đã kết nối, gõ phím trên bàn phím máy này cũng gửi sang máy kia (trừ khi đang gõ trong ô nhập ở trên).</div>
  </div>

  <div class="card">
    <h2>Truyền file và âm thanh</h2>
    <div class="btns">
      <button id="btnPickFile">📁 Chọn file gửi sang máy kia</button>
      <button id="btnBrowse">🗂 Duyệt file máy kia</button>
      <button id="btnAudio">🔇 Bật tiếng máy kia</button>
      <button id="btnMic">🎤 Bật micro nói sang máy kia</button>
      <button id="btnScreen" style="display:none">🖥 Màn hình 1</button>
    </div>
    <input id="fileInput" type="file" style="display:none">
    <div class="bar" id="fileBarWrap"><div id="fileBar"></div></div>
    <div id="fileBrowser"></div>
    <div id="fileStatus">Kéo-thả file vào trang này cũng gửi được (tối đa 200MB). File máy kia gửi sang sẽ tự tải xuống máy này.</div>
  </div>

  <div class="card">
    <h2>Danh bạ thiết bị</h2>
    <div class="btns" id="deviceList"></div>
    <div class="row" style="margin-top:10px">
      <div style="flex:1 1 180px"><label for="devName">Tên máy để lưu</label>
        <input id="devName" type="text" placeholder="Ví dụ: Máy ở nhà" autocomplete="off"></div>
      <button id="btnSaveDev">Lưu máy hiện tại</button>
    </div>
    <div class="hint" style="margin-top:8px">Danh bạ chỉ lưu trên trình duyệt này. Bấm tên máy là điền mã và kết nối ngay.</div>
  </div>

  <div class="card">
    <h2>Điều khiển nâng cao</h2>
    <div class="btns">
      <button id="btnFullscreen">⛶ Toàn màn hình</button>
      <button id="btnShot">📷 Chụp màn hình máy kia</button>
      <button id="btnRecord">⏺ Quay phiên</button>
      <span id="latency" class="hint"></span>
    </div>
    <div class="btns" style="margin-top:10px">
      <span class="hint">Chất lượng hình:</span>
      <button data-quality="smooth">Mượt</button>
      <button data-quality="auto">Tự động</button>
      <button data-quality="sharp">Rõ nét</button>
    </div>
    <div class="btns" style="margin-top:10px">
      <button id="btnViewOnly">👁 Chỉ xem: Tắt</button>
      <button id="btnLockInput">🔒 Khóa chuột/phím máy kia: Tắt</button>
      <button id="btnBlank">⬛ Màn hình đen riêng tư: Tắt</button>
    </div>
    <div class="btns" style="margin-top:10px">
      <button id="btnClip">📋 Gửi clipboard sang máy kia</button>
      <button id="btnSysLock">Khóa máy kia</button>
      <button id="btnSysRestart">Khởi động lại máy kia</button>
      <button id="btnSysShutdown" class="danger">Tắt máy kia</button>
    </div>
    <div id="chatLog" class="hint" style="margin-top:12px;white-space:pre-wrap"></div>
    <div class="row" style="margin-top:8px">
      <div style="flex:1 1 220px"><label for="chatTxt">Nhắn tin trong phiên</label>
        <input id="chatTxt" type="text" placeholder="Nhập tin nhắn rồi bấm Gửi" autocomplete="off"></div>
      <button id="btnChat" class="primary">Gửi tin</button>
    </div>
  </div>

  <div class="card">
    <h2>Tải app cho máy cần điều khiển</h2>
    <div class="dl">
      <a href="/tai-android">Tải app Android (APK)</a>
      <a href="/tai-windows">Tải app Windows (EXE)</a>
    </div>
    <div class="hint" id="versionInfo" style="margin-top:10px">Đang kiểm tra phiên bản mới nhất…</div>
    <div class="hint" style="margin-top:6px">Cài app trên điện thoại hoặc máy tính cần điều khiển, mở chế độ chờ kết nối để lấy mã 6 số và mật khẩu 4 số, rồi nhập ở trên. Trang web này dùng để điều khiển; app cài trên máy kia mới là phía được điều khiển.</div>
  </div>
</main>
<script>
(function () {
  var $ = function (id) { return document.getElementById(id); };
  var ws = null, connected = false, manualClose = false, reconnectTimer = null;
  var reconnectDelay = 1000, pingTimer = null, lastUrl = null, frames = 0, fpsTimer = null;
  var peerName = "", peerKind = "", peerScreens = 1, curScreen = 0;
  try { $("code").value = localStorage.getItem("dkx_code") || ""; $("pass").value = localStorage.getItem("dkx_pass") || ""; } catch (e) {}

  function setStatus(text, cls) {
    $("statusText").textContent = text;
    $("dot").className = "dot" + (cls ? " " + cls : "");
  }
  function send(obj) {
    if (window.__dkxSendRaw) return window.__dkxSendRaw(obj);
    if (ws && ws.readyState === 1) { ws.send(JSON.stringify(obj)); return true; }
    return false;
  }
  function clamp01(v) { return Math.max(0, Math.min(1, v)); }
  function round4(v) { return Math.round(v * 10000) / 10000; }

  function connect() {
    var code = $("code").value.replace(/\\D/g, "");
    var pass = $("pass").value.replace(/\\D/g, "");
    if (code.length !== 6 || pass.length < 4 || pass.length > 8) {
      setStatus("Nhập đủ mã 6 số và mật khẩu 4-8 số.", "err"); return;
    }
    try { localStorage.setItem("dkx_code", code); localStorage.setItem("dkx_pass", pass); } catch (e) {}
    manualClose = false;
    if (window.__dkxSetupEnc) window.__dkxSetupEnc(code, pass);
    if (ws) { try { ws.close(); } catch (e) {} ws = null; }
    var proto = location.protocol === "https:" ? "wss:" : "ws:";
    var url = proto + "//" + location.host + "/ws?role=viewer&code=" + code + "&pass=" + pass;
    setStatus("Đang kết nối tới máy " + code + "…", "wait");
    if (document.activeElement) document.activeElement.blur();
    ws = new WebSocket(url);
    ws.binaryType = "arraybuffer";
    ws.onopen = function () {
      connected = true; reconnectDelay = 1000;
      $("btnConnect").disabled = true; $("btnDisconnect").disabled = false;
      setStatus("Đã vào phòng, đang chờ máy kia gửi hình…", "wait");
      if (audioOn) send({ t: "audio", on: true });
      clearInterval(pingTimer);
      pingTimer = setInterval(function () { send({ t: "ping" }); }, 20000);
      clearInterval(fpsTimer); frames = 0;
      fpsTimer = setInterval(function () {
        if (peerName) $("peerInfo").textContent = peerName + " · " + frames + " hình/giây";
        frames = 0;
      }, 1000);
    };
    ws.onmessage = function (ev) {
      if (typeof ev.data !== "string") {
        var rawBuf = new Uint8Array(ev.data);
        if (rawBuf.length && rawBuf[0] === 0xEE && window.__dkxDecryptBinary) {
          var self1 = ws;
          window.__dkxDecryptBinary(rawBuf).then(function (pt) {
            if (pt && self1.onmessage) self1.onmessage({ data: pt.buffer });
          });
          return;
        }
        var buf = new Uint8Array(ev.data);
        if (!buf.length) return;
        var kind = buf[0];
        if (kind === 0x02) { onFileChunk(buf); return; }
        if (kind === 0x03) { onAudioChunk(buf); return; }
        // 0x01 + JPEG (v2); 0xFF = JPEG không tiền tố (host cũ), vẫn hiển thị.
        var jpg = kind === 0x01 ? buf.subarray(1) : buf;
        frames++;
        var url2 = URL.createObjectURL(new Blob([jpg], { type: "image/jpeg" }));
        var img = $("screen");
        img.onload = function () { if (lastUrl) URL.revokeObjectURL(lastUrl); lastUrl = url2; };
        img.src = url2;
        img.style.display = "block";
        $("placeholder").style.display = "none";
        if (connected) setStatus("Đang điều khiển máy " + code + ".", "on");
        return;
      }
      var m; try { m = JSON.parse(ev.data); } catch (e) { return; }
      if (m.t === "enc" && window.__dkxDecryptText) {
        var self2 = ws;
        window.__dkxDecryptText(m).then(function (inner) {
          if (inner && self2.onmessage) self2.onmessage({ data: JSON.stringify(inner) });
        });
        return;
      }
      if (m.t === "ls-result" && window.__dkxLsResult) { window.__dkxLsResult(m); return; }
      if (m.t === "info") {
        peerName = (m.name || "Máy kia") + (m.kind === "phone" ? " (điện thoại)" : m.kind === "pc" ? " (máy tính)" : "")
          + (m.w && m.h ? " · " + m.w + "×" + m.h : "");
        $("peerInfo").textContent = peerName;
        peerKind = m.kind || "";
        peerScreens = m.screens || 1;
        if (m.enc && window.__dkxEnableEnc) window.__dkxEnableEnc();
        $("btnScreen").style.display = peerScreens > 1 ? "" : "none";
        peerAudio = !!m.audio;
        updateAudioBtn();
      } else if (m.t === "file-begin") {
        onFileBegin(m);
      } else if (m.t === "file-end") {
        onFileEnd(m);
      } else if (m.t === "file-cancel") {
        onFileCancel(m);
      } else if (m.t === "file-done") {
        onFileDone(m);
      } else if (m.t === "peer") {
        if (m.on) setStatus("Máy kia đã vào, đang chờ hình…", "wait");
        else { peerKind = ""; setStatus("Máy kia đã ngắt kết nối. Vẫn giữ phòng, chờ máy kia vào lại…", "wait"); }
      } else if (window.__dkxOnText && ["clip","pong2","chat","wait-accept","accepted","rejected"].indexOf(m.t) >= 0) {
        window.__dkxOnText(m);
      } else if (m.t === "err") {
        manualClose = true;
        setStatus(m.m || "Không kết nối được. Kiểm tra lại mã và mật khẩu.", "err");
      }
    };
    ws.onclose = function () {
      connected = false; peerKind = "";
      clearInterval(pingTimer); clearInterval(fpsTimer);
      $("btnConnect").disabled = false; $("btnDisconnect").disabled = true;
      if (!manualClose) {
        setStatus("Mất kết nối, tự kết nối lại sau " + Math.round(reconnectDelay / 1000) + " giây…", "wait");
        clearTimeout(reconnectTimer);
        reconnectTimer = setTimeout(connect, reconnectDelay);
        reconnectDelay = Math.min(reconnectDelay * 2, 15000);
      }
    };
    ws.onerror = function () { try { ws.close(); } catch (e) {} };
  }

  $("btnConnect").addEventListener("click", connect);
  $("btnDisconnect").addEventListener("click", function () {
    manualClose = true; clearTimeout(reconnectTimer);
    if (ws) { try { ws.close(); } catch (e) {} ws = null; }
    setStatus("Đã ngắt kết nối.", "");
    $("btnConnect").disabled = false; $("btnDisconnect").disabled = true;
  });
  ["code", "pass"].forEach(function (id) {
    $(id).addEventListener("keydown", function (e) { if (e.key === "Enter") connect(); });
  });

  // ---- Chạm / click / kéo trên khung hình ----
  var wrap = $("screenWrap"), img = $("screen");
  var drag = null;
  function posOf(e) {
    var r = img.getBoundingClientRect();
    if (!r.width || !r.height) return null;
    return { x: round4(clamp01((e.clientX - r.left) / r.width)),
             y: round4(clamp01((e.clientY - r.top) / r.height)) };
  }
  wrap.addEventListener("pointerdown", function (e) {
    if (!connected || img.style.display === "none") return;
    var p = posOf(e); if (!p) return;
    if (document.activeElement) document.activeElement.blur();
    wrap.focus();
    wrap.setPointerCapture(e.pointerId);
    if (e.pointerType === "mouse" && e.button === 1) {
      if (peerKind === "pc") send({ t: "move", x: p.x, y: p.y });
      send({ t: "btn", b: "middle" });
      e.preventDefault(); return;
    }
    if (e.pointerType === "mouse" && e.button === 2) { e.preventDefault(); return; }
    drag = { id: e.pointerId, x0: p.x, y0: p.y, x: p.x, y: p.y, t0: Date.now(),
             sentDown: false, moved: false, lastMove: 0, mouse: e.pointerType === "mouse" };
    if (drag.mouse && peerKind === "pc") { send({ t: "down", x: p.x, y: p.y }); drag.sentDown = true; }
    e.preventDefault();
  });
  var lastHover = 0;
  wrap.addEventListener("pointermove", function (e) {
    if (!drag && e.pointerType === "mouse" && connected && peerKind === "pc" && img.style.display !== "none") {
      if (Date.now() - lastHover > 50) {
        lastHover = Date.now();
        var hp = posOf(e); if (hp) send({ t: "move", x: hp.x, y: hp.y });
      }
      return;
    }
    if (!drag || e.pointerId !== drag.id) return;
    var p = posOf(e); if (!p) return;
    drag.x = p.x; drag.y = p.y;
    var dist = Math.hypot(p.x - drag.x0, p.y - drag.y0);
    if (dist > 0.012) drag.moved = true;
    // Kéo chậm / kéo giữ: gửi down+move trực tiếp. Vuốt nhanh: chờ thả rồi gửi swipe.
    if (drag.moved && !drag.sentDown && Date.now() - drag.t0 > 140) {
      send({ t: "down", x: drag.x0, y: drag.y0 });
      drag.sentDown = true;
    }
    if (drag.sentDown && Date.now() - drag.lastMove > (drag.mouse ? 30 : 40)) {
      drag.lastMove = Date.now();
      send({ t: "move", x: p.x, y: p.y });
    }
    e.preventDefault();
  });
  function endDrag(e, cancelled) {
    if (!drag || e.pointerId !== drag.id) return;
    var p = posOf(e) || { x: drag.x, y: drag.y };
    var dt = Date.now() - drag.t0;
    if (drag.sentDown) {
      send({ t: "move", x: p.x, y: p.y });
      send({ t: "up", x: p.x, y: p.y });
    } else if (!cancelled && !drag.moved && dt < 450) {
      send({ t: "tap", x: p.x, y: p.y });
    } else if (!cancelled && !drag.moved) {
      // Nhấn giữ tại chỗ.
      send({ t: "down", x: p.x, y: p.y });
      send({ t: "up", x: p.x, y: p.y });
    } else if (!cancelled) {
      send({ t: "swipe", x1: drag.x0, y1: drag.y0, x2: p.x, y2: p.y,
             ms: Math.max(80, Math.min(1200, dt)) });
    }
    drag = null;
    e.preventDefault();
  }
  wrap.addEventListener("pointerup", function (e) { endDrag(e, false); });
  wrap.addEventListener("pointercancel", function (e) { endDrag(e, true); });
  wrap.addEventListener("contextmenu", function (e) {
    e.preventDefault();
    if (!connected) return;
    var p = posOf(e);
    if (p && peerKind === "pc") send({ t: "move", x: p.x, y: p.y });
    send({ t: "btn", b: "right" });
  });
  var lastWheel = 0;
  wrap.addEventListener("wheel", function (e) {
    e.preventDefault();
    if (!connected || Date.now() - lastWheel < 90) return;
    lastWheel = Date.now();
    var wp = posOf(e); if (wp && peerKind === "pc") send({ t: "move", x: wp.x, y: wp.y });
    send({ t: "btn", b: e.deltaY < 0 ? "scrollup" : "scrolldown" });
  }, { passive: false });

  // ---- Nút hệ thống / chuột / cuộn ----
  var btns = document.querySelectorAll("[data-btn]");
  for (var i = 0; i < btns.length; i++) {
    btns[i].addEventListener("click", function () {
      if (!send({ t: "btn", b: this.getAttribute("data-btn") }))
        setStatus("Chưa kết nối, chưa gửi được lệnh.", "err");
    });
  }

  // ---- Văn bản và phím đặc biệt ----
  function sendText() {
    var s = $("txt").value;
    if (!s) return;
    if (send({ t: "text", s: s })) $("txt").value = "";
    else setStatus("Chưa kết nối, chưa gửi được chữ.", "err");
  }
  $("btnText").addEventListener("click", sendText);
  $("txt").addEventListener("keydown", function (e) { if (e.key === "Enter") sendText(); });

  var keys = ["Enter", "Backspace", "Tab", "Escape", "ArrowUp", "ArrowDown", "ArrowLeft",
    "ArrowRight", "Delete", "Home", "End", "PageUp", "PageDown",
    "ctrl+c", "ctrl+v", "ctrl+a", "alt+Tab", "win"];
  var labels = { ArrowUp: "↑", ArrowDown: "↓", ArrowLeft: "←", ArrowRight: "→",
    PageUp: "PgUp", PageDown: "PgDn", win: "Phím Win" };
  keys.forEach(function (k) {
    var b = document.createElement("button");
    b.textContent = labels[k] || k;
    b.addEventListener("click", function () { send({ t: "key", k: k }); });
    $("keyBtns").appendChild(b);
  });
  for (var f = 1; f <= 12; f++) {
    (function (k) {
      var b = document.createElement("button");
      b.textContent = k;
      b.addEventListener("click", function () { send({ t: "key", k: k }); });
      $("keyBtns").appendChild(b);
    })("F" + f);
  }

  document.addEventListener("keydown", function (e) {
    if (!connected) return;
    var tag = (document.activeElement || {}).tagName;
    if (tag === "INPUT" || tag === "TEXTAREA") return;
    var special = ["Enter", "Backspace", "Tab", "Escape", "ArrowUp", "ArrowDown",
      "ArrowLeft", "ArrowRight", "Delete", "Home", "End", "PageUp", "PageDown"];
    if (special.indexOf(e.key) >= 0 || /^F\\d{1,2}$/.test(e.key)) {
      e.preventDefault(); send({ t: "key", k: e.key });
    } else if ((e.ctrlKey || e.metaKey) && e.key.length === 1) {
      e.preventDefault(); send({ t: "key", k: "ctrl+" + e.key.toLowerCase() });
    } else if (e.altKey && e.key === "Tab") {
      e.preventDefault(); send({ t: "key", k: "alt+Tab" });
    } else if (e.key.length === 1 && !e.ctrlKey && !e.metaKey && !e.altKey) {
      if (e.key === " ") e.preventDefault();
      send({ t: "text", s: e.key });
    }
  });

  // ---- Truyền file hai chiều (v2) ----
  var MAX_FILE = 200 * 1024 * 1024, CHUNK = 256 * 1024;
  var recvFiles = {};   // id -> {name,size,chunks,received}
  var sendQueue = [], sending = null;  // sending = {id,name,size,sent,resolve}
  function fmtBytes(n) {
    if (n < 1024) return n + " B";
    if (n < 1048576) return (n / 1024).toFixed(1) + " KB";
    if (n < 1073741824) return (n / 1048576).toFixed(1) + " MB";
    return (n / 1073741824).toFixed(2) + " GB";
  }
  function fileProgress(text, frac) {
    $("fileStatus").textContent = text;
    var w = $("fileBarWrap");
    if (frac === null || frac === undefined) { w.style.display = "none"; return; }
    w.style.display = "block";
    $("fileBar").style.width = Math.round(Math.max(0, Math.min(1, frac)) * 100) + "%";
  }
  function newFileId() {
    var chars = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789", id = "";
    for (var i = 0; i < 8; i++) id += chars[Math.floor(Math.random() * chars.length)];
    return id;
  }
  function onFileBegin(m) {
    var r = recvFiles[m.id] || { chunks: [], received: 0 };
    r.name = String(m.name || "file"); r.size = m.size || 0;
    recvFiles[m.id] = r;
    fileProgress("Đang nhận " + r.name + " (" + fmtBytes(r.size) + ")… 0%",
      r.size ? r.received / r.size : 0);
  }
  function onFileChunk(buf) {
    if (buf.length < 9) return;
    var id = "";
    for (var i = 1; i < 9; i++) id += String.fromCharCode(buf[i]);
    var r = recvFiles[id];
    if (!r) { r = recvFiles[id] = { name: "file", size: 0, chunks: [], received: 0 }; }
    var data = buf.slice(9);
    r.chunks.push(data); r.received += data.length;
    if (r.size) fileProgress("Đang nhận " + r.name + "… " +
      Math.floor(r.received / r.size * 100) + "% (" + fmtBytes(r.received) +
      " / " + fmtBytes(r.size) + ")", r.received / r.size);
  }
  function onFileEnd(m) {
    var r = recvFiles[m.id];
    delete recvFiles[m.id];
    if (!r) { send({ t: "file-done", id: m.id, ok: false }); return; }
    if (r.size && r.received !== r.size) {
      fileProgress("Nhận " + r.name + " bị thiếu dữ liệu (" + fmtBytes(r.received) +
        " / " + fmtBytes(r.size) + "), đã hủy.", null);
      send({ t: "file-done", id: m.id, ok: false });
      return;
    }
    var blob = new Blob(r.chunks);
    var a = document.createElement("a");
    a.href = URL.createObjectURL(blob);
    a.download = r.name.replace(/[\\/:*?"<>|]/g, "_") || "file";
    document.body.appendChild(a); a.click(); a.remove();
    setTimeout(function () { URL.revokeObjectURL(a.href); }, 60000);
    fileProgress("Đã nhận xong " + r.name + " (" + fmtBytes(r.received) +
      "), file đã tải xuống máy này.", 1);
    send({ t: "file-done", id: m.id, ok: true });
  }
  function onFileCancel(m) {
    var r = recvFiles[m.id];
    delete recvFiles[m.id];
    if (sending && sending.id === m.id) {
      var s2 = sending; sending = null;
      fileProgress("Máy kia đã hủy nhận " + s2.name + ".", null);
      if (s2.resolve) s2.resolve(false);
      pumpSendQueue();
    } else if (r) {
      fileProgress("Máy kia đã hủy gửi " + (r.name || "file") + ".", null);
    }
  }
  function onFileDone(m) {
    if (sending && sending.id === m.id) {
      var s2 = sending; sending = null;
      fileProgress(m.ok ? "Đã gửi xong " + s2.name + " (" + fmtBytes(s2.size) + ")."
        : "Máy kia báo nhận " + s2.name + " không trọn vẹn.", m.ok ? 1 : null);
      if (s2.resolve) s2.resolve(!!m.ok);
      pumpSendQueue();
    }
  }
  function queueSendFile(file) {
    if (!connected) { fileProgress("Chưa kết nối, chưa gửi được file.", null); return; }
    if (file.size > MAX_FILE) {
      fileProgress("File " + file.name + " nặng " + fmtBytes(file.size) +
        ", vượt giới hạn 200MB nên không gửi được.", null);
      return;
    }
    sendQueue.push(file);
    pumpSendQueue();
  }
  function pumpSendQueue() {
    if (sending || !sendQueue.length) return;
    sendFileNow(sendQueue.shift());
  }
  function sendFileNow(file) {
    var id = newFileId();
    sending = { id: id, name: file.name, size: file.size, sent: 0, resolve: null };
    if (!send({ t: "file-begin", id: id, name: file.name, size: file.size })) {
      sending = null; fileProgress("Chưa kết nối, chưa gửi được file.", null); return;
    }
    fileProgress("Đang gửi " + file.name + " (" + fmtBytes(file.size) + ")… 0%", 0);
    var offset = 0;
    function step() {
      if (!sending || sending.id !== id) return;  // đã bị hủy
      if (!ws || ws.readyState !== 1) {
        sending = null;
        fileProgress("Mất kết nối giữa lúc gửi " + file.name + ".", null);
        return;
      }
      if (offset >= file.size) {
        send({ t: "file-end", id: id });
        fileProgress("Đã gửi hết " + file.name + ", đang chờ máy kia xác nhận…", 1);
        return;
      }
      if (ws.bufferedAmount > 4 * 1024 * 1024) { setTimeout(step, 60); return; }
      var slice = file.slice(offset, offset + CHUNK);
      slice.arrayBuffer().then(function (ab) {
        if (!sending || sending.id !== id) return;
        var msg = new Uint8Array(9 + ab.byteLength);
        msg[0] = 0x02;
        for (var i = 0; i < 8; i++) msg[1 + i] = id.charCodeAt(i);
        msg.set(new Uint8Array(ab), 9);
        if (window.__dkxSendBinary) window.__dkxSendBinary(msg.buffer); else ws.send(msg.buffer);
        offset += ab.byteLength;
        sending.sent = offset;
        fileProgress("Đang gửi " + file.name + "… " +
          Math.floor(offset / file.size * 100) + "% (" + fmtBytes(offset) +
          " / " + fmtBytes(file.size) + ")", offset / file.size);
        step();
      }, function () {
        sending = null;
        fileProgress("Không đọc được file " + file.name + " trên máy này.", null);
        pumpSendQueue();
      });
    }
    step();
  }
  $("btnPickFile").addEventListener("click", function () { $("fileInput").click(); });
  $("fileInput").addEventListener("change", function () {
    for (var i = 0; i < this.files.length; i++) queueSendFile(this.files[i]);
    this.value = "";
  });
  ["dragenter", "dragover"].forEach(function (ev) {
    document.addEventListener(ev, function (e) {
      e.preventDefault(); document.body.classList.add("dragover");
    });
  });
  ["dragleave", "drop"].forEach(function (ev) {
    document.addEventListener(ev, function (e) {
      e.preventDefault(); document.body.classList.remove("dragover");
    });
  });
  document.addEventListener("drop", function (e) {
    var files = (e.dataTransfer && e.dataTransfer.files) || [];
    for (var i = 0; i < files.length; i++) queueSendFile(files[i]);
  });

  // ---- Âm thanh máy host (PCM16LE mono 16kHz, v2) ----
  var audioOn = false, peerAudio = false, audioCtx = null, audioNext = 0;
  function updateAudioBtn() {
    $("btnAudio").textContent = audioOn ? "🔊 Tắt tiếng máy kia" : "🔇 Bật tiếng máy kia";
  }
  $("btnAudio").addEventListener("click", function () {
    if (!connected) { fileProgress("Chưa kết nối, chưa bật được tiếng.", null); return; }
    audioOn = !audioOn;
    if (audioOn) {
      // AudioContext chỉ tạo/tiếp tục sau thao tác người dùng.
      if (!audioCtx) {
        var AC = window.AudioContext || window.webkitAudioContext;
        if (!AC) { audioOn = false; fileProgress("Trình duyệt này không hỗ trợ phát âm thanh.", null); return; }
        audioCtx = new AC();
      }
      if (audioCtx.state === "suspended") audioCtx.resume();
      audioNext = 0;
      if (!peerAudio) fileProgress("Đã yêu cầu bật tiếng. Nếu máy kia không phát được âm thanh sẽ không nghe thấy gì.", null);
    }
    send({ t: "audio", on: audioOn });
    updateAudioBtn();
  });
  function onAudioChunk(buf) {
    if (!audioOn || !audioCtx) return;
    var pcm = buf.subarray(1);
    var n = Math.floor(pcm.length / 2);
    if (!n) return;
    var view = new DataView(pcm.buffer, pcm.byteOffset, n * 2);
    var audioBuf = audioCtx.createBuffer(1, n, 16000);
    var ch = audioBuf.getChannelData(0);
    for (var i = 0; i < n; i++) ch[i] = view.getInt16(i * 2, true) / 32768;
    var src = audioCtx.createBufferSource();
    src.buffer = audioBuf;
    src.connect(audioCtx.destination);
    var now = audioCtx.currentTime;
    // Đệm ~80ms chống giật; nếu trễ dồn quá 0,5 giây thì bỏ qua cho kịp thời gian thực.
    if (audioNext < now + 0.02 || audioNext > now + 0.5) audioNext = now + 0.08;
    src.start(audioNext);
    audioNext += audioBuf.duration;
  }

  // ---- Đợt 1: danh bạ, clipboard, chất lượng, độ trễ, chat, hệ thống ----
  function loadDevices() {
    try { return JSON.parse(localStorage.getItem("dkx_devices") || "[]"); } catch (e) { return []; }
  }
  function renderDevices() {
    var box = $("deviceList"); box.innerHTML = "";
    loadDevices().forEach(function (d, i) {
      var b = document.createElement("button");
      b.textContent = d.name + " (" + d.code + ")";
      b.addEventListener("click", function () {
        $("code").value = d.code; $("pass").value = d.pass; connect();
      });
      var x = document.createElement("button");
      x.textContent = "✕"; x.title = "Xóa khỏi danh bạ";
      x.addEventListener("click", function () {
        var list = loadDevices(); list.splice(i, 1);
        localStorage.setItem("dkx_devices", JSON.stringify(list)); renderDevices();
      });
      box.appendChild(b); box.appendChild(x);
    });
    if (!box.children.length) box.innerHTML = '<span class="hint">Chưa lưu máy nào.</span>';
  }
  renderDevices();
  $("btnSaveDev").addEventListener("click", function () {
    var name = $("devName").value.trim() || "Máy " + $("code").value;
    var code = $("code").value.replace(/\D/g, ""), pass = $("pass").value.replace(/\D/g, "");
    if (code.length !== 6 || pass.length < 4) { setStatus("Nhập mã và mật khẩu trước khi lưu.", "err"); return; }
    var list = loadDevices().filter(function (d) { return d.code !== code; });
    list.push({ name: name, code: code, pass: pass });
    localStorage.setItem("dkx_devices", JSON.stringify(list));
    $("devName").value = ""; renderDevices();
    setStatus("Đã lưu " + name + " vào danh bạ.", "ok");
  });
  // Link QR: #code=XXXXXX&pass=YYYY mở là điền sẵn và kết nối.
  (function () {
    var m = /code=(\d{6}).*pass=(\d{4,8})/.exec(location.hash || "");
    if (m) { $("code").value = m[1]; $("pass").value = m[2]; connect(); }
  })();
  var lastClip = "";
  $("btnClip").addEventListener("click", function () {
    if (!navigator.clipboard || !navigator.clipboard.readText) {
      setStatus("Trình duyệt không cho đọc clipboard, hãy dán vào ô Gửi chữ.", "err"); return;
    }
    navigator.clipboard.readText().then(function (t) {
      if (!t) { setStatus("Clipboard đang trống.", "err"); return; }
      lastClip = t.slice(0, 100000);
      if (send({ t: "clip", s: lastClip })) setStatus("Đã gửi clipboard sang máy kia.", "ok");
    }).catch(function () { setStatus("Trình duyệt chặn đọc clipboard.", "err"); });
  });
  document.querySelectorAll("[data-quality]").forEach(function (b) {
    b.addEventListener("click", function () {
      if (send({ t: "quality", q: b.getAttribute("data-quality") }))
        setStatus("Đã yêu cầu chất lượng: " + b.textContent + ".", "ok");
      else setStatus("Chưa kết nối.", "err");
    });
  });
  setInterval(function () { if (connected) send({ t: "ping2", ts: Date.now() }); }, 3000);
  $("btnFullscreen").addEventListener("click", function () {
    var el = $("screenWrap");
    if (document.fullscreenElement) document.exitFullscreen();
    else if (el.requestFullscreen) el.requestFullscreen();
  });
  $("btnShot").addEventListener("click", function () {
    if (img.style.display === "none") { setStatus("Chưa có hình máy kia.", "err"); return; }
    var a = document.createElement("a");
    a.href = img.src; a.download = "man-hinh-may-kia.jpg"; a.click();
  });
  var recorder = null, recChunks = [], recCanvas = null, recTimer = null;
  $("btnRecord").addEventListener("click", function () {
    if (recorder) { recorder.stop(); return; }
    if (img.style.display === "none" || !window.MediaRecorder) {
      setStatus("Chưa có hình hoặc trình duyệt không hỗ trợ quay.", "err"); return;
    }
    recCanvas = document.createElement("canvas");
    recCanvas.width = img.naturalWidth || 1280; recCanvas.height = img.naturalHeight || 720;
    var ctx = recCanvas.getContext("2d");
    recTimer = setInterval(function () {
      try { ctx.drawImage(img, 0, 0, recCanvas.width, recCanvas.height); } catch (e) {}
    }, 100);
    recChunks = [];
    recorder = new MediaRecorder(recCanvas.captureStream(10));
    recorder.ondataavailable = function (e) { if (e.data.size) recChunks.push(e.data); };
    recorder.onstop = function () {
      clearInterval(recTimer);
      var url = URL.createObjectURL(new Blob(recChunks, { type: "video/webm" }));
      var a = document.createElement("a"); a.href = url; a.download = "phien-dieu-khien.webm"; a.click();
      recorder = null; $("btnRecord").textContent = "⏺ Quay phiên";
    };
    recorder.start();
    $("btnRecord").textContent = "⏹ Dừng quay và tải video";
  });
  function toggleBtn(id, label, type) {
    var on = false;
    $(id).addEventListener("click", function () {
      on = !on;
      if (!send({ t: type, on: on })) { on = !on; setStatus("Chưa kết nối.", "err"); return; }
      $(id).textContent = label + (on ? ": Bật" : ": Tắt");
    });
  }
  toggleBtn("btnViewOnly", "👁 Chỉ xem", "viewonly");
  toggleBtn("btnLockInput", "🔒 Khóa chuột/phím máy kia", "lockinput");
  toggleBtn("btnBlank", "⬛ Màn hình đen riêng tư", "blank");
  function sysCmd(a, confirmText) {
    if (confirmText && !confirm(confirmText)) return;
    if (!send({ t: "sys", a: a })) setStatus("Chưa kết nối.", "err");
  }
  $("btnSysLock").addEventListener("click", function () { sysCmd("lock"); });
  $("btnSysRestart").addEventListener("click", function () { sysCmd("restart", "Khởi động lại máy kia ngay?"); });
  $("btnSysShutdown").addEventListener("click", function () { sysCmd("shutdown", "Tắt máy kia ngay?"); });
  function chatLine(who, text) {
    var el = $("chatLog");
    el.textContent += (el.textContent ? "\n" : "") + who + ": " + text;
  }
  function sendChat() {
    var s = $("chatTxt").value.trim(); if (!s) return;
    if (send({ t: "chat", s: s })) { chatLine("Bạn", s); $("chatTxt").value = ""; }
    else setStatus("Chưa kết nối.", "err");
  }
  $("btnChat").addEventListener("click", sendChat);
  $("chatTxt").addEventListener("keydown", function (e) { if (e.key === "Enter") sendChat(); });
  window.__dkxOnText = function (m) {
    if (m.t === "clip" && m.s && m.s !== lastClip) {
      lastClip = m.s;
      if (navigator.clipboard && navigator.clipboard.writeText)
        navigator.clipboard.writeText(m.s).then(function () {
          setStatus("Đã nhận clipboard từ máy kia, dán được ngay.", "ok");
        }).catch(function () {});
    } else if (m.t === "pong2" && m.ts) {
      $("latency").textContent = "Độ trễ: " + Math.max(0, Date.now() - m.ts) + " ms";
    } else if (m.t === "chat" && m.s) {
      chatLine("Máy kia", m.s);
    } else if (m.t === "wait-accept") {
      setStatus("Đang chờ người ở máy kia chấp nhận kết nối…", "wait");
    } else if (m.t === "accepted") {
      setStatus("Máy kia đã chấp nhận. Đang chờ hình…", "wait");
    } else if (m.t === "rejected") {
      manualClose = true;
      setStatus("Máy kia đã từ chối kết nối.", "err");
    }
  };
  $("btnScreen").addEventListener("click", function () {
    curScreen = (curScreen + 1) % Math.max(1, peerScreens);
    send({ t: "screen", i: curScreen });
    $("btnScreen").textContent = "🖥 Màn hình " + (curScreen + 1) + "/" + peerScreens;
  });
  var micStream = null, micCtx = null, micNode = null;
  $("btnMic").addEventListener("click", function () {
    if (micStream) {
      micStream.getTracks().forEach(function (t) { t.stop(); });
      if (micCtx) micCtx.close();
      micStream = null; send({ t: "mic", on: false });
      $("btnMic").textContent = "🎤 Bật micro nói sang máy kia";
      return;
    }
    if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
      setStatus("Trình duyệt không hỗ trợ micro.", "err"); return;
    }
    navigator.mediaDevices.getUserMedia({ audio: true }).then(function (stream) {
      micStream = stream;
      micCtx = new (window.AudioContext || window.webkitAudioContext)();
      var src = micCtx.createMediaStreamSource(stream);
      micNode = micCtx.createScriptProcessor(4096, 1, 1);
      var ratio = micCtx.sampleRate / 16000, carry = [];
      micNode.onaudioprocess = function (e) {
        if (!ws || ws.readyState !== 1) return;
        var input = e.inputBuffer.getChannelData(0);
        for (var i = 0; i < input.length; i += ratio) {
          var v = Math.max(-1, Math.min(1, input[Math.floor(i)]));
          carry.push(v < 0 ? v * 0x8000 : v * 0x7FFF);
        }
        while (carry.length >= 1600) {
          var chunk = carry.splice(0, 1600);
          var buf = new Uint8Array(1 + chunk.length * 2);
          buf[0] = 0x04;
          var dv = new DataView(buf.buffer);
          for (var j = 0; j < chunk.length; j++) dv.setInt16(1 + j * 2, chunk[j], true);
          if (window.__dkxSendBinary) window.__dkxSendBinary(buf.buffer); else ws.send(buf.buffer);
        }
      };
      src.connect(micNode); micNode.connect(micCtx.destination);
      send({ t: "mic", on: true });
      $("btnMic").textContent = "🔇 Tắt micro";
    }).catch(function () { setStatus("Không mở được micro, kiểm tra quyền trình duyệt.", "err"); });
  });
  // ---- Mã hóa đầu-cuối AES-256-GCM (v8) ----
  var encKey = null, encOn = false, encChain = Promise.resolve();
  function b64encode(buf) {
    var bytes = new Uint8Array(buf), s = "";
    for (var i = 0; i < bytes.length; i += 0x8000)
      s += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000));
    return btoa(s);
  }
  function b64decode(s) {
    var bin = atob(s), bytes = new Uint8Array(bin.length);
    for (var i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
    return bytes;
  }
  function setupEnc(code, pass) {
    encOn = false; encKey = null;
    if (!window.crypto || !crypto.subtle) return;
    crypto.subtle.digest("SHA-256", new TextEncoder().encode("dkx1:" + code + ":" + pass))
      .then(function (h) { return crypto.subtle.importKey("raw", h, "AES-GCM", false, ["encrypt", "decrypt"]); })
      .then(function (k) { encKey = k; }).catch(function () {});
  }
  function encEncrypt(dataBytes) {
    var nonce = crypto.getRandomValues(new Uint8Array(12));
    return crypto.subtle.encrypt({ name: "AES-GCM", iv: nonce }, encKey, dataBytes)
      .then(function (ct) {
        var out = new Uint8Array(12 + ct.byteLength);
        out.set(nonce); out.set(new Uint8Array(ct), 12);
        return out;
      });
  }
  function encDecrypt(bytes) {
    return crypto.subtle.decrypt({ name: "AES-GCM", iv: bytes.subarray(0, 12) }, encKey, bytes.subarray(12));
  }
  window.__dkxSetupEnc = setupEnc;
  window.__dkxEncState = function () { return { on: encOn, ready: !!encKey }; };
  window.__dkxEnableEnc = function () {
    if (!encKey || encOn) return;
    encOn = true;
    if (ws && ws.readyState === 1) ws.send(JSON.stringify({ t: "enc-on" }));
    setStatus("Đã bật mã hóa đầu-cuối cho phiên này.", "ok");
  };
  window.__dkxSendRaw = function (obj) {
    if (!ws || ws.readyState !== 1) return false;
    if (!encOn || !encKey) { ws.send(JSON.stringify(obj)); return true; }
    var plain = new TextEncoder().encode(JSON.stringify(obj));
    encChain = encChain.then(function () { return encEncrypt(plain); }).then(function (out) {
      if (ws && ws.readyState === 1) ws.send(JSON.stringify({ t: "enc", d: b64encode(out.buffer) }));
    }).catch(function () {});
    return true;
  };
  window.__dkxSendBinary = function (buf) {
    if (!ws || ws.readyState !== 1) return;
    if (!encOn || !encKey) { ws.send(buf); return; }
    var bytes = new Uint8Array(buf);
    encChain = encChain.then(function () { return encEncrypt(bytes); }).then(function (out) {
      var msg = new Uint8Array(1 + out.length);
      msg[0] = 0xEE; msg.set(out, 1);
      if (ws && ws.readyState === 1) ws.send(msg.buffer);
    }).catch(function () {});
  };
  window.__dkxDecryptText = function (m) {
    if (!encKey) return Promise.resolve(null);
    return encDecrypt(b64decode(m.d)).then(function (pt) {
      return JSON.parse(new TextDecoder().decode(pt));
    }).catch(function () { return null; });
  };
  window.__dkxDecryptBinary = function (buf) {
    if (!encKey) return Promise.resolve(null);
    return encDecrypt(buf.subarray(1)).then(function (pt) {
      return new Uint8Array(pt);
    }).catch(function () { return null; });
  };
  // ---- Duyệt file máy kia (v8) ----
  var lsPath = "";
  function lsRequest(path) {
    lsPath = path || "";
    if (!send({ t: "ls", path: lsPath })) setStatus("Chưa kết nối.", "err");
  }
  window.__dkxLsResult = function (m) {
    lsPath = m.path || "";
    var box = $("fileBrowser");
    box.innerHTML = "";
    var head = document.createElement("div");
    head.className = "hint";
    head.textContent = "Thư mục máy kia: " + (lsPath || "(gốc)");
    box.appendChild(head);
    var up = document.createElement("button");
    up.textContent = "⬆ Thư mục cha";
    up.addEventListener("click", function () {
      var p = lsPath.replace(/[\\/]+$/, "");
      var i = Math.max(p.lastIndexOf("/"), p.lastIndexOf("\\"));
      lsRequest(i > 0 ? p.slice(0, i) : "");
    });
    box.appendChild(up);
    (m.items || []).forEach(function (it) {
      var b = document.createElement("button");
      b.textContent = (it.dir ? "📁 " : "📄 ") + it.name + (it.dir ? "" : " (" + fmtBytes(it.size || 0) + ")");
      b.style.display = "block"; b.style.marginTop = "6px"; b.style.textAlign = "left";
      b.addEventListener("click", function () {
        var sep = lsPath && !/[\\/]$/.test(lsPath) ? (lsPath.indexOf("\\") >= 0 ? "\\" : "/") : "";
        var full = lsPath + sep + it.name;
        if (it.dir) lsRequest(full);
        else if (send({ t: "getfile", path: full }))
          setStatus("Đang tải " + it.name + " từ máy kia…", "wait");
      });
      box.appendChild(b);
    });
  };
  $("btnBrowse").addEventListener("click", function () { lsRequest(""); });
  fetch("/api/version").then(function(r){return r.json();}).then(function(v){
    $("versionInfo").textContent = "Phiên bản mới nhất (đồng bộ tự động): Android " + v.android.versionName + " · Windows " + v.windows.version + ". Trong mỗi app đều có nút/lệnh cập nhật lên bản này.";
  }).catch(function(){ $("versionInfo").textContent = ""; });
})();
</script>
</body>
</html>`;

function jsonErr(ws, message) {
  try { ws.send(JSON.stringify({ t: "err", m: message })); } catch (e) {}
  try { ws.close(4003, "error"); } catch (e) {}
}

export class RelayRoom {
  constructor(state, env) {
    this.state = state;
    this.env = env;
  }

  sockets(role) {
    return this.state.getWebSockets(role);
  }

  attachment(ws) {
    try { return ws.deserializeAttachment() || {}; } catch (e) { return {}; }
  }

  notifyPeer(role, on) {
    const msg = JSON.stringify({ t: "peer", on: !!on });
    for (const ws of this.sockets(role)) {
      try { ws.send(msg); } catch (e) {}
    }
  }

  async fetch(request) {
    const url = new URL(request.url);
    const role = url.searchParams.get("role");
    const pass = url.searchParams.get("pass") || "";
    if (role !== "host" && role !== "viewer") {
      return new Response("role không hợp lệ", { status: 400 });
    }
    if (request.headers.get("Upgrade") !== "websocket") {
      return new Response("cần WebSocket", { status: 426 });
    }

    const pair = new WebSocketPair();
    const client = pair[0];
    const server = pair[1];

    const hosts = this.sockets("host");
    const viewers = this.sockets("viewer");

    if (role === "viewer") {
      if (hosts.length === 0) {
        this.state.acceptWebSocket(server);
        jsonErr(server, "Mã không tồn tại hoặc máy kia chưa mở chế độ chờ kết nối.");
        return new Response(null, { status: 101, webSocket: client });
      }
      const hostPass = this.attachment(hosts[0]).pass;
      const failState = (await this.state.storage.get("fails")) || { n: 0, lockUntil: 0 };
      if (Date.now() < failState.lockUntil) {
        this.state.acceptWebSocket(server);
        jsonErr(server, "Nhập sai mật khẩu quá nhiều lần, mã này tạm khóa 5 phút. Hãy đổi mã mới trên máy được điều khiển.");
        return new Response(null, { status: 101, webSocket: client });
      }
      if (pass !== hostPass) {
        failState.n += 1;
        if (failState.n >= 8) { failState.lockUntil = Date.now() + 5 * 60 * 1000; failState.n = 0; }
        await this.state.storage.put("fails", failState);
        this.state.acceptWebSocket(server);
        jsonErr(server, "Sai mật khẩu.");
        return new Response(null, { status: 101, webSocket: client });
      }
      await this.state.storage.delete("fails");
    } else {
      // host: nếu đang có host/viewer giữ pass khác thì mã đang bận.
      const existing = hosts[0] || viewers[0];
      if (existing && this.attachment(existing).pass !== pass) {
        this.state.acceptWebSocket(server);
        jsonErr(server, "Mã đang được máy khác dùng, hãy đổi mã khác.");
        return new Response(null, { status: 101, webSocket: client });
      }
    }

    // Thay thế kết nối cũ cùng vai trò.
    for (const old of this.sockets(role)) {
      try {
        const a = this.attachment(old);
        a.replaced = true;
        old.serializeAttachment(a);
      } catch (e) {}
      try { old.close(4001, "replaced"); } catch (e) {}
    }

    this.state.acceptWebSocket(server, [role]);
    server.serializeAttachment({ role: role, pass: pass });

    const other = role === "host" ? "viewer" : "host";
    if (this.sockets(other).length > 0) {
      try { server.send(JSON.stringify({ t: "peer", on: true })); } catch (e) {}
      this.notifyPeer(other, true);
    }
    return new Response(null, { status: 101, webSocket: client });
  }

  async webSocketMessage(ws, message) {
    const a = this.attachment(ws);
    const role = a.role;
    if (role !== "host" && role !== "viewer") return;

    if (typeof message === "string") {
      let m = null;
      try { m = JSON.parse(message); } catch (e) {}
      if (m && m.t === "ping") {
        try { ws.send(JSON.stringify({ t: "pong" })); } catch (e) {}
        return;
      }
      if (message.length > 65536) return;
      const target = role === "viewer" ? "host" : "viewer";
      for (const peer of this.sockets(target)) {
        try { peer.send(message); } catch (e) {}
      }
      return;
    }

    // Binary v2 relay cả hai chiều: 0x01 JPEG + 0x03 âm thanh (host->viewer),
    // 0x02 chunk file (hai chiều). Server không phân loại, chỉ chặn >4MB,
    // không lưu lại.
    const size = message.byteLength || message.length || 0;
    if (size > 4 * 1024 * 1024) return;
    const target = role === "viewer" ? "host" : "viewer";
    for (const peer of this.sockets(target)) {
      try { peer.send(message); } catch (e) {}
    }
  }

  async webSocketClose(ws, code, reason, wasClean) {
    const a = this.attachment(ws);
    if (a.replaced) return;
    const role = a.role;
    if (role !== "host" && role !== "viewer") return;
    // Nếu đã có kết nối mới cùng vai trò thì phía kia vẫn còn peer.
    const remaining = this.sockets(role).filter((s) => s !== ws);
    if (remaining.length > 0) return;
    this.notifyPeer(role === "host" ? "viewer" : "host", false);
    // Khi cả hai phía rời, không còn socket nào giữ pass nên trạng thái
    // pass tự sạch: host tiếp theo đăng ký pass mới cho code này.
  }

  async webSocketError(ws, error) {
    await this.webSocketClose(ws, 1011, "error", false);
  }
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname === "/" && request.method === "GET") {
      return new Response(PAGE, {
        headers: {
          "Content-Type": "text/html; charset=utf-8",
          "Cache-Control": "no-store",
        },
      });
    }
    if (url.pathname === "/api/version") {
      try {
        const r = await fetch("https://raw.githubusercontent.com/emu2812/dieu-khien-xa/main/version.json", { cf: { cacheTtl: 60 } });
        if (r.ok) {
          return new Response(await r.text(), { headers: { "Content-Type": "application/json", "Cache-Control": "no-store" } });
        }
      } catch (e) {}
      return new Response(JSON.stringify({ android: { versionCode: 0, versionName: "?", url: "/tai-android" }, windows: { version: "?", url: "/tai-windows" } }),
        { headers: { "Content-Type": "application/json", "Cache-Control": "no-store" } });
    }
    if (url.pathname === "/tai-android") {
      return Response.redirect("https://raw.githubusercontent.com/emu2812/dieu-khien-xa/main/android/dist/dieu-khien-xa.apk", 302);
    }
    if (url.pathname === "/tai-windows") {
      return Response.redirect("https://raw.githubusercontent.com/emu2812/dieu-khien-xa/main/windows/dist/dieu-khien-xa.exe", 302);
    }
    if (url.pathname === "/ws") {
      const role = url.searchParams.get("role");
      const code = url.searchParams.get("code") || "";
      const pass = url.searchParams.get("pass") || "";
      if ((role !== "host" && role !== "viewer") ||
          !/^\d{6}$/.test(code) || !/^\d{4,8}$/.test(pass)) {
        return new Response("Tham số kết nối không hợp lệ", { status: 400 });
      }
      if (request.headers.get("Upgrade") !== "websocket") {
        return new Response("cần WebSocket", { status: 426 });
      }
      const id = env.RELAY_DO.idFromName(code);
      const stub = env.RELAY_DO.get(id);
      return stub.fetch(request);
    }
    return new Response("Không tìm thấy", { status: 404 });
  },
};
