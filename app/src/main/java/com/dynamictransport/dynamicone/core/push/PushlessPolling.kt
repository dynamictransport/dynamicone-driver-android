package com.dynamictransport.dynamicone.core.push

import android.content.Context
import com.dynamictransport.dynamicone.core.common.AppLogger
import com.dynamictransport.dynamicone.core.common.ApplicationScope
import com.dynamictransport.dynamicone.core.mdm.DeviceCheckInScheduler
import com.dynamictransport.dynamicone.core.network.CellularLink
import com.dynamictransport.dynamicone.core.sync.DriverDaySync
import com.dynamictransport.dynamicone.domain.model.AppModule
import com.dynamictransport.dynamicone.domain.model.SessionState
import com.dynamictransport.dynamicone.domain.repository.AppInfo
import com.dynamictransport.dynamicone.domain.repository.AuthRepository
import com.dynamictransport.dynamicone.domain.repository.DeviceManagementRepository
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailabilityLight
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Whether a push can reach this device at all. It needs Google Play services, which the Android 6 vehicle tablets
 * (TomTom PRO 8275) do not have, and a build with the Firebase configuration.
 */
fun interface PushAvailability {
    fun isAvailable(): Boolean
}

@Singleton
class GooglePushAvailability @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val appInfo: AppInfo,
) : PushAvailability {

    override fun isAvailable(): Boolean = appInfo.isPushConfigured &&
        GoogleApiAvailabilityLight.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
}

/**
 * A device no push can reach asks instead: while the app's process lives, it does every minute what the pushes would
 * have told it to do. The office's commands come with a check-in (docs/29 §3.6), new messages with a read of the
 * inbox, a changed tachograph rest with a read of the driver's day (docs/16 §11). With the process gone, the periodic
 * check-in (docs/29 §3.2) still fetches the commands, and starts this again.
 *
 * A wake-up call (docs/25) and a road photo request (docs/24) can only be read by the id their push carries, so they
 * do not reach such a device (ASSUMPTIONS.md).
 *
 * The same holds for a phone on a Wi-Fi without internet (a camera's own network, docs/29 §21.4): the app itself is
 * online over mobile data, Google's push service is not. Such a phone asks for the office's commands every twenty
 * seconds, so a remote session request (90 seconds to answer) is seen in time.
 */
@Singleton
class PushlessPolling @Inject constructor(
    private val availability: PushAvailability,
    private val appInfo: AppInfo,
    private val authRepository: AuthRepository,
    private val deviceManagement: DeviceManagementRepository,
    private val deviceCheckIns: DeviceCheckInScheduler,
    private val messages: IncomingMessageHandler,
    private val driverDaySync: DriverDaySync,
    private val logger: AppLogger,
    @param:ApplicationScope private val scope: CoroutineScope,
    private val cellular: CellularLink = CellularLink { false },
) {
    private var started = false

    /** Does nothing in the demo, and nothing on a device a push can reach while its default network has internet. */
    fun start() {
        if (started || appInfo.isDemoMode) return
        started = true
        scope.launch {
            var round = 0
            while (true) {
                delay(FALLBACK_INTERVAL_MILLIS)
                round++
                val minute = round % ROUNDS_PER_INTERVAL == 0
                when {
                    !availability.isAvailable() -> if (minute) pollOnce()
                    cellular.isActive() -> pollOnce(commandsOnly = !minute)
                }
            }
        }
    }

    /** One round; a step that fails or takes too long never stops the next step or the next round. */
    suspend fun pollOnce(commandsOnly: Boolean = false) {
        if (appInfo.isDeviceManagementEnabled) {
            step("device commands") {
                if (!deviceManagement.isEnrolled()) return@step
                // Like a push: what does not finish in seconds (an app update) is left to the worker.
                val result = withTimeoutOrNull(STEP_TIMEOUT_MILLIS) { deviceManagement.checkIn(quick = true) }
                if (result == null) deviceCheckIns.requestCheckIn()
            }
        }
        if (commandsOnly) return
        val session = authRepository.sessionState.value as? SessionState.LoggedIn ?: return
        if (AppModule.DRIVER !in session.modules) return
        step("messages") { withTimeoutOrNull(STEP_TIMEOUT_MILLIS) { messages.onMessageSignal() } }
        if (appInfo.isDriverShiftEnabled) {
            step("driver day") { withTimeoutOrNull(STEP_TIMEOUT_MILLIS) { driverDaySync.refresh() } }
        }
    }

    private suspend fun step(name: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("pushless polling: $name", e)
        }
    }

    companion object {
        const val INTERVAL_MILLIS = 60_000L

        /** On a Wi-Fi without internet (docs/29 §21.4) the office's commands are asked for this often. */
        const val FALLBACK_INTERVAL_MILLIS = 20_000L
        private const val ROUNDS_PER_INTERVAL = (INTERVAL_MILLIS / FALLBACK_INTERVAL_MILLIS).toInt()
        const val STEP_TIMEOUT_MILLIS = 15_000L
    }
}
