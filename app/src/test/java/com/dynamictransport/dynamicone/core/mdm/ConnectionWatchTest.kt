package com.dynamictransport.dynamicone.core.mdm

import android.telephony.TelephonyManager
import com.dynamictransport.dynamicone.core.network.RemoteException
import com.dynamictransport.dynamicone.domain.model.CellularConnection
import com.dynamictransport.dynamicone.domain.model.ConnectionOutage
import com.dynamictransport.dynamicone.domain.model.ConnectionState
import com.dynamictransport.dynamicone.domain.model.ConnectionTransports
import com.dynamictransport.dynamicone.domain.model.OutageCauses
import com.dynamictransport.dynamicone.testing.FakeDeviceManagementGateway
import com.dynamictransport.dynamicone.testing.FakeDevicePolicyController
import com.dynamictransport.dynamicone.testing.InMemoryPreferencesDataStore
import com.dynamictransport.dynamicone.testing.ManagedDeviceHarness
import com.dynamictransport.dynamicone.testing.MutableClock
import com.dynamictransport.dynamicone.testing.NoOpLogger
import com.dynamictransport.dynamicone.testing.TEST_NOW
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

private val SIM = CellularConnection("Telekom.de", "4g", 3, roaming = false, dataEnabled = true, simPresent = true)
private val ONLINE = ConnectionState(ConnectionTransports.CELLULAR, validated = true, cellular = SIM)
private val NO_SIGNAL = ConnectionState(ConnectionTransports.NONE, validated = false, cellular = SIM.copy(operator = null, generation = null, signalLevel = 0))

/** docs/29 §19.2 without Android. */
class OutageRuleTest {

    private fun offline(cellular: CellularConnection? = SIM, airplaneMode: Boolean = false) =
        ConnectionState(ConnectionTransports.NONE, validated = false, airplaneMode = airplaneMode, cellular = cellular)

    @Test
    fun `the cause is the switch a person set before anything the network did`() {
        assertEquals(OutageCauses.AIRPLANE_MODE, OutageRule.cause(offline(SIM.copy(signalLevel = 0, dataEnabled = false), airplaneMode = true)))
        assertEquals(OutageCauses.NO_SIM, OutageRule.cause(offline(SIM.copy(simPresent = false, dataEnabled = false, signalLevel = 0))))
        assertEquals(OutageCauses.MOBILE_DATA_OFF, OutageRule.cause(offline(SIM.copy(dataEnabled = false, signalLevel = 0))))
        assertEquals(OutageCauses.NO_SIGNAL, OutageRule.cause(offline(SIM.copy(signalLevel = 0))))
    }

    @Test
    fun `abroad with the data roaming switch off the switch is the cause, at home it is not`() {
        val switchOff = SIM.copy(dataRoamingEnabled = false)
        assertEquals(OutageCauses.DATA_ROAMING_OFF, OutageRule.cause(offline(switchOff.copy(roaming = true))))
        assertEquals(OutageCauses.NO_NETWORK, OutageRule.cause(offline(switchOff)))
        assertEquals(OutageCauses.NO_NETWORK, OutageRule.cause(offline(SIM.copy(roaming = true, dataRoamingEnabled = true))))
    }

    @Test
    fun `a phone with reception and no data connection, and a tablet out of its Wi-Fi, have no network`() {
        assertEquals(OutageCauses.NO_NETWORK, OutageRule.cause(offline(SIM)))
        assertEquals(OutageCauses.NO_NETWORK, OutageRule.cause(offline(CellularConnection())))
        assertEquals(OutageCauses.NO_NETWORK, OutageRule.cause(offline(cellular = null)))
    }

    @Test
    fun `a connected network that Android found no internet behind is no internet`() {
        assertEquals(OutageCauses.NO_INTERNET, OutageRule.cause(ConnectionState(ConnectionTransports.WIFI, validated = false, cellular = SIM)))
        assertEquals(OutageCauses.NO_INTERNET, OutageRule.cause(ONLINE.copy(validated = false)))
    }

    @Test
    fun `only a check-in that found no server is the server's failure`() {
        assertTrue(OutageRule.isServerFailure(RemoteException.Offline()))
        assertTrue(OutageRule.isServerFailure(RemoteException.ServerUnavailable(503)))
        assertTrue(OutageRule.isServerFailure(RemoteException.ServerError(500)))
        assertEquals(false, OutageRule.isServerFailure(RemoteException.Unauthorized()))
        assertEquals(false, OutageRule.isServerFailure(RemoteException.Validation()))
    }

    @Test
    fun `the mobile network generation follows the network type`() {
        assertEquals("2g", networkGeneration(TelephonyManager.NETWORK_TYPE_EDGE))
        assertEquals("3g", networkGeneration(TelephonyManager.NETWORK_TYPE_HSPAP))
        assertEquals("4g", networkGeneration(TelephonyManager.NETWORK_TYPE_LTE))
        assertEquals("5g", networkGeneration(TelephonyManager.NETWORK_TYPE_NR))
        assertNull(networkGeneration(TelephonyManager.NETWORK_TYPE_UNKNOWN))
    }
}

class ConnectionWatchTest {

    private val dataStore = InMemoryPreferencesDataStore()
    private val state = DeviceManagementStateStore(dataStore)
    private val clock = MutableClock()
    private var connection: ConnectionState = ONLINE
    private var ids = 0

    private fun watch() = ConnectionWatch({ connection }, state, clock, NoOpLogger) { "o${++ids}" }

    private fun at(seconds: Long) {
        clock.now = TEST_NOW.plusSeconds(seconds)
    }

    @Test
    fun `a device that is online reports its connection and no outage`() = runBlocking {
        val report = watch().pending()!!

        assertEquals(ONLINE, report.state)
        assertNull(report.roundTripMs)
        assertEquals(emptyList<ConnectionOutage>(), report.outages)
    }

    @Test
    fun `an outage is told once it has ended, with its times and the cause seen at its start`() = runBlocking {
        val watch = watch()
        watch.observe()

        connection = NO_SIGNAL
        at(60)
        watch.observe()
        // Still out, and meanwhile the driver switched flight mode on: the cause stays the first one.
        connection = NO_SIGNAL.copy(airplaneMode = true)
        at(300)
        watch.observe()
        assertEquals(emptyList<ConnectionOutage>(), state.connectionWatch().ended)

        connection = ONLINE
        at(1_500)
        val report = watch.pending()!!

        assertEquals(listOf(ConnectionOutage("o1", TEST_NOW.plusSeconds(60), TEST_NOW.plusSeconds(1_500), OutageCauses.NO_SIGNAL)), report.outages)
    }

    @Test
    fun `a network that is back within half a minute was no outage`() = runBlocking {
        val watch = watch()
        connection = NO_SIGNAL
        watch.observe()
        connection = ONLINE
        at(29)
        watch.observe()

        connection = NO_SIGNAL
        at(100)
        watch.observe()
        connection = ONLINE
        at(130)

        assertEquals(listOf(TEST_NOW.plusSeconds(100)), watch.pending()!!.outages.map { it.from })
    }

    @Test
    fun `a network without internet behind it is an outage as well`() = runBlocking {
        val watch = watch()
        connection = ConnectionState(ConnectionTransports.WIFI, validated = false)
        watch.observe()
        connection = ONLINE
        at(120)

        assertEquals(listOf(OutageCauses.NO_INTERNET), watch.pending()!!.outages.map { it.cause })
    }

    @Test
    fun `an outage that was running when the process ended is closed by the next look`() = runBlocking {
        connection = NO_SIGNAL
        watch().observe()

        connection = ONLINE
        at(3_600)
        // A new process: only the store is left.
        val report = watch().pending()!!

        assertEquals(listOf(ConnectionOutage("o1", TEST_NOW, TEST_NOW.plusSeconds(3_600), OutageCauses.NO_SIGNAL)), report.outages)
    }

    @Test
    fun `a clock that was set back does not end an outage before it began`() = runBlocking {
        val watch = watch()
        at(1_000)
        connection = NO_SIGNAL
        watch.observe()
        connection = ONLINE
        at(0)
        watch.observe()

        // Shorter than half a minute by this clock: dropped, and nothing with a negative length is kept.
        assertEquals(emptyList<ConnectionOutage>(), watch.pending()!!.outages)
    }

    @Test
    fun `only the newest outages are kept by a device that stays out of reach`() = runBlocking {
        val watch = watch()
        repeat(OutageRule.MAX_PENDING_OUTAGES + 3) { round ->
            connection = NO_SIGNAL
            at(round * 1_000L)
            watch.observe()
            connection = ONLINE
            at(round * 1_000L + 100)
            watch.observe()
        }

        val outages = watch.pending()!!.outages
        assertEquals(OutageRule.MAX_PENDING_OUTAGES, outages.size)
        assertEquals("o${OutageRule.MAX_PENDING_OUTAGES + 3}", outages.last().id)
    }

    @Test
    fun `retiring the device forgets the outages`() = runBlocking {
        val watch = watch()
        connection = NO_SIGNAL
        watch.observe()
        connection = ONLINE
        at(100)
        watch.observe()
        connection = NO_SIGNAL
        watch.observe()

        state.clearEnrolment()

        assertEquals(ConnectionWatchState(), state.connectionWatch())
    }

    @Test
    fun `a connectivity service that refuses is not fatal and reports nothing`() = runBlocking {
        val watch = ConnectionWatch({ throw SecurityException("no") }, state, clock, NoOpLogger) { "x" }

        watch.observe()
        watch.onFailed(RemoteException.Offline())

        assertNull(watch.pending())
        assertEquals(ConnectionWatchState(), state.connectionWatch())
    }

    @Test
    fun `a check-in that fails while the internet works is the server's outage, ended by the next one that works`() = runBlocking {
        val gateway = FakeDeviceManagementGateway()
        val watch = watch()
        // Not device owner: the connection report does not depend on it.
        val harness = ManagedDeviceHarness(state, FakeDevicePolicyController(isDeviceOwner = false), gateway, clock, connection = watch)
        harness.checkIns.send()

        at(900)
        gateway.checkInFailure = RemoteException.ServerUnavailable(503)
        repeat(2) {
            try {
                harness.checkIns.send()
                fail("the check-in should not get through")
            } catch (_: RemoteException) {
            }
            at(1_800)
        }
        gateway.checkInFailure = null
        at(2_700)
        harness.checkIns.send()
        harness.checkIns.send()
        harness.checkIns.send()

        val reports = gateway.managedReports.map { it.connection!! }
        // The check-in that worked again ends the outage; the one after it tells the office, once.
        assertEquals(listOf(emptyList(), emptyList(), listOf("o1"), emptyList()), reports.map { report -> report.outages.map { it.id } })
        assertEquals(
            ConnectionOutage("o1", TEST_NOW.plusSeconds(900), TEST_NOW.plusSeconds(2_700), OutageCauses.SERVER_UNREACHABLE),
            reports[2].outages.single(),
        )
        assertNull(reports.first().roundTripMs)
        assertNotNull(reports.last().roundTripMs)
    }

    @Test
    fun `a check-in that fails without internet is the device's outage, and one the server refused is none`() = runBlocking {
        val watch = watch()
        watch.onFailed(RemoteException.Unauthorized())
        assertNull(state.connectionWatch().open)

        connection = NO_SIGNAL
        watch.onFailed(RemoteException.Offline())

        assertEquals(OpenOutage(TEST_NOW, OutageCauses.NO_SIGNAL), state.connectionWatch().open)
    }

    @Test
    fun `losing the network ends a server outage and begins the device's own`() = runBlocking {
        val watch = watch()
        watch.onFailed(RemoteException.Offline())
        // The network works on: the server outage stays open until a check-in gets through.
        at(10)
        watch.observe()
        assertEquals(OutageCauses.SERVER_UNREACHABLE, state.connectionWatch().open!!.cause)

        connection = NO_SIGNAL
        at(20)
        watch.observe()

        val held = state.connectionWatch()
        assertEquals(listOf(ConnectionOutage("o1", TEST_NOW, TEST_NOW.plusSeconds(20), OutageCauses.SERVER_UNREACHABLE)), held.ended)
        assertEquals(OpenOutage(TEST_NOW.plusSeconds(20), OutageCauses.NO_SIGNAL), held.open)
    }

    @Test
    fun `a check-in that fails keeps the outage and the next one sends the same id again`() = runBlocking {
        val gateway = FakeDeviceManagementGateway()
        val watch = watch()
        val harness = ManagedDeviceHarness(state, FakeDevicePolicyController(isDeviceOwner = false), gateway, clock, connection = watch)
        connection = NO_SIGNAL
        watch.observe()
        connection = ONLINE.copy(transport = ConnectionTransports.WIFI)
        at(600)

        gateway.checkInFailure = RemoteException.Validation()
        try {
            harness.checkIns.send()
            fail("the check-in should not get through")
        } catch (_: RemoteException) {
        }
        gateway.checkInFailure = null
        harness.checkIns.send()
        harness.checkIns.send()

        // The gateway fake records only the check-ins that got through.
        val reports = gateway.managedReports.map { it.connection!! }
        assertEquals(listOf(listOf("o1"), emptyList()), reports.map { report -> report.outages.map { it.id } }.takeLast(2))
        assertEquals(ConnectionTransports.WIFI, reports.last().state.transport)
    }
}
