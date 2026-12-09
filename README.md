# TV4 IPTV

Ứng dụng Android TV xem IPTV tương thích từ **Android 4.4 (API 19)** đến **Android 14+ (targetSdk 34)**, sử dụng **Jetpack Media3 (ExoPlayer)** và giao diện TV chia cột tối ưu cho điều khiển remote.

## Tính năng chính

- **Bộ phát Media3 ExoPlayer**: Hỗ trợ HLS (`.m3u8`), MPEG-DASH (`.mpd`), RTSP, HTTP/HTTPS progressive, tự chuyển giao thức redirect, hỗ trợ TLS 1.2 trên Android 4.4 và tự kết nối lại khi rớt mạng (tối đa 3 lần).
- **Giao diện gương nổi (Glassmorphism) & tự ẩn**: Thanh điều khiển và bảng kênh thu gọn (`270dp`) thiết kế dạng kính mờ nổi trực tiếp lên nền phát toàn màn hình; tự động ẩn sau 7 giây khi đang phát.
- **Điều khiển remote D-pad**:
  - **Lên / Xuống** (hoặc **Channel +/-**) khi đang xem toàn màn hình: chuyển kênh nhanh kèm bảng thông tin OSD.
  - **OK / Trái / Menu / Back** khi đang xem toàn màn hình: mở lại danh sách kênh.
  - **Phải** trong danh sách kênh: chuyển nhanh sang toàn màn hình.
  - **Giữ OK** (hoặc nút `★`): thêm/bỏ kênh Yêu thích.
- **Nút Cài đặt, Cập nhật & Nhật ký lỗi**:
  - **Cập nhật**: tải mới danh sách kênh không qua cache từ nguồn đang chọn.
  - **Cài đặt**: gom gọn **Phát link trực tiếp**, **Nguồn IPTV**, **Nguồn M3U (Thêm / Tải link)**, bật/tắt **Ghi nhật ký lỗi**, **Xem nhật ký lỗi** và **Cập nhật ứng dụng** (tự kiểm tra `version.json`, tải APK mới và mở trình cài đặt trực tiếp trên TV).

## Tự động cập nhật qua GitHub

- **Repository**: `https://github.com/caothuspam2010-design/TV4-IPTV`
- **Link `version.json` mặc định (đã gắn sẵn trong app từ v2.10)**: `https://raw.githubusercontent.com/caothuspam2010-design/TV4-IPTV/main/version.json`
- **Trang tải bản phát hành (Releases)**: `https://github.com/caothuspam2010-design/TV4-IPTV/releases`

### Quy trình phát hành bản mới

1. Tăng `versionCode` và `versionName` trong `app/build.gradle` (giữ nguyên `applicationId 'com.tv44.iptv'`, `versionCode` mới phải lớn hơn bản cũ và build bằng cùng keystore).
2. Chạy `.\gradlew.bat testDebugUnitTest assembleDebug` để tạo file `TV4-IPTV-v<versionName>.apk`.
3. Cập nhật `version.json` (và `update/version.json`) với `versionCode`, `versionName`, `apkUrl`, `changelog` mới rồi commit & push lên nhánh `main`.
4. Tạo GitHub Release với tag `v<versionName>` và đính kèm file `TV4-IPTV-v<versionName>.apk` (hoặc dùng `gh release create v<versionName> TV4-IPTV-v<versionName>.apk`).
5. Trên TV đang dùng bản `v2.10` trở lên, app sẽ tự kiểm tra `version.json` khi mở hoặc khi vào **Cài đặt → Cập nhật ứng dụng**. (Với các bản cũ `v2.6`–`v2.9`, chỉ cần dán link `https://raw.githubusercontent.com/caothuspam2010-design/TV4-IPTV/main/version.json` một lần trong **Cài đặt → Cập nhật ứng dụng**.)

## Build & Chạy ứng dụng

Mở thư mục bằng Android Studio (hoặc chạy Gradle wrapper với JDK 11+ và `ANDROID_HOME` trỏ tới Android SDK):

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
```
