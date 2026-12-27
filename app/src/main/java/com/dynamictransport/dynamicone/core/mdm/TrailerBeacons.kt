package com.dynamictransport.dynamicone.core.mdm

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.dynamictransport.dynamicone.core.common.AppDirectories
import com.dynamictransport.dynamicone.core.common.AppLogger
import com.dynamictransport.dynamicone.core.common.toInstantOrNull
import com.dynamictransport.dynamicone.core.network.RemoteException
import com.dynamictransport.dynamicone.domain.model.BeaconPosition
import com.dynamictransport.dynamicone.domain.model.BeaconReport
import com.dynamictransport.dynamicone.domain.model.BeaconSighting
import com.dynamictransport.dynamicone.domain.repository.DeviceManagementGateway
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Trailer tags (docs/29 §9): Teltonika EYE beacons and sensors on the trailer chassis. The phone only listens and
 * passes on what it heard; the office reads the packet and decides what it means.
 */
object TrailerBeaconRule {
    /** The address block of Teltonika tags. */
    const val TELTONIKA_PREFIX = "7C:D9:F4"
    const val MAX_SIGHTINGS = 60

    /** Advertisement plus scan response: two packets of 31 bytes. */
    const val MAX_RECORD_BYTES = 62
    private const val MANUFACTURER_DATA = 0xFF

    /** A Teltonika tag: by its address, or by a manufacturer block of Teltonika (company 0x089A, little-endian). */
    fun isTrailerTag(mac: String, record: ByteArray?): Boolean =
        mac.uppercase().startsWith(TELTONIKA_PREFIX) || hasTeltonikaData(record)

    private fun hasTeltonikaData(record: ByteArray?): Boolean {
        var found = false
        walk(record) { type, start, length ->
            if (type == MANUFACTURER_DATA && length >= 2 && record!![start] == 0x9A.toByte() && record[start + 1] == 0x08.toByte()) found = true
        }
        return found
    }

    /** The packet as upper-case hex without the padding after its last field; null when there is nothing in it. */
    fun hex(record: ByteArray?): String? {
        val end = walk(record) { _, _, _ -> }
        if (record == null || end == 0) return null
        return buildString(end * 2) { for (i in 0 until end) append(HEX[(record[i].toInt() shr 4) and 0xF]).append(HEX[record[i].toInt() and 0xF]) }
    }

    /** Calls [field] with type, start and length of each field's data. @return where the last complete field ends. */
    private inline fun walk(record: ByteArray?, field: (type: Int, start: Int, length: Int) -> Unit): Int {
        if (record == null) return 0
        val limit = minOf(record.size, MAX_RECORD_BYTES)
        var at = 0
        var end = 0
        while (at < limit) {
            val length = record[at].toInt() and 0xFF
            // Padding between the advertisement and the scan response.
            if (length == 0) {
                at++
                continue
            }
            if (at + 1 + length > limit) break
            field(record[at + 1].toInt() and 0xFF, at + 2, length - 1)
            at += 1 + length
            end = at
        }
        return end
    }

    private const val HEX = "0123456789ABCDEF"
}

/** What was heard since the last report: the newest hearing of each tag. Lives in memory only. */
@Singleton
class BeaconSightingBuffer @Inject constructor() {
    private val latest = LinkedHashMap<String, BeaconSighting>()

    /** @return true when [sighting] was kept. */
    @Synchronized
    fun add(sighting: BeaconSighting): Boolean {
        if (sighting.mac !in latest && latest.size >= TrailerBeaconRule.MAX_SIGHTINGS) return false
        latest[sighting.mac] = sighting
        return true
    }

    @Synchronized
    fun drain(): List<BeaconSighting> = latest.values.toList().also { latest.clear() }
}

/**
 * Reports that could not be sent yet, oldest first, in a file: a truck without network keeps what it heard, with the
 * position it had then. The oldest reports go when there are too many.
 */
@Singleton
class BeaconOutbox @Inject constructor(
    directories: AppDirectories,
    private val json: Json,
    private val logger: AppLogger,
) {
    private val file = File(directories.filesDir, FILE_NAME)

    @Synchronized
    fun add(report: BeaconReport) = write((read() + report).takeLast(MAX_REPORTS))

    @Synchronized
    fun all(): List<BeaconReport> = read()

    /** [report] reached the server (or the server will never take it). */
    @Synchronized
    fun remove(report: BeaconReport) = write(read() - report)

    @Synchronized
    fun clear() {
        file.delete()
    }

    private fun read(): List<BeaconReport> {
        if (!file.exists()) return emptyList()
        return try {
            json.decodeFromString<List<StoredReport>>(file.readText()).mapNotNull { it.toDomain() }
        } catch (e: Exception) {
            // A half-written or foreign file: what it held is lost, the next report starts a new one.
            logger.warn("beacon outbox", e)
            emptyList()
        }
    }

    private fun write(reports: List<BeaconReport>) {
        try {
            if (reports.isEmpty()) file.delete() else file.writeText(json.encodeToString(reports.map(::StoredReport)))
        } catch (e: java.io.IOException) {
            logger.warn("beacon outbox", e)
        }
    }

    @Serializable
    private data class StoredReport(
        val lat: Double? = null,
        val lon: Double? = null,
        val accuracyM: Double? = null,
        val speedKmh: Double? = null,
        val positionAt: String? = null,
        val sightings: List<StoredSighting> = emptyList(),
    ) {
        constructor(report: BeaconReport) : this(
            report.position?.lat,
            report.position?.lon,
            report.position?.accuracyM,
            report.position?.speedKmh,
            report.position?.at?.toString(),
            report.sightings.map { StoredSighting(it.mac, it.rssi, it.at.toString(), it.data) },
        )

        fun toDomain(): BeaconReport? {
            val heard = sightings.mapNotNull { s -> s.at.toInstantOrNull()?.let { BeaconSighting(s.mac, s.rssi, it, s.data) } }
            if (heard.isEmpty()) return null
            val at = positionAt?.toInstantOrNull()
            return BeaconReport(if (lat != null && lon != null && at != null) BeaconPosition(lat, lon, accuracyM, speedKmh, at) else null, heard)
        }
    }

    @Serializable
    private data class StoredSighting(val mac: String, val rssi: Int, val at: String, val data: String? = null)

    private companion object {
        const val FILE_NAME = "beacon-outbox.json"

        /** About five hours of driving without network at one report a minute. */
        const val MAX_REPORTS = 300
    }
}

/** Listening for the tags. Android's scanner behind an interface. */
interface BeaconScanner {
    /** Starts listening, or keeps it going. @return false when the phone cannot (no Bluetooth, no permission). */
    fun ensureStarted(): Boolean

    fun stop()
}

/** When the report is put together and sent. */
interface BeaconReportScheduler {
    /** Soon, once: several tags heard within the same half minute go into one report. */
    fun requestReport()

    fun cancel()
}

/**
 * Turns the office's `beaconScan` policy into listening (docs/29 §9.1). Only a device owner listens: it grants the
 * Bluetooth permission to itself, nobody is ever asked.
 */
@Singleton
class TrailerBeaconScanning @Inject constructor(
    private val controller: DevicePolicyController,
    private val scanner: BeaconScanner,
    private val scheduler: BeaconReportScheduler,
    private val buffer: BeaconSightingBuffer,
    private val outbox: BeaconOutbox,
    private val state: DeviceManagementStateStore,
    private val logger: AppLogger,
) {
    /** The policy of a check-in. Called at every check-in: a scan the system dropped (Bluetooth off and on) starts again. */
    suspend fun apply(enabled: Boolean) {
        state.setBeaconScan(enabled)
        if (!enabled || !controller.isDeviceOwner) {
            stopListening()
            return
        }
        listen()
        // What a check-in finds waiting (the truck was out of network) goes out now.
        if (outbox.all().isNotEmpty()) scheduler.requestReport()
    }

    /** Process start: the system forgets the scan with a restart of the phone. */
    suspend fun resume() {
        if (state.beaconScan() && controller.isDeviceOwner) listen()
    }

    /** The device was retired. */
    suspend fun clear() {
        state.setBeaconScan(false)
        stopListening()
    }

    private fun listen() {
        SCAN_PERMISSIONS.forEach { permission -> guarded("grant") { controller.grantOwnPermission(permission) } }
        // Android hands out no scan results while the phone's location setting is off.
        guarded("location") { controller.enableLocation() }
        var started = false
        guarded("start") { started = scanner.ensureStarted() }
        if (!started) logger.event("beacon_scan_unavailable")
    }

    private fun stopListening() {
        guarded("stop") { scanner.stop() }
        scheduler.cancel()
        buffer.drain()
        outbox.clear()
    }

    private fun guarded(what: String, call: () -> Unit) = try {
        call()
    } catch (e: RuntimeException) {
        logger.warn("beacon scan $what", e)
    }

    companion object {
        /**
         * Android treats hearing a beacon as knowing where the phone is: scan results come only with the location
         * permissions, in the background too. Since Android 12 the scan has a permission of its own on top. The
         * position itself is sent only while the office tracks the phone (docs/29 §6.4).
         */
        @SuppressLint("InlinedApi")
        val SCAN_PERMISSIONS: List<String> = listOfNotNull(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION,
            Manifest.permission.BLUETOOTH_SCAN.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.S },
        )
    }
}

/**
 * Builds one report from what was heard and sends everything that waits (docs/29 §9.2). The report is written to the
 * outbox first: the position is the one of the hearing, not of the moment the network came back.
 */
@Singleton
class BeaconReporter @Inject constructor(
    private val buffer: BeaconSightingBuffer,
    private val outbox: BeaconOutbox,
    private val locations: DeviceLocationSource,
    private val state: DeviceManagementStateStore,
    private val gateway: DeviceManagementGateway,
    private val logger: AppLogger,
) {
    /** @return false when reports are still waiting for the network. */
    suspend fun run(): Boolean {
        val heard = buffer.drain()
        if (heard.isNotEmpty()) outbox.add(BeaconReport(position(), heard))
        for (report in outbox.all()) {
            try {
                gateway.reportBeacons(report)
            } catch (_: RemoteException.Offline) {
                return false
            } catch (_: RemoteException.ServerUnavailable) {
                return false
            } catch (e: RemoteException) {
                // Refused for good (the device was retired, the report is malformed): it must not block the ones after it.
                logger.warn("beacon report", e)
            }
            outbox.remove(report)
        }
        return true
    }

    /**
     * Only while the office tracks this phone's location (docs/29 §6.4). A phone that cannot read a fix now sends the
     * newest one it remembers; the office ignores a position that is too old for the hearing.
     */
    private suspend fun position(): BeaconPosition? {
        if (!state.tracksLocation()) return null
        val fix = locations.fresh(FIX_TIMEOUT_MILLIS) ?: locations.lastKnown() ?: return null
        return BeaconPosition(fix.lat, fix.lon, fix.accuracyM, fix.speedKmh, fix.at)
    }

    private companion object {
        const val FIX_TIMEOUT_MILLIS = 8_000L
    }
}

@Singleton
class WorkManagerBeaconReportScheduler @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : BeaconReportScheduler {

    override fun requestReport() {
        val request = OneTimeWorkRequestBuilder<BeaconReportWorker>()
            // No network constraint: the position has to be read while the tag is near, online or not.
            .setInitialDelay(COLLECT_SECONDS, TimeUnit.SECONDS)
            .build()
        // A report that already waits takes these hearings with it.
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
    }

    override fun cancel() {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
    }

    companion object {
        const val WORK_NAME = "beacon-report"
        const val COLLECT_SECONDS = 30L
    }
}

@HiltWorker
class BeaconReportWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val reporter: BeaconReporter,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result =
        if (reporter.run() || runAttemptCount >= MAX_ATTEMPTS) Result.success() else Result.retry()

    private companion object {
        /** What still waits after this goes out with the next hearing or check-in. */
        const val MAX_ATTEMPTS = 3
    }
}

/**
 * The system's scanner with a `PendingIntent`: it keeps listening while the app's process is gone and the screen is
 * off, and wakes [BeaconScanReceiver] with what it heard. Screen-off scans need filters, so the three kinds of packet
 * a Teltonika tag can send are named; other people's beacons that match are dropped by their address.
 */
@Singleton
class AndroidBeaconScanner @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : BeaconScanner {

    private val scanner: BluetoothLeScanner?
        get() = context.getSystemService(BluetoothManager::class.java)?.adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner

    @SuppressLint("MissingPermission") // Checked by permitted(); the device owner granted it to itself.
    override fun ensureStarted(): Boolean {
        // A scan the system keeps for a PendingIntent exists from Android 8 on.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        if (!permitted()) return false
        val scanner = scanner ?: return false
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_BALANCED)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .build()
        // 0 = started; "already started" is as good.
        val code = scanner.startScan(FILTERS, settings, pendingIntent())
        return code == 0 || code == SCAN_FAILED_ALREADY_STARTED
    }

    @SuppressLint("MissingPermission")
    override fun stop() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !permitted()) return
        scanner?.stopScan(pendingIntent())
    }

    private fun pendingIntent(): PendingIntent {
        val intent = Intent(context, BeaconScanReceiver::class.java).setAction(ACTION_BEACONS_HEARD)
        // Mutable: the system adds the scan results to it.
        val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(context, REQUEST_SCAN, intent, PendingIntent.FLAG_UPDATE_CURRENT or mutable)
    }

    private fun permitted(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Manifest.permission.BLUETOOTH_SCAN else Manifest.permission.ACCESS_FINE_LOCATION
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        const val ACTION_BEACONS_HEARD = "com.dynamictransport.dynamicone.action.BEACONS_HEARD"
        private const val REQUEST_SCAN = 4_920
        private const val SCAN_FAILED_ALREADY_STARTED = 1
        private const val TELTONIKA_COMPANY_ID = 0x089A
        private const val APPLE_COMPANY_ID = 0x004C

        private val FILTERS: List<ScanFilter> = listOf(
            // EYE Sensor data.
            ScanFilter.Builder().setManufacturerData(TELTONIKA_COMPANY_ID, byteArrayOf()).build(),
            // Eddystone, the tags' default.
            ScanFilter.Builder().setServiceUuid(ParcelUuid.fromString("0000FEAA-0000-1000-8000-00805F9B34FB")).build(),
            // iBeacon.
            ScanFilter.Builder().setManufacturerData(APPLE_COMPANY_ID, byteArrayOf(0x02, 0x15), byteArrayOf(0xFF.toByte(), 0xFF.toByte())).build(),
        )
    }
}

/** What the system's scanner heard. Kept short: the tags are remembered and the report is asked for. */
@AndroidEntryPoint
class BeaconScanReceiver : BroadcastReceiver() {

    @Inject
    lateinit var buffer: BeaconSightingBuffer

    @Inject
    lateinit var scheduler: BeaconReportScheduler

    @Inject
    lateinit var clock: Clock

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AndroidBeaconScanner.ACTION_BEACONS_HEARD) return
        val results = results(intent) ?: return
        val now = clock.instant().truncatedTo(ChronoUnit.SECONDS)
        var kept = false
        for (result in results) {
            val mac = result.device?.address ?: continue
            val record = result.scanRecord?.bytes
            if (!TrailerBeaconRule.isTrailerTag(mac, record)) continue
            if (buffer.add(BeaconSighting(mac.uppercase(), result.rssi, now, TrailerBeaconRule.hex(record)))) kept = true
        }
        if (kept) scheduler.requestReport()
    }

    @Suppress("DEPRECATION")
    private fun results(intent: Intent): List<ScanResult>? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT, ScanResult::class.java)
        } else {
            intent.getParcelableArrayListExtra(BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT)
        }
}
