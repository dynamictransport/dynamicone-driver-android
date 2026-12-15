package com.dynamictransport.dynamicone.feature.tripdetail

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.domain.model.ActionRejection
import com.dynamictransport.dynamicone.domain.model.ActionResult
import com.dynamictransport.dynamicone.domain.model.DocumentSlot
import com.dynamictransport.dynamicone.domain.model.DocumentType
import com.dynamictransport.dynamicone.domain.model.ExecutionAction
import com.dynamictransport.dynamicone.domain.model.ExecutionActionCode
import com.dynamictransport.dynamicone.domain.model.PendingCommandState
import com.dynamictransport.dynamicone.domain.model.PendingTripAction
import com.dynamictransport.dynamicone.domain.model.RefreshResult
import com.dynamictransport.dynamicone.domain.model.SealEntry
import com.dynamictransport.dynamicone.domain.model.StopFlow
import com.dynamictransport.dynamicone.domain.model.StopFlowBuilder
import com.dynamictransport.dynamicone.domain.model.StopPhase
import com.dynamictransport.dynamicone.domain.model.StopStep
import com.dynamictransport.dynamicone.domain.model.Trip
import com.dynamictransport.dynamicone.domain.model.TripActionType
import com.dynamictransport.dynamicone.domain.model.TripExecution
import com.dynamictransport.dynamicone.domain.model.TripState
import com.dynamictransport.dynamicone.domain.model.TripTrailerState
import com.dynamictransport.dynamicone.domain.model.TripWorkflow
import com.dynamictransport.dynamicone.domain.repository.AppInfo
import com.dynamictransport.dynamicone.domain.repository.DocumentMediaStore
import com.dynamictransport.dynamicone.domain.repository.DocumentRepository
import com.dynamictransport.dynamicone.domain.repository.MessageRepository
import com.dynamictransport.dynamicone.domain.repository.NetworkMonitor
import com.dynamictransport.dynamicone.domain.repository.ServerClock
import com.dynamictransport.dynamicone.domain.repository.ShiftRepository
import com.dynamictransport.dynamicone.domain.repository.TripExecutionRepository
import com.dynamictransport.dynamicone.domain.repository.TripRepository
import com.dynamictransport.dynamicone.domain.rules.DocumentRules
import com.dynamictransport.dynamicone.domain.usecase.SubmitTripActionUseCase
import com.dynamictransport.dynamicone.feature.common.SingleFlight
import com.dynamictransport.dynamicone.feature.common.messageRes
import com.dynamictransport.dynamicone.feature.documents.ScanRequest
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock
import java.time.Duration
import java.time.Instant
import javax.inject.Inject

/** The one dominant action of the stop flow screen (CLAUDE.md §7). */
sealed interface StopFlowPrimary {
    /** Nothing to do: the trip is closed, unknown or has no open stop. */
    data object None : StopFlowPrimary

    /** The plan of the trip is being read (also while the new assignment is taken over). */
    data object Loading : StopFlowPrimary

    data object PlanUnavailable : StopFlowPrimary

    /** A stored step whose outcome is unknown has to be resent or dropped first. */
    data object ResolvePending : StopFlowPrimary

    /** Daily shift at the vehicle comes first (docs/16, only with `app.shiftStart`). */
    data object StartShift : StopFlowPrimary

    /** The server refuses the trip until the trailer under the truck is confirmed (docs/20). */
    data object ConfirmTrailer : StopFlowPrimary

    /** The next photo of the current stop. */
    data class Photograph(val slot: DocumentSlot) : StopFlowPrimary

    /** Every photo of the stop is handed in: "done". [hold] for steps that cannot be taken back. */
    data class Complete(val stopId: String, val hold: Boolean) : StopFlowPrimary

    /** Export loading stop (docs/27): "done" confirms the loading; the planner closes the stop. */
    data class ConfirmLoading(val action: ExecutionAction) : StopFlowPrimary

    /** Export loading stop: the seal numbers are entered on the cards above. */
    data object EnterSeals : StopFlowPrimary

    /** Export loading stop: everything is handed in, the planner closes the stop. */
    data object WaitingForPlanner : StopFlowPrimary

    /** The server offers no step for the current stop. */
    data object NoAction : StopFlowPrimary
}

data class StopFlowUiState(
    /** The classic trip screen is shown instead: flag off, demo, or a trip outside the server workflow. */
    val classic: Boolean = false,
    val loading: Boolean = true,
    val trip: Trip? = null,
    val flow: StopFlow = StopFlow.EMPTY,
    val execution: TripExecution? = null,
    val pendingAction: PendingTripAction? = null,
    val trailers: TripTrailerState? = null,
    val isOnline: Boolean = true,
    @param:StringRes val loadError: Int? = null,
    val refreshResult: RefreshResult? = null,
    val lastUpdatedAt: Instant? = null,
    val clockOffset: Duration = Duration.ZERO,
    /** A step is being sent. */
    val busy: Boolean = false,
    /** The slot whose photo is being uploaded. */
    val uploadingSlotKey: String? = null,
    @param:StringRes val message: Int? = null,
    val unreadMessages: Int = 0,
    val shiftStartRequired: Boolean = false,
    val scanRequest: ScanRequest? = null,
) {
    val current: StopStep? get() = flow.current

    val stale: Boolean get() = trip != null && refreshResult != null && refreshResult != RefreshResult.SUCCESS

    val trailerConfirmationRequired: Boolean
        get() = execution?.trailerConfirmationRequired == true || execution?.availableActions.orEmpty().any { it.blockedByTrailer }

    /** docs/27: seal number cards of the current export loading stop. */
    val sealEntries: List<SealEntry> get() = execution?.sealEntries.orEmpty()

    val problemAvailable: Boolean get() = execution?.availableActions.orEmpty().any { it.code == ExecutionActionCode.PROBLEM }

    /** Photos can be handed in for this trip right now. */
    val canPhotograph: Boolean get() = trip?.let(DocumentRules::canUpload) == true

    val primary: StopFlowPrimary
        get() {
            val currentTrip = trip ?: return StopFlowPrimary.None
            if (pendingAction != null) return StopFlowPrimary.ResolvePending
            if (currentTrip.state.isTerminal) return StopFlowPrimary.None
            if (shiftStartRequired) return StopFlowPrimary.StartShift
            val plan = execution
                ?: return if (refreshResult == null || refreshResult == RefreshResult.SUCCESS && currentTrip.state == TripState.ASSIGNED) {
                    StopFlowPrimary.Loading
                } else {
                    StopFlowPrimary.PlanUnavailable
                }
            if (trailerConfirmationRequired) return StopFlowPrimary.ConfirmTrailer
            val step = current ?: return StopFlowPrimary.None
            step.openEvidence.firstOrNull()?.let { return StopFlowPrimary.Photograph(it) }
            plan.loadingConfirmation?.takeIf { it.stopId == step.stop.id }?.let { return StopFlowPrimary.ConfirmLoading(it) }
            if (plan.exportLoadingStopId == step.stop.id) {
                val seals = plan.sealEntries
                return if (seals.any { !it.complete }) StopFlowPrimary.EnterSeals else StopFlowPrimary.WaitingForPlanner
            }
            val completions = plan.availableActions.filter { it.code == ExecutionActionCode.COMPLETE_STOP && it.stopId == step.stop.id }
            val startOffered = plan.availableActions.any { it.code == ExecutionActionCode.START }
            if (completions.isEmpty() && !startOffered) return StopFlowPrimary.NoAction
            // Without a photo nothing else stands between a slip of the thumb and a closed stop; the last stop closes the trip.
            val lastOpen = flow.steps.none { it.phase == StopPhase.UPCOMING }
            return StopFlowPrimary.Complete(step.stop.id, hold = lastOpen || step.evidence.isEmpty())
        }
}

/**
 * Simple stop flow (docs/32): the driver sees the stops of the assigned trip, photographs what each stop asks
 * for and confirms with one button. The server workflow is unchanged underneath: a new assignment is accepted
 * when the driver opens it, the trip is started with the driver's first step, and every "done" is exactly an
 * option of the server plan. A step the server blocks is never sent.
 */
@HiltViewModel
class StopFlowViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    private val tripRepository: TripRepository,
    shiftRepository: ShiftRepository,
    networkMonitor: NetworkMonitor,
    appInfo: AppInfo,
    private val submitTripAction: SubmitTripActionUseCase,
    private val executionRepository: TripExecutionRepository,
    private val documentRepository: DocumentRepository,
    private val mediaStore: DocumentMediaStore,
    messageRepository: MessageRepository,
    serverClock: ServerClock,
    private val clock: Clock,
) : ViewModel() {

    private val tripId: String = checkNotNull(savedStateHandle[TRIP_ID_ARG])
    private val enabled = appInfo.isSimpleTripFlow
    private val singleFlight = SingleFlight()
    private val message = MutableStateFlow<Int?>(null)
    private val lastRefresh = MutableStateFlow<RefreshResult?>(null)
    private val lastUpdatedAt = MutableStateFlow<Instant?>(null)
    private val uploadingSlot = MutableStateFlow<String?>(null)
    private val scanRequest = MutableStateFlow<ScanRequest?>(null)
    private val reloadMutex = Mutex()
    private var polling: Job? = null
    private var initialReloadPending = true

    /** One automatic attempt per opened screen; a manual retry tries again. */
    private var acceptAttempted = false

    private data class Snapshot(
        val plan: TripExecution?,
        val pending: PendingTripAction?,
        val trailers: TripTrailerState?,
        val unread: Int,
    )

    private data class Status(
        val refresh: RefreshResult?,
        val updatedAt: Instant?,
        val offset: Duration,
        val online: Boolean,
    )

    private data class Feedback(val busy: Boolean, val message: Int?, val uploading: String?, val scan: ScanRequest?)

    private val snapshot = combine(
        executionRepository.observeExecution(tripId),
        executionRepository.observePendingAction(tripId),
        executionRepository.observeTrailers(tripId),
        messageRepository.observeConversations().map { it.unreadFor(tripId) },
        ::Snapshot,
    )

    private val status = combine(lastRefresh, lastUpdatedAt, serverClock.offset, networkMonitor.isOnline, ::Status)

    private val feedback = combine(singleFlight.busy, message, uploadingSlot, scanRequest, ::Feedback)

    val uiState: StateFlow<StopFlowUiState> = combine(
        tripRepository.observeTrip(tripId),
        shiftRepository.observeShift(),
        snapshot,
        status,
        feedback,
    ) { trip, shift, data, info, feed ->
        StopFlowUiState(
            classic = isClassic(trip),
            loading = trip == null && info.refresh == null,
            trip = trip,
            flow = trip?.let { StopFlowBuilder.build(it, data.plan) } ?: StopFlow.EMPTY,
            execution = data.plan,
            pendingAction = data.pending,
            trailers = data.trailers,
            isOnline = info.online,
            loadError = info.refresh?.takeIf { trip == null }?.messageRes(),
            refreshResult = info.refresh,
            lastUpdatedAt = info.updatedAt,
            clockOffset = info.offset,
            busy = feed.busy || data.pending?.state == PendingCommandState.SENDING,
            uploadingSlotKey = feed.uploading,
            message = feed.message,
            unreadMessages = data.unread,
            shiftStartRequired = shift.startRequired && trip != null && (trip.state == TripState.ACCEPTED || trip.state.isInProgress),
            scanRequest = feed.scan,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StopFlowUiState(classic = !enabled))

    init {
        if (enabled) viewModelScope.launch { reload(quiet = false) }
    }

    private fun isClassic(trip: Trip?): Boolean = !enabled || trip?.workflow?.usesServerActions == false

    /** Same rhythm as the classic screen: read on return to the foreground, then once a minute (docs/26). */
    fun onResume() {
        if (!enabled || polling?.isActive == true) return
        polling = viewModelScope.launch {
            if (initialReloadPending) initialReloadPending = false else reload(quiet = true)
            while (true) {
                delay(POLL_INTERVAL_MILLIS)
                reload(quiet = true)
            }
        }
    }

    fun onPause() {
        polling?.cancel()
        polling = null
    }

    fun onRetry() {
        acceptAttempted = false
        viewModelScope.launch { reload(quiet = false) }
    }

    /** Opens the scanner for one evidence slot of the plan; the photo is uploaded once it passed every check. */
    fun onPhotograph(slotKey: String) {
        singleFlight.launch(viewModelScope) {
            val started = begin()
            val trip = tripRepository.observeTrip(tripId).first()
            if (trip == null || !DocumentRules.canUpload(trip)) {
                message.value = (started ?: ActionRejection.TRIP_REQUIRED).messageRes()
                return@launch
            }
            val slot = slot(slotKey)
            if (slot == null) {
                message.value = ActionRejection.PLAN_CHANGED.messageRes()
                return@launch
            }
            if (!mediaStore.hasEnoughSpace()) {
                message.value = R.string.error_low_storage
                return@launch
            }
            savedStateHandle[KEY_SCAN_SLOT] = slot.key
            scanRequest.value = ScanRequest(slot.type ?: DocumentType.OTHER, sourcePath = null)
        }
    }

    fun onScanLaunched() {
        scanRequest.value = null
    }

    /** The scanner accepted [imagePath]; it belongs to the slot the scan was started for. */
    fun onScanAccepted(imagePath: String) {
        val slotKey = savedStateHandle.remove<String>(KEY_SCAN_SLOT)
        viewModelScope.launch {
            // The slot is looked up again: a checklist that changed in the meantime is never guessed.
            val slot = slotKey?.let { slot(it) }
            if (slot == null) {
                mediaStore.discard(imagePath)
                if (slotKey != null) message.value = ActionRejection.PLAN_CHANGED.messageRes()
                return@launch
            }
            uploadingSlot.value = slot.key
            try {
                message.value = when (val result = documentRepository.upload(tripId, slot, imagePath)) {
                    ActionResult.Queued -> R.string.stop_flow_photo_sent
                    is ActionResult.Rejected -> result.reason.messageRes()
                }
            } finally {
                uploadingSlot.value = null
            }
        }
    }

    /**
     * "Done" at the current stop: every completion the server offers for it (one per container), one after
     * the other, each read from the plan as it is at that moment.
     */
    fun onComplete(stopId: String) {
        singleFlight.launch(viewModelScope) {
            begin()?.let {
                message.value = it.messageRes()
                return@launch
            }
            val sent = HashSet<String?>()
            while (sent.size < MAX_CONTAINERS) {
                val open = executionRepository.observeExecution(tripId).first()?.availableActions.orEmpty()
                    .filter { it.code == ExecutionActionCode.COMPLETE_STOP && it.stopId == stopId && it.containerId !in sent }
                if (open.isEmpty()) break
                val next = open.firstOrNull { !it.isBlocked }
                if (next == null) {
                    message.value = ActionRejection.DOCUMENTS_REQUIRED.messageRes()
                    return@launch
                }
                sent += next.containerId
                val result = executionRepository.submit(tripId, next, note = null)
                if (result is ActionResult.Rejected) {
                    message.value = result.reason.messageRes()
                    return@launch
                }
            }
            message.value = if (sent.isEmpty()) ActionRejection.PLAN_CHANGED.messageRes() else R.string.stop_flow_stop_done
        }
    }

    /** docs/27: loading is finished; the stop stays open for the seal numbers and the planner. */
    fun onConfirmLoading(action: ExecutionAction) = send(R.string.seal_loading_confirmed) { executionRepository.submit(tripId, action, note = null) }

    fun onRecordSealNumber(action: ExecutionAction, sealNumber: String) =
        send(R.string.seal_saved) { executionRepository.recordSealNumber(tripId, action, sealNumber) }

    fun onResendPending() = send(R.string.exec_recorded) { executionRepository.resendPending(tripId) }

    fun onDiscardPending() {
        singleFlight.launch(viewModelScope) {
            executionRepository.discardPending(tripId).messageRes()?.let { message.value = it }
        }
    }

    fun showMessage(@StringRes messageRes: Int) {
        message.value = messageRes
    }

    fun onMessageShown() {
        message.value = null
    }

    private fun send(@StringRes done: Int, request: suspend () -> ActionResult) {
        singleFlight.launch(viewModelScope) {
            message.value = when (val result = request()) {
                ActionResult.Queued -> done
                is ActionResult.Rejected -> result.reason.messageRes()
            }
        }
    }

    private suspend fun slot(key: String): DocumentSlot? =
        executionRepository.observeExecution(tripId).first()?.documents?.firstOrNull { it.key == key }

    /**
     * The driver's first step on a trip also starts it: the server's `Start` is sent when the plan offers it
     * and nothing blocks it. Returns why the trip is not running, or null when it is (or was already).
     */
    private suspend fun begin(): ActionRejection? {
        accept()?.let { return it }
        val trip = tripRepository.observeTrip(tripId).first() ?: return ActionRejection.NOT_FOUND
        if (trip.state != TripState.ACCEPTED) return null
        val start = executionRepository.observeExecution(tripId).first()?.availableActions
            ?.firstOrNull { it.code == ExecutionActionCode.START }
            ?: return ActionRejection.PLAN_CHANGED
        // The trailer is its own step on the screen (docs/20).
        if (start.blockedByTrailer || start.isBlocked) return ActionRejection.NOT_ALLOWED
        return (executionRepository.submit(tripId, start, note = null) as? ActionResult.Rejected)?.reason
    }

    /** A new assignment is taken over without a question: the simple flow has no accept step. */
    private suspend fun accept(): ActionRejection? {
        val trip = tripRepository.observeTrip(tripId).first() ?: return ActionRejection.NOT_FOUND
        if (trip.state != TripState.ASSIGNED || !trip.workflow.usesServerActions) return null
        return (submitTripAction(tripId, TripActionType.ACCEPT_TRIP) as? ActionResult.Rejected)?.reason
    }

    private suspend fun reload(quiet: Boolean) = reloadMutex.withLock {
        if (!quiet) lastRefresh.value = null
        var result = tripRepository.refreshTrip(tripId)
        var trip = tripRepository.observeTrip(tripId).first()
        if (result == RefreshResult.SUCCESS && trip?.state == TripState.ASSIGNED && trip.workflow.usesServerActions && !acceptAttempted) {
            acceptAttempted = true
            val refused = accept()
            trip = tripRepository.observeTrip(tripId).first()
            if (refused != null) {
                message.value = refused.messageRes()
                result = RefreshResult.FAILED
            }
        }
        if (result == RefreshResult.SUCCESS) lastUpdatedAt.value = clock.instant()
        lastRefresh.value = result
        // Only an accepted trip can still choose its trailer; a running one keeps the recorded choice.
        if (trip?.workflow == TripWorkflow.TRIP_ACTIONS && trip.state == TripState.ACCEPTED) executionRepository.refreshTrailers(tripId)
        if (!quiet) result.messageRes()?.let { if (trip != null && message.value == null) message.value = it }
    }

    companion object {
        const val POLL_INTERVAL_MILLIS = 60_000L
        private const val MAX_CONTAINERS = 20
        private const val KEY_SCAN_SLOT = "stop_flow_scan_slot"
    }
}
