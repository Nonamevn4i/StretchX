package com.vstretch.app.network.ui

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import com.vstretch.app.R
import com.vstretch.app.Ui
import com.vstretch.app.network.NetworkEngine
import com.vstretch.app.network.NetworkPrefs
import com.vstretch.app.network.Proto

/** Cài đặt Network Booster (nằm trong ExpandablePanel của trang). Mọi giá trị lưu vào [NetworkPrefs]; không có thao tác nào đổi cấu hình mạng. */
class NetworkSettingsPanel(private val a: Activity, private val toast: (String) -> Unit) {
    private val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
    private val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT
    private val p get() = NetworkEngine.prefs
    private fun dp(v: Int) = Ui.dp(a, v)

    fun build(): View {
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(4), 0, dp(4)) }
        col.addView(Ui.switchRow(a, "Hybrid Mode", if (p.hybrid) "BẬT: dùng được cả giám sát thủ công và tự động theo game" else "TẮT: chỉ giám sát thủ công", p.hybrid) {
            p.hybrid = !p.hybrid; changed()
        })
        col.addView(Ui.switchRow(a, "Balanced Monitoring", if (p.balanced) "BẬT: ping ~${p.pingMs / 1000.0} s/lần, lưu lượng ~${p.trafficMs / 1000} s/lần, Wi-Fi theo sự kiện" else "TẮT: dùng khoảng thời gian tùy chỉnh bên dưới", p.balanced) {
            p.balanced = !p.balanced; changed()
        })
        col.addView(Ui.switchRow(a, "Tự động giám sát game", "Bắt đầu phiên khi game trong danh sách ở foreground (cần Hybrid)", p.autoMonitor) {
            p.autoMonitor = !p.autoMonitor; changed()
        })
        col.addView(Ui.switchRow(a, "Tự động lưu lịch sử", "Lưu báo cáo mỗi phiên (không lưu SSID/IP)", p.autoHistory) {
            p.autoHistory = !p.autoHistory; changed()
        })

        col.addView(head("ENDPOINT ĐO"))
        col.addView(line("Endpoint chung", "${p.host}:${p.port}") {
            prompt("Endpoint chung (host:port)", "${p.host}:${p.port}", InputType.TYPE_CLASS_TEXT) { s ->
                val i = s.lastIndexOf(':')
                val host = (if (i > 0) s.substring(0, i) else s).trim()
                val port = if (i > 0) s.substring(i + 1).trim().toIntOrNull() else p.port
                if (host.isBlank() || port == null || port !in 1..65535) toast("⚠ Định dạng host:port không hợp lệ")
                else { p.host = host; p.port = port; changed(); toast("Đã lưu endpoint — áp dụng từ phiên giám sát kế tiếp") }
            }
        })
        val tcp = p.proto == Proto.TCP_CONNECT
        val choices = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, 0) }
        choices.addView(Ui.choice(a, "TCP connect", tcp, "net_proto:tcp") { p.proto = Proto.TCP_CONNECT; changed() }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { setMargins(0, 0, dp(6), 0) })
        choices.addView(Ui.choice(a, "UDP echo", !tcp, "net_proto:udp") { p.proto = Proto.UDP_ECHO; changed() }, LinearLayout.LayoutParams(0, WRAP, 1f))
        col.addView(choices)
        col.addView(Ui.tv(a,
            if (tcp) "TCP connect đo thời gian bắt tay TCP tới endpoint — KHÔNG đo được mất gói (hiển thị N/A). Không phải ping tới máy chủ game."
            else "UDP echo cần một máy chủ echo UDP thật tại host:port; nếu máy chủ không echo lại, mọi lần đo sẽ tính là mất gói.",
            11f, Ui.DIM).apply { setPadding(0, dp(6), 0, 0) })
        col.addView(line("Timeout mỗi lần đo", "${p.timeoutMs} ms") { number("Timeout (ms)", p.timeoutMs, 300, 5000) { p.timeoutMs = it; changed() } })

        if (!p.balanced) {
            col.addView(head("KHOẢNG THỜI GIAN TÙY CHỈNH"))
            col.addView(line("Ping mỗi", "${p.customPingMs} ms") { number("Chu kỳ ping (ms)", p.customPingMs, 1000, 30000) { p.customPingMs = it; changed() } })
            col.addView(line("Lưu lượng/Wi-Fi mỗi", "${p.customTrafficMs} ms") { number("Chu kỳ lưu lượng (ms)", p.customTrafficMs, 3000, 60000) { p.customTrafficMs = it; changed() } })
        }

        col.addView(head("NGƯỠNG ĐÁNH GIÁ (tham khảo, không phải chuẩn cho mọi game)"))
        col.addView(line("Wi-Fi yếu khi RSSI ≤", "${p.rssiWeak} dBm") { number("RSSI yếu (dBm, âm)", p.rssiWeak, -100, -40) { p.rssiWeak = it; changed() } })
        col.addView(line("Jitter 'khá' từ", "${p.jitterFairMs} ms") { number("Jitter khá (ms)", p.jitterFairMs, 2, 200) { p.jitterFairMs = it; changed() } })
        col.addView(line("Jitter 'không ổn định' từ", "${p.jitterBadMs} ms") { number("Jitter xấu (ms)", p.jitterBadMs, 5, 500) { p.jitterBadMs = it; changed() } })
        col.addView(line("Ping cao từ", "${p.pingHighMs} ms") { number("Ping cao (ms)", p.pingHighMs, 20, 1000) { p.pingHighMs = it; changed() } })
        col.addView(line("Đo thất bại 'khá' từ", "${p.failFairPct}%") { number("Tỉ lệ thất bại khá (%)", p.failFairPct, 1, 50) { p.failFairPct = it; changed() } })
        col.addView(line("Đo thất bại 'xấu' từ", "${p.failBadPct}%") { number("Tỉ lệ thất bại xấu (%)", p.failBadPct, 2, 90) { p.failBadPct = it; changed() } })
        col.addView(line("Lưu lượng tăng: ngưỡng sàn", "${p.spikeFloorKBps} KB/s") { number("Ngưỡng sàn (KB/s)", p.spikeFloorKBps, 64, 102400) { p.spikeFloorKBps = it; changed() } })
        col.addView(line("Lưu lượng tăng: gấp mức nền", "×${p.spikeMult}") { number("Hệ số so với mức nền", p.spikeMult, 2, 20) { p.spikeMult = it; changed() } })
        col.addView(Ui.btn(a, "Khôi phục cài đặt mặc định", Ui.GRAY) { confirmReset() }, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(10) })
        return col
    }

    private fun changed() { NetworkEngine.onSettingsChanged() }

    private fun head(s: String) = Ui.tv(a, s, 10f, Ui.DIM, true).apply { letterSpacing = 0.1f; setPadding(0, dp(14), 0, dp(4)) }

    private fun line(label: String, value: String, onClick: () -> Unit): View = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, dp(6))
        gravity = android.view.Gravity.CENTER_VERTICAL
        addView(Ui.tv(a, label, 13f, Ui.MUTED), LinearLayout.LayoutParams(0, WRAP, 1f))
        addView(Ui.btn(a, value, Ui.GRAY) { onClick() }, LinearLayout.LayoutParams(WRAP, WRAP))
    }

    private fun prompt(title: String, initial: String, type: Int, onOk: (String) -> Unit) {
        val input = EditText(a).apply {
            setText(initial); setSingleLine(); inputType = type
            setTextColor(Ui.TEXT); setHintTextColor(Ui.DIM)
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        AlertDialog.Builder(a, R.style.StretchX_Dialog).setTitle(title).setView(input)
            .setPositiveButton("Lưu") { _, _ -> onOk(input.text.toString()) }
            .setNegativeButton("Hủy", null).show()
    }

    private fun number(title: String, cur: Int, min: Int, max: Int, onOk: (Int) -> Unit) {
        prompt("$title [$min…$max]", cur.toString(), InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED) { s ->
            val v = s.trim().toIntOrNull()
            if (v == null || v < min || v > max) toast("⚠ Giá trị phải trong khoảng $min…$max") else onOk(v)
        }
    }

    private fun confirmReset() {
        AlertDialog.Builder(a, R.style.StretchX_Dialog).setTitle("Khôi phục cài đặt mặc định?")
            .setMessage("Không xóa danh sách game hay lịch sử.")
            .setPositiveButton("Khôi phục") { _, _ ->
                p.hybrid = true; p.balanced = true; p.autoMonitor = true; p.autoHistory = true
                p.host = "1.1.1.1"; p.port = 443; p.proto = Proto.TCP_CONNECT; p.timeoutMs = 1500
                p.customPingMs = NetworkPrefs.BAL_PING_MS; p.customTrafficMs = NetworkPrefs.BAL_TRAFFIC_MS
                p.rssiWeak = -75; p.rssiFluctDb = 6; p.jitterFairMs = 15; p.jitterBadMs = 40
                p.failFairPct = 2; p.failBadPct = 8; p.pingHighMs = 100; p.spikeFloorKBps = 512; p.spikeMult = 4
                changed(); toast("Đã khôi phục cài đặt mặc định")
            }
            .setNegativeButton("Hủy", null).show()
    }
}
