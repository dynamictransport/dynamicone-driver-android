package com.dynamictransport.dynamicone.data.real

import com.dynamictransport.dynamicone.core.common.AppLogger
import com.dynamictransport.dynamicone.core.common.toInstantOrNull
import com.dynamictransport.dynamicone.core.mdm.AppControlRule
import com.dynamictransport.dynamicone.core.mdm.DeviceCheckInScheduler
import com.dynamictransport.dynamicone.core.mdm.DeviceCheckInSender
import com.dynamictransport.dynamicone.core.mdm.DeviceCommandExecutor
import com.dynamictransport.dynamicone.core.mdm.DeviceCommandLedger
import com.dynamictransport.dynamicone.core.mdm.DeviceCredentialStore
import com.dynamictransport.dynamicone.core.mdm.DeviceManagementStateStore
import com.dynamictransport.dynamicone.core.mdm.DevicePolicyApplier
import com.dynamictransport.dynamicone.core.mdm.DeviceStatusCollector
import com.dynamictransport.dynamicone.core.mdm.ManagedDeviceSettings
import com.dynamictransport.dynamicone.core.network.MdmApi
import com.dynamictransport.dynamicone.core.network.MdmAppsReportDto
import com.dynamictransport.dynamicone.core.network.MdmBeaconPositionDto
import com.dynamictransport.dynamicone.core.network.MdmBeaconReportDto
import com.dynamictransport.dynamicone.core.network.MdmBeaconSightingDto
import com.dynamictransport.dynamicone.core.network.MdmReportedAppDto
import com.dynamictransport.dynamicone.core.network.MdmContactDto
import com.dynamictransport.dynamicone.core.network.MdmSetupDto
import com.dynamictransport.dynamicone.core.network.MdmCellularDto
import com.dynamictransport.dynamicone.core.network.MdmConnectionDto
import com.dynamictransport.dynamicone.core.network.MdmOutageDto
import com.dynamictransport.dynamicone.core.network.MdmSimDto
import com.dynamictransport.dynamicone.core.network.MdmSimEventDto
import com.dynamictransport.dynamicone.core.network.MdmSimSlotDto
import com.dynamictransport.dynamicone.core.network.MdmCheckInRequestDto
import com.dynamictransport.dynamicone.core.network.MdmCheckInResponseDto
import com.dynamictransport.dynamicone.core.network.MdmCommandResultRequestDto
import com.dynamictransport.dynamicone.core.network.MdmEnrollRequestDto
import com.dynamictransport.dynamicone.core.network.MdmErrorCodes
import com.dynamictransport.dynamicone.core.network.MdmLocationDto
import com.dynamictransport.dynamicone.core.network.MdmWallpaperDto
import com.dynamictransport.dynamicone.core.network.RemoteException
import com.dynamictransport.dynamicone.core.network.apiCall
import com.dynamictransport.dynamicone.core.network.requireSuccess
import com.dynamictransport.dynamicone.core.security.SessionPreferences
import com.dynamictransport.dynamicone.domain.model.BeaconReport
import com.dynamictransport.dynamicone.domain.model.CheckInResult
import com.dynamictransport.dynamicone.domain.model.CellularConnection
import com.dynamictransport.dynamicone.domain.model.DeviceCheckIn
import com.dynamictransport.dynamicone.domain.model.DeviceCommand
import com.dynamictransport.dynamicone.domain.model.DeviceCommandResult
import com.dynamictransport.dynamicone.domain.model.DeviceCredential
import com.dynamictransport.dynamicone.domain.model.DeviceEnrollment
import com.dynamictransport.dynamicone.domain.model.DeviceManagedReport
import com.dynamictransport.dynamicone.domain.model.DeviceWallpaper
import com.dynamictransport.dynamicone.domain.model.DevicePolicy
import com.dynamictransport.dynamicone.domain.model.DeviceContact
import com.dynamictransport.dynamicone.domain.model.DeviceSetup
import com.dynamictransport.dynamicone.domain.model.PhoneSetup
import com.dynamictransport.dynamicone.domain.model.DeviceStatus
import com.dynamictransport.dynamicone.domain.model.EnrollResult
import com.dynamictransport.dynamicone.domain.model.EnrollmentCode
import com.dynamictransport.dynamicone.domain.model.PhoneApp
import com.dynamictransport.dynamicone.domain.repository.AppInfo
import com.dynamictransport.dynamicone.domain.repository.DeviceManagementGateway
import com.dynamictransport.dynamicone.domain.repository.DeviceManagementRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.ResponseBody
import retrofit2.Response
import java.io.File
import java.io.FileOutputStream
import java.time.Clock
import java.time.Instant
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

/** The MDM endpoints over Retrofit (docs/29 §3). DTOs stop here. */
@Singleton
class ApiDeviceManagementGateway @Inject constructor(
    private val api: MdmApi,
) : DeviceManagementGateway {

    override suspend fun enroll(enrollmentCode: String, installationId: String, status: DeviceStatus): DeviceEnrollment {
        val response = apiCall {
            api.enroll(
                MdmEnrollRequestDto(
                    enrollmentCode = enrollmentCode,
                    installationId = installationId,
                    manufacturer = status.manufacturer,
                    model = status.model,
                    serialNumber = status.serialNumber,
                    osVersion = status.osVersion,
                    sdkInt = status.sdkInt,
                    appVersion = status.appVersion,
                    appVersionCode = status.appVersionCode,
                    isDeviceOwner = status.isDeviceOwner,
                    deviceKind = status.deviceKind,
                ),
            )
        }
        val deviceId = response.deviceId?.takeIf { it.isNotBlank() } ?: throw RemoteException.InvalidResponse()
        val deviceSecret = response.deviceSecret?.takeIf { it.isNotBlank() } ?: throw RemoteException.InvalidResponse()
        return DeviceEnrollment(DeviceCredential(deviceId, deviceSecret), response.checkInSeconds)
    }

    override suspend fun checkIn(
        status: DeviceStatus,
        pushToken: String?,
        policyVersionApplied: Int?,
        managed: DeviceManagedReport,
    ): DeviceCheckIn = apiCall {
        api.checkIn(
            MdmCheckInRequestDto(
                appVersion = status.appVersion,
                appVersionCode = status.appVersionCode,
                osVersion = status.osVersion,
                sdkInt = status.sdkInt,
                securityPatch = status.securityPatch,
                isDeviceOwner = status.isDeviceOwner,
                accessibilityEnabled = status.accessibilityEnabled,
                batteryPercent = status.batteryPercent,
                isCharging = status.isCharging,
                networkType = status.networkType,
                storageFreeMb = status.storageFreeMb,
                storageTotalMb = status.storageTotalMb,
                pushToken = pushToken,
                locale = status.locale,
                policyVersionApplied = policyVersionApplied,
                mobileDataPeriodMb = managed.mobileDataPeriodMb,
                mobileDataPeriodStart = managed.mobileDataPeriodStart,
                mobileDataRestricted = managed.mobileDataRestricted,
                mobileDataRoamingPeriodMb = managed.mobileDataRoamingPeriodMb,
                tetheringQuotaBlock = managed.tetheringQuotaBlock,
                wallpaperIdApplied = managed.wallpaperIdApplied,
                location = managed.location?.let { MdmLocationDto(it.lat, it.lon, it.accuracyM, it.at.toString()) },
                appsHash = managed.appsHash,
                accountSignedIn = managed.accountSignedIn,
                accountUserId = managed.accountUserId,
                accountDisplayName = managed.accountDisplayName,
                googleAccountAdded = managed.googleAccountAdded,
                deviceKind = status.deviceKind,
                bluetoothOn = managed.bluetoothOn,
                sim = managed.sim?.let { sim ->
                    MdmSimDto(
                        slots = sim.slots.map { MdmSimSlotDto(it.slot, it.state, it.carrier, it.iccid) },
                        events = sim.events.map { MdmSimEventDto(it.id, it.slot, it.change, it.at.toString(), it.carrier, it.iccid) },
                    )
                },
                connection = managed.connection?.let { connection ->
                    MdmConnectionDto(
                        transport = connection.state.transport,
                        validated = connection.state.validated,
                        airplaneMode = connection.state.airplaneMode,
                        cellular = connection.state.cellular?.let {
                            MdmCellularDto(it.operator?.take(CellularConnection.MAX_OPERATOR_LENGTH), it.generation, it.signalLevel, it.roaming, it.dataEnabled, it.dataRoamingEnabled)
                        },
                        roundTripMs = connection.roundTripMs,
                        outages = connection.outages.map { MdmOutageDto(it.id, it.from.toString(), it.to.toString(), it.cause) },
                    )
                },
            ),
        )
    }.toDomain()

    override suspend fun postCommandResult(commandId: String, result: DeviceCommandResult) {
        apiCall { api.postCommandResult(commandId, MdmCommandResultRequestDto(result.status.wireName, result.detail)).requireSuccess() }
    }

    override suspend fun declineRemoteSession(sessionId: String) {
        apiCall { api.declineRemoteSession(sessionId).requireSuccess() }
    }

    override suspend fun reportApps(hash: String, apps: List<PhoneApp>) {
        val body = MdmAppsReportDto(
            hash = hash,
            apps = apps.map {
                MdmReportedAppDto(it.packageName, it.label, it.system, it.hidden, it.protected, it.iconPng?.let(Base64.getEncoder()::encodeToString))
            },
        )
        apiCall { api.reportApps(body).requireSuccess() }
    }

    override suspend fun reportBeacons(report: BeaconReport) {
        val body = MdmBeaconReportDto(
            position = report.position?.let { MdmBeaconPositionDto(it.lat, it.lon, it.accuracyM, it.speedKmh, it.at.toString()) },
            sightings = report.sightings.map { MdmBeaconSightingDto(it.mac, it.rssi, it.at.toString(), it.data) },
        )
        apiCall { api.reportBeacons(body).requireSuccess() }
    }

    override suspend fun downloadAppRelease(releaseId: String, target: File, maxBytes: Long) =
        download(target, maxBytes, resume = true) { range -> api.downloadAppRelease(releaseId, range) }

    override suspend fun downloadAppPackage(packageId: String, target: File, maxBytes: Long) =
        download(target, maxBytes) { _ -> api.downloadAppPackage(packageId) }

    override suspend fun downloadPrintDocument(documentId: String, target: File, maxBytes: Long) =
        download(target, maxBytes) { _ -> api.downloadPrintDocument(documentId) }

    override suspend fun downloadWallpaper(wallpaperId: String, target: File, maxBytes: Long) =
        download(target, maxBytes) { _ -> api.downloadWallpaper(wallpaperId) }

    /**
     * The body goes to [target] as it arrives, never through memory; reading stops after [maxBytes].
     *
     * With [resume] a part already in [target] is kept (docs/29 §5.2): the server is asked for the bytes after it and,
     * when it answers `206` from exactly that byte on, the body is appended. Any other success is the whole file and
     * is written from the first byte.
     */
    private suspend fun download(
        target: File,
        maxBytes: Long,
        resume: Boolean = false,
        call: suspend (range: String?) -> Response<ResponseBody>,
    ) {
        apiCall {
            withContext(Dispatchers.IO) {
                val have = if (resume) target.length() else 0L
                val from = if (have in 1 until maxBytes) have else 0L
                var response = call(if (from > 0) "bytes=$from-" else null)
                if (from > 0 && response.code() == HTTP_RANGE_NOT_SATISFIABLE) {
                    // The part is as long as the server's file or longer: it is not a part of this file.
                    response.errorBody()?.close()
                    response = call(null)
                }
                response.requireSuccess()
                val body = response.body() ?: throw RemoteException.InvalidResponse()
                body.use {
                    val partial = response.code() == HTTP_PARTIAL_CONTENT
                    val append = partial && from > 0 && response.headers()["Content-Range"]?.startsWith("bytes $from-") == true
                    // A range nobody asked for, or another one than asked for, cannot be put in its place.
                    if (partial && !append) throw RemoteException.InvalidResponse()
                    it.byteStream().use { input ->
                        FileOutputStream(target, append).use { output ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            var written = if (append) from else 0L
                            while (written < maxBytes) {
                                ensureActive()
                                val read = input.read(buffer, 0, minOf(buffer.size.toLong(), maxBytes - written).toInt())
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                written += read
                            }
                        }
                    }
                }
            }
        }
    }

    private fun MdmCheckInResponseDto.toDomain() = DeviceCheckIn(
        checkInSeconds = checkInSeconds,
        policy = policy?.let { dto ->
            // A policy without a version cannot be reported back as applied: it is left alone.
            dto.version?.let { version ->
                DevicePolicy(
                    version = version,
                    blockFactoryReset = dto.blockFactoryReset,
                    blockUnknownSources = dto.blockUnknownSources,
                    blockUsbFileTransfer = dto.blockUsbFileTransfer,
                    blockSafeBoot = dto.blockSafeBoot,
                    blockAddUser = dto.blockAddUser,
                    blockDataRoaming = dto.blockDataRoaming,
                    blockWallpaperChange = dto.blockWallpaperChange,
                    restrictMobileData = dto.restrictMobileData,
                    mobileDataLimitMb = dto.mobileDataLimitMb?.takeIf { it >= 0 },
                    dataPeriodStart = dto.dataPeriodStart?.takeIf { it.isNotBlank() },
                    dataAllowedPackages = dto.dataAllowedPackages.orEmpty().map { it.trim() }.filter { it.isNotEmpty() },
                    trackLocation = dto.trackLocation,
                    wallpaper = dto.wallpaper?.toDomain(),
                    visiblePackages = dto.appControl?.let { control ->
                        control.visiblePackages.orEmpty().map { it.trim() }.filterTo(mutableSetOf()) { it.isNotEmpty() }
                    },
                    beaconScan = dto.beaconScan,
                    blockAppInstall = dto.blockAppInstall,
                    blockTethering = dto.blockTethering,
                    tetheringDataLimitMb = dto.tetheringDataLimitMb?.takeIf { it >= 0 },
                    tetheringRoamingDataLimitMb = dto.tetheringRoamingDataLimitMb?.takeIf { it >= 0 },
                    blockDebugging = dto.blockDebugging,
                    restAlarm = dto.restAlarm,
                    keepBluetoothOn = dto.bluetoothOn ?: true,
                    setup = dto.setup?.toDomain(),
                    contacts = dto.contacts?.toContacts(),
                )
            }
        },
        commands = commands.orEmpty().mapNotNull { dto ->
            val id = dto.id?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            DeviceCommand(id = id, type = dto.type.orEmpty(), payload = dto.payload.plainValues(), expiresAt = dto.expiresAt?.toInstantOrNull())
        },
        reportApps = reportApps,
    )

    /** A wallpaper the phone could not check (docs/29 §6.3) is no wallpaper: the one on the phone is left alone. */
    private fun MdmWallpaperDto.toDomain(): DeviceWallpaper? {
        val id = id?.trim()?.takeIf { WALLPAPER_ID.matches(it) } ?: return null
        val sha256 = sha256?.trim()?.takeIf { SHA_256.matches(it) } ?: return null
        val sizeBytes = sizeBytes?.takeIf { it > 0 } ?: return null
        return DeviceWallpaper(id, sha256.lowercase(), sizeBytes)
    }

    /** docs/29 §13.3: a set-up that asks for nothing is no set-up; a name that cannot be a package is left out. */
    private fun MdmSetupDto.toDomain(): DeviceSetup? {
        val account = googleAccount?.trim()?.takeIf { it.isNotEmpty() && it.length <= DeviceSetup.MAX_ACCOUNT_LENGTH }
        val packages = apps.orEmpty().map { it.trim() }.filter { PACKAGE_NAME.matches(it) }.distinct().take(DeviceSetup.MAX_APPS)
        return if (account == null && packages.isEmpty()) null else DeviceSetup(account, packages)
    }

    /** docs/29 §13.6: an entry without an id, a name or a number that can be dialled is left out. */
    private fun List<MdmContactDto>.toContacts(): List<DeviceContact> = mapNotNull { dto ->
        val id = dto.id?.trim()?.takeIf { it.isNotEmpty() && it.length <= DeviceContact.MAX_ID_LENGTH } ?: return@mapNotNull null
        val name = dto.name?.trim()?.takeIf { it.isNotEmpty() && it.length <= DeviceContact.MAX_NAME_LENGTH } ?: return@mapNotNull null
        val phone = dto.phone?.trim()?.takeIf { CONTACT_PHONE.matches(it) } ?: return@mapNotNull null
        DeviceContact(id, name, phone)
    }.distinctBy { it.id }.take(DeviceContact.MAX_CONTACTS)

    /** The payloads of docs/29 §3.4 are flat: texts and numbers. Nested values are not part of the contract. */
    private fun JsonObject?.plainValues(): Map<String, String> = this.orEmpty()
        .filterValues { it is JsonPrimitive && it !is JsonNull }
        .mapValues { (_, value) -> (value as JsonPrimitive).content }

    private companion object {
        /** The id becomes a part of the download path: nothing but a uuid is accepted. */
        const val HTTP_PARTIAL_CONTENT = 206
        const val HTTP_RANGE_NOT_SATISFIABLE = 416
        val WALLPAPER_ID = Regex("[0-9a-fA-F]{8}-?([0-9a-fA-F]{4}-?){3}[0-9a-fA-F]{12}")
        val SHA_256 = Regex("[0-9a-fA-F]{64}")
        /** docs/29 §13.6: digits with an optional leading +, and the blanks, dashes and brackets people type between them. */
        val CONTACT_PHONE = Regex("\\+?[0-9][0-9 ()/-]{2,28}")
        val PACKAGE_NAME = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
    }
}

/**
 * Device management against the real backend (docs/29). One check-in runs at a time: push, worker and screen may all
 * ask for one.
 */
@Singleton
class RealDeviceManagementRepository @Inject constructor(
    private val gateway: DeviceManagementGateway,
    private val credentials: DeviceCredentialStore,
    private val state: DeviceManagementStateStore,
    private val ledger: DeviceCommandLedger,
    private val sessionPreferences: SessionPreferences,
    private val statusCollector: DeviceStatusCollector,
    private val policyApplier: DevicePolicyApplier,
    private val executor: DeviceCommandExecutor,
    private val checkIns: DeviceCheckInSender,
    private val managed: ManagedDeviceSettings,
    private val scheduler: DeviceCheckInScheduler,
    private val appInfo: AppInfo,
    private val clock: Clock,
    private val logger: AppLogger,
) : DeviceManagementRepository {

    private val checkInMutex = Mutex()

    private val enabled: Boolean get() = appInfo.isDeviceManagementEnabled && !appInfo.isDemoMode

    override val enrolled: Flow<Boolean> = if (enabled) credentials.enrolled else flowOf(false)

    override val lastCheckInAt: Flow<Instant?> = if (enabled) state.lastCheckInAt else flowOf(null)

    override val locationShared: Flow<Boolean> = if (enabled) state.locationShared else flowOf(false)

    override val setup: Flow<PhoneSetup?> = if (enabled) state.setup else flowOf(null)

    override suspend fun onGoogleAccountAdded(accountName: String) {
        if (!enabled) return
        val name = accountName.trim().take(DeviceSetup.MAX_ACCOUNT_LENGTH)
        if (name.isEmpty()) return
        state.setGoogleAccountAdded(name)
        // The account name is not logged.
        logger.event("device_setup_google_account")
        if (credentials.read() != null) scheduler.requestCheckIn()
    }

    override suspend fun isEnrolled(): Boolean = enabled && credentials.read() != null

    override suspend fun enroll(code: String): EnrollResult {
        if (!enabled) return EnrollResult.FAILED
        val enrollmentCode = EnrollmentCode.normalize(code) ?: return EnrollResult.INVALID_CODE
        // A device owner reads its serial number for the office's device list.
        policyApplier.grantOwnerPermissions()
        val enrollment = try {
            gateway.enroll(enrollmentCode, sessionPreferences.installationId(), statusCollector.collect())
        } catch (_: RemoteException.NotFound) {
            return EnrollResult.INVALID_CODE
        } catch (_: RemoteException.Validation) {
            return EnrollResult.INVALID_CODE
        } catch (_: RemoteException.Offline) {
            return EnrollResult.OFFLINE
        } catch (_: RemoteException.ServerUnavailable) {
            return EnrollResult.OFFLINE
        } catch (e: RemoteException) {
            logger.warn("device enrol", e)
            return EnrollResult.FAILED
        }
        // Re-enrolment replaces the secret: what the old enrolment remembered no longer applies.
        ledger.clear()
        state.clearEnrolment()
        credentials.write(enrollment.credential)
        val seconds = interval(enrollment.checkInSeconds)
        state.setCheckInSeconds(seconds)
        scheduler.startPeriodic(seconds, replace = true)
        logger.event("device_enrolled")
        // The first check-in tells the office the phone is there; when it fails now, the worker sends it.
        if (checkIn() != CheckInResult.DONE) scheduler.requestCheckIn()
        return EnrollResult.ENROLLED
    }

    override suspend fun checkIn(quick: Boolean): CheckInResult {
        if (!enabled) return CheckInResult.NOT_ENROLLED
        return checkInMutex.withLock {
            var result = CheckInResult.DONE
            // A finished command is followed by one more check-in (docs/29 §3.2); the rounds are bounded.
            for (round in 1..MAX_ROUNDS) {
                val (outcome, finished) = checkInOnce(quick)
                result = outcome
                if (outcome != CheckInResult.DONE || finished == 0) break
            }
            result
        }
    }

    private suspend fun checkInOnce(quick: Boolean): Pair<CheckInResult, Int> {
        if (credentials.read() == null) return CheckInResult.NOT_ENROLLED to 0
        policyApplier.onEnrolled()
        val reply = try {
            checkIns.send()
        } catch (e: RemoteException.Unauthorized) {
            if (e.problem?.code != MdmErrorCodes.DEVICE_NOT_ENROLLED) return CheckInResult.FAILED to 0
            retire()
            return CheckInResult.RETIRED to 0
        } catch (_: RemoteException.Offline) {
            return CheckInResult.OFFLINE to 0
        } catch (_: RemoteException.ServerUnavailable) {
            return CheckInResult.OFFLINE to 0
        } catch (e: RemoteException) {
            logger.warn("device check-in", e)
            return CheckInResult.FAILED to 0
        }
        state.setLastCheckIn(clock.instant())
        reply.checkInSeconds?.let { seconds ->
            val wanted = interval(seconds)
            if (wanted != state.checkInSeconds()) {
                state.setCheckInSeconds(wanted)
                scheduler.startPeriodic(wanted, replace = true)
            }
        }
        val appsChanged = reply.policy?.let {
            // docs/29 §13.3: kept for the set-up screen, device owner or not.
            state.setSetup(it.setup)
            // docs/29 §22: the wake-up alarm follows the office's switch on every enrolled device.
            state.setRestAlarm(it.restAlarm)
            // docs/29 §17: a used-up data allowance keeps the hotspot off like the office's own block does.
            policyApplier.apply(it, tetheringQuotaReached = managed.tetheringQuotaBlock(it) != null)
            // docs/29 §6, §8: evaluated at every check-in, whatever the policy's version.
            managed.apply(it)
        } ?: false
        // docs/29 §8.2: the office asked for the list, or apps were just hidden or shown.
        if (reply.reportApps || appsChanged) reportApps()
        return CheckInResult.DONE to executor.execute(reply.commands, quick)
    }

    /** A list that cannot be sent now is asked for again by the next check-in: its fingerprint stays unknown to the server. */
    private suspend fun reportApps() {
        val apps = managed.apps() ?: return
        try {
            gateway.reportApps(AppControlRule.hash(apps), apps)
        } catch (e: RemoteException) {
            logger.warn("device apps report", e)
        }
    }

    /** docs/29 §2: the credential goes, the worker stops and the restrictions are lifted. */
    private suspend fun retire() {
        credentials.clear()
        scheduler.stop()
        policyApplier.clear()
        managed.clear()
        ledger.clear()
        state.clearEnrolment()
        logger.event("device_retired")
    }

    private fun interval(seconds: Long?): Long =
        (seconds ?: DeviceManagementStateStore.MIN_CHECK_IN_SECONDS).coerceAtLeast(DeviceManagementStateStore.MIN_CHECK_IN_SECONDS)

    private companion object {
        const val MAX_ROUNDS = 3
    }
}

/** Demo and `app.deviceManagement=false`: the phone is not managed. */
object UnavailableDeviceManagementRepository : DeviceManagementRepository {
    override val enrolled: Flow<Boolean> = flowOf(false)
    override val lastCheckInAt: Flow<Instant?> = flowOf(null)
    override val locationShared: Flow<Boolean> = flowOf(false)
    override val setup: Flow<PhoneSetup?> = flowOf(null)

    override suspend fun onGoogleAccountAdded(accountName: String) = Unit

    override suspend fun isEnrolled(): Boolean = false

    override suspend fun enroll(code: String): EnrollResult = EnrollResult.FAILED

    override suspend fun checkIn(quick: Boolean): CheckInResult = CheckInResult.NOT_ENROLLED
}
