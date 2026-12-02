package com.vstretch.app.network.monitor

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Thống kê RTT cho một phiên.
 * Jitter (đơn vị ms) = |RTT[i] − RTT[i−1]| giữa HAI LẦN ĐO THÀNH CÔNG LIÊN TIẾP (nếu lần trước thất bại thì không tính cặp đó).
 *  - Jitter hiện tại: giá trị của cặp gần nhất. Jitter trung bình: trung bình mọi cặp trong phiên.
 *  - Ổn định ngắn hạn dựa trên cửa sổ [WINDOW] mẫu gần nhất.
 * Thất bại (timeout/lỗi) KHÔNG phải mất gói trừ khi dùng UDP echo — xem [lossPct].
 */
class JitterAnalyzer(private val udp: Boolean) {
    var sent = 0; private set
    var ok = 0; private set
    var failed = 0; private set
    var sumRtt = 0.0; private set
    var minRtt = Float.NaN; private set
    var maxRtt = Float.NaN; private set
    var lastRtt = Float.NaN; private set
    var jitterNow = Float.NaN; private set
    private var jitterSum = 0.0
    private var jitterN = 0
    private var prevOk = false
    var consecFail = 0; private set
    private val window = ArrayList<Float>()   // NaN = thất bại

    /** @return jitter của mẫu này (NaN nếu không tính được). */
    fun add(rtt: Float?): Float {
        sent++
        var j = Float.NaN
        if (rtt == null || rtt.isNaN()) {
            failed++; consecFail++
            prevOk = false
            window.add(Float.NaN)
        } else {
            ok++; consecFail = 0
            sumRtt += rtt
            if (minRtt.isNaN() || rtt < minRtt) minRtt = rtt
            if (maxRtt.isNaN() || rtt > maxRtt) maxRtt = rtt
            if (prevOk && !lastRtt.isNaN()) {
                j = abs(rtt - lastRtt)
                jitterNow = j; jitterSum += j; jitterN++
            }
            lastRtt = rtt; prevOk = true
            window.add(rtt)
        }
        if (window.size > WINDOW) window.removeAt(0)
        return j
    }

    val avgRtt: Float get() = if (ok == 0) Float.NaN else (sumRtt / ok).toFloat()
    val avgJitter: Float get() = if (jitterN == 0) Float.NaN else (jitterSum / jitterN).toFloat()

    /** Tỉ lệ thất bại thăm dò (0..1). KHÔNG đồng nghĩa mất gói với TCP. */
    val failRate: Float get() = if (sent == 0) 0f else failed.toFloat() / sent

    /** Mất gói (%) — CHỈ có khi giao thức đo hỗ trợ (UDP echo). TCP -> null (hiển thị N/A). */
    val lossPct: Float? get() = if (udp && sent > 0) failed * 100f / sent else null

    fun windowFailRate(): Float {
        if (window.isEmpty()) return 0f
        return window.count { it.isNaN() }.toFloat() / window.size
    }

    fun windowSamples(): Int = window.size

    fun windowAvgJitter(): Float {
        var s = 0.0; var n = 0; var prev = Float.NaN
        for (v in window) {
            if (!v.isNaN() && !prev.isNaN()) { s += abs(v - prev); n++ }
            prev = v
        }
        return if (n == 0) Float.NaN else (s / n).toFloat()
    }

    fun windowStdev(): Float {
        val v = window.filter { !it.isNaN() }
        if (v.size < 3) return Float.NaN
        val m = v.average()
        return sqrt(v.sumOf { (it - m) * (it - m) } / v.size).toFloat()
    }

    fun windowAvg(): Float {
        val v = window.filter { !it.isNaN() }
        return if (v.isEmpty()) Float.NaN else v.average().toFloat()
    }

    /** Xu hướng: trung bình 5 mẫu gần nhất so với 5 mẫu trước đó (>±15% mới coi là tăng/giảm). */
    fun trend(): Int {
        val v = window.filter { !it.isNaN() }
        if (v.size < 10) return 0
        val a = v.takeLast(5).average()
        val b = v.dropLast(5).takeLast(5).average()
        if (b <= 0.0) return 0
        val r = a / b
        return if (r > 1.15) 1 else if (r < 0.85) -1 else 0
    }

    companion object { const val WINDOW = 30 }
}
