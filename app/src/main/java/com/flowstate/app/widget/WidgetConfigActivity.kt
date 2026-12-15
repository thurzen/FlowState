package com.flowstate.app.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.flowstate.app.data.repo.RuleRepository
import com.flowstate.app.domain.model.Rule
import com.flowstate.app.simple.isSimple
import com.flowstate.app.ui.catalog.describe
import com.flowstate.app.ui.components.SectionLabel
import com.flowstate.app.ui.components.SettingRow
import com.flowstate.app.ui.theme.FlowTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

data class WidgetConfig(val slots: List<Long>, val useDynamic: Boolean)

/**
 * Opens automatically when the widget is placed (android:configure) and again from "reconfigure".
 * The result stays RESULT_CANCELED until the user saves, so backing out removes the half-placed widget.
 */
@AndroidEntryPoint
class WidgetConfigActivity : ComponentActivity() {
    @Inject lateinit var ruleRepository: RuleRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val appWidgetId = intent?.extras?.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        setResult(RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        val providerClass = AppWidgetManager.getInstance(this).getAppWidgetInfo(appWidgetId)?.provider?.className.orEmpty()
        val slotCount = if (providerClass == SingleActionWidgetReceiver::class.java.name) 1 else 4

        // Always-dark UI: force light status/nav icons even when the system theme is light.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            FlowTheme(dynamicColor = false) {
                // null = still loading; manual routines first because they suit one-tap tiles best.
                val rules by remember {
                    ruleRepository.observeAll().map { list -> list.filterNot { it.isSimple }.sortedWith(compareByDescending<Rule> { it.isManual }.thenBy { it.name }) }
                }.collectAsStateWithLifecycle(initialValue = null)
                var initial by remember { mutableStateOf<WidgetConfig?>(null) }
                LaunchedEffect(Unit) { initial = loadConfig(appWidgetId) }

                val start = initial
                if (start == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                } else {
                    WidgetConfigScreen(
                        slotCount = slotCount,
                        rules = rules,
                        initial = start,
                        onSave = { config -> lifecycleScope.launch { save(appWidgetId, config) } },
                        onCancel = ::finish,
                    )
                }
            }
        }
    }

    private suspend fun loadConfig(appWidgetId: Int): WidgetConfig {
        val glanceId = GlanceAppWidgetManager(this).getGlanceIdBy(appWidgetId)
        val prefs = getAppWidgetState(this, PreferencesGlanceStateDefinition, glanceId)
        return WidgetConfig(
            slots = WidgetKeys.SLOTS.map { prefs[it] ?: FlowStateWidget.NO_RULE },
            useDynamic = prefs[WidgetKeys.USE_DYNAMIC] ?: false,
        )
    }

    private suspend fun save(appWidgetId: Int, config: WidgetConfig) {
        val glanceId = GlanceAppWidgetManager(this).getGlanceIdBy(appWidgetId)
        updateAppWidgetState(this, glanceId) { prefs ->
            WidgetKeys.SLOTS.forEachIndexed { index, key -> prefs[key] = config.slots.getOrElse(index) { FlowStateWidget.NO_RULE } }
            prefs[WidgetKeys.USE_DYNAMIC] = config.useDynamic
        }
        FlowStateWidget().update(this, glanceId)
        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))
        finish()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WidgetConfigScreen(
    slotCount: Int,
    rules: List<Rule>?,
    initial: WidgetConfig,
    onSave: (WidgetConfig) -> Unit,
    onCancel: () -> Unit,
) {
    val slots = remember { mutableStateListOf(*initial.slots.toTypedArray()) }
    var selectedSlot by remember { mutableIntStateOf(0) }
    var useDynamic by remember { mutableStateOf(initial.useDynamic) }
    val byId = rules.orEmpty().associateBy { it.id }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(if (slotCount == 1) "Pilih rutinitas" else "Isi 4 slot widget") },
                navigationIcon = { TextButton(onClick = onCancel) { Text("Batal") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        bottomBar = {
            Column(Modifier.navigationBarsPadding().padding(16.dp)) {
                Button(
                    onClick = { onSave(WidgetConfig(slots.toList(), useDynamic)) },
                    enabled = slots.take(slotCount).any { it > 0 },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text("Simpan widget") }
            }
        },
    ) { inner ->
        LazyColumn(
            Modifier.fillMaxSize().padding(inner),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (slotCount > 1) {
                item {
                    Text(
                        "Pilih slot, lalu ketuk rutinitas untuk mengisinya. Ketukan di widget langsung menjalankan rutinitas tanpa membuka aplikasi.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        (0 until slotCount).forEach { index ->
                            SlotChip(
                                index = index,
                                rule = byId[slots[index]],
                                selected = index == selectedSlot,
                                onSelect = { selectedSlot = index },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
                item {
                    TextButton(onClick = { slots[selectedSlot] = FlowStateWidget.NO_RULE }, enabled = slots[selectedSlot] > 0) {
                        Text("Kosongkan slot ${selectedSlot + 1}")
                    }
                }
            }

            item { SectionLabel("Rutinitas") }
            when {
                rules == null -> item {
                    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                }
                rules.isEmpty() -> item {
                    Text(
                        "Belum ada rutinitas. Buka FlowState, centang template seperti \"Buka Pagar\" atau buat rutinitas manual, lalu pasang widget lagi.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> items(rules, key = { it.id }) { rule ->
                    RuleOption(
                        rule = rule,
                        assignedSlot = slots.take(slotCount).indexOf(rule.id).takeIf { it >= 0 },
                        onPick = {
                            slots[selectedSlot] = rule.id
                            if (slotCount > 1) selectedSlot = (selectedSlot + 1) % slotCount
                        },
                    )
                }
            }

            item { SectionLabel("Tampilan") }
            item {
                SettingRow(
                    title = "Warna Material You",
                    subtitle = "Ikuti warna wallpaper. Mati: hitam AMOLED dengan aksen merah FlowState.",
                    checked = useDynamic,
                    onChecked = { useDynamic = it },
                )
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun SlotChip(index: Int, rule: Rule?, selected: Boolean, onSelect: () -> Unit, modifier: Modifier) {
    Surface(
        modifier = modifier
            .heightIn(min = 64.dp)
            .selectable(selected = selected, onClick = onSelect, role = Role.Tab)
            .semantics { contentDescription = "Slot ${index + 1}: ${rule?.name ?: "kosong"}" },
        shape = RoundedCornerShape(16.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text("${index + 1}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(rule?.name ?: "kosong", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun RuleOption(rule: Rule, assignedSlot: Int?, onPick: () -> Unit) {
    Surface(
        onClick = onPick,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, if (assignedSlot != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(14.dp).heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(rule.name, style = MaterialTheme.typography.titleSmall)
                Text(
                    if (rule.isManual) "Manual, cocok untuk satu ketuk" else rule.condition.describe(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (assignedSlot != null) {
                Spacer(Modifier.width(8.dp))
                Text("Slot ${assignedSlot + 1}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}
