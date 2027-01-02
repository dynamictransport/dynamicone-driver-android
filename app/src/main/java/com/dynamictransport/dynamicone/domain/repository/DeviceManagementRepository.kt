package com.dynamictransport.dynamicone.domain.repository

import com.dynamictransport.dynamicone.domain.model.BeaconReport
import com.dynamictransport.dynamicone.domain.model.CheckInResult
import com.dynamictransport.dynamicone.domain.model.DeviceCheckIn
import com.dynamictransport.dynamicone.domain.model.DeviceCommandResult
import com.dynamictransport.dynamicone.domain.model.DeviceEnrollment
import com.dynamictransport.dynamicone.domain.model.DeviceManagedReport
import com.dynamictransport.dynamicone.domain.model.DeviceStatus
import com.dynamictransport.dynamicone.domain.model.EnrollResult
import com.dynamictransport.dynamicone.domain.model.PhoneApp
import com.dynamictransport.dynamicone.domain.model.PhoneSetup
import kotlinx.coroutines.flow.Flow
import java.io.File
import java.time.Instant

/**
 * Device management (docs/29): the phone is managed with its own credential, with or without a signed-in account.
 * Off in the demo and when `app.deviceManagement=false`.
 */
interface DeviceManagementRepository {
    val enrolled: Flow<Boolean>

    val lastCheckInAt: Flow<Instant?>

    /** True while the office's policy tells this phone to send its position (docs/29 §6.4); the driver is told. */
    val locationShared: Flow<Boolean>

    /** The set-up steps the office asks for on this phone (docs/29 §13.3); null when there are none. */
    val setup: Flow<PhoneSetup?>

    /** A Google account was added with the app's set-up step: the next check-in tells the office (docs/29 §13.3). */
    suspend fun onGoogleAccountAdded(accountName: String)

    suspend fun isEnrolled(): Boolean

    /** Exchanges the office's enrolment code for the device credential and sends the first check-in. */
    suspend fun enroll(code: String): EnrollResult

    /**
     * Reports the device state, applies the policy and runs the commands the server returns. With [quick] (a push,
     * which has only seconds) a command that downloads is left for the worker's check-in.
     */
    suspend fun checkIn(quick: Boolean = false): CheckInResult
}

/** The MDM endpoints (docs/29 §3). Failures are `RemoteException`s; nothing is retried here. */
interface DeviceManagementGateway {
    suspend fun enroll(enrollmentCode: String, installationId: String, status: DeviceStatus): DeviceEnrollment

    /** [managed] holds the fields of docs/29 §6.5. */
    suspend fun checkIn(
        status: DeviceStatus,
        pushToken: String?,
        policyVersionApplied: Int?,
        managed: DeviceManagedReport = DeviceManagedReport.NONE,
    ): DeviceCheckIn

    suspend fun postCommandResult(commandId: String, result: DeviceCommandResult)

    suspend fun declineRemoteSession(sessionId: String)

    /**
     * docs/29 §5.2: the APK of [releaseId], streamed into [target] and never held in memory. Reading stops after
     * [maxBytes]. The caller owns the file, also when the call fails.
     *
     * A part already in [target] is continued: the server is asked for the rest, and when it cannot send only the
     * rest the file is written again from its first byte. So [target] must be empty or a part of this same file.
     */
    suspend fun downloadAppRelease(releaseId: String, target: File, maxBytes: Long)

    /** docs/29 §13.1: the APK of another app from the office's list, streamed into [target] like an app release. */
    suspend fun downloadAppPackage(packageId: String, target: File, maxBytes: Long)

    /** docs/29 §23.2: the PDF the office sends to the printer, streamed into [target] like an app release. */
    suspend fun downloadPrintDocument(documentId: String, target: File, maxBytes: Long)

    /** docs/29 §6.3: the wallpaper image [wallpaperId], streamed into [target] like an app release. */
    suspend fun downloadWallpaper(wallpaperId: String, target: File, maxBytes: Long)

    /** docs/29 §8.2: the phone's apps with a home-screen icon, under the fingerprint the check-in sends. */
    suspend fun reportApps(hash: String, apps: List<PhoneApp>)

    /** docs/29 §9.2: the trailer tags heard in one listening window. */
    suspend fun reportBeacons(report: BeaconReport)
}
