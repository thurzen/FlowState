package com.flowstate.app.domain.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class RuleMode { BASIC, ADVANCED }
enum class RingerMode { NORMAL, VIBRATE, SILENT }
enum class AudioStream { RING, MEDIA, ALARM, NOTIFICATION }
enum class HttpMethod { GET, POST, PUT, DELETE }
enum class IntentTarget { BROADCAST, ACTIVITY, SERVICE }
enum class CallFilterMode { NONE, ALL, NON_CONTACTS }
enum class PrivateDnsMode { OFF, AUTO, HOSTNAME }
/** Who runs a shell command: the app itself, Shizuku (adb shell uid, no root) or su. */
enum class ShellPrivilege { NONE, SHIZUKU, ROOT }
enum class CompareOp { EQ, NEQ, LT, GT, LTE, GTE, MATCHES, CONTAINS, IS_SET }

/** Single JSON codec for every rule structure stored in Room. */
val FlowJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    classDiscriminator = "type"
}

/* ───────────────────────────── Triggers ───────────────────────────── */

@Serializable
sealed interface TriggerSpec {
    /** Event triggers fire once at an instant; state triggers stay true for a period (and can revert). */
    val isEvent: Boolean get() = false

    // ── State contexts ──
    @Serializable @SerialName("wifi")
    data class WifiConnected(val ssidRegex: String = "", val openNetworkOnly: Boolean = false) : TriggerSpec

    @Serializable @SerialName("bt")
    data class BluetoothConnected(val address: String = "", val nameRegex: String = "") : TriggerSpec

    @Serializable @SerialName("geofence")
    data class Geofence(
        val latitude: Double,
        val longitude: Double,
        val radiusMeters: Float = 150f,
        /** True outside the circle instead. Unlike NOT, it stays false while the position is unknown. */
        val outside: Boolean = false,
    ) : TriggerSpec

    @Serializable @SerialName("orientation")
    data class Orientation(val landscape: Boolean) : TriggerSpec

    @Serializable @SerialName("battery")
    data class Battery(val minLevel: Int = 0, val maxLevel: Int = 100, val charging: Boolean? = null) : TriggerSpec

    /** Minutes from midnight; end < start means the range crosses midnight. Days: 1 = Monday … 7 = Sunday. */
    @Serializable @SerialName("time")
    data class TimeRange(val startMinute: Int, val endMinute: Int, val daysOfWeek: Set<Int> = (1..7).toSet()) : TriggerSpec

    @Serializable @SerialName("app")
    data class AppForeground(val packages: List<String>) : TriggerSpec

    /** True once the device has stayed locked for [forMinutes] plus [forSeconds] (lock screen visible or screen off). */
    @Serializable @SerialName("locked")
    data class DeviceLocked(val forMinutes: Int = 0, val forSeconds: Int = 0) : TriggerSpec {
        val durationMs: Long get() = forMinutes * 60_000L + forSeconds * 1_000L
    }

    /** True once the SIM has had no signal for [forSeconds]. Airplane mode does not count. */
    @Serializable @SerialName("signal_lost")
    data class SignalLost(val forSeconds: Int = 60) : TriggerSpec

    @Serializable @SerialName("calendar")
    data class CalendarEvent(val titleRegex: String) : TriggerSpec

    @Serializable @SerialName("headset")
    data class HeadsetConnected(val anyType: Boolean = true) : TriggerSpec

    // ── Events ──
    @Serializable @SerialName("ev_notif")
    data class NotificationEvent(val packageRegex: String = "", val textRegex: String = "") : TriggerSpec {
        override val isEvent: Boolean get() = true
    }

    @Serializable @SerialName("ev_screen")
    data class ScreenEvent(val on: Boolean) : TriggerSpec {
        override val isEvent: Boolean get() = true
    }

    @Serializable @SerialName("ev_intent")
    data class IntentEvent(val action: String) : TriggerSpec {
        override val isEvent: Boolean get() = true
    }

    @Serializable @SerialName("ev_bt_lost")
    data class BluetoothDisconnectedEvent(val address: String = "", val nameRegex: String = "") : TriggerSpec {
        override val isEvent: Boolean get() = true
    }

    /** Only fired by a button (app or home-screen widget). */
    @Serializable @SerialName("manual")
    data object Manual : TriggerSpec
}

/* ───────────────────────── Condition tree (AND / OR / NOT) ───────────────────────── */

@Serializable
sealed interface ConditionNode {
    @Serializable @SerialName("leaf")
    data class Leaf(val trigger: TriggerSpec) : ConditionNode

    @Serializable @SerialName("and")
    data class All(val children: List<ConditionNode>) : ConditionNode

    @Serializable @SerialName("or")
    data class AnyOf(val children: List<ConditionNode>) : ConditionNode

    @Serializable @SerialName("not")
    data class Not(val child: ConditionNode) : ConditionNode
}

fun ConditionNode.leaves(): List<TriggerSpec> = when (this) {
    is ConditionNode.Leaf -> listOf(trigger)
    is ConditionNode.All -> children.flatMap { it.leaves() }
    is ConditionNode.AnyOf -> children.flatMap { it.leaves() }
    is ConditionNode.Not -> child.leaves()
}

/* ───────────────────────────── Actions ───────────────────────────── */

/** Mirror of NotificationManager.Policy. */
@Serializable
data class DndPolicy(val categories: Int, val callSenders: Int, val messageSenders: Int, val visualEffects: Int, val conversationSenders: Int = 0)

@Serializable
sealed interface ActionSpec {
    @Serializable @SerialName("wifi") data class SetWifi(val enabled: Boolean) : ActionSpec
    @Serializable @SerialName("bluetooth") data class SetBluetooth(val enabled: Boolean) : ActionSpec
    @Serializable @SerialName("mobile_data") data class SetMobileData(val enabled: Boolean) : ActionSpec
    @Serializable @SerialName("location") data class SetLocation(val enabled: Boolean) : ActionSpec
    @Serializable @SerialName("airplane") data class SetAirplaneMode(val enabled: Boolean) : ActionSpec
    @Serializable @SerialName("dnd") data class SetDoNotDisturb(
        val enabled: Boolean,
        /** Let calls from starred contacts ring through. */
        val favoriteCalls: Boolean = false,
        /** The user's own Do Not Disturb rules, put back on revert. */
        val restore: DndPolicy? = null,
    ) : ActionSpec
    @Serializable @SerialName("force_stop") data class ForceStopApps(val packages: List<String>) : ActionSpec
    @Serializable @SerialName("ringer") data class SetRinger(val mode: RingerMode) : ActionSpec
    @Serializable @SerialName("volume") data class SetVolume(val stream: AudioStream, val percent: Int) : ActionSpec
    /** level: 1..255, ignored when [auto] is true. */
    @Serializable @SerialName("brightness") data class SetBrightness(
        val level: Int,
        val auto: Boolean = false,
        /** Leave the screen alone when it is already darker than [level]. */
        val onlyDim: Boolean = false,
    ) : ActionSpec
    @Serializable @SerialName("auto_sync") data class SetAutoSync(val enabled: Boolean) : ActionSpec
    @Serializable @SerialName("call_filter") data class SetCallFilter(val mode: CallFilterMode) : ActionSpec
    @Serializable @SerialName("private_dns") data class SetPrivateDns(val mode: PrivateDnsMode, val hostname: String = "") : ActionSpec
    @Serializable @SerialName("launch") data class LaunchApp(val packageName: String) : ActionSpec

    @Serializable @SerialName("http")
    data class HttpRequest(
        val method: HttpMethod,
        val url: String,
        val headers: Map<String, String> = emptyMap(),
        val body: String = "",
        val contentType: String = "application/json",
        val resultVar: String = "%HTTP_BODY",
        val timeoutMs: Long = 15_000,
    ) : ActionSpec

    @Serializable @SerialName("intent")
    data class SendIntent(
        val action: String,
        val packageName: String = "",
        val className: String = "",
        val data: String = "",
        val extras: Map<String, String> = emptyMap(),
        val target: IntentTarget = IntentTarget.BROADCAST,
    ) : ActionSpec

    @Serializable @SerialName("tap") data class Tap(val x: Float, val y: Float) : ActionSpec
    @Serializable @SerialName("swipe") data class Swipe(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val durationMs: Long = 300) : ActionSpec
    @Serializable @SerialName("shell") data class Shell(val command: String, val privilege: ShellPrivilege = ShellPrivilege.NONE, val resultVar: String = "%SHELL_OUT") : ActionSpec
    @Serializable @SerialName("dismiss_notif") data class DismissNotifications(val packageRegex: String = "", val textRegex: String = "") : ActionSpec
    @Serializable @SerialName("lock") data object LockScreen : ActionSpec
    @Serializable @SerialName("alarm") data class PlayAlarm(val durationSec: Int = 30) : ActionSpec
    @Serializable @SerialName("stop_alarm") data object StopAlarm : ActionSpec
    @Serializable @SerialName("notify") data class Notify(
        val title: String,
        val text: String,
        val highPriority: Boolean = false,
        /** Adds a button that silences a running [PlayAlarm]. */
        val stopsAlarm: Boolean = false,
    ) : ActionSpec
    @Serializable @SerialName("vibrate") data class Vibrate(val durationMs: Long = 600) : ActionSpec
    @Serializable @SerialName("clipboard") data class CopyToClipboard(val text: String) : ActionSpec
    @Serializable @SerialName("set_var") data class SetVariable(val name: String, val value: String) : ActionSpec
    @Serializable @SerialName("regex_replace") data class RegexReplace(val source: String, val pattern: String, val replacement: String, val targetVar: String) : ActionSpec
    @Serializable @SerialName("regex_extract") data class RegexExtract(val source: String, val pattern: String, val group: Int = 0, val targetVar: String) : ActionSpec
}

/* ───────────────────────── Advanced script (control flow) ───────────────────────── */

@Serializable
sealed interface Predicate {
    @Serializable @SerialName("cmp") data class Compare(val left: String, val op: CompareOp, val right: String = "") : Predicate
    @Serializable @SerialName("all") data class AllOf(val items: List<Predicate>) : Predicate
    @Serializable @SerialName("any") data class AnyOf(val items: List<Predicate>) : Predicate
    @Serializable @SerialName("not") data class Not(val item: Predicate) : Predicate
}

@Serializable
data class Branch(val condition: Predicate, val body: List<Block>)

@Serializable
sealed interface Block {
    @Serializable @SerialName("run") data class Run(val action: ActionSpec) : Block
    /** branches[0] = IF, the rest = ELSE IF; [otherwise] = ELSE. */
    @Serializable @SerialName("if") data class If(val branches: List<Branch>, val otherwise: List<Block> = emptyList()) : Block
    @Serializable @SerialName("for") data class For(val variable: String, val from: String, val to: String, val step: Int = 1, val body: List<Block>) : Block
    @Serializable @SerialName("foreach") data class ForEach(val variable: String, val items: String, val separator: String = ",", val body: List<Block>) : Block
    @Serializable @SerialName("while") data class While(val condition: Predicate, val body: List<Block>, val maxIterations: Int = 1000) : Block
    @Serializable @SerialName("wait") data class Wait(val millis: Long) : Block
    @Serializable @SerialName("stop") data object Stop : Block
}
