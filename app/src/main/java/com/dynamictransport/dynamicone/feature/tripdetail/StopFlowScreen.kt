package com.dynamictransport.dynamicone.feature.tripdetail

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddAPhoto
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.LocalShipping
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ReportProblem
import androidx.compose.material.icons.filled.RvHookup
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.core.design.component.ActionTone
import com.dynamictransport.dynamicone.core.design.component.DriverTopBar
import com.dynamictransport.dynamicone.core.design.component.EmptyState
import com.dynamictransport.dynamicone.core.design.component.InfoRow
import com.dynamictransport.dynamicone.core.design.component.PrimaryActionButton
import com.dynamictransport.dynamicone.core.design.component.QuickActionTile
import com.dynamictransport.dynamicone.core.design.component.cardShadow
import com.dynamictransport.dynamicone.core.design.component.SecondaryActionButton
import com.dynamictransport.dynamicone.core.design.component.SectionCard
import com.dynamictransport.dynamicone.core.design.component.StatusBadge
import com.dynamictransport.dynamicone.core.design.component.StatusBanner
import com.dynamictransport.dynamicone.core.design.component.StatusTone
import com.dynamictransport.dynamicone.core.design.layout.isVehicleTablet
import com.dynamictransport.dynamicone.core.design.layout.readableWidth
import com.dynamictransport.dynamicone.core.design.theme.Dimens
import com.dynamictransport.dynamicone.core.design.theme.DriverTheme
import com.dynamictransport.dynamicone.domain.model.DocumentSlot
import com.dynamictransport.dynamicone.domain.model.DocumentSlotState
import com.dynamictransport.dynamicone.domain.model.DocumentType
import com.dynamictransport.dynamicone.domain.model.ExecutionAction
import com.dynamictransport.dynamicone.domain.model.GeoPoint
import com.dynamictransport.dynamicone.domain.model.StopPhase
import com.dynamictransport.dynamicone.domain.model.StopStep
import com.dynamictransport.dynamicone.domain.model.Trip
import com.dynamictransport.dynamicone.domain.model.isHandedIn
import com.dynamictransport.dynamicone.feature.common.ActionScaffold
import com.dynamictransport.dynamicone.feature.common.CoordinateClipboard
import com.dynamictransport.dynamicone.feature.common.DriverActionButton
import com.dynamictransport.dynamicone.feature.common.DriverFormats
import com.dynamictransport.dynamicone.feature.common.MessageEffect
import com.dynamictransport.dynamicone.feature.common.NavigationLinks
import com.dynamictransport.dynamicone.feature.common.PRIMARY_ACTION_TAG
import com.dynamictransport.dynamicone.feature.common.StatusUiBadge
import com.dynamictransport.dynamicone.feature.common.TextClipboard
import com.dynamictransport.dynamicone.feature.common.currentLocale
import com.dynamictransport.dynamicone.feature.common.documentLabel
import com.dynamictransport.dynamicone.feature.common.icon
import com.dynamictransport.dynamicone.feature.common.labelRes
import com.dynamictransport.dynamicone.feature.common.rememberCurrentInstant
import com.dynamictransport.dynamicone.feature.common.toStatusUi
import com.dynamictransport.dynamicone.feature.common.vehicleLabel
import com.dynamictransport.dynamicone.feature.documents.ScanRequest
import java.time.Instant

/**
 * A trip of the server workflow as stops with their photos (docs/32); every other trip keeps the classic screen.
 * [acceptedScan] is the image the scanner accepted for this screen.
 */
@Composable
fun TripRoute(
    onBack: () -> Unit,
    onOpenDocuments: (String, String?) -> Unit,
    onOpenMessages: (String) -> Unit,
    onReject: (String) -> Unit,
    onReportIncident: (String) -> Unit,
    onStartShift: () -> Unit,
    onConfirmTrailer: (String) -> Unit,
    onScan: (ScanRequest) -> Unit,
    acceptedScan: String?,
    onAcceptedScanConsumed: () -> Unit,
    viewModel: StopFlowViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // The tablet in the truck only shows the trip and starts the navigation; every step stays on the phone.
    if (isVehicleTablet()) {
        val context = LocalContext.current
        val tarLabel = stringResource(R.string.tar_title)
        LifecycleResumeEffect(viewModel) {
            viewModel.onResume()
            onPauseOrDispose { viewModel.onPause() }
        }
        TabletTripScreen(
            state = state,
            onBack = onBack,
            onOpenNavigation = { point, label ->
                if (!NavigationLinks.open(context, point, label)) viewModel.showMessage(R.string.navigation_unavailable)
            },
            onCopyTar = { code ->
                if (TextClipboard.copy(context, tarLabel, code) && !CoordinateClipboard.systemConfirmsCopy) viewModel.showMessage(R.string.tar_copied)
            },
            onRetry = viewModel::onRetry,
            onMessageShown = viewModel::onMessageShown,
        )
        return
    }
    if (state.classic) {
        TripDetailRoute(
            onBack = onBack,
            onOpenDocuments = onOpenDocuments,
            onOpenMessages = onOpenMessages,
            onReject = onReject,
            onReportIncident = onReportIncident,
            onStartShift = onStartShift,
            onConfirmTrailer = onConfirmTrailer,
        )
        return
    }
    val context = LocalContext.current
    val tarLabel = stringResource(R.string.tar_title)
    LifecycleResumeEffect(viewModel) {
        viewModel.onResume()
        onPauseOrDispose { viewModel.onPause() }
    }
    val scan = state.scanRequest
    LaunchedEffect(scan) {
        if (scan != null) {
            viewModel.onScanLaunched()
            onScan(scan)
        }
    }
    LaunchedEffect(acceptedScan) {
        if (acceptedScan != null) {
            onAcceptedScanConsumed()
            viewModel.onScanAccepted(acceptedScan)
        }
    }
    val tripId = state.trip?.id
    StopFlowScreen(
        state = state,
        onBack = onBack,
        onPhotograph = viewModel::onPhotograph,
        onComplete = viewModel::onComplete,
        onConfirmLoading = viewModel::onConfirmLoading,
        onRecordSealNumber = viewModel::onRecordSealNumber,
        onConfirmTrailer = { tripId?.let(onConfirmTrailer) },
        onStartShift = onStartShift,
        onResendPending = viewModel::onResendPending,
        onDiscardPending = viewModel::onDiscardPending,
        onRetry = viewModel::onRetry,
        onOpenMessages = { tripId?.let(onOpenMessages) },
        onReportIncident = { tripId?.let(onReportIncident) },
        onOpenDocuments = { slot -> tripId?.let { onOpenDocuments(it, slot) } },
        onOpenNavigation = { point, label ->
            if (!NavigationLinks.open(context, point, label)) viewModel.showMessage(R.string.navigation_unavailable)
        },
        onCopyTar = { code ->
            if (TextClipboard.copy(context, tarLabel, code) && !CoordinateClipboard.systemConfirmsCopy) viewModel.showMessage(R.string.tar_copied)
        },
        onMessageShown = viewModel::onMessageShown,
    )
}

@Composable
fun StopFlowScreen(
    state: StopFlowUiState,
    onBack: () -> Unit,
    onPhotograph: (String) -> Unit,
    onComplete: (String) -> Unit,
    onMessageShown: () -> Unit,
    onConfirmLoading: (ExecutionAction) -> Unit = {},
    onRecordSealNumber: (ExecutionAction, String) -> Unit = { _, _ -> },
    onConfirmTrailer: () -> Unit = {},
    onStartShift: () -> Unit = {},
    onResendPending: () -> Unit = {},
    onDiscardPending: () -> Unit = {},
    onRetry: () -> Unit = {},
    onOpenMessages: () -> Unit = {},
    onReportIncident: () -> Unit = {},
    onOpenDocuments: (String?) -> Unit = {},
    onOpenNavigation: (GeoPoint, String?) -> Unit = { _, _ -> },
    onCopyTar: (String) -> Unit = {},
) {
    val snackbarHostState = remember { SnackbarHostState() }
    MessageEffect(state.message, snackbarHostState, onMessageShown)
    val trip = state.trip
    val primary = state.primary
    val working = state.busy || state.uploadingSlotKey != null

    val actions: (@Composable ColumnScope.() -> Unit)? = if (trip == null || primary == StopFlowPrimary.None) {
        null
    } else {
        {
            when (primary) {
                StopFlowPrimary.None -> Unit
                StopFlowPrimary.Loading -> {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("stop_flow_plan_loading"),
                    )
                    CenteredHint(stringResource(R.string.exec_plan_loading))
                }
                StopFlowPrimary.PlanUnavailable -> {
                    CenteredHint(stringResource(R.string.exec_plan_error), Modifier.testTag("stop_flow_plan_error"))
                    PrimaryActionButton(
                        text = stringResource(R.string.common_retry),
                        onClick = onRetry,
                        icon = Icons.Filled.Refresh,
                        tone = ActionTone.Neutral,
                        modifier = Modifier.testTag(PRIMARY_ACTION_TAG),
                    )
                }
                StopFlowPrimary.ResolvePending -> state.pendingAction?.let {
                    PendingActionPanel(it, trip, state.busy, onResendPending, onDiscardPending)
                }
                StopFlowPrimary.StartShift -> {
                    CenteredHint(stringResource(R.string.trip_shift_start_first))
                    PrimaryActionButton(
                        text = stringResource(R.string.action_start_shift),
                        onClick = onStartShift,
                        modifier = Modifier.testTag(PRIMARY_ACTION_TAG),
                    )
                }
                StopFlowPrimary.ConfirmTrailer -> {
                    CenteredHint(stringResource(R.string.trailer_required_hint), Modifier.testTag("trailer_required"))
                    PrimaryActionButton(
                        text = stringResource(R.string.trailer_select_action),
                        onClick = onConfirmTrailer,
                        icon = Icons.Filled.RvHookup,
                        tone = ActionTone.Neutral,
                        loading = working,
                        modifier = Modifier.testTag(PRIMARY_ACTION_TAG),
                    )
                }
                is StopFlowPrimary.Photograph -> PrimaryActionButton(
                    text = stringResource(R.string.stop_flow_take_photo, documentLabel(primary.slot)),
                    onClick = { onPhotograph(primary.slot.key) },
                    icon = Icons.Filled.PhotoCamera,
                    tone = ActionTone.Neutral,
                    loading = working,
                    modifier = Modifier.testTag(PRIMARY_ACTION_TAG),
                )
                is StopFlowPrimary.Complete -> DriverActionButton(
                    text = stringResource(R.string.stop_flow_done),
                    icon = Icons.Filled.Check,
                    tone = ActionTone.Positive,
                    requiresHold = primary.hold,
                    onClick = { onComplete(primary.stopId) },
                    loading = working,
                    modifier = Modifier.testTag(PRIMARY_ACTION_TAG),
                )
                is StopFlowPrimary.ConfirmLoading -> DriverActionButton(
                    text = stringResource(R.string.stop_flow_done),
                    icon = Icons.Filled.Check,
                    tone = ActionTone.Positive,
                    requiresHold = true,
                    onClick = { onConfirmLoading(primary.action) },
                    loading = working,
                    modifier = Modifier.testTag(PRIMARY_ACTION_TAG),
                )
                StopFlowPrimary.EnterSeals -> CenteredHint(stringResource(R.string.seal_hint), Modifier.testTag("seal_hint"))
                StopFlowPrimary.WaitingForPlanner -> StatusBanner(
                    message = stringResource(R.string.seal_waiting_planner),
                    icon = Icons.Filled.HourglassTop,
                    tone = StatusTone.Positive,
                    modifier = Modifier.testTag("seal_waiting_planner"),
                )
                StopFlowPrimary.NoAction -> CenteredHint(stringResource(R.string.exec_no_action), Modifier.testTag("stop_flow_no_action"))
            }
        }
    }

    ActionScaffold(
        topBar = {
            DriverTopBar(
                title = trip?.let { stringResource(R.string.trip_title, it.tripNo) }.orEmpty(),
                onBack = onBack,
                backContentDescription = stringResource(R.string.common_back),
            )
        },
        actions = actions,
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(Dimens.CardGap),
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .readableWidth()
                .padding(horizontal = Dimens.ScreenPadding, vertical = 12.dp)
                .testTag("stop_flow"),
        ) {
            val loadError = state.loadError
            when {
                trip != null -> StopFlowContent(
                    trip, state, onPhotograph, onRecordSealNumber, onOpenDocuments, onOpenNavigation, onCopyTar, onOpenMessages, onReportIncident, onRetry,
                )
                state.loading -> LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("trip_loading"),
                )
                loadError != null -> EmptyState(
                    icon = Icons.Filled.CloudOff,
                    title = stringResource(loadError),
                    body = null,
                    modifier = Modifier.testTag("trip_load_error"),
                ) {
                    Spacer(Modifier.height(12.dp))
                    SecondaryActionButton(text = stringResource(R.string.common_retry), onClick = onRetry, icon = Icons.Filled.Refresh)
                }
                else -> EmptyState(icon = Icons.Filled.SearchOff, title = stringResource(R.string.trip_not_found), body = null)
            }
        }
    }
}

@Composable
private fun StopFlowContent(
    trip: Trip,
    state: StopFlowUiState,
    onPhotograph: (String) -> Unit,
    onRecordSealNumber: (ExecutionAction, String) -> Unit,
    onOpenDocuments: (String?) -> Unit,
    onOpenNavigation: (GeoPoint, String?) -> Unit,
    onCopyTar: (String) -> Unit,
    onOpenMessages: () -> Unit,
    onReportIncident: () -> Unit,
    onRetry: () -> Unit,
) {
    if (state.stale) StaleBanner(state.refreshResult, state.lastUpdatedAt, onRetry)
    if (!state.isOnline) {
        StatusBanner(stringResource(R.string.sync_offline_real), Icons.Filled.CloudOff, StatusTone.Warning)
    }

    if (state.flow.steps.size > 1) StopStepper(state.flow.steps.map { it.phase })

    TripFacts(trip)

    trip.instructions?.takeIf { it.isNotBlank() }?.let { instructions ->
        SectionCard(modifier = Modifier.testTag("stop_flow_instructions")) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(Icons.Filled.Info, contentDescription = null, tint = DriverTheme.colors.brand)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(stringResource(R.string.trip_instructions), style = MaterialTheme.typography.titleSmall)
                    Text(instructions, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }

    // A TAR countdown ticks every second on the device; otherwise the clock is read rarely (docs/26).
    val tick = rememberCurrentInstant(if (trip.stops.any { it.tar != null }) 1_000L else 30_000L)
    val now = tick.plus(state.clockOffset)
    val working = state.busy || state.uploadingSlotKey != null
    val manyContainers = trip.containers.size > 1

    state.flow.steps.forEach { step ->
        when (step.phase) {
            StopPhase.CURRENT -> CurrentStopCard(
                step = step,
                trip = trip,
                state = state,
                now = now,
                manyContainers = manyContainers,
                working = working,
                onPhotograph = onPhotograph,
                onRecordSealNumber = onRecordSealNumber,
                onOpenDocuments = onOpenDocuments,
                onOpenNavigation = onOpenNavigation,
                onCopyTar = onCopyTar,
            )
            StopPhase.DONE, StopPhase.UPCOMING -> CompactStopCard(step, trip, state, manyContainers, working, onPhotograph)
        }
    }

    Row(
        horizontalArrangement = Arrangement.spacedBy(Dimens.CardGap),
        modifier = Modifier.height(IntrinsicSize.Min),
    ) {
        QuickActionTile(
            label = if (state.unreadMessages > 0) {
                stringResource(R.string.stop_flow_write_office) + "\n" + pluralStringResource(R.plurals.messages_unread, state.unreadMessages, state.unreadMessages)
            } else {
                stringResource(R.string.stop_flow_write_office)
            },
            icon = Icons.Filled.Forum,
            onClick = onOpenMessages,
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .testTag("tile_messages"),
        )
        if (state.problemAvailable) {
            QuickActionTile(
                label = stringResource(R.string.quick_report_problem),
                icon = Icons.Filled.ReportProblem,
                onClick = onReportIncident,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .testTag("tile_problem"),
            )
        }
    }

    if (trip.state.isTerminal) {
        StatusBanner(stringResource(R.string.trip_closed), Icons.Filled.Info, StatusTone.Neutral)
    }
}

/** Container and vehicle: what the driver checks against the paper in their hand. */
@Composable
internal fun TripFacts(trip: Trip) {
    val containers = trip.containers.mapNotNull { it.number }.ifEmpty { listOfNotNull(trip.containerNo) }
    val vehicle = listOfNotNull(vehicleLabel(trip.vehicleCompanyCode, trip.vehiclePlate), trip.trailerPlate).joinToString(" / ")
    if (containers.isEmpty() && vehicle.isEmpty()) return
    SectionCard(modifier = Modifier.testTag("stop_flow_facts")) {
        containers.forEach { InfoRow(Icons.Filled.Inventory2, stringResource(R.string.trip_container), it) }
        if (vehicle.isNotEmpty()) InfoRow(Icons.Filled.LocalShipping, stringResource(R.string.trip_vehicle), vehicle)
    }
}

/** The stop the driver is at or driving to: where, how to get there and what to photograph. */
@Composable
private fun CurrentStopCard(
    step: StopStep,
    trip: Trip,
    state: StopFlowUiState,
    now: Instant,
    manyContainers: Boolean,
    working: Boolean,
    onPhotograph: (String) -> Unit,
    onRecordSealNumber: (ExecutionAction, String) -> Unit,
    onOpenDocuments: (String?) -> Unit,
    onOpenNavigation: (GeoPoint, String?) -> Unit,
    onCopyTar: (String) -> Unit,
) {
    val colors = DriverTheme.colors
    val stop = step.stop
    val shape = RoundedCornerShape(Dimens.HeroCorner)
    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(2.dp, colors.accent),
        modifier = Modifier
            .fillMaxWidth()
            .cardShadow(shape, elevation = 10.dp)
            .testTag("stop_current_${stop.id}"),
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StopNumber(stop.sequence, StopPhase.CURRENT)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(stop.activity.labelRes()), style = MaterialTheme.typography.titleSmall, color = colors.accent)
                    Text(
                        text = stop.locationName ?: stop.address ?: stringResource(R.string.value_unknown),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                }
                StatusBadge(stringResource(R.string.stop_flow_now), Icons.Filled.Navigation, StatusTone.Info)
            }
            if (stop.locationName != null) {
                stop.address?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(it, style = MaterialTheme.typography.bodyLarge, color = colors.muted)
                }
            }
            stop.plannedArrivalAt?.let {
                Text(
                    stringResource(R.string.stop_planned_arrival, DriverFormats.dayTime(it, currentLocale())),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.muted,
                )
            }
            stop.reference?.let { Text(stringResource(R.string.stop_reference, it), style = MaterialTheme.typography.bodyMedium, color = colors.muted) }
            stop.tar?.let {
                Spacer(Modifier.height(8.dp))
                TarBlock(it, stop.status, now, onCopyTar, "stop_tar_${stop.id}")
            }
            Spacer(Modifier.height(12.dp))
            val point = stop.coordinates
            if (point != null) {
                SecondaryActionButton(
                    text = stringResource(R.string.trip_navigation),
                    onClick = { onOpenNavigation(point, stop.locationName) },
                    icon = Icons.Filled.Navigation,
                    tonal = true,
                    modifier = Modifier.testTag("stop_navigate_${stop.id}"),
                )
            } else {
                LocationMissing(Modifier.testTag("stop_location_missing_${stop.id}"))
            }

            // docs/27: after the loading confirmation the seal number and photo of each container are their own cards.
            val sealCards = state.sealEntries.takeIf { state.execution?.exportLoadingStopId == stop.id }.orEmpty()
            val evidence = if (sealCards.isEmpty()) step.evidence else step.evidence.filterNot { it.type == DocumentType.SEAL_PHOTO }
            if (evidence.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.stop_flow_photos_title), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    evidence.forEach { slot ->
                        EvidenceRow(slot, trip, manyContainers, uploading = state.uploadingSlotKey == slot.key, enabled = !working, onPhotograph = onPhotograph)
                    }
                }
            }
            if (sealCards.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Column(verticalArrangement = Arrangement.spacedBy(Dimens.CardGap)) {
                    SealCards(sealCards, trip, state.pendingAction, working, onRecordSealNumber, onOpenDocuments)
                }
            }
            state.flow.otherSlot?.takeIf { state.execution != null }?.let { other ->
                Spacer(Modifier.height(12.dp))
                SecondaryActionButton(
                    text = stringResource(R.string.stop_flow_other_add),
                    onClick = { onPhotograph(other.key) },
                    icon = Icons.Filled.AddAPhoto,
                    enabled = !working,
                    modifier = Modifier.testTag("stop_flow_other"),
                )
            }
        }
    }
}

/**
 * One photo of the stop. Open ones are a full-width touch target that opens the camera; a handed-in photo is
 * only shown with its state. A rejected one says why and is taken again.
 */
@Composable
private fun EvidenceRow(
    slot: DocumentSlot,
    trip: Trip,
    manyContainers: Boolean,
    uploading: Boolean,
    enabled: Boolean,
    onPhotograph: (String) -> Unit,
) {
    val colors = DriverTheme.colors
    val done = slot.isHandedIn
    val shape = RoundedCornerShape(14.dp)
    val base = Modifier
        .fillMaxWidth()
        .background(if (done) colors.positiveContainer else colors.neutralContainer, shape)
        .then(if (done) Modifier else Modifier.border(1.dp, MaterialTheme.colorScheme.outline, shape))
        .heightIn(min = 64.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = (if (done) base else base.clickable(enabled = enabled, role = Role.Button) { onPhotograph(slot.key) })
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag("evidence_${slot.key}"),
    ) {
        Icon(
            imageVector = if (done) Icons.Filled.CheckCircle else slot.type.icon(),
            contentDescription = null,
            tint = if (done) colors.onPositiveContainer else colors.brand,
            modifier = Modifier.size(30.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(documentLabel(slot), style = MaterialTheme.typography.titleMedium)
            if (manyContainers && slot.containerId != null) {
                trip.containers.firstOrNull { it.id == slot.containerId }?.number?.let {
                    Text(stringResource(R.string.exec_context_container, it), style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (!done && slot.state != DocumentSlotState.REJECTED) slot.type.hintRes()?.let { Text(stringResource(it), style = MaterialTheme.typography.bodyMedium, color = colors.muted) }
            if (slot.state == DocumentSlotState.REJECTED) {
                slot.reviewNote?.let { Text(stringResource(R.string.slot_review_note, it), style = MaterialTheme.typography.bodyMedium, color = colors.danger) }
            }
            if (slot.state != DocumentSlotState.MISSING) {
                Spacer(Modifier.height(4.dp))
                StatusUiBadge(slot.toStatusUi())
            }
        }
        if (uploading) {
            Spacer(Modifier.width(8.dp))
            CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
        } else if (!done) {
            Spacer(Modifier.width(8.dp))
            Icon(Icons.Filled.PhotoCamera, contentDescription = null, tint = colors.brand, modifier = Modifier.size(30.dp))
        }
    }
}

/** What the driver has to get into the picture, in one line. */
@StringRes
private fun DocumentType?.hintRes(): Int? = when (this) {
    DocumentType.INTERCHANGE -> R.string.stop_flow_hint_interchange
    DocumentType.CMR -> R.string.stop_flow_hint_cmr
    DocumentType.CONTAINER_PHOTO -> R.string.stop_flow_hint_container
    DocumentType.SEAL_PHOTO -> R.string.stop_flow_hint_seal
    DocumentType.CUSTOMS, DocumentType.OTHER, null -> null
}

/** A finished or later stop in one glance. A finished stop still shows a photo that was rejected or is missing. */
@Composable
private fun CompactStopCard(
    step: StopStep,
    trip: Trip,
    state: StopFlowUiState,
    manyContainers: Boolean,
    working: Boolean,
    onPhotograph: (String) -> Unit,
) {
    val colors = DriverTheme.colors
    val stop = step.stop
    val done = step.phase == StopPhase.DONE
    SectionCard(modifier = Modifier.testTag("stop_${stop.id}")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StopNumber(stop.sequence, step.phase)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(stop.activity.labelRes()), style = MaterialTheme.typography.bodyMedium, color = colors.muted)
                Text(
                    text = stop.locationName ?: stop.address ?: stringResource(R.string.value_unknown),
                    style = MaterialTheme.typography.titleMedium,
                    color = if (done) colors.muted else MaterialTheme.colorScheme.onSurface,
                )
                if (!done) {
                    stop.plannedArrivalAt?.let {
                        Text(
                            stringResource(R.string.stop_planned_arrival, DriverFormats.dayTime(it, currentLocale())),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.muted,
                        )
                    }
                }
            }
            if (done) stop.status.toStatusUi()?.let { StatusUiBadge(it) }
        }
        val open = if (done && state.canPhotograph) step.openEvidence else emptyList()
        if (open.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                open.forEach { slot ->
                    EvidenceRow(slot, trip, manyContainers, uploading = state.uploadingSlotKey == slot.key, enabled = !working, onPhotograph = onPhotograph)
                }
            }
        }
    }
}

@Composable
internal fun StopNumber(sequence: Int, phase: StopPhase) {
    val colors = DriverTheme.colors
    val (background, content) = when (phase) {
        StopPhase.DONE -> colors.action to colors.onAction
        StopPhase.CURRENT -> colors.accent to MaterialTheme.colorScheme.surfaceContainerLowest
        StopPhase.UPCOMING -> colors.neutralContainer to colors.onNeutralContainer
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(if (phase == StopPhase.CURRENT) 40.dp else 32.dp)
            .background(background, CircleShape),
    ) {
        if (phase == StopPhase.DONE) {
            Icon(Icons.Filled.Check, contentDescription = null, tint = content, modifier = Modifier.size(20.dp))
        } else {
            Text(sequence.toString(), style = MaterialTheme.typography.titleMedium, color = content)
        }
    }
}
