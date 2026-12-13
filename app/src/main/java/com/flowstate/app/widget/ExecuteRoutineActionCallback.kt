package com.flowstate.app.widget

import android.content.Context
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.appwidget.updateAll
import com.flowstate.app.service.RuleEngineService
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.delay

/**
 * Headless widget tap: runs inside Glance's broadcast handling, never starts an activity.
 *
 * 1. Marks the tile RUNNING and re-renders at once, so the tap has instant feedback.
 * 2. Makes sure the engine service is up (a widget tap is an allowed foreground-service start),
 *    then asks the engine to run or toggle the routine directly.
 * 3. Shows OK or ! briefly, re-renders every widget so other tiles show the new active state, then clears.
 */
class ExecuteRoutineActionCallback : ActionCallback {

    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val ruleId = parameters[RuleIdKey] ?: return
        val widget = FlowStateWidget()

        setFlash(context, glanceId, ruleId, FlashState.RUNNING)
        widget.update(context, glanceId)

        RuleEngineService.ensureRunning(context)
        val engine = EntryPointAccessors.fromApplication(context.applicationContext, WidgetEntryPoint::class.java).ruleEngine()
        val succeeded = runCatching { engine.runManual(ruleId, source = "widget").success }.getOrDefault(false)

        setFlash(context, glanceId, ruleId, if (succeeded) FlashState.DONE else FlashState.FAILED)
        widget.updateAll(context)

        delay(RESULT_VISIBLE_MS)
        updateAppWidgetState(context, glanceId) { prefs ->
            // Only clear if no newer tap replaced this flash meanwhile.
            if (prefs[WidgetKeys.FLASH_RULE] == ruleId) {
                prefs.remove(WidgetKeys.FLASH_RULE)
                prefs.remove(WidgetKeys.FLASH_STATE)
            }
        }
        widget.update(context, glanceId)
    }

    private suspend fun setFlash(context: Context, glanceId: GlanceId, ruleId: Long, state: FlashState) {
        updateAppWidgetState(context, glanceId) { prefs ->
            prefs[WidgetKeys.FLASH_RULE] = ruleId
            prefs[WidgetKeys.FLASH_STATE] = state.name
        }
    }

    companion object {
        val RuleIdKey = ActionParameters.Key<Long>("rule_id")
        private const val RESULT_VISIBLE_MS = 1_500L
    }
}
