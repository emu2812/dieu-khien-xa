# Nghiên cứu đối thủ điều khiển từ xa — bài học cho Điều Khiển Xa

Ngày nghiên cứu: 18/12/2026. Nguồn: tài liệu chính thức/trang sản phẩm/help center của
Chrome Remote Desktop (Google), RustDesk, Parsec, Splashtop. Mọi con số dưới đây là
số hãng công bố hoặc tài liệu kỹ thuật công khai, không phải số đo của mình.

Điều Khiển Xa hiện tại để đối chiếu: Android↔Windows+web, relay Cloudflare Workers
(WebSocket), khung hình JPEG ~8–15fps tự chỉnh chất lượng, mã 6 số + mật khẩu 4–8 số,
mã cố định, danh bạ cục bộ, truyền file nối tiếp, clipboard văn bản, tiếng host + micro
hai chiều PCM 16kHz, mã hóa đầu-cuối AES-256-GCM suy khóa từ mã+mật khẩu, chạy nền,
tự cập nhật. Tiêu chí cứng của người dùng: miễn phí hoàn toàn, không thẻ, không tính phí
theo lưu lượng.

---

## 1. Chrome Remote Desktop (Google) — mẫu mực về đơn giản

### Giao diện và kết nối
- Chỉ hai chế độ, tách bạch tuyệt đối:
  - **Remote Access** (máy của mình): cài host một lần, đặt tên máy + PIN, sau đó máy
    hiện trong danh sách theo tài khoản Google; bấm tên máy → nhập PIN → vào. Máy
    offline hiện mờ đi.
  - **Remote Support** (giúp người khác): bấm Generate Code ra mã dùng **một lần**,
    người kia nhập mã, phía được hỗ trợ thấy hộp thoại kèm email người xin vào và bấm
    Share mới cho vào; cứ 30 phút lại hỏi xác nhận tiếp tục chia sẻ.
- Không có khái niệm "chế độ điện thoại/máy tính": cùng một danh sách máy, cùng một
  PIN, thiết bị nào cũng vào được. Đây là lý do nó không rối.
- Trên điện thoại: chế độ trackpad mặc định (vuốt để di con trỏ, chạm để bấm), có
  chuyển chế độ chạm trực tiếp trên Windows host. Bảng điều khiển trượt từ cạnh phải:
  tỉ lệ hiển thị, Ctrl+Alt+Del, toàn màn hình, đồng bộ clipboard, tải file lên/xuống.
- Cài như PWA ("Install app") để phím tắt Alt+Tab đi sang máy kia thay vì bị trình
  duyệt nuốt.

### Kỹ thuật
- Nền tảng Chromoting trên ngăn xếp WebRTC/QUIC; codec VP8/VP9 (mã nguồn Chromium
  còn liệt kê AV1 và H.264 trong enum codec), âm thanh Opus. WebRTC nghĩa là:
  ICE/STUN/TURN xuyên NAT, ưu tiên nối thẳng P2P, DTLS-SRTP mã hóa sẵn, điều tiết
  băng thông và jitter buffer do thư viện WebRTC lo.
- Phiên được Google tuyên bố mã hóa toàn bộ; bảo mật dựa vào tài khoản Google +
  PIN riêng từng máy (hai lớp độc lập: mất PIN chưa đủ, phải có tài khoản).

### Điểm mạnh / yếu
- Mạnh: miễn phí thật, không giới hạn thời gian, cài đặt gần như không phải nghĩ,
  danh bạ theo tài khoản tự đồng bộ mọi thiết bị, xuyên NAT tốt nhờ hạ tầng Google.
- Yếu: tính năng mỏng (không chat, không in từ xa, không quay phiên, không quản lý
  nhiều phiên), phụ thuộc tài khoản/hạ tầng Google, không tự host được, host Android
  không điều khiển được điện thoại (chỉ làm phía điều khiển), chất lượng hình vừa đủ
  văn phòng chứ không cho game.

### Bài học rút ra
1. **Hai chế độ duy nhất, đặt tên theo mục đích** ("Máy của tôi" / "Hỗ trợ người
   khác"), không đặt tên theo loại thiết bị. Điều Khiển Xa đã bỏ chọn 4 chế độ là
   đúng hướng; bước tiếp: gộp màn hình chính thành đúng hai khối đó (đã làm) và
   dùng đúng hai nhãn này.
2. **Danh sách máy có trạng thái online/offline** thay cho nhập mã mỗi lần. CRD làm
   được nhờ tài khoản; mình không có tài khoản thì danh bạ cục bộ + mã cố định là
   bản rút gọn, nhưng có thể thêm "máy đang online" bằng cách host giữ kết nối
   thường trực tới relay và viewer hỏi trạng thái theo mã đã lưu — làm được trên
   Cloudflare miễn phí.
3. **Mã hỗ trợ một lần + hộp chấp nhận hiện danh tính người xin + hỏi lại mỗi
   30 phút** là mẫu an toàn cho phiên người lạ. Mình đã có link mời một lần và hỏi
   chấp nhận; nên thêm hỏi lại định kỳ khi phiên hỗ trợ kéo dài.
4. **Trackpad mode trên điện thoại** khi điều khiển máy tính: vuốt di con trỏ tương
   đối chính xác hơn chạm tuyệt đối trên màn hình nhỏ. Mình đang chạm tuyệt đối;
   thêm trackpad là cải tiến cảm giác lớn, chi phí thấp.
5. **PWA cài đặt được** để bắt phím tắt hệ thống — web của mình nên thêm manifest
   PWA, miễn phí, vài chục dòng.

Nguồn: https://support.google.com/pixelbook/answer/7558319?co=GENIE.Platform%3DiOS&hl=en-AU ;
https://chromium.googlesource.com/chromium/src.git/+/refs/tags/134.0.6998.94/remoting/protocol/webrtc_video_stream.cc

---

## 2. RustDesk — mẫu mực về kiến trúc tự host và codec

### Kiến trúc relay/rendezvous (phần đáng học nhất)
- Tách hai máy chủ nhỏ: **hbbs** (ID/rendezvous/signaling: đăng ký ID, heartbeat giữ
  địa chỉ IP/cổng hiện tại, điều phối đục lỗ NAT) và **hbbr** (relay, chỉ chuyển tiếp
  khi đục lỗ thất bại). Tài liệu chính thức nói đa số trường hợp đục lỗ thành công,
  relay không phải dùng — tức chi phí băng thông máy chủ gần như bằng 0 trong
  trường hợp thường, độ trễ thấp vì đi thẳng P2P.
- Cổng: TCP 21115 (kiểm tra loại NAT), 21116 TCP+UDP (đăng ký ID + đục lỗ),
  21117 relay, 21118/21119 WebSocket cho web client; có chế độ chỉ mở TCP 443.
- Máy chủ OSS miễn phí, yêu cầu phần cứng rất thấp; lưu lượng relay 1080p khoảng
  30KB/s–3MB/s tùy độ phân giải và mức thay đổi màn hình (số hãng công bố).
- Khóa máy chủ Ed25519: client nhập khóa công khai của hbbs để kết nối mã hóa tới
  máy chủ của mình và chặn người lạ dùng chùa relay. Cấu hình client xuất/nhập
  dạng chuỗi hoặc QR — quét một mã là xong cấu hình máy chủ.
- Bản Pro trả phí thêm: web console, API, OIDC/LDAP, 2FA, quản lý thiết bị, nhiều
  relay. Tức mô hình tiền nằm ở quản trị, không khóa tính năng lõi.

### Kết nối, giao diện, tính năng
- ID 9 số + mật khẩu một lần hiện ngay màn hình chính, hoặc mật khẩu cố định cho
  truy cập không người trông; danh bạ, gần đây, yêu thích; truyền file hai khung
  như trình quản lý file, clipboard, âm thanh, chat, nhiều màn hình, khóa màn hình
  khi ngắt, màn hình đen riêng tư, Wake-on-LAN, duyệt file không cần vào phiên hình.
- Android: chia sẻ màn hình và hệ thống file, đặt ID/relay server bằng QR.

### Codec và hiệu năng
- Video phần mềm VP8/VP9 (libvpx) và AV1 (libaom), mã hóa phần cứng H.264/H.265 qua
  FFmpeg khi có; tự chọn codec theo khả năng hai đầu, chất lượng thích ứng theo
  băng thông. Chụp màn hình: DXGI Desktop Duplication trên Windows, MediaProjection
  + MediaCodec trên Android, PipeWire/Wayland trên Linux.
- Mã hóa đầu-cuối NaCl (Curve25519 trao đổi khóa + XSalsa20-Poly1305): relay chỉ
  thấy bản mã. Điểm khác biệt cốt lõi so với mình: khóa phiên ngẫu nhiên trao đổi
  bằng khóa công khai của host, **không suy từ mật khẩu ngắn** — mật khẩu chỉ để
  xác thực, không phải chìa khóa giải mã toàn bộ phiên.

### Điểm mạnh / yếu
- Mạnh: tự host thật, mã nguồn mở AGPL, P2P trước relay sau nên rẻ và nhanh, codec
  video thật (liên khung) nên băng thông thấp hơn JPEG từng khung rất nhiều, tính
  năng đầy đủ kiểu TeamViewer.
- Yếu: giao diện nhiều tùy chọn, người mới dễ rối; tự host cần VPS có IP công cộng
  và mở cổng UDP — không chạy được trên hạ tầng serverless miễn phí kiểu Cloudflare
  Workers; bản Pro mới có quản trị tập trung.

### Bài học rút ra
1. **P2P trước, relay sau** là kiến trúc đúng cho miễn phí: relay chỉ là dự phòng.
   Mình đang relay 100% qua Cloudflare — vẫn miễn phí ở quy mô cá nhân, nhưng độ
   trễ cộng thêm một chặng và phụ thuộc giới hạn Workers. Đường nâng cấp khả thi
   không cần TURN trả phí: WebRTC datachannel/media giữa hai app với STUN công cộng
   miễn phí, rớt về relay hiện tại khi đục lỗ thất bại. Đây là nâng cấp kiến trúc
   lớn nhất còn thiếu.
2. **Codec video liên khung (H.264/VP9) thay JPEG từng khung**: cùng chất lượng chữ
   đọc được, băng thông giảm nhiều lần, fps tăng. Android có MediaCodec H.264 phần
   cứng gần như mọi máy; Windows có Media Foundation; web giải mã H.264 bằng
   WebCodecs/MSE. Đây là việc khó nhưng giá trị nhất về cảm giác mượt.
3. **Khóa phiên ngẫu nhiên + trao đổi khóa công khai** thay khóa suy từ mã+mật khẩu
   ngắn: thêm ECDH X25519/P-256 lúc bắt tay, mật khẩu chỉ xác thực. Làm được bằng
   thư viện chuẩn cả ba nền tảng, miễn phí.
4. **Cấu hình bằng QR/chuỗi xuất-nhập** cho danh bạ và máy chủ: mình đã có QR kết
   nối; mở rộng QR xuất danh bạ để chuyển máy mới quét một lần.
5. **Truyền file kiểu hai khung + duyệt file không cần phiên hình**: mình đã có
   duyệt file; giao diện hai khung kéo-thả là chuẩn người dùng quen.

Nguồn: https://rustdesk.com/docs/en/self-host/ ;
https://rustdesk.com/docs/en/self-host/client-configuration/ ;
https://rustdesk.com/docs/en/self-host/rustdesk-server-oss/install/ ;
https://rustdesk.com/docs/en/client/android/

---

## 3. Parsec — mẫu mực về độ trễ thấp

### Kỹ thuật
- Triết lý: chỉ mã hóa/giải mã **phần cứng** (NVENC/AMF/Quick Sync, VideoToolbox),
  H.264 là mặc định vì phủ phần cứng rộng nhất, H.265 khi cả hai đầu hỗ trợ (băng
  thông khoảng một nửa cùng chất lượng, hãng công bố). Chụp bằng Desktop
  Duplication API, khung hình ở lại bộ nhớ GPU từ chụp tới nén. Tổng trễ nén+giải
  nén hãng từng đo dưới 10ms.
- Vận chuyển UDP ngang hàng tự chế + STUN, TCP 443 cho signaling; không relay video
  qua máy chủ hãng trong trường hợp thường — host phải có GPU mã hóa phần cứng và
  mạng đủ tốt, khuyến nghị 1080p60 là 30Mbps mỗi chiều, ping dưới 15–30ms.
- Cài đặt phơi đúng ba núm người dùng hiểu: giới hạn băng thông (3–50Mbps, chia cho
  mọi khách), độ phân giải/fps host, codec. Mạng yếu: hạ băng thông xuống dưới mức
  đường truyền thật, hạ phân giải, hạ fps 30 — hướng dẫn chính thức nói thẳng.
- Lớp phủ chẩn đoán Ctrl+Shift+M hiện fps, khung bỏ, trễ nén, trễ giải nén, trễ
  mạng, bitrate, codec, bộ nén/giải nén đang dùng, mất gói, nghẽn. Ngưỡng hãng đưa:
  ở 60fps trễ nén/giải nén nên dưới 15ms.
- Âm thanh Opus 48kHz stereo (hoặc RAW không nén khi băng thông thừa). Màu 4:4:4
  cho chữ sắc nét là tính năng trả phí, chỉ Windows host NVIDIA/Intel qua H.265.
- Mô hình tiền: miễn phí cho cá nhân 60fps; trả phí mở 4:4:4, bút Wacom, nhiều màn
  hình, riêng tư, quản trị nhóm. Không truyền file/clipboard kiểu văn phòng — cố ý
  cắt để giữ độ trễ.

### Điểm mạnh / yếu
- Mạnh: độ trễ thấp nhất trong nhóm, cảm giác như ngồi tại máy, chẩn đoán minh bạch.
- Yếu: đòi phần cứng và mạng tốt, không host Linux/iOS, tính năng văn phòng mỏng,
  phụ thuộc tài khoản và hạ tầng signaling của hãng.

### Bài học rút ra
1. **Đo và hiện độ trễ từng chặng** (chụp/nén/mạng/giải nén/vẽ) thay một con số
   ping: người dùng tự biết lag do đâu, mình sửa đúng chỗ. Mình đã hiện độ trễ
   ping2; thêm fps thật, kích thước khung, thời gian nén phía host là rẻ.
2. **Giới hạn băng thông là núm chính**, không phải chất lượng mơ hồ: đặt trần
   Mbps theo đường truyền, encoder tự co giãn trong trần đó. Áp dụng cho JPEG hiện
   tại: trần byte/giây cho vòng gửi khung.
3. **Khung hình ở lại GPU** và nén phần cứng: phía Windows, DXGI Desktop
   Duplication thay GDI BitBlt là nâng cấp chụp hình đúng chuẩn, giảm CPU rõ rệt
   ngay cả khi vẫn nén JPEG.
4. **Cắt tính năng để giữ độ trễ** là lựa chọn có chủ đích của Parsec; với mình
   ngược lại — giữ tính năng nhưng giấu sau "Thêm" đã đúng, đừng để chúng chen vào
   đường hình.

Nguồn: https://parsec.app/blog/description-of-parsec-technology-b2738dcc3842 ;
https://support.parsec.app/hc/en-us/articles/32381352822804-Troubleshooting-Lag-Latency-and-Quality-Issues ;
https://support.parsec.app/hc/en-us/articles/32381460716180-Parsec-Connectivity-Requirements ;
https://support.parsec.app/hc/en-us/articles/32381568346644-Hardware-and-Software-Compatibility

---

## 4. Splashtop — mẫu mực về tính năng doanh nghiệp và phân quyền

### Tính năng và mô hình
- Hai dòng tách bạch như CRD nhưng ở quy mô doanh nghiệp: **Remote Access** (máy
  không người trông, streamer chạy nền) và **Remote Support/SOS** (hỗ trợ tức thời,
  mã 9 số, không cài đặt phía được hỗ trợ).
- Bảng tính năng rất đầy: truyền file kéo-thả và copy/paste file, in từ xa, khóa
  màn hình cuối phiên, màn hình đen, âm thanh bitrate cao 256/384kbps, nhiều màn
  hình (một-một, nhiều-một, nhiều-nhiều), YUV 4:4:4, H.265, chat, quay phiên,
  bảng trắng chú thích, hai kỹ thuật viên cùng vào một máy, Wake-on-LAN, khởi động
  lại từ xa, truyền file ngoài phiên, micro passthrough, chuyển hướng USB, phân
  quyền chi tiết theo người/nhóm cho từng tính năng (file, in, clipboard, 2FA),
  xác thực hai bước, xác thực thiết bị, xin phép khi kết nối, lịch truy cập.
- Bảo mật công bố: AES 256-bit, 2FA, SSO, nhật ký phiên ghi vào hệ thống ticket.
- Mô hình tiền: thuê bao theo người dùng đồng thời/máy; gần như mọi thứ hay đều sau
  tường phí, bản miễn phí rất hạn chế.

### Điểm mạnh / yếu
- Mạnh: đầy đủ nhất cho hỗ trợ kỹ thuật/doanh nghiệp, phân quyền và nhật ký bài bản,
  Android không người trông trên nhiều hãng máy.
- Yếu: đắt, giao diện quản trị nặng, không tự host, người dùng cá nhân không cần
  80% tính năng.

### Bài học rút ra
1. **Phân quyền theo tính năng trong phiên** (cho xem nhưng cấm file/clipboard/in)
   là thứ mình nên có dạng rút gọn: ba công tắc phía host — cho điều khiển, cho
   file, cho clipboard — rẻ và tăng an toàn thật khi hỗ trợ người lạ.
2. **Khóa màn hình tự động khi phiên kết thúc** và **màn hình đen tự bật khi có
   người vào**: mặc định an toàn, mình đã có lệnh khóa tay; thêm tùy chọn tự động.
3. **Truyền file ngoài phiên hình** (chỉ mở kênh file, không xem màn hình): nhẹ,
   riêng tư, đúng nhu cầu gửi tài liệu. Mình làm được trên relay hiện tại.
4. Đừng chạy theo bảng tính năng doanh nghiệp: SSO, ticket, USB redirection, lịch
   truy cập là chi phí bảo trì không đổi lấy giá trị cho người dùng cá nhân.

Nguồn: https://www.splashtop.com/api/assets/2loMy6NDsmB40nvCyHNqBU/Splashtop-Enterprise-Feature-Matrix-EN.pdf ;
https://www.splashtop.com/api/assets/6d8C2kDhwUHofM4nAgcvx0/Splashtop-Remote_Support_-_Feature-Matrix-EN.pdf

---

## 5. Bảng đối chiếu nhanh

| Khía cạnh | Chrome RD | RustDesk | Parsec | Splashtop | Điều Khiển Xa |
|---|---|---|---|---|---|
| Kết nối | Danh sách máy theo tài khoản + PIN; mã hỗ trợ 1 lần | ID 9 số + mật khẩu 1 lần/cố định | Tài khoản + danh sách máy/bạn | Streamer + mã SOS 9 số | Mã 6 số + mật khẩu, mã cố định, link mời 1 lần |
| Đường truyền | WebRTC P2P, TURN dự phòng | Đục lỗ P2P, relay hbbr dự phòng | UDP P2P + STUN | Cloud hãng | Relay WebSocket 100% |
| Codec hình | VP8/VP9 (WebRTC) | VP8/VP9/AV1 mềm, H.264/H.265 cứng | H.264/H.265 cứng bắt buộc | H.264/H.265, 4:4:4 | JPEG từng khung |
| Âm thanh | Opus | Có | Opus 48kHz stereo | Tới 384kbps, micro passthrough | PCM 16kHz mono hai chiều |
| File/clipboard | Có, cơ bản | Đầy đủ, hai khung | Gần như không | Đầy đủ + phân quyền | Có, nối tiếp, thư mục |
| Bảo mật | Tài khoản + PIN, mã hóa phiên | E2EE NaCl, khóa máy chủ | Mã hóa P2P | AES-256, 2FA, SSO | AES-GCM khóa suy từ mật khẩu |
| Tự host | Không | Có, OSS | Không | Không | Relay Cloudflare miễn phí |
| Tiền | Miễn phí | OSS miễn phí, Pro quản trị | Free cá nhân, trả phí tính năng | Thuê bao | Miễn phí hoàn toàn |

---

## 6. Bài học áp dụng, xếp ưu tiên

### Làm được miễn phí, nên làm trước
1. **Hai nhãn chế độ theo mục đích** ("Máy của tôi" / "Hỗ trợ người khác") trên mọi
   bề mặt, bỏ mọi phân loại theo thiết bị. (CRD, Splashtop)
2. **Danh bạ có trạng thái online** qua relay hiện tại + bấm là vào; QR xuất/nhập
   danh bạ chuyển máy. (CRD, RustDesk)
3. **Trackpad mode** khi điện thoại điều khiển máy tính + PWA cho web bắt phím tắt.
   (CRD)
4. **Chẩn đoán độ trễ từng chặng** hiện trong phiên: fps, trễ mạng, thời gian nén,
   kích thước khung. (Parsec)
5. **Trần băng thông Mbps** làm núm chất lượng chính, encoder tự co trong trần;
   màn hình tĩnh không gửi, vùng đổi mới gửi. (Parsec, RustDesk)
6. **Khóa phiên ECDH ngẫu nhiên**, mật khẩu chỉ xác thực; hỏi lại mỗi 30 phút với
   phiên hỗ trợ; khóa màn hình tự động cuối phiên. (RustDesk, CRD, Splashtop)
7. **Phân quyền phiên rút gọn** phía host: điều khiển / file / clipboard, ba công
   tắc. Truyền file ngoài phiên hình. (Splashtop)
8. **DXGI Desktop Duplication** thay GDI trên Windows; MediaCodec sẵn sàng cho
   H.264 trên Android. (Parsec, RustDesk)

### Làm được miễn phí nhưng là việc lớn
9. **H.264 liên khung** Android MediaCodec + Windows Media Foundation + web
   WebCodecs, giữ JPEG làm dự phòng tương thích. Giảm băng thông nhiều lần, tăng
   fps — nâng cấp cảm giác lớn nhất.
10. **WebRTC P2P trước, relay dự phòng** với STUN công cộng; TURN chỉ khi có hạ
    tầng miễn phí bền vững, không thì giữ relay Cloudflare làm đường dự phòng.
    Giảm độ trễ và phụ thuộc relay.

### Cần hạ tầng trả phí hoặc trái tiêu chí miễn phí — không làm
- VPS riêng chạy hbbs/hbbr kiểu RustDesk (thuê máy chủ, IP công cộng, mở cổng UDP).
- TURN lưu lượng lớn cho WebRTC khi đục lỗ thất bại trên diện rộng.
- Relay video toàn cầu nhiều điểm, CDN, tài khoản/SSO/2FA tập trung, quản trị nhóm,
  nhật ký doanh nghiệp, USB redirection, in từ xa thật — chi phí hạ tầng và bảo
  trì không xứng với người dùng cá nhân.

### Không học theo
- Bảng tính năng doanh nghiệp của Splashtop và menu tùy chọn dày của RustDesk:
  sức mạnh của Điều Khiển Xa là một màn hình, một mã, vào ngay.
- Bắt buộc phần cứng/mạng cao kiểu Parsec: máy yếu và mạng yếu vẫn phải dùng được,
  chất lượng tự hạ.

## Bị quên / Chưa kiểm chứng được
- Chưa cài/chạy thử bốn sản phẩm trên máy thật; mọi số liệu là hãng công bố hoặc
  tài liệu công khai, codec nội bộ của CRD/Splashtop không công bố đầy đủ.
- Giá và ranh giới miễn phí/trả phí của Parsec/Splashtop thay đổi theo thời gian,
  cần kiểm lại trước khi trích dẫn ra ngoài.
- Ước lượng giảm băng thông của H.264 so JPEG là kỳ vọng kỹ thuật chung, chưa đo
  trên chính Điều Khiển Xa.
