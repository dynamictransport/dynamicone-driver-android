package com.dynamictransport.dynamicone.core.mdm

import com.dynamictransport.dynamicone.core.network.RemoteException
import com.dynamictransport.dynamicone.domain.model.SimChanges
import com.dynamictransport.dynamicone.domain.model.SimEvent
import com.dynamictransport.dynamicone.domain.model.SimSlot
import com.dynamictransport.dynamicone.domain.model.SimStates
import com.dynamictransport.dynamicone.testing.FakeDeviceManagementGateway
import com.dynamictransport.dynamicone.testing.FakeDevicePolicyController
import com.dynamictransport.dynamicone.testing.InMemoryPreferencesDataStore
import com.dynamictransport.dynamicone.testing.ManagedDeviceHarness
import com.dynamictransport.dynamicone.testing.MutableClock
import com.dynamictransport.dynamicone.testing.NoOpLogger
import com.dynamictransport.dynamicone.testing.TEST_NOW
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.Duration

private val ORANGE = SimSlot(0, SimStates.PRESENT, "Orange", "8948011111111111111")
private val PLAY = SimSlot(0, SimStates.PRESENT, "Play", "8948062222222222222")
private val EMPTY = SimSlot(0, SimStates.ABSENT)

/** docs/29 §15.2 without Android. */
class SimChangeRuleTest {

    private var ids = 0
    private fun changes(held: List<SimSlot>, now: List<SimSlot>): List<SimEvent> = SimChangeRule.changes(held, now, TEST_NOW) { "e${++ids}" }

    @Test
    fun `a card taken out is removed and the event names no card`() {
        assertEquals(listOf(SimEvent("e1", 0, SimChanges.REMOVED, TEST_NOW)), changes(listOf(ORANGE), listOf(EMPTY)))
    }

    @Test
    fun `a card put into an empty slot is inserted with the new card's details`() {
        assertEquals(listOf(SimEvent("e1", 0, SimChanges.INSERTED, TEST_NOW, "Play", PLAY.iccid)), changes(listOf(EMPTY), listOf(PLAY)))
    }

    @Test
    fun `another card number without an empty slot in between is changed`() {
        assertEquals(listOf(SimEvent("e1", 0, SimChanges.CHANGED, TEST_NOW, "Play", PLAY.iccid)), changes(listOf(ORANGE), listOf(PLAY)))
    }

    @Test
    fun `the operator's name alone never makes a change`() {
        // Abroad the same card shows another name; a phone that is not device owner has no card number.
        assertEquals(emptyList<SimEvent>(), changes(listOf(ORANGE.copy(iccid = null)), listOf(PLAY.copy(iccid = null))))
        assertEquals(emptyList<SimEvent>(), changes(listOf(ORANGE), listOf(ORANGE.copy(carrier = "Orange F"))))
        assertEquals(emptyList<SimEvent>(), changes(listOf(ORANGE), listOf(PLAY.copy(iccid = null))))
    }

    @Test
    fun `a locked card is still a card`() {
        val locked = ORANGE.copy(state = SimStates.LOCKED)
        assertEquals(emptyList<SimEvent>(), changes(listOf(ORANGE), listOf(locked)))
        assertEquals(SimChanges.REMOVED, changes(listOf(locked), listOf(EMPTY)).single().change)
        assertEquals(SimChanges.INSERTED, changes(listOf(EMPTY), listOf(locked)).single().change)
    }

    @Test
    fun `a slot seen for the first time and an unchanged slot make no event, and each slot is judged alone`() {
        val second = SimSlot(1, SimStates.PRESENT, "Plus", "8948013333333333333")
        assertEquals(emptyList<SimEvent>(), changes(listOf(ORANGE), listOf(ORANGE, second)))
        assertEquals(emptyList<SimEvent>(), changes(listOf(EMPTY), listOf(EMPTY)))
        assertEquals(listOf(1), changes(listOf(ORANGE, second), listOf(ORANGE, second.copy(state = SimStates.ABSENT, carrier = null, iccid = null))).map { it.slot })
    }

    @Test
    fun `a slot the phone cannot tell about keeps what was last known`() {
        val second = SimSlot(1, SimStates.ABSENT)
        assertEquals(listOf(ORANGE, second), SimChangeRule.merge(listOf(ORANGE, second), emptyList()))
        assertEquals(listOf(EMPTY, second), SimChangeRule.merge(listOf(ORANGE, second), listOf(EMPTY)))
    }
}

class SimWatchTest {

    private val dataStore = InMemoryPreferencesDataStore()
    private val state = DeviceManagementStateStore(dataStore)
    private val clock = MutableClock()
    private var slots: List<SimSlot>? = listOf(ORANGE)
    private var ids = 0

    private fun watch(store: DeviceManagementStateStore = state) = SimWatch({ slots }, store, clock, NoOpLogger) { "e${++ids}" }

    @Test
    fun `the first look starts the watch without an event`() = runBlocking {
        val watch = watch()

        assertFalse(watch.observe())

        val report = watch.pending()!!
        assertEquals(listOf(ORANGE), report.slots)
        assertEquals(emptyList<SimEvent>(), report.events)
    }

    @Test
    fun `a device without a SIM slot reports nothing`() = runBlocking {
        slots = null
        val watch = watch()

        assertFalse(watch.observe())
        assertNull(watch.pending())
    }

    @Test
    fun `taking the card out and putting another in makes two events with their times`() = runBlocking {
        val watch = watch()
        watch.observe()

        slots = listOf(EMPTY)
        clock.now = TEST_NOW.plusSeconds(60)
        assertTrue(watch.observe())
        slots = listOf(PLAY)
        clock.now = TEST_NOW.plusSeconds(600)
        assertTrue(watch.observe())

        val report = watch.pending()!!
        assertEquals(listOf(PLAY), report.slots)
        assertEquals(
            listOf(
                SimEvent("e1", 0, SimChanges.REMOVED, TEST_NOW.plusSeconds(60)),
                SimEvent("e2", 0, SimChanges.INSERTED, TEST_NOW.plusSeconds(600), "Play", PLAY.iccid),
            ),
            report.events,
        )
    }

    @Test
    fun `the same slots looked at again make no second event`() = runBlocking {
        val watch = watch()
        watch.observe()
        slots = listOf(EMPTY)

        assertTrue(watch.observe())
        assertFalse(watch.observe())
        assertFalse(watch.observe())

        assertEquals(1, watch.pending()!!.events.size)
    }

    @Test
    fun `a slot that is being read does not look like a removed card`() = runBlocking {
        val watch = watch()
        watch.observe()

        slots = emptyList()
        assertFalse(watch.observe())
        slots = listOf(ORANGE)
        assertFalse(watch.observe())

        assertEquals(emptyList<SimEvent>(), watch.pending()!!.events)
    }

    @Test
    fun `an unsent event and the last slots outlive a restart of the app`() = runBlocking {
        watch().apply {
            observe()
            slots = listOf(EMPTY)
            observe()
        }

        // A new process: new objects over the same storage; the card went back in while the app was not running.
        slots = listOf(ORANGE)
        clock.now = TEST_NOW.plus(Duration.ofHours(3))
        val restarted = watch(DeviceManagementStateStore(dataStore))

        assertTrue(restarted.observe())
        assertEquals(listOf(SimChanges.REMOVED, SimChanges.INSERTED), restarted.pending()!!.events.map { it.change })
        assertEquals(listOf(TEST_NOW, TEST_NOW.plus(Duration.ofHours(3))), restarted.pending()!!.events.map { it.at })
    }

    @Test
    fun `a delivered event is not sent again, one made meanwhile stays`() = runBlocking {
        val watch = watch()
        watch.observe()
        slots = listOf(EMPTY)
        val sent = watch.pending()
        slots = listOf(PLAY)
        watch.observe()

        watch.onDelivered(sent)

        assertEquals(listOf("e2"), watch.pending()!!.events.map { it.id })
        watch.onDelivered(watch.pending())
        assertEquals(emptyList<SimEvent>(), watch.pending()!!.events)
    }

    @Test
    fun `only the newest events are kept by a phone that stays offline`() = runBlocking {
        val watch = watch()
        watch.observe()
        repeat(SimWatch.MAX_PENDING_EVENTS + 4) { round ->
            slots = listOf(if (round % 2 == 0) EMPTY else ORANGE)
            watch.observe()
        }

        val events = watch.pending()!!.events
        assertEquals(SimWatch.MAX_PENDING_EVENTS, events.size)
        assertEquals("e${SimWatch.MAX_PENDING_EVENTS + 4}", events.last().id)
    }

    @Test
    fun `retiring the device forgets the slots and the unsent events`() = runBlocking {
        val watch = watch()
        watch.observe()
        slots = listOf(EMPTY)
        watch.observe()

        state.clearEnrolment()

        // The next enrolment starts from what is in the slot then.
        assertFalse(watch.observe())
        assertEquals(emptyList<SimEvent>(), watch.pending()!!.events)
    }

    @Test
    fun `a telephony service that refuses is not fatal`() = runBlocking {
        val watch = SimWatch({ throw SecurityException("no") }, state, clock, NoOpLogger) { "x" }

        assertFalse(watch.observe())
        assertNull(watch.pending())
    }

    @Test
    fun `a check-in that fails keeps the event and the next one sends the same id again`() = runBlocking {
        val gateway = FakeDeviceManagementGateway()
        val watch = watch()
        // Not device owner: the SIM report does not depend on it.
        val harness = ManagedDeviceHarness(state, FakeDevicePolicyController(isDeviceOwner = false), gateway, clock, sim = watch)
        harness.checkIns.send()
        assertEquals(emptyList<SimEvent>(), gateway.managedReports.last().sim!!.events)

        slots = listOf(EMPTY)
        gateway.checkInFailure = RemoteException.Offline()
        try {
            harness.checkIns.send()
            fail("the check-in should not get through")
        } catch (_: RemoteException) {
        }
        gateway.checkInFailure = null
        harness.checkIns.send()
        harness.checkIns.send()

        val reports = gateway.managedReports.map { it.sim!! }
        assertEquals(listOf(emptyList(), listOf("e1"), emptyList()), reports.map { report -> report.events.map { it.id } })
        assertEquals(listOf(EMPTY), reports.last().slots)
    }
}
