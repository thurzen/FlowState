package com.flowstate.app.ui.builder

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.activity.compose.BackHandler
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flowstate.app.domain.model.ActionSpec
import com.flowstate.app.domain.model.Block
import com.flowstate.app.domain.model.Branch
import com.flowstate.app.domain.model.CompareOp
import com.flowstate.app.domain.model.ConditionNode
import com.flowstate.app.domain.model.Predicate
import com.flowstate.app.domain.model.RuleMode
import com.flowstate.app.engine.VariableStore
import com.flowstate.app.ui.catalog.ActionCatalog
import com.flowstate.app.ui.catalog.TriggerCatalog
import com.flowstate.app.ui.components.SectionLabel
import com.flowstate.app.ui.components.SettingRow
import com.flowstate.app.ui.components.SpecDialog

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RuleBuilderScreen(onBack: () -> Unit, vm: RuleBuilderViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val loaded by vm.loaded.collectAsStateWithLifecycle()
    val dirty = loaded && vm.hasUnsavedChanges(state)
    var confirmDiscard by remember { mutableStateOf(false) }
    val leave = { if (dirty) confirmDiscard = true else onBack() }
    // System back and the arrow share one path, so neither drops edits silently.
    BackHandler(enabled = dirty) { confirmDiscard = true }
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Buang perubahan?") },
            text = { Text("Perubahan pada rutinitas ini belum disimpan dan akan hilang.") },
            confirmButton = { TextButton(onClick = { confirmDiscard = false; onBack() }) { Text("Buang") } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Lanjut mengedit") } },
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(if (vm.isEditing) "Edit rutinitas" else "Rutinitas baru") },
                navigationIcon = { IconButton(onClick = leave) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Kembali") } },
                actions = { Button(onClick = { vm.save(onBack) }, modifier = Modifier.padding(end = 12.dp)) { Text("Simpan") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { inner ->
        if (vm.isEditing && !loaded) {
            Box(Modifier.fillMaxSize().padding(inner), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.semantics { contentDescription = "Memuat rutinitas" })
            }
            return@Scaffold
        }
        Column(
            Modifier
                .fillMaxSize()
                .padding(inner)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            OutlinedTextField(
                value = state.name,
                onValueChange = { v -> vm.update { it.copy(name = v) } },
                label = { Text("Nama rutinitas") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                RuleMode.entries.forEachIndexed { index, mode ->
                    SegmentedButton(
                        selected = state.mode == mode,
                        onClick = { vm.update { it.switchMode(mode) } },
                        shape = SegmentedButtonDefaults.itemShape(index, RuleMode.entries.size),
                    ) { Text(if (mode == RuleMode.BASIC) "Basic" else "Advanced") }
                }
            }

            if (state.mode == RuleMode.BASIC) BasicBuilder(state, vm::update) else AdvancedBuilder(state, vm::update)

            state.error?.let {
                Spacer(Modifier.height(12.dp))
                Text(it, color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.height(48.dp))
        }
    }
}

/* ═════════════════════ BASIC: IF [1 trigger] → THEN [actions] ═════════════════════ */

@Composable
private fun BasicBuilder(state: BuilderState, update: ((BuilderState) -> BuilderState) -> Unit) {
    var pickTrigger by remember { mutableStateOf(false) }

    SectionLabel("IF: pemicu")
    val trigger = state.trigger
    if (trigger == null) {
        OutlinedButton(onClick = { pickTrigger = true }, modifier = Modifier.fillMaxWidth()) { Text("Pilih pemicu") }
    } else {
        NodeRow(label = "IF", text = TriggerCatalog.describe(trigger), accent = MaterialTheme.colorScheme.primary,
            onEdit = { pickTrigger = true }, onDelete = { update { it.copy(trigger = null) } })
    }

    SectionLabel("THEN: aksi berurutan")
    ActionListEditor(state.actions, onChange = { list -> update { it.copy(actions = list) } })

    SectionLabel("Saat pemicu berakhir")
    SettingRow(
        title = "Auto-Revert",
        subtitle = "Kembalikan setelan sistem (Wi-Fi, volume, dering, kecerahan, DND) ke kondisi sebelum rutinitas berjalan.",
        checked = state.autoRevert,
        onChecked = { v -> update { it.copy(autoRevert = v) } },
    )

    if (pickTrigger) {
        SpecDialog(
            title = "Pilih pemicu",
            types = TriggerCatalog.types,
            editing = state.trigger,
            typeOf = TriggerCatalog::typeOf,
            onResult = { t -> update { it.copy(trigger = t) }; pickTrigger = false },
            onDismiss = { pickTrigger = false },
        )
    }
}

/* ═════════════════════ ADVANCED: contexts + script ═════════════════════ */

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdvancedBuilder(state: BuilderState, update: ((BuilderState) -> BuilderState) -> Unit) {
    SectionLabel("Context: kombinasi pemicu")
    ConditionEditor(
        node = state.condition,
        onChange = { node -> update { it.copy(condition = node) } },
        onDelete = null,
    )

    SectionLabel("Task: alur aksi")
    BlockListEditor(state.script, onChange = { blocks -> update { it.copy(script = blocks) } })

    SectionLabel("Exit: saat konteks berakhir")
    SettingRow(
        title = "Auto-Revert snapshot",
        subtitle = "Kembalikan otomatis semua setelan yang diubah. Matikan untuk menulis aksi keluar sendiri.",
        checked = state.autoRevert,
        onChecked = { v -> update { it.copy(autoRevert = v) } },
    )
    if (!state.autoRevert) {
        ActionListEditor(state.exitActions, onChange = { list -> update { it.copy(exitActions = list) } })
    }

    SectionLabel("Event cooldown")
    OutlinedTextField(
        value = state.cooldownSeconds,
        onValueChange = { v -> update { it.copy(cooldownSeconds = v.filter(Char::isDigit)) } },
        label = { Text("Detik minimal antar eksekusi") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )

    SectionLabel("Variabel bawaan")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        VariableStore.BUILTINS.forEach { name ->
            AssistChip(onClick = {}, label = { Text(name, style = MaterialTheme.typography.labelSmall) })
        }
    }
    Text(
        "Nama dengan huruf besar (%HOME_IP) = global & tersimpan. Huruf kecil semua (%i) = lokal per eksekusi.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/* ─────────── Condition tree editor (AND / OR / NOT) ─────────── */

@Composable
private fun ConditionEditor(node: ConditionNode, onChange: (ConditionNode) -> Unit, onDelete: (() -> Unit)?) {
    var editingLeaf by remember { mutableStateOf(false) }
    var addingLeaf by remember { mutableStateOf(false) }

    when (node) {
        is ConditionNode.Leaf -> {
            NodeRow(
                label = "CTX",
                text = TriggerCatalog.describe(node.trigger),
                accent = if (node.trigger.isEvent) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                onEdit = { editingLeaf = true },
                onDelete = onDelete,
                extra = { TextButton(onClick = { onChange(ConditionNode.Not(node)) }) { Text("NOT") } },
            )
            if (editingLeaf) {
                SpecDialog(
                    title = "Ubah konteks", types = TriggerCatalog.types, editing = node.trigger, typeOf = TriggerCatalog::typeOf,
                    onResult = { onChange(ConditionNode.Leaf(it)); editingLeaf = false },
                    onDismiss = { editingLeaf = false },
                )
            }
        }

        is ConditionNode.Not -> GroupFrame(header = {
            FilterChip(selected = true, onClick = { onChange(node.child) }, label = { Text("Hapus NOT") })
            Spacer(Modifier.weight(1f))
            onDelete?.let { IconButton(onClick = it) { Icon(Icons.Default.Close, contentDescription = "Hapus") } }
        }) {
            ConditionEditor(node.child, onChange = { onChange(ConditionNode.Not(it)) }, onDelete = onDelete)
        }

        is ConditionNode.All, is ConditionNode.AnyOf -> {
            val children = if (node is ConditionNode.All) node.children else (node as ConditionNode.AnyOf).children
            val isAnd = node is ConditionNode.All
            fun rebuild(list: List<ConditionNode>): ConditionNode = if (isAnd) ConditionNode.All(list) else ConditionNode.AnyOf(list)

            GroupFrame(header = {
                FilterChip(selected = isAnd, onClick = { onChange(ConditionNode.All(children)) }, label = { Text("AND") })
                Spacer(Modifier.width(6.dp))
                FilterChip(selected = !isAnd, onClick = { onChange(ConditionNode.AnyOf(children)) }, label = { Text("OR") })
                Spacer(Modifier.weight(1f))
                if (onDelete != null) {
                    TextButton(onClick = { onChange(ConditionNode.Not(node)) }) { Text("NOT") }
                    IconButton(onClick = onDelete) { Icon(Icons.Default.Close, contentDescription = "Hapus grup") }
                }
            }) {
                children.forEachIndexed { index, child ->
                    ConditionEditor(
                        node = child,
                        onChange = { updated -> onChange(rebuild(children.toMutableList().also { it[index] = updated })) },
                        onDelete = { onChange(rebuild(children.toMutableList().also { it.removeAt(index) })) },
                    )
                    Spacer(Modifier.height(6.dp))
                }
                Row {
                    TextButton(onClick = { addingLeaf = true }) { Text("+ Konteks") }
                    TextButton(onClick = { onChange(rebuild(children + ConditionNode.AnyOf(emptyList()))) }) { Text("+ Grup") }
                }
            }
            if (addingLeaf) {
                SpecDialog(
                    title = "Tambah konteks", types = TriggerCatalog.types, typeOf = TriggerCatalog::typeOf,
                    onResult = { onChange(rebuild(children + ConditionNode.Leaf(it))); addingLeaf = false },
                    onDismiss = { addingLeaf = false },
                )
            }
        }
    }
}

/* ─────────── Script editor (IF / ELSE IF / ELSE, FOR, FOREACH, WHILE, WAIT, STOP) ─────────── */

@Composable
private fun BlockListEditor(blocks: List<Block>, onChange: (List<Block>) -> Unit) {
    var menuOpen by remember { mutableStateOf(false) }
    var addingAction by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        blocks.forEachIndexed { index, block ->
            BlockEditor(
                block = block,
                onChange = { updated -> onChange(blocks.toMutableList().also { it[index] = updated }) },
                onDelete = { onChange(blocks.toMutableList().also { it.removeAt(index) }) },
                onMove = { delta -> onChange(blocks.move(index, delta)) },
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { menuOpen = true }) { Icon(Icons.Default.Add, null, Modifier.size(18.dp)); Text(" Tambah blok") }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(text = { Text("Aksi") }, onClick = { menuOpen = false; addingAction = true })
                DropdownMenuItem(text = { Text("IF / ELSE") }, onClick = {
                    menuOpen = false
                    onChange(blocks + Block.If(listOf(Branch(Predicate.Compare("%BATT", CompareOp.LT, "20"), emptyList()))))
                })
                DropdownMenuItem(text = { Text("FOR (angka)") }, onClick = {
                    menuOpen = false; onChange(blocks + Block.For("%i", "1", "3", 1, emptyList()))
                })
                DropdownMenuItem(text = { Text("FOR EACH (daftar)") }, onClick = {
                    menuOpen = false; onChange(blocks + Block.ForEach("%item", "a,b,c", ",", emptyList()))
                })
                DropdownMenuItem(text = { Text("WHILE") }, onClick = {
                    menuOpen = false; onChange(blocks + Block.While(Predicate.Compare("%count", CompareOp.LT, "5"), emptyList(), 100))
                })
                DropdownMenuItem(text = { Text("WAIT") }, onClick = { menuOpen = false; onChange(blocks + Block.Wait(1_000)) })
                DropdownMenuItem(text = { Text("STOP") }, onClick = { menuOpen = false; onChange(blocks + Block.Stop) })
            }
        }
    }
    if (addingAction) {
        SpecDialog(
            title = "Tambah aksi", types = ActionCatalog.types, typeOf = ActionCatalog::typeOf,
            onResult = { onChange(blocks + Block.Run(it)); addingAction = false },
            onDismiss = { addingAction = false },
        )
    }
}

@Composable
private fun BlockEditor(block: Block, onChange: (Block) -> Unit, onDelete: () -> Unit, onMove: (Int) -> Unit) {
    var editingAction by remember { mutableStateOf(false) }
    val reorder: @Composable () -> Unit = {
        IconButton(onClick = { onMove(-1) }) { Icon(Icons.Default.KeyboardArrowUp, "Naik") }
        IconButton(onClick = { onMove(1) }) { Icon(Icons.Default.KeyboardArrowDown, "Turun") }
        IconButton(onClick = onDelete) { Icon(Icons.Default.Close, "Hapus") }
    }

    when (block) {
        is Block.Run -> {
            NodeRow("DO", ActionCatalog.describe(block.action), MaterialTheme.colorScheme.secondary,
                onEdit = { editingAction = true }, onDelete = null, extra = reorder)
            if (editingAction) {
                SpecDialog(
                    title = "Ubah aksi", types = ActionCatalog.types, editing = block.action, typeOf = ActionCatalog::typeOf,
                    onResult = { onChange(Block.Run(it)); editingAction = false },
                    onDismiss = { editingAction = false },
                )
            }
        }

        is Block.If -> GroupFrame(header = { Keyword("IF"); Spacer(Modifier.weight(1f)); reorder() }) {
            block.branches.forEachIndexed { index, branch ->
                if (index > 0) Row(verticalAlignment = Alignment.CenterVertically) {
                    Keyword("ELSE IF")
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = { onChange(block.copy(branches = block.branches.toMutableList().also { it.removeAt(index) })) }) {
                        Icon(Icons.Default.Close, "Hapus cabang")
                    }
                }
                PredicateEditor(branch.condition) { p ->
                    onChange(block.copy(branches = block.branches.toMutableList().also { it[index] = branch.copy(condition = p) }))
                }
                Indented {
                    BlockListEditor(branch.body) { body ->
                        onChange(block.copy(branches = block.branches.toMutableList().also { it[index] = branch.copy(body = body) }))
                    }
                }
            }
            TextButton(onClick = {
                onChange(block.copy(branches = block.branches + Branch(Predicate.Compare("%BATT", CompareOp.LT, "50"), emptyList())))
            }) { Text("+ ELSE IF") }
            Keyword("ELSE")
            Indented { BlockListEditor(block.otherwise) { onChange(block.copy(otherwise = it)) } }
        }

        is Block.For -> GroupFrame(header = { Keyword("FOR"); Spacer(Modifier.weight(1f)); reorder() }) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SmallField("Variabel", block.variable, Modifier.weight(1f)) { onChange(block.copy(variable = it)) }
                SmallField("Step", block.step.toString(), Modifier.weight(1f)) { onChange(block.copy(step = it.toIntOrNull() ?: 1)) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SmallField("Dari", block.from, Modifier.weight(1f)) { onChange(block.copy(from = it)) }
                SmallField("Sampai", block.to, Modifier.weight(1f)) { onChange(block.copy(to = it)) }
            }
            Indented { BlockListEditor(block.body) { onChange(block.copy(body = it)) } }
        }

        is Block.ForEach -> GroupFrame(header = { Keyword("FOR EACH"); Spacer(Modifier.weight(1f)); reorder() }) {
            SmallField("Daftar item", block.items, Modifier.fillMaxWidth()) { onChange(block.copy(items = it)) }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SmallField("Variabel", block.variable, Modifier.weight(1f)) { onChange(block.copy(variable = it)) }
                SmallField("Pemisah", block.separator, Modifier.weight(1f)) { onChange(block.copy(separator = it)) }
            }
            Indented { BlockListEditor(block.body) { onChange(block.copy(body = it)) } }
        }

        is Block.While -> GroupFrame(header = { Keyword("WHILE"); Spacer(Modifier.weight(1f)); reorder() }) {
            PredicateEditor(block.condition) { onChange(block.copy(condition = it)) }
            SmallField("Maks iterasi", block.maxIterations.toString(), Modifier.fillMaxWidth()) {
                onChange(block.copy(maxIterations = it.toIntOrNull() ?: 100))
            }
            Indented { BlockListEditor(block.body) { onChange(block.copy(body = it)) } }
        }

        is Block.Wait -> GroupFrame(header = {
            Keyword("WAIT")
            Spacer(Modifier.width(8.dp))
            SmallField("ms", block.millis.toString(), Modifier.weight(1f)) { onChange(Block.Wait(it.toLongOrNull() ?: 0)) }
            reorder()
        }) {}

        Block.Stop -> GroupFrame(header = { Keyword("STOP"); Spacer(Modifier.weight(1f)); reorder() }) {}
    }
}

@Composable
private fun PredicateEditor(predicate: Predicate, onChange: (Predicate) -> Unit) {
    val compare = predicate as? Predicate.Compare
    if (compare == null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Kondisi gabungan (dari template)", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { onChange(Predicate.Compare("%BATT", CompareOp.LT, "20")) }) { Text("Ganti") }
        }
        return
    }
    var opMenu by remember { mutableStateOf(false) }
    SmallField("Nilai kiri", compare.left, Modifier.fillMaxWidth()) { onChange(compare.copy(left = it)) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Column {
            OutlinedButton(onClick = { opMenu = true }, contentPadding = PaddingValues(horizontal = 12.dp)) { Text("Operator ${compare.op.symbol()}") }
            DropdownMenu(expanded = opMenu, onDismissRequest = { opMenu = false }) {
                CompareOp.entries.forEach { op ->
                    DropdownMenuItem(text = { Text(op.symbol()) }, onClick = { onChange(compare.copy(op = op)); opMenu = false })
                }
            }
        }
        if (compare.op != CompareOp.IS_SET) {
            SmallField("Nilai kanan", compare.right, Modifier.weight(1f)) { onChange(compare.copy(right = it)) }
        }
    }
}

private fun CompareOp.symbol() = when (this) {
    CompareOp.EQ -> "="
    CompareOp.NEQ -> "≠"
    CompareOp.LT -> "<"
    CompareOp.GT -> ">"
    CompareOp.LTE -> "≤"
    CompareOp.GTE -> "≥"
    CompareOp.MATCHES -> "~ regex"
    CompareOp.CONTAINS -> "berisi"
    CompareOp.IS_SET -> "terisi"
}

/* ─────────── Linear action list (Basic THEN, exit actions) ─────────── */

@Composable
private fun ActionListEditor(actions: List<ActionSpec>, onChange: (List<ActionSpec>) -> Unit) {
    var editingIndex by remember { mutableStateOf<Int?>(null) }
    var adding by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        actions.forEachIndexed { index, action ->
            NodeRow(
                label = "${index + 1}",
                text = ActionCatalog.describe(action),
                accent = MaterialTheme.colorScheme.secondary,
                onEdit = { editingIndex = index },
                onDelete = { onChange(actions.toMutableList().also { it.removeAt(index) }) },
                extra = {
                    IconButton(onClick = { onChange(actions.move(index, -1)) }) { Icon(Icons.Default.KeyboardArrowUp, "Naik") }
                    IconButton(onClick = { onChange(actions.move(index, 1)) }) { Icon(Icons.Default.KeyboardArrowDown, "Turun") }
                },
            )
        }
        OutlinedButton(onClick = { adding = true }, modifier = Modifier.fillMaxWidth()) { Text("+ Tambah aksi") }
    }

    editingIndex?.let { index ->
        SpecDialog(
            title = "Ubah aksi", types = ActionCatalog.types, editing = actions[index], typeOf = ActionCatalog::typeOf,
            onResult = { updated -> onChange(actions.toMutableList().also { it[index] = updated }); editingIndex = null },
            onDismiss = { editingIndex = null },
        )
    }
    if (adding) {
        SpecDialog(
            title = "Tambah aksi", types = ActionCatalog.types, typeOf = ActionCatalog::typeOf,
            onResult = { onChange(actions + it); adding = false },
            onDismiss = { adding = false },
        )
    }
}

/* ─────────── building blocks ─────────── */

@Composable
private fun NodeRow(
    label: String,
    text: String,
    accent: Color,
    onEdit: () -> Unit,
    onDelete: (() -> Unit)?,
    extra: @Composable () -> Unit = {},
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        onClick = onEdit,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = accent, modifier = Modifier.width(36.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            extra()
            IconButton(onClick = onEdit) { Icon(Icons.Default.Edit, "Ubah", Modifier.size(18.dp)) }
            onDelete?.let { IconButton(onClick = it) { Icon(Icons.Default.Close, "Hapus", Modifier.size(18.dp)) } }
        }
    }
}

@Composable
private fun GroupFrame(header: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit, content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, content = header)
            content()
        }
    }
}

@Composable
private fun Indented(content: @Composable () -> Unit) {
    Row {
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) { content() }
    }
}

@Composable
private fun Keyword(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun SmallField(label: String, value: String, modifier: Modifier, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label, style = MaterialTheme.typography.labelSmall) },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodySmall,
        modifier = modifier,
    )
}

private fun <T> List<T>.move(index: Int, delta: Int): List<T> {
    val target = index + delta
    if (target !in indices) return this
    return toMutableList().also { list -> list.add(target, list.removeAt(index)) }
}

