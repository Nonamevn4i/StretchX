package com.vstretch.app.network

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import com.vstretch.app.MainActivity
import com.vstretch.app.R

/**
 * Foreground service MINH BẠCH, chỉ chạy khi thực sự cần: đang có phiên giám sát, hoặc đang "chờ game" (tự động giám sát đã bật, có game trong danh sách).
 * Có thông báo kèm nút Dừng. Tự tắt khi không còn cần. Không sticky: nếu hệ thống giết tiến trình thì không tự sống lại.
 * Android 12+ chỉ cho khởi chạy foreground service khi ứng dụng đang hiển thị -> nếu bị từ chối, Engine ghi chú và vẫn giám sát khi app mở.
 */
class NetworkBoosterService : Service() {
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        NetworkEngine.init(applicationContext)
        startFg()
        if (i?.action == ACTION_STOP) {
            NetworkEngine.stopFromNotification()
            stopSelf()
            return START_NOT_STICKY
        }
        if (!NetworkEngine.needService) { stopSelf(); return START_NOT_STICKY }
        instance = this
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun build(): Notification {
        val stop = PendingIntent.getService(
            this, 31, Intent(this, NetworkBoosterService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val open = PendingIntent.getActivity(
            this, 32, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val text = NetworkEngine.notificationText()
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("StretchX · Network Booster")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), "Dừng", stop).build())
            .setOngoing(true)
            .build()
    }

    private fun startFg() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Network Booster", NotificationManager.IMPORTANCE_LOW))
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTIF_ID, build())
    }

    private fun update() {
        try { getSystemService(NotificationManager::class.java).notify(NOTIF_ID, build()) } catch (_: Throwable) {}
    }

    companion object {
        const val ACTION_STOP = "com.vstretch.app.NETBOOSTER_STOP"
        private const val CHANNEL = "netbooster"
        private const val NOTIF_ID = 31
        @Volatile private var instance: NetworkBoosterService? = null

        /** @return false nếu Android không cho khởi chạy (vd. ứng dụng đang ở nền). */
        fun start(ctx: Context): Boolean = try {
            ctx.startForegroundService(Intent(ctx, NetworkBoosterService::class.java))
            true
        } catch (_: Exception) { false }

        fun stop(ctx: Context) {
            try { ctx.stopService(Intent(ctx, NetworkBoosterService::class.java)) } catch (_: Exception) {}
        }

        /** Cập nhật nội dung thông báo (gọi theo nhịp traffic, thưa). */
        fun refresh() { instance?.update() }
    }
}
