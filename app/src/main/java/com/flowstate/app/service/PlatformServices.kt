package com.flowstate.app.service

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.Notification
import android.app.admin.DeviceAdminReceiver
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Path
import android.net.Uri
import android.provider.ContactsContract
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.telecom.Call
import android.telecom.CallScreeningService
import android.view.accessibility.AccessibilityEvent
import com.flowstate.app.domain.model.CallFilterMode
import com.flowstate.app.domain.model.DeviceEvent
import com.flowstate.app.engine.DeviceStateRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.suspendCancellableCoroutine
import javax.inject.Inject
import kotlin.coroutines.resume

/**
 * Foreground-app detection (window state changes), gesture simulation and lock-screen action.
 * canRetrieveWindowContent=false: screen content is never read.
 */
@AndroidEntryPoint
class FlowAccessibilityService : AccessibilityService() {
    @Inject lateinit var stateRepo: DeviceStateRepository

    override fun onServiceConnected() {
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg in IGNORED_PACKAGES || event.className == null) return
        if (stateRepo.state.value.foregroundPackage != pkg) stateRepo.update { it.copy(foregroundPackage = pkg) }
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    suspend fun tap(x: Float, y: Float): Boolean = gesture(Path().apply { moveTo(x, y) }, 60)

    suspend fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean =
        gesture(Path().apply { moveTo(x1, y1); lineTo(x2, y2) }, durationMs.coerceIn(50, 5_000))

    fun lockScreen(): Boolean = performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)

    private suspend fun gesture(path: Path, durationMs: Long): Boolean = suspendCancellableCoroutine { cont ->
        val description = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        val dispatched = dispatchGesture(description, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(true) }
            override fun onCancelled(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(false) }
        }, null)
        if (!dispatched && cont.isActive) cont.resume(false)
    }

    companion object {
        @Volatile var instance: FlowAccessibilityService? = null
            private set

        /** Overlays that are not "the app in front". */
        private val IGNORED_PACKAGES = setOf(
            "com.android.systemui",
            "com.google.android.inputmethod.latin",
            "com.samsung.android.honeyboard",
            "com.touchtype.swiftkey",
        )
    }
}

/** Feeds notification events (with title/text for regex matching) and lets actions dismiss notifications. */
@AndroidEntryPoint
class FlowNotificationListener : NotificationListenerService() {
    @Inject lateinit var stateRepo: DeviceStateRepository

    override fun onListenerConnected() {
        instance = this
    }

    override fun onListenerDisconnected() {
        instance = null
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        val extras = sbn.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString().orEmpty()
        stateRepo.onNotification(DeviceEvent.Notification(sbn.packageName, title, text, sbn.key))
    }

    fun dismissMatching(packageRegex: String, textRegex: String): Int {
        val pkg = packageRegex.takeIf { it.isNotBlank() }?.let { runCatching { Regex(it) }.getOrNull() }
        val txt = textRegex.takeIf { it.isNotBlank() }?.let { runCatching { Regex(it) }.getOrNull() }
        val targets = activeNotifications.orEmpty().filter { sbn ->
            val extras = sbn.notification.extras
            val content = "${extras.getCharSequence(Notification.EXTRA_TITLE)}\n${extras.getCharSequence(Notification.EXTRA_TEXT)}"
            sbn.isClearable &&
                (pkg == null || pkg.containsMatchIn(sbn.packageName)) &&
                (txt == null || txt.containsMatchIn(content))
        }
        targets.forEach { cancelNotification(it.key) }
        return targets.size
    }

    companion object {
        @Volatile var instance: FlowNotificationListener? = null
            private set
    }
}

/** Rejects calls while Gaming Mode (ALL) or Meeting Auto-Silence (NON_CONTACTS) is active. Needs the call-screening role. */
@AndroidEntryPoint
class FlowCallScreeningService : CallScreeningService() {
    @Inject lateinit var callPolicy: CallPolicyStore

    override fun onScreenCall(details: Call.Details) {
        val incoming = details.callDirection == Call.Details.DIRECTION_INCOMING
        val reject = incoming && when (callPolicy.mode) {
            CallFilterMode.NONE -> false
            CallFilterMode.ALL -> true
            CallFilterMode.NON_CONTACTS -> !isContact(details.handle?.schemeSpecificPart)
        }
        val response = CallResponse.Builder().apply {
            if (reject) {
                setDisallowCall(true)
                setRejectCall(true)
                setSkipCallLog(false)
                setSkipNotification(false)
            }
        }.build()
        respondToCall(details, response)
    }

    private fun isContact(number: String?): Boolean {
        if (number.isNullOrBlank()) return false
        // Fail open: without contacts access never block a call that might be from a contact.
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return true
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        return contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup._ID), null, null, null)
            ?.use { it.count > 0 } ?: false
    }
}

class FlowDeviceAdminReceiver : DeviceAdminReceiver() {
    override fun onDisableRequested(context: Context, intent: Intent): CharSequence =
        "Theft Guard tidak bisa mengunci layar jika Device Admin dimatikan."
}

/** Restarts the engine after reboot or app update. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            RuleEngineService.ensureRunning(context)
        }
    }
}

/** Exact alarm for time boundaries; exact alarms are allowed to start a foreground service. */
@AndroidEntryPoint
class AlarmReceiver : BroadcastReceiver() {
    @Inject lateinit var alarmPlayer: AlarmPlayer
    @Inject lateinit var notifier: NotificationHelper

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_REEVALUATE -> RuleEngineService.reevaluate(context)
            ACTION_STOP_ALARM -> {
                alarmPlayer.stopPlaying()
                notifier.cancelAlarmNotice()
            }
        }
    }

    companion object {
        const val ACTION_REEVALUATE = "com.flowstate.app.alarm.REEVALUATE"
        const val ACTION_STOP_ALARM = "com.flowstate.app.alarm.STOP"
    }
}
