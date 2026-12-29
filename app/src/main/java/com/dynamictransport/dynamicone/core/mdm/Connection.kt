package com.dynamictransport.dynamicone.core.mdm

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.dynamictransport.dynamicone.core.common.AppLogger
import com.dynamictransport.dynamicone.core.common.ApplicationScope
import com.dynamictransport.dynamicone.core.network.RemoteException
import com.dynamictransport.dynamicone.domain.model.CellularConnection
import com.dynamictransport.dynamicone.domain.model.ConnectionOutage
import com.dynamictransport.dynamicone.domain.model.ConnectionReport
import com.dynamictransport.dynamicone.domain.model.ConnectionState
import com.dynamictransport.dynamicone.domain.model.ConnectionTransports
import com.dynamictransport.dynamicone.domain.model.OutageCauses
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** The device's connection as Android sees it at this moment (docs/29 §19.1). */
fun interface ConnectionReader {
    fun read(): ConnectionState
}

/** The connection part of a check-in (docs/29 §19). */
interface ConnectionReports {
    /** The connection now and the outages no check-in has delivered yet; null when the device cannot tell. */
    suspend fun pending(): ConnectionReport?

    /** The check-in with [report] reached the server after [roundTripMs]: its outages are not sent again. */
    suspend fun onDelivered(report: ConnectionReport?, roundTripMs: Long)

    /** The check-in did not get through. */
    suspend fun onFailed(error: RemoteException)

    object None : ConnectionReports {
        override suspend fun pending(): ConnectionReport? = null
        override suspend fun onDelivered(report: ConnectionReport?, roundTripMs: Long) = Unit
        override suspend fun onFailed(error: RemoteException) = Unit
    }
}

/** An outage that is still running. */
data class OpenOutage(val from: Instant, val cause: String)

/** What the device remembers about its outages: the one that is running and the ended ones no check-in delivered yet. */
data class ConnectionWatchState(val open: OpenOutage? = null, val ended: List<ConnectionOutage> = emptyList())

/** The rules of docs/29 §19.2, without Android. */
object OutageRule {

    /** An outage of the device's own network that is shorter is a change of cell or of network, not an outage. */
    val MIN_NETWORK_OUTAGE: Duration = Duration.ofSeconds(30)

    /** A device that stays offline for weeks keeps the newest outages. */
    const val MAX_PENDING_OUTAGES = 50

    /** Why a device in [state] has no internet. The switches a person set come first: they explain everything after them. */
    fun cause(state: ConnectionState): String {
        val cellular = state.cellular
        return when {
            state.airplaneMode -> OutageCauses.AIRPLANE_MODE
            state.transport != ConnectionTransports.NONE -> OutageCauses.NO_INTERNET
            cellular == null -> OutageCauses.NO_NETWORK
            cellular.simPresent == false -> OutageCauses.NO_SIM
            cellular.dataEnabled == false -> OutageCauses.MOBILE_DATA_OFF
            cellular.roaming == true && cellular.dataRoamingEnabled == false -> OutageCauses.DATA_ROAMING_OFF
            cellular.signalLevel == 0 -> OutageCauses.NO_SIGNAL
            else -> OutageCauses.NO_NETWORK
        }
    }

    /** The server did not answer although the device's internet works: nothing else makes a failed check-in the server's. */
    fun isServerFailure(error: RemoteException): Boolean =
        error is RemoteException.Offline || error is RemoteException.ServerUnavailable || error is RemoteException.ServerError

    /** [held] with its running outage ended at [at]. */
    fun end(held: ConnectionWatchState, at: Instant, newId: () -> String): ConnectionWatchState {
        val open = held.open ?: return held
        // A clock that was set back must not make an outage end before it began.
        val to = if (at.isBefore(open.from)) open.from else at
        val kept = open.cause == OutageCauses.SERVER_UNREACHABLE || Duration.between(open.from, to) >= MIN_NETWORK_OUTAGE
        val ended = if (kept) held.ended + ConnectionOutage(newId(), open.from, to, open.cause) else held.ended
        return ConnectionWatchState(open = null, ended = ended.takeLast(MAX_PENDING_OUTAGES))
    }

    /** [held] after the device was seen in [state] at [at]. */
    fun next(held: ConnectionWatchState, state: ConnectionState, at: Instant, newId: () -> String): ConnectionWatchState {
        val open = held.open
        return when {
            // A server outage ends with a check-in that works, not with a network that does.
            state.online -> if (open != null && open.cause != OutageCauses.SERVER_UNREACHABLE) end(held, at, newId) else held
            open == null -> held.copy(open = OpenOutage(at, cause(state)))
            open.cause == OutageCauses.SERVER_UNREACHABLE -> end(held, at, newId).copy(open = OpenOutage(at, cause(state)))
            // The cause is the one seen when the outage began.
            else -> held
        }
    }
}

/**
 * Writes down when an enrolled device has no internet and why (docs/29 §19). An outage is kept on the device and sent
 * with the next check-in that gets through: a device without internet has nothing to report with.
 */
@Singleton
class ConnectionWatch internal constructor(
    private val reader: ConnectionReader,
    private val state: DeviceManagementStateStore,
    private val clock: Clock,
    private val logger: AppLogger,
    private val newId: () -> String,
) : ConnectionReports {

    @Inject
    constructor(reader: ConnectionReader, state: DeviceManagementStateStore, clock: Clock, logger: AppLogger) :
        this(reader, state, clock, logger, { UUID.randomUUID().toString() })

    private val mutex = Mutex()

    @Volatile
    private var lastRoundTripMs: Long? = null

    /** Looks at the connection and writes down an outage that began or ended since the last look. */
    suspend fun observe() {
        mutex.withLock { look() }
    }

    override suspend fun pending(): ConnectionReport? = mutex.withLock {
        val now = look() ?: return null
        ConnectionReport(now, lastRoundTripMs, state.connectionWatch().ended)
    }

    override suspend fun onDelivered(report: ConnectionReport?, roundTripMs: Long) {
        lastRoundTripMs = roundTripMs.coerceAtLeast(0)
        val sent = report?.outages?.mapTo(mutableSetOf()) { it.id }.orEmpty()
        mutex.withLock {
            val held = state.connectionWatch()
            val delivered = held.copy(ended = held.ended.filterNot { it.id in sent })
            // The server answered: a server outage is over. The office hears of it with the next check-in.
            val next = if (delivered.open?.cause == OutageCauses.SERVER_UNREACHABLE) OutageRule.end(delivered, clock.instant(), newId) else delivered
            if (next != held) state.setConnectionWatch(next)
        }
    }

    override suspend fun onFailed(error: RemoteException) {
        if (!OutageRule.isServerFailure(error)) return
        mutex.withLock {
            val now = look() ?: return
            if (!now.online) return
            val held = state.connectionWatch()
            if (held.open != null) return
            state.setConnectionWatch(held.copy(open = OpenOutage(clock.instant(), OutageCauses.SERVER_UNREACHABLE)))
            logger.event("device_connection", mapOf("outage" to OutageCauses.SERVER_UNREACHABLE))
        }
    }

    private suspend fun look(): ConnectionState? {
        val seen = try {
            reader.read()
        } catch (e: RuntimeException) {
            // A vendor's connectivity or telephony service that refuses: reported, never fatal.
            logger.warn("connection read", e)
            return null
        }
        val held = state.connectionWatch()
        val next = OutageRule.next(held, seen, clock.instant(), newId)
        if (next != held) {
            state.setConnectionWatch(next)
            next.open?.takeIf { it != held.open }?.let { logger.event("device_connection", mapOf("outage" to it.cause)) }
        }
        return seen
    }
}

/** The mobile network generation of a `TelephonyManager.NETWORK_TYPE_*` value (docs/29 §19.1); null when unknown. */
@Suppress("DEPRECATION") // The old network types are still what an old network reports.
fun networkGeneration(networkType: Int): String? = when (networkType) {
    TelephonyManager.NETWORK_TYPE_GPRS,
    TelephonyManager.NETWORK_TYPE_EDGE,
    TelephonyManager.NETWORK_TYPE_CDMA,
    TelephonyManager.NETWORK_TYPE_1xRTT,
    TelephonyManager.NETWORK_TYPE_IDEN,
    TelephonyManager.NETWORK_TYPE_GSM,
    -> "2g"
    TelephonyManager.NETWORK_TYPE_UMTS,
    TelephonyManager.NETWORK_TYPE_EVDO_0,
    TelephonyManager.NETWORK_TYPE_EVDO_A,
    TelephonyManager.NETWORK_TYPE_EVDO_B,
    TelephonyManager.NETWORK_TYPE_HSDPA,
    TelephonyManager.NETWORK_TYPE_HSUPA,
    TelephonyManager.NETWORK_TYPE_HSPA,
    TelephonyManager.NETWORK_TYPE_EHRPD,
    TelephonyManager.NETWORK_TYPE_HSPAP,
    TelephonyManager.NETWORK_TYPE_TD_SCDMA,
    -> "3g"
    TelephonyManager.NETWORK_TYPE_LTE,
    TelephonyManager.NETWORK_TYPE_IWLAN,
    -> "4g"
    TelephonyManager.NETWORK_TYPE_NR -> "5g"
    else -> null
}

@Singleton
class AndroidConnectionReader @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : ConnectionReader {

    override fun read(): ConnectionState {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val capabilities = connectivity?.activeNetwork?.let(connectivity::getNetworkCapabilities)
        return ConnectionState(
            transport = when {
                capabilities == null || !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> ConnectionTransports.NONE
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> ConnectionTransports.WIFI
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> ConnectionTransports.CELLULAR
                else -> ConnectionTransports.OTHER
            },
            validated = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true,
            airplaneMode = Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0,
            cellular = cellular(),
        )
    }

    /** The SIM that carries the mobile data. Each value is asked for alone: a phone that refuses one still gives the others. */
    @SuppressLint("MissingPermission") // Every read is inside [quiet]: a refusal is an unknown value.
    private fun cellular(): CellularConnection? {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) return null
        val telephony = dataTelephony() ?: return null
        return CellularConnection(
            operator = quiet { telephony.networkOperatorName?.trim()?.takeIf { it.isNotEmpty() } },
            generation = quiet { generation(telephony) },
            signalLevel = quiet { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) telephony.signalStrength?.level?.coerceIn(0, MAX_SIGNAL_LEVEL) else null },
            roaming = quiet { telephony.isNetworkRoaming },
            dataEnabled = quiet { mobileDataSwitch(telephony) },
            dataRoamingEnabled = quiet { dataRoamingEnabled(telephony) },
            simPresent = quiet {
                when (telephony.simState) {
                    TelephonyManager.SIM_STATE_ABSENT -> false
                    TelephonyManager.SIM_STATE_READY -> true
                    else -> null
                }
            },
        )
    }

    private fun dataTelephony(): TelephonyManager? {
        val telephony = context.getSystemService(TelephonyManager::class.java) ?: return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return telephony
        val subscription = quiet { SubscriptionManager.getDefaultDataSubscriptionId() } ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID
        return if (subscription == SubscriptionManager.INVALID_SUBSCRIPTION_ID) telephony else quiet { telephony.createForSubscriptionId(subscription) } ?: telephony
    }

    /** Needs READ_PHONE_STATE, which only a device owner gives itself ([DevicePolicyApplier]). */
    @SuppressLint("MissingPermission")
    private fun generation(telephony: TelephonyManager): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return null
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return null
        return networkGeneration(telephony.dataNetworkType)
    }

    /**
     * The "mobile data" switch itself from Android 12 on: what the driver, and the app for them (§20), can switch
     * back on. Older phones only tell whether data is enabled at all.
     */
    @SuppressLint("MissingPermission") // Called inside [quiet].
    private fun mobileDataSwitch(telephony: TelephonyManager): Boolean? = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            quiet { telephony.isDataEnabledForReason(TelephonyManager.DATA_ENABLED_REASON_USER) } ?: telephony.isDataEnabled
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> telephony.isDataEnabled
        else -> null
    }

    /** The switch of the data SIM from Android 10 on; before that the phone's one setting. */
    @SuppressLint("MissingPermission") // Called inside [quiet].
    private fun dataRoamingEnabled(telephony: TelephonyManager): Boolean? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            telephony.isDataRoamingEnabled
        } else {
            Settings.Global.getInt(context.contentResolver, Settings.Global.DATA_ROAMING, -1).takeIf { it >= 0 }?.let { it != 0 }
        }

    /** A value the phone refuses to give is unknown, nothing more. */
    private inline fun <T> quiet(read: () -> T?): T? = try {
        read()
    } catch (_: RuntimeException) {
        null
    }

    private companion object {
        const val MAX_SIGNAL_LEVEL = 4
    }
}

/**
 * Tells [ConnectionWatch] when the device's network comes or goes (docs/29 §19.2). Runs while the device is enrolled
 * and the app's process lives; the check-in looks as well, so a change that was missed still ends in an outage.
 */
@Singleton
class ConnectionMonitor @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val watch: ConnectionWatch,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    private val changes = Channel<Unit>(Channel.CONFLATED)
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var job: Job? = null

    @Synchronized
    fun start() {
        // Before Android 7 there is no callback for the default network: the check-in's own look is all there is.
        if (callback != null || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return
        val listener = object : ConnectivityManager.NetworkCallback() {
            private var validated: Boolean? = null

            override fun onAvailable(network: Network) {
                changes.trySend(Unit)
            }

            override fun onLost(network: Network) {
                validated = null
                changes.trySend(Unit)
            }

            /** Called with every change of the signal: only the internet test's answer matters here. */
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                val now = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                if (now != validated) {
                    validated = now
                    changes.trySend(Unit)
                }
            }
        }
        try {
            connectivity.registerDefaultNetworkCallback(listener)
        } catch (_: RuntimeException) {
            // The system refused (too many callbacks, a vendor's service): the check-in's own look is left.
            return
        }
        callback = listener
        job = scope.launch {
            for (change in changes) {
                // The switches and the signal settle a moment after the network is gone.
                delay(SETTLE_MILLIS)
                watch.observe()
            }
        }
    }

    @Synchronized
    fun stop() {
        val listener = callback ?: return
        callback = null
        job?.cancel()
        job = null
        try {
            context.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(listener)
        } catch (_: RuntimeException) {
            // Already gone.
        }
    }

    private companion object {
        const val SETTLE_MILLIS = 3_000L
    }
}
