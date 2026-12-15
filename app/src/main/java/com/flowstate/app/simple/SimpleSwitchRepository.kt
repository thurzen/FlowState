package com.flowstate.app.simple

import com.flowstate.app.data.repo.RuleRepository
import com.flowstate.app.data.repo.SettingsRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** Stores which switches are on and keeps the engine rules behind them in step. */
@Singleton
class SimpleSwitchRepository @Inject constructor(
    private val settings: SettingsRepository,
    private val rules: RuleRepository,
) {
    private val mutex = Mutex()

    val switches: Flow<Map<SimpleSwitch, SwitchSetting>> = settings.simpleSwitches

    /** @return true when an expert rule doing the same job had to be switched off. */
    suspend fun setOn(switch: SimpleSwitch, on: Boolean): Boolean = mutex.withLock {
        var replaced = false
        if (on) {
            rules.findByTemplate(switch.replacesTemplate)?.takeIf { it.enabled }?.let {
                rules.setEnabled(it.id, false)
                replaced = true
            }
        }
        settings.setSimpleSwitch(switch, on)
        syncLocked()
        replaced
    }

    suspend fun choose(switch: SimpleSwitch, option: SwitchOption) = mutex.withLock {
        settings.setSimpleOption(switch, option)
        syncLocked()
    }

    /** Repairs the rules if something else changed them, e.g. an import that replaced everything. */
    suspend fun sync() = mutex.withLock { syncLocked() }

    private suspend fun syncLocked() {
        val wanted = SimpleRules.build(settings.simpleSwitches.first())
        val existing = rules.getAll().filter { it.isSimple }
        existing.filter { old -> wanted.none { it.templateId == old.templateId } }.forEach { rules.delete(it.id) }
        wanted.forEach { rule ->
            val old = existing.firstOrNull { it.templateId == rule.templateId }
            when {
                old == null -> rules.upsert(rule)
                // Already applied with other values: a new rule makes the engine undo the old one and apply this one.
                old.isActive && old.actions != rule.actions -> {
                    rules.delete(old.id)
                    rules.upsert(rule)
                }
                old.condition != rule.condition || old.actions != rule.actions || !old.enabled ->
                    rules.upsert(rule.copy(id = old.id))
            }
        }
    }
}
