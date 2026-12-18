# Nghiên cứu đối thủ điều khiển từ xa — bài học cho Điều Khiển Xa

Ngày nghiên cứu: 18/12/2026. Nguồn chính: tài liệu/trang sản phẩm chính thức của TeamViewer, AnyDesk, UltraViewer; phần phàn nàn/giá tham khảo thêm nguồn thứ ba có ghi rõ. Mục tiêu: học cách làm, không sao chép giao diện/nội dung của họ.

## 1. TeamViewer

### Giao diện và kết nối
- Màn hình chính cổ điển chia hai vùng rất rõ: "Allow Remote Control" (ID của bạn + mật khẩu tạm) và "Control Remote Computer" (ô Partner ID + chọn chế độ Remote control/File transfer/VPN + nút Connect). Người dùng mới nhìn là biết mình đang ở phía nào, không cần chọn "chế độ điện thoại/máy tính" vì ID tự định danh thiết bị.
- ID cố định theo thiết bị, mật khẩu tạm đổi; mật khẩu cá nhân/Easy Access cho truy cập không người trông coi, gắn thiết bị vào tài khoản để vào danh bạ Computers & Contacts, bấm tên máy là nối, không nhập lại ID.
- Truyền file ba đường: phiên file riêng không cần xem màn hình, trong phiên điều khiển, và kéo-thả trực tiếp; phía nhận có hộp Allow/Cancel khi gửi từ danh bạ.

### Hình, độ trễ, file, clipboard, âm thanh
- Kết nối trực tiếp UDP/TCP trong khoảng 70% trường hợp sau bắt tay qua máy chủ chính, còn lại qua mạng router dự phòng; không cần mở cổng. Đây là khác biệt lớn nhất về độ trễ so với relay toàn bộ.
- Chất lượng hình có mức tối ưu tốc độ/chất lượng và tự thích ứng; âm thanh máy, chat, họp, ghi phiên, in từ xa, nhiều màn hình là tính năng chuẩn doanh nghiệp.

### Bảo mật
- Mã hóa đầu-cuối AES-256, trao đổi khóa RSA 4096, bản mới bắt tay TLS 1.3 xác thực hai chiều có Perfect Forward Secrecy; máy chủ định tuyến không đọc được luồng.
- SRP: mật khẩu không gửi lên máy chủ, chỉ lưu verifier; chống dò mật khẩu bằng tăng thời gian chờ theo cấp số nhân (ví dụ 24 lần sai mất 17 giờ), kể cả tấn công phân tán.
- Allowlist/blocklist theo ID/tài khoản, 2FA cho tài khoản và cho từng kết nối, thiết bị tin cậy, chính sách quản trị tập trung, ký số phần mềm.

### Chạy nền, cập nhật, giá và phàn nàn
- Chạy như dịch vụ hệ thống Windows, vào được cả trước khi đăng nhập Windows; tự khởi động, cập nhật tự động theo chính sách.
- Miễn phí chỉ cho dùng cá nhân phi thương mại. Phàn nàn lớn nhất, lặp lại nhiều năm: bị gắn cờ "commercial use suspected" oan, phiên bị cắt sau vài phút, phải gửi biểu mẫu xin reset chờ nhiều ngày; giá thuê bao năm cao và tự gia hạn, hủy phải báo trước dài. Bài học: giới hạn mơ hồ + thuật toán gắn cờ khó hiểu phá niềm tin hơn cả thiếu tính năng.

## 2. AnyDesk

### Giao diện và kết nối
- Cửa sổ chính cực gọn: ô "Enter remote address" lớn ở trên, ID/alias của mình hiện rõ, danh sách phiên gần đây và danh bạ ngay dưới; cài đặt chia 4 nhóm Application/Security/Session/Account. Triết lý: một ô nhập duy nhất cho mọi đích, alias dạng tên@namespace thay số.
- Hai kiểu truy cập tách bạch trong Security: Interactive Access (hiện hộp Accept luôn/chỉ khi cửa sổ mở/không bao giờ) và Unattended Access (mật khẩu riêng, không cần xác nhận). Hồ sơ quyền (Permission Profiles) đặt sẵn: Default, Screen Sharing (chỉ xem), Full Access, Unattended, và hồ sơ tự tạo; mỗi hồ sơ bật/tắt từng quyền: nghe tiếng, điều khiển, clipboard, clipboard file, khóa nhập, khởi động lại, quản lý file, khóa máy khi kết thúc, in, bảng vẽ, tunnel, chế độ riêng tư, ghi phiên.
- Discovery: tự thấy máy AnyDesk cùng mạng LAN kèm hệ điều hành, tên máy, alias.

### Hình, độ trễ, file, clipboard, âm thanh
- Điểm bán hàng cốt lõi là codec riêng DeskRT thiết kế cho giao diện đồ họa: chỉ gửi vùng pixel thay đổi, phân loại chữ/đồ họa/video để nén khác nhau; hãng công bố 60 fps, độ trễ dưới 16 ms trong LAN, dùng được ở băng thông rất thấp. Số liệu là của hãng, chưa kiểm chứng độc lập tại đây, nhưng nguyên lý thì rõ: nén theo vùng thay đổi + phân loại nội dung thắng nén toàn khung hình.
- Kết nối trực tiếp giữa hai máy khi được phép, tắt thì qua máy chủ; dữ liệu vẫn mã hóa đầu-cuối cả hai đường.
- File manager hai ngăn, kéo-thả, copy-paste file qua clipboard, clipboard chữ và ảnh, âm thanh hai chiều, in từ xa, Wake-on-LAN, ghi phiên.

### Bảo mật
- TLS 1.3 mã hóa xác thực, mật khẩu băm có muối, 2FA cho truy cập không người trông coi, Access Control List theo ID/alias có ký tự đại diện, khung viền màn hình luôn hiện trên cùng khi có người kết nối để người bị điều khiển biết chắc.
- Cài đặt bảo mật cần quyền quản trị để sửa khi đã cài đặt; bản tùy biến cho doanh nghiệp khóa được cài đặt từ xa.

### Chạy nền, cập nhật, giá và phàn nàn
- Cài như dịch vụ, chạy nền, tự khởi động; bản portable chạy không cần cài để hỗ trợ nhanh.
- Miễn phí cá nhân phi thương mại, phiên miễn phí bị giới hạn thời gian phải nối lại, danh bạ miễn phí tối đa 5 liên hệ, kết nối tới iPhone/iPad cần bản trả phí. Phàn nàn chính: bị nghi dùng thương mại và giới hạn phiên, giá tăng, thỉnh thoảng rớt/đóng băng trên một số bản Windows/Linux. Bài học: tốc độ là lý do người dùng tha thứ nhiều thứ khác; giới hạn phiên là điểm đau nhất của bản miễn phí.

## 3. UltraViewer

### Giao diện và kết nối
- Sản phẩm Việt, chỉ Windows, thắng ở đơn giản tuyệt đối: một cửa sổ hai vùng "Cho phép điều khiển" (ID + mật khẩu động) và "Điều khiển máy tính khác" (ID đối tác + mật khẩu + nút Kết nối), chữ tiếng Việt rõ, người không rành máy tính đọc một lần là dùng được. Trang chủ chỉ nói 4 điều: điều khiển an toàn, chat F1, chia sẻ file, nhiều máy cùng lúc.
- Danh bạ online báo máy nào đang mở phần mềm, bấm tên là nối; mật khẩu riêng cho truy cập không người trông coi; bật máy từ xa.

### Hình, file, chat, âm thanh
- Chat là trung tâm thao tác: F1 bật/tắt, gợi ý câu chat học từ lịch sử, lịch sử chat lưu file text, kéo file vào cửa sổ chat để gửi, phía nhận bấm Lưu. Gộp chat + gửi file vào một chỗ giảm số nút phải học.
- File miễn phí giới hạn theo gói (công bố quanh 1-2 GB/file tùy nguồn/gói, bản quyền lên 8 GB); nghe tiếng máy từ xa và danh bạ là tính năng gói trả phí theo một số nguồn giá.
- Không công bố codec/độ trễ chi tiết như AnyDesk; định vị "như ngồi trước màn hình", nhẹ, máy yếu chạy được.

### Bảo mật, giá và phàn nàn
- Mật khẩu động đổi mỗi lần mở, mã hóa AES-256 theo công bố, cấu hình bảo mật chặn lấy file từ máy mình, file cấu hình quản trị cho loạt máy (độ dài mật khẩu ngẫu nhiên, cấm gửi file, mật khẩu riêng phải có ký tự đặc biệt).
- Giá rẻ hơn hẳn hai hãng Đức: Lite/Professional/Premium quanh 33.000/99.000/170.000 đồng/tháng quy đổi năm theo nguồn Việt, giới hạn theo số máy đích mỗi tháng và số phiên đồng thời; bản miễn phí có quảng cáo và giới hạn tài nguyên khi hệ thống quá tải theo một số nguồn. Phàn nàn chính: chỉ Windows, không có Android/iOS/macOS chính thức, tính năng bảo mật nâng cao khóa sau bản quyền, tài liệu kỹ thuật mỏng.

## 4. So sánh nhanh với Điều Khiển Xa hiện tại

| Khía cạnh | Ba hãng lớn | Điều Khiển Xa |
|---|---|---|
| Màn hình chính | Hai vùng cho phép/điều khiển, một ô nhập đích | Đã về hai khối, web một ô mã |
| Định danh | ID cố định theo thiết bị + alias + danh bạ có trạng thái online | Mã 6 số tự đặt cố định, danh bạ cục bộ chưa có online |
| Đường truyền | Trực tiếp P2P khi được, relay dự phòng | Relay Cloudflare toàn bộ |
| Nén hình | Codec vùng thay đổi/phân loại nội dung, 60 fps | JPEG toàn khung, bỏ khung tĩnh, tự chỉnh chất lượng |
| Quyền | Hồ sơ quyền từng tính năng, ACL, 2FA | Hỏi chấp nhận, chỉ xem, khóa nhập, lịch sử; chưa ACL/2FA |
| Miễn phí | Cá nhân, giới hạn phiên/gắn cờ thương mại | Miễn phí hoàn toàn, không giới hạn phiên |
| Nền tảng | TeamViewer/AnyDesk đa nền tảng; UltraViewer chỉ Windows | Android + Windows + web, iPhone chỉ điều khiển |

## 5. Bài học áp dụng, xếp ưu tiên

### Làm được miễn phí, nên làm trước
1. **Một ô nhập đích duy nhất + hai vùng rõ ràng** như TeamViewer/UltraViewer: bỏ mọi lựa chọn chế độ, chữ ngắn tiếng Việt, nút chính to. Đã làm phần lớn, giữ kỷ luật này, tính năng mới mặc định giấu sau "Thêm".
2. **Hồ sơ quyền kiểu AnyDesk rút gọn**: ba mức Chỉ xem / Hỗ trợ (điều khiển+chat, không file/clipboard) / Toàn quyền, chọn khi chấp nhận kết nối. Rẻ, tăng an toàn thật.
3. **Danh sách trắng theo mã thiết bị**: host chỉ nhận kết nối từ các mã/máy đã duyệt, ngoài danh sách từ chối ngay cả đúng mật khẩu. Cần định danh máy điều khiển ổn định lưu cục bộ.
4. **Khung viền báo đang bị điều khiển** luôn hiện trên điện thoại/máy tính host + nút Ngắt ngay trên thông báo/khay hệ thống. Chống lừa đảo, người bị điều khiển luôn biết và lấy lại quyền.
5. **Nén vùng thay đổi**: chia khung thành ô lưới, chỉ gửi ô đổi kèm khung khóa định kỳ; chữ giữ nét, vùng video nén mạnh. Đây là nâng cấp hình lớn nhất còn làm được trên relay miễn phí, giảm băng thông và độ trễ cảm nhận.
6. **Danh bạ có trạng thái online**: máy chủ biết mã nào đang chờ, danh bạ hiện chấm xanh và tên máy, bấm là nối. Chỉ cần relay hiện tại.
7. **Chat + kéo file vào chat** như UltraViewer, phím tắt bật/tắt chat; lịch sử chat lưu cục bộ.
8. **Chống dò mật khẩu tăng dần** như TeamViewer: sai nhiều lần thì chờ lâu dần theo cấp số nhân thay vì khóa cứng 5 phút, và mật khẩu tạm tự đổi sau mỗi phiên hỗ trợ người lạ.
9. **Bản portable/không cài cho Windows** và link hỗ trợ một lần đã có; giữ dung lượng nhỏ, mở là hiện mã ngay, không bắt đăng nhập tài khoản.
10. **Không giới hạn phiên, không gắn cờ**: đây là lợi thế cạnh tranh thật trước cả ba hãng; ghi rõ ngay trang chủ app "miễn phí, không giới hạn thời gian phiên".

### Cần hạ tầng trả phí hoặc rất nặng, cân nhắc sau
1. **Kết nối trực tiếp P2P + TURN dự phòng**: giảm độ trễ thật nhưng TURN tính phí lưu lượng, trái tiêu chí miễn phí hoàn toàn; chỉ làm khi có nguồn tài trợ rõ ràng. WebRTC native thuộc nhóm này.
2. **Tài khoản đồng bộ đa thiết bị, quản trị tập trung, chính sách doanh nghiệp**: cần máy chủ tài khoản, khôi phục mật khẩu, chống lạm dụng; chi phí vận hành và trách nhiệm dữ liệu.
3. **Ký số chứng chỉ thương mại cho Windows, phát hành App Store/Google Play**: tiền hằng năm và quy trình duyệt; đổi lại hết cảnh báo SmartScreen.
4. **Codec video phần cứng 60 fps, nhiều phiên đồng thời quy mô lớn, máy chủ nhiều khu vực**: cần hạ tầng và kiểm thử thiết bị thật diện rộng.
5. **Chứng nhận bảo mật (ISO/SOC) và đội ứng phó sự cố**: chỉ có ý nghĩa khi bán cho doanh nghiệp.

### Không nên học theo
- Gắn cờ thương mại mơ hồ và cắt phiên giữa chừng.
- Bắt tạo tài khoản mới dùng được tính năng cơ bản.
- Bày tính năng doanh nghiệp lên màn hình chính người dùng cá nhân.
- Quảng cáo trong lúc đang hỗ trợ từ xa.

## Nguồn chính
- TeamViewer Security Statement: https://www.teamviewer.com/th/global/support/knowledge-base/teamviewer-remote/security/security-statement/
- TeamViewer truyền file: https://www.teamviewer.com/tw/solutions/use-cases/file-transfer/
- AnyDesk Settings: https://support.anydesk.com/docs/settings.md
- AnyDesk Permission Profiles: https://support.anydesk.com/docs/setting-up-permission-profiles.md
- AnyDesk Security tips: https://support.anydesk.com/docs/security-tips.md
- UltraViewer trang chủ: https://www.ultraviewer.net/vi/
- UltraViewer 5 tính năng: https://www.ultraviewer.net/vi/200000114-dieu-khien-may-tinh-tu-xa-hieu-qua-voi-ultraviewer-5-tinh-nang-quan-trong-ban-can-biet.html

## Bị quên / Chưa kiểm chứng được
- Chưa cài và dùng thử trực tiếp ba sản phẩm trên máy thật trong đợt nghiên cứu này; bố cục giao diện suy từ tài liệu chính thức và hướng dẫn, không phải quan sát phiên thật.
- Số độ trễ/fps của AnyDesk và giới hạn file/giá của UltraViewer là số hãng hoặc nguồn thứ ba công bố, có thể đổi theo khu vực và thời điểm; giá cần kiểm lại trang giá chính thức trước khi dùng để quyết định.
- Chưa nghiên cứu sâu Chrome Remote Desktop, RustDesk, Splashtop; RustDesk đặc biệt đáng xem vì mã nguồn mở và tự host được, nên là đợt nghiên cứu tiếp theo.
