package com.dynamictransport.dynamicone.feature.tripdetail

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.LocalShipping
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.core.design.theme.DriverTheme
import com.dynamictransport.dynamicone.domain.model.StopPhase

const val STOP_STEPPER_TAG = "stop_stepper"

/**
 * The whole trip in one line above the stop cards: a tick for each stop behind the driver, the truck on the
 * current one and a number for those ahead. It only shows where the driver is; the cards below carry the detail.
 */
@Composable
fun StopStepper(phases: List<StopPhase>, modifier: Modifier = Modifier) {
    val colors = DriverTheme.colors
    val done = phases.count { it == StopPhase.DONE }
    val description = stringResource(R.string.trip_progress) + " " + stringResource(R.string.value_fraction, done, phases.size)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 6.dp)
            .testTag(STOP_STEPPER_TAG)
            .clearAndSetSemantics { contentDescription = description },
    ) {
        phases.forEachIndexed { index, phase ->
            if (index > 0) {
                // The line into a stop is filled once the stop before it is done.
                val reached = phases[index - 1] == StopPhase.DONE
                Box(
                    Modifier
                        .weight(1f)
                        .padding(horizontal = 6.dp)
                        .height(4.dp)
                        .background(if (reached) colors.action else MaterialTheme.colorScheme.outlineVariant, CircleShape),
                )
            }
            when (phase) {
                StopPhase.DONE -> Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(32.dp)
                        .background(colors.action, CircleShape),
                ) {
                    Icon(Icons.Filled.Check, contentDescription = null, tint = colors.onAction, modifier = Modifier.size(20.dp))
                }

                StopPhase.CURRENT -> Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(40.dp)
                        .background(colors.accentContainer, CircleShape)
                        .padding(4.dp)
                        .background(colors.accent, CircleShape),
                ) {
                    Icon(
                        Icons.Filled.LocalShipping,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.surfaceContainerLowest,
                        modifier = Modifier.size(20.dp),
                    )
                }

                StopPhase.UPCOMING -> Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(32.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainerLowest, CircleShape)
                        .border(2.dp, MaterialTheme.colorScheme.outline, CircleShape),
                ) {
                    Text((index + 1).toString(), style = MaterialTheme.typography.labelMedium, color = colors.muted)
                }
            }
        }
    }
}
