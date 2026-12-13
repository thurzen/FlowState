package com.flowstate.app.ui.builder

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flowstate.app.data.repo.RuleRepository
import com.flowstate.app.domain.model.ActionSpec
import com.flowstate.app.domain.model.Block
import com.flowstate.app.domain.model.ConditionNode
import com.flowstate.app.domain.model.Rule
import com.flowstate.app.domain.model.RuleMode
import com.flowstate.app.domain.model.TriggerSpec
import com.flowstate.app.domain.model.leaves
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class BuilderState(
    val id: Long = 0,
    val name: String = "",
    val description: String = "",
    val mode: RuleMode = RuleMode.BASIC,
    /** Basic: exactly one trigger. */
    val trigger: TriggerSpec? = null,
    val actions: List<ActionSpec> = emptyList(),
    /** Advanced: root group of the condition tree, and the script. */
    val condition: ConditionNode = ConditionNode.All(emptyList()),
    val script: List<Block> = emptyList(),
    val exitActions: List<ActionSpec> = emptyList(),
    val autoRevert: Boolean = true,
    val cooldownSeconds: String = "0",
    val templateId: String? = null,
    val iconKey: String = "bolt",
    val enabled: Boolean = true,
    val error: String? = null,
) {
    /** Converts between modes without losing what the user built. */
    fun switchMode(target: RuleMode): BuilderState = when {
        target == mode -> this
        target == RuleMode.ADVANCED -> copy(
            mode = target,
            condition = ConditionNode.All(listOfNotNull(trigger?.let { ConditionNode.Leaf(it) })),
            script = actions.map { Block.Run(it) },
        )
        else -> copy(
            mode = target,
            trigger = condition.leaves().firstOrNull(),
            actions = script.filterIsInstance<Block.Run>().map { it.action },
            exitActions = emptyList(),
        )
    }

    fun validate(): String? = when {
        name.isBlank() -> "Beri nama rutinitas"
        mode == RuleMode.BASIC && trigger == null -> "Pilih satu pemicu"
        mode == RuleMode.BASIC && actions.isEmpty() -> "Tambahkan minimal satu aksi"
        mode == RuleMode.ADVANCED && condition.leaves().isEmpty() -> "Tambahkan minimal satu konteks"
        mode == RuleMode.ADVANCED && script.isEmpty() -> "Tambahkan minimal satu blok task"
        cooldownSeconds.isNotBlank() && cooldownSeconds.toLongOrNull() == null -> "Cooldown harus angka"
        else -> null
    }

    fun toRule(): Rule = Rule(
        id = id,
        name = name.trim(),
        description = description,
        mode = mode,
        enabled = enabled,
        condition = if (mode == RuleMode.BASIC) ConditionNode.Leaf(trigger!!) else condition,
        actions = if (mode == RuleMode.BASIC) actions else emptyList(),
        script = if (mode == RuleMode.ADVANCED) script else emptyList(),
        exitActions = if (mode == RuleMode.ADVANCED && !autoRevert) exitActions else emptyList(),
        autoRevert = autoRevert,
        cooldownMs = (cooldownSeconds.toLongOrNull() ?: 0L) * 1000,
        iconKey = iconKey,
        templateId = templateId,
    )

    companion object {
        fun from(rule: Rule) = BuilderState(
            id = rule.id,
            name = rule.name,
            description = rule.description,
            mode = rule.mode,
            trigger = (rule.condition as? ConditionNode.Leaf)?.trigger ?: rule.condition.leaves().firstOrNull(),
            actions = rule.actions,
            condition = when (val c = rule.condition) {
                is ConditionNode.All, is ConditionNode.AnyOf -> c
                else -> ConditionNode.All(listOf(c))
            },
            script = rule.script.ifEmpty { rule.actions.map { Block.Run(it) } },
            exitActions = rule.exitActions,
            autoRevert = rule.autoRevert && rule.exitActions.isEmpty(),
            cooldownSeconds = (rule.cooldownMs / 1000).toString(),
            templateId = rule.templateId,
            iconKey = rule.iconKey,
            enabled = rule.enabled,
        )
    }
}

@HiltViewModel
class RuleBuilderViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val repository: RuleRepository,
) : ViewModel() {
    private val ruleId: Long = savedState.get<Long>(ARG_RULE_ID) ?: 0L
    private val initialMode = savedState.get<String>(ARG_MODE)?.let { runCatching { RuleMode.valueOf(it) }.getOrNull() } ?: RuleMode.BASIC

    private val _state = MutableStateFlow(BuilderState(mode = initialMode))
    /** What the form held when it opened; leaving with anything else asks before discarding. */
    private var baseline = _state.value
    val state: StateFlow<BuilderState> = _state.asStateFlow()
    private val _loaded = MutableStateFlow(ruleId == 0L)
    /** False while an existing rule is read from Room. */
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()
    val isEditing get() = ruleId > 0

    init {
        if (ruleId > 0) viewModelScope.launch {
            val rule = repository.get(ruleId)
            _state.value = rule?.let { BuilderState.from(it) }
                ?: BuilderState(mode = initialMode, error = "Rutinitas tidak ditemukan, mungkin sudah dihapus. Simpan untuk membuat yang baru.")
            baseline = _state.value.copy(error = null)
            _loaded.value = true
        }
    }

    fun update(transform: (BuilderState) -> BuilderState) = _state.update { transform(it).copy(error = null) }

    fun hasUnsavedChanges(current: BuilderState): Boolean = current.copy(error = null) != baseline

    fun save(onSaved: () -> Unit) {
        val current = _state.value
        current.validate()?.let { message ->
            _state.update { it.copy(error = message) }
            return
        }
        viewModelScope.launch {
            repository.upsert(current.toRule())
            onSaved()
        }
    }

    companion object {
        const val ARG_RULE_ID = "ruleId"
        const val ARG_MODE = "mode"
    }
}
