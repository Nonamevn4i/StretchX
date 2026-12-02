package com.vstretch.app.network

import java.util.Locale

/** Giao thức đo. TCP_CONNECT = thời gian bắt tay TCP (không phải ICMP, không đo được mất gói). UDP_ECHO = cần máy chủ echo UDP thật; chỉ khi đó mới có packet loss. */
enum class Proto { TCP_CONNECT, UDP_ECHO }

class Endpoint(val host: String, val port: Int, val proto: Proto) {
    fun label(): String = "$host:$port · " + (if (proto == Proto.TCP_CONNECT) "TCP connect" else "UDP echo")
}

/** Nguồn kích hoạt phiên giám sát (Hybrid): chỉ có một phiên, nhiều nguồn cùng giữ nó sống. */
enum class Source { MANUAL, AUTO }

enum class Stability { STABLE, FAIR, UNSTABLE, UNKNOWN }

enum class EvType { SESSION, WIFI_DISCONNECTED, WIFI_RECONNECTED, NETWORK_SWITCHED, SIGNAL_WEAK, SIGNAL_FLUCTUATING, PING_SPIKE, PROBE_FAILURES, TRAFFIC_SPIKE }

class NetEvent(val t: Long, val type: EvType, val text: String)

/** Ảnh chụp trạng thái Wi-Fi. Trường nào Android không cho đọc thì là null (không đoán). */
class WifiSnap(
    val t: Long,
    val transport: String,          // WIFI | CELLULAR | ETHERNET | OTHER | NONE
    val validated: Boolean,         // hệ thống xác nhận có Internet
    val rssi: Int?,
    val freqMhz: Int?,
    val linkMbps: Int?,
    val ssid: String?
) {
    val connected: Boolean get() = transport != "NONE"
    val isWifi: Boolean get() = transport == "WIFI"
    fun band(): String? {
        val f = freqMhz ?: return null
        return when {
            f in 2400..2500 -> "2.4 GHz"
            f in 4900..5900 -> "5 GHz"
            f in 5925..7125 -> "6 GHz"
            else -> "$f MHz"
        }
    }
}

class AppTraffic(val uid: Int, val label: String, val pkg: String?, val rxBytes: Long, val txBytes: Long, val isGame: Boolean)

object NetFormat {
    fun ms(v: Float?): String = if (v == null || v.isNaN()) "—" else if (v >= 100f) String.format(Locale.US, "%.0f ms", v) else String.format(Locale.US, "%.1f ms", v)
    fun bytes(b: Long): String = when {
        b < 1024L -> "$b B"
        b < 1024L * 1024 -> String.format(Locale.US, "%.1f KB", b / 1024.0)
        b < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", b / 1048576.0)
        else -> String.format(Locale.US, "%.2f GB", b / 1073741824.0)
    }
    fun rate(bps: Long): String = bytes(bps) + "/s"
    fun dur(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
        else String.format(Locale.US, "%02d:%02d", s / 60, s % 60)
    }
}
