package com.dynamictransport.dynamicone.core.network

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response as HttpResponse
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Streaming
import java.util.concurrent.TimeUnit

/**
 * Device management endpoints (docs/29 §3), relative to `{API_BASE_URL}mdm/`. They are called with the device
 * credential, never with the driver's access token: this API has its own HTTP client ([MdmHttpClients]).
 */
interface MdmApi {

    /** No credential. 404 `enrollment_code_invalid`, 400 `validation_failed`. */
    @POST("enroll")
    suspend fun enroll(@Body body: MdmEnrollRequestDto): MdmEnrollResponseDto

    /** 401 `device_not_enrolled` once the server retired the device. */
    @POST("check-in")
    suspend fun checkIn(@Body body: MdmCheckInRequestDto): MdmCheckInResponseDto

    /** 204; posting twice is harmless. 404 `command_not_found`. */
    @POST("commands/{id}/result")
    suspend fun postCommandResult(@Path("id") commandId: String, @Body body: MdmCommandResultRequestDto): Response<Unit>

    /** 204. */
    @POST("remote-sessions/{sessionId}/decline")
    suspend fun declineRemoteSession(@Path("sessionId") sessionId: String): Response<Unit>

    /**
     * docs/29 §5.2: the APK as `application/vnd.android.package-archive`, read as a stream. 404
     * `app_release_not_found`. With [range] (`bytes=N-`) a server that knows ranges answers `206` with the rest of the
     * file; one that does not answers `200` with the whole file.
     */
    @Streaming
    @GET("app-releases/{releaseId}/download")
    suspend fun downloadAppRelease(
        @Path("releaseId") releaseId: String,
        @Header("Range") range: String? = null,
    ): Response<ResponseBody>

    /** docs/29 §13.1: the APK of another app, like an app release. 404 `app_package_not_found`. */
    @Streaming
    @GET("app-packages/{packageId}/download")
    suspend fun downloadAppPackage(@Path("packageId") packageId: String): Response<ResponseBody>

    /** docs/29 §23.2: the PDF of a `print.document` command, read as a stream. 404 `print_document_not_found`. */
    @Streaming
    @GET("print-documents/{documentId}/download")
    suspend fun downloadPrintDocument(@Path("documentId") documentId: String): Response<ResponseBody>

    /** docs/29 §8.2: 204. */
    @POST("apps")
    suspend fun reportApps(@Body body: MdmAppsReportDto): Response<Unit>

    /** docs/29 §9.2: 204. */
    @POST("beacons")
    suspend fun reportBeacons(@Body body: MdmBeaconReportDto): Response<Unit>

    /**
     * docs/34 §3.2: the session of an `account.signIn` command, in the shape of `auth/login`. 404 `command_not_found`,
     * 409 `account_session_used`.
     */
    @POST("account-session")
    suspend fun accountSession(@Body body: MdmAccountSessionRequestDto): DriverTokenResponseDto

    /** docs/29 §6.3: the company wallpaper, JPEG or PNG, read as a stream. 404 `wallpaper_not_found`. */
    @Streaming
    @GET("wallpapers/{id}")
    suspend fun downloadWallpaper(@Path("id") wallpaperId: String): Response<ResponseBody>
}

@Serializable
data class MdmEnrollRequestDto(
    val enrollmentCode: String,
    val installationId: String,
    val manufacturer: String,
    val model: String,
    val serialNumber: String?,
    val osVersion: String,
    val sdkInt: Int,
    val appVersion: String,
    val appVersionCode: Int,
    val isDeviceOwner: Boolean,
    // docs/29 §3.1: `phone` or `tablet`; null from a build that names no kind (the server then assumes a phone).
    val deviceKind: String? = null,
) {
    /** The code is a one-time secret: kept out of logs. */
    override fun toString(): String = "MdmEnrollRequestDto(installationId=$installationId)"
}

@Serializable
data class MdmEnrollResponseDto(
    val deviceId: String? = null,
    val deviceSecret: String? = null,
    val checkInSeconds: Long? = null,
) {
    override fun toString(): String = "MdmEnrollResponseDto(deviceId=$deviceId)"
}

@Serializable
data class MdmCheckInRequestDto(
    val appVersion: String,
    val appVersionCode: Int,
    val osVersion: String,
    val sdkInt: Int,
    val securityPatch: String?,
    val isDeviceOwner: Boolean,
    val accessibilityEnabled: Boolean,
    val batteryPercent: Int?,
    val isCharging: Boolean,
    val networkType: String,
    val storageFreeMb: Long,
    val storageTotalMb: Long,
    val pushToken: String?,
    val locale: String,
    val policyVersionApplied: Int?,
    // docs/29 §6.5; all null (left out) on a phone that is not device owner.
    val mobileDataPeriodMb: Long?,
    val mobileDataPeriodStart: String?,
    val mobileDataRestricted: Boolean?,
    // docs/29 §17; null (left out) when the phone cannot tell, and from a phone that is not device owner.
    val mobileDataRoamingPeriodMb: Long? = null,
    val tetheringQuotaBlock: String? = null,
    val wallpaperIdApplied: String?,
    val location: MdmLocationDto?,
    // docs/29 §8.1; null on a phone that is not device owner.
    val appsHash: String? = null,
    // docs/34 §2; null from a build that reports no accounts.
    val accountSignedIn: Boolean? = null,
    val accountUserId: String? = null,
    val accountDisplayName: String? = null,
    // docs/29 §13.3; null until an account was added with the app's set-up step.
    val googleAccountAdded: String? = null,
    // docs/29 §3.1: `phone` or `tablet`, repeated so a device enrolled by an older build is corrected.
    val deviceKind: String? = null,
    // docs/29 §15; null (left out) from a device without a SIM slot.
    val sim: MdmSimDto? = null,
    // docs/29 §19; null (left out) from a build that does not watch the connection.
    val connection: MdmConnectionDto? = null,
    // docs/29 §24; null (left out) from a device without Bluetooth.
    val bluetoothOn: Boolean? = null,
) {
    /** The position, the account name and the SIM numbers stay out of logs. */
    override fun toString(): String = "MdmCheckInRequestDto(appVersionCode=$appVersionCode)"
}

@Serializable
data class MdmConnectionDto(
    val transport: String,
    val validated: Boolean,
    val airplaneMode: Boolean,
    val cellular: MdmCellularDto? = null,
    val roundTripMs: Long? = null,
    val outages: List<MdmOutageDto>,
)

@Serializable
data class MdmCellularDto(
    val operator: String? = null,
    val generation: String? = null,
    val signalLevel: Int? = null,
    val roaming: Boolean? = null,
    val dataEnabled: Boolean? = null,
    val dataRoamingEnabled: Boolean? = null,
)

@Serializable
data class MdmOutageDto(
    val id: String,
    val from: String,
    val to: String,
    val cause: String,
)

@Serializable
data class MdmSimDto(
    val slots: List<MdmSimSlotDto>,
    val events: List<MdmSimEventDto>,
) {
    override fun toString(): String = "MdmSimDto(slots=${slots.size}, events=${events.size})"
}

@Serializable
data class MdmSimSlotDto(
    val slot: Int,
    val state: String,
    val carrier: String? = null,
    val iccid: String? = null,
) {
    override fun toString(): String = "MdmSimSlotDto(slot=$slot, state=$state)"
}

@Serializable
data class MdmSimEventDto(
    val id: String,
    val slot: Int,
    val change: String,
    val at: String,
    val carrier: String? = null,
    val iccid: String? = null,
) {
    override fun toString(): String = "MdmSimEventDto(id=$id, slot=$slot, change=$change)"
}

@Serializable
data class MdmAccountSessionRequestDto(
    val commandId: String,
)

@Serializable
data class MdmLocationDto(
    val lat: Double,
    val lon: Double,
    val accuracyM: Double?,
    val at: String,
) {
    override fun toString(): String = "MdmLocationDto"
}

@Serializable
data class MdmCheckInResponseDto(
    val checkInSeconds: Long? = null,
    val policy: MdmPolicyDto? = null,
    val commands: List<MdmCommandDto>? = null,
    val reportApps: Boolean = false,
)

@Serializable
data class MdmAppsReportDto(
    val hash: String,
    val apps: List<MdmReportedAppDto>,
) {
    override fun toString(): String = "MdmAppsReportDto(apps=${apps.size})"
}

@Serializable
data class MdmReportedAppDto(
    val packageName: String,
    val label: String,
    val system: Boolean,
    val hidden: Boolean,
    val protected: Boolean,
    /** Base64 PNG. */
    val icon: String?,
)

@Serializable
data class MdmBeaconReportDto(
    val position: MdmBeaconPositionDto?,
    val sightings: List<MdmBeaconSightingDto>,
) {
    /** The position stays out of logs. */
    override fun toString(): String = "MdmBeaconReportDto(sightings=${sightings.size})"
}

@Serializable
data class MdmBeaconPositionDto(
    val lat: Double,
    val lon: Double,
    val accuracyM: Double?,
    val speedKmh: Double?,
    val at: String,
) {
    override fun toString(): String = "MdmBeaconPositionDto"
}

@Serializable
data class MdmBeaconSightingDto(
    val mac: String,
    val rssi: Int,
    val at: String,
    /** Advertisement and scan response as hex. */
    val data: String?,
)

@Serializable
data class MdmAppControlDto(
    val visiblePackages: List<String>? = null,
)

@Serializable
data class MdmPolicyDto(
    val version: Int? = null,
    val blockFactoryReset: Boolean = false,
    val blockUnknownSources: Boolean = false,
    val blockUsbFileTransfer: Boolean = false,
    val blockSafeBoot: Boolean = false,
    val blockAddUser: Boolean = false,
    // docs/29 §6.1; an older server sends none of them.
    val blockDataRoaming: Boolean = false,
    val blockWallpaperChange: Boolean = false,
    val restrictMobileData: Boolean = false,
    val mobileDataLimitMb: Long? = null,
    val dataPeriodStart: String? = null,
    val dataAllowedPackages: List<String>? = null,
    val trackLocation: Boolean = false,
    val wallpaper: MdmWallpaperDto? = null,
    // docs/29 §8; null = app control off.
    val appControl: MdmAppControlDto? = null,
    // docs/29 §9.1; an older server sends none.
    val beaconScan: Boolean = false,
    // docs/29 §10; an older server sends none.
    val blockAppInstall: Boolean = false,
    // docs/29 §14; an older server sends none.
    val blockTethering: Boolean = false,
    // docs/29 §17; missing or null (an older server) = no limit.
    val tetheringDataLimitMb: Long? = null,
    val tetheringRoamingDataLimitMb: Long? = null,
    // docs/29 §16; missing (an older server) = false.
    val blockDebugging: Boolean = false,
    // docs/29 §22; missing (an older server) = false: no wake-up alarm.
    val restAlarm: Boolean = false,
    // docs/29 §24; missing or null (an older server) = true: Bluetooth is kept on.
    val bluetoothOn: Boolean? = null,
    // docs/29 §13.3; null = no set-up steps.
    val setup: MdmSetupDto? = null,
    // docs/29 §13.6; null = the office does not manage contacts.
    val contacts: List<MdmContactDto>? = null,
)

@Serializable
data class MdmContactDto(
    val id: String? = null,
    val name: String? = null,
    val phone: String? = null,
) {
    /** Names and numbers stay out of logs. */
    override fun toString(): String = "MdmContactDto(id=$id)"
}

@Serializable
data class MdmSetupDto(
    val googleAccount: String? = null,
    val apps: List<String>? = null,
) {
    /** The account name stays out of logs. */
    override fun toString(): String = "MdmSetupDto(apps=${apps?.size ?: 0})"
}

@Serializable
data class MdmWallpaperDto(
    val id: String? = null,
    val sha256: String? = null,
    val sizeBytes: Long? = null,
)

@Serializable
data class MdmCommandDto(
    val id: String? = null,
    val type: String? = null,
    val payload: JsonObject? = null,
    val expiresAt: String? = null,
)

@Serializable
data class MdmCommandResultRequestDto(
    val status: String,
    val detail: String?,
)

object MdmErrorCodes {
    const val DEVICE_NOT_ENROLLED = "device_not_enrolled"
    const val ENROLLMENT_CODE_INVALID = "enrollment_code_invalid"
    const val COMMAND_NOT_FOUND = "command_not_found"
    const val APP_RELEASE_NOT_FOUND = "app_release_not_found"
    const val APP_PACKAGE_NOT_FOUND = "app_package_not_found"
    const val WALLPAPER_NOT_FOUND = "wallpaper_not_found"
    const val ACCOUNT_SESSION_USED = "account_session_used"
}

/** Path of the MDM endpoints below the Driver API base URL. */
const val MDM_PATH = "mdm/"

/** The stored device credential as an `Authorization` value, or null while the device is not enrolled. */
fun interface DeviceAuthorizationSource {
    fun currentAuthorization(): String?
}

/** `Authorization: Device {id}.{secret}` on every MDM call except enrolment (docs/29 §2). */
class DeviceAuthInterceptor(
    private val source: DeviceAuthorizationSource,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): HttpResponse {
        val request = chain.request()
        if (request.url.encodedPath.endsWith("/mdm/enroll")) return chain.proceed(request)
        val authorization = source.currentAuthorization() ?: return chain.proceed(request)
        return chain.proceed(request.newBuilder().header("Authorization", authorization).build())
    }
}

/** docs/29 §5.2: an APK comes over the phone's mobile network; a stalled download gets more patience than a JSON call. */
class DownloadTimeoutInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): HttpResponse {
        val request = chain.request()
        if (request.method != "GET" || !request.url.encodedPath.endsWith("/download")) return chain.proceed(request)
        return chain.withReadTimeout(DOWNLOAD_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS).proceed(request)
    }

    companion object {
        const val DOWNLOAD_READ_TIMEOUT_SECONDS = 120
    }
}

object MdmHttpClients {

    /**
     * [base] is the client without the driver's bearer interceptor and token refresh: a `401` here never touches the
     * account session.
     */
    fun device(base: OkHttpClient, source: DeviceAuthorizationSource): OkHttpClient = base.newBuilder()
        .addInterceptor(DeviceAuthInterceptor(source))
        .addInterceptor(DownloadTimeoutInterceptor())
        .build()

    /** The remote session stream stays open for the whole session: no read timeout. */
    fun stream(device: OkHttpClient): OkHttpClient = device.newBuilder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()
}
