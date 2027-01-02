package com.dynamictransport.dynamicone.core.mdm

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.core.content.ContextCompat
import com.dynamictransport.dynamicone.core.common.AppLogger
import com.dynamictransport.dynamicone.core.common.ApplicationScope
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** The device's Bluetooth switch. Android's adapter behind an interface. */
interface BluetoothRadio {
    /** Null on a device without Bluetooth, or when the system does not tell. */
    val isOn: Boolean?

    /** @return true when the system took the request; Bluetooth is on a moment later. */
    fun switchOn(): Boolean

    fun switchOff(): Boolean

    /** [onChange] is called whenever Bluetooth went on (true) or off (false), whoever switched it. Once per process. */
    fun watch(onChange: (on: Boolean) -> Unit)
}

/**
 * docs/29 §24: Bluetooth stays on while the office wants it (`policy.bluetoothOn`, on unless the office said off),
 * because the trailer tags (§9) and the printer (§23) are heard over it. A driver who switches it off gets it back
 * at once; when the office says off, it is switched off once and then left to the driver.
 */
@Singleton
class BluetoothKeeper @Inject constructor(
    private val controller: DevicePolicyController,
    private val radio: BluetoothRadio,
    private val state: DeviceManagementStateStore,
    private val beacons: TrailerBeaconScanning,
    private val logger: AppLogger,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    /** For the check-in (docs/29 §24.2); null when the device has no Bluetooth. */
    fun isOn(): Boolean? = try {
        radio.isOn
    } catch (e: RuntimeException) {
        logger.warn("bluetooth state", e)
        null
    }

    /** Process start: follows the switch from now on and puts right what happened while the app was not running. */
    fun start() {
        radio.watch { on -> scope.launch { onChanged(on) } }
        scope.launch { if (state.bluetoothWanted() == true) ensureOn() }
    }

    /** The policy of a check-in, on every enrolled device. */
    suspend fun apply(keepOn: Boolean) {
        val before = state.bluetoothWanted()
        state.setBluetoothWanted(keepOn)
        when {
            keepOn -> ensureOn()
            // Off is done once, when the office says so; afterwards the switch is the driver's.
            before != false -> switchOff()
        }
    }

    /** Somebody switched Bluetooth. */
    suspend fun onChanged(on: Boolean) {
        if (on) {
            // docs/29 §9.1: the system dropped the scan with Bluetooth; it starts again now and not at the next check-in.
            beacons.resume()
        } else if (state.bluetoothWanted() == true) {
            ensureOn()
        }
    }

    /** The device was retired: the switch is the driver's again. */
    suspend fun clear() = state.setBluetoothWanted(null)

    private fun ensureOn() {
        if (isOn() != false) return
        // Android 12+: switching needs the "nearby devices" permission, which a device owner gives itself.
        if (controller.isDeviceOwner && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            guarded("grant") { controller.grantOwnPermission(Manifest.permission.BLUETOOTH_CONNECT) }
        }
        val taken = guarded("on") { radio.switchOn() }
        logger.event("device_bluetooth_on", mapOf("taken" to taken.toString()))
    }

    private fun switchOff() {
        if (isOn() != true) return
        val taken = guarded("off") { radio.switchOff() }
        logger.event("device_bluetooth_off", mapOf("taken" to taken.toString()))
    }

    private fun guarded(what: String, call: () -> Boolean): Boolean = try {
        call()
    } catch (e: RuntimeException) {
        logger.warn("bluetooth $what", e)
        false
    }
}

@Singleton
class AndroidBluetoothRadio @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : BluetoothRadio {

    private val adapter: BluetoothAdapter? get() = context.getSystemService(BluetoothManager::class.java)?.adapter

    private var watching = false

    override val isOn: Boolean?
        @SuppressLint("MissingPermission") // Needs none since Android 12; below, the manifest holds BLUETOOTH.
        get() = try {
            adapter?.isEnabled
        } catch (_: SecurityException) {
            null
        }

    /**
     * Android 13+ lets only a device owner (or the system) switch Bluetooth: for every other app the call answers
     * false. Android 12 wants the "nearby devices" permission, below that the manifest permission is enough.
     */
    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION") // There is no newer way; the device owner is still allowed.
    override fun switchOn(): Boolean = try {
        adapter?.enable() == true
    } catch (_: SecurityException) {
        false
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    override fun switchOff(): Boolean = try {
        adapter?.disable() == true
    } catch (_: SecurityException) {
        false
    }

    @Synchronized
    override fun watch(onChange: (on: Boolean) -> Unit) {
        if (watching) return
        watching = true
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                    BluetoothAdapter.STATE_ON -> onChange(true)
                    BluetoothAdapter.STATE_OFF -> onChange(false)
                }
            }
        }
        // A system broadcast: it reaches a receiver that is not exported.
        ContextCompat.registerReceiver(context, receiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
    }
}
