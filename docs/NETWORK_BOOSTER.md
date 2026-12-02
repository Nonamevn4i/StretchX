# Network Booster (trang "Mạng")

Trang chẩn đoán chất lượng mạng tích hợp vào StretchX. **Không có nút "Boost"**: ứng dụng chỉ đo, phân tích và đề xuất; không đổi DNS/TCP-IP/router, không chặn mạng ứng dụng khác, không root/Shizuku/VPN/Accessibility.

## Chế độ
* **Hybrid** (mặc định ON): Thủ công + Tự động cùng tồn tại nhưng chỉ có **một phiên**; mỗi nguồn (`Source.MANUAL/AUTO`) giữ phiên sống, phiên kết thúc khi không còn nguồn nào.
* **Balanced** (mặc định ON): ping ~2,5 s, lưu lượng + RSSI ~7 s, Wi-Fi theo `NetworkCallback`; không speed test, không quét Wi-Fi. Tắt Balanced -> dùng khoảng thời gian tùy chỉnh.

## API Android thực tế dùng
`Socket.connect` / `DatagramSocket` (đo RTT), `ConnectivityManager.registerDefaultNetworkCallback`, `NetworkCapabilities`, `WifiManager.connectionInfo` (RSSI/tần số/link speed), `TrafficStats`, `NetworkStatsManager.querySummary` (Wi-Fi, cần Usage Access), `UsageStatsManager.queryEvents` (game foreground, cần Usage Access), foreground service `specialUse`.

## Độ tin cậy của số đo
* Ping = thời gian bắt tay **TCP** tới endpoint (mặc định 1.1.1.1:443), không phải ICMP và **không phải máy chủ game**. Có thể đặt endpoint riêng cho từng game.
* **Packet loss**: chỉ khi dùng UDP echo (máy chủ echo thật); với TCP luôn hiển thị **N/A**.
* Jitter = |RTTᵢ − RTTᵢ₋₁| giữa hai lần đo thành công liên tiếp (ms).
* Lưu lượng = tổng thiết bị (TrafficStats); không biết ứng dụng nào truyền. Top ứng dụng (ước tính) chỉ có khi cấp Usage Access.
* Ngưỡng Stable/Fair/Unstable chỉnh được; chỉ mang tính tham khảo.

## Quyền mới
`INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`; tùy chọn: `PACKAGE_USAGE_STATS` (người dùng tự bật), `ACCESS_FINE_LOCATION` (chỉ để đọc SSID; không lưu). Từ chối quyền không làm hỏng trang.

## Giới hạn Android 16
* Foreground service chỉ khởi chạy được khi app đang hiển thị; nếu bị từ chối, giám sát chỉ chạy khi app mở (trang ghi chú rõ).
* Tự động theo game cần Usage Access; game chạy bằng phiên StretchX vẫn được nhận mà không cần quyền.
* RSSI/tần số/link speed có thể bị Android giới hạn -> hiển thị "Không đọc được".
* Nút Dừng trên thông báo ngừng chờ game cho tới khi mở lại ứng dụng.

## File
`network/` — `NetModels`, `NetworkPrefs`, `NetworkEngine`, `NetworkBoosterService`; `monitor/` (Ping, Jitter, Traffic), `wifi/WifiMonitor`, `optimizer/OptimizationAdvisor`, `gaming/GameWatcher`, `history/NetworkHistory`, `permission/NetworkPermissionManager`, `ui/` (NetworkPage, NetworkChartView, NetworkSettingsPanel). Sửa: `MainActivity.kt` (+trang thứ 7), `AndroidManifest.xml`; thêm `res/drawable/ic_nav_network.xml`.
