package com.flowstate.app.ui.home

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.flowstate.app.data.backup.BackupFile
import com.flowstate.app.data.backup.BackupRestoreManager
import com.flowstate.app.data.backup.BackupResult
import com.flowstate.app.data.backup.ImportStrategy
import com.flowstate.app.data.db.ExecutionLogEntity
import com.flowstate.app.data.repo.LogRepository
import com.flowstate.app.data.repo.RuleRepository
import com.flowstate.app.data.repo.SettingsRepository
import com.flowstate.app.domain.model.Rule
import com.flowstate.app.domain.model.RuleMode
import com.flowstate.app.engine.RuleEngine
import com.flowstate.app.service.RuleEngineService
import com.flowstate.app.simple.isSimple
import com.flowstate.app.system.ShizukuManager
import com.flowstate.app.system.ShizukuState
import com.flowstate.app.ui.catalog.describe
import com.flowstate.app.ui.components.FlowCard
import com.flowstate.app.ui.components.Pill
import com.flowstate.app.ui.components.SectionLabel
import com.flowstate.app.ui.components.StatusDot
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

/** A backup file that passed validation, waiting for the user to pick Merge or Overwrite. */
data class PendingImport(val file: BackupFile, val currentRuleCount: Int)

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val rules: RuleRepository,
    private val settings: SettingsRepository,
    private val engine: RuleEngine,
    private val backup: BackupRestoreManager,
    private val shizuku: ShizukuManager,
    logs: LogRepository,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    val mode: StateFlow<RuleMode> = settings.mode.stateIn(viewModelScope, SharingStarted.Eagerly, RuleMode.BASIC)

    /** null = still loading from Room. */
    val visibleRules: StateFlow<List<Rule>?> = combine(rules.observeAll(), settings.mode) { list, m -> list.filter { it.mode == m && !it.isSimple } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val recentLogs: StateFlow<List<ExecutionLogEntity>> = logs.observeRecent(15)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val engineRunning: StateFlow<Boolean> = engine.running
    val shizukuState: StateFlow<ShizukuState> = shizuku.state

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()
    private val _pendingImport = MutableStateFlow<PendingImport?>(null)
    val pendingImport: StateFlow<PendingImport?> = _pendingImport.asStateFlow()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages

    fun setMode(mode: RuleMode) { viewModelScope.launch { settings.setMode(mode) } }
    fun setEnabled(rule: Rule, enabled: Boolean) { viewModelScope.launch { rules.setEnabled(rule.id, enabled) } }
    fun runNow(rule: Rule) {
        viewModelScope.launch {
            val result = engine.runManual(rule.id, source = "app")
            _messages.emit("${rule.name}: ${result.message}")
        }
    }
    fun delete(rule: Rule) { viewModelScope.launch { rules.delete(rule.id) } }
    fun startEngine() = RuleEngineService.ensureRunning(context)

    fun refreshShizuku() = shizuku.refresh()
    fun requestShizukuPermission() = shizuku.requestPermission()
    fun shizukuLaunchIntent(): Intent? = shizuku.managerLaunchIntent()

    fun backupFileName() = backup.suggestedFileName()

    fun export(uri: Uri) = runBusy {
        when (val result = backup.export(uri)) {
            is BackupResult.Ok -> _messages.emit("${result.value} aturan diekspor")
            is BackupResult.Error -> _messages.emit(result.message)
        }
    }

    fun readForImport(uri: Uri) = runBusy {
        when (val result = backup.read(uri)) {
            is BackupResult.Ok -> _pendingImport.value = PendingImport(result.value, rules.getAll().count { !it.isSimple })
            is BackupResult.Error -> _messages.emit(result.message)
        }
    }

    fun confirmImport(strategy: ImportStrategy) {
        val pending = _pendingImport.value ?: return
        _pendingImport.value = null
        runBusy {
            when (val result = backup.importBackup(pending.file, strategy)) {
                is BackupResult.Ok -> with(result.value) {
                    _messages.emit("$imported aturan diimpor, $skipped duplikat dilewati, $variables variabel")
                }
                is BackupResult.Error -> _messages.emit(result.message)
            }
        }
    }

    fun cancelImport() { _pendingImport.value = null }

    private fun runBusy(block: suspend () -> Unit) {
        viewModelScope.launch {
            _busy.value = true
            try { block() } finally { _busy.value = false }
        }
    }
}

@Composable
fun HomeScreen(
    onBack: () -> Unit,
    onCreateRule: (RuleMode) -> Unit,
    onEditRule: (Rule) -> Unit,
    onOpenTemplates: () -> Unit,
    contentPadding: PaddingValues,
    vm: HomeViewModel = hiltViewModel(),
) {
    val mode by vm.mode.collectAsStateWithLifecycle()
    val rules by vm.visibleRules.collectAsStateWithLifecycle()
    val logs by vm.recentLogs.collectAsStateWithLifecycle()
    val running by vm.engineRunning.collectAsStateWithLifecycle()
    val shizukuState by vm.shizukuState.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val pendingImport by vm.pendingImport.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refreshShizuku() }
    LaunchedEffect(Unit) { vm.messages.collect { snackbar.showSnackbar(it) } }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let(vm::export)
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(vm::readForImport)
    }

    Scaffold(
        modifier = Modifier.padding(contentPadding),
        // The outer scaffold already applied system bar insets through contentPadding.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { onCreateRule(mode) },
                icon = { Icon(Icons.Default.Add, contentDescription = null) },
                text = { Text("Buat rutinitas") },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            )
        },
    ) { inner ->
        Column(Modifier.fillMaxSize().padding(inner)) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item {
                    Header(
                        onBack = onBack,
                        running = running,
                        onStartEngine = vm::startEngine,
                        onExport = { exportLauncher.launch(vm.backupFileName()) },
                        onImport = { importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
                        busy = busy,
                    )
                }
                item {
                    ShizukuBanner(
                        state = shizukuState,
                        onGrant = vm::requestShizukuPermission,
                        onOpenShizuku = { vm.shizukuLaunchIntent()?.let(context::startActivity) },
                        onInstall = { openShizukuStore(context) },
                    )
                }
                item { ModeToggle(mode, vm::setMode) }

                when (val list = rules) {
                    null -> item {
                        Box(Modifier.fillMaxWidth().padding(vertical = 32.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.semantics { contentDescription = "Memuat rutinitas" })
                        }
                    }
                    else -> {
                        if (list.isEmpty()) item { EmptyRules(mode, onOpenTemplates) }
                        items(list, key = { it.id }) { rule ->
                            RuleCard(
                                rule = rule,
                                onClick = { onEditRule(rule) },
                                onToggle = { vm.setEnabled(rule, it) },
                                onRun = { vm.runNow(rule) },
                                onDelete = { vm.delete(rule) },
                            )
                        }
                    }
                }

                if (logs.isNotEmpty()) {
                    item { SectionLabel("Aktivitas terakhir") }
                    items(logs, key = { "log${it.id}" }) { LogRow(it) }
                }
            }
        }
    }

    pendingImport?.let { pending ->
        ImportStrategyDialog(pending, onConfirm = vm::confirmImport, onDismiss = vm::cancelImport)
    }
}

@Composable
private fun Header(onBack: () -> Unit, running: Boolean, onStartEngine: () -> Unit, onExport: () -> Unit, onImport: () -> Unit, busy: Boolean) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Kembali ke layar utama")
        }
        Column(Modifier.weight(1f)) {
            Text("Untuk ahli", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Text("Rutinitas", style = MaterialTheme.typography.headlineMedium)
        }
        if (running) {
            // Plain status, not a disabled button: the state stays readable at full contrast.
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 8.dp)) {
                StatusDot(true)
                Spacer(Modifier.width(8.dp))
                Text("Engine jalan", style = MaterialTheme.typography.labelLarge)
            }
        } else {
            TextButton(onClick = onStartEngine) {
                StatusDot(false)
                Spacer(Modifier.width(8.dp))
                Text("Nyalakan engine")
            }
        }
        Box {
            IconButton(onClick = { menuOpen = true }, enabled = !busy) {
                Icon(Icons.Default.MoreVert, contentDescription = "Backup dan restore")
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(text = { Text("Ekspor aturan ke JSON") }, onClick = { menuOpen = false; onExport() })
                DropdownMenuItem(text = { Text("Impor aturan dari JSON") }, onClick = { menuOpen = false; onImport() })
            }
        }
    }
}

@Composable
private fun ShizukuBanner(state: ShizukuState, onGrant: () -> Unit, onOpenShizuku: () -> Unit, onInstall: () -> Unit) {
    val ready = state == ShizukuState.READY
    FlowCard(highlighted = !ready) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusDot(active = ready)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    when (state) {
                        ShizukuState.READY -> "Shizuku siap"
                        ShizukuState.NO_PERMISSION -> "Shizuku menunggu izin"
                        ShizukuState.NOT_RUNNING -> "Shizuku belum berjalan"
                        ShizukuState.NOT_INSTALLED -> "Shizuku belum terpasang"
                    },
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    when (state) {
                        ShizukuState.READY -> "Data seluler, mode pesawat, GPS, Private DNS dan force-stop berjalan otomatis tanpa root."
                        ShizukuState.NO_PERMISSION -> "Izinkan FlowState memakai Shizuku agar kontrol sistem berjalan tanpa ketukan."
                        ShizukuState.NOT_RUNNING -> "Buka Shizuku dan jalankan lewat Wireless debugging. Perlu diulang setelah HP restart."
                        ShizukuState.NOT_INSTALLED -> "Tanpa Shizuku, aksi data seluler, mode pesawat dan GPS meminta satu ketukan manual."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        when (state) {
            ShizukuState.NO_PERMISSION -> TextButton(onClick = onGrant) { Text("Beri izin Shizuku") }
            ShizukuState.NOT_RUNNING -> TextButton(onClick = onOpenShizuku) { Text("Buka aplikasi Shizuku") }
            ShizukuState.NOT_INSTALLED -> TextButton(onClick = onInstall) { Text("Pasang Shizuku dari Play Store") }
            ShizukuState.READY -> Unit
        }
    }
}

internal fun openShizukuStore(context: Context) {
    val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${ShizukuManager.SHIZUKU_PACKAGE}"))
    try {
        context.startActivity(market)
    } catch (e: ActivityNotFoundException) {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=${ShizukuManager.SHIZUKU_PACKAGE}")))
    }
}

@Composable
private fun ModeToggle(mode: RuleMode, onChange: (RuleMode) -> Unit) {
    Column {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            RuleMode.entries.forEachIndexed { index, m ->
                SegmentedButton(
                    selected = mode == m,
                    onClick = { onChange(m) },
                    shape = SegmentedButtonDefaults.itemShape(index, RuleMode.entries.size),
                ) { Text(if (m == RuleMode.BASIC) "Basic" else "Advanced") }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            if (mode == RuleMode.BASIC) "Satu pemicu, lalu daftar aksi. Setelan kembali otomatis saat pemicu berakhir."
            else "Gabungan konteks AND, OR, NOT, cabang IF/ELSE, loop, variabel, HTTP, intent dan shell.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun EmptyRules(mode: RuleMode, onOpenTemplates: () -> Unit) {
    FlowCard {
        Text("Belum ada rutinitas ${if (mode == RuleMode.BASIC) "Basic" else "Advanced"}", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        Text(
            "Centang salah satu template siap pakai, atau buat sendiri dengan tombol di bawah.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = onOpenTemplates) { Text("Lihat Smart Templates") }
    }
}

@Composable
private fun RuleCard(rule: Rule, onClick: () -> Unit, onToggle: (Boolean) -> Unit, onRun: () -> Unit, onDelete: () -> Unit) {
    val active = rule.isActive && rule.enabled
    FlowCard(onClick = onClick, highlighted = active) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusDot(active)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(rule.name, style = MaterialTheme.typography.titleMedium)
                Text(
                    "IF ${rule.condition.describe()}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Switch(
                checked = rule.enabled,
                onCheckedChange = onToggle,
                modifier = Modifier.semantics { contentDescription = if (rule.enabled) "Nonaktifkan ${rule.name}" else "Aktifkan ${rule.name}" },
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            // The dot alone is color; the pill says the state in words.
            if (active) Pill("berjalan", MaterialTheme.colorScheme.primary)
            val steps = if (rule.mode == RuleMode.ADVANCED && rule.script.isNotEmpty()) rule.script.size else rule.actions.size
            Pill("$steps langkah")
            if (rule.hasExitPhase) Pill("auto-revert", MaterialTheme.colorScheme.tertiary)
            if (rule.isManual) Pill("manual")
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onRun) { Icon(Icons.Default.PlayArrow, contentDescription = "Jalankan ${rule.name}") }
            IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, contentDescription = "Hapus ${rule.name}") }
        }
    }
}

@Composable
private fun ImportStrategyDialog(pending: PendingImport, onConfirm: (ImportStrategy) -> Unit, onDismiss: () -> Unit) {
    var strategy by remember { mutableStateOf(ImportStrategy.MERGE) }
    val file = pending.file
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Impor ${file.rules.size} aturan") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Dari FlowState ${file.appVersion}, diekspor ${dateFormat.format(Date(file.exportedAtTimestamp))}. " +
                        "Berisi ${file.variables.size} variabel.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                StrategyOption(
                    selected = strategy == ImportStrategy.MERGE,
                    title = "Gabungkan",
                    detail = "Aturan yang sudah ada tetap. Aturan yang sama persis dilewati.",
                    onSelect = { strategy = ImportStrategy.MERGE },
                )
                StrategyOption(
                    selected = strategy == ImportStrategy.OVERWRITE,
                    title = "Timpa semua",
                    detail = "${pending.currentRuleCount} aturan saat ini dihapus dan setelannya dikembalikan dulu. Tidak bisa dibatalkan.",
                    onSelect = { strategy = ImportStrategy.OVERWRITE },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(strategy) }) {
                Text(if (strategy == ImportStrategy.MERGE) "Gabungkan" else "Hapus dan timpa")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Batal") } },
    )
}

@Composable
private fun StrategyOption(selected: Boolean, title: String, detail: String, onSelect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, onClick = onSelect, role = Role.RadioButton).padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(8.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
private val dateFormat = SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault())

@Composable
private fun LogRow(log: ExecutionLogEntity) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.Top) {
        Text(timeFormat.format(Date(log.timestamp)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(log.ruleName, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f, fill = false))
                Spacer(Modifier.width(6.dp))
                Pill(if (log.success) log.phase else "${log.phase} gagal", if (log.success) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
            }
            Text(log.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
