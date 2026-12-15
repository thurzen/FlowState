package com.flowstate.app.engine

import android.location.Location
import com.flowstate.app.domain.model.ConditionNode
import com.flowstate.app.domain.model.DeviceEvent
import com.flowstate.app.domain.model.DeviceState
import com.flowstate.app.domain.model.TriggerSpec
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap

/**
 * Pure evaluation of a condition tree against a device snapshot.
 * An event leaf is true only while that specific event is being dispatched.
 */
object ConditionEvaluator {

    private const val OUTSIDE_MARGIN = 1.25f
    private val regexCache = ConcurrentHashMap<String, Regex>()

    fun evaluate(node: ConditionNode, state: DeviceState, event: DeviceEvent?): Boolean = when (node) {
        is ConditionNode.Leaf -> evaluateLeaf(node.trigger, state, event)
        is ConditionNode.All -> node.children.isNotEmpty() && node.children.all { evaluate(it, state, event) }
        is ConditionNode.AnyOf -> node.children.any { evaluate(it, state, event) }
        is ConditionNode.Not -> !evaluate(node.child, state, event)
    }

    private fun evaluateLeaf(t: TriggerSpec, s: DeviceState, event: DeviceEvent?): Boolean = when (t) {
        is TriggerSpec.WifiConnected ->
            s.wifiSsid != null && matches(t.ssidRegex, s.wifiSsid) && (!t.openNetworkOnly || !s.wifiSecure)

        is TriggerSpec.BluetoothConnected -> s.connectedBt.any { (address, name) ->
            (t.address.isBlank() || address.equals(t.address, ignoreCase = true)) && matches(t.nameRegex, name)
        }

        is TriggerSpec.Geofence -> {
            val lat = s.latitude
            val lng = s.longitude
            if (lat == null || lng == null) false else {
                val out = FloatArray(1)
                Location.distanceBetween(lat, lng, t.latitude, t.longitude, out)
                // The gap between the two circles keeps a wavering position from flipping back and forth.
                if (t.outside) out[0] > t.radiusMeters * OUTSIDE_MARGIN else out[0] <= t.radiusMeters
            }
        }

        is TriggerSpec.Orientation -> s.landscape == t.landscape

        is TriggerSpec.Battery -> s.batteryLevel >= 0 &&
            s.batteryLevel in t.minLevel..t.maxLevel &&
            (t.charging == null || t.charging == s.charging)

        is TriggerSpec.TimeRange -> {
            val dt = Instant.ofEpochMilli(s.now).atZone(ZoneId.systemDefault())
            val minute = dt.hour * 60 + dt.minute
            val inRange = if (t.startMinute <= t.endMinute) minute >= t.startMinute && minute < t.endMinute
            else minute >= t.startMinute || minute < t.endMinute
            // For ranges crossing midnight, the early-morning part belongs to the previous day's schedule.
            val day = if (t.startMinute > t.endMinute && minute < t.endMinute) dt.minusDays(1).dayOfWeek.value else dt.dayOfWeek.value
            inRange && day in t.daysOfWeek
        }

        is TriggerSpec.AppForeground -> s.foregroundPackage != null && s.foregroundPackage in t.packages

        is TriggerSpec.DeviceLocked -> s.lockedSince != null && s.now - s.lockedSince >= t.durationMs

        is TriggerSpec.SignalLost -> s.signalLostSince != null && s.now - s.signalLostSince >= t.forSeconds * 1_000L

        is TriggerSpec.CalendarEvent -> s.activeCalendarTitles.any { title -> regex(t.titleRegex)?.containsMatchIn(title) == true }

        is TriggerSpec.HeadsetConnected -> s.headsetConnected

        is TriggerSpec.NotificationEvent -> event is DeviceEvent.Notification &&
            matches(t.packageRegex, event.packageName) && matches(t.textRegex, "${event.title}\n${event.text}")

        is TriggerSpec.ScreenEvent -> event is DeviceEvent.Screen && event.on == t.on

        is TriggerSpec.IntentEvent -> event is DeviceEvent.IntentReceived && event.action == t.action

        is TriggerSpec.BluetoothDisconnectedEvent -> event is DeviceEvent.BluetoothLost &&
            (t.address.isBlank() || event.address.equals(t.address, ignoreCase = true)) && matches(t.nameRegex, event.name)

        TriggerSpec.Manual -> false
    }

    /** Blank pattern matches everything; invalid pattern matches nothing. */
    private fun matches(pattern: String, value: String): Boolean =
        pattern.isBlank() || regex(pattern)?.containsMatchIn(value) == true

    private fun regex(pattern: String): Regex? =
        regexCache[pattern] ?: runCatching { Regex(pattern) }.getOrNull()?.also { regexCache[pattern] = it }
}
