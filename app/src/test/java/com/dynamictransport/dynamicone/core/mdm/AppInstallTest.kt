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
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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

    // ---- An app in several files (format = apks) ----------------------------------------------

    private val base = ByteArray(2_000) { (it % 97).toByte() }
    private val abi = ByteArray(1_200) { (it % 89).toByte() }
    private val density = ByteArray(300) { (it % 83).toByte() }

    /** A zip as the server builds it: stored entries, no folders. */
    private fun archive(vararg entries: Pair<String, ByteArray>, compressed: Boolean = false): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            entries.forEach { (name, content) ->
                val entry = ZipEntry(name)
                if (!compressed) {
                    entry.method = ZipEntry.STORED
                    entry.size = content.size.toLong()
                    entry.compressedSize = content.size.toLong()
                    entry.crc = CRC32().apply { update(content) }.value
                }
                zip.putNextEntry(entry)
                zip.write(content)
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private fun installBundle(id: String, file: ByteArray, vararg change: Pair<String, String?>): DeviceCommand {
        gateway.appPackages[PACKAGE_ID] = file
        val hash = MessageDigest.getInstance("SHA-256").digest(file).joinToString("") { "%02x".format(it) }
        return install(id, "sizeBytes" to file.size.toString(), "sha256" to hash, "format" to "apks", *change)
    }

    @Test
    fun `an app in several files is downloaded as one archive and every part goes into one installation`() = runTest {
        val phone = phone().apply { systemAnswers(AppInstallAnswer.SUCCESS) }
        val file = archive("base.apk" to base, "split_config.arm64_v8a.apk" to abi, "split_config.xhdpi.apk" to density)

        phone.executor.execute(listOf(installBundle("c-1", file)))

        assertEquals(DeviceCommandResult.succeeded("installed"), result("c-1"))
        assertEquals(listOf("package:$PACKAGE_ID", "result:c-1:succeeded"), gateway.calls)
        val parts = installer.parts.single()
        assertEquals(listOf("base.apk", "split_config.arm64_v8a.apk", "split_config.xhdpi.apk"), parts.map { it.first })
        assertTrue(base.contentEquals(parts[0].second) && abi.contentEquals(parts[1].second) && density.contentEquals(parts[2].second))
        // The archive does not stay on the phone, and it is closed: the folder can be emptied.
        assertTrue(installer.downloadDirectory.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `one APK is still one part named base apk, with and without the format field`() = runTest {
        gateway.appPackages[PACKAGE_ID] = apk
        val phone = phone().apply { systemAnswers(AppInstallAnswer.SUCCESS) }

        phone.executor.execute(listOf(install("c-1"), install("c-2", "packageName" to "de.example.other", "format" to "apk")))

        assertEquals(listOf(listOf("base.apk"), listOf("base.apk")), installer.parts.map { parts -> parts.map { it.first } })
        assertTrue(installer.parts.all { apk.contentEquals(it.single().second) })
    }

    @Test
    fun `a format this version does not know is refused before anything is downloaded`() = runTest {
        phone().executor.execute(listOf(install("c-1", "format" to "xapk")))

        assertEquals(DeviceCommandResult.failed("invalid_payload"), result("c-1"))
        assertFalse(gateway.calls.any { it.startsWith("package:") })
    }

    @Test
    fun `an archive that is not what the contract says is never handed to the installer`() = runTest {
        val broken = listOf(
            // Not a zip at all: one APK sent as a bundle would be a zip with other entries; random bytes are neither.
            ByteArray(500) { 7 },
            archive(),
            archive("base.apk" to base, "notes.txt" to density),
            archive("base.apk" to base, "lib/split.apk" to abi),
            archive("base.apk" to base, "../evil.apk" to abi),
            archive("base.apk" to base, "BASE.apk" to abi),
            archive("base.apk" to base, "empty.apk" to ByteArray(0)),
            // A compressed entry could unpack to far more than the space that was checked.
            archive("base.apk" to ByteArray(200_000), compressed = true),
            archive(*Array(ApkBundle.MAX_PARTS + 1) { "part$it.apk" to density }),
        )

        broken.forEachIndexed { index, file ->
            phone().executor.execute(listOf(installBundle("c-$index", file)))
            assertEquals("archive $index", DeviceCommandResult.failed("install_failed:invalid"), result("c-$index"))
        }

        assertTrue(installer.installs.isEmpty())
        assertTrue(installer.downloadDirectory.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `an archive that is not the announced one is a checksum mismatch like any other file`() = runTest {
        val file = archive("base.apk" to base, "split_config.arm64_v8a.apk" to abi)

        phone().executor.execute(listOf(installBundle("c-1", file, "sha256" to sha256)))

        assertEquals(DeviceCommandResult.failed("checksum_mismatch"), result("c-1"))
        assertTrue(installer.installs.isEmpty())
    }

    @Test
    fun `the installer's refusal of the parts is reported like that of one file`() = runTest {
        val phone = phone().apply { systemAnswers(AppInstallAnswer.INCOMPATIBLE) }
        val file = archive("base.apk" to base, "split_config.arm64_v8a.apk" to abi)

        phone.executor.execute(listOf(installBundle("c-1", file)))

        assertEquals(DeviceCommandResult.failed("install_failed:incompatible"), result("c-1"))
        assertTrue(installer.downloadDirectory.listFiles().orEmpty().isEmpty())
    }

    private companion object {
        const val WHATSAPP = "com.whatsapp"

        /** An invented id. */
        const val PACKAGE_ID = "3d5e7a90-1b2c-4d3e-8f40-51a6b7c8d9e0"
    }
}
