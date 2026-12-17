package com.dynamictransport.dynamicone.core.mdm

import com.dynamictransport.dynamicone.core.network.RemoteException
import com.dynamictransport.dynamicone.domain.model.BeaconSighting
import com.dynamictransport.dynamicone.domain.model.DeviceLocation
import com.dynamictransport.dynamicone.domain.model.DevicePolicy
import com.dynamictransport.dynamicone.testing.FakeDeviceManagementGateway
import com.dynamictransport.dynamicone.testing.FakeDevicePolicyController
import com.dynamictransport.dynamicone.testing.InMemoryPreferencesDataStore
import com.dynamictransport.dynamicone.testing.ManagedDeviceHarness
import com.dynamictransport.dynamicone.testing.TEST_NOW
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** docs/29 §9.2: which packets are trailer tags and how they are passed on. */
class TrailerBeaconRuleTest {

    /** The example of Teltonika's EYE Sensor page: iBeacon, then the name and the sensor block of the scan response. */
    private val sensorPacket = bytes(
        "0201061AFF4C000215FFFFFFFF0B8C404510C655AAB636EBEFBB70005502" +
            "0C094D50315F313233343536370EFF9A0801B708B4120CCB0BFFC767",
    )

    @Test
    fun `a tag is known by Teltonika's address block or by Teltonika's data in the packet`() {
        assertTrue(TrailerBeaconRule.isTrailerTag("7C:D9:F4:16:CB:4F", null))
        assertTrue(TrailerBeaconRule.isTrailerTag("7c:d9:f4:0b:b6:96", byteArrayOf()))
        // Another address, but the packet carries the sensor block.
        assertTrue(TrailerBeaconRule.isTrailerTag("C1:22:33:44:55:66", sensorPacket))
        // Somebody's headphones and somebody's iBeacon.
        assertFalse(TrailerBeaconRule.isTrailerTag("C1:22:33:44:55:66", null))
        assertFalse(TrailerBeaconRule.isTrailerTag("C1:22:33:44:55:66", sensorPacket.copyOf(30)))
    }

    @Test
    fun `the packet is passed on as hex without the padding after its last field`() {
        val padded = sensorPacket.copyOf(30) + ByteArray(2) + sensorPacket.copyOfRange(30, sensorPacket.size) + ByteArray(40)
        val hex = TrailerBeaconRule.hex(sensorPacket + ByteArray(4))!!

        assertEquals(sensorPacket.size * 2, hex.length)
        assertTrue(hex.startsWith("0201061AFF4C0002"))
        assertTrue(hex.endsWith("0EFF9A0801B708B4120CCB0BFFC767"))
        // Padding between advertisement and scan response stays: the office skips it.
        assertTrue(TrailerBeaconRule.isTrailerTag("C1:22:33:44:55:66", padded))
        assertNull(TrailerBeaconRule.hex(null))
        assertNull(TrailerBeaconRule.hex(ByteArray(8)))
        // A field that claims more bytes than there are is left out.
        assertEquals("020106", TrailerBeaconRule.hex(byteArrayOf(2, 1, 6, 9, 0x09, 0x4D)))
    }

    private fun bytes(hex: String) = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}

/** docs/29 §9: listening follows the office's policy; what was heard reaches the office also after a stretch without network. */
class TrailerBeaconReportingTest {

    private val state = DeviceManagementStateStore(InMemoryPreferencesDataStore())
    private val controller = FakeDevicePolicyController()
    private val gateway = FakeDeviceManagementGateway()
    private val phone = ManagedDeviceHarness(state, controller, gateway)

    private fun heard(mac: String, rssi: Int = -60, secondsAgo: Long = 0) =
        BeaconSighting(mac, rssi, TEST_NOW.minusSeconds(secondsAgo), "0201060C094D50315F31323334353637")

    private fun policy(beaconScan: Boolean, trackLocation: Boolean = true) = DevicePolicy(
        version = 1,
        blockFactoryReset = false,
        blockUnknownSources = false,
        blockUsbFileTransfer = false,
        blockSafeBoot = false,
        blockAddUser = false,
        trackLocation = trackLocation,
        beaconScan = beaconScan,
    )

    @Test
    fun `the phone listens while the policy says so and stops when it no longer does`() = runBlocking {
        phone.settings.apply(policy(beaconScan = true))

        assertTrue(phone.beaconScanner.listening)
        assertTrue(state.beaconScan())
        assertTrue(controller.grantedPermissions.containsAll(TrailerBeaconScanning.SCAN_PERMISSIONS))

        phone.beaconBuffer.add(heard("7C:D9:F4:16:CB:4F"))
        phone.settings.apply(policy(beaconScan = false))

        assertFalse(phone.beaconScanner.listening)
        assertFalse(state.beaconScan())
        assertEquals(1, phone.beaconScheduler.cancels)
        // What was heard and not sent goes with the switch.
        assertTrue(phone.beaconReporter.run())
        assertTrue(gateway.beaconReports.isEmpty())
    }

    @Test
    fun `a phone that is not device owner never listens`() = runBlocking {
        controller.isDeviceOwner = false

        phone.settings.apply(policy(beaconScan = true))
        phone.beacons.resume()

        assertEquals(0, phone.beaconScanner.starts)
    }

    @Test
    fun `after a restart the scan starts again, and a retired phone stops`() = runBlocking {
        phone.beacons.resume()
        assertEquals(0, phone.beaconScanner.starts)

        phone.settings.apply(policy(beaconScan = true))
        phone.beaconScanner.listening = false
        phone.beacons.resume()
        assertTrue(phone.beaconScanner.listening)

        phone.settings.clear()
        assertFalse(phone.beaconScanner.listening)
        assertFalse(state.beaconScan())
    }

    @Test
    fun `a phone that cannot scan is no failure of the check-in`() = runBlocking {
        phone.beaconScanner.works = false
        controller.failure = SecurityException("not allowed")

        phone.beacons.apply(true)

        assertFalse(phone.beaconScanner.listening)
    }

    @Test
    fun `the newest hearing of each tag goes out in one report with the phone's position`() = runBlocking {
        phone.settings.apply(policy(beaconScan = true))
        phone.location.freshFix = DeviceLocation(52.1935, 20.93887, 8.0, TEST_NOW, speedKmh = 43.2)
        phone.beaconBuffer.add(heard("7C:D9:F4:16:CB:4F", rssi = -80, secondsAgo = 20))
        phone.beaconBuffer.add(heard("7C:D9:F4:0B:B6:96", rssi = -70, secondsAgo = 10))
        phone.beaconBuffer.add(heard("7C:D9:F4:16:CB:4F", rssi = -55))

        assertTrue(phone.beaconReporter.run())

        val report = gateway.beaconReports.single()
        assertEquals(listOf("7C:D9:F4:16:CB:4F" to -55, "7C:D9:F4:0B:B6:96" to -70), report.sightings.map { it.mac to it.rssi })
        assertEquals(52.1935, report.position!!.lat, 0.0)
        assertEquals(43.2, report.position.speedKmh!!, 0.0)
        // Nothing new was heard: nothing more is sent.
        assertTrue(phone.beaconReporter.run())
        assertEquals(1, gateway.beaconReports.size)
    }

    @Test
    fun `a phone the office does not track reports the tags without a position`() = runBlocking {
        phone.settings.apply(policy(beaconScan = true, trackLocation = false))
        phone.location.freshFix = DeviceLocation(52.1935, 20.93887, 8.0, TEST_NOW)
        phone.beaconBuffer.add(heard("7C:D9:F4:16:CB:4F"))

        phone.beaconReporter.run()

        assertNull(gateway.beaconReports.single().position)
    }

    @Test
    fun `without network the reports wait with the position they had and go out in order`() = runBlocking {
        phone.settings.apply(policy(beaconScan = true))
        gateway.beaconFailure = RemoteException.Offline()
        phone.location.freshFix = DeviceLocation(52.10, 20.90, 8.0, TEST_NOW)
        phone.beaconBuffer.add(heard("7C:D9:F4:16:CB:4F", secondsAgo = 120))
        assertFalse(phone.beaconReporter.run())
        phone.location.freshFix = DeviceLocation(52.20, 20.95, 8.0, TEST_NOW)
        phone.beaconBuffer.add(heard("7C:D9:F4:16:CB:4F"))
        assertFalse(phone.beaconReporter.run())

        // The next check-in finds them waiting and asks for the report.
        val asked = phone.beaconScheduler.requests
        phone.settings.apply(policy(beaconScan = true))
        assertEquals(asked + 1, phone.beaconScheduler.requests)

        gateway.beaconFailure = null
        assertTrue(phone.beaconReporter.run())

        assertEquals(listOf(52.10, 52.20), gateway.beaconReports.map { it.position!!.lat })
        assertTrue(phone.beaconOutbox.all().isEmpty())
    }

    @Test
    fun `a report the server refuses does not block the ones after it`() = runBlocking {
        phone.settings.apply(policy(beaconScan = true))
        gateway.beaconFailure = RemoteException.Validation()
        phone.beaconBuffer.add(heard("7C:D9:F4:16:CB:4F"))

        assertTrue(phone.beaconReporter.run())

        assertTrue(phone.beaconOutbox.all().isEmpty())
    }

    @Test
    fun `the buffer keeps no more tags than one report may hold`() {
        val buffer = BeaconSightingBuffer()
        repeat(TrailerBeaconRule.MAX_SIGHTINGS) { assertTrue(buffer.add(heard("7C:D9:F4:00:00:%02X".format(it)))) }

        assertFalse(buffer.add(heard("7C:D9:F4:00:01:00")))
        assertTrue(buffer.add(heard("7C:D9:F4:00:00:05", rssi = -40)))
        assertEquals(TrailerBeaconRule.MAX_SIGHTINGS, buffer.drain().size)
        assertTrue(buffer.drain().isEmpty())
    }
}
