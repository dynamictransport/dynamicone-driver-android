package com.dynamictransport.dynamicone.data.real

import com.dynamictransport.dynamicone.core.network.DriverErrorCodes
import com.dynamictransport.dynamicone.core.network.LeavePlanDto
import com.dynamictransport.dynamicone.core.network.LeavePlanErrorCodes
import com.dynamictransport.dynamicone.core.network.LeavePlanListDto
import com.dynamictransport.dynamicone.core.network.RemoteException
import com.dynamictransport.dynamicone.domain.model.LeavePlan
import com.dynamictransport.dynamicone.domain.model.LeavePlanFailure
import com.dynamictransport.dynamicone.domain.model.LeavePlanOverview
import com.dynamictransport.dynamicone.domain.model.LeavePlanPeriod
import com.dynamictransport.dynamicone.domain.model.LeavePlanReason
import com.dynamictransport.dynamicone.domain.model.LeavePlanRules
import com.dynamictransport.dynamicone.domain.model.LeavePlanState
import java.time.Instant
import java.time.LocalDate

/** What a failed leave plan command means for the copy on the phone. */
sealed interface LeavePlanOutcome {
    /** The outcome is unknown or the server is busy: the same command id goes again later. */
    data class Retry(val delaySeconds: Long = 0L) : LeavePlanOutcome

    /** Final: the server will not take it; [reread] when the real state must be read again. */
    data class Rejected(val failure: LeavePlanFailure, val reread: Boolean = false) : LeavePlanOutcome
}

object LeavePlanMapping {

    /** A request without an id or dates is unusable and skipped; unknown reasons or states are kept neutrally. */
    fun plan(dto: LeavePlanDto): LeavePlan? {
        val id = dto.id?.takeIf { it.isNotBlank() } ?: return null
        val start = date(dto.startDate) ?: return null
        val end = date(dto.endDate) ?: return null
        return LeavePlan(
            id = id,
            startDate = start,
            endDate = end,
            calendarDays = dto.calendarDays ?: LeavePlanRules.calendarDays(start, end),
            reason = LeavePlanReason.fromWire(dto.reasonCode),
            reasonText = dto.reasonText?.takeIf { it.isNotBlank() },
            state = LeavePlanState.fromWire(dto.state),
            submittedAt = instant(dto.submittedAtUtc),
            decidedAt = instant(dto.decidedAtUtc),
            decidedByName = dto.decidedByName?.takeIf { it.isNotBlank() },
            decisionNote = dto.decisionNote?.takeIf { it.isNotBlank() },
            suggestedStartDate = date(dto.suggestedStartDate),
            suggestedEndDate = date(dto.suggestedEndDate),
            replacesRequestId = dto.replacesRequestId?.takeIf { it.isNotBlank() },
            pendingChangeRequestId = dto.pendingChangeRequestId?.takeIf { it.isNotBlank() },
            canResubmit = dto.canResubmit == true,
            canWithdraw = dto.canWithdraw == true,
            canRequestChange = dto.canRequestChange == true,
        )
    }

    fun overview(dto: LeavePlanListDto, readAt: Instant): LeavePlanOverview = LeavePlanOverview(
        period = dto.period?.let { period ->
            val year = period.year ?: return@let null
            val deadline = date(period.deadline) ?: return@let null
            LeavePlanPeriod(year, deadline, period.isOpen == true, period.hasRequests == true)
        },
        items = dto.items.orEmpty().mapNotNull(::plan).sortedWith(compareBy<LeavePlan> { it.startDate }.thenBy { it.id }),
        readAt = readAt,
    )

    fun outcome(e: RemoteException): LeavePlanOutcome = when (e) {
        is RemoteException.Validation -> LeavePlanOutcome.Rejected(LeavePlanFailure.INVALID)
        is RemoteException.Conflict -> when (e.problem?.code) {
            LeavePlanErrorCodes.OVERLAP -> LeavePlanOutcome.Rejected(LeavePlanFailure.OVERLAP, reread = true)
            // `leave_plan_state_conflict`, `command_conflict` and anything else: the real state is read again.
            else -> LeavePlanOutcome.Rejected(LeavePlanFailure.STATE_CONFLICT, reread = true)
        }
        // A 404 without the contract's code is a server without these endpoints: keep the command and try later.
        is RemoteException.NotFound -> if (e.problem?.code == LeavePlanErrorCodes.NOT_FOUND) {
            LeavePlanOutcome.Rejected(LeavePlanFailure.NOT_FOUND, reread = true)
        } else {
            LeavePlanOutcome.Retry()
        }
        // A password change comes first and is not a lost permission.
        is RemoteException.Forbidden -> if (e.problem?.code == DriverErrorCodes.PASSWORD_CHANGE_REQUIRED) {
            LeavePlanOutcome.Retry()
        } else {
            LeavePlanOutcome.Rejected(LeavePlanFailure.ACCESS_REQUIRED)
        }
        is RemoteException.RateLimited -> LeavePlanOutcome.Retry(delaySeconds = e.retryAfterSeconds ?: 0L)
        is RemoteException.Rejected, is RemoteException.PayloadTooLarge -> LeavePlanOutcome.Rejected(LeavePlanFailure.REJECTED)
        // Offline, 5xx, unreadable response, 401 (session): the outcome is unknown, the same command id goes again.
        else -> LeavePlanOutcome.Retry()
    }

    private fun date(value: String?): LocalDate? = value?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }

    private fun instant(value: String?): Instant? = value?.let { text ->
        runCatching { Instant.parse(text) }.getOrNull()
            // The server writes UTC without a zone designator in some answers.
            ?: runCatching { Instant.parse(text + "Z") }.getOrNull()
    }
}
