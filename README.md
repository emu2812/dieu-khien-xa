# Điều Khiển Xa

App điều khiển từ xa hai chiều điện thoại Android ↔ máy tính Windows, kiểu UltraViewer.
Mã 6 số + mật khẩu 4 số, qua máy chủ trung chuyển miễn phí trên Cloudflare.

- Trang điều khiển trên trình duyệt: https://dieu-khien-xa.nguyenhailinh140101.workers.dev
- Android: `android/` — APK tại `android/dist/dieu-khien-xa.apk`
- Windows: `windows/` — file chạy tại `windows/dist/dieu-khien-xa.exe` (không cần cài đặt)
- Máy chủ: `server/` — Cloudflare Worker + Durable Object
- Giao thức: `PROTOCOL.md`

Lưu ý: iPhone chỉ xem được màn hình và điều khiển máy khác, Apple không cho điều khiển chạm từ xa trên iPhone.

Máy macOS/Linux (và Windows không muốn cài app): mở trang điều khiển bằng Chrome/Edge, dùng mục "Chia sẻ màn hình máy này" để phát màn hình cho phía kia xem, gửi file, nhắn tin, chỉ điểm. Trình duyệt không cho điều khiển chuột/phím thật của máy chia sẻ; muốn điều khiển thật thì dùng app Windows/Android.
