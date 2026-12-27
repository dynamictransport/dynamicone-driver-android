package com.dynamictransport.dynamicone.core.mdm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.storage.StorageManager
import androidx.core.content.pm.PackageInfoCompat
import com.dynamictransport.dynamicone.core.common.AppLogger
import com.dynamictransport.dynamicone.core.common.IoDispatcher
import com.dynamictransport.dynamicone.core.network.RemoteException
import com.dynamictransport.dynamicone.domain.model.DeviceCommand
import com.dynamictransport.dynamicone.domain.model.DeviceCommandResult
import com.dynamictransport.dynamicone.domain.repository.DeviceManagementGateway
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Singleton

/** The payload of `app.install` (docs/29 §13.1). */
data class AppInstallRequest(
    /** The file in the office's list of other apps; a part of the download path. */
    val packageId: String,
    val packageName: String,
    val versionCode: Long,
    val sizeBytes: Long,
    /** 64 hex digits, lower case. */
    val sha256: String,
    /** The download is not one APK but the parts of a split app in one archive (`format` = `apks`). */
    val bundle: Boolean = false,
) {
    companion object {
        private val PACKAGE_ID = Regex("[0-9a-fA-F]{8}-?([0-9a-fA-F]{4}-?){3}[0-9a-fA-F]{12}")
        private val SHA_256 = Regex("[0-9a-fA-F]{64}")
        private val PACKAGE_NAME = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
        private const val MAX_PACKAGE_NAME_LENGTH = 255
        private const val FORMAT_APK = "apk"
        private const val FORMAT_APKS = "apks"

        /** Null for a missing or malformed payload. */
        fun from(payload: Map<String, String>): AppInstallRequest? {
            val packageId = payload["packageId"]?.trim()?.takeIf { PACKAGE_ID.matches(it) } ?: return null
            val packageName = payload["packageName"]?.trim()?.takeIf { it.length <= MAX_PACKAGE_NAME_LENGTH && PACKAGE_NAME.matches(it) } ?: return null
            val versionCode = payload["versionCode"]?.toLongOrNull()?.takeIf { it > 0 } ?: return null
            val sizeBytes = payload["sizeBytes"]?.toLongOrNull()?.takeIf { it > 0 } ?: return null
            val sha256 = payload["sha256"]?.trim()?.takeIf { SHA_256.matches(it) } ?: return null
            // A format this version does not know is not installed as if it were an APK.
            val bundle = when (payload["format"]?.trim()) {
                null, "", FORMAT_APK -> false
                FORMAT_APKS -> true
                else -> return null
            }
            return AppInstallRequest(packageId, packageName, versionCode, sizeBytes, sha256.lowercase(), bundle)
        }
    }
}

/** One APK file of an installation: the whole app, or one part of an app its maker ships in several files. */
class ApkPart(
    /** The file's name inside the installer's session; ends in `.apk`. */
    val name: String,
    val sizeBytes: Long,
    /** A new stream over the part's bytes; the caller closes it. */
    val open: () -> InputStream,
)

/**
 * The parts of a split app as the office's server hands them out (docs/29 §13.1, `format` = `apks`): a zip
 * archive whose entries are the APK files, stored without compression and without folders. The file is not
 * trusted: anything else in it and the whole archive is refused.
 */
class ApkBundle private constructor(private val zip: ZipFile, val parts: List<ApkPart>) : Closeable {

    override fun close() = zip.close()

    companion object {
        const val MAX_PARTS = 64
        private val PART_NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,99}\\.apk")

        /** Null when [file] is not such an archive. */
        fun open(file: File): ApkBundle? {
            val zip = try {
                ZipFile(file)
            } catch (_: IOException) {
                // ZipException included: not a zip at all.
                return null
            }
            val entries = zip.entries().toList()
            val names = entries.map { it.name }
            val valid = entries.size in 1..MAX_PARTS &&
                names.all(PART_NAME::matches) &&
                names.map { it.lowercase() }.distinct().size == names.size &&
                entries.all { !it.isDirectory && it.size > 0 } &&
                // Stored, not compressed: the parts together are never larger than the archive that was checked.
                entries.sumOf { it.size } <= file.length()
            if (!valid) {
                zip.close()
                return null
            }
            return ApkBundle(zip, entries.map { entry -> ApkPart(entry.name, entry.size) { zip.getInputStream(entry) } })
        }
    }
}

/** `PackageInstaller` and the facts about other apps behind an interface (docs/29 §13.1). */
interface AppPackageInstaller {
    /** The version of [packageName] on the phone, or null when it is not installed. */
    fun installedVersionCode(packageName: String): Long?

    /** Free bytes where the download and the installer's copy are written. */
    val freeBytes: Long

    /** A folder in the app's cache directory. */
    val downloadDirectory: File

    /**
     * Hands [parts] to the system's installer as the whole of [packageName], in one session, and commits. The
     * answer arrives later at [AppInstaller.onAnswer] with [commandId]; the parts are no longer read when the
     * call returns.
     * @return the session id.
     * @throws IOException when the session cannot be created or written.
     */
    fun install(commandId: String, packageName: String, parts: List<ApkPart>): Int

    fun abandon(sessionId: Int)
}

/**
 * `app.install` (docs/29 §13.1): another app from the office's list is downloaded, checked and handed to the
 * system's installer, which a device owner is not asked to confirm. Never this app: its own update is `app.update`.
 * Unlike that update the process lives on, so the command waits for the installer's answer.
 */
@Singleton
class AppInstaller @Inject constructor(
    private val installer: AppPackageInstaller,
    private val gateway: DeviceManagementGateway,
    private val catalog: PhoneAppCatalog,
    private val installBlock: AppInstallBlock,
    private val logger: AppLogger,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    /** The installer's answers this process waits for, by command id. */
    private val pending = ConcurrentHashMap<String, CompletableDeferred<AppInstallAnswer>>()

    /** Steps 2–8 of docs/29 §13.1; the caller has checked the device owner role. */
    suspend fun install(command: DeviceCommand): DeviceCommandResult {
        val request = AppInstallRequest.from(command.payload) ?: return DeviceCommandResult.failed(DeviceCommandExecutor.DETAIL_INVALID_PAYLOAD)
        if (request.packageName == catalog.ownPackage) return DeviceCommandResult.failed(AppUninstaller.DETAIL_PROTECTED)
        val installed = installer.installedVersionCode(request.packageName)
        if (installed != null && installed >= request.versionCode) return DeviceCommandResult.succeeded(DeviceCommandExecutor.DETAIL_ALREADY_INSTALLED)
        val file = File(installer.downloadDirectory, DOWNLOAD_FILE_NAME)
        return try {
            withContext(io) { download(request, file) } ?: handOver(command.id, request, file)
        } finally {
            file.delete()
        }
    }

    /** @return null when [file] is the announced APK, or why it is not there. */
    private suspend fun download(request: AppInstallRequest, file: File): DeviceCommandResult? {
        // A file a killed process left behind must not count as free space taken.
        file.delete()
        if (installer.freeBytes < request.sizeBytes * 2 + AppUpdater.SPACE_RESERVE_BYTES) return DeviceCommandResult.failed(DeviceCommandExecutor.DETAIL_NO_SPACE)
        try {
            installer.downloadDirectory.mkdirs()
            // One byte more than announced is enough to see that the file is not the announced one.
            gateway.downloadAppPackage(request.packageId, file, maxBytes = request.sizeBytes + 1)
        } catch (e: RemoteException) {
            logger.warn("app install download", e)
            return DeviceCommandResult.failed(DeviceCommandExecutor.DETAIL_DOWNLOAD_FAILED)
        } catch (e: IOException) {
            logger.warn("app install download", e)
            return DeviceCommandResult.failed(DeviceCommandExecutor.DETAIL_DOWNLOAD_FAILED)
        }
        if (file.length() != request.sizeBytes || sha256Hex(file) != request.sha256) {
            return DeviceCommandResult.failed(DeviceCommandExecutor.DETAIL_CHECKSUM_MISMATCH)
        }
        return null
    }

    /** One APK is the installation itself; a bundle is opened and stays open until the installer has its copy. */
    private suspend fun handOver(commandId: String, request: AppInstallRequest, file: File): DeviceCommandResult {
        if (!request.bundle) return handOver(commandId, request, listOf(ApkPart(SINGLE_PART_NAME, file.length()) { file.inputStream() }))
        val bundle = withContext(io) { ApkBundle.open(file) } ?: return installFailed(AppInstallAnswer.INVALID.reason)
        return bundle.use { handOver(commandId, request, it.parts) }
    }

    private suspend fun handOver(commandId: String, request: AppInstallRequest, parts: List<ApkPart>): DeviceCommandResult {
        val answer = CompletableDeferred<AppInstallAnswer>()
        pending[commandId] = answer
        // docs/29 §10: the install block holds the device owner too; it is back when this installation ended.
        installBlock.beginOwnUpdate()
        var session: Int? = null
        val answered = try {
            session = try {
                // The parts are copied into the installer's session.
                withContext(io) { installer.install(commandId, request.packageName, parts) }
            } catch (e: IOException) {
                logger.warn("app install session", e)
                return installFailed(AppInstallAnswer.STORAGE.reason)
            } catch (e: RuntimeException) {
                // SecurityException (role lost meanwhile) or a vendor's refusal.
                logger.warn("app install session", e)
                return installFailed(AppInstallAnswer.FAILURE.reason)
            }
            withTimeoutOrNull(AppUpdater.INSTALL_TIMEOUT_MILLIS) { answer.await() }
        } finally {
            pending.remove(commandId)
            installBlock.endOwnUpdate()
        }
        logger.event("app_install_answer", mapOf("answer" to (answered?.name ?: DeviceCommandExecutor.DETAIL_TIMEOUT)))
        // A prompt never shows on a managed phone, and a session nobody waits for must not install later.
        if (answered == null || answered == AppInstallAnswer.PENDING_USER_ACTION) abandon(session)
        return when (answered) {
            AppInstallAnswer.SUCCESS -> DeviceCommandResult.succeeded(DeviceCommandExecutor.DETAIL_INSTALLED)
            null -> installFailed(DeviceCommandExecutor.DETAIL_TIMEOUT)
            else -> installFailed(answered.reason)
        }
    }

    /** The system answered; an answer nobody waits for (the process restarted, the wait timed out) is dropped. */
    fun onAnswer(commandId: String, answer: AppInstallAnswer) {
        pending[commandId]?.complete(answer)
    }

    /** The process ended while the installer worked: the phone itself tells whether the app is there. */
    fun afterRestart(command: DeviceCommand): DeviceCommandResult {
        val request = AppInstallRequest.from(command.payload)
        val installed = request?.let { installer.installedVersionCode(it.packageName) }
        return if (request != null && installed != null && installed >= request.versionCode) {
            DeviceCommandResult.succeeded(DeviceCommandExecutor.DETAIL_INSTALLED)
        } else {
            DeviceCommandResult.failed(DeviceCommandExecutor.DETAIL_INTERRUPTED)
        }
    }

    private fun abandon(session: Int?) {
        if (session == null) return
        try {
            installer.abandon(session)
        } catch (e: RuntimeException) {
            // Already gone, or the installer finished it meanwhile.
            logger.warn("app install abandon", e)
        }
    }

    private fun installFailed(reason: String?) = DeviceCommandResult.failed(DeviceCommandExecutor.DETAIL_INSTALL_FAILED_PREFIX + reason)

    companion object {
        const val DOWNLOAD_FILE_NAME = "app-package.apk"
        const val SINGLE_PART_NAME = "base.apk"
    }
}

@Singleton
class AndroidAppPackageInstaller @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : AppPackageInstaller {

    override fun installedVersionCode(packageName: String): Long? {
        val info = try {
            // MATCH_UNINSTALLED_PACKAGES also finds an app that app control hid; FLAG_INSTALLED drops the truly removed.
            context.packageManager.getPackageInfo(packageName, PackageManager.MATCH_UNINSTALLED_PACKAGES)
        } catch (_: PackageManager.NameNotFoundException) {
            return null
        }
        val flags = info.applicationInfo?.flags ?: return null
        return if (flags and ApplicationInfo.FLAG_INSTALLED == 0) null else PackageInfoCompat.getLongVersionCode(info)
    }

    /** What the system can give this app, cached data it may clear included. */
    override val freeBytes: Long
        get() {
            val storage = context.getSystemService(StorageManager::class.java)
            return try {
                storage.getAllocatableBytes(storage.getUuidForPath(context.cacheDir))
            } catch (_: IOException) {
                context.cacheDir.usableSpace
            }
        }

    override val downloadDirectory: File get() = File(context.cacheDir, DOWNLOAD_DIRECTORY)

    override fun install(commandId: String, packageName: String, parts: List<ApkPart>): Int {
        val intent = Intent(context, AppInstallStatusReceiver::class.java)
            .setAction(ACTION_APP_INSTALL_STATUS)
            .putExtra(EXTRA_COMMAND_ID, commandId)
        return commitApkSession(context, packageName, parts, intent)
    }

    override fun abandon(sessionId: Int) = context.packageManager.packageInstaller.abandonSession(sessionId)

    companion object {
        const val ACTION_APP_INSTALL_STATUS = "com.dynamictransport.dynamicone.action.APP_INSTALL_STATUS"
        const val EXTRA_COMMAND_ID = "commandId"
        private const val DOWNLOAD_DIRECTORY = "app-package"
    }
}

/** The system installer's answer to an `app.install` session (docs/29 §13.1 step 8); not exported. */
@AndroidEntryPoint
class AppInstallStatusReceiver : BroadcastReceiver() {

    @Inject
    lateinit var installer: AppInstaller

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AndroidAppPackageInstaller.ACTION_APP_INSTALL_STATUS) return
        val commandId = intent.getStringExtra(AndroidAppPackageInstaller.EXTRA_COMMAND_ID) ?: return
        installer.onAnswer(commandId, AppInstallAnswer.fromInstallerStatus(intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)))
    }
}
