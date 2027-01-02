package com.dynamictransport.dynamicone.core.mdm

import com.dynamictransport.dynamicone.core.common.AppLogger
import com.dynamictransport.dynamicone.core.common.toInstantOrNull
import com.dynamictransport.dynamicone.core.network.RemoteException
import com.dynamictransport.dynamicone.domain.model.DeviceCommand
import com.dynamictransport.dynamicone.domain.model.DeviceCommandResult
import com.dynamictransport.dynamicone.domain.model.DeviceCommandTypes
import com.dynamictransport.dynamicone.domain.model.RemoteSessionRequest
import com.dynamictransport.dynamicone.domain.repository.DeviceManagementGateway
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.Collections
import javax.inject.Inject
import javax.inject.Singleton

/** Stores a command's result and sends it to the server (docs/29 §3.3). */
@Singleton
class DeviceCommandReporter @Inject constructor(
    private val ledger: DeviceCommandLedger,
    private val gateway: DeviceManagementGateway,
) {
    /** The result is kept first: when the post fails, the next check-in returns the command and it is posted again. */
    suspend fun report(commandId: String, result: DeviceCommandResult): Boolean {
        val trimmed = result.copy(detail = result.detail?.take(DeviceCommandResult.MAX_DETAIL_LENGTH))
        ledger.finish(commandId, trimmed)
        return post(commandId, trimmed)
    }

    suspend fun post(commandId: String, result: DeviceCommandResult): Boolean = try {
        gateway.postCommandResult(commandId, result)
        true
    } catch (e: CancellationException) {
        throw e
    } catch (_: RemoteException) {
        false
    }
}

/** How the driver's phone answered a `remoteSession.request`. */
enum class RemoteRequestOutcome {
    /** The consent screen is up; the command's result follows the driver's answer. */
    PROMPTED,

    /** Another request or session is running: this one was declined. */
    BUSY,

    /** The request was already over when it arrived: declined. */
    EXPIRED,
}

/** The remote session side of the commands (docs/29 §4), implemented by `core/remote`. */
interface RemoteSessionCommands {
    suspend fun request(request: RemoteSessionRequest): RemoteRequestOutcome

    /** The office closed [sessionId]: the stream stops if it is this session. */
    suspend fun end(sessionId: String)

    /** A request whose consent screen was lost with the process: the server hears a decline. */
    suspend fun declineUnanswered(sessionId: String)
}

/**
 * Runs the commands of a check-in (docs/29 §3.4). Every command id runs once: the id is stored before the command
 * starts, a command that comes back is only answered again with the stored result.
 */
@Singleton
class DeviceCommandExecutor @Inject constructor(
    private val ledger: DeviceCommandLedger,
    private val reporter: DeviceCommandReporter,
    private val policy: DevicePolicyController,
    private val alerts: DeviceAlerts,
    private val remoteSessions: RemoteSessionCommands,
    private val appUpdates: AppUpdater,
    private val appUninstalls: AppUninstaller,
    private val appInstalls: AppInstaller,
    private val managed: ManagedDeviceSettings,
    private val checkIns: DeviceCheckInSender,
    private val logger: AppLogger,
    private val accounts: AccountSessionCommands = AccountSessionCommands.Unavailable,
    private val prints: PrintCommands = PrintCommands.Unavailable,
) {
    /** Commands waiting in this process: for the driver (remote session consent) or for the system's installer. */
    private val waiting: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

    private sealed interface Outcome {
        data class Done(val result: DeviceCommandResult) : Outcome

        /** The result is reported later, by whoever finishes the command. */
        data object Deferred : Outcome

        /** Reported and executed by the handler itself. */
        data object Reported : Outcome
    }

    /**
     * @param quick the caller has only seconds (a push, docs/29 §3.6): a command that takes longer is left for the
     * check-in of the worker, which is asked for here.
     * @return how many commands were finished by this call; the caller checks in again when there were any.
     */
    suspend fun execute(commands: List<DeviceCommand>, quick: Boolean = false): Int {
        var finished = 0
        for (command in commands) {
            val handled = ledger.find(command.id)
            when {
                quick && handled == null && command.type in LONG_RUNNING -> appUpdates.postpone()
                handled?.result != null -> reporter.post(command.id, handled.result)
                handled != null -> if (command.id !in waiting) {
                    val result = interrupted(command)
                    if (result == null) {
                        waiting += command.id
                    } else {
                        reporter.report(command.id, result)
                        finished++
                    }
                }
                else -> {
                    ledger.begin(command.id, command.expiresAt)
                    logger.event("device_command", mapOf("type" to command.type))
                    val outcome = try {
                        run(command)
                    } catch (e: CancellationException) {
                        // The system stopped the check-in (docs/29 §5.1 step 5): the download starts again with the
                        // next one instead of being reported as interrupted.
                        // A print is not started again: paper may already be out. It answers `interrupted` (docs/29 §23.3).
                        if (command.type in LONG_RUNNING && command.type !in NEVER_REPEATED) withContext(NonCancellable) { ledger.forget(command.id) }
                        throw e
                    }
                    when (outcome) {
                        is Outcome.Done -> {
                            reporter.report(command.id, outcome.result)
                            finished++
                        }
                        Outcome.Reported -> finished++
                        Outcome.Deferred -> waiting += command.id
                    }
                }
            }
        }
        return finished
    }

    private suspend fun run(command: DeviceCommand): Outcome = try {
        when (command.type) {
            DeviceCommandTypes.SYNC -> Outcome.Done(DeviceCommandResult.succeeded())
            DeviceCommandTypes.RING -> Outcome.Done(ring(command))
            DeviceCommandTypes.MESSAGE -> Outcome.Done(message(command))
            DeviceCommandTypes.LOCK -> Outcome.Done(lock())
            DeviceCommandTypes.REBOOT -> reboot(command)
            DeviceCommandTypes.WIPE -> wipe(command)
            DeviceCommandTypes.REMOTE_SESSION_REQUEST -> remoteSessionRequest(command)
            DeviceCommandTypes.REMOTE_SESSION_END -> Outcome.Done(remoteSessionEnd(command))
            DeviceCommandTypes.APP_UPDATE -> appUpdate(command)
            DeviceCommandTypes.APP_UNINSTALL -> Outcome.Done(appUninstall(command))
            DeviceCommandTypes.APP_INSTALL -> Outcome.Done(appInstall(command))
            DeviceCommandTypes.APPS_REMOVE_UNLISTED -> Outcome.Done(removeUnlistedApps(command))
            DeviceCommandTypes.LOCATE -> Outcome.Done(locate())
            DeviceCommandTypes.ACCOUNT_SIGN_IN -> Outcome.Done(accountSignIn(command))
            DeviceCommandTypes.ACCOUNT_SIGN_OUT -> Outcome.Done(accountSignOut())
            // docs/29 §23: any enrolled device prints; the roles matter only for the Bluetooth permission.
            DeviceCommandTypes.PRINT_DOCUMENT -> Outcome.Done(prints.document(command))
            DeviceCommandTypes.PRINT_TEST -> Outcome.Done(prints.testPage())
            else -> Outcome.Done(DeviceCommandResult.unsupported(DETAIL_UNKNOWN_TYPE))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: SecurityException) {
        // The role the command needs was taken away between the check and the call.
        Outcome.Done(DeviceCommandResult.unsupported(e.javaClass.simpleName))
    } catch (e: RuntimeException) {
        logger.warn("device command ${command.type}", e)
        Outcome.Done(DeviceCommandResult.failed(e.javaClass.simpleName))
    }

    private fun ring(command: DeviceCommand): DeviceCommandResult {
        val seconds = (command.payload["seconds"]?.toDoubleOrNull()?.toInt() ?: DEFAULT_RING_SECONDS).coerceIn(MIN_RING_SECONDS, MAX_RING_SECONDS)
        return if (alerts.ring(seconds)) DeviceCommandResult.succeeded() else DeviceCommandResult.failed(DETAIL_NOTIFICATIONS_OFF)
    }

    private fun message(command: DeviceCommand): DeviceCommandResult {
        val title = command.payload["title"].orEmpty().trim()
        val body = command.payload["body"].orEmpty().trim()
        if (title.isEmpty() && body.isEmpty()) return DeviceCommandResult.failed(DETAIL_INVALID_PAYLOAD)
        return if (alerts.showMessage(command.id, title, body)) DeviceCommandResult.succeeded() else DeviceCommandResult.failed(DETAIL_NOTIFICATIONS_OFF)
    }

    private fun lock(): DeviceCommandResult {
        if (!policy.isDeviceOwner && !policy.isAdminActive) return DeviceCommandResult.unsupported(DETAIL_NOT_DEVICE_ADMIN)
        policy.lockNow()
        return DeviceCommandResult.succeeded()
    }

    /**
     * The restart ends the process before anything can be posted: `succeeded` is stored first and reaches the server
     * right after the call, or with the first check-in after the restart.
     */
    private suspend fun reboot(command: DeviceCommand): Outcome {
        if (!policy.isDeviceOwner) return Outcome.Done(DeviceCommandResult.unsupported(DETAIL_NOT_DEVICE_OWNER))
        if (!policy.canReboot) return Outcome.Done(DeviceCommandResult.unsupported(DETAIL_ANDROID_TOO_OLD))
        ledger.finish(command.id, DeviceCommandResult.succeeded())
        policy.reboot()
        return Outcome.Done(DeviceCommandResult.succeeded())
    }

    /** docs/29 §3.4: `succeeded` is posted first, then the phone is erased. */
    private suspend fun wipe(command: DeviceCommand): Outcome {
        if (!policy.isDeviceOwner) return Outcome.Done(DeviceCommandResult.unsupported(DETAIL_NOT_DEVICE_OWNER))
        reporter.report(command.id, DeviceCommandResult.succeeded())
        try {
            policy.wipeData()
        } catch (e: RuntimeException) {
            // The phone refused: the office must not believe it was erased.
            logger.warn("device wipe", e)
            reporter.report(command.id, DeviceCommandResult.failed(e.javaClass.simpleName))
        }
        return Outcome.Reported
    }

    private suspend fun remoteSessionRequest(command: DeviceCommand): Outcome {
        val sessionId = command.payload["sessionId"]?.takeIf { it.isNotBlank() }
        val expiresAt = (command.payload["expiresAt"]?.toInstantOrNull() ?: command.expiresAt)
        if (sessionId == null || expiresAt == null) return Outcome.Done(DeviceCommandResult.failed(DETAIL_INVALID_PAYLOAD))
        val request = RemoteSessionRequest(
            commandId = command.id,
            sessionId = sessionId,
            requestedBy = command.payload["requestedBy"]?.trim()?.takeIf { it.isNotEmpty() },
            expiresAt = expiresAt,
        )
        return when (remoteSessions.request(request)) {
            RemoteRequestOutcome.PROMPTED -> Outcome.Deferred
            RemoteRequestOutcome.BUSY -> Outcome.Done(DeviceCommandResult.succeeded(DETAIL_BUSY))
            RemoteRequestOutcome.EXPIRED -> Outcome.Done(DeviceCommandResult.succeeded(DETAIL_TIMEOUT))
        }
    }

    private suspend fun remoteSessionEnd(command: DeviceCommand): DeviceCommandResult {
        val sessionId = command.payload["sessionId"]?.takeIf { it.isNotBlank() } ?: return DeviceCommandResult.failed(DETAIL_INVALID_PAYLOAD)
        remoteSessions.end(sessionId)
        return DeviceCommandResult.succeeded()
    }

    /**
     * docs/29 §5.1: the payload, the download and the installer. A successful install replaces the process, so the
     * result is deferred once the installer has the package. A device that is not device owner cannot install by
     * itself: the installer asks the driver (docs/29 §5.4).
     */
    private suspend fun appUpdate(command: DeviceCommand): Outcome =
        appUpdates.update(command, askDriver = !policy.isDeviceOwner)?.let { Outcome.Done(it) } ?: Outcome.Deferred

    /** docs/29 §11.1: the device owner role first, then the payload and the system's answer, which the command waits for. */
    private suspend fun appUninstall(command: DeviceCommand): DeviceCommandResult {
        if (!policy.isDeviceOwner) return DeviceCommandResult.unsupported(DETAIL_NOT_DEVICE_OWNER)
        return appUninstalls.uninstall(command)
    }

    /** docs/29 §13.1: the device owner role first, then the payload, the download and the installer's answer. */
    private suspend fun appInstall(command: DeviceCommand): DeviceCommandResult {
        if (!policy.isDeviceOwner) return DeviceCommandResult.unsupported(DETAIL_NOT_DEVICE_OWNER)
        return appInstalls.install(command)
    }

    /** docs/29 §13.2: the device owner role first, then the office's list and one removal after the other. */
    private suspend fun removeUnlistedApps(command: DeviceCommand): DeviceCommandResult {
        if (!policy.isDeviceOwner) return DeviceCommandResult.unsupported(DETAIL_NOT_DEVICE_OWNER)
        return appUninstalls.removeUnlisted(command)
    }

    /**
     * docs/29 §6.4: a new fix, a check-in that carries it, then the result: the office reads the position as soon
     * as it sees `succeeded`.
     */
    private suspend fun locate(): DeviceCommandResult {
        if (!policy.isDeviceOwner) return DeviceCommandResult.unsupported(DETAIL_NOT_DEVICE_OWNER)
        if (!managed.tracksLocation()) return DeviceCommandResult.unsupported(DETAIL_LOCATION_OFF)
        managed.locate() ?: return DeviceCommandResult.failed(DETAIL_NO_FIX)
        try {
            checkIns.send()
        } catch (_: RemoteException) {
            // The fix is kept: the check-in that follows every finished command carries it.
        }
        return DeviceCommandResult.succeeded()
    }

    /**
     * docs/34 §3.1: the phone fetches the session itself. A sign-in that did not work is over: the session of a
     * command is handed out once, so the office sends a new command.
     */
    private suspend fun accountSignIn(command: DeviceCommand): DeviceCommandResult {
        val userId = command.payload["userId"]?.trim()?.takeIf { it.isNotEmpty() }
        return when (accounts.signIn(command.id, userId)) {
            AccountSignInOutcome.SIGNED_IN -> DeviceCommandResult.succeeded(DETAIL_SIGNED_IN)
            AccountSignInOutcome.ALREADY_SIGNED_IN -> DeviceCommandResult.succeeded(DETAIL_ALREADY_SIGNED_IN)
            AccountSignInOutcome.NO_APP_ACCESS -> DeviceCommandResult.failed(DETAIL_NO_APP_ACCESS)
            AccountSignInOutcome.OFFLINE -> DeviceCommandResult.failed(DETAIL_OFFLINE)
            AccountSignInOutcome.FAILED -> DeviceCommandResult.failed(DETAIL_SIGN_IN_FAILED)
        }
    }

    /** docs/34 §3.3. */
    private suspend fun accountSignOut(): DeviceCommandResult =
        DeviceCommandResult.succeeded(if (accounts.signOut()) DETAIL_SIGNED_OUT else DETAIL_NOT_SIGNED_IN)

    /**
     * The process ended while the command ran: it is not run a second time. An `app.update` ends the process when it
     * works (docs/29 §5.1 step 8): the installed version tells how it went.
     */
    private suspend fun interrupted(command: DeviceCommand): DeviceCommandResult? = when (command.type) {
        DeviceCommandTypes.REMOTE_SESSION_REQUEST -> {
            command.payload["sessionId"]?.takeIf { it.isNotBlank() }?.let { remoteSessions.declineUnanswered(it) }
            DeviceCommandResult.succeeded(DETAIL_TIMEOUT)
        }
        // Null: the driver is asked again and the command waits in this process (docs/29 §5.4).
        DeviceCommandTypes.APP_UPDATE -> if (policy.isDeviceOwner) appUpdates.afterRestart(command) else appUpdates.askAgainAfterRestart(command)
        DeviceCommandTypes.APP_UNINSTALL -> appUninstalls.afterRestart(command)
        DeviceCommandTypes.APP_INSTALL -> appInstalls.afterRestart(command)
        else -> DeviceCommandResult.failed(DETAIL_INTERRUPTED)
    }

    companion object {
        /**
         * Commands that do not fit a push's seconds: a download, waiting for the system to install or remove an app,
         * or a page going through the printer.
         */
        val LONG_RUNNING = setOf(
            DeviceCommandTypes.APP_UPDATE,
            DeviceCommandTypes.APP_UNINSTALL,
            DeviceCommandTypes.APP_INSTALL,
            DeviceCommandTypes.APPS_REMOVE_UNLISTED,
            DeviceCommandTypes.PRINT_DOCUMENT,
            DeviceCommandTypes.PRINT_TEST,
        )

        /** Long-running commands that a stopped check-in does not start over. */
        val NEVER_REPEATED = setOf(DeviceCommandTypes.PRINT_DOCUMENT, DeviceCommandTypes.PRINT_TEST)

        const val DEFAULT_RING_SECONDS = 60
        const val MIN_RING_SECONDS = 5
        const val MAX_RING_SECONDS = 600

        const val DETAIL_UNKNOWN_TYPE = "unknown_type"
        const val DETAIL_NOT_DEVICE_OWNER = "not_device_owner"

        /** The device's Android version cannot do it (an Android 6 tablet cannot be restarted by its owner). */
        const val DETAIL_ANDROID_TOO_OLD = "android_too_old"
        const val DETAIL_NOT_DEVICE_ADMIN = "not_device_admin"
        const val DETAIL_NOTIFICATIONS_OFF = "notifications_off"
        const val DETAIL_INVALID_PAYLOAD = "invalid_payload"
        const val DETAIL_INTERRUPTED = "interrupted"
        const val DETAIL_BUSY = "busy"
        const val DETAIL_TIMEOUT = "timeout"
        const val DETAIL_DECLINED = "declined"
        const val DETAIL_ACCEPTED = "accepted"

        // docs/29 §5.1
        const val DETAIL_ALREADY_INSTALLED = "already_installed"
        const val DETAIL_INSTALLED = "installed"
        const val DETAIL_NO_SPACE = "no_space"
        const val DETAIL_DOWNLOAD_FAILED = "download_failed"
        const val DETAIL_CHECKSUM_MISMATCH = "checksum_mismatch"

        // docs/29 §6.4
        const val DETAIL_LOCATION_OFF = "location_off"
        const val DETAIL_NO_FIX = "no_fix"

        // docs/34 §3
        const val DETAIL_SIGNED_IN = "signed_in"
        const val DETAIL_ALREADY_SIGNED_IN = "already_signed_in"
        const val DETAIL_NO_APP_ACCESS = "no_app_access"
        const val DETAIL_OFFLINE = "offline"
        const val DETAIL_SIGN_IN_FAILED = "sign_in_failed"
        const val DETAIL_SIGNED_OUT = "signed_out"
        const val DETAIL_NOT_SIGNED_IN = "not_signed_in"

        /** Followed by `aborted`, `blocked`, `conflict`, `incompatible`, `invalid`, `storage`, `failure` or `timeout`. */
        const val DETAIL_INSTALL_FAILED_PREFIX = "install_failed:"
    }
}
