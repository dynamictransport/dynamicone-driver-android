package com.dynamictransport.dynamicone.core.mdm

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.content.IntentCompat
import androidx.core.content.pm.PackageInfoCompat
import com.dynamictransport.dynamicone.core.common.AppLogger
import com.dynamictransport.dynamicone.core.common.ApplicationScope
import com.dynamictransport.dynamicone.core.common.IoDispatcher
import com.dynamictransport.dynamicone.core.common.allocatableBytes
import com.dynamictransport.dynamicone.core.network.RemoteException
import com.dynamictransport.dynamicone.domain.model.DeviceCommand
import com.dynamictransport.dynamicone.domain.model.DeviceCommandResult
import com.dynamictransport.dynamicone.domain.repository.DeviceManagementGateway
import com.dynamictransport.dynamicone.domain.repository.DeviceManagementRepository
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/** SHA-256 of [file] as 64 hex digits, lower case; the file is read as a stream. */
internal fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/** The payload of `app.update` (docs/29 §5.1). */
data class AppUpdateRequest(
    val releaseId: String,
    val versionCode: Long,
    val sizeBytes: Long,
    /** 64 hex digits, lower case. */
    val sha256: String,
) {
    companion object {
        private val RELEASE_ID = Regex("[0-9a-fA-F]{8}-?([0-9a-fA-F]{4}-?){3}[0-9a-fA-F]{12}")
        private val SHA_256 = Regex("[0-9a-fA-F]{64}")

        /** Null for a missing or malformed payload. `versionName` is for people: the phone does not need it. */
        fun from(payload: Map<String, String>): AppUpdateRequest? {
            val releaseId = payload["releaseId"]?.trim()?.takeIf { RELEASE_ID.matches(it) } ?: return null
            val versionCode = payload["versionCode"]?.toLongOrNull()?.takeIf { it > 0 } ?: return null
            val sizeBytes = payload["sizeBytes"]?.toLongOrNull()?.takeIf { it > 0 } ?: return null
            val sha256 = payload["sha256"]?.trim()?.takeIf { SHA_256.matches(it) } ?: return null
            return AppUpdateRequest(releaseId, versionCode, sizeBytes, sha256.lowercase())
        }
    }
}

/** What the system's installer answered (docs/29 §5.1 step 8); [reason] is the text after `install_failed:`. */
enum class AppInstallAnswer(val reason: String?) {
    SUCCESS(null),
    ABORTED("aborted"),
    BLOCKED("blocked"),
    CONFLICT("conflict"),
    INCOMPATIBLE("incompatible"),
    INVALID("invalid"),
    STORAGE("storage"),
    FAILURE("failure"),

    /**
     * The installer wants the driver to confirm. A device owner never gets that answer and abandons the session; a
     * device that is not device owner shows the driver the installer's question (docs/29 §5.4).
     */
    PENDING_USER_ACTION("blocked"),
    ;

    companion object {
        /** [status] is `PackageInstaller.EXTRA_STATUS`. */
        fun fromInstallerStatus(status: Int): AppInstallAnswer = when (status) {
            PackageInstaller.STATUS_SUCCESS -> SUCCESS
            PackageInstaller.STATUS_PENDING_USER_ACTION -> PENDING_USER_ACTION
            PackageInstaller.STATUS_FAILURE_ABORTED -> ABORTED
            PackageInstaller.STATUS_FAILURE_BLOCKED -> BLOCKED
            PackageInstaller.STATUS_FAILURE_CONFLICT -> CONFLICT
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> INCOMPATIBLE
            PackageInstaller.STATUS_FAILURE_INVALID -> INVALID
            PackageInstaller.STATUS_FAILURE_STORAGE -> STORAGE
            else -> FAILURE
        }
    }
}

/** `PackageInstaller` and the facts about this installation behind an interface (docs/29 §5.1). */
interface AppUpdateInstaller {
    val installedVersionCode: Long

    /** Free bytes where the download and the installer's copy are written. */
    val freeBytes: Long

    /** A folder in the app's cache directory. */
    val downloadDirectory: File

    /**
     * Hands [apk] to the system's installer as an update of this app and commits. The answer arrives later at
     * [AppUpdater.onInstallerAnswer] with [commandId]; the file is no longer needed when the call returns.
     * @return the session id.
     * @throws IOException when the session cannot be created or written.
     */
    fun install(commandId: String, apk: File): Int

    fun abandon(sessionId: Int)

    /** Sessions of this app an earlier process left with the installer (docs/29 §5.4): nobody confirms them any more. */
    fun abandonLeftOver() = Unit
}

/** Tells the driver that an update waits for a tap (docs/29 §5.4); the question itself is the system installer's. */
interface AppUpdatePrompt {
    /** [confirm] opens the installer's question for the session of [commandId]. */
    fun show(commandId: String, confirm: Intent)

    fun dismiss()
}

/**
 * `app.update` (docs/29 §5): the office's APK is downloaded, checked and handed to the system's installer. Only the
 * app's own package is ever installed, one update at a time.
 */
@Singleton
class AppUpdater @Inject constructor(
    private val installer: AppUpdateInstaller,
    private val gateway: DeviceManagementGateway,
    private val ledger: DeviceCommandLedger,
    private val reporter: DeviceCommandReporter,
    private val scheduler: DeviceCheckInScheduler,
    private val installBlock: AppInstallBlock,
    private val prompt: AppUpdatePrompt,
    private val clock: Clock,
    private val logger: AppLogger,
    @param:ApplicationScope private val scope: CoroutineScope,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    private val lock = Any()

    /** The command whose update runs now: from the download until the installer answered or the wait timed out. */
    private var active: String? = null

    /** The running update is one the driver confirms (docs/29 §5.4); the wait for the tap ends at [askUntil]. */
    private var asking = false
    private var askUntil: Instant? = null
    private var sessionId: Int? = null
    private var timeout: Job? = null

    /** The update came with a check-in that has only seconds (a push): the worker's check-in runs it. */
    fun postpone() = scheduler.requestCheckIn()

    /**
     * Steps 2–7 of docs/29 §5.1.
     * @param askDriver the device is not device owner: the installer asks the driver, and the command waits for the
     * answer (docs/29 §5.4).
     * @return null when the installer has the package: the result is deferred (step 8).
     */
    suspend fun update(command: DeviceCommand, askDriver: Boolean = false): DeviceCommandResult? {
        val request = AppUpdateRequest.from(command.payload) ?: return DeviceCommandResult.failed(DeviceCommandExecutor.DETAIL_INVALID_PAYLOAD)
        if (installer.installedVersionCode >= request.versionCode) return DeviceCommandResult.succeeded(DeviceCommandExecutor.DETAIL_ALREADY_INSTALLED)
        synchronized(lock) {
            if (active != null) return DeviceCommandResult.failed(DeviceCommandExecutor.DETAIL_BUSY)
            active = command.id
            asking = askDriver
            askUntil = if (askDriver) command.expiresAt ?: clock.instant().plus(ASK_DRIVER_DEFAULT) else null
        }
        val result = try {
            downloadAndInstall(command.id, request)
        } catch (e: CancellationException) {
            release(command.id)
            throw e
        }
        if (result != null) release(command.id)
        return result
    }

    private suspend fun downloadAndInstall(commandId: String, request: AppUpdateRequest): DeviceCommandResult? = withContext(io) {
        val file = File(installer.downloadDirectory, DOWNLOAD_FILE_NAME)
        val part = File(installer.downloadDirectory, DOWNLOAD_PART_OF_FILE_NAME)
        val askDriver = synchronized(lock) { asking }
        // docs/29 §5.4: the file stays while the driver is asked, so a process that died meanwhile asks again
        // without a second download. docs/29 §5.1 step 5: a part stays when the connection was lost.
        var keep = false
        try {
            val kept = askDriver && file.length() == request.sizeBytes && sha256Hex(file) == request.sha256
            val resumable = !kept && file.length() in 1 until request.sizeBytes && part.names(request)
            // A file a killed process left behind must not count as free space taken, unless it is continued.
            if (!kept && !resumable) file.delete()
            val missing = request.sizeBytes - if (kept || resumable) file.length() else 0L
            val needed = missing + request.sizeBytes + SPACE_RESERVE_BYTES
            if (installer.freeBytes < needed) return@withContext DeviceCommandResult.failed(DeviceCommandExecutor.DETAIL_NO_SPACE)
            if (!kept) {
                try {
                    installer.downloadDirectory.mkdirs()
                    part.writeText(request.sha256.lowercase())
                } catch (e: IOException) {
                    logger.warn("app update download", e)
                    return@withContext DeviceCommandResult.failed(DeviceCommandExecutor.DETAIL_DOWNLOAD_FAILED)
                }
                // From here a lost connection or a stopped check-in leaves the part for the next attempt.
                keep = true
                when (download(request, file)) {
                    Download.WHOLE -> keep = false
                    Download.PART -> return@withContext DeviceCommandResult.failed(DeviceCommandExecutor.DETAIL_DOWNLOAD_FAILED)
                    Download.NONE -> {
                        keep = false
                        return@withContext DeviceCommandResult.failed(DeviceCommandExecutor.DETAIL_DOWNLOAD_FAILED)
                    }
                }
            }
            if (file.length() != request.sizeBytes || sha256Hex(file) != request.sha256) {
                return@withContext DeviceCommandResult.failed(DeviceCommandExecutor.DETAIL_CHECKSUM_MISMATCH)
            }
            // docs/29 §10: the install block holds the device owner too. It comes back when this update is released.
            installBlock.beginOwnUpdate()
            if (askDriver) abandonLeftOver()
            val session = try {
                installer.install(commandId, file)
            } catch (e: IOException) {
                logger.warn("app update session", e)
                return@withContext installFailed(AppInstallAnswer.STORAGE.reason)
            } catch (e: RuntimeException) {
                // SecurityException (role lost meanwhile) or a vendor's refusal.
                logger.warn("app update session", e)
                return@withContext installFailed(AppInstallAnswer.FAILURE.reason)
            }
            keep = askDriver
            awaitAnswer(commandId, session)
            null
        } finally {
            if (!keep) {
                file.delete()
                part.delete()
            }
        }
    }

    /**
     * docs/29 §5.1 step 5. A lost connection is tried again at once, continuing the part already in [file], for as
     * long as the tries bring new bytes; the part then stays for the command's next delivery.
     */
    private suspend fun download(request: AppUpdateRequest, file: File): Download {
        var tries = 0
        var stalled = 0
        while (true) {
            val before = file.length()
            try {
                // One byte more than announced is enough to see that the file is not the announced one.
                gateway.downloadAppRelease(request.releaseId, file, maxBytes = request.sizeBytes + 1)
                return Download.WHOLE
            } catch (e: RemoteException.Offline) {
                logger.warn("app update download", e)
                val now = file.length()
                tries++
                stalled = if (now > before) 0 else stalled + 1
                // A shorter file than before: the server sent the whole file again instead of the rest (it does not
                // know ranges yet), so another try would only spend the SIM's data on the same first bytes.
                if (now < before || tries >= DOWNLOAD_MAX_TRIES || stalled >= DOWNLOAD_MAX_STALLED_TRIES) return Download.PART
                delay(DOWNLOAD_RETRY_PAUSE_MILLIS)
            } catch (e: RemoteException) {
                logger.warn("app update download", e)
                return Download.NONE
            } catch (e: IOException) {
                logger.warn("app update download", e)
                return Download.NONE
            }
        }
    }

    private enum class Download {
        /** The server's answer arrived to its end; whether it is the announced file is step 6. */
        WHOLE,

        /** The connection was lost: what arrived stays for the next try. */
        PART,

        /** The file cannot be had (the release is gone, the device is retired, the disk fails): nothing is kept. */
        NONE,
    }

    /** The part in the download file belongs to the file [request] names. */
    private fun File.names(request: AppUpdateRequest): Boolean = try {
        readText().trim().equals(request.sha256, ignoreCase = true)
    } catch (_: IOException) {
        false
    }

    /** docs/29 §5.1 step 8: no answer within five minutes while the process is still alive. */
    private fun awaitAnswer(commandId: String, session: Int) {
        synchronized(lock) {
            // The installer may have answered already.
            if (active != commandId) return
            sessionId = session
            timeout = scope.launch {
                delay(INSTALL_TIMEOUT_MILLIS)
                // In a coroutine of its own: ending the wait cancels this one.
                scope.launch { onTimeout(commandId) }
            }
        }
    }

    private suspend fun onTimeout(commandId: String, reason: String = DeviceCommandExecutor.DETAIL_TIMEOUT) {
        val session = synchronized(lock) { sessionId.takeIf { active == commandId } }
        if (!release(commandId)) return
        session?.let(::abandon)
        finish(commandId, installFailed(reason))
    }

    /**
     * docs/29 §5.4: the installer waits for the driver. The driver is told, and the five minutes become the time
     * the command still lives.
     * @return false when this update is not one the driver confirms.
     */
    private fun askDriver(commandId: String, confirm: Intent?): Boolean {
        if (confirm == null) return false
        val wait = synchronized(lock) {
            if (active != commandId || !asking) return false
            val wait = Duration.between(clock.instant(), askUntil ?: clock.instant()).toMillis().coerceAtLeast(0)
            timeout?.cancel()
            timeout = scope.launch {
                delay(wait)
                scope.launch { onTimeout(commandId, DETAIL_NOT_CONFIRMED) }
            }
            wait
        }
        logger.event("app_update_ask_driver", mapOf("minutes" to (wait / 60_000).toString()))
        prompt.show(commandId, confirm)
        return true
    }

    /**
     * The system's installer answered, in this process or in one the answer itself started. After a successful
     * install this is the new version speaking.
     */
    suspend fun onInstallerAnswer(commandId: String, answer: AppInstallAnswer, session: Int?, confirm: Intent? = null) {
        if (answer == AppInstallAnswer.PENDING_USER_ACTION) {
            if (askDriver(commandId, confirm)) return
            session?.let(::abandon)
        }
        release(commandId)
        logger.event("app_update_answer", mapOf("answer" to answer.name))
        finish(
            commandId,
            if (answer == AppInstallAnswer.SUCCESS) DeviceCommandResult.succeeded(DeviceCommandExecutor.DETAIL_INSTALLED) else installFailed(answer.reason),
        )
    }

    /**
     * docs/29 §5.1 step 8: the command came back without a result and nothing waits for it in this process. The
     * update replaced the process when the installed version is the payload's or newer.
     */
    fun afterRestart(command: DeviceCommand): DeviceCommandResult {
        val request = AppUpdateRequest.from(command.payload)
        return if (request != null && installer.installedVersionCode >= request.versionCode) {
            leftOverFile().delete()
            DeviceCommandResult.succeeded(DeviceCommandExecutor.DETAIL_INSTALLED)
        } else {
            DeviceCommandResult.failed(DeviceCommandExecutor.DETAIL_INTERRUPTED)
        }
    }

    /**
     * docs/29 §5.4: the same on a device whose driver confirms the update. The process that asked is gone and the
     * update is not installed: the driver is asked again, from the file that was kept.
     * @return null when the command waits for the driver again.
     */
    suspend fun askAgainAfterRestart(command: DeviceCommand): DeviceCommandResult? {
        val request = AppUpdateRequest.from(command.payload)
        if (request == null || installer.installedVersionCode >= request.versionCode) return afterRestart(command)
        if (command.expiresAt?.isAfter(clock.instant()) == false) {
            leftOverFile().delete()
            abandonLeftOver()
            return installFailed(DETAIL_NOT_CONFIRMED)
        }
        return update(command, askDriver = true)
    }

    private fun leftOverFile() = File(installer.downloadDirectory, DOWNLOAD_FILE_NAME)

    private fun abandonLeftOver() {
        try {
            installer.abandonLeftOver()
        } catch (e: RuntimeException) {
            logger.warn("app update left-over sessions", e)
        }
    }

    /** Reports [result] unless the command is unknown here or was answered meanwhile (timeout, restart). */
    private suspend fun finish(commandId: String, result: DeviceCommandResult) {
        val handled = ledger.find(commandId) ?: return
        if (handled.result != null) return
        reporter.report(commandId, result)
        scheduler.requestCheckIn()
    }

    /** @return true when [commandId] was the running update. */
    private fun release(commandId: String): Boolean {
        val asked = synchronized(lock) {
            if (active != commandId) return false
            active = null
            sessionId = null
            timeout?.cancel()
            timeout = null
            asking.also {
                asking = false
                askUntil = null
            }
        }
        installBlock.endOwnUpdate()
        if (asked) {
            prompt.dismiss()
            leftOverFile().delete()
        }
        return true
    }

    private fun abandon(session: Int) {
        try {
            installer.abandon(session)
        } catch (e: RuntimeException) {
            // Already gone, or the installer finished it meanwhile.
            logger.warn("app update abandon", e)
        }
    }

    private fun installFailed(reason: String?) = DeviceCommandResult.failed(DeviceCommandExecutor.DETAIL_INSTALL_FAILED_PREFIX + reason)

    companion object {
        /** docs/29 §5.1 step 4: twice the APK (the download and the installer's copy) and 50 MB. */
        const val SPACE_RESERVE_BYTES = 50L * 1024 * 1024
        const val INSTALL_TIMEOUT_MILLIS = 5 * 60 * 1000L
        const val DOWNLOAD_FILE_NAME = "app-update.apk"

        /** Holds the SHA-256 of the file whose first bytes are in [DOWNLOAD_FILE_NAME]. */
        const val DOWNLOAD_PART_OF_FILE_NAME = "app-update.part-of"
        const val DOWNLOAD_MAX_TRIES = 20
        const val DOWNLOAD_MAX_STALLED_TRIES = 3
        const val DOWNLOAD_RETRY_PAUSE_MILLIS = 5_000L

        /** docs/29 §5.4: the driver did not answer the installer's question while the command lived. */
        const val DETAIL_NOT_CONFIRMED = "not_confirmed"

        /** The command's life (docs/29 §5.1) when the server did not say when it ends. */
        val ASK_DRIVER_DEFAULT: Duration = Duration.ofHours(24)
    }
}

@Singleton
class AndroidAppUpdateInstaller @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : AppUpdateInstaller {

    override val installedVersionCode: Long
        get() = PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(context.packageName, 0))

    /** What the system can give this app, cached data it may clear included. */
    override val freeBytes: Long
        get() {
            return try {
                context.allocatableBytes(context.cacheDir)
            } catch (_: IOException) {
                context.cacheDir.usableSpace
            }
        }

    override val downloadDirectory: File get() = File(context.cacheDir, DOWNLOAD_DIRECTORY)

    /** docs/29 §5.1 step 7. A device owner's session installs without a prompt. */
    override fun install(commandId: String, apk: File): Int {
        val intent = Intent(context, AppUpdateStatusReceiver::class.java)
            .setAction(ACTION_APP_UPDATE_STATUS)
            .putExtra(EXTRA_COMMAND_ID, commandId)
        return commitApkSession(context, context.packageName, apk, intent)
    }

    override fun abandon(sessionId: Int) = context.packageManager.packageInstaller.abandonSession(sessionId)

    override fun abandonLeftOver() {
        val packageInstaller = context.packageManager.packageInstaller
        packageInstaller.mySessions
            .filter { it.appPackageName == context.packageName }
            .forEach { runCatching { packageInstaller.abandonSession(it.sessionId) } }
    }

    companion object {
        const val ACTION_APP_UPDATE_STATUS = "com.dynamictransport.dynamicone.action.APP_UPDATE_STATUS"
        const val EXTRA_COMMAND_ID = "commandId"
        private const val DOWNLOAD_DIRECTORY = "app-update"
    }
}

/**
 * Hands [apk] to the system's installer as the whole of [packageName] and commits; the installer refuses a file of
 * another package. A device owner's session installs without a prompt. The answer goes to [statusReceiver].
 * @return the session id.
 * @throws IOException when the session cannot be created or written.
 */
internal fun commitApkSession(context: Context, packageName: String, apk: File, statusReceiver: Intent): Int =
    commitApkSession(context, packageName, listOf(ApkPart(AppInstaller.SINGLE_PART_NAME, apk.length()) { apk.inputStream() }), statusReceiver)

/**
 * The same for an app in several files (docs/29 §13.1): every part is written into one session, and the installer
 * takes them together as the whole of [packageName] or refuses them together.
 */
internal fun commitApkSession(context: Context, packageName: String, parts: List<ApkPart>, statusReceiver: Intent): Int {
    val packageInstaller = context.packageManager.packageInstaller
    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
        setAppPackageName(packageName)
        setSize(parts.sumOf { it.sizeBytes })
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
    }
    val sessionId = packageInstaller.createSession(params)
    try {
        packageInstaller.openSession(sessionId).use { session ->
            parts.forEach { part ->
                session.openWrite(part.name, 0, part.sizeBytes).use { output ->
                    part.open().use { it.copyTo(output) }
                    session.fsync(output)
                }
            }
            // The installer fills in its status extras: the intent must stay mutable on Android 12+.
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
            session.commit(PendingIntent.getBroadcast(context, sessionId, statusReceiver, flags).intentSender)
        }
    } catch (e: IOException) {
        runCatching { packageInstaller.abandonSession(sessionId) }
        throw e
    } catch (e: RuntimeException) {
        runCatching { packageInstaller.abandonSession(sessionId) }
        throw e
    }
    return sessionId
}

/** The system installer's answer to an `app.update` session (docs/29 §5.1 step 8); not exported. */
@AndroidEntryPoint
class AppUpdateStatusReceiver : BroadcastReceiver() {

    @Inject
    lateinit var updater: AppUpdater

    @Inject
    @ApplicationScope
    lateinit var scope: CoroutineScope

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AndroidAppUpdateInstaller.ACTION_APP_UPDATE_STATUS) return
        val commandId = intent.getStringExtra(AndroidAppUpdateInstaller.EXTRA_COMMAND_ID) ?: return
        val answer = AppInstallAnswer.fromInstallerStatus(intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE))
        val session = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, NO_SESSION).takeIf { it != NO_SESSION }
        // The installer's own question to the driver (docs/29 §5.4); only a device that is not device owner gets one.
        val confirm: Intent? = if (answer == AppInstallAnswer.PENDING_USER_ACTION) IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java) else null
        val pending = goAsync()
        scope.launch {
            try {
                updater.onInstallerAnswer(commandId, answer, session, confirm)
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        const val NO_SESSION = -1
    }
}

/**
 * The app was replaced by a new version (docs/29 §5.1 step 8): an enrolled phone checks in at once, whenever the last
 * check-in was, so the office sees the new version and the update command gets its result.
 */
@AndroidEntryPoint
class AppUpdatedReceiver : BroadcastReceiver() {

    @Inject
    lateinit var repository: DeviceManagementRepository

    @Inject
    lateinit var scheduler: DeviceCheckInScheduler

    @Inject
    @ApplicationScope
    lateinit var scope: CoroutineScope

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        scope.launch {
            try {
                if (repository.isEnrolled()) scheduler.requestCheckIn()
            } finally {
                pending.finish()
            }
        }
    }
}
