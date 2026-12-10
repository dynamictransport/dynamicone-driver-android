package com.dynamictransport.dynamicone.feature.leaveplans

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.core.design.component.DriverTopBar
import com.dynamictransport.dynamicone.core.design.component.PrimaryActionButton
import com.dynamictransport.dynamicone.core.design.component.StatusBanner
import com.dynamictransport.dynamicone.core.design.component.StatusTone
import com.dynamictransport.dynamicone.core.design.layout.readableWidth
import com.dynamictransport.dynamicone.core.design.theme.Dimens
import com.dynamictransport.dynamicone.core.design.theme.DriverTheme
import com.dynamictransport.dynamicone.domain.model.LeavePlan
import com.dynamictransport.dynamicone.domain.model.LeavePlanDraft
import com.dynamictransport.dynamicone.domain.model.LeavePlanDraftError
import com.dynamictransport.dynamicone.domain.model.LeavePlanReason
import com.dynamictransport.dynamicone.domain.model.LeavePlanRules
import com.dynamictransport.dynamicone.domain.model.LeavePlanSendResult
import com.dynamictransport.dynamicone.domain.repository.LeavePlanRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

enum class LeavePlanEditorStep { DATES, REASON }

data class LeavePlanEditorUiState(
    val mode: LeavePlanEditMode = LeavePlanEditMode.NEW,
    val step: LeavePlanEditorStep = LeavePlanEditorStep.DATES,
    val today: LocalDate = LocalDate.MIN,
    /** The phone's copy of the requests was read: the calendar opens on the right dates. */
    val loaded: Boolean = false,
    /** The request being answered or changed, as the server last sent it. */
    val original: LeavePlan? = null,
    val start: LocalDate? = null,
    val end: LocalDate? = null,
    val reason: LeavePlanReason? = null,
    val reasonText: String = "",
    val sending: Boolean = false,
    val error: LeavePlanDraftError? = null,
    @param:StringRes val sendError: Int? = null,
    /** Sent or stored for sending: the screen closes. */
    val done: Boolean = false,
) {
    val days: Int? get() = if (start != null && end != null && end >= start) LeavePlanRules.calendarDays(start, end) else null
    val canContinue: Boolean get() = start != null && end != null
    val canSend: Boolean get() = canContinue && reason != null && !sending
}

/**
 * Enters one leave range: the dates first (one screen, a range calendar), then the reason from presets, "Other" with a
 * short text (CLAUDE.md §7). No leave type and no quota are shown (docs/29 §2).
 */
@HiltViewModel(assistedFactory = LeavePlanEditorViewModel.Factory::class)
class LeavePlanEditorViewModel @AssistedInject constructor(
    @Assisted private val mode: LeavePlanEditMode,
    @Assisted private val requestId: String?,
    private val repository: LeavePlanRepository,
    clock: Clock,
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(mode: LeavePlanEditMode, requestId: String?): LeavePlanEditorViewModel
    }

    private val today = LocalDate.now(clock.withZone(LEAVE_PLAN_ZONE))
    private val state = MutableStateFlow(LeavePlanEditorUiState(mode = mode, today = today))
    val uiState: StateFlow<LeavePlanEditorUiState> = state.asStateFlow()

    private var others: List<LeavePlan> = emptyList()

    init {
        viewModelScope.launch {
            val items = repository.observeOverview().first()?.items.orEmpty()
            val original = requestId?.let { id -> items.firstOrNull { it.id == id } }
            // The days other requests still hold; the request itself and the approved one being changed do not count.
            others = items.filter { LeavePlanRules.holdsDays(it.state) && it.id != requestId && it.id != original?.replacesRequestId }
            if (original == null) {
                state.update { it.copy(loaded = true) }
            } else {
                val start = original.suggestedStartDate.takeIf { mode == LeavePlanEditMode.RESUBMIT } ?: original.startDate
                val end = original.suggestedEndDate.takeIf { mode == LeavePlanEditMode.RESUBMIT } ?: original.endDate
                state.update {
                    it.copy(
                        loaded = true,
                        original = original,
                        // Past days cannot be chosen again: the calendar starts empty then.
                        start = start.takeIf { day -> day >= today },
                        end = end.takeIf { start >= today },
                        reason = original.reason,
                        reasonText = original.reasonText.orEmpty(),
                    )
                }
            }
        }
    }

    fun onDatesChanged(start: LocalDate?, end: LocalDate?) = state.update { it.copy(start = start, end = end, error = null, sendError = null) }

    fun onContinue() {
        val current = state.value
        val start = current.start ?: return
        val end = current.end ?: return
        val error = LeavePlanRules.validate(LeavePlanDraft(start, end, LeavePlanReason.HOLIDAY, null), today)
            ?: LeavePlanDraftError.OVERLAP.takeIf { others.any { LeavePlanRules.overlaps(start, end, it.startDate, it.endDate) } }
        state.update { if (error != null) it.copy(error = error) else it.copy(step = LeavePlanEditorStep.REASON, error = null) }
    }

    /** Back from the reason step goes to the dates; true when the step changed (the screen stays). */
    fun onBack(): Boolean {
        if (state.value.step == LeavePlanEditorStep.REASON && !state.value.sending) {
            state.update { it.copy(step = LeavePlanEditorStep.DATES, error = null, sendError = null) }
            return true
        }
        return false
    }

    fun onReasonSelected(reason: LeavePlanReason) = state.update { it.copy(reason = reason, error = null, sendError = null) }

    fun onReasonTextChanged(text: String) =
        state.update { it.copy(reasonText = text.take(LeavePlanRules.MAX_REASON_TEXT), error = null, sendError = null) }

    fun onSend() {
        val current = state.value
        if (current.sending) return
        val start = current.start ?: return
        val end = current.end ?: return
        val reason = current.reason ?: return
        val draft = LeavePlanDraft(
            startDate = start,
            endDate = end,
            reason = reason,
            reasonText = current.reasonText.trim().takeIf { reason == LeavePlanReason.OTHER },
            replacesRequestId = requestId.takeIf { mode == LeavePlanEditMode.CHANGE },
        )
        LeavePlanRules.validate(draft, today)?.let { error ->
            state.update { it.copy(error = error) }
            return
        }
        state.update { it.copy(sending = true, sendError = null) }
        viewModelScope.launch {
            val result = when (mode) {
                LeavePlanEditMode.RESUBMIT -> repository.resubmit(requireNotNull(requestId), draft)
                LeavePlanEditMode.NEW, LeavePlanEditMode.CHANGE -> repository.submit(draft)
            }
            state.update {
                when (result) {
                    is LeavePlanSendResult.Sent, LeavePlanSendResult.Saved -> it.copy(sending = false, done = true)
                    is LeavePlanSendResult.Failed -> it.copy(sending = false, sendError = result.failure.messageRes())
                    LeavePlanSendResult.NotLoggedIn -> it.copy(sending = false, sendError = R.string.refresh_session_expired)
                }
            }
        }
    }
}

@Composable
fun LeavePlanEditorRoute(
    mode: LeavePlanEditMode,
    requestId: String?,
    onClose: () -> Unit,
    viewModel: LeavePlanEditorViewModel = hiltViewModel(
        creationCallback = { factory: LeavePlanEditorViewModel.Factory -> factory.create(mode, requestId) },
    ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(state.done) { if (state.done) onClose() }
    androidx.activity.compose.BackHandler(enabled = state.step == LeavePlanEditorStep.REASON) { viewModel.onBack() }
    LeavePlanEditorScreen(
        state = state,
        onBack = { if (!viewModel.onBack()) onClose() },
        onDatesChanged = viewModel::onDatesChanged,
        onContinue = viewModel::onContinue,
        onReasonSelected = viewModel::onReasonSelected,
        onReasonTextChanged = viewModel::onReasonTextChanged,
        onSend = viewModel::onSend,
    )
}

@StringRes
private fun LeavePlanEditMode.titleRes(): Int = when (this) {
    LeavePlanEditMode.NEW -> R.string.leave_editor_new_title
    LeavePlanEditMode.RESUBMIT -> R.string.leave_editor_resubmit_title
    LeavePlanEditMode.CHANGE -> R.string.leave_editor_change_title
}

@Composable
fun LeavePlanEditorScreen(
    state: LeavePlanEditorUiState,
    onBack: () -> Unit,
    onDatesChanged: (LocalDate?, LocalDate?) -> Unit,
    onContinue: () -> Unit,
    onReasonSelected: (LeavePlanReason) -> Unit,
    onReasonTextChanged: (String) -> Unit,
    onSend: () -> Unit,
) {
    Scaffold(
        topBar = {
            DriverTopBar(
                title = stringResource(state.mode.titleRes()),
                onBack = onBack,
                backContentDescription = stringResource(R.string.common_back),
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Column(Modifier.readableWidth().padding(horizontal = Dimens.ScreenPadding, vertical = 12.dp)) {
                    SelectionSummary(state)
                    Spacer(Modifier.height(10.dp))
                    if (state.step == LeavePlanEditorStep.DATES) {
                        PrimaryActionButton(
                            text = stringResource(R.string.leave_continue),
                            onClick = onContinue,
                            enabled = state.canContinue,
                            icon = Icons.AutoMirrored.Filled.ArrowForward,
                            modifier = Modifier.testTag("leave_continue"),
                        )
                    } else {
                        PrimaryActionButton(
                            text = stringResource(R.string.leave_send),
                            onClick = onSend,
                            enabled = state.canSend,
                            loading = state.sending,
                            icon = Icons.AutoMirrored.Filled.Send,
                            modifier = Modifier.testTag("leave_send"),
                        )
                    }
                }
            }
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .readableWidth(),
        ) {
            val error = state.error?.messageRes() ?: state.sendError
            if (error != null) {
                StatusBanner(
                    message = stringResource(error),
                    icon = Icons.Filled.ErrorOutline,
                    tone = StatusTone.Danger,
                    modifier = Modifier
                        .padding(horizontal = Dimens.ScreenPadding, vertical = 8.dp)
                        .testTag("leave_editor_error"),
                )
            }
            state.original?.decisionNote?.takeIf { state.mode == LeavePlanEditMode.RESUBMIT }?.let { note ->
                StatusBanner(
                    message = "“$note”",
                    icon = Icons.Filled.ErrorOutline,
                    tone = StatusTone.Info,
                    modifier = Modifier.padding(horizontal = Dimens.ScreenPadding, vertical = 8.dp),
                )
            }
            when (state.step) {
                LeavePlanEditorStep.DATES -> if (state.loaded) RangeStep(state, onDatesChanged, Modifier.weight(1f)) else Spacer(Modifier.weight(1f))
                LeavePlanEditorStep.REASON -> ReasonStep(state, onReasonSelected, onReasonTextChanged, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun SelectionSummary(state: LeavePlanEditorUiState) {
    val start = state.start
    val end = state.end
    val days = state.days
    Text(
        text = if (start != null && end != null && days != null) {
            dateRange(start, end) + " · " + pluralStringResource(R.plurals.leave_days, days, days)
        } else {
            stringResource(R.string.leave_pick_range_hint)
        },
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.testTag("leave_summary"),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RangeStep(state: LeavePlanEditorUiState, onDatesChanged: (LocalDate?, LocalDate?) -> Unit, modifier: Modifier) {
    val first = state.today
    val last = state.today.plusYears(LeavePlanRules.MAX_YEARS_AHEAD)
    val pickerState = rememberDateRangePickerState(
        initialSelectedStartDateMillis = state.start?.toMillis(),
        initialSelectedEndDateMillis = state.end?.toMillis(),
        initialDisplayedMonthMillis = (state.start ?: first).toMillis(),
        yearRange = first.year..last.year,
        initialDisplayMode = DisplayMode.Picker,
        selectableDates = remember(first, last) {
            object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean {
                    val day = utcTimeMillis.toDate()
                    return day >= first && day <= last
                }

                override fun isSelectableYear(year: Int): Boolean = year in first.year..last.year
            }
        },
    )
    LaunchedEffect(pickerState.selectedStartDateMillis, pickerState.selectedEndDateMillis) {
        onDatesChanged(pickerState.selectedStartDateMillis?.toDate(), pickerState.selectedEndDateMillis?.toDate())
    }
    DateRangePicker(
        state = pickerState,
        title = null,
        headline = null,
        showModeToggle = false,
        // The app's own colours instead of Material's default tonal purple.
        colors = DatePickerDefaults.colors(
            selectedDayContainerColor = DriverTheme.colors.brand,
            dayInSelectionRangeContainerColor = DriverTheme.colors.infoContainer,
            dayInSelectionRangeContentColor = DriverTheme.colors.onInfoContainer,
            todayDateBorderColor = DriverTheme.colors.brand,
        ),
        modifier = modifier
            .fillMaxWidth()
            .testTag("leave_range_picker"),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReasonStep(
    state: LeavePlanEditorUiState,
    onReasonSelected: (LeavePlanReason) -> Unit,
    onReasonTextChanged: (String) -> Unit,
    modifier: Modifier,
) {
    Column(
        modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Dimens.ScreenPadding, vertical = 12.dp),
    ) {
        Text(stringResource(R.string.leave_reason_question), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.leave_reason_required), style = MaterialTheme.typography.bodyMedium, color = DriverTheme.colors.muted)
        Spacer(Modifier.height(12.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LeavePlanReason.entries.forEach { reason ->
                FilterChip(
                    selected = state.reason == reason,
                    onClick = { onReasonSelected(reason) },
                    label = { Text(stringResource(reason.labelRes()), style = MaterialTheme.typography.titleSmall) },
                    // The choice is shown with a tick, not only by colour (CLAUDE.md §7).
                    leadingIcon = if (state.reason == reason) {
                        { Icon(Icons.Filled.Check, contentDescription = null) }
                    } else {
                        null
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = DriverTheme.colors.infoContainer,
                        selectedLabelColor = DriverTheme.colors.onInfoContainer,
                        selectedLeadingIconColor = DriverTheme.colors.onInfoContainer,
                    ),
                    modifier = Modifier
                        .heightIn(min = 56.dp)
                        .testTag("leave_reason_${reason.wireName}"),
                )
            }
        }
        if (state.reason == LeavePlanReason.OTHER) {
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                value = state.reasonText,
                onValueChange = onReasonTextChanged,
                label = { Text(stringResource(R.string.leave_reason_other_label)) },
                supportingText = { Text("${state.reasonText.length} / ${LeavePlanRules.MAX_REASON_TEXT}") },
                singleLine = false,
                maxLines = 3,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("leave_reason_text"),
            )
        }
    }
}

/** The date picker works in UTC midnight milliseconds; the plan's dates are calendar days. */
private fun LocalDate.toMillis(): Long = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

private fun Long.toDate(): LocalDate = Instant.ofEpochMilli(this).atZone(ZoneOffset.UTC).toLocalDate()
