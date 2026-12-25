package com.dynamictransport.dynamicone.core.mdm

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import com.dynamictransport.dynamicone.core.common.AppLogger
import com.dynamictransport.dynamicone.domain.model.DeviceCommand
import com.dynamictransport.dynamicone.domain.model.DeviceCommandResult
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** What the phone knows about an app the office wants removed (docs/29 §11). */
enum class AppRemovalState {
    /** Not on the phone, or not an app this app can see (only apps with a home-screen icon are). */
    NOT_INSTALLED,

    /** Came with the phone: Android does not remove it, it can only be hidden (docs/29 §8). */
    SYSTEM,

    REMOVABLE,
}

/** `PackageInstaller.uninstall` and the package facts behind an interface (docs/29 §11). */
interface AppRemover {
    fun state(packageName: String): AppRemovalState

    /**
     * Asks the system to remove [packageName]; a device owner is not asked to confirm. The answer arrives later at
     * [AppUninstaller.onAnswer] with [commandId].
     */
    fun uninstall(commandId: String, packageName: String)
}

/**
 * `app.uninstall` (docs/29 §11): the office removes one app from the phone, with its data. Never this app, the home
 * screen, the dialer or an app that came with the phone.
 */
@Singleton
class AppUninstaller @Inject constructor(
    private val remover: AppRemover,
    private val catalog: PhoneAppCatalog,
    private val controller: DevicePolicyController,
    private val logger: AppLogger,
) {
    /** The system's answers this process waits for, by command id. */
    private val pending = ConcurrentHashMap<String, CompletableDeferred<AppInstallAnswer>>()

    /** Steps 2–6 of docs/29 §11.1; the caller has checked the device owner role. */
    suspend fun uninstall(command: DeviceCommand): DeviceCommandResult {
        val packageName = packageName(command) ?: return DeviceCommandResult.failed(DeviceCommandExecutor.DETAIL_INVALID_PAYLOAD)
        if (packageName == catalog.ownPackage || packageName in catalog.protectedPackages()) return DeviceCommandResult.failed(DETAIL_PROTECTED)
        when (remover.state(packageName)) {
            AppRemovalState.NOT_INSTALLED -> return DeviceCommandResult.succeeded(DETAIL_NOT_INSTALLED)
            AppRemovalState.SYSTEM -> return DeviceCommandResult.failed(DETAIL_SYSTEM_APP)
            AppRemovalState.REMOVABLE -> Unit
        }
        // An app that app control hid (docs/29 §8) is shown first: the system removes what is installed for the user.
        // When the removal fails, the next check-in hides it again.
        if (controller.isApplicationHidden(packageName)) controller.setApplicationHidden(packageName, false)
        val answer = CompletableDeferred<AppInstallAnswer>()
        pending[command.id] = answer
        val answered = try {
            remover.uninstall(command.id, packageName)
            withTimeoutOrNull(UNINSTALL_TIMEOUT_MILLIS) { answer.await() }
        } finally {
            pending.remove(command.id)
        }
        logger.event("app_uninstall_answer", mapOf("answer" to (answered?.name ?: DeviceCommandExecutor.DETAIL_TIMEOUT)))
        return when (answered) {
            AppInstallAnswer.SUCCESS -> DeviceCommandResult.succeeded(DETAIL_UNINSTALLED)
            null -> uninstallFailed(DeviceCommandExecutor.DETAIL_TIMEOUT)
            else -> uninstallFailed(answered.reason)
        }
    }

    /** The system answered; an answer nobody waits for (the process restarted, the wait timed out) is dropped. */
    fun onAnswer(commandId: String, answer: AppInstallAnswer) {
        pending[commandId]?.complete(answer)
    }

    /** The process ended while the system worked: the phone itself tells whether the app is gone. */
    fun afterRestart(command: DeviceCommand): DeviceCommandResult {
        val packageName = packageName(command)
        return if (packageName != null && remover.state(packageName) == AppRemovalState.NOT_INSTALLED) {
            DeviceCommandResult.succeeded(DETAIL_UNINSTALLED)
        } else {
            DeviceCommandResult.failed(DeviceCommandExecutor.DETAIL_INTERRUPTED)
        }
    }

    private fun packageName(command: DeviceCommand): String? =
        command.payload["packageName"]?.trim()?.takeIf { it.length <= MAX_PACKAGE_NAME_LENGTH && PACKAGE_NAME.matches(it) }

    private fun uninstallFailed(reason: String?) = DeviceCommandResult.failed(DETAIL_UNINSTALL_FAILED_PREFIX + reason)

    companion object {
        /** A removal takes seconds; the check-in waits this long at most. */
        const val UNINSTALL_TIMEOUT_MILLIS = 60 * 1000L

        const val DETAIL_UNINSTALLED = "uninstalled"
        const val DETAIL_NOT_INSTALLED = "not_installed"
        const val DETAIL_SYSTEM_APP = "system_app"
        const val DETAIL_PROTECTED = "protected"

        /** Followed by `aborted`, `blocked`, `conflict`, `failure` or `timeout`. */
        const val DETAIL_UNINSTALL_FAILED_PREFIX = "uninstall_failed:"

        private const val MAX_PACKAGE_NAME_LENGTH = 255
        private val PACKAGE_NAME = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
    }
}

@Singleton
class AndroidAppRemover @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : AppRemover {

    override fun state(packageName: String): AppRemovalState {
        val app = try {
            // MATCH_UNINSTALLED_PACKAGES also finds an app that app control hid; FLAG_INSTALLED drops the truly removed.
            context.packageManager.getApplicationInfo(packageName, PackageManager.MATCH_UNINSTALLED_PACKAGES)
        } catch (_: PackageManager.NameNotFoundException) {
            return AppRemovalState.NOT_INSTALLED
        }
        return when {
            app.flags and ApplicationInfo.FLAG_INSTALLED == 0 -> AppRemovalState.NOT_INSTALLED
            app.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0 -> AppRemovalState.SYSTEM
            else -> AppRemovalState.REMOVABLE
        }
    }

    override fun uninstall(commandId: String, packageName: String) {
        val intent = Intent(context, AppUninstallStatusReceiver::class.java)
            .setAction(ACTION_APP_UNINSTALL_STATUS)
            .putExtra(EXTRA_COMMAND_ID, commandId)
        // The installer fills in its status extras: the intent must stay mutable on Android 12+.
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        context.packageManager.packageInstaller.uninstall(packageName, PendingIntent.getBroadcast(context, commandId.hashCode(), intent, flags).intentSender)
    }

    companion object {
        const val ACTION_APP_UNINSTALL_STATUS = "com.dynamictransport.dynamicone.action.APP_UNINSTALL_STATUS"
        const val EXTRA_COMMAND_ID = "commandId"
    }
}

/** The system's answer to an `app.uninstall` (docs/29 §11.1 step 6); not exported. */
@AndroidEntryPoint
class AppUninstallStatusReceiver : BroadcastReceiver() {

    @Inject
    lateinit var uninstaller: AppUninstaller

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AndroidAppRemover.ACTION_APP_UNINSTALL_STATUS) return
        val commandId = intent.getStringExtra(AndroidAppRemover.EXTRA_COMMAND_ID) ?: return
        // A device owner is never asked to confirm; a prompt counts as blocked, like for an update.
        uninstaller.onAnswer(commandId, AppInstallAnswer.fromInstallerStatus(intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)))
    }
}
