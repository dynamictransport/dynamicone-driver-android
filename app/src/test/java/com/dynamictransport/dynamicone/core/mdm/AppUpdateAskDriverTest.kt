package com.dynamictransport.dynamicone.core.mdm

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dynamictransport.dynamicone.domain.model.DeviceCommand
import com.dynamictransport.dynamicone.domain.model.DeviceCommandResult
import com.dynamictransport.dynamicone.domain.model.DeviceCommandTypes
import com.dynamictransport.dynamicone.testing.FakeAppUpdateInstaller
import com.dynamictransport.dynamicone.testing.FakeAppUpdatePrompt
import com.dynamictransport.dynamicone.testing.FakeDeviceAlerts
import com.dynamictransport.dynamicone.testing.FakeDeviceCheckInScheduler
import com.dynamictransport.dynamicone.testing.FakeDeviceManagementGateway
import com.dynamictransport.dynamicone.testing.FakeDevicePolicyController
import com.dynamictransport.dynamicone.testing.FakeRemoteSessionCommands
import com.dynamictransport.dynamicone.testing.InMemoryPreferencesDataStore
import com.dynamictransport.dynamicone.testing.ManagedDeviceHarness
import com.dynamictransport.dynamicone.testing.MutableClock
import com.dynamictransport.dynamicone.testing.NoOpLogger
import com.dynamictransport.dynamicone.testing.appInstaller
import com.dynamictransport.dynamicone.testing.appUninstaller
import com.dynamictransport.dynamicone.testing.appUpdater
import com.dynamictransport.dynamicone.testing.command
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.time.Duration

/**
 * docs/29 §5.4: `app.update` on a device that is not device owner. The system's installer asks the driver, the
 * command waits for the answer while it lives, and a process that died meanwhile asks again without a second download.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class AppUpdateAskDriverTest {

    private val dataStore = InMemoryPreferencesDataStore()
    private val clock = MutableClock()
    private val gateway = FakeDeviceManagementGateway()
    private val policy = FakeDevicePolicyController(isDeviceOwner = false)
    private val installer = FakeAppUpdateInstaller(installedVersionCode = 4)
    private val scheduler = FakeDeviceCheckInScheduler()
    private val prompt = FakeAppUpdatePrompt()
    private val installBlock = AppInstallBlock(policy, NoOpLogger)

    /** Invented bytes standing in for the APK. */
    private val apk = ByteArray(5_000) { (it % 251).toByte() }

    /** Stands in for the installer's own question. */
    private val question = Intent("test.CONFIRM_INSTALL")

    private class Phone(val executor: DeviceCommandExecutor, val updater: AppUpdater)

    /** A new instance is the app after a restart: the stored ids, the kept file and the notification survive. */
    private fun TestScope.phone(): Phone {
        val ledger = DeviceCommandLedger(dataStore, clock)
        val updater = appUpdater(ledger, gateway, installer, scheduler, backgroundScope, installBlock, prompt, clock)
        val managed = ManagedDeviceHarness(DeviceManagementStateStore(dataStore), policy, gateway, clock)
        val executor = DeviceCommandExecutor(
            ledger, DeviceCommandReporter(ledger, gateway), policy, FakeDeviceAlerts(), FakeRemoteSessionCommands(), updater, appUninstaller(), appInstaller(),
            managed.settings, managed.checkIns, NoOpLogger,
        )
        return Phone(executor, updater)
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun update(id: String = "c-1"): DeviceCommand = command(
        id,
        DeviceCommandTypes.APP_UPDATE,
        mapOf(
            "releaseId" to RELEASE_ID,
            "versionCode" to "5",
            "versionName" to "0.4.0",
            "sizeBytes" to apk.size.toString(),
            "sha256" to sha256(apk),
        ),
    )

    private fun result(id: String): DeviceCommandResult = gateway.results.last { it.first == id }.second

    private fun downloadFile() = File(installer.downloadDirectory, AppUpdater.DOWNLOAD_FILE_NAME)

    private fun downloads() = gateway.calls.count { it.startsWith("download") }

    /** The update up to the installer's question. */
    private suspend fun TestScope.asked(): Phone {
        gateway.downloadBytes = apk
        val phone = phone()
        phone.executor.execute(listOf(update()))
        phone.updater.onInstallerAnswer("c-1", AppInstallAnswer.PENDING_USER_ACTION, FakeAppUpdateInstaller.SESSION_ID, question)
        return phone
    }

    @Test
    fun `without device owner the update is downloaded and the installer's question is shown to the driver`() = runTest {
        asked()

        assertEquals(1, downloads())
        assertEquals(1, installer.installs.size)
        assertEquals(listOf("c-1"), prompt.shown)
        // The command waits: nothing is reported, the session lives and the file is kept for a process that dies.
        assertTrue(gateway.results.isEmpty())
        assertTrue(installer.abandoned.isEmpty())
        assertTrue(downloadFile().exists())
    }

    @Test
    fun `the question stays past the installer's five minutes`() = runTest {
        asked()

        advanceTimeBy(AppUpdater.INSTALL_TIMEOUT_MILLIS * 3)
        runCurrent()

        assertTrue(gateway.results.isEmpty())
        assertEquals(0, prompt.dismissed)
    }

    @Test
    fun `the driver's yes installs - the notice goes and the file is deleted`() = runTest {
        val phone = asked()

        phone.updater.onInstallerAnswer("c-1", AppInstallAnswer.SUCCESS, FakeAppUpdateInstaller.SESSION_ID)

        assertEquals(DeviceCommandResult.succeeded("installed"), result("c-1"))
        assertEquals(1, prompt.dismissed)
        assertFalse(downloadFile().exists())
    }

    @Test
    fun `the driver's no is install_failed aborted and the notice goes`() = runTest {
        val phone = asked()

        phone.updater.onInstallerAnswer("c-1", AppInstallAnswer.ABORTED, FakeAppUpdateInstaller.SESSION_ID)

        assertEquals(DeviceCommandResult.failed("install_failed:aborted"), result("c-1"))
        assertEquals(1, prompt.dismissed)
        assertFalse(downloadFile().exists())
    }

    @Test
    fun `no answer while the command lives is install_failed not_confirmed and the session is abandoned`() = runTest {
        asked()
        // The test command lives for one hour.
        val life = Duration.ofHours(1).toMillis()

        advanceTimeBy(life - 1)
        runCurrent()
        assertTrue(gateway.results.isEmpty())
        advanceTimeBy(2)
        runCurrent()

        assertEquals(DeviceCommandResult.failed("install_failed:not_confirmed"), result("c-1"))
        assertEquals(listOf(FakeAppUpdateInstaller.SESSION_ID), installer.abandoned)
        assertEquals(1, prompt.dismissed)
        assertFalse(downloadFile().exists())
    }

    @Test
    fun `a question without the installer's screen cannot be shown and counts as blocked`() = runTest {
        gateway.downloadBytes = apk
        val phone = phone()
        phone.executor.execute(listOf(update()))

        phone.updater.onInstallerAnswer("c-1", AppInstallAnswer.PENDING_USER_ACTION, FakeAppUpdateInstaller.SESSION_ID, confirm = null)

        assertEquals(DeviceCommandResult.failed("install_failed:blocked"), result("c-1"))
        assertTrue(prompt.shown.isEmpty())
        assertEquals(listOf(FakeAppUpdateInstaller.SESSION_ID), installer.abandoned)
    }

    @Test
    fun `a process that died while the driver was asked asks again without a second download`() = runTest {
        asked()

        // The next check-in of a new process brings the command back: it is in the ledger without a result.
        val restarted = phone()
        assertEquals(0, restarted.executor.execute(listOf(update())))
        restarted.updater.onInstallerAnswer("c-1", AppInstallAnswer.PENDING_USER_ACTION, FakeAppUpdateInstaller.SESSION_ID, question)

        assertEquals(1, downloads())
        assertEquals(2, installer.installs.size)
        // The first process's session is nobody's any more.
        assertEquals(2, installer.leftOverAbandoned)
        assertEquals(listOf("c-1", "c-1"), prompt.shown)
        assertTrue(gateway.results.isEmpty())
        // And it waits in the new process: the check-in after that leaves it alone.
        assertEquals(0, restarted.executor.execute(listOf(update())))
        assertEquals(2, installer.installs.size)
    }

    @Test
    fun `after the driver's yes replaced the process the command is answered installed`() = runTest {
        asked()

        installer.installedVersionCode = 5
        assertEquals(1, phone().executor.execute(listOf(update())))

        assertEquals(DeviceCommandResult.succeeded("installed"), result("c-1"))
        assertEquals(1, installer.installs.size)
        assertFalse(downloadFile().exists())
    }

    @Test
    fun `a process that died and comes back after the command's life answers not_confirmed`() = runTest {
        asked()

        clock.now = clock.now.plus(Duration.ofHours(2))
        assertEquals(1, phone().executor.execute(listOf(update())))

        assertEquals(DeviceCommandResult.failed("install_failed:not_confirmed"), result("c-1"))
        assertEquals(1, installer.installs.size)
        assertFalse(downloadFile().exists())
    }

    @Test
    fun `a kept file that is not the announced one is downloaded again`() = runTest {
        asked()
        downloadFile().writeBytes(ByteArray(10))

        phone().executor.execute(listOf(update()))

        assertEquals(2, downloads())
        assertEquals(2, installer.installs.size)
    }

    private companion object {
        const val RELEASE_ID = "3f2b8c1e-1111-4222-8333-444455556666"
    }
}
