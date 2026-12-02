package com.vstretch.app.network.wifi

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Handler
import com.vstretch.app.network.EvType
import com.vstretch.app.network.WifiSnap
import kotlin.math.sqrt

/**
 * Theo dõi Wi-Fi/mạng mặc định bằng ConnectivityManager.NetworkCallback (đăng ký 1 lần, không quét Wi-Fi, không đổi mạng, không đụng router).
 * Mọi callback chạy trên [handler] (luồng chính). RSSI/tần số/tốc độ liên kết đọc từ WifiManager.connectionInfo (deprecated nhưng vẫn là API công khai);
 * trường nào Android không trả (hoặc bị giới hạn) sẽ là null. SSID chỉ có khi đã cấp quyền vị trí và bật dịch vụ vị trí.
 */
class WifiMonitor(ctx: Context, private val handler: Handler, private val listener: Listener) {
    interface Listener {
        fun onWifiChanged(snap: WifiSnap)
        fun onNetworkEvent(type: EvType, text: String)
    }

    private val app = ctx.applicationContext
    private val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val wm = app.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private var registered = false
    private var first = true
    private var lastTransport: String? = null
    private var lostAt = 0L
    private var lastRssi: Int? = null

    private val rssiHist = ArrayList<Int>()

    var interruptions = 0; private set
    var interruptionMs = 0L; private set
    var networkChanges = 0; private set

    private val cb = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val snap = read()
            if (first) { first = false; lastTransport = snap.transport; listener.onWifiChanged(snap); return }
            val now = System.currentTimeMillis()
            if (lostAt > 0L) {
                val gap = now - lostAt
                interruptions++; interruptionMs += gap
                lostAt = 0L
                listener.onNetworkEvent(EvType.WIFI_RECONNECTED, "Đã kết nối lại (${label(snap.transport)}) sau ${String.format(java.util.Locale.US, "%.1f", gap / 1000.0)} s")
            }
            if (lastTransport != null && lastTransport != snap.transport && snap.transport != "NONE") {
                networkChanges++
                listener.onNetworkEvent(EvType.NETWORK_SWITCHED, "Chuyển mạng: ${label(lastTransport!!)} → ${label(snap.transport)}")
            }
            lastTransport = snap.transport
            listener.onWifiChanged(snap)
        }

        override fun onLost(network: Network) {
            first = false
            if (lostAt == 0L) lostAt = System.currentTimeMillis()
            listener.onNetworkEvent(EvType.WIFI_DISCONNECTED,
                if (lastTransport == "WIFI") "Wi-Fi ngắt kết nối" else "Mất kết nối mạng")
            listener.onWifiChanged(WifiSnap(System.currentTimeMillis(), "NONE", false, null, null, null, null))
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            listener.onWifiChanged(read())
        }
    }

    fun start() {
        if (registered) return
        first = true; lostAt = 0L; interruptions = 0; interruptionMs = 0L; networkChanges = 0
        rssiHist.clear(); lastRssi = null
        lastTransport = read().transport.takeIf { it != "NONE" }
        try {
            cm.registerDefaultNetworkCallback(cb, handler)
            registered = true
        } catch (_: Exception) { registered = false }
    }

    fun stop() {
        if (!registered) return
        try { cm.unregisterNetworkCallback(cb) } catch (_: Exception) {}
        registered = false
    }

    val isRunning: Boolean get() = registered

    /** Đặt lại bộ đếm khi bắt đầu một phiên (không ảnh hưởng việc đang theo dõi). */
    fun resetCounters() {
        interruptions = 0; interruptionMs = 0L; networkChanges = 0
        rssiHist.clear(); lastRssi = null
    }

    /** Đọc ngay (không quét). Dùng để bổ sung mẫu RSSI theo nhịp traffic và khi mở trang. */
    @Suppress("DEPRECATION")
    fun read(): WifiSnap {
        val now = System.currentTimeMillis()
        val net = try { cm.activeNetwork } catch (_: Exception) { null }
        val caps = if (net != null) try { cm.getNetworkCapabilities(net) } catch (_: Exception) { null } else null
        if (caps == null) return WifiSnap(now, "NONE", false, null, null, null, null)
        val transport = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WIFI"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "CELLULAR"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ETHERNET"
            else -> "OTHER"
        }
        val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        var rssi: Int? = null; var freq: Int? = null; var link: Int? = null; var ssid: String? = null
        if (transport == "WIFI") {
            try {
                val info = wm?.connectionInfo
                if (info != null) {
                    if (info.rssi in -126..-1) rssi = info.rssi
                    if (info.frequency > 0) freq = info.frequency
                    if (info.linkSpeed > 0) link = info.linkSpeed
                    val raw = info.ssid
                    if (hasLocation() && raw != null && raw != "<unknown ssid>" && raw != "0x") ssid = raw.trim('"')
                }
            } catch (_: Exception) {}
            if (rssi == null && android.os.Build.VERSION.SDK_INT >= 29) {
                val s = caps.signalStrength
                if (s != Int.MIN_VALUE && s in -126..-1) rssi = s
            }
        }
        return WifiSnap(now, transport, validated, rssi, freq, link, ssid)
    }

    /** Ghi nhận mẫu RSSI (cửa sổ 6 mẫu) và trả về độ lệch chuẩn (dB), null nếu chưa đủ mẫu. */
    fun addRssi(r: Int?): Float? {
        if (r == null) return null
        rssiHist.add(r)
        if (rssiHist.size > 6) rssiHist.removeAt(0)
        lastRssi = r
        return rssiStdev()
    }

    fun rssiStdev(): Float? {
        if (rssiHist.size < 4) return null
        val m = rssiHist.average()
        return sqrt(rssiHist.sumOf { (it - m) * (it - m) } / rssiHist.size).toFloat()
    }

    private fun hasLocation() =
        app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun label(t: String) = when (t) {
        "WIFI" -> "Wi-Fi"; "CELLULAR" -> "Di động"; "ETHERNET" -> "Ethernet"; "NONE" -> "Không có mạng"; else -> "Mạng khác"
    }
}
