package com.dynamictransport.dynamicone.core.mdm

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.dynamictransport.dynamicone.domain.model.DeviceLocation
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.Executor
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToLong

/** `LocationManager` behind an interface (docs/29 §6.4). No Play Services. */
interface DeviceLocationSource {
    /** A position read now, waiting up to [timeoutMillis]; null when there is none or the phone cannot ask (below Android 11). */
    suspend fun fresh(timeoutMillis: Long): DeviceLocation?

    /** The newest position the phone still remembers. */
    fun lastKnown(): DeviceLocation?
}

/**
 * Which position a check-in carries (docs/29 §6.4). A fix is read once and used for the check-ins of the next
 * minute: one contact with the office is up to three check-ins, and each must not wait for the satellites again.
 */
@Singleton
class DeviceLocator @Inject constructor(
    private val source: DeviceLocationSource,
    private val clock: Clock,
) {
    private val lock = Any()
    private var location: DeviceLocation? = null
    private var readAt: Instant? = null

    /** The fix of a `locate` command that no check-in has delivered yet. */
    private var pending = false

    /** The best position for a check-in: a new one (up to 10 seconds), else the newest the phone remembers. */
    suspend fun forCheckIn(): DeviceLocation? {
        synchronized(lock) {
            val recent = readAt?.let { Duration.between(it, clock.instant()).abs() <= REUSE } == true
            if (pending || recent) return location
        }
        return remember(source.fresh(CHECK_IN_TIMEOUT_MILLIS) ?: source.lastKnown(), pending = false)
    }

    /**
     * The `locate` command: a new fix (up to 20 seconds). A phone that cannot ask for one answers with a position
     * it read within the last two minutes. Null is `no_fix`.
     */
    suspend fun locate(): DeviceLocation? {
        val now = clock.instant()
        val fix = source.fresh(LOCATE_TIMEOUT_MILLIS)
            ?: source.lastKnown()?.takeIf { Duration.between(it.at, now).abs() <= RECENT_ENOUGH }
            ?: return null
        return remember(fix, pending = true)
    }

    /** A check-in with [delivered] reached the server. */
    fun onDelivered(delivered: DeviceLocation?) = synchronized(lock) {
        if (delivered != null && delivered == location) pending = false
    }

    /** Tracking was switched off: nothing read before is sent later. */
    fun forget() = synchronized(lock) {
        location = null
        readAt = null
        pending = false
    }

    private fun remember(fix: DeviceLocation?, pending: Boolean): DeviceLocation? = synchronized(lock) {
        location = fix
        readAt = clock.instant()
        this.pending = pending
        fix
    }

    companion object {
        const val CHECK_IN_TIMEOUT_MILLIS = 10_000L
        const val LOCATE_TIMEOUT_MILLIS = 20_000L
        val REUSE: Duration = Duration.ofMinutes(1)
        val RECENT_ENOUGH: Duration = Duration.ofMinutes(2)
    }
}

@Singleton
class AndroidDeviceLocationSource @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : DeviceLocationSource {

    private val manager: LocationManager? get() = context.getSystemService(LocationManager::class.java)

    override suspend fun fresh(timeoutMillis: Long): DeviceLocation? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !permitted()) return null
        val manager = manager ?: return null
        return try {
            // The passive provider never reads a position itself.
            val providers = manager.getProviders(true).filter { it != LocationManager.PASSIVE_PROVIDER }
            if (providers.isEmpty()) null else current(manager, providers, timeoutMillis)?.toDomain()
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            // A provider that went away between the list and the call.
            null
        }
    }

    /**
     * Every enabled provider is asked at once. The wait ends early with a fix good enough for a map; when the time
     * is up the most accurate answer so far counts.
     */
    @RequiresApi(Build.VERSION_CODES.R)
    @SuppressLint("MissingPermission") // Checked by permitted(); the device owner granted it to itself.
    private suspend fun current(manager: LocationManager, providers: List<String>, timeoutMillis: Long): Location? {
        var best: Location? = null
        val answers = Channel<Location?>(providers.size)
        val signal = CancellationSignal()
        try {
            withTimeoutOrNull(timeoutMillis) {
                providers.forEach { provider -> manager.getCurrentLocation(provider, signal, DIRECT) { answers.trySend(it) } }
                repeat(providers.size) {
                    val answer = answers.receive()
                    if (answer != null && isBetter(answer, best)) best = answer
                    if (best?.let { it.hasAccuracy() && it.accuracy <= GOOD_ENOUGH_METERS } == true) return@withTimeoutOrNull
                }
            }
        } finally {
            signal.cancel()
        }
        return best
    }

    @SuppressLint("MissingPermission")
    override fun lastKnown(): DeviceLocation? {
        if (!permitted()) return null
        val manager = manager ?: return null
        return try {
            manager.getProviders(true).mapNotNull { manager.getLastKnownLocation(it) }.maxByOrNull { it.time }?.toDomain()
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun permitted(): Boolean = LOCATION_PERMISSIONS.any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

    private fun isBetter(candidate: Location, current: Location?): Boolean = when {
        current == null -> true
        candidate.hasAccuracy() && current.hasAccuracy() -> candidate.accuracy < current.accuracy
        else -> candidate.hasAccuracy()
    }

    private fun Location.toDomain() = DeviceLocation(
        lat = latitude,
        lon = longitude,
        // One decimal is more than any phone knows.
        accuracyM = if (hasAccuracy()) (accuracy * 10.0).roundToLong() / 10.0 else null,
        at = Instant.ofEpochMilli(time).truncatedTo(ChronoUnit.SECONDS),
        speedKmh = if (hasSpeed()) (speed * 3.6 * 10.0).roundToLong() / 10.0 else null,
    )

    private companion object {
        val LOCATION_PERMISSIONS = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        val DIRECT = Executor { it.run() }
        const val GOOD_ENOUGH_METERS = 50f
    }
}
