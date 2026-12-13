package com.flowstate.app.system

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import com.flowstate.app.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

enum class ShizukuState {
    /** The Shizuku manager app is not installed. */
    NOT_INSTALLED,
    /** Installed, but its service is not running (needs Wireless debugging start or root after each reboot). */
    NOT_RUNNING,
    /** Running, FlowState has not been granted access yet. */
    NO_PERMISSION,
    /** Running and granted: privileged shell available. */
    READY,
}

data class PrivilegedResult(val exitCode: Int, val stdout: String, val stderr: String) {
    val success get() = exitCode == 0
}

/**
 * Rootless system control through Shizuku.
 *
 * Shell commands run inside a Shizuku "user service" ([ShellUserService]) that lives in Shizuku's
 * process with the adb shell uid (or root when Shizuku was started with root). That uid may run
 * `svc data`, `cmd connectivity airplane-mode`, `settings put secure …` and `am force-stop`.
 */
@Singleton
class ShizukuManager @Inject constructor(@ApplicationContext private val context: Context) {

    private val _state = MutableStateFlow(ShizukuState.NOT_RUNNING)
    val state: StateFlow<ShizukuState> = _state.asStateFlow()
    val isReady: Boolean get() = _state.value == ShizukuState.READY

    @Volatile private var shellService: IShellService? = null
    @Volatile private var serviceReady = CompletableDeferred<IShellService>()
    private var started = false

    private val userServiceArgs = Shizuku.UserServiceArgs(ComponentName(context.packageName, ShellUserService::class.java.name))
        .daemon(false)
        .processNameSuffix("shell")
        .debuggable(BuildConfig.DEBUG)
        .version(BuildConfig.VERSION_CODE)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val service = binder?.takeIf { it.pingBinder() }?.let { IShellService.Stub.asInterface(it) } ?: return
            shellService = service
            serviceReady.complete(service)
        }

        override fun onServiceDisconnected(name: ComponentName?) = resetService()
    }

    private val binderReceived = Shizuku.OnBinderReceivedListener { refresh() }
    private val binderDead = Shizuku.OnBinderDeadListener {
        resetService()
        refresh()
    }
    private val permissionResult = Shizuku.OnRequestPermissionResultListener { code, _ ->
        if (code == REQUEST_CODE) refresh()
    }

    /** Called once from Application.onCreate. Sticky listener fires immediately if the binder is already there. */
    fun start() {
        if (started) return
        started = true
        Shizuku.addBinderReceivedListenerSticky(binderReceived)
        Shizuku.addBinderDeadListener(binderDead)
        Shizuku.addRequestPermissionResultListener(permissionResult)
        refresh()
    }

    fun refresh() {
        _state.value = when {
            !isManagerInstalled() -> ShizukuState.NOT_INSTALLED
            !pingSafely() -> ShizukuState.NOT_RUNNING
            Shizuku.isPreV11() -> ShizukuState.NOT_RUNNING
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> ShizukuState.NO_PERMISSION
            else -> ShizukuState.READY
        }
        if (_state.value == ShizukuState.READY && shellService == null) bindShellService()
    }

    /** Shows Shizuku's own permission dialog. The result arrives through [permissionResult]. */
    fun requestPermission() {
        if (!pingSafely()) return refresh()
        if (Shizuku.shouldShowRequestPermissionRationale()) {
            // The user chose "deny and don't ask again": only Shizuku's app can revert that.
            _state.value = ShizukuState.NO_PERMISSION
            return
        }
        Shizuku.requestPermission(REQUEST_CODE)
    }

    /** Intent that opens the Shizuku app so the user can start its service. */
    fun managerLaunchIntent() = context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)

    /* ───────────── Privileged system actions ───────────── */

    suspend fun setMobileData(enabled: Boolean) = exec("svc data ${if (enabled) "enable" else "disable"}")

    suspend fun setAirplaneMode(enabled: Boolean) = exec("cmd connectivity airplane-mode ${if (enabled) "enable" else "disable"}")

    /** `cmd location` is the supported path on Android 10+; `location_mode` is the legacy fallback. */
    suspend fun setLocation(enabled: Boolean) = exec(
        "cmd location set-location-enabled $enabled || settings put secure location_mode ${if (enabled) 3 else 0}"
    )

    suspend fun setPrivateDns(mode: String, hostname: String?): PrivilegedResult {
        val command = buildString {
            append("settings put global private_dns_mode ").append(shellQuote(mode))
            if (!hostname.isNullOrBlank()) append(" && settings put global private_dns_specifier ").append(shellQuote(hostname))
        }
        return exec(command)
    }

    suspend fun setWifi(enabled: Boolean) = exec("svc wifi ${if (enabled) "enable" else "disable"}")

    suspend fun setBluetooth(enabled: Boolean) = exec("svc bluetooth ${if (enabled) "enable" else "disable"}")

    suspend fun forceStop(packageName: String): PrivilegedResult {
        require(PACKAGE_PATTERN.matches(packageName)) { "Nama package tidak valid: $packageName" }
        return exec("am force-stop $packageName")
    }

    /** Advanced Mode: any adb-shell command the user wrote. */
    suspend fun runCustom(command: String) = exec(command)

    /* ───────────── Execution ───────────── */

    suspend fun exec(command: String, timeoutMs: Long = 15_000): PrivilegedResult {
        if (!isReady) return PrivilegedResult(-1, "", "Shizuku belum siap (${_state.value})")
        val service = shellService ?: withTimeoutOrNull(BIND_TIMEOUT_MS) {
            bindShellService()
            serviceReady.await()
        } ?: return PrivilegedResult(-1, "", "Layanan shell Shizuku tidak terhubung")

        return withContext(Dispatchers.IO) {
            withTimeoutOrNull(timeoutMs) {
                runCatching { service.execute(command).toResult() }
                    .getOrElse { error ->
                        resetService()
                        PrivilegedResult(-1, "", error.message ?: "Shizuku remote error")
                    }
            } ?: PrivilegedResult(-1, "", "timeout")
        }
    }

    private fun bindShellService() {
        runCatching { Shizuku.bindUserService(userServiceArgs, connection) }
            .onFailure { Log.w(TAG, "bindUserService failed", it) }
    }

    private fun resetService() {
        shellService = null
        if (serviceReady.isCompleted) serviceReady = CompletableDeferred()
    }

    private fun pingSafely(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    private fun isManagerInstalled(): Boolean = runCatching {
        context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
        true
    }.getOrDefault(false)

    private fun Bundle.toResult() = PrivilegedResult(
        exitCode = getInt(ShellUserService.KEY_EXIT, -1),
        stdout = getString(ShellUserService.KEY_STDOUT).orEmpty(),
        stderr = getString(ShellUserService.KEY_STDERR).orEmpty(),
    )

    private fun shellQuote(value: String) = "'" + value.replace("'", "'\\''") + "'"

    companion object {
        private const val TAG = "ShizukuManager"
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        private const val REQUEST_CODE = 7301
        private const val BIND_TIMEOUT_MS = 5_000L
        private val PACKAGE_PATTERN = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
    }
}

/**
 * Runs inside Shizuku's process (shell/root uid), not inside FlowState.
 * Must keep a public no-arg constructor: Shizuku instantiates it by reflection.
 */
class ShellUserService() : IShellService.Stub() {

    override fun destroy() {
        System.exit(0)
    }

    override fun execute(command: String): Bundle {
        val result = Bundle()
        try {
            val process = ProcessBuilder("sh", "-c", command).start()
            var stdout = ""
            var stderr = ""
            val outThread = Thread { stdout = process.inputStream.bufferedReader().readText() }.apply { start() }
            val errThread = Thread { stderr = process.errorStream.bufferedReader().readText() }.apply { start() }
            val finished = process.waitFor(30, TimeUnit.SECONDS)
            if (!finished) process.destroyForcibly()
            outThread.join(1_000)
            errThread.join(1_000)
            result.putInt(KEY_EXIT, if (finished) process.exitValue() else -1)
            result.putString(KEY_STDOUT, stdout)
            result.putString(KEY_STDERR, if (finished) stderr else "timeout")
        } catch (e: IOException) {
            result.putInt(KEY_EXIT, -1)
            result.putString(KEY_STDERR, e.message ?: "sh tidak tersedia")
        }
        return result
    }

    companion object {
        const val KEY_EXIT = "exitCode"
        const val KEY_STDOUT = "stdout"
        const val KEY_STDERR = "stderr"
    }
}
