package com.dynamictransport.dynamicone.core.mdm

import com.dynamictransport.dynamicone.domain.model.DeviceCommand
import com.dynamictransport.dynamicone.domain.model.DeviceCommandResult
import com.dynamictransport.dynamicone.domain.model.DeviceCommandTypes
import com.dynamictransport.dynamicone.testing.FakeAppPackageInstaller
import com.dynamictransport.dynamicone.testing.FakeDeviceAlerts
import com.dynamictransport.dynamicone.testing.FakeDeviceCheckInScheduler
import com.dynamictransport.dynamicone.testing.FakeDeviceManagementGateway
import com.dynamictransport.dynamicone.testing.FakeDevicePolicyController
import com.dynamictransport.dynamicone.testing.FakePhoneAppCatalog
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
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

/** docs/29 §13.1: `app.install` in the contract's order, what is never installed, and the installer's answers. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppInstallTest {

    private val dataStore = InMemoryPreferencesDataStore()
    private val clock = MutableClock()
    private val gateway = FakeDeviceManagementGateway()
    private val policy = FakeDevicePolicyController()
    private val scheduler = FakeDeviceCheckInScheduler()
    private val installer = FakeAppPackageInstaller()
    private val installBlock = AppInstallBlock(policy, NoOpLogger)
    private val apk = ByteArray(3_000) { (it % 113).toByte() }
    private val sha256 = MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }

    private class Phone(val executor: DeviceCommandExecutor, val installs: AppInstaller)

    /** A new instance is the app after a restart: only the stored ids survive. */
    private fun phone(): Phone {
        val ledger = DeviceCommandLedger(dataStore, clock)
        val installs = appInstaller(gateway, installer, FakePhoneAppCatalog(), installBlock)
        val managed = ManagedDeviceHarness(DeviceManagementStateStore(dataStore), policy, gateway, clock)
        val executor = DeviceCommandExecutor(
            ledger, DeviceCommandReporter(ledger, gateway), policy, FakeDeviceAlerts(), FakeRemoteSessionCommands(),
            appUpdater(ledger, gateway, scheduler = scheduler), appUninstaller(policy), installs, managed.settings, managed.checkIns, NoOpLogger,
        )
        return Phone(executor, installs)
    }

    private fun install(id: String = "c-1", vararg change: Pair<String, String?>): DeviceCommand {
        val payload = mutableMapOf<String, String?>(
            "packageId" to PACKAGE_ID,
            "packageName" to WHATSAPP,
            "versionCode" to "250",
            "sizeBytes" to apk.size.toString(),
            "sha256" to sha256,
        )
        change.forEach { (key, value) -> payload[key] = value }
        return command(id, DeviceCommandTypes.APP_INSTALL, payload.filterValues { it != null }.mapValues { it.value!! })
    }

    private fun result(id: String): DeviceCommandResult = gateway.results.last { it.first == id }.second

    /** The system answers at once, as it does for a device owner. */
    private fun Phone.systemAnswers(answer: AppInstallAnswer) {
        installer.onInstall = { commandId, packageName ->
            if (answer == AppInstallAnswer.SUCCESS) installer.installed[packageName] = 250
            installs.onAnswer(commandId, answer)
        }
    }

    @Test
    fun `the wire names are the contract's`() {
        assertEquals("app.install", DeviceCommandTypes.APP_INSTALL)
        assertEquals("apps.removeUnlisted", DeviceCommandTypes.APPS_REMOVE_UNLISTED)
        assertTrue(DeviceCommandTypes.APP_INSTALL in DeviceCommandExecutor.LONG_RUNNING)
        assertTrue(DeviceCommandTypes.APPS_REMOVE_UNLISTED in DeviceCommandExecutor.LONG_RUNNING)
    }

    @Test
    fun `the office's app is downloaded, checked, installed and the command is answered installed`() = runTest {
        gateway.appPackages[PACKAGE_ID] = apk
        val phone = phone().apply { systemAnswers(AppInstallAnswer.SUCCESS) }

        assertEquals(1, phone.executor.execute(listOf(install())))

        assertEquals(listOf("package:$PACKAGE_ID", "result:c-1:succeeded"), gateway.calls)
        assertEquals(listOf("c-1" to WHATSAPP), installer.installs.map { it.first to it.second })
        assertTrue(apk.contentEquals(installer.installs.single().third))
        assertEquals(DeviceCommandResult.succeeded("installed"), result("c-1"))
        // The downloaded file does not stay on the phone.
        assertTrue(installer.downloadDirectory.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `the same command arriving twice installs once - duplicate tap in the office or a repeated check-in`() = runTest {
        gateway.appPackages[PACKAGE_ID] = apk
        val phone = phone().apply { systemAnswers(AppInstallAnswer.SUCCESS) }

        phone.executor.execute(listOf(install()))
        phone.executor.execute(listOf(install()))

        assertEquals(1, installer.installs.size)
        assertTrue(gateway.results.all { it.second == DeviceCommandResult.succeeded("installed") })
    }

    @Test
    fun `an app that is on the phone in this version or a newer one is not downloaded again`() = runTest {
        installer.installed[WHATSAPP] = 250

        phone().executor.execute(listOf(install()))

        assertEquals(DeviceCommandResult.succeeded("already_installed"), result("c-1"))
        assertFalse(gateway.calls.any { it.startsWith("package:") })
    }

    @Test
    fun `an older version on the phone is replaced`() = runTest {
        installer.installed[WHATSAPP] = 249
        gateway.appPackages[PACKAGE_ID] = apk
        val phone = phone().apply { systemAnswers(AppInstallAnswer.SUCCESS) }

        phone.executor.execute(listOf(install()))

        assertEquals(DeviceCommandResult.succeeded("installed"), result("c-1"))
    }

    @Test
    fun `without device owner the installation is unsupported, before the payload is even read`() = runTest {
        policy.isDeviceOwner = false

        phone().executor.execute(listOf(install("c-1"), install("c-2", "packageName" to null)))

        assertEquals(DeviceCommandResult.unsupported("not_device_owner"), result("c-1"))
        assertEquals(DeviceCommandResult.unsupported("not_device_owner"), result("c-2"))
        assertTrue(installer.installs.isEmpty())
    }

    @Test
    fun `a payload that is missing a field or malformed is refused and nothing is downloaded`() = runTest {
        val broken = listOf(
            install("c-1", "packageId" to null),
            install("c-2", "packageId" to "../../etc/passwd"),
            install("c-3", "packageName" to "not a package"),
            install("c-4", "versionCode" to "0"),
            install("c-5", "sizeBytes" to "-1"),
            install("c-6", "sha256" to "abc"),
        )

        phone().executor.execute(broken)

        broken.forEach { assertEquals(DeviceCommandResult.failed("invalid_payload"), result(it.id)) }
        assertFalse(gateway.calls.any { it.startsWith("package:") })
    }

    @Test
    fun `the app itself is never installed this way - its update has its own command`() = runTest {
        phone().executor.execute(listOf(install("c-1", "packageName" to "com.dynamictransport.dynamicone")))

        assertEquals(DeviceCommandResult.failed("protected"), result("c-1"))
        assertFalse(gateway.calls.any { it.startsWith("package:") })
    }

    @Test
    fun `too little free space stops the installation before the download - low storage`() = runTest {
        installer.freeBytes = apk.size * 2L + AppUpdater.SPACE_RESERVE_BYTES - 1

        phone().executor.execute(listOf(install()))

        assertEquals(DeviceCommandResult.failed("no_space"), result("c-1"))
        assertFalse(gateway.calls.any { it.startsWith("package:") })
    }

    @Test
    fun `a download that fails and a file that is not the announced one are never handed to the installer`() = runTest {
        // Unknown to the server: 404.
        phone().executor.execute(listOf(install("c-1")))
        assertEquals(DeviceCommandResult.failed("download_failed"), result("c-1"))

        gateway.appPackages[PACKAGE_ID] = apk.copyOf().also { it[0] = 99 }
        phone().executor.execute(listOf(install("c-2")))
        assertEquals(DeviceCommandResult.failed("checksum_mismatch"), result("c-2"))

        gateway.appPackages[PACKAGE_ID] = apk + byteArrayOf(1)
        phone().executor.execute(listOf(install("c-3")))
        assertEquals(DeviceCommandResult.failed("checksum_mismatch"), result("c-3"))

        assertTrue(installer.installs.isEmpty())
        assertTrue(installer.downloadDirectory.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `the installer's refusal is reported with its reason, and a prompt counts as blocked`() = runTest {
        gateway.appPackages[PACKAGE_ID] = apk
        val answers = listOf(
            AppInstallAnswer.INCOMPATIBLE to "install_failed:incompatible",
            AppInstallAnswer.INVALID to "install_failed:invalid",
            AppInstallAnswer.CONFLICT to "install_failed:conflict",
            AppInstallAnswer.PENDING_USER_ACTION to "install_failed:blocked",
        )
        answers.forEachIndexed { index, (answer, detail) ->
            val phone = phone().apply { systemAnswers(answer) }
            phone.executor.execute(listOf(install("c-$index")))
            assertEquals(DeviceCommandResult.failed(detail), result("c-$index"))
        }
        // The session that asked for a tap is dropped: a managed phone never shows that prompt.
        assertEquals(listOf(FakeAppPackageInstaller.SESSION_ID), installer.abandoned)
    }

    @Test
    fun `an installer that does not answer within five minutes is a timeout and its session is dropped`() = runTest {
        gateway.appPackages[PACKAGE_ID] = apk

        phone().executor.execute(listOf(install()))

        assertEquals(AppUpdater.INSTALL_TIMEOUT_MILLIS, currentTime)
        assertEquals(DeviceCommandResult.failed("install_failed:timeout"), result("c-1"))
        assertEquals(listOf(FakeAppPackageInstaller.SESSION_ID), installer.abandoned)
    }

    @Test
    fun `a session that cannot be written is a failure, not a crash`() = runTest {
        gateway.appPackages[PACKAGE_ID] = apk
        installer.installFailure = java.io.IOException("disk")
        phone().executor.execute(listOf(install("c-1")))
        assertEquals(DeviceCommandResult.failed("install_failed:storage"), result("c-1"))

        installer.installFailure = SecurityException("role lost")
        phone().executor.execute(listOf(install("c-2")))
        assertEquals(DeviceCommandResult.failed("install_failed:failure"), result("c-2"))
    }

    @Test
    fun `a phone that may install nothing still installs the office's app, and the block is back afterwards`() = runTest {
        gateway.appPackages[PACKAGE_ID] = apk
        installBlock.apply(true)
        val phone = phone()
        val atInstall = mutableListOf<Boolean?>()
        installer.onInstall = { commandId, _ ->
            atInstall += policy.restrictions[DeviceRestriction.INSTALL_APPS]
            phone.installs.onAnswer(commandId, AppInstallAnswer.SUCCESS)
        }

        phone.executor.execute(listOf(install()))

        assertEquals(listOf<Boolean?>(false), atInstall)
        assertEquals(true, policy.restrictions[DeviceRestriction.INSTALL_APPS])
    }

    @Test
    fun `the block stays lifted until the last of two installations ended`() {
        installBlock.apply(true)

        installBlock.beginOwnUpdate()
        installBlock.beginOwnUpdate()
        installBlock.endOwnUpdate()
        assertEquals(false, policy.restrictions[DeviceRestriction.INSTALL_APPS])

        installBlock.endOwnUpdate()
        assertEquals(true, policy.restrictions[DeviceRestriction.INSTALL_APPS])
    }

    @Test
    fun `a push leaves the installation to the worker's check-in`() = runTest {
        gateway.appPackages[PACKAGE_ID] = apk
        val phone = phone().apply { systemAnswers(AppInstallAnswer.SUCCESS) }

        assertEquals(0, phone.executor.execute(listOf(install()), quick = true))

        assertEquals(1, scheduler.requests)
        assertTrue(installer.installs.isEmpty())
        assertEquals(1, phone.executor.execute(listOf(install())))
        assertEquals(DeviceCommandResult.succeeded("installed"), result("c-1"))
    }

    @Test
    fun `after a restart the phone tells whether the app is there and nothing is installed twice`() = runTest {
        // The process ended while the installer worked: the commands are in the ledger without a result.
        DeviceCommandLedger(dataStore, clock).apply {
            begin("c-1", null)
            begin("c-2", null)
        }
        installer.installed[WHATSAPP] = 250

        phone().executor.execute(listOf(install("c-1"), install("c-2", "packageName" to "de.example.conroo")))

        assertEquals(DeviceCommandResult.succeeded("installed"), result("c-1"))
        assertEquals(DeviceCommandResult.failed("interrupted"), result("c-2"))
        assertTrue(installer.installs.isEmpty())
    }

    @Test
    fun `a download the server cannot serve right now is a failure the office can send again`() = runTest {
        gateway.appPackages.clear()
        phone().executor.execute(listOf(install()))
        assertEquals(DeviceCommandResult.failed("download_failed"), result("c-1"))

        // A new command: the same id is never run twice.
        gateway.appPackages[PACKAGE_ID] = apk
        val phone = phone().apply { systemAnswers(AppInstallAnswer.SUCCESS) }
        phone.executor.execute(listOf(install("c-2")))
        assertEquals(DeviceCommandResult.succeeded("installed"), result("c-2"))
    }

    private companion object {
        const val WHATSAPP = "com.whatsapp"

        /** An invented id. */
        const val PACKAGE_ID = "3d5e7a90-1b2c-4d3e-8f40-51a6b7c8d9e0"
    }
}
