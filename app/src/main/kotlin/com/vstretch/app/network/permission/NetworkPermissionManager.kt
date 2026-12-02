package com.vstretch.app.network.permission

import android.Manifest
import android.app.Activity
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings

/**
 * Quản lý quyền của Network Booster. Chỉ báo trạng thái + hướng dẫn cấp; không quyền nào là bắt buộc để mở trang hay dùng Giám sát thủ công.
 *  - Usage Access (PACKAGE_USAGE_STATS): quyền đặc biệt, người dùng tự bật trong Cài đặt. Cần cho tự phát hiện game và thống kê theo ứng dụng.
 *  - Vị trí (ACCESS_FINE_LOCATION): CHỈ để Android cho phép đọc tên Wi-Fi (SSID). Không dùng định vị, không lưu SSID.
 *  - Thông báo (Android 13+): để hiện thông báo dịch vụ giám sát.
 */
object NetworkPermissionManager {
    class Item(val id: String, val title: String, val granted: Boolean, val why: String, val ifDenied: String, val canRequestInApp: Boolean)

    @Suppress("DEPRECATION")
    fun hasUsageAccess(ctx: Context): Boolean {
        return try {
            val ops = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            val mode = if (Build.VERSION.SDK_INT >= 29) ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
            else ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
            mode == AppOpsManager.MODE_ALLOWED
        } catch (_: Exception) { false }
    }

    fun hasLocation(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasNotifications(ctx: Context) =
        Build.VERSION.SDK_INT < 33 || ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun items(ctx: Context): List<Item> = listOf(
        Item("usage", "Usage Access", hasUsageAccess(ctx),
            "Để tự phát hiện game đang chạy và xem thống kê lưu lượng theo ứng dụng.",
            "Vẫn dùng được Giám sát thủ công, đo ping/jitter/Wi-Fi và lưu lượng tổng; chỉ mất tự phát hiện game (trừ game chạy bằng phiên StretchX) và thống kê theo ứng dụng.", false),
        Item("location", "Vị trí (chỉ để đọc tên Wi-Fi)", hasLocation(ctx),
            "Android chỉ cho đọc SSID khi ứng dụng có quyền vị trí và dịch vụ vị trí đang bật. StretchX không định vị và không lưu tên Wi-Fi.",
            "Không hiển thị tên Wi-Fi; RSSI, tần số, tốc độ liên kết vẫn đọc bình thường.", true),
        Item("notif", "Thông báo", hasNotifications(ctx),
            "Hiện thông báo minh bạch khi dịch vụ giám sát chạy ở nền (kèm nút Dừng).",
            "Dịch vụ vẫn chạy nhưng bạn sẽ không thấy thông báo; hãy dừng giám sát ngay trong ứng dụng.", Build.VERSION.SDK_INT >= 33)
    )

    fun requestLocation(a: Activity) {
        a.requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 7101)
    }

    fun requestNotifications(a: Activity) {
        if (Build.VERSION.SDK_INT >= 33) a.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7102)
    }

    fun openUsageAccess(a: Activity) {
        try {
            a.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:" + a.packageName)))
        } catch (_: Exception) {
            try { a.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) } catch (_: Exception) { openAppSettings(a) }
        }
    }

    fun openAppSettings(a: Activity) {
        try {
            a.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + a.packageName)))
        } catch (_: Exception) {}
    }
}
