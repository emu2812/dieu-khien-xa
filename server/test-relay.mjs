// Test cục bộ logic relay của RelayRoom bằng mock Durable Object state.
// Chạy: node test-relay.mjs
import { RelayRoom } from "./worker.mjs";
import worker from "./worker.mjs";

// Node không cho Response status 101 như Cloudflare, mock lại.
const RealResponse = globalThis.Response;
globalThis.Response = class extends RealResponse {
  constructor(body, init) {
    if (init && init.status === 101) { super(null, { status: 200 }); this.cfStatus = 101; }
    else super(body, init);
  }
};
let pairQueue = [];
class MockSocket {
  constructor() { this.sent = []; this.closed = null; this.attachment = null; this.tags = []; }
  send(m) { this.sent.push(m); }
  close(code, reason) { this.closed = { code, reason }; }
  serializeAttachment(a) { this.attachment = a; }
  deserializeAttachment() { return this.attachment; }
}
globalThis.WebSocketPair = class {
  constructor() {
    this[0] = new MockSocket();
    this[1] = new MockSocket();
    pairQueue.push(this);
  }
};

function makeRoom() {
  const sockets = [];
  const store = new Map();
  const state = {
    storage: {
      async get(k) { return store.get(k); },
      async put(k, v) { store.set(k, v); },
      async delete(k) { store.delete(k); },
    },
    acceptWebSocket(ws, tags) { ws.tags = tags || []; sockets.push(ws); },
    getWebSockets(tag) {
      return sockets.filter((s) => !s.closed && (!tag || s.tags.includes(tag)));
    },
  };
  return { room: new RelayRoom(state, {}), sockets, state, store };
}
async function connect(room, role, pass, extra) {
  const before = pairQueue.length;
  const q = "role=" + role + "&code=123456" +
    (pass !== null && pass !== undefined ? "&pass=" + pass : "") + (extra || "");
  const res = await room.fetch(new Request(
    "https://x/ws?" + q, { headers: { Upgrade: "websocket" } }));
  const pair = pairQueue[before];
  return { res, server: pair[1] };
}
const connectInvite = (room, token) =>
  connect(room, "viewer", null, "&invite=" + encodeURIComponent(token));
async function leave(room, conn) {
  conn.server.closed = { code: 1000 };
  await room.webSocketClose(conn.server, 1000, "", true);
}
let fails = 0;
function check(name, cond) {
  console.log((cond ? "ĐẠT  " : "HỎNG ") + name);
  if (!cond) fails++;
}
const msgs = (ws) => ws.sent
  .filter((m) => typeof m === "string")
  .map((m) => { try { return JSON.parse(m); } catch (e) { return null; } })
  .filter(Boolean);
const findMsg = (ws, t) => msgs(ws).filter((j) => j.t === t);
const lastMsg = (ws, t) => { const a = findMsg(ws, t); return a[a.length - 1]; };
const has = (ws, t, on) => msgs(ws).some((j) => j.t === t && (on === undefined || j.on === on));

// 1. Viewer vào trước host -> err + đóng
{
  const { room } = makeRoom();
  const v = await connect(room, "viewer", "1234");
  check("viewer chưa có host bị err", has(v.server, "err") && !!v.server.closed);
}
// 2. Host đăng ký, viewer sai pass -> err; đúng pass -> peer on hai phía + role điều khiển
{
  const { room } = makeRoom();
  const h = await connect(room, "host", "1234");
  const bad = await connect(room, "viewer", "9999");
  check("viewer sai pass bị err", has(bad.server, "err") && !!bad.server.closed);
  const v = await connect(room, "viewer", "1234");
  check("viewer đúng pass nhận peer on", has(v.server, "peer", true));
  const hp = lastMsg(h.server, "peer");
  check("host nhận peer on kèm viewers=1 via=direct",
    hp && hp.on === true && hp.viewers === 1 && hp.via === "direct");
  const vr = lastMsg(v.server, "role");
  check("viewer đầu nhận role control=true viewers=1",
    vr && vr.control === true && vr.viewers === 1);

  // 3. Relay binary host->viewer, text viewer->host, info host->viewer, ping->pong
  const frame = new Uint8Array([0xff, 0xd8, 1, 2]);
  await room.webSocketMessage(h.server, frame.buffer);
  check("binary host->viewer", v.server.sent.includes(frame.buffer));
  await room.webSocketMessage(v.server, JSON.stringify({ t: "tap", x: 0.5, y: 0.5 }));
  check("text viewer->host", h.server.sent.some((m) => typeof m === "string" && m.includes('"tap"')));
  await room.webSocketMessage(h.server, JSON.stringify({ t: "info", w: 1080, h: 2400, name: "Pixel", kind: "phone" }));
  check("info host->viewer", v.server.sent.some((m) => typeof m === "string" && m.includes('"info"')));
  await room.webSocketMessage(v.server, JSON.stringify({ t: "ping" }));
  check("ping->pong", has(v.server, "pong"));
  // v2: binary relay cả hai chiều (chunk file viewer->host, âm thanh host->viewer)
  const vChunk = new Uint8Array(9 + 5);
  vChunk[0] = 0x02; vChunk.set([65,66,67,68,69,70,71,72], 1); vChunk.set([9,8,7,6,5], 9);
  await room.webSocketMessage(v.server, vChunk.buffer);
  check("binary viewer->host (chunk file)", h.server.sent.includes(vChunk.buffer));
  const aChunk = new Uint8Array([0x03, 1, 0, 255, 127]);
  await room.webSocketMessage(h.server, aChunk.buffer);
  check("binary host->viewer (âm thanh)", v.server.sent.includes(aChunk.buffer));
  // Chunk file lớn 256KB hai chiều nguyên vẹn từng byte
  const big = new Uint8Array(9 + 256 * 1024);
  big[0] = 0x02;
  for (let i = 1; i < big.length; i++) big[i] = i % 251;
  await room.webSocketMessage(v.server, big.buffer);
  const gotBig = h.server.sent[h.server.sent.length - 1];
  check("chunk file 256KB viewer->host nguyên vẹn",
    gotBig === big.buffer && new Uint8Array(gotBig)[big.length - 1] === big[big.length - 1]);
  await room.webSocketMessage(h.server, big.buffer);
  check("chunk file 256KB host->viewer nguyên vẹn",
    v.server.sent[v.server.sent.length - 1] === big.buffer);
  // Chặn message >4MB cả hai chiều; đúng 4MB vẫn qua
  const over = new Uint8Array(4 * 1024 * 1024 + 1);
  const hBefore = h.server.sent.length, vBefore = v.server.sent.length;
  await room.webSocketMessage(v.server, over.buffer);
  await room.webSocketMessage(h.server, over.buffer);
  check("binary >4MB bị chặn cả hai chiều",
    h.server.sent.length === hBefore && v.server.sent.length === vBefore);
  const exact = new Uint8Array(4 * 1024 * 1024);
  await room.webSocketMessage(v.server, exact.buffer);
  check("binary đúng 4MB vẫn qua", h.server.sent.includes(exact.buffer));
  // Text file-begin/file-end/file-done/audio relay hai chiều
  await room.webSocketMessage(v.server, JSON.stringify({ t: "file-begin", id: "ABCDEFGH", name: "a.bin", size: 3 }));
  await room.webSocketMessage(h.server, JSON.stringify({ t: "file-done", id: "ABCDEFGH", ok: true }));
  await room.webSocketMessage(v.server, JSON.stringify({ t: "audio", on: true }));
  check("text file/audio relay hai chiều",
    h.server.sent.some((m) => typeof m === "string" && m.includes('"file-begin"')) &&
    v.server.sent.some((m) => typeof m === "string" && m.includes('"file-done"')) &&
    h.server.sent.some((m) => typeof m === "string" && m.includes('"audio"')));

  // 4. v9: viewer thứ hai cùng phòng, chỉ xem, KHÔNG đá viewer đầu
  const v2 = await connect(room, "viewer", "1234");
  check("viewer thứ hai vào được, viewer đầu không bị đóng", !v.server.closed && !v2.server.closed);
  const v2r = lastMsg(v2.server, "role");
  check("viewer thứ hai role control=false viewers=2",
    v2r && v2r.control === false && v2r.viewers === 2);
  const vr2 = lastMsg(v.server, "role");
  check("viewer đầu nhận role cập nhật control=true viewers=2",
    vr2 && vr2.control === true && vr2.viewers === 2);
  const hp2 = lastMsg(h.server, "peer");
  check("host nhận peer on viewers=2, không peer off",
    hp2 && hp2.on === true && hp2.viewers === 2 && !has(h.server, "peer", false));

  // 5. v9: máy chủ ép chỉ-xem — chặn điều khiển/binary/enc, cho chat/ping2/ping
  const hLen = h.server.sent.length;
  for (const obj of [
    { t: "tap", x: 0.5, y: 0.5 }, { t: "key", k: "Enter" }, { t: "text", s: "x" },
    { t: "btn", b: "back" }, { t: "file-begin", id: "ABCDEFGH", name: "a", size: 1 },
    { t: "mic", on: true }, { t: "audio", on: true }, { t: "quality", q: "sharp" },
    { t: "screen", i: 1 }, { t: "ls", path: "" }, { t: "getfile", path: "a" },
    { t: "clip", s: "x" }, { t: "sys", a: "lock" }, { t: "viewonly", on: true },
    { t: "enc", d: "AAAA" }, { t: "enc-on" }, { t: "invite" }, { t: "history" },
  ]) await room.webSocketMessage(v2.server, JSON.stringify(obj));
  await room.webSocketMessage(v2.server, "không phải json");
  const micChunk = new Uint8Array([0x04, 1, 2, 3]);
  await room.webSocketMessage(v2.server, micChunk.buffer);
  const fileChunk2 = new Uint8Array(9 + 3); fileChunk2[0] = 0x02;
  await room.webSocketMessage(v2.server, fileChunk2.buffer);
  const encBin = new Uint8Array([0xEE, 1, 2, 3]);
  await room.webSocketMessage(v2.server, encBin.buffer);
  check("chỉ-xem bị chặn điều khiển/file/micro/enc/binary lên host",
    h.server.sent.length === hLen);
  check("chỉ-xem không nhận invite-link/history-result",
    !has(v2.server, "invite-link") && !has(v2.server, "history-result"));
  await room.webSocketMessage(v2.server, JSON.stringify({ t: "chat", s: "xin chào" }));
  await room.webSocketMessage(v2.server, JSON.stringify({ t: "ping2", ts: 42 }));
  await room.webSocketMessage(v2.server, JSON.stringify({ t: "ping" }));
  check("chỉ-xem gửi được chat + ping2 tới host, ping được pong",
    h.server.sent.some((m) => typeof m === "string" && m.includes('"chat"')) &&
    h.server.sent.some((m) => typeof m === "string" && m.includes('"ping2"')) &&
    has(v2.server, "pong"));
  // Host phát hình/chat tới mọi viewer
  const frame2 = new Uint8Array([0x01, 0xff, 0xd8]);
  await room.webSocketMessage(h.server, frame2.buffer);
  await room.webSocketMessage(h.server, JSON.stringify({ t: "chat", s: "host nói" }));
  check("hình + chat của host tới cả hai viewer",
    v.server.sent.includes(frame2.buffer) && v2.server.sent.includes(frame2.buffer) &&
    has(v.server, "chat") && has(v2.server, "chat"));

  // 6. Người điều khiển rời -> thăng quyền viewer còn lại, host vẫn peer on
  await leave(room, v);
  const v2r2 = lastMsg(v2.server, "role");
  check("thăng quyền: viewer còn lại role control=true viewers=1",
    v2r2 && v2r2.control === true && v2r2.viewers === 1);
  const hp3 = lastMsg(h.server, "peer");
  check("còn viewer thì host peer on viewers=1, chưa peer off",
    hp3 && hp3.on === true && hp3.viewers === 1 && !has(h.server, "peer", false));
  await room.webSocketMessage(v2.server, JSON.stringify({ t: "tap", x: 0.1, y: 0.1 }));
  check("sau thăng quyền điều khiển được", h.server.sent.some(
    (m) => typeof m === "string" && m.includes('"tap"') && m.includes("0.1")));

  // 7. Host kết nối lại cùng pass thay host cũ; khác pass bị err
  const hBad = await connect(room, "host", "5555");
  check("host khác pass khi mã đang dùng bị err", has(hBad.server, "err"));
  const h2 = await connect(room, "host", "1234");
  check("host cũ bị đóng replaced", h.server.closed && h.server.closed.code === 4001);
  await room.webSocketClose(h.server, 4001, "replaced", true);
  check("thay host không báo peer off cho viewer", !has(v2.server, "peer", false));
  const h2p = lastMsg(h2.server, "peer");
  check("host mới nhận peer on viewers=1", h2p && h2p.on === true && h2p.viewers === 1);

  // 8. Viewer cuối rời -> host peer off; host rời nốt -> pass sạch
  await leave(room, v2);
  const hp4 = lastMsg(h2.server, "peer");
  check("viewer cuối rời, host nhận peer off viewers=0",
    hp4 && hp4.on === false && hp4.viewers === 0);
  await leave(room, h2);
  const h3 = await connect(room, "host", "7777");
  check("cả hai rời, pass mới đăng ký được", !h3.server.closed);
}

// 9. Khóa thử sai: sai 8 lần -> khóa 5 phút, nhập đúng cũng bị err
{
  const { room } = makeRoom();
  await connect(room, "host", "1234");
  for (let i = 0; i < 8; i++) await connect(room, "viewer", "9999");
  const locked = await connect(room, "viewer", "1234");
  check("sai 8 lần bị khóa, đúng pass cũng err",
    has(locked.server, "err") && !!locked.server.closed &&
    locked.server.sent.some((m) => typeof m === "string" && m.includes("khóa")));
}

// 10. Tối đa 8 viewer; người thứ 9 bị err; thăng quyền theo thứ tự vào
{
  const { room } = makeRoom();
  const h = await connect(room, "host", "1234");
  const vs = [];
  for (let i = 0; i < 8; i++) vs.push(await connect(room, "viewer", "1234"));
  check("8 viewer cùng phòng vào được", vs.every((x) => !x.server.closed));
  const ninth = await connect(room, "viewer", "1234");
  check("viewer thứ 9 bị err đủ 8 người",
    has(ninth.server, "err") && !!ninth.server.closed &&
    ninth.server.sent.some((m) => typeof m === "string" && m.includes("8")));
  const r8 = lastMsg(vs[7].server, "role");
  check("viewer thứ 8 role control=false viewers=8",
    r8 && r8.control === false && r8.viewers === 8);
  await leave(room, vs[0]);
  const rSecond = lastMsg(vs[1].server, "role");
  check("người điều khiển rời, viewer vào thứ hai được thăng quyền viewers=7",
    rSecond && rSecond.control === true && rSecond.viewers === 7);
  check("còn 7 viewer, host chưa nhận peer off", !has(h.server, "peer", false));
  for (let i = 1; i < 7; i++) await leave(room, vs[i]);
  check("còn 1 viewer, host vẫn chưa peer off", !has(h.server, "peer", false));
  await leave(room, vs[7]);
  check("viewer cuối rời mới báo peer off cho host", has(h.server, "peer", false));
}

// 11. Link mời một lần: cấp, dùng không cần pass, dùng lại/sai/hết hạn bị err
{
  const { room, store } = makeRoom();
  const h = await connect(room, "host", "1234");
  const vDirect = await connect(room, "viewer", "1234");
  await room.webSocketMessage(h.server, JSON.stringify({ t: "invite" }));
  const link = lastMsg(h.server, "invite-link");
  check("host nhận invite-link token đúng dạng code-10kýtự",
    !!link && /^123456-[A-Za-z0-9]{10}$/.test(link.token));
  check("invite-link url + exp ~30 phút",
    link.url === "https://dieu-khien-xa.nguyenhailinh140101.workers.dev/#invite=" + link.token &&
    Math.abs(link.exp - (Date.now() + 30 * 60 * 1000)) < 10000);
  check("invite không relay sang viewer", !has(vDirect.server, "invite"));
  const vInv = await connectInvite(room, link.token);
  const ok = lastMsg(vInv.server, "invite-ok");
  check("viewer link mời vào không cần pass, nhận invite-ok kèm code+pass",
    !vInv.server.closed && ok && ok.code === "123456" && ok.pass === "1234");
  const invRole = lastMsg(vInv.server, "role");
  check("viewer link mời vào sau là chỉ xem viewers=2",
    invRole && invRole.control === false && invRole.viewers === 2);
  const hpInv = lastMsg(h.server, "peer");
  check("host nhận peer via=invite viewers=2",
    hpInv && hpInv.on === true && hpInv.via === "invite" && hpInv.viewers === 2);
  const reuse = await connectInvite(room, link.token);
  check("dùng lại link mời bị err đã dùng",
    has(reuse.server, "err") && !!reuse.server.closed &&
    reuse.server.sent.some((m) => typeof m === "string" && m.includes("đã được dùng")));
  const wrong = await connectInvite(room, "123456-ABCDEFGHIJ");
  check("token sai bị err không hợp lệ",
    has(wrong.server, "err") && !!wrong.server.closed &&
    wrong.server.sent.some((m) => typeof m === "string" && m.includes("không hợp lệ")));
  const wrongCode = await connectInvite(room, "654321-ABCDEFGHIJ");
  check("token lệch code bị err", has(wrongCode.server, "err") && !!wrongCode.server.closed);
  // Hết hạn: cấp link mới rồi lùi hạn trong storage
  await room.webSocketMessage(h.server, JSON.stringify({ t: "invite" }));
  const link2 = lastMsg(h.server, "invite-link");
  const rec = store.get("invite:" + link2.token);
  rec.exp = Date.now() - 1000;
  const expired = await connectInvite(room, link2.token);
  check("link mời hết hạn bị err rõ",
    has(expired.server, "err") && !!expired.server.closed &&
    expired.server.sent.some((m) => typeof m === "string" && m.includes("hết hạn")));
  // Host rời: link chưa dùng không bị tiêu thụ, host vào lại dùng tiếp được
  await room.webSocketMessage(h.server, JSON.stringify({ t: "invite" }));
  const link3 = lastMsg(h.server, "invite-link");
  await leave(room, h);
  check("host rời, mọi viewer nhận peer off",
    has(vDirect.server, "peer", false) && has(vInv.server, "peer", false));
  const noHost = await connectInvite(room, link3.token);
  check("host chưa mở, link mời bị err nhưng chưa tiêu thụ",
    has(noHost.server, "err") && store.get("invite:" + link3.token).used === false);
  await leave(room, vDirect);
  await leave(room, vInv);
  const h2 = await connect(room, "host", "1234");
  const vInv2 = await connectInvite(room, link3.token);
  const ok2 = lastMsg(vInv2.server, "invite-ok");
  const role2 = lastMsg(vInv2.server, "role");
  check("host vào lại, link mời cũ chưa dùng vẫn vào được và điều khiển",
    !vInv2.server.closed && !!ok2 && role2 && role2.control === true);
}

// 12. Lịch sử: chỉ host xem, mới nhất trước, đủ loại sự kiện, không lưu pass/IP
{
  const { room } = makeRoom();
  const h = await connect(room, "host", "1234");
  await connect(room, "viewer", "9999");                    // wrong-pass
  const v = await connect(room, "viewer", "1234");          // viewer-join direct
  await room.webSocketMessage(h.server, JSON.stringify({ t: "invite" }));
  const link = lastMsg(h.server, "invite-link");            // invite-created
  const vInv = await connectInvite(room, link.token);       // invite-used + viewer-join
  await leave(room, vInv);                                  // viewer-leave invite
  // Viewer (kể cả người điều khiển) xin lịch sử: bị chặn, host không nhận
  const hLen = h.server.sent.length;
  await room.webSocketMessage(v.server, JSON.stringify({ t: "history" }));
  check("viewer xin history bị chặn, không relay, không nhận kết quả",
    h.server.sent.length === hLen && !has(v.server, "history-result"));
  await room.webSocketMessage(h.server, JSON.stringify({ t: "history" }));
  const hist = lastMsg(h.server, "history-result");
  check("host nhận history-result", !!hist && Array.isArray(hist.items));
  const evs = hist.items.map((i) => i.ev);
  check("lịch sử mới nhất trước, đủ sự kiện",
    evs[0] === "viewer-leave" &&
    ["host-join", "wrong-pass", "viewer-join", "invite-created", "invite-used", "viewer-leave"]
      .every((e) => evs.includes(e)));
  check("sự kiện viewer-join qua invite ghi via=invite, leave ghi viewers còn lại",
    hist.items.some((i) => i.ev === "viewer-join" && i.via === "invite" && i.viewers === 2) &&
    hist.items[0].via === "invite" && hist.items[0].viewers === 1);
  check("lịch sử không chứa pass/IP",
    !JSON.stringify(hist.items).includes('"pass"') &&
    !JSON.stringify(hist.items).includes("1234") &&
    hist.items.every((i) => typeof i.ts === "number"));
  check("history không relay sang viewer", !has(v.server, "history-result"));
}
// Lịch sử tối đa 50 sự kiện
{
  const { room } = makeRoom();
  let h = await connect(room, "host", "1234");
  for (let i = 0; i < 55; i++) h = await connect(room, "host", "1234");
  await room.webSocketMessage(h.server, JSON.stringify({ t: "history" }));
  const hist = lastMsg(h.server, "history-result");
  check("lịch sử giữ tối đa 50 sự kiện", !!hist && hist.items.length === 50);
}

// 13. Validation ở export default fetch: viewer có invite hợp lệ không cần pass
{
  const seen = [];
  const env = { RELAY_DO: {
    idFromName: (code) => code,
    get: () => ({ fetch: async (req) => { seen.push(req.url); return new Response("ok"); } }),
  } };
  const up = { headers: { Upgrade: "websocket" } };
  let r = await worker.fetch(new Request(
    "https://x/ws?role=viewer&code=123456&invite=123456-ABCDEFGHIJ", up), env);
  check("fetch: viewer invite hợp lệ không pass qua được validation",
    r.status === 200 && seen.length === 1);
  r = await worker.fetch(new Request(
    "https://x/ws?role=viewer&code=123456&invite=123456-abc", up), env);
  check("fetch: invite sai dạng, không pass bị 400", r.status === 400 && seen.length === 1);
  r = await worker.fetch(new Request(
    "https://x/ws?role=viewer&code=123456&invite=654321-ABCDEFGHIJ", up), env);
  check("fetch: invite lệch code, không pass bị 400", r.status === 400 && seen.length === 1);
  r = await worker.fetch(new Request(
    "https://x/ws?role=viewer&code=123456", up), env);
  check("fetch: viewer không pass không invite bị 400", r.status === 400 && seen.length === 1);
  r = await worker.fetch(new Request(
    "https://x/ws?role=host&code=123456&invite=123456-ABCDEFGHIJ", up), env);
  check("fetch: host dùng invite thay pass bị 400", r.status === 400 && seen.length === 1);
  r = await worker.fetch(new Request(
    "https://x/ws?role=viewer&code=123456&pass=1234", up), env);
  check("fetch: viewer code+pass như cũ vẫn qua", r.status === 200 && seen.length === 2);
}

console.log(fails === 0 ? "\nTất cả đạt." : "\n" + fails + " mục hỏng.");
process.exit(fails ? 1 : 0);
