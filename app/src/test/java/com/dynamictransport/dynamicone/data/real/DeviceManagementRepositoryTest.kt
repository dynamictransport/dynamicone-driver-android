package com.dynamictransport.dynamicone.data.real

import com.dynamictransport.dynamicone.core.mdm.AppInstallAnswer
import com.dynamictransport.dynamicone.core.mdm.AppInstallBlock
import com.dynamictransport.dynamicone.core.mdm.DeviceCommandExecutor
import com.dynamictransport.dynamicone.core.mdm.DeviceCommandLedger
import com.dynamictransport.dynamicone.core.mdm.DeviceCommandReporter
import com.dynamictransport.dynamicone.core.mdm.DeviceCredentialStore
import com.dynamictransport.dynamicone.core.mdm.DeviceManagementStateStore
import com.dynamictransport.dynamicone.core.mdm.DevicePolicyApplier
import com.dynamictransport.dynamicone.core.mdm.DeviceRestriction
import com.dynamictransport.dynamicone.core.network.ApiProblem
import com.dynamictransport.dynamicone.core.network.MdmErrorCodes
import com.dynamictransport.dynamicone.core.network.RemoteException
import com.dynamictransport.dynamicone.core.security.SessionPreferences
import com.dynamictransport.dynamicone.domain.model.CheckInResult
import com.dynamictransport.dynamicone.domain.model.DeviceCheckIn
import com.dynamictransport.dynamicone.domain.model.DeviceCommandResult
import com.dynamictransport.dynamicone.domain.model.DeviceCommandTypes
import com.dynamictransport.dynamicone.domain.model.DeviceCredential
import com.dynamictransport.dynamicone.domain.model.DeviceLocation
import com.dynamictransport.dynamicone.domain.model.DevicePolicy
import com.dynamictransport.dynamicone.domain.model.DeviceSetup
import com.dynamictransport.dynamicone.domain.model.PhoneSetup
import com.dynamictransport.dynamicone.domain.model.EnrollResult
import com.dynamictransport.dynamicone.testing.FakeAppInfo
import com.dynamictransport.dynamicone.testing.FakeAppUpdateInstaller
import com.dynamictransport.dynamicone.testing.FakeDeviceAlerts
import com.dynamictransport.dynamicone.testing.FakeDeviceCheckInScheduler
import com.dynamictransport.dynamicone.testing.FakeDeviceManagementGateway
import com.dynamictransport.dynamicone.testing.FakeDevicePolicyController
import com.dynamictransport.dynamicone.testing.FakeDevicePushTokenSource
import com.dynamictransport.dynamicone.testing.FakeRemoteSessionCommands
import com.dynamictransport.dynamicone.testing.FixedDeviceStatusCollector
import com.dynamictransport.dynamicone.testing.InMemoryPreferencesDataStore
import com.dynamictransport.dynamicone.testing.ManagedDeviceHarness
import com.dynamictransport.dynamicone.testing.MutableClock
import com.dynamictransport.dynamicone.testing.NoOpLogger
import com.dynamictransport.dynamicone.testing.TEST_DEVICE_ID
import com.dynamictransport.dynamicone.testing.TEST_DEVICE_SECRET
import com.dynamictransport.dynamicone.testing.TEST_NOW
import com.dynamictransport.dynamicone.testing.XorCryptoBox
import com.dynamictransport.dynamicone.testing.appInstaller
import com.dynamictransport.dynamicone.testing.appUninstaller
import com.dynamictransport.dynamicone.testing.appUpdater
import com.dynamictransport.dynamicone.testing.command
import com.dynamictransport.dynamicone.core.mdm.PolicyRestAlarmSwitch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** docs/29 §2–§3: enrolment, check-in, policy, commands and the retired device, without Android. */
class DeviceManagementRepositoryTest {

    private val deviceStore = InMemoryPreferencesDataStore()
    private val sessionStore = InMemoryPreferencesDataStore()
    private val clock = MutableClock()
    private val gateway = FakeDeviceManagementGateway()
    private val controller = FakeDevicePolicyController()
    private val alerts = FakeDeviceAlerts()
    private val scheduler = FakeDeviceCheckInScheduler()
    private val pushTokens = FakeDevicePushTokenSource()
    private val credentials = DeviceCredentialStore(deviceStore, XorCryptoBox())
    private val state = DeviceManagementStateStore(deviceStore)
    private val ledger = DeviceCommandLedger(deviceStore, clock)
    private val sessionPreferences = SessionPreferences(sessionStore)
    private val managed = ManagedDeviceHarness(state, controller, gateway, clock, pushTokens)

    private val policy = DevicePolicy(3, blockFactoryReset = true, blockUnknownSources = true, blockUsbFileTransfer = false, blockSafeBoot = true, blockAddUser = true)

    // One of each per process, as Hilt gives them: the policy and the update share the install block (docs/29 §10).
    private val installBlock = AppInstallBlock(controller, NoOpLogger)
    private val installer = FakeAppUpdateInstaller()
    private val updater = appUpdater(ledger, gateway, installer, scheduler, installBlock = installBlock)

    private fun repository(appInfo: FakeAppInfo = FakeAppInfo(isDeviceManagementEnabled = true)) = RealDeviceManagementRepository(
        gateway = gateway,
        credentials = credentials,
        state = state,
        ledger = ledger,
        sessionPreferences = sessionPreferences,
        statusCollector = FixedDeviceStatusCollector(),
        policyApplier = DevicePolicyApplier(controller, state, NoOpLogger, installBlock),
        executor = DeviceCommandExecutor(
            ledger, DeviceCommandReporter(ledger, gateway), controller, alerts, FakeRemoteSessionCommands(), updater, appUninstaller(), appInstaller(),
            managed.settings, managed.checkIns, NoOpLogger,
        ),
        checkIns = managed.checkIns,
        managed = managed.settings,
        scheduler = scheduler,
        appInfo = appInfo,
        clock = clock,
        logger = NoOpLogger,
    )

    private suspend fun enrolled() = repository().also { credentials.write(DeviceCredential(TEST_DEVICE_ID, TEST_DEVICE_SECRET)) }

    @Test
    fun `enrolment stores the credential, schedules the check-in and checks in at once`() = runBlocking {
        val repository = repository()
        assertFalse(repository.isEnrolled())

        assertEquals(EnrollResult.ENROLLED, repository.enroll("k7q2m9xd"))

        assertEquals("K7Q2-M9XD", gateway.enrolledCode)
        assertEquals(listOf("enroll", "check-in"), gateway.calls)
        assertTrue(repository.isEnrolled())
        assertTrue(repository.enrolled.first())
        assertEquals(TEST_DEVICE_SECRET, credentials.read()?.deviceSecret)
        assertEquals(listOf(900L to true), scheduler.periodic)
        assertEquals(TEST_NOW, repository.lastCheckInAt.first())
        assertEquals("fcm-token-1", gateway.lastPushToken)
        // The device owner cannot be uninstalled from now on.
        assertTrue(controller.uninstallBlocked)
    }

    @Test
    fun `a code that cannot be valid never reaches the server`() = runBlocking {
        assertEquals(EnrollResult.INVALID_CODE, repository().enroll("K7Q2"))

        assertTrue(gateway.calls.isEmpty())
        assertFalse(controller.uninstallBlocked)
    }

    @Test
    fun `a code the server refuses leaves the phone as it was`() = runBlocking {
        val repository = repository()
        gateway.enrollFailure = RemoteException.NotFound(ApiProblem(404, MdmErrorCodes.ENROLLMENT_CODE_INVALID, null, null))
        assertEquals(EnrollResult.INVALID_CODE, repository.enroll("K7Q2-M9XD"))

        gateway.enrollFailure = RemoteException.Offline()
        assertEquals(EnrollResult.OFFLINE, repository.enroll("K7Q2-M9XD"))

        gateway.enrollFailure = RemoteException.ServerError(500)
        assertEquals(EnrollResult.FAILED, repository.enroll("K7Q2-M9XD"))

        assertFalse(repository.isEnrolled())
        assertFalse(controller.uninstallBlocked)
        assertTrue(scheduler.periodic.isEmpty())
    }

    @Test
    fun `the first check-in failing after enrolment is left to the worker`() = runBlocking {
        gateway.checkInFailure = RemoteException.Offline()

        assertEquals(EnrollResult.ENROLLED, repository().enroll("K7Q2-M9XD"))

        assertEquals(1, scheduler.requests)
    }

    @Test
    fun `check-in applies the policy and reports its version the next time`() = runBlocking {
        val repository = enrolled()
        gateway.checkIns += DeviceCheckIn(900, policy, emptyList())

        assertEquals(CheckInResult.DONE, repository.checkIn())
        assertNull(gateway.lastPolicyVersionApplied)
        assertEquals(true, controller.restrictions[DeviceRestriction.FACTORY_RESET])
        assertEquals(false, controller.restrictions[DeviceRestriction.USB_FILE_TRANSFER])

        repository.checkIn()
        assertEquals(3, gateway.lastPolicyVersionApplied)
    }

    @Test
    fun `a phone that may install nothing still installs its own update, and the block is back when it failed`() = runBlocking {
        val repository = enrolled()
        val blocked = policy.copy(blockAppInstall = true)
        val apk = ByteArray(2_000) { (it % 97).toByte() }
        val sha256 = java.security.MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }
        val update = command(
            "u-1",
            DeviceCommandTypes.APP_UPDATE,
            mapOf("releaseId" to "0b0f4c1e-52a8-4f0e-9a43-7d1c5e8f2a61", "versionCode" to "5", "sizeBytes" to apk.size.toString(), "sha256" to sha256),
        )
        gateway.downloadBytes = apk
        val atInstall = mutableListOf<Boolean?>()
        installer.onInstall = { atInstall += controller.restrictions[DeviceRestriction.INSTALL_APPS] }

        gateway.checkIns += DeviceCheckIn(900, blocked, emptyList())
        repository.checkIn()
        assertEquals(true, controller.restrictions[DeviceRestriction.INSTALL_APPS])
        assertEquals(3, state.policyVersionApplied())

        gateway.checkIns.clear()
        gateway.checkIns += DeviceCheckIn(900, blocked, listOf(update))
        repository.checkIn()
        assertEquals(listOf<Boolean?>(false), atInstall)

        // The installer still works: a check-in with the same policy leaves the phone open for it.
        gateway.checkIns.clear()
        gateway.checkIns += DeviceCheckIn(900, blocked, listOf(update))
        repository.checkIn()
        assertEquals(false, controller.restrictions[DeviceRestriction.INSTALL_APPS])
        assertEquals(1, installer.installs.size)

        updater.onInstallerAnswer("u-1", AppInstallAnswer.INVALID, FakeAppUpdateInstaller.SESSION_ID)
        assertEquals(true, controller.restrictions[DeviceRestriction.INSTALL_APPS])
        assertEquals(DeviceCommandResult.failed("install_failed:invalid"), gateway.results.last().second)
    }

    @Test
    fun `mobile data, wallpaper and location are looked at with every check-in, not only with a new policy version`() = runBlocking {
        val repository = enrolled()
        val quota = policy.copy(blockDataRoaming = true, mobileDataLimitMb = 100, dataPeriodStart = "2026-09-01T00:00:00+02:00", trackLocation = true)
        gateway.checkIns += DeviceCheckIn(900, quota, emptyList())
        managed.location.freshFix = DeviceLocation(54.5189, 18.5305, 12.5, TEST_NOW)

        // The first check-in knows no policy yet: nothing of docs/29 §6.5 can be measured.
        repository.checkIn()
        assertNull(gateway.managedReports[0].mobileDataPeriodMb)
        assertNull(gateway.managedReports[0].mobileDataPeriodStart)
        assertNull(gateway.managedReports[0].location)
        assertEquals(true, controller.restrictions[DeviceRestriction.DATA_ROAMING])
        assertTrue(controller.meteredDataCalls.isEmpty())

        // Same policy version, but the counter passed the limit meanwhile.
        managed.usage.bytes = 150L * 1_048_576
        repository.checkIn()
        assertEquals(150L, gateway.managedReports[1].mobileDataPeriodMb)
        assertEquals("2026-09-01T00:00:00+02:00", gateway.managedReports[1].mobileDataPeriodStart)
        assertEquals(false, gateway.managedReports[1].mobileDataRestricted)
        assertEquals(54.5189, gateway.managedReports[1].location!!.lat, 0.0)
        assertEquals(1, controller.meteredDataCalls.size)

        repository.checkIn()
        assertEquals(true, gateway.managedReports[2].mobileDataRestricted)
        assertEquals(1, controller.meteredDataCalls.size)
    }

    @Test
    fun `the hotspot the office allows goes off once the data allowance is used up, and the office hears why`() = runBlocking {
        val repository = enrolled()
        val quota = policy.copy(tetheringDataLimitMb = 100_000, tetheringRoamingDataLimitMb = 50_000, dataPeriodStart = "2026-09-01T00:00:00+02:00")
        gateway.checkIns += DeviceCheckIn(900, quota, emptyList())

        repository.checkIn()
        assertEquals(false, controller.restrictions[DeviceRestriction.TETHERING])

        // Same policy version, but the phone is abroad and used its allowance there meanwhile.
        managed.usage.bytes = 60_000L * 1_048_576
        managed.roaming.bytes = 50_000L * 1_048_576
        managed.roaming.roamingNow = true
        repository.checkIn()
        assertEquals(true, controller.restrictions[DeviceRestriction.TETHERING])
        assertEquals(50_000L, gateway.managedReports[1].mobileDataRoamingPeriodMb)
        assertNull(gateway.managedReports[1].tetheringQuotaBlock)
        assertEquals(listOf("roaming"), managed.quotaNotice.shown)
        assertEquals(3, state.policyVersionApplied())

        // Back at home.
        managed.roaming.roamingNow = false
        repository.checkIn()
        assertEquals("roaming", gateway.managedReports[2].tetheringQuotaBlock)
        assertEquals(false, controller.restrictions[DeviceRestriction.TETHERING])
    }

    @Test
    fun `the app list goes to the office when it asks or when apps were hidden, and a failed send is not fatal`() = runBlocking {
        val repository = enrolled()
        gateway.checkIns += DeviceCheckIn(900, policy, emptyList(), reportApps = true)
        gateway.checkIns += DeviceCheckIn(900, policy.copy(visiblePackages = setOf("de.dkv.app")), emptyList())
        gateway.checkIns += DeviceCheckIn(900, policy.copy(visiblePackages = setOf("de.dkv.app")), emptyList())

        repository.checkIn()
        assertEquals(1, gateway.appReports.size)
        assertEquals(gateway.managedReports[0].appsHash, gateway.appReports[0].first)

        // App control hid YouTube and WhatsApp: the office learns it without asking.
        repository.checkIn()
        assertEquals(2, gateway.appReports.size)
        assertTrue(gateway.appReports[1].second.single { it.packageName == "com.whatsapp" }.hidden)

        // Nothing changed and nobody asked: no list.
        repository.checkIn()
        assertEquals(2, gateway.appReports.size)

        gateway.checkIns.clear()
        gateway.checkIns += DeviceCheckIn(900, policy, emptyList(), reportApps = true)
        gateway.appsFailure = RemoteException.Offline()
        assertEquals(CheckInResult.DONE, repository.checkIn())
        assertTrue(controller.hiddenApps.isEmpty())
    }

    @Test
    fun `a retired device gets its mobile data back and stops sharing its position`() = runBlocking {
        val repository = enrolled()
        gateway.checkIns += DeviceCheckIn(900, policy.copy(restrictMobileData = true, trackLocation = true), emptyList())
        repository.checkIn()
        assertTrue(repository.locationShared.first())

        gateway.checkInFailure = RemoteException.Unauthorized(ApiProblem(401, MdmErrorCodes.DEVICE_NOT_ENROLLED, null, null))
        repository.checkIn()

        assertEquals(emptyList<String>(), controller.meteredDataCalls.last())
        assertFalse(repository.locationShared.first())
        assertEquals(false, controller.restrictions[DeviceRestriction.DATA_ROAMING])
        assertEquals(false, controller.restrictions[DeviceRestriction.SET_WALLPAPER])
    }

    @Test
    fun `a phone that is not device owner checks in but applies nothing`() = runBlocking {
        controller.isDeviceOwner = false
        val repository = enrolled()
        gateway.checkIns += DeviceCheckIn(900, policy, emptyList())

        repository.checkIn()
        repository.checkIn()

        assertTrue(controller.restrictions.isEmpty())
        assertNull(gateway.lastPolicyVersionApplied)
    }

    @Test
    fun `the wake-up alarm is off until the office switches it on, also on a phone that is not device owner`() = runBlocking {
        controller.isDeviceOwner = false
        val alarm = PolicyRestAlarmSwitch(state)
        val repository = enrolled()
        assertFalse(alarm.current())

        gateway.checkIns += DeviceCheckIn(900, policy, emptyList())
        repository.checkIn()
        assertFalse(alarm.current())

        gateway.checkIns.clear()
        gateway.checkIns += DeviceCheckIn(900, policy.copy(version = 4, restAlarm = true), emptyList())
        repository.checkIn()
        assertTrue(alarm.current())
        assertTrue(alarm.enabled.first())

        gateway.checkIns.clear()
        gateway.checkIns += DeviceCheckIn(900, policy.copy(version = 5), emptyList())
        repository.checkIn()
        assertFalse(alarm.current())
    }

    @Test
    fun `a retired device has no wake-up alarm any more`() = runBlocking {
        val alarm = PolicyRestAlarmSwitch(state)
        val repository = enrolled()
        gateway.checkIns += DeviceCheckIn(900, policy.copy(restAlarm = true), emptyList())
        repository.checkIn()
        assertTrue(alarm.current())

        gateway.checkInFailure = RemoteException.Unauthorized(ApiProblem(401, MdmErrorCodes.DEVICE_NOT_ENROLLED, null, null))
        assertEquals(CheckInResult.RETIRED, repository.checkIn())

        assertFalse(alarm.current())
    }

    @Test
    fun `a finished command is followed by one more check-in and never runs twice`() = runBlocking {
        val repository = enrolled()
        val lock = command("c-1", DeviceCommandTypes.LOCK)
        // The server returns the command until the result arrived; here even once more after it.
        gateway.checkIns += DeviceCheckIn(900, null, listOf(lock))
        gateway.checkIns += DeviceCheckIn(900, null, listOf(lock))
        gateway.checkIns += DeviceCheckIn(900, null, emptyList())

        assertEquals(CheckInResult.DONE, repository.checkIn())

        assertEquals(listOf("lock"), controller.calls)
        assertEquals(listOf("check-in", "result:c-1:succeeded", "check-in", "result:c-1:succeeded"), gateway.calls)
    }

    @Test
    fun `a check-in that cannot read the push token sends the last one instead of none`() = runBlocking {
        val repository = enrolled()
        repository.checkIn()
        assertEquals("fcm-token-1", gateway.lastPushToken)

        // Firebase does not answer in time: the server would forget the token and no command would reach the phone.
        pushTokens.token = null
        repository.checkIn()
        assertEquals("fcm-token-1", gateway.lastPushToken)

        pushTokens.token = "fcm-token-2"
        repository.checkIn()
        assertEquals("fcm-token-2", gateway.lastPushToken)
        pushTokens.token = null
        repository.checkIn()
        assertEquals("fcm-token-2", gateway.lastPushToken)
    }

    @Test
    fun `a phone that never had a push token reports none`() = runBlocking {
        pushTokens.token = null
        val repository = enrolled()
        repository.checkIn()
        assertEquals(null, gateway.lastPushToken)
    }

    @Test
    fun `a changed interval reschedules the periodic check-in, never below fifteen minutes`() = runBlocking {
        val repository = enrolled()
        gateway.checkIns += DeviceCheckIn(3_600, null, emptyList())
        gateway.checkIns += DeviceCheckIn(60, null, emptyList())

        repository.checkIn()
        assertEquals(listOf(3_600L to true), scheduler.periodic)
        assertEquals(3_600L, state.checkInSeconds())

        repository.checkIn()
        assertEquals(listOf(3_600L to true, 900L to true), scheduler.periodic)
    }

    @Test
    fun `a retired device forgets its credential, stops checking in and lifts the restrictions`() = runBlocking {
        val repository = enrolled()
        gateway.checkIns += DeviceCheckIn(900, policy, emptyList())
        repository.checkIn()
        assertTrue(controller.uninstallBlocked)

        gateway.checkInFailure = RemoteException.Unauthorized(ApiProblem(401, MdmErrorCodes.DEVICE_NOT_ENROLLED, null, null))
        assertEquals(CheckInResult.RETIRED, repository.checkIn())

        assertFalse(repository.isEnrolled())
        assertNull(credentials.read())
        assertEquals(1, scheduler.stops)
        assertTrue(controller.restrictions.values.none { it })
        assertFalse(controller.uninstallBlocked)
        assertNull(state.policyVersionApplied())
        assertEquals(CheckInResult.NOT_ENROLLED, repository.checkIn())
    }

    @Test
    fun `another 401 or an outage keeps the enrolment`() = runBlocking {
        val repository = enrolled()

        gateway.checkInFailure = RemoteException.Unauthorized(ApiProblem(401, "something_else", null, null))
        assertEquals(CheckInResult.FAILED, repository.checkIn())
        gateway.checkInFailure = RemoteException.Offline()
        assertEquals(CheckInResult.OFFLINE, repository.checkIn())
        gateway.checkInFailure = RemoteException.ServerUnavailable(503)
        assertEquals(CheckInResult.OFFLINE, repository.checkIn())

        assertTrue(repository.isEnrolled())
        assertEquals(0, scheduler.stops)
    }

    @Test
    fun `signing out does not touch the device credential`() = runBlocking {
        val repository = enrolled()

        sessionPreferences.clearLoggedInUser(expired = false)

        assertTrue(repository.isEnrolled())
        assertEquals(CheckInResult.DONE, repository.checkIn())
    }

    @Test
    fun `in the demo and with the flag off the phone is not managed`() = runBlocking {
        credentials.write(DeviceCredential(TEST_DEVICE_ID, TEST_DEVICE_SECRET))

        for (appInfo in listOf(FakeAppInfo(isDeviceManagementEnabled = false), FakeAppInfo(isDemoMode = true, isDeviceManagementEnabled = true))) {
            val repository = repository(appInfo)
            assertFalse(repository.isEnrolled())
            assertFalse(repository.enrolled.first())
            assertEquals(EnrollResult.FAILED, repository.enroll("K7Q2-M9XD"))
            assertEquals(CheckInResult.NOT_ENROLLED, repository.checkIn())
        }
        assertTrue(gateway.calls.isEmpty())
    }

    @Test
    fun `the set-up steps of the policy are kept for the screen and the added Google account goes to the office`() = runBlocking {
        val repository = enrolled()
        assertNull(repository.setup.first())
        gateway.checkIns += DeviceCheckIn(900, policy.copy(setup = DeviceSetup("dyna16.dynamic@example.com", listOf("com.whatsapp"))), emptyList())

        repository.checkIn()

        assertEquals(PhoneSetup("dyna16.dynamic@example.com", null, listOf("com.whatsapp")), repository.setup.first())
        assertNull(gateway.managedReports.last().googleAccountAdded)

        repository.onGoogleAccountAdded(" dyna16.dynamic@example.com ")

        // The office hears of it with a check-in of its own, not a quarter of an hour later.
        assertEquals(1, scheduler.requests)
        assertEquals("dyna16.dynamic@example.com", repository.setup.first()?.addedGoogleAccount)
        repository.checkIn()
        assertEquals("dyna16.dynamic@example.com", gateway.managedReports.last().googleAccountAdded)
    }

    @Test
    fun `a policy without set-up steps takes them off the screen, and the added account survives a restart`() = runBlocking {
        val repository = enrolled()
        gateway.checkIns += DeviceCheckIn(900, policy.copy(setup = DeviceSetup(null, listOf("com.whatsapp"))), emptyList())
        repository.checkIn()
        repository.onGoogleAccountAdded("dyna16.dynamic@example.com")
        // The office has not asked for an account, but one was added here: the step still shows it.
        assertEquals(PhoneSetup(null, "dyna16.dynamic@example.com", listOf("com.whatsapp")), repository.setup.first())

        gateway.checkIns.clear()
        gateway.checkIns += DeviceCheckIn(900, policy, emptyList())
        repository.checkIn()

        assertNull(repository.setup.first())
        // A new process reads the same file.
        assertEquals("dyna16.dynamic@example.com", DeviceManagementStateStore(deviceStore).googleAccountAdded())
    }

    @Test
    fun `an empty account name is not an account, and a phone in the demo keeps nothing`() = runBlocking {
        val repository = enrolled()
        repository.onGoogleAccountAdded("   ")
        assertNull(state.googleAccountAdded())

        repository(FakeAppInfo(isDemoMode = true, isDeviceManagementEnabled = true)).onGoogleAccountAdded("dyna16.dynamic@example.com")
        assertNull(state.googleAccountAdded())
        assertEquals(0, scheduler.requests)
    }
}
