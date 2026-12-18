# Điều Khiển Xa — giao thức chung (mọi thành phần phải theo đúng)

App điều khiển từ xa hai chiều kiểu UltraViewer: điện thoại Android ↔ máy tính Windows.
Máy chủ trung chuyển: Cloudflare Worker + Durable Object, tại
https://dieu-khien-xa.nguyenhailinh140101.workers.dev

## Kết nối
WebSocket: wss://dieu-khien-xa.nguyenhailinh140101.workers.dev/ws?role=host|viewer&code=NNNNNN&pass=NNNN
- code: 6 chữ số do máy chủ (host) tự sinh ngẫu nhiên, pass: 4 chữ số do host tự sinh.
- Host kết nối trước để đăng ký code+pass. Viewer kết nối sau với cùng code+pass.
- Sai pass hoặc code không tồn tại: server gửi {"t":"err","m":"..."} rồi đóng.
- Host kết nối lại cùng code+pass: thay thế kết nối host cũ.
- Một code chỉ một viewer tại một thời điểm; viewer mới thay viewer cũ.
- Server báo hai phía: {"t":"peer","on":true|false} khi phía kia vào/ra.
- Ping/pong: client gửi text {"t":"ping"} mỗi 20 giây, server trả {"t":"pong"}.

## Luồng hình (host -> viewer)
- Binary message = 1 khung JPEG hoàn chỉnh. Tối đa ~10-15 fps, nén chất lượng ~55-70,
  chiều rộng tối đa 1280 (điện thoại) / 1600 (máy tính), giữ tỉ lệ.
- Ngay khi viewer vào, host gửi text {"t":"info","w":<rộng thật>,"h":<cao thật>,"name":"<tên máy>","kind":"phone|pc"}

## Điều khiển (viewer -> host), text JSON, tọa độ chuẩn hóa 0..1 theo màn hình host
- {"t":"tap","x":0.5,"y":0.5}                      chạm/click trái tại điểm
- {"t":"swipe","x1":..,"y1":..,"x2":..,"y2":..,"ms":300}  vuốt/kéo
- {"t":"down","x":..,"y":..} {"t":"move","x":..,"y":..} {"t":"up","x":..,"y":..}  giữ-kéo-thả (chuột PC / chạm giữ điện thoại)
- {"t":"btn","b":"back|home|recents|right|middle|scrollup|scrolldown"}  nút hệ thống / chuột phải / giữa / cuộn
- {"t":"key","k":"Enter|Backspace|Tab|Escape|ArrowUp|ArrowDown|ArrowLeft|ArrowRight|Delete|Home|End|PageUp|PageDown|F1..F12|ctrl+c|ctrl+v|ctrl+a|alt+Tab|win"}  phím đặc biệt (PC)
- {"t":"text","s":"chuỗi gõ"}                      gõ văn bản (PC: gõ từng ký tự; điện thoại: chèn vào ô đang focus)

## Bảo mật tối thiểu
- Chỉ relay trong cùng code; không lưu khung hình; pass không ghi log.
- Host tự sinh code+pass mới mỗi lần mở chế độ chờ kết nối (cho phép đổi thủ công).

## Bổ sung v2: truyền file + âm thanh (18/12/2026)
Mọi binary message có byte đầu phân loại:
- 0x01 + JPEG (khung hình, host -> viewer)
- 0x02 + 8 byte ASCII mã truyền file + dữ liệu chunk (tối đa 256KB/chunk, hai chiều)
- 0x03 + PCM16LE mono 16000Hz (âm thanh máy host -> viewer, chunk ~100ms)
Text bổ sung:
- {"t":"file-begin","id":"8kýtự","name":"tên file","size":123} trước khi gửi chunk
- {"t":"file-end","id":"..."} sau chunk cuối; phía nhận lưu file và trả {"t":"file-done","id":"...","ok":true}
- {"t":"file-cancel","id":"..."} hủy truyền
- {"t":"audio","on":true|false} viewer yêu cầu bật/tắt âm thanh từ host
- info của host thêm "audio":true nếu phát được âm thanh
Server relay binary cả hai chiều, chặn message >4MB.

## Bổ sung v3: mã cố định (18/12/2026)
- Host có thể đặt mã cố định 6 số + mật khẩu cố định 4-8 số, lưu trên máy, dùng lại mọi lần mở (thay mã ngẫu nhiên).
- Server chấp nhận pass 4-8 chữ số. Khóa thử sai vẫn áp dụng.
- Windows: lưu cấu hình cạnh exe, tùy chọn tự chạy khi đăng nhập Windows.
- Android: lưu trong app; lưu ý Android bắt buộc xác nhận chia sẻ màn hình mỗi lần bắt đầu, không tự phát màn hình sau khởi động lại được.
- Trang web: nhớ mã+mật khẩu đã nhập lần trước trên trình duyệt đó.

## Bổ sung v4: chạy nền (18/12/2026)
- Android host: foreground service thường trực + thông báo hiện mã kết nối, giữ kết nối khi đóng app/tắt màn hình, tự kết nối lại, xin miễn tối ưu pin; khởi động lại điện thoại thì thông báo nhắc mở app xác nhận chia sẻ màn hình (Android bắt buộc).
- Windows: chạy ẩn ở khay hệ thống (system tray), menu chuột phải: xem mã, đổi mã cố định, bật/tắt tự chạy, thoát; tự chạy khi đăng nhập ở chế độ ẩn; vẫn giữ chế độ console khi mở kèm tham số.

## Bổ sung v5: đồng bộ phiên bản + nút cập nhật (18/12/2026)
- Máy chủ có GET /api/version trả phiên bản mới nhất Android/Windows + link tải, lấy từ version.json trong kho mã (đồng bộ mỗi lần phát hành).
- Trang web hiện phiên bản mới nhất + nút tải bản mới cho điện thoại/máy tính.
- App Android có nút "Kiểm tra cập nhật": so versionCode, có bản mới thì tải APK và mở trình cài đặt.
- Windows có lệnh console "capnhat" và tự kiểm tra khi mở: có bản mới thì tải exe mới, tự thay thế và khởi động lại.

## Bổ sung v6 — Đợt 1 danh sách tính năng (18/12/2026)
Text mới (relay nguyên vẹn):
- {"t":"clip","s":"..."} clipboard văn bản hai chiều (tối đa 100KB), phía nhận đặt vào clipboard máy mình; chống vòng lặp bằng nhớ nội dung vừa đặt.
- {"t":"quality","q":"smooth|sharp|auto"} viewer yêu cầu chất lượng: smooth = bề ngang tối đa 960, JPEG 45, ~15fps; sharp = 1920/75/~8fps; auto = mặc định hiện tại. Host áp dụng ngay.
- {"t":"ping2","ts":123} viewer gửi, host đáp {"t":"pong2","ts":123} để đo độ trễ thật.
- {"t":"viewonly","on":true} host khóa điều khiển (chỉ xem); {"t":"lockinput","on":true} host khóa chuột/phím tại máy host (Windows BlockInput cần quyền admin, không được thì báo; Android bỏ qua có báo); {"t":"blank","on":true} màn hình đen riêng tư phía host (Windows tắt màn hình/overlay đen, Android overlay đen nếu vẽ được, không thì báo).
- {"t":"sys","a":"lock|restart|shutdown|wake"} lệnh hệ thống phía host thực thi (Windows: khóa/khởi động lại/tắt máy; Android: khóa màn hình). Viewer phải xác nhận trước khi gửi restart/shutdown.
- {"t":"chat","s":"..."} tin nhắn trong phiên hai chiều.
- Host hỏi chấp nhận: khi viewer vào và host bật chế độ hỏi, host gửi {"t":"ask"} chờ người dùng bấm; viewer nhận {"t":"wait-accept"}; host đồng ý gửi {"t":"accepted"}, từ chối {"t":"rejected"} rồi đóng phiên viewer. Mặc định tắt (mã cố định của chủ máy vào thẳng), bật trong cài đặt host.
- Danh bạ thiết bị: lưu cục bộ từng phía (tên + mã + mật khẩu), không gửi lên máy chủ.
- QR kết nối: mã QR chứa link web kèm mã+mật khẩu dạng #code=...&pass=... để quét mở web điều khiển ngay.

## Bổ sung v7 — Đợt 2 (18/12/2026)
- Nhiều màn hình Windows: host info kèm "screens":n; viewer gửi {"t":"screen","i":0} chọn màn hình; tọa độ điều khiển theo màn hình đang chọn.
- Truyền file nối tiếp: file-begin kèm "offset" nếu gửi tiếp phần còn thiếu; receiver báo {"t":"file-have","id":...,"have":bytes} khi nhận file-begin trùng tên+dung lượng còn dở.
- Gửi thư mục: nén thành .zip phía gửi (Android/Windows/web nếu làm được) rồi gửi như file thường, tên giữ nguyên + .zip.
- Micro hai chiều: viewer gửi tiếng micro dạng binary 0x04 + PCM16LE mono 16kHz, host phát ra loa; bật/tắt bằng {"t":"mic","on":true}.
- Thu phóng/xoay phía viewer Android: chụm hai ngón phóng to hình, nút xoay ngang/dọc.
- Khay hệ thống Windows: biểu tượng cạnh đồng hồ, menu chuột phải xem mã/sao chép, mở cửa sổ, bật tắt tự chạy, thoát.

## Bổ sung v8 — Đợt 3 (18/12/2026)
- Mã hóa đầu-cuối tùy chọn bật mặc định khi cả hai phía hỗ trợ: khóa AES-256-GCM suy từ SHA-256("dkx1:"+code+":"+pass). Mọi tin text/bị phân sau bắt tay được bọc: text {"t":"enc","d":"base64(nonce12+ciphertext)"} chứa JSON gốc; binary 0xEE + nonce12 + ciphertext chứa payload gốc. Bắt tay: host info kèm "enc":true, viewer gửi {"t":"enc-on"} xác nhận, từ đó cả hai mã hóa. Phía cũ không hiểu enc-on thì giữ nguyên không mã hóa.
- Nhiều người xem: máy chủ cho nhiều viewer cùng phòng, host gửi hình tới tất cả, chỉ viewer đầu tiên được điều khiển (viewer sau chỉ xem, nhận {"t":"role","control":false}).
- Link mời một lần: host tạo mã mời 8 ký tự qua {"t":"invite"} máy chủ cấp, link web #invite=XXXXXXXX dùng một lần trong 30 phút thay mã+mật khẩu.
- Quản lý file từ xa: viewer {"t":"ls","path":""} host trả {"t":"ls-result","path":...,"items":[{"name","dir","size"}]}; viewer {"t":"getfile","path":...} host gửi file đó qua truyền file thường.
- Đánh thức máy tính: app Android gửi gói Wake-on-LAN tới địa chỉ MAC người dùng nhập.

## Bổ sung v9 — Đợt 4 (18/12/2026)
- Nhiều người xem/trình chiếu: một host, tối đa 8 viewer cùng phòng. Viewer vào đầu tiên là người điều khiển; viewer sau chỉ xem. Máy chủ gửi mỗi viewer {"t":"role","control":true|false,"viewers":n} khi vào và khi số người/vai trò đổi; người điều khiển rời thì viewer vào sớm nhất còn lại được thăng quyền điều khiển. Host nhận {"t":"peer","on":true,"viewers":n,"via":"direct|invite"} mỗi khi viewer vào/ra còn người, và peer on:false chỉ khi viewer cuối cùng rời (để không đặt lại mã hóa giữa phiên). Viewer nhận peer on:false khi host rời.
- Máy chủ ép quyền chỉ-xem: viewer không điều khiển bị chặn mọi binary gửi lên host và mọi text trừ chat/ping2/ping; đặc biệt chặn {"t":"enc"} và {"t":"enc-on"} từ viewer chỉ-xem (máy chủ không đọc được nội dung đã mã hóa nên chặn cả gói). Chỉ người điều khiển mới gửi được điều khiển/file/micro/clipboard/lệnh hệ thống/chất lượng/chọn màn hình/bật tiếng/duyệt file. Hình, tiếng máy, file từ host, chat của host phát tới mọi viewer. Giao diện viewer chỉ-xem phải hiện rõ "Chỉ xem" và khóa nút điều khiển; chat gửi dạng thường để host nhận được.
- Link mời/hỗ trợ một lần: host gửi text thường {"t":"invite"} (máy chủ chặn lại, không relay), máy chủ cấp token dạng "<code>-<10 ký tự ngẫu nhiên>", lưu hạn 30 phút, trả host {"t":"invite-link","token":...,"url":"https://dieu-khien-xa.nguyenhailinh140101.workers.dev/#invite=<token>","exp":<epoch ms>}. Viewer mở link: web/app tách code từ token, kết nối /ws?role=viewer&code=<code>&invite=<token> (không cần pass). Token đúng hạn và chưa dùng thì máy chủ đánh dấu đã dùng ngay, gửi viewer {"t":"invite-ok","code":...,"pass":...} chỉ để suy khóa mã hóa trong bộ nhớ (không hiện, không lưu), rồi vào phòng như viewer thường. Token sai/hết hạn/đã dùng: err rõ ràng. Đứt kết nối sau khi dùng link mời thì phải xin link mới. Lưu ý giới hạn: pass nằm trong phản hồi invite-ok nên người cầm link về kỹ thuật có thể trích xuất; nên bật hỏi chấp nhận và đổi mã sau phiên hỗ trợ với người lạ.
- Cảnh báo/lịch sử kết nối: máy chủ giữ tối đa 50 sự kiện gần nhất của mỗi code (host vào, viewer vào/ra kèm via direct/invite và số viewer, tạo/dùng link mời, sai mật khẩu) kèm thời gian, không lưu IP/mật khẩu/nội dung. Host gửi {"t":"history"} (máy chủ chặn, không relay), máy chủ trả {"t":"history-result","items":[{"ts":...,"ev":...,"viewers":n,"via":...}]} mới nhất trước. Chỉ host xem được lịch sử.
- In từ xa: viewer web/Android có nút in khung hình hiện tại của máy kia (in ảnh màn hình đang xem). Chia sẻ máy in thật (driver) không làm: ngoài khả năng trình duyệt/Android không root.
- Hỗ trợ kỹ thuật không cài đặt phía người xem: chính là link mời một lần mở bằng trình duyệt.

## Bổ sung v10 — Đợt 5 (18/12/2026)
- Chia sẻ màn hình qua trình duyệt (macOS/Linux/Windows/Chromebook, không cài app): trang web có mục "Chia sẻ màn hình máy này", dùng getDisplayMedia, đóng vai host thường (mã 6 số + mật khẩu 4 số tự sinh, kind "web"), gửi khung JPEG 0x01, tiếng 0x03 nếu trình duyệt cấp tiếng, nhận file/micro/chat/clipboard, tạo link mời một lần, xem lịch sử, mã hóa đầu-cuối như v8. Trình duyệt không cho điều khiển chuột/phím thật của máy chia sẻ: lệnh chạm/chỉ điểm hiện vòng tròn chỉ điểm trên bản xem trước của phía chia sẻ, gõ phím/chữ chỉ hiện trong nhật ký. Duyệt file/lệnh hệ thống/màn hình đen/khóa nhập bị từ chối rõ qua chat hệ thống.
- iPhone/iPad: Safari không có getDisplayMedia nên không phát màn hình qua web được; iPhone vẫn là phía xem/điều khiển máy khác. Phát màn hình iPhone cần app native ký bằng tài khoản Apple Developer và vẫn chỉ xem/chỉ điểm, không điều khiển chạm được.
- WebRTC: chưa làm. Host Android/Windows là chương trình native tự viết không thư viện ngoài, WebRTC native cần thư viện lớn và máy chủ TURN cho mạng khó (TURN có phí theo lưu lượng, trái tiêu chí miễn phí hoàn toàn). Đường hình hiện tại là JPEG qua relay; chia sẻ qua trình duyệt cũng dùng đường này để tương thích mọi phía xem.

## Bổ sung v11 — học từ đối thủ (18/12/2026)
- Hai nhãn thống nhất mọi bề mặt: "Máy của tôi" (mã cố định, danh bạ) và "Hỗ trợ người khác" (mã một lần, hỏi chấp nhận).
- Khung hình ô lưới: binary 0x05 + [cols u8][rows u8][index u16 LE][x u16][y u16][w u16][h u16][frameW u16][frameH u16] (header 17 byte) + JPEG của ô thay đổi. Viewer ghép lên canvas giữ khung trước; khung đầy đủ 0x01 vẫn dùng khi đổi kích thước/chất lượng/người mới vào. Host chia lưới khoảng 4x4 tới 8x6 tùy kích thước, chỉ gửi ô đổi.
- Hồ sơ quyền host: "Chỉ xem" / "Hỗ trợ" (điều khiển+chat, không file/clipboard/hệ thống) / "Toàn quyền"; host chọn, áp dụng cho phiên; khung viền màu quanh màn hình host khi đang bị điều khiển nếu vẽ được.
- Danh bạ online: POST /api/online {code,pass} trả {online:true|false} máy host có đang chờ không.
