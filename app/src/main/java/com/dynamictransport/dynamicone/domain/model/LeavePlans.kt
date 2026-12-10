package com.dynamictransport.dynamicone.domain.model

import java.time.Instant
import java.time.LocalDate

/** Why the employee wants the leave (docs/29 §3.2). Only dates and a reason are asked: no leave type, no quota. */
enum class LeavePlanReason(val wireName: String) {
    HOLIDAY("holiday"),
    FAMILY_VISIT("familyVisit"),
    CELEBRATION("celebration"),
    HEALTH("health"),
    OFFICIAL_MATTER("officialMatter"),

    /** Needs a short text (2–200 characters). */
    OTHER("other"),
    ;

    companion object {
        fun fromWire(value: String?): LeavePlanReason? = entries.firstOrNull { it.wireName == value }
    }
}

/** docs/29 §4. [UNKNOWN] is a state this app version does not know: shown neutrally, never acted on. */
enum class LeavePlanState(val wireName: String) {
    PENDING("Pending"),
    CHANGES_REQUESTED("ChangesRequested"),
    APPROVED("Approved"),
    REJECTED("Rejected"),
    WITHDRAWN("Withdrawn"),

    /** Replaced by an approved change: no longer the plan. */
    SUPERSEDED("Superseded"),
    UNKNOWN(""),
    ;

    companion object {
        fun fromWire(value: String?): LeavePlanState = entries.firstOrNull { it.wireName == value && it != UNKNOWN } ?: UNKNOWN
    }
}

/** One requested leave range, decided on its own. */
data class LeavePlan(
    val id: String,
    val startDate: LocalDate,
    val endDate: LocalDate,
    val calendarDays: Int,
    val reason: LeavePlanReason?,
    val reasonText: String?,
    val state: LeavePlanState,
    val submittedAt: Instant?,
    val decidedAt: Instant?,
    val decidedByName: String?,
    /** The approver's note for a change request or a rejection. */
    val decisionNote: String?,
    val suggestedStartDate: LocalDate?,
    val suggestedEndDate: LocalDate?,
    /** Set on a change of an approved leave: the approved request it replaces once approved. */
    val replacesRequestId: String?,
    /** An approved request with a change waiting for a decision. */
    val pendingChangeRequestId: String?,
    val canResubmit: Boolean,
    val canWithdraw: Boolean,
    val canRequestChange: Boolean,
)

/** The planning period HR opened (`period`); null when none is open. */
data class LeavePlanPeriod(
    val year: Int,
    val deadline: LocalDate,
    val isOpen: Boolean,
    val hasRequests: Boolean,
)

data class LeavePlanOverview(
    val period: LeavePlanPeriod?,
    val items: List<LeavePlan>,
    val readAt: Instant,
)

/** What the employee entered: the dates and the reason. */
data class LeavePlanDraft(
    val startDate: LocalDate,
    val endDate: LocalDate,
    val reason: LeavePlanReason,
    val reasonText: String?,
    val replacesRequestId: String? = null,
)

enum class LeavePlanCommandKind { SUBMIT, RESUBMIT, WITHDRAW }

enum class LeavePlanCommandState {
    /** Stored on the phone, waiting to be sent (no connection, server busy, session ended). */
    PENDING,

    /** Being sent right now; after an interrupted send it goes again with the same command id. */
    SENDING,

    /** The server refused it for good; the employee sees why and may enter it again. */
    FAILED,
}

/** Why the server refused a command for good. */
enum class LeavePlanFailure {
    /** Another request of the employee already covers some of these days. */
    OVERLAP,

    /** The request changed meanwhile (decided, withdrawn, a change already waiting). */
    STATE_CONFLICT,
    INVALID,
    NOT_FOUND,
    ACCESS_REQUIRED,
    REJECTED,
}

/** A command written on the phone before it is sent (CLAUDE.md §4): shown as "waiting to be sent" until confirmed. */
data class LocalLeavePlanCommand(
    val commandId: String,
    val kind: LeavePlanCommandKind,
    /** The request a resubmit or withdrawal is for. */
    val requestId: String?,
    val draft: LeavePlanDraft?,
    val state: LeavePlanCommandState,
    val failure: LeavePlanFailure?,
    val createdAt: Instant,
)

sealed interface LeavePlanSendResult {
    /** The server confirmed it. */
    data class Sent(val plan: LeavePlan) : LeavePlanSendResult

    /** Kept on the phone; sent automatically once the server can be reached. */
    data object Saved : LeavePlanSendResult

    data class Failed(val failure: LeavePlanFailure) : LeavePlanSendResult

    data object NotLoggedIn : LeavePlanSendResult
}

/** Rules the app checks before anything is stored, mirroring docs/29 §3.3; the server stays the judge. */
object LeavePlanRules {
    const val MAX_CALENDAR_DAYS = 90
    const val MIN_REASON_TEXT = 2
    const val MAX_REASON_TEXT = 200
    const val MAX_YEARS_AHEAD = 2L

    fun calendarDays(start: LocalDate, end: LocalDate): Int = (end.toEpochDay() - start.toEpochDay() + 1).toInt()

    fun validate(draft: LeavePlanDraft, today: LocalDate): LeavePlanDraftError? = when {
        draft.startDate < today -> LeavePlanDraftError.IN_PAST
        draft.endDate < draft.startDate -> LeavePlanDraftError.END_BEFORE_START
        draft.startDate > today.plusYears(MAX_YEARS_AHEAD) -> LeavePlanDraftError.TOO_FAR
        calendarDays(draft.startDate, draft.endDate) > MAX_CALENDAR_DAYS -> LeavePlanDraftError.TOO_LONG
        draft.reason == LeavePlanReason.OTHER && (draft.reasonText?.trim()?.length ?: 0) !in MIN_REASON_TEXT..MAX_REASON_TEXT ->
            LeavePlanDraftError.REASON_TEXT
        else -> null
    }

    /** Two ranges share at least one day (both ends inclusive). */
    fun overlaps(aStart: LocalDate, aEnd: LocalDate, bStart: LocalDate, bEnd: LocalDate): Boolean = aStart <= bEnd && bStart <= aEnd

    /** The requests that still hold their days: waiting, sent back or approved. */
    fun holdsDays(state: LeavePlanState): Boolean =
        state == LeavePlanState.PENDING || state == LeavePlanState.CHANGES_REQUESTED || state == LeavePlanState.APPROVED
}

enum class LeavePlanDraftError { IN_PAST, END_BEFORE_START, TOO_FAR, TOO_LONG, REASON_TEXT, OVERLAP }
