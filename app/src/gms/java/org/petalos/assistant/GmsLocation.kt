package org.petalos.assistant

import android.content.Context
import android.location.Location
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.Tasks
import java.util.concurrent.TimeUnit

/**
 * Optional Google Play services bridge, compiled only with -PpetalGmsLocation=true. The main code
 * loads this by reflection, so the default build has no Play services dependency.
 */
object GmsLocation {
    @JvmStatic
    fun available(context: Context): Boolean = runCatching {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
    }.getOrDefault(false)

    @android.annotation.SuppressLint("MissingPermission")
    @JvmStatic
    fun current(context: Context, timeoutMs: Long): Location? {
        val tag = "PetalGms"
        val available = available(context)
        android.util.Log.i(tag, "available=$available")
        if (!available) return null
        val client = runCatching { LocationServices.getFusedLocationProviderClient(context) }.getOrNull() ?: return null
        // Cached fix first; it is instant when Play services already knows where we are.
        try {
            Tasks.await(client.lastLocation, 3, TimeUnit.SECONDS)?.let {
                android.util.Log.i(tag, "lastLocation acc=${it.accuracy}")
                return it
            }
        } catch (e: Throwable) { android.util.Log.i(tag, "lastLocation error: ${e.javaClass.simpleName} ${e.message}") }
        return try {
            val fresh = Tasks.await(client.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, null), timeoutMs, TimeUnit.MILLISECONDS)
            android.util.Log.i(tag, "getCurrentLocation=${fresh != null} acc=${fresh?.accuracy}")
            fresh
        } catch (e: Throwable) { android.util.Log.i(tag, "getCurrentLocation error: ${e.javaClass.simpleName} ${e.message}"); null }
    }
}
