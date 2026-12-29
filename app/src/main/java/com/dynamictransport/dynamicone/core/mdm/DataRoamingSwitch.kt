package com.dynamictransport.dynamicone.core.mdm

import com.dynamictransport.dynamicone.core.common.AppLogger
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock
import java.time.Duration
import javax.inject.Inject
import javax.inject.Singleton

/** One element of a screen as the accessibility service sees it. */
interface ScreenNode {
    val text: String?

    /** Android's resource name of the view, such as `android:id/button1`; null when it has none. */
    val viewId: String?
    val isCheckable: Boolean
    val isChecked: Boolean
    val isEnabled: Boolean
    val isClickable: Boolean
    val parent: ScreenNode?
    val children: List<ScreenNode>

    /** @return true when the phone took the tap. */
    fun click(): Boolean
}

/** A switch of a settings page and the row it sits in. */
data class SettingsRow(val toggle: ScreenNode, val row: ScreenNode)

/** Finds the "data roaming" row of the phone's mobile network page without knowing the phone's layout. */
object RoamingRowFinder {
    /** How far above its title a row's container may be. */
    private const val MAX_ROW_DEPTH = 4

    /** The positive button of a system dialog, in every language. */
    const val CONFIRM_BUTTON_ID = "android:id/button1"

    /**
     * The row whose title is one of [titles]: the nearest container around the title that holds exactly one switch.
     * The summary under the title ("Connect to data services when roaming") is not a title and never matches.
     */
    fun find(root: ScreenNode, titles: Collection<String>): SettingsRow? {
        val wanted = titles.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        if (wanted.isEmpty()) return null
        return all(root).filter { it.text?.trim()?.lowercase() in wanted }.firstNotNullOfOrNull(::rowOf)
    }

    fun confirmButton(root: ScreenNode): ScreenNode? = all(root).firstOrNull { it.viewId == CONFIRM_BUTTON_ID && it.isEnabled }

    private fun rowOf(title: ScreenNode): SettingsRow? {
        var container = title.parent
        repeat(MAX_ROW_DEPTH) {
            val current = container ?: return null
            val toggles = all(current).filter { it.isCheckable }.toList()
            if (toggles.size == 1) return SettingsRow(toggles.single(), current)
            // Several switches: this is already the list of rows, the title's own row has none.
            if (toggles.size > 1) return null
            container = current.parent
        }
        return null
    }

    private fun all(node: ScreenNode): Sequence<ScreenNode> = sequence {
        yield(node)
        node.children.forEach { yieldAll(all(it)) }
    }
}

/** The two switches of the phone's mobile network page the app keeps on (docs/29 §20). */
enum class NetworkSwitch { MOBILE_DATA, DATA_ROAMING }

/** The phone's own mobile network settings page, operated through the accessibility service (docs/29 §20). */
interface RoamingSettingsScreen {
    /**
     * The page can be shown and operated now: the accessibility service runs, the screen is on and unlocked and
     * nobody is on the phone (Android greys the page out during a call).
     */
    val isReady: Boolean

    /** The titles the row of [switch] may carry on this phone, in the phone's language. */
    fun titles(switch: NetworkSwitch): Collection<String>

    /** Shows the page over whatever is on the screen. @return false when the phone has no such page. */
    fun open(): Boolean

    /** The settings window that is in front now; null while another app is. */
    fun window(): ScreenNode?

    /** One step back, as the driver's own back button gives it. */
    suspend fun back()
}

/** Keeps the SIM's "mobile data" and "data roaming" switches on (docs/29 §20). */
fun interface DataRoamingSwitcher {
    /** Switches on what the office wants on and the phone reports as off, when the screen can be used now. */
    suspend fun ensureOn()

    object None : DataRoamingSwitcher {
        override suspend fun ensureOn() = Unit
    }
}

/**
 * Android gives a device owner no call for the SIM's mobile data and data roaming switches (the one setting it may
 * write is not the roaming switch since Android 10), so the app opens the phone's mobile network page and taps the
 * switches itself, like the office does in a remote session. The page is on the screen for a moment; then the
 * driver is back where they were. A freshly reset Hammer Iron V starts with mobile data off.
 */
@Singleton
class ScreenDataRoamingSwitcher @Inject constructor(
    private val connection: ConnectionReader,
    private val screen: RoamingSettingsScreen,
    private val state: DeviceManagementStateStore,
    private val clock: Clock,
    private val logger: AppLogger,
) : DataRoamingSwitcher {

    private val mutex = Mutex()

    override suspend fun ensureOn() {
        // A second caller (check-in and screen-on at once) finds the first one's work done or under way.
        if (!mutex.tryLock()) return
        try {
            val wanted = buildList {
                // Mobile data first: some phones grey the roaming row out while it is off.
                if (state.mobileDataWanted() && isOff(NetworkSwitch.MOBILE_DATA)) add(NetworkSwitch.MOBILE_DATA)
                if (state.dataRoamingWanted() && isOff(NetworkSwitch.DATA_ROAMING)) add(NetworkSwitch.DATA_ROAMING)
            }
            if (wanted.isEmpty()) return
            val failedAt = state.dataRoamingFailedAt()
            if (failedAt != null && Duration.between(failedAt, clock.instant()).abs() < RETRY_AFTER) return
            if (!screen.isReady) return
            val switched = try {
                switchOn(wanted)
            } catch (e: RuntimeException) {
                logger.warn("network switch", e)
                false
            }
            logger.event("data_roaming_switch", mapOf("on" to switched.toString(), "switches" to wanted.joinToString(",") { it.name.lowercase() }))
            state.setDataRoamingFailedAt(if (switched) null else clock.instant())
        } finally {
            mutex.unlock()
        }
    }

    /**
     * Only a switch the phone reports as off is touched; a phone that does not tell, or has no SIM card, is left
     * alone.
     */
    private fun isOff(switch: NetworkSwitch): Boolean {
        val cellular = connection.read().cellular ?: return false
        if (cellular.simPresent == false) return false
        return when (switch) {
            NetworkSwitch.MOBILE_DATA -> cellular.dataEnabled
            NetworkSwitch.DATA_ROAMING -> cellular.dataRoamingEnabled
        } == false
    }

    private suspend fun switchOn(wanted: List<NetworkSwitch>): Boolean {
        // The driver is in the phone's settings already: a page there may be theirs, not the one opened here.
        val settingsInFront = screen.window() != null
        if (!screen.open()) return false
        try {
            // Every switch is tried, also after one failed.
            return wanted.map { switchOn(it) }.all { it }
        } finally {
            leave(settingsInFront)
        }
    }

    private suspend fun switchOn(switch: NetworkSwitch): Boolean {
        val titles = screen.titles(switch)
        val row = poll(PAGE_WAIT) { screen.window()?.let { RoamingRowFinder.find(it, titles) } } ?: return false
        // On, although the phone reports off: something other than the switch holds it off, a tap would switch it off.
        if (row.toggle.isChecked) return false
        if (!row.toggle.isEnabled) return false
        if (!row.toggle.click() && !row.row.click()) return false
        var confirmed = false
        return poll(SWITCH_WAIT) {
            if (!isOff(switch)) return@poll true
            // "Allow data roaming? Roaming charges may apply." on most phones.
            if (!confirmed) screen.window()?.let(RoamingRowFinder::confirmButton)?.let { confirmed = it.click() }
            null
        } ?: false
    }

    /**
     * Steps back while the app's own page or question is in front. A page it does not know (a phone with another
     * layout) is left with one step too, unless the driver was in the phone's settings before: then the page in
     * front may be theirs (seen on a Hammer Iron V, where the opened page did not come to the front).
     */
    private suspend fun leave(settingsWereInFront: Boolean) {
        repeat(MAX_BACK) { step ->
            val window = screen.window() ?: return
            if (!isOwnPage(window) && (step > 0 || settingsWereInFront)) return
            screen.back()
        }
    }

    private fun isOwnPage(window: ScreenNode): Boolean =
        RoamingRowFinder.confirmButton(window) != null ||
            NetworkSwitch.entries.any { RoamingRowFinder.find(window, screen.titles(it)) != null }

    private suspend fun <T : Any> poll(wait: Duration, read: () -> T?): T? {
        var waited = 0L
        while (true) {
            read()?.let { return it }
            if (waited >= wait.toMillis()) return null
            delay(POLL_MILLIS)
            waited += POLL_MILLIS
        }
    }

    companion object {
        /** A phone whose page the app cannot operate is not shown that page at every check-in. */
        val RETRY_AFTER: Duration = Duration.ofHours(6)
        val PAGE_WAIT: Duration = Duration.ofSeconds(6)
        val SWITCH_WAIT: Duration = Duration.ofSeconds(5)
        const val POLL_MILLIS = 300L
        const val MAX_BACK = 3
    }
}
