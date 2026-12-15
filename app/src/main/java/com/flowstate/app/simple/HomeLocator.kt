package com.flowstate.app.simple

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

sealed interface HomeFix {
    data class Found(val place: HomePlace) : HomeFix
    data object LocationOff : HomeFix
    data object NotFound : HomeFix
}

/** Reads the current position once, when the user says "this is my home". */
@Singleton
class HomeLocator @Inject constructor(@ApplicationContext private val context: Context) {

    suspend fun locate(): HomeFix {
        val manager = context.getSystemService(LocationManager::class.java)
        if (!manager.isLocationEnabled) return HomeFix.LocationOff
        val providers = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
        }.filter { manager.allProviders.contains(it) && manager.isProviderEnabled(it) }
        for (provider in providers) {
            val fix = withTimeoutOrNull(TIMEOUT_MS) { current(manager, provider) } ?: continue
            if (!fix.hasAccuracy() || fix.accuracy <= MAX_ERROR_METERS) return HomeFix.Found(HomePlace(fix.latitude, fix.longitude))
        }
        return HomeFix.NotFound
    }

    /** One GPS reading, for places where the battery-friendly network position is missing or too rough. */
    suspend fun gps(): Location? {
        val manager = context.getSystemService(LocationManager::class.java)
        val usable = LocationManager.GPS_PROVIDER in manager.allProviders && manager.isProviderEnabled(LocationManager.GPS_PROVIDER)
        return if (usable) withTimeoutOrNull(TIMEOUT_MS) { current(manager, LocationManager.GPS_PROVIDER) } else null
    }

    /** Only reached after the switch got its location permission. */
    @SuppressLint("MissingPermission")
    private suspend fun current(manager: LocationManager, provider: String): Location? = suspendCancellableCoroutine { cont ->
        val signal = CancellationSignal()
        cont.invokeOnCancellation { signal.cancel() }
        try {
            LocationManagerCompat.getCurrentLocation(manager, provider, signal, ContextCompat.getMainExecutor(context)) {
                if (cont.isActive) cont.resume(it)
            }
        } catch (e: SecurityException) {
            if (cont.isActive) cont.resume(null)
        }
    }

    private companion object {
        const val TIMEOUT_MS = 20_000L
        /** Tighter than the smallest home radius, or "home" could land next door to itself. */
        const val MAX_ERROR_METERS = 100f
    }
}
