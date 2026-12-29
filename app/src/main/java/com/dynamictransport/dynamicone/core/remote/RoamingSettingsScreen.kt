package com.dynamictransport.dynamicone.core.remote

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.app.LocaleManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.view.accessibility.AccessibilityNodeInfo
import com.dynamictransport.dynamicone.core.common.ApplicationScope
import com.dynamictransport.dynamicone.core.mdm.DataRoamingSwitcher
import com.dynamictransport.dynamicone.core.mdm.NetworkSwitch
import com.dynamictransport.dynamicone.core.mdm.RoamingSettingsScreen
import com.dynamictransport.dynamicone.core.mdm.ScreenNode
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The accessibility service for the app's own use (docs/29 §20), apart from the office's input during a remote
 * session ([RemoteInputDispatcher]). Null while the service is off.
 */
@Singleton
class OwnScreenAccess @Inject constructor() {

    @Volatile
    var service: AccessibilityService? = null
        private set

    fun attach(service: AccessibilityService) {
        this.service = service
    }

    fun detach(service: AccessibilityService) {
        if (this.service === service) this.service = null
    }
}

/** The driver switched the screen on or unlocked it: the moment the roaming page can be operated (docs/29 §20). */
@Singleton
class DataRoamingTrigger @Inject constructor(
    private val switcher: DataRoamingSwitcher,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    fun onScreenUsable() {
        scope.launch {
            // The lock screen is still leaving and the launcher still drawing.
            delay(SETTLE_MILLIS)
            switcher.ensureOn()
        }
    }

    private companion object {
        const val SETTLE_MILLIS = 1_500L
    }
}

private class AccessibilityScreenNode(private val node: AccessibilityNodeInfo) : ScreenNode {
    override val text: String? get() = node.text?.toString()
    override val viewId: String? get() = node.viewIdResourceName
    override val isCheckable: Boolean get() = node.isCheckable
    override val isChecked: Boolean get() = node.isChecked
    override val isEnabled: Boolean get() = node.isEnabled
    override val isClickable: Boolean get() = node.isClickable
    override val parent: ScreenNode? get() = node.parent?.let(::AccessibilityScreenNode)
    override val children: List<ScreenNode>
        get() = (0 until node.childCount).mapNotNull { index -> node.getChild(index)?.let(::AccessibilityScreenNode) }

    /** A switch inside a row often takes no tap of its own: the row around it does. */
    override fun click(): Boolean {
        var target: AccessibilityNodeInfo? = node
        repeat(CLICK_DEPTH) {
            val current = target ?: return false
            if (current.isClickable && current.isEnabled) return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            target = current.parent
        }
        return false
    }

    private companion object {
        const val CLICK_DEPTH = 4
    }
}

@Singleton
class AndroidRoamingSettingsScreen @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val access: OwnScreenAccess,
) : RoamingSettingsScreen {

    private val settingsPackage: String?
        get() = quiet { pageIntent().resolveActivity(context.packageManager)?.packageName }

    override val isReady: Boolean
        get() {
            if (access.service == null) return false
            if (context.getSystemService(PowerManager::class.java)?.isInteractive != true) return false
            if (context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != false) return false
            return !inCall()
        }

    /** A phone that does not tell is taken as free: on a busy one the switch is greyed out and nothing is tapped. */
    @Suppress("DEPRECATION") // The call state of the whole phone; its replacement is per SIM and Android 12+.
    private fun inCall(): Boolean =
        quiet { context.getSystemService(TelephonyManager::class.java)?.callState }?.let { it != TelephonyManager.CALL_STATE_IDLE } ?: false

    override fun titles(switch: NetworkSwitch): Collection<String> {
        val (resources, fallback) = when (switch) {
            NetworkSwitch.MOBILE_DATA -> MOBILE_DATA_TITLE_RESOURCES to MOBILE_DATA_FALLBACK_TITLES
            NetworkSwitch.DATA_ROAMING -> TITLE_RESOURCES to FALLBACK_TITLES
        }
        val pkg = settingsPackage ?: return fallback
        val own = quiet { context.createPackageContext(pkg, 0) } ?: return fallback
        // The app's own language may differ from the phone's (docs/30): the page is in the phone's language.
        val inPhoneLanguage = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            quiet {
                val locales = context.getSystemService(LocaleManager::class.java).systemLocales
                own.createConfigurationContext(Configuration(own.resources.configuration).apply { setLocales(locales) })
            }
        } else {
            null
        }
        val found = listOfNotNull(own, inPhoneLanguage).flatMap { source ->
            resources.mapNotNull { name ->
                quiet {
                    @Suppress("DiscouragedApi") // Another app's resource has no compiled id here.
                    val id = source.resources.getIdentifier(name, "string", pkg)
                    if (id == 0) null else source.resources.getString(id)
                }
            }
        }
        return (found + fallback).distinct()
    }

    override fun open(): Boolean = quiet {
        context.startActivity(pageIntent())
        true
    } ?: false

    private fun pageIntent(): Intent = Intent(Settings.ACTION_DATA_ROAMING_SETTINGS)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        .apply {
            // The page of the SIM that carries the data, on a phone with two of them.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val subscription = quiet { SubscriptionManager.getDefaultDataSubscriptionId() }
                if (subscription != null && subscription != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                    putExtra(Settings.EXTRA_SUB_ID, subscription)
                }
            }
        }

    override fun window(): ScreenNode? {
        val root = quiet { access.service?.rootInActiveWindow } ?: return null
        val pkg = root.packageName?.toString() ?: return null
        // The question "allow data roaming?" comes from the phone app on some phones.
        if (pkg != settingsPackage && pkg != PHONE_PACKAGE) return null
        return AccessibilityScreenNode(root)
    }

    override suspend fun back() {
        access.service?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        delay(BACK_MILLIS)
    }

    private inline fun <T> quiet(read: () -> T?): T? = try {
        read()
    } catch (_: RuntimeException) {
        null
    }

    private companion object {
        const val PHONE_PACKAGE = "com.android.phone"
        const val BACK_MILLIS = 500L

        /** The names Android's settings app gives the row's title. */
        val TITLE_RESOURCES = listOf("roaming", "data_roaming", "data_roaming_title", "roaming_title")

        /** The names Android's settings app gives the mobile data row's title. */
        val MOBILE_DATA_TITLE_RESOURCES = listOf("mobile_data_settings_title", "data_usage_enable_mobile", "mobile_data")

        val MOBILE_DATA_FALLBACK_TITLES = listOf(
            "Mobile data",
            "Mobil veri",
            "Mobile Daten",
            "Mobilna transmisja danych",
            "Dane mobilne",
            "Мобильный интернет",
            "Мобильные данные",
            "Передача мобильных данных",
        )

        /** For a settings app with other resource names: the usual titles in the languages the phones are set to. */
        val FALLBACK_TITLES = listOf(
            "Roaming",
            "Data roaming",
            "Dolaşım",
            "Veri dolaşımı",
            "Daten-Roaming",
            "Roaming danych",
            "Роуминг",
            "Интернет-роуминг",
        )
    }
}
