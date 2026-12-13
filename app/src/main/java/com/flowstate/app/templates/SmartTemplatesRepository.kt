package com.flowstate.app.templates

import com.flowstate.app.data.repo.RuleRepository
import com.flowstate.app.domain.model.ActionSpec
import com.flowstate.app.domain.model.AudioStream
import com.flowstate.app.domain.model.Block
import com.flowstate.app.domain.model.Branch
import com.flowstate.app.domain.model.CallFilterMode
import com.flowstate.app.domain.model.CompareOp
import com.flowstate.app.domain.model.ConditionNode.All
import com.flowstate.app.domain.model.ConditionNode.Leaf
import com.flowstate.app.domain.model.ConditionNode.Not
import com.flowstate.app.domain.model.HttpMethod
import com.flowstate.app.domain.model.Predicate
import com.flowstate.app.domain.model.PrivateDnsMode
import com.flowstate.app.domain.model.RingerMode
import com.flowstate.app.domain.model.Rule
import com.flowstate.app.domain.model.RuleMode
import com.flowstate.app.domain.model.ShellPrivilege
import com.flowstate.app.domain.model.TriggerSpec
import com.flowstate.app.permissions.FlowPermission
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

enum class TemplateCategory(val title: String) {
    NETWORK("Hemat Baterai & Jaringan"),
    BATTERY("Kesehatan Baterai & Performa"),
    SECURITY("Keamanan & Privasi"),
    PRODUCTIVITY("Produktivitas & Konteks Harian"),
    CONNECTIVITY("Konektivitas & Smart Home"),
}

/** A value the user can adjust before enabling (SSID, MAC, URL, threshold…). */
data class TemplateParam(val key: String, val label: String, val default: String, val hint: String = "")

data class SmartTemplate(
    val id: String,
    val title: String,
    val description: String,
    val benefit: String,
    val category: TemplateCategory,
    val permissions: Set<FlowPermission>,
    val params: List<TemplateParam> = emptyList(),
    val note: String = "",
    /** Converts the template + parameter values into a storable Rule. */
    val build: (Params) -> Rule,
) {
    /** Drives the "Butuh Shizuku" / "Standard" badge on the checklist. */
    val requiresShizuku: Boolean get() = FlowPermission.SHIZUKU in permissions
}

class Params(private val values: Map<String, String>) {
    fun str(key: String) = values[key].orEmpty().trim()
    fun int(key: String, fallback: Int) = str(key).toIntOrNull() ?: fallback
    fun double(key: String) = str(key).replace(',', '.').toDoubleOrNull()
    fun list(key: String) = str(key).split(',').map { it.trim() }.filter { it.isNotEmpty() }
    /** Plain text typed by the user becomes an exact-match regex. */
    fun exact(key: String) = str(key).takeIf { it.isNotEmpty() }?.let { "^${Regex.escape(it)}$" }.orEmpty()
}

@Singleton
class SmartTemplatesRepository @Inject constructor(private val ruleRepository: RuleRepository) {

    val templates: List<SmartTemplate> = listOf(
        smartDataSwitch(), deepSleepAirplane(),
        overnightCharge(), gamingTurbo(), lowBatterySaver(),
        theftGuard(), publicWifiShield(), findMyPhoneLockMode(),
        commuteMode(), meetingSilence(), bedtimeQuiet(), headphoneMusic(), videoLandscape(), otpCopier(),
        gateWebhook(),
    )

    fun byId(id: String): SmartTemplate? = templates.firstOrNull { it.id == id }

    fun observeInstalled(): Flow<Set<String>> = ruleRepository.observeInstalledTemplateIds()

    /** Installs (or re-configures) a template as a regular rule tagged with its template id. */
    suspend fun install(templateId: String, values: Map<String, String> = emptyMap()): Long {
        val template = byId(templateId) ?: error("Template $templateId tidak dikenal")
        val merged = template.params.associate { it.key to it.default } + values.filterValues { it.isNotBlank() }
        val rule = template.build(Params(merged)).copy(templateId = template.id, enabled = true)
        val existing = ruleRepository.findByTemplate(template.id)
        return ruleRepository.upsert(if (existing != null) rule.copy(id = existing.id) else rule)
    }

    /** Deleting the rule makes the engine revert it first if it is active. */
    suspend fun uninstall(templateId: String) {
        ruleRepository.findByTemplate(templateId)?.let { ruleRepository.delete(it.id) }
    }

    /* ═════════════════════ Hemat Baterai & Jaringan (Shizuku) ═════════════════════ */

    private fun smartDataSwitch() = SmartTemplate(
        id = "smart_data_switch",
        title = "Smart Data & Wi-Fi Auto-Switch",
        description = "Terhubung ke Wi-Fi rumah: data seluler dimatikan total. Lepas dari Wi-Fi rumah: data seluler menyala lagi.",
        benefit = "Modem seluler tidak mencari sinyal saat di rumah, baterai lebih awet dan kuota tidak bocor.",
        category = TemplateCategory.NETWORK,
        permissions = setOf(FlowPermission.SHIZUKU, FlowPermission.LOCATION, FlowPermission.BACKGROUND_LOCATION),
        params = listOf(TemplateParam("home_ssid", "SSID Wi-Fi rumah", "", "wajib, nama persis jaringan")),
    ) { p ->
        Rule(
            name = "Smart Data Switch",
            mode = RuleMode.BASIC,
            condition = Leaf(TriggerSpec.WifiConnected(ssidRegex = p.exact("home_ssid"))),
            actions = listOf(ActionSpec.SetMobileData(false)),
            autoRevert = true,
            iconKey = "wifi",
        )
    }

    private fun deepSleepAirplane() = SmartTemplate(
        id = "deep_sleep_airplane",
        title = "Deep Sleep Airplane Mode",
        description = "Pukul 01.00 sampai 05.00, bila HP tidak sedang dicas: mode pesawat menyala. Mati lagi saat jam selesai atau HP dicolok.",
        benefit = "Baterai hampir tidak turun semalaman dan radiasi radio berhenti saat tidur.",
        category = TemplateCategory.NETWORK,
        permissions = setOf(FlowPermission.SHIZUKU, FlowPermission.EXACT_ALARM),
        params = listOf(
            TemplateParam("start", "Mulai (HH:mm)", "01:00"),
            TemplateParam("end", "Selesai (HH:mm)", "05:00"),
        ),
        note = "Alarm jam tetap berbunyi dalam mode pesawat. Panggilan masuk tidak akan tersambung selama jam ini.",
    ) { p ->
        Rule(
            name = "Deep Sleep Airplane",
            mode = RuleMode.ADVANCED,
            condition = All(listOf(
                Leaf(TriggerSpec.TimeRange(parseTime(p.str("start"), 60), parseTime(p.str("end"), 5 * 60))),
                Not(Leaf(TriggerSpec.Battery(charging = true))),
            )),
            script = listOf(Block.Run(ActionSpec.SetAirplaneMode(true))),
            autoRevert = true,
            iconKey = "moon",
        )
    }

    /* ═════════════════════ Kesehatan Baterai & Performa ═════════════════════ */

    private fun overnightCharge() = SmartTemplate(
        id = "overnight_charge",
        title = "Smart Overnight Charge",
        description = "Antara 23.00 dan 05.00, saat dicas dan baterai mencapai batas (default 85%): peringatan keras, getar, alarm singkat, dan auto-sync dimatikan sampai pagi.",
        benefit = "Mengurangi waktu baterai di tegangan tinggi semalaman, umur baterai lebih panjang.",
        category = TemplateCategory.BATTERY,
        permissions = setOf(FlowPermission.NOTIFICATIONS, FlowPermission.EXACT_ALARM),
        params = listOf(
            TemplateParam("limit", "Batas baterai (%)", "85"),
            TemplateParam("cmd", "Perintah root pembatas cas (opsional)", "", "contoh: echo 0 > /sys/class/power_supply/battery/charging_enabled"),
        ),
        note = "Membatasi arus cas butuh root dan node kernel khusus perangkat; tanpa itu template hanya memberi peringatan.",
    ) { p ->
        val limit = p.int("limit", 85)
        Rule(
            name = "Smart Overnight Charge",
            mode = RuleMode.ADVANCED,
            condition = All(listOf(
                Leaf(TriggerSpec.TimeRange(startMinute = 23 * 60, endMinute = 5 * 60)),
                Leaf(TriggerSpec.Battery(minLevel = limit, maxLevel = 100, charging = true)),
            )),
            script = buildList {
                if (p.str("cmd").isNotEmpty()) add(Block.Run(ActionSpec.Shell(p.str("cmd"), ShellPrivilege.ROOT)))
                add(Block.If(
                    branches = listOf(Branch(
                        Predicate.Compare("%BATT", CompareOp.GTE, "95"),
                        listOf(Block.Run(ActionSpec.Notify("Baterai %BATT%, cabut sekarang", "Hampir penuh di malam hari. Cabut charger sekarang.", highPriority = true))),
                    )),
                    otherwise = listOf(Block.Run(ActionSpec.Notify("Baterai %BATT%", "Batas $limit% tercapai. Cabut charger untuk menjaga kesehatan baterai.", highPriority = true))),
                ))
                add(Block.Run(ActionSpec.SetAutoSync(false)))
                add(Block.Run(ActionSpec.Vibrate(1_200)))
                add(Block.Run(ActionSpec.PlayAlarm(8)))
            },
            autoRevert = true,
            iconKey = "battery",
        )
    }

    private fun gamingTurbo() = SmartTemplate(
        id = "gaming_turbo",
        title = "Gaming Turbo",
        description = "Saat game dibuka: force-stop aplikasi berat di latar, Jangan Ganggu menyala, kecerahan dikunci, auto-sync mati, panggilan ditolak. Semua kembali saat keluar game.",
        benefit = "RAM dan CPU lebih lega, tidak ada notifikasi atau panggilan yang memotong permainan.",
        category = TemplateCategory.BATTERY,
        permissions = setOf(
            FlowPermission.SHIZUKU, FlowPermission.ACCESSIBILITY, FlowPermission.DND_ACCESS,
            FlowPermission.WRITE_SETTINGS, FlowPermission.CALL_SCREENING,
        ),
        params = listOf(
            TemplateParam("apps", "Package game (pisahkan koma)", "com.mobile.legends,com.tencent.ig,com.dts.freefireth,com.miHoYo.GenshinImpact"),
            TemplateParam("heavy", "Aplikasi berat untuk dihentikan", "com.facebook.katana,com.instagram.android,com.zhiliaoapp.musically"),
            TemplateParam("brightness", "Kecerahan terkunci (1 sampai 255)", "200"),
        ),
        note = "Tanpa Shizuku, langkah force-stop dilewati dan sisanya tetap berjalan.",
    ) { p ->
        Rule(
            name = "Gaming Turbo",
            mode = RuleMode.ADVANCED,
            condition = Leaf(TriggerSpec.AppForeground(p.list("apps"))),
            script = buildList {
                add(Block.If(
                    branches = listOf(Branch(
                        Predicate.Compare("%SHIZUKU_READY", CompareOp.EQ, "true"),
                        listOf(Block.Run(ActionSpec.ForceStopApps(p.list("heavy")))),
                    )),
                ))
                add(Block.Run(ActionSpec.SetDoNotDisturb(true)))
                add(Block.Run(ActionSpec.SetBrightness(p.int("brightness", 200), auto = false)))
                add(Block.Run(ActionSpec.SetAutoSync(false)))
                add(Block.Run(ActionSpec.SetCallFilter(CallFilterMode.ALL)))
            },
            autoRevert = true,
            iconKey = "game",
        )
    }

    private fun lowBatterySaver() = SmartTemplate(
        id = "low_battery_saver",
        title = "Low Battery Saver",
        description = "Baterai 15% atau kurang dan tidak dicas: redupkan layar, matikan Bluetooth & auto-sync. Kembali normal saat dicas.",
        benefit = "Menambah waktu pakai saat darurat tanpa mengubah setelan manual.",
        category = TemplateCategory.BATTERY,
        permissions = setOf(FlowPermission.WRITE_SETTINGS, FlowPermission.BLUETOOTH),
        params = listOf(TemplateParam("threshold", "Ambang baterai (%)", "15")),
        note = "Di Android 13 ke atas Bluetooth dimatikan lewat Shizuku. Tanpa Shizuku muncul notifikasi panel.",
    ) { p ->
        Rule(
            name = "Low Battery Saver",
            mode = RuleMode.BASIC,
            condition = Leaf(TriggerSpec.Battery(minLevel = 0, maxLevel = p.int("threshold", 15), charging = false)),
            actions = listOf(
                ActionSpec.SetBrightness(40),
                ActionSpec.SetBluetooth(false),
                ActionSpec.SetAutoSync(false),
            ),
            autoRevert = true,
            iconKey = "battery",
        )
    }

    /* ═════════════════════ Keamanan & Anti-Maling ═════════════════════ */

    private fun theftGuard() = SmartTemplate(
        id = "theft_guard",
        title = "Anti-Theft Pocket Guard",
        description = "Jika Bluetooth smartwatch terputus tiba-tiba di luar Wi-Fi rumah: GPS dan data seluler dipaksa menyala, layar dikunci, alarm berbunyi dengan volume penuh.",
        benefit = "HP yang dijambret langsung terkunci dan berisik.",
        category = TemplateCategory.SECURITY,
        permissions = setOf(FlowPermission.SHIZUKU, FlowPermission.DEVICE_ADMIN, FlowPermission.BLUETOOTH, FlowPermission.LOCATION, FlowPermission.DND_ACCESS),
        params = listOf(
            TemplateParam("watch_mac", "MAC smartwatch", "", "kosong = perangkat BT apa pun"),
            TemplateParam("watch_name", "Nama smartwatch (regex)", "(?i)watch|band|fit"),
            TemplateParam("home_ssid", "SSID Wi-Fi rumah", "", "wajib agar tidak bunyi di rumah"),
        ),
    ) { p ->
        Rule(
            name = "Anti-Theft Pocket Guard",
            mode = RuleMode.ADVANCED,
            condition = All(listOf(
                Leaf(TriggerSpec.BluetoothDisconnectedEvent(address = p.str("watch_mac"), nameRegex = p.str("watch_name"))),
                Not(Leaf(TriggerSpec.WifiConnected(ssidRegex = p.exact("home_ssid")))),
            )),
            script = listOf(
                Block.Run(ActionSpec.SetLocation(true)),
                Block.Run(ActionSpec.SetMobileData(true)),
                Block.Run(ActionSpec.LockScreen),
                Block.Run(ActionSpec.SetVolume(AudioStream.RING, 100)),
                Block.Run(ActionSpec.SetVolume(AudioStream.ALARM, 100)),
                Block.Run(ActionSpec.PlayAlarm(60)),
                Block.Run(ActionSpec.Notify("Theft Guard", "Smartwatch terputus di luar rumah. Perangkat dikunci.", highPriority = true)),
            ),
            autoRevert = false,
            cooldownMs = 60_000,
            iconKey = "shield",
        )
    }

    private fun publicWifiShield() = SmartTemplate(
        id = "public_wifi_vpn",
        title = "Public Wi-Fi Shield",
        description = "Terhubung ke Wi-Fi tanpa password: Private DNS terenkripsi (AdGuard atau Cloudflare) aktif, aplikasi VPN dibuka bila diisi. Kembali saat lepas.",
        benefit = "Lalu lintas DNS tidak bisa diintip di kafe/bandara.",
        category = TemplateCategory.SECURITY,
        permissions = setOf(FlowPermission.SHIZUKU, FlowPermission.LOCATION),
        params = listOf(
            TemplateParam("dns", "Hostname Private DNS", "dns.adguard-dns.com", "Cloudflare: one.one.one.one"),
            TemplateParam("vpn_pkg", "Package aplikasi VPN (opsional)", "", "contoh: com.cloudflare.onedotonedotonedotone"),
        ),
    ) { p ->
        Rule(
            name = "Public Wi-Fi Shield",
            mode = RuleMode.BASIC,
            condition = Leaf(TriggerSpec.WifiConnected(openNetworkOnly = true)),
            actions = buildList {
                add(ActionSpec.SetPrivateDns(PrivateDnsMode.HOSTNAME, p.str("dns")))
                if (p.str("vpn_pkg").isNotEmpty()) add(ActionSpec.LaunchApp(p.str("vpn_pkg")))
                add(ActionSpec.Notify("Wi-Fi publik terdeteksi", "Private DNS ${p.str("dns")} aktif."))
            },
            autoRevert = true,
            iconKey = "shield",
        )
    }

    /**
     * Saat dipakai: senyap, Wi-Fi nyala, data mati (hemat kuota).
     * Terkunci ≥ N menit: dering keras + data seluler nyala, supaya HP mudah dicari dan tetap online
     * untuk Find My Device walau keluar jangkauan Wi-Fi.
     */
    private fun findMyPhoneLockMode() = SmartTemplate(
        id = "find_me_lock_mode",
        title = "Find-Me Lock Mode",
        description = "Saat HP dipakai: senyap, Wi-Fi nyala, data seluler mati. Saat terkunci atau di lockscreen minimal 5 menit: dering keras 100% dan data seluler menyala.",
        benefit = "HP yang tertinggal atau hilang bisa ditelepon (berbunyi) dan tetap online untuk dilacak.",
        category = TemplateCategory.SECURITY,
        permissions = setOf(FlowPermission.SHIZUKU, FlowPermission.DND_ACCESS, FlowPermission.EXACT_ALARM, FlowPermission.BATTERY_OPTIMIZATION),
        params = listOf(TemplateParam("minutes", "Menit terkunci sebelum mode cari", "5")),
        note = "Data seluler dan Wi-Fi diubah lewat Shizuku. Tanpa Shizuku atau root, mode dering tetap otomatis dan data/Wi-Fi memunculkan notifikasi satu ketuk.",
    ) { p ->
        Rule(
            name = "Find-Me Lock Mode",
            mode = RuleMode.ADVANCED,
            condition = Leaf(TriggerSpec.DeviceLocked(forMinutes = p.int("minutes", 5))),
            script = listOf(
                Block.Run(ActionSpec.SetRinger(RingerMode.NORMAL)),
                Block.Run(ActionSpec.SetVolume(AudioStream.RING, 100)),
                Block.Run(ActionSpec.SetVolume(AudioStream.NOTIFICATION, 100)),
                Block.Run(ActionSpec.SetMobileData(true)),
                Block.Run(ActionSpec.SetWifi(true)),
            ),
            exitActions = listOf(
                ActionSpec.SetRinger(RingerMode.SILENT),
                ActionSpec.SetWifi(true),
                ActionSpec.SetMobileData(false),
            ),
            autoRevert = false,
            iconKey = "locate",
        )
    }

    /* ═════════════════════ Produktivitas & Konteks Harian ═════════════════════ */

    private fun commuteMode() = SmartTemplate(
        id = "commute_mode",
        title = "Commute Mode",
        description = "Terhubung ke Bluetooth head-unit mobil: nyalakan GPS, volume media 85%, buka aplikasi navigasi.",
        benefit = "Masuk mobil, langsung siap jalan tanpa menyentuh HP.",
        category = TemplateCategory.PRODUCTIVITY,
        permissions = setOf(FlowPermission.SHIZUKU, FlowPermission.BLUETOOTH, FlowPermission.ACCESSIBILITY),
        params = listOf(
            TemplateParam("car_mac", "MAC head-unit mobil", "", "kosong = cocokkan nama"),
            TemplateParam("car_name", "Nama head-unit (regex)", "(?i)car|mobil|audio|sync|toyota|honda"),
            TemplateParam("nav_pkg", "Aplikasi navigasi", "com.google.android.apps.maps"),
        ),
    ) { p ->
        Rule(
            name = "Commute Mode",
            mode = RuleMode.BASIC,
            condition = Leaf(TriggerSpec.BluetoothConnected(address = p.str("car_mac"), nameRegex = p.str("car_name"))),
            actions = listOf(
                ActionSpec.SetLocation(true),
                ActionSpec.SetVolume(AudioStream.MEDIA, 85),
                ActionSpec.LaunchApp(p.str("nav_pkg")),
            ),
            autoRevert = true,
            iconKey = "car",
        )
    }

    private fun meetingSilence() = SmartTemplate(
        id = "meeting_silence",
        title = "Meeting Auto-Silence",
        description = "Event kalender aktif berjudul \"Meeting/Rapat\" mengubah dering ke getar dan tolak panggilan non-kontak. Kembali saat event selesai.",
        benefit = "Tidak ada dering memalukan di tengah rapat.",
        category = TemplateCategory.PRODUCTIVITY,
        permissions = setOf(FlowPermission.CALENDAR, FlowPermission.CALL_SCREENING, FlowPermission.PHONE_CONTACTS, FlowPermission.EXACT_ALARM),
        params = listOf(TemplateParam("keywords", "Kata kunci judul (regex)", "(?i)\\b(meeting|rapat|standup|sync)\\b")),
    ) { p ->
        Rule(
            name = "Meeting Auto-Silence",
            mode = RuleMode.BASIC,
            condition = Leaf(TriggerSpec.CalendarEvent(p.str("keywords"))),
            actions = listOf(
                ActionSpec.SetRinger(RingerMode.VIBRATE),
                ActionSpec.SetCallFilter(CallFilterMode.NON_CONTACTS),
            ),
            autoRevert = true,
            iconKey = "calendar",
        )
    }

    private fun bedtimeQuiet() = SmartTemplate(
        id = "bedtime_quiet",
        title = "Bedtime Quiet",
        description = "Pukul 22.30 sampai 06.00: senyap dan layar sangat redup. Kembali seperti semula di pagi hari.",
        benefit = "Tidur tidak terganggu notifikasi.",
        category = TemplateCategory.PRODUCTIVITY,
        permissions = setOf(FlowPermission.DND_ACCESS, FlowPermission.WRITE_SETTINGS, FlowPermission.EXACT_ALARM),
        params = listOf(
            TemplateParam("start", "Mulai (HH:mm)", "22:30"),
            TemplateParam("end", "Selesai (HH:mm)", "06:00"),
        ),
    ) { p ->
        Rule(
            name = "Bedtime Quiet",
            mode = RuleMode.BASIC,
            condition = Leaf(TriggerSpec.TimeRange(parseTime(p.str("start"), 22 * 60 + 30), parseTime(p.str("end"), 6 * 60))),
            actions = listOf(ActionSpec.SetRinger(RingerMode.SILENT), ActionSpec.SetBrightness(10)),
            autoRevert = true,
            iconKey = "moon",
        )
    }

    private fun headphoneMusic() = SmartTemplate(
        id = "headphone_music",
        title = "Headphone Music",
        description = "Headset (kabel/Bluetooth/USB) tersambung: volume media 50% dan buka aplikasi musik.",
        benefit = "Tidak kaget volume terlalu keras saat colok headset.",
        category = TemplateCategory.PRODUCTIVITY,
        permissions = setOf(FlowPermission.ACCESSIBILITY),
        params = listOf(
            TemplateParam("music_pkg", "Aplikasi musik", "com.spotify.music"),
            TemplateParam("volume", "Volume media (%)", "50"),
        ),
    ) { p ->
        Rule(
            name = "Headphone Music",
            mode = RuleMode.BASIC,
            condition = Leaf(TriggerSpec.HeadsetConnected()),
            actions = listOf(
                ActionSpec.SetVolume(AudioStream.MEDIA, p.int("volume", 50)),
                ActionSpec.LaunchApp(p.str("music_pkg")),
            ),
            autoRevert = true,
            iconKey = "music",
        )
    }

    private fun videoLandscape() = SmartTemplate(
        id = "video_landscape",
        title = "Cinema Mode",
        description = "Aplikasi video dibuka DAN layar landscape: kecerahan tinggi, mode getar, volume media 70%.",
        benefit = "Nonton tanpa gangguan, otomatis kembali saat selesai.",
        category = TemplateCategory.PRODUCTIVITY,
        permissions = setOf(FlowPermission.ACCESSIBILITY, FlowPermission.WRITE_SETTINGS, FlowPermission.DND_ACCESS),
        params = listOf(TemplateParam("apps", "Package aplikasi video", "com.google.android.youtube,com.netflix.mediaclient,com.disney.disneyplus")),
    ) { p ->
        Rule(
            name = "Cinema Mode",
            mode = RuleMode.ADVANCED,
            condition = All(listOf(
                Leaf(TriggerSpec.Orientation(landscape = true)),
                Leaf(TriggerSpec.AppForeground(p.list("apps"))),
            )),
            script = listOf(
                Block.Run(ActionSpec.SetBrightness(230)),
                Block.Run(ActionSpec.SetRinger(RingerMode.VIBRATE)),
                Block.Run(ActionSpec.SetVolume(AudioStream.MEDIA, 70)),
            ),
            autoRevert = true,
            iconKey = "movie",
        )
    }

    private fun otpCopier() = SmartTemplate(
        id = "otp_copier",
        title = "OTP Auto-Copy",
        description = "Notifikasi berisi OTP/kode verifikasi: angka 4 sampai 8 digit diambil dengan regex dan disalin ke clipboard.",
        benefit = "Login tanpa berpindah aplikasi untuk menyalin kode.",
        category = TemplateCategory.PRODUCTIVITY,
        permissions = setOf(FlowPermission.NOTIFICATION_LISTENER, FlowPermission.NOTIFICATIONS),
    ) {
        Rule(
            name = "OTP Auto-Copy",
            mode = RuleMode.ADVANCED,
            condition = Leaf(TriggerSpec.NotificationEvent(textRegex = "(?i)(otp|kode|code|verifikasi|verification)")),
            script = listOf(
                Block.Run(ActionSpec.RegexExtract(source = "%LAST_NOTIF", pattern = "\\b(\\d{4,8})\\b", group = 1, targetVar = "%otp")),
                Block.If(branches = listOf(Branch(
                    Predicate.Compare("%otp", CompareOp.IS_SET),
                    listOf(
                        Block.Run(ActionSpec.CopyToClipboard("%otp")),
                        Block.Run(ActionSpec.Notify("OTP disalin", "%otp dari %LAST_NOTIF_APP")),
                    ),
                ))),
            ),
            autoRevert = false,
            cooldownMs = 3_000,
            iconKey = "key",
        )
    }

    /* ═════════════════════ Konektivitas & Smart Home ═════════════════════ */

    private fun gateWebhook() = SmartTemplate(
        id = "gate_webhook",
        title = "Buka Pagar (Webhook)",
        description = "Rutinitas manual untuk widget: POST ke webhook smart home, getar singkat bila sukses, notifikasi bila gagal.",
        benefit = "Satu ketuk dari home screen, tanpa membuka aplikasi.",
        category = TemplateCategory.CONNECTIVITY,
        permissions = setOf(FlowPermission.NOTIFICATIONS),
        params = listOf(
            TemplateParam("url", "URL webhook", "https://example.com/api/webhook/gate"),
            TemplateParam("token", "Bearer token (opsional)", ""),
        ),
    ) { p ->
        Rule(
            name = "Buka Pagar",
            mode = RuleMode.ADVANCED,
            condition = Leaf(TriggerSpec.Manual),
            script = listOf(
                Block.Run(ActionSpec.HttpRequest(
                    method = HttpMethod.POST,
                    url = p.str("url"),
                    headers = if (p.str("token").isNotEmpty()) mapOf("Authorization" to "Bearer ${p.str("token")}") else emptyMap(),
                    body = """{"action":"open","source":"flowstate","battery":"%BATT","time":"%TIME"}""",
                )),
                Block.If(
                    branches = listOf(Branch(
                        Predicate.Compare("%HTTP_CODE", CompareOp.LT, "300"),
                        listOf(Block.Run(ActionSpec.Vibrate(80))),
                    )),
                    otherwise = listOf(Block.Run(ActionSpec.Notify("Pagar gagal dibuka", "HTTP %HTTP_CODE: %HTTP_BODY", highPriority = true))),
                ),
            ),
            autoRevert = false,
            iconKey = "gate",
        )
    }

    private fun parseTime(value: String, fallback: Int): Int {
        val parts = value.split(':', '.')
        val h = parts.getOrNull(0)?.toIntOrNull() ?: return fallback
        val m = parts.getOrNull(1)?.toIntOrNull() ?: 0
        return (h.coerceIn(0, 23) * 60 + m.coerceIn(0, 59))
    }
}
