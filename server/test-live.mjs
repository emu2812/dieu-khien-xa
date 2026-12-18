// Test thật trên relay sống: host+viewer giả lập, ô lưới, online, file, khóa mật khẩu
const BASE = "wss://dieu-khien-xa.nguyenhailinh140101.workers.dev/ws";
const code = String(100000 + Math.floor(Math.random() * 900000));
const pass = "1234";
let fails = 0;
const ok = (name, cond) => { console.log((cond ? "ĐẠT " : "HỎNG ") + name); if (!cond) fails++; };
const wait = ms => new Promise(r => setTimeout(r, ms));
function client(role, p) {
  return new Promise((res, rej) => {
    const ws = new WebSocket(`${BASE}?role=${role}&code=${code}&pass=${p || pass}`);
    ws.binaryType = "arraybuffer";
    ws.msgs = []; ws.bins = [];
    ws.onmessage = e => { if (typeof e.data === "string") ws.msgs.push(JSON.parse(e.data)); else ws.bins.push(new Uint8Array(e.data)); };
    ws.onopen = () => res(ws);
    ws.onerror = rej;
    setTimeout(() => rej(new Error("timeout " + role)), 10000);
  });
}
const host = await client("host");
await wait(500);
let r = await fetch("https://dieu-khien-xa.nguyenhailinh140101.workers.dev/api/online", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ code, pass }) });
ok("online đúng mật khẩu", (await r.json()).online === true);
r = await fetch("https://dieu-khien-xa.nguyenhailinh140101.workers.dev/api/online", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ code, pass: "9999" }) });
ok("online sai mật khẩu = false", (await r.json()).online === false);
const viewer = await client("viewer");
await wait(800);
ok("host thấy peer", host.msgs.some(m => m.t === "peer" && m.on));
ok("viewer có vai trò điều khiển", viewer.msgs.some(m => m.t === "role" && m.control));
// khung đầy đủ + ô lưới
host.send(new Uint8Array([0x01, 0xff, 0xd8, 0xff, 0xd9]));
const tile = new Uint8Array(17 + 4);
tile[0] = 0x05; tile[1] = 4; tile[2] = 4;
const dv = new DataView(tile.buffer);
dv.setUint16(3, 5, true); dv.setUint16(5, 320, true); dv.setUint16(7, 180, true);
dv.setUint16(9, 320, true); dv.setUint16(11, 180, true);
dv.setUint16(13, 1280, true); dv.setUint16(15, 720, true);
tile.set([0xff, 0xd8, 0xff, 0xd9], 17);
host.send(tile);
await wait(800);
ok("viewer nhận khung đầy đủ", viewer.bins.some(b => b[0] === 0x01));
const gotTile = viewer.bins.find(b => b[0] === 0x05);
ok("viewer nhận ô lưới nguyên vẹn 17 byte đầu", !!gotTile && gotTile.length === 21 && new DataView(gotTile.buffer).getUint16(13, true) === 1280);
// điều khiển viewer -> host
viewer.send(JSON.stringify({ t: "tap", x: 0.5, y: 0.5 }));
viewer.send(JSON.stringify({ t: "text", s: "tiếng Việt" }));
await wait(600);
ok("host nhận tap", host.msgs.some(m => m.t === "tap"));
ok("host nhận chữ tiếng Việt", host.msgs.some(m => m.t === "text" && m.s === "tiếng Việt"));
// file viewer -> host
const chunk = new Uint8Array(1 + 8 + 1000); chunk[0] = 0x02;
chunk.set(new TextEncoder().encode("testfile"), 1);
viewer.send(JSON.stringify({ t: "file-begin", id: "testfile", name: "a.txt", size: 1000 }));
viewer.send(chunk);
viewer.send(JSON.stringify({ t: "file-end", id: "testfile" }));
await wait(800);
ok("host nhận file-begin/chunk/end", host.msgs.some(m => m.t === "file-begin") && host.bins.some(b => b[0] === 0x02 && b.length === 1009));
// người xem thứ hai chỉ xem
const v2 = await client("viewer");
await wait(600);
ok("người xem 2 là chỉ xem", v2.msgs.some(m => m.t === "role" && !m.control));
const before = host.msgs.filter(m => m.t === "tap").length;
v2.send(JSON.stringify({ t: "tap", x: 0.1, y: 0.1 }));
await wait(600);
ok("chỉ xem không điều khiển được", host.msgs.filter(m => m.t === "tap").length === before);
viewer.close(); v2.close(); host.close();
await wait(500);
console.log(fails === 0 ? "TẤT CẢ ĐẠT" : fails + " MỤC HỎNG");
process.exit(fails ? 1 : 0);
