package com.vstretch.app.network.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.vstretch.app.Games
import com.vstretch.app.R
import com.vstretch.app.SurfaceDrawable
import com.vstretch.app.Ui
import com.vstretch.app.motion.ExpandablePanel
import com.vstretch.app.motion.GlowCard
import com.vstretch.app.motion.LinkState
import com.vstretch.app.motion.PulseDot
import com.vstretch.app.network.EvType
import com.vstretch.app.network.GameNetProfile
import com.vstretch.app.network.NetFormat
import com.vstretch.app.network.NetEvent
import com.vstretch.app.network.NetworkEngine
import com.vstretch.app.network.Proto
import com.vstretch.app.network.Source
import com.vstretch.app.network.Stability
import com.vstretch.app.network.history.NetworkHistory
import com.vstretch.app.network.history.SessionRecord
import com.vstretch.app.network.optimizer.Diagnosis
import com.vstretch.app.network.optimizer.Level
import com.vstretch.app.network.permission.NetworkPermissionManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Trang "Mạng" (Network Booster). Chỉ dựng giao diện từ [NetworkEngine]; không đo mạng trong UI.
 *  - cards(): dựng lại toàn bộ khi bố cục/trạng thái đổi (Engine.onStructure).
 *  - refreshLive(): cập nhật tại chỗ các số liệu/biểu đồ khi có mẫu mới (Engine.onLive) — không dựng lại trang.
 */
class NetworkPage(private val a: Activity, private val toast: (String) -> Unit) {
    private val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
    private val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT
    private val eng = NetworkEngine
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val dateFmt = SimpleDateFormat("dd/MM HH:mm", Locale.US)
    private val settings = NetworkSettingsPanel(a, toast)
    private val live = ArrayList<() -> Unit>()
    private var selectedId: String? = null

    private fun dp(v: Int) = Ui.dp(a, v)

    fun cards(): List<View> {
        eng.init(a)
        live.clear()
        val list = ArrayList<View>()
        list.add(headerCard())
        list.add(healthCard())
        list.add(chartCard())
        list.add(advisorCard())
        list.add(wifiCard())
        list.add(trafficCard())
        list.add(gamesCard())
        list.add(historyCard())
        list.add(permissionCard())
        list.add(settingsCard())
        return list
    }

    /** Cập nhật tại chỗ (không dựng lại trang -> không làm mất thao tác chạm/cuộn). */
    fun refreshLive() { live.forEach { it() } }

    // ------------------------------------------------------------------ helpers (cùng phong cách AudioPage)

    private fun card(title: String, vararg views: View) = GlowCard(a).apply {
        orientation = LinearLayout.VERTICAL
        background = Ui.panel(context)
        setPadding(dp(18), dp(16), dp(18), dp(16))
        layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(dp(5), dp(5), dp(5), dp(5)) }
        addView(Ui.title(context, title))
        views.forEach { addView(it) }
    }

    private fun row(vararg v: View) = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0)
        v.forEach { addView(it, LinearLayout.LayoutParams(0, WRAP, 1f).apply { setMargins(dp(3), 0, dp(3), 0) }) }
    }

    private fun note(s: String, color: Int = Ui.MUTED) = Ui.tv(a, s, 12f, color).apply { setPadding(0, dp(8), 0, 0) }

    private fun badge(text: String, color: Int) = Ui.tv(a, text, 10f, color, true).apply {
        letterSpacing = 0.08f
        setPadding(dp(8), dp(3), dp(8), dp(3))
        background = SurfaceDrawable(0x1FFFFFFF, color and 0x00FFFFFF or 0x66000000, dp(1).toFloat(), dp(8).toFloat())
    }

    private fun head(s: String) = Ui.tv(a, s, 10f, Ui.DIM, true).apply { letterSpacing = 0.1f; setPadding(0, dp(12), 0, dp(4)) }

    /** Ô số liệu có hai dòng (giá trị + chú thích), tự cập nhật nhờ [fn]. */
    private fun metric(label: String, fn: () -> Triple<String, Int, String>): View {
        val v = Ui.tv(a, "—", 15f, Ui.TEXT, true).apply { maxLines = 1 }
        val s = Ui.tv(a, "", 11f, Ui.DIM).apply { maxLines = 3 }
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = SurfaceDrawable(Ui.SURFACE_HI, Ui.LINE, dp(1).toFloat(), dp(12).toFloat())
            addView(Ui.tv(a, label, 10f, Ui.DIM, true).apply { letterSpacing = 0.1f })
            addView(v, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(4) })
            addView(s, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(2) })
        }
        val upd = {
            val (t, c, sub) = fn()
            v.text = t; v.setTextColor(c); s.text = sub; s.visibility = if (sub.isEmpty()) View.GONE else View.VISIBLE
        }
        upd()
        live.add(upd)
        return box
    }

    private fun grid(tiles: List<View>): View = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        tiles.chunked(2).forEach { pair ->
            addView(LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL
                pair.forEach { t -> addView(t, LinearLayout.LayoutParams(0, WRAP, 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }) }
                if (pair.size == 1) addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
            }, LinearLayout.LayoutParams(MATCH, WRAP))
        }
    }

    private fun at(ms: Long) = if (ms <= 0L) "—" else clock.format(Date(ms))

    private fun stabLook(s: Stability?) = when (s) {
        Stability.STABLE -> "Ổn định" to Ui.OK
        Stability.FAIR -> "Tạm ổn" to Ui.WARN
        Stability.UNSTABLE -> "Không ổn định" to Ui.ERR
        else -> "Chưa rõ" to Ui.DIM
    }

    private fun labelOf(pkg: String?) = if (pkg == null) "Thủ công" else eng.label(pkg)

    // ------------------------------------------------------------------ 1. Header

    private fun headerCard(): View {
        val c = card("NETWORK BOOSTER")
        val dot = PulseDot(a)
        val status = Ui.tv(a, "", 13f, Ui.TEXT, true)
        val mon = Ui.tv(a, "", 12f, Ui.MUTED)
        c.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(dot, LinearLayout.LayoutParams(dp(18), dp(18)))
            addView(status, LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(8) })
        })
        c.addView(mon.apply { setPadding(0, dp(6), 0, 0) })
        val p = eng.prefs
        c.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10), 0, 0)
            addView(badge(if (p.hybrid) "HYBRID ON" else "HYBRID OFF", if (p.hybrid) Ui.PINK else Ui.DIM))
            addView(View(a), LinearLayout.LayoutParams(dp(6), 1))
            addView(badge(if (p.balanced) "BALANCED ON" else "CUSTOM", if (p.balanced) Ui.OK else Ui.WARN))
            addView(View(a), LinearLayout.LayoutParams(dp(6), 1))
            addView(badge(if (eng.armed) "AUTO: CHỜ GAME" else "AUTO OFF", if (eng.armed) Ui.OK else Ui.DIM))
        })
        val upd = {
            val w = eng.wifi
            when {
                w == null -> { dot.setState(LinkState.CONNECTING); status.text = "Đang đọc trạng thái mạng…"; status.setTextColor(Ui.MUTED) }
                !w.connected -> { dot.setState(LinkState.DISCONNECTED); status.text = "Mất kết nối mạng"; status.setTextColor(Ui.ERR) }
                !w.validated -> { dot.setState(LinkState.CONNECTING); status.text = "${transportName(w.transport)} đã kết nối · chưa xác nhận có Internet"; status.setTextColor(Ui.WARN) }
                else -> { dot.setState(LinkState.CONNECTED); status.text = "${transportName(w.transport)} đã kết nối · Internet OK"; status.setTextColor(Ui.OK) }
            }
            if (eng.sessionActive) {
                val src = eng.sources.joinToString(" + ") { if (it == Source.MANUAL) "Thủ công" else "Tự động" }
                mon.text = "● ĐANG GIÁM SÁT · ${NetFormat.dur(System.currentTimeMillis() - eng.sessionStart)} · $src" +
                    (eng.sessionGame?.let { " · ${eng.label(it)}" } ?: "") + "\nEndpoint: ${eng.endpoint?.label() ?: "—"}"
                mon.setTextColor(Ui.OK)
            } else {
                mon.text = "○ Chưa giám sát — không có tác vụ mạng nào đang chạy."
                mon.setTextColor(Ui.MUTED)
            }
        }
        upd(); live.add(upd)

        val manual = eng.manualActive()
        val startStop = Ui.btn(a, if (manual) "Dừng giám sát" else "Bắt đầu giám sát", if (manual) Ui.GRAY else Ui.PINK) {
            if (manual) { eng.stopManual(); toast(if (eng.sessionActive) "Đã tắt nguồn thủ công — phiên vẫn chạy do tự động" else "Đã dừng giám sát") }
            else { eng.startManual(); toast("Đã bắt đầu giám sát thủ công") }
        }
        val check = Ui.btn(a, if (eng.checkRunning) "Đang kiểm tra…" else "Kiểm tra mạng", Ui.GRAY) {
            if (!eng.checkRunning) { eng.runCheck(); toast("Đang đo nhanh (~2 giây)…") }
        }
        c.addView(row(startStop, check))
        if (eng.sessionActive && manual && Source.AUTO in eng.sources) c.addView(note("Phiên đang dùng chung cho cả Thủ công và Tự động — chỉ kết thúc khi cả hai đều tắt.", Ui.DIM))
        if (eng.serviceNote.isNotEmpty()) c.addView(note("⚠ ${eng.serviceNote}", Ui.WARN))
        return c
    }

    private fun transportName(t: String) = when (t) {
        "WIFI" -> "Wi-Fi"; "CELLULAR" -> "Di động"; "ETHERNET" -> "Ethernet"; else -> "Mạng"
    }

    // ------------------------------------------------------------------ 2. Network Health

    private fun healthCard(): View {
        val c = card("Chất lượng kết nối")
        val tiles = ArrayList<View>()
        tiles.add(metric("PING") {
            val j = eng.jitter
            if (j == null || j.sent == 0) Triple("—", Ui.DIM, if (eng.sessionActive) "Đang đo…" else "Bắt đầu giám sát để đo")
            else {
                val trend = when (j.trend()) { 1 -> "↑ tăng"; -1 -> "↓ giảm"; else -> "→ ổn định" }
                val cur = j.lastRtt
                Triple(if (cur.isNaN()) "Lỗi" else NetFormat.ms(cur), if (cur.isNaN()) Ui.ERR else Ui.TEXT,
                    "TB ${NetFormat.ms(j.avgRtt)} · min ${NetFormat.ms(j.minRtt)} · max ${NetFormat.ms(j.maxRtt)}\n$trend")
            }
        })
        tiles.add(metric("JITTER") {
            val j = eng.jitter
            if (j == null || j.sent == 0) Triple("—", Ui.DIM, "|RTTᵢ − RTTᵢ₋₁| giữa 2 lần đo thành công liên tiếp")
            else Triple(NetFormat.ms(j.jitterNow), Ui.TEXT, "TB ${NetFormat.ms(j.avgJitter)} (tính từ các cặp mẫu liên tiếp)")
        })
        tiles.add(metric("PACKET LOSS") {
            val j = eng.jitter
            val l = j?.lossPct
            when {
                l != null -> Triple(String.format(Locale.US, "%.1f%%", l), if (l > 0f) Ui.WARN else Ui.OK, "UDP echo: ${j?.failed}/${j?.sent} gói không được echo lại")
                else -> Triple("N/A", Ui.DIM, "TCP không đo được mất gói; cần máy chủ echo UDP")
            }
        })
        tiles.add(metric("ỔN ĐỊNH") {
            val d = if (eng.sessionActive) eng.diagnosis else eng.check
            val (t, col) = stabLook(d?.stability)
            Triple(t, col, if (eng.sessionActive) "30 mẫu gần nhất" else if (d != null) "Từ lần kiểm tra lúc ${at(d.t)}" else "Chưa có dữ liệu")
        })
        tiles.add(metric("WI-FI") {
            val w = eng.wifi
            if (w == null || !w.connected) Triple("—", Ui.DIM, "Không có kết nối")
            else if (!w.isWifi) Triple(transportName(w.transport), Ui.TEXT, "Không phải Wi-Fi")
            else if (w.rssi == null) Triple("Không đọc được", Ui.WARN, "Android không trả về RSSI")
            else Triple("${w.rssi} dBm", rssiColor(w.rssi), (w.band() ?: "") + (w.linkMbps?.let { " · $it Mbps" } ?: ""))
        })
        tiles.add(metric("LẦN ĐO LỖI") {
            val j = eng.jitter
            if (j == null || j.sent == 0) Triple("—", Ui.DIM, "")
            else Triple("${j.failed}/${j.sent}", if (j.failed == 0) Ui.OK else Ui.WARN, eng.lastProbeError ?: "")
        })
        c.addView(grid(tiles))
        c.addView(note("Ping = thời gian bắt tay tới endpoint kiểm tra (${eng.prefs.globalEndpoint().label()}), không phải ping tới máy chủ game. Ngưỡng đánh giá chỉ để tham khảo.", Ui.DIM))
        return c
    }

    private fun rssiColor(r: Int) = if (r > -60) Ui.OK else if (r > eng.prefs.rssiWeak) Ui.WARN else Ui.ERR

    // ------------------------------------------------------------------ 3. Live chart

    private fun chartCard(): View {
        val c = card("Biểu đồ trực tiếp")
        val ping = NetworkChartView(a)
        val jit = NetworkChartView(a)
        c.addView(head("PING (ms) — chấm đỏ = lần đo thất bại"))
        c.addView(ping, LinearLayout.LayoutParams(MATCH, WRAP))
        c.addView(head("JITTER (ms)"))
        c.addView(jit, LinearLayout.LayoutParams(MATCH, WRAP))
        val upd = {
            ping.set(eng.pingSeries.toFloatArray(), Ui.PINK, "ms", eng.prefs.pingHighMs.toFloat())
            jit.set(eng.jitterSeries.toFloatArray(), Ui.PINK_SOFT, "ms", eng.prefs.jitterFairMs.toFloat(), markGaps = false)
        }
        upd(); live.add(upd)
        c.addView(note("Hiển thị tối đa 120 mẫu gần nhất. Đường nét đứt là ngưỡng tham khảo trong Cài đặt.", Ui.DIM))
        return c
    }

    // ------------------------------------------------------------------ 4. Optimization Advisor

    private fun advisorCard(): View {
        val c = card("Chẩn đoán & đề xuất")
        val d: Diagnosis? = if (eng.sessionActive && eng.diagnosis != null) eng.diagnosis else eng.check
        if (d == null) {
            c.addView(note("Chưa có chẩn đoán. Bấm “Kiểm tra mạng” (đo nhanh ~2 giây) hoặc bắt đầu giám sát để có đánh giá dựa trên số liệu thật.", Ui.MUTED))
        } else {
            val (t, col) = stabLook(d.stability)
            c.addView(LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                addView(badge(t.uppercase(Locale.ROOT), col))
                addView(Ui.tv(a, "  ${if (eng.sessionActive) "đang giám sát" else "kiểm tra lúc ${at(d.t)}"}", 12f, Ui.DIM))
            })
            d.findings.forEach { f ->
                val lc = when (f.level) { Level.OK -> Ui.OK; Level.INFO -> Ui.MUTED; Level.WARN -> Ui.WARN; Level.BAD -> Ui.ERR }
                val g = when (f.level) { Level.OK -> "✓"; Level.INFO -> "·"; Level.WARN -> "!"; Level.BAD -> "✕" }
                c.addView(LinearLayout(a).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, dp(10), 0, 0)
                    addView(Ui.tv(a, "$g ${f.title}", 13f, lc, true))
                    addView(Ui.tv(a, f.cause, 12f, Ui.MUTED).apply { setPadding(0, dp(2), 0, 0) })
                    addView(Ui.tv(a, "→ ${f.advice}", 12f, Ui.TEXT).apply { setPadding(0, dp(2), 0, 0) })
                })
            }
        }
        c.addView(note("Đây là chẩn đoán dựa trên số đo, không phải nút tăng tốc: StretchX không đổi DNS, TCP/IP, router hay mạng của ứng dụng khác, và không cam kết giảm ping.", Ui.DIM))
        return c
    }

    // ------------------------------------------------------------------ 5. Wi-Fi

    private fun wifiCard(): View {
        val c = card("Wi-Fi")
        val tiles = ArrayList<View>()
        tiles.add(metric("TRẠNG THÁI") {
            val w = eng.wifi
            when {
                w == null -> Triple("—", Ui.DIM, "")
                !w.connected -> Triple("Mất kết nối", Ui.ERR, "")
                else -> Triple(transportName(w.transport), if (w.validated) Ui.OK else Ui.WARN, if (w.validated) "Internet đã xác nhận" else "Chưa xác nhận Internet")
            }
        })
        tiles.add(metric("TÊN WI-FI (SSID)") {
            val w = eng.wifi
            when {
                w?.ssid != null -> Triple(w.ssid ?: "", Ui.TEXT, "Chỉ hiển thị, không lưu")
                NetworkPermissionManager.hasLocation(a) -> Triple("Không đọc được", Ui.WARN, "Hãy bật dịch vụ vị trí của hệ thống (Android yêu cầu để đọc SSID)")
                else -> Triple("Ẩn", Ui.DIM, "Cần quyền vị trí (xem mục Quyền)")
            }
        })
        tiles.add(metric("BĂNG TẦN") {
            val w = eng.wifi
            if (w == null || !w.isWifi || w.freqMhz == null) Triple("—", Ui.DIM, "") else Triple(w.band() ?: "—", Ui.TEXT, "${w.freqMhz} MHz")
        })
        tiles.add(metric("RSSI") {
            val w = eng.wifi
            val r = w?.rssi
            if (w == null || !w.isWifi || r == null) Triple("—", Ui.DIM, "")
            else Triple("$r dBm", rssiColor(r), if (r > -60) "Tốt" else if (r > eng.prefs.rssiWeak) "Trung bình" else "Yếu")
        })
        tiles.add(metric("TỐC ĐỘ LIÊN KẾT") {
            val w = eng.wifi
            if (w == null || !w.isWifi || w.linkMbps == null) Triple("—", Ui.DIM, "") else Triple("${w.linkMbps} Mbps", Ui.TEXT, "Tốc độ thương lượng, không phải tốc độ Internet")
        })
        tiles.add(metric("XU HƯỚNG TÍN HIỆU") {
            val sd = eng.wifiRssiStdev()
            when {
                !eng.sessionActive -> Triple("—", Ui.DIM, "Cần đang giám sát")
                sd == null -> Triple("Đang thu thập", Ui.DIM, "")
                sd >= eng.prefs.rssiFluctDb -> Triple("Dao động", Ui.WARN, "±${String.format(Locale.US, "%.1f", sd)} dB")
                else -> Triple("Ổn định", Ui.OK, "±${String.format(Locale.US, "%.1f", sd)} dB")
            }
        })
        c.addView(grid(tiles))
        val r = eng.wifi?.rssi
        if (eng.wifi?.isWifi == true && r != null && r <= eng.prefs.rssiWeak) {
            c.addView(note("Tín hiệu yếu: di chuyển gần router hơn, hạn chế vật cản, kiểm tra router có phát băng 5/6 GHz và không quá tải.", Ui.WARN))
        }
        val recent = eng.events.filter { it.type != EvType.SESSION }.takeLast(4).reversed()
        if (recent.isNotEmpty()) {
            c.addView(head("SỰ KIỆN GẦN ĐÂY"))
            recent.forEach { c.addView(eventRow(it)) }
        }
        c.addView(note("StretchX không quét Wi-Fi và không đổi mạng; chỉ đọc kết nối hiện tại. Android có thể giới hạn một số thông số.", Ui.DIM))
        return c
    }

    private fun eventRow(e: NetEvent): View {
        val col = when (e.type) {
            EvType.WIFI_DISCONNECTED, EvType.PROBE_FAILURES -> Ui.ERR
            EvType.SIGNAL_WEAK, EvType.SIGNAL_FLUCTUATING, EvType.PING_SPIKE, EvType.TRAFFIC_SPIKE, EvType.NETWORK_SWITCHED -> Ui.WARN
            EvType.WIFI_RECONNECTED -> Ui.OK
            EvType.SESSION -> Ui.MUTED
        }
        return LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(4), 0, 0)
            addView(Ui.tv(a, at(e.t), 11f, Ui.DIM).apply { typeface = android.graphics.Typeface.MONOSPACE }, LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(8) })
            addView(Ui.tv(a, e.text, 12f, col), LinearLayout.LayoutParams(0, WRAP, 1f))
        }
    }

    // ------------------------------------------------------------------ 6. Background traffic

    private fun trafficCard(): View {
        val c = card("Lưu lượng nền")
        val tiles = ArrayList<View>()
        fun cur() = eng.traffic?.current
        tiles.add(metric("TẢI XUỐNG") { val s = cur(); if (s == null) Triple("—", Ui.DIM, "") else Triple(NetFormat.rate(s.rxBps), Ui.TEXT, "") })
        tiles.add(metric("TẢI LÊN") { val s = cur(); if (s == null) Triple("—", Ui.DIM, "") else Triple(NetFormat.rate(s.txBps), Ui.TEXT, "") })
        tiles.add(metric("TỔNG PHIÊN") {
            val t = eng.traffic
            if (t == null || !eng.sessionActive) Triple("—", Ui.DIM, "") else Triple("↓ ${NetFormat.bytes(t.sessionRx)}", Ui.TEXT, "↑ ${NetFormat.bytes(t.sessionTx)}")
        })
        tiles.add(metric("CẢNH BÁO") {
            val t = eng.traffic
            when {
                t == null || !eng.sessionActive -> Triple("—", Ui.DIM, "")
                !t.supported -> Triple("Không hỗ trợ", Ui.WARN, "TrafficStats không khả dụng")
                t.spikes > 0 -> Triple("${t.spikes} lần tăng", Ui.WARN, "Đỉnh ${NetFormat.rate(t.peakBps)}")
                else -> Triple("Bình thường", Ui.OK, "Đỉnh ${NetFormat.rate(t.peakBps)}")
            }
        })
        c.addView(grid(tiles))
        c.addView(note("Số liệu là TỔNG của thiết bị (TrafficStats), không cho biết ứng dụng nào đang truyền. Android 10+ không cho đọc lưu lượng theo UID của ứng dụng khác.", Ui.DIM))
        if (!NetworkPermissionManager.hasUsageAccess(a)) {
            c.addView(note("Cấp Usage Access để xem ứng dụng nào dùng nhiều Wi-Fi nhất (ước tính).", Ui.MUTED))
            c.addView(row(Ui.btn(a, "Mở cài đặt Usage Access", Ui.GRAY) { NetworkPermissionManager.openUsageAccess(a) }))
        } else {
            c.addView(row(Ui.btn(a, if (eng.topAppsLoading) "Đang đọc…" else "Xem top ứng dụng (ước tính)", Ui.GRAY) { eng.refreshTopApps() }))
            if (eng.topAppsNote.isNotEmpty()) c.addView(note(eng.topAppsNote, Ui.DIM))
            eng.topApps?.forEach { c.addView(appRow(it.label, it.rxBytes, it.txBytes, it.isGame)) }
        }
        return c
    }

    private fun appRow(label: String, rx: Long, tx: Long, game: Boolean) = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, 0)
        addView(Ui.tv(a, label + if (game) "  ● game" else "", 13f, if (game) Ui.PINK else Ui.TEXT), LinearLayout.LayoutParams(0, WRAP, 1f))
        addView(Ui.tv(a, "↓ ${NetFormat.bytes(rx)}  ↑ ${NetFormat.bytes(tx)}", 12f, Ui.MUTED))
    }

    // ------------------------------------------------------------------ 7. Gaming Network Mode

    private fun gamesCard(): View {
        val c = card("Gaming Network Mode")
        val profiles = eng.prefs.profiles()
        if (profiles.isEmpty()) {
            c.addView(Ui.emptyState(a, "Chưa có game nào. Thêm game để tự giám sát mạng khi game chạy.", "+ Thêm game") { pickGame() })
        } else {
            profiles.forEach { p -> c.addView(profileRow(p, profiles)) }
            c.addView(row(Ui.btn(a, "+ Thêm game", Ui.PINK) { pickGame() }))
        }
        c.addView(note(eng.armNote, if (eng.armed) Ui.OK else Ui.MUTED))
        val fg = eng.foreground
        if (eng.armed && fg != null) c.addView(note("Foreground hiện tại: ${eng.label(fg)}", Ui.DIM))
        c.addView(note("Tự động chỉ bắt đầu/kết thúc giám sát (không tự đổi mạng). Cần Usage Access để phát hiện game; nếu không có, vẫn dùng Giám sát thủ công. Một thông báo minh bạch kèm nút Dừng hiện khi dịch vụ đang chờ game.", Ui.DIM))
        return c
    }

    private fun profileRow(p: GameNetProfile, all: MutableList<GameNetProfile>): View {
        val ep = if (p.host.isNotBlank() && p.port in 1..65535) "${p.host}:${p.port} · ${if (p.proto == Proto.UDP_ECHO) "UDP echo" else "TCP"}" else "Endpoint chung"
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = SurfaceDrawable(Ui.SURFACE_HI, Ui.LINE, dp(1).toFloat(), dp(12).toFloat())
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) }
        }
        box.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(Ui.tv(a, eng.label(p.pkg), 14f, Ui.TEXT, true), LinearLayout.LayoutParams(0, WRAP, 1f))
            addView(badge(if (p.auto) "TỰ ĐỘNG ON" else "TỰ ĐỘNG OFF", if (p.auto) Ui.OK else Ui.DIM).apply {
                setOnClickListener { p.auto = !p.auto; eng.prefs.saveProfiles(all); eng.onSettingsChanged() }
            })
        })
        box.addView(Ui.tv(a, p.pkg, 11f, Ui.DIM).apply { typeface = android.graphics.Typeface.MONOSPACE })
        box.addView(Ui.tv(a, "Endpoint: $ep", 12f, Ui.MUTED).apply { setPadding(0, dp(4), 0, 0) })
        box.addView(row(
            Ui.btn(a, "Endpoint", Ui.GRAY) { editEndpoint(p, all) },
            Ui.btn(a, "Xóa", Ui.GRAY) {
                all.remove(p); eng.prefs.saveProfiles(all); eng.onSettingsChanged(); toast("Đã xóa ${eng.label(p.pkg)} khỏi danh sách")
            }
        ))
        return box
    }

    private fun pickGame() {
        val own = a.packageName
        val have = eng.prefs.profiles().map { it.pkg }.toSet()
        val pm = a.packageManager
        val stretchGames = try { Games.all(a).map { it.pkg } } catch (_: Throwable) { emptyList() }
        val launcher = try {
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0).map { it.activityInfo.packageName }
        } catch (_: Throwable) { emptyList() }
        val pkgs = (stretchGames + launcher).distinct().filter { it != own && it !in have }
        if (pkgs.isEmpty()) { toast("Không còn ứng dụng nào để thêm"); return }
        val named = pkgs.map { it to eng.label(it) }.sortedWith(compareByDescending<Pair<String, String>> { it.first in stretchGames }.thenBy { it.second.lowercase(Locale.ROOT) })
        AlertDialog.Builder(a, R.style.StretchX_Dialog)
            .setTitle("Thêm game")
            .setItems(named.map { (if (it.first in stretchGames) "★ " else "") + it.second }.toTypedArray()) { _, which ->
                val pkg = named[which].first
                val l = eng.prefs.profiles()
                l.add(GameNetProfile(pkg))
                eng.prefs.saveProfiles(l)
                eng.onSettingsChanged()
                toast("Đã thêm ${named[which].second}")
            }
            .setNegativeButton("Hủy", null).show()
    }

    private fun editEndpoint(p: GameNetProfile, all: MutableList<GameNetProfile>) {
        val input = android.widget.EditText(a).apply {
            setText(if (p.host.isNotBlank()) "${p.host}:${p.port}" else ""); hint = "host:port (để trống = endpoint chung)"
            setSingleLine(); setTextColor(Ui.TEXT); setHintTextColor(Ui.DIM)
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        AlertDialog.Builder(a, R.style.StretchX_Dialog)
            .setTitle("Endpoint kiểm tra cho ${eng.label(p.pkg)}")
            .setMessage("Endpoint này chỉ để đo — bạn tự chọn máy chủ phù hợp (ví dụ máy chủ game nếu biết địa chỉ/cổng). Kết quả vẫn là đo tới endpoint đó.")
            .setView(input)
            .setPositiveButton("Tiếp") { _, _ ->
                val s = input.text.toString().trim()
                if (s.isEmpty()) {
                    p.host = ""; p.port = 0; eng.prefs.saveProfiles(all); eng.onSettingsChanged(); toast("Dùng endpoint chung")
                } else {
                    val i = s.lastIndexOf(':')
                    val host = if (i > 0) s.substring(0, i).trim() else ""
                    val port = if (i > 0) s.substring(i + 1).trim().toIntOrNull() else null
                    if (host.isBlank() || port == null || port !in 1..65535) { toast("⚠ Định dạng host:port không hợp lệ"); return@setPositiveButton }
                    AlertDialog.Builder(a, R.style.StretchX_Dialog).setTitle("Giao thức đo")
                        .setItems(arrayOf("TCP connect (không đo được mất gói)", "UDP echo (cần máy chủ echo UDP — có mất gói)")) { _, w ->
                            p.host = host; p.port = port; p.proto = if (w == 1) Proto.UDP_ECHO else Proto.TCP_CONNECT
                            eng.prefs.saveProfiles(all); eng.onSettingsChanged(); toast("Đã lưu endpoint")
                        }.setNegativeButton("Hủy", null).show()
                }
            }
            .setNegativeButton("Hủy", null).show()
    }

    // ------------------------------------------------------------------ 8. History

    private fun historyCard(): View {
        val c = card("Lịch sử giám sát")
        val recs = NetworkHistory.list()
        val last = eng.lastRecord
        if (last != null && recs.none { it.id == last.id }) {
            c.addView(head("PHIÊN VỪA KẾT THÚC (chưa lưu — tự lưu lịch sử đang tắt hoặc quá ít mẫu)"))
            c.addView(sessionRow(last))
        }
        if (recs.isEmpty() && last == null) {
            c.addView(note("Chưa có phiên nào. Phiên sẽ được lưu tự động sau khi kết thúc giám sát.", Ui.MUTED))
        } else {
            recs.take(10).forEach { c.addView(sessionRow(it)) }
            if (recs.size > 10) c.addView(note("Hiển thị 10/${recs.size} phiên gần nhất.", Ui.DIM))
        }
        val sel = (recs + listOfNotNull(last)).firstOrNull { it.id == selectedId }
        if (sel != null) c.addView(detail(sel, recs.any { it.id == sel.id }))
        if (recs.isNotEmpty()) c.addView(row(Ui.btn(a, "Xóa toàn bộ lịch sử", Ui.GRAY) { confirmClear() }))
        return c
    }

    private fun sessionRow(r: SessionRecord): View {
        val (st, sc) = stabLook(try { Stability.valueOf(r.stability) } catch (_: Exception) { Stability.UNKNOWN })
        val selected = r.id == selectedId
        return LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = SurfaceDrawable(if (selected) Ui.PINK_DEEP else Ui.SURFACE_HI, if (selected) Ui.PINK else Ui.LINE, dp(1).toFloat(), dp(12).toFloat())
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) }
            addView(LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                addView(Ui.tv(a, labelOf(r.pkg), 14f, Ui.TEXT, true), LinearLayout.LayoutParams(0, WRAP, 1f))
                addView(badge(st.uppercase(Locale.ROOT), sc))
            })
            addView(Ui.tv(a, "${dateFmt.format(Date(r.start))} · ${NetFormat.dur(r.end - r.start)} · ping ${NetFormat.ms(r.avgPing)} · jitter ${NetFormat.ms(r.avgJitter)}", 12f, Ui.MUTED).apply { setPadding(0, dp(4), 0, 0) })
            setOnClickListener { selectedId = if (selected) null else r.id; eng.onSettingsChangedUiOnly() }
        }
    }

    private fun detail(r: SessionRecord, saved: Boolean): View {
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(10), 0, 0) }
        col.addView(head("CHI TIẾT PHIÊN"))
        fun t(label: String, v: String, color: Int = Ui.TEXT) = metricStatic(label, v, color)
        col.addView(grid(listOf(
            t("PING TB / MIN / MAX", "${NetFormat.ms(r.avgPing)} / ${NetFormat.ms(r.minPing)} / ${NetFormat.ms(r.maxPing)}"),
            t("JITTER TB", NetFormat.ms(r.avgJitter)),
            t("PACKET LOSS", r.lossPct?.let { String.format(Locale.US, "%.1f%%", it) } ?: "N/A", if (r.lossPct == null) Ui.DIM else Ui.TEXT),
            t("LẦN ĐO LỖI", "${r.failures}/${r.probes}", if (r.failures == 0) Ui.OK else Ui.WARN),
            t("WI-FI RSSI TB / MIN", if (r.avgRssi == null) "—" else "${r.avgRssi} / ${r.minRssi} dBm"),
            t("ĐỔI MẠNG / NGẮT", "${r.networkChanges} / ${r.interruptions}" + if (r.interruptionMs > 0) " (${NetFormat.dur(r.interruptionMs)})" else ""),
            t("LƯU LƯỢNG PHIÊN", "↓ ${NetFormat.bytes(r.rxBytes)}  ↑ ${NetFormat.bytes(r.txBytes)}"),
            t("TĂNG BẤT THƯỜNG", if (r.trafficSpikes == 0) "Không" else "${r.trafficSpikes} lần", if (r.trafficSpikes == 0) Ui.OK else Ui.WARN)
        )))
        col.addView(note("Endpoint: ${r.endpoint} · nguồn: ${r.sources.replace("MANUAL", "thủ công").replace("AUTO", "tự động")}", Ui.DIM))
        val ping = NetworkChartView(a).apply { set(r.pingSeries, Ui.PINK, "ms") }
        val jit = NetworkChartView(a).apply { set(r.jitterSeries, Ui.PINK_SOFT, "ms", markGaps = false) }
        col.addView(head("PING (ms)")); col.addView(ping, LinearLayout.LayoutParams(MATCH, WRAP))
        col.addView(head("JITTER (ms)")); col.addView(jit, LinearLayout.LayoutParams(MATCH, WRAP))
        col.addView(head("DÒNG SỰ KIỆN"))
        if (r.events.isEmpty()) col.addView(note("Không có sự kiện.", Ui.DIM)) else r.events.forEach { col.addView(eventRow(it)) }
        if (r.topApps.isNotEmpty()) {
            col.addView(head("TOP ỨNG DỤNG (ước tính, Wi-Fi)"))
            r.topApps.forEach { col.addView(appRow(it.label, it.rxBytes, it.txBytes, it.isGame)) }
        }
        if (saved) col.addView(row(Ui.btn(a, "Xóa phiên này", Ui.GRAY) {
            NetworkHistory.delete(r.id); selectedId = null; eng.onSettingsChangedUiOnly(); toast("Đã xóa phiên")
        }))
        return col
    }

    private fun metricStatic(label: String, v: String, color: Int): View = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background = SurfaceDrawable(Ui.SURFACE_HI, Ui.LINE, dp(1).toFloat(), dp(12).toFloat())
        addView(Ui.tv(a, label, 10f, Ui.DIM, true).apply { letterSpacing = 0.1f })
        addView(Ui.tv(a, v, 13f, color, true).apply { setPadding(0, dp(4), 0, 0) })
    }

    private fun confirmClear() {
        AlertDialog.Builder(a, R.style.StretchX_Dialog).setTitle("Xóa toàn bộ lịch sử?")
            .setMessage("Thao tác này không thể hoàn tác.")
            .setPositiveButton("Xóa") { _, _ -> NetworkHistory.clear(); selectedId = null; eng.onSettingsChangedUiOnly(); toast("Đã xóa lịch sử") }
            .setNegativeButton("Hủy", null).show()
    }

    // ------------------------------------------------------------------ 9. Permission Manager

    private fun permissionCard(): View {
        val c = card("Quyền")
        NetworkPermissionManager.items(a).forEach { it2 ->
            c.addView(LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, dp(4))
                addView(LinearLayout(a).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    addView(Ui.tv(a, (if (it2.granted) "✓ " else "○ ") + it2.title, 13f, if (it2.granted) Ui.OK else Ui.TEXT, true), LinearLayout.LayoutParams(0, WRAP, 1f))
                    if (!it2.granted) addView(Ui.btn(a, "Cấp quyền", Ui.GRAY) { requestPerm(it2.id) })
                })
                addView(Ui.tv(a, it2.why, 12f, Ui.MUTED).apply { setPadding(0, dp(2), 0, 0) })
                if (!it2.granted) addView(Ui.tv(a, "Nếu không cấp: ${it2.ifDenied}", 12f, Ui.DIM).apply { setPadding(0, dp(2), 0, 0) })
            })
        }
        c.addView(note("Không cần root, Shizuku, Accessibility, VPN hay WRITE_SECURE_SETTINGS. Từ chối quyền không làm trang ngừng hoạt động.", Ui.DIM))
        return c
    }

    private fun requestPerm(id: String) {
        when (id) {
            "usage" -> NetworkPermissionManager.openUsageAccess(a)
            "location" -> {
                if (a.shouldShowRequestPermissionRationale(android.Manifest.permission.ACCESS_FINE_LOCATION) || a.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_DENIED) {
                    AlertDialog.Builder(a, R.style.StretchX_Dialog).setTitle("Quyền vị trí chỉ để đọc tên Wi-Fi")
                        .setMessage("Android coi tên Wi-Fi (SSID) là dữ liệu vị trí nên buộc phải có quyền này. StretchX không định vị, không lưu SSID. Bạn cũng cần bật dịch vụ vị trí của hệ thống.")
                        .setPositiveButton("Tiếp tục") { _, _ -> NetworkPermissionManager.requestLocation(a) }
                        .setNeutralButton("Mở cài đặt ứng dụng") { _, _ -> NetworkPermissionManager.openAppSettings(a) }
                        .setNegativeButton("Hủy", null).show()
                }
            }
            "notif" -> NetworkPermissionManager.requestNotifications(a)
        }
    }

    // ------------------------------------------------------------------ 10. Cài đặt

    private fun settingsCard(): View {
        val c = card("Cài đặt Network Booster")
        c.addView(ExpandablePanel(a, "CẤU HÌNH GIÁM SÁT & NGƯỠNG", "net_settings", settings.build()))
        return c
    }
}
