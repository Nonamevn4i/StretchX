package com.vstretch.app.network.monitor

import com.vstretch.app.network.Endpoint
import com.vstretch.app.network.Proto
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer

/**
 * Đo độ trễ bằng API công khai, KHÔNG cần quyền đặc biệt:
 *  - TCP_CONNECT: thời gian bắt tay TCP tới host:port (ICMP ping cần root nên không dùng). Đây là RTT tới endpoint kiểm tra, không phải tới máy chủ game.
 *  - UDP_ECHO: gửi datagram có số thứ tự tới máy chủ echo UDP và chờ nhận lại đúng datagram đó. Chỉ khi đó mất gói mới đo được.
 * Hàm [probe] BLOCKING (tối đa ~timeoutMs) -> luôn gọi từ luồng nền. Mỗi lần gọi đúng một lần thử, không tự thử lại.
 */
object PingMonitor {
    class Result(val rttMs: Float?, val error: String?)

    private const val MAGIC = 0x53583031   // "SX01"
    @Volatile private var cHost: String? = null
    @Volatile private var cAddr: InetAddress? = null
    @Volatile private var cAt = 0L
    private const val DNS_TTL_MS = 5 * 60_000L

    /** Phân giải tên miền một lần rồi dùng lại: RTT không được cộng thêm thời gian DNS. */
    private fun resolve(host: String): InetAddress? {
        val now = System.currentTimeMillis()
        val a = cAddr
        if (a != null && cHost == host && now - cAt < DNS_TTL_MS) return a
        val r = try { InetAddress.getByName(host) } catch (_: Exception) { null }
        if (r != null) { cHost = host; cAddr = r; cAt = now }
        return r
    }

    fun resetCache() { cHost = null; cAddr = null; cAt = 0L }

    fun probe(ep: Endpoint, timeoutMs: Int, seq: Int): Result {
        val addr = resolve(ep.host) ?: return Result(null, "Không phân giải được ${ep.host}")
        return if (ep.proto == Proto.UDP_ECHO) udp(addr, ep.port, timeoutMs, seq) else tcp(addr, ep.port, timeoutMs)
    }

    private fun tcp(addr: InetAddress, port: Int, timeoutMs: Int): Result {
        val s = Socket()
        return try {
            val t0 = System.nanoTime()
            s.connect(InetSocketAddress(addr, port), timeoutMs)
            Result((System.nanoTime() - t0) / 1_000_000f, null)
        } catch (e: java.net.SocketTimeoutException) {
            Result(null, "Hết thời gian chờ (${timeoutMs} ms)")
        } catch (e: Exception) {
            Result(null, e.javaClass.simpleName + (e.message?.let { ": $it" } ?: ""))
        } finally {
            try { s.close() } catch (_: Exception) {}
        }
    }

    private fun udp(addr: InetAddress, port: Int, timeoutMs: Int, seq: Int): Result {
        var ds: DatagramSocket? = null
        return try {
            ds = DatagramSocket()
            ds.connect(addr, port)
            val out = ByteBuffer.allocate(16).putInt(MAGIC).putInt(seq).putLong(System.nanoTime()).array()
            val buf = ByteArray(64)
            val t0 = System.nanoTime()
            ds.send(DatagramPacket(out, out.size))
            val deadline = t0 + timeoutMs * 1_000_000L
            var result: Result? = null
            while (result == null) {
                val left = ((deadline - System.nanoTime()) / 1_000_000L).toInt()
                if (left <= 0) { result = Result(null, "Không nhận lại datagram (${timeoutMs} ms)"); break }
                ds.soTimeout = left
                val pkt = DatagramPacket(buf, buf.size)
                try { ds.receive(pkt) } catch (_: java.net.SocketTimeoutException) { result = Result(null, "Không nhận lại datagram (${timeoutMs} ms)"); break }
                val rtt = (System.nanoTime() - t0) / 1_000_000f
                if (pkt.length >= 8) {
                    val bb = ByteBuffer.wrap(pkt.data, 0, pkt.length)
                    if (bb.getInt() == MAGIC && bb.getInt() == seq) result = Result(rtt, null)   // đúng datagram của lần gửi này; gói muộn của lần trước bị bỏ qua
                }
            }
            result
        } catch (e: Exception) {
            Result(null, e.javaClass.simpleName + (e.message?.let { ": $it" } ?: ""))
        } finally {
            try { ds?.close() } catch (_: Exception) {}
        } ?: Result(null, "Lỗi không xác định")
    }
}
