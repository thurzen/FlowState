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

/** Identifies the setting an action touches, so only its first (original) value is captured. */
fun revertKey(action: ActionSpec): String? = when (action) {
    is ActionSpec.SetVolume -> "volume:${action.stream}"
    is ActionSpec.SetWifi, is ActionSpec.SetBluetooth, is ActionSpec.SetMobileData, is ActionSpec.SetLocation,
    is ActionSpec.SetAirplaneMode, is ActionSpec.SetDoNotDisturb,
    is ActionSpec.SetRinger, is ActionSpec.SetBrightness, is ActionSpec.SetAutoSync, is ActionSpec.SetCallFilter,
    is ActionSpec.SetPrivateDns -> action::class.java.simpleName
    else -> null
}

/** The original values one rule is holding, and when it started holding them. */
data class HeldSettings(val ruleId: Long, val since: Long, val actions: List<ActionSpec>)

/**
 * @property revert values to restore now
 * @property handedOver settings a later rule still controls. They are not touched; that rule receives
 *   this rule's original instead, so the user's own value comes back when the last rule ends.
 */
data class RevertPlan(val revert: List<ActionSpec>, val handedOver: List<ActionSpec>, val updated: List<HeldSettings>)

/** Pure decision for overlapping rules, e.g. two routines that both changed the ringer. */
fun planRevert(own: HeldSettings, others: List<HeldSettings>): RevertPlan {
    val later = others
        .filter { it.ruleId != own.ruleId && (it.since > own.since || (it.since == own.since && it.ruleId > own.ruleId)) }
        .sortedWith(compareBy({ it.since }, { it.ruleId }))
        .associateBy { it.ruleId }
        .toMutableMap()
    val revert = mutableListOf<ActionSpec>()
    val handedOver = mutableListOf<ActionSpec>()
    val changed = linkedSetOf<Long>()
    for (action in own.actions) {
        val key = revertKey(action)
        val heir = later.values.firstOrNull { held -> held.actions.any { revertKey(it) == key } }
        if (heir == null) {
            revert += action
        } else {
            handedOver += action
            later[heir.ruleId] = heir.copy(actions = heir.actions.map { if (revertKey(it) == key) action else it })
            changed += heir.ruleId
        }
    }
    return RevertPlan(revert, handedOver, changed.map { later.getValue(it) })
}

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
        val held = dao.getAll().map { it.toHeld() }
        val own = held.firstOrNull { it.ruleId == ruleId } ?: return emptyList()
        val plan = planRevert(own, held)
        plan.updated.forEach { dao.upsert(it.toEntity()) }
        // Restoring one setting can disturb another (ring volume leaves silent mode), so what the
        // remaining rule controls is put back as it is right now.
        return plan.revert + plan.handedOver.mapNotNull { executor.captureRevert(it) }
    }

    private fun RevertSnapshotEntity.toHeld() = HeldSettings(
        ruleId, createdAt,
        runCatching { FlowJson.decodeFromString<List<ActionSpec>>(actionsJson) }.getOrDefault(emptyList()),
    )

    private fun HeldSettings.toEntity() = RevertSnapshotEntity(ruleId, FlowJson.encodeToString<List<ActionSpec>>(actions), since)

    suspend fun clear(ruleId: Long) = dao.delete(ruleId)

    inner class RevertRecorder internal constructor(private val ruleId: Long) {
        private val captured = LinkedHashMap<String, ActionSpec>()
        private val since by lazy { System.currentTimeMillis() }

        /** Call right before executing [action]. */
        suspend fun captureBefore(action: ActionSpec) {
            val key = revertKey(action) ?: return
            if (key in captured) return
            val inverse = executor.captureRevert(action) ?: return
            captured[key] = inverse
            dao.upsert(RevertSnapshotEntity(ruleId, FlowJson.encodeToString<List<ActionSpec>>(captured.values.reversed()), since))
        }
    }
}
