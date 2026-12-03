package de.jw.einkaufsliste.feature.background

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import de.jw.einkaufsliste.core.geo.Movement
import de.jw.einkaufsliste.core.model.GeoPoint
import kotlinx.coroutines.delay
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

/** Where the user is ([here]) and, when two fixes could be taken, the [movement] that ended there. */
data class Located(val here: GeoPoint, val movement: Movement?)

/** Location permissions and one-shot fixes from the fused location provider. */
class LocationProvider(private val context: Context) {
    private val client: FusedLocationProviderClient by lazy {
        LocationServices.getFusedLocationProviderClient(context)
    }

    /** Precise or approximate location while the app is in use. */
    fun hasForegroundPermission(): Boolean =
        isGranted(Manifest.permission.ACCESS_FINE_LOCATION) || isGranted(Manifest.permission.ACCESS_COARSE_LOCATION)

    /** Precise location ("Genauer Standort"); geofences need it. */
    fun hasFinePermission(): Boolean = isGranted(Manifest.permission.ACCESS_FINE_LOCATION)

    /** ACCESS_BACKGROUND_LOCATION ("Immer zulassen"). */
    fun hasBackgroundPermission(): Boolean =
        hasForegroundPermission() && isGranted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)

    /** A current fix, or a recent last-known one; null without permission or when none is available in time. */
    suspend fun currentLocation(): GeoPoint? = currentFix()?.toGeoPoint()

    /**
     * Locates the user twice, [MOVEMENT_GAP_MS] apart, for the search pill along the way moved
     * and the speed estimate (see Movement). Needs precise location: approximate fixes jump by
     * more than a walk covers. Without it, or when the first precise fix fails, gives one
     * position: [fallback] (a fix the caller already has) or [currentLocation]; when only the
     * second fails, the first. Fixes that cannot tell a movement (too inaccurate, too far apart
     * in time, a jump) give the newer position without one. Null when no position is available.
     * Never throws except for cancellation.
     */
    suspend fun locateWithMovement(fallback: GeoPoint? = null): Located? {
        val first = if (hasFinePermission()) firstFix() else null
        if (first == null) {
            val here = fallback ?: currentLocation() ?: return null
            return Located(here, movement = null)
        }
        val start = first.toGeoPoint()
        // Too coarse to measure a movement from: no point in waiting for a second fix.
        if (!Movement.isUsable(first.accuracyMeters())) return Located(start, movement = null)
        val second = laterFix(first) ?: return Located(start, movement = null)
        val end = second.toGeoPoint()
        val seconds = (second.elapsedRealtimeNanos - first.elapsedRealtimeNanos) / NANOS_PER_SECOND
        return Located(end, Movement.between(start, end, seconds, first.accuracyMeters(), second.accuracyMeters()))
    }

    /**
     * The first fix of [locateWithMovement]. A cached fix too coarse to measure a movement with
     * (in the foreground service usually its last Wi-Fi or cell update, only a moment old) is
     * replaced by a newly computed GPS fix when one comes in time.
     */
    private suspend fun firstFix(): Location? {
        val fix = currentFix(precise = true) ?: return null
        if (Movement.isUsable(fix.accuracyMeters())) return fix
        val fresh = runLogging(TAG, "Fresh location failed") {
            freshFix(Priority.PRIORITY_HIGH_ACCURACY, maxAgeMillis = 0L)
        }
        return fresh?.takeIf { it.elapsedRealtimeNanos > fix.elapsedRealtimeNanos } ?: fix
    }

    /** A fresh precise fix [MOVEMENT_GAP_MS] after [first] (at once when [first] is that old), or null. */
    private suspend fun laterFix(first: Location): Location? {
        if (first.elapsedRealtimeNanos <= 0L) return null
        val waitMs = first.elapsedRealtimeNanos / NANOS_PER_MILLI + MOVEMENT_GAP_MS - SystemClock.elapsedRealtime()
        if (waitMs > 0) delay(waitMs.coerceAtMost(MOVEMENT_GAP_MS))
        if (!hasFinePermission()) return null
        val fix = runLogging(TAG, "Second location failed") {
            freshFix(Priority.PRIORITY_HIGH_ACCURACY, SECOND_FIX_MAX_AGE_MS)
        }
        return fix?.takeIf { it.elapsedRealtimeNanos > first.elapsedRealtimeNanos }
    }

    /**
     * Like [currentLocation], but returns the [Location] with its accuracy. [precise] asks for
     * GPS-level accuracy and accepts only younger cached fixes (to tell which shop the user is in).
     * Never throws except for cancellation.
     */
    suspend fun currentFix(precise: Boolean = false): Location? {
        if (!hasForegroundPermission()) return null
        val priority = if (precise) Priority.PRIORITY_HIGH_ACCURACY else Priority.PRIORITY_BALANCED_POWER_ACCURACY
        val maxAge = if (precise) PRECISE_MAX_AGE_MS else CURRENT_MAX_AGE_MS
        val lastMaxAge = if (precise) PRECISE_MAX_AGE_MS else LAST_KNOWN_MAX_AGE_MS
        runLogging(TAG, "Current location failed") { freshFix(priority, maxAge) }?.let { return it }
        return runLogging(TAG, "Last known location failed") { lastKnownFix(lastMaxAge) }
    }

    @SuppressLint("MissingPermission") // checked in currentFix; SecurityException is caught there
    private suspend fun freshFix(priority: Int, maxAgeMillis: Long): Location? {
        val request = CurrentLocationRequest.Builder()
            .setPriority(priority)
            .setMaxUpdateAgeMillis(maxAgeMillis)
            .setDurationMillis(FIX_DURATION_MS)
            .build()
        val cancellation = CancellationTokenSource()
        return try {
            withTimeoutOrNull(FIX_DURATION_MS + TIMEOUT_SLACK_MS) {
                client.getCurrentLocation(request, cancellation.token).await()
            }
        } finally {
            cancellation.cancel()
        }
    }

    @SuppressLint("MissingPermission") // checked in currentFix; SecurityException is caught there
    private suspend fun lastKnownFix(maxAgeMillis: Long): Location? {
        val last: Location = client.lastLocation.await() ?: return null
        val ageMillis = (SystemClock.elapsedRealtimeNanos() - last.elapsedRealtimeNanos) / NANOS_PER_MILLI
        return last.takeIf { ageMillis in 0..maxAgeMillis }
    }

    private fun isGranted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun Location.toGeoPoint() = GeoPoint(latitude, longitude)

    /** Accuracy radius in meters; NaN when the fix has none. */
    private fun Location.accuracyMeters(): Double = if (hasAccuracy()) accuracy.toDouble() else Double.NaN

    companion object {
        /** Time between the two fixes of [locateWithMovement]. */
        val MOVEMENT_GAP_MS: Long = TimeUnit.SECONDS.toMillis(30)

        private const val TAG = "LocationProvider"
        private const val NANOS_PER_MILLI = 1_000_000L
        private const val NANOS_PER_SECOND = 1_000_000_000.0

        /** The second fix must be this fresh, so it is not the first one again from the cache. */
        private val SECOND_FIX_MAX_AGE_MS: Long = TimeUnit.SECONDS.toMillis(5)
        private val FIX_DURATION_MS: Long = TimeUnit.SECONDS.toMillis(20)
        private val TIMEOUT_SLACK_MS: Long = TimeUnit.SECONDS.toMillis(5)
        private val CURRENT_MAX_AGE_MS: Long = TimeUnit.MINUTES.toMillis(2)
        private val LAST_KNOWN_MAX_AGE_MS: Long = TimeUnit.MINUTES.toMillis(10)
        private val PRECISE_MAX_AGE_MS: Long = TimeUnit.SECONDS.toMillis(30)
    }
}
