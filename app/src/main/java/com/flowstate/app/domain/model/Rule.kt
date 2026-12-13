package com.flowstate.app.domain.model

data class Rule(
    val id: Long = 0,
    val name: String,
    val description: String = "",
    val mode: RuleMode,
    val enabled: Boolean = true,
    val condition: ConditionNode,
    /** Basic mode: linear action list. */
    val actions: List<ActionSpec> = emptyList(),
    /** Advanced mode: script with control flow. Falls back to [actions] when empty. */
    val script: List<Block> = emptyList(),
    /** Explicit actions when the context ends. When non-empty they replace the snapshot revert. */
    val exitActions: List<ActionSpec> = emptyList(),
    val autoRevert: Boolean = true,
    val isActive: Boolean = false,
    val cooldownMs: Long = 0,
    val iconKey: String = "bolt",
    val templateId: String? = null,
    val lastTriggeredAt: Long = 0,
) {
    val isManual: Boolean get() = condition.leaves().any { it is TriggerSpec.Manual }
    val isEventDriven: Boolean get() = condition.leaves().any { it.isEvent }
    /** Rules that stay "on" for a period and therefore have an exit phase. */
    val hasExitPhase: Boolean get() = autoRevert || exitActions.isNotEmpty()

    fun entryBlocks(): List<Block> =
        if (mode == RuleMode.ADVANCED && script.isNotEmpty()) script else actions.map { Block.Run(it) }
}
