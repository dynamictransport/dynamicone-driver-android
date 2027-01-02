package com.dynamictransport.dynamicone.core.mdm

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.telecom.TelecomManager
import com.dynamictransport.dynamicone.core.common.AppLogger
import com.dynamictransport.dynamicone.domain.model.PhoneApp
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/** An app with a home-screen icon as the package manager knows it; whether it is hidden is asked separately. */
data class CatalogApp(val packageName: String, val label: String, val system: Boolean)

/** The apps on the phone that app control is about (docs/29 §8). */
interface PhoneAppCatalog {
    val ownPackage: String

    /**
     * Every installed app with a launcher activity, hidden ones included where the system still lists them, plus
     * [alsoHidden] (the apps this app hid) while they are installed.
     */
    fun launcherApps(alsoHidden: Set<String>): List<CatalogApp>

    /**
     * Never hidden: this app, the home screen, the phone dialer and the apps that hold pages of the phone's own
     * settings ([AppControlRule.SETTINGS_HOST_PACKAGES]) or its torch ([AppControlRule.TORCH_PACKAGES]), so the phone
     * stays usable and reachable.
     */
    fun protectedPackages(): Set<String>

    /** A small PNG of the app's icon, or null. */
    fun icon(packageName: String): ByteArray?
}

/** App control as plain set arithmetic (docs/29 §8.3). */
object AppControlRule {
    const val MAX_LABEL_LENGTH = 120

    /**
     * Apps with a home-screen icon that also hold pages of the phone's own settings. Hidden, the settings row that
     * opens such a page finds nothing and the phone's settings close: on Xiaomi the data roaming page lives in
     * the Security app (docs/29 §8.3, seen on a Redmi 2027-01-01).
     */
    val SETTINGS_HOST_PACKAGES: Set<String> = setOf("com.miui.securitycenter")

    /**
     * Vendor apps that are the phone's torch: the quick settings torch tile comes from them, and the phone has no
     * other. Hidden, the tile goes too and the driver has no light (docs/29 §8.3, seen on a Hammer Iron 6 2027-01-02).
     */
    val TORCH_PACKAGES: Set<String> = setOf("com.pri.superflashlight")

    /** The apps to hide: every launcher app the office did not allow, except the protected ones and this app. */
    fun toHide(launcher: Set<String>, visible: Set<String>?, protected: Set<String>, ownPackage: String): Set<String> =
        if (visible == null) emptySet() else launcher - visible - protected - ownPackage

    /** Fingerprint of the list without icons: it changes when an app comes, goes, is renamed, hidden or shown. */
    fun hash(apps: List<PhoneApp>): String {
        val text = apps.sortedBy { it.packageName }.joinToString("\n") {
            "${it.packageName}|${it.label}|${it.system}|${it.hidden}|${it.protected}"
        }
        return MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)
    }
}

/**
 * Hides every app the office did not allow and shows it again when it is allowed or app control is switched off
 * (docs/29 §8). Hidden apps are not removed: their data stays and they come back in an instant.
 */
@Singleton
class DeviceAppControl @Inject constructor(
    private val controller: DevicePolicyController,
    private val state: DeviceManagementStateStore,
    private val catalog: PhoneAppCatalog,
    private val logger: AppLogger,
) {
    /**
     * [visiblePackages] null: every app this app hid is shown again.
     * @return true when an app was hidden or shown: the office's list is out of date.
     */
    suspend fun apply(visiblePackages: Set<String>?): Boolean {
        if (!controller.isDeviceOwner) return false
        val known = state.hiddenPackages()
        if (visiblePackages == null && known.isEmpty()) return false
        val apps = guardedValue("launcher_apps") { catalog.launcherApps(known) } ?: return false
        val protected = guardedValue("protected_apps") { catalog.protectedPackages() } ?: return false
        val wanted = AppControlRule.toHide(apps.mapTo(mutableSetOf()) { it.packageName }, visiblePackages, protected, catalog.ownPackage)
        var changed = false
        val nowHidden = mutableSetOf<String>()
        for (app in apps) {
            val hide = app.packageName in wanted
            val hidden = isHidden(app.packageName)
            if (hidden != hide && guarded("app_hidden") { controller.setApplicationHidden(app.packageName, hide) }) changed = true
            if (isHidden(app.packageName)) nowHidden += app.packageName
        }
        // An app that was uninstalled meanwhile is forgotten; only the apps hidden now are remembered.
        if (nowHidden != known) state.setHiddenPackages(nowHidden)
        if (changed) logger.event("device_app_control", mapOf("hidden" to nowHidden.size.toString()))
        return changed
    }

    /** The device was retired: every app comes back. */
    suspend fun clear() {
        apply(null)
    }

    /** The phone's apps for the office; [withIcons] only for the list that is sent, not for the fingerprint. */
    suspend fun apps(withIcons: Boolean): List<PhoneApp>? {
        if (!controller.isDeviceOwner) return null
        val known = state.hiddenPackages()
        val apps = guardedValue("launcher_apps") { catalog.launcherApps(known) } ?: return null
        val protected = guardedValue("protected_apps") { catalog.protectedPackages() }.orEmpty() + catalog.ownPackage
        return apps.map { app ->
            PhoneApp(
                packageName = app.packageName,
                label = app.label.trim().take(AppControlRule.MAX_LABEL_LENGTH).ifEmpty { app.packageName },
                system = app.system,
                hidden = isHidden(app.packageName),
                protected = app.packageName in protected,
                iconPng = if (withIcons) guardedValue("app_icon") { catalog.icon(app.packageName) } else null,
            )
        }
    }

    /** Fingerprint for the check-in, or null when the phone cannot tell (not device owner). */
    suspend fun hash(): String? = apps(withIcons = false)?.let(AppControlRule::hash)

    private fun isHidden(packageName: String): Boolean = guardedValue("app_hidden_state") { controller.isApplicationHidden(packageName) } ?: false

    private fun guarded(what: String, call: () -> Boolean): Boolean = guardedValue(what, call) ?: false

    private fun <T> guardedValue(what: String, call: () -> T): T? = try {
        call()
    } catch (e: RuntimeException) {
        // SecurityException (role lost meanwhile) or a vendor's refusal: reported, never fatal.
        logger.warn("app control $what", e)
        null
    }
}

@Singleton
class AndroidPhoneAppCatalog @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : PhoneAppCatalog {

    private val packageManager: PackageManager get() = context.packageManager

    override val ownPackage: String get() = context.packageName

    override fun launcherApps(alsoHidden: Set<String>): List<CatalogApp> {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        // MATCH_UNINSTALLED_PACKAGES also lists hidden apps; truly uninstalled ones are dropped by FLAG_INSTALLED.
        val found = packageManager.queryIntentActivities(launcher, PackageManager.MATCH_UNINSTALLED_PACKAGES)
            .mapNotNull { info ->
                val activity = info.activityInfo ?: return@mapNotNull null
                val app = activity.applicationInfo ?: return@mapNotNull null
                if (!app.isInstalledAndEnabled()) return@mapNotNull null
                CatalogApp(activity.packageName, info.loadLabel(packageManager).toString(), app.isSystem())
            }
            .distinctBy { it.packageName }
        val listed = found.mapTo(mutableSetOf()) { it.packageName }
        val remembered = (alsoHidden - listed).mapNotNull { packageName ->
            val app = applicationInfo(packageName)?.takeIf { it.isInstalledAndEnabled() } ?: return@mapNotNull null
            CatalogApp(packageName, app.loadLabel(packageManager).toString(), app.isSystem())
        }
        return found + remembered
    }

    override fun protectedPackages(): Set<String> = buildSet {
        add(context.packageName)
        add(SYSTEM_UI)
        addAll(AppControlRule.SETTINGS_HOST_PACKAGES)
        addAll(AppControlRule.TORCH_PACKAGES)
        packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
            .mapNotNullTo(this) { it.activityInfo?.packageName }
        try {
            context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage?.let(::add)
        } catch (_: SecurityException) {
            // Some vendors guard it; the dialer is then up to the office's list.
        }
    }

    override fun icon(packageName: String): ByteArray? {
        val app = applicationInfo(packageName) ?: return null
        val drawable = app.loadIcon(packageManager)
        val bitmap = Bitmap.createBitmap(ICON_SIZE, ICON_SIZE, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, ICON_SIZE, ICON_SIZE)
        drawable.draw(Canvas(bitmap))
        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            bitmap.recycle()
            out.toByteArray()
        }.takeIf { it.size <= MAX_ICON_BYTES }
    }

    private fun applicationInfo(packageName: String): ApplicationInfo? = try {
        packageManager.getApplicationInfo(packageName, PackageManager.MATCH_UNINSTALLED_PACKAGES)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    private fun ApplicationInfo.isInstalledAndEnabled() = enabled && flags and ApplicationInfo.FLAG_INSTALLED != 0

    private fun ApplicationInfo.isSystem() = flags and ApplicationInfo.FLAG_SYSTEM != 0

    private companion object {
        const val SYSTEM_UI = "com.android.systemui"
        const val ICON_SIZE = 64
        const val MAX_ICON_BYTES = 16 * 1024
    }
}
