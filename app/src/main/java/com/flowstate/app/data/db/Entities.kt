package com.flowstate.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Basic and Advanced rules share one table. Polymorphic structures (condition tree,
 * action list, script tree with IF/ELSE/loops) are stored as JSON produced by FlowJson.
 */
@Entity(tableName = "rules")
data class RuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val description: String = "",
    val mode: String,
    val enabled: Boolean = true,
    val conditionJson: String,
    val actionsJson: String = "[]",
    val scriptJson: String = "[]",
    val exitActionsJson: String = "[]",
    val autoRevert: Boolean = true,
    val isActive: Boolean = false,
    val cooldownMs: Long = 0,
    val iconKey: String = "bolt",
    @ColumnInfo(index = true) val templateId: String? = null,
    val lastTriggeredAt: Long = 0,
    val createdAt: Long = System.currentTimeMillis(),
)

/** Inverse actions captured just before a rule changed system state; replayed on exit (Auto-Revert). */
@Entity(tableName = "revert_snapshots")
data class RevertSnapshotEntity(
    @PrimaryKey val ruleId: Long,
    val actionsJson: String,
    val createdAt: Long = System.currentTimeMillis(),
)

/** Global user variables (names containing an upper-case letter, Tasker convention). */
@Entity(tableName = "variables")
data class VariableEntity(
    @PrimaryKey val name: String,
    val value: String,
    val updatedAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "execution_logs", indices = [Index("ruleId"), Index("timestamp")])
data class ExecutionLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val ruleId: Long?,
    val ruleName: String,
    val phase: String,
    val success: Boolean,
    val message: String,
    val timestamp: Long = System.currentTimeMillis(),
)
