package com.flowstate.app.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.admin.DevicePolicyManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.media.AudioManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.telephony.TelephonyManager
import com.flowstate.app.domain.model.ActionSpec
import com.flowstate.app.domain.model.AudioStream
import com.flowstate.app.domain.model.DndPolicy
import com.flowstate.app.domain.model.HttpMethod
import com.flowstate.app.domain.model.IntentTarget
import com.flowstate.app.domain.model.PrivateDnsMode
import com.flowstate.app.domain.model.RingerMode
import com.flowstate.app.domain.model.ShellPrivilege
import com.flowstate.app.engine.RunScope
import com.flowstate.app.engine.VariableStore
import com.flowstate.app.system.PrivilegedResult
import com.flowstate.app.system.ShizukuManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

sealed interface ActionResult {
    val message: String
    data class Success(override val message: String = "OK") : ActionResult
    data class Failure(override val message: String) : ActionResult
    /** The platform blocks the change for third-party apps; the user got a notification to finish it. */
    data class NeedsUser(override val message: String) : ActionResult
}

/**
 * Executes system-level actions and captures their inverse for Auto-Revert.
 *
 * Wi-Fi, Bluetooth, mobile data and location toggles are reserved for system apps on Android 10+/13+.
 * Strategy per toggle: public API where still allowed, then WRITE_SECURE_SETTINGS (adb grant), then Shizuku,
 * then root, and finally a notification that opens the right settings panel (ActionResult.NeedsUser).
 */
@Singleton
class ActionExecutor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val httpClient: OkHttpClient,
    private val variables: VariableStore,
    private val shell: ShellRunner,
    private val callPolicy: CallPolicyStore,
    private val notifier: NotificationHelper,
    private val alarmPlayer: AlarmPlayer,
    private val shizuku: ShizukuManager,
) {
    private val resolver: ContentResolver get() = context.contentResolver
    private val audio by lazy { context.getSystemService(AudioManager::class.java) }
    private val wifi by lazy { context.applicationContext.getSystemService(WifiManager::class.java) }
    private val notificationManager by lazy { context.getSystemService(NotificationManager::class.java) }
    private val telephony by lazy { context.getSystemService(TelephonyManager::class.java) }
    private val locationManager by lazy { context.getSystemService(LocationManager::class.java) }
    private val devicePolicy by lazy { context.getSystemService(DevicePolicyManager::class.java) }
    private val bluetoothAdapter: BluetoothAdapter? get() = context.getSystemService(BluetoothManager::class.java)?.adapter

    suspend fun execute(action: ActionSpec, scope: RunScope): ActionResult = try {
        when (action) {
            is ActionSpec.SetWifi -> setWifi(action.enabled)
            is ActionSpec.SetBluetooth -> setBluetooth(action.enabled)
            is ActionSpec.SetMobileData -> setMobileData(action.enabled)
            is ActionSpec.SetLocation -> setLocation(action.enabled)
            is ActionSpec.SetAirplaneMode -> setAirplaneMode(action.enabled)
            is ActionSpec.SetDoNotDisturb -> setDoNotDisturb(action)
            is ActionSpec.ForceStopApps -> forceStop(action.packages.map { variables.interpolate(it, scope) })
            is ActionSpec.SetRinger -> setRinger(action.mode)
            is ActionSpec.SetVolume -> setVolume(action.stream, action.percent)
            is ActionSpec.SetBrightness -> setBrightness(action.level, action.auto, action.onlyDim)
            is ActionSpec.SetAutoSync -> {
                ContentResolver.setMasterSyncAutomatically(action.enabled)
                ActionResult.Success("Auto-sync ${onOff(action.enabled)}")
            }
            is ActionSpec.SetCallFilter -> {
                callPolicy.mode = action.mode
                ActionResult.Success("Filter panggilan: ${action.mode}")
            }
            is ActionSpec.SetPrivateDns -> setPrivateDns(action.mode, variables.interpolate(action.hostname, scope))
            is ActionSpec.LaunchApp -> launchApp(variables.interpolate(action.packageName, scope))
            is ActionSpec.HttpRequest -> http(action, scope)
            is ActionSpec.SendIntent -> sendIntent(action, scope)
            is ActionSpec.Tap -> FlowAccessibilityService.instance?.let { svc ->
                if (svc.tap(action.x, action.y)) ActionResult.Success("Tap ${action.x},${action.y}")
                else ActionResult.Failure("Gesture dibatalkan")
            } ?: accessibilityMissing()
            is ActionSpec.Swipe -> FlowAccessibilityService.instance?.let { svc ->
                if (svc.swipe(action.x1, action.y1, action.x2, action.y2, action.durationMs)) ActionResult.Success("Swipe")
                else ActionResult.Failure("Gesture dibatalkan")
            } ?: accessibilityMissing()
            is ActionSpec.Shell -> {
                val command = variables.interpolate(action.command, scope)
                val result = when (action.privilege) {
                    ShellPrivilege.SHIZUKU -> shizuku.runCustom(command)
                    ShellPrivilege.ROOT -> shell.run(command, root = true).let { PrivilegedResult(it.exitCode, it.stdout, it.stderr) }
                    ShellPrivilege.NONE -> shell.run(command, root = false).let { PrivilegedResult(it.exitCode, it.stdout, it.stderr) }
                }
                variables.set(action.resultVar, result.stdout.trim(), scope)
                if (result.success) ActionResult.Success("exit 0 (${action.privilege})")
                else ActionResult.Failure("exit ${result.exitCode}: ${result.stderr.take(160)}")
            }
            is ActionSpec.DismissNotifications -> FlowNotificationListener.instance?.let { listener ->
                val count = listener.dismissMatching(action.packageRegex, variables.interpolate(action.textRegex, scope))
                ActionResult.Success("$count notifikasi dihapus")
            } ?: ActionResult.NeedsUser("Akses notifikasi belum diberikan")
            ActionSpec.LockScreen -> lockScreen()
            is ActionSpec.PlayAlarm -> {
                alarmPlayer.play(action.durationSec)
                ActionResult.Success("Alarm ${action.durationSec}s")
            }
            ActionSpec.StopAlarm -> {
                alarmPlayer.stopPlaying()
                ActionResult.Success("Alarm dihentikan")
            }
            is ActionSpec.Notify -> {
                notifier.notifyUser(
                    variables.interpolate(action.title, scope),
                    variables.interpolate(action.text, scope),
                    action.highPriority,
                    action.stopsAlarm,
                )
                ActionResult.Success("Notifikasi dikirim")
            }
            is ActionSpec.Vibrate -> vibrate(action.durationMs)
            is ActionSpec.CopyToClipboard -> {
                val text = variables.interpolate(action.text, scope)
                withContext(Dispatchers.Main) {
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("FlowState", text))
                }
                ActionResult.Success("Disalin ke clipboard")
            }
            is ActionSpec.SetVariable -> {
                variables.set(action.name, variables.interpolate(action.value, scope), scope)
                ActionResult.Success("${action.name} diset")
            }
            is ActionSpec.RegexReplace -> {
                val source = variables.interpolate(action.source, scope)
                val out = Regex(action.pattern).replace(source, variables.interpolate(action.replacement, scope))
                variables.set(action.targetVar, out, scope)
                ActionResult.Success("Regex replace → ${action.targetVar}")
            }
            is ActionSpec.RegexExtract -> {
                val source = variables.interpolate(action.source, scope)
                val value = Regex(action.pattern).find(source)?.groupValues?.getOrNull(action.group).orEmpty()
                variables.set(action.targetVar, value, scope)
                ActionResult.Success(if (value.isEmpty()) "Tidak ada match" else "Match → ${action.targetVar}")
            }
        }
    } catch (c: CancellationException) {
        throw c
    } catch (e: SecurityException) {
        ActionResult.Failure("Izin ditolak: ${e.message}")
    } catch (e: Exception) {
        ActionResult.Failure(e.message ?: e.javaClass.simpleName)
    }

    /* ───────────── Auto-Revert support ───────────── */

    /** Reads the current value and returns the action that restores it. */
    @SuppressLint("MissingPermission")
    fun captureRevert(action: ActionSpec): ActionSpec? = try {
        when (action) {
            is ActionSpec.SetWifi -> ActionSpec.SetWifi(wifi.isWifiEnabled)
            is ActionSpec.SetBluetooth -> bluetoothAdapter?.let { ActionSpec.SetBluetooth(it.isEnabled) }
            is ActionSpec.SetMobileData -> ActionSpec.SetMobileData(isMobileDataEnabled())
            is ActionSpec.SetLocation -> ActionSpec.SetLocation(locationManager.isLocationEnabled)
            is ActionSpec.SetAirplaneMode -> ActionSpec.SetAirplaneMode(isAirplaneModeOn())
            is ActionSpec.SetDoNotDisturb -> ActionSpec.SetDoNotDisturb(
                enabled = notificationManager.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL,
                restore = if (action.favoriteCalls) notificationManager.notificationPolicy.toSpec() else null,
            )
            is ActionSpec.SetRinger -> ActionSpec.SetRinger(currentRinger())
            is ActionSpec.SetVolume -> {
                val stream = action.stream.toAudio()
                val max = audio.getStreamMaxVolume(stream).coerceAtLeast(1)
                ActionSpec.SetVolume(action.stream, (audio.getStreamVolume(stream) * 100f / max).roundToInt())
            }
            is ActionSpec.SetBrightness -> {
                val mode = Settings.System.getInt(
                    resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
                )
                val level = Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, 128)
                ActionSpec.SetBrightness(level, mode == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC)
            }
            is ActionSpec.SetAutoSync -> ActionSpec.SetAutoSync(ContentResolver.getMasterSyncAutomatically())
            is ActionSpec.SetCallFilter -> ActionSpec.SetCallFilter(callPolicy.mode)
            is ActionSpec.SetPrivateDns -> {
                val mode = when (Settings.Global.getString(resolver, KEY_PRIVATE_DNS_MODE)) {
                    "off" -> PrivateDnsMode.OFF
                    "hostname" -> PrivateDnsMode.HOSTNAME
                    else -> PrivateDnsMode.AUTO
                }
                ActionSpec.SetPrivateDns(mode, Settings.Global.getString(resolver, KEY_PRIVATE_DNS_SPECIFIER).orEmpty())
            }
            else -> null
        }
    } catch (e: Exception) {
        null
    }

    /* ───────────── Connectivity toggles ───────────── */

    @Suppress("DEPRECATION")
    private suspend fun setWifi(enabled: Boolean): ActionResult {
        if (wifi.isWifiEnabled == enabled) return ActionResult.Success("Wi-Fi sudah ${onOff(enabled)}")
        // Returns false for non-system apps on Android 10+, but some OEM builds still honour it.
        if (wifi.setWifiEnabled(enabled)) return ActionResult.Success("Wi-Fi ${onOff(enabled)}")
        return viaPrivileged("Wi-Fi", Intent(Settings.Panel.ACTION_WIFI), { shizuku.setWifi(enabled) }, "svc wifi ${enableWord(enabled)}", ask("Wi-Fi", enabled))
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private suspend fun setBluetooth(enabled: Boolean): ActionResult {
        val adapter = bluetoothAdapter ?: return ActionResult.Failure("Perangkat tanpa Bluetooth")
        if (adapter.isEnabled == enabled) return ActionResult.Success("Bluetooth sudah ${onOff(enabled)}")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && hasPermission(btPermission())) {
            val accepted = if (enabled) adapter.enable() else adapter.disable()
            if (accepted) return ActionResult.Success("Bluetooth ${onOff(enabled)}")
        }
        return viaPrivileged(
            "Bluetooth", Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
            { shizuku.setBluetooth(enabled) }, "svc bluetooth ${enableWord(enabled)}",
        )
    }

    private suspend fun setMobileData(enabled: Boolean): ActionResult {
        if (isMobileDataEnabled() == enabled) return ActionResult.Success("Data seluler sudah ${onOff(enabled)}")
        // MODIFY_PHONE_STATE is signature-level: Shizuku (shell uid) or root are the only silent paths.
        return viaPrivileged(
            "Data seluler", Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY),
            { shizuku.setMobileData(enabled) }, "svc data ${enableWord(enabled)}", ask("data seluler", enabled),
        )
    }

    @Suppress("DEPRECATION")
    private suspend fun setLocation(enabled: Boolean): ActionResult {
        if (locationManager.isLocationEnabled == enabled) return ActionResult.Success("Lokasi sudah ${onOff(enabled)}")
        if (hasPermission(Manifest.permission.WRITE_SECURE_SETTINGS)) {
            runCatching {
                Settings.Secure.putInt(
                    resolver, Settings.Secure.LOCATION_MODE,
                    if (enabled) Settings.Secure.LOCATION_MODE_HIGH_ACCURACY else Settings.Secure.LOCATION_MODE_OFF,
                )
            }
            if (locationManager.isLocationEnabled == enabled) return ActionResult.Success("Lokasi ${onOff(enabled)}")
        }
        return viaPrivileged(
            "Lokasi", Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS),
            { shizuku.setLocation(enabled) }, "cmd location set-location-enabled $enabled",
        )
    }

    private suspend fun setPrivateDns(mode: PrivateDnsMode, hostname: String): ActionResult {
        val modeValue = when (mode) {
            PrivateDnsMode.OFF -> "off"
            PrivateDnsMode.AUTO -> "opportunistic"
            PrivateDnsMode.HOSTNAME -> "hostname"
        }
        if (mode == PrivateDnsMode.HOSTNAME && hostname.isBlank()) return ActionResult.Failure("Hostname Private DNS kosong")
        if (hasPermission(Manifest.permission.WRITE_SECURE_SETTINGS)) {
            Settings.Global.putString(resolver, KEY_PRIVATE_DNS_MODE, modeValue)
            if (mode == PrivateDnsMode.HOSTNAME) Settings.Global.putString(resolver, KEY_PRIVATE_DNS_SPECIFIER, hostname)
            return ActionResult.Success("Private DNS: $modeValue $hostname".trim())
        }
        val command = buildString {
            append("settings put global $KEY_PRIVATE_DNS_MODE $modeValue")
            if (mode == PrivateDnsMode.HOSTNAME) append(" && settings put global $KEY_PRIVATE_DNS_SPECIFIER $hostname")
        }
        return viaPrivileged(
            "Private DNS", Intent(Settings.ACTION_WIRELESS_SETTINGS),
            { shizuku.setPrivateDns(modeValue, hostname.takeIf { mode == PrivateDnsMode.HOSTNAME }) }, command,
        )
    }

    private suspend fun setAirplaneMode(enabled: Boolean): ActionResult {
        if (isAirplaneModeOn() == enabled) return ActionResult.Success("Mode pesawat sudah ${onOff(enabled)}")
        return viaPrivileged(
            "Mode pesawat", Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS),
            { shizuku.setAirplaneMode(enabled) }, "cmd connectivity airplane-mode ${enableWord(enabled)}",
        )
    }

    private suspend fun forceStop(packages: List<String>): ActionResult {
        if (packages.isEmpty()) return ActionResult.Failure("Daftar aplikasi kosong")
        if (!shizuku.isReady && !shell.isRootAvailable()) return ActionResult.NeedsUser("Force-stop butuh Shizuku atau root")
        val failed = packages.filterNot { pkg ->
            val viaShizuku = shizuku.isReady && runCatching { shizuku.forceStop(pkg).success }.getOrDefault(false)
            viaShizuku || shell.run("am force-stop $pkg", root = true).success
        }
        return if (failed.isEmpty()) ActionResult.Success("${packages.size} aplikasi dihentikan")
        else ActionResult.Failure("Gagal menghentikan: ${failed.joinToString()}")
    }

    /**
     * Shizuku first (no root needed), then su, then a one-tap notification into the matching settings panel.
     */
    private suspend fun viaPrivileged(
        label: String,
        settingsIntent: Intent,
        shizukuCall: suspend () -> PrivilegedResult,
        rootCommand: String,
        prompt: String = "Ubah $label sekarang?",
    ): ActionResult {
        if (shizuku.isReady) {
            val result = shizukuCall()
            if (result.success) return ActionResult.Success("$label diubah via Shizuku")
        }
        if (shell.isRootAvailable()) {
            val result = shell.run(rootCommand, root = true)
            if (result.success) return ActionResult.Success("$label diubah via root")
        }
        notifier.actionRequired(prompt, "Ketuk di sini, lalu geser saklarnya.", settingsIntent)
        return ActionResult.NeedsUser("$label butuh Shizuku, root, atau ketukan user. Notifikasi panel dikirim.")
    }

    private fun isAirplaneModeOn() = Settings.Global.getInt(resolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1

    @SuppressLint("MissingPermission")
    private fun isMobileDataEnabled(): Boolean = try {
        telephony.isDataEnabled
    } catch (e: SecurityException) {
        Settings.Global.getInt(resolver, "mobile_data", 1) == 1
    }

    /* ───────────── Sound & display ───────────── */

    private fun setRinger(mode: RingerMode): ActionResult {
        // Setting the same mode again is not harmless: Android switches Do Not Disturb off on "normal".
        if (currentRinger() == mode) return ActionResult.Success("Dering sudah $mode")
        val touchesDnd = mode == RingerMode.SILENT || audio.ringerMode == AudioManager.RINGER_MODE_SILENT
        if (touchesDnd && !notificationManager.isNotificationPolicyAccessGranted) {
            notifier.actionRequired(
                "Akses Jangan Ganggu", "Izinkan FlowState mengubah mode dering.",
                Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS),
            )
            return ActionResult.NeedsUser("Butuh akses Jangan Ganggu")
        }
        audio.ringerMode = when (mode) {
            RingerMode.NORMAL -> AudioManager.RINGER_MODE_NORMAL
            RingerMode.VIBRATE -> AudioManager.RINGER_MODE_VIBRATE
            RingerMode.SILENT -> AudioManager.RINGER_MODE_SILENT
        }
        return ActionResult.Success("Dering: $mode")
    }

    private fun setDoNotDisturb(action: ActionSpec.SetDoNotDisturb): ActionResult {
        if (!notificationManager.isNotificationPolicyAccessGranted) {
            notifier.actionRequired(
                "Akses Jangan Ganggu", "Izinkan FlowState mengatur mode Jangan Ganggu.",
                Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS),
            )
            return ActionResult.NeedsUser("Butuh akses Jangan Ganggu")
        }
        if (action.enabled && action.favoriteCalls) notificationManager.notificationPolicy = favoriteCallsPolicy()
        notificationManager.setInterruptionFilter(
            if (action.enabled) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL
        )
        action.restore?.let { notificationManager.notificationPolicy = it.toPolicy() }
        return ActionResult.Success("Jangan Ganggu ${onOff(action.enabled)}")
    }

    /** Android matches starred contacts itself, so FlowState never needs to read the contact list. */
    private fun favoriteCallsPolicy() = NotificationManager.Policy(
        NotificationManager.Policy.PRIORITY_CATEGORY_CALLS or
            NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS or
            NotificationManager.Policy.PRIORITY_CATEGORY_MEDIA,
        NotificationManager.Policy.PRIORITY_SENDERS_STARRED,
        NotificationManager.Policy.PRIORITY_SENDERS_STARRED,
    )

    private fun NotificationManager.Policy.toSpec() = DndPolicy(
        priorityCategories, priorityCallSenders, priorityMessageSenders, suppressedVisualEffects,
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) priorityConversationSenders else 0,
    )

    private fun DndPolicy.toPolicy() =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            NotificationManager.Policy(categories, callSenders, messageSenders, visualEffects, conversationSenders)
        } else {
            NotificationManager.Policy(categories, callSenders, messageSenders, visualEffects)
        }

    private fun setVolume(stream: AudioStream, percent: Int): ActionResult {
        val s = stream.toAudio()
        val max = audio.getStreamMaxVolume(s)
        val index = (percent.coerceIn(0, 100) * max / 100f).roundToInt()
        if (stream == AudioStream.RING && index > 0 && audio.ringerMode != AudioManager.RINGER_MODE_NORMAL) {
            // Raising ring volume from silent/vibrate requires leaving that mode first.
            val result = setRinger(RingerMode.NORMAL)
            if (result !is ActionResult.Success) return result
        }
        audio.setStreamVolume(s, index, 0)
        return ActionResult.Success("Volume $stream $percent%")
    }

    private fun setBrightness(level: Int, auto: Boolean, onlyDim: Boolean): ActionResult {
        if (!Settings.System.canWrite(context)) {
            notifier.actionRequired(
                "Ubah setelan sistem", "Izinkan FlowState mengatur kecerahan.",
                Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}")),
            )
            return ActionResult.NeedsUser("Butuh izin Modify System Settings")
        }
        if (onlyDim && Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, 255) <= level) {
            return ActionResult.Success("Layar sudah redup")
        }
        Settings.System.putInt(
            resolver, Settings.System.SCREEN_BRIGHTNESS_MODE,
            if (auto) Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC else Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
        )
        if (!auto) Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, level.coerceIn(1, 255))
        return ActionResult.Success(if (auto) "Kecerahan otomatis" else "Kecerahan $level")
    }

    private fun vibrate(durationMs: Long): ActionResult {
        val vibrator: Vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }
        vibrator.vibrate(VibrationEffect.createOneShot(durationMs.coerceIn(10, 10_000), VibrationEffect.DEFAULT_AMPLITUDE))
        return ActionResult.Success("Getar ${durationMs}ms")
    }

    /* ───────────── Apps, intents, HTTP, security ───────────── */

    private fun launchApp(packageName: String): ActionResult {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?: return ActionResult.Failure("Aplikasi $packageName tidak terpasang")
        // Background activity starts are allowed while our accessibility service is bound or overlay is granted.
        val allowedFromBackground = FlowAccessibilityService.instance != null || Settings.canDrawOverlays(context)
        return if (allowedFromBackground) {
            context.startActivity(intent)
            ActionResult.Success("Membuka $packageName")
        } else {
            notifier.actionRequired("Buka aplikasi", "Ketuk untuk membuka $packageName", intent)
            ActionResult.NeedsUser("Aktifkan Accessibility/Overlay agar aplikasi terbuka otomatis")
        }
    }

    private fun sendIntent(a: ActionSpec.SendIntent, scope: RunScope): ActionResult {
        val pkg = variables.interpolate(a.packageName, scope)
        val intent = Intent(variables.interpolate(a.action, scope)).apply {
            if (pkg.isNotBlank()) setPackage(pkg)
            if (pkg.isNotBlank() && a.className.isNotBlank()) setClassName(pkg, a.className)
            if (a.data.isNotBlank()) data = Uri.parse(variables.interpolate(a.data, scope))
            a.extras.forEach { (k, v) -> putExtra(k, variables.interpolate(v, scope)) }
        }
        when (a.target) {
            IntentTarget.BROADCAST -> context.sendBroadcast(intent)
            IntentTarget.ACTIVITY -> context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            IntentTarget.SERVICE -> context.startService(intent)
        }
        return ActionResult.Success("Intent ${intent.action} → ${a.target}")
    }

    private suspend fun http(a: ActionSpec.HttpRequest, scope: RunScope): ActionResult = withContext(Dispatchers.IO) {
        val url = variables.interpolate(a.url, scope)
        val client = if (a.timeoutMs == DEFAULT_TIMEOUT) httpClient
        else httpClient.newBuilder().callTimeout(a.timeoutMs, TimeUnit.MILLISECONDS).build()
        val body = if (a.method == HttpMethod.GET) null
        else variables.interpolate(a.body, scope).toRequestBody(a.contentType.toMediaTypeOrNull())
        val request = Request.Builder()
            .url(url)
            .apply { a.headers.forEach { (k, v) -> header(k, variables.interpolate(v, scope)) } }
            .method(a.method.name, body)
            .build()
        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            variables.set("%HTTP_CODE", response.code.toString(), scope)
            variables.set(a.resultVar, text, scope)
            if (response.isSuccessful) ActionResult.Success("HTTP ${response.code}")
            else ActionResult.Failure("HTTP ${response.code}")
        }
    }

    private fun lockScreen(): ActionResult {
        val admin = ComponentName(context, FlowDeviceAdminReceiver::class.java)
        if (devicePolicy.isAdminActive(admin)) {
            devicePolicy.lockNow()
            return ActionResult.Success("Layar dikunci (Device Admin)")
        }
        if (FlowAccessibilityService.instance?.lockScreen() == true) return ActionResult.Success("Layar dikunci (Accessibility)")
        return ActionResult.NeedsUser("Aktifkan Device Admin atau Accessibility")
    }

    private fun accessibilityMissing() = ActionResult.NeedsUser("Layanan Accessibility FlowState belum aktif")

    /* ───────────── helpers ───────────── */

    private fun currentRinger() = when (audio.ringerMode) {
        AudioManager.RINGER_MODE_SILENT -> RingerMode.SILENT
        AudioManager.RINGER_MODE_VIBRATE -> RingerMode.VIBRATE
        else -> RingerMode.NORMAL
    }

    private fun AudioStream.toAudio() = when (this) {
        AudioStream.RING -> AudioManager.STREAM_RING
        AudioStream.MEDIA -> AudioManager.STREAM_MUSIC
        AudioStream.ALARM -> AudioManager.STREAM_ALARM
        AudioStream.NOTIFICATION -> AudioManager.STREAM_NOTIFICATION
    }

    private fun btPermission() =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Manifest.permission.BLUETOOTH_CONNECT
        else Manifest.permission.BLUETOOTH_ADMIN

    private fun hasPermission(permission: String) =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun ask(label: String, enabled: Boolean) = "${if (enabled) "Nyalakan" else "Matikan"} $label?"
    private fun onOff(enabled: Boolean) = if (enabled) "nyala" else "mati"
    private fun enableWord(enabled: Boolean) = if (enabled) "enable" else "disable"

    private companion object {
        const val KEY_PRIVATE_DNS_MODE = "private_dns_mode"
        const val KEY_PRIVATE_DNS_SPECIFIER = "private_dns_specifier"
        const val DEFAULT_TIMEOUT = 15_000L
    }
}
