package com.vstretch.app.network.gaming

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context

/**
 * Phát hiện ứng dụng foreground bằng UsageStatsManager.queryEvents (cần Usage Access do người dùng tự cấp; không cần Shizuku/Accessibility).
 * BLOCKING nhẹ (một lời gọi binder) -> gọi từ luồng nền. Không phát hiện được thì trả về null (không đoán).
 */
class GameWatcher(ctx: Context) {
    private val app = ctx.applicationContext
    private var fg: String? = null
    private var lastQuery = 0L
    @Volatile var lastError: String? = null; private set

    fun reset() { fg = null; lastQuery = 0L }

    @Suppress("DEPRECATION")
    fun poll(): String? {
        val usm = app.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
        if (usm == null) { lastError = "Thiết bị không có UsageStatsManager"; return null }
        val now = System.currentTimeMillis()
        val from = if (lastQuery == 0L) now - 2 * 3600_000L else lastQuery - 3000L   // lần đầu: nhìn lại 2 giờ để biết app đang ở trên cùng
        try {
            val ev = usm.queryEvents(from, now)
            val e = UsageEvents.Event()
            while (ev.hasNextEvent()) {
                ev.getNextEvent(e)
                when (e.eventType) {
                    UsageEvents.Event.MOVE_TO_FOREGROUND -> fg = e.packageName
                    UsageEvents.Event.MOVE_TO_BACKGROUND -> if (e.packageName == fg) fg = null
                    UsageEvents.Event.SCREEN_NON_INTERACTIVE -> fg = null
                }
            }
            lastQuery = now
            lastError = null
        } catch (_: SecurityException) {
            lastError = "Chưa cấp Usage Access"
            return null
        } catch (e: Exception) {
            lastError = e.javaClass.simpleName
            return null
        }
        return fg
    }
}
