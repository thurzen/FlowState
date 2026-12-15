package com.flowstate.app.simple

import com.flowstate.app.domain.model.ActionSpec
import com.flowstate.app.domain.model.AudioStream
import com.flowstate.app.domain.model.ConditionNode
import com.flowstate.app.domain.model.ConditionNode.All
import com.flowstate.app.domain.model.ConditionNode.Leaf
import com.flowstate.app.domain.model.ConditionNode.Not
import com.flowstate.app.domain.model.RingerMode
import com.flowstate.app.domain.model.Rule
import com.flowstate.app.domain.model.RuleMode
import com.flowstate.app.domain.model.TriggerSpec
import com.flowstate.app.permissions.FlowPermission

/** One answer to a switch's single question. [value] is minutes, percent or minute-of-day, depending on the switch. */
data class SwitchOption(val key: String, val label: String, val value: Int, val end: Int = 0)

/**
 * The ready-made switches on the main screen. Every one works without Shizuku or root,
 * asks at most one question, and needs no knowledge of triggers or actions.
 */
enum class SimpleSwitch(
    val title: String,
    val detail: String,
    val question: String,
    val options: List<SwitchOption>,
    val defaultOption: Int,
    val permissions: List<FlowPermission>,
    /** Expert template that does the same job; it is switched off so the two never fight. */
    val replacesTemplate: String,
) {
    FIND(
        title = "Bunyikan HP kalau lama tidak dipegang",
        detail = "Senyap selama dipakai. Setelah lama terkunci, deringnya jadi keras supaya HP gampang dicari.",
        question = "Terkunci berapa lama?",
        options = listOf(
            SwitchOption("5", "5 menit", 5), SwitchOption("10", "10 menit", 10), SwitchOption("30", "30 menit", 30),
        ),
        defaultOption = 1,
        permissions = listOf(FlowPermission.DND_ACCESS, FlowPermission.BATTERY_OPTIMIZATION),
        replacesTemplate = "find_me_lock_mode",
    ),
    SLEEP(
        title = "Senyap saat tidur",
        detail = "Telepon dan pesan tidak berbunyi. Alarm tetap bunyi, dan suara kembali sendiri pagi harinya.",
        question = "Jam berapa?",
        options = listOf(
            SwitchOption("21-05", "21.00 sampai 05.00", 21 * 60, 5 * 60),
            SwitchOption("22-06", "22.00 sampai 06.00", 22 * 60, 6 * 60),
            SwitchOption("23-07", "23.00 sampai 07.00", 23 * 60, 7 * 60),
        ),
        defaultOption = 1,
        permissions = listOf(FlowPermission.DND_ACCESS, FlowPermission.BATTERY_OPTIMIZATION),
        replacesTemplate = "bedtime_quiet",
    ),
    LOW_BATTERY(
        title = "Redupkan layar saat baterai hampir habis",
        detail = "Baterai jadi lebih tahan lama. Layar terang lagi begitu HP dicas.",
        question = "Mulai di baterai berapa?",
        options = listOf(
            SwitchOption("15", "15%", 15), SwitchOption("20", "20%", 20), SwitchOption("30", "30%", 30),
        ),
        defaultOption = 1,
        permissions = listOf(FlowPermission.WRITE_SETTINGS, FlowPermission.BATTERY_OPTIMIZATION),
        replacesTemplate = "low_battery_saver",
    ),
    CHARGE(
        title = "Ingatkan cabut charger",
        detail = "HP bergetar dan memberi tahu saat baterai sudah cukup penuh.",
        question = "Ingatkan di baterai berapa?",
        options = listOf(
            SwitchOption("80", "80%", 80), SwitchOption("90", "90%", 90), SwitchOption("100", "100%", 100),
        ),
        defaultOption = 0,
        permissions = listOf(FlowPermission.NOTIFICATIONS, FlowPermission.BATTERY_OPTIMIZATION),
        replacesTemplate = "overnight_charge",
    ),
    HEADSET(
        title = "Volume aman saat pakai earphone",
        detail = "Begitu earphone tersambung, volume langsung diatur supaya telinga tidak kaget.",
        question = "Seberapa keras?",
        options = listOf(
            SwitchOption("30", "Pelan", 30), SwitchOption("50", "Sedang", 50), SwitchOption("70", "Agak keras", 70),
        ),
        defaultOption = 1,
        permissions = listOf(FlowPermission.BATTERY_OPTIMIZATION),
        replacesTemplate = "headphone_music",
    );

    fun option(key: String?): SwitchOption = options.firstOrNull { it.key == key } ?: options[defaultOption]
}

data class SwitchSetting(val on: Boolean, val option: SwitchOption)

object SimpleRules {
    /** templateId prefix marking rules owned by the main screen; the expert screens leave them alone. */
    const val PREFIX = "simple_"
    const val FIND_QUIET = "${PREFIX}find_quiet"
    const val FIND_LOUD = "${PREFIX}find_loud"
    const val SLEEP = "${PREFIX}sleep"
    const val LOW_BATTERY = "${PREFIX}low_battery"
    const val CHARGE = "${PREFIX}charge"
    const val HEADSET = "${PREFIX}headset"

    private const val DIM_LEVEL = 40

    /** 00:00 to 24:00, so it holds for as long as the rule is enabled. */
    private val always = Leaf(TriggerSpec.TimeRange(0, 24 * 60))

    /**
     * The engine rules behind the switches that are on. Built from all settings at once because
     * the sound switches depend on each other: the phone must never turn loud during sleep hours.
     */
    fun build(settings: Map<SimpleSwitch, SwitchSetting>): List<Rule> {
        fun chosen(switch: SimpleSwitch): SwitchOption? = settings[switch]?.takeIf { it.on }?.option
        val sleepHours = chosen(SimpleSwitch.SLEEP)?.let { Leaf(TriggerSpec.TimeRange(it.value, it.end)) }

        return buildList {
            chosen(SimpleSwitch.FIND)?.let { option ->
                // Holds the user's own sound settings for as long as the switch is on, and gives them back after.
                // Leaving silent mode first makes the real volumes readable.
                add(rule(
                    FIND_QUIET, "HP senyap selama dipakai", always,
                    listOf(
                        ActionSpec.SetRinger(RingerMode.NORMAL),
                        ActionSpec.SetVolume(AudioStream.RING, 100),
                        ActionSpec.SetVolume(AudioStream.NOTIFICATION, 100),
                        ActionSpec.SetRinger(RingerMode.SILENT),
                    ),
                    autoRevert = true,
                ))
                val locked = Leaf(TriggerSpec.DeviceLocked(forMinutes = option.value))
                add(rule(
                    FIND_LOUD, "HP berbunyi supaya gampang dicari",
                    if (sleepHours == null) locked else All(listOf(locked, Not(sleepHours))),
                    listOf(
                        ActionSpec.SetRinger(RingerMode.NORMAL),
                        ActionSpec.SetVolume(AudioStream.RING, 100),
                        ActionSpec.SetVolume(AudioStream.NOTIFICATION, 100),
                    ),
                    exitActions = listOf(ActionSpec.SetRinger(RingerMode.SILENT)),
                ))
            }
            sleepHours?.let {
                add(rule(SLEEP, SimpleSwitch.SLEEP.title, it, listOf(ActionSpec.SetRinger(RingerMode.SILENT)), autoRevert = true))
            }
            chosen(SimpleSwitch.LOW_BATTERY)?.let {
                add(rule(
                    LOW_BATTERY, "Layar diredupkan",
                    Leaf(TriggerSpec.Battery(minLevel = 0, maxLevel = it.value, charging = false)),
                    listOf(ActionSpec.SetBrightness(DIM_LEVEL, onlyDim = true)),
                    autoRevert = true,
                ))
            }
            chosen(SimpleSwitch.CHARGE)?.let {
                add(rule(
                    CHARGE, SimpleSwitch.CHARGE.title,
                    Leaf(TriggerSpec.Battery(minLevel = it.value, maxLevel = 100, charging = true)),
                    listOf(
                        ActionSpec.Notify("Baterai sudah %BATT%", "Charger boleh dicabut supaya baterai awet.", highPriority = true),
                        ActionSpec.Vibrate(800),
                    ),
                ))
            }
            chosen(SimpleSwitch.HEADSET)?.let {
                // No revert: Android keeps a separate volume per output, so the speaker is never touched.
                add(rule(HEADSET, SimpleSwitch.HEADSET.title, Leaf(TriggerSpec.HeadsetConnected()), listOf(ActionSpec.SetVolume(AudioStream.MEDIA, it.value))))
            }
        }
    }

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
