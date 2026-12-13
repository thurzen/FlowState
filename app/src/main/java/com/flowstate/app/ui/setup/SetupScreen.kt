package com.flowstate.app.ui.setup

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.flowstate.app.data.repo.SettingsRepository
import com.flowstate.app.permissions.FlowPermission
import com.flowstate.app.permissions.PermissionKind
import com.flowstate.app.permissions.PermissionManager
import com.flowstate.app.service.RuleEngineService
import com.flowstate.app.system.ShizukuManager
import com.flowstate.app.system.ShizukuState
import com.flowstate.app.ui.home.openShizukuStore
import android.os.Build
import android.widget.Toast
import com.flowstate.app.ui.components.FlowCard
import com.flowstate.app.ui.components.SectionLabel
import com.flowstate.app.ui.components.SettingRow
import com.flowstate.app.ui.components.StatusDot
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SetupViewModel @Inject constructor(
    val permissions: PermissionManager,
    private val shizuku: ShizukuManager,
    private val settings: SettingsRepository,
) : ViewModel() {
    private val tick = MutableStateFlow(0)

    /** Re-read on every resume and whenever Shizuku's state changes. */
    val statuses: StateFlow<Map<FlowPermission, Boolean>> = combine(tick, shizuku.state) { _, _ ->
        FlowPermission.entries.associateWith { permissions.isGranted(it) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    val dynamicColor: StateFlow<Boolean> = settings.dynamicColor.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    fun refresh() {
        shizuku.refresh()
        tick.update { it + 1 }
    }

    val shizukuState: StateFlow<ShizukuState> = shizuku.state
    fun requestShizuku() = shizuku.requestPermission()
    fun shizukuLaunchIntent() = shizuku.managerLaunchIntent()
    fun setDynamicColor(enabled: Boolean) { viewModelScope.launch { settings.setDynamicColor(enabled) } }
}

/** Order the user should grant things in: the engine's survival first, then context sources, then power features. */
private val ESSENTIAL = listOf(FlowPermission.NOTIFICATIONS, FlowPermission.BATTERY_OPTIMIZATION, FlowPermission.EXACT_ALARM)

@Composable
fun SetupScreen(contentPadding: PaddingValues, vm: SetupViewModel = hiltViewModel()) {
    val statuses by vm.statuses.collectAsStateWithLifecycle()
    val dynamicColor by vm.dynamicColor.collectAsStateWithLifecycle()
    val shizukuState by vm.shizukuState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }

    val runtimeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        vm.refresh()
        RuleEngineService.ensureRunning(context)
    }
    val settingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { vm.refresh() }

    fun grant(permission: FlowPermission) {
        when (permission.kind) {
            PermissionKind.RUNTIME -> {
                val requested = vm.permissions.runtimePermissions(permission)
                if (requested.isEmpty()) vm.refresh() else runtimeLauncher.launch(requested)
            }
            PermissionKind.SPECIAL -> vm.permissions.specialIntent(permission)?.let { intent ->
                try {
                    settingsLauncher.launch(intent)
                } catch (e: ActivityNotFoundException) {
                    // Some OEM builds remove the deep-link screens; the app details page always exists.
                    settingsLauncher.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${context.packageName}")))
                }
            }
            // Same steps as the home banner: install, then start the service, then grant.
            PermissionKind.SHIZUKU -> when (shizukuState) {
                ShizukuState.NOT_INSTALLED -> openShizukuStore(context)
                ShizukuState.NOT_RUNNING -> vm.shizukuLaunchIntent()?.let(context::startActivity) ?: openShizukuStore(context)
                else -> vm.requestShizuku()
            }
            PermissionKind.ADB -> vm.permissions.adbCommand(permission)?.let { copyToClipboard(context, it) }
        }
    }

    val granted = statuses.count { it.value }
    LazyColumn(
        Modifier.fillMaxSize().padding(contentPadding),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Text("Setup", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Text("Izin & tampilan", style = MaterialTheme.typography.headlineMedium)
            Text(
                if (statuses.isEmpty()) "Memeriksa izin..." else "$granted dari ${statuses.size} izin aktif. Tiap izin hanya membuka fitur yang disebut.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        item { SectionLabel("Agar engine tetap hidup") }
        items(ESSENTIAL, key = { it.name }) { permission ->
            PermissionCard(permission, statuses[permission] == true, vm.permissions.adbCommand(permission), shizukuState) { grant(permission) }
        }
        item { SectionLabel("Sumber konteks & kontrol sistem") }
        items(FlowPermission.entries.filterNot { it in ESSENTIAL }, key = { it.name }) { permission ->
            PermissionCard(permission, statuses[permission] == true, vm.permissions.adbCommand(permission), shizukuState) { grant(permission) }
        }

        item { SectionLabel("Tampilan") }
        item {
            FlowCard {
                SettingRow(
                    title = "Warna Material You",
                    subtitle = "Ambil warna aksen dari wallpaper (Android 12+). Latar tetap hitam AMOLED.",
                    checked = dynamicColor,
                    onChecked = vm::setDynamicColor,
                )
            }
        }
    }
}

@Composable
private fun PermissionCard(permission: FlowPermission, granted: Boolean, adbCommand: String?, shizukuState: ShizukuState, onGrant: () -> Unit) {
    FlowCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusDot(active = granted)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(permission.title, style = MaterialTheme.typography.titleSmall)
                Text(
                    if (granted) "Aktif" else "Belum diberikan",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (granted) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(permission.rationale, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (adbCommand != null && !granted) {
            Spacer(Modifier.height(8.dp))
            Text(adbCommand, style = MaterialTheme.typography.labelMedium)
        }
        if (!granted) {
            Spacer(Modifier.height(4.dp))
            when (permission.kind) {
                PermissionKind.ADB -> OutlinedButton(onClick = onGrant) { Text("Salin perintah ADB") }
                PermissionKind.SHIZUKU -> OutlinedButton(onClick = onGrant) {
                    Text(
                        when (shizukuState) {
                            ShizukuState.NOT_INSTALLED -> "Pasang Shizuku dari Play Store"
                            ShizukuState.NOT_RUNNING -> "Buka Shizuku untuk menjalankan layanan"
                            else -> "Minta izin Shizuku"
                        }
                    )
                }
                else -> TextButton(onClick = onGrant) { Text("Berikan izin ${permission.title}") }
            }
        }
    }
}

private fun copyToClipboard(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("adb", text))
    // Android 13+ shows its own clipboard confirmation; older versions get no feedback without this.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) Toast.makeText(context, "Perintah ADB disalin", Toast.LENGTH_SHORT).show()
}
