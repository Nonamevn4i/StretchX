package com.vstretch.app.network.optimizer

import com.vstretch.app.network.NetworkPrefs
import com.vstretch.app.network.Proto
import com.vstretch.app.network.Stability
import com.vstretch.app.network.WifiSnap

enum class Level { OK, INFO, WARN, BAD }

class Finding(val level: Level, val title: String, val cause: String, val advice: String)

class DiagInput(
    val connected: Boolean,
    val validated: Boolean,
    val wifi: WifiSnap?,
    val samples: Int,
    val avgRtt: Float,
    val avgJitter: Float,
    val failRate: Float,
    val rssiStdev: Float?,
    val recentInterruptions: Int,
    val trafficKnown: Boolean,
    val trafficSpike: Boolean,
    val proto: Proto,
    val lossPct: Float?
)

class Diagnosis(val t: Long, val stability: Stability, val findings: List<Finding>)

/**
 * Chẩn đoán + đề xuất, hoàn toàn dựa trên số liệu đã đo. KHÔNG thay đổi bất kỳ cấu hình mạng nào và không hứa "tăng tốc".
 * Ngưỡng lấy từ [NetworkPrefs] (chỉnh được), chỉ mang tính tham khảo — mỗi game có độ nhạy khác nhau.
 */
object OptimizationAdvisor {
    fun diagnose(i: DiagInput, p: NetworkPrefs, now: Long = System.currentTimeMillis()): Diagnosis {
        val f = ArrayList<Finding>()
        val rssi = i.wifi?.rssi
        val wifiOn = i.wifi?.isWifi == true
        var bad = false; var fair = false

        if (!i.connected) {
            return Diagnosis(now, Stability.UNSTABLE, listOf(Finding(Level.BAD, "Mất kết nối mạng",
                "Thiết bị không có mạng mặc định.", "Kiểm tra Wi-Fi đã bật và đang kết nối với router; thử kết nối lại.")))
        }
        if (!i.validated) {
            fair = true
            f.add(Finding(Level.WARN, "Hệ thống chưa xác nhận có Internet",
                "Đã kết nối mạng nhưng Android chưa xác nhận truy cập Internet (có thể là cổng đăng nhập, router mất WAN hoặc DNS lỗi).",
                "Mở trình duyệt kiểm tra, khởi động lại router hoặc kiểm tra đường truyền của nhà mạng."))
        }
        if (i.recentInterruptions > 0) {
            bad = true
            f.add(Finding(Level.BAD, "Mất/đổi kết nối ${i.recentInterruptions} lần gần đây",
                "Mạng mặc định đã bị ngắt trong cửa sổ theo dõi.", "Di chuyển gần router hơn, kiểm tra router có quá tải hoặc tự khởi động lại không."))
        }
        if (rssi != null && wifiOn && rssi <= p.rssiWeak) {
            fair = true
            f.add(Finding(Level.WARN, "Tín hiệu Wi-Fi yếu ($rssi dBm)",
                "RSSI thấp hơn ngưỡng ${p.rssiWeak} dBm.",
                "Di chuyển gần router hơn, hạn chế vật cản, kiểm tra router có phát băng 5 GHz/6 GHz không."))
        }
        val rs = i.rssiStdev
        if (rs != null && wifiOn && rs >= p.rssiFluctDb) {
            fair = true
            f.add(Finding(Level.WARN, "Tín hiệu Wi-Fi dao động (±${"%.1f".format(rs)} dB)",
                "RSSI thay đổi mạnh giữa các lần đo gần nhau.", "Tránh để vật cản/người di chuyển giữa máy và router; thử đổi kênh hoặc băng tần trên router."))
        }
        if (i.samples < 5) {
            f.add(Finding(Level.INFO, "Chưa đủ dữ liệu độ trễ", "Mới có ${i.samples} mẫu đo.", "Giữ giám sát thêm vài chục giây để có đánh giá đáng tin."))
        } else {
            val j = i.avgJitter
            if (!j.isNaN() && j >= p.jitterBadMs) {
                bad = true
                f.add(Finding(Level.BAD, "Jitter cao (${"%.1f".format(j)} ms)", "Độ trễ dao động mạnh giữa các lần đo liên tiếp.",
                    "Kiểm tra router và các thiết bị/ứng dụng đang dùng mạng, tạm dừng tải xuống nền."))
            } else if (!j.isNaN() && j >= p.jitterFairMs) {
                fair = true
                f.add(Finding(Level.WARN, "Jitter hơi cao (${"%.1f".format(j)} ms)", "Độ trễ dao động rõ rệt.", "Kiểm tra router và tải mạng nền."))
            }
            val fr = i.failRate * 100f
            if (fr >= p.failBadPct) {
                bad = true
                f.add(Finding(Level.BAD, "Nhiều lần đo thất bại (${"%.0f".format(fr)}%)",
                    if (i.proto == Proto.UDP_ECHO) "Mất gói UDP tới máy chủ echo." else "Kết nối TCP tới endpoint kiểm tra thường xuyên thất bại/hết hạn (đây không phải số liệu mất gói).",
                    "Kiểm tra tín hiệu Wi-Fi, router và đường truyền; thử endpoint khác trong Cài đặt."))
            } else if (fr >= p.failFairPct) {
                fair = true
                f.add(Finding(Level.WARN, "Có lần đo thất bại (${"%.0f".format(fr)}%)", "Một số lần thăm dò hết thời gian chờ.", "Theo dõi thêm; nếu tăng, kiểm tra Wi-Fi và router."))
            }
            val ping = i.avgRtt
            if (!ping.isNaN() && ping >= p.pingHighMs) {
                fair = true
                val strong = rssi != null && rssi > p.rssiWeak + 10
                f.add(Finding(Level.WARN, "Ping tới endpoint cao (${"%.0f".format(ping)} ms)",
                    if (strong) "Wi-Fi mạnh mà ping vẫn cao: nhiều khả năng vấn đề nằm ở đường truyền ra Internet hoặc endpoint kiểm tra, không phải ở tín hiệu Wi-Fi."
                    else "Có thể do tín hiệu Wi-Fi/tải mạng hoặc đường truyền xa.",
                    "Đo lại bằng endpoint khác; nếu chỉ riêng game bị lag, nguyên nhân có thể ở máy chủ game — ứng dụng không đo được điều đó."))
            }
        }
        if (i.trafficSpike) {
            fair = true
            f.add(Finding(Level.WARN, "Lưu lượng mạng tăng bất thường",
                "Tốc độ tải tổng của thiết bị vượt xa mức nền (có thể do game tải dữ liệu, cập nhật hoặc ứng dụng nền).",
                "Mở trang Mạng → Lưu lượng nền, xem ứng dụng đang truyền (cần Usage Access), tạm dừng cập nhật/đồng bộ khi chơi."))
        }
        if (!i.trafficKnown) f.add(Finding(Level.INFO, "Chưa có dữ liệu lưu lượng", "Chưa đo được lưu lượng.", "Bắt đầu giám sát để theo dõi."))
        if (i.lossPct == null) f.add(Finding(Level.INFO, "Packet loss: N/A", "Phép đo TCP không phát hiện được mất gói.",
            "Muốn đo mất gói cần máy chủ echo UDP thật (cấu hình trong Cài đặt)."))
        else if (i.lossPct > 0f) {
            fair = true
            f.add(Finding(Level.WARN, "Mất gói UDP ${"%.1f".format(i.lossPct)}%", "Một số datagram không được echo lại.", "Kiểm tra Wi-Fi/router; so sánh với endpoint khác."))
        }

        val stab = when {
            i.samples < 5 && !bad -> Stability.UNKNOWN
            bad -> Stability.UNSTABLE
            fair -> Stability.FAIR
            else -> Stability.STABLE
        }
        if (stab == Stability.STABLE) f.add(0, Finding(Level.OK, "Không phát hiện bất thường",
            "Các số liệu đã đo nằm trong ngưỡng tham khảo.", "Lưu ý: đo tới endpoint kiểm tra, không phản ánh chắc chắn chất lượng tới máy chủ game."))
        return Diagnosis(now, stab, f)
    }
}
