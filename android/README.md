# Điều Khiển Xa — Android

App Android điều khiển từ xa hai chiều điện thoại ↔ máy tính Windows, kiểu UltraViewer.
Java thuần, không thư viện ngoài, không Gradle. Package `com.dieukhienxa.app`, minSdk 26, targetSdk 34.

## Bản 11.7 (versionCode 24) — kiểm tra kỹ, cực tối ưu
- Mạng: WebSocket có hạn đọc 45 giây (ping 20 giây luôn có pong),
  kết nối nửa chết khi đổi Wi-Fi/4G tự phát hiện và nối lại thay vì
  treo vô hạn.
- Hình: màn hình tĩnh hẳn vẫn gửi khung đầy đủ định kỳ 30 giây từ
  bitmap gần nhất, phía xem mất ô lưới tự đồng bộ lại.
- Pin: màn hình chính xuống nền dừng vòng trạng thái 1 giây, quay
  lại chạy ngay.
- Giao diện phân cấp rõ: tiêu đề và hai khối Máy của tôi/Hỗ trợ
  người khác to đậm, Bảo mật rõ; nút Cập nhật viên thuốc đậm cạnh
  phiên bản, có bản mới đổi chữ "Có bản mới …" kèm nút tải/cài to.
  Kiểm tra cập nhật và file tải về có trần kích thước chống dữ liệu lạ.
- Màn hình điều khiển: nút Toàn màn hình hiện rõ ở hàng trên (ẩn mọi
  hàng nút/thanh hệ thống, nút thoát nổi góc trên); trạng thái ghi rõ
  Đang điều khiển: Điện thoại/Máy tính/Trình duyệt web.

## Bản 11.6 (versionCode 23) — điện thoại ↔ máy tính tốt nhất
- Điện thoại điều khiển máy tính (trackpad): gia tốc theo vận tốc thật
  (60Hz/120Hz cảm giác như nhau), đi qua mọi điểm lịch sử chạm nên con
  trỏ không mất quãng/giật; chạm đúp rồi kéo = kéo thả như trackpad
  laptop; giữ-kéo rút còn 300ms; cuộn hai ngón mịn hơn.
- Hàng gõ chữ tiếng Việt hiện sẵn khi máy kia là máy tính (không giấu
  trong Thêm), Enter trên bàn phím là gửi, kèm Ctrl+C/V/A, Tab, Esc,
  mũi tên. Ba nút chính đổi theo loại máy: máy tính là Chuột phải/
  Cuộn lên/Cuộn xuống, điện thoại là Quay lại/Trang chủ/Gần đây.
- Máy tính điều khiển điện thoại: vuốt gửi trực tiếp theo ngón tay
  (down/move/up từng điểm, giữ nét cong/quán tính) thay đường thẳng
  swipe lúc thả; chạm lấy điểm đặt ngón; kéo ra viền vẫn giữ mép.
  Điện thoại bị điều khiển: thêm cuộn ngang, chuột giữa (giữ lâu),
  phím Delete xóa xuôi, chèn chữ xong con trỏ đứng ngay sau chữ.

## Bản 11.5 (versionCode 22) — bảo mật hiện rõ
- Khối Máy của tôi hiện rõ mục Bảo mật: công tắc Mã cố định, ô mã cố định,
  ô đặt mật khẩu cố định, nút Lưu mã và mật khẩu, nút Đổi mật khẩu.
- Dòng trạng thái cho biết đã lưu trên máy (tắt/mở app giữ nguyên) hay chưa
  lưu cố định (đổi mỗi lần mở). Một dòng tóm tắt quyền người kết nối và
  hỏi chấp nhận; đổi chi tiết trong Thêm.

## Bản 11.4 (versionCode 21) — nút cần hiện rõ
- Màn hình điều khiển: hàng nút luôn hiện Quay lại / Trang chủ / Gần đây /
  Gửi file / Bật tiếng / Ngắt; mọi nút phụ còn lại trong Thêm, không trùng.
- Màn hình chính: Bắt đầu/Dừng, Kết nối, Cập nhật hiện rõ.

## Bản 11.2 (versionCode 19) — app thật tốt nhất
- Biểu tượng mới: màn hình + con trỏ + điện thoại trong vùng an toàn adaptive
  icon, có icon tròn và icon đơn sắc theo chủ đề (Android 13+).
- Màn hình khởi động trắng gọn, biểu tượng app ở giữa (Android 12+).
- Quyền xin đúng lúc, từng hộp một: mở app không hỏi gì; bấm Bắt đầu mới
  hỏi thông báo rồi micro (mỗi quyền chỉ hỏi một lần), cuối cùng hộp chia
  sẻ màn hình. Từ chối quyền phụ vẫn chia sẻ được.
- Không sao lưu đám mây/chuyển máy (mật khẩu cố định, danh bạ không rời
  máy); gỡ cài là sạch dữ liệu trong app, file đã nhận ở Downloads giữ nguyên.
- Cập nhật: kiểm tra file tải về đúng gói và mới hơn trước khi cài; cài đè
  giữ nguyên mã cố định, danh bạ và cài đặt.

## Hai chế độ
- **A. Cho máy khác điều khiển điện thoại này**: app sinh mã 6 số + mật khẩu 4 số,
  hoặc bật công tắc "Dùng mã cố định" để đặt mã 6 số + mật khẩu 4-8 số dùng lại
  mọi lần mở app (lưu trong app). Lưu ý: Android bắt xác nhận chia sẻ màn hình
  mỗi lần bấm Bắt đầu, kể cả khi dùng mã cố định.
  Bật quyền trợ năng "Điều Khiển Xa" một lần, bấm Bắt đầu, cho phép chia sẻ màn hình.
  Máy kia nhập mã + mật khẩu là xem và chạm/vuốt/gõ được trên điện thoại này.
- **B. Điều khiển máy khác**: nhập mã + mật khẩu của máy kia, xem màn hình toàn màn hình,
  chạm = tap, vuốt = swipe, giữ-kéo = down/move/up, có thanh nút Back/Home/Gần đây/
  chuột phải/cuộn, ô gửi chữ, Enter, xóa lùi. Tự kết nối lại khi rớt mạng.

- **Truyền file hai chiều** (giao thức v2): nút "Gửi file" ở cả hai chế độ, chọn file
  qua bộ chọn hệ thống, hiện tiến trình %, file nhận lưu vào thư mục Downloads.
- **Âm thanh**: máy được điều khiển phát tiếng (Android 10+, cần quyền ghi âm khi bật
  chia sẻ; từ chối vẫn xem/điều khiển được), máy điều khiển bấm "Bật tiếng" để nghe.

Giao thức: xem `../PROTOCOL.md`. Máy chủ: wss://dieu-khien-xa.nguyenhailinh140101.workers.dev

## Build
GitHub Actions (`.github/workflows/build.yml`): aapt2 + javac + d8 + zipalign + apksigner,
xuất `dist/dieu-khien-xa.apk` và commit ngược lại repo.
Nếu repo có secret `KEYSTORE_B64` (keystore, mật khẩu `dieukhienxa`, alias `dieukhienxa`)
thì ký bằng khóa cố định để cài đè bản cũ; không có secret thì tự sinh khóa tạm
(vẫn cài được, nhưng bản sau khác khóa sẽ phải gỡ bản cũ trước).

## Chạy nền (v4)
- Chế độ A: foreground service thường trực — đóng app khỏi danh sách gần đây
  hay tắt màn hình vẫn giữ kết nối, thông báo hiện mã + trạng thái + nút Dừng,
  rớt mạng tự kết nối lại vô hạn. Bấm "Cho phép chạy nền (bỏ qua tối ưu pin)"
  trong app để hệ thống không giết app; một số hãng (Xiaomi, Oppo, Vivo...)
  còn có mục tự khởi động/chạy nền riêng trong Cài đặt của máy, cần bật thêm.
- Khởi động lại điện thoại: nếu đang bật mã cố định, app hiện thông báo nhắc
  chạm để mở và xác nhận chia sẻ màn hình. Android bắt xác nhận
  MediaProjection mỗi lần bắt đầu nên app KHÔNG tự phát màn hình sau khởi
  động lại được.
- Chế độ B: đang điều khiển mà chuyển app xuống nền, kết nối/tiếng/nhận file
  vẫn tiếp tục nhờ foreground service nhẹ; chạm thông báo để quay lại.

## Cập nhật app (v5)
- Màn hình chính hiện phiên bản đang dùng + nút "⬆ Kiểm tra cập nhật":
  app hỏi máy chủ `/api/version` (đồng bộ từ `version.json` trong kho mã),
  có bản mới thì hiện nút "Tải và cài đặt bản mới", tải APK về cache
  (hiện tiến trình %) rồi mở trình cài đặt Android.
- Mỗi lần mở app tự kiểm tra lặng lẽ, chỉ báo trong giao diện khi có bản mới,
  không tự tải.
- Lần đầu cập nhật, Android có thể yêu cầu cho phép "Cài đặt ứng dụng
  không rõ nguồn gốc" cho app này; app tự mở đúng màn hình cài đặt đó.

## Đợt 1 tính năng (v6, app 6.0)
- **Clipboard hai chiều**: copy văn bản ở máy này, máy kia dán được ngay
  (tối đa 100KB, chống vòng lặp). Lưu ý Android 10+ chặn đọc clipboard
  khi app ở nền: phía cho điều khiển chỉ gửi clipboard khi app đang hiện
  trên màn hình; nhận clipboard vẫn hoạt động ở nền.
- **Chất lượng hình**: phía điều khiển bấm nút Chất lượng (Mượt/Tự động/
  Rõ nét), máy được điều khiển áp dụng ngay. Hiện độ trễ thật (ping2/pong2
  mỗi 3 giây) ở phía điều khiển.
- **Chỉ xem / Khóa nhập / Màn hình đen**: nút ở phía điều khiển. Chỉ xem
  khóa mọi lệnh chạm/gõ. Khóa nhập tại điện thoại: Android không cho app
  thường khóa cảm ứng/phím, app báo rõ qua chat hệ thống. Màn hình đen:
  phủ đen toàn màn hình qua lớp phủ trợ năng và tạm dừng gửi hình (Android
  chụp cả lớp phủ nên không vừa đen tại máy vừa xem trực tiếp được).
- **Lệnh hệ thống**: Khóa máy kia (Android 9+ qua trợ năng); khởi động
  lại/tắt máy Android không cho app làm, app báo rõ. Có hộp xác nhận trước.
- **Chat trong phiên**: phía điều khiển có ô nhắn + danh sách tin; phía
  điện thoại hiện thông báo/toast và trả lời nhanh ở màn hình chính khi
  đang chia sẻ.
- **Hỏi chấp nhận**: công tắc ở mục A (mặc định tắt, mã cố định vào
  thẳng). Bật thì máy kia vào phải chờ; chấp nhận/từ chối ngay trên
  thông báo thường trực hoặc màn hình chính. Trong lúc chờ, chưa gửi
  hình/điều khiển/file/tiếng/clipboard.
- **Danh bạ thiết bị**: lưu tên + mã + mật khẩu cục bộ ở mục B, bấm tên
  máy là kết nối ngay, xóa được; không gửi lên máy chủ.
- **QR kết nối**: màn hình chính hiện mã QR (bộ mã hóa QR tự viết trong
  `QrCode.java`, byte mode, sửa lỗi M, phiên bản 1-6, không thư viện
  ngoài) chứa link web kèm mã + mật khẩu, kèm link dạng chữ và nút
  sao chép.

## Đợt 2 (v7, versionCode 8)
- **Thu phóng/xoay phía điều khiển**: chụm hai ngón phóng to hình máy kia
  tối đa 5x, kéo một ngón khi đã phóng để xem vùng khác (kéo nhanh trước
  khi giữ 400ms; giữ lâu rồi kéo vẫn là kéo-thả trên máy kia), chạm vẫn
  đúng tọa độ sau phóng. Nút Thu phóng đặt lại 1x, nút Xoay ngang/dọc.
- **Micro hai chiều**: nút Bật micro ở phía điều khiển xin quyền
  RECORD_AUDIO, gửi tiếng PCM 16kHz (binary 0x04) sang máy kia phát ra
  loa; máy kia bật micro thì phía này cũng nghe được. Trạng thái báo bằng
  tin `mic`.
- **Truyền file nối tiếp**: file nhận dở giữ bền trong bộ nhớ app; gửi
  lại cùng tên + dung lượng thì máy nhận báo `file-have`, máy gửi gửi
  tiếp phần còn thiếu (chờ tối đa 0,9 giây; máy gửi cũ không nối tiếp
  thì nhận lại từ đầu). Nhận chưa đủ không lưu file hỏng.
- **Gửi thư mục**: chọn cây thư mục SAF ở cả phía chia sẻ và phía điều
  khiển, app nén zip đệ quy (giữ cấu trúc) rồi gửi; chọn nhiều file cùng
  lúc cũng được, gửi tuần tự.
- **Chọn màn hình**: máy kia nhiều màn hình (`info.screens > 1`) thì nút
  Màn hình xoay vòng gửi `{"t":"screen","i":n}`; điện thoại báo 1 màn hình.

## Đợt 3 (v8, versionCode 9)
- **Mã hóa đầu-cuối AES-256-GCM**: khóa SHA-256("dkx1:"+mã+":"+mật khẩu).
  Host báo `enc:true` trong `info`, viewer gửi `enc-on`, từ đó mọi tin
  ngang hàng (hình, file, tiếng, micro, điều khiển, chat, clipboard) đều
  bọc: text `{"t":"enc","d":base64(nonce12+ciphertext)}`, binary
  `0xEE+nonce12+ciphertext`. Máy kia cũ không hiểu `enc-on` thì giữ
  nguyên không mã hóa. Ping/pong với máy chủ giữ dạng thường. Máy kia
  ngắt thì tắt mã hóa, phiên sau bắt tay lại.
- **Quản lý file từ xa**: phía điều khiển bấm "Duyệt file máy kia" xem
  danh sách thư mục (mặc định Downloads/bộ nhớ trong), bấm thư mục vào
  trong, nút thư mục cha quay lại, bấm file tải về qua truyền file
  thường. Phía điện thoại bị điều khiển chỉ cho duyệt/tải trong bộ nhớ
  trong, Downloads công cộng và thư mục của app; đường dẫn thoát ra
  ngoài vùng bị chặn theo canonical path. Android 11+ có thể chặn đọc
  thư mục công cộng bằng đường dẫn file, khi đó app báo không đọc được.
- **Wake-on-LAN**: mục C ở màn hình chính, nhập địa chỉ MAC (app nhớ
  lại), bấm Đánh thức gửi magic packet UDP broadcast cổng 9 ba lần.
  Cần cùng mạng LAN và máy tính đã bật Wake-on-LAN.

## Đợt 4 (v9, versionCode 10, app 9.0)
- **Nhiều người xem/trình chiếu**: tối đa 8 viewer cùng phòng, người vào
  đầu điều khiển, người sau chỉ xem. Phía chia sẻ hiện số người đang xem
  (màn hình chính + thông báo) và báo khi có người vào kèm cách vào
  (trực tiếp mã + mật khẩu hay qua link mời). Phía xem hiện banner vai
  trò rõ ràng: "🎮 Bạn đang điều khiển" hoặc "👁 CHỈ XEM" kèm số người
  xem; chỉ-xem bị khóa chạm/vuốt, mọi nút điều khiển, gửi file/thư mục,
  micro, duyệt file, gõ chữ, clipboard (chat vẫn gửi được dạng thường
  theo giao thức, thu phóng/xoay/in vẫn dùng được). Người điều khiển rời
  đi thì người xem vào sớm nhất được thăng quyền: app mở khóa và báo rõ.
- **Link hỗ trợ một lần**: khi đang chia sẻ, bấm "🔗 Tạo link hỗ trợ một
  lần" (tin `invite` gửi dạng thường để máy chủ chặn lại kể cả khi mã
  hóa đang bật), nhận link thì hiện hộp thoại kèm hạn dùng, nút Sao
  chép và Chia sẻ. Người nhận mở link bằng trình duyệt là vào ngay
  không cần cài app/mã/mật khẩu; link dùng một lần trong 30 phút.
- **Vào bằng link mời trong app**: dán link mời (hoặc token dạng
  `mã-10kýtự`) vào ô mã ở mục B rồi bấm Kết nối, không cần mật khẩu.
  Mật khẩu máy chủ trả trong `invite-ok` chỉ dùng suy khóa mã hóa trong
  bộ nhớ, không hiện/không lưu. Đứt kết nối thì app báo cần xin link
  mới, không tự kết nối lại bằng link cũ.
- **Lịch sử kết nối**: khi đang chia sẻ, bấm "🕘 Lịch sử kết nối" (tin
  `history` dạng thường), app hiện hộp thoại tối đa 50 sự kiện gần nhất
  của mã (giờ + sự kiện tiếng Việt + cách vào + số người xem; máy chủ
  không lưu IP/mật khẩu/nội dung). Chỉ phía chia sẻ xem được.
- **In từ xa**: phía xem có nút "🖨 In màn hình hiện tại" in khung hình
  đang hiển thị qua PrintManager của Android (chọn máy in/lưu PDF như
  in tài liệu thường; chỉ-xem cũng in được). Chia sẻ máy in thật
  (driver) không làm được trên Android không root.

## Giao diện gọn + chọn chế độ (9.1)
- Đầu màn hình chính có 4 nút chế độ: Điện thoại → Điện thoại, Máy tính → Máy tính, Máy tính → Điện thoại, Điện thoại → Máy tính. Chọn chế độ nào chỉ hiện phần liên quan kèm hướng dẫn ngắn; app nhớ chế độ đã chọn.
- Phần phụ (QR/link, mã cố định & hỏi chấp nhận, gửi file/link mời/lịch sử/chạy nền, danh bạ, Wake-on-LAN) thu vào mục bấm mới mở. Màn hình điều khiển: hàng nút chính hiện ngay, phần còn lại sau nút "Thêm".

## Năm mục thực tế (9.2, versionCode 12)
- **Giao diện đơn giản**: bỏ bộ chọn 4 chế độ. Màn hình chính chỉ còn
  hai khối "Cho máy khác điều khiển điện thoại này" (mã + mật khẩu +
  Bắt đầu) và "Điều khiển máy khác" (nhập mã + Kết nối + danh bạ hiện
  sẵn); mọi phần phụ của mỗi khối nằm sau một nút "Thêm" duy nhất.
- **Chất lượng tự động**: phía điều khiển đo độ trễ (EMA từ ping2/pong2)
  và tốc độ khung hình nhận, tự gửi `quality` smooth/auto/sharp theo
  mạng, chống dao động bằng ngưỡng hai chiều + 2 lần đo liên tiếp +
  nghỉ 9 giây sau mỗi lần đổi; màn hình tĩnh không bị hạ chất lượng oan.
  Nút Chất lượng trong "Thêm" xoay Tự động → Mượt (tay) → Rõ nét (tay).
- **Kết nối lại tức thì**: cả host lẫn viewer bắt đầu nối lại sau
  0,5 giây (trước 2 giây), giữ nguyên mã/mật khẩu/phiên, không hỏi lại.
- **Tọa độ/gõ chữ**: chạm vào viền đen ngoài hình không còn thành chạm
  mép máy kia; tỉ lệ khung hình thật quyết định tọa độ khi xoay/đổi
  màn hình; kẹp thu phóng theo đúng hình đang hiện; ngưỡng vuốt theo dp;
  xóa lùi xóa trọn ký tự có dấu tổ hợp; gõ chữ không nối vào chữ gợi ý
  của ô trống, giữ nguyên dấu tiếng Việt.
- **Chạy nền tiết kiệm pin**: host chưa có người điều khiển chỉ giữ
  wakelock từng đợt 60 giây (có người thì giữ suốt phiên); màn hình
  tĩnh bỏ qua nén/gửi khung trùng, chỉ gửi nhịp sống mỗi 4 giây;
  viewer giữ wakelock có hạn 15 phút và gia hạn theo trạng thái.

## Học từ đối thủ (10.0, versionCode 13, giao thức v11)
- **Hai nhãn thống nhất**: khối host "Máy của tôi" (miễn phí hoàn
  toàn, không giới hạn thời gian phiên), khối viewer "Hỗ trợ người
  khác / Điều khiển máy khác".
- **Khung hình ô lưới 0x05**: host chia khung thành lưới 4x4–8x6,
  chỉ gửi ô thay đổi; khung đầy đủ 0x01 khi người mới vào, đổi chất
  lượng/kích thước, định kỳ ~5 giây, hoặc quá nửa số ô đổi. Viewer
  ghép ô lên bitmap giữ khung trước.
- **Hồ sơ quyền host** (mục "Thêm" của khối host, mặc định Toàn
  quyền): Chỉ xem chặn điều khiển/file/clipboard/lệnh hệ thống; Hỗ
  trợ cho điều khiển + chat, chặn file/clipboard/hệ thống. Lệnh bị
  chặn báo qua chat hệ thống. Viền màu quanh màn hình khi đang có
  phiên (xanh Chỉ xem, cam Hỗ trợ, đỏ Toàn quyền) nếu vẽ được qua
  overlay trợ năng.
- **Danh bạ online**: POST /api/online từng máy đã lưu trên luồng
  nền, hiện 🟢/⚪ trước tên máy; kiểm tra khi mở màn hình chính và
  khi danh bạ thay đổi.

## Gọn hơn nữa (10.1, versionCode 14)
- Màn hình điều khiển mặc định chỉ hiện màn hình máy kia hết bề
  ngang + một hàng duy nhất: trạng thái ngắn (gồm vai trò điều
  khiển/chỉ xem) + nút Thêm + nút Ngắt. Hàng Back/Home/Gần đây/
  Chuột phải/Cuộn, ô gõ chữ, Enter/⌫ và mọi phần phụ (file, tiếng,
  chất lượng, chat…) thu sau nút Thêm, bấm mới hiện. Không bỏ
  chức năng nào.
- Màn hình chính giữ hai khối "Máy của tôi" / "Hỗ trợ người khác",
  giảm chữ, khoảng cách và nút phụ; danh bạ chỉ hiện máy đã lưu,
  ô đặt tên + lưu danh bạ thu vào Thêm.
- Nguyên tắc chốt: bỏ cái thừa, phụ ẩn sau một nút Thêm duy nhất
  mỗi khối, chính là trọng tâm. Màn hình chính chỉ mã/mật khẩu/
  nút chính nổi bật: trợ năng đã bật thì ẩn nút, Bắt đầu/Dừng chỉ
  hiện một nút theo trạng thái, trạng thái chỉ hiện khi đang chia
  sẻ, chat phía host thu vào Thêm, xóa chữ giải thích thừa.

## Tối ưu như app lớn (10.2, versionCode 15)
- Mạng: bật TCP_NODELAY (gói chạm/phím không bị Nagle giữ), keep-alive,
  timeout kết nối 10 giây, SNI + kiểm chứng tên miền TLS, đệm đọc/ghi
  64KB, khung WebSocket dựng một mảng ghi một lần, Cipher mã hóa tái
  dùng theo luồng và giải mã không copy trung gian, đóng kết nối không
  chặn luồng giao diện.
- Host hình: băm màn hình tĩnh thẳng từ bộ đệm ảnh trước khi tạo
  bitmap; bitmap chụp/thu nhỏ/ô lưới và buffer JPEG tái dùng; băm ô từ
  mảng pixel lấy hàng loạt; khung đầy đủ định kỳ 10 giây; hồ sơ quyền
  đọc từ cache; wakelock có hạn và gia hạn; backoff nối lại chỉ reset
  khi phiên sống trên 30 giây.
- Viewer: hộp thư khung hình trên luồng giải mã riêng, chậm thì bỏ
  khung/ô cũ và xin khung đầy đủ thay vì để hình trễ dần; bitmap giải
  mã tái dùng (inBitmap); vuốt gộp tối đa ~60 gói/giây giữ điểm mới
  nhất; trạng thái/thông báo chỉ vẽ lại khi đổi; wakelock gia hạn
  định kỳ.
- File/tiếng: chunk gửi đọc thẳng vào mảng tin tái dùng, nhận ghi đệm
  256KB và chỉ báo tiến độ khi phần trăm đổi, trần dung lượng 4GB và
  chặn dữ liệu vượt khai báo, zip nén mức nhanh, PCM không copy thừa,
  dừng hẳn luồng file khi đóng để khỏi rò thread.
- Cử chỉ kéo: mỗi đoạn 16ms thay 50ms (trần 20 điểm/giây) cho kéo mượt.

## Giao diện cực đơn giản (10.3, versionCode 16)
- Thiết kế lại như app lớn: nền trắng sạch một màu, một màu nhấn
  duy nhất, chữ lớn rõ, khoảng trắng rộng, không hộp lồng nhau,
  không emoji trang trí, nhãn ngắn.
- Màn hình chính: tiêu đề nhỏ, hai khối tách bằng khoảng trắng,
  mã thật lớn ở giữa, một nút chính to toàn bề ngang mỗi khối,
  nút Thêm chữ nhỏ ở giữa, danh bạ hàng chữ sạch chấm trạng thái.
- Màn hình điều khiển: hình hết màn hình đen, một hàng mờ ở dưới
  gồm trạng thái + Thêm + Ngắt; mọi nút phụ chữ phẳng sau Thêm.

## Trackpad máy tính (11.0, versionCode 17)
- Điện thoại điều khiển máy tính: chế độ trackpad như app lớn, bật/tắt
  trong Thêm và nhớ lựa chọn (mặc định bật khi máy kia là máy tính;
  điều khiển điện thoại vẫn chạm trực tiếp). Một ngón vuốt di con trỏ
  tương đối có gia tốc nhẹ, chạm bấm tại con trỏ, giữ rồi kéo để kéo
  thả, hai ngón vuốt cuộn dọc/ngang, chạm hai ngón chuột phải, chụm
  hai ngón thu phóng. Con trỏ vẽ tại chỗ trên hình vì hình chụp máy
  tính không có con trỏ hệ thống.
- Host hình: khung cuối trước khi màn hình tĩnh không còn bị nhịp
  thưa khung nuốt mất (hẹn lấy khung mới nhất đúng nhịp); băm tĩnh
  32x32 và băm ô 12x12 nhạy hơn với thay đổi nhỏ; khung đầy đủ định
  kỳ 30 giây thay 10 giây đỡ mạng/pin (phía xem vẫn xin đồng bộ lại
  khi rớt khung); buffer băm ô tái dùng.
- Viewer: khung đầy đủ bỏ hàng đợi ô cũ để hình không trễ sau mạng
  yếu; Rect ghép ô tái dùng; move gộp 60 gói/giây dùng chung cho
  trackpad và kéo giữ.
- Nối lại hai phía: giãn ngẫu nhiên ±25% quanh backoff, trần 15 giây.

## Rà soát tối ưu hết mức (11.1, versionCode 18)
- Khung hình: buffer JPEG gửi thẳng không copy trung gian; không thu
  nhỏ/không đệm hàng thì dùng thẳng bitmap chụp; WebSocket tái dùng
  buffer khung và mask theo khối 8 byte; trần tổng message phân mảnh
  64MB chống phình bộ nhớ.
- Viewer: hộp thư khung 48 gói đủ một đợt ô lưới, vẽ UI gộp tối đa
  ~60 lần/giây, kiểm biên ô lưới, chữ thu phóng/độ trễ chỉ vẽ lại khi
  đổi, hàng đợi tiếng ngắn hơn đỡ trễ.
- Tiếng/micro: im lặng không gửi PCM, đỡ mạng/pin; hàng đợi micro
  phía host ngắn hơn.
- File: đóng luồng nhận cũ khi trùng id, báo tiến độ file không rõ
  dung lượng theo ~4MB, tên file lọc ký tự điều khiển, nén thư mục
  trần 10.000 file; duyệt file trần 500 mục, chat trần 2.000 ký tự.
- Màn hình chính: vòng trạng thái 1 giây chỉ đổi visibility khi thật
  sự đổi. Chất lượng Rõ nét nhịp khung 100ms thay 125ms.
