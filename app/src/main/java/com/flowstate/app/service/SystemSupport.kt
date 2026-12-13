package com.flowstate.app.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.flowstate.app.R
import com.flowstate.app.domain.model.CallFilterMode
import com.flowstate.app.ui.MainActivity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/** Runs `sh` or `su` commands. Root is optional and detected once. */
@Singleton
class ShellRunner @Inject constructor() {
    data class ShellResult(val exitCode: Int, val stdout: String, val stderr: String) {
        val success get() = exitCode == 0
    }

    @Volatile private var rootCache: Boolean? = null

    suspend fun isRootAvailable(): Boolean = rootCache ?: run("id", root = true, timeoutMs = 4_000).let { result ->
        (result.success && result.stdout.contains("uid=0")).also { rootCache = it }
    }

    suspend fun run(command: String, root: Boolean, timeoutMs: Long = 15_000): ShellResult = withContext(Dispatchers.IO) {
        try {
            val process = ProcessBuilder(if (root) listOf("su", "-c", command) else listOf("sh", "-c", command)).start()
            val out = async { process.inputStream.bufferedReader().readText() }
            val err = async { process.errorStream.bufferedReader().readText() }
            if (!process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly()
                return@withContext ShellResult(-1, "", "timeout")
            }
            ShellResult(process.exitValue(), out.await(), err.await())
        } catch (e: IOException) {
            ShellResult(-1, "", e.message ?: "shell tidak tersedia")
        }
    }
}

/** Read synchronously by the CallScreeningService, so it lives in SharedPreferences. */
@Singleton
class CallPolicyStore @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("call_policy", Context.MODE_PRIVATE)

    var mode: CallFilterMode
        get() = runCatching { CallFilterMode.valueOf(prefs.getString(KEY, CallFilterMode.NONE.name)!!) }
            .getOrDefault(CallFilterMode.NONE)
        set(value) = prefs.edit().putString(KEY, value.name).apply()

    private companion object { const val KEY = "mode" }
}

/** Loud, looping alarm on the alarm stream: audible even when the ringer is silent. */
@Singleton
class AlarmPlayer @Inject constructor(@ApplicationContext private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var player: MediaPlayer? = null
    private var stopJob: Job? = null

    fun play(durationSec: Int) {
        scope.launch {
            stop()
            val audio = context.getSystemService(AudioManager::class.java)
            audio.setStreamVolume(AudioManager.STREAM_ALARM, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(context, uri)
                isLooping = true
                prepare()
                start()
            }
            stopJob = launch {
                delay(durationSec.coerceIn(1, 600) * 1000L)
                stop()
            }
        }
    }

    fun stop() {
        stopJob?.cancel()
        stopJob = null
        player?.run {
            runCatching { stop() }
            release()
        }
        player = null
    }
}

@Singleton
class AlarmScheduler @Inject constructor(@ApplicationContext private val context: Context) {
    /** Wakes the engine at [atMillis], even in Doze, to re-evaluate time-based conditions. */
    fun scheduleReevaluation(atMillis: Long) {
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        val pending = PendingIntent.getBroadcast(
            context, REQUEST_CODE,
            Intent(context, AlarmReceiver::class.java).setAction(AlarmReceiver.ACTION_REEVALUATE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()) {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pending)
        } else {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pending)
        }
    }

    private companion object { const val REQUEST_CODE = 41 }
}

@Singleton
class NotificationHelper @Inject constructor(@ApplicationContext private val context: Context) {
    private val manager = NotificationManagerCompat.from(context)
    private val ids = AtomicInteger(2_000)

    fun createChannels() {
        context.getSystemService(NotificationManager::class.java).createNotificationChannels(
            listOf(
                NotificationChannel(CH_ENGINE, "Mesin aturan", NotificationManager.IMPORTANCE_MIN)
                    .apply { setShowBadge(false) },
                NotificationChannel(CH_ALERTS, "Peringatan rutinitas", NotificationManager.IMPORTANCE_HIGH)
                    .apply { enableVibration(true) },
                NotificationChannel(CH_ACTION, "Butuh tindakan", NotificationManager.IMPORTANCE_DEFAULT),
            )
        )
    }

    fun engineNotification(activeNames: List<String>): Notification =
        NotificationCompat.Builder(context, CH_ENGINE)
            .setSmallIcon(R.drawable.ic_stat_flow)
            .setContentTitle(if (activeNames.isEmpty()) "FlowState siaga" else "${activeNames.size} rutinitas aktif")
            .setContentText(if (activeNames.isEmpty()) "Memantau pemicu" else activeNames.joinToString(" · "))
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openAppIntent())
            .build()

    @SuppressLint("MissingPermission")
    fun updateEngine(activeNames: List<String>) {
        if (canPost()) manager.notify(FOREGROUND_ID, engineNotification(activeNames))
    }

    @SuppressLint("MissingPermission")
    fun notifyUser(title: String, text: String, highPriority: Boolean) {
        if (!canPost()) return
        manager.notify(
            ids.incrementAndGet(),
            NotificationCompat.Builder(context, if (highPriority) CH_ALERTS else CH_ACTION)
                .setSmallIcon(R.drawable.ic_stat_flow)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(if (highPriority) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .setContentIntent(openAppIntent())
                .build()
        )
    }

    /** Used when Android forbids a silent change: one tap opens the right settings panel. */
    @SuppressLint("MissingPermission")
    fun actionRequired(title: String, text: String, intent: Intent) {
        if (!canPost()) return
        val pending = PendingIntent.getActivity(
            context, title.hashCode(), intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        manager.notify(
            title.hashCode(),
            NotificationCompat.Builder(context, CH_ACTION)
                .setSmallIcon(R.drawable.ic_stat_flow)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .setContentIntent(pending)
                .build()
        )
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )

    private fun canPost() = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    companion object {
        const val CH_ENGINE = "engine"
        const val CH_ALERTS = "alerts"
        const val CH_ACTION = "action_required"
        const val FOREGROUND_ID = 1001
    }
}
