package com.dynamictransport.dynamicone.feature.tripdetail

import androidx.lifecycle.SavedStateHandle
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.domain.model.ActionRejection
import com.dynamictransport.dynamicone.domain.model.ActionResult
import com.dynamictransport.dynamicone.domain.model.DocumentSlotState
import com.dynamictransport.dynamicone.domain.model.DocumentType
import com.dynamictransport.dynamicone.domain.model.ExecutionActionCode
import com.dynamictransport.dynamicone.domain.model.ExecutionBlock
import com.dynamictransport.dynamicone.domain.model.PendingCommandState
import com.dynamictransport.dynamicone.domain.model.PendingTripAction
import com.dynamictransport.dynamicone.domain.model.RefreshResult
import com.dynamictransport.dynamicone.domain.model.StopActivity
import com.dynamictransport.dynamicone.domain.model.StopStatus
import com.dynamictransport.dynamicone.domain.model.TripActionType
import com.dynamictransport.dynamicone.domain.model.TripContainer
import com.dynamictransport.dynamicone.domain.model.TripState
import com.dynamictransport.dynamicone.domain.model.TripWorkflow
import com.dynamictransport.dynamicone.domain.usecase.SubmitTripActionUseCase
import com.dynamictransport.dynamicone.feature.common.messageRes
import com.dynamictransport.dynamicone.feature.documents.ScanRequest
import com.dynamictransport.dynamicone.testing.ACTIVE_SHIFT
import com.dynamictransport.dynamicone.testing.FakeAppInfo
import com.dynamictransport.dynamicone.testing.FakeDocumentMediaStore
import com.dynamictransport.dynamicone.testing.FakeDocumentRepository
import com.dynamictransport.dynamicone.testing.FakeMessageRepository
import com.dynamictransport.dynamicone.testing.FakeNetworkMonitor
import com.dynamictransport.dynamicone.testing.FakeServerClock
import com.dynamictransport.dynamicone.testing.FakeShiftRepository
import com.dynamictransport.dynamicone.testing.FakeTripExecutionRepository
import com.dynamictransport.dynamicone.testing.FakeTripRepository
import com.dynamictransport.dynamicone.testing.MainDispatcherRule
import com.dynamictransport.dynamicone.testing.MutableClock
import com.dynamictransport.dynamicone.testing.TEST_NOW
import com.dynamictransport.dynamicone.testing.keepCollecting
import com.dynamictransport.dynamicone.testing.testAction
import com.dynamictransport.dynamicone.testing.testExecution
import com.dynamictransport.dynamicone.testing.testSlot
import com.dynamictransport.dynamicone.testing.testStop
import com.dynamictransport.dynamicone.testing.testTrip
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** docs/32: stops with their photos, one "done" button, accept and start sent by the app. */
class StopFlowViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val trips = FakeTripRepository()
    private val executions = FakeTripExecutionRepository()
    private val documents = FakeDocumentRepository()
    private val media = FakeDocumentMediaStore()
    private val clock = MutableClock()
    private val savedState = SavedStateHandle(mapOf(TRIP_ID_ARG to "trip-1"))

    private fun viewModel(simple: Boolean = true) = StopFlowViewModel(
        savedStateHandle = savedState,
        tripRepository = trips,
        shiftRepository = FakeShiftRepository(ACTIVE_SHIFT),
        networkMonitor = FakeNetworkMonitor(),
        appInfo = FakeAppInfo(isDemoMode = false, isSimpleTripFlow = simple),
        submitTripAction = SubmitTripActionUseCase(trips, FakeShiftRepository(ACTIVE_SHIFT)),
        executionRepository = executions,
        documentRepository = documents,
        mediaStore = media,
        messageRepository = FakeMessageRepository(),
        serverClock = FakeServerClock(clock),
        clock = clock,
    )

    private val pickup = testStop("s1", 1, StopActivity.PICKUP, "Antwerp MPET")
    private val deliver = testStop("s2", 2, StopActivity.DELIVER, "Antwerp PSA")
    private val containers = listOf(TripContainer("c1", "MSKU 458921-7", null), TripContainer("c2", "TGHU 902114-6", null))

    private val start = testAction(ExecutionActionCode.START, "I started the trip")
    private fun completion(containerId: String?, vararg blocking: String) =
        testAction(ExecutionActionCode.COMPLETE_STOP, "I picked up the container", "s1", containerId)
            .copy(canExecute = blocking.isEmpty(), blockingDocumentSlots = blocking.toList())

    private val slip = testSlot("Interchange:s1:c1", DocumentType.INTERCHANGE, DocumentSlotState.MISSING, stopId = "s1", containerId = "c1")
    private val photo = testSlot("Container:s1:c1", DocumentType.CONTAINER_PHOTO, DocumentSlotState.MISSING, stopId = "s1", containerId = "c1")
    private val other = testSlot("Other:trip:all", DocumentType.OTHER, DocumentSlotState.NOT_REQUIRED, required = false)
    private fun handedIn(slot: com.dynamictransport.dynamicone.domain.model.DocumentSlot) =
        slot.copy(state = DocumentSlotState.PENDING_REVIEW, documentId = "doc-${slot.key}")

    private fun serverTrip(state: TripState, vararg stops: com.dynamictransport.dynamicone.domain.model.TripStop = arrayOf(pickup, deliver)) =
        testTrip(state = state, workflow = TripWorkflow.TRIP_ACTIONS, stops = stops.toList(), containers = containers.take(1))

    /** The fake server: accepting hands out the plan, starting moves the trip to in progress. */
    private fun serveLikeTheBackend(afterStart: List<com.dynamictransport.dynamicone.domain.model.ExecutionAction>) {
        trips.onSubmitted = { command ->
            if (command.action == TripActionType.ACCEPT_TRIP) {
                trips.trips.value = listOf(serverTrip(TripState.ACCEPTED))
                executions.execution.value = testExecution(actions = listOf(start), documents = executions.execution.value?.documents.orEmpty())
            }
        }
        executions.onSubmitted = { action ->
            when (action.code) {
                ExecutionActionCode.START -> {
                    trips.trips.value = listOf(serverTrip(TripState.STARTED))
                    executions.execution.value = executions.execution.value?.copy(version = "v2", availableActions = afterStart)
                }
                ExecutionActionCode.COMPLETE_STOP -> executions.execution.value = executions.execution.value?.let { plan ->
                    plan.copy(availableActions = plan.availableActions - action)
                }
                else -> Unit
            }
        }
    }

    @Test
    fun `with the flag off or a trip outside the server workflow the classic screen is shown and nothing is sent`() = runTest {
        trips.trips.value = listOf(testTrip(state = TripState.ASSIGNED, workflow = TripWorkflow.UNRESOLVED))
        val off = viewModel(simple = false)
        keepCollecting(off.uiState)
        assertTrue(off.uiState.value.classic)
        assertTrue(trips.submitted.isEmpty())
        assertTrue(trips.refreshedTrips.isEmpty())

        trips.trips.value = listOf(testTrip(state = TripState.STARTED, workflow = TripWorkflow.LEGACY_STATUSES))
        val legacy = viewModel()
        keepCollecting(legacy.uiState)
        assertTrue(legacy.uiState.value.classic)
        assertTrue(trips.submitted.isEmpty())
    }

    @Test
    fun `opening a new assignment takes it over without an accept step`() = runTest {
        trips.trips.value = listOf(testTrip(state = TripState.ASSIGNED, workflow = TripWorkflow.UNRESOLVED, stops = listOf(pickup, deliver)))
        serveLikeTheBackend(afterStart = emptyList())
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)

        assertEquals(listOf(TripActionType.ACCEPT_TRIP), trips.submitted.map { it.action })
        val state = viewModel.uiState.value
        assertFalse(state.classic)
        assertEquals(TripState.ACCEPTED, state.trip?.state)
        // Nothing to photograph is known for the first stop: "done" is offered and will start the trip.
        assertEquals(StopFlowPrimary.Complete("s1", hold = true), state.primary)
        assertTrue(executions.submitted.isEmpty())
    }

    @Test
    fun `a refused takeover is reported and a retry tries again`() = runTest {
        trips.trips.value = listOf(testTrip(state = TripState.ASSIGNED, workflow = TripWorkflow.UNRESOLVED, stops = listOf(pickup)))
        trips.nextResult = ActionResult.Rejected(ActionRejection.OFFLINE)
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)

        assertEquals(ActionRejection.OFFLINE.messageRes(), viewModel.uiState.value.message)
        assertEquals(StopFlowPrimary.PlanUnavailable, viewModel.uiState.value.primary)

        trips.nextResult = ActionResult.Queued
        serveLikeTheBackend(afterStart = emptyList())
        viewModel.onRetry()
        assertEquals(2, trips.submitted.size)
        assertEquals(TripState.ACCEPTED, viewModel.uiState.value.trip?.state)
    }

    @Test
    fun `the first photo starts the trip and opens the scanner for that slot`() = runTest {
        trips.trips.value = listOf(serverTrip(TripState.ACCEPTED))
        executions.execution.value = testExecution(actions = listOf(start), documents = listOf(photo, slip, other))
        serveLikeTheBackend(afterStart = listOf(completion("c1", photo.key, slip.key)))
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)

        // Container first, then the terminal's slip: the next photo is the one dominant action.
        assertEquals(StopFlowPrimary.Photograph(photo), viewModel.uiState.value.primary)

        viewModel.onPhotograph(photo.key)

        assertEquals(listOf(start), executions.submitted.map { it.action })
        assertEquals(TripState.STARTED, viewModel.uiState.value.trip?.state)
        assertEquals(ScanRequest(DocumentType.CONTAINER_PHOTO, null), viewModel.uiState.value.scanRequest)
        viewModel.onScanLaunched()
        assertNull(viewModel.uiState.value.scanRequest)

        viewModel.onScanAccepted("/files/document_media/capture-1.jpg")
        assertEquals(listOf(FakeDocumentRepository.Uploaded("trip-1", photo.key, "/files/document_media/capture-1.jpg")), documents.uploaded)
        assertEquals(R.string.stop_flow_photo_sent, viewModel.uiState.value.message)
        assertNull(viewModel.uiState.value.uploadingSlotKey)
    }

    @Test
    fun `a running trip is not started again and the other document goes to its own slot`() = runTest {
        trips.trips.value = listOf(serverTrip(TripState.STARTED))
        executions.execution.value = testExecution(actions = listOf(completion("c1")), documents = listOf(handedIn(photo), handedIn(slip), other))
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)

        viewModel.onPhotograph(other.key)
        assertEquals(ScanRequest(DocumentType.OTHER, null), viewModel.uiState.value.scanRequest)
        viewModel.onScanAccepted("/files/document_media/capture-2.jpg")

        assertTrue(executions.submitted.isEmpty())
        assertEquals(listOf(other.key), documents.uploaded.map { it.slotKey })
    }

    @Test
    fun `a photo is not taken without storage and an accepted scan without a known slot is dropped`() = runTest {
        trips.trips.value = listOf(serverTrip(TripState.STARTED))
        executions.execution.value = testExecution(actions = listOf(completion("c1", slip.key)), documents = listOf(slip))
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)

        media.enoughSpace = false
        viewModel.onPhotograph(slip.key)
        assertEquals(R.string.error_low_storage, viewModel.uiState.value.message)
        assertNull(viewModel.uiState.value.scanRequest)

        media.enoughSpace = true
        viewModel.onPhotograph(slip.key)
        // The checklist changed while the scanner was open: the photo belongs to no slot any more.
        executions.execution.value = testExecution(actions = listOf(completion("c1")), documents = emptyList())
        viewModel.onScanAccepted("/files/document_media/capture-3.jpg")
        assertTrue(documents.uploaded.isEmpty())
        assertEquals(listOf("/files/document_media/capture-3.jpg"), media.discarded)
        assertEquals(ActionRejection.PLAN_CHANGED.messageRes(), viewModel.uiState.value.message)
    }

    @Test
    fun `a refused upload is reported and nothing is shown as handed in`() = runTest {
        trips.trips.value = listOf(serverTrip(TripState.STARTED))
        executions.execution.value = testExecution(actions = listOf(completion("c1", slip.key)), documents = listOf(slip))
        documents.uploadResult = ActionResult.Rejected(ActionRejection.OFFLINE)
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)

        viewModel.onPhotograph(slip.key)
        viewModel.onScanAccepted("/files/document_media/capture-4.jpg")

        assertEquals(ActionRejection.OFFLINE.messageRes(), viewModel.uiState.value.message)
        assertEquals(StopFlowPrimary.Photograph(slip), viewModel.uiState.value.primary)
    }

    @Test
    fun `done completes the stop for every container and a second tap while sending is ignored`() = runTest {
        trips.trips.value = listOf(serverTrip(TripState.STARTED).copy(containers = containers))
        val first = completion("c1")
        val second = completion("c2")
        executions.execution.value = testExecution(actions = listOf(first, second), documents = listOf(handedIn(photo), handedIn(slip)))
        serveLikeTheBackend(afterStart = emptyList())
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)
        assertEquals(StopFlowPrimary.Complete("s1", hold = false), viewModel.uiState.value.primary)

        executions.gate = CompletableDeferred()
        viewModel.onComplete("s1")
        viewModel.onComplete("s1")
        assertTrue(viewModel.uiState.value.busy)
        executions.gate?.complete(Unit)

        assertEquals(listOf(first, second), executions.submitted.map { it.action })
        assertEquals(R.string.stop_flow_stop_done, viewModel.uiState.value.message)
        assertFalse(viewModel.uiState.value.busy)
    }

    @Test
    fun `done on an accepted trip starts it first and then completes the stop`() = runTest {
        trips.trips.value = listOf(serverTrip(TripState.ACCEPTED))
        executions.execution.value = testExecution(actions = listOf(start), documents = emptyList())
        val done = completion("c1")
        serveLikeTheBackend(afterStart = listOf(done))
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)

        viewModel.onComplete("s1")

        assertEquals(listOf(start, done), executions.submitted.map { it.action })
        assertEquals(R.string.stop_flow_stop_done, viewModel.uiState.value.message)
    }

    @Test
    fun `a stop the server blocks is never sent and a refusal stops the remaining containers`() = runTest {
        trips.trips.value = listOf(serverTrip(TripState.STARTED).copy(containers = containers))
        executions.execution.value = testExecution(actions = listOf(completion("c1", slip.key)), documents = listOf(slip))
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)

        viewModel.onComplete("s1")
        assertTrue(executions.submitted.isEmpty())
        assertEquals(ActionRejection.DOCUMENTS_REQUIRED.messageRes(), viewModel.uiState.value.message)

        executions.execution.value = testExecution(actions = listOf(completion("c1"), completion("c2")), documents = listOf(handedIn(slip)))
        executions.submitResult = ActionResult.Rejected(ActionRejection.PLAN_CHANGED)
        viewModel.onComplete("s1")
        assertEquals(1, executions.submitted.size)
        assertEquals(ActionRejection.PLAN_CHANGED.messageRes(), viewModel.uiState.value.message)
    }

    @Test
    fun `the trailer under the truck is its own step before anything is started`() = runTest {
        trips.trips.value = listOf(serverTrip(TripState.ACCEPTED))
        executions.execution.value = testExecution(
            actions = listOf(testAction(ExecutionActionCode.START, blockedByTrailer = true).copy(canExecute = false)),
            documents = listOf(photo),
            trailerConfirmationRequired = true,
        )
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)

        assertEquals(StopFlowPrimary.ConfirmTrailer, viewModel.uiState.value.primary)
        assertEquals(1, executions.trailerRefreshes)

        viewModel.onComplete("s1")
        assertTrue(executions.submitted.isEmpty())
        assertEquals(ActionRejection.NOT_ALLOWED.messageRes(), viewModel.uiState.value.message)
    }

    @Test
    fun `an export loading stop is confirmed with done and then waits for the seals and the planner`() = runTest {
        val load = testStop("s1", 1, StopActivity.LOAD, "Gent Volvo")
        trips.trips.value = listOf(serverTrip(TripState.STARTED, load, deliver))
        val confirm = testAction(ExecutionActionCode.CONFIRM_LOADING, "Confirm loading completed", "s1")
        val gated = completion("c1").copy(canExecute = false, blockingReason = ExecutionBlock.LOADING_CONFIRMATION_REQUIRED)
        val sealPhoto = testSlot("Seal:s1:c1", DocumentType.SEAL_PHOTO, DocumentSlotState.PENDING_REVIEW, stopId = "s1", containerId = "c1", documentId = "d1")
        executions.execution.value = testExecution(actions = listOf(confirm, gated), documents = listOf(sealPhoto))
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)

        assertEquals(StopFlowPrimary.ConfirmLoading(confirm), viewModel.uiState.value.primary)
        viewModel.onConfirmLoading(confirm)
        assertEquals(listOf(confirm), executions.submitted.map { it.action })

        val sealNumber = testAction(ExecutionActionCode.RECORD_SEAL_NUMBER, "Save seal number", "s1", "c1")
        executions.execution.value = testExecution(
            actions = listOf(sealNumber, gated.copy(blockingReason = ExecutionBlock.SEAL_NUMBER_REQUIRED)),
            documents = listOf(sealPhoto),
        )
        assertEquals(StopFlowPrimary.EnterSeals, viewModel.uiState.value.primary)
        viewModel.onRecordSealNumber(sealNumber, "SEAL-001")
        assertEquals("SEAL-001", executions.sealNumbers.single().note)

        executions.execution.value = testExecution(actions = listOf(sealNumber.copy(sealNumber = "SEAL-001"), gated.copy(canExecute = true, blockingReason = null)), documents = listOf(sealPhoto))
        // The planner closes this stop: the app never offers its completion (docs/27).
        assertEquals(StopFlowPrimary.WaitingForPlanner, viewModel.uiState.value.primary)
    }

    @Test
    fun `a stored step with an unknown outcome is resolved before anything else`() = runTest {
        trips.trips.value = listOf(serverTrip(TripState.STARTED))
        val done = completion("c1")
        executions.execution.value = testExecution(actions = listOf(done), documents = listOf(slip))
        executions.pending.value = PendingTripAction("cmd-1", "trip-1", "v1", done, null, null, TEST_NOW, PendingCommandState.OUTCOME_UNKNOWN)
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)

        assertEquals(StopFlowPrimary.ResolvePending, viewModel.uiState.value.primary)
        viewModel.onResendPending()
        assertEquals(1, executions.resendCalls)
        viewModel.onDiscardPending()
        assertEquals(1, executions.discardCalls)
    }

    @Test
    fun `the last stop and a stop without photos are confirmed by holding and a finished trip offers nothing`() = runTest {
        val donePickup = pickup.copy(status = StopStatus.COMPLETED)
        trips.trips.value = listOf(serverTrip(TripState.STARTED, donePickup, deliver))
        val last = testAction(ExecutionActionCode.COMPLETE_STOP, "I delivered the container", "s2", "c1")
        val lastSlip = handedIn(testSlot("Interchange:s2:c1", DocumentType.INTERCHANGE, DocumentSlotState.MISSING, stopId = "s2", containerId = "c1"))
        executions.execution.value = testExecution(actions = listOf(last), documents = listOf(lastSlip))
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)

        assertEquals(StopFlowPrimary.Complete("s2", hold = true), viewModel.uiState.value.primary)

        trips.trips.value = listOf(serverTrip(TripState.FINISHED, donePickup, deliver.copy(status = StopStatus.COMPLETED)))
        assertEquals(StopFlowPrimary.None, viewModel.uiState.value.primary)
    }

    @Test
    fun `a failed reload keeps the stops on screen and marks them as stale`() = runTest {
        trips.trips.value = listOf(serverTrip(TripState.STARTED))
        executions.execution.value = testExecution(actions = listOf(completion("c1", slip.key)), documents = listOf(slip))
        trips.refreshResult = RefreshResult.OFFLINE
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)

        val state = viewModel.uiState.value
        assertTrue(state.stale)
        assertNull(state.lastUpdatedAt)
        assertEquals(StopFlowPrimary.Photograph(slip), state.primary)
    }
}
