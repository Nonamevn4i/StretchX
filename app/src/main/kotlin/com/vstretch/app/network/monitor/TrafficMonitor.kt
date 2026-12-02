package com.vstretch.app.network.monitor

import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.TrafficStats
import android.os.Process
import com.vstretch.app.network.AppTraffic

/**
 * Lưu lượng tổng của thiết bị qua TrafficStats (API công khai, không cần quyền). Đây là TỔNG mọi ứng dụng (Wi-Fi + mạng khác):
 * Android 10+ không cho đọc TrafficStats theo UID của ứng dụng khác, nên ở đây KHÔNG biết ứng dụng nào đang truyền — xem [AppTrafficQuery] (cần Usage Access).
 * Phát hiện "tăng bất thường": tốc độ tổng vượt max(ngưỡng sàn, baseline × hệ số) ở 2 lần đo liên tiếp; baseline là trung bình trượt của các mẫu bình thường.
 */
class TrafficMonitor(private val floorBps: Long, private val mult: Int) {
    class Sample(val rxBps: Long, val txBps: Long)

    private var lastRx = -1L
    private var lastTx = -1L
    private var lastT = 0L
    private var startRx = 0L
    private var startTx = 0L
    private var baseline = -1.0
    private var hot = 0
    private var lastSpikeAt = 0L

    var supported = true; private set
    var peakBps = 0L; private set
    var spikes = 0; private set
    var current: Sample? = null; private set

    val sessionRx: Long get() = if (lastRx < 0) 0 else (lastRx - startRx).coerceAtLeast(0)
    val sessionTx: Long get() = if (lastTx < 0) 0 else (lastTx - startTx).coerceAtLeast(0)
    val baselineBps: Long get() = if (baseline < 0) 0 else baseline.toLong()

    fun start(nowMs: Long) {
        val rx = TrafficStats.getTotalRxBytes(); val tx = TrafficStats.getTotalTxBytes()
        supported = rx != TrafficStats.UNSUPPORTED.toLong() && tx != TrafficStats.UNSUPPORTED.toLong()
        startRx = rx; startTx = tx; lastRx = rx; lastTx = tx; lastT = nowMs
    }

    /** @return true nếu lần đo này kích hoạt cảnh báo tăng bất thường (tối đa 1 lần/60 giây). */
    fun tick(nowMs: Long): Boolean {
        if (!supported) return false
        val rx = TrafficStats.getTotalRxBytes(); val tx = TrafficStats.getTotalTxBytes()
        val dt = (nowMs - lastT).coerceAtLeast(1)
        val rxBps = ((rx - lastRx).coerceAtLeast(0) * 1000L) / dt
        val txBps = ((tx - lastTx).coerceAtLeast(0) * 1000L) / dt
        lastRx = rx; lastTx = tx; lastT = nowMs
        current = Sample(rxBps, txBps)
        val total = (rxBps + txBps).toDouble()
        if (total > peakBps) peakBps = total.toLong()
        val limit = maxOf(floorBps.toDouble(), if (baseline < 0) 0.0 else baseline * mult)
        val isHot = baseline >= 0 && total > limit
        if (isHot) hot++ else {
            hot = 0
            baseline = if (baseline < 0) total else baseline * 0.8 + total * 0.2
        }
        if (hot >= 2 && nowMs - lastSpikeAt > 60_000L) { lastSpikeAt = nowMs; spikes++; return true }
        return false
    }
}

/**
 * Thống kê theo ứng dụng bằng NetworkStatsManager (Wi-Fi) — CẦN Usage Access. Độ phân giải thời gian do hệ thống quyết định
 * (bucket thô, có thể trễ) nên chỉ là ƯỚC TÍNH cho cả khoảng thời gian, không phải tốc độ tức thời.
 * Tên ứng dụng có thể không đọc được do giới hạn package visibility (Android 11+) -> hiển thị UID.
 */
object AppTrafficQuery {
    @Suppress("DEPRECATION")
    fun topApps(ctx: Context, fromMs: Long, toMs: Long, gamePkg: String?, limit: Int = 6): List<AppTraffic>? {
        val nsm = ctx.getSystemService(Context.NETWORK_STATS_SERVICE) as? NetworkStatsManager ?: return null
        val rx = HashMap<Int, Long>(); val tx = HashMap<Int, Long>()
        try {
            val st = nsm.querySummary(ConnectivityManager.TYPE_WIFI, null, fromMs, toMs)
            val b = NetworkStats.Bucket()
            try {
                while (st.hasNextBucket()) {
                    st.getNextBucket(b)
                    val uid = b.uid
                    if (uid < 0) continue                  // UID_ALL / UID_REMOVED / UID_TETHERING
                    rx[uid] = (rx[uid] ?: 0L) + b.rxBytes
                    tx[uid] = (tx[uid] ?: 0L) + b.txBytes
                }
            } finally { st.close() }
        } catch (_: SecurityException) { return null } catch (_: Exception) { return null }
        val pm = ctx.packageManager
        val own = Process.myUid()
        return rx.keys.union(tx.keys)
            .filter { it != own }
            .map { uid ->
                val pkgs = try { pm.getPackagesForUid(uid) } catch (_: Exception) { null }
                val pkg = pkgs?.firstOrNull()
                val label = if (pkg != null) try { pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString() } catch (_: Exception) { pkg } else "UID $uid"
                AppTraffic(uid, label, pkg, rx[uid] ?: 0L, tx[uid] ?: 0L, pkgs?.contains(gamePkg) == true)
            }
            .filter { it.rxBytes + it.txBytes > 0 }
            .sortedByDescending { it.rxBytes + it.txBytes }
            .take(limit)
    }
}
