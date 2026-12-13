package com.flowstate.app.widget

import android.content.Context
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.updateAll
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Three receivers share one GlanceAppWidget so each size gets its own entry in the launcher's widget
 * picker (with its own default cell size), while the responsive layout handles later resizes.
 */
abstract class FlowStateWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = FlowStateWidget()
}

class SingleActionWidgetReceiver : FlowStateWidgetReceiver()
class QuickGridWidgetReceiver : FlowStateWidgetReceiver()
class DashboardWidgetReceiver : FlowStateWidgetReceiver()

/**
 * Re-renders every placed widget when rule state changes inside the app or engine.
 * Debounced so a burst of state changes (e.g. several rules entering at boot) costs one update.
 */
@Singleton
class WidgetSync @Inject constructor(@ApplicationContext private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var pending: Job? = null

    @Synchronized
    fun refresh() {
        pending?.cancel()
        pending = scope.launch {
            delay(DEBOUNCE_MS)
            runCatching { FlowStateWidget().updateAll(context) }
        }
    }

    private companion object { const val DEBOUNCE_MS = 250L }
}
