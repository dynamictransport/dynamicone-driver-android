package com.dynamictransport.dynamicone.domain.model

/** What a stop is to the driver in the simple stop flow (docs/32). */
enum class StopKind {
    /** Port, terminal or depot: the container is picked up, delivered or returned; the terminal hands out a slip. */
    TERMINAL,

    /** Loading or unloading place: the signed CMR is photographed here. */
    CARGO_SITE,

    OTHER,
}

val StopActivity.kind: StopKind
    get() = when (this) {
        StopActivity.PICKUP, StopActivity.DELIVER, StopActivity.EMPTY_RETURN -> StopKind.TERMINAL
        StopActivity.LOAD, StopActivity.UNLOAD -> StopKind.CARGO_SITE
        StopActivity.FUEL, StopActivity.REST, StopActivity.OTHER -> StopKind.OTHER
    }

enum class StopPhase { DONE, CURRENT, UPCOMING }

/** Uploaded and waiting for review, or approved: the photo asks nothing more of the driver. */
val DocumentSlot.isHandedIn: Boolean
    get() = state == DocumentSlotState.PENDING_REVIEW || state == DocumentSlotState.APPROVED

/** One stop with the photos the driver takes there. */
data class StopStep(
    val stop: TripStop,
    val phase: StopPhase,
    /** The server's evidence slots shown at this stop, in the order they are asked for. */
    val evidence: List<DocumentSlot>,
) {
    /** Photos still to take, or to take again after a rejection. */
    val openEvidence: List<DocumentSlot> get() = evidence.filterNot { it.isHandedIn }
}

/** The trip as a list of stops with their photos. Nothing is required here that the server did not list. */
data class StopFlow(
    val steps: List<StopStep>,
    /** The trip's optional "other document" slot: any further paper the driver was given. */
    val otherSlot: DocumentSlot?,
) {
    val current: StopStep? get() = steps.firstOrNull { it.phase == StopPhase.CURRENT }

    companion object {
        val EMPTY = StopFlow(emptyList(), null)
    }
}

/**
 * Places the server's evidence checklist on the stops (docs/32). Which evidence exists and whether it is
 * required stays the server's decision; this only decides where the driver is asked for it:
 * - a slot of a stop is shown at that stop;
 * - the trip's CMR is shown at every loading/unloading place, or at the last stop when the plan has none;
 * - every other required trip-level slot is shown at the last stop, where the server asks for it anyway;
 * - whatever else the server says blocks the current stop is shown there too.
 */
object StopFlowBuilder {

    private val ORDER = listOf(
        DocumentType.CONTAINER_PHOTO,
        DocumentType.INTERCHANGE,
        DocumentType.CMR,
        DocumentType.CUSTOMS,
        DocumentType.SEAL_PHOTO,
        DocumentType.OTHER,
    )

    fun build(trip: Trip, execution: TripExecution?): StopFlow {
        val stops = trip.stops.sortedBy { it.sequence }
        if (stops.isEmpty()) return StopFlow.EMPTY
        val all = execution?.documents.orEmpty()
        val otherSlot = all.firstOrNull { it.type == DocumentType.OTHER && it.stopId == null }
        // A slot the server does not require and that holds no document asks nothing of the driver.
        val shown = all.filter { it.state != DocumentSlotState.NOT_REQUIRED && it != otherSlot }
        val stopIds = stops.mapTo(HashSet()) { it.id }
        val tripLevel = shown.filter { it.stopId == null || it.stopId !in stopIds }
        val cargoStops = stops.filter { it.activity.kind == StopKind.CARGO_SITE }.map { it.id }
        val lastStopId = stops.last().id
        val currentId = stops.firstOrNull { !it.isClosed }?.id?.takeIf { !trip.state.isTerminal }
        val blockingHere = execution?.availableActions.orEmpty()
            .filter { it.code == ExecutionActionCode.COMPLETE_STOP && it.stopId == currentId }
            .flatMapTo(LinkedHashSet()) { it.blockingDocumentSlots }

        val steps = stops.map { stop ->
            val own = shown.filter { it.stopId == stop.id }
            val fromTrip = tripLevel.filter { slot ->
                if (slot.type == DocumentType.CMR && cargoStops.isNotEmpty()) stop.id in cargoStops else stop.id == lastStopId
            }
            val listed = own + fromTrip
            val blocking = if (stop.id == currentId) shown.filter { it.key in blockingHere && it !in listed } else emptyList()
            StopStep(
                stop = stop,
                phase = when {
                    stop.isClosed -> StopPhase.DONE
                    stop.id == currentId -> StopPhase.CURRENT
                    else -> StopPhase.UPCOMING
                },
                evidence = (listed + blocking).sortedWith(
                    compareBy<DocumentSlot> { slot -> ORDER.indexOf(slot.type).let { if (it < 0) ORDER.size else it } }
                        .thenBy { it.containerId.orEmpty() },
                ),
            )
        }
        return StopFlow(steps, otherSlot)
    }

    private val TripStop.isClosed: Boolean get() = status == StopStatus.COMPLETED || status == StopStatus.SKIPPED
}
