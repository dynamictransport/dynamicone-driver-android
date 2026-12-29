package com.dynamictransport.dynamicone.core.mdm

import android.content.pm.PackageInstaller
import com.dynamictransport.dynamicone.core.network.RemoteException
import com.dynamictransport.dynamicone.domain.model.DeviceCommand
import com.dynamictransport.dynamicone.domain.model.DeviceCommandResult
import com.dynamictransport.dynamicone.domain.model.DeviceCommandTypes
import com.dynamictransport.dynamicone.testing.FakeAppUpdateInstaller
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
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * docs/29 §5.1: `app.update` in the contract's order, the deferred result, the installer's answers, and what the
 * phone says after the update replaced the process.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppUpdateTest {

    private val dataStore = InMemoryPreferencesDataStore()
    private val clock = MutableClock()
    private val gateway = FakeDeviceManagementGateway()
    private val policy = FakeDevicePolicyController()
    private val installer = FakeAppUpdateInstaller(installedVersionCode = 4)
    private val scheduler = FakeDeviceCheckInScheduler()

    /** One per process in the app; kept across [phone] here so a test can play the policy of the check-in. */
    private val installBlock = AppInstallBlock(policy, NoOpLogger)

    /** Invented bytes standing in for the APK. */
    private val apk = ByteArray(5_000) { (it % 251).toByte() }

    private class Phone(val executor: DeviceCommandExecutor, val updater: AppUpdater)

    /** A new instance is the app after a restart: only the stored ids survive. */
    private fun TestScope.phone(): Phone {
        val ledger = DeviceCommandLedger(dataStore, clock)
        val updater = appUpdater(ledger, gateway, installer, scheduler, backgroundScope, installBlock, io = UnconfinedTestDispatcher(testScheduler))
        val managed = ManagedDeviceHarness(DeviceManagementStateStore(dataStore), policy, gateway, clock)
        val executor = DeviceCommandExecutor(
            ledger, DeviceCommandReporter(ledger, gateway), policy, FakeDeviceAlerts(), FakeRemoteSessionCommands(), updater, appUninstaller(), appInstaller(),
            managed.settings, managed.checkIns, NoOpLogger,
        )
        return Phone(executor, updater)
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun update(
        id: String = "c-1",
        versionCode: String? = "5",
        sizeBytes: String? = apk.size.toString(),
        sha256: String? = sha256(apk).uppercase(),
        releaseId: String? = RELEASE_ID,
    ): DeviceCommand = command(
        id,
        DeviceCommandTypes.APP_UPDATE,
        listOfNotNull(
            releaseId?.let { "releaseId" to it },
            versionCode?.let { "versionCode" to it },
            "versionName" to "0.4.0",
            sizeBytes?.let { "sizeBytes" to it },
            sha256?.let { "sha256" to it },
        ).toMap(),
    )

    private fun result(id: String): DeviceCommandResult = gateway.results.last { it.first == id }.second

    private fun downloadFile() = File(installer.downloadDirectory, AppUpdater.DOWNLOAD_FILE_NAME)

    private fun partOfFile() = File(installer.downloadDirectory, AppUpdater.DOWNLOAD_PART_OF_FILE_NAME)

    private fun installFailed(reason: String) = DeviceCommandResult.failed("install_failed:$reason")

    @Test
    fun `a push has only seconds - the update is left for the worker's check-in and runs there`() = runTest {
        gateway.downloadBytes = apk
        val phone = phone()

        assertEquals(0, phone.executor.execute(listOf(update()), quick = true))

        assertEquals(1, scheduler.requests)
        assertTrue(gateway.calls.none { it.startsWith("download:") })
        assertTrue(gateway.results.isEmpty())

        // The worker's check-in brings the same command again.
        assertEquals(0, phone.executor.execute(listOf(update())))
        assertEquals(listOf("c-1"), installer.installs.map { it.first })
        assertTrue(gateway.results.isEmpty())
    }

    @Test
    fun `a check-in the system stopped during the download starts the update again instead of reporting interrupted`() = runTest {
        gateway.downloadBytes = apk
        gateway.downloadFailure = CancellationException("worker stopped")
        val phone = phone()

        assertTrue(runCatching { phone.executor.execute(listOf(update())) }.exceptionOrNull() is CancellationException)
        assertTrue(gateway.results.isEmpty())
        // The part stays: the next check-in continues it.
        assertEquals(apk.size / 2L, downloadFile().length())

        gateway.downloadFailure = null
        assertEquals(0, phone.executor.execute(listOf(update())))

        assertEquals(listOf(apk.size / 2), gateway.downloadStarts)
        assertEquals(listOf("c-1"), installer.installs.map { it.first })
        assertArrayEquals(apk, installer.installs.single().second)
        assertTrue(gateway.results.isEmpty())
    }

    @Test
    fun `the wire names are the contract's`() {
        assertEquals("app.update", DeviceCommandTypes.APP_UPDATE)
        assertEquals("already_installed", DeviceCommandExecutor.DETAIL_ALREADY_INSTALLED)
        assertEquals("installed", DeviceCommandExecutor.DETAIL_INSTALLED)
        assertEquals("no_space", DeviceCommandExecutor.DETAIL_NO_SPACE)
        assertEquals("download_failed", DeviceCommandExecutor.DETAIL_DOWNLOAD_FAILED)
        assertEquals("checksum_mismatch", DeviceCommandExecutor.DETAIL_CHECKSUM_MISMATCH)
        assertEquals("install_failed:", DeviceCommandExecutor.DETAIL_INSTALL_FAILED_PREFIX)
        assertEquals(5 * 60 * 1000L, AppUpdater.INSTALL_TIMEOUT_MILLIS)
    }

    @Test
    fun `a missing or malformed payload is invalid_payload and nothing is downloaded`() = runTest {
        // Newer than every payload here: the payload is judged before the installed version.
        installer.installedVersionCode = 9
        val broken = listOf(
            command("c-0", DeviceCommandTypes.APP_UPDATE),
            update("c-1", releaseId = null),
            update("c-2", releaseId = "../commands"),
            update("c-3", versionCode = null),
            update("c-4", versionCode = "five"),
            update("c-5", versionCode = "0"),
            update("c-6", sizeBytes = null),
            update("c-7", sizeBytes = "-1"),
            update("c-8", sha256 = null),
            update("c-9", sha256 = "abc123"),
            update("c-10", sha256 = "z".repeat(64)),
        )

        assertEquals(broken.size, phone().executor.execute(broken))

        broken.forEach { assertEquals(it.id, DeviceCommandResult.failed("invalid_payload"), result(it.id)) }
        assertFalse(gateway.calls.any { it.startsWith("download") })
    }

    @Test
    fun `the installed version or a newer one answers already_installed without a download`() = runTest {
        installer.installedVersionCode = 5

        phone().executor.execute(listOf(update("c-1", versionCode = "5"), update("c-2", versionCode = "4")))

        assertEquals(DeviceCommandResult.succeeded("already_installed"), result("c-1"))
        assertEquals(DeviceCommandResult.succeeded("already_installed"), result("c-2"))
        assertFalse(gateway.calls.any { it.startsWith("download") })
    }

    @Test
    fun `less free space than twice the file and 50 MB is no_space`() = runTest {
        gateway.downloadBytes = apk
        val needed = apk.size * 2L + 50L * 1024 * 1024
        installer.freeBytes = needed - 1

        phone().executor.execute(listOf(update("c-1")))

        assertEquals(DeviceCommandResult.failed("no_space"), result("c-1"))
        assertFalse(gateway.calls.any { it.startsWith("download") })

        // Exactly enough: the update goes on.
        installer.freeBytes = needed
        assertEquals(0, phone().executor.execute(listOf(update("c-2"))))
        assertEquals(listOf("c-2"), installer.installs.map { it.first })
    }

    @Test
    fun `an HTTP or disk error is download_failed and the partial file is deleted`() = runTest {
        gateway.downloadBytes = apk
        val phone = phone()

        gateway.downloadFailure = RemoteException.NotFound()
        phone.executor.execute(listOf(update("c-1")))
        assertFalse(downloadFile().exists())
        gateway.downloadFailure = IOException("disk")
        phone.executor.execute(listOf(update("c-2")))

        listOf("c-1", "c-2").forEach { assertEquals(DeviceCommandResult.failed("download_failed"), result(it)) }
        assertEquals(2, gateway.calls.count { it == "download:$RELEASE_ID" })
        assertFalse(downloadFile().exists())
        assertFalse(partOfFile().exists())
        assertTrue(installer.installs.isEmpty())
    }

    @Test
    fun `a lost connection is tried again at once and continues where it broke off`() = runTest {
        gateway.downloadBytes = apk
        gateway.downloadBreaksAfter += listOf(1_200, 1_300)

        assertEquals(0, phone().executor.execute(listOf(update())))

        assertEquals(listOf(0, 1_200, 2_500), gateway.downloadStarts)
        assertArrayEquals(apk, installer.installs.single().second)
        assertTrue(gateway.results.isEmpty())
    }

    @Test
    fun `tries that bring no new bytes end in download_failed and the part waits for the next delivery`() = runTest {
        gateway.downloadBytes = apk
        // Every try ends with the same first half.
        gateway.downloadFailure = RemoteException.Offline()
        val phone = phone()

        phone.executor.execute(listOf(update("c-1")))

        assertEquals(DeviceCommandResult.failed("download_failed"), result("c-1"))
        assertEquals(1 + AppUpdater.DOWNLOAD_MAX_STALLED_TRIES, gateway.calls.count { it == "download:$RELEASE_ID" })
        assertEquals(apk.size / 2L, downloadFile().length())
        assertTrue(installer.installs.isEmpty())

        // The server sends the command again later: only the second half is fetched.
        gateway.downloadFailure = null
        assertEquals(0, phone.executor.execute(listOf(update("c-2"))))

        assertEquals(listOf(apk.size / 2), gateway.downloadStarts)
        assertArrayEquals(apk, installer.installs.single().second)
        assertFalse(partOfFile().exists())
    }

    @Test
    fun `a server that sends the whole file again is not asked a third time`() = runTest {
        gateway.downloadBytes = apk
        gateway.downloadResumes = false
        gateway.downloadBreaksAfter += listOf(3_000, 1_000, 1_000)

        phone().executor.execute(listOf(update()))

        assertEquals(DeviceCommandResult.failed("download_failed"), result("c-1"))
        assertEquals(listOf(0, 0), gateway.downloadStarts)
        assertTrue(installer.installs.isEmpty())
    }

    @Test
    fun `the part of another file is not continued`() = runTest {
        gateway.downloadBytes = apk
        gateway.downloadFailure = RemoteException.Offline()
        val phone = phone()
        phone.executor.execute(listOf(update("c-1")))
        assertTrue(downloadFile().exists())

        val newer = ByteArray(6_000) { (it % 97).toByte() }
        gateway.downloadBytes = newer
        gateway.downloadFailure = null
        assertEquals(0, phone.executor.execute(listOf(update("c-2", versionCode = "6", sizeBytes = newer.size.toString(), sha256 = sha256(newer)))))

        assertEquals(listOf(0), gateway.downloadStarts)
        assertArrayEquals(newer, installer.installs.single().second)
    }

    @Test
    fun `a part that does not end in the announced file is checksum_mismatch and nothing is kept`() = runTest {
        gateway.downloadBytes = apk
        gateway.downloadFailure = RemoteException.Offline()
        val phone = phone()
        phone.executor.execute(listOf(update("c-1")))
        // The part on the disk is damaged before the rest arrives.
        downloadFile().writeBytes(ByteArray(apk.size / 2))

        gateway.downloadFailure = null
        gateway.downloadBytes = ByteArray(apk.size / 2) + apk.copyOfRange(apk.size / 2, apk.size)
        phone.executor.execute(listOf(update("c-2")))

        assertEquals(DeviceCommandResult.failed("checksum_mismatch"), result("c-2"))
        assertFalse(downloadFile().exists())
        assertFalse(partOfFile().exists())
        assertTrue(installer.installs.isEmpty())
    }

    @Test
    fun `the space check counts only what is still missing of a continued file`() = runTest {
        gateway.downloadBytes = apk
        gateway.downloadFailure = RemoteException.Offline()
        val phone = phone()
        phone.executor.execute(listOf(update("c-1")))

        gateway.downloadFailure = null
        // Half the file is there: half more, the installer's copy and the reserve are needed.
        installer.freeBytes = apk.size / 2 + apk.size + AppUpdater.SPACE_RESERVE_BYTES
        assertEquals(0, phone.executor.execute(listOf(update("c-2"))))

        assertEquals(listOf("c-2"), installer.installs.map { it.first })
    }

    @Test
    fun `another length or another SHA-256 is checksum_mismatch, the file is deleted and never installed`() = runTest {
        gateway.downloadBytes = apk
        val phone = phone()

        phone.executor.execute(
            listOf(
                update("c-1", sha256 = sha256(apk + 1)),
                update("c-2", sizeBytes = (apk.size + 1).toString()),
                // The server sends more than it announced: reading stops, the length gives it away.
                update("c-3", sizeBytes = (apk.size - 10).toString()),
            ),
        )

        listOf("c-1", "c-2", "c-3").forEach { assertEquals(DeviceCommandResult.failed("checksum_mismatch"), result(it)) }
        assertFalse(downloadFile().exists())
        assertTrue(installer.installs.isEmpty())
    }

    @Test
    fun `a verified file goes to the installer and the result is deferred`() = runTest {
        gateway.downloadBytes = apk
        val phone = phone()

        assertEquals(0, phone.executor.execute(listOf(update())))
        // The command comes back with every check-in: it neither runs again nor is answered while the installer works.
        assertEquals(0, phone.executor.execute(listOf(update())))

        assertEquals("c-1", installer.installs.single().first)
        assertArrayEquals(apk, installer.installs.single().second)
        assertEquals(1, gateway.calls.count { it.startsWith("download") })
        assertTrue(gateway.results.isEmpty())
        assertFalse(downloadFile().exists())
        assertEquals(0, scheduler.requests)
    }

    @Test
    fun `a session the installer cannot take is install_failed at once`() = runTest {
        gateway.downloadBytes = apk
        val phone = phone()

        installer.installFailure = IOException("no space left")
        phone.executor.execute(listOf(update("c-1")))
        installer.installFailure = SecurityException("not the owner")
        phone.executor.execute(listOf(update("c-2")))

        assertEquals(installFailed("storage"), result("c-1"))
        assertEquals(installFailed("failure"), result("c-2"))
        assertFalse(downloadFile().exists())
    }

    @Test
    fun `the installer's statuses map to the contract's reasons`() {
        val expected = mapOf(
            PackageInstaller.STATUS_SUCCESS to null,
            PackageInstaller.STATUS_FAILURE_ABORTED to "aborted",
            PackageInstaller.STATUS_FAILURE_BLOCKED to "blocked",
            PackageInstaller.STATUS_FAILURE_CONFLICT to "conflict",
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE to "incompatible",
            PackageInstaller.STATUS_FAILURE_INVALID to "invalid",
            PackageInstaller.STATUS_FAILURE_STORAGE to "storage",
            PackageInstaller.STATUS_FAILURE to "failure",
            PackageInstaller.STATUS_PENDING_USER_ACTION to "blocked",
            // A status this version does not know.
            99 to "failure",
        )

        expected.forEach { (status, reason) -> assertEquals("status $status", reason, AppInstallAnswer.fromInstallerStatus(status).reason) }
        assertEquals(AppInstallAnswer.SUCCESS, AppInstallAnswer.fromInstallerStatus(PackageInstaller.STATUS_SUCCESS))
        assertEquals(AppInstallAnswer.PENDING_USER_ACTION, AppInstallAnswer.fromInstallerStatus(PackageInstaller.STATUS_PENDING_USER_ACTION))
    }

    @Test
    fun `a failure the installer answers finishes the deferred command and asks for a check-in`() = runTest {
        gateway.downloadBytes = apk
        val phone = phone()
        phone.executor.execute(listOf(update()))

        phone.updater.onInstallerAnswer("c-1", AppInstallAnswer.CONFLICT, FakeAppUpdateInstaller.SESSION_ID)

        assertEquals(installFailed("conflict"), result("c-1"))
        assertEquals(1, scheduler.requests)
        assertTrue(installer.abandoned.isEmpty())
        // The command comes back once more: the stored result is posted, nothing runs.
        assertEquals(0, phone.executor.execute(listOf(update())))
        assertEquals(1, installer.installs.size)
        assertEquals(installFailed("conflict"), result("c-1"))
        // No late timeout.
        advanceTimeBy(AppUpdater.INSTALL_TIMEOUT_MILLIS + 1)
        runCurrent()
        assertTrue(gateway.results.all { it.second == installFailed("conflict") })
    }

    @Test
    fun `a prompt for the driver counts as blocked and the session is abandoned`() = runTest {
        gateway.downloadBytes = apk
        val phone = phone()
        phone.executor.execute(listOf(update()))

        phone.updater.onInstallerAnswer("c-1", AppInstallAnswer.PENDING_USER_ACTION, FakeAppUpdateInstaller.SESSION_ID)

        assertEquals(installFailed("blocked"), result("c-1"))
        assertEquals(listOf(FakeAppUpdateInstaller.SESSION_ID), installer.abandoned)
    }

    @Test
    fun `no answer within five minutes is install_failed timeout`() = runTest {
        gateway.downloadBytes = apk
        val phone = phone()
        phone.executor.execute(listOf(update()))

        advanceTimeBy(AppUpdater.INSTALL_TIMEOUT_MILLIS - 1)
        runCurrent()
        assertTrue(gateway.results.isEmpty())
        advanceTimeBy(2)
        runCurrent()

        assertEquals(installFailed("timeout"), result("c-1"))
        assertEquals(listOf(FakeAppUpdateInstaller.SESSION_ID), installer.abandoned)
        assertEquals(1, scheduler.requests)
        // An answer that still arrives does not change what the office was told.
        phone.updater.onInstallerAnswer("c-1", AppInstallAnswer.FAILURE, FakeAppUpdateInstaller.SESSION_ID)
        assertEquals(1, gateway.results.size)
    }

    @Test
    fun `a second update while one runs is busy, and the next one runs when the first is over`() = runTest {
        gateway.downloadBytes = apk
        val phone = phone()
        phone.executor.execute(listOf(update("c-1")))

        assertEquals(1, phone.executor.execute(listOf(update("c-2"))))
        assertEquals(DeviceCommandResult.failed("busy"), result("c-2"))
        assertEquals(1, installer.installs.size)

        phone.updater.onInstallerAnswer("c-1", AppInstallAnswer.ABORTED, FakeAppUpdateInstaller.SESSION_ID)
        assertEquals(0, phone.executor.execute(listOf(update("c-3"))))
        assertEquals(listOf("c-1", "c-3"), installer.installs.map { it.first })
    }

    @Test
    fun `an update that failed before the installer does not leave the phone busy`() = runTest {
        gateway.downloadBytes = apk
        gateway.downloadFailure = RemoteException.Offline()
        val phone = phone()
        phone.executor.execute(listOf(update("c-1")))

        gateway.downloadFailure = null
        assertEquals(0, phone.executor.execute(listOf(update("c-2"))))

        assertEquals(listOf("c-2"), installer.installs.map { it.first })
    }

    @Test
    fun `after the update replaced the process the command is answered installed`() = runTest {
        gateway.downloadBytes = apk
        phone().executor.execute(listOf(update()))
        assertTrue(gateway.results.isEmpty())

        // The new version starts and checks in: the command is in the ledger without a result.
        installer.installedVersionCode = 5
        assertEquals(1, phone().executor.execute(listOf(update())))

        assertEquals(DeviceCommandResult.succeeded("installed"), result("c-1"))
        assertEquals(1, installer.installs.size)
        assertEquals(1, gateway.calls.count { it.startsWith("download") })
    }

    @Test
    fun `a process that died without the update is answered interrupted and nothing is installed again`() = runTest {
        gateway.downloadBytes = apk
        phone().executor.execute(listOf(update()))

        assertEquals(1, phone().executor.execute(listOf(update())))

        assertEquals(DeviceCommandResult.failed("interrupted"), result("c-1"))
        assertEquals(1, installer.installs.size)
    }

    @Test
    fun `the installer's answer reaching a new process finishes the command once`() = runTest {
        gateway.downloadBytes = apk
        phone().executor.execute(listOf(update()))

        // The answer started a new process: nothing waits in memory, the ledger knows the command.
        val restarted = phone()
        installer.installedVersionCode = 5
        restarted.updater.onInstallerAnswer("c-1", AppInstallAnswer.SUCCESS, FakeAppUpdateInstaller.SESSION_ID)

        assertEquals(DeviceCommandResult.succeeded("installed"), result("c-1"))
        assertEquals(1, scheduler.requests)
        // The check-in that follows posts the stored result again and does nothing else.
        assertEquals(0, restarted.executor.execute(listOf(update())))
        assertTrue(gateway.results.all { it.second == DeviceCommandResult.succeeded("installed") })

        // An answer for a command this phone never started is ignored.
        restarted.updater.onInstallerAnswer("c-unknown", AppInstallAnswer.SUCCESS, null)
        assertNull(gateway.results.firstOrNull { it.first == "c-unknown" })
    }

    private fun installsBlocked(): Boolean? = policy.restrictions[DeviceRestriction.INSTALL_APPS]

    @Test
    fun `the install block is lifted only while the installer has the update and is back after its answer`() = runTest {
        gateway.downloadBytes = apk
        installBlock.apply(true)
        val atInstall = mutableListOf<Boolean?>()
        installer.onInstall = { atInstall += installsBlocked() }
        val phone = phone()

        phone.executor.execute(listOf(update()))

        assertEquals(listOf<Boolean?>(false), atInstall)
        assertEquals(false, installsBlocked())
        // The policy of a check-in during the wait: still the office's wish, not in force yet.
        installBlock.apply(true)
        assertEquals(false, installsBlocked())

        phone.updater.onInstallerAnswer("c-1", AppInstallAnswer.CONFLICT, FakeAppUpdateInstaller.SESSION_ID)

        assertEquals(true, installsBlocked())
    }

    @Test
    fun `the install block is back after a timeout and after a session the installer refused`() = runTest {
        gateway.downloadBytes = apk
        installBlock.apply(true)
        val phone = phone()

        phone.executor.execute(listOf(update("c-1")))
        assertEquals(false, installsBlocked())
        advanceTimeBy(AppUpdater.INSTALL_TIMEOUT_MILLIS + 1)
        runCurrent()
        assertEquals(installFailed("timeout"), result("c-1"))
        assertEquals(true, installsBlocked())

        installer.installFailure = SecurityException("refused")
        phone.executor.execute(listOf(update("c-2")))
        assertEquals(installFailed("failure"), result("c-2"))
        assertEquals(true, installsBlocked())
    }

    @Test
    fun `an update that fails before the installer never lifts the install block`() = runTest {
        gateway.downloadBytes = apk
        gateway.downloadFailure = RemoteException.Offline()
        installBlock.apply(true)
        policy.failure = IllegalStateException("the restriction must not be touched")

        phone().executor.execute(listOf(update()))

        assertEquals(DeviceCommandResult.failed("download_failed"), result("c-1"))
        assertEquals(true, installsBlocked())
    }

    @Test
    fun `after the update replaced the process the first policy puts the install block back`() = runTest {
        gateway.downloadBytes = apk
        installBlock.apply(true)
        phone().executor.execute(listOf(update()))
        assertEquals(false, installsBlocked())

        // The new version's process knows nothing of the update; its check-in brings the policy.
        AppInstallBlock(policy, NoOpLogger).apply(true)

        assertEquals(true, installsBlocked())
    }

    private companion object {
        /** Invented sample value. */
        const val RELEASE_ID = "0b0f4c1e-52a8-4f0e-9a43-7d1c5e8f2a61"
    }
}
