package com.flowstate.app.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.CalendarContract
import android.provider.Settings
import android.telephony.PhoneStateListener
import android.telephony.ServiceState
import android.telephony.SignalStrength
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.flowstate.app.data.repo.RuleRepository
import com.flowstate.app.domain.model.DeviceEvent
import com.flowstate.app.domain.model.Rule
import com.flowstate.app.domain.model.TriggerSpec
import com.flowstate.app.domain.model.leaves
import com.flowstate.app.engine.DeviceStateRepository
import com.flowstate.app.engine.RuleEngine
import com.flowstate.app.permissions.FlowPermission
import com.flowstate.app.permissions.PermissionManager
import com.flowstate.app.simple.HomeLocator
import com.flowstate.app.simple.SimpleRules
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import java.time.ZoneId
import javax.inject.Inject

/**
 * Persistent, lightweight foreground service. It turns platform signals into DeviceState updates
 * and DeviceEvents; RuleEngine reacts to those. Context sources:
 *  - dynamic BroadcastReceivers: battery, screen/lock, time tick, headset, Bluetooth ACL, custom intents
 *  - ConnectivityManager callback: Wi-Fi SSID + encryption
 *  - LocationManager (only while a geofence rule exists)
 *  - CalendarContract instances, UsageStatsManager fallback for the foreground app
 *  - AlarmManager (exact, allow-while-idle) for time boundaries so Doze can't delay them
 */
@AndroidEntryPoint
class RuleEngineService : Service() {

    @Inject lateinit var engine: RuleEngine
    @Inject lateinit var stateRepo: DeviceStateRepository
    @Inject lateinit var ruleRepository: RuleRepository
    @Inject lateinit var notifier: NotificationHelper
    @Inject lateinit var alarmScheduler: AlarmScheduler
    @Inject lateinit var permissionManager: PermissionManager
    @Inject lateinit var homeLocator: HomeLocator

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private val wifiManager by lazy { applicationContext.getSystemService(WifiManager::class.java) }
    private val keyguard by lazy { getSystemService(KeyguardManager::class.java) }
    private val locationManager by lazy { getSystemService(LocationManager::class.java) }
    private val audioManager by lazy { getSystemService(AudioManager::class.java) }

    @Volatile private var rules: List<Rule> = emptyList()
    private var intentReceiver: BroadcastReceiver? = null
    private var registeredIntentActions: Set<String> = emptySet()
    private var locationListening = false
    private var lastPositionAt = 0L
    private var lastGpsAt = 0L
    private var usagePollJob: Job? = null
    private var stopSignalWatch: (() -> Unit)? = null
    private var signalLevel = 4
    private var serviceState = ServiceState.STATE_IN_SERVICE
    private val telephony by lazy { getSystemService(TelephonyManager::class.java) }
    private var wifiCallbackRegistered = false

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = handleSystemBroadcast(intent)
    }

    private inner class WifiCallback : ConnectivityManager.NetworkCallback {
        constructor() : super()
        @RequiresApi(Build.VERSION_CODES.S) constructor(flags: Int) : super(flags)

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = onWifiCapabilities(caps)
        override fun onLost(network: Network) = stateRepo.update { it.copy(wifiSsid = null, wifiSecure = true) }
    }

    private val wifiCallback: WifiCallback by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) WifiCallback(ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO)
        else WifiCallback()
    }

    /** Sees wired, USB and Bluetooth earphones alike, without needing the Bluetooth permission. */
    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
            scope.launch {
                delay(1_500) // sound is routed to the new device a moment after it appears
                stateRepo.update { it.copy(headsetConnected = isHeadsetConnected()) }
            }
        }
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) =
            stateRepo.update { it.copy(headsetConnected = isHeadsetConnected()) }
    }

    /** Implements every method: on API 29 the non-location callbacks are still abstract. */
    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) = onPosition(location)
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        ServiceCompat.startForeground(
            this, NotificationHelper.FOREGROUND_ID, notifier.engineNotification(emptyList()),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
        seedInitialState()
        registerSystemReceiver()
        registerWifiCallback()
        audioManager.registerAudioDeviceCallback(audioDeviceCallback, Handler(Looper.getMainLooper()))
        seedBluetooth()
        engine.start()

        scope.launch {
            ruleRepository.observeAll().collect { all ->
                rules = all
                val leaves = all.filter { it.enabled }.flatMap { it.condition.leaves() }
                updateIntentReceiver(leaves.filterIsInstance<TriggerSpec.IntentEvent>().map { it.action }.toSet())
                updateLocationListening(leaves.any { it is TriggerSpec.Geofence })
                updateSignalWatch(leaves.any { it is TriggerSpec.SignalLost })
                updateUsagePolling(leaves.any { it is TriggerSpec.AppForeground })
                refreshCalendar()
                scheduleNextBoundary()
                notifier.updateEngine(all.filter { it.isActive && it.enabled && it.templateId != SimpleRules.FIND_QUIET }.map { it.name })
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_RUN_RULE -> {
                val ruleId = intent.getLongExtra(EXTRA_RULE_ID, -1L)
                if (ruleId > 0) scope.launch { engine.runManual(ruleId, source = "intent") }
            }
            ACTION_REEVALUATE -> {
                refreshLockState()
                stateRepo.touch()
                scope.launch { refreshCalendar() }
                scheduleNextBoundary()
            }
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        stateRepo.update { it.copy(landscape = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE) }
    }

    override fun onDestroy() {
        isRunning = false
        engine.stop()
        runCatching { unregisterReceiver(systemReceiver) }
        intentReceiver?.let { runCatching { unregisterReceiver(it) } }
        audioManager.unregisterAudioDeviceCallback(audioDeviceCallback)
        if (wifiCallbackRegistered) runCatching { connectivity.unregisterNetworkCallback(wifiCallback) }
        if (locationListening) locationManager.removeUpdates(locationListener)
        stopSignalWatch?.invoke()
        scope.cancel()
        super.onDestroy()
    }

    /* ───────────── Initial snapshot ───────────── */

    private fun seedInitialState() {
        val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val interactive = getSystemService(PowerManager::class.java).isInteractive
        val locked = keyguard.isKeyguardLocked
        stateRepo.update {
            it.copy(
                screenOn = interactive,
                lockedSince = if (locked || !interactive) System.currentTimeMillis() else null,
                landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE,
                headsetConnected = isHeadsetConnected(),
            )
        }
        battery?.let { handleSystemBroadcast(it) }
    }

    private fun registerSystemReceiver() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_TIME_TICK)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
        }
        ContextCompat.registerReceiver(this, systemReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    /* ───────────── Broadcast handling ───────────── */

    private fun handleSystemBroadcast(intent: Intent) {
        val now = System.currentTimeMillis()
        when (intent.action) {
            Intent.ACTION_BATTERY_CHANGED -> {
                val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
                val percent = if (level < 0) -1 else level * 100 / scale
                val current = stateRepo.state.value
                if (current.batteryLevel != percent || current.charging != charging) {
                    stateRepo.update { it.copy(batteryLevel = percent, charging = charging) }
                }
            }
            Intent.ACTION_SCREEN_ON -> {
                val locked = keyguard.isKeyguardLocked
                // Lock screen still showing → device stays "locked" (counts toward DeviceLocked).
                stateRepo.update { it.copy(screenOn = true, lockedSince = if (locked) it.lockedSince ?: now else null) }
                stateRepo.emit(DeviceEvent.Screen(on = true))
            }
            Intent.ACTION_SCREEN_OFF -> {
                stateRepo.update { it.copy(screenOn = false, lockedSince = it.lockedSince ?: now) }
                stateRepo.emit(DeviceEvent.Screen(on = false))
                scheduleNextBoundary()
            }
            Intent.ACTION_USER_PRESENT -> stateRepo.update { it.copy(lockedSince = null) }
            Intent.ACTION_TIME_TICK -> {
                refreshLockState()
                stateRepo.touch()
                checkPositionIsFresh()
                scope.launch { refreshCalendar() }
                updateUsagePolling(rules.any { r -> r.enabled && r.condition.leaves().any { it is TriggerSpec.AppForeground } })
            }
            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                val device = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
                val name = deviceName(device)
                stateRepo.update { it.copy(connectedBt = it.connectedBt + (device.address to name)) }
                scope.launch {
                    delay(1_500) // audio routing settles after ACL
                    stateRepo.update { it.copy(headsetConnected = isHeadsetConnected()) }
                }
            }
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                val device = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
                val name = stateRepo.state.value.connectedBt[device.address] ?: deviceName(device)
                stateRepo.update { it.copy(connectedBt = it.connectedBt - device.address, headsetConnected = isHeadsetConnected()) }
                stateRepo.emit(DeviceEvent.BluetoothLost(device.address, name))
            }
        }
    }

    /** Clears a stale "locked" flag when the keyguard is gone (e.g. no secure lock screen). */
    private fun refreshLockState() {
        val s = stateRepo.state.value
        if (s.lockedSince != null && s.screenOn && !keyguard.isKeyguardLocked) stateRepo.update { it.copy(lockedSince = null) }
    }

    @SuppressLint("MissingPermission")
    private fun deviceName(device: BluetoothDevice): String =
        runCatching { device.name }.getOrNull() ?: device.address

    private fun isHeadsetConnected(): Boolean =
        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
            it.type in setOf(
                AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_USB_HEADSET,
            ) || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }

    /* ───────────── Wi-Fi ───────────── */

    private fun registerWifiCallback() {
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        runCatching {
            connectivity.registerNetworkCallback(request, wifiCallback)
            wifiCallbackRegistered = true
        }.onFailure { Log.w(TAG, "Wi-Fi callback failed", it) }
    }

    @SuppressLint("MissingPermission")
    private fun onWifiCapabilities(caps: NetworkCapabilities) {
        @Suppress("DEPRECATION")
        val info: WifiInfo? = (caps.transportInfo as? WifiInfo) ?: wifiManager.connectionInfo
        // SSID needs location permission + location on; otherwise Android returns "<unknown ssid>".
        val ssid = info?.ssid?.trim('"')?.takeUnless { it.isBlank() || it == "<unknown ssid>" }
        val secure = when {
            info == null -> true
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> info.currentSecurityType != WifiInfo.SECURITY_TYPE_OPEN
            else -> runCatching {
                val result = wifiManager.scanResults.firstOrNull { it.BSSID == info.bssid }
                result == null || listOf("WPA", "WEP", "SAE", "EAP", "OWE").any { it in result.capabilities }
            }.getOrDefault(true)
        }
        val current = stateRepo.state.value
        if (current.wifiSsid != ssid || current.wifiSecure != secure) {
            stateRepo.update { it.copy(wifiSsid = ssid, wifiSecure = secure) }
        }
    }

    /* ───────────── Bluetooth seed ───────────── */

    @SuppressLint("MissingPermission")
    private fun seedBluetooth() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) return
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: return
        listOf(BluetoothProfile.HEADSET, BluetoothProfile.A2DP).forEach { profile ->
            adapter.getProfileProxy(this, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(p: Int, proxy: BluetoothProfile) {
                    val devices = runCatching { proxy.connectedDevices }.getOrDefault(emptyList())
                    stateRepo.update { s -> s.copy(connectedBt = s.connectedBt + devices.associate { it.address to deviceName(it) }) }
                    adapter.closeProfileProxy(p, proxy)
                }
                override fun onServiceDisconnected(p: Int) = Unit
            }, profile)
        }
    }

    /* ───────────── Custom intents (Event trigger) ───────────── */

    private fun updateIntentReceiver(actions: Set<String>) {
        if (actions == registeredIntentActions) return
        intentReceiver?.let { runCatching { unregisterReceiver(it) } }
        intentReceiver = null
        if (actions.isNotEmpty()) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    val extras = intent.extras
                    @Suppress("DEPRECATION")
                    val map = extras?.keySet()?.associateWith { key -> extras.get(key)?.toString().orEmpty() }.orEmpty()
                    stateRepo.emit(DeviceEvent.IntentReceived(intent.action.orEmpty(), map))
                }
            }
            val filter = IntentFilter().apply { actions.forEach(::addAction) }
            ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
            intentReceiver = receiver
        }
        registeredIntentActions = actions
    }

    /* ───────────── Location (geofence) ───────────── */

    @SuppressLint("MissingPermission")
    private fun updateLocationListening(needed: Boolean) {
        val permitted = permissionManager.isGranted(FlowPermission.LOCATION)
        if (needed && permitted && !locationListening) {
            val provider = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                locationManager.hasProvider(LocationManager.FUSED_PROVIDER)
            ) LocationManager.FUSED_PROVIDER else LocationManager.NETWORK_PROVIDER
            runCatching {
                locationManager.requestLocationUpdates(provider, LOCATION_INTERVAL_MS, 0f, locationListener, Looper.getMainLooper())
                locationManager.getLastKnownLocation(provider)?.let(locationListener::onLocationChanged)
                locationListening = true
            }.onFailure { Log.w(TAG, "Location updates failed", it) }
        } else if ((!needed || !permitted) && locationListening) {
            locationManager.removeUpdates(locationListener)
            locationListening = false
        }
    }

    /** A rough cell-tower fix can be a kilometre off, which would look like leaving home. */
    private fun onPosition(location: Location) {
        if (location.hasAccuracy() && location.accuracy > MAX_POSITION_ERROR_M) return
        lastPositionAt = SystemClock.elapsedRealtime()
        stateRepo.update { it.copy(latitude = location.latitude, longitude = location.longitude) }
    }

    /** Asks GPS only when the battery-friendly position has been missing for a while. */
    private fun checkPositionIsFresh() {
        val now = SystemClock.elapsedRealtime()
        if (!locationListening || now - lastPositionAt < POSITION_STALE_MS || now - lastGpsAt < POSITION_STALE_MS) return
        lastGpsAt = now
        scope.launch { homeLocator.gps()?.let(::onPosition) }
    }

    /* ───────────── Mobile signal ───────────── */

    /**
     * Watches bars and network registration: a phone can show bars and still be out of service.
     * Neither needs a permission. It only runs while a rule uses it.
     */
    @Suppress("DEPRECATION") // PhoneStateListener is the only option below Android 12.
    private fun updateSignalWatch(needed: Boolean) {
        if (needed == (stopSignalWatch != null)) return
        if (!needed) {
            stopSignalWatch?.invoke()
            stopSignalWatch = null
            stateRepo.update { it.copy(signalLostSince = null) }
            return
        }
        stopSignalWatch = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val callback = object : TelephonyCallback(), TelephonyCallback.SignalStrengthsListener, TelephonyCallback.ServiceStateListener {
                override fun onSignalStrengthsChanged(strength: SignalStrength) = onSignal(level = strength.level)
                override fun onServiceStateChanged(serviceState: ServiceState) = onSignal(service = serviceState.state)
            }
            telephony.registerTelephonyCallback(mainExecutor, callback);
            { telephony.unregisterTelephonyCallback(callback) }
        } else {
            val listener = object : PhoneStateListener() {
                @Deprecated("Deprecated in Java")
                override fun onSignalStrengthsChanged(strength: SignalStrength) = onSignal(level = strength.level)
                @Deprecated("Deprecated in Java")
                override fun onServiceStateChanged(serviceState: ServiceState) = onSignal(service = serviceState.state)
            }
            telephony.listen(listener, PhoneStateListener.LISTEN_SIGNAL_STRENGTHS or PhoneStateListener.LISTEN_SERVICE_STATE);
            { telephony.listen(listener, PhoneStateListener.LISTEN_NONE) }
        }
    }

    private fun onSignal(level: Int = signalLevel, service: Int = serviceState) {
        signalLevel = level
        serviceState = service
        val radioOff = Settings.Global.getInt(contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        val noNetwork = service == ServiceState.STATE_OUT_OF_SERVICE || service == ServiceState.STATE_EMERGENCY_ONLY
        val lost = (level == 0 || noNetwork) && !radioOff && telephony.simState == TelephonyManager.SIM_STATE_READY
        val since = stateRepo.state.value.signalLostSince
        if (lost == (since != null)) return
        stateRepo.update { it.copy(signalLostSince = if (lost) System.currentTimeMillis() else null) }
        if (lost) scheduleNextBoundary()
    }

    /* ───────────── Foreground app (UsageStats fallback) ───────────── */

    private fun updateUsagePolling(needed: Boolean) {
        val shouldPoll = needed && FlowAccessibilityService.instance == null &&
            permissionManager.isGranted(FlowPermission.USAGE_STATS)
        if (shouldPoll && usagePollJob == null) {
            usagePollJob = scope.launch {
                while (isActive) {
                    if (stateRepo.state.value.screenOn) {
                        val pkg = withContext(Dispatchers.IO) { queryForegroundPackage() }
                        if (pkg != null && pkg != stateRepo.state.value.foregroundPackage) {
                            stateRepo.update { it.copy(foregroundPackage = pkg) }
                        }
                    }
                    delay(USAGE_POLL_MS)
                }
            }
        } else if (!shouldPoll) {
            usagePollJob?.cancel()
            usagePollJob = null
        }
    }

    private fun queryForegroundPackage(): String? {
        val usm = getSystemService(UsageStatsManager::class.java)
        val end = System.currentTimeMillis()
        val events = usm.queryEvents(end - 10_000, end)
        val event = UsageEvents.Event()
        var last: String? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) last = event.packageName
        }
        return last
    }

    /* ───────────── Calendar ───────────── */

    private suspend fun refreshCalendar() {
        val needed = rules.any { r -> r.enabled && r.condition.leaves().any { it is TriggerSpec.CalendarEvent } }
        if (!needed || !permissionManager.isGranted(FlowPermission.CALENDAR)) return
        val titles = withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val result = mutableListOf<String>()
            runCatching {
                CalendarContract.Instances.query(
                    contentResolver,
                    arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY),
                    now - 60_000, now + 60_000,
                )?.use { c ->
                    while (c.moveToNext()) {
                        val begin = c.getLong(1)
                        val end = c.getLong(2)
                        val allDay = c.getInt(3) == 1
                        if (!allDay && now in begin until end) c.getString(0)?.let(result::add)
                    }
                }
            }
            result
        }
        if (titles != stateRepo.state.value.activeCalendarTitles) stateRepo.update { it.copy(activeCalendarTitles = titles) }
    }

    private fun nextCalendarBoundary(now: Long): Long? {
        if (!permissionManager.isGranted(FlowPermission.CALENDAR)) return null
        var next: Long? = null
        runCatching {
            CalendarContract.Instances.query(
                contentResolver,
                arrayOf(CalendarContract.Instances.BEGIN, CalendarContract.Instances.END),
                now, now + 24 * 3_600_000L,
            )?.use { c ->
                while (c.moveToNext()) {
                    listOf(c.getLong(0), c.getLong(1)).filter { it > now }.forEach { t -> if (next == null || t < next!!) next = t }
                }
            }
        }
        return next
    }

    /* ───────────── Doze-proof scheduling ───────────── */

    /** Schedules one exact alarm for the nearest moment a time-based condition can flip. */
    private fun scheduleNextBoundary() {
        val now = System.currentTimeMillis()
        val state = stateRepo.state.value
        val enabledLeaves = rules.filter { it.enabled }.flatMap { it.condition.leaves() }
        val candidates = mutableListOf<Long>()

        enabledLeaves.filterIsInstance<TriggerSpec.TimeRange>().forEach { t ->
            candidates += nextMinuteOfDay(t.startMinute, now)
            candidates += nextMinuteOfDay(t.endMinute, now)
        }
        state.lockedSince?.let { since ->
            enabledLeaves.filterIsInstance<TriggerSpec.DeviceLocked>()
                .map { since + it.durationMs }
                .filter { it > now }
                .forEach { candidates += it }
        }
        state.signalLostSince?.let { since ->
            enabledLeaves.filterIsInstance<TriggerSpec.SignalLost>()
                .map { since + it.forSeconds * 1_000L }
                .filter { it > now }
                .forEach { candidates += it }
        }
        if (enabledLeaves.any { it is TriggerSpec.CalendarEvent }) nextCalendarBoundary(now)?.let { candidates += it }

        candidates.minOrNull()?.let { alarmScheduler.scheduleReevaluation(it + 500) }
    }

    private fun nextMinuteOfDay(minuteOfDay: Int, now: Long): Long {
        val zone = ZoneId.systemDefault()
        val today = LocalDateTime.now(zone).toLocalDate().atStartOfDay(zone).plusMinutes(minuteOfDay.toLong())
        val target = if (today.toInstant().toEpochMilli() > now) today else today.plusDays(1)
        return target.toInstant().toEpochMilli()
    }

    companion object {
        private const val TAG = "RuleEngineService"
        private const val USAGE_POLL_MS = 3_000L
        private const val LOCATION_INTERVAL_MS = 120_000L
        private const val POSITION_STALE_MS = 5 * 60_000L
        private const val MAX_POSITION_ERROR_M = 200f
        const val ACTION_START = "com.flowstate.app.action.START"
        const val ACTION_RUN_RULE = "com.flowstate.app.action.RUN_RULE"
        const val ACTION_REEVALUATE = "com.flowstate.app.action.REEVALUATE"
        const val ACTION_STOP = "com.flowstate.app.action.STOP"
        const val EXTRA_RULE_ID = "rule_id"

        @Volatile var isRunning: Boolean = false
            private set

        fun ensureRunning(context: Context) = start(context, ACTION_START)
        fun reevaluate(context: Context) = start(context, ACTION_REEVALUATE)
        fun runRule(context: Context, ruleId: Long) = start(context, ACTION_RUN_RULE) { putExtra(EXTRA_RULE_ID, ruleId) }

        private fun start(context: Context, action: String, extras: Intent.() -> Unit = {}) {
            val intent = Intent(context, RuleEngineService::class.java).setAction(action).apply(extras)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: IllegalStateException) {
                // ForegroundServiceStartNotAllowedException: started from a non-exempt background context.
                Log.w(TAG, "Cannot start engine from background", e)
            }
        }
    }
}
