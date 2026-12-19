// Điều Khiển Xa — Cloudflare Worker + Durable Object relay.
// Giao thức: xem ../PROTOCOL.md. Không lưu khung hình, không log pass.

const PAGE = `<!DOCTYPE html>
<html lang="vi">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no">
<title>Điều Khiển Xa</title>
<meta name="theme-color" content="#0f172a">
<link rel="manifest" href="data:application/manifest+json,%7B%22name%22%3A%22%C4%90i%E1%BB%81u%20Khi%E1%BB%83n%20Xa%22%2C%22short_name%22%3A%22%C4%90i%E1%BB%81u%20Khi%E1%BB%83n%20Xa%22%2C%22start_url%22%3A%22%2F%22%2C%22display%22%3A%22standalone%22%2C%22background_color%22%3A%22%230f172a%22%2C%22theme_color%22%3A%22%230f172a%22%7D">
<style>
  * { box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
  body { margin:0; font-family: system-ui, -apple-system, "Segoe UI", Roboto, sans-serif;
         background:#f5f5f7; color:#111; }
  header { max-width:1200px; margin:0 auto; padding:16px 12px 8px; text-align:left; }
  h1 { margin:0; font-size:28px; font-weight:800; letter-spacing:-.5px; }
  .sub { color:#22c55e; font-size:12px; margin-top:2px; }
  main { max-width:1200px; margin:0 auto; padding:8px 12px 16px; }
  .card { background:#fff; border:1px solid #e5e5e5; box-shadow:0 1px 3px rgba(0,0,0,.06); border-radius:12px; padding:10px; margin-bottom:8px; }
  .row { display:flex; gap:10px; flex-wrap:wrap; align-items:flex-end; }
  label { display:block; font-size:11px; color:#737373; margin-bottom:2px; }
  input[type=text], input[type=tel] { background:#fff; color:#111; border:1px solid #d4d4d4;
    border-radius:12px; padding:14px; font-size:28px; font-weight:700; letter-spacing:3px; text-align:center; width:180px; }
  input#txt { width:100%; font-size:16px; letter-spacing:0; text-align:left; }
  button { background:#f5f5f5; color:#111; border:1px solid #d4d4d4; border-radius:10px;
    padding:7px 10px; font-size:14px; cursor:pointer; min-height:36px; }
  button:active { background:#475569; }
  button.primary { background:#2563eb; color:#fff; border-color:#2563eb; font-weight:700; font-size:17px; padding:16px 28px; border-radius:12px; }
  button.danger { background:#7f1d1d; border-color:#991b1b; }
  button:disabled { opacity:.45; cursor:default; }
  #status { font-size:13px; margin-top:5px; min-height:17px; }
  .dot { display:inline-block; width:10px; height:10px; border-radius:50%; background:#64748b;
    margin-right:7px; vertical-align:middle; }
  .dot.on { background:#22c55e; } .dot.wait { background:#eab308; } .dot.err { background:#ef4444; }
  #screenWrap { width:100%; background:#000; border-radius:16px; border:1px solid #334155; border-radius:14px; overflow:hidden;
    display:flex; align-items:center; justify-content:center; min-height:140px; touch-action:none; margin-bottom:6px;
    user-select:none; -webkit-user-select:none; position:relative; }
  #screen { width:100%; height:auto; max-height:calc(100vh - 150px); object-fit:contain; display:none; pointer-events:none; }
  #placeholder { color:#64748b; text-align:center; padding:20px 14px; font-size:14px; line-height:1.5; }
  #peerInfo { font-size:13px; color:#94a3b8; margin-top:8px; }
  #peerInfo:empty, #roleInfo:empty { display:none; }
  #roleInfo { font-size:15px; font-weight:600; margin-top:6px; }
  #roleInfo.control { color:#22c55e; } #roleInfo.viewonly { color:#eab308; }
  .btns { display:flex; gap:6px; flex-wrap:wrap; margin-top:6px; }
  .btns button { flex:1 1 auto; }
  .keys button { padding:6px 8px; font-size:13px; min-height:32px; }
  .dl { display:flex; gap:10px; flex-wrap:wrap; }
  .dl a { flex:1 1 200px; text-align:center; background:#0f766e; color:#fff; text-decoration:none;
    border-radius:10px; padding:13px; font-weight:600; font-size:15px; }
  .hint { color:#737373; font-size:13px; line-height:1.55; }
  h2 { font-size:14px; margin:0 0 6px; }
  details.card > summary { cursor:pointer; font-size:14px; font-weight:600; list-style:none; }
  details.card > summary::-webkit-details-marker { display:none; }
  details.card > summary::after { content:" ▾"; color:#94a3b8; }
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
  
</header>
<main>
  <div class="card">
    <div class="row">
      <div><label for="code">Mã</label>
        <input id="code" type="tel" inputmode="numeric" maxlength="6" placeholder="000000" autocomplete="off"></div>
      <div><label for="pass">Mật khẩu</label>
        <input id="pass" type="tel" inputmode="numeric" maxlength="8" placeholder="0000" autocomplete="off"></div>
      <button id="btnConnect" class="primary">Kết nối</button>
      <button id="btnDisconnect" class="danger" disabled>Ngắt</button>
    </div>
    <div id="peerBadge" style="display:none;font-weight:700;font-size:16px;margin:6px 0"></div>
<div id="status"><span class="dot" id="dot"></span><span id="statusText">Chưa kết nối</span></div>
    <div id="peerInfo"></div>
    <div id="roleInfo"></div>
  </div>

  <div id="screenWrap" tabindex="0">
    <div id="placeholder">Màn hình máy kia</div>
    <img id="screen" alt="Màn hình máy được điều khiển" draggable="false">
    <canvas id="screenCanvas" style="width:100%;height:auto;max-height:calc(100vh - 150px);object-fit:contain;display:none;pointer-events:none"></canvas>
  </div>

  <div class="row" style="margin:10px 0">
<button id="btnFsMain" type="button">Toàn màn hình</button>
<button id="btnFileMain" type="button">Gửi file</button>
<button id="btnAudioMain" type="button">Bật tiếng</button>
<button id="btnClipMain" type="button">Đồng bộ clipboard</button>
<a href="/tai-windows-setup"><button type="button">Cập nhật app máy tính</button></a>
<a href="/tai-android"><button type="button">Cập nhật app điện thoại</button></a>
</div>
<details class="card">
    <summary>Phím</summary>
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
  </details>

  <details class="card">
    <summary>File &amp; tiếng</summary>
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
  </details>

  <details class="card">
    <summary>Danh bạ</summary>
    <div class="btns" id="deviceList"></div>
    <div class="row" style="margin-top:10px">
      <div style="flex:1 1 180px"><label for="devName">Tên máy để lưu</label>
        <input id="devName" type="text" placeholder="Ví dụ: Máy ở nhà" autocomplete="off"></div>
      <button id="btnSaveDev">Lưu máy hiện tại</button>
    </div>
    <div class="hint" style="margin-top:8px">Danh bạ chỉ lưu trên trình duyệt này. Bấm tên máy là điền mã và kết nối ngay.</div>
  </details>

  <details class="card">
    <summary>Nâng cao</summary>
    <div class="btns">
      <button id="btnFullscreen">⛶ Toàn màn hình</button>
      <button id="btnShot">📷 Chụp màn hình máy kia</button>
      <button id="btnRecord">⏺ Quay phiên</button>
      <button id="btnPrint">🖨 In màn hình</button>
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
  </details>

  <details class="card" id="hostCard">
    <summary>Chia sẻ màn hình máy này</summary>
    <div class="hint">Máy macOS, Linux hoặc Windows mở trang này bằng Chrome/Edge, bấm nút dưới, chọn màn hình/cửa sổ muốn chia sẻ. Trang sẽ hiện mã 6 số và mật khẩu; phía kia nhập mã ở trên (hoặc mở link mời) để xem màn hình, gửi file, nhắn tin và chỉ điểm bằng con trỏ. Trình duyệt không cho điều khiển chuột/phím thật của máy này, nên đây là chế độ xem và hướng dẫn; muốn điều khiển thật trên Windows/Android thì dùng app tải ở dưới. iPhone/iPad: Safari không cho chia sẻ màn hình qua web, chỉ xem và điều khiển máy khác được.</div>
    <div class="row" style="margin-top:10px">
      <button id="btnHostStart" class="primary">🖥 Chia sẻ màn hình máy này</button>
      <button id="btnHostStop" class="danger" disabled>Dừng chia sẻ</button>
      <button id="btnHostInvite" disabled>🔗 Tạo link mời một lần</button>
      <button id="btnHostHistory" disabled>Lịch sử kết nối</button>
    </div>
    <div id="hostCode" style="font-size:22px;font-weight:700;margin-top:10px;letter-spacing:2px"></div>
    <div id="hostStatus" class="hint" style="margin-top:6px">Chưa chia sẻ.</div>
    <div id="hostPreviewWrap" style="position:relative;margin-top:10px;display:none;background:#020617;border:1px solid #334155;border-radius:10px;overflow:hidden">
      <video id="hostVideo" autoplay muted playsinline style="width:100%;display:block"></video>
      <div id="hostPointer" style="position:absolute;width:22px;height:22px;border:3px solid #facc15;border-radius:50%;background:rgba(250,204,21,.35);transform:translate(-50%,-50%);display:none;pointer-events:none"></div>
    </div>
    <div class="btns">
      <button id="btnHostFile" disabled>📁 Gửi file sang phía kia</button>
    </div>
    <input id="hostFileInput" type="file" style="display:none">
    <div id="hostLog" class="hint" style="margin-top:10px;white-space:pre-wrap"></div>
    <div class="row" style="margin-top:8px">
      <div style="flex:1 1 220px"><label for="hostChatTxt">Nhắn tin cho phía đang xem</label>
        <input id="hostChatTxt" type="text" placeholder="Nhập tin nhắn rồi bấm Gửi" autocomplete="off" style="width:100%;font-size:16px;letter-spacing:0;text-align:left"></div>
      <button id="btnHostChat" class="primary" disabled>Gửi tin</button>
    </div>
  </details>

  <details class="card">
    <summary>Tải app</summary>
    <div class="dl">
      <a href="/tai-android">Tải app Android (APK)</a>
      <a href="/tai-windows">Tải app Windows (EXE)</a>
    </div>
    <div class="hint" id="versionInfo" style="margin-top:10px">Đang kiểm tra phiên bản mới nhất…</div>
    <div class="hint" style="margin-top:6px">Cài app trên điện thoại hoặc máy tính cần điều khiển, mở chế độ chờ kết nối để lấy mã 6 số và mật khẩu 4 số, rồi nhập ở trên. Trang web này dùng để điều khiển; app cài trên máy kia mới là phía được điều khiển thật. Máy macOS/Linux không có app riêng thì dùng mục Chia sẻ màn hình máy này ở trên (xem và hướng dẫn, không điều khiển chuột/phím thật).</div>
  </details>
</main>
<script>
(function () {
  var $ = function (id) { return document.getElementById(id); };
  var ws = null, connected = false, manualClose = false, reconnectTimer = null;
  var reconnectDelay = 500, pingTimer = null, lastUrl = null, frames = 0, fpsTimer = null;
  var peerName = "", peerKind = "", peerScreens = 1, curScreen = 0;
  var roleControl = true, viewersCount = 0;
  var inviteMode = false, inviteToken = null, invitePassMem = null, inviteDead = false;
  var pendingEnc = [];  // gói mã hóa đến trước khi có khóa (vd trước invite-ok)
  try { $("code").value = localStorage.getItem("dkx_code") || ""; $("pass").value = localStorage.getItem("dkx_pass") || ""; } catch (e) {}

  function setStatus(text, cls) {
    $("statusText").textContent = text;
    $("dot").className = "dot" + (cls ? " " + cls : "");
  }
  function send(obj) {
    if (!roleControl && ["chat", "ping", "ping2"].indexOf(obj.t) < 0) return false;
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
    inviteMode = false; inviteToken = null; invitePassMem = null;
    if (window.__dkxSetupEnc) window.__dkxSetupEnc(code, pass);
    var proto = location.protocol === "https:" ? "wss:" : "ws:";
    openSocket(proto + "//" + location.host + "/ws?role=viewer&code=" + code + "&pass=" + pass, code);
  }
  function connectInvite(token) {
    var code = token.slice(0, 6);
    inviteMode = true; inviteToken = token; invitePassMem = null;
    $("code").value = code; $("pass").value = "";
    if (window.__dkxSetupEnc) window.__dkxSetupEnc(code, null);
    var proto = location.protocol === "https:" ? "wss:" : "ws:";
    openSocket(proto + "//" + location.host + "/ws?role=viewer&code=" + code +
      "&invite=" + encodeURIComponent(token), code);
  }
  function openSocket(url, code) {
    manualClose = false; inviteDead = false; pendingEnc = [];
    roleControl = true; viewersCount = 0; updateRoleInfo(); applyRoleLock();
    if (ws) { try { ws.close(); } catch (e) {} ws = null; }
    setStatus(inviteMode ? "Đang kết nối bằng link mời tới máy " + code + "…"
      : "Đang kết nối tới máy " + code + "…", "wait");
    if (document.activeElement) document.activeElement.blur();
    ws = new WebSocket(url);
    ws.binaryType = "arraybuffer";
    ws.onopen = function () {
      connected = true; reconnectDelay = 500;
      $("btnConnect").disabled = true; $("btnDisconnect").disabled = false;
      setStatus("Đã vào phòng, đang chờ máy kia gửi hình…", "wait");
      if (audioOn && roleControl) send({ t: "audio", on: true });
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
          if (window.__dkxEncState && !window.__dkxEncState().ready) {
            pendingEnc.push(ev.data);
            if (pendingEnc.length > 200) pendingEnc.shift();
            return;
          }
          var self1 = ws;
          window.__dkxDecryptBinary(rawBuf).then(function (pt) {
            if (pt && self1.onmessage) self1.onmessage({ data: pt.buffer });
          });
          return;
        }
        var buf = new Uint8Array(ev.data);
        if (!buf.length) return;
        var kind = buf[0];
        if (kind === 0x05) { onTile(buf); return; }
        if (kind === 0x02) { onFileChunk(buf); return; }
        if (kind === 0x03) { onAudioChunk(buf); return; }
        // 0x01 + JPEG (v2); 0xFF = JPEG không tiền tố (host cũ), vẫn hiển thị.
        var jpg = kind === 0x01 ? buf.subarray(1) : buf;
        frames++;
        var url2 = URL.createObjectURL(new Blob([jpg], { type: "image/jpeg" }));
        var img = $("screen");
        img.onload = function () {
          if (lastUrl) URL.revokeObjectURL(lastUrl); lastUrl = url2;
          var cv = $("screenCanvas");
          if (img.naturalWidth) {
            if (cv.width !== img.naturalWidth || cv.height !== img.naturalHeight) {
              cv.width = img.naturalWidth; cv.height = img.naturalHeight;
            }
            try { cv.getContext("2d").drawImage(img, 0, 0); } catch (e) {}
            cv.style.display = "block";
            img.style.display = "none";
          }
        };
        img.src = url2;
        img.style.display = "block";
        $("placeholder").style.display = "none";
        if (connected) setStatus(roleControl ? "Đang điều khiển máy " + code + "."
          : "Đang xem máy " + code + " (chỉ xem).", "on");
        return;
      }
      var m; try { m = JSON.parse(ev.data); } catch (e) { return; }
      if (m.t === "enc" && window.__dkxDecryptText) {
        if (window.__dkxEncState && !window.__dkxEncState().ready) {
          pendingEnc.push(ev.data);
          if (pendingEnc.length > 200) pendingEnc.shift();
          return;
        }
        var self2 = ws;
        window.__dkxDecryptText(m).then(function (inner) {
          if (inner && self2.onmessage) self2.onmessage({ data: JSON.stringify(inner) });
        });
        return;
      }
      if (m.t === "ls-result" && window.__dkxLsResult) { window.__dkxLsResult(m); return; }
      if (m.t === "invite-ok") {
        // Pass chỉ giữ trong bộ nhớ để suy khóa mã hóa: không hiện, không lưu.
        invitePassMem = m.pass || "";
        if (window.__dkxSetupEnc) window.__dkxSetupEnc(m.code || code, invitePassMem);
        setStatus("Link mời hợp lệ, đang vào phòng máy " + code + "…", "wait");
      } else if (m.t === "role") {
        handleRole(m);
      } else if (m.t === "info") {
        peerName = (m.name || "Máy kia") + (m.kind === "phone" ? " (điện thoại)" : m.kind === "pc" ? " (máy tính)" : m.kind === "web" ? " (chia sẻ qua trình duyệt)" : "")
          + (m.w && m.h ? " · " + m.w + "×" + m.h : "");
        $("peerInfo").textContent = peerName;
        peerKind = m.kind || "";
      const pb=document.getElementById("peerBadge");
      pb.style.display="block";
      pb.textContent = peerKind==="pc" ? "Đang điều khiển: Máy tính" : peerKind==="phone" ? "Đang điều khiển: Điện thoại" : peerKind==="web" ? "Đang điều khiển: Trình duyệt web" : "Đang điều khiển: Thiết bị";;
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
        if (inviteMode) {
          inviteDead = true;
          setStatus((m.m || "Link mời không dùng được.") +
            " Cần xin link mời mới để vào lại.", "err");
        } else {
          setStatus(m.m || "Không kết nối được. Kiểm tra lại mã và mật khẩu.", "err");
        }
      }
    };
    ws.onclose = function () {
      connected = false; peerKind = "";
      clearInterval(pingTimer); clearInterval(fpsTimer);
      $("btnConnect").disabled = false; $("btnDisconnect").disabled = true;
      var wasInvite = inviteMode;
      roleControl = true; viewersCount = 0; updateRoleInfo(); applyRoleLock();
      if (wasInvite) {
        // Link mời chỉ dùng một lần: không tự kết nối lại bằng pass đã nhận.
        if (!manualClose && !inviteDead)
          setStatus("Đã đứt kết nối. Link mời chỉ dùng một lần nên cần xin link mời mới để vào lại.", "err");
        inviteMode = false; inviteToken = null; invitePassMem = null; pendingEnc = [];
      } else if (!manualClose) {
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
    setStatus(inviteMode ? "Đã ngắt kết nối. Link mời đã dùng một lần, cần xin link mới nếu muốn vào lại."
      : "Đã ngắt kết nối.", "");
    $("btnConnect").disabled = false; $("btnDisconnect").disabled = true;
  });
  ["code", "pass"].forEach(function (id) {
    $(id).addEventListener("keydown", function (e) { if (e.key === "Enter") connect(); });
  });

  // ---- Chạm / click / kéo trên khung hình ----
  var wrap = $("screenWrap"), img = $("screen");
  var drag = null;
  function posOf(e) {
    var shown = ($("screenCanvas").style.display !== "none") ? $("screenCanvas") : img;
    var r = shown.getBoundingClientRect();
    if (!r.width || !r.height) return null;
    return { x: round4(clamp01((e.clientX - r.left) / r.width)),
             y: round4(clamp01((e.clientY - r.top) / r.height)) };
  }
  wrap.addEventListener("pointerdown", function (e) {
    if (!connected || !roleControl || img.style.display === "none") return;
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
    if (!drag && e.pointerType === "mouse" && connected && roleControl && peerKind === "pc" && img.style.display !== "none") {
      if (Date.now() - lastHover > 33) {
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
    if (drag.sentDown && Date.now() - drag.lastMove > (drag.mouse ? 16 : 25)) {
      drag.lastMove = Date.now();
      send({ t: "move", x: p.x, y: p.y });
    }
    e.preventDefault();
  });
  function endDrag(e, cancelled) {
    if (!roleControl) { drag = null; return; }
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
    if (!connected || !roleControl) return;
    var p = posOf(e);
    if (p && peerKind === "pc") send({ t: "move", x: p.x, y: p.y });
    send({ t: "btn", b: "right" });
  });
  var lastWheel = 0;
  wrap.addEventListener("wheel", function (e) {
    e.preventDefault();
    if (!connected || !roleControl || Date.now() - lastWheel < 90) return;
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
    if (!connected || !roleControl) return;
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
    if (!roleControl) { fileProgress("Bạn đang chỉ xem, không gửi được file.", null); return; }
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
    if (roleControl) send({ t: "audio", on: audioOn });
    else if (audioOn) fileProgress("Đang nghe tiếng máy kia nếu người điều khiển đã bật tiếng (chỉ xem không bật/tắt tiếng ở máy kia được).", null);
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
      b.textContent = "○ " + d.name + " (" + d.code + ")";
      fetch("/api/online", { method: "POST", headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ code: d.code, pass: d.pass }) })
        .then(function (r) { return r.json(); })
        .then(function (j) { b.textContent = (j.online ? "🟢 " : "○ ") + d.name + " (" + d.code + ")"; })
        .catch(function () {});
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
    var code = $("code").value.replace(/\\D/g, ""), pass = $("pass").value.replace(/\\D/g, "");
    if (code.length !== 6 || pass.length < 4) { setStatus("Nhập mã và mật khẩu trước khi lưu.", "err"); return; }
    var list = loadDevices().filter(function (d) { return d.code !== code; });
    list.push({ name: name, code: code, pass: pass });
    localStorage.setItem("dkx_devices", JSON.stringify(list));
    $("devName").value = ""; renderDevices();
    setStatus("Đã lưu " + name + " vào danh bạ.", "ok");
  });
  // Link mời một lần: #invite=NNNNNN-XXXXXXXXXX mở là kết nối ngay, không cần pass.
  // Link QR: #code=XXXXXX&pass=YYYY mở là điền sẵn và kết nối.
  (function () {
    var inv = /invite=(\\d{6}-[A-Za-z0-9]{10})/.exec(location.hash || "");
    if (inv) {
      try { history.replaceState(null, "", location.pathname + location.search); } catch (e) {}
      connectInvite(inv[1]);
      return;
    }
    var m = /code=(\\d{6}).*pass=(\\d{4,8})/.exec(location.hash || "");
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
    el.textContent += (el.textContent ? "\\n" : "") + who + ": " + text;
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
      var lat = Math.max(0, Date.now() - m.ts);
      $("latency").textContent = "Độ trễ: " + lat + " ms";
      var q = lat > 350 ? "smooth" : lat < 120 ? "sharp" : "auto";
      if (window.__dkxAutoQ !== q) { window.__dkxAutoQ = q; send({ t: "quality", q: q }); }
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
    if (!roleControl && !micStream) { setStatus("Bạn đang chỉ xem, không bật được micro.", "err"); return; }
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
  // ---- Vai trò điều khiển / chỉ xem + in màn hình (v9) ----
  function updateRoleInfo() {
    var el = $("roleInfo");
    if (!connected && !viewersCount) { el.textContent = ""; el.className = ""; return; }
    el.textContent = (roleControl ? "Bạn điều khiển" :
      "Chỉ xem — người vào trước đang điều khiển") +
      " · " + viewersCount + " người đang xem";
    el.className = roleControl ? "control" : "viewonly";
  }
  function applyRoleLock() {
    var lock = !roleControl;
    var ids = ["txt", "btnText", "btnPickFile", "btnBrowse", "btnMic", "btnScreen",
      "btnViewOnly", "btnLockInput", "btnBlank", "btnClip",
      "btnSysLock", "btnSysRestart", "btnSysShutdown", "fileInput"];
    ids.forEach(function (id) { var el = $(id); if (el) el.disabled = lock; });
    document.querySelectorAll("[data-btn], [data-quality], #keyBtns button")
      .forEach(function (b) { b.disabled = lock; });
    // Chat, in màn hình, toàn màn hình, chụp/quay, nghe tiếng cục bộ vẫn dùng được.
  }
  function handleRole(m) {
    var wasControl = roleControl;
    roleControl = !!m.control;
    viewersCount = m.viewers || viewersCount;
    if (!roleControl && micStream) $("btnMic").click();  // tắt micro trước khi khóa nút
    updateRoleInfo(); applyRoleLock();
    if (window.__dkxRoleChanged) window.__dkxRoleChanged(roleControl);
    if (!wasControl && roleControl && connected) {
      setStatus("Người điều khiển trước đã rời, bạn được thăng quyền điều khiển.", "on");
      if (audioOn) send({ t: "audio", on: true });
    } else if (wasControl && !roleControl && connected) {
      setStatus("Bạn đang chỉ xem — người vào trước đang điều khiển.", "wait");
    }
  }
  $("btnPrint").addEventListener("click", function () {
    if (img.style.display === "none" || !img.naturalWidth) {
      setStatus("Chưa có hình máy kia để in.", "err"); return;
    }
    var canvas = document.createElement("canvas");
    canvas.width = img.naturalWidth; canvas.height = img.naturalHeight;
    canvas.getContext("2d").drawImage(img, 0, 0);
    var dataUrl = canvas.toDataURL("image/jpeg", 0.92);
    var frame = document.createElement("iframe");
    frame.style.cssText = "position:fixed;right:0;bottom:0;width:0;height:0;border:0";
    document.body.appendChild(frame);
    var doc = frame.contentWindow.document;
    doc.open();
    doc.write("<html><head><title>Màn hình máy kia</title><style>" +
      "@page{margin:10mm}body{margin:0}img{max-width:100%}</style></head>" +
      "<body><img src='" + dataUrl + "'></body></html>");
    doc.close();
    setTimeout(function () {
      try { frame.contentWindow.focus(); frame.contentWindow.print(); } catch (e) {}
      setTimeout(function () { frame.remove(); }, 60000);
    }, 250);
  });
  // ---- Mã hóa đầu-cuối AES-256-GCM (v8) ----
  var encKey = null, encOn = false, encChain = Promise.resolve(), wantEnc = false;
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
    if (!pass) { wantEnc = false; return; }  // link mời: chờ invite-ok mới có pass
    if (!inviteMode) wantEnc = false;
    if (!window.crypto || !crypto.subtle) return;
    crypto.subtle.digest("SHA-256", new TextEncoder().encode("dkx1:" + code + ":" + pass))
      .then(function (h) { return crypto.subtle.importKey("raw", h, "AES-GCM", false, ["encrypt", "decrypt"]); })
      .then(function (k) {
        encKey = k;
        if (wantEnc && roleControl) window.__dkxEnableEnc();
        window.__dkxFlushEnc();
      }).catch(function () {});
  }
  window.__dkxFlushEnc = function () {
    var q = pendingEnc; pendingEnc = [];
    q.forEach(function (data) { if (ws && ws.onmessage) ws.onmessage({ data: data }); });
  };
  window.__dkxRoleChanged = function (control) {
    if (!control) { encOn = false; return; }
    if (wantEnc) window.__dkxEnableEnc();
  };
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
    wantEnc = true;
    if (!roleControl || !encKey || encOn) return;
    encOn = true;
    if (ws && ws.readyState === 1) ws.send(JSON.stringify({ t: "enc-on" }));
    setStatus("Đã bật mã hóa đầu-cuối cho phiên này.", "ok");
  };
  window.__dkxSendRaw = function (obj) {
    if (!ws || ws.readyState !== 1) return false;
    if (!roleControl && ["chat", "ping", "ping2"].indexOf(obj.t) < 0) return false;
    // Chỉ xem: chat/ping/ping2 gửi dạng thường để máy chủ cho qua và host nhận được.
    if (!encOn || !encKey || !roleControl) { ws.send(JSON.stringify(obj)); return true; }
    var plain = new TextEncoder().encode(JSON.stringify(obj));
    encChain = encChain.then(function () { return encEncrypt(plain); }).then(function (out) {
      if (ws && ws.readyState === 1) ws.send(JSON.stringify({ t: "enc", d: b64encode(out.buffer) }));
    }).catch(function () {});
    return true;
  };
  window.__dkxSendBinary = function (buf) {
    if (!ws || ws.readyState !== 1 || !roleControl) return;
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
    if (!roleControl) { setStatus("Bạn đang chỉ xem, không duyệt được file máy kia.", "err"); return; }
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
      var i = Math.max(p.lastIndexOf("/"), p.lastIndexOf("\\\\"));
      lsRequest(i > 0 ? p.slice(0, i) : "");
    });
    box.appendChild(up);
    (m.items || []).forEach(function (it) {
      var b = document.createElement("button");
      b.textContent = (it.dir ? "📁 " : "📄 ") + it.name + (it.dir ? "" : " (" + fmtBytes(it.size || 0) + ")");
      b.style.display = "block"; b.style.marginTop = "6px"; b.style.textAlign = "left";
      b.addEventListener("click", function () {
        var sep = lsPath && !/[\\/]$/.test(lsPath) ? (lsPath.indexOf("\\\\") >= 0 ? "\\\\" : "/") : "";
        var full = lsPath + sep + it.name;
        if (it.dir) lsRequest(full);
        else if (send({ t: "getfile", path: full }))
          setStatus("Đang tải " + it.name + " từ máy kia…", "wait");
      });
      box.appendChild(b);
    });
  };
  $("btnBrowse").addEventListener("click", function () { lsRequest(""); });


  var tileCanvas = null;
  function onTile(buf) {
    if (buf.length < 17) return;
    var dv = new DataView(buf.buffer, buf.byteOffset, buf.byteLength);
    var x = dv.getUint16(5, true), y = dv.getUint16(7, true);
    var fw = dv.getUint16(13, true), fh = dv.getUint16(15, true);
    var cv = $("screenCanvas");
    if (cv.width !== fw || cv.height !== fh) { cv.width = fw; cv.height = fh; }
    var jpg = buf.subarray(17);
    var blob = new Blob([jpg], { type: "image/jpeg" });
    if (window.createImageBitmap) {
      createImageBitmap(blob).then(function (bm) {
        try { cv.getContext("2d").drawImage(bm, x, y); } catch (e) {}
        if (bm.close) bm.close();
      }).catch(function () {});
    } else {
      var url = URL.createObjectURL(blob);
      var im = new Image();
      im.onload = function () {
        try { cv.getContext("2d").drawImage(im, x, y); } catch (e) {}
        URL.revokeObjectURL(url);
      };
      im.src = url;
    }
    cv.style.display = "block";
    img.style.display = "none";
    $("placeholder").style.display = "none";
    frames++;
    if (connected) setStatus("Đang điều khiển máy kia.", "on");
  }
  window.__dkxOnTile = onTile;

  // Gọn tối đa: mọi mục phụ gom vào một nút Thêm duy nhất
  (function () {
    var main = document.querySelector("main");
    var more = document.createElement("details");
    more.className = "card";
    more.innerHTML = "<summary>Thêm</summary>";
    var cards = Array.prototype.slice.call(document.querySelectorAll("details.card"));
    cards.forEach(function (c) { more.appendChild(c); c.style.marginTop = "6px"; });
    main.appendChild(more);
  })();
  fetch("/api/version").then(function(r){return r.json();}).then(function(v){
    $("versionInfo").textContent = "Phiên bản mới nhất (đồng bộ tự động): Android " + v.android.versionName + " · Windows " + v.windows.version + ". Trong mỗi app đều có nút/lệnh cập nhật lên bản này.";
  }).catch(function(){ $("versionInfo").textContent = ""; });
})();
document.getElementById("btnFsMain").onclick=()=>document.getElementById("btnFullscreen").click();
document.getElementById("btnFileMain").onclick=()=>document.getElementById("btnPickFile").click();
document.getElementById("btnAudioMain").onclick=()=>document.getElementById("btnAudio").click();
document.getElementById("btnClipMain").onclick=()=>document.getElementById("btnClip").click();
</script>
<script>
(function () {
  var $ = function (id) { return document.getElementById(id); };
  var NL = String.fromCharCode(10);
  var ws = null, stream = null, code = "", pass = "";
  var viewerOn = false, audioWanted = false, viewOnly = false;
  var maxW = 1280, jpgQ = 0.6, frameMs = 100, frameTimer = null, sendingFrame = false;
  var encKey = null, encOn = false, encChain = Promise.resolve();
  var recvFile = null, micCtx = null, micNextTime = 0;
  var audioCtx = null, audioNode = null, audioSrc = null, pcmCarry = [];

  function log(s) {
    var el = $("hostLog");
    el.textContent = (el.textContent + s + NL).slice(-3000);
  }
  function status(s) { $("hostStatus").textContent = s; }
  function randDigits(n) {
    var a = new Uint32Array(n); crypto.getRandomValues(a);
    var s = ""; for (var i = 0; i < n; i++) s += String(a[i] % 10);
    return s;
  }
  function b64encode(buf) {
    var b = new Uint8Array(buf), s = "";
    for (var i = 0; i < b.length; i += 32768)
      s += String.fromCharCode.apply(null, b.subarray(i, i + 32768));
    return btoa(s);
  }
  function b64decode(s) {
    var bin = atob(s), b = new Uint8Array(bin.length);
    for (var i = 0; i < bin.length; i++) b[i] = bin.charCodeAt(i);
    return b;
  }
  function setupEnc() {
    encOn = false; encKey = null;
    crypto.subtle.digest("SHA-256", new TextEncoder().encode("dkx1:" + code + ":" + pass))
      .then(function (h) { return crypto.subtle.importKey("raw", h, "AES-GCM", false, ["encrypt", "decrypt"]); })
      .then(function (k) { encKey = k; })
      .catch(function () { encKey = null; });
  }
  function encEncrypt(bytes) {
    var nonce = crypto.getRandomValues(new Uint8Array(12));
    return crypto.subtle.encrypt({ name: "AES-GCM", iv: nonce }, encKey, bytes)
      .then(function (ct) {
        var out = new Uint8Array(12 + ct.byteLength);
        out.set(nonce, 0); out.set(new Uint8Array(ct), 12);
        return out;
      });
  }
  function sendText(obj) {
    if (!ws || ws.readyState !== 1) return;
    if (!encOn || !encKey) { ws.send(JSON.stringify(obj)); return; }
    var plain = new TextEncoder().encode(JSON.stringify(obj));
    encChain = encChain.then(function () { return encEncrypt(plain); })
      .then(function (out) {
        if (ws && ws.readyState === 1)
          ws.send(JSON.stringify({ t: "enc", d: b64encode(out.buffer) }));
      }).catch(function () {});
  }
  function sendBinary(bytes) {
    if (!ws || ws.readyState !== 1) return;
    if (ws.bufferedAmount > 4000000) return;
    if (!encOn || !encKey) { ws.send(bytes); return; }
    encChain = encChain.then(function () { return encEncrypt(bytes); })
      .then(function (out) {
        if (!ws || ws.readyState !== 1 || ws.bufferedAmount > 4000000) return;
        var wrapped = new Uint8Array(1 + out.length);
        wrapped[0] = 0xEE; wrapped.set(out, 1);
        ws.send(wrapped);
      }).catch(function () {});
  }
  function sendInfo() {
    var v = $("hostVideo");
    sendText({ t: "info", w: v.videoWidth || 1280, h: v.videoHeight || 720,
      name: "Máy chia sẻ qua trình duyệt", kind: "web", screens: 1,
      audio: !!(stream && stream.getAudioTracks().length), enc: true });
  }
  function showPointer(x, y, label) {
    var p = $("hostPointer");
    p.style.left = (x * 100) + "%"; p.style.top = (y * 100) + "%";
    p.style.display = "block";
    if (label) log(label + " tại " + Math.round(x * 100) + "%, " + Math.round(y * 100) + "% trên màn hình chia sẻ.");
    clearTimeout(showPointer._t);
    showPointer._t = setTimeout(function () { p.style.display = "none"; }, 4000);
  }
  function playMic(bytes) {
    try {
      if (!micCtx) { micCtx = new (window.AudioContext || window.webkitAudioContext)(); micNextTime = 0; }
      if (micCtx.state === "suspended") micCtx.resume();
      var n = Math.floor(bytes.length / 2);
      var buf = micCtx.createBuffer(1, n, 16000);
      var ch = buf.getChannelData(0);
      var dv = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
      for (var i = 0; i < n; i++) ch[i] = dv.getInt16(i * 2, true) / 32768;
      var src = micCtx.createBufferSource(); src.buffer = buf;
      src.connect(micCtx.destination);
      var t = Math.max(micCtx.currentTime + 0.05, micNextTime);
      src.start(t); micNextTime = t + buf.duration;
    } catch (e) {}
  }
  function onFileChunk(buf) {
    if (!recvFile) return;
    var id = "";
    for (var i = 1; i < 9 && i < buf.length; i++) id += String.fromCharCode(buf[i]);
    if (id !== recvFile.id) return;
    recvFile.parts.push(buf.slice(9));
    recvFile.got += buf.length - 9;
    status("Đang nhận file " + recvFile.name + ": " +
      Math.min(100, Math.round(recvFile.got * 100 / Math.max(1, recvFile.size))) + "%");
  }
  function finishRecvFile() {
    if (!recvFile) return;
    var f = recvFile; recvFile = null;
    if (f.got < f.size) {
      sendText({ t: "file-done", id: f.id, ok: false });
      log("File " + f.name + " nhận chưa đủ, đã bỏ.");
      return;
    }
    var url = URL.createObjectURL(new Blob(f.parts));
    var a = document.createElement("a");
    a.href = url; a.download = f.name; document.body.appendChild(a); a.click();
    setTimeout(function () { URL.revokeObjectURL(url); a.remove(); }, 4000);
    sendText({ t: "file-done", id: f.id, ok: true });
    log("Đã nhận file " + f.name + " (" + f.size + " byte), trình duyệt đã tải xuống.");
    status("Đang chia sẻ. Mã " + code + " · Mật khẩu " + pass);
  }
  function handleText(m) {
    if (m.t === "peer") {
      viewerOn = !!m.on;
      status(viewerOn ? ("Có " + (m.viewers || 1) + " phía đang xem màn hình máy này.")
        : "Đang chờ phía kia nhập mã " + code + "…");
      if (viewerOn) sendInfo();
      if (!viewerOn) { encOn = false; audioWanted = false; }
    } else if (m.t === "enc-on") {
      if (encKey) { encOn = true; log("Đã bật mã hóa đầu-cuối với phía điều khiển."); }
    } else if (m.t === "invite-link") {
      log("Link mời một lần (hạn 30 phút): " + m.url);
      if (navigator.clipboard) navigator.clipboard.writeText(m.url).catch(function () {});
      status("Đã tạo link mời một lần và chép vào clipboard (nếu trình duyệt cho phép). Link cũng hiện ở nhật ký dưới.");
    } else if (m.t === "history-result") {
      var lines = (m.items || []).slice(0, 20).map(function (it) {
        return new Date(it.ts).toLocaleString("vi-VN") + " · " + it.ev +
          (it.via ? " · " + it.via : "") + (it.viewers ? " · " + it.viewers + " người xem" : "");
      });
      log("Lịch sử kết nối:" + NL + (lines.join(NL) || "(chưa có)"));
    } else if (m.t === "ping2") {
      sendText({ t: "pong2", ts: m.ts });
    } else if (m.t === "quality") {
      if (m.q === "smooth") { maxW = 960; jpgQ = 0.45; frameMs = 67; }
      else if (m.q === "sharp") { maxW = 1920; jpgQ = 0.75; frameMs = 125; }
      else { maxW = 1280; jpgQ = 0.6; frameMs = 100; }
      restartFrameTimer();
    } else if (m.t === "audio") {
      audioWanted = !!m.on;
      if (audioWanted && !(stream && stream.getAudioTracks().length))
        sendText({ t: "chat", s: "[Hệ thống] Chia sẻ qua trình duyệt này không có tiếng máy (trình duyệt/hệ điều hành không cấp). Chia sẻ một thẻ Chrome thường có tiếng thẻ đó." });
    } else if (m.t === "chat") {
      log("Phía kia: " + (m.s || ""));
    } else if (m.t === "clip") {
      var s = String(m.s || "").slice(0, 100000);
      if (navigator.clipboard && navigator.clipboard.writeText)
        navigator.clipboard.writeText(s).then(function () { log("Đã nhận clipboard từ phía kia."); })
          .catch(function () { log("Clipboard phía kia gửi (bấm vào trang rồi thử lại nếu cần chép): " + s.slice(0, 500)); });
      else log("Clipboard phía kia gửi: " + s.slice(0, 500));
    } else if (m.t === "tap" || m.t === "down") {
      if (!viewOnly) showPointer(m.x || 0, m.y || 0, "Phía kia chỉ điểm");
    } else if (m.t === "move") {
      if (!viewOnly) showPointer(m.x || 0, m.y || 0, null);
    } else if (m.t === "swipe") {
      if (!viewOnly) showPointer(m.x2 || 0, m.y2 || 0, "Phía kia vuốt tới");
    } else if (m.t === "text") {
      log("Phía kia gõ chữ (chỉ hiện ở đây, trình duyệt không gõ vào máy được): " + (m.s || ""));
    } else if (m.t === "key" || m.t === "btn") {
      log("Phía kia bấm phím/nút: " + (m.k || m.b || "") + " (chế độ xem/hướng dẫn, không tác động vào máy).");
    } else if (m.t === "viewonly") {
      viewOnly = !!m.on;
    } else if (m.t === "file-begin") {
      recvFile = { id: m.id, name: String(m.name || "file").replace(/[\\\\/:*?"<>|]/g, "_"),
        size: m.size || 0, got: 0, parts: [] };
      log("Phía kia đang gửi file " + recvFile.name + "…");
    } else if (m.t === "file-end") {
      finishRecvFile();
    } else if (m.t === "file-cancel") {
      recvFile = null; log("Phía kia hủy gửi file.");
    } else if (m.t === "file-done") {
      log(m.ok ? "Phía kia đã nhận đủ file." : "Phía kia báo nhận file chưa đủ.");
    } else if (m.t === "ls" || m.t === "getfile") {
      sendText({ t: "chat", s: "[Hệ thống] Chia sẻ qua trình duyệt không cho duyệt file máy này. Hãy dùng nút Gửi file ở phía chia sẻ, hoặc app Windows/Android để duyệt file." });
    } else if (m.t === "sys" || m.t === "blank" || m.t === "lockinput" || m.t === "screen") {
      sendText({ t: "chat", s: "[Hệ thống] Lệnh này không thực hiện được khi chia sẻ qua trình duyệt." });
    } else if (m.t === "err") {
      status("Lỗi: " + (m.m || "không rõ"));
    }
  }
  function handleBinary(buf) {
    if (!buf.length) return;
    if (buf[0] === 0x02) onFileChunk(buf);
    else if (buf[0] === 0x04) playMic(buf.subarray(1));
  }
  function captureFrame() {
    if (!viewerOn || sendingFrame || !stream) return;
    var v = $("hostVideo");
    if (!v.videoWidth) return;
    sendingFrame = true;
    var scale = Math.min(1, maxW / v.videoWidth);
    var c = captureFrame._c || (captureFrame._c = document.createElement("canvas"));
    c.width = Math.round(v.videoWidth * scale);
    c.height = Math.round(v.videoHeight * scale);
    c.getContext("2d").drawImage(v, 0, 0, c.width, c.height);
    c.toBlob(function (blob) {
      sendingFrame = false;
      if (!blob) return;
      blob.arrayBuffer().then(function (ab) {
        var jpg = new Uint8Array(ab);
        var out = new Uint8Array(1 + jpg.length);
        out[0] = 0x01; out.set(jpg, 1);
        sendBinary(out);
      }).catch(function () {});
    }, "image/jpeg", jpgQ);
  }
  function restartFrameTimer() {
    clearInterval(frameTimer);
    frameTimer = setInterval(captureFrame, frameMs);
  }
  function startAudioCapture() {
    if (!stream || !stream.getAudioTracks().length) return;
    try {
      audioCtx = new (window.AudioContext || window.webkitAudioContext)();
      audioSrc = audioCtx.createMediaStreamSource(stream);
      audioNode = audioCtx.createScriptProcessor(4096, 1, 1);
      var ratio = audioCtx.sampleRate / 16000;
      audioNode.onaudioprocess = function (ev) {
        if (!audioWanted || !viewerOn) return;
        var input = ev.inputBuffer.getChannelData(0);
        var outLen = Math.floor(input.length / ratio);
        var pcm = new Int16Array(outLen);
        for (var i = 0; i < outLen; i++) {
          var v = Math.max(-1, Math.min(1, input[Math.floor(i * ratio)]));
          pcm[i] = v < 0 ? v * 32768 : v * 32767;
        }
        var bytes = new Uint8Array(1 + pcm.byteLength);
        bytes[0] = 0x03;
        bytes.set(new Uint8Array(pcm.buffer), 1);
        sendBinary(bytes);
      };
      audioSrc.connect(audioNode); audioNode.connect(audioCtx.destination);
    } catch (e) {}
  }
  function setButtons(on) {
    $("btnHostStart").disabled = on;
    $("btnHostStop").disabled = !on;
    $("btnHostInvite").disabled = !on;
    $("btnHostHistory").disabled = !on;
    $("btnHostFile").disabled = !on;
    $("btnHostChat").disabled = !on;
  }
  function stopHost(reason) {
    clearInterval(frameTimer); frameTimer = null;
    if (stream) { stream.getTracks().forEach(function (t) { t.stop(); }); stream = null; }
    if (audioNode) { try { audioNode.disconnect(); } catch (e) {} audioNode = null; }
    if (audioCtx) { try { audioCtx.close(); } catch (e) {} audioCtx = null; }
    if (ws) { try { ws.close(); } catch (e) {} ws = null; }
    viewerOn = false; encOn = false; audioWanted = false;
    $("hostPreviewWrap").style.display = "none";
    $("hostCode").textContent = "";
    setButtons(false);
    status(reason || "Đã dừng chia sẻ.");
  }
  function startHost() {
    if (!navigator.mediaDevices || !navigator.mediaDevices.getDisplayMedia) {
      status("Trình duyệt này không cho chia sẻ màn hình qua web (iPhone/iPad Safari thuộc nhóm này). Hãy dùng Chrome/Edge trên máy tính, hoặc app Android/Windows.");
      return;
    }
    navigator.mediaDevices.getDisplayMedia({ video: { frameRate: 15 }, audio: true })
      .then(function (s) {
        stream = s;
        code = randDigits(6); pass = randDigits(4);
        setupEnc();
        var v = $("hostVideo");
        v.srcObject = stream;
        $("hostPreviewWrap").style.display = "block";
        $("hostCode").textContent = "Mã: " + code + " · Mật khẩu: " + pass;
        stream.getVideoTracks()[0].addEventListener("ended", function () {
          stopHost("Đã dừng chia sẻ (bạn bấm dừng ở trình duyệt).");
        });
        var proto = location.protocol === "https:" ? "wss:" : "ws:";
        ws = new WebSocket(proto + "//" + location.host +
          "/ws?role=host&code=" + code + "&pass=" + pass);
        ws.binaryType = "arraybuffer";
        ws.onopen = function () {
          setButtons(true);
          status("Đang chờ phía kia nhập mã " + code + "… Giữ trang này mở trong lúc chia sẻ.");
          log("Bắt đầu chia sẻ. Mã " + code + ", mật khẩu " + pass + ".");
          startAudioCapture();
          restartFrameTimer();
          setInterval(function () {
            if (ws && ws.readyState === 1) ws.send(JSON.stringify({ t: "ping" }));
          }, 20000);
        };
        ws.onmessage = function (ev) {
          if (typeof ev.data !== "string") {
            var buf = new Uint8Array(ev.data);
            if (buf.length && buf[0] === 0xEE && encKey) {
              crypto.subtle.decrypt({ name: "AES-GCM", iv: buf.subarray(1, 13) }, encKey, buf.subarray(13))
                .then(function (pt) { handleBinary(new Uint8Array(pt)); }).catch(function () {});
            } else handleBinary(buf);
            return;
          }
          var m; try { m = JSON.parse(ev.data); } catch (e) { return; }
          if (m.t === "enc" && encKey) {
            var raw = b64decode(m.d);
            crypto.subtle.decrypt({ name: "AES-GCM", iv: raw.subarray(0, 12) }, encKey, raw.subarray(12))
              .then(function (pt) {
                try { handleText(JSON.parse(new TextDecoder().decode(pt))); } catch (e) {}
              }).catch(function () {});
            return;
          }
          handleText(m);
        };
        ws.onclose = function () {
          if (stream) status("Mất kết nối máy chủ. Bấm Dừng rồi chia sẻ lại để lấy mã mới.");
        };
      })
      .catch(function (e) {
        status("Chưa chia sẻ được: " + (e && e.name === "NotAllowedError"
          ? "bạn chưa chọn màn hình hoặc đã hủy hộp chọn của trình duyệt."
          : (e && e.message) || "lỗi không rõ"));
      });
  }
  $("btnHostStart").addEventListener("click", startHost);
  $("btnHostStop").addEventListener("click", function () { stopHost(); });
  $("btnHostInvite").addEventListener("click", function () {
    if (ws && ws.readyState === 1) ws.send(JSON.stringify({ t: "invite" }));
  });
  $("btnHostHistory").addEventListener("click", function () {
    if (ws && ws.readyState === 1) ws.send(JSON.stringify({ t: "history" }));
  });
  $("btnHostChat").addEventListener("click", function () {
    var s = $("hostChatTxt").value.trim();
    if (!s) return;
    sendText({ t: "chat", s: s });
    log("Bạn: " + s);
    $("hostChatTxt").value = "";
  });
  $("btnHostFile").addEventListener("click", function () { $("hostFileInput").click(); });
  $("hostFileInput").addEventListener("change", function () {
    var f = $("hostFileInput").files[0];
    $("hostFileInput").value = "";
    if (!f) return;
    if (!viewerOn) { status("Chưa có phía nào đang xem, chưa gửi file được."); return; }
    if (f.size > 200 * 1024 * 1024) { status("File quá 200MB, không gửi qua đường này."); return; }
    var id = "";
    var chars = "abcdefghijklmnopqrstuvwxyz0123456789";
    var rnd = new Uint32Array(8); crypto.getRandomValues(rnd);
    for (var i = 0; i < 8; i++) id += chars[rnd[i] % chars.length];
    sendText({ t: "file-begin", id: id, name: f.name, size: f.size });
    var offset = 0;
    function next() {
      if (offset >= f.size) {
        sendText({ t: "file-end", id: id });
        log("Đã gửi xong file " + f.name + ", đang chờ phía kia xác nhận.");
        return;
      }
      var slice = f.slice(offset, offset + 262144);
      slice.arrayBuffer().then(function (ab) {
        var chunk = new Uint8Array(ab);
        var out = new Uint8Array(9 + chunk.length);
        out[0] = 0x02;
        for (var j = 0; j < 8; j++) out[1 + j] = id.charCodeAt(j);
        out.set(chunk, 9);
        sendBinary(out);
        offset += chunk.length;
        status("Đang gửi file " + f.name + ": " + Math.round(offset * 100 / f.size) + "%");
        setTimeout(next, ws && ws.bufferedAmount > 2000000 ? 200 : 0);
      }).catch(function () { sendText({ t: "file-cancel", id: id }); });
    }
    next();
  });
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
    this._histChain = Promise.resolve();
    this._closed = new WeakSet();
  }

  sockets(role) {
    return this.state.getWebSockets(role);
  }

  attachment(ws) {
    try { return ws.deserializeAttachment() || {}; } catch (e) { return {}; }
  }

  sendJson(ws, obj) {
    try { ws.send(JSON.stringify(obj)); } catch (e) {}
  }

  // Viewer xếp theo thứ tự vào phòng (seq trong attachment): đầu tiên điều khiển.
  viewersSorted(exclude) {
    return this.sockets("viewer")
      .filter((ws) => ws !== exclude)
      .slice()
      .sort((a, b) => (this.attachment(a).seq || 0) - (this.attachment(b).seq || 0));
  }

  isController(ws) {
    const vs = this.viewersSorted();
    return vs.length > 0 && vs[0] === ws;
  }

  sendRoles(exclude) {
    const vs = this.viewersSorted(exclude);
    vs.forEach((ws, i) => {
      this.sendJson(ws, { t: "role", control: i === 0, viewers: vs.length });
    });
  }

  notifyHostPeer(on, via, viewers) {
    const n = viewers === undefined ? this.sockets("viewer").length : viewers;
    for (const ws of this.sockets("host")) {
      this.sendJson(ws, { t: "peer", on: !!on, viewers: n, via: via || "direct" });
    }
  }

  notifyViewersPeer(on) {
    const n = this.sockets("viewer").length;
    for (const ws of this.sockets("viewer")) {
      this.sendJson(ws, { t: "peer", on: !!on, viewers: n });
    }
  }

  // Lịch sử tối đa 50 sự kiện/code, không lưu IP/mật khẩu/nội dung.
  // Xếp hàng ghi để các sự kiện gần nhau không ghi đè lẫn nhau.
  recordHistory(ev, via, viewers) {
    const item = {
      ts: Date.now(),
      ev: ev,
      viewers: viewers === undefined ? this.sockets("viewer").length : viewers,
    };
    if (via) item.via = via;
    const run = async () => {
      const items = (await this.state.storage.get("history")) || [];
      items.push(item);
      await this.state.storage.put("history", items.slice(-50));
    };
    this._histChain = this._histChain.then(run, run);
    return this._histChain;
  }

  async fetch(request) {
    const url = new URL(request.url);
    if (url.searchParams.get("online") === "1") {
      const hosts = this.sockets("host");
      const passOk = hosts.length > 0 && this.attachment(hosts[0]).pass === (url.searchParams.get("pass") || "");
      return new Response(JSON.stringify({ online: passOk }), { headers: { "Content-Type": "application/json" } });
    }
    const role = url.searchParams.get("role");
    const code = url.searchParams.get("code") || "";
    const pass = url.searchParams.get("pass") || "";
    const invite = url.searchParams.get("invite") || "";
    if (role !== "host" && role !== "viewer") {
      return new Response("role không hợp lệ", { status: 400 });
    }
    if (request.headers.get("Upgrade") !== "websocket") {
      return new Response("cần WebSocket", { status: 426 });
    }

    const pair = new WebSocketPair();
    const client = pair[0];
    const server = pair[1];
    const fail = (message) => {
      this.state.acceptWebSocket(server);
      jsonErr(server, message);
      return new Response(null, { status: 101, webSocket: client });
    };

    const hosts = this.sockets("host");
    const viewers = this.sockets("viewer");
    let via = "direct";
    let effectivePass = pass;
    let inviteToken = null;
    let inviteRecord = null;

    if (role === "viewer") {
      if (hosts.length === 0) {
        return fail("Mã không tồn tại hoặc máy kia chưa mở chế độ chờ kết nối.");
      }
      const hostPass = this.attachment(hosts[0]).pass;
      if (invite) {
        // Link mời một lần thay mã+mật khẩu; token chưa bị tiêu thụ nếu
        // phòng đầy hoặc host chưa mở (kiểm tra ở dưới/trên).
        if (!/^\d{6}-[A-Za-z0-9]{10}$/.test(invite) || invite.slice(0, 6) !== code) {
          return fail("Link mời không hợp lệ. Hãy xin link mời mới.");
        }
        inviteRecord = await this.state.storage.get("invite:" + invite);
        if (!inviteRecord) {
          return fail("Link mời không hợp lệ hoặc không tồn tại. Hãy xin link mời mới.");
        }
        if (inviteRecord.used) {
          return fail("Link mời đã được dùng rồi. Hãy xin link mời mới.");
        }
        if (!inviteRecord.exp || inviteRecord.exp <= Date.now()) {
          return fail("Link mời đã hết hạn. Hãy xin link mời mới.");
        }
        via = "invite";
        inviteToken = invite;
        effectivePass = hostPass;
      } else {
        const failState = (await this.state.storage.get("fails")) || { n: 0, lockUntil: 0 };
        if (Date.now() < failState.lockUntil) {
          return fail("Nhập sai mật khẩu quá nhiều lần, mã này tạm khóa 5 phút. Hãy đổi mã mới trên máy được điều khiển.");
        }
        if (pass !== hostPass) {
          failState.n += 1;
          if (failState.n >= 8) { failState.lockUntil = Date.now() + 5 * 60 * 1000; failState.n = 0; }
          await this.state.storage.put("fails", failState);
          await this.recordHistory("wrong-pass", "direct");
          return fail("Sai mật khẩu.");
        }
        await this.state.storage.delete("fails");
      }
      if (viewers.length >= 8) {
        return fail("Phòng đã đủ 8 người xem, không vào thêm được nữa.");
      }
      if (inviteToken) {
        inviteRecord.used = true;
        inviteRecord.usedAt = Date.now();
        await this.state.storage.put("invite:" + inviteToken, inviteRecord);
      }
    } else {
      // host: nếu đang có host/viewer giữ pass khác thì mã đang bận.
      const existing = hosts[0] || viewers[0];
      if (existing && this.attachment(existing).pass !== pass) {
        await this.recordHistory("wrong-pass", "direct");
        return fail("Mã đang được máy khác dùng, hãy đổi mã khác.");
      }
      // Chỉ host mới bị thay thế khi kết nối lại; viewer mới KHÔNG đá viewer cũ.
      for (const old of hosts) {
        try {
          const a = this.attachment(old);
          a.replaced = true;
          old.serializeAttachment(a);
        } catch (e) {}
        try { old.close(4001, "replaced"); } catch (e) {}
      }
    }

    const seq = role === "viewer"
      ? viewers.reduce((mx, ws) => Math.max(mx, this.attachment(ws).seq || 0), 0) + 1
      : 0;
    this.state.acceptWebSocket(server, [role]);
    server.serializeAttachment({
      role: role, pass: effectivePass, code: code, via: via,
      seq: seq, joinedAt: Date.now(),
    });

    if (role === "viewer") {
      const n = this.sockets("viewer").length;
      if (via === "invite") {
        // Pass chỉ để viewer suy khóa mã hóa trong bộ nhớ, gửi trước mọi
        // tin từ host (peer báo host sau bước này).
        this.sendJson(server, { t: "invite-ok", code: code, pass: effectivePass });
        await this.recordHistory("invite-used", "invite", n);
      }
      await this.recordHistory("viewer-join", via, n);
      this.sendJson(server, { t: "peer", on: true, viewers: n, via: via });
      this.sendRoles();
      this.notifyHostPeer(true, via, n);
    } else {
      if (code) await this.state.storage.put("code", code);
      const vs = this.viewersSorted();
      await this.recordHistory("host-join", "direct", vs.length);
      if (vs.length > 0) {
        this.sendJson(server, {
          t: "peer", on: true, viewers: vs.length,
          via: this.attachment(vs[0]).via || "direct",
        });
        this.notifyViewersPeer(true);
        this.sendRoles();
      }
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
        this.sendJson(ws, { t: "pong" });
        return;
      }
      // invite/history: máy chủ chặn lại xử lý, không relay; chỉ host dùng được.
      if (m && (m.t === "invite" || m.t === "history")) {
        if (role !== "host") return;
        if (m.t === "history") {
          await this._histChain;
          const items = (await this.state.storage.get("history")) || [];
          this.sendJson(ws, { t: "history-result", items: items.slice().reverse() });
          return;
        }
        const code = a.code || (await this.state.storage.get("code")) || "";
        if (!/^\d{6}$/.test(code)) {
          this.sendJson(ws, { t: "err", m: "Máy chủ không xác định được mã phòng để tạo link mời." });
          return;
        }
        const chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
        let token = null;
        for (let attempt = 0; attempt < 10 && !token; attempt++) {
          const rnd = new Uint8Array(10);
          crypto.getRandomValues(rnd);
          let suffix = "";
          for (let i = 0; i < 10; i++) suffix += chars[rnd[i] % chars.length];
          const cand = code + "-" + suffix;
          if (!(await this.state.storage.get("invite:" + cand))) token = cand;
        }
        if (!token) {
          this.sendJson(ws, { t: "err", m: "Không tạo được link mời, hãy thử lại." });
          return;
        }
        const exp = Date.now() + 30 * 60 * 1000;
        await this.state.storage.put("invite:" + token,
          { exp: exp, used: false, createdAt: Date.now() });
        await this.recordHistory("invite-created", "invite");
        this.sendJson(ws, {
          t: "invite-link", token: token,
          url: "https://dieu-khien-xa.nguyenhailinh140101.workers.dev/#invite=" + token,
          exp: exp,
        });
        return;
      }
      if (message.length > 65536) return;
      // Ép chỉ-xem ở máy chủ: viewer không điều khiển chỉ gửi được
      // chat/ping2 (ping đã xử lý ở trên); chặn cả enc/enc-on vì máy chủ
      // không đọc được nội dung đã mã hóa.
      if (role === "viewer" && !this.isController(ws)) {
        if (!m || (m.t !== "chat" && m.t !== "ping2")) return;
      }
      const target = role === "viewer" ? "host" : "viewer";
      for (const peer of this.sockets(target)) {
        try { peer.send(message); } catch (e) {}
      }
      return;
    }

    // Binary relay: host phát tới mọi viewer; chỉ viewer điều khiển mới
    // gửi binary (chunk file/micro) lên host. Chặn >4MB, không lưu lại.
    if (role === "viewer" && !this.isController(ws)) return;
    const size = message.byteLength || message.length || 0;
    if (size > 4 * 1024 * 1024) return;
    const target = role === "viewer" ? "host" : "viewer";
    for (const peer of this.sockets(target)) {
      try { peer.send(message); } catch (e) {}
    }
  }

  async webSocketClose(ws, code, reason, wasClean) {
    if (this._closed.has(ws)) return;
    this._closed.add(ws);
    const a = this.attachment(ws);
    if (a.replaced) return;
    const role = a.role;
    if (role !== "host" && role !== "viewer") return;
    if (role === "viewer") {
      const remaining = this.viewersSorted(ws);
      await this.recordHistory("viewer-leave", a.via || "direct", remaining.length);
      if (remaining.length > 0) {
        // Còn người xem: thăng quyền cho người vào sớm nhất còn lại (qua
        // role), host vẫn peer on để không đặt lại mã hóa giữa phiên.
        this.sendRoles(ws);
        this.notifyHostPeer(true, a.via || "direct", remaining.length);
      } else {
        this.notifyHostPeer(false, a.via || "direct", 0);
      }
      return;
    }
    // host rời (không phải bị thay thế): báo mọi viewer.
    const remainingHosts = this.sockets("host").filter((s) => s !== ws);
    if (remainingHosts.length > 0) return;
    this.notifyViewersPeer(false);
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
    if (url.pathname === "/api/online" && request.method === "POST") {
      let body = {};
      try { body = await request.json(); } catch (e) {}
      const code = String(body.code || ""), pass = String(body.pass || "");
      if (!/^\d{6}$/.test(code) || !/^\d{4,8}$/.test(pass))
        return new Response(JSON.stringify({ online: false }), { headers: { "Content-Type": "application/json" } });
      const stub = env.RELAY_DO.get(env.RELAY_DO.idFromName(code));
      return stub.fetch("https://relay/online?online=1&pass=" + encodeURIComponent(pass));
    }
    if (url.pathname === "/tai-android") {
      return Response.redirect("https://raw.githubusercontent.com/emu2812/dieu-khien-xa/main/android/dist/dieu-khien-xa.apk", 302);
    }
    if (url.pathname === "/tai-windows-setup") {
      return Response.redirect("https://raw.githubusercontent.com/emu2812/dieu-khien-xa/main/windows/dist/Dieu-Khien-Xa-Setup.exe", 302);
    }
    if (url.pathname === "/tai-windows") {
      return Response.redirect("https://raw.githubusercontent.com/emu2812/dieu-khien-xa/main/windows/dist/dieu-khien-xa.exe", 302);
    }
    if (url.pathname === "/ws") {
      const role = url.searchParams.get("role");
      const code = url.searchParams.get("code") || "";
      const pass = url.searchParams.get("pass") || "";
      const invite = url.searchParams.get("invite") || "";
      // Viewer cầm link mời hợp lệ (đúng dạng và khớp code) thì không bắt
      // buộc pass; tính hợp lệ thật của token do Durable Object kiểm tra.
      const inviteOk = role === "viewer" &&
        /^\d{6}-[A-Za-z0-9]{10}$/.test(invite) && invite.slice(0, 6) === code;
      if ((role !== "host" && role !== "viewer") ||
          !/^\d{6}$/.test(code) || (!inviteOk && !/^\d{4,8}$/.test(pass))) {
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
