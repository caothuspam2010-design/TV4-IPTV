# TV4 IPTV

Ứng dụng Android TV xem IPTV tương thích từ **Android 4.4 (API 19)** đến **Android 14+ (targetSdk 34)**, sử dụng **Jetpack Media3 (ExoPlayer)**, **OkHttp + DNS dự phòng (DoH)**, **Conscrypt TLS 1.3/1.2 + Mozilla CA Bundle** và giao diện gương nổi tối ưu cho điều khiển remote.

## Tính năng chính (v3.0)

- **Bộ phát Media3 ExoPlayer & giải mã ClearKey phần mềm**: Hỗ trợ HLS (`.m3u8`), MPEG-DASH (`.mpd`), RTSP, ClearKey DRM (cả khóa trực tiếp `kid:key` lẫn URL `cleankey.php` bằng phần mềm thuần Java cho Android 4.4+), tùy chọn **Giới hạn chất lượng video tối đa (`1080p / 720p / 480p`)** và tự kết nối lại khi rớt mạng.
- **Mạng ổn định & mở kênh tức thì**:
  - Cache playlist M3U offline + nén GZIP giúp mở app hiển thị danh sách kênh ngay lập tức và tự cập nhật ngầm ở nền.
  - Tự phát lại kênh xem gần nhất khi mở app (bật/tắt trong Cài đặt).
  - DNS dự phòng (`FallbackDns` qua Cloudflare `1.1.1.1` / Google `8.8.8.8` DoH) khi DNS nhà mạng bị lỗi hoặc chặn.
- **Giao diện gương nổi (Glassmorphism), Logo kênh, EPG & Đồng hồ**:
  - Hiển thị Logo kênh (`tvg-logo`) với cache RAM/đĩa siêu nhẹ an toàn cho TV RAM thấp.
  - Tải lịch phát sóng XMLTV (`url-tvg` / EPG) hiển thị chương trình **Đang chiếu**, **thanh tiến trình** và **Tiếp theo** trên bảng OSD và danh sách kênh.
  - Hiển thị đồng hồ giờ hiện tại, huy hiệu `● LIVE` và dấu `▶` kênh đang phát.
- **Nhập nguồn IPTV bằng điện thoại (QR / Wi-Fi LAN)**:
  - Mở **Cài đặt → Nhập nguồn bằng điện thoại (QR / Wi-Fi)** để quét mã QR trên màn hình TV, dán link M3U hoặc link stream từ điện thoại và gửi thẳng lên TV.
- **Nhật ký lỗi & Tự cập nhật OTA**:
  - Tự ghi và xem/lưu/sao chép nhật ký lỗi ngay trong **Cài đặt**.
  - Tự kiểm tra bản mới qua GitHub `version.json`, tải APK và mở trình cài đặt trực tiếp trên TV.

## Build & Cấu hình nguồn riêng (tùy chọn)

Bạn có thể cấu hình thêm 1 nguồn IPTV cá nhân mà không lo lộ lên Git bằng cách thêm vào `local.properties` (đã nằm trong `.gitignore`):

```properties
tv4.extraSourceName=TenNguonRieng
tv4.extraSourceUrl=https://example.com/my-private.m3u
```

Biên dịch và chạy toàn bộ unit test + Lint:

```powershell
.\gradlew.bat testDebugUnitTest lintDebug assembleDebug
```
