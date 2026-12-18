// Test cục bộ logic relay của RelayRoom bằng mock Durable Object state.
// Chạy: node test-relay.mjs
import { RelayRoom } from "./worker.mjs";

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
  return { room: new RelayRoom(state, {}), sockets, state };
}
async function connect(room, role, pass) {
  const before = pairQueue.length;
  const res = await room.fetch(new Request(
    "https://x/ws?role=" + role + "&code=123456&pass=" + pass,
    { headers: { Upgrade: "websocket" } }));
  const pair = pairQueue[before];
  return { res, server: pair[1] };
}
let fails = 0;
function check(name, cond) {
  console.log((cond ? "ĐẠT  " : "HỎNG ") + name);
  if (!cond) fails++;
}
const has = (ws, t, on) => ws.sent.some((m) => {
  try { const j = JSON.parse(m); return j.t === t && (on === undefined || j.on === on); }
  catch (e) { return false; }
});

// 1. Viewer vào trước host -> err + đóng
{
  const { room } = makeRoom();
  const v = await connect(room, "viewer", "1234");
  check("viewer chưa có host bị err", has(v.server, "err") && !!v.server.closed);
}
// 2. Host đăng ký, viewer sai pass -> err; đúng pass -> peer on hai phía
{
  const { room } = makeRoom();
  const h = await connect(room, "host", "1234");
  const bad = await connect(room, "viewer", "9999");
  check("viewer sai pass bị err", has(bad.server, "err") && !!bad.server.closed);
  const v = await connect(room, "viewer", "1234");
  check("viewer đúng pass nhận peer on", has(v.server, "peer", true));
  check("host nhận peer on", has(h.server, "peer", true));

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

  // 4. Viewer mới thay viewer cũ, host không nhận peer off giả
  const v2 = await connect(room, "viewer", "1234");
  check("viewer cũ bị đóng replaced", v.server.closed && v.server.closed.code === 4001);
  await room.webSocketClose(v.server, 4001, "replaced", true);
  check("không báo peer off khi thay viewer", !has(h.server, "peer", false));
  check("viewer mới nhận peer on", has(v2.server, "peer", true));

  // 5. Host kết nối lại cùng pass thay host cũ; khác pass bị err
  const hBad = await connect(room, "host", "5555");
  check("host khác pass khi mã đang dùng bị err", has(hBad.server, "err"));
  const h2 = await connect(room, "host", "1234");
  check("host cũ bị đóng replaced", h.server.closed && h.server.closed.code === 4001);
  check("host mới nhận peer on", has(h2.server, "peer", true));

  // 6. Viewer rời -> host nhận peer off; host rời nốt -> pass sạch, host mới pass khác vào được
  v2.server.closed = { code: 1000 };
  await room.webSocketClose(v2.server, 1000, "", true);
  check("viewer rời, host nhận peer off", has(h2.server, "peer", false));
  h2.server.closed = { code: 1000 };
  await room.webSocketClose(h2.server, 1000, "", true);
  const h3 = await connect(room, "host", "7777");
  check("cả hai rời, pass mới đăng ký được", !h3.server.closed);
}

// 7. Khóa thử sai: sai 8 lần -> khóa 5 phút, nhập đúng cũng bị err
{
  const { room } = makeRoom();
  await connect(room, "host", "1234");
  for (let i = 0; i < 8; i++) await connect(room, "viewer", "9999");
  const locked = await connect(room, "viewer", "1234");
  check("sai 8 lần bị khóa, đúng pass cũng err",
    has(locked.server, "err") && !!locked.server.closed &&
    locked.server.sent.some((m) => typeof m === "string" && m.includes("khóa")));
}

console.log(fails === 0 ? "\nTất cả đạt." : "\n" + fails + " mục hỏng.");
process.exit(fails ? 1 : 0);
