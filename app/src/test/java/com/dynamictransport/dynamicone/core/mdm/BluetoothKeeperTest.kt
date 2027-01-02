package com.dynamictransport.dynamicone.core.mdm

import com.dynamictransport.dynamicone.domain.model.DevicePolicy
import com.dynamictransport.dynamicone.testing.FakeDevicePolicyController
import com.dynamictransport.dynamicone.testing.InMemoryPreferencesDataStore
import com.dynamictransport.dynamicone.testing.ManagedDeviceHarness
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** docs/29 §24: Bluetooth stays on while the office wants it, and the office can switch it off. */
class BluetoothKeeperTest {

    private val state = DeviceManagementStateStore(InMemoryPreferencesDataStore())
    private val controller = FakeDevicePolicyController()
    private val phone = ManagedDeviceHarness(state, controller)
    private val radio get() = phone.bluetoothRadio

    private fun policy(keepBluetoothOn: Boolean = true, beaconScan: Boolean = false) = DevicePolicy(
        1,
        blockFactoryReset = false,
        blockUnknownSources = false,
        blockUsbFileTransfer = false,
        blockSafeBoot = false,
        blockAddUser = false,
        beaconScan = beaconScan,
        keepBluetoothOn = keepBluetoothOn,
    )

    @Test
    fun `a check-in switches Bluetooth on when it is off and leaves it alone when it is on`() = runBlocking {
        radio.on = false
        phone.settings.apply(policy())
        assertEquals(listOf("on"), radio.calls)
        assertEquals(true, radio.on)

        phone.settings.apply(policy())
        assertEquals(listOf("on"), radio.calls)
    }

    @Test
    fun `the driver who switches Bluetooth off gets it back at once`() = runBlocking {
        phone.settings.apply(policy())
        phone.bluetooth.start()
        assertTrue(radio.calls.isEmpty())

        radio.on = false
        radio.listener!!.invoke(false)

        assertEquals(listOf("on"), radio.calls)
        assertEquals(true, radio.on)
    }

    @Test
    fun `the office's off is done once and then the switch is the driver's`() = runBlocking {
        phone.settings.apply(policy())
        phone.bluetooth.start()

        phone.settings.apply(policy(keepBluetoothOn = false))
        assertEquals(listOf("off"), radio.calls)
        assertEquals(false, radio.on)

        // The driver switches it on for the hands-free set: nobody switches it off again, and nobody back on.
        radio.on = true
        radio.listener!!.invoke(true)
        phone.settings.apply(policy(keepBluetoothOn = false))
        radio.on = false
        radio.listener!!.invoke(false)
        assertEquals(listOf("off"), radio.calls)

        // The office wants it on again.
        phone.settings.apply(policy())
        assertEquals(listOf("off", "on"), radio.calls)
    }

    @Test
    fun `a device that is not device owner is kept on as well and reports its switch`() = runBlocking {
        controller.isDeviceOwner = false
        radio.on = false

        assertEquals(false, phone.settings.report().bluetoothOn)
        phone.settings.apply(policy())

        assertEquals(listOf("on"), radio.calls)
        assertEquals(true, phone.settings.report().bluetoothOn)
    }

    @Test
    fun `a device that may not switch Bluetooth stays as it is and says so to the office`() = runBlocking {
        radio.on = false
        radio.switchable = false

        phone.settings.apply(policy())

        assertEquals(listOf("on"), radio.calls)
        assertEquals(false, phone.settings.report().bluetoothOn)
    }

    @Test
    fun `a device without Bluetooth is left alone and reports nothing`() = runBlocking {
        radio.on = null
        phone.settings.apply(policy())
        phone.settings.apply(policy(keepBluetoothOn = false))

        assertTrue(radio.calls.isEmpty())
        assertNull(phone.settings.report().bluetoothOn)
    }

    @Test
    fun `the trailer tags are listened for again the moment Bluetooth is back`() = runBlocking {
        phone.settings.apply(policy(beaconScan = true))
        phone.bluetooth.start()
        val before = phone.beaconScanner.starts
        phone.beaconScanner.listening = false

        radio.listener!!.invoke(true)

        assertEquals(before + 1, phone.beaconScanner.starts)
        assertTrue(phone.beaconScanner.listening)
    }

    @Test
    fun `a restart puts right a switch that went off while the app was not running`() = runBlocking {
        phone.settings.apply(policy())
        radio.on = false

        phone.bluetooth.start()

        assertEquals(listOf("on"), radio.calls)
    }

    @Test
    fun `before the first check-in and after retiring the switch is nobody's but the driver's`() = runBlocking {
        radio.on = false
        phone.bluetooth.start()
        radio.listener!!.invoke(false)
        assertTrue(radio.calls.isEmpty())

        phone.settings.apply(policy())
        phone.settings.clear()
        radio.on = false
        radio.listener!!.invoke(false)

        assertEquals(listOf("on"), radio.calls)
        assertFalse(radio.on!!)
    }
}
