package com.dynamictransport.dynamicone.core.network

import kotlinx.serialization.Serializable

/** Leave planning wire model (docs/29_LEAVE_PLANNING.md §3). Fields are read tolerantly: unknown values are skipped. */
@Serializable
data class LeavePlanDto(
    val id: String? = null,
    val startDate: String? = null,
    val endDate: String? = null,
    val calendarDays: Int? = null,
    val reasonCode: String? = null,
    val reasonText: String? = null,
    val state: String? = null,
    val submittedAtUtc: String? = null,
    val decidedAtUtc: String? = null,
    val decidedByName: String? = null,
    val decisionNote: String? = null,
    val suggestedStartDate: String? = null,
    val suggestedEndDate: String? = null,
    val replacesRequestId: String? = null,
    val pendingChangeRequestId: String? = null,
    val canResubmit: Boolean? = null,
    val canWithdraw: Boolean? = null,
    val canRequestChange: Boolean? = null,
) {
    // The reason text and the approver's note are personal: keep them out of logs.
    override fun toString(): String = "LeavePlanDto(id=$id, state=$state)"
}

@Serializable
data class LeavePlanPeriodDto(
    val year: Int? = null,
    val deadline: String? = null,
    val isOpen: Boolean? = null,
    val hasRequests: Boolean? = null,
)

@Serializable
data class LeavePlanListDto(
    val period: LeavePlanPeriodDto? = null,
    val items: List<LeavePlanDto>? = null,
)

/** `POST /me/leave-plans` and `/{id}/resubmit`; resubmit ignores [replacesRequestId]. */
@Serializable
data class LeavePlanRequestDto(
    val commandId: String,
    val startDate: String,
    val endDate: String,
    val reasonCode: String,
    val reasonText: String? = null,
    val replacesRequestId: String? = null,
) {
    override fun toString(): String = "LeavePlanRequestDto(commandId=$commandId)"
}

@Serializable
data class LeavePlanCommandDto(val commandId: String)

object LeavePlanErrorCodes {
    const val INVALID = "invalid_leave_plan"
    const val ACCESS_REQUIRED = "leave_plans_access_required"
    const val NOT_FOUND = "leave_plan_not_found"
    const val OVERLAP = "leave_plan_overlap"
    const val STATE_CONFLICT = "leave_plan_state_conflict"
}
