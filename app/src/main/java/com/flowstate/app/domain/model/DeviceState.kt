package com.flowstate.app.domain.model

data class DeviceState(
    val batteryLevel: Int = -1,
    val charging: Boolean = false,
    val wifiSsid: String? = null,
    val wifiSecure: Boolean = true,
    /** address → name */
    val connectedBt: Map<String, String> = emptyMap(),
    val latitude: Double? = null,
    val longitude: Double? = null,
    val landscape: Boolean = false,
    val foregroundPackage: String? = null,
    val screenOn: Boolean = true,
    val lockedSince: Long? = null,
    val headsetConnected: Boolean = false,
    /** When the SIM lost its signal; null while there is signal, in airplane mode, or while nothing watches it. */
    val signalLostSince: Long? = null,
    val activeCalendarTitles: List<String> = emptyList(),
    val now: Long = System.currentTimeMillis(),
)

sealed interface DeviceEvent {
    val label: String

    data class Notification(val packageName: String, val title: String, val text: String, val key: String) : DeviceEvent {
        override val label get() = "Notifikasi $packageName"
    }
    data class Screen(val on: Boolean) : DeviceEvent {
        override val label get() = if (on) "Layar menyala" else "Layar mati"
    }
    data class IntentReceived(val action: String, val extras: Map<String, String>) : DeviceEvent {
        override val label get() = "Intent $action"
    }
    data class BluetoothLost(val address: String, val name: String) : DeviceEvent {
        override val label get() = "Bluetooth terputus: $name"
    }
}
