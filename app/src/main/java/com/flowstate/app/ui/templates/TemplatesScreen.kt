package com.flowstate.app.ui.templates

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.flowstate.app.permissions.FlowPermission
import com.flowstate.app.permissions.PermissionManager
import com.flowstate.app.service.RuleEngineService
import com.flowstate.app.templates.SmartTemplate
import com.flowstate.app.templates.SmartTemplatesRepository
import com.flowstate.app.ui.components.FlowCard
import com.flowstate.app.ui.components.Pill
import com.flowstate.app.ui.components.SectionLabel
import com.flowstate.app.ui.components.StatusDot
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class TemplatesViewModel @Inject constructor(
    private val repository: SmartTemplatesRepository,
    private val permissions: PermissionManager,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    val templates = repository.templates
    val installed: StateFlow<Set<String>> = repository.observeInstalled()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    private val permissionTick = MutableStateFlow(0)
    val missing: StateFlow<Map<String, Set<FlowPermission>>> = permissionTick
        .map { templates.associate { it.id to permissions.missing(it.permissions) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    fun refreshPermissions() = permissionTick.update { it + 1 }

    fun enable(template: SmartTemplate, values: Map<String, String>) = viewModelScope.launch {
        repository.install(template.id, values)
        RuleEngineService.ensureRunning(context)
    }

    fun disable(template: SmartTemplate) = viewModelScope.launch { repository.uninstall(template.id) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TemplatesScreen(onFixPermissions: () -> Unit, contentPadding: PaddingValues, vm: TemplatesViewModel = hiltViewModel()) {
    val installed by vm.installed.collectAsStateWithLifecycle()
    val missing by vm.missing.collectAsStateWithLifecycle()
    var configuring by remember { mutableStateOf<SmartTemplate?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refreshPermissions() }

    LazyColumn(
        Modifier.fillMaxSize().padding(contentPadding),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Text("Katalog", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Text("Smart Templates", style = MaterialTheme.typography.headlineMedium)
            Text("Centang untuk langsung mengaktifkan. Hapus centang untuk mematikan dan mengembalikan setelan.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        vm.templates.groupBy { it.category }.forEach { (category, list) ->
            item(key = category.name) { SectionLabel(category.title) }
            items(list, key = { it.id }) { template ->
                TemplateCard(
                    template = template,
                    installed = template.id in installed,
                    missing = missing[template.id].orEmpty(),
                    onCheckedChange = { checked ->
                        when {
                            !checked -> vm.disable(template)
                            template.params.isNotEmpty() -> configuring = template
                            else -> vm.enable(template, emptyMap())
                        }
                    },
                    onConfigure = { configuring = template },
                    onFixPermissions = onFixPermissions,
                )
            }
        }
    }

    configuring?.let { template ->
        ParamsDialog(template, onDismiss = { configuring = null }) { values ->
            vm.enable(template, values)
            configuring = null
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TemplateCard(
    template: SmartTemplate,
    installed: Boolean,
    missing: Set<FlowPermission>,
    onCheckedChange: (Boolean) -> Unit,
    onConfigure: () -> Unit,
    onFixPermissions: () -> Unit,
) {
    FlowCard(highlighted = installed) {
        Row(verticalAlignment = Alignment.Top) {
            Checkbox(checked = installed, onCheckedChange = onCheckedChange)
            Spacer(Modifier.width(4.dp))
            Column(Modifier.weight(1f).padding(top = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(template.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f, fill = false))
                    Spacer(Modifier.width(8.dp))
                    // Tells the user up front whether this needs the Shizuku setup.
                    if (template.requiresShizuku) Pill("Butuh Shizuku", MaterialTheme.colorScheme.primary) else Pill("Standard")
                }
                Spacer(Modifier.height(4.dp))
                Text(template.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                Text("Manfaat: ${template.benefit}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                if (template.note.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text("Catatan: ${template.note}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    if (missing.isEmpty()) "Semua izin sudah diberikan" else "${missing.size} izin belum diberikan",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (missing.isEmpty()) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurface,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    template.permissions.forEach { permission ->
                        val isMissing = permission in missing
                        AssistChip(
                            onClick = onFixPermissions,
                            label = { Text(if (isMissing) "${permission.title}: belum" else permission.title, style = MaterialTheme.typography.labelSmall) },
                            // Red marks a granted permission, the same "on" meaning the dot has everywhere else.
                            leadingIcon = { StatusDot(active = !isMissing) },
                            colors = AssistChipDefaults.assistChipColors(
                                labelColor = if (isMissing) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                        )
                    }
                }
                if (installed && template.params.isNotEmpty()) {
                    TextButton(onClick = onConfigure, contentPadding = PaddingValues(0.dp)) { Text("Atur parameter") }
                }
            }
        }
    }
}

@Composable
private fun ParamsDialog(template: SmartTemplate, onDismiss: () -> Unit, onConfirm: (Map<String, String>) -> Unit) {
    val values = remember { mutableStateMapOf<String, String>().apply { template.params.forEach { put(it.key, it.default) } } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(template.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                template.params.forEach { param ->
                    OutlinedTextField(
                        value = values[param.key].orEmpty(),
                        onValueChange = { values[param.key] = it },
                        label = { Text(param.label) },
                        supportingText = if (param.hint.isNotEmpty()) ({ Text(param.hint) }) else null,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(values.toMap()) }) { Text("Aktifkan") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Batal") } },
    )
}
