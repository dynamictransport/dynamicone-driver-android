package com.dynamictransport.dynamicone.feature.leaveplans

import com.dynamictransport.dynamicone.domain.model.LeavePlan
import com.dynamictransport.dynamicone.domain.model.LeavePlanDraft
import com.dynamictransport.dynamicone.domain.model.LeavePlanDraftError
import com.dynamictransport.dynamicone.domain.model.LeavePlanOverview
import com.dynamictransport.dynamicone.domain.model.LeavePlanPeriod
import com.dynamictransport.dynamicone.domain.model.LeavePlanReason
import com.dynamictransport.dynamicone.domain.model.LeavePlanSendResult
import com.dynamictransport.dynamicone.domain.model.LeavePlanState
import com.dynamictransport.dynamicone.domain.model.LocalLeavePlanCommand
import com.dynamictransport.dynamicone.domain.model.RefreshResult
import com.dynamictransport.dynamicone.domain.repository.LeavePlanRepository
import com.dynamictransport.dynamicone.testing.MainDispatcherRule
import com.dynamictransport.dynamicone.testing.MutableClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class LeavePlanViewModelsTest {

    @get:Rule
    val main = MainDispatcherRule()

    // 2026-12-10 in Poland.
    private val clock = MutableClock(Instant.parse("2026-12-10T09:00:00Z"))

    private fun plan(
        id: String,
        start: LocalDate,
        end: LocalDate,
        state: LeavePlanState = LeavePlanState.PENDING,
        suggestedStart: LocalDate? = null,
        suggestedEnd: LocalDate? = null,
    ) = LeavePlan(
        id = id, startDate = start, endDate = end, calendarDays = (end.toEpochDay() - start.toEpochDay() + 1).toInt(),
        reason = LeavePlanReason.FAMILY_VISIT, reasonText = null, state = state, submittedAt = null, decidedAt = null,
        decidedByName = null, decisionNote = null, suggestedStartDate = suggestedStart, suggestedEndDate = suggestedEnd,
        replacesRequestId = null, pendingChangeRequestId = null,
        canResubmit = state == LeavePlanState.CHANGES_REQUESTED, canWithdraw = state == LeavePlanState.PENDING,
        canRequestChange = state == LeavePlanState.APPROVED,
    )

    private class FakeLeavePlanRepository(items: List<LeavePlan>, period: LeavePlanPeriod? = null) : LeavePlanRepository {
        val overview = MutableStateFlow<LeavePlanOverview?>(LeavePlanOverview(period, items, Instant.EPOCH))
        val submitted = mutableListOf<LeavePlanDraft>()
        val resubmitted = mutableListOf<Pair<String, LeavePlanDraft>>()
        var gate: CompletableDeferred<Unit>? = null
        var result: LeavePlanSendResult = LeavePlanSendResult.Saved

        override fun observeOverview(): Flow<LeavePlanOverview?> = overview
        override fun observeLocalCommands(): Flow<List<LocalLeavePlanCommand>> = flowOf(emptyList())
        override suspend fun refresh(): RefreshResult = RefreshResult.SUCCESS
        override suspend fun submit(draft: LeavePlanDraft): LeavePlanSendResult {
            submitted += draft
            gate?.await()
            return result
        }
        override suspend fun resubmit(requestId: String, draft: LeavePlanDraft): LeavePlanSendResult {
            resubmitted += requestId to draft
            return result
        }
        override suspend fun withdraw(requestId: String): LeavePlanSendResult = result
        override suspend fun dismissFailed(commandId: String) = Unit
        override suspend fun sendPending(): Boolean = true
    }

    @Test
    fun `new range checks the past, the 90 day limit and the days other requests hold`() = runTest {
        val repository = FakeLeavePlanRepository(listOf(plan("lp-1", LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 20))))
        val vm = LeavePlanEditorViewModel(LeavePlanEditMode.NEW, null, repository, clock)
        assertTrue(vm.uiState.value.loaded)

        vm.onDatesChanged(LocalDate.of(2026, 12, 9), LocalDate.of(2026, 12, 12))
        vm.onContinue()
        assertEquals(LeavePlanDraftError.IN_PAST, vm.uiState.value.error)

        vm.onDatesChanged(LocalDate.of(2027, 6, 1), LocalDate.of(2027, 9, 1))
        vm.onContinue()
        assertEquals(LeavePlanDraftError.TOO_LONG, vm.uiState.value.error)

        vm.onDatesChanged(LocalDate.of(2027, 3, 18), LocalDate.of(2027, 3, 25))
        vm.onContinue()
        assertEquals(LeavePlanDraftError.OVERLAP, vm.uiState.value.error)

        vm.onDatesChanged(LocalDate.of(2027, 8, 1), LocalDate.of(2027, 9, 15))
        vm.onContinue()
        assertNull(vm.uiState.value.error)
        assertEquals(LeavePlanEditorStep.REASON, vm.uiState.value.step)
        assertEquals(46, vm.uiState.value.days)
    }

    @Test
    fun `the reason is required and Other needs a short text`() = runTest {
        val repository = FakeLeavePlanRepository(emptyList())
        val vm = LeavePlanEditorViewModel(LeavePlanEditMode.NEW, null, repository, clock)
        vm.onDatesChanged(LocalDate.of(2027, 8, 1), LocalDate.of(2027, 8, 15))
        vm.onContinue()
        assertFalse(vm.uiState.value.canSend)

        vm.onReasonSelected(LeavePlanReason.OTHER)
        vm.onReasonTextChanged(" x ")
        vm.onSend()
        assertEquals(LeavePlanDraftError.REASON_TEXT, vm.uiState.value.error)
        assertTrue(repository.submitted.isEmpty())

        vm.onReasonTextChanged("Ev taşıma")
        vm.onSend()
        assertEquals("Ev taşıma", repository.submitted.single().reasonText)
        assertTrue(vm.uiState.value.done)
    }

    @Test
    fun `a double tap on send stores one request`() = runTest {
        val repository = FakeLeavePlanRepository(emptyList()).apply { gate = CompletableDeferred() }
        val vm = LeavePlanEditorViewModel(LeavePlanEditMode.NEW, null, repository, clock)
        vm.onDatesChanged(LocalDate.of(2027, 8, 1), LocalDate.of(2027, 8, 15))
        vm.onContinue()
        vm.onReasonSelected(LeavePlanReason.HOLIDAY)

        vm.onSend()
        vm.onSend()
        repository.gate!!.complete(Unit)

        assertEquals(1, repository.submitted.size)
        assertNull(repository.submitted.single().reasonText)
        assertTrue(vm.uiState.value.done)
    }

    @Test
    fun `answering a change request opens on the suggested dates and ignores its own days`() = runTest {
        val sentBack = plan(
            "lp-2", LocalDate.of(2027, 8, 1), LocalDate.of(2027, 9, 15), LeavePlanState.CHANGES_REQUESTED,
            suggestedStart = LocalDate.of(2027, 8, 10), suggestedEnd = LocalDate.of(2027, 9, 15),
        )
        val repository = FakeLeavePlanRepository(listOf(sentBack))
        val vm = LeavePlanEditorViewModel(LeavePlanEditMode.RESUBMIT, "lp-2", repository, clock)

        assertEquals(LocalDate.of(2027, 8, 10), vm.uiState.value.start)
        assertEquals(LeavePlanReason.FAMILY_VISIT, vm.uiState.value.reason)
        vm.onContinue()
        assertNull(vm.uiState.value.error)
        vm.onSend()
        assertEquals("lp-2", repository.resubmitted.single().first)
        assertTrue(repository.submitted.isEmpty())
    }

    @Test
    fun `changing an approved leave submits a new request that names the approved one`() = runTest {
        val approved = plan("lp-1", LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 20), LeavePlanState.APPROVED)
        val repository = FakeLeavePlanRepository(listOf(approved))
        val vm = LeavePlanEditorViewModel(LeavePlanEditMode.CHANGE, "lp-1", repository, clock)

        // The new dates may cover the approved range itself: it is replaced only once the change is approved.
        vm.onDatesChanged(LocalDate.of(2027, 3, 5), LocalDate.of(2027, 3, 25))
        vm.onContinue()
        assertNull(vm.uiState.value.error)
        vm.onSend()
        assertEquals("lp-1", repository.submitted.single().replacesRequestId)
    }

    @Test
    fun `accepting the suggestion resubmits the suggested dates in one tap`() = runTest {
        val sentBack = plan(
            "lp-2", LocalDate.of(2027, 8, 1), LocalDate.of(2027, 9, 15), LeavePlanState.CHANGES_REQUESTED,
            suggestedStart = LocalDate.of(2027, 8, 10), suggestedEnd = LocalDate.of(2027, 9, 20),
        )
        val repository = FakeLeavePlanRepository(listOf(sentBack))
        val vm = LeavePlansViewModel(repository, clock)
        vm.uiState.first { it.loaded }
        assertTrue(vm.uiState.value.hasChangesRequested)

        vm.onAcceptSuggestion(sentBack)

        val (id, draft) = repository.resubmitted.single()
        assertEquals("lp-2", id)
        assertEquals(LocalDate.of(2027, 8, 10), draft.startDate)
        assertEquals(LocalDate.of(2027, 9, 20), draft.endDate)
    }

    @Test
    fun `the home card asks for changes first, then for dates while the period is open`() {
        val open = LeavePlanPeriod(2027, LocalDate.of(2027, 1, 31), isOpen = true, hasRequests = false)
        assertEquals(LeavePlanNotice.EnterDates(2027, LocalDate.of(2027, 1, 31)), LeavePlanNotices.of(LeavePlanOverview(open, emptyList(), Instant.EPOCH)))
        val sentBack = plan("lp-2", LocalDate.of(2027, 8, 1), LocalDate.of(2027, 9, 15), LeavePlanState.CHANGES_REQUESTED)
        assertEquals(
            LeavePlanNotice.ChangesRequested(1),
            LeavePlanNotices.of(LeavePlanOverview(open.copy(hasRequests = true), listOf(sentBack), Instant.EPOCH)),
        )
        assertNull(LeavePlanNotices.of(LeavePlanOverview(open.copy(hasRequests = true), emptyList(), Instant.EPOCH)))
        assertNull(LeavePlanNotices.of(LeavePlanOverview(open.copy(isOpen = false), emptyList(), Instant.EPOCH)))
        assertNull(LeavePlanNotices.of(null))
    }
}
