package com.dynamictransport.dynamicone.testing

import com.dynamictransport.dynamicone.core.common.AppLogger
import com.dynamictransport.dynamicone.core.common.IdGenerator
import com.dynamictransport.dynamicone.core.sync.SyncScheduler
import com.dynamictransport.dynamicone.domain.model.BreakState
import com.dynamictransport.dynamicone.domain.model.DocumentSlot
import com.dynamictransport.dynamicone.domain.model.DocumentSlotState
import com.dynamictransport.dynamicone.domain.model.DocumentType
import com.dynamictransport.dynamicone.domain.model.ExecutionAction
import com.dynamictransport.dynamicone.domain.model.ExecutionActionCode
import com.dynamictransport.dynamicone.domain.model.ExecutionBlock
import com.dynamictransport.dynamicone.domain.model.GeoPoint
import com.dynamictransport.dynamicone.domain.model.Shift
import com.dynamictransport.dynamicone.domain.model.ShiftStatus
import com.dynamictransport.dynamicone.domain.model.StopActivity
import com.dynamictransport.dynamicone.domain.model.StopStatus
import com.dynamictransport.dynamicone.domain.model.SyncState
import com.dynamictransport.dynamicone.domain.model.HeardTrailer
import com.dynamictransport.dynamicone.domain.model.TrailerOption
import com.dynamictransport.dynamicone.domain.model.Trip
import com.dynamictransport.dynamicone.domain.model.TripActionType
import com.dynamictransport.dynamicone.domain.model.TripContainer
import com.dynamictransport.dynamicone.domain.model.TripExecution
import com.dynamictransport.dynamicone.domain.model.TripLocation
import com.dynamictransport.dynamicone.domain.model.TripState
import com.dynamictransport.dynamicone.domain.model.TripStop
import com.dynamictransport.dynamicone.domain.model.TripTrailerState
import com.dynamictransport.dynamicone.domain.model.TripWorkflow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

// Test fixtures: invented sample values for unit tests only. They are not production data.

val TEST_NOW: Instant = Instant.parse("2026-09-12T08:00:00Z")

val ACTIVE_SHIFT = Shift(
    id = "shift-1",
    status = ShiftStatus.ACTIVE,
    startedAt = TEST_NOW,
    endedAt = null,
    vehiclePlate = "WX 9234K",
    trailerPlate = "WGM 45T2",
)

fun testTrip(
    id: String = "trip-1",
    state: TripState = TripState.ASSIGNED,
    breakState: BreakState = BreakState.NONE,
    serverAllowedActions: Set<TripActionType>? = null,
    plannedStartAt: Instant? = Instant.parse("2026-09-12T10:15:00Z"),
    syncState: SyncState = SyncState.SYNCED,
    workflow: TripWorkflow = TripWorkflow.LOCAL_STATE_MACHINE,
    stops: List<TripStop> = emptyList(),
    containers: List<TripContainer> = emptyList(),
    nextStop: TripLocation? = null,
) = Trip(
    id = id,
    tripNo = "TRP-${id.uppercase()}",
    state = state,
    breakState = breakState,
    pickupName = "Rotterdam ECT Delta",
    deliveryName = "Düsseldorf Reisholz",
    plannedStartAt = plannedStartAt,
    containerNo = "MSKU 458921-7",
    pickupAddress = "Europaweg 875, Maasvlakte",
    deliveryAddress = "Am Trippelsberg 100, Düsseldorf",
    vehiclePlate = "WX 9234K",
    trailerPlate = "WGM 45T2",
    sealNo = "781392",
    instructions = "Check the seal number.",
    serverAllowedActions = serverAllowedActions,
    syncState = syncState,
    workflow = workflow,
    stops = stops,
    containers = containers,
    nextStop = nextStop,
)

fun testStop(
    id: String,
    sequence: Int,
    activity: StopActivity,
    name: String,
    status: StopStatus = StopStatus.PLANNED,
    coordinates: GeoPoint? = GeoPoint(51.9, 4.1),
) = TripStop(
    id = id,
    sequence = sequence,
    activity = activity,
    status = status,
    locationName = name,
    address = null,
    latitude = coordinates?.latitude,
    longitude = coordinates?.longitude,
    plannedArrivalAt = null,
    plannedDepartureAt = null,
    actualArrivalAt = null,
    actualDepartureAt = null,
    reference = null,
)

fun testAction(
    code: ExecutionActionCode,
    label: String? = null,
    stopId: String? = null,
    containerId: String? = null,
    blockedByTrailer: Boolean = false,
    sealNumber: String? = null,
    containerNumber: String? = null,
    stopName: String? = null,
) = ExecutionAction(
    code,
    label,
    stopId,
    containerId,
    blockedByTrailer = blockedByTrailer,
    blockingReason = if (blockedByTrailer) ExecutionBlock.TRAILER_CONFIRMATION_REQUIRED else null,
    sealNumber = sealNumber,
    containerNumber = containerNumber,
    stopName = stopName,
)

fun testExecution(
    tripId: String = "trip-1",
    version: String = "v1",
    actions: List<ExecutionAction> = emptyList(),
    documents: List<DocumentSlot> = emptyList(),
    workflow: TripWorkflow = TripWorkflow.TRIP_ACTIONS,
    trailerConfirmationRequired: Boolean = false,
) = TripExecution(tripId, version, "InProgress", workflow, actions, documents, trailerConfirmationRequired)

fun testTrailer(id: String, registrationNumber: String, companyCode: String? = null) =
    TrailerOption(id, registrationNumber, companyCode)

fun testTrailerState(
    tripId: String = "trip-1",
    version: String = "v1",
    plannedTrailerId: String? = null,
    confirmedTrailerId: String? = null,
    confirmedAt: Instant? = null,
    canConfirm: Boolean = true,
    trailers: List<TrailerOption> = emptyList(),
    heard: List<HeardTrailer> = emptyList(),
) = TripTrailerState(tripId, version, plannedTrailerId, confirmedTrailerId, confirmedAt, canConfirm, trailers, heard)

fun testSlot(
    key: String,
    type: DocumentType?,
    state: DocumentSlotState,
    required: Boolean? = true,
    stopId: String? = null,
    containerId: String? = null,
    documentId: String? = null,
    reviewNote: String? = null,
) = DocumentSlot(
    key = key,
    type = type,
    label = null,
    stopId = stopId,
    containerId = containerId,
    required = required,
    state = state,
    documentId = documentId,
    fileName = documentId?.let { "$it.jpg" },
    reviewNote = reviewNote,
    revision = null,
)

class MutableClock(
    var now: Instant = TEST_NOW,
    private val zone: ZoneId = ZoneOffset.UTC,
) : Clock() {
    override fun getZone(): ZoneId = zone
    override fun withZone(zone: ZoneId): Clock = MutableClock(now, zone)
    override fun instant(): Instant = now
}

class SequenceIdGenerator(private val prefix: String = "id") : IdGenerator {
    private var counter = 0

    @Synchronized
    override fun newId(): String = "$prefix-${++counter}"
}

object NoOpLogger : AppLogger {
    override fun event(name: String, attributes: Map<String, String>) = Unit
    override fun warn(message: String, throwable: Throwable?) = Unit
}

class RecordingSyncScheduler : SyncScheduler {
    var requests = 0
        private set

    override fun requestSync() {
        requests++
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(
    val dispatcher: TestDispatcher = UnconfinedTestDispatcher(),
) : TestWatcher() {
    override fun starting(description: Description) = Dispatchers.setMain(dispatcher)
    override fun finished(description: Description) = Dispatchers.resetMain()
}

/** Keeps a `WhileSubscribed` state flow active for the duration of the test. */
@OptIn(ExperimentalCoroutinesApi::class)
fun <T> TestScope.keepCollecting(flow: StateFlow<T>) {
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { flow.collect {} }
}
