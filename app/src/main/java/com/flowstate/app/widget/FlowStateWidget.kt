package com.flowstate.app.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.material3.ColorProviders
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontFamily
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.flowstate.app.data.repo.RuleRepository
import com.flowstate.app.domain.model.Rule
import com.flowstate.app.engine.RuleEngine
import com.flowstate.app.ui.theme.FlowDarkScheme
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/** Per-widget state, stored by Glance in a Preferences DataStore keyed by the widget id. */
object WidgetKeys {
    val SLOTS = List(4) { longPreferencesKey("slot_$it") }
    val FLASH_RULE = longPreferencesKey("flash_rule")
    val FLASH_STATE = stringPreferencesKey("flash_state")
    val USE_DYNAMIC = booleanPreferencesKey("use_dynamic")
}

/** Short-lived tap feedback drawn on the tapped tile. */
enum class FlashState { RUNNING, DONE, FAILED }

@EntryPoint
@InstallIn(SingletonComponent::class)
interface WidgetEntryPoint {
    fun ruleRepository(): RuleRepository
    fun ruleEngine(): RuleEngine
}

/** The AMOLED scheme from the app, so widgets and app read as one product when Material You is off. */
private val FlowGlanceColors = ColorProviders(light = FlowDarkScheme, dark = FlowDarkScheme)

/**
 * One GlanceAppWidget, three receivers (1x1, 2x2, 4x2). SizeMode.Responsive renders the layout that fits
 * the size the launcher actually gives, so a resized widget switches layout instead of squashing one.
 */
class FlowStateWidget : GlanceAppWidget() {

    override val sizeMode = SizeMode.Responsive(setOf(SINGLE, GRID, DASHBOARD))
    override val stateDefinition: GlanceStateDefinition<*> = PreferencesGlanceStateDefinition

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val repository = EntryPointAccessors.fromApplication(context.applicationContext, WidgetEntryPoint::class.java).ruleRepository()
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)

        provideContent {
            val prefs = currentState<Preferences>()
            val slotIds = WidgetKeys.SLOTS.map { prefs[it] ?: NO_RULE }
            val configured = slotIds.filter { it > 0 }
            // Room flows keep the widget in sync with changes made inside the app while the session is open.
            val slotRules by remember(configured) { repository.observeByIds(configured) }.collectAsState(initial = emptyList())
            val activeRules by remember { repository.observeActive() }.collectAsState(initial = emptyList())
            val flash = Flash(
                ruleId = prefs[WidgetKeys.FLASH_RULE] ?: NO_RULE,
                state = prefs[WidgetKeys.FLASH_STATE]?.let { runCatching { FlashState.valueOf(it) }.getOrNull() },
            )
            val slots = slotIds.map { slotId -> slotRules.firstOrNull { it.id == slotId } }

            if (prefs[WidgetKeys.USE_DYNAMIC] == true) {
                GlanceTheme { WidgetContent(slots, activeRules, flash, appWidgetId) }
            } else {
                GlanceTheme(colors = FlowGlanceColors) { WidgetContent(slots, activeRules, flash, appWidgetId) }
            }
        }
    }

    companion object {
        val SINGLE = DpSize(57.dp, 57.dp)
        val GRID = DpSize(120.dp, 120.dp)
        val DASHBOARD = DpSize(250.dp, 120.dp)
        const val NO_RULE = -1L
    }
}

data class Flash(val ruleId: Long, val state: FlashState?) {
    fun on(rule: Rule?) = rule != null && state != null && rule.id == ruleId
}

@Composable
private fun WidgetContent(slots: List<Rule?>, active: List<Rule>, flash: Flash, appWidgetId: Int) {
    val size = LocalSize.current
    when {
        size.width < GRID_MIN_WIDTH -> SingleButton(slots[0], flash, appWidgetId)
        size.width < DASHBOARD_MIN_WIDTH -> QuickGrid(slots, flash, appWidgetId)
        else -> Dashboard(slots, active, flash, appWidgetId)
    }
}

private val GRID_MIN_WIDTH = 110.dp
private val DASHBOARD_MIN_WIDTH = 240.dp

/* ───────────── 1x1: one big squircle ───────────── */

@Composable
private fun SingleButton(rule: Rule?, flash: Flash, appWidgetId: Int) {
    val lit = rule?.isActive == true || flash.on(rule)
    Box(
        GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .cornerRadius(28.dp)
            .background(if (lit) GlanceTheme.colors.primary else GlanceTheme.colors.surfaceVariant)
            .clickable(tapAction(rule, appWidgetId))
            .semantics { contentDescription = describe(rule, flash) },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(glyph(rule, flash), style = glyphStyle(lit, 22))
            Spacer(GlanceModifier.height(2.dp))
            Text(rule?.name ?: "Atur", style = labelStyle(lit), maxLines = 1)
        }
    }
}

/* ───────────── 2x2: four tiles ───────────── */

@Composable
private fun QuickGrid(slots: List<Rule?>, flash: Flash, appWidgetId: Int) {
    Column(
        GlanceModifier.fillMaxSize().appWidgetBackground().cornerRadius(24.dp)
            .background(GlanceTheme.colors.background).padding(6.dp),
    ) {
        Row(GlanceModifier.fillMaxWidth().defaultWeight()) {
            Tile(slots[0], flash, appWidgetId, GlanceModifier.defaultWeight().fillMaxHeight())
            Tile(slots[1], flash, appWidgetId, GlanceModifier.defaultWeight().fillMaxHeight())
        }
        Row(GlanceModifier.fillMaxWidth().defaultWeight()) {
            Tile(slots[2], flash, appWidgetId, GlanceModifier.defaultWeight().fillMaxHeight())
            Tile(slots[3], flash, appWidgetId, GlanceModifier.defaultWeight().fillMaxHeight())
        }
    }
}

/* ───────────── 4x2: running routines + four triggers ───────────── */

@Composable
private fun Dashboard(slots: List<Rule?>, active: List<Rule>, flash: Flash, appWidgetId: Int) {
    Column(
        GlanceModifier.fillMaxSize().appWidgetBackground().cornerRadius(24.dp)
            .background(GlanceTheme.colors.background).padding(12.dp),
    ) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("FlowState", style = labelStyle(false).copy(color = GlanceTheme.colors.primary))
            Spacer(GlanceModifier.defaultWeight())
            Text(if (active.isEmpty()) "siaga" else "${active.size} berjalan", style = labelStyle(false))
        }
        Spacer(GlanceModifier.height(6.dp))
        Column(GlanceModifier.fillMaxWidth().defaultWeight()) {
            if (active.isEmpty()) {
                Text("Tidak ada rutinitas yang berjalan", style = bodyStyle(muted = true), maxLines = 1)
            } else {
                active.take(2).forEach { rule ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Dot(lit = true)
                        Spacer(GlanceModifier.width(6.dp))
                        Text(rule.name, style = bodyStyle(muted = false), maxLines = 1)
                    }
                }
                if (active.size > 2) Text("+${active.size - 2} lainnya", style = bodyStyle(muted = true))
            }
        }
        Row(GlanceModifier.fillMaxWidth().height(64.dp)) {
            slots.forEach { Tile(it, flash, appWidgetId, GlanceModifier.defaultWeight().fillMaxHeight()) }
        }
    }
}

@Composable
private fun Tile(rule: Rule?, flash: Flash, appWidgetId: Int, modifier: GlanceModifier) {
    val lit = rule?.isActive == true || flash.on(rule)
    Box(modifier.padding(3.dp)) {
        Box(
            GlanceModifier
                .fillMaxSize()
                .cornerRadius(18.dp)
                .background(if (lit) GlanceTheme.colors.primary else GlanceTheme.colors.surfaceVariant)
                .clickable(tapAction(rule, appWidgetId))
                .semantics { contentDescription = describe(rule, flash) },
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(glyph(rule, flash), style = glyphStyle(lit, 18))
                Text(rule?.name ?: "Kosong", style = labelStyle(lit), maxLines = 1)
            }
        }
    }
}

@Composable
private fun Dot(lit: Boolean) {
    Box(
        GlanceModifier.size(8.dp).cornerRadius(4.dp)
            .background(if (lit) GlanceTheme.colors.primary else GlanceTheme.colors.outline),
    ) {}
}

/* ───────────── behaviour ───────────── */

/**
 * A configured tile runs its routine headlessly through [ExecuteRoutineActionCallback]: no activity, no app UI.
 * Only an empty slot opens the configuration screen, because there is nothing to run yet.
 */
@Composable
private fun tapAction(rule: Rule?, appWidgetId: Int): Action {
    if (rule != null) {
        return actionRunCallback<ExecuteRoutineActionCallback>(actionParametersOf(ExecuteRoutineActionCallback.RuleIdKey to rule.id))
    }
    val context = LocalContext.current
    val intent = Intent(context, WidgetConfigActivity::class.java)
        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        .setData(Uri.parse("flowstate://widget/$appWidgetId"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return actionStartActivity(intent)
}

/** Monogram, or tap feedback while the routine runs. */
private fun glyph(rule: Rule?, flash: Flash): String = when {
    rule == null -> "+"
    flash.on(rule) && flash.state == FlashState.RUNNING -> "..."
    flash.on(rule) && flash.state == FlashState.DONE -> "OK"
    flash.on(rule) && flash.state == FlashState.FAILED -> "!"
    else -> rule.name.trim().firstOrNull()?.uppercase() ?: "?"
}

private fun describe(rule: Rule?, flash: Flash): String = when {
    rule == null -> "Slot kosong. Ketuk untuk memilih rutinitas."
    flash.on(rule) && flash.state == FlashState.RUNNING -> "${rule.name}, sedang dijalankan"
    flash.on(rule) && flash.state == FlashState.FAILED -> "${rule.name}, gagal dijalankan"
    rule.isActive -> "${rule.name}, aktif. Ketuk untuk mematikan."
    else -> "${rule.name}. Ketuk untuk menjalankan."
}

@Composable
private fun glyphStyle(lit: Boolean, sizeSp: Int) = TextStyle(
    color = if (lit) GlanceTheme.colors.onPrimary else GlanceTheme.colors.onSurface,
    fontSize = sizeSp.sp,
    fontWeight = FontWeight.Bold,
    fontFamily = FontFamily.Monospace,
)

@Composable
private fun labelStyle(lit: Boolean) = TextStyle(
    color = if (lit) GlanceTheme.colors.onPrimary else GlanceTheme.colors.onSurfaceVariant,
    fontSize = 11.sp,
    fontWeight = FontWeight.Medium,
    fontFamily = FontFamily.Monospace,
)

@Composable
private fun bodyStyle(muted: Boolean) = TextStyle(
    color = if (muted) GlanceTheme.colors.onSurfaceVariant else GlanceTheme.colors.onSurface,
    fontSize = 13.sp,
)

