package com.flowstate.app.simple

import com.flowstate.app.domain.model.ActionSpec
import com.flowstate.app.domain.model.AudioStream
import com.flowstate.app.domain.model.Block
import com.flowstate.app.domain.model.Branch
import com.flowstate.app.domain.model.CompareOp
import com.flowstate.app.domain.model.ConditionNode
import com.flowstate.app.domain.model.ConditionNode.Leaf
import com.flowstate.app.domain.model.ConditionNode.Not
import com.flowstate.app.domain.model.Predicate
import com.flowstate.app.domain.model.RingerMode
import com.flowstate.app.domain.model.Rule
import com.flowstate.app.domain.model.RuleMode
import com.flowstate.app.domain.model.TriggerSpec
import java.util.Locale

object SimpleRules {
    /** templateId prefix marking rules owned by the main screen; the expert screens leave them alone. */
    const val PREFIX = "simple_"
    const val FIND_QUIET = "${PREFIX}find_quiet"
    const val FIND_LOUD = "${PREFIX}find_loud"
    const val SLEEP = "${PREFIX}sleep"
    const val HOME_IN = "${PREFIX}home_in"
    const val HOME_OUT = "${PREFIX}home_out"
    const val SIGNAL = "${PREFIX}signal"
    const val LOW_BATTERY = "${PREFIX}low_battery"
    const val CHARGE = "${PREFIX}charge"
    const val HEADSET = "${PREFIX}headset"

    const val FAVORITES = "favorites"
    const val ALARM = "alarm"

    private const val DIM_LEVEL = 40
    private const val FAVORITE_RING_PERCENT = 70
    private const val ALARM_SECONDS = 30

    /** 00:00 to 24:00, so it holds for as long as the rule is enabled. */
    private val always = Leaf(TriggerSpec.TimeRange(0, 24 * 60))

    /**
     * The engine rules behind the switches that are on. Built from all settings at once because
     * the sound switches depend on each other: during sleep hours the sleep switch alone decides.
     */
    fun build(settings: Map<SimpleSwitch, SwitchSetting>, home: HomePlace?): List<Rule> {
        fun answers(switch: SimpleSwitch): List<SwitchOption>? = settings[switch]?.takeIf { it.on }?.answers
        val sleep = answers(SimpleSwitch.SLEEP)
        val sleepHours = sleep?.let { (hours) -> Leaf(TriggerSpec.TimeRange(hours.value, hours.end)) }
        fun awake(condition: ConditionNode) =
            if (sleepHours == null) condition else ConditionNode.All(listOf(condition, Not(sleepHours)))

        return buildList {
            answers(SimpleSwitch.FIND)?.let { (locked) ->
                // Holds the user's own sound settings for as long as the switch is on, and gives them back after.
                // Leaving silent mode first makes the real volumes readable.
                add(rule(
                    FIND_QUIET, "HP senyap selama dipakai", awake(always),
                    listOf(
                        ActionSpec.SetRinger(RingerMode.NORMAL),
                        ActionSpec.SetVolume(AudioStream.RING, 100),
                        ActionSpec.SetVolume(AudioStream.NOTIFICATION, 100),
                        ActionSpec.SetRinger(RingerMode.SILENT),
                    ),
                    autoRevert = true,
                ))
                add(rule(
                    FIND_LOUD, "HP berbunyi supaya gampang dicari",
                    awake(Leaf(TriggerSpec.DeviceLocked(forSeconds = locked.value))),
                    listOf(
                        ActionSpec.SetRinger(RingerMode.NORMAL),
                        ActionSpec.SetVolume(AudioStream.RING, 100),
                        ActionSpec.SetVolume(AudioStream.NOTIFICATION, 100),
                    ),
                    exitActions = listOf(ActionSpec.SetRinger(RingerMode.SILENT)),
                ))
            }
            if (sleep != null && sleepHours != null) {
                val actions = if (sleep[1].key == FAVORITES) {
                    // The ringer stays on and Do Not Disturb filters who may use it.
                    listOf(
                        ActionSpec.SetRinger(RingerMode.NORMAL),
                        ActionSpec.SetVolume(AudioStream.RING, FAVORITE_RING_PERCENT),
                        ActionSpec.SetDoNotDisturb(true, favoriteCalls = true),
                    )
                } else {
                    listOf(ActionSpec.SetRinger(RingerMode.SILENT))
                }
                add(rule(SLEEP, SimpleSwitch.SLEEP.title, sleepHours, actions, autoRevert = true))
            }
            answers(SimpleSwitch.HOME)?.let { (radius) ->
                if (home == null) return@let
                fun area(outside: Boolean) =
                    Leaf(TriggerSpec.Geofence(home.latitude, home.longitude, radius.value.toFloat(), outside))
                // Each does nothing when the connection is already on, and otherwise asks for one tap.
                add(rule(HOME_IN, "Sampai rumah", area(outside = false), listOf(ActionSpec.SetWifi(true))))
                add(rule(HOME_OUT, "Keluar rumah", area(outside = true), listOf(ActionSpec.SetMobileData(true))))
            }
            answers(SimpleSwitch.SIGNAL)?.let { (lost) ->
                add(rule(
                    SIGNAL, "Sinyal hilang", Leaf(TriggerSpec.SignalLost(forSeconds = lost.value)),
                    listOf(
                        ActionSpec.Notify("Sinyal seluler hilang", "Telepon mungkin tidak masuk. Coba pindah tempat.", highPriority = true),
                        ActionSpec.Vibrate(800),
                    ),
                ))
            }
            answers(SimpleSwitch.LOW_BATTERY)?.let { (level) ->
                add(rule(
                    LOW_BATTERY, "Layar diredupkan",
                    Leaf(TriggerSpec.Battery(minLevel = 0, maxLevel = level.value, charging = false)),
                    listOf(ActionSpec.SetBrightness(DIM_LEVEL, onlyDim = true)),
                    autoRevert = true,
                ))
            }
            answers(SimpleSwitch.CHARGE)?.let { (level, way) -> add(charge(level, way.key == ALARM, sleep?.first())) }
            answers(SimpleSwitch.HEADSET)?.let { (volume) ->
                // No revert: Android keeps a separate volume per output, so the speaker is never touched.
                add(rule(
                    HEADSET, SimpleSwitch.HEADSET.title, Leaf(TriggerSpec.HeadsetConnected()),
                    listOf(ActionSpec.SetVolume(AudioStream.MEDIA, volume.value)),
                ))
            }
        }
    }

    private fun charge(level: SwitchOption, alarm: Boolean, sleepHours: SwitchOption?): Rule {
        val base = rule(
            CHARGE, SimpleSwitch.CHARGE.title,
            Leaf(TriggerSpec.Battery(minLevel = level.value, maxLevel = 100, charging = true)),
            listOf(
                ActionSpec.Notify("Baterai sudah %BATT%", "Charger boleh dicabut supaya baterai awet.", highPriority = true, stopsAlarm = alarm),
                ActionSpec.Vibrate(800),
            ),
        )
        if (!alarm) return base
        val play = Block.Run(ActionSpec.PlayAlarm(ALARM_SECONDS))
        // Checked once, when the battery is full enough: it must neither wake the user nor go off when they get up.
        val ring = if (sleepHours == null) play else Block.If(listOf(Branch(outside(sleepHours), listOf(play))))
        return base.copy(
            mode = RuleMode.ADVANCED,
            script = base.actions.map { Block.Run(it) } + ring,
            exitActions = listOf(ActionSpec.StopAlarm),
        )
    }

    /** %TIME reads "HH.mm", which compares as a number. Every sleep option crosses midnight. */
    private fun outside(hours: SwitchOption) = Predicate.AllOf(listOf(
        Predicate.Compare("%TIME", CompareOp.GTE, clock(hours.end)),
        Predicate.Compare("%TIME", CompareOp.LT, clock(hours.value)),
    ))

    private fun clock(minuteOfDay: Int) = "%02d.%02d".format(Locale.ROOT, minuteOfDay / 60, minuteOfDay % 60)

    private fun rule(
        id: String,
        name: String,
        condition: ConditionNode,
        actions: List<ActionSpec>,
        exitActions: List<ActionSpec> = emptyList(),
        autoRevert: Boolean = false,
    ) = Rule(
        name = name, mode = RuleMode.BASIC, condition = condition, actions = actions,
        exitActions = exitActions, autoRevert = autoRevert, templateId = id,
    )
}

/** Managed by a switch on the main screen, not by the user's own expert rules. */
val Rule.isSimple: Boolean get() = templateId?.startsWith(SimpleRules.PREFIX) == true
