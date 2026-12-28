package com.dynamictransport.dynamicone.core.remote

import com.dynamictransport.dynamicone.core.common.AppLogger
import com.dynamictransport.dynamicone.core.common.ApplicationScope
import com.dynamictransport.dynamicone.core.mdm.DeviceCheckInScheduler
import com.dynamictransport.dynamicone.domain.repository.DeviceManagementRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** What the driver is asked while remote help is off on a device the office manages (docs/29 §4.3). */
data class RemoteControlGate(
    /** The service is off and the app could not switch it on by itself. */
    val missing: Boolean = false,
    /** The driver was sent to the system settings at least once and came back with the service still off. */
    val attempted: Boolean = false,
    /** The driver could not switch it on and goes on for now; asked again with the next start of the app. */
    val postponed: Boolean = false,
) {
    val visible: Boolean get() = missing && !postponed
    val canPostpone: Boolean get() = attempted
}

/**
 * Remote help stays on while the device is enrolled (docs/29 §4.3). The app switches its service on by itself, at
 * start and again the moment somebody switches it off, where it holds `WRITE_SECURE_SETTINGS`. Android gives that
 * permission over adb only, also to a device owner: on a device without it the driver is asked to switch the service
 * on ([gate]) and the office is told at once with a check-in.
 */
@Singleton
class RemoteControlGuard @Inject constructor(
    private val access: RemoteControlAccess,
    private val repository: DeviceManagementRepository,
    private val checkIns: DeviceCheckInScheduler,
    private val logger: AppLogger,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    private val state = MutableStateFlow(RemoteControlGate())
    val gate: StateFlow<RemoteControlGate> = state.asStateFlow()

    @Volatile
    private var enrolled = false

    /** What the office knows: null until the first look after the start of the app. */
    private var reported: Boolean? = null

    fun start() {
        scope.launch {
            combine(repository.enrolled, access.changes.onStart { emit(Unit) }) { enrolled, _ -> enrolled }.collect {
                enrolled = it
                check()
            }
        }
    }

    /** Back from the system settings, or the app came to the front: read what is switched on now. */
    fun refresh() = check()

    /**
     * The driver tapped "Turn on".
     * @return false when the system settings have to be opened for it.
     */
    fun onTurnOn(): Boolean {
        check()
        val on = !state.value.missing
        if (!on) state.update { it.copy(attempted = true) }
        return on
    }

    /** The driver cannot switch it on now (a phone whose settings refuse): the app is not kept from them. */
    fun onPostpone() {
        if (!state.value.canPostpone) return
        logger.event("remote_control_postponed")
        state.update { it.copy(postponed = true) }
    }

    @Synchronized
    private fun check() {
        val wanted = enrolled && access.isSupported
        if (wanted && !access.isEnabled && access.selfEnable()) logger.event("remote_control_restored")
        val enabled = access.isEnabled
        val missing = wanted && !enabled
        state.update { if (missing) it.copy(missing = true) else RemoteControlGate() }
        if (!enrolled) {
            reported = null
        } else if (reported != enabled) {
            // The first look only notes the state: the check-in of the app's start carries it anyway.
            if (reported != null) {
                logger.event("remote_control_changed", mapOf("enabled" to enabled.toString()))
                checkIns.requestCheckIn()
            }
            reported = enabled
        }
    }
}
