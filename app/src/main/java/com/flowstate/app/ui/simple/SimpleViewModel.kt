package com.flowstate.app.ui.simple

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flowstate.app.data.repo.RuleRepository
import com.flowstate.app.permissions.FlowPermission
import com.flowstate.app.permissions.PermissionManager
import com.flowstate.app.service.RuleEngineService
import com.flowstate.app.simple.HomeFix
import com.flowstate.app.simple.HomeLocator
import com.flowstate.app.simple.SimpleRules
import com.flowstate.app.simple.SimpleSwitch
import com.flowstate.app.simple.SimpleSwitchRepository
import com.flowstate.app.simple.SwitchOption
import com.flowstate.app.simple.isSimple
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SwitchCard(
    val switch: SimpleSwitch,
    val on: Boolean,
    val answers: List<SwitchOption>,
    /** On, but a permission it cannot work without was taken away. */
    val blocked: Boolean,
    /** Its effect is applied right now, e.g. it is bedtime. */
    val activeNow: Boolean,
)

enum class HomeStep { MISSING, SEARCHING, LOCATION_OFF, NOT_FOUND, SAVED }

data class SimpleState(val cards: List<SwitchCard>, val expertRulesOn: Int)

/** The switch being turned on and the next permission it needs. */
data class PermissionStep(val switch: SimpleSwitch, val permission: FlowPermission, val number: Int, val total: Int) {
    /** Without it the switch still works, only less reliably. */
    val optional: Boolean get() = permission == FlowPermission.BATTERY_OPTIMIZATION
}

@HiltViewModel
class SimpleViewModel @Inject constructor(
    private val repository: SimpleSwitchRepository,
    private val locator: HomeLocator,
    val permissions: PermissionManager,
    rules: RuleRepository,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    private val permissionTick = MutableStateFlow(0)

    /** null = still loading. */
    val state: StateFlow<SimpleState?> = combine(repository.switches, rules.observeAll(), permissionTick) { settings, all, _ ->
        val active = all.filter { it.isActive && it.enabled }.mapNotNull { it.templateId }.toSet()
        SimpleState(
            cards = SimpleSwitch.entries.map { switch ->
                val setting = settings.getValue(switch)
                SwitchCard(
                    switch, setting.on, setting.answers,
                    blocked = setting.on && missing(switch).any { it != FlowPermission.BATTERY_OPTIMIZATION },
                    activeNow = when (switch) {
                        SimpleSwitch.SLEEP -> SimpleRules.SLEEP in active
                        SimpleSwitch.LOW_BATTERY -> SimpleRules.LOW_BATTERY in active
                        else -> false
                    },
                )
            },
            expertRulesOn = all.count { it.enabled && !it.isSimple },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _step = MutableStateFlow<PermissionStep?>(null)
    val step: StateFlow<PermissionStep?> = _step

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages

    private val homeAttempt = MutableStateFlow<HomeStep?>(null)
    val homeStep: StateFlow<HomeStep> = combine(homeAttempt, repository.home) { attempt, home ->
        attempt ?: if (home == null) HomeStep.MISSING else HomeStep.SAVED
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeStep.MISSING)

    private var stepTotal = 0

    init { viewModelScope.launch { repository.sync() } }

    private fun missing(switch: SimpleSwitch) = switch.permissions.filterNot(permissions::isGranted)

    fun toggle(switch: SimpleSwitch, on: Boolean) {
        if (on) beginEnable(switch) else viewModelScope.launch { repository.setOn(switch, false) }
    }

    /** Also used by "Izinkan lagi" on a switch that lost its permission. */
    fun beginEnable(switch: SimpleSwitch) {
        val needed = missing(switch)
        stepTotal = needed.size
        advance(switch, needed)
    }

    fun choose(switch: SimpleSwitch, question: Int, option: SwitchOption) {
        viewModelScope.launch { repository.choose(switch, question, option) }
    }

    fun setHomeHere() {
        if (homeAttempt.value == HomeStep.SEARCHING) return
        homeAttempt.value = HomeStep.SEARCHING
        viewModelScope.launch {
            homeAttempt.value = when (val fix = locator.locate()) {
                is HomeFix.Found -> {
                    repository.setHome(fix.place)
                    _messages.emit("Lokasi rumah disimpan.")
                    null
                }
                HomeFix.LocationOff -> HomeStep.LOCATION_OFF
                HomeFix.NotFound -> HomeStep.NOT_FOUND
            }
        }
    }

    /** Called whenever the user comes back to the app, usually from a permission screen. */
    fun refresh() {
        permissionTick.update { it + 1 }
        _step.value?.let { advance(it.switch, missing(it.switch)) }
    }

    fun skipOptionalStep() {
        _step.value?.let { current -> advance(current.switch, missing(current.switch).filterNot { it == current.permission }) }
    }

    fun cancelEnable() { _step.value = null }

    private fun advance(switch: SimpleSwitch, needed: List<FlowPermission>) {
        val next = needed.firstOrNull()
        if (next != null) {
            _step.value = PermissionStep(switch, next, number = stepTotal - needed.size + 1, total = stepTotal)
            return
        }
        _step.value = null
        viewModelScope.launch {
            val replaced = repository.setOn(switch, true)
            RuleEngineService.ensureRunning(context)
            if (replaced) _messages.emit("Aturan lama yang fungsinya sama dimatikan supaya tidak bentrok.")
        }
    }
}
