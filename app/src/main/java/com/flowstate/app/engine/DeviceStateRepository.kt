package com.flowstate.app.engine

import com.flowstate.app.domain.model.DeviceEvent
import com.flowstate.app.domain.model.DeviceState
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/** Single source of truth for device context. Producers: RuleEngineService, accessibility & notification services. */
@Singleton
class DeviceStateRepository @Inject constructor() {
    private val _state = MutableStateFlow(DeviceState())
    val state: StateFlow<DeviceState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<DeviceEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<DeviceEvent> = _events.asSharedFlow()

    private val _lastNotification = MutableStateFlow<DeviceEvent.Notification?>(null)
    val lastNotification: StateFlow<DeviceEvent.Notification?> = _lastNotification.asStateFlow()

    fun update(transform: (DeviceState) -> DeviceState) =
        _state.update { transform(it).copy(now = System.currentTimeMillis()) }

    /** Re-emits the state with a fresh timestamp so time-based conditions are re-evaluated. */
    fun touch() = update { it }

    fun emit(event: DeviceEvent) { _events.tryEmit(event) }

    fun onNotification(event: DeviceEvent.Notification) {
        _lastNotification.value = event
        emit(event)
    }
}
