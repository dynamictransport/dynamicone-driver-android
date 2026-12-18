package com.dynamictransport.dynamicone.feature.tripdetail

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Receipt
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.core.design.component.ActionTone
import com.dynamictransport.dynamicone.core.design.component.DriverTopBar
import com.dynamictransport.dynamicone.core.design.component.EmptyState
import com.dynamictransport.dynamicone.core.design.component.InfoRow
import com.dynamictransport.dynamicone.core.design.component.PrimaryActionButton
import com.dynamictransport.dynamicone.core.design.component.SecondaryActionButton
import com.dynamictransport.dynamicone.core.design.component.SectionCard
import com.dynamictransport.dynamicone.core.design.component.StatusBadge
import com.dynamictransport.dynamicone.core.design.component.StatusBanner
import com.dynamictransport.dynamicone.core.design.component.StatusTone
import com.dynamictransport.dynamicone.core.design.component.cardShadow
import com.dynamictransport.dynamicone.core.design.theme.Dimens
import com.dynamictransport.dynamicone.core.design.theme.DriverTheme
import com.dynamictransport.dynamicone.domain.model.GeoPoint
import com.dynamictransport.dynamicone.domain.model.StopFlowBuilder
import com.dynamictransport.dynamicone.domain.model.StopPhase
import com.dynamictransport.dynamicone.domain.model.StopStep
import com.dynamictransport.dynamicone.domain.model.Trip
import com.dynamictransport.dynamicone.feature.common.ActionScaffold
import com.dynamictransport.dynamicone.feature.common.DriverFormats
import com.dynamictransport.dynamicone.feature.common.MessageEffect
import com.dynamictransport.dynamicone.feature.common.PRIMARY_ACTION_TAG
import com.dynamictransport.dynamicone.feature.common.StatusUiBadge
import com.dynamictransport.dynamicone.feature.common.currentLocale
import com.dynamictransport.dynamicone.feature.common.labelRes
import com.dynamictransport.dynamicone.feature.common.rememberCurrentInstant
import com.dynamictransport.dynamicone.feature.common.toStatusUi
import java.time.Instant

const val TABLET_TRIP_TAG = "tablet_trip"

/**
 * The trip on the tablet mounted in the truck (owner decision 17.12.2026): the tablet only shows the trip and
 * sends a stop to the truck navigation. Photos, documents and completing a stop stay on the phone, so this
 * screen has no step button and asks for nothing. Stop states are the server's, as on the phone.
 */
@Composable
fun TabletTripScreen(
    state: StopFlowUiState,
    onBack: () -> Unit,
    onOpenNavigation: (GeoPoint, String?) -> Unit,
    onCopyTar: (String) -> Unit,
    onRetry: () -> Unit,
    onMessageShown: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    MessageEffect(state.message, snackbarHostState, onMessageShown)
    val trip = state.trip
    ActionScaffold(
        topBar = {
            DriverTopBar(
                title = trip?.let { stringResource(R.string.trip_title, it.tripNo) }.orEmpty(),
                onBack = onBack,
                backContentDescription = stringResource(R.string.common_back),
            )
        },
        actions = null,
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        val frame = Modifier
            .fillMaxSize()
            .padding(padding)
            .padding(horizontal = Dimens.ScreenPadding, vertical = 12.dp)
            .testTag(TABLET_TRIP_TAG)
        val loadError = state.loadError
        when {
            trip != null -> TabletTripContent(trip, state, onOpenNavigation, onCopyTar, onRetry, frame)
            state.loading -> Column(frame) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("trip_loading"),
                )
            }
            loadError != null -> Column(frame) {
                EmptyState(
                    icon = Icons.Filled.CloudOff,
                    title = stringResource(loadError),
                    body = null,
                    modifier = Modifier.testTag("trip_load_error"),
                ) {
                    Spacer(Modifier.height(12.dp))
                    SecondaryActionButton(text = stringResource(R.string.common_retry), onClick = onRetry, icon = Icons.Filled.Refresh)
                }
            }
            else -> Column(frame) { EmptyState(icon = Icons.Filled.SearchOff, title = stringResource(R.string.trip_not_found), body = null) }
        }
    }
}

@Composable
private fun TabletTripContent(
    trip: Trip,
    state: StopFlowUiState,
    onOpenNavigation: (GeoPoint, String?) -> Unit,
    onCopyTar: (String) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier,
) {
    // Only the stops and their states: which photos belong to a stop is the phone's business.
    val steps = remember(trip) { StopFlowBuilder.build(trip, null).steps }
    // A TAR countdown ticks every second on the device; otherwise the clock is read rarely (docs/26).
    val tick = rememberCurrentInstant(if (trip.stops.any { it.tar != null }) 1_000L else 30_000L)
    val now = tick.plus(state.clockOffset)
    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.CardGap), modifier = modifier) {
        Column(
            verticalArrangement = Arrangement.spacedBy(Dimens.CardGap),
            modifier = Modifier
                .weight(0.38f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState())
                .testTag("tablet_trip_summary"),
        ) {
            StatusUiBadge(trip.toStatusUi())
            if (state.stale) StaleBanner(state.refreshResult, state.lastUpdatedAt, onRetry)
            if (!state.isOnline) StatusBanner(stringResource(R.string.sync_offline_real), Icons.Filled.CloudOff, StatusTone.Warning)
            trip.orderNumber?.let { order ->
                SectionCard(modifier = Modifier.testTag("tablet_trip_order")) {
                    InfoRow(Icons.Filled.Receipt, stringResource(R.string.trip_order), order)
                }
            }
            TripFacts(trip)
            trip.instructions?.takeIf { it.isNotBlank() }?.let { instructions ->
                SectionCard(modifier = Modifier.testTag("tablet_trip_instructions")) {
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
            StatusBanner(
                message = stringResource(R.string.tablet_trip_phone_hint),
                icon = Icons.Filled.PhoneAndroid,
                tone = StatusTone.Neutral,
                modifier = Modifier.testTag("tablet_trip_phone_hint"),
            )
            if (trip.state.isTerminal) StatusBanner(stringResource(R.string.trip_closed), Icons.Filled.Info, StatusTone.Neutral)
        }
        Column(
            verticalArrangement = Arrangement.spacedBy(Dimens.CardGap),
            modifier = Modifier
                .weight(0.62f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState())
                .testTag("tablet_trip_stops"),
        ) {
            steps.forEach { step ->
                if (step.phase == StopPhase.CURRENT) {
                    TabletCurrentStop(step, now, onOpenNavigation, onCopyTar)
                } else {
                    TabletStopRow(step, onOpenNavigation)
                }
            }
        }
    }
}

/** The stop the truck drives to next: where it is and one large button that hands it to the navigation. */
@Composable
private fun TabletCurrentStop(
    step: StopStep,
    now: Instant,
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
                PrimaryActionButton(
                    text = stringResource(R.string.tablet_trip_start_navigation),
                    onClick = { onOpenNavigation(point, stop.locationName) },
                    icon = Icons.Filled.Navigation,
                    tone = ActionTone.Neutral,
                    modifier = Modifier.testTag(PRIMARY_ACTION_TAG),
                )
            } else {
                LocationMissing(Modifier.testTag("stop_location_missing_${stop.id}"))
            }
        }
    }
}

/** A finished or later stop. A later stop can be sent to the navigation too; a finished one only shows its state. */
@Composable
private fun TabletStopRow(step: StopStep, onOpenNavigation: (GeoPoint, String?) -> Unit) {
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
                    if (stop.locationName != null) {
                        stop.address?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.muted) }
                    }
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
        if (!done) {
            Spacer(Modifier.height(10.dp))
            val point = stop.coordinates
            if (point != null) {
                SecondaryActionButton(
                    text = stringResource(R.string.trip_navigation),
                    onClick = { onOpenNavigation(point, stop.locationName) },
                    icon = Icons.Filled.Navigation,
                    modifier = Modifier.testTag("stop_navigate_${stop.id}"),
                )
            } else {
                LocationMissing(Modifier.testTag("stop_location_missing_${stop.id}"))
            }
        }
    }
}
