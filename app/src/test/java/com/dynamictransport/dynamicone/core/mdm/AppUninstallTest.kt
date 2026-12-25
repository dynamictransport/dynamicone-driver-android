package com.dynamictransport.dynamicone.core.mdm

import com.dynamictransport.dynamicone.domain.model.DeviceCommand
import com.dynamictransport.dynamicone.domain.model.DeviceCommandResult
import com.dynamictransport.dynamicone.domain.model.DeviceCommandTypes
import com.dynamictransport.dynamicone.testing.FakeAppRemover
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

/** docs/29 §11: `app.uninstall` in the contract's order, what is never removed, and the system's answers. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppUninstallTest {

    private val dataStore = InMemoryPreferencesDataStore()
    private val clock = MutableClock()
    private val gateway = FakeDeviceManagementGateway()
    private val policy = FakeDevicePolicyController()
    private val scheduler = FakeDeviceCheckInScheduler()
    private val catalog = FakePhoneAppCatalog()
    private val remover = FakeAppRemover(
        mutableMapOf(
            WHATSAPP to AppRemovalState.REMOVABLE,
            "com.google.android.youtube" to AppRemovalState.SYSTEM,
            "com.dynamictransport.dynamicone" to AppRemovalState.REMOVABLE,
            "com.google.android.dialer" to AppRemovalState.SYSTEM,
        ),
    )

    private class Phone(val executor: DeviceCommandExecutor, val uninstaller: AppUninstaller)

    /** A new instance is the app after a restart: only the stored ids survive. */
    private fun phone(): Phone {
        val ledger = DeviceCommandLedger(dataStore, clock)
        val uninstaller = appUninstaller(policy, remover, catalog)
        val managed = ManagedDeviceHarness(DeviceManagementStateStore(dataStore), policy, gateway, clock)
        val executor = DeviceCommandExecutor(
            ledger, DeviceCommandReporter(ledger, gateway), policy, FakeDeviceAlerts(), FakeRemoteSessionCommands(),
            appUpdater(ledger, gateway, scheduler = scheduler), uninstaller, appInstaller(), managed.settings, managed.checkIns, NoOpLogger,
        )
        return Phone(executor, uninstaller)
    }

    private fun uninstall(id: String = "c-1", packageName: String? = WHATSAPP): DeviceCommand =
        command(id, DeviceCommandTypes.APP_UNINSTALL, listOfNotNull(packageName?.let { "packageName" to it }).toMap())

    private fun result(id: String): DeviceCommandResult = gateway.results.last { it.first == id }.second

    /** The system answers at once, as it does for a device owner. */
    private fun Phone.systemAnswers(answer: AppInstallAnswer) {
        remover.onUninstall = { commandId, packageName ->
            if (answer == AppInstallAnswer.SUCCESS) remover.states.remove(packageName)
            uninstaller.onAnswer(commandId, answer)
        }
    }

    @Test
    fun `the wire names are the contract's`() {
        assertEquals("app.uninstall", DeviceCommandTypes.APP_UNINSTALL)
        assertEquals("uninstalled", AppUninstaller.DETAIL_UNINSTALLED)
        assertEquals("not_installed", AppUninstaller.DETAIL_NOT_INSTALLED)
        assertEquals("system_app", AppUninstaller.DETAIL_SYSTEM_APP)
        assertEquals("protected", AppUninstaller.DETAIL_PROTECTED)
        assertEquals("uninstall_failed:", AppUninstaller.DETAIL_UNINSTALL_FAILED_PREFIX)
        assertEquals(60_000L, AppUninstaller.UNINSTALL_TIMEOUT_MILLIS)
    }

    @Test
    fun `the app the office chose is removed and the command is answered uninstalled`() = runTest {
        val phone = phone().apply { systemAnswers(AppInstallAnswer.SUCCESS) }

        assertEquals(1, phone.executor.execute(listOf(uninstall())))

        assertEquals(listOf("c-1" to WHATSAPP), remover.uninstalls)
        assertEquals(DeviceCommandResult.succeeded("uninstalled"), result("c-1"))
    }

    @Test
    fun `the same command arriving twice removes once - duplicate tap in the office or a repeated check-in`() = runTest {
        val phone = phone().apply { systemAnswers(AppInstallAnswer.SUCCESS) }

        phone.executor.execute(listOf(uninstall()))
        phone.executor.execute(listOf(uninstall()))

        assertEquals(1, remover.uninstalls.size)
        assertTrue(gateway.results.all { it.second == DeviceCommandResult.succeeded("uninstalled") })
    }

    @Test
    fun `without device owner the removal is unsupported, before the payload is even read`() = runTest {
        policy.isDeviceOwner = false

        phone().executor.execute(listOf(uninstall("c-1"), uninstall("c-2", packageName = null)))

        assertEquals(DeviceCommandResult.unsupported("not_device_owner"), result("c-1"))
        assertEquals(DeviceCommandResult.unsupported("not_device_owner"), result("c-2"))
        assertTrue(remover.uninstalls.isEmpty())
    }

    @Test
    fun `a missing or malformed package name is invalid_payload`() = runTest {
        val broken = listOf(
            uninstall("c-0", packageName = null),
            uninstall("c-1", packageName = " "),
            uninstall("c-2", packageName = "whatsapp"),
            uninstall("c-3", packageName = "com.whatsapp; rm"),
            uninstall("c-4", packageName = "../com.whatsapp"),
            uninstall("c-5", packageName = "com..whatsapp"),
            uninstall("c-6", packageName = "com." + "a".repeat(260)),
        )

        assertEquals(broken.size, phone().executor.execute(broken))

        broken.forEach { assertEquals(it.id, DeviceCommandResult.failed("invalid_payload"), result(it.id)) }
        assertTrue(remover.uninstalls.isEmpty())
    }

    @Test
    fun `this app, the dialer and the home screen are never removed`() = runTest {
        catalog.protected = catalog.protected + "com.sec.android.app.launcher"
        remover.states["com.sec.android.app.launcher"] = AppRemovalState.REMOVABLE

        phone().executor.execute(
            listOf(
                uninstall("c-1", packageName = "com.dynamictransport.dynamicone"),
                uninstall("c-2", packageName = "com.google.android.dialer"),
                uninstall("c-3", packageName = "com.sec.android.app.launcher"),
            ),
        )

        listOf("c-1", "c-2", "c-3").forEach { assertEquals(DeviceCommandResult.failed("protected"), result(it)) }
        assertTrue(remover.uninstalls.isEmpty())
    }

    @Test
    fun `an app that came with the phone is system_app and an app that is not there is not_installed`() = runTest {
        phone().executor.execute(listOf(uninstall("c-1", packageName = "com.google.android.youtube"), uninstall("c-2", packageName = "com.example.gone")))

        assertEquals(DeviceCommandResult.failed("system_app"), result("c-1"))
        assertEquals(DeviceCommandResult.succeeded("not_installed"), result("c-2"))
        assertTrue(remover.uninstalls.isEmpty())
    }

    @Test
    fun `an app that app control hid is shown before it is removed`() = runTest {
        policy.hiddenApps += WHATSAPP
        val hiddenWhenAsked = mutableListOf<Boolean>()
        val phone = phone()
        remover.onUninstall = { commandId, _ ->
            hiddenWhenAsked += policy.isApplicationHidden(WHATSAPP)
            phone.uninstaller.onAnswer(commandId, AppInstallAnswer.SUCCESS)
        }

        phone.executor.execute(listOf(uninstall()))

        assertEquals(listOf(false), hiddenWhenAsked)
        assertEquals(DeviceCommandResult.succeeded("uninstalled"), result("c-1"))
    }

    @Test
    fun `a failure the system answers is uninstall_failed with its reason`() = runTest {
        val phone = phone()

        phone.systemAnswers(AppInstallAnswer.BLOCKED)
        phone.executor.execute(listOf(uninstall("c-1")))
        phone.systemAnswers(AppInstallAnswer.PENDING_USER_ACTION)
        phone.executor.execute(listOf(uninstall("c-2")))
        phone.systemAnswers(AppInstallAnswer.FAILURE)
        phone.executor.execute(listOf(uninstall("c-3")))

        assertEquals(DeviceCommandResult.failed("uninstall_failed:blocked"), result("c-1"))
        assertEquals(DeviceCommandResult.failed("uninstall_failed:blocked"), result("c-2"))
        assertEquals(DeviceCommandResult.failed("uninstall_failed:failure"), result("c-3"))
    }

    @Test
    fun `no answer within a minute is uninstall_failed timeout and a late answer changes nothing`() = runTest {
        val phone = phone()

        phone.executor.execute(listOf(uninstall()))

        assertEquals(AppUninstaller.UNINSTALL_TIMEOUT_MILLIS, currentTime)
        assertEquals(DeviceCommandResult.failed("uninstall_failed:timeout"), result("c-1"))
        phone.uninstaller.onAnswer("c-1", AppInstallAnswer.SUCCESS)
        assertEquals(1, gateway.results.size)
    }

    @Test
    fun `a call the system refuses does not crash the check-in`() = runTest {
        remover.failure = SecurityException("not the owner")
        phone().executor.execute(listOf(uninstall("c-1")))
        remover.failure = IllegalArgumentException("unknown package")
        phone().executor.execute(listOf(uninstall("c-2")))

        assertEquals(DeviceCommandResult.unsupported("SecurityException"), result("c-1"))
        assertEquals(DeviceCommandResult.failed("IllegalArgumentException"), result("c-2"))
    }

    @Test
    fun `a push has only seconds - the removal is left for the worker's check-in`() = runTest {
        val phone = phone().apply { systemAnswers(AppInstallAnswer.SUCCESS) }

        assertEquals(0, phone.executor.execute(listOf(uninstall()), quick = true))

        assertEquals(1, scheduler.requests)
        assertTrue(remover.uninstalls.isEmpty())
        assertTrue(gateway.results.isEmpty())

        assertEquals(1, phone.executor.execute(listOf(uninstall())))
        assertEquals(DeviceCommandResult.succeeded("uninstalled"), result("c-1"))
    }

    @Test
    fun `after a restart the phone tells whether the app is gone and nothing is removed twice`() = runTest {
        // The process ended while the system worked: the command is in the ledger without a result.
        DeviceCommandLedger(dataStore, clock).apply {
            begin("c-1", null)
            begin("c-2", null)
        }
        remover.states.remove("com.example.gone")

        phone().executor.execute(listOf(uninstall("c-1", packageName = "com.example.gone"), uninstall("c-2")))

        assertEquals(DeviceCommandResult.succeeded("uninstalled"), result("c-1"))
        assertEquals(DeviceCommandResult.failed("interrupted"), result("c-2"))
        assertFalse(remover.uninstalls.any { it.first == "c-2" })
    }

    private fun removeUnlisted(id: String = "r-1", keep: String? = "com.whatsapp"): DeviceCommand =
        command(id, DeviceCommandTypes.APPS_REMOVE_UNLISTED, listOfNotNull(keep?.let { "keepPackages" to it }).toMap())

    /** A phone with two apps somebody installed (DKV, WhatsApp) and two that came with it (dialer, YouTube). */
    private fun usedPhone(): Phone {
        remover.states["de.dkv.app"] = AppRemovalState.REMOVABLE
        return phone().apply { systemAnswers(AppInstallAnswer.SUCCESS) }
    }

    @Test
    fun `every installed app that is not on the office's list is removed, and nothing that came with the phone`() = runTest {
        val phone = usedPhone()

        assertEquals(1, phone.executor.execute(listOf(removeUnlisted())))

        assertEquals(listOf("de.dkv.app"), remover.uninstalls.map { it.second })
        assertEquals(DeviceCommandResult.succeeded("removed:1"), result("r-1"))
    }

    @Test
    fun `the app itself, the dialer and the home screen stay even when the list leaves them out`() = runTest {
        // A dialer somebody installed is removable for the system, but the phone must stay reachable.
        remover.states["com.google.android.dialer"] = AppRemovalState.REMOVABLE
        val phone = usedPhone()

        phone.executor.execute(listOf(removeUnlisted(keep = "de.dkv.app")))

        assertEquals(listOf(WHATSAPP), remover.uninstalls.map { it.second })
        assertEquals(DeviceCommandResult.succeeded("removed:1"), result("r-1"))
    }

    @Test
    fun `a list that is missing, empty or malformed removes nothing - a mistake must not empty the phone`() = runTest {
        val phone = usedPhone()

        phone.executor.execute(listOf(removeUnlisted("r-1", keep = null), removeUnlisted("r-2", keep = " , "), removeUnlisted("r-3", keep = "com.whatsapp,not a package")))

        listOf("r-1", "r-2", "r-3").forEach { assertEquals(DeviceCommandResult.failed("invalid_payload"), result(it)) }
        assertTrue(remover.uninstalls.isEmpty())
    }

    @Test
    fun `an app the system refuses to remove is named and the others are still removed`() = runTest {
        remover.states["de.dkv.app"] = AppRemovalState.REMOVABLE
        remover.states["com.example.game"] = AppRemovalState.REMOVABLE
        catalog.apps = catalog.apps + CatalogApp("com.example.game", "Game", false)
        val phone = phone()
        remover.onUninstall = { token, packageName ->
            phone.uninstaller.onAnswer(token, if (packageName == "com.example.game") AppInstallAnswer.BLOCKED else AppInstallAnswer.SUCCESS)
        }

        phone.executor.execute(listOf(removeUnlisted()))

        assertEquals(listOf("com.example.game", "de.dkv.app"), remover.uninstalls.map { it.second })
        assertEquals(DeviceCommandResult.failed("removed:1;failed:com.example.game"), result("r-1"))
    }

    @Test
    fun `a phone with nothing to remove answers removed 0, and the command arriving twice removes once`() = runTest {
        val phone = usedPhone()

        phone.executor.execute(listOf(removeUnlisted(keep = "com.whatsapp, de.dkv.app")))
        assertEquals(DeviceCommandResult.succeeded("removed:0"), result("r-1"))

        phone.executor.execute(listOf(removeUnlisted("r-2")))
        phone.executor.execute(listOf(removeUnlisted("r-2")))
        assertEquals(1, remover.uninstalls.size)
    }

    @Test
    fun `without device owner nothing is removed`() = runTest {
        policy.isDeviceOwner = false

        usedPhone().executor.execute(listOf(removeUnlisted()))

        assertEquals(DeviceCommandResult.unsupported("not_device_owner"), result("r-1"))
        assertTrue(remover.uninstalls.isEmpty())
    }

    private companion object {
        const val WHATSAPP = "com.whatsapp"
    }
}
