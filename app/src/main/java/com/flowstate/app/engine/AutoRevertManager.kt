package com.flowstate.app.engine

import com.flowstate.app.data.db.RevertSnapshotDao
import com.flowstate.app.data.db.RevertSnapshotEntity
import com.flowstate.app.domain.model.ActionSpec
import com.flowstate.app.domain.model.FlowJson
import com.flowstate.app.domain.model.Rule
import com.flowstate.app.service.ActionExecutor
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Auto-Revert: before a rule changes a system setting, the current value is read and its inverse
 * action stored. When the rule's context ends the inverse actions are replayed, newest change first.
 *
 * Only the first change to each setting is recorded, so a rule that sets the volume twice still
 * restores the value the user had before the rule started. Snapshots are persisted after every
 * capture, so a revert still happens after the process was killed mid-rule.
 */
@Singleton
class AutoRevertManager @Inject constructor(
    private val dao: RevertSnapshotDao,
    private val executor: ActionExecutor,
) {
    /** Recorder for one ENTER phase, or null when the rule does not use snapshot revert. */
    fun recorderFor(rule: Rule): RevertRecorder? =
        if (rule.autoRevert && rule.exitActions.isEmpty()) RevertRecorder(rule.id) else null

    /** The actions that restore the state captured for [ruleId], in the order to run them. */
    suspend fun revertActions(ruleId: Long): List<ActionSpec> {
        val snapshot = dao.get(ruleId) ?: return emptyList()
        return runCatching { FlowJson.decodeFromString<List<ActionSpec>>(snapshot.actionsJson) }.getOrDefault(emptyList())
    }

    suspend fun clear(ruleId: Long) = dao.delete(ruleId)

    inner class RevertRecorder internal constructor(private val ruleId: Long) {
        private val captured = LinkedHashMap<String, ActionSpec>()

        /** Call right before executing [action]. */
        suspend fun captureBefore(action: ActionSpec) {
            val key = executor.revertKey(action) ?: return
            if (key in captured) return
            val inverse = executor.captureRevert(action) ?: return
            captured[key] = inverse
            dao.upsert(RevertSnapshotEntity(ruleId, FlowJson.encodeToString<List<ActionSpec>>(captured.values.reversed())))
        }
    }
}
