package com.flowstate.app.engine

import com.flowstate.app.data.db.VariableDao
import com.flowstate.app.data.db.VariableEntity
import com.flowstate.app.system.ShizukuManager
import kotlinx.coroutines.flow.Flow
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** Locals live for one execution only. */
class RunScope(val locals: MutableMap<String, String> = mutableMapOf())

/**
 * Tasker-style variables:
 *  - built-ins (%BATT, %WIFI, %TIME, %LAST_NOTIF, …) are computed from the live device state;
 *  - names with an upper-case letter (%HOME_IP) are global and persisted in Room;
 *  - all-lower-case names (%i, %otp) are local to the running task.
 */
@Singleton
class VariableStore @Inject constructor(
    private val dao: VariableDao,
    private val stateRepo: DeviceStateRepository,
    private val shizuku: ShizukuManager,
) {
    private val globals = ConcurrentHashMap<String, String>()
    @Volatile private var loaded = false

    suspend fun preload() {
        if (loaded) return
        dao.getAll().forEach { globals[it.name] = it.value }
        loaded = true
    }

    fun observeGlobals(): Flow<List<VariableEntity>> = dao.observeAll()

    fun get(name: String, scope: RunScope?): String? {
        val key = normalize(name)
        builtin(key)?.let { return it }
        return if (isLocal(key)) scope?.locals?.get(key) else globals[key]
    }

    suspend fun set(name: String, value: String, scope: RunScope?) {
        val key = normalize(name)
        if (key in READ_ONLY) return
        if (isLocal(key)) {
            scope?.locals?.put(key, value)
        } else {
            globals[key] = value
            dao.upsert(VariableEntity(key, value))
        }
    }

    /** Replaces every %VAR token with its value; unknown tokens are left untouched. */
    fun interpolate(text: String, scope: RunScope?): String =
        if ('%' !in text) text else TOKEN.replace(text) { m -> get(m.value, scope) ?: m.value }

    private fun isLocal(key: String) = key.drop(1).none { it.isUpperCase() }
    private fun normalize(name: String) = if (name.startsWith("%")) name else "%$name"

    private fun builtin(key: String): String? {
        val s = stateRepo.state.value
        return when (key) {
            "%BATT" -> s.batteryLevel.toString()
            "%CHARGING" -> s.charging.toString()
            "%WIFI" -> s.wifiSsid ?: "off"
            "%BT" -> s.connectedBt.values.joinToString(",")
            "%TIME" -> LocalDateTime.now().format(TIME_FMT)
            "%DATE" -> LocalDateTime.now().format(DATE_FMT)
            "%SCREEN" -> if (s.screenOn) "on" else "off"
            "%LOCKED" -> (s.lockedSince != null).toString()
            "%FG_APP" -> s.foregroundPackage.orEmpty()
            "%LOC" -> if (s.latitude != null && s.longitude != null) "${s.latitude},${s.longitude}" else ""
            "%LAST_NOTIF", "%NOTIF_TEXT" -> stateRepo.lastNotification.value?.text.orEmpty()
            "%SHIZUKU_READY" -> shizuku.isReady.toString()
            "%LAST_NOTIF_TITLE" -> stateRepo.lastNotification.value?.title.orEmpty()
            "%LAST_NOTIF_APP" -> stateRepo.lastNotification.value?.packageName.orEmpty()
            else -> null
        }
    }

    companion object {
        val TOKEN = Regex("%[A-Za-z_][A-Za-z0-9_]*")
        val BUILTINS = listOf("%BATT", "%CHARGING", "%WIFI", "%BT", "%TIME", "%DATE", "%SCREEN", "%LOCKED",
            "%FG_APP", "%LOC", "%LAST_NOTIF", "%NOTIF_TEXT", "%SHIZUKU_READY", "%LAST_NOTIF_TITLE", "%LAST_NOTIF_APP", "%HTTP_CODE", "%HTTP_BODY", "%SHELL_OUT")
        private val READ_ONLY = BUILTINS.toSet() - setOf("%HTTP_CODE", "%HTTP_BODY", "%SHELL_OUT")
        private val TIME_FMT = DateTimeFormatter.ofPattern("HH.mm")
        private val DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    }
}
