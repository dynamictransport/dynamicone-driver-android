package com.dynamictransport.dynamicone.feature.leaveplans

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.core.design.component.StatusBadge
import com.dynamictransport.dynamicone.core.design.component.StatusTone
import com.dynamictransport.dynamicone.domain.model.LeavePlanDraftError
import com.dynamictransport.dynamicone.domain.model.LeavePlanFailure
import com.dynamictransport.dynamicone.domain.model.LeavePlanReason
import com.dynamictransport.dynamicone.domain.model.LeavePlanState
import com.dynamictransport.dynamicone.feature.common.DriverFormats
import com.dynamictransport.dynamicone.feature.common.currentLocale
import java.time.LocalDate
import java.time.ZoneId

/** Plans are dated in Poland's calendar, like the server (docs/31 §3.3). */
val LEAVE_PLAN_ZONE: ZoneId = ZoneId.of("Europe/Warsaw")

@StringRes
fun LeavePlanReason.labelRes(): Int = when (this) {
    LeavePlanReason.HOLIDAY -> R.string.leave_reason_holiday
    LeavePlanReason.FAMILY_VISIT -> R.string.leave_reason_family_visit
    LeavePlanReason.CELEBRATION -> R.string.leave_reason_celebration
    LeavePlanReason.HEALTH -> R.string.leave_reason_health
    LeavePlanReason.OFFICIAL_MATTER -> R.string.leave_reason_official_matter
    LeavePlanReason.OTHER -> R.string.leave_reason_other
}

@Composable
fun reasonText(reason: LeavePlanReason?, text: String?): String = when {
    reason == null -> stringResource(R.string.leave_reason_other)
    reason == LeavePlanReason.OTHER && !text.isNullOrBlank() -> text
    else -> stringResource(reason.labelRes())
}

private data class StateLook(@param:StringRes val label: Int, val icon: ImageVector, val tone: StatusTone)

private fun LeavePlanState.look(): StateLook = when (this) {
    LeavePlanState.PENDING -> StateLook(R.string.leave_state_pending, Icons.Filled.HourglassTop, StatusTone.Warning)
    LeavePlanState.CHANGES_REQUESTED -> StateLook(R.string.leave_state_changes_requested, Icons.Filled.Edit, StatusTone.Info)
    LeavePlanState.APPROVED -> StateLook(R.string.leave_state_approved, Icons.Filled.CheckCircle, StatusTone.Positive)
    LeavePlanState.REJECTED -> StateLook(R.string.leave_state_rejected, Icons.Filled.Block, StatusTone.Danger)
    LeavePlanState.WITHDRAWN -> StateLook(R.string.leave_state_withdrawn, Icons.AutoMirrored.Filled.Undo, StatusTone.Neutral)
    LeavePlanState.SUPERSEDED -> StateLook(R.string.leave_state_superseded, Icons.Filled.SwapHoriz, StatusTone.Neutral)
    LeavePlanState.UNKNOWN -> StateLook(R.string.leave_state_unknown, Icons.AutoMirrored.Filled.HelpOutline, StatusTone.Neutral)
}

/** Status is icon + text + colour (CLAUDE.md §7). */
@Composable
fun LeavePlanStateBadge(state: LeavePlanState, modifier: Modifier = Modifier) {
    val look = state.look()
    StatusBadge(text = stringResource(look.label), icon = look.icon, tone = look.tone, modifier = modifier)
}

@Composable
fun LeavePlanWaitingBadge(failed: Boolean, modifier: Modifier = Modifier) {
    if (failed) {
        StatusBadge(stringResource(R.string.leave_local_failed), Icons.Filled.ErrorOutline, StatusTone.Danger, modifier)
    } else {
        StatusBadge(stringResource(R.string.leave_local_waiting), Icons.Filled.CloudUpload, StatusTone.Warning, modifier)
    }
}

@Composable
fun dateRange(start: LocalDate, end: LocalDate): String {
    val locale = currentLocale()
    return "${DriverFormats.date(start, locale)} – ${DriverFormats.date(end, locale)}"
}

@StringRes
fun LeavePlanFailure.messageRes(): Int = when (this) {
    LeavePlanFailure.OVERLAP -> R.string.leave_error_overlap
    LeavePlanFailure.STATE_CONFLICT -> R.string.leave_error_state_conflict
    LeavePlanFailure.INVALID -> R.string.leave_error_invalid
    LeavePlanFailure.NOT_FOUND -> R.string.leave_error_not_found
    LeavePlanFailure.ACCESS_REQUIRED -> R.string.leave_access_removed
    LeavePlanFailure.REJECTED -> R.string.leave_error_invalid
}

@StringRes
fun LeavePlanDraftError.messageRes(): Int = when (this) {
    LeavePlanDraftError.IN_PAST -> R.string.leave_error_past
    LeavePlanDraftError.END_BEFORE_START -> R.string.leave_error_invalid
    LeavePlanDraftError.TOO_FAR -> R.string.leave_error_too_far
    LeavePlanDraftError.TOO_LONG -> R.string.leave_error_too_long
    LeavePlanDraftError.REASON_TEXT -> R.string.leave_error_reason_text
    LeavePlanDraftError.OVERLAP -> R.string.leave_error_overlap
}
