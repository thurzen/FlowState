package com.flowstate.app.ui.catalog

import com.flowstate.app.domain.model.ActionSpec
import com.flowstate.app.domain.model.AudioStream
import com.flowstate.app.domain.model.CallFilterMode
import com.flowstate.app.domain.model.ConditionNode
import com.flowstate.app.domain.model.HttpMethod
import com.flowstate.app.domain.model.IntentTarget
import com.flowstate.app.domain.model.PrivateDnsMode
import com.flowstate.app.domain.model.RingerMode
import com.flowstate.app.domain.model.ShellPrivilege
import com.flowstate.app.domain.model.TriggerSpec

enum class FieldKind { TEXT, NUMBER, DECIMAL, BOOL, CHOICE, TIME }

data class FieldDef(
    val key: String,
    val label: String,
    val kind: FieldKind = FieldKind.TEXT,
    val default: String = "",
    val options: List<String> = emptyList(),
    val hint: String = "",
)

/**
 * Describes one trigger/action type for the visual builder: its form fields, how to build the spec
 * from the form, and how to read a spec back into the form (null = not this type).
 */
class SpecType<T>(
    val id: String,
    val label: String,
    val group: String,
    val fields: List<FieldDef> = emptyList(),
    val build: (Map<String, String>) -> T,
    val read: (T) -> Map<String, String>?,
) {
    fun defaults(): Map<String, String> = fields.associate { it.key to it.default }
}

/* ── tiny form helpers ── */
private fun Map<String, String>.s(k: String) = this[k].orEmpty().trim()
private fun Map<String, String>.i(k: String, d: Int = 0) = s(k).toIntOrNull() ?: d
private fun Map<String, String>.l(k: String, d: Long = 0) = s(k).toLongOrNull() ?: d
private fun Map<String, String>.f(k: String) = s(k).replace(',', '.').toFloat()
private fun Map<String, String>.d(k: String) = s(k).replace(',', '.').toDouble()
private fun Map<String, String>.b(k: String) = s(k) == "true"
private fun <E> Map<String, String>.choice(k: String, options: List<String>, values: List<E>): E =
    values[options.indexOf(s(k)).coerceAtLeast(0)]
private fun <E> labelOf(value: E, options: List<String>, values: List<E>) = options[values.indexOf(value).coerceAtLeast(0)]
private fun pairs(text: String, separator: Char): Map<String, String> = text.split(';')
    .mapNotNull { part -> part.indexOf(separator).takeIf { it > 0 }?.let { part.substring(0, it).trim() to part.substring(it + 1).trim() } }
    .toMap()
private fun Map<String, String>.joinPairs(separator: String) = entries.joinToString("; ") { "${it.key}$separator${it.value}" }

fun minutesToTime(minutes: Int) = "%02d:%02d".format(minutes / 60, minutes % 60)
fun timeToMinutes(value: String): Int {
    val parts = value.split(':', '.')
    val h = parts.getOrNull(0)?.trim()?.toIntOrNull() ?: throw IllegalArgumentException("Format jam HH:mm")
    val m = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
    require(h in 0..23 && m in 0..59) { "Jam tidak valid" }
    return h * 60 + m
}

private val ON_OFF = listOf("Nyala", "Mati")
private val ON_OFF_VALUES = listOf(true, false)
private val RINGER_LABELS = listOf("Normal", "Getar", "Senyap")
private val STREAM_LABELS = listOf("Dering", "Media", "Alarm", "Notifikasi")
private val CALL_LABELS = listOf("Izinkan semua", "Tolak semua", "Tolak non-kontak")
private val DNS_LABELS = listOf("Mati", "Otomatis", "Hostname")
private val HTTP_LABELS = HttpMethod.entries.map { it.name }
private val TARGET_LABELS = listOf("Broadcast", "Activity", "Service")
private val PRIVILEGE_LABELS = listOf("Aplikasi", "Shizuku", "Root")
private val CHARGE_LABELS = listOf("Apa saja", "Mengisi", "Tidak mengisi")
private val CHARGE_VALUES = listOf<Boolean?>(null, true, false)

object TriggerCatalog {
    val types: List<SpecType<TriggerSpec>> = listOf(
        SpecType("wifi", "Wi-Fi terhubung", "State",
            listOf(FieldDef("ssid", "SSID (regex)", hint = "kosong = jaringan apa pun"), FieldDef("open", "Hanya Wi-Fi tanpa enkripsi", FieldKind.BOOL, "false")),
            build = { TriggerSpec.WifiConnected(it.s("ssid"), it.b("open")) },
            read = { (it as? TriggerSpec.WifiConnected)?.let { t -> mapOf("ssid" to t.ssidRegex, "open" to t.openNetworkOnly.toString()) } }),
        SpecType("bt", "Bluetooth terhubung", "State",
            listOf(FieldDef("address", "Alamat MAC", hint = "AA:BB:CC:DD:EE:FF"), FieldDef("name", "Nama (regex)")),
            build = { TriggerSpec.BluetoothConnected(it.s("address"), it.s("name")) },
            read = { (it as? TriggerSpec.BluetoothConnected)?.let { t -> mapOf("address" to t.address, "name" to t.nameRegex) } }),
        SpecType("geofence", "Geofence", "State",
            listOf(FieldDef("lat", "Latitude", FieldKind.DECIMAL), FieldDef("lng", "Longitude", FieldKind.DECIMAL), FieldDef("radius", "Radius (m)", FieldKind.NUMBER, "150"), FieldDef("outside", "Di luar radius", FieldKind.BOOL, "false")),
            build = { TriggerSpec.Geofence(it.d("lat"), it.d("lng"), it.f("radius"), it.b("outside")) },
            read = { (it as? TriggerSpec.Geofence)?.let { t -> mapOf("lat" to "${t.latitude}", "lng" to "${t.longitude}", "radius" to "${t.radiusMeters.toInt()}", "outside" to "${t.outside}") } }),
        SpecType("orientation", "Orientasi layar", "State",
            listOf(FieldDef("o", "Orientasi", FieldKind.CHOICE, "Landscape", listOf("Landscape", "Portrait"))),
            build = { TriggerSpec.Orientation(it.s("o") == "Landscape") },
            read = { (it as? TriggerSpec.Orientation)?.let { t -> mapOf("o" to if (t.landscape) "Landscape" else "Portrait") } }),
        SpecType("battery", "Status baterai", "State",
            listOf(FieldDef("min", "Minimal %", FieldKind.NUMBER, "0"), FieldDef("max", "Maksimal %", FieldKind.NUMBER, "100"),
                FieldDef("charging", "Pengisian", FieldKind.CHOICE, CHARGE_LABELS[0], CHARGE_LABELS)),
            build = { TriggerSpec.Battery(it.i("min"), it.i("max", 100), it.choice("charging", CHARGE_LABELS, CHARGE_VALUES)) },
            read = { (it as? TriggerSpec.Battery)?.let { t -> mapOf("min" to "${t.minLevel}", "max" to "${t.maxLevel}", "charging" to labelOf(t.charging, CHARGE_LABELS, CHARGE_VALUES)) } }),
        SpecType("time", "Rentang waktu", "State",
            listOf(FieldDef("start", "Mulai", FieldKind.TIME, "22:00"), FieldDef("end", "Selesai", FieldKind.TIME, "06:00"),
                FieldDef("days", "Hari (1=Sen … 7=Min)", default = "1,2,3,4,5,6,7")),
            build = { TriggerSpec.TimeRange(timeToMinutes(it.s("start")), timeToMinutes(it.s("end")),
                it.s("days").split(',').mapNotNull { d -> d.trim().toIntOrNull()?.takeIf { n -> n in 1..7 } }.toSet().ifEmpty { (1..7).toSet() }) },
            read = { (it as? TriggerSpec.TimeRange)?.let { t -> mapOf("start" to minutesToTime(t.startMinute), "end" to minutesToTime(t.endMinute), "days" to t.daysOfWeek.sorted().joinToString(",")) } }),
        SpecType("app", "Aplikasi dibuka", "State",
            listOf(FieldDef("packages", "Package (pisah koma)", hint = "com.example.game")),
            build = { TriggerSpec.AppForeground(it.s("packages").split(',').map(String::trim).filter(String::isNotEmpty)) },
            read = { (it as? TriggerSpec.AppForeground)?.let { t -> mapOf("packages" to t.packages.joinToString(",")) } }),
        SpecType("locked", "Perangkat terkunci", "State",
            listOf(FieldDef("minutes", "Selama minimal (menit)", FieldKind.NUMBER, "5"), FieldDef("seconds", "Ditambah (detik)", FieldKind.NUMBER, "0")),
            build = { TriggerSpec.DeviceLocked(it.i("minutes"), it.i("seconds")) },
            read = { (it as? TriggerSpec.DeviceLocked)?.let { t -> mapOf("minutes" to "${t.forMinutes}", "seconds" to "${t.forSeconds}") } }),
        SpecType("signal_lost", "Sinyal seluler hilang", "State",
            listOf(FieldDef("seconds", "Selama minimal (detik)", FieldKind.NUMBER, "60")),
            build = { TriggerSpec.SignalLost(it.i("seconds", 60).coerceAtLeast(0)) },
            read = { (it as? TriggerSpec.SignalLost)?.let { t -> mapOf("seconds" to "${t.forSeconds}") } }),
        SpecType("calendar", "Event kalender aktif", "State",
            listOf(FieldDef("regex", "Judul (regex)", default = "(?i)meeting|rapat")),
            build = { TriggerSpec.CalendarEvent(it.s("regex")) },
            read = { (it as? TriggerSpec.CalendarEvent)?.let { t -> mapOf("regex" to t.titleRegex) } }),
        SpecType("headset", "Headset tersambung", "State",
            build = { TriggerSpec.HeadsetConnected() },
            read = { (it as? TriggerSpec.HeadsetConnected)?.let { emptyMap() } }),
        SpecType("ev_notif", "Notifikasi masuk", "Event",
            listOf(FieldDef("pkg", "Package (regex)"), FieldDef("text", "Judul/isi (regex)")),
            build = { TriggerSpec.NotificationEvent(it.s("pkg"), it.s("text")) },
            read = { (it as? TriggerSpec.NotificationEvent)?.let { t -> mapOf("pkg" to t.packageRegex, "text" to t.textRegex) } }),
        SpecType("ev_screen", "Layar menyala/mati", "Event",
            listOf(FieldDef("on", "Saat layar", FieldKind.CHOICE, "Menyala", listOf("Menyala", "Mati"))),
            build = { TriggerSpec.ScreenEvent(it.s("on") == "Menyala") },
            read = { (it as? TriggerSpec.ScreenEvent)?.let { t -> mapOf("on" to if (t.on) "Menyala" else "Mati") } }),
        SpecType("ev_intent", "Intent diterima", "Event",
            listOf(FieldDef("action", "Intent action", hint = "com.example.ACTION")),
            build = { TriggerSpec.IntentEvent(it.s("action").also { a -> require(a.isNotEmpty()) { "Action wajib diisi" } }) },
            read = { (it as? TriggerSpec.IntentEvent)?.let { t -> mapOf("action" to t.action) } }),
        SpecType("ev_bt_lost", "Bluetooth terputus", "Event",
            listOf(FieldDef("address", "Alamat MAC"), FieldDef("name", "Nama (regex)")),
            build = { TriggerSpec.BluetoothDisconnectedEvent(it.s("address"), it.s("name")) },
            read = { (it as? TriggerSpec.BluetoothDisconnectedEvent)?.let { t -> mapOf("address" to t.address, "name" to t.nameRegex) } }),
        SpecType("manual", "Manual / Widget", "Manual",
            build = { TriggerSpec.Manual },
            read = { if (it == TriggerSpec.Manual) emptyMap() else null }),
    )

    fun typeOf(spec: TriggerSpec) = types.first { it.read(spec) != null }
    fun describe(spec: TriggerSpec): String = when (spec) {
        // A bare number reads as noise on the card; spell the unit out.
        is TriggerSpec.DeviceLocked -> listOfNotNull(
            "Perangkat terkunci",
            "minimal".takeIf { spec.durationMs > 0 },
            "${spec.forMinutes} menit".takeIf { spec.forMinutes > 0 },
            "${spec.forSeconds} detik".takeIf { spec.forSeconds > 0 },
        ).joinToString(" ")
        is TriggerSpec.SignalLost -> "Sinyal seluler hilang minimal ${spec.forSeconds} detik"
        else -> describeSpec(typeOf(spec), spec)
    }
}

object ActionCatalog {
    val types: List<SpecType<ActionSpec>> = listOf(
        toggle("wifi", "Wi-Fi", "Konektivitas", { ActionSpec.SetWifi(it) }) { (it as? ActionSpec.SetWifi)?.enabled },
        toggle("bluetooth", "Bluetooth", "Konektivitas", { ActionSpec.SetBluetooth(it) }) { (it as? ActionSpec.SetBluetooth)?.enabled },
        toggle("data", "Data seluler", "Konektivitas", { ActionSpec.SetMobileData(it) }) { (it as? ActionSpec.SetMobileData)?.enabled },
        toggle("location", "Lokasi / GPS", "Konektivitas", { ActionSpec.SetLocation(it) }) { (it as? ActionSpec.SetLocation)?.enabled },
        toggle("airplane", "Mode pesawat", "Konektivitas", { ActionSpec.SetAirplaneMode(it) }) { (it as? ActionSpec.SetAirplaneMode)?.enabled },
        SpecType("private_dns", "Private DNS", "Konektivitas",
            listOf(FieldDef("mode", "Mode", FieldKind.CHOICE, DNS_LABELS[2], DNS_LABELS), FieldDef("host", "Hostname", default = "dns.adguard-dns.com")),
            build = { ActionSpec.SetPrivateDns(it.choice("mode", DNS_LABELS, PrivateDnsMode.entries), it.s("host")) },
            read = { (it as? ActionSpec.SetPrivateDns)?.let { a -> mapOf("mode" to labelOf(a.mode, DNS_LABELS, PrivateDnsMode.entries), "host" to a.hostname) } }),
        SpecType("ringer", "Mode dering", "Suara & layar",
            listOf(FieldDef("mode", "Mode", FieldKind.CHOICE, RINGER_LABELS[1], RINGER_LABELS)),
            build = { ActionSpec.SetRinger(it.choice("mode", RINGER_LABELS, RingerMode.entries)) },
            read = { (it as? ActionSpec.SetRinger)?.let { a -> mapOf("mode" to labelOf(a.mode, RINGER_LABELS, RingerMode.entries)) } }),
        toggle("dnd", "Jangan Ganggu", "Suara & layar", { ActionSpec.SetDoNotDisturb(it) }) { (it as? ActionSpec.SetDoNotDisturb)?.enabled },
        SpecType("volume", "Volume", "Suara & layar",
            listOf(FieldDef("stream", "Stream", FieldKind.CHOICE, STREAM_LABELS[1], STREAM_LABELS), FieldDef("percent", "Persen", FieldKind.NUMBER, "50")),
            build = { ActionSpec.SetVolume(it.choice("stream", STREAM_LABELS, AudioStream.entries), it.i("percent").coerceIn(0, 100)) },
            read = { (it as? ActionSpec.SetVolume)?.let { a -> mapOf("stream" to labelOf(a.stream, STREAM_LABELS, AudioStream.entries), "percent" to "${a.percent}") } }),
        SpecType("brightness", "Kecerahan", "Suara & layar",
            listOf(FieldDef("level", "Level (1–255)", FieldKind.NUMBER, "128"), FieldDef("auto", "Otomatis", FieldKind.BOOL, "false")),
            build = { ActionSpec.SetBrightness(it.i("level", 128).coerceIn(1, 255), it.b("auto")) },
            read = { (it as? ActionSpec.SetBrightness)?.let { a -> mapOf("level" to "${a.level}", "auto" to "${a.auto}") } }),
        SpecType("vibrate", "Getar", "Suara & layar",
            listOf(FieldDef("ms", "Durasi (ms)", FieldKind.NUMBER, "600")),
            build = { ActionSpec.Vibrate(it.l("ms", 600)) },
            read = { (it as? ActionSpec.Vibrate)?.let { a -> mapOf("ms" to "${a.durationMs}") } }),
        SpecType("alarm", "Bunyikan alarm", "Suara & layar",
            listOf(FieldDef("sec", "Durasi (detik)", FieldKind.NUMBER, "30")),
            build = { ActionSpec.PlayAlarm(it.i("sec", 30)) },
            read = { (it as? ActionSpec.PlayAlarm)?.let { a -> mapOf("sec" to "${a.durationSec}") } }),
        SpecType("stop_alarm", "Hentikan alarm", "Suara & layar",
            build = { ActionSpec.StopAlarm },
            read = { if (it == ActionSpec.StopAlarm) emptyMap() else null }),
        toggle("sync", "Auto-sync akun", "Sistem", { ActionSpec.SetAutoSync(it) }) { (it as? ActionSpec.SetAutoSync)?.enabled },
        SpecType("call_filter", "Filter panggilan", "Sistem",
            listOf(FieldDef("mode", "Mode", FieldKind.CHOICE, CALL_LABELS[1], CALL_LABELS)),
            build = { ActionSpec.SetCallFilter(it.choice("mode", CALL_LABELS, CallFilterMode.entries)) },
            read = { (it as? ActionSpec.SetCallFilter)?.let { a -> mapOf("mode" to labelOf(a.mode, CALL_LABELS, CallFilterMode.entries)) } }),
        SpecType("force_stop", "Force-stop aplikasi", "Sistem",
            listOf(FieldDef("packages", "Package (pisah koma)", hint = "com.facebook.katana")),
            build = { ActionSpec.ForceStopApps(it.s("packages").split(',').map(String::trim).filter(String::isNotEmpty).also { p -> require(p.isNotEmpty()) { "Isi minimal satu package" } }) },
            read = { (it as? ActionSpec.ForceStopApps)?.let { a -> mapOf("packages" to a.packages.joinToString(",")) } }),
        SpecType("lock", "Kunci layar", "Sistem",
            build = { ActionSpec.LockScreen },
            read = { if (it == ActionSpec.LockScreen) emptyMap() else null }),
        SpecType("launch", "Buka aplikasi", "Aplikasi",
            listOf(FieldDef("pkg", "Package", hint = "com.google.android.apps.maps")),
            build = { ActionSpec.LaunchApp(it.s("pkg")) },
            read = { (it as? ActionSpec.LaunchApp)?.let { a -> mapOf("pkg" to a.packageName) } }),
        SpecType("notify", "Tampilkan notifikasi", "Aplikasi",
            listOf(FieldDef("title", "Judul"), FieldDef("text", "Isi"), FieldDef("high", "Prioritas tinggi", FieldKind.BOOL, "false")),
            build = { ActionSpec.Notify(it.s("title"), it.s("text"), it.b("high")) },
            read = { (it as? ActionSpec.Notify)?.let { a -> mapOf("title" to a.title, "text" to a.text, "high" to "${a.highPriority}") } }),
        SpecType("clipboard", "Salin ke clipboard", "Aplikasi",
            listOf(FieldDef("text", "Teks", hint = "boleh pakai %VAR")),
            build = { ActionSpec.CopyToClipboard(it.s("text")) },
            read = { (it as? ActionSpec.CopyToClipboard)?.let { a -> mapOf("text" to a.text) } }),
        SpecType("dismiss", "Hapus notifikasi", "Aplikasi",
            listOf(FieldDef("pkg", "Package (regex)"), FieldDef("text", "Isi (regex)")),
            build = { ActionSpec.DismissNotifications(it.s("pkg"), it.s("text")) },
            read = { (it as? ActionSpec.DismissNotifications)?.let { a -> mapOf("pkg" to a.packageRegex, "text" to a.textRegex) } }),
        SpecType("http", "HTTP request", "Power",
            listOf(
                FieldDef("method", "Method", FieldKind.CHOICE, "POST", HTTP_LABELS),
                FieldDef("url", "URL", hint = "https://…"),
                FieldDef("headers", "Header", hint = "Authorization: Bearer x; X-Key: y"),
                FieldDef("body", "Body", default = """{"battery":"%BATT"}"""),
                FieldDef("var", "Simpan respons ke", default = "%HTTP_BODY"),
            ),
            build = { ActionSpec.HttpRequest(it.choice("method", HTTP_LABELS, HttpMethod.entries), it.s("url").also { u -> require(u.startsWith("http")) { "URL harus diawali http/https" } },
                pairs(it.s("headers"), ':'), it.s("body"), resultVar = it.s("var").ifEmpty { "%HTTP_BODY" }) },
            read = { (it as? ActionSpec.HttpRequest)?.let { a -> mapOf("method" to a.method.name, "url" to a.url, "headers" to a.headers.joinPairs(": "), "body" to a.body, "var" to a.resultVar) } }),
        SpecType("intent", "Kirim intent", "Power",
            listOf(
                FieldDef("action", "Action"), FieldDef("pkg", "Package"), FieldDef("cls", "Class"), FieldDef("data", "Data URI"),
                FieldDef("extras", "Extras", hint = "key=value; key2=%VAR"),
                FieldDef("target", "Target", FieldKind.CHOICE, TARGET_LABELS[0], TARGET_LABELS),
            ),
            build = { ActionSpec.SendIntent(it.s("action"), it.s("pkg"), it.s("cls"), it.s("data"), pairs(it.s("extras"), '='), it.choice("target", TARGET_LABELS, IntentTarget.entries)) },
            read = { (it as? ActionSpec.SendIntent)?.let { a -> mapOf("action" to a.action, "pkg" to a.packageName, "cls" to a.className, "data" to a.data, "extras" to a.extras.joinPairs("="), "target" to labelOf(a.target, TARGET_LABELS, IntentTarget.entries)) } }),
        SpecType("tap", "Tap layar", "Power",
            listOf(FieldDef("x", "X (px)", FieldKind.DECIMAL), FieldDef("y", "Y (px)", FieldKind.DECIMAL)),
            build = { ActionSpec.Tap(it.f("x"), it.f("y")) },
            read = { (it as? ActionSpec.Tap)?.let { a -> mapOf("x" to "${a.x}", "y" to "${a.y}") } }),
        SpecType("swipe", "Swipe layar", "Power",
            listOf(FieldDef("x1", "X1", FieldKind.DECIMAL), FieldDef("y1", "Y1", FieldKind.DECIMAL), FieldDef("x2", "X2", FieldKind.DECIMAL),
                FieldDef("y2", "Y2", FieldKind.DECIMAL), FieldDef("ms", "Durasi (ms)", FieldKind.NUMBER, "300")),
            build = { ActionSpec.Swipe(it.f("x1"), it.f("y1"), it.f("x2"), it.f("y2"), it.l("ms", 300)) },
            read = { (it as? ActionSpec.Swipe)?.let { a -> mapOf("x1" to "${a.x1}", "y1" to "${a.y1}", "x2" to "${a.x2}", "y2" to "${a.y2}", "ms" to "${a.durationMs}") } }),
        SpecType("shell", "Shell command", "Power",
            listOf(FieldDef("cmd", "Perintah"), FieldDef("priv", "Dijalankan oleh", FieldKind.CHOICE, PRIVILEGE_LABELS[1], PRIVILEGE_LABELS),
                FieldDef("var", "Simpan output ke", default = "%SHELL_OUT")),
            build = { ActionSpec.Shell(it.s("cmd").also { c -> require(c.isNotEmpty()) { "Perintah wajib diisi" } }, it.choice("priv", PRIVILEGE_LABELS, ShellPrivilege.entries), it.s("var").ifEmpty { "%SHELL_OUT" }) },
            read = { (it as? ActionSpec.Shell)?.let { a -> mapOf("cmd" to a.command, "priv" to labelOf(a.privilege, PRIVILEGE_LABELS, ShellPrivilege.entries), "var" to a.resultVar) } }),
        SpecType("set_var", "Set variabel", "Variabel",
            listOf(FieldDef("name", "Nama", hint = "%HOME_IP global · %tmp lokal"), FieldDef("value", "Nilai")),
            build = { ActionSpec.SetVariable(it.s("name"), it.s("value")) },
            read = { (it as? ActionSpec.SetVariable)?.let { a -> mapOf("name" to a.name, "value" to a.value) } }),
        SpecType("regex_replace", "Regex replace", "Variabel",
            listOf(FieldDef("src", "Sumber", default = "%LAST_NOTIF"), FieldDef("pattern", "Pola"), FieldDef("rep", "Pengganti"), FieldDef("target", "Simpan ke")),
            build = { ActionSpec.RegexReplace(it.s("src"), it.s("pattern").also(::Regex), it.s("rep"), it.s("target")) },
            read = { (it as? ActionSpec.RegexReplace)?.let { a -> mapOf("src" to a.source, "pattern" to a.pattern, "rep" to a.replacement, "target" to a.targetVar) } }),
        SpecType("regex_extract", "Regex extract", "Variabel",
            listOf(FieldDef("src", "Sumber", default = "%LAST_NOTIF"), FieldDef("pattern", "Pola"), FieldDef("group", "Grup", FieldKind.NUMBER, "0"), FieldDef("target", "Simpan ke")),
            build = { ActionSpec.RegexExtract(it.s("src"), it.s("pattern").also(::Regex), it.i("group"), it.s("target")) },
            read = { (it as? ActionSpec.RegexExtract)?.let { a -> mapOf("src" to a.source, "pattern" to a.pattern, "group" to "${a.group}", "target" to a.targetVar) } }),
    )

    private fun toggle(id: String, title: String, group: String, make: (Boolean) -> ActionSpec, get: (ActionSpec) -> Boolean?) =
        SpecType(id, title, group,
            listOf(FieldDef("state", "Status", FieldKind.CHOICE, ON_OFF[0], ON_OFF)),
            build = { make(it.choice("state", ON_OFF, ON_OFF_VALUES)) },
            read = { spec -> get(spec)?.let { mapOf("state" to labelOf(it, ON_OFF, ON_OFF_VALUES)) } })

    fun typeOf(spec: ActionSpec) = types.first { it.read(spec) != null }
    fun label(spec: ActionSpec) = typeOf(spec).label
    fun describe(spec: ActionSpec): String = describeSpec(typeOf(spec), spec)
}

private fun <T> describeSpec(type: SpecType<T>, spec: T): String {
    val values = type.read(spec).orEmpty()
        .map { (key, v) -> if (key == "percent" && v.isNotBlank()) "$v%" else v }
        .filter { it.isNotBlank() && it != "false" }
    return if (values.isEmpty()) type.label else "${type.label}: ${values.joinToString(" · ") { if (it == "true") "ya" else it }}"
}

fun ConditionNode.describe(): String = when (this) {
    is ConditionNode.Leaf -> TriggerCatalog.describe(trigger)
    is ConditionNode.All -> if (children.size == 1) children[0].describe() else children.joinToString(" AND ", "(", ")") { it.describe() }
    is ConditionNode.AnyOf -> if (children.size == 1) children[0].describe() else children.joinToString(" OR ", "(", ")") { it.describe() }
    is ConditionNode.Not -> "NOT ${child.describe()}"
}
