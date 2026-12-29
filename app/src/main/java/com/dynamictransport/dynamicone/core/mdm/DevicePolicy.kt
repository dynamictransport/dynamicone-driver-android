package com.dynamictransport.dynamicone.core.mdm

import android.Manifest
import android.annotation.SuppressLint
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.UserManager
import android.provider.Settings
import com.dynamictransport.dynamicone.core.common.AppLogger
import com.dynamictransport.dynamicone.domain.model.DevicePolicy
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The app as device admin and device owner (docs/29 §1). The test phone is made device owner with
 * `adb shell dpm set-device-owner com.dynamictransport.dynamicone/.core.mdm.DeviceOwnerReceiver`; the class name is
 * part of that command and must not move.
 */
class DeviceOwnerReceiver : DeviceAdminReceiver()

/** The restrictions of the policy (docs/29 §3.5, §6.1). */
enum class DeviceRestriction(val key: String) {
    FACTORY_RESET(UserManager.DISALLOW_FACTORY_RESET),
    UNKNOWN_SOURCES(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES),
    USB_FILE_TRANSFER(UserManager.DISALLOW_USB_FILE_TRANSFER),
    SAFE_BOOT(UserManager.DISALLOW_SAFE_BOOT),
    ADD_USER(UserManager.DISALLOW_ADD_USER),
    DATA_ROAMING(UserManager.DISALLOW_DATA_ROAMING),

    /** Not set with the others: it follows the company wallpaper ([DeviceWallpaperSync], docs/29 §6.3). */
    SET_WALLPAPER(UserManager.DISALLOW_SET_WALLPAPER),

    /** Not set with the others: it is lifted while the app installs its own update ([AppInstallBlock], docs/29 §10). */
    INSTALL_APPS(UserManager.DISALLOW_INSTALL_APPS),

    /** Hotspot and USB or Bluetooth internet sharing (docs/29 §14); Android also stops a hotspot that is on. */
    TETHERING(UserManager.DISALLOW_CONFIG_TETHERING),

    /** Developer options and USB debugging (docs/29 §16); Android also switches USB debugging off. */
    DEBUGGING(UserManager.DISALLOW_DEBUGGING_FEATURES),
}

/** `DevicePolicyManager` behind an interface. Every call may throw `SecurityException` when the app lacks the role. */
interface DevicePolicyController {
    val isDeviceOwner: Boolean

    /** Device admin (or owner): enough to lock the screen. */
    val isAdminActive: Boolean

    fun lockNow()

    /** The system restarts a device for its owner from Android 7 on. */
    val canReboot: Boolean get() = true

    fun reboot()

    /** Factory reset. */
    fun wipeData()

    fun setRestriction(restriction: DeviceRestriction, blocked: Boolean)

    fun setUninstallBlocked(blocked: Boolean)

    /** Grants one of the app's own runtime permissions without asking; device owner only. */
    fun grantOwnPermission(permission: String): Boolean

    /** docs/29 §6.2 needs Android 9; an older phone cannot keep apps off mobile data. */
    val canRestrictMeteredData: Boolean

    /**
     * The apps that get no mobile data from now on; an empty list lifts the restriction. Wi-Fi is never touched.
     * @return the packages the system refused.
     */
    fun setMeteredDataDisabledPackages(packages: List<String>): List<String>

    /** Turns the phone's location setting on; Android 11+, nothing happens below (docs/29 §6.4). */
    fun enableLocation()

    /** Hides or shows another app (docs/29 §8); device owner only. @return true when the system did it. */
    fun setApplicationHidden(packageName: String, hidden: Boolean): Boolean

    fun isApplicationHidden(packageName: String): Boolean

    /**
     * Writes Android's one "data roaming" setting (docs/29 §20); device owner only. It is the switch itself before
     * Android 10 only: newer phones keep a switch per SIM, which [DataRoamingSwitcher] turns on.
     */
    fun enableDataRoaming()
}

@Singleton
class AndroidDevicePolicyController @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : DevicePolicyController {

    private val manager: DevicePolicyManager = context.getSystemService(DevicePolicyManager::class.java)
    private val admin = ComponentName(context, DeviceOwnerReceiver::class.java)

    override val isDeviceOwner: Boolean get() = manager.isDeviceOwnerApp(context.packageName)

    override val isAdminActive: Boolean get() = manager.isAdminActive(admin)

    override fun lockNow() = manager.lockNow()

    override val canReboot: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N

    override fun reboot() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) manager.reboot(admin)
    }

    override fun wipeData() {
        // Android 14+ refuses wipeData() on the main user for apps that target it; wipeDevice() is its replacement.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) manager.wipeDevice(0) else manager.wipeData(0)
    }

    override fun setRestriction(restriction: DeviceRestriction, blocked: Boolean) {
        if (blocked) manager.addUserRestriction(admin, restriction.key) else manager.clearUserRestriction(admin, restriction.key)
    }

    override fun setUninstallBlocked(blocked: Boolean) = manager.setUninstallBlocked(admin, context.packageName, blocked)

    @SuppressLint("InlinedApi") // Only compared as text.
    override fun grantOwnPermission(permission: String): Boolean {
        // Background location is a permission of its own since Android 10 only.
        if (permission == Manifest.permission.ACCESS_BACKGROUND_LOCATION && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        // Android 12+ tells the driver "your IT admin allowed access to your location" with every grant, also of a
        // permission the app already holds. The callers ask at every check-in, so a held permission is left alone.
        if (context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) return true
        return manager.setPermissionGrantState(admin, context.packageName, permission, DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED)
    }

    override val canRestrictMeteredData: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

    override fun setMeteredDataDisabledPackages(packages: List<String>): List<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) manager.setMeteredDataDisabledPackages(admin, packages) else packages

    override fun enableLocation() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        // Only when it is off: the system may tell the driver each time the admin switches location on.
        if (context.getSystemService(LocationManager::class.java)?.isLocationEnabled == true) return
        manager.setLocationEnabled(admin, true)
    }

    override fun setApplicationHidden(packageName: String, hidden: Boolean): Boolean =
        manager.setApplicationHidden(admin, packageName, hidden)

    override fun isApplicationHidden(packageName: String): Boolean = manager.isApplicationHidden(admin, packageName)

    /** One of the few system settings Android lets a device owner write. */
    override fun enableDataRoaming() = manager.setGlobalSetting(admin, Settings.Global.DATA_ROAMING, "1")
}

/**
 * `blockAppInstall` (docs/29 §10): nothing can be installed on the phone, whatever the source. Android holds the
 * device owner to the restriction too, so it is lifted while the app installs its own update (§5.1) and put back
 * when the installer answered. A successful update replaces the process and this memory with it: the check-in the
 * new version sends puts the restriction back, like every check-in does. The same holds while the app installs
 * another app the office sent (`app.install`, §13.1): the restriction is back when the last installation ended.
 */
@Singleton
class AppInstallBlock @Inject constructor(
    private val controller: DevicePolicyController,
    private val logger: AppLogger,
) {
    private val lock = Any()

    /** What the last policy of this process asked for. */
    private var wanted = false

    /** The installations of the app's own that run now: its update and the apps the office sent. */
    private var ownInstalls = 0

    /** @return false when the phone refused. */
    fun apply(blocked: Boolean): Boolean = synchronized(lock) {
        wanted = blocked
        set(blocked && ownInstalls == 0)
    }

    /** Right before the app hands a package to the installer; device owner only. */
    fun beginOwnUpdate() {
        synchronized(lock) {
            ownInstalls++
            set(false)
        }
    }

    /** The installer answered, or the installation ended without it. Nothing happens when none was running. */
    fun endOwnUpdate() {
        synchronized(lock) {
            if (ownInstalls == 0) return
            ownInstalls--
            if (wanted && ownInstalls == 0) set(true)
        }
    }

    /** The device was retired; the restriction itself is lifted with the others. */
    fun forget() {
        synchronized(lock) {
            wanted = false
            ownInstalls = 0
        }
    }

    private fun set(blocked: Boolean): Boolean = try {
        controller.setRestriction(DeviceRestriction.INSTALL_APPS, blocked)
        true
    } catch (e: RuntimeException) {
        // SecurityException (role lost meanwhile) or a vendor's refusal: reported, never fatal.
        logger.warn("device policy ${DeviceRestriction.INSTALL_APPS.name}", e)
        false
    }
}

/** Applies the server's policy and lifts it again when the device is retired (docs/29 §2, §3.5). */
@Singleton
class DevicePolicyApplier @Inject constructor(
    private val controller: DevicePolicyController,
    private val state: DeviceManagementStateStore,
    private val logger: AppLogger,
    private val installBlock: AppInstallBlock = AppInstallBlock(controller, logger),
    private val roamingSwitcher: DataRoamingSwitcher = DataRoamingSwitcher.None,
) {
    /**
     * A device owner holds the permissions the office's commands need without the driver's tap: notifications
     * (messages, ring, the session notice) and the serial number.
     */
    fun grantOwnerPermissions() {
        if (!controller.isDeviceOwner) return
        OWNER_PERMISSIONS.forEach { permission -> guarded("grant") { controller.grantOwnPermission(permission) } }
    }

    /** While enrolled, a device owner cannot be uninstalled. */
    fun onEnrolled() {
        if (!controller.isDeviceOwner) return
        guarded("uninstall_block") { controller.setUninstallBlocked(true) }
        grantOwnerPermissions()
    }

    /**
     * [tetheringQuotaReached]: the data allowance of docs/29 §17 is used up, so the hotspot stays off whatever
     * `blockTethering` says.
     * @return true when the restrictions are in force; only then is the version reported as applied.
     */
    suspend fun apply(policy: DevicePolicy, tetheringQuotaReached: Boolean = false): Boolean {
        if (!controller.isDeviceOwner) return false
        val applied = restrictions(policy, tetheringQuotaReached).map { (restriction, blocked) ->
            guarded(restriction.name) { controller.setRestriction(restriction, blocked) }
        }.all { it } and installBlock.apply(policy.blockAppInstall)
        // docs/29 §20: the trucks drive abroad, so the switch is on unless the office blocks roaming. A phone that
        // refuses keeps its policy: the office reads the switch in the connection report (§19.1).
        if (!policy.blockDataRoaming) guarded("data_roaming_on") { controller.enableDataRoaming() }
        state.setDataRoamingWanted(!policy.blockDataRoaming)
        // A vehicle phone without mobile data is out of the office's reach on the road.
        state.setMobileDataWanted(true)
        roamingSwitcher.ensureOn()
        if (applied) state.setPolicyVersionApplied(policy.version)
        return applied
    }

    fun clear() {
        if (!controller.isDeviceOwner) return
        installBlock.forget()
        DeviceRestriction.entries.forEach { restriction -> guarded(restriction.name) { controller.setRestriction(restriction, false) } }
        guarded("uninstall_block") { controller.setUninstallBlocked(false) }
    }

    private fun guarded(what: String, call: () -> Unit): Boolean = try {
        call()
        true
    } catch (e: RuntimeException) {
        // SecurityException (role lost meanwhile) or a vendor's refusal: reported, never fatal.
        logger.warn("device policy $what", e)
        false
    }

    companion object {
        fun restrictions(policy: DevicePolicy, tetheringQuotaReached: Boolean = false): Map<DeviceRestriction, Boolean> = mapOf(
            DeviceRestriction.FACTORY_RESET to policy.blockFactoryReset,
            DeviceRestriction.UNKNOWN_SOURCES to policy.blockUnknownSources,
            DeviceRestriction.USB_FILE_TRANSFER to policy.blockUsbFileTransfer,
            DeviceRestriction.SAFE_BOOT to policy.blockSafeBoot,
            DeviceRestriction.ADD_USER to policy.blockAddUser,
            DeviceRestriction.DATA_ROAMING to policy.blockDataRoaming,
            DeviceRestriction.TETHERING to (policy.blockTethering || tetheringQuotaReached),
            DeviceRestriction.DEBUGGING to policy.blockDebugging,
        )

        private val OWNER_PERMISSIONS: List<String> = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
            add(Manifest.permission.READ_PHONE_STATE)
        }
    }
}
