package com.dynamictransport.dynamicone.feature.leaveplans

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.EditCalendar
import androidx.compose.material.icons.filled.EventAvailable
import androidx.compose.material.icons.filled.PhonelinkErase
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SyncProblem
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.core.design.component.DriverTopBar
import com.dynamictransport.dynamicone.core.design.component.EmptyState
import com.dynamictransport.dynamicone.core.design.component.PrimaryActionButton
import com.dynamictransport.dynamicone.core.design.component.SecondaryActionButton
import com.dynamictransport.dynamicone.core.design.component.SectionCard
import com.dynamictransport.dynamicone.core.design.component.StatusBanner
import com.dynamictransport.dynamicone.core.design.component.StatusTone
import com.dynamictransport.dynamicone.core.design.component.toneContainer
import com.dynamictransport.dynamicone.core.design.layout.readableWidth
import com.dynamictransport.dynamicone.core.design.theme.Dimens
import com.dynamictransport.dynamicone.core.design.theme.DriverTheme
import com.dynamictransport.dynamicone.domain.model.LeavePlan
import com.dynamictransport.dynamicone.domain.model.LeavePlanCommandKind
import com.dynamictransport.dynamicone.domain.model.LeavePlanCommandState
import com.dynamictransport.dynamicone.domain.model.LeavePlanDraft
import com.dynamictransport.dynamicone.domain.model.LeavePlanPeriod
import com.dynamictransport.dynamicone.domain.model.LeavePlanReason
import com.dynamictransport.dynamicone.domain.model.LeavePlanSendResult
import com.dynamictransport.dynamicone.domain.model.LeavePlanState
import com.dynamictransport.dynamicone.domain.model.LocalLeavePlanCommand
import com.dynamictransport.dynamicone.domain.model.RefreshResult
import com.dynamictransport.dynamicone.domain.repository.LeavePlanRepository
import com.dynamictransport.dynamicone.feature.common.DriverFormats
import com.dynamictransport.dynamicone.feature.common.MessageEffect
import com.dynamictransport.dynamicone.feature.common.currentLocale
import com.dynamictransport.dynamicone.feature.common.messageRes
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.LocalDate
import javax.inject.Inject

/** A request from the server with the command for it still waiting on the phone, if any. */
data class LeavePlanRow(val plan: LeavePlan, val local: LocalLeavePlanCommand?)

/** One year's requests, newest year first. */
data class LeavePlanYear(val year: Int, val rows: List<LeavePlanRow>)

data class LeavePlansUiState(
    val period: LeavePlanPeriod? = null,
    val years: List<LeavePlanYear> = emptyList(),
    /** New requests stored on the phone, waiting to be sent or refused for good. */
    val localNew: List<LocalLeavePlanCommand> = emptyList(),
    /** Null until read once (also from the phone's copy). */
    val loaded: Boolean = false,
    val refreshing: Boolean = false,
    val stale: Boolean = false,
    @param:StringRes val loadError: Int? = null,
    val unavailable: Boolean = false,
    val accessRemoved: Boolean = false,
    /** A request sent back with a suggestion: its one-tap answer is the screen's primary action. */
    val hasChangesRequested: Boolean = false,
    val busyRequestId: String? = null,
    @param:StringRes val message: Int? = null,
)

/**
 * The employee's leave requests (docs/31): the open planning period, every range with its own decision, and the
 * commands still waiting on the phone. Superseded requests are hidden: the approved change shows in their place.
 */
@HiltViewModel
class LeavePlansViewModel @Inject constructor(
    private val repository: LeavePlanRepository,
    private val clock: Clock,
) : ViewModel() {

    private val refreshing = MutableStateFlow(false)
    private val lastRefresh = MutableStateFlow<RefreshResult?>(null)
    private val busy = MutableStateFlow<String?>(null)
    private val message = MutableStateFlow<Int?>(null)

    val uiState: StateFlow<LeavePlansUiState> = combine(
        repository.observeOverview(),
        repository.observeLocalCommands(),
        combine(refreshing, lastRefresh, ::Pair),
        busy,
        message,
    ) { overview, local, (isRefreshing, refresh), busyId, currentMessage ->
        val failed = refresh?.takeIf { it !in QUIET_RESULTS }
        val visible = overview?.items.orEmpty().filter { it.state != LeavePlanState.SUPERSEDED }
        val rows = visible.map { plan -> LeavePlanRow(plan, local.lastOrNull { it.requestId == plan.id && it.kind != LeavePlanCommandKind.SUBMIT }) }
        LeavePlansUiState(
            period = overview?.period,
            years = rows.groupBy { it.plan.startDate.year }.toSortedMap(compareByDescending { it })
                .map { (year, list) -> LeavePlanYear(year, list.sortedWith(compareBy({ it.plan.state.order() }, { it.plan.startDate }))) },
            localNew = local.filter { it.kind == LeavePlanCommandKind.SUBMIT },
            loaded = overview != null,
            refreshing = isRefreshing,
            stale = failed != null && overview != null,
            loadError = failed?.takeIf { overview == null }?.messageRes(),
            unavailable = refresh == RefreshResult.NOT_SUPPORTED,
            accessRemoved = refresh == RefreshResult.ACCESS_REQUIRED,
            hasChangesRequested = rows.any { it.plan.state == LeavePlanState.CHANGES_REQUESTED && it.local == null },
            busyRequestId = busyId,
            message = currentMessage,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LeavePlansUiState())

    fun refresh() {
        if (refreshing.value) return
        refreshing.value = true
        viewModelScope.launch {
            lastRefresh.value = repository.refresh()
            refreshing.value = false
        }
    }

    /** One tap: the approver's suggested dates with the same reason go back for a decision. */
    fun onAcceptSuggestion(plan: LeavePlan) {
        val start = plan.suggestedStartDate ?: return
        val end = plan.suggestedEndDate ?: return
        if (start < LocalDate.now(clock.withZone(LEAVE_PLAN_ZONE))) {
            message.value = R.string.leave_error_past
            return
        }
        send(plan.id) {
            repository.resubmit(plan.id, LeavePlanDraft(start, end, plan.reason ?: LeavePlanReason.OTHER, plan.reasonText))
        }
    }

    fun onWithdraw(plan: LeavePlan) = send(plan.id) { repository.withdraw(plan.id) }

    fun onDismissFailed(command: LocalLeavePlanCommand) {
        viewModelScope.launch { repository.dismissFailed(command.commandId) }
    }

    fun onMessageShown() {
        message.value = null
    }

    private fun send(requestId: String, block: suspend () -> LeavePlanSendResult) {
        if (busy.value != null) return
        busy.value = requestId
        viewModelScope.launch {
            message.value = when (val result = block()) {
                is LeavePlanSendResult.Sent -> R.string.leave_sent
                LeavePlanSendResult.Saved -> R.string.leave_saved_offline
                is LeavePlanSendResult.Failed -> result.failure.messageRes()
                LeavePlanSendResult.NotLoggedIn -> R.string.refresh_session_expired
            }
            busy.value = null
        }
    }

    private companion object {
        val QUIET_RESULTS = setOf(RefreshResult.SUCCESS, RefreshResult.NOT_SUPPORTED, RefreshResult.ACCESS_REQUIRED)

        /** What needs the employee first, then what waits, then the decided ones. */
        fun LeavePlanState.order(): Int = when (this) {
            LeavePlanState.CHANGES_REQUESTED -> 0
            LeavePlanState.PENDING -> 1
            LeavePlanState.APPROVED -> 2
            else -> 3
        }
    }
}

/** How the editor opens: a new range, new dates for a request sent back, or a change of an approved leave. */
enum class LeavePlanEditMode { NEW, RESUBMIT, CHANGE }

@Composable
fun LeavePlansRoute(
    onBack: (() -> Unit)?,
    onEdit: (mode: LeavePlanEditMode, requestId: String?) -> Unit,
    viewModel: LeavePlansViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LifecycleResumeEffect(viewModel) {
        viewModel.refresh()
        onPauseOrDispose { }
    }
    LeavePlansScreen(
        state = state,
        onBack = onBack,
        onRefresh = viewModel::refresh,
        onAdd = { onEdit(LeavePlanEditMode.NEW, null) },
        onEditDates = { plan -> onEdit(LeavePlanEditMode.RESUBMIT, plan.id) },
        onRequestChange = { plan -> onEdit(LeavePlanEditMode.CHANGE, plan.id) },
        onAcceptSuggestion = viewModel::onAcceptSuggestion,
        onWithdraw = viewModel::onWithdraw,
        onDismissFailed = viewModel::onDismissFailed,
        onMessageShown = viewModel::onMessageShown,
    )
}

@Composable
fun LeavePlansScreen(
    state: LeavePlansUiState,
    onBack: (() -> Unit)?,
    onRefresh: () -> Unit,
    onAdd: () -> Unit,
    onEditDates: (LeavePlan) -> Unit,
    onRequestChange: (LeavePlan) -> Unit,
    onAcceptSuggestion: (LeavePlan) -> Unit,
    onWithdraw: (LeavePlan) -> Unit,
    onDismissFailed: (LocalLeavePlanCommand) -> Unit,
    onMessageShown: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    MessageEffect(state.message, snackbarHostState, onMessageShown)
    var withdrawing by remember { mutableStateOf<LeavePlan?>(null) }
    val canAdd = state.loaded && !state.accessRemoved
    Scaffold(
        topBar = {
            DriverTopBar(
                title = stringResource(R.string.leave_plans_title),
                onBack = onBack,
                backContentDescription = stringResource(R.string.common_back),
                actions = {
                    IconButton(onClick = onRefresh, enabled = !state.refreshing, modifier = Modifier.size(56.dp)) {
                        Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.common_refresh))
                    }
                },
            )
        },
        bottomBar = {
            if (canAdd) {
                Surface(tonalElevation = 3.dp) {
                    Column(Modifier.readableWidth().padding(horizontal = Dimens.ScreenPadding, vertical = 12.dp)) {
                        // One dominant action: while an answer to a change request waits, adding is secondary.
                        if (state.hasChangesRequested) {
                            SecondaryActionButton(stringResource(R.string.leave_add), onAdd, icon = Icons.Filled.Add, modifier = Modifier.testTag("leave_add"))
                        } else {
                            PrimaryActionButton(stringResource(R.string.leave_add), onAdd, icon = Icons.Filled.Add, modifier = Modifier.testTag("leave_add"))
                        }
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(
                start = Dimens.ScreenPadding,
                end = Dimens.ScreenPadding,
                top = padding.calculateTopPadding() + 12.dp,
                bottom = padding.calculateBottomPadding() + 12.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(Dimens.CardGap),
            modifier = Modifier
                .fillMaxSize()
                .readableWidth()
                .testTag("leave_list"),
        ) {
            if (state.refreshing && state.loaded) item(key = "refreshing") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (state.stale) {
                item(key = "stale") {
                    StatusBanner(
                        message = stringResource(R.string.data_stale),
                        icon = Icons.Filled.SyncProblem,
                        tone = StatusTone.Warning,
                        actionLabel = stringResource(R.string.common_retry),
                        onAction = onRefresh,
                    )
                }
            }
            state.period?.takeIf { it.isOpen }?.let { period -> item(key = "period") { PeriodCard(period) } }
            when {
                state.accessRemoved -> item(key = "access") {
                    EmptyState(Icons.Filled.PhonelinkErase, stringResource(R.string.leave_access_removed), body = null, modifier = Modifier.testTag("leave_access_removed"))
                }
                state.unavailable && !state.loaded -> item(key = "unavailable") {
                    EmptyState(Icons.Filled.CloudOff, stringResource(R.string.feature_not_connected), body = null)
                }
                !state.loaded && state.loadError != null -> item(key = "error") {
                    EmptyState(Icons.Filled.CloudOff, stringResource(state.loadError), body = null, modifier = Modifier.testTag("leave_error")) {
                        Spacer(Modifier.height(12.dp))
                        SecondaryActionButton(text = stringResource(R.string.common_retry), onClick = onRefresh, icon = Icons.Filled.Refresh)
                    }
                }
                !state.loaded -> item(key = "loading") { LinearProgressIndicator(Modifier.fillMaxWidth().testTag("leave_loading")) }
                else -> {
                    items(state.localNew, key = { "local_${it.commandId}" }) { command -> LocalRequestCard(command, onDismissFailed) }
                    if (state.years.isEmpty() && state.localNew.isEmpty()) {
                        item(key = "empty") {
                            EmptyState(
                                Icons.Filled.EventAvailable,
                                stringResource(R.string.leave_empty_title),
                                body = stringResource(R.string.leave_empty_body),
                                modifier = Modifier.testTag("leave_empty"),
                            )
                        }
                    }
                    state.years.forEach { year ->
                        item(key = "year_${year.year}") {
                            Text(
                                stringResource(R.string.leave_year_header, year.year),
                                style = MaterialTheme.typography.titleSmall,
                                color = DriverTheme.colors.muted,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                        items(year.rows, key = { "plan_${it.plan.id}" }) { row ->
                            PlanCard(
                                row = row,
                                busy = state.busyRequestId == row.plan.id,
                                onEditDates = onEditDates,
                                onRequestChange = onRequestChange,
                                onAcceptSuggestion = onAcceptSuggestion,
                                onWithdraw = { withdrawing = it },
                                onDismissFailed = onDismissFailed,
                            )
                        }
                    }
                }
            }
        }
    }
    withdrawing?.let { plan ->
        AlertDialog(
            onDismissRequest = { withdrawing = null },
            title = { Text(stringResource(R.string.leave_withdraw_title)) },
            text = { Text(dateRange(plan.startDate, plan.endDate)) },
            confirmButton = {
                TextButton(onClick = { withdrawing = null; onWithdraw(plan) }, modifier = Modifier.testTag("leave_withdraw_confirm")) {
                    Text(stringResource(R.string.leave_withdraw), color = DriverTheme.colors.danger)
                }
            },
            dismissButton = { TextButton(onClick = { withdrawing = null }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
}

@Composable
private fun PeriodCard(period: LeavePlanPeriod) {
    val colors = toneContainer(StatusTone.Info)
    Surface(color = colors.container, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().testTag("leave_period")) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(16.dp)) {
            Icon(Icons.Filled.CalendarMonth, contentDescription = null, tint = colors.content, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(12.dp))
            Column {
                Text(stringResource(R.string.leave_period_title, period.year), style = MaterialTheme.typography.titleMedium, color = colors.content)
                Text(
                    stringResource(R.string.leave_period_deadline, DriverFormats.date(period.deadline, currentLocale())),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.content,
                )
            }
        }
    }
}

@Composable
private fun LocalRequestCard(command: LocalLeavePlanCommand, onDismissFailed: (LocalLeavePlanCommand) -> Unit) {
    val failed = command.state == LeavePlanCommandState.FAILED
    SectionCard(modifier = Modifier.testTag("leave_local_${command.commandId}")) {
        val draft = command.draft
        if (draft != null) {
            Text(dateRange(draft.startDate, draft.endDate), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(reasonText(draft.reason, draft.reasonText), style = MaterialTheme.typography.bodyMedium, color = DriverTheme.colors.muted)
            Spacer(Modifier.height(10.dp))
        }
        LeavePlanWaitingBadge(failed)
        if (failed) {
            command.failure?.let { Text(stringResource(it.messageRes()), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp)) }
            Spacer(Modifier.height(8.dp))
            SecondaryActionButton(stringResource(R.string.leave_dismiss), onClick = { onDismissFailed(command) })
        }
    }
}

@Composable
private fun PlanCard(
    row: LeavePlanRow,
    busy: Boolean,
    onEditDates: (LeavePlan) -> Unit,
    onRequestChange: (LeavePlan) -> Unit,
    onAcceptSuggestion: (LeavePlan) -> Unit,
    onWithdraw: (LeavePlan) -> Unit,
    onDismissFailed: (LocalLeavePlanCommand) -> Unit,
) {
    val plan = row.plan
    val local = row.local
    val muted = plan.state in setOf(LeavePlanState.REJECTED, LeavePlanState.WITHDRAWN)
    SectionCard(modifier = Modifier.testTag("leave_plan_${plan.id}")) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text(
                    dateRange(plan.startDate, plan.endDate),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (muted) DriverTheme.colors.muted else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    pluralStringResource(R.plurals.leave_days, plan.calendarDays, plan.calendarDays) + " · " + reasonText(plan.reason, plan.reasonText),
                    style = MaterialTheme.typography.bodyMedium,
                    color = DriverTheme.colors.muted,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        if (local != null) {
            LeavePlanWaitingBadge(local.state == LeavePlanCommandState.FAILED)
        } else {
            LeavePlanStateBadge(plan.state, Modifier.testTag("leave_state_${plan.id}"))
        }
        if (plan.pendingChangeRequestId != null) {
            Text(stringResource(R.string.leave_change_waiting), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
        }
        if (plan.replacesRequestId != null && plan.state == LeavePlanState.PENDING) {
            Text(stringResource(R.string.leave_is_change), style = MaterialTheme.typography.bodyMedium, color = DriverTheme.colors.muted, modifier = Modifier.padding(top = 8.dp))
        }
        DecisionNote(plan)
        if (local?.state == LeavePlanCommandState.FAILED) {
            local.failure?.let { Text(stringResource(it.messageRes()), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp)) }
            Spacer(Modifier.height(8.dp))
            SecondaryActionButton(stringResource(R.string.leave_dismiss), onClick = { onDismissFailed(local) })
            return@SectionCard
        }
        if (local != null) return@SectionCard
        val suggested = plan.suggestedStartDate != null && plan.suggestedEndDate != null
        if (plan.canResubmit) {
            Spacer(Modifier.height(12.dp))
            if (suggested) {
                PrimaryActionButton(
                    text = stringResource(R.string.leave_accept_suggestion),
                    onClick = { onAcceptSuggestion(plan) },
                    icon = Icons.Filled.Check,
                    loading = busy,
                    modifier = Modifier.testTag("leave_accept_${plan.id}"),
                )
                Spacer(Modifier.height(8.dp))
                SecondaryActionButton(stringResource(R.string.leave_other_dates), onClick = { onEditDates(plan) }, icon = Icons.Filled.EditCalendar)
            } else {
                PrimaryActionButton(
                    text = stringResource(R.string.leave_edit_dates),
                    onClick = { onEditDates(plan) },
                    icon = Icons.Filled.EditCalendar,
                    modifier = Modifier.testTag("leave_edit_${plan.id}"),
                )
            }
        }
        if (plan.canRequestChange) {
            Spacer(Modifier.height(12.dp))
            SecondaryActionButton(
                stringResource(R.string.leave_request_change),
                onClick = { onRequestChange(plan) },
                icon = Icons.Filled.EditCalendar,
                modifier = Modifier.testTag("leave_change_${plan.id}"),
            )
        }
        if (plan.canWithdraw) {
            Spacer(Modifier.height(8.dp))
            SecondaryActionButton(
                stringResource(R.string.leave_withdraw),
                onClick = { onWithdraw(plan) },
                icon = Icons.AutoMirrored.Filled.Undo,
                enabled = !busy,
                danger = true,
                modifier = Modifier.testTag("leave_withdraw_${plan.id}"),
            )
        }
    }
}

/** The approver's answer: who decided, the note and the suggested dates. */
@Composable
private fun DecisionNote(plan: LeavePlan) {
    val note = plan.decisionNote
    val suggestedStart = plan.suggestedStartDate
    val suggestedEnd = plan.suggestedEndDate
    if (note == null && suggestedStart == null && plan.decidedByName == null) return
    if (plan.state !in setOf(LeavePlanState.CHANGES_REQUESTED, LeavePlanState.REJECTED, LeavePlanState.APPROVED)) return
    Spacer(Modifier.height(10.dp))
    HorizontalDivider()
    Spacer(Modifier.height(10.dp))
    plan.decidedByName?.let {
        Text(stringResource(R.string.leave_decided_by, it), style = MaterialTheme.typography.bodySmall, color = DriverTheme.colors.muted)
    }
    note?.let { Text("“$it”", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 2.dp)) }
    if (suggestedStart != null && suggestedEnd != null && plan.state == LeavePlanState.CHANGES_REQUESTED) {
        Text(
            stringResource(R.string.leave_suggested_dates, dateRange(suggestedStart, suggestedEnd)),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(top = 6.dp).testTag("leave_suggestion_${plan.id}"),
        )
    }
}
