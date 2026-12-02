package com.vstretch.app.network

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Hồ sơ mạng của một game (Gaming Network Mode). Endpoint rỗng = dùng endpoint chung. */
class GameNetProfile(val pkg: String, var auto: Boolean = true, var host: String = "", var port: Int = 0, var proto: Proto = Proto.TCP_CONNECT)

/** Cấu hình Network Booster. Mặc định theo yêu cầu: Hybrid ON, Balanced ON, tự giám sát ON, tự lưu lịch sử ON. Không thay đổi cấu hình mạng nào. */
class NetworkPrefs(ctx: Context) {
    private val sp = ctx.applicationContext.getSharedPreferences("stretchx_network", Context.MODE_PRIVATE)

    var hybrid: Boolean get() = sp.getBoolean("hybrid", true); set(v) { sp.edit().putBoolean("hybrid", v).apply() }
    var balanced: Boolean get() = sp.getBoolean("balanced", true); set(v) { sp.edit().putBoolean("balanced", v).apply() }
    var autoMonitor: Boolean get() = sp.getBoolean("autoMonitor", true); set(v) { sp.edit().putBoolean("autoMonitor", v).apply() }
    var autoHistory: Boolean get() = sp.getBoolean("autoHistory", true); set(v) { sp.edit().putBoolean("autoHistory", v).apply() }

    // Khoảng thời gian tùy chỉnh (chỉ dùng khi Balanced tắt).
    var customPingMs: Int get() = sp.getInt("customPingMs", BAL_PING_MS); set(v) { sp.edit().putInt("customPingMs", v.coerceIn(1000, 30000)).apply() }
    var customTrafficMs: Int get() = sp.getInt("customTrafficMs", BAL_TRAFFIC_MS); set(v) { sp.edit().putInt("customTrafficMs", v.coerceIn(3000, 60000)).apply() }
    var timeoutMs: Int get() = sp.getInt("timeoutMs", 1500); set(v) { sp.edit().putInt("timeoutMs", v.coerceIn(300, 5000)).apply() }

    val pingMs: Int get() = if (balanced) BAL_PING_MS else customPingMs
    val trafficMs: Int get() = if (balanced) BAL_TRAFFIC_MS else customTrafficMs

    // Endpoint chung.
    var host: String get() = sp.getString("host", "1.1.1.1") ?: "1.1.1.1"; set(v) { sp.edit().putString("host", v.trim()).apply() }
    var port: Int get() = sp.getInt("port", 443); set(v) { sp.edit().putInt("port", v.coerceIn(1, 65535)).apply() }
    var proto: Proto
        get() = if (sp.getString("proto", "TCP") == "UDP") Proto.UDP_ECHO else Proto.TCP_CONNECT
        set(v) { sp.edit().putString("proto", if (v == Proto.UDP_ECHO) "UDP" else "TCP").apply() }

    // Ngưỡng đánh giá — tham khảo, có thể chỉnh, KHÔNG phải tiêu chuẩn cho mọi game.
    var rssiWeak: Int get() = sp.getInt("rssiWeak", -75); set(v) { sp.edit().putInt("rssiWeak", v.coerceIn(-100, -40)).apply() }
    var rssiFluctDb: Int get() = sp.getInt("rssiFluctDb", 6); set(v) { sp.edit().putInt("rssiFluctDb", v.coerceIn(2, 20)).apply() }
    var jitterFairMs: Int get() = sp.getInt("jitterFairMs", 15); set(v) { sp.edit().putInt("jitterFairMs", v.coerceIn(2, 200)).apply() }
    var jitterBadMs: Int get() = sp.getInt("jitterBadMs", 40); set(v) { sp.edit().putInt("jitterBadMs", v.coerceIn(5, 500)).apply() }
    var failFairPct: Int get() = sp.getInt("failFairPct", 2); set(v) { sp.edit().putInt("failFairPct", v.coerceIn(1, 50)).apply() }
    var failBadPct: Int get() = sp.getInt("failBadPct", 8); set(v) { sp.edit().putInt("failBadPct", v.coerceIn(2, 90)).apply() }
    var pingHighMs: Int get() = sp.getInt("pingHighMs", 100); set(v) { sp.edit().putInt("pingHighMs", v.coerceIn(20, 1000)).apply() }
    var spikeFloorKBps: Int get() = sp.getInt("spikeFloorKBps", 512); set(v) { sp.edit().putInt("spikeFloorKBps", v.coerceIn(64, 102400)).apply() }
    var spikeMult: Int get() = sp.getInt("spikeMult", 4); set(v) { sp.edit().putInt("spikeMult", v.coerceIn(2, 20)).apply() }

    fun globalEndpoint() = Endpoint(host.ifBlank { "1.1.1.1" }, port, proto)

    // ---- hồ sơ game
    fun profiles(): MutableList<GameNetProfile> {
        val out = ArrayList<GameNetProfile>()
        try {
            val a = JSONArray(sp.getString("profiles", "[]") ?: "[]")
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val pkg = o.optString("pkg")
                if (pkg.isBlank()) continue
                out.add(GameNetProfile(pkg, o.optBoolean("auto", true), o.optString("host", ""), o.optInt("port", 0),
                    if (o.optString("proto") == "UDP") Proto.UDP_ECHO else Proto.TCP_CONNECT))
            }
        } catch (_: Exception) {}
        return out
    }

    fun saveProfiles(list: List<GameNetProfile>) {
        val a = JSONArray()
        list.forEach { p ->
            a.put(JSONObject().put("pkg", p.pkg).put("auto", p.auto).put("host", p.host).put("port", p.port)
                .put("proto", if (p.proto == Proto.UDP_ECHO) "UDP" else "TCP"))
        }
        sp.edit().putString("profiles", a.toString()).apply()
    }

    fun endpointFor(pkg: String?): Endpoint {
        if (pkg != null) {
            val p = profiles().firstOrNull { it.pkg == pkg }
            if (p != null && p.host.isNotBlank() && p.port in 1..65535) return Endpoint(p.host, p.port, p.proto)
        }
        return globalEndpoint()
    }

    companion object {
        const val BAL_PING_MS = 2500       // Balanced: 2–3 giây/lần
        const val BAL_TRAFFIC_MS = 7000    // Balanced: 5–10 giây/lần
    }
}
