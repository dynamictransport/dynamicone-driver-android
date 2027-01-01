package com.dynamictransport.dynamicone.data.real

import com.dynamictransport.dynamicone.core.network.DriverAvailableActionDto
import com.dynamictransport.dynamicone.core.network.DriverDocumentSlotDto
import com.dynamictransport.dynamicone.core.network.DriverExecutionResponseDto
import com.dynamictransport.dynamicone.core.network.DriverHeardTrailerDto
import com.dynamictransport.dynamicone.core.network.DriverLocationDto
import com.dynamictransport.dynamicone.core.network.DriverMessageDto
import com.dynamictransport.dynamicone.core.network.DriverPayrollResponseDto
import com.dynamictransport.dynamicone.core.network.DriverProfileResponseDto
import com.dynamictransport.dynamicone.core.network.DriverStatusNames
import com.dynamictransport.dynamicone.core.network.DriverStatusResponseDto
import com.dynamictransport.dynamicone.core.network.DriverStopResponseDto
import com.dynamictransport.dynamicone.core.network.DriverStopTarDto
import com.dynamictransport.dynamicone.core.network.DriverTrailerOptionDto
import com.dynamictransport.dynamicone.core.network.DriverTrailerStateDto
import com.dynamictransport.dynamicone.core.network.RemoteException
import com.dynamictransport.dynamicone.domain.model.DocumentSlotState
import com.dynamictransport.dynamicone.domain.model.DocumentType
import com.dynamictransport.dynamicone.domain.model.ExecutionActionCode
import com.dynamictransport.dynamicone.domain.model.GeoPoint
import com.dynamictransport.dynamicone.domain.model.StopActivity
import com.dynamictransport.dynamicone.domain.model.StopStatus
import com.dynamictransport.dynamicone.domain.model.TrailerSignal
import com.dynamictransport.dynamicone.domain.model.TripActionType
import com.dynamictransport.dynamicone.domain.model.TripState
import com.dynamictransport.dynamicone.domain.model.TripWorkflow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

class DriverApiMappingTest {

    @Test
    fun `confirmed assignment can only be accepted`() {
        val derived = DriverApiMapping.deriveState("Confirmed", "Assigned", emptySet())
        assertEquals(TripState.ASSIGNED, derived.state)
        assertEquals(setOf(TripActionType.ACCEPT_TRIP), derived.allowedActions)
        assertEquals(derived, DriverApiMapping.baseState("Confirmed", "Assigned"))
    }

    @Test
    fun `trip action trips get no local step from their status`() {
        assertEquals(DriverApiMapping.DerivedState(TripState.ACCEPTED, emptySet()), DriverApiMapping.baseState("Active", "Assigned"))
        assertEquals(DriverApiMapping.DerivedState(TripState.STARTED, emptySet()), DriverApiMapping.baseState("Active", "InProgress"))
        assertEquals(TripState.FINISHED, DriverApiMapping.baseState("Completed", "Completed").state)
        assertEquals(TripState.CANCELLED, DriverApiMapping.baseState("Active", "Cancelled").state)
        assertEquals(TripState.UNKNOWN, DriverApiMapping.baseState("Proposed", "Planned").state)
    }

    @Test
    fun `legacy active assignment follows the backend status order`() {
        val progression = listOf(
            emptySet<String>() to (TripState.ACCEPTED to TripActionType.START_TRIP),
            setOf("Departed") to (TripState.STARTED to TripActionType.ARRIVE_PICKUP),
            setOf("Departed", "ArrivedAtLoading") to (TripState.AT_PICKUP to TripActionType.COMPLETE_PICKUP),
            setOf("Departed", "ArrivedAtLoading", "LoadingCompleted") to (TripState.EN_ROUTE_DELIVERY to TripActionType.ARRIVE_DELIVERY),
            setOf("Departed", "ArrivedAtLoading", "LoadingCompleted", "ArrivedAtDelivery") to
                (TripState.AT_DELIVERY to TripActionType.COMPLETE_DELIVERY),
        )
        progression.forEach { (reported, expected) ->
            val derived = DriverApiMapping.deriveState("Active", "InProgress", reported)
            assertEquals(expected.first, derived.state)
            assertEquals(setOf(expected.second, TripActionType.START_BREAK), derived.allowedActions)
        }

        val delivered = DriverApiMapping.deriveState("Active", "InProgress", DriverStatusNames.PROGRESSION.toSet())
        assertEquals(TripState.DELIVERY_COMPLETED, delivered.state)
        assertEquals(setOf(TripActionType.START_BREAK), delivered.allowedActions)

        // Breaks and problem reports never move the trip forward.
        val withReports = DriverApiMapping.deriveState("Active", "InProgress", setOf("Departed", "Resting", "ProblemReported"))
        assertEquals(TripState.STARTED, withReports.state)
        assertTrue(DriverApiMapping.deriveState("Active", "Planned", emptySet()).allowedActions.isEmpty())
    }

    @Test
    fun `status names map both ways with exact casing`() {
        DriverStatusNames.PROGRESSION.forEach { name ->
            assertEquals(name, DriverApiMapping.statusForAction(DriverApiMapping.actionForStatus(name)!!))
        }
        assertEquals("Resting", DriverApiMapping.statusForAction(TripActionType.START_BREAK))
        assertNull(DriverApiMapping.statusForAction(TripActionType.REJECT_TRIP))
        assertNull(DriverApiMapping.actionForStatus("departed"))
    }

    @Test
    fun `history uses the server report time and skips unknown statuses`() {
        val history = DriverApiMapping.history(
            listOf(
                DriverStatusResponseDto("2", "ArrivedAtLoading", null, "2026-09-12T08:41:00Z"),
                DriverStatusResponseDto("3", "ProblemReported", "[DELAY]", "2026-09-12T08:50:00Z"),
                DriverStatusResponseDto("1", "Departed", null, "2026-09-12T06:02:00+00:00"),
            ),
        )
        assertEquals(listOf(TripActionType.START_TRIP, TripActionType.ARRIVE_PICKUP), history.map { it.action })
        assertEquals(Instant.parse("2026-09-12T06:02:00Z"), history.first().occurredAt)
    }

    @Test
    fun `execution keeps known options unchanged and needs its version`() {
        val execution = DriverApiMapping.execution(
            "t1",
            DriverExecutionResponseDto(
                version = "A1B2",
                status = "InProgress",
                workflow = "TripActions",
                availableActions = listOf(
                    DriverAvailableActionDto("CompleteStop", " I picked up the empty container ", "s1", "c1"),
                    DriverAvailableActionDto("Teleport", "Unknown", null, null),
                    DriverAvailableActionDto("Rest", "Report a break", null, null),
                ),
            ),
        )
        assertEquals(TripWorkflow.TRIP_ACTIONS, execution.workflow)
        assertEquals("A1B2", execution.version)
        assertEquals(listOf(ExecutionActionCode.COMPLETE_STOP, ExecutionActionCode.REST), execution.availableActions.map { it.code })
        assertEquals("I picked up the empty container", execution.availableActions[0].label)
        assertEquals("s1" to "c1", execution.availableActions[0].stopId to execution.availableActions[0].containerId)

        val legacy = DriverApiMapping.execution(
            "t1",
            DriverExecutionResponseDto(version = "x", workflow = "LegacyStatuses", availableActions = listOf(DriverAvailableActionDto("Rest"))),
        )
        assertEquals(TripWorkflow.LEGACY_STATUSES, legacy.workflow)
        assertTrue(legacy.availableActions.isEmpty())
        assertEquals(TripWorkflow.UNRESOLVED, DriverApiMapping.execution("t1", DriverExecutionResponseDto(version = "x", workflow = "Robots")).workflow)
        assertTrue(runCatching { DriverApiMapping.execution("t1", DriverExecutionResponseDto(version = " ")) }.exceptionOrNull() is RemoteException.InvalidResponse)
    }

    @Test
    fun `blocked steps keep the server's evidence keys and older backends block nothing`() {
        val execution = DriverApiMapping.execution(
            "t1",
            DriverExecutionResponseDto(
                version = "v1",
                workflow = "TripActions",
                availableActions = listOf(
                    DriverAvailableActionDto(
                        "CompleteStop", null, "s1", "c1",
                        canExecute = false,
                        blockingDocumentSlots = listOf("Interchange:s1:c1", " ", "Interchange:s1:c1", "Cmr:trip:all"),
                    ),
                    DriverAvailableActionDto("CompleteStop", null, "s1", "c2", canExecute = true, blockingDocumentSlots = emptyList()),
                    DriverAvailableActionDto("CompleteStop", null, "s2", null),
                    DriverAvailableActionDto("CompleteStop", null, "s3", null, canExecute = false),
                    DriverAvailableActionDto("Rest", "Report a break", null, null, canExecute = true, blockingDocumentSlots = listOf("Cmr:trip:all")),
                ),
                documents = listOf(
                    DriverDocumentSlotDto(slot = "Cmr:trip:all", type = "Cmr", required = true, state = "Missing"),
                    DriverDocumentSlotDto(slot = "Seal:s1:c2", type = "Seal", stopId = "s1", containerId = "c2", required = true, state = "PendingReview"),
                    DriverDocumentSlotDto(slot = "Interchange:s1:c1", type = "Interchange", stopId = "s1", containerId = "c1", required = true, state = "Rejected"),
                ),
            ),
        )
        val (blocked, open, olderBackend, withoutKeys, rest) = execution.availableActions

        assertEquals(listOf("Interchange:s1:c1", "Cmr:trip:all"), blocked.blockingDocumentSlots)
        assertTrue(blocked.isBlocked)
        assertFalse(open.isBlocked)
        assertTrue(olderBackend.canExecute)
        assertFalse(olderBackend.isBlocked)
        assertTrue(withoutKeys.isBlocked)
        // A contradictory answer counts as blocked.
        assertTrue(rest.isBlocked)
        // Checklist order; only slots blocking a start or stop/container completion.
        assertEquals(listOf("Cmr:trip:all", "Interchange:s1:c1"), execution.blockingSlots.map { it.key })
        assertTrue(blocked.isSameStep(blocked.copy(blockingDocumentSlots = emptyList(), canExecute = true, label = "x")))
        assertFalse(blocked.isSameStep(open))
    }

    @Test
    fun `missing, partial or out of range coordinates stay missing`() {
        assertEquals(GeoPoint(51.9, 4.1), DriverApiMapping.location(DriverLocationDto("s1", "Rotterdam", 51.9, 4.1, "Available"))?.coordinates)
        assertNull(DriverApiMapping.location(DriverLocationDto("s1", "Rotterdam", null, null, "Missing"))?.coordinates)
        assertNull(DriverApiMapping.location(DriverLocationDto("s1", "Rotterdam", 51.9, null, "Available"))?.coordinates)
        assertNull(DriverApiMapping.location(DriverLocationDto("s1", "Rotterdam", 51.9, 4.1, "Missing"))?.coordinates)
        assertNull(DriverApiMapping.location(DriverLocationDto("s1", "Nowhere", 91.0, 4.1, "Available"))?.coordinates)
        assertNull(DriverApiMapping.location(null))
        assertEquals("Rotterdam", DriverApiMapping.location(DriverLocationDto("s1", "Rotterdam", null, null, "Missing"))?.name)
    }

    @Test
    fun `document categories and slot states are mapped exactly, A1 is the customs type`() {
        assertEquals(DocumentType.CUSTOMS, DriverApiMapping.documentType("Customs"))
        assertNull(DriverApiMapping.documentType("A1"))
        assertEquals(DocumentType.CONTAINER_PHOTO, DriverApiMapping.documentType("Container"))
        assertEquals(DocumentType.SEAL_PHOTO, DriverApiMapping.documentType("Seal"))
        assertNull(DriverApiMapping.documentType("cmr"))
        assertEquals(DocumentSlotState.PENDING_REVIEW, DriverApiMapping.slotState("PendingReview"))
        assertEquals(DocumentSlotState.UNKNOWN, DriverApiMapping.slotState("Reviewed"))
        assertNull(DriverApiMapping.slot(DriverDocumentSlotDto(slot = null, type = "Cmr")))
        val slot = DriverApiMapping.slot(DriverDocumentSlotDto(slot = "Cmr:trip:all", type = "Cmr", required = null, state = "Missing"))!!
        assertNull(slot.required)
        assertEquals("Cmr:trip:all", slot.key)
    }

    @Test
    fun `a server language tag is read in canonical form, never derived`() {
        assertEquals("uk", DriverApiMapping.languageTag("uk"))
        assertEquals("tr", DriverApiMapping.languageTag(" TR "))
        assertEquals("uz-Latn-UZ", DriverApiMapping.languageTag("uz_latn_uz"))
        assertNull(DriverApiMapping.languageTag(null))
        assertNull(DriverApiMapping.languageTag(""))
        assertNull(DriverApiMapping.languageTag("und"))
    }

    @Test
    fun `payroll states other than published or unpublished are invalid`() {
        val month = YearMonth.of(2026, 9)
        assertTrue(runCatching { DriverApiMapping.payroll(month, DriverPayrollResponseDto(state = "Draft")) }.exceptionOrNull() is RemoteException.InvalidResponse)
        assertTrue(runCatching { DriverApiMapping.payroll(month, DriverPayrollResponseDto(state = null)) }.exceptionOrNull() is RemoteException.InvalidResponse)
    }

    @Test
    fun `messages with an unknown direction are not shown`() {
        assertNull(DriverApiMapping.message(DriverMessageDto(id = "m1", body = "Hi", direction = "System")))
        assertEquals("t1", DriverApiMapping.message(DriverMessageDto(id = "m1", tripId = "t1", body = "Hi", direction = "ToDriver"))?.tripId)
    }

    @Test
    fun `a message carries its sender's name only when the server sends one`() {
        val named = DriverMessageDto(id = "m1", body = "Hi", direction = "ToDriver", senderDisplayName = "  Ayşe Yılmaz ")
        assertEquals("Ayşe Yılmaz", DriverApiMapping.message(named)?.senderName)
        assertNull(DriverApiMapping.message(named.copy(senderDisplayName = " "))?.senderName)
        assertNull(DriverApiMapping.message(named.copy(senderDisplayName = null))?.senderName)
    }

    @Test
    fun `a TAR is mapped as text with its UTC window and terminal zone, or not at all`() {
        val complete = DriverStopTarDto(code = "001234", startUtc = "2026-10-22T08:00:00Z", endUtc = "2026-10-22T10:00:00Z", timeZone = "Europe/Amsterdam")
        val tar = DriverApiMapping.terminalAppointment(complete)
        assertEquals("001234", tar?.code)
        assertEquals(Instant.parse("2026-10-22T08:00:00Z"), tar?.startAt)
        assertEquals(Instant.parse("2026-10-22T10:00:00Z"), tar?.endAt)
        assertEquals(ZoneId.of("Europe/Amsterdam"), tar?.timeZone)

        // An incomplete record is no TAR: nothing is invented for the missing part.
        assertNull(DriverApiMapping.terminalAppointment(complete.copy(code = " ")))
        assertNull(DriverApiMapping.terminalAppointment(complete.copy(startUtc = null)))
        assertNull(DriverApiMapping.terminalAppointment(complete.copy(endUtc = "soon")))
        assertNull(DriverApiMapping.terminalAppointment(complete.copy(timeZone = "Mars/Olympus")))
        assertNull(DriverApiMapping.terminalAppointment(complete.copy(timeZone = null)))

        val stop = DriverApiMapping.stop(DriverStopResponseDto(id = "s1", tar = complete))
        assertEquals("001234", stop.tar?.code)
        assertNull(DriverApiMapping.stop(DriverStopResponseDto(id = "s1")).tar)
    }

    @Test
    fun `stop enums and profile without a linked driver`() {
        assertEquals(StopActivity.EMPTY_RETURN, DriverApiMapping.stopActivity("EmptyReturn"))
        assertEquals(StopActivity.OTHER, DriverApiMapping.stopActivity("Customs"))
        assertEquals(StopStatus.EN_ROUTE, DriverApiMapping.stopStatus("EnRoute"))
        assertEquals(StopStatus.UNKNOWN, DriverApiMapping.stopStatus(null))
        assertNull(AccountMapping.profile(DriverProfileResponseDto(userId = "user-1", driverId = null, displayName = "No Driver")))
    }

    @Test
    fun `heard trailers keep the server's order and only what the driver can confirm`() {
        val dto = DriverTrailerStateDto(
            tripId = "t1",
            version = "v1",
            canConfirm = true,
            trailers = listOf(
                DriverTrailerOptionDto("tr1", "WGM 45T2", "DYNA-120"),
                DriverTrailerOptionDto("tr2", "WGM 88X1"),
                DriverTrailerOptionDto("tr3", " "),
            ),
            heardTrailers = listOf(
                DriverHeardTrailerDto("tr2", "veryClose", -58, "2027-01-01T09:00:12Z"),
                // Not in the list (no registration, unknown id, no id): nothing to confirm.
                DriverHeardTrailerDto("tr3", "close", -70),
                DriverHeardTrailerDto("tr9", "close", -71),
                DriverHeardTrailerDto(null, "close", -72),
                // A word a newer server may send is shown without a signal, not dropped.
                DriverHeardTrailerDto("tr1", "onTheMoon", -99),
                DriverHeardTrailerDto("tr2", "far", -90),
            ),
        )

        val state = DriverApiMapping.trailerState("t1", dto)

        assertEquals(listOf("tr2", "tr1"), state.heard.map { it.option.id })
        assertEquals(listOf(TrailerSignal.VERY_CLOSE, null), state.heard.map { it.signal })
        assertEquals("WGM 88X1", state.heard.first().option.registrationNumber)
        // An older server sends no such field.
        assertTrue(DriverApiMapping.trailerState("t1", dto.copy(heardTrailers = null)).heard.isEmpty())
        assertEquals(TrailerSignal.CLOSE, DriverApiMapping.heardTrailers(listOf(DriverHeardTrailerDto("tr1", "close")), state.trailers).single().signal)
        assertEquals(TrailerSignal.FAR, DriverApiMapping.heardTrailers(listOf(DriverHeardTrailerDto("tr1", "far")), state.trailers).single().signal)
    }
}
