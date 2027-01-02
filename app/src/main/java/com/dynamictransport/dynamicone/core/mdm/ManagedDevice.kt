package com.dynamictransport.dynamicone.core.mdm

import android.Manifest
import android.annotation.SuppressLint
import com.dynamictransport.dynamicone.core.common.AppLogger
import com.dynamictransport.dynamicone.core.network.RemoteException
import com.dynamictransport.dynamicone.core.push.DevicePushTokenSource
import com.dynamictransport.dynamicone.domain.model.DeviceCheckIn
import com.dynamictransport.dynamicone.domain.model.DeviceLocation
import com.dynamictransport.dynamicone.domain.model.DeviceManagedReport
import com.dynamictransport.dynamicone.domain.model.DevicePolicy
import com.dynamictransport.dynamicone.domain.model.PhoneApp
import com.dynamictransport.dynamicone.domain.repository.DeviceManagementGateway
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.TimeSource

/**
 * Mobile data, wallpaper and location of a managed phone (docs/29 §6). All of it but the wallpaper image is for
 * the device owner only and is looked at with every check-in, whatever the policy's version: the data counter
 * moves between two check-ins.
 */
@Singleton
class ManagedDeviceSettings @Inject constructor(
    private val controller: DevicePolicyController,
    private val state: DeviceManagementStateStore,
    private val usage: MobileDataUsage,
    private val apps: InstalledApps,
    private val wallpaper: DeviceWallpaperSync,
    private val locator: DeviceLocator,
    private val appControl: DeviceAppControl,
    private val beacons: TrailerBeaconScanning,
    private val contacts: DefaultContactsSync,
    private val clock: Clock,
    private val logger: AppLogger,
    private val roaming: MobileRoaming,
    private val quotaNotice: TetheringQuotaNotice,
    private val bluetooth: BluetoothKeeper,
) {
    /**
     * The fields of docs/29 §6.5 for the check-in that is about to be sent, measured against the last policy the
     * phone holds: the server's answer with the current one is not there yet.
     */
    suspend fun report(): DeviceManagedReport {
        // docs/29 §6.3: the wallpaper is put on every enrolled device, so its id is the one field they all report.
        // docs/29 §24: so is the Bluetooth switch.
        val bluetoothOn = bluetooth.isOn()
        if (!controller.isDeviceOwner) return DeviceManagedReport.NONE.copy(wallpaperIdApplied = state.wallpaperIdApplied(), bluetoothOn = bluetoothOn)
        val periodStart = state.dataPeriodStart()
        val usedMb = usedBytes(periodStart)?.let(MobileDataRule::megabytes)
        return DeviceManagedReport(
            mobileDataPeriodMb = usedMb,
            // The start is the echo of what the figure was measured from: no figure, no start.
            mobileDataPeriodStart = periodStart.takeIf { usedMb != null },
            mobileDataRestricted = state.mobileDataRestricted(),
            mobileDataRoamingPeriodMb = roamingBytes(periodStart)?.let(MobileDataRule::megabytes),
            tetheringQuotaBlock = state.tetheringQuotaBlock(),
            wallpaperIdApplied = state.wallpaperIdApplied(),
            location = if (state.tracksLocation()) {
                prepareLocation()
                locator.forCheckIn()
            } else {
                null
            },
            appsHash = appControl.hash(),
            bluetoothOn = bluetoothOn,
        )
    }

    /** The app list for `mdm/apps` (docs/29 §8.2), with icons; null when the phone cannot tell. */
    suspend fun apps(): List<PhoneApp>? = appControl.apps(withIcons = true)

    /** The check-in with [report] reached the server. */
    fun onDelivered(report: DeviceManagedReport) = locator.onDelivered(report.location)

    /**
     * The server's answer: the §6 and §8 fields of [policy] are put in force.
     * @return true when an app was hidden or shown, so the office's app list is out of date.
     */
    suspend fun apply(policy: DevicePolicy): Boolean {
        // docs/29 §24: on every enrolled device, and before the tags are listened for.
        bluetooth.apply(policy.keepBluetoothOn)
        if (!controller.isDeviceOwner) {
            // docs/29 §6.3: setting a wallpaper needs no role; only keeping the driver from changing it does.
            wallpaper.sync(policy.wallpaper, blockChange = false)
            return false
        }
        state.setHeldPolicy(policy.dataPeriodStart, policy.trackLocation)
        // Apps first: a newly hidden app is then also left out of the mobile data list below.
        val appsChanged = appControl.apply(policy.visiblePackages)
        applyMobileData(policy)
        wallpaper.sync(policy.wallpaper, policy.blockWallpaperChange)
        if (policy.trackLocation) prepareLocation() else locator.forget()
        // docs/29 §9.1.
        beacons.apply(policy.beaconScan)
        // docs/29 §13.6.
        contacts.apply(policy.contacts)
        return appsChanged
    }

    /**
     * docs/29 §17: which data limit keeps the hotspot off now, measured at every check-in like the quota of §6.2.
     * The driver is told once, when a hotspot the office allows goes off; the restriction itself is set with the
     * others ([DevicePolicyApplier]).
     */
    suspend fun tetheringQuotaBlock(policy: DevicePolicy): String? {
        if (!controller.isDeviceOwner) return null
        val limited = policy.tetheringDataLimitMb != null || policy.tetheringRoamingDataLimitMb != null
        val block = if (!limited) {
            null
        } else {
            TetheringQuotaRule.block(
                limitMb = policy.tetheringDataLimitMb,
                usedBytes = usedBytes(policy.dataPeriodStart),
                roamingLimitMb = policy.tetheringRoamingDataLimitMb,
                roamingBytes = roamingBytes(policy.dataPeriodStart),
                roamingNow = roamingNow(),
            )
        }
        val before = state.tetheringQuotaBlock()
        if (block != before) {
            state.setTetheringQuotaBlock(block)
            logger.event("device_hotspot_quota", mapOf("block" to (block ?: "none")))
            // A hotspot the office blocks anyway did not go off because of the allowance.
            if (block != null && !policy.blockTethering) guarded("hotspot_quota_notice") { quotaNotice.show(block) }
        }
        return block
    }

    /** The device was retired: every app comes back and gets its mobile data back. The restrictions go with the others. */
    suspend fun clear() {
        locator.forget()
        appControl.clear()
        beacons.clear()
        contacts.clear()
        bluetooth.clear()
        if (state.tetheringQuotaBlock() != null) state.setTetheringQuotaBlock(null)
        if (!controller.isDeviceOwner || !controller.canRestrictMeteredData) return
        if (state.meteredDataDisabledPackages().isEmpty() && !state.mobileDataRestricted()) return
        if (guarded("metered_data") { controller.setMeteredDataDisabledPackages(emptyList()) }) state.setMobileData(restricted = false, disabledPackages = emptyList())
    }

    /** True while the policy the phone holds asks for the position. */
    suspend fun tracksLocation(): Boolean = controller.isDeviceOwner && state.tracksLocation()

    /** The `locate` command (docs/29 §6.4); the next check-in carries the fix. */
    suspend fun locate(): DeviceLocation? {
        prepareLocation()
        return locator.locate()
    }

    /**
     * docs/29 §6.2. The system is told only when the list of apps changed: between two check-ins of a restricted
     * phone that is when an app was installed or removed.
     */
    private suspend fun applyMobileData(policy: DevicePolicy) {
        if (!controller.canRestrictMeteredData) return
        val restricted = MobileDataRule.isRestricted(policy.restrictMobileData, policy.mobileDataLimitMb, usedBytes(policy.dataPeriodStart))
        val wanted = MobileDataRule.disabledPackages(restricted, launcherPackages(restricted), apps.ownPackage, policy.dataAllowedPackages)
        val wasRestricted = state.mobileDataRestricted()
        if (wanted == state.meteredDataDisabledPackages()) {
            if (restricted != wasRestricted) state.setMobileData(restricted, wanted)
            return
        }
        // Packages the system refuses (its own) are not asked for again: the list that was sent is the one kept.
        if (guarded("metered_data") { controller.setMeteredDataDisabledPackages(wanted) }) {
            state.setMobileData(restricted, wanted)
            if (restricted != wasRestricted) logger.event("device_mobile_data", mapOf("restricted" to restricted.toString()))
        }
    }

    private fun launcherPackages(restricted: Boolean): Set<String> {
        if (!restricted) return emptySet()
        var packages = emptySet<String>()
        guarded("launcher_packages") { packages = apps.launcherPackages() }
        return packages
    }

    private fun usedBytes(dataPeriodStart: String?): Long? {
        val start = MobileDataRule.periodStartMillis(dataPeriodStart) ?: return null
        var bytes: Long? = null
        guarded("mobile_data_usage") { bytes = usage.bytesBetween(start, clock.millis()) }
        return bytes
    }

    private fun roamingBytes(dataPeriodStart: String?): Long? {
        val start = MobileDataRule.periodStartMillis(dataPeriodStart) ?: return null
        var bytes: Long? = null
        guarded("roaming_data_usage") { bytes = roaming.bytesBetween(start, clock.millis()) }
        return bytes
    }

    private fun roamingNow(): Boolean? {
        var now: Boolean? = null
        guarded("roaming_state") { now = roaming.isRoamingNow() }
        return now
    }

    /** The app gives itself the location permissions and turns the phone's location on (docs/29 §6.4). */
    private fun prepareLocation() {
        LOCATION_PERMISSIONS.forEach { permission -> guarded("grant") { controller.grantOwnPermission(permission) } }
        guarded("location_on") { controller.enableLocation() }
    }

    private fun guarded(what: String, call: () -> Unit): Boolean = try {
        call()
        true
    } catch (e: RuntimeException) {
        // SecurityException (role lost meanwhile) or a vendor's refusal: reported, never fatal.
        logger.warn("managed device $what", e)
        false
    }

    companion object {
        /**
         * In this order: Android grants the background permission only after a foreground one. Below Android 10
         * there is no background permission and the controller skips it.
         */
        @SuppressLint("InlinedApi")
        val LOCATION_PERMISSIONS: List<String> = listOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION,
        )
    }
}

/**
 * One check-in request (docs/29 §3.2, §6.5). Used by the check-in itself and by `locate`, which sends its fix before
 * its result.
 */
@Singleton
class DeviceCheckInSender @Inject constructor(
    private val gateway: DeviceManagementGateway,
    private val statusCollector: DeviceStatusCollector,
    private val pushTokens: DevicePushTokenSource,
    private val state: DeviceManagementStateStore,
    private val managed: ManagedDeviceSettings,
    private val accounts: DeviceAccountSource = DeviceAccountSource.None,
    private val sim: SimReports = SimReports.None,
    private val connection: ConnectionReports = ConnectionReports.None,
) {
    /** @throws com.dynamictransport.dynamicone.core.network.RemoteException as the gateway does. */
    suspend fun send(): DeviceCheckIn {
        val report = managed.report()
        // docs/34 §2: the office sees who uses the app on this phone.
        val account = accounts.current()
        // Firebase could not answer in time (no network to Google, a refresh in progress): the token is still the
        // one of the last check-in. Sending none would make the server drop it (docs/29 §3.2).
        val pushToken = pushTokens.current()?.also { state.setLastPushToken(it) } ?: state.lastPushToken()
        // docs/29 §13.3: sent by every enrolled phone, device owner or not.
        // docs/29 §15: like the account, sent by every enrolled device.
        val simReport = sim.pending()
        // docs/29 §19: the connection now and the outages the office has not heard of.
        val connectionReport = connection.pending()
        val sent = report.withAccount(account).copy(googleAccountAdded = state.googleAccountAdded(), sim = simReport, connection = connectionReport)
        val started = TimeSource.Monotonic.markNow()
        val reply = try {
            gateway.checkIn(statusCollector.collect(), pushToken, state.policyVersionApplied(), sent)
        } catch (e: RemoteException) {
            connection.onFailed(e)
            throw e
        }
        connection.onDelivered(connectionReport, started.elapsedNow().inWholeMilliseconds)
        managed.onDelivered(report)
        sim.onDelivered(simReport)
        return reply
    }

    private fun DeviceManagedReport.withAccount(account: DeviceAccountReport?): DeviceManagedReport =
        if (account == null) {
            this
        } else {
            copy(accountSignedIn = account.signedIn, accountUserId = account.userId, accountDisplayName = account.displayName)
        }
}
