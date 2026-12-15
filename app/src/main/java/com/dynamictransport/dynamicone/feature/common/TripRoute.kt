package com.dynamictransport.dynamicone.feature.common

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.domain.model.Trip

/** First and last stop of the plan when both are known and differ; the Driver API list has no placeholder places. */
fun Trip.routeEnds(): Pair<String, String>? {
    val start = origin?.name ?: pickupName
    val end = destination?.name ?: deliveryName
    return if (start != null && end != null && start != end) start to end else null
}

/** What names the trip when it has no route to draw. */
fun Trip.singleTitle(): String = origin?.name ?: pickupName ?: destination?.name ?: deliveryName ?: orderNumber ?: tripNo

/**
 * A route as two lines: a ring for the first stop, a dashed line, a square for the last one. Read aloud as
 * "first → last".
 */
@Composable
fun TripRouteLines(
    start: String,
    end: String,
    ring: Color,
    line: Color,
    endMark: Color,
    modifier: Modifier = Modifier,
) {
    val route = stringResource(R.string.trip_route, start, end)
    Row(
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier
            .height(IntrinsicSize.Min)
            .semantics(mergeDescendants = true) { contentDescription = route },
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .width(16.dp)
                .fillMaxHeight()
                .padding(vertical = 6.dp),
        ) {
            Box(
                Modifier
                    .size(14.dp)
                    .border(3.dp, ring, CircleShape),
            )
            Canvas(
                Modifier
                    .weight(1f)
                    .width(2.dp)
                    .padding(vertical = 4.dp),
            ) {
                drawLine(
                    color = line,
                    start = Offset(size.width / 2, 0f),
                    end = Offset(size.width / 2, size.height),
                    strokeWidth = size.width,
                    cap = StrokeCap.Round,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 5.dp.toPx())),
                )
            }
            Box(
                Modifier
                    .size(14.dp)
                    .background(endMark, RoundedCornerShape(4.dp)),
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.weight(1f)) {
            Text(start, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(end, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
