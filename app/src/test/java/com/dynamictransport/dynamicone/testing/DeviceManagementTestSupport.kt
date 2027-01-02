package com.dynamictransport.dynamicone.testing

import android.app.Activity
import android.content.Intent
import com.dynamictransport.dynamicone.core.mdm.AccountSessionCommands
import com.dynamictransport.dynamicone.core.mdm.AccountSignInOutcome
import com.dynamictransport.dynamicone.core.mdm.AppInstallBlock
import com.dynamictransport.dynamicone.core.mdm.AppInstaller
import com.dynamictransport.dynamicone.core.mdm.DefaultContactsSync
import com.dynamictransport.dynamicone.core.mdm.PhoneContactBook
import com.dynamictransport.dynamicone.core.mdm.ApkPart
import com.dynamictransport.dynamicone.core.mdm.AppPackageInstaller
import com.dynamictransport.dynamicone.core.mdm.GoogleAccountAdder
import com.dynamictransport.dynamicone.core.mdm.AppRemovalState
import com.dynamictransport.dynamicone.core.mdm.AppRemover
import com.dynamictransport.dynamicone.core.mdm.AppUninstaller
import com.dynamictransport.dynamicone.core.mdm.AppUpdateInstaller
import com.dynamictransport.dynamicone.core.mdm.AppUpdatePrompt
import com.dynamictransport.dynamicone.core.mdm.DeviceAccountSource
import com.dynamictransport.dynamicone.core.mdm.ConnectionReports
import com.dynamictransport.dynamicone.core.mdm.SimReports
import com.dynamictransport.dynamicone.core.mdm.AppUpdater
import com.dynamictransport.dynamicone.core.mdm.BeaconOutbox
import com.dynamictransport.dynamicone.core.mdm.BeaconReportScheduler
import com.dynamictransport.dynamicone.core.mdm.BeaconReporter
import com.dynamictransport.dynamicone.core.mdm.BeaconScanner
import com.dynamictransport.dynamicone.core.mdm.BeaconSightingBuffer
import com.dynamictransport.dynamicone.core.mdm.BluetoothKeeper
import com.dynamictransport.dynamicone.core.mdm.BluetoothRadio
import com.dynamictransport.dynamicone.core.mdm.TrailerBeaconScanning
import com.dynamictransport.dynamicone.core.common.AppDirectories
import com.dynamictransport.dynamicone.core.mdm.CatalogApp
import com.dynamictransport.dynamicone.core.mdm.DeviceAlerts
import com.dynamictransport.dynamicone.core.mdm.DeviceAppControl
import com.dynamictransport.dynamicone.core.mdm.PhoneAppCatalog
import com.dynamictransport.dynamicone.domain.model.PhoneApp
import com.dynamictransport.dynamicone.core.mdm.DeviceCheckInSender
import com.dynamictransport.dynamicone.core.mdm.DeviceLocationSource
import com.dynamictransport.dynamicone.core.mdm.DeviceLocator
import com.dynamictransport.dynamicone.core.mdm.DeviceManagementStateStore
import com.dynamictransport.dynamicone.core.mdm.DeviceWallpaperSetter
import com.dynamictransport.dynamicone.core.mdm.DeviceWallpaperSync
import com.dynamictransport.dynamicone.core.mdm.InstalledApps
import com.dynamictransport.dynamicone.core.mdm.ManagedDeviceSettings
import com.dynamictransport.dynamicone.core.mdm.MobileDataUsage
import com.dynamictransport.dynamicone.core.mdm.MobileRoaming
import com.dynamictransport.dynamicone.core.mdm.TetheringQuotaNotice
import com.dynamictransport.dynamicone.core.mdm.DeviceCheckInScheduler
import com.dynamictransport.dynamicone.core.mdm.DeviceCommandLedger
import com.dynamictransport.dynamicone.core.mdm.DeviceCommandReporter
import com.dynamictransport.dynamicone.core.mdm.DevicePolicyController
import com.dynamictransport.dynamicone.core.mdm.DeviceRestriction
import com.dynamictransport.dynamicone.core.mdm.DeviceStatusCollector
import com.dynamictransport.dynamicone.core.mdm.RemoteRequestOutcome
import com.dynamictransport.dynamicone.core.mdm.RemoteSessionCommands
import com.dynamictransport.dynamicone.core.network.RemoteException
import com.dynamictransport.dynamicone.core.push.DevicePushTokenSource
import com.dynamictransport.dynamicone.core.remote.RemoteControlAccess
import com.dynamictransport.dynamicone.core.remote.RemoteSessionNotifier
import com.dynamictransport.dynamicone.core.remote.ScreenStreamLauncher
import com.dynamictransport.dynamicone.core.security.CryptoBox
import com.dynamictransport.dynamicone.domain.model.BeaconReport
import com.dynamictransport.dynamicone.domain.model.CheckInResult
import com.dynamictransport.dynamicone.domain.model.DeviceCheckIn
import com.dynamictransport.dynamicone.domain.model.DeviceCommand
import com.dynamictransport.dynamicone.domain.model.DeviceCommandResult
import com.dynamictransport.dynamicone.domain.model.DeviceCredential
import com.dynamictransport.dynamicone.domain.model.DeviceEnrollment
import com.dynamictransport.dynamicone.domain.model.DeviceLocation
import com.dynamictransport.dynamicone.domain.model.DeviceManagedReport
import com.dynamictransport.dynamicone.domain.model.DeviceStatus
import com.dynamictransport.dynamicone.domain.model.EnrollResult
import com.dynamictransport.dynamicone.domain.model.PhoneSetup
import com.dynamictransport.dynamicone.domain.model.RemoteSessionRequest
import com.dynamictransport.dynamicone.domain.repository.DeviceManagementGateway
import com.dynamictransport.dynamicone.domain.repository.DeviceManagementRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.nio.file.Files
import java.time.Clock
import java.time.Duration
import java.time.Instant

/** Invented sample values for tests; not a real device. */
const val TEST_DEVICE_ID = "6f1d2c3b-4a59-4e6f-8a7b-9c0d1e2f3a4b"
const val TEST_DEVICE_SECRET = "s3cr3t-s3cr3t-s3cr3t-s3cr3t-s3cr3t-s3cr3t-1"

/** Stands in for the Android Keystore box: the point in tests is that nothing is stored in plain text. */
class XorCryptoBox : CryptoBox {
    override fun encrypt(plain: ByteArray): ByteArray = ByteArray(plain.size) { (plain[it].toInt() xor 0x5A).toByte() }

    override fun decrypt(data: ByteArray): ByteArray = encrypt(data)
}

fun deviceStatus(isDeviceOwner: Boolean = true, serialNumber: String? = "SN-0001", deviceKind: String = "phone") = DeviceStatus(
    appVersion = "0.3.0",
    appVersionCode = 4,
    osVersion = "14",
    sdkInt = 34,
    securityPatch = "2026-08-05",
    isDeviceOwner = isDeviceOwner,
    accessibilityEnabled = false,
    batteryPercent = 81,
    isCharging = false,
    networkType = "wifi",
    storageFreeMb = 41_200,
    storageTotalMb = 118_000,
    locale = "tr-TR",
    manufacturer = "HAMMER",
    model = "Iron 5",
    serialNumber = serialNumber,
    deviceKind = deviceKind,
)

class FixedDeviceStatusCollector(var status: DeviceStatus = deviceStatus()) : DeviceStatusCollector {
    override fun collect(): DeviceStatus = status
}

class FakeDevicePolicyController(
    override var isDeviceOwner: Boolean = true,
    override var isAdminActive: Boolean = true,
    override var canReboot: Boolean = true,
) : DevicePolicyController {
    /** Everything the device was told to do, in order. */
    val calls = mutableListOf<String>()
    val restrictions = mutableMapOf<DeviceRestriction, Boolean>()
    var uninstallBlocked = false
        private set
    val grantedPermissions = mutableListOf<String>()
    var failure: RuntimeException? = null

    private fun act(call: String) {
        failure?.let { throw it }
        calls += call
    }

    override fun lockNow() = act("lock")

    override fun reboot() = act("reboot")

    override fun wipeData() = act("wipe")

    override fun setRestriction(restriction: DeviceRestriction, blocked: Boolean) {
        failure?.let { throw it }
        restrictions[restriction] = blocked
    }

    override fun setUninstallBlocked(blocked: Boolean) {
        uninstallBlocked = blocked
    }

    /** How often the phone's data roaming switch was turned on; [dataRoamingRefused] is a phone that does not let it. */
    var dataRoamingOn = 0
        private set
    var dataRoamingRefused = false

    override fun enableDataRoaming() {
        if (dataRoamingRefused) throw SecurityException("data roaming")
        dataRoamingOn++
    }

    override fun grantOwnPermission(permission: String): Boolean {
        grantedPermissions += permission
        return true
    }

    override var canRestrictMeteredData: Boolean = true

    /** Every list the system was told, in order. */
    val meteredDataCalls = mutableListOf<List<String>>()

    override fun setMeteredDataDisabledPackages(packages: List<String>): List<String> {
        failure?.let { throw it }
        meteredDataCalls += packages
        return emptyList()
    }

    var locationEnabled = 0
        private set

    override fun enableLocation() {
        locationEnabled++
    }

    /** The apps hidden right now; [refusedToHide] are apps the system will not hide. */
    val hiddenApps = mutableSetOf<String>()
    val refusedToHide = mutableSetOf<String>()

    override fun setApplicationHidden(packageName: String, hidden: Boolean): Boolean {
        failure?.let { throw it }
        if (hidden && packageName in refusedToHide) return false
        calls += (if (hidden) "hide:" else "show:") + packageName
        if (hidden) hiddenApps += packageName else hiddenApps -= packageName
        return true
    }

    override fun isApplicationHidden(packageName: String): Boolean = packageName in hiddenApps
}

/** The phone's launcher apps; hidden ones stay listed, like the package manager lists them. */
class FakePhoneAppCatalog(
    override val ownPackage: String = "com.dynamictransport.dynamicone",
    var apps: List<CatalogApp> = listOf(
        CatalogApp("com.dynamictransport.dynamicone", "DynamicONE", false),
        CatalogApp("com.google.android.dialer", "Phone", true),
        CatalogApp("com.google.android.youtube", "YouTube", true),
        CatalogApp("de.dkv.app", "DKV", false),
        CatalogApp("com.whatsapp", "WhatsApp", false),
    ),
    var protected: Set<String> = setOf("com.dynamictransport.dynamicone", "com.google.android.dialer"),
) : PhoneAppCatalog {
    override fun launcherApps(alsoHidden: Set<String>): List<CatalogApp> = apps

    override fun protectedPackages(): Set<String> = protected

    override fun icon(packageName: String): ByteArray? = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
}

class FakeMobileDataUsage(var bytes: Long? = 0L) : MobileDataUsage {
    /** The start of every period that was asked for. */
    val starts = mutableListOf<Long>()

    override fun bytesBetween(startMillis: Long, endMillis: Long): Long? {
        starts += startMillis
        return bytes
    }
}

/** docs/29 §17: the data used abroad and whether the phone is abroad now. */
class FakeMobileRoaming(var bytes: Long? = 0L, var roamingNow: Boolean? = false) : MobileRoaming {
    override fun bytesBetween(startMillis: Long, endMillis: Long): Long? = bytes

    override fun isRoamingNow(): Boolean? = roamingNow
}

class FakeTetheringQuotaNotice : TetheringQuotaNotice {
    val shown = mutableListOf<String>()

    override fun show(reason: String) {
        shown += reason
    }
}

class FakeInstalledApps(
    override val ownPackage: String = "com.dynamictransport.dynamicone",
    var launchers: Set<String> = setOf("com.dynamictransport.dynamicone", "com.android.chrome", "com.whatsapp", "com.google.android.youtube"),
) : InstalledApps {
    override fun launcherPackages(): Set<String> = launchers
}

/** Stands in for `WallpaperManager`: remembers the images and whether the driver's block was lifted at that moment. */
class FakeDeviceWallpaperSetter(private val controller: FakeDevicePolicyController) : DeviceWallpaperSetter {
    var works = true
    val images = mutableListOf<ByteArray>()
    val blockedWhileSetting = mutableListOf<Boolean?>()

    override fun set(image: File): Boolean {
        blockedWhileSetting += controller.restrictions[DeviceRestriction.SET_WALLPAPER]
        if (works) images += image.readBytes()
        return works
    }
}

class FakeDeviceLocationSource(
    var freshFix: DeviceLocation? = null,
    var lastKnownFix: DeviceLocation? = null,
) : DeviceLocationSource {
    /** The timeout of every fresh read, in order. */
    val freshReads = mutableListOf<Long>()
    var lastKnownReads = 0

    override suspend fun fresh(timeoutMillis: Long): DeviceLocation? {
        freshReads += timeoutMillis
        return freshFix
    }

    override fun lastKnown(): DeviceLocation? {
        lastKnownReads++
        return lastKnownFix
    }
}

class FakeBeaconScanner(var works: Boolean = true) : BeaconScanner {
    var starts = 0
    var stops = 0
    var listening = false

    override fun ensureStarted(): Boolean {
        starts++
        listening = works
        return works
    }

    override fun stop() {
        stops++
        listening = false
    }
}

class FakeBluetoothRadio(var on: Boolean? = true, var switchable: Boolean = true) : BluetoothRadio {
    val calls = mutableListOf<String>()
    var listener: ((Boolean) -> Unit)? = null

    override val isOn: Boolean? get() = on

    override fun switchOn(): Boolean {
        calls += "on"
        if (switchable) on = true
        return switchable
    }

    override fun switchOff(): Boolean {
        calls += "off"
        if (switchable) on = false
        return switchable
    }

    override fun watch(onChange: (on: Boolean) -> Unit) {
        listener = onChange
    }
}

class FakeBeaconReportScheduler : BeaconReportScheduler {
    var requests = 0
    var cancels = 0

    override fun requestReport() {
        requests++
    }

    override fun cancel() {
        cancels++
    }
}

/** docs/29 §6 without Android: the settings of a managed phone and the check-in that reports them. */
class ManagedDeviceHarness(
    val state: DeviceManagementStateStore,
    val controller: FakeDevicePolicyController = FakeDevicePolicyController(),
    val gateway: DeviceManagementGateway = FakeDeviceManagementGateway(),
    val clock: Clock = MutableClock(),
    pushTokens: DevicePushTokenSource = FakeDevicePushTokenSource(),
    accounts: DeviceAccountSource = DeviceAccountSource.None,
    sim: SimReports = SimReports.None,
    connection: ConnectionReports = ConnectionReports.None,
) {
    val usage = FakeMobileDataUsage()
    val roaming = FakeMobileRoaming()
    val quotaNotice = FakeTetheringQuotaNotice()
    val apps = FakeInstalledApps()
    val wallpaperSetter = FakeDeviceWallpaperSetter(controller)
    val location = FakeDeviceLocationSource()
    val catalog = FakePhoneAppCatalog()
    val appControl = DeviceAppControl(controller, state, catalog, NoOpLogger)
    val cacheDir: File = Files.createTempDirectory("managed-device-test").toFile().apply { deleteOnExit() }
    val beaconScanner = FakeBeaconScanner()
    val beaconScheduler = FakeBeaconReportScheduler()
    val beaconBuffer = BeaconSightingBuffer()
    val beaconOutbox = BeaconOutbox(AppDirectories(cacheDir, cacheDir), TEST_JSON, NoOpLogger)
    val beacons = TrailerBeaconScanning(controller, beaconScanner, beaconScheduler, beaconBuffer, beaconOutbox, state, NoOpLogger)
    val beaconReporter = BeaconReporter(beaconBuffer, beaconOutbox, location, state, gateway, NoOpLogger)
    val contactBook = FakePhoneContactBook()
    val contacts = DefaultContactsSync(controller, contactBook, state, NoOpLogger)
    val bluetoothRadio = FakeBluetoothRadio()
    val bluetooth = BluetoothKeeper(controller, bluetoothRadio, state, beacons, NoOpLogger, CoroutineScope(Dispatchers.Unconfined))
    val settings = ManagedDeviceSettings(
        controller,
        state,
        usage,
        apps,
        DeviceWallpaperSync(gateway, wallpaperSetter, controller, state, AppDirectories(cacheDir, cacheDir), NoOpLogger, Dispatchers.Unconfined),
        DeviceLocator(location, clock),
        appControl,
        beacons,
        contacts,
        clock,
        NoOpLogger,
        roaming,
        quotaNotice,
        bluetooth,
    )
    val checkIns = DeviceCheckInSender(gateway, FixedDeviceStatusCollector(), pushTokens, state, settings, accounts, sim, connection)
}


class FakeDeviceAlerts(var canNotify: Boolean = true) : DeviceAlerts {
    val rings = mutableListOf<Int>()
    val messages = mutableListOf<Triple<String, String, String>>()
    var stops = 0

    override fun ensureChannels() = Unit

    override fun ring(seconds: Int): Boolean {
        if (canNotify) rings += seconds
        return canNotify
    }

    override fun stopRing() {
        stops++
    }

    override fun showMessage(commandId: String, title: String, body: String): Boolean {
        if (canNotify) messages += Triple(commandId, title, body)
        return canNotify
    }
}

class FakeRemoteSessionCommands(var outcome: RemoteRequestOutcome = RemoteRequestOutcome.PROMPTED) : RemoteSessionCommands {
    val requests = mutableListOf<RemoteSessionRequest>()
    val ended = mutableListOf<String>()
    val declinedUnanswered = mutableListOf<String>()

    override suspend fun request(request: RemoteSessionRequest): RemoteRequestOutcome {
        requests += request
        return outcome
    }

    override suspend fun end(sessionId: String) {
        ended += sessionId
    }

    override suspend fun declineUnanswered(sessionId: String) {
        declinedUnanswered += sessionId
    }
}

class FakeAccountSessionCommands(
    var signInOutcome: AccountSignInOutcome = AccountSignInOutcome.SIGNED_IN,
    var signedIn: Boolean = true,
) : AccountSessionCommands {
    /** Command id and the user id of its payload. */
    val signIns = mutableListOf<Pair<String, String?>>()
    var signOuts = 0

    override suspend fun signIn(commandId: String, userId: String?): AccountSignInOutcome {
        signIns += commandId to userId
        return signInOutcome
    }

    override suspend fun signOut(): Boolean {
        signOuts++
        return signedIn
    }
}

class FakeDeviceCheckInScheduler : DeviceCheckInScheduler {
    val periodic = mutableListOf<Pair<Long, Boolean>>()
    var requests = 0
    var stops = 0

    override fun startPeriodic(intervalSeconds: Long, replace: Boolean) {
        periodic += intervalSeconds to replace
    }

    override fun requestCheckIn() {
        requests++
    }

    override fun stop() {
        stops++
    }
}

class FakeDeviceManagementGateway : DeviceManagementGateway {
    /** Everything sent to the server, in order. */
    val calls = mutableListOf<String>()
    var enrollFailure: RemoteException? = null
    var enrollment = DeviceEnrollment(DeviceCredential(TEST_DEVICE_ID, TEST_DEVICE_SECRET), checkInSeconds = 900)
    var checkInFailure: RemoteException? = null

    /** One answer per check-in; the last one repeats. */
    val checkIns = ArrayDeque<DeviceCheckIn>()
    var resultFailure: RemoteException? = null
    val results = mutableListOf<Pair<String, DeviceCommandResult>>()
    val declined = mutableListOf<String>()
    var lastPushToken: String? = null
    var lastPolicyVersionApplied: Int? = null
    var enrolledCode: String? = null
    var enrolledStatus: DeviceStatus? = null

    override suspend fun enroll(enrollmentCode: String, installationId: String, status: DeviceStatus): DeviceEnrollment {
        calls += "enroll"
        enrollFailure?.let { throw it }
        enrolledCode = enrollmentCode
        enrolledStatus = status
        return enrollment
    }

    /** The docs/29 §6.5 part of every check-in that arrived, in order. */
    val managedReports = mutableListOf<DeviceManagedReport>()

    override suspend fun checkIn(status: DeviceStatus, pushToken: String?, policyVersionApplied: Int?, managed: DeviceManagedReport): DeviceCheckIn {
        calls += "check-in"
        checkInFailure?.let { throw it }
        lastPushToken = pushToken
        lastPolicyVersionApplied = policyVersionApplied
        managedReports += managed
        return (if (checkIns.size > 1) checkIns.removeFirst() else checkIns.firstOrNull()) ?: DeviceCheckIn(900, null, emptyList())
    }

    override suspend fun postCommandResult(commandId: String, result: DeviceCommandResult) {
        calls += "result:$commandId:${result.status.wireName}"
        resultFailure?.let { throw it }
        results += commandId to result
    }

    override suspend fun declineRemoteSession(sessionId: String) {
        calls += "decline:$sessionId"
        declined += sessionId
    }

    var downloadFailure: Exception? = null

    /** What the server sends as the APK. */
    var downloadBytes = ByteArray(0)

    /** The next downloads lose the connection, each after this many bytes more. */
    val downloadBreaksAfter = ArrayDeque<Int>()

    /** The server sends only the rest of a file whose first bytes the device has (docs/29 §5.2). */
    var downloadResumes = true

    /** The byte each download started from. */
    val downloadStarts = mutableListOf<Int>()

    override suspend fun downloadAppRelease(releaseId: String, target: File, maxBytes: Long) {
        calls += "download:$releaseId"
        downloadFailure?.let {
            // A download that broke off leaves a part of the file behind.
            target.writeBytes(downloadBytes.copyOf(downloadBytes.size / 2))
            throw it
        }
        val all = downloadBytes.copyOf(minOf(downloadBytes.size.toLong(), maxBytes).toInt())
        val from = if (downloadResumes && target.length() in 1 until all.size) target.length().toInt() else 0
        downloadStarts += from
        downloadBreaksAfter.removeFirstOrNull()?.let { bytes ->
            target.writeBytes(all.copyOf(minOf(all.size, from + bytes)))
            throw RemoteException.Offline()
        }
        target.writeBytes(all)
    }

    /** What the server sends as the APK of another app (docs/29 §13.1), by package id; an unknown id is a 404. */
    val appPackages = mutableMapOf<String, ByteArray>()

    override suspend fun downloadAppPackage(packageId: String, target: File, maxBytes: Long) {
        calls += "package:$packageId"
        val bytes = appPackages[packageId] ?: throw RemoteException.NotFound()
        target.writeBytes(bytes.copyOf(minOf(bytes.size.toLong(), maxBytes).toInt()))
    }

    /** What the server sends for each print document id (docs/29 §23.2); an unknown id is a 404. */
    val printDocuments = mutableMapOf<String, ByteArray>()

    override suspend fun downloadPrintDocument(documentId: String, target: File, maxBytes: Long) {
        calls += "print:$documentId"
        val bytes = printDocuments[documentId] ?: throw RemoteException.NotFound()
        target.writeBytes(bytes.copyOf(minOf(bytes.size.toLong(), maxBytes).toInt()))
    }

    /** What the server sends for each wallpaper id (docs/29 §6.3); an unknown id is a 404. */
    val wallpapers = mutableMapOf<String, ByteArray>()

    override suspend fun downloadWallpaper(wallpaperId: String, target: File, maxBytes: Long) {
        calls += "wallpaper:$wallpaperId"
        val bytes = wallpapers[wallpaperId] ?: throw RemoteException.NotFound()
        target.writeBytes(bytes.copyOf(minOf(bytes.size.toLong(), maxBytes).toInt()))
    }

    /** Every app list that arrived (docs/29 §8.2), with its fingerprint. */
    val appReports = mutableListOf<Pair<String, List<PhoneApp>>>()
    var appsFailure: RemoteException? = null

    override suspend fun reportApps(hash: String, apps: List<PhoneApp>) {
        calls += "apps"
        appsFailure?.let { throw it }
        appReports += hash to apps
    }

    /** Every report of trailer tags that arrived (docs/29 §9.2). */
    val beaconReports = mutableListOf<BeaconReport>()
    var beaconFailure: RemoteException? = null

    override suspend fun reportBeacons(report: BeaconReport) {
        calls += "beacons"
        beaconFailure?.let { throw it }
        beaconReports += report
    }
}

/** Stands in for `PackageInstaller`: remembers what it was given; the test plays the system's answer. */
class FakeAppUpdateInstaller(
    override var installedVersionCode: Long = 4,
    override var freeBytes: Long = 1L shl 30,
) : AppUpdateInstaller {
    override val downloadDirectory: File = Files.createTempDirectory("app-update-test").toFile().apply { deleteOnExit() }

    /** Command id and the bytes of the file at the moment of the hand-over. */
    val installs = mutableListOf<Pair<String, ByteArray>>()
    val abandoned = mutableListOf<Int>()
    var installFailure: Exception? = null

    /** Runs when the installer is asked, before it answers or fails: what the phone looked like at that moment. */
    var onInstall: () -> Unit = {}

    override fun install(commandId: String, apk: File): Int {
        onInstall()
        installFailure?.let { throw it }
        installs += commandId to apk.readBytes()
        return SESSION_ID
    }

    override fun abandon(sessionId: Int) {
        abandoned += sessionId
    }

    var leftOverAbandoned = 0

    override fun abandonLeftOver() {
        leftOverAbandoned++
    }

    companion object {
        const val SESSION_ID = 7
    }
}

fun appUpdater(
    ledger: DeviceCommandLedger,
    gateway: DeviceManagementGateway,
    installer: AppUpdateInstaller = FakeAppUpdateInstaller(),
    scheduler: DeviceCheckInScheduler = FakeDeviceCheckInScheduler(),
    scope: CoroutineScope = CoroutineScope(Job()),
    installBlock: AppInstallBlock = AppInstallBlock(FakeDevicePolicyController(), NoOpLogger),
    prompt: AppUpdatePrompt = FakeAppUpdatePrompt(),
    clock: Clock = MutableClock(),
    /** A test that waits out the pause between two download tries passes its own dispatcher: the pause is then virtual. */
    io: CoroutineDispatcher = Dispatchers.Unconfined,
) = AppUpdater(installer, gateway, ledger, DeviceCommandReporter(ledger, gateway), scheduler, installBlock, prompt, clock, NoOpLogger, scope, io)

/** Remembers what the driver was shown. */
class FakeAppUpdatePrompt : AppUpdatePrompt {
    val shown = mutableListOf<String>()
    var dismissed = 0

    override fun show(commandId: String, confirm: Intent) {
        shown += commandId
    }

    override fun dismiss() {
        dismissed++
    }
}

/** Stands in for `PackageInstaller` with other apps: remembers what it was given; the test plays the system's answer. */
class FakeAppPackageInstaller(
    /** Package and version of the apps on the phone. */
    val installed: MutableMap<String, Long> = mutableMapOf(),
    override var freeBytes: Long = 1L shl 30,
) : AppPackageInstaller {
    override val downloadDirectory: File = Files.createTempDirectory("app-package-test").toFile().apply { deleteOnExit() }

    /** Command id, package and the bytes of the file (of all parts, one after the other) at the moment of the hand-over. */
    val installs = mutableListOf<Triple<String, String, ByteArray>>()

    /** Per installation: the parts' names and bytes, in the order they were handed over. */
    val parts = mutableListOf<List<Pair<String, ByteArray>>>()
    val abandoned = mutableListOf<Int>()
    var installFailure: Exception? = null

    /** Runs when the installer is asked: a test answers from here. */
    var onInstall: (commandId: String, packageName: String) -> Unit = { _, _ -> }

    override fun installedVersionCode(packageName: String): Long? = installed[packageName]

    override fun install(commandId: String, packageName: String, parts: List<ApkPart>): Int {
        installFailure?.let { throw it }
        val read = parts.map { part -> part.name to part.open().use { it.readBytes() } }
        this.parts += read
        installs += Triple(commandId, packageName, read.fold(ByteArray(0)) { all, (_, bytes) -> all + bytes })
        onInstall(commandId, packageName)
        return SESSION_ID
    }

    override fun abandon(sessionId: Int) {
        abandoned += sessionId
    }

    companion object {
        const val SESSION_ID = 11
    }
}

fun appInstaller(
    gateway: DeviceManagementGateway = FakeDeviceManagementGateway(),
    installer: AppPackageInstaller = FakeAppPackageInstaller(),
    catalog: PhoneAppCatalog = FakePhoneAppCatalog(),
    installBlock: AppInstallBlock = AppInstallBlock(FakeDevicePolicyController(), NoOpLogger),
) = AppInstaller(installer, gateway, catalog, installBlock, NoOpLogger, Dispatchers.Unconfined)

/** Stands in for the system's "add a Google account" screens: [accountName] is what the person added, or null. */
class FakeGoogleAccountAdder(var accountName: String? = null) : GoogleAccountAdder {
    var asked = 0

    override suspend fun add(activity: Activity): String? {
        asked++
        return accountName
    }
}

/** Stands in for the system's uninstaller: remembers what it was asked; the test plays the answer. */
class FakeAppRemover(
    val states: MutableMap<String, AppRemovalState> = mutableMapOf(),
) : AppRemover {
    /** Command id and package, in order. */
    val uninstalls = mutableListOf<Pair<String, String>>()
    var failure: RuntimeException? = null

    /** Runs when the system is asked: a test answers from here. */
    var onUninstall: (commandId: String, packageName: String) -> Unit = { _, _ -> }

    override fun state(packageName: String): AppRemovalState = states[packageName] ?: AppRemovalState.NOT_INSTALLED

    override fun uninstall(commandId: String, packageName: String) {
        failure?.let { throw it }
        uninstalls += commandId to packageName
        onUninstall(commandId, packageName)
    }
}

fun appUninstaller(
    controller: DevicePolicyController = FakeDevicePolicyController(),
    remover: AppRemover = FakeAppRemover(),
    catalog: PhoneAppCatalog = FakePhoneAppCatalog(),
) = AppUninstaller(remover, catalog, controller, NoOpLogger)

class FakeDevicePushTokenSource(var token: String? = "fcm-token-1") : DevicePushTokenSource {
    override suspend fun current(): String? = token
}

class FakeRemoteControlAccess(
    override var isEnabled: Boolean = false,
    override var canSelfEnable: Boolean = false,
    override var isSupported: Boolean = true,
) : RemoteControlAccess {
    override val changes = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    var selfEnables = 0

    override fun selfEnable(): Boolean {
        selfEnables++
        if (canSelfEnable) isEnabled = true
        return isEnabled
    }

    /** The driver (or adb) switched the service in the system settings. */
    fun switchOutside(enabled: Boolean) {
        isEnabled = enabled
        changes.tryEmit(Unit)
    }
}

class FakeDeviceManagementRepository : DeviceManagementRepository {
    override val enrolled = MutableStateFlow(false)
    override val lastCheckInAt = MutableStateFlow<Instant?>(null)
    override val locationShared = MutableStateFlow(false)
    override val setup = MutableStateFlow<PhoneSetup?>(null)
    val googleAccountsAdded = mutableListOf<String>()

    override suspend fun onGoogleAccountAdded(accountName: String) {
        googleAccountsAdded += accountName
        setup.value = setup.value?.copy(addedGoogleAccount = accountName)
    }

    var enrollResult = EnrollResult.ENROLLED
    var checkInResult = CheckInResult.DONE
    val codes = mutableListOf<String>()
    var checkIns = 0
    var quickCheckIns = 0

    override suspend fun isEnrolled(): Boolean = enrolled.value

    override suspend fun enroll(code: String): EnrollResult {
        codes += code
        if (enrollResult == EnrollResult.ENROLLED) {
            enrolled.value = true
            lastCheckInAt.value = TEST_NOW
        }
        return enrollResult
    }

    override suspend fun checkIn(quick: Boolean): CheckInResult {
        checkIns++
        if (quick) quickCheckIns++
        return checkInResult
    }
}

class FakeRemoteSessionNotifier : RemoteSessionNotifier {
    val shown = mutableListOf<RemoteSessionRequest>()
    var cancels = 0

    override fun ensureChannels() = Unit

    override fun showRequest(request: RemoteSessionRequest, remaining: Duration) {
        shown += request
    }

    override fun cancelRequest() {
        cancels++
    }
}

class FakeScreenStreamLauncher : ScreenStreamLauncher {
    val started = mutableListOf<String>()
    var stops = 0

    override fun start(sessionId: String, resultCode: Int, permission: Intent) {
        started += sessionId
    }

    override fun stop() {
        stops++
    }
}

fun command(id: String, type: String, payload: Map<String, String> = emptyMap(), expiresAt: Instant? = TEST_NOW.plusSeconds(3_600)) =
    DeviceCommand(id, type, payload, expiresAt)

/** A contact list in memory; [refuse] makes the phone turn every new contact down, [failure] makes every call throw. */
class FakePhoneContactBook : PhoneContactBook {
    /** Row id to name and number, the driver's own contacts included. */
    val rows = mutableMapOf<Long, Pair<String, String>>()
    var refuse = false
    var failure: RuntimeException? = null
    private var nextId = 100L

    override fun add(name: String, phone: String): Long? {
        failure?.let { throw it }
        if (refuse) return null
        return nextId++.also { rows[it] = name to phone }
    }

    override fun exists(rawContactId: Long): Boolean {
        failure?.let { throw it }
        return rawContactId in rows
    }

    override fun remove(rawContactId: Long) {
        failure?.let { throw it }
        rows.remove(rawContactId)
    }
}
