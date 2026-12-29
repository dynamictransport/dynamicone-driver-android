package com.dynamictransport.dynamicone.core.mdm

import com.dynamictransport.dynamicone.domain.model.CellularConnection
import com.dynamictransport.dynamicone.domain.model.ConnectionState
import com.dynamictransport.dynamicone.domain.model.ConnectionTransports
import com.dynamictransport.dynamicone.domain.model.DevicePolicy
import com.dynamictransport.dynamicone.testing.FakeDevicePolicyController
import com.dynamictransport.dynamicone.testing.InMemoryPreferencesDataStore
import com.dynamictransport.dynamicone.testing.MutableClock
import com.dynamictransport.dynamicone.testing.NoOpLogger
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration

private class Node(
    override val text: String? = null,
    override val viewId: String? = null,
    override val isCheckable: Boolean = false,
    override var isChecked: Boolean = false,
    override val isEnabled: Boolean = true,
    override val isClickable: Boolean = false,
    private val onClick: (Node) -> Boolean = { false },
    kids: List<Node> = emptyList(),
) : ScreenNode {
    override var parent: ScreenNode? = null
    override val children: List<Node> = kids.onEach { it.parent = this }
    var clicks = 0

    override fun click(): Boolean {
        clicks++
        return onClick(this)
    }
}

/** A row as Android's settings draw it: title and summary in one group, the switch in another. */
private fun row(title: String, summary: String? = null, toggle: Node? = null) = Node(
    isClickable = true,
    kids = listOfNotNull(
        Node(kids = listOfNotNull(Node(text = title), summary?.let { Node(text = it) })),
        toggle?.let { Node(kids = listOf(it)) },
    ),
)

/** The mobile network page of a phone (seen on a Hammer Iron 6, Android 16, and a Hammer Iron V, Android 14). */
private fun page(roaming: Node, title: String = "Roaming", mobileData: Node = Node(isCheckable = true, isChecked = true)) = Node(
    kids = listOf(
        Node(text = "T-Mobile.pl"),
        Node(
            kids = listOf(
                row("Mobile data", "Access data using mobile network", mobileData),
                row(title, "Connect to data services when roaming", roaming),
                row("App data usage", "8.54 GB used"),
                row("Vo5G", "Use 5G for voice calls", Node(isCheckable = true, isChecked = true)),
            ),
        ),
    ),
)

class RoamingRowFinderTest {

    @Test
    fun `the roaming switch is the one in the row with the roaming title`() {
        val toggle = Node(isCheckable = true)

        val found = RoamingRowFinder.find(page(toggle), listOf("Dolaşım", "roaming"))

        assertSame(toggle, found?.toggle)
    }

    @Test
    fun `a page in another language is found by the title the settings app itself gives`() {
        val toggle = Node(isCheckable = true)

        assertSame(toggle, RoamingRowFinder.find(page(toggle, title = "Dolaşım"), listOf("Dolaşım"))?.toggle)
        assertNull(RoamingRowFinder.find(page(toggle, title = "Dolaşım"), listOf("Roaming")))
    }

    @Test
    fun `the summary that mentions roaming and a row without a switch are no match`() {
        assertNull(RoamingRowFinder.find(page(Node(isCheckable = true)), listOf("Connect to data services")))
        assertNull(RoamingRowFinder.find(page(Node(isCheckable = true)), listOf("App data usage")))
        assertNull(RoamingRowFinder.find(page(Node(isCheckable = true)), emptyList()))
    }

    @Test
    fun `the confirm button is the system dialog's positive button`() {
        val ok = Node(text = "OK", viewId = RoamingRowFinder.CONFIRM_BUTTON_ID)
        val dialog = Node(kids = listOf(Node(text = "Allow data roaming?"), Node(text = "Cancel", viewId = "android:id/button2"), ok))

        assertSame(ok, RoamingRowFinder.confirmButton(dialog))
        assertNull(RoamingRowFinder.confirmButton(page(Node(isCheckable = true))))
    }
}

private class FakeRoamingScreen : RoamingSettingsScreen {
    override var isReady = true
    var hasPage = true
    var opened = 0
    var closed = 0
    var shown: Node? = null

    /** The pages under the one the app opens, nearest first: where the driver was. */
    val under = ArrayDeque<Node>()

    /** What the page shows once it is open. */
    var content: Node? = null

    override fun titles(switch: NetworkSwitch) = when (switch) {
        NetworkSwitch.MOBILE_DATA -> listOf("Mobile data")
        NetworkSwitch.DATA_ROAMING -> listOf("Roaming")
    }

    override fun open(): Boolean {
        opened++
        if (hasPage) shown = content
        return hasPage
    }

    override fun window(): ScreenNode? = shown

    override suspend fun back() {
        closed++
        shown = under.removeFirstOrNull()
    }
}

/** docs/29 §20: the app taps the phone's own data roaming switch. */
class ScreenDataRoamingSwitcherTest {

    private val state = DeviceManagementStateStore(InMemoryPreferencesDataStore())
    private val clock = MutableClock()
    private val screen = FakeRoamingScreen()

    /** The SIM's real switches. */
    private var roamingOn: Boolean? = false
    private var mobileDataOn: Boolean? = true
    private var simPresent: Boolean? = true
    private val switcher = ScreenDataRoamingSwitcher(
        connection = {
            ConnectionState(
                ConnectionTransports.WIFI,
                validated = true,
                cellular = CellularConnection("vodafone.de", "4g", 1, roaming = false, dataEnabled = mobileDataOn, dataRoamingEnabled = roamingOn, simPresent = simPresent),
            )
        },
        screen = screen,
        state = state,
        clock = clock,
        logger = NoOpLogger,
    )

    private fun wanted() = runBlocking { state.setDataRoamingWanted(true) }

    private fun mobileDataWanted() = runBlocking { state.setMobileDataWanted(true) }

    /** A phone that asks "allow data roaming?" before it switches. */
    private fun pageWithQuestion(): Node {
        val ok = Node(text = "OK", viewId = RoamingRowFinder.CONFIRM_BUTTON_ID, isClickable = true, onClick = {
            roamingOn = true
            true
        })
        val dialog = Node(kids = listOf(Node(text = "Allow data roaming?"), ok))
        return page(Node(isCheckable = true, onClick = {
            screen.shown = dialog
            true
        }))
    }

    @Test
    fun `a switch that is off is tapped, the question answered and the page left`() = runTest {
        wanted()
        screen.content = pageWithQuestion()

        switcher.ensureOn()

        assertEquals(true, roamingOn)
        assertEquals(1, screen.opened)
        assertEquals(1, screen.closed)
        assertNull(state.dataRoamingFailedAt())
    }

    @Test
    fun `a phone that switches without a question is done with the tap`() = runTest {
        wanted()
        screen.content = page(Node(isCheckable = true, onClick = {
            roamingOn = true
            true
        }))

        switcher.ensureOn()

        assertEquals(true, roamingOn)
        assertNull(state.dataRoamingFailedAt())
    }

    @Test
    fun `the page is not opened while roaming is on, unknown, not wanted or the screen cannot be used`() = runTest {
        switcher.ensureOn()
        assertEquals("not wanted", 0, screen.opened)

        wanted()
        roamingOn = true
        switcher.ensureOn()
        roamingOn = null
        switcher.ensureOn()
        assertEquals("on or unknown", 0, screen.opened)

        roamingOn = false
        screen.isReady = false
        switcher.ensureOn()
        assertEquals("screen off, locked or in a call", 0, screen.opened)
        assertNull("waiting for the screen is no failure", state.dataRoamingFailedAt())
    }

    @Test
    fun `a page the app cannot operate is left and not opened again for six hours`() = runTest {
        wanted()
        screen.content = Node(kids = listOf(row("Something else", toggle = Node(isCheckable = true))))

        switcher.ensureOn()
        assertEquals(1, screen.closed)
        assertNotNull(state.dataRoamingFailedAt())

        clock.now = clock.now.plus(Duration.ofHours(5))
        switcher.ensureOn()
        assertEquals(1, screen.opened)

        clock.now = clock.now.plus(Duration.ofHours(2))
        switcher.ensureOn()
        assertEquals(2, screen.opened)
    }

    @Test
    fun `a greyed out switch is not tapped`() = runTest {
        wanted()
        val toggle = Node(isCheckable = true, isEnabled = false)
        screen.content = page(toggle)

        switcher.ensureOn()

        assertEquals(0, toggle.clicks)
        assertEquals(1, screen.closed)
        assertNotNull(state.dataRoamingFailedAt())
    }

    @Test
    fun `a tap the phone ignores is a failure, and the next success clears it`() = runTest {
        wanted()
        screen.content = page(Node(isCheckable = true, onClick = { true }))
        switcher.ensureOn()
        assertEquals(false, roamingOn)
        assertNotNull(state.dataRoamingFailedAt())

        clock.now = clock.now.plus(Duration.ofHours(7))
        screen.content = pageWithQuestion()
        switcher.ensureOn()

        assertEquals(true, roamingOn)
        assertNull(state.dataRoamingFailedAt())
    }

    @Test
    fun `mobile data that is off is switched on, and data roaming after it in one visit`() = runTest {
        wanted()
        mobileDataWanted()
        mobileDataOn = false
        val order = mutableListOf<String>()
        screen.content = page(
            roaming = Node(isCheckable = true, onClick = {
                order += "roaming"
                roamingOn = true
                true
            }),
            mobileData = Node(isCheckable = true, onClick = {
                order += "mobile data"
                mobileDataOn = true
                true
            }),
        )

        switcher.ensureOn()

        assertEquals(listOf("mobile data", "roaming"), order)
        assertEquals(1, screen.opened)
        assertNull(state.dataRoamingFailedAt())
    }

    @Test
    fun `mobile data alone is switched on while roaming is blocked by the office`() = runTest {
        mobileDataWanted()
        mobileDataOn = false
        val roaming = Node(isCheckable = true)
        screen.content = page(roaming, mobileData = Node(isCheckable = true, onClick = {
            mobileDataOn = true
            true
        }))

        switcher.ensureOn()

        assertEquals(true, mobileDataOn)
        assertEquals(0, roaming.clicks)
        assertNull(state.dataRoamingFailedAt())
    }

    @Test
    fun `mobile data is left alone while it is on, unknown, not wanted or the phone has no SIM card`() = runTest {
        mobileDataOn = false
        switcher.ensureOn()
        assertEquals("not wanted", 0, screen.opened)

        mobileDataWanted()
        mobileDataOn = true
        switcher.ensureOn()
        mobileDataOn = null
        switcher.ensureOn()
        assertEquals("on or unknown", 0, screen.opened)

        mobileDataOn = false
        simPresent = false
        switcher.ensureOn()
        assertEquals("no SIM card", 0, screen.opened)
    }

    @Test
    fun `a switch that shows on while the phone reports off is never tapped`() = runTest {
        mobileDataWanted()
        mobileDataOn = false
        val shownOn = Node(isCheckable = true, isChecked = true)
        screen.content = page(Node(isCheckable = true), mobileData = shownOn)

        switcher.ensureOn()

        assertEquals(0, shownOn.clicks)
        assertNotNull("not opened again at every screen-on", state.dataRoamingFailedAt())
    }

    @Test
    fun `the driver's own settings pages under the opened page are not left`() = runTest {
        wanted()
        val serviceSwitchPage = Node(kids = listOf(row("Use DynamicONE", toggle = Node(isCheckable = true, isChecked = true))))
        screen.under += serviceSwitchPage
        screen.content = pageWithQuestion()

        switcher.ensureOn()

        assertEquals(1, screen.closed)
        assertSame(serviceSwitchPage, screen.shown)
    }

    @Test
    fun `a settings page of the driver's is not left when the opened page did not come to the front`() = runTest {
        wanted()
        val driversPage = Node(kids = listOf(row("Use DynamicONE", toggle = Node(isCheckable = true, isChecked = true))))
        screen.shown = driversPage
        screen.content = driversPage

        switcher.ensureOn()

        assertEquals(0, screen.closed)
        assertSame(driversPage, screen.shown)
        assertNotNull(state.dataRoamingFailedAt())
    }

    @Test
    fun `a question that is still open is left too, and then the page`() = runTest {
        wanted()
        val content = page(Node(isCheckable = true, onClick = { true }))
        val question = Node(kids = listOf(Node(text = "Allow data roaming?"), Node(text = "OK", viewId = RoamingRowFinder.CONFIRM_BUTTON_ID)))
        screen.content = question
        screen.under += content
        screen.under += Node(kids = listOf(row("Use DynamicONE", toggle = Node(isCheckable = true))))

        switcher.ensureOn()

        assertEquals(2, screen.closed)
    }

    @Test
    fun `a phone without the page is a failure and nothing is left open`() = runTest {
        wanted()
        screen.hasPage = false

        switcher.ensureOn()

        assertEquals(0, screen.closed)
        assertNotNull(state.dataRoamingFailedAt())
    }
}

/** The policy decides whether the switch is wanted on (docs/29 §20). */
class DataRoamingPolicyTest {

    private val state = DeviceManagementStateStore(InMemoryPreferencesDataStore())
    private val controller = FakeDevicePolicyController()
    private var asked = 0
    private val applier = DevicePolicyApplier(controller, state, NoOpLogger, roamingSwitcher = { asked++ })
    private val policy = DevicePolicy(version = 1, blockFactoryReset = false, blockUnknownSources = false, blockUsbFileTransfer = false, blockSafeBoot = false, blockAddUser = false)

    @Test
    fun `every policy asks for the switch, and a block on roaming takes the wish back`() = runBlocking {
        applier.apply(policy)
        assertTrue(state.dataRoamingWanted())
        assertTrue(state.mobileDataWanted())
        assertEquals(1, asked)

        applier.apply(policy.copy(version = 2, blockDataRoaming = true))
        assertFalse(state.dataRoamingWanted())
        assertTrue("mobile data stays wanted", state.mobileDataWanted())
    }

    @Test
    fun `a phone that is not device owner is left alone`() = runBlocking {
        controller.isDeviceOwner = false

        applier.apply(policy)

        assertFalse(state.dataRoamingWanted())
        assertFalse(state.mobileDataWanted())
        assertEquals(0, asked)
    }
}
