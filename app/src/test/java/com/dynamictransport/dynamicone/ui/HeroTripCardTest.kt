package com.dynamictransport.dynamicone.ui

import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dynamictransport.dynamicone.core.design.theme.DynamicOneTheme
import com.dynamictransport.dynamicone.domain.model.StopActivity
import com.dynamictransport.dynamicone.domain.model.StopStatus
import com.dynamictransport.dynamicone.domain.model.Trip
import com.dynamictransport.dynamicone.domain.model.TripState
import com.dynamictransport.dynamicone.feature.common.HERO_TRIP_PROGRESS_TAG
import com.dynamictransport.dynamicone.feature.common.HeroTripCard
import com.dynamictransport.dynamicone.testing.testStop
import com.dynamictransport.dynamicone.testing.testTrip
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The home screen's trip card: route from first to last stop, the trip's facts and the stops done so far. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class HeroTripCardTest {

    @get:Rule
    val composeRule = createComposeRule()

    private var opened = 0

    private fun setCard(trip: Trip, dark: Boolean = false) {
        composeRule.setContent {
            DynamicOneTheme(darkTheme = dark) {
                HeroTripCard(trip = trip, onClick = { opened++ })
            }
        }
    }

    @Test
    fun showsBothEndsOfTheRouteAndTheTripFacts() {
        val trip = testTrip(state = TripState.STARTED)
        setCard(trip)

        composeRule.onNodeWithText("Rotterdam ECT Delta").assertIsDisplayed()
        composeRule.onNodeWithText("Düsseldorf Reisholz").assertIsDisplayed()
        composeRule.onNodeWithText(trip.tripNo).assertIsDisplayed()
        composeRule.onNodeWithText("MSKU 458921-7").assertIsDisplayed()
        composeRule.onNodeWithTag("trip_card_vehicle_${trip.id}", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun theWholeCardOpensTheTrip() {
        val trip = testTrip(state = TripState.STARTED)
        setCard(trip)

        composeRule.onNodeWithTag("trip_card_${trip.id}").assertHasClickAction().performClick()

        assertEquals(1, opened)
    }

    @Test
    fun progressCountsTheStopsBehindTheDriver() {
        val trip = testTrip(
            state = TripState.STARTED,
            stops = listOf(
                testStop("s1", 1, StopActivity.PICKUP, "Rotterdam ECT Delta", StopStatus.COMPLETED),
                testStop("s2", 2, StopActivity.DELIVER, "Duisburg", StopStatus.SKIPPED),
                testStop("s3", 3, StopActivity.EMPTY_RETURN, "Düsseldorf Reisholz", StopStatus.EN_ROUTE),
            ),
        )
        setCard(trip)

        composeRule.onNodeWithTag(HERO_TRIP_PROGRESS_TAG, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(HERO_TRIP_PROGRESS_TAG, useUnmergedTree = true).assertContentDescriptionEquals("Trip progress 2/3")
        composeRule.onNodeWithText("2 / 3", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun noProgressWhileTheStopsAreNotLoaded() {
        setCard(testTrip(state = TripState.STARTED))

        composeRule.onNodeWithTag(HERO_TRIP_PROGRESS_TAG, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun noProgressOnAFinishedTrip() {
        val trip = testTrip(
            state = TripState.FINISHED,
            stops = listOf(
                testStop("s1", 1, StopActivity.PICKUP, "Rotterdam ECT Delta", StopStatus.COMPLETED),
                testStop("s2", 2, StopActivity.DELIVER, "Düsseldorf Reisholz", StopStatus.COMPLETED),
            ),
        )
        setCard(trip, dark = true)

        composeRule.onNodeWithTag(HERO_TRIP_PROGRESS_TAG, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("Düsseldorf Reisholz").assertIsDisplayed()
    }
}
