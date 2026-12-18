# Điều Khiển Xa — Android

App Android điều khiển từ xa hai chiều điện thoại ↔ máy tính Windows, kiểu UltraViewer.
Java thuần, không thư viện ngoài, không Gradle. Package `com.dieukhienxa.app`, minSdk 26, targetSdk 34.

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
