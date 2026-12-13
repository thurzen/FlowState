package com.flowstate.app

import android.app.Application
import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.flowstate.app.service.NotificationHelper
import com.flowstate.app.service.RuleEngineService
import com.flowstate.app.system.ShizukuManager
import dagger.hilt.android.HiltAndroidApp
import java.util.concurrent.TimeUnit
import javax.inject.Inject

@HiltAndroidApp
class FlowStateApp : Application() {
    @Inject lateinit var notifier: NotificationHelper
    @Inject lateinit var shizuku: ShizukuManager

    override fun onCreate() {
        super.onCreate()
        notifier.createChannels()
        shizuku.start()
        EngineWatchdogWorker.schedule(this)
    }
}

/**
 * Safety net: if an aggressive OEM killed the foreground service, bring it back every 15 minutes.
 * Starting an FGS from here is allowed once the app is exempt from battery optimization.
 */
class EngineWatchdogWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (!RuleEngineService.isRunning) RuleEngineService.ensureRunning(applicationContext)
        return Result.success()
    }

    companion object {
        fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                "flowstate-engine-watchdog",
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<EngineWatchdogWorker>(15, TimeUnit.MINUTES).build(),
            )
        }
    }
}
