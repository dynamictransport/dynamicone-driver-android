package com.dynamictransport.dynamicone.domain.model

import com.dynamictransport.dynamicone.testing.testAction
import com.dynamictransport.dynamicone.testing.testExecution
import com.dynamictransport.dynamicone.testing.testSlot
import com.dynamictransport.dynamicone.testing.testStop
import com.dynamictransport.dynamicone.testing.testTrip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** docs/32: where the server's evidence checklist is asked for along the stops. */
class StopFlowBuilderTest {

    private val pickup = testStop("s1", 1, StopActivity.PICKUP, "Antwerp MPET", StopStatus.COMPLETED)
    private val load = testStop("s2", 2, StopActivity.LOAD, "Gent Volvo")
    private val deliver = testStop("s3", 3, StopActivity.DELIVER, "Antwerp PSA")

    private val containerPhoto = testSlot("Container:s1:c1", DocumentType.CONTAINER_PHOTO, DocumentSlotState.PENDING_REVIEW, stopId = "s1", containerId = "c1", documentId = "d1")
    private val pickupSlip = testSlot("Interchange:s1:c1", DocumentType.INTERCHANGE, DocumentSlotState.REJECTED, stopId = "s1", containerId = "c1", documentId = "d2")
    private val seal = testSlot("Seal:s2:c1", DocumentType.SEAL_PHOTO, DocumentSlotState.MISSING, stopId = "s2", containerId = "c1")
    private val deliverySlip = testSlot("Interchange:s3:c1", DocumentType.INTERCHANGE, DocumentSlotState.MISSING, stopId = "s3", containerId = "c1")
    private val cmr = testSlot("Cmr:trip:all", DocumentType.CMR, DocumentSlotState.MISSING)
    private val customs = testSlot("Customs:trip:all", DocumentType.CUSTOMS, DocumentSlotState.NOT_REQUIRED, required = false)
    private val other = testSlot("Other:trip:all", DocumentType.OTHER, DocumentSlotState.NOT_REQUIRED, required = false)

    private fun trip(vararg stops: TripStop, state: TripState = TripState.STARTED) =
        testTrip(state = state, workflow = TripWorkflow.TRIP_ACTIONS, stops = stops.toList())

    private fun flow(trip: Trip, vararg slots: DocumentSlot, actions: List<ExecutionAction> = emptyList()) =
        StopFlowBuilder.build(trip, testExecution(actions = actions, documents = slots.toList()))

    @Test
    fun `a terminal is where the slip is handed out and a cargo site where the CMR is signed`() {
        assertEquals(StopKind.TERMINAL, StopActivity.PICKUP.kind)
        assertEquals(StopKind.TERMINAL, StopActivity.DELIVER.kind)
        assertEquals(StopKind.TERMINAL, StopActivity.EMPTY_RETURN.kind)
        assertEquals(StopKind.CARGO_SITE, StopActivity.LOAD.kind)
        assertEquals(StopKind.CARGO_SITE, StopActivity.UNLOAD.kind)
        assertEquals(StopKind.OTHER, StopActivity.FUEL.kind)
    }

    @Test
    fun `each stop asks for its own slots and the loading place also for the trip's CMR`() {
        val flow = flow(trip(pickup, load, deliver), cmr, customs, other, pickupSlip, containerPhoto, seal, deliverySlip)

        assertEquals(listOf(StopPhase.DONE, StopPhase.CURRENT, StopPhase.UPCOMING), flow.steps.map { it.phase })
        // Container first, then the terminal's slip.
        assertEquals(listOf(containerPhoto, pickupSlip), flow.steps[0].evidence)
        assertEquals(listOf(cmr, seal), flow.steps[1].evidence)
        assertEquals(listOf(deliverySlip), flow.steps[2].evidence)
        assertEquals("s2", flow.current?.stop?.id)
    }

    @Test
    fun `a rejected photo of a finished stop is still open and a handed-in one is not`() {
        val flow = flow(trip(pickup, load, deliver), pickupSlip, containerPhoto)

        assertEquals(listOf(pickupSlip), flow.steps[0].openEvidence)
        assertTrue(containerPhoto.isHandedIn)
    }

    @Test
    fun `a slot the server does not require asks nothing and the other document stays optional`() {
        val flow = flow(trip(pickup, load, deliver), cmr.copy(state = DocumentSlotState.NOT_REQUIRED, required = false), customs, other)

        assertTrue(flow.steps.all { it.evidence.isEmpty() })
        assertEquals(other, flow.otherSlot)
    }

    @Test
    fun `without a loading place the CMR is asked for at the last stop where the server needs it`() {
        val flow = flow(trip(pickup, deliver), cmr, deliverySlip)

        assertTrue(flow.steps[0].evidence.isEmpty())
        assertEquals(listOf(deliverySlip, cmr), flow.steps[1].evidence)
    }

    @Test
    fun `a required trip level slot other than the CMR is asked for at the last stop`() {
        val requiredCustoms = customs.copy(state = DocumentSlotState.MISSING, required = true)
        val flow = flow(trip(pickup, load, deliver), cmr, requiredCustoms)

        assertEquals(listOf(cmr), flow.steps[1].evidence)
        assertEquals(listOf(requiredCustoms), flow.steps[2].evidence)
    }

    @Test
    fun `whatever the server says blocks the current stop is shown there`() {
        // The last open stop is blocked by the missing slip of an earlier stop too.
        val done = load.copy(status = StopStatus.COMPLETED)
        val completion = testAction(ExecutionActionCode.COMPLETE_STOP, stopId = "s3", containerId = "c1")
            .copy(canExecute = false, blockingDocumentSlots = listOf("Interchange:s3:c1", "Interchange:s1:c1"))
        val flow = flow(trip(pickup, done, deliver), pickupSlip, deliverySlip, actions = listOf(completion))

        assertEquals(listOf(deliverySlip, pickupSlip).map { it.key }.sorted(), flow.steps[2].evidence.map { it.key }.sorted())
    }

    @Test
    fun `a finished trip has no current stop and a trip without stops no steps`() {
        val closed = flow(trip(pickup, load.copy(status = StopStatus.COMPLETED), deliver.copy(status = StopStatus.SKIPPED), state = TripState.FINISHED), cmr)
        assertNull(closed.current)
        assertTrue(closed.steps.all { it.phase == StopPhase.DONE })

        assertEquals(StopFlow.EMPTY, StopFlowBuilder.build(trip(), null))
    }

    @Test
    fun `before the plan is read the stops are shown without photos`() {
        val flow = StopFlowBuilder.build(trip(pickup.copy(status = StopStatus.PLANNED), load, state = TripState.ASSIGNED), null)

        assertEquals(listOf(StopPhase.CURRENT, StopPhase.UPCOMING), flow.steps.map { it.phase })
        assertTrue(flow.steps.all { it.evidence.isEmpty() })
        assertNull(flow.otherSlot)
    }
}
