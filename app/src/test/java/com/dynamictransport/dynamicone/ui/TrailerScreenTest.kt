package com.dynamictransport.dynamicone.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dynamictransport.dynamicone.core.design.theme.DynamicOneTheme
import com.dynamictransport.dynamicone.domain.model.ExecutionActionCode
import com.dynamictransport.dynamicone.domain.model.HeardTrailer
import com.dynamictransport.dynamicone.domain.model.TrailerSignal
import com.dynamictransport.dynamicone.domain.model.TripState
import com.dynamictransport.dynamicone.domain.model.TripWorkflow
import com.dynamictransport.dynamicone.feature.common.PRIMARY_ACTION_TAG
import com.dynamictransport.dynamicone.feature.trailer.ConfirmTrailerScreen
import com.dynamictransport.dynamicone.feature.trailer.ConfirmTrailerUiState
import com.dynamictransport.dynamicone.feature.tripdetail.TripDetailScreen
import com.dynamictransport.dynamicone.feature.tripdetail.TripDetailUiState
import com.dynamictransport.dynamicone.testing.testAction
import com.dynamictransport.dynamicone.testing.testExecution
import com.dynamictransport.dynamicone.testing.testTrailer
import com.dynamictransport.dynamicone.testing.testTrailerState
import com.dynamictransport.dynamicone.testing.testTrip
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class TrailerScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val selected = mutableListOf<String>()
    private var confirmed = 0
    private var trailerRequested = 0
    private val accepted = mutableListOf<String>()
    private var otherRequested = 0

    private val options = listOf(
        testTrailer("tr1", "WGM 45T2", "DYNA-120"),
        testTrailer("tr2", "WGM 88X1"),
    )

    private fun setTrailerScreen(state: ConfirmTrailerUiState) {
        composeRule.setContent {
            DynamicOneTheme(darkTheme = false) {
                ConfirmTrailerScreen(
                    state = state,
                    onBack = {},
                    onQueryChanged = {},
                    onSelect = { selected += it },
                    onConfirm = { confirmed++ },
                    onRetry = {},
                    onMessageShown = {},
                    onAcceptSuggestion = { accepted += it },
                    onChooseOther = { otherRequested++ },
                )
            }
        }
    }

    @Test
    fun theDriverPicksFromTheListAndOnlyThenCanConfirm() {
        setTrailerScreen(
            ConfirmTrailerUiState(
                loading = false,
                tripNo = "TRP-1",
                options = options,
                plannedId = "tr2",
                canConfirm = true,
            ),
        )

        composeRule.onNodeWithText("Which trailer is under your truck?").assertIsDisplayed()
        composeRule.onNodeWithText("WGM 45T2").assertIsDisplayed()
        // The planned trailer is marked, not preselected.
        composeRule.onNodeWithText("Planned").assertIsDisplayed()
        composeRule.onNodeWithTag(PRIMARY_ACTION_TAG).assertTextContains("Confirm the trailer")
        composeRule.onNodeWithTag(PRIMARY_ACTION_TAG).assertIsNotEnabled()

        composeRule.onNodeWithTag("trailer_option_tr1").performClick()
        assertEquals(listOf("tr1"), selected)
    }

    @Test
    fun anEmptyListSendsTheDriverToTheOfficeInsteadOfConfirming() {
        setTrailerScreen(ConfirmTrailerUiState(loading = false, tripNo = "TRP-1", canConfirm = true))

        composeRule.onNodeWithTag("trailer_none").assertIsDisplayed()
        composeRule.onNodeWithText("Call the office. The app cannot add a trailer.").assertIsDisplayed()
        composeRule.onNodeWithTag(PRIMARY_ACTION_TAG).assertDoesNotExist()
    }

    @Test
    fun aStartedTripShowsItsTrailerButCannotChangeIt() {
        setTrailerScreen(
            ConfirmTrailerUiState(
                loading = false,
                tripNo = "TRP-1",
                options = options,
                confirmedId = "tr1",
                selectedId = "tr1",
                canConfirm = false,
            ),
        )

        composeRule.onNodeWithTag("trailer_confirmed").assertIsDisplayed()
        composeRule.onNodeWithTag("trailer_locked").assertIsDisplayed()
        composeRule.onNodeWithTag(PRIMARY_ACTION_TAG).assertDoesNotExist()
        assertEquals(0, confirmed)
    }

    @Test
    fun theTripCannotStartBeforeTheTrailerIsConfirmed() {
        val blockedStart = testAction(ExecutionActionCode.START, "I started the trip", blockedByTrailer = true)
        composeRule.setContent {
            DynamicOneTheme(darkTheme = false) {
                TripDetailScreen(
                    state = TripDetailUiState(
                        loading = false,
                        trip = testTrip(state = TripState.ACCEPTED, workflow = TripWorkflow.TRIP_ACTIONS, serverAllowedActions = emptySet()),
                        execution = testExecution(actions = listOf(blockedStart), trailerConfirmationRequired = true),
                    ),
                    onBack = {},
                    onPrimaryAction = {},
                    onSecondaryAction = {},
                    onOpenDocuments = {},
                    onOpenNavigation = { _, _ -> },
                    onReportIncident = {},
                    onMessageShown = {},
                    onConfirmTrailer = { trailerRequested++ },
                )
            }
        }

        composeRule.onNodeWithTag("trailer_required").assertIsDisplayed()
        composeRule.onAllNodesWithText("I started the trip").assertCountEquals(0)
        composeRule.onNodeWithTag(PRIMARY_ACTION_TAG).assertTextContains("Select the trailer")

        composeRule.onNodeWithTag(PRIMARY_ACTION_TAG).performClick()
        assertEquals(1, trailerRequested)
    }

    @Test
    fun theConfirmedTrailerIsShownOnTheTripScreen() {
        composeRule.setContent {
            DynamicOneTheme(darkTheme = false) {
                TripDetailScreen(
                    state = TripDetailUiState(
                        loading = false,
                        trip = testTrip(state = TripState.ACCEPTED, workflow = TripWorkflow.TRIP_ACTIONS, serverAllowedActions = emptySet()),
                        execution = testExecution(actions = listOf(testAction(ExecutionActionCode.START, "I started the trip"))),
                        trailers = testTrailerState(confirmedTrailerId = "tr1", trailers = options),
                    ),
                    onBack = {},
                    onPrimaryAction = {},
                    onSecondaryAction = {},
                    onOpenDocuments = {},
                    onOpenNavigation = { _, _ -> },
                    onReportIncident = {},
                    onMessageShown = {},
                )
            }
        }

        composeRule.onNodeWithText("WGM 45T2 · DYNA-120").assertIsDisplayed()
        composeRule.onNodeWithTag(PRIMARY_ACTION_TAG).assertTextContains("I started the trip")
    }

    private fun heardState(plannedId: String?, choosingOther: Boolean = false) = ConfirmTrailerUiState(
        loading = false,
        tripNo = "TRP-1",
        options = options,
        plannedId = plannedId,
        canConfirm = true,
        heard = listOf(HeardTrailer(options[0], TrailerSignal.VERY_CLOSE), HeardTrailer(options[1], TrailerSignal.FAR)),
        suggestedId = "tr1",
        choosingOther = choosingOther,
    )

    @Test
    fun aHeardTrailerIsOneQuestionWithOneDominantAnswer() {
        setTrailerScreen(heardState(plannedId = "tr1"))

        composeRule.onNodeWithText("Is this the trailer behind your truck?").assertIsDisplayed()
        composeRule.onNodeWithTag("trailer_heard_plate").assertTextContains("WGM 45T2")
        // How near it was heard is words beside an icon, not a colour.
        composeRule.onNodeWithText("Very close · heard just now").assertIsDisplayed()
        composeRule.onNodeWithTag("trailer_heard_planned_same").assertIsDisplayed()
        composeRule.onNodeWithTag("trailer_list").assertDoesNotExist()

        composeRule.onNodeWithTag(PRIMARY_ACTION_TAG).assertTextContains("Yes, this trailer")
        composeRule.onNodeWithTag(PRIMARY_ACTION_TAG).performClick()
        assertEquals(listOf("tr1"), accepted)
        assertEquals(0, confirmed)

        composeRule.onNodeWithTag("trailer_other").assertTextContains("No, pick another trailer")
        composeRule.onNodeWithTag("trailer_other").performClick()
        assertEquals(1, otherRequested)
    }

    @Test
    fun aHeardTrailerThatIsNotThePlannedOneIsPointedOut() {
        setTrailerScreen(heardState(plannedId = "tr2"))

        composeRule.onNodeWithTag("trailer_heard_planned_other").assertIsDisplayed()
        composeRule.onNodeWithText("The office planned WGM 88X1 for this trip.", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("trailer_heard_planned_same").assertDoesNotExist()
    }

    @Test
    fun theListPutsTheHeardTrailersFirstWithHowNearTheyAre() {
        setTrailerScreen(heardState(plannedId = null, choosingOther = true))

        composeRule.onNodeWithTag("trailer_heard_question").assertDoesNotExist()
        composeRule.onNodeWithTag("trailer_heard_section").assertIsDisplayed()
        composeRule.onNodeWithText("Very close").assertIsDisplayed()
        composeRule.onNodeWithText("Far").assertIsDisplayed()
        composeRule.onNodeWithTag("trailer_none_heard").assertDoesNotExist()
        composeRule.onNodeWithTag(PRIMARY_ACTION_TAG).assertIsNotEnabled()

        composeRule.onNodeWithTag("trailer_option_tr2").performClick()
        assertEquals(listOf("tr2"), selected)
    }

    @Test
    fun aTripWithNothingHeardGoesStraightToTheListAndSaysSo() {
        setTrailerScreen(ConfirmTrailerUiState(loading = false, tripNo = "TRP-1", options = options, canConfirm = true))

        composeRule.onNodeWithTag("trailer_none_heard").assertIsDisplayed()
        composeRule.onNodeWithTag("trailer_heard_question").assertDoesNotExist()
        composeRule.onNodeWithTag("trailer_option_tr1").assertIsDisplayed()
    }
}
