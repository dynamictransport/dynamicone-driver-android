package com.dynamictransport.dynamicone.core.print

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.dynamictransport.dynamicone.core.common.AppLogger
import com.dynamictransport.dynamicone.core.mdm.DevicePolicyController
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The Fichero A4 printer over Bluetooth Low Energy (docs/29 §23.4). The printer is looked for among the devices
 * paired in the system's settings, then among those something holds a connection to, then in the air.
 */
@Singleton
class BlePrinterLink @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val policy: DevicePolicyController,
    private val logger: AppLogger,
) : PrinterLink {

    override suspend fun open(): PrinterSession {
        val manager = context.getSystemService(BluetoothManager::class.java)
        val adapter = manager?.adapter
        if (adapter == null || !context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) {
            throw PrinterException(PrintFailure.NO_BLUETOOTH)
        }
        if (!permitted(CONNECT_PERMISSIONS)) throw PrinterException(PrintFailure.BLUETOOTH_PERMISSION)
        if (!adapter.isEnabled) throw PrinterException(PrintFailure.BLUETOOTH_OFF)
        // The printer's classic side (its serial port) takes a connection and answers nothing: only Low Energy
        // prints. When no connection comes up to the paired entry, the printer is listened for.
        val paired = known(manager, adapter)
        var failure = PrintFailure.PRINTER_NOT_FOUND
        val attempts = sequenceOf<suspend () -> BluetoothDevice?>({ paired }, { heard(adapter) })
        for (attempt in attempts) {
            val device = attempt() ?: continue
            val session = GattPrinterSession(context, device, logger)
            try {
                session.connect()
                return session
            } catch (e: PrinterException) {
                session.close()
                logger.warn("printer ${e.failure.detail}")
                failure = e.failure
            }
        }
        throw PrinterException(failure)
    }

    /** A device owner gives itself what is missing; nobody is asked. Any other device holds it or does not. */
    private fun permitted(permissions: List<String>): Boolean = permissions.all { permission ->
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED ||
            (policy.isDeviceOwner && policy.grantOwnPermission(permission))
    }

    @SuppressLint("MissingPermission") // Checked by the caller.
    private fun known(manager: BluetoothManager, adapter: BluetoothAdapter): BluetoothDevice? {
        val candidates = adapter.bondedDevices.orEmpty() + manager.getConnectedDevices(BluetoothProfile.GATT)
        val printers = candidates.filter { isPrinter(it.name) }
        // The printer shows up twice on some devices: the Low Energy side is the one that prints.
        return printers.firstOrNull { it.type == BluetoothDevice.DEVICE_TYPE_LE || it.type == BluetoothDevice.DEVICE_TYPE_DUAL }
            ?: printers.firstOrNull()
    }

    /**
     * Listens for the printer's name. The location permission is not taken for this: hearing works on a device the
     * office already lets listen (docs/29 §9), and on any other device the printer has to be paired.
     */
    @SuppressLint("MissingPermission")
    private suspend fun heard(adapter: BluetoothAdapter): BluetoothDevice? {
        val scanner = adapter.bluetoothLeScanner ?: return null
        if (SCAN_PERMISSIONS.any { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }) return null
        val found = CompletableDeferred<BluetoothDevice?>()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.scanRecord?.deviceName ?: result.device.name
                if (isPrinter(name)) {
                    logger.event("printer_heard", mapOf("name" to name.orEmpty(), "type" to result.device.type.toString(), "connectable" to (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || result.isConnectable).toString()))
                    found.complete(result.device)
                }
            }

            override fun onScanFailed(errorCode: Int) {
                logger.warn("printer scan failed $errorCode")
                found.complete(null)
            }
        }
        return try {
            scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
            withTimeoutOrNull(SCAN_MILLIS) { found.await() }
        } catch (e: RuntimeException) {
            // Bluetooth was switched off under the scan, or the permission was taken away.
            logger.warn("printer scan", e)
            null
        } finally {
            try {
                scanner.stopScan(callback)
            } catch (_: RuntimeException) {
                // Bluetooth is off: there is nothing left to stop.
            }
        }
    }

    private fun isPrinter(name: String?): Boolean = name?.startsWith(A4PrinterProtocol.MODEL_NAME, ignoreCase = true) == true

    companion object {
        const val SCAN_MILLIS = 15_000L

        @SuppressLint("InlinedApi")
        val CONNECT_PERMISSIONS: List<String> =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) listOf(Manifest.permission.BLUETOOTH_CONNECT) else emptyList()

        /** Android gives scan results only with the location permission; since Android 12 the scan has its own on top. */
        @SuppressLint("InlinedApi")
        val SCAN_PERMISSIONS: List<String> = listOfNotNull(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.BLUETOOTH_SCAN.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.S },
        )
    }
}

/** One connection to the printer's service `FF00`: writes go to `FF02`, what the printer says comes from `FF01` and `FF03`. */
@SuppressLint("MissingPermission") // The link checks the permission before a session exists.
private class GattPrinterSession(
    private val context: Context,
    private val device: BluetoothDevice,
    private val logger: AppLogger,
) : PrinterSession {

    private val incoming = Channel<ByteArray>(Channel.UNLIMITED)
    private val ready = CompletableDeferred<Boolean>()

    @Volatile
    private var lost = false

    @Volatile
    private var written: CompletableDeferred<Int>? = null

    @Volatile
    private var described: CompletableDeferred<Int>? = null
    private var gatt: BluetoothGatt? = null
    private var output: BluetoothGattCharacteristic? = null

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                if (!gatt.discoverServices()) ready.complete(false)
            } else {
                lost = true
                ready.complete(false)
                written?.complete(BluetoothGatt.GATT_FAILURE)
                described?.complete(BluetoothGatt.GATT_FAILURE)
                incoming.close()
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            ready.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            described?.complete(status)
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            written?.complete(status)
        }

        // Android 13 and newer.
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            incoming.trySend(value)
        }

        @Deprecated("Android 12 and older call this one.")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            characteristic.value?.let { incoming.trySend(it.copyOf()) }
        }
    }

    suspend fun connect() {
        val gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            ?: throw PrinterException(PrintFailure.PRINTER_CONNECT_FAILED)
        this.gatt = gatt
        if (withTimeoutOrNull(CONNECT_MILLIS) { ready.await() } != true) throw PrinterException(PrintFailure.PRINTER_CONNECT_FAILED)
        val service = gatt.getService(SERVICE) ?: throw PrinterException(PrintFailure.PRINTER_UNKNOWN)
        output = service.getCharacteristic(WRITE) ?: throw PrinterException(PrintFailure.PRINTER_UNKNOWN)
        for (uuid in listOf(NOTIFY_ANSWERS, NOTIFY_STATE)) {
            val characteristic = service.getCharacteristic(uuid) ?: throw PrinterException(PrintFailure.PRINTER_UNKNOWN)
            listen(gatt, characteristic)
        }
        // A page is tens of thousands of small writes: the short connection interval is what makes it minutes, not more.
        gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
    }

    private suspend fun listen(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
        val descriptor = characteristic.getDescriptor(CLIENT_CONFIGURATION)
        if (!gatt.setCharacteristicNotification(characteristic, true) || descriptor == null) throw PrinterException(PrintFailure.PRINTER_UNKNOWN)
        val answer = CompletableDeferred<Int>()
        described = answer
        val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            gatt.writeDescriptor(descriptor)
        }
        if (!started || withTimeoutOrNull(STEP_MILLIS) { answer.await() } != BluetoothGatt.GATT_SUCCESS) {
            throw PrinterException(PrintFailure.PRINTER_CONNECT_FAILED)
        }
    }

    override suspend fun write(bytes: ByteArray) {
        val gatt = gatt ?: throw PrinterException(PrintFailure.PRINTER_LINK_LOST)
        val output = output ?: throw PrinterException(PrintFailure.PRINTER_LINK_LOST)
        // The maker's app writes without waiting for the printer's answer to every packet; the phone's own queue
        // still paces the writes.
        val type = if (output.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
        var from = 0
        while (from < bytes.size) {
            val chunk = bytes.copyOfRange(from, minOf(from + PACKET_BYTES, bytes.size))
            val answer = CompletableDeferred<Int>()
            written = answer
            var tries = 0
            while (!start(gatt, output, chunk, type)) {
                // The phone's queue is full, or the write before is not through yet.
                if (lost || ++tries > START_TRIES) throw PrinterException(PrintFailure.PRINTER_LINK_LOST)
                delay(START_RETRY_MILLIS)
            }
            if (withTimeoutOrNull(STEP_MILLIS) { answer.await() } != BluetoothGatt.GATT_SUCCESS) {
                throw PrinterException(PrintFailure.PRINTER_LINK_LOST)
            }
            from += chunk.size
        }
    }

    private fun start(gatt: BluetoothGatt, output: BluetoothGattCharacteristic, chunk: ByteArray, type: Int): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeCharacteristic(output, chunk, type) == BluetoothStatusCodes.SUCCESS
        } else {
            output.writeType = type
            @Suppress("DEPRECATION")
            output.value = chunk
            @Suppress("DEPRECATION")
            gatt.writeCharacteristic(output)
        }

    override suspend fun receive(timeoutMillis: Long): ByteArray? {
        if (timeoutMillis <= 0) return incoming.tryReceive().getOrNull()
        return withTimeoutOrNull(timeoutMillis) { incoming.receiveCatching().getOrNull() }
    }

    override fun close() {
        try {
            gatt?.disconnect()
            gatt?.close()
        } catch (e: RuntimeException) {
            // Bluetooth was switched off meanwhile.
            logger.warn("printer close", e)
        }
        gatt = null
        incoming.close()
    }

    private companion object {
        val SERVICE: UUID = UUID.fromString("0000ff00-0000-1000-8000-00805f9b34fb")
        val NOTIFY_ANSWERS: UUID = UUID.fromString("0000ff01-0000-1000-8000-00805f9b34fb")
        val WRITE: UUID = UUID.fromString("0000ff02-0000-1000-8000-00805f9b34fb")
        val NOTIFY_STATE: UUID = UUID.fromString("0000ff03-0000-1000-8000-00805f9b34fb")
        val CLIENT_CONFIGURATION: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        /** What fits a packet before anything about its size is agreed; the maker's app sends the same. */
        const val PACKET_BYTES = 20
        const val CONNECT_MILLIS = 20_000L
        const val STEP_MILLIS = 10_000L
        const val START_TRIES = 400
        const val START_RETRY_MILLIS = 5L
    }
}
