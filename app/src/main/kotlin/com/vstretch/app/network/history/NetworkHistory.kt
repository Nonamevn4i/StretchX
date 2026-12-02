package com.vstretch.app.network.history

import android.content.Context
import com.vstretch.app.network.AppTraffic
import com.vstretch.app.network.EvType
import com.vstretch.app.network.NetEvent
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** Một phiên giám sát đã kết thúc. Không lưu SSID/BSSID/IP; chỉ số liệu chất lượng mạng. */
class SessionRecord(
    val id: String,
    val pkg: String?,                 // null = phiên thủ công, không gắn game
    val sources: String,              // MANUAL | AUTO | MANUAL+AUTO
    val start: Long,
    val end: Long,
    val endpoint: String,
    val probes: Int,
    val failures: Int,
    val avgPing: Float?, val minPing: Float?, val maxPing: Float?,
    val avgJitter: Float?,
    val lossPct: Float?,              // chỉ có với UDP echo, ngược lại null (N/A)
    val avgRssi: Int?, val minRssi: Int?,
    val networkChanges: Int,
    val interruptions: Int, val interruptionMs: Long,
    val rxBytes: Long, val txBytes: Long, val peakBps: Long, val trafficSpikes: Int,
    val stability: String,
    val pingSeries: FloatArray,       // đã giảm mẫu; NaN = thất bại
    val jitterSeries: FloatArray,
    val events: List<NetEvent>,
    val topApps: List<AppTraffic>
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("pkg", pkg ?: "").put("src", sources).put("start", start).put("end", end).put("ep", endpoint)
        .put("probes", probes).put("fail", failures)
        .put("avgPing", d(avgPing)).put("minPing", d(minPing)).put("maxPing", d(maxPing)).put("avgJitter", d(avgJitter)).put("loss", d(lossPct))
        .put("avgRssi", avgRssi ?: JSONObject.NULL).put("minRssi", minRssi ?: JSONObject.NULL)
        .put("netChg", networkChanges).put("intr", interruptions).put("intrMs", interruptionMs)
        .put("rx", rxBytes).put("tx", txBytes).put("peak", peakBps).put("spikes", trafficSpikes).put("stab", stability)
        .put("ping", arr(pingSeries)).put("jit", arr(jitterSeries))
        .put("events", JSONArray().also { a -> events.forEach { e -> a.put(JSONObject().put("t", e.t).put("ty", e.type.name).put("tx", e.text)) } })
        .put("apps", JSONArray().also { a -> topApps.forEach { t -> a.put(JSONObject().put("uid", t.uid).put("l", t.label).put("p", t.pkg ?: "").put("rx", t.rxBytes).put("tx", t.txBytes).put("g", t.isGame)) } })

    companion object {
        private fun d(v: Float?): Any = if (v == null || v.isNaN()) JSONObject.NULL else v.toDouble()
        private fun arr(v: FloatArray) = JSONArray().also { a -> v.forEach { a.put(if (it.isNaN()) -1.0 else it.toDouble()) } }
        private fun fl(o: JSONObject, k: String): Float? = if (o.isNull(k) || !o.has(k)) null else o.optDouble(k).toFloat()
        private fun ints(o: JSONObject, k: String): Int? = if (o.isNull(k) || !o.has(k)) null else o.optInt(k)
        private fun series(a: JSONArray?): FloatArray {
            if (a == null) return FloatArray(0)
            return FloatArray(a.length()) { i -> val v = a.optDouble(i, -1.0); if (v < 0) Float.NaN else v.toFloat() }
        }

        fun fromJson(o: JSONObject): SessionRecord {
            val ev = ArrayList<NetEvent>()
            o.optJSONArray("events")?.let { a ->
                for (i in 0 until a.length()) {
                    val e = a.getJSONObject(i)
                    val ty = try { EvType.valueOf(e.optString("ty")) } catch (_: Exception) { EvType.SESSION }
                    ev.add(NetEvent(e.optLong("t"), ty, e.optString("tx")))
                }
            }
            val apps = ArrayList<AppTraffic>()
            o.optJSONArray("apps")?.let { a ->
                for (i in 0 until a.length()) {
                    val e = a.getJSONObject(i)
                    apps.add(AppTraffic(e.optInt("uid"), e.optString("l"), e.optString("p").ifBlank { null }, e.optLong("rx"), e.optLong("tx"), e.optBoolean("g")))
                }
            }
            return SessionRecord(
                o.optString("id"), o.optString("pkg").ifBlank { null }, o.optString("src"), o.optLong("start"), o.optLong("end"), o.optString("ep"),
                o.optInt("probes"), o.optInt("fail"),
                fl(o, "avgPing"), fl(o, "minPing"), fl(o, "maxPing"), fl(o, "avgJitter"), fl(o, "loss"),
                ints(o, "avgRssi"), ints(o, "minRssi"),
                o.optInt("netChg"), o.optInt("intr"), o.optLong("intrMs"),
                o.optLong("rx"), o.optLong("tx"), o.optLong("peak"), o.optInt("spikes"), o.optString("stab"),
                series(o.optJSONArray("ping")), series(o.optJSONArray("jit")), ev, apps
            )
        }
    }
}

/** Lưu lịch sử nhẹ: một file JSON trong bộ nhớ riêng của app, tối đa [MAX] phiên (cũ nhất bị loại). Ghi file trên luồng nền. */
object NetworkHistory {
    private const val FILE = "network_history.json"
    private const val MAX = 50
    private var app: Context? = null
    private var cache: MutableList<SessionRecord>? = null
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "net-history").apply { isDaemon = true } }

    @Synchronized fun init(ctx: Context) { if (app == null) app = ctx.applicationContext }

    @Synchronized private fun load(): MutableList<SessionRecord> {
        cache?.let { return it }
        val out = ArrayList<SessionRecord>()
        val ctx = app
        if (ctx != null) {
            try {
                val f = File(ctx.filesDir, FILE)
                if (f.exists()) {
                    val a = JSONArray(f.readText())
                    for (i in 0 until a.length()) out.add(SessionRecord.fromJson(a.getJSONObject(i)))
                }
            } catch (_: Exception) { out.clear() }
        }
        cache = out
        return out
    }

    /** Mới nhất trước. */
    @Synchronized fun list(): List<SessionRecord> = load().sortedByDescending { it.start }

    @Synchronized fun get(id: String): SessionRecord? = load().firstOrNull { it.id == id }

    @Synchronized fun add(r: SessionRecord) {
        val l = load()
        l.add(r)
        while (l.size > MAX) { val oldest = l.minByOrNull { it.start } ?: break; l.remove(oldest) }
        persist(l)
    }

    @Synchronized fun delete(id: String): Boolean {
        val l = load()
        val ok = l.removeAll { it.id == id }
        if (ok) persist(l)
        return ok
    }

    @Synchronized fun clear() {
        val l = load()
        l.clear()
        persist(l)
    }

    private fun persist(l: List<SessionRecord>) {
        val ctx = app ?: return
        val json = try { JSONArray().also { a -> l.forEach { a.put(it.toJson()) } }.toString() } catch (_: Exception) { return }
        io.execute {
            try {
                val f = File(ctx.filesDir, FILE)
                val tmp = File(ctx.filesDir, "$FILE.tmp")
                tmp.writeText(json)
                if (!tmp.renameTo(f)) { f.writeText(json); tmp.delete() }
            } catch (_: Exception) {}
        }
    }
}
