# Điều Khiển Xa — bản Windows

Chương trình cho phép điện thoại Android (hoặc máy tính khác) xem màn hình và
điều khiển máy tính Windows này từ xa, kiểu UltraViewer.

## Cách dùng

1. Chạy file `dieu-khien-xa.exe` (không cần cài đặt, Windows 10/11).
   Nếu Windows SmartScreen cảnh báo, bấm **More info → Run anyway**
   (file chưa có chữ ký số).
2. Cửa sổ hiện **Mã kết nối** (6 số) và **Mật khẩu** (4 số).
3. Trên điện thoại/máy kia, mở Điều Khiển Xa, nhập mã + mật khẩu đó.
4. Phía kia sẽ thấy màn hình máy này và điều khiển được chuột, phím,
   gõ tiếng Việt. Máy này in thông báo khi có người vào/ra.
5. Nhấn **Ctrl+C** trong cửa sổ để dừng hẳn. Đóng cửa sổ cũng dừng.

Mã và mật khẩu sinh mới mỗi lần mở chương trình; rớt mạng thì chương trình
tự kết nối lại và giữ nguyên mã + mật khẩu trong phiên chạy đó.
Chỉ đưa mã + mật khẩu cho người bạn tin tưởng: ai có đủ hai thứ này đều
điều khiển được máy.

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
