package com.flowstate.app.simple

import com.flowstate.app.permissions.FlowPermission

/** One answer to a switch's question. [value] is seconds, percent, metres or minute-of-day, depending on the switch. */
data class SwitchOption(val key: String, val label: String, val value: Int = 0, val end: Int = 0)

data class SwitchQuestion(val text: String, val options: List<SwitchOption>, val defaultOption: Int = 0, val hint: String = "") {
    fun option(key: String?): SwitchOption = options.firstOrNull { it.key == key } ?: options[defaultOption]
}

/**
 * The ready-made switches on the main screen. Every one works without Shizuku or root,
 * asks one or two short questions, and needs no knowledge of triggers or actions.
 */
enum class SimpleSwitch(
    val title: String,
    val detail: String,
    val questions: List<SwitchQuestion>,
    val permissions: List<FlowPermission>,
    /** Expert template that does the same job; it is switched off so the two never fight. */
    val replacesTemplate: String? = null,
) {
    FIND(
        title = "Bunyikan HP kalau lama tidak dipegang",
        detail = "Senyap selama dipakai. Setelah lama terkunci, deringnya jadi keras supaya HP gampang dicari.",
        questions = listOf(
            SwitchQuestion(
                "Terkunci berapa lama?",
                listOf(SwitchOption("30s", "30 detik", 30), SwitchOption("1m", "1 menit", 60), SwitchOption("3m", "3 menit", 180)),
                defaultOption = 1,
            ),
        ),
        permissions = listOf(FlowPermission.DND_ACCESS, FlowPermission.BATTERY_OPTIMIZATION),
        replacesTemplate = "find_me_lock_mode",
    ),
    SLEEP(
        title = "Senyap saat tidur",
        detail = "Telepon dan pesan tidak berbunyi. Alarm tetap bunyi, dan suara kembali sendiri pagi harinya.",
        questions = listOf(
            SwitchQuestion(
                "Jam berapa?",
                listOf(
                    SwitchOption("21-05", "21.00 sampai 05.00", 21 * 60, 5 * 60),
                    SwitchOption("22-06", "22.00 sampai 06.00", 22 * 60, 6 * 60),
                    SwitchOption("23-07", "23.00 sampai 07.00", 23 * 60, 7 * 60),
                ),
                defaultOption = 1,
            ),
            SwitchQuestion(
                "Siapa yang teleponnya tetap bunyi?",
                listOf(SwitchOption(SimpleRules.FAVORITES, "Kontak favorit"), SwitchOption("none", "Tidak ada")),
                hint = "Favorit adalah kontak yang kamu beri bintang di aplikasi Kontak.",
            ),
        ),
        permissions = listOf(FlowPermission.DND_ACCESS, FlowPermission.BATTERY_OPTIMIZATION),
        replacesTemplate = "bedtime_quiet",
    ),
    HOME(
        title = "Internet siap di rumah dan di luar",
        detail = "Sampai rumah, diingatkan menyalakan Wi-Fi. Keluar rumah, diingatkan menyalakan data seluler. Tinggal ketuk.",
        questions = listOf(
            SwitchQuestion(
                "Sejauh apa yang masih dianggap rumah?",
                listOf(SwitchOption("200", "200 meter", 200), SwitchOption("500", "500 meter", 500), SwitchOption("1000", "1 km", 1_000)),
            ),
        ),
        permissions = listOf(
            FlowPermission.LOCATION, FlowPermission.BACKGROUND_LOCATION, FlowPermission.NOTIFICATIONS, FlowPermission.BATTERY_OPTIMIZATION,
        ),
        replacesTemplate = "smart_data_switch",
    ),
    SIGNAL(
        title = "Beri tahu kalau sinyal hilang",
        detail = "HP bergetar saat sinyal seluler hilang, supaya kamu tahu telepon mungkin tidak masuk.",
        questions = listOf(
            SwitchQuestion(
                "Hilang berapa lama?",
                listOf(SwitchOption("30s", "30 detik", 30), SwitchOption("1m", "1 menit", 60), SwitchOption("5m", "5 menit", 300)),
                defaultOption = 1,
            ),
        ),
        permissions = listOf(FlowPermission.NOTIFICATIONS, FlowPermission.BATTERY_OPTIMIZATION),
    ),
    LOW_BATTERY(
        title = "Redupkan layar saat baterai hampir habis",
        detail = "Baterai jadi lebih tahan lama. Layar terang lagi begitu HP dicas.",
        questions = listOf(
            SwitchQuestion(
                "Mulai di baterai berapa?",
                listOf(SwitchOption("15", "15%", 15), SwitchOption("20", "20%", 20), SwitchOption("30", "30%", 30)),
                defaultOption = 1,
            ),
        ),
        permissions = listOf(FlowPermission.WRITE_SETTINGS, FlowPermission.BATTERY_OPTIMIZATION),
        replacesTemplate = "low_battery_saver",
    ),
    CHARGE(
        title = "Ingatkan cabut charger",
        detail = "HP memberi tahu saat baterai sudah cukup penuh.",
        questions = listOf(
            SwitchQuestion(
                "Ingatkan di baterai berapa?",
                listOf(SwitchOption("80", "80%", 80), SwitchOption("90", "90%", 90), SwitchOption("100", "100%", 100)),
            ),
            SwitchQuestion(
                "Caranya?",
                listOf(SwitchOption("vibrate", "Getar saja"), SwitchOption(SimpleRules.ALARM, "Bunyi alarm")),
                hint = "Alarm bunyi 30 detik, atau sampai charger dicabut. Di jam \"Senyap saat tidur\", HP hanya bergetar.",
            ),
        ),
        permissions = listOf(FlowPermission.NOTIFICATIONS, FlowPermission.BATTERY_OPTIMIZATION),
        replacesTemplate = "overnight_charge",
    ),
    HEADSET(
        title = "Volume aman saat pakai earphone",
        detail = "Begitu earphone tersambung, volume langsung diatur supaya telinga tidak kaget.",
        questions = listOf(
            SwitchQuestion(
                "Seberapa keras?",
                listOf(SwitchOption("30", "Pelan", 30), SwitchOption("50", "Sedang", 50), SwitchOption("70", "Agak keras", 70)),
                defaultOption = 1,
            ),
        ),
        permissions = listOf(FlowPermission.BATTERY_OPTIMIZATION),
        replacesTemplate = "headphone_music",
    ),
}

/** [answers] holds one option per question, in the same order. */
data class SwitchSetting(val on: Boolean, val answers: List<SwitchOption>)

/** Where "home" is. Stored on the phone only. */
data class HomePlace(val latitude: Double, val longitude: Double)
