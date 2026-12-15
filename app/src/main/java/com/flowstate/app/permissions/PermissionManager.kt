package com.flowstate.app.permissions

import android.Manifest
import android.app.AlarmManager
import android.app.AppOpsManager
import android.app.NotificationManager
import android.app.admin.DevicePolicyManager
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import com.flowstate.app.service.FlowAccessibilityService
import com.flowstate.app.service.FlowDeviceAdminReceiver
import com.flowstate.app.service.FlowNotificationListener
import com.flowstate.app.system.ShizukuManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

enum class PermissionKind { RUNTIME, SPECIAL, ADB, SHIZUKU }

enum class FlowPermission(val title: String, val rationale: String, val kind: PermissionKind) {
    NOTIFICATIONS("Notifikasi", "Menampilkan status mesin dan peringatan rutinitas.", PermissionKind.RUNTIME),
    BATTERY_OPTIMIZATION("Abaikan optimasi baterai", "Mencegah Doze/OEM mematikan mesin aturan di latar belakang.", PermissionKind.SPECIAL),
    ACCESSIBILITY("Accessibility", "Deteksi aplikasi yang dibuka, simulasi tap/swipe, kunci layar, membuka app dari latar belakang.", PermissionKind.SPECIAL),
    NOTIFICATION_LISTENER("Akses notifikasi", "Pemicu notifikasi masuk (regex), %LAST_NOTIF, hapus notifikasi.", PermissionKind.SPECIAL),
    DND_ACCESS("Akses Jangan Ganggu", "Mengubah mode dering ke senyap/getar dan kembali.", PermissionKind.SPECIAL),
    WRITE_SETTINGS("Ubah setelan sistem", "Mengunci/mengatur kecerahan layar.", PermissionKind.SPECIAL),
    USAGE_STATS("Akses penggunaan", "Cadangan deteksi aplikasi depan jika Accessibility mati.", PermissionKind.SPECIAL),
    DEVICE_ADMIN("Device Admin", "Kunci layar seketika saat Theft Guard aktif.", PermissionKind.SPECIAL),
    OVERLAY("Tampil di atas aplikasi", "Membuka aplikasi navigasi/musik otomatis dari latar belakang.", PermissionKind.SPECIAL),
    EXACT_ALARM("Alarm presisi", "Evaluasi jam/kalender/kunci tepat waktu walau dalam Doze.", PermissionKind.SPECIAL),
    CALL_SCREENING("Penyaring panggilan", "Menolak panggilan saat Gaming/Meeting Mode.", PermissionKind.SPECIAL),
    LOCATION("Lokasi", "Membaca nama Wi-Fi (SSID) dan geofence.", PermissionKind.RUNTIME),
    BACKGROUND_LOCATION("Lokasi latar belakang", "Geofence & SSID saat aplikasi tidak dibuka (pilih \"Izinkan sepanjang waktu\").", PermissionKind.RUNTIME),
    BLUETOOTH("Perangkat sekitar", "Mendeteksi smartwatch / head-unit mobil yang terhubung.", PermissionKind.RUNTIME),
    CALENDAR("Kalender", "Meeting Auto-Silence membaca event aktif.", PermissionKind.RUNTIME),
    PHONE_CONTACTS("Telepon & kontak", "Membedakan penelepon kontak vs non-kontak.", PermissionKind.RUNTIME),
    SHIZUKU("Shizuku", "Data seluler, mode pesawat, GPS, Private DNS dan force-stop tanpa root.", PermissionKind.SHIZUKU),
    SECURE_SETTINGS("WRITE_SECURE_SETTINGS (ADB)", "Private DNS & lokasi tanpa root. Berikan sekali lewat ADB.", PermissionKind.ADB),
}

/** One place that knows how to check and request every sensitive permission FlowState uses. */
@Singleton
class PermissionManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val shizuku: ShizukuManager,
) {

    private val pkg = context.packageName

    fun isGranted(permission: FlowPermission): Boolean = when (permission) {
        FlowPermission.ACCESSIBILITY -> isAccessibilityEnabled()
        FlowPermission.NOTIFICATION_LISTENER -> NotificationManagerCompat.getEnabledListenerPackages(context).contains(pkg)
        FlowPermission.BATTERY_OPTIMIZATION -> context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(pkg)
        FlowPermission.DND_ACCESS -> context.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted
        FlowPermission.WRITE_SETTINGS -> Settings.System.canWrite(context)
        FlowPermission.USAGE_STATS -> {
            val appOps = context.getSystemService(AppOpsManager::class.java)
            appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), pkg) == AppOpsManager.MODE_ALLOWED
        }
        FlowPermission.DEVICE_ADMIN -> context.getSystemService(DevicePolicyManager::class.java).isAdminActive(adminComponent())
        FlowPermission.OVERLAY -> Settings.canDrawOverlays(context)
        FlowPermission.EXACT_ALARM -> Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
        FlowPermission.CALL_SCREENING -> context.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
        FlowPermission.SECURE_SETTINGS -> granted(Manifest.permission.WRITE_SECURE_SETTINGS) || shizuku.isReady
        FlowPermission.SHIZUKU -> shizuku.isReady
        else -> runtimePermissions(permission).all(::granted)
    }

    fun missing(permissions: Collection<FlowPermission>): Set<FlowPermission> = permissions.filterNot(::isGranted).toSet()

    /** Runtime permissions to pass to RequestMultiplePermissions. Empty = nothing to request on this API level. */
    fun runtimePermissions(permission: FlowPermission): Array<String> = when (permission) {
        FlowPermission.NOTIFICATIONS ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray()
        FlowPermission.LOCATION -> arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        FlowPermission.BACKGROUND_LOCATION -> arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        FlowPermission.BLUETOOTH ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) arrayOf(Manifest.permission.BLUETOOTH_CONNECT) else emptyArray()
        FlowPermission.CALENDAR -> arrayOf(Manifest.permission.READ_CALENDAR)
        FlowPermission.PHONE_CONTACTS -> arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CONTACTS)
        else -> emptyArray()
    }

    /** Settings screen (or system dialog) for special permissions. */
    fun specialIntent(permission: FlowPermission): Intent? = when (permission) {
        FlowPermission.ACCESSIBILITY -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        FlowPermission.NOTIFICATION_LISTENER ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                    Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                    ComponentName(context, FlowNotificationListener::class.java).flattenToString(),
                )
            } else Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        FlowPermission.BATTERY_OPTIMIZATION ->
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$pkg"))
        FlowPermission.DND_ACCESS ->
            // Opens FlowState's own page where the device has it; the plain list needs searching.
            Intent(ACTION_DND_DETAIL, Uri.parse("package:$pkg")).takeIf { it.resolveActivity(context.packageManager) != null }
                ?: Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
        FlowPermission.WRITE_SETTINGS -> Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$pkg"))
        FlowPermission.USAGE_STATS -> Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
        FlowPermission.DEVICE_ADMIN -> Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
            .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent())
            .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, permission.rationale)
        FlowPermission.OVERLAY -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$pkg"))
        FlowPermission.EXACT_ALARM ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$pkg"))
            } else null
        FlowPermission.CALL_SCREENING ->
            context.getSystemService(RoleManager::class.java).createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING)
        else -> null
    }

    fun adbCommand(permission: FlowPermission): String? = when (permission) {
        FlowPermission.SECURE_SETTINGS -> "adb shell pm grant $pkg android.permission.WRITE_SECURE_SETTINGS"
        else -> null
    }

    private fun isAccessibilityEnabled(): Boolean {
        val expected = ComponentName(context, FlowAccessibilityService::class.java)
        val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == expected }
    }

    private companion object {
        const val ACTION_DND_DETAIL = "android.settings.NOTIFICATION_POLICY_ACCESS_DETAIL_SETTINGS"
    }

    private fun adminComponent() = ComponentName(context, FlowDeviceAdminReceiver::class.java)

    private fun granted(permission: String) =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
}
