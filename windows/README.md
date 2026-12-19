# Điều Khiển Xa — bản Windows

Chương trình cho phép điện thoại Android (hoặc máy tính khác) xem màn hình và
điều khiển máy tính Windows này từ xa, kiểu UltraViewer.

## Cách dùng

1. Chạy file `dieu-khien-xa.exe` (không cần cài đặt, Windows 10/11).
   Nếu Windows SmartScreen cảnh báo, bấm **More info → Run anyway**
   (file chưa có chữ ký số).
2. Cửa sổ hiện **Mã kết nối** (6 số) và **Mật khẩu** (4 số, hoặc 4-8 số nếu đã đặt mã cố định).
3. Trên điện thoại/máy kia, mở Điều Khiển Xa, nhập mã + mật khẩu đó.
4. Phía kia sẽ thấy màn hình máy này và điều khiển được chuột, phím,
   gõ tiếng Việt. Máy này in thông báo khi có người vào/ra.
5. Nhấn **Ctrl+C** trong cửa sổ để dừng hẳn. Đóng cửa sổ cũng dừng.

## Truyền file và âm thanh (giao thức v2)

- **Nhận file** từ máy kia: file tự lưu vào thư mục **Downloads**
  (không ghi được thì thư mục `DieuKhienXa` cạnh file exe), trùng tên
  thì tự thêm hậu tố ` (1)`, ` (2)`... Cửa sổ in tiến trình và đường
  dẫn đã lưu.
- **Gửi file** sang máy kia, hai cách:
  - Kéo file thả lên `dieu-khien-xa.exe` (gửi ngay khi có người kết nối).
  - Gõ trong cửa sổ chương trình: `gui <đường dẫn file>`
    (ví dụ `gui C:\Users\Ban\Downloads\tai-lieu.pdf`).
- **Âm thanh**: máy kia bật âm thanh thì tiếng của máy này
  (WASAPI loopback) được phát sang, mono 16kHz. Lúc mở chương trình,
  cửa sổ báo sẵn máy có phát được âm thanh hay không; không phát được
  thì chương trình vẫn chạy bình thường, chỉ thiếu tiếng.

## Mã cố định và tự chạy khi đăng nhập (giao thức v3)

Mặc định mã + mật khẩu sinh mới mỗi lần mở. Trong cửa sổ chính, mục
**Bảo mật** có công tắc **Mã cố định**, ô **Mật khẩu cố định** và nút
**Đổi mật khẩu**. Bật mã cố định hoặc bấm Đổi mật khẩu là lưu ngay;
dòng trạng thái ghi rõ đã lưu hay chưa lưu. Đã lưu thì tắt mở chương
trình vẫn giữ nguyên mã + mật khẩu. Tắt mã cố định sẽ sinh mã mới chỉ
dùng lần mở đó. Mục **Hồ sơ quyền** ngay dưới cho chọn Chỉ xem / Hỗ trợ /
Toàn quyền và cũng lưu cho mọi lần mở sau.

Cũng đặt được bằng lệnh trong cửa sổ chương trình:

- `macodinh 123456 8888` — đặt mã cố định 6 số + mật khẩu 4-8 số.
  Áp dụng ngay (chương trình tự kết nối lại bằng mã mới; máy kia đang
  kết nối sẽ bị ngắt và cần nhập mã mới) và dùng lại mọi lần mở sau.
  Cấu hình lưu trong file `dieu-khien-xa.ini` cạnh file exe; nếu thư mục
  đó không ghi được thì lưu ở `%APPDATA%\DieuKhienXa\`. Lúc mở, cửa sổ
  in rõ "Đang dùng mã cố định" kèm nơi lưu cấu hình.
- `xoa-macodinh` — xóa mã cố định, quay về mã ngẫu nhiên ngay lập tức.
- `tudong` — bật/tắt tự chạy khi đăng nhập Windows (ghi vào
  `HKCU\...\Run`, không cần quyền quản trị). Cũng gõ được `tudong bat`
  / `tudong tat`. Kết hợp mã cố định + tự chạy thì máy mở lên là sẵn
  sàng chờ kết nối, không cần ai chạm vào.
- `help` — liệt kê mọi lệnh console và trạng thái hiện tại.

Lưu ý: mã cố định tiện nhưng ai biết mã + mật khẩu đều vào được bất cứ
lúc nào máy đang mở chương trình. Đặt mật khẩu dài (8 số) và chỉ đưa
cho người tin tưởng. Nhập sai mật khẩu 8 lần vẫn bị khóa 5 phút như cũ.

Rớt mạng thì chương trình tự kết nối lại và giữ nguyên mã + mật khẩu
(cố định hay ngẫu nhiên) trong phiên chạy đó.

## Tự build từ mã nguồn

Cần Go 1.22 trở lên. Chỉ dùng thư viện chuẩn, không module ngoài.

```bat
set GOOS=windows
set GOARCH=amd64
go build -trimpath -ldflags "-s -w" -o dist\dieu-khien-xa.exe .
```

Trên Linux/macOS cross-compile tương tự:

```sh
GOOS=windows GOARCH=amd64 go build -trimpath -ldflags "-s -w" -o dist/dieu-khien-xa.exe .
```

## Cấu trúc mã nguồn

- `main.go` — sinh mã/mật khẩu, vòng kết nối lại, luồng gửi hình ~12 fps,
  nhận và phân phối lệnh điều khiển.
- `ws.go` — WebSocket client tối thiểu tự viết (TLS, masking, ghép mảnh,
  ping/pong) theo giao thức chung ở `../PROTOCOL.md`.
- `capture_windows.go` — chụp màn hình bằng GDI, thu nhỏ tối đa 1600px,
  nén JPEG chất lượng 60.
- `input_windows.go` — thực thi chuột/phím/gõ chữ Unicode bằng SendInput.
- `filetransfer.go` — gửi/nhận file hai chiều (chunk 256KB, lưu Downloads).
- `audio_windows.go` — thu âm thanh hệ thống bằng WASAPI loopback qua COM,
  downmix mono + resample 16kHz PCM16.
- `config.go` — đọc/ghi/xóa cấu hình mã cố định (`dieu-khien-xa.ini`).
- `autostart_windows.go` — bật/tắt tự chạy khi đăng nhập qua registry Run.
- `background_windows.go` — chạy nền ẩn console, một bản duy nhất, nhật ký file.
- `update_windows.go` — kiểm tra phiên bản qua `/api/version`, tải và tự thay exe mới.
- `features_windows.go` — tính năng v6: clipboard, chất lượng hình, chỉ xem/khóa nhập/màn hình đen, lệnh hệ thống, chat, hỏi chấp nhận, nhật ký phiên.
- `screens_windows.go` — nhiều màn hình v7: EnumDisplayMonitors, chọn màn hình chụp/điều khiển.
- `mic_windows.go` — phát tiếng micro từ máy điều khiển ra loa bằng winmm waveOut.
- `tray_windows.go` — biểu tượng khay hệ thống, menu chuột phải, bong bóng thông báo.

## Chạy nền
- Gõ lệnh `nen` trong cửa sổ chương trình: ẩn cửa sổ, vẫn chờ kết nối ở nền. Nhật ký ghi vào `dieu-khien-xa.log` cạnh chương trình.
- Tự chạy khi đăng nhập Windows (`tudong`) khởi động thẳng ở chế độ chạy nền ẩn.
- Dừng bản chạy nền: mở chương trình kèm tham số `-dung` (ví dụ tạo lối tắt sửa đích đến thêm ` -dung`), hoặc kết thúc tiến trình trong Task Manager.
- Chỉ một bản chương trình chạy tại một thời điểm; mở lần hai sẽ báo đã đang chạy.

## Cập nhật (giao thức v5)

Phiên bản đang chạy hiện ngay ở đầu cửa sổ chương trình và trong lệnh `help`.

- Lúc mở, chương trình tự kiểm tra lặng lẽ ở nền (không chặn kết nối):
  có bản mới thì in dòng "Có bản mới X, gõ capnhat để cập nhật"
  (chạy nền thì dòng này ghi vào nhật ký `dieu-khien-xa.log`).
- Gõ `capnhat` trong cửa sổ chương trình để cập nhật: chương trình hỏi
  máy chủ phiên bản mới nhất, tải file exe mới về cạnh file exe hiện tại
  (có hiện tiến trình), kiểm tra file hơn 1MB và đúng chương trình
  Windows, rồi tự thay thế và khởi động lại bằng bản mới, giữ nguyên
  chế độ nền/console đang dùng. Đã là bản mới nhất thì báo rõ.
- Nếu lỗi mạng, tải hỏng hoặc thư mục chứa exe không ghi được, cập nhật
  hủy và bản cũ vẫn chạy bình thường, không bị ảnh hưởng.
- Lưu ý: thư mục chứa `dieu-khien-xa.exe` phải ghi được thì mới tự cập
  nhật được (chương trình tạo file tạm + file cập nhật ngay cạnh exe).

## Tính năng đợt 1 (giao thức v6, bản 6.0)

- **Clipboard văn bản hai chiều**: copy chữ ở máy điều khiển thì dán được ở
  máy này và ngược lại (tối đa 100KB, chỉ văn bản).
- **Chất lượng hình**: máy điều khiển chọn mượt (960px/JPEG 45/~15fps),
  rõ nét (1920px/JPEG 75/~8fps) hoặc tự động (1600px/JPEG 60/~12fps),
  áp dụng ngay không cần kết nối lại. Độ trễ đo bằng ping2/pong2.
- **Chỉ xem / khóa nhập / màn hình đen**: máy điều khiển bật chỉ xem thì
  mọi lệnh chuột/phím bị bỏ qua. Khóa chuột/phím tại máy này dùng
  BlockInput của Windows, thường cần chạy chương trình bằng quyền quản
  trị (Run as administrator), không được sẽ báo rõ. Màn hình đen riêng tư
  tắt màn hình vật lý (SC_MONITORPOWER) để người ngồi trước máy không thấy,
  trong khi hình vẫn gửi cho người điều khiển trên đa số máy; một số
  driver hình gửi đi cũng đen theo. Tắt khi máy điều khiển tắt chế độ
  hoặc ngắt kết nối.
- **Lệnh hệ thống**: máy điều khiển khóa máy, khởi động lại hoặc tắt máy
  này (chậm 5 giây, hủy bằng `shutdown /a`).
- **Chat trong phiên**: tin nhắn máy điều khiển gửi hiện trong cửa sổ
  chương trình/nhật ký; gõ `chat <nội dung>` để trả lời.
- **Hỏi chấp nhận**: gõ `hoi` để bật/tắt (lưu trong cấu hình, mặc định
  tắt). Bật thì máy khác vào phải chờ bạn gõ `dongy` hoặc `tuchoi`;
  chạy nền 30 giây không ai trả lời thì tự từ chối.
- **Nhật ký phiên**: `dieu-khien-xa-phien.log` cạnh chương trình ghi
  thời điểm máy điều khiển vào/ra, file gửi/nhận, lệnh hệ thống, chat.
- **Link kết nối nhanh** chứa mã+mật khẩu hiện trong banner và lệnh
  `help`, mở link là vào web điều khiển ngay (dùng để tạo mã QR).

## Tính năng đợt 2 (giao thức v7, bản 7.0)

- **Nhiều màn hình**: máy có nhiều màn hình thì thông tin gửi cho máy điều
  khiển kèm số màn hình (`screens`); máy điều khiển chọn màn hình bằng
  `{"t":"screen","i":0}` (0 = màn hình chính). Hình chụp và tọa độ chuột
  theo đúng màn hình đang chọn, kể cả màn hình phụ nằm bên trái/trên màn
  hình chính (tọa độ âm) nhờ tọa độ tuyệt đối trên vùng ảo mọi màn hình.
- **Truyền file nối tiếp**: file nhận dở được giữ trong Downloads dạng
  `<tên>.<dung lượng>.dangnhan`; gửi lại cùng file (trùng tên+dung lượng)
  thì máy nhận báo `file-have` số byte đã có và phía gửi chỉ gửi phần còn
  thiếu. Rớt kết nối giữa chừng không xóa phần đã nhận; chỉ hủy rõ ràng
  (`file-cancel`) mới xóa. Gửi file chờ tối đa 0,8 giây file-have, phía
  nhận bản cũ không báo thì gửi từ đầu như trước.
- **Gửi thư mục**: `gui <đường dẫn thư mục>` tự nén thành `<tên>.zip`
  (giữ cấu trúc thư mục con) rồi gửi như file thường; kéo thả thư mục lên
  exe cũng vậy. File không đọc được bị bỏ qua kèm cảnh báo.
- **Micro hai chiều**: máy điều khiển bật micro (`{"t":"mic","on":true}`)
  và gửi tiếng PCM16LE mono 16kHz (binary 0x04), máy này phát ra loa bằng
  winmm waveOut; tắt micro, máy điều khiển ngắt hoặc phiên rớt thì dừng
  phát và đóng loa. Hàng đợi tối đa ~2,5 giây, đầy thì bỏ đoạn mới để
  tiếng không trễ dồn.
- **Khay hệ thống**: biểu tượng cạnh đồng hồ hiện cả khi chạy nền lẫn khi
  mở cửa sổ lệnh. Chuột phải: xem mã+mật khẩu (bấm để sao chép kèm link),
  mở cửa sổ lệnh, bật/tắt tự chạy khi đăng nhập (có dấu tích), kiểm tra
  cập nhật, thoát. Nhấp đúp mở cửa sổ lệnh. Có người kết nối hoặc nhận
  file xong thì hiện bong bóng thông báo. Explorer khởi động lại thì
  biểu tượng tự thêm lại.

## Tính năng đợt 3 (giao thức v8, bản 8.0)

- **Mã hóa đầu-cuối**: khóa AES-256-GCM suy từ mã kết nối + mật khẩu
  (SHA-256 của `dkx1:<mã>:<mật khẩu>`). Thông tin máy gửi kèm
  `"enc":true`; máy điều khiển xác nhận `{"t":"enc-on"}` thì từ đó mọi
  tin hai chiều (hình, điều khiển, file, tiếng, micro, chat, clipboard)
  đều được mã hóa, máy chủ trung gian chỉ thấy dữ liệu mã hóa. Máy điều
  khiển bản cũ không xác nhận thì giữ nguyên không mã hóa như trước.
  Trạng thái mã hóa in rõ trong cửa sổ chương trình/nhật ký; tin không
  giải mã được bị bỏ qua kèm cảnh báo, không làm rớt phiên.
- **Quản lý file từ xa**: máy điều khiển liệt kê thư mục bằng
  `{"t":"ls","path":""}` (rỗng = Downloads của người dùng, tối đa 500
  mục, thư mục trước) và xin tải file bằng `{"t":"getfile","path":...}`,
  file gửi qua truyền file thường có nối tiếp và xác nhận. Đường dẫn
  hệ thống nhạy cảm (thư mục Windows, thông tin đăng nhập, hồ sơ trình
  duyệt, `.ssh`, file hệ thống...) và đường dẫn mạng UNC bị chặn; mọi
  yêu cầu liệt kê/tải đều ghi vào nhật ký phiên.

## Tính năng đợt 4 (giao thức v9, bản 9.0)

- **Nhiều người xem / trình chiếu**: tối đa 8 người cùng vào xem máy này.
  Người vào đầu tiên được điều khiển; người vào sau chỉ xem (máy chủ ép
  quyền, họ không gửi được điều khiển/file/micro/clipboard/lệnh hệ thống).
  Người điều khiển rời thì người vào sớm nhất còn lại được thăng quyền
  điều khiển, phiên không đứt. Cửa sổ chương trình và bong bóng khay hệ
  thống báo rõ mỗi lần có người vào thêm/rời: tổng số người đang xem và
  người mới vào trực tiếp (mã + mật khẩu) hay bằng link mời một lần.
  Mã hóa đầu-cuối và trạng thái phiên chỉ đặt lại khi người cuối cùng
  rời, nên người vào thêm không làm mất phiên của người đang điều khiển.
  Lưu ý: hình, tiếng máy, file gửi đi, chat và clipboard đồng bộ từ máy
  này phát tới mọi người đang xem, không riêng người điều khiển.
- **Link hỗ trợ một lần**: gõ `moi` trong cửa sổ chương trình, hoặc chuột
  phải biểu tượng khay hệ thống → "Tạo link hỗ trợ một lần". Chương trình
  xin máy chủ một link mở bằng trình duyệt (người xem không cần cài đặt,
  không cần mã/mật khẩu), in link kèm hạn dùng và tự sao chép vào
  clipboard để dán gửi ngay. Link dùng đúng một lần trong 30 phút; đứt
  kết nối sau khi đã dùng thì phải xin link mới. Cảnh báo: về kỹ thuật,
  người cầm link có thể trích xuất mật khẩu phòng từ phản hồi của máy
  chủ, nên với người lạ hãy bật hỏi chấp nhận (`hoi`) và đổi mã/mật khẩu
  sau phiên hỗ trợ.
- **Lịch sử kết nối**: gõ `lichsu` để xem tối đa 50 sự kiện gần nhất của
  mã máy này (máy này vào phòng, người xem vào/ra kèm đường vào và số
  người, tạo/dùng link mời, nhập sai mật khẩu) kèm thời gian, mới nhất
  trước. Máy chủ không lưu địa chỉ IP, mật khẩu hay nội dung phiên; chỉ
  máy này (host) xem được lịch sử.
- **Hỏi chấp nhận với nhiều người xem — giới hạn**: chế độ `hoi` chỉ hỏi
  cho người đầu tiên của phiên (khi phòng đang trống). Người vào thêm
  trong lúc phiên đang chạy, hoặc được thăng quyền điều khiển khi người
  điều khiển rời, không bị hỏi riêng — giao thức hiện tại không cho máy
  này chấp nhận/từ chối riêng từng người. Muốn kiểm soát chặt ai vào
  được, đừng chia sẻ mã/mật khẩu rộng rãi và ưu tiên link mời một lần.
- **In từ xa**: nút in khung hình đang xem nằm phía người xem (web/
  Android); bản Windows host không cần làm gì thêm.

## Tối ưu thực tế (bản 9.1)
- Hình tự động theo mạng: gửi khung chậm thì tự giảm bề ngang/JPEG/fps, nhanh ổn định thì tăng lại, không vượt chất lượng phía xem đã chọn. Màn hình tĩnh không gửi lại khung, kiểm thưa dần để đỡ CPU; không ai xem thì không chụp màn hình.
- Kết nối lại tức thì: chờ nối lại bắt đầu 0,5 giây, tối đa 15 giây; phiên từng sống tốt hoặc máy vừa thức dậy sau khi ngủ thì nối lại ngay, giữ mã cố định.
- Tọa độ chuột theo DPI từng màn hình, phím mũi tên/Delete/Home/End/PageUp/PageDown gửi đúng phím mở rộng, Ctrl/Alt kèm chữ không phân biệt hoa thường, thêm cuộn ngang.
- Console gọn: mở lên chỉ hiện mã, mật khẩu, link, trạng thái và gợi ý lệnh help.

## Bản 10.0 — học từ đối thủ (giao thức v11)
- Khung hình ô lưới: chỉ gửi ô thay đổi (binary 0x05, lưới 4x4–8x6 tùy kích thước), khung đầy đủ khi người mới vào, đổi màn hình, đổi chất lượng và mỗi ~5 giây; màn hình tĩnh gần như không tốn băng thông. Chất lượng tự động theo mạng giữ nguyên.
- Hồ sơ quyền host: lệnh `quyen xem|hotro|toanquyen` — Chỉ xem (không điều khiển/file/clipboard/hệ thống), Hỗ trợ (điều khiển + chat), Toàn quyền (mặc định). Lưu trong cấu hình, áp dụng ngay cả phiên đang chạy. Miễn phí, không giới hạn thời gian phiên.
- Viền xanh quanh màn hình khi đang có người xem/điều khiển, ẩn khi mọi người ngắt; viền loại khỏi hình chụp nếu Windows hỗ trợ.

## Bản 10.1 — rà soát tối ưu như app lớn
- Sửa lỗi nặng tiềm ẩn: danh sách màn hình trước đây liệt kê lại và tạo callback Go mới mỗi khung hình/mỗi lần di chuột (Go giới hạn tổng số callback, chạy lâu sẽ sập); nay đệm 2 giây, một callback duy nhất. Vùng ảo mọi màn hình cũng đệm.
- Chụp màn hình tái dùng DC/bitmap/bộ đệm pixel, hoán đổi màu ngay trong bộ đệm, chụp cả cửa sổ layered (menu/tooltip); hình tĩnh bỏ qua bước thu nhỏ; bộ đệm nén JPEG và ô lưới tái dùng, băm viết thẳng không cấp phát.
- Chuột/phím gộp một lần SendInput, bỏ giấc ngủ 30-40ms chặn luồng nhận lệnh; gõ chữ theo lô; hai vuốt không chồng nhau. Kết nối tắt Nagle (TCP_NODELAY), frame WebSocket một lần ghi duy nhất, kết nối chết lặng 75 giây tự nối lại.
- Clipboard chỉ đọc khi nội dung thật sự đổi, thử lại khi bị app khác giữ, cắt chữ dài không vỡ ký tự. Nhận file chặn gửi vượt dung lượng tuyên bố; tắt micro không chặn luồng nhận; âm thanh tái dùng bộ đệm mẫu.

## Bản 10.2 — cửa sổ đẹp, cực đơn giản

Mở chương trình hiện cửa sổ trắng sạch: mã thật lớn ở giữa, mật khẩu,
trạng thái một dòng, nút Sao chép link / Chạy nền / Cập nhật / Lệnh
nâng cao. Đóng cửa sổ là chuyển chạy nền với biểu tượng khay hệ thống,
nhấp đúp biểu tượng mở lại. Console đen chỉ còn là nơi gõ lệnh nâng
cao (tham số `-console` mở thẳng console như cũ); giao diện cửa sổ lỗi
thì tự lùi về console.


## Bản 11.1 — rà soát tối ưu hết mức

- Sao chép pixel DXGI theo hàng qua slice (trước đọc từng byte), thu
  nhỏ và hoán màu GDI gọn hơn; vòng hình trừ thời gian chụp/nén/gửi
  khỏi nhịp chờ nên fps đúng mục tiêu; buffer JPEG/ô lưới/WebSocket
  tái dùng, khung đầy đủ không sao chép thừa.
- Sửa lỗi đọc clipboard có thể vượt bộ nhớ khi dữ liệu thiếu ký tự
  kết thúc; gõ chữ Unicode không cấp phát mỗi ký tự; tiếng host
  không sao chép thêm một lần.
- Cửa sổ đẹp căn giữa màn hình, cố định kích thước không kéo giãn
  làm lệch bố cục.

## Bản 11.0 — chụp màn hình DXGI như app lớn

- Chụp màn hình bằng DXGI Desktop Duplication (đường chụp của
  AnyDesk/RustDesk/Parsec) thay GDI khi dùng được: GPU chỉ giao khung
  khi màn hình đổi, chỉ sao chép vùng thay đổi (dirty rects), màn hình
  tĩnh không sao chép pixel nào và vòng hình bỏ qua băm toàn khung.
- Tự lùi về GDI khi DXGI lỗi: khóa máy, đổi chế độ hiển thị, mất
  quyền truy cập, màn hình xoay dọc, định dạng lạ, hoặc màn hình
  thuộc GPU khác với thiết bị D3D11 mặc định. Nghỉ vài giây rồi tự
  thử DXGI lại; console báo một dòng khi lùi và khi dùng lại được.
- Giữ nguyên ô lưới, hồ sơ quyền, cửa sổ đẹp và mọi chức năng;
  giao thức không đổi nên phía xem không cần cập nhật.
- Nhấn/thả chuột gộp di chuyển + nút vào một lần SendInput.

## Bản 11.4

- Cửa sổ chính chỉ hiện nút cần: Sao chép link, Chạy nền, Cập nhật, Dừng, Kết nối máy kia. Bỏ nút Lệnh nâng cao khỏi cửa sổ chính (console vẫn mở bằng tham số -console).

## Bản 11.3
- Mở chương trình lần nữa khi đang chạy nền: cửa sổ có mã/mật khẩu hiện lại thay vì im lặng thoát (nguyên nhân "máy kia không có mã").
- Cửa sổ chính thêm mục "Điều khiển máy khác": nhập mã 6 số + mật khẩu máy kia, bấm Kết nối máy kia mở trang điều khiển.
- Mã hiện ngay từ lúc tạo cửa sổ.

## Bản 11.5

- Cửa sổ chính hiện rõ mục Bảo mật: công tắc Mã cố định, ô Mật khẩu cố định, nút Đổi mật khẩu, trạng thái đã lưu/chưa lưu; tắt mở giữ nguyên khi đã lưu.
- Hồ sơ quyền Chỉ xem / Hỗ trợ / Toàn quyền hiện ngay cửa sổ chính, đổi là lưu và áp dụng ngay.
- Tắt mã cố định vẫn giữ cài đặt hỏi chấp nhận và hồ sơ quyền.

## Bản 11.6

- Mật khẩu cố định mã hóa bằng DPAPI của Windows trong file cấu hình,
  đọc file không thấy mật khẩu; file cũ dạng chữ thường vẫn đọc được
  và tự chuyển sang mã hóa ở lần lưu sau.
- Cửa sổ chính phân cấp rõ: mã/mật khẩu lớn nhất, ngay dưới là Sao
  chép link, Chạy nền, Cập nhật, Dừng; Bảo mật và Điều khiển máy
  khác ở dưới. Tiêu đề hiện số phiên bản.
- Nút Cập nhật tự đổi thành "Cập nhật bản X" khi có bản mới; tiến
  trình cập nhật hiện ngay trên cửa sổ thay vì chỉ ở console ẩn.
- Enter trong ô mã/mật khẩu máy kia là kết nối luôn; Enter trong ô
  mật khẩu cố định là đổi mật khẩu. Ô nhập giới hạn đúng độ dài.
- Cập nhật chỉ tải từ máy chủ tin cậy và kiểm tra chữ ký MZ/PE.
- Phím tổ hợp tổng quát: ctrl+shift+t, shift+tab, win+d, ctrl+1...
