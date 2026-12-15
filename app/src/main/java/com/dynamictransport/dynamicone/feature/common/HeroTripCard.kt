package com.dynamictransport.dynamicone.feature.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.LocalShipping
import androidx.compose.material.icons.filled.LocationOff
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.core.design.component.cardShadow
import com.dynamictransport.dynamicone.core.design.theme.Dimens
import com.dynamictransport.dynamicone.core.design.theme.DriverTheme
import com.dynamictransport.dynamicone.domain.model.StopStatus
import com.dynamictransport.dynamicone.domain.model.SyncState
import com.dynamictransport.dynamicone.domain.model.Trip

const val HERO_TRIP_PROGRESS_TAG = "trip_card_progress"

/**
 * The trip of the moment on the home screen: the same facts as [TripSummaryCard], drawn as the one dark card
 * that is read first, with the route as a line from the first to the last stop and the stops done so far.
 */
@Composable
fun HeroTripCard(
    trip: Trip,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DriverTheme.colors
    val locale = currentLocale()
    val shape = RoundedCornerShape(Dimens.HeroCorner)
    Surface(
        onClick = onClick,
        shape = shape,
        color = colors.hero,
        contentColor = colors.onHero,
        modifier = modifier
            .fillMaxWidth()
            .cardShadow(shape, elevation = 10.dp)
            .testTag("trip_card_${trip.id}"),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = trip.tripNo,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onHeroMuted,
                    modifier = Modifier.weight(1f),
                )
                StatusUiBadge(trip.toStatusUi())
            }
            HeroRoute(trip)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                trip.nextStop?.takeIf { !trip.state.isTerminal }?.let { next ->
                    HeroFact(
                        Icons.Filled.Place,
                        stringResource(R.string.trip_next_stop_value, next.name ?: stringResource(R.string.value_unknown)),
                    )
                    if (next.coordinates == null) {
                        HeroFact(
                            icon = Icons.Filled.LocationOff,
                            text = stringResource(R.string.location_missing),
                            modifier = Modifier.testTag("trip_card_location_missing_${trip.id}"),
                        )
                    }
                }
                trip.plannedStartAt?.let { HeroFact(Icons.Filled.Schedule, DriverFormats.dayTime(it, locale)) }
                // This trip's vehicle, which can differ from the driver's assigned vehicle.
                vehicleLabel(trip.vehicleCompanyCode, trip.vehiclePlate)?.let {
                    HeroFact(Icons.Filled.LocalShipping, it, Modifier.testTag("trip_card_vehicle_${trip.id}"))
                }
                trip.containerNo?.let { HeroFact(Icons.Filled.Inventory2, it) }
            }
            HeroProgress(trip)
            if (trip.syncState != SyncState.SYNCED) SyncStateBadge(trip.syncState)
        }
    }
}

/** First and last stop joined by a dashed line; one line of text when only one end is known. */
@Composable
private fun HeroRoute(trip: Trip) {
    val colors = DriverTheme.colors
    val ends = trip.routeEnds()
    if (ends == null) {
        Text(text = trip.singleTitle(), style = MaterialTheme.typography.titleLarge)
    } else {
        TripRouteLines(ends.first, ends.second, ring = colors.heroProgress, line = colors.onHeroMuted, endMark = colors.onHero)
    }
}

@Composable
private fun HeroFact(icon: ImageVector, text: String, modifier: Modifier = Modifier) {
    val colors = DriverTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .background(colors.heroInset, RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Icon(icon, contentDescription = null, tint = colors.onHeroMuted, modifier = Modifier.size(18.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** One segment per stop, filled for the stops that are behind the driver. Left out while the stops are not loaded. */
@Composable
private fun HeroProgress(trip: Trip) {
    val stops = trip.stops
    if (stops.size < 2 || trip.state.isTerminal) return
    val colors = DriverTheme.colors
    val done = stops.count { it.status == StopStatus.COMPLETED || it.status == StopStatus.SKIPPED }
    val label = stringResource(R.string.trip_progress)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .testTag(HERO_TRIP_PROGRESS_TAG)
            .semantics(mergeDescendants = true) { contentDescription = "$label $done/${stops.size}" },
    ) {
        Text(
            text = stringResource(R.string.value_fraction, done, stops.size),
            style = MaterialTheme.typography.labelMedium,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
            stops.forEachIndexed { index, _ ->
                Box(
                    Modifier
                        .weight(1f)
                        .height(6.dp)
                        .background(if (index < done) colors.heroProgress else colors.heroTrack, CircleShape),
                )
            }
        }
    }
}
