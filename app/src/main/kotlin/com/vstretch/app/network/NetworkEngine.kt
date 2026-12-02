package com.vstretch.app.network

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.vstretch.app.SessionService
import com.vstretch.app.network.gaming.GameWatcher
import com.vstretch.app.network.history.NetworkHistory
import com.vstretch.app.network.history.SessionRecord
import com.vstretch.app.network.monitor.AppTrafficQuery
import com.vstretch.app.network.monitor.JitterAnalyzer
import com.vstretch.app.network.monitor.PingMonitor
import com.vstretch.app.network.monitor.TrafficMonitor
import com.vstretch.app.network.optimizer.DiagInput
import com.vstretch.app.network.optimizer.Diagnosis
import com.vstretch.app.network.optimizer.OptimizationAdvisor
import com.vstretch.app.network.permission.NetworkPermissionManager
import com.vstretch.app.network.wifi.WifiMonitor
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * Điều phối Network Booster (Hybrid). MỌI trạng thái chỉ đọc/ghi trên luồng chính; luồng nền chỉ thực hiện phép đo blocking rồi post kết quả về.
 *  - Chỉ có MỘT phiên giám sát tại một thời điểm. [sources] (MANUAL/AUTO) giữ phiên sống: phiên chỉ kết thúc khi không còn nguồn nào.
 *  - Không tự đổi cấu hình mạng, không có "boost". Không giữ tham chiếu Activity (chỉ Application context + listener do UI đặt/gỡ).
 *  - Không có vòng lặp vô hạn: mọi Runnable đều tự dừng khi phiên/watcher kết thúc, executor bị shutdown khi rảnh.
 */
object NetworkEngine : WifiMonitor.Listener {
    private const val LIVE_CAP = 120
    private const val FULL_CAP = 20000
    private const val WATCH_MS = 5000L
    private const val MISS_MAX = 2
    private const val MAX_CONSEC_FAIL_BACKOFF = 6

    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private var prefsRef: NetworkPrefs? = null
    private var wifiMon: WifiMonitor? = null
    private var watcher: GameWatcher? = null
    private var exec: ExecutorService? = null

    /** UI đặt/gỡ (MainActivity). onLive: số liệu mới (nhẹ, cập nhật tại chỗ). onStructure: bố cục/trạng thái đổi (dựng lại trang). */
    var onLive: (() -> Unit)? = null
    var onStructure: (() -> Unit)? = null

    val prefs: NetworkPrefs get() = prefsRef!!
    val isInited: Boolean get() = app != null

    // ---- trạng thái phiên
    var sessionActive = false; private set
    val sources = LinkedHashSet<Source>()
    var sessionGame: String? = null; private set
    var sessionStart = 0L; private set
    var endpoint: Endpoint? = null; private set
    var jitter: JitterAnalyzer? = null; private set
    var traffic: TrafficMonitor? = null; private set
    val pingSeries = ArrayList<Float>()
    val jitterSeries = ArrayList<Float>()
    val events = ArrayList<NetEvent>()
    var wifi: WifiSnap? = null; private set
    var lastProbeError: String? = null; private set
    var diagnosis: Diagnosis? = null; private set
    var check: Diagnosis? = null; private set
    var checkRunning = false; private set
    var lastRecord: SessionRecord? = null; private set
    var topApps: List<AppTraffic>? = null; private set
    var topAppsNote: String = ""; private set
    var topAppsLoading = false; private set
    var armed = false; private set
    var armNote = ""; private set
    var serviceNote = ""; private set
    var foreground: String? = null; private set

    // ---- nội bộ
    private var visible = false
    private var probing = false
    private var seq = 0
    private var token = 0
    private var finalizing = 0
    private var watching = false
    private var suppressed = false
    private var serviceWanted = false
    private var missCount = 0
    private var autoGame: String? = null
    private var lastSpikeAt = 0L
    private var rssiSum = 0L; private var rssiN = 0; private var rssiMin: Int? = null
    private val fullPing = ArrayList<Float>()
    private val fullJit = ArrayList<Float>()
    private val cooldown = HashMap<EvType, Long>()
    private var diagSig = ""
    private var liveScheduled = false
    private var structScheduled = false

    private val pingTick = Runnable { pingStep() }
    private val trafficTick = Runnable { trafficStep() }
    private val watchTick = Runnable { watchStep() }

    // ================================================================ khởi tạo / vòng đời UI

    fun init(ctx: Context) {
        if (app != null) return
        val a = ctx.applicationContext
        app = a
        prefsRef = NetworkPrefs(a)
        NetworkHistory.init(a)
        wifiMon = WifiMonitor(a, main, this)
        watcher = GameWatcher(a)
    }

    /** Gọi khi MainActivity.onResume: mở lại ứng dụng = người dùng chủ động -> cho phép tự giám sát lại. */
    fun onAppResume(ctx: Context) {
        init(ctx)
        suppressed = false
        refreshArming()
    }

    /** Gọi khi MainActivity.onPause: có thể người dùng đang rời sang game (phiên StretchX) -> cập nhật trạng thái chờ game. */
    fun onAppPause() { if (isInited) refreshArming() }

    fun setVisible(ctx: Context, on: Boolean) {
        init(ctx)
        if (visible == on) { if (on) { wifi = wifiMon?.read(); notifyStructure() }; return }
        visible = on
        if (on) {
            wifiMon?.start()
            wifi = wifiMon?.read()
            notifyStructure()
        } else {
            if (!sessionActive) wifiMon?.stop()      // không giữ callback khi không cần
        }
    }

    // ================================================================ Hybrid: nguồn kích hoạt

    fun manualActive(): Boolean = Source.MANUAL in sources

    fun startManual() {
        if (!isInited) return
        sources.add(Source.MANUAL); manualWas = true
        if (!sessionActive) startSession() else { addEvent(EvType.SESSION, "Giám sát thủ công đã được bật (dùng chung phiên đang chạy)"); notifyStructure() }
    }

    fun stopManual() {
        sources.remove(Source.MANUAL)
        if (sources.isEmpty()) endSession() else { addEvent(EvType.SESSION, "Đã tắt giám sát thủ công — phiên vẫn chạy do tự động"); notifyStructure() }
    }

    private fun requestAuto(game: String) {
        autoGame = game
        sources.add(Source.AUTO); autoWas = true
        if (!sessionActive) { sessionGame = game; startSession() }
        else {
            if (sessionGame == null) sessionGame = game
            addEvent(EvType.SESSION, "Tự động: phát hiện game ${label(game)} (dùng chung phiên đang chạy)")
            notifyStructure()
        }
    }

    private fun releaseAuto() {
        autoGame = null
        sources.remove(Source.AUTO)
        if (sources.isEmpty()) endSession() else { addEvent(EvType.SESSION, "Game đã thoát — phiên vẫn chạy do thủ công"); notifyStructure() }
    }

    // ================================================================ phiên

    private fun startSession() {
        val a = app ?: return
        val now = System.currentTimeMillis()
        sessionActive = true
        token++
        sessionStart = now
        val ep = prefs.endpointFor(sessionGame)
        endpoint = ep
        jitter = JitterAnalyzer(ep.proto == Proto.UDP_ECHO)
        traffic = TrafficMonitor(prefs.spikeFloorKBps * 1024L, prefs.spikeMult).also { it.start(now) }
        pingSeries.clear(); jitterSeries.clear(); fullPing.clear(); fullJit.clear(); events.clear(); cooldown.clear()
        rssiSum = 0; rssiN = 0; rssiMin = null; lastSpikeAt = 0L; lastProbeError = null
        diagSig = ""; probing = false; seq = 0; lastRecord = null
        PingMonitor.resetCache()
        wifiMon?.start(); wifiMon?.resetCounters()
        wifi = wifiMon?.read()
        val who = sources.joinToString("+") { if (it == Source.MANUAL) "thủ công" else "tự động" }
        addEvent(EvType.SESSION, "Bắt đầu giám sát ($who)${sessionGame?.let { " · ${label(it)}" } ?: ""} · ${ep.label()}")
        ensureExec()
        main.removeCallbacks(pingTick); main.removeCallbacks(trafficTick)
        main.post(pingTick)
        main.postDelayed(trafficTick, prefs.trafficMs.toLong())
        updateService()
        notifyStructure()
    }

    private fun endSession() {
        if (!sessionActive) return
        sessionActive = false
        token++
        main.removeCallbacks(pingTick); main.removeCallbacks(trafficTick)
        sources.clear(); autoGame = null
        val a = app
        val end = System.currentTimeMillis()
        val game = sessionGame
        addEvent(EvType.SESSION, "Kết thúc giám sát")
        if (!visible) wifiMon?.stop()
        // Chụp mọi dữ liệu cần thiết trước khi trạng thái bị đặt lại.
        val snap = snapshotForRecord(end, game)
        manualWas = false; autoWas = false
        sessionGame = null
        if (a != null && NetworkPermissionManager.hasUsageAccess(a) && snap != null) {
            finalizing++
            val from = snap.start
            ensureExec()?.let { ex ->
                try {
                    ex.execute {
                        val apps = try { AppTrafficQuery.topApps(a, from, end, game) } catch (_: Throwable) { null }
                        main.post { finalizing--; finishRecord(snap, apps ?: emptyList()); maybeShutdownExec() }
                    }
                } catch (_: RejectedExecutionException) { finalizing--; finishRecord(snap, emptyList()) }
            } ?: run { finalizing--; finishRecord(snap, emptyList()) }
        } else if (snap != null) {
            finishRecord(snap, emptyList())
        }
        maybeShutdownExec()
        updateService()
        notifyStructure()
    }

    private class Snap(
        val id: String, val pkg: String?, val sources: String, val start: Long, val end: Long, val endpoint: String,
        val probes: Int, val failures: Int, val avg: Float, val min: Float, val max: Float, val jit: Float, val loss: Float?,
        val rssiAvg: Int?, val rssiMin: Int?, val netChanges: Int, val intr: Int, val intrMs: Long,
        val rx: Long, val tx: Long, val peak: Long, val spikes: Int, val stab: Stability,
        val ping: FloatArray, val jits: FloatArray, val events: List<NetEvent>
    )

    private fun snapshotForRecord(end: Long, game: String?): Snap? {
        val j = jitter ?: return null
        val tr = traffic
        val wm = wifiMon
        val srcs = ArrayList<String>()
        if (manualWas) srcs.add("MANUAL")
        if (autoWas) srcs.add("AUTO")
        val dg = OptimizationAdvisor.diagnose(inputFrom(j, true), prefs, end)
        return Snap(
            UUID.randomUUID().toString().take(10), game, srcs.joinToString("+").ifBlank { "MANUAL" }, sessionStart, end,
            endpoint?.label() ?: "", j.sent, j.failed, j.avgRtt, j.minRtt, j.maxRtt, j.avgJitter, j.lossPct,
            if (rssiN > 0) (rssiSum / rssiN).toInt() else null, rssiMin,
            wm?.networkChanges ?: 0, wm?.interruptions ?: 0, wm?.interruptionMs ?: 0L,
            tr?.sessionRx ?: 0L, tr?.sessionTx ?: 0L, tr?.peakBps ?: 0L, tr?.spikes ?: 0, dg.stability,
            down(fullPing, 120), down(fullJit, 120), ArrayList(events)
        )
    }

    // Ghi nhớ nguồn đã dùng trong phiên để đưa vào báo cáo.
    private var manualWas = false
    private var autoWas = false

    private fun finishRecord(s: Snap, apps: List<AppTraffic>) {
        fun f(v: Float): Float? = if (v.isNaN()) null else v
        val rec = SessionRecord(
            s.id, s.pkg, s.sources, s.start, s.end, s.endpoint, s.probes, s.failures,
            f(s.avg), f(s.min), f(s.max), f(s.jit), s.loss, s.rssiAvg, s.rssiMin,
            s.netChanges, s.intr, s.intrMs, s.rx, s.tx, s.peak, s.spikes, s.stab.name, s.ping, s.jits, s.events, apps
        )
        lastRecord = rec
        if (prefs.autoHistory && s.probes >= 3) NetworkHistory.add(rec)
        notifyStructure()
    }

    private fun down(src: List<Float>, n: Int): FloatArray {
        if (src.isEmpty()) return FloatArray(0)
        if (src.size <= n) return FloatArray(src.size) { src[it] }
        val out = FloatArray(n)
        for (b in 0 until n) {
            val from = (b.toLong() * src.size / n).toInt()
            val to = (((b + 1).toLong() * src.size) / n).toInt().coerceAtLeast(from + 1).coerceAtMost(src.size)
            var sum = 0.0; var c = 0
            for (i in from until to) { val v = src[i]; if (!v.isNaN()) { sum += v; c++ } }
            out[b] = if (c == 0) Float.NaN else (sum / c).toFloat()
        }
        return out
    }

    // ================================================================ đo ping / jitter

    private fun currentInterval(): Long {
        val base = prefs.pingMs.toLong()
        val cf = jitter?.consecFail ?: 0
        return if (cf >= MAX_CONSEC_FAIL_BACKOFF) minOf(base * 3, 15000L) else base   // giới hạn số lần thử: sau nhiều lần thất bại liên tiếp thì thưa dần
    }

    private fun pingStep() {
        if (!sessionActive) return
        val ep = endpoint ?: return
        if (!probing) {
            val ex = ensureExec()
            if (ex != null) {
                probing = true
                val my = token; val s = ++seq; val timeout = prefs.timeoutMs
                try {
                    ex.execute {
                        val r = try { PingMonitor.probe(ep, timeout, s) } catch (e: Throwable) { PingMonitor.Result(null, e.javaClass.simpleName) }
                        main.post { probing = false; if (sessionActive && token == my) onProbe(r) }
                    }
                } catch (_: RejectedExecutionException) { probing = false }
            }
        }
        main.removeCallbacks(pingTick)
        main.postDelayed(pingTick, currentInterval())
    }

    private fun onProbe(r: PingMonitor.Result) {
        val j = jitter ?: return
        val jv = j.add(r.rttMs)
        val rtt = r.rttMs ?: Float.NaN
        push(pingSeries, rtt); push(jitterSeries, jv)
        pushFull(fullPing, rtt); pushFull(fullJit, jv)
        lastProbeError = r.error
        if (r.rttMs != null) {
            val avg = j.windowAvg()
            if (j.windowSamples() >= 10 && !avg.isNaN() && r.rttMs > maxOf(avg * 3f, avg + 80f))
                addEvent(EvType.PING_SPIKE, "Ping tăng vọt ${NetFormat.ms(r.rttMs)} (trung bình gần đây ${NetFormat.ms(avg)})", 30_000L)
        } else if (j.consecFail == 3) {
            addEvent(EvType.PROBE_FAILURES, "3 lần đo liên tiếp thất bại: ${r.error ?: "không rõ"}")
        } else if (j.consecFail == MAX_CONSEC_FAIL_BACKOFF) {
            addEvent(EvType.PROBE_FAILURES, "$MAX_CONSEC_FAIL_BACKOFF lần đo liên tiếp thất bại — giãn nhịp đo để tiết kiệm tài nguyên")
        }
        recompute()
        notifyLive()
    }

    private fun push(l: ArrayList<Float>, v: Float) { l.add(v); if (l.size > LIVE_CAP) l.removeAt(0) }
    private fun pushFull(l: ArrayList<Float>, v: Float) { l.add(v); if (l.size > FULL_CAP) l.subList(0, FULL_CAP / 4).clear() }

    // ================================================================ lưu lượng + Wi-Fi (theo nhịp Balanced)

    private fun trafficStep() {
        if (!sessionActive) return
        val tr = traffic
        if (tr != null && tr.tick(System.currentTimeMillis())) {
            lastSpikeAt = System.currentTimeMillis()
            val cur = tr.current
            addEvent(EvType.TRAFFIC_SPIKE,
                "Lưu lượng tổng tăng bất thường: ${NetFormat.rate((cur?.rxBps ?: 0L) + (cur?.txBps ?: 0L))} (mức nền ~${NetFormat.rate(tr.baselineBps)}). " +
                    "Không xác định được ứng dụng nào từ số liệu tổng.")
        }
        val snap = wifiMon?.read()
        if (snap != null) {
            wifi = snap
            val sd = wifiMon?.addRssi(snap.rssi)
            val r = snap.rssi
            if (r != null && snap.isWifi) {
                rssiSum += r; rssiN++
                if (rssiMin == null || r < rssiMin!!) rssiMin = r
                if (r <= prefs.rssiWeak) addEvent(EvType.SIGNAL_WEAK, "Tín hiệu Wi-Fi yếu: $r dBm", 60_000L)
                if (sd != null && sd >= prefs.rssiFluctDb) addEvent(EvType.SIGNAL_FLUCTUATING, "Tín hiệu Wi-Fi dao động ±${String.format(java.util.Locale.US, "%.1f", sd)} dB", 60_000L)
            }
        }
        recompute()
        notifyLive()
        NetworkBoosterService.refresh()
        main.removeCallbacks(trafficTick)
        main.postDelayed(trafficTick, prefs.trafficMs.toLong())
    }

    // ================================================================ WifiMonitor.Listener

    override fun onWifiChanged(snap: WifiSnap) {
        wifi = snap
        if (sessionActive) recompute()
        notifyLive()
    }

    override fun onNetworkEvent(type: EvType, text: String) {
        addEvent(type, text)
        if (sessionActive) recompute()
    }

    private fun addEvent(type: EvType, text: String, cooldownMs: Long = 0L) {
        val now = System.currentTimeMillis()
        if (cooldownMs > 0) {
            val last = cooldown[type] ?: 0L
            if (now - last < cooldownMs) return
            cooldown[type] = now
        }
        events.add(NetEvent(now, type, text))
        if (events.size > 200) events.removeAt(0)
        notifyStructure()
    }

    // ================================================================ chẩn đoán

    private fun inputFrom(j: JitterAnalyzer, whole: Boolean): DiagInput {
        val now = System.currentTimeMillis()
        val w = wifi ?: wifiMon?.read()
        val interrupts = events.count { it.type == EvType.WIFI_DISCONNECTED && now - it.t < 120_000L }
        return DiagInput(
            connected = w?.connected ?: true,
            validated = w?.validated ?: true,
            wifi = w,
            samples = if (whole) j.sent else j.windowSamples(),
            avgRtt = if (whole) j.avgRtt else j.windowAvg(),
            avgJitter = if (whole) j.avgJitter else j.windowAvgJitter(),
            failRate = if (whole) j.failRate else j.windowFailRate(),
            rssiStdev = wifiMon?.rssiStdev(),
            recentInterruptions = if (whole) wifiMon?.interruptions ?: 0 else interrupts,
            trafficKnown = traffic?.supported == true && traffic?.current != null,
            trafficSpike = System.currentTimeMillis() - lastSpikeAt < 60_000L && lastSpikeAt > 0L,
            proto = endpoint?.proto ?: Proto.TCP_CONNECT,
            lossPct = j.lossPct
        )
    }

    private fun recompute() {
        val j = jitter ?: return
        val d = OptimizationAdvisor.diagnose(inputFrom(j, false), prefs)
        diagnosis = d
        val sig = d.stability.name + d.findings.joinToString("|") { it.title }
        if (sig != diagSig) { diagSig = sig; notifyStructure() }
    }

    /** "Kiểm tra mạng": 8 lần đo ngắn (~2 giây) do người dùng yêu cầu, rồi báo cáo. Không lặp, không tự chạy. */
    fun runCheck() {
        val a = app ?: return
        if (checkRunning) return
        checkRunning = true
        notifyStructure()
        val ep = prefs.endpointFor(sessionGame)
        val timeout = prefs.timeoutMs
        val ex = ensureExec()
        if (ex == null) { checkRunning = false; return }
        try {
            ex.execute {
                val an = JitterAnalyzer(ep.proto == Proto.UDP_ECHO)
                for (i in 0 until 8) {
                    val r = try { PingMonitor.probe(ep, timeout, 9000 + i) } catch (e: Throwable) { PingMonitor.Result(null, e.javaClass.simpleName) }
                    an.add(r.rttMs)
                    if (i < 7) try { Thread.sleep(250) } catch (_: InterruptedException) { break }
                }
                main.post {
                    val w = wifiMon?.read()
                    wifi = w ?: wifi
                    val di = DiagInput(
                        connected = w?.connected ?: true, validated = w?.validated ?: true, wifi = w,
                        samples = an.sent, avgRtt = an.avgRtt, avgJitter = an.avgJitter, failRate = an.failRate,
                        rssiStdev = wifiMon?.rssiStdev(), recentInterruptions = 0,
                        trafficKnown = traffic?.current != null, trafficSpike = false, proto = ep.proto, lossPct = an.lossPct
                    )
                    check = OptimizationAdvisor.diagnose(di, prefs)
                    checkRunning = false
                    maybeShutdownExec()
                    notifyStructure()
                }
            }
        } catch (_: RejectedExecutionException) { checkRunning = false }
    }

    /** Thống kê theo ứng dụng (cần Usage Access), ƯỚC TÍNH cho cả khoảng thời gian — do người dùng bấm, không chạy liên tục. */
    fun refreshTopApps() {
        val a = app ?: return
        if (topAppsLoading) return
        if (!NetworkPermissionManager.hasUsageAccess(a)) { topApps = null; topAppsNote = "Chưa cấp Usage Access."; notifyStructure(); return }
        val to = System.currentTimeMillis()
        val from = if (sessionActive) sessionStart else to - 30 * 60_000L
        val game = sessionGame
        topAppsLoading = true
        notifyStructure()
        val ex = ensureExec()
        if (ex == null) { topAppsLoading = false; return }
        try {
            ex.execute {
                val r = try { AppTrafficQuery.topApps(a, from, to, game) } catch (_: Throwable) { null }
                main.post {
                    topAppsLoading = false
                    topApps = r
                    topAppsNote = if (r == null) "Không đọc được thống kê của hệ thống." else if (r.isEmpty()) "Hệ thống chưa ghi nhận lưu lượng Wi-Fi nào trong khoảng này." else
                        "Ước tính từ NetworkStatsManager (Wi-Fi) cho ${if (sessionActive) "phiên hiện tại" else "30 phút gần nhất"}; độ phân giải thời gian do hệ thống quyết định."
                    maybeShutdownExec()
                    notifyStructure()
                }
            }
        } catch (_: RejectedExecutionException) { topAppsLoading = false }
    }

    // ================================================================ tự động theo game (Hybrid)

    fun refreshArming() {
        val a = app ?: return
        val profiles = prefs.profiles().filter { it.auto }
        val canDetect = NetworkPermissionManager.hasUsageAccess(a) || SessionService.running != null
        val want = prefs.hybrid && prefs.autoMonitor && profiles.isNotEmpty() && !suppressed
        armNote = when {
            !prefs.hybrid -> "Hybrid đang tắt — chỉ giám sát thủ công."
            !prefs.autoMonitor -> "Tự động giám sát game đang tắt."
            profiles.isEmpty() -> "Chưa chọn game nào để tự động giám sát."
            suppressed -> "Đã dừng từ thông báo — mở lại ứng dụng để bật lại."
            !canDetect -> "Cần Usage Access để tự phát hiện game (game chạy bằng phiên StretchX vẫn được nhận)."
            else -> "Đang chờ ${profiles.size} game: tự bắt đầu khi game ở foreground."
        }
        armed = want && canDetect
        if (armed && !watching) startWatch()
        else if (!armed && watching) stopWatch()
        if (!armed && Source.AUTO in sources) releaseAuto()
        updateService()
        notifyStructure()
    }

    private fun startWatch() {
        watching = true
        missCount = 0
        watcher?.reset()
        ensureExec()
        main.removeCallbacks(watchTick)
        main.post(watchTick)
    }

    private fun stopWatch() {
        watching = false
        main.removeCallbacks(watchTick)
        maybeShutdownExec()
    }

    private fun watchStep() {
        if (!watching) return
        val ex = ensureExec()
        val w = watcher
        if (ex != null && w != null) {
            try {
                ex.execute {
                    val fg = try { w.poll() } catch (_: Throwable) { null }
                    main.post { if (watching) onForeground(fg) }
                }
            } catch (_: RejectedExecutionException) {}
        }
        main.removeCallbacks(watchTick)
        main.postDelayed(watchTick, WATCH_MS)
    }

    private fun onForeground(fg: String?) {
        foreground = fg
        val profiles = prefs.profiles().filter { it.auto }.map { it.pkg }.toSet()
        val running = SessionService.running
        val target = when {
            fg != null && fg in profiles -> fg
            running != null && running in profiles -> running
            else -> null
        }
        if (target != null) {
            missCount = 0
            if (Source.AUTO !in sources) { requestAuto(target) }
            else if (autoGame != target) {
                autoGame = target
                if (sources.size == 1) { sources.clear(); endSessionKeepWatch(); requestAuto(target) }   // game khác: tách báo cáo riêng
            }
        } else if (Source.AUTO in sources) {
            if (++missCount >= MISS_MAX) { missCount = 0; releaseAuto() }   // ~10 giây không thấy game mới coi là đã thoát
        }
        notifyLive()
    }

    private fun endSessionKeepWatch() { endSession() }

    /** Nút Dừng trên thông báo: kết thúc phiên, ngừng chờ game cho tới khi người dùng mở lại ứng dụng. */
    fun stopFromNotification() {
        suppressed = true
        sources.clear()
        endSession()
        refreshArming()
    }

    // ================================================================ dịch vụ nền (minh bạch, chỉ khi cần)

    val needService: Boolean get() = sessionActive || armed

    private fun updateService() {
        val a = app ?: return
        if (needService) {
            if (!serviceWanted) {
                val ok = NetworkBoosterService.start(a)
                serviceWanted = ok
                serviceNote = if (ok) "" else "Android không cho khởi chạy dịch vụ nền lúc này — giám sát chỉ chạy khi ứng dụng đang mở."
            } else NetworkBoosterService.refresh()
        } else if (serviceWanted) {
            serviceWanted = false
            serviceNote = ""
            NetworkBoosterService.stop(a)
        }
    }

    fun notificationText(): String {
        val j = jitter
        return if (sessionActive && j != null) {
            val g = sessionGame?.let { label(it) + " · " } ?: ""
            "$g ping ${NetFormat.ms(j.lastRtt)} · jitter ${NetFormat.ms(j.jitterNow)} · ${NetFormat.dur(System.currentTimeMillis() - sessionStart)}".trim()
        } else "Đang chờ game để tự giám sát mạng (không đo gì cho tới khi game chạy)."
    }

    // ================================================================ tiện ích

    fun label(pkg: String): String {
        val a = app ?: return pkg
        return try { a.packageManager.getApplicationInfo(pkg, 0).loadLabel(a.packageManager).toString() } catch (_: Throwable) { pkg }
    }

    private fun ensureExec(): ExecutorService? {
        val e = exec
        if (e != null && !e.isShutdown) return e
        val n = Executors.newFixedThreadPool(2) { r -> Thread(r, "net-booster").apply { isDaemon = true } }
        exec = n
        return n
    }

    private fun maybeShutdownExec() {
        if (sessionActive || watching || checkRunning || topAppsLoading || finalizing > 0) return
        exec?.shutdown()
        exec = null
    }

    private fun notifyLive() {
        if (liveScheduled) return
        liveScheduled = true
        main.postDelayed({ liveScheduled = false; onLive?.invoke() }, 400)
    }

    private fun notifyStructure() {
        if (structScheduled) return
        structScheduled = true
        main.postDelayed({ structScheduled = false; onStructure?.invoke() }, 250)
    }

    fun wifiRssiStdev(): Float? = wifiMon?.rssiStdev()

    /** Chỉ yêu cầu UI dựng lại (vd. chọn/xóa phiên lịch sử), không đổi trạng thái giám sát. */
    fun onSettingsChangedUiOnly() { notifyStructure() }

    /** Gọi khi người dùng đổi cài đặt ảnh hưởng tới phiên/auto. Đổi endpoint/khoảng đo có hiệu lực từ lần đo kế tiếp; đổi endpoint cần khởi động lại phiên. */
    fun onSettingsChanged() {
        suppressed = false
        refreshArming()
        notifyStructure()
    }
}
