package com.flowstate.app.engine

import com.flowstate.app.data.repo.LogPhase
import com.flowstate.app.data.repo.LogRepository
import com.flowstate.app.data.repo.RuleRepository
import com.flowstate.app.domain.model.Block
import com.flowstate.app.domain.model.DeviceEvent
import com.flowstate.app.domain.model.DeviceState
import com.flowstate.app.domain.model.Rule
import com.flowstate.app.widget.WidgetSync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

data class ManualResult(val success: Boolean, val nowActive: Boolean, val message: String)

/**
 * Core rule engine.
 *
 *  State rules : condition re-evaluated on every DeviceState change.
 *                false→true = ENTER (run actions, capture revert snapshot)
 *                true→false = EXIT  (run exitActions, or replay snapshot when Auto-Revert is on)
 *  Event rules : evaluated only while an event is dispatched; run once (with cooldown), no exit phase.
 *  Manual rules: run from the app or a widget; toggle on/off when they have an exit phase.
 */
@Singleton
class RuleEngine @Inject constructor(
    private val ruleRepository: RuleRepository,
    private val stateRepo: DeviceStateRepository,
    private val interpreter: ScriptInterpreter,
    private val variables: VariableStore,
    private val logs: LogRepository,
    private val autoRevert: AutoRevertManager,
    private val widgetSync: WidgetSync,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    private val seedMutex = Mutex()
    @Volatile private var seeded = false
    private var collectors: Job? = null

    private val knownRules = ConcurrentHashMap<Long, Rule>()
    private val activeIds: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    private val entryJobs = ConcurrentHashMap<Long, Job>()
    private val exitJobs = ConcurrentHashMap<Long, Job>()
    private val lastFired = ConcurrentHashMap<Long, Long>()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    @Synchronized
    fun start() {
        if (collectors?.isActive == true) return
        collectors = scope.launch {
            variables.preload()
            ensureSeeded()
            launch { ruleRepository.observeAll().collect { onRulesChanged(it) } }
            launch { stateRepo.state.collect { evaluateStates(it) } }
            launch { stateRepo.events.collect { onEvent(it) } }
        }
        _running.value = true
    }

    @Synchronized
    fun stop() {
        collectors?.cancel()
        collectors = null
        _running.value = false
    }

    /** Called from the app's "Run" button and from home-screen widgets. */
    suspend fun runManual(ruleId: Long, source: String = "app"): ManualResult {
        ensureSeeded()
        val rule = knownRules[ruleId] ?: ruleRepository.get(ruleId)
            ?: return ManualResult(false, false, "Rutinitas tidak ditemukan")
        knownRules[rule.id] = rule

        if (rule.isManual && rule.hasExitPhase) {
            return mutex.withLock {
                if (rule.id in activeIds) {
                    exitLocked(rule, "Manual ($source)")
                    ManualResult(true, false, "Dimatikan")
                } else {
                    enterLocked(rule, "Manual ($source)")
                    ManualResult(true, true, "Diaktifkan")
                }
            }
        }
        val outcome = withTimeoutOrNull(MANUAL_AWAIT_MS) { fire(rule, LogPhase.MANUAL, "Manual ($source)").await() }
        return ManualResult(outcome?.success ?: true, false, outcome?.summary ?: "Masih berjalan di latar belakang")
    }

    private suspend fun ensureSeeded() {
        if (seeded) return
        seedMutex.withLock {
            if (seeded) return
            ruleRepository.getAll().forEach { rule ->
                knownRules[rule.id] = rule
                if (rule.isActive) activeIds += rule.id
            }
            seeded = true
        }
    }

    private suspend fun onRulesChanged(rules: List<Rule>) {
        mutex.withLock {
            val ids = rules.map { it.id }.toSet()
            // Rules deleted while active: revert using the cached definition.
            activeIds.filter { it !in ids }.sortedDescending().forEach { id ->
                knownRules[id]?.let { exitLocked(it, "Rutinitas dihapus", persist = false) } ?: activeIds.remove(id)
            }
            knownRules.keys.retainAll(ids)
            rules.forEach { knownRules[it.id] = it }
            rules.filter { !it.enabled && it.id in activeIds }.forEach { exitLocked(it, "Dinonaktifkan") }
        }
        evaluateStates(stateRepo.state.value)
    }

    private suspend fun evaluateStates(state: DeviceState) = mutex.withLock {
        val (matching, ended) = knownRules.values
            .filter { it.enabled && !it.isManual && !it.isEventDriven }
            .partition { ConditionEvaluator.evaluate(it.condition, state, null) }
        // Exits first: a rule that starts now must capture the settings the ending rules left behind.
        // Newest first, so the rule that changed a setting first is the last to restore it.
        ended.filter { it.id in activeIds }.sortedByDescending { it.id }.forEach { exitLocked(it, "Konteks berakhir") }
        matching.filter { it.id !in activeIds }.sortedBy { it.id }.forEach { enterLocked(it, "Konteks terpenuhi") }
    }

    private fun onEvent(event: DeviceEvent) {
        val state = stateRepo.state.value
        val now = System.currentTimeMillis()
        knownRules.values
            .filter { it.enabled && it.isEventDriven && ConditionEvaluator.evaluate(it.condition, state, event) }
            .filter { now - (lastFired[it.id] ?: 0L) >= it.cooldownMs }
            .forEach { rule ->
                lastFired[rule.id] = now
                fire(rule, LogPhase.EVENT, event.label)
            }
    }

    /** One-shot execution without exit phase. */
    private fun fire(rule: Rule, phase: LogPhase, reason: String): Deferred<ScriptInterpreter.Outcome> = scope.async {
        val outcome = interpreter.run(rule.entryBlocks(), ExecutionContext(rule))
        ruleRepository.markTriggered(rule.id)
        logs.log(rule, phase, outcome.success, "$reason · ${outcome.summary}")
        outcome
    }

    private suspend fun enterLocked(rule: Rule, reason: String) {
        activeIds += rule.id
        ruleRepository.setActive(rule.id, true)
        // Explicit exit actions replace the snapshot, so nothing needs to be captured then.
        val recorder = autoRevert.recorderFor(rule)
        val pendingExits = exitJobs.values.toList()
        val earlierEntries = entryJobs.values.filter { it.isActive }
        entryJobs[rule.id] = scope.launch {
            pendingExits.joinAll() // never let an earlier revert overwrite this cycle
            // Rules that start together run in order, so each captures what the previous one left.
            // The limit keeps a rule with long waits from holding up the rest.
            withTimeoutOrNull(ENTRY_ORDER_MS) { earlierEntries.joinAll() }
            val outcome = interpreter.run(rule.entryBlocks(), ExecutionContext(rule, recorder = recorder))
            logs.log(rule, LogPhase.ENTER, outcome.success, "$reason · ${outcome.summary}")
        }
        widgetSync.refresh()
    }

    private suspend fun exitLocked(rule: Rule, reason: String, persist: Boolean = true) {
        activeIds -= rule.id
        entryJobs.remove(rule.id)?.cancelAndJoin()
        if (persist) ruleRepository.setActive(rule.id, false)

        // One at a time, so overlapping rules hand their captured values over in order.
        val pendingExits = exitJobs.values.toList()
        exitJobs[rule.id] = scope.launch {
            pendingExits.joinAll()
            val ctx = ExecutionContext(rule)
            val outcome = when {
                rule.exitActions.isNotEmpty() -> interpreter.run(rule.exitActions.map { Block.Run(it) }, ctx)
                rule.autoRevert -> interpreter.run(autoRevert.revertActions(rule.id).map { Block.Run(it) }, ctx)
                else -> null
            }
            autoRevert.clear(rule.id)
            if (outcome != null) logs.log(rule, LogPhase.EXIT, outcome.success, "$reason · revert ${outcome.summary}")
            else logs.log(rule, LogPhase.EXIT, true, reason)
        }
        widgetSync.refresh()
    }

    private companion object {
        const val MANUAL_AWAIT_MS = 8_000L
        const val ENTRY_ORDER_MS = 3_000L
    }
}
