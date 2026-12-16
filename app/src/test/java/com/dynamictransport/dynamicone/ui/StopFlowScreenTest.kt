package com.dynamictransport.dynamicone.ui

import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dynamictransport.dynamicone.core.design.theme.DynamicOneTheme
import com.dynamictransport.dynamicone.domain.model.DocumentSlotState
import com.dynamictransport.dynamicone.domain.model.DocumentType
import com.dynamictransport.dynamicone.domain.model.ExecutionActionCode
import com.dynamictransport.dynamicone.domain.model.RefreshResult
import com.dynamictransport.dynamicone.domain.model.StopActivity
import com.dynamictransport.dynamicone.domain.model.StopFlowBuilder
import com.dynamictransport.dynamicone.domain.model.StopStatus
import com.dynamictransport.dynamicone.domain.model.TripContainer
import com.dynamictransport.dynamicone.domain.model.TripExecution
import com.dynamictransport.dynamicone.domain.model.TripState
import com.dynamictransport.dynamicone.domain.model.TripStop
import com.dynamictransport.dynamicone.domain.model.TripWorkflow
import com.dynamictransport.dynamicone.feature.common.ACTION_BAR_TAG
import com.dynamictransport.dynamicone.feature.common.PRIMARY_ACTION_TAG
import com.dynamictransport.dynamicone.feature.tripdetail.STOP_STEPPER_TAG
import com.dynamictransport.dynamicone.feature.tripdetail.StopFlowScreen
import com.dynamictransport.dynamicone.feature.tripdetail.StopFlowUiState
import com.dynamictransport.dynamicone.testing.testAction
import com.dynamictransport.dynamicone.testing.testExecution
import com.dynamictransport.dynamicone.testing.testSlot
import com.dynamictransport.dynamicone.testing.testStop
import com.dynamictransport.dynamicone.testing.testTrip
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** docs/32: the trip as stops with their photos and one dominant button. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class StopFlowScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val photographed = mutableListOf<String>()
    private val completed = mutableListOf<String>()
    private var messagesOpened = 0

    private val pickup = testStop("s1", 1, StopActivity.PICKUP, "Antwerp MPET")
    private val load = testStop("s2", 2, StopActivity.LOAD, "Gent Volvo")
    private val deliver = testStop("s3", 3, StopActivity.DELIVER, "Antwerp PSA")

    private val containerPhoto = testSlot("Container:s1:c1", DocumentType.CONTAINER_PHOTO, DocumentSlotState.MISSING, stopId = "s1", containerId = "c1")
    private val slip = testSlot("Interchange:s1:c1", DocumentType.INTERCHANGE, DocumentSlotState.MISSING, stopId = "s1", containerId = "c1")
    private val other = testSlot("Other:trip:all", DocumentType.OTHER, DocumentSlotState.NOT_REQUIRED, required = false)
    private val completion = testAction(ExecutionActionCode.COMPLETE_STOP, "I picked up the container", "s1", "c1")

    private fun state(
        execution: TripExecution?,
        stops: List<TripStop> = listOf(pickup, load, deliver),
        tripState: TripState = TripState.STARTED,
        uploading: String? = null,
        refresh: RefreshResult? = RefreshResult.SUCCESS,
    ): StopFlowUiState {
        val trip = testTrip(
            state = tripState,
            workflow = TripWorkflow.TRIP_ACTIONS,
            serverAllowedActions = emptySet(),
            stops = stops,
            containers = listOf(TripContainer("c1", "MSKU 458921-7", null)),
        )
        return StopFlowUiState(
            loading = false,
            trip = trip,
            flow = StopFlowBuilder.build(trip, execution),
            execution = execution,
            refreshResult = refresh,
            uploadingSlotKey = uploading,
        )
    }

    private fun show(state: StopFlowUiState) {
        composeRule.setContent {
            DynamicOneTheme(darkTheme = false) {
                StopFlowScreen(
                    state = state,
                    onBack = {},
                    onPhotograph = { photographed += it },
                    onComplete = { completed += it },
                    onMessageShown = {},
                    onOpenMessages = { messagesOpened++ },
                )
            }
        }
    }

    @Test
    fun `the current stop lists its photos and the next photo is the one big button`() {
        show(state(testExecution(actions = listOf(completion.copy(canExecute = false, blockingDocumentSlots = listOf(containerPhoto.key, slip.key))), documents = listOf(slip, containerPhoto, other))))

        composeRule.onNodeWithTag("stop_current_s1").assertIsDisplayed()
        composeRule.onNodeWithText("Antwerp MPET").assertIsDisplayed()
        // Later stops are only a line each; nothing can be photographed there yet.
        composeRule.onNodeWithTag("stop_s2").performScrollTo().assertIsDisplayed()
        composeRule.onAllNodesWithTag("evidence_${slip.key}").assertCountEquals(1)

        composeRule.onNodeWithTag(PRIMARY_ACTION_TAG).assertHeightIsAtLeast(64.dp).performClick()
        assertEquals(listOf(containerPhoto.key), photographed)

        composeRule.onNodeWithTag("evidence_${slip.key}").performScrollTo().assertHasClickAction().assertHeightIsAtLeast(64.dp).performClick()
        assertEquals(listOf(containerPhoto.key, slip.key), photographed)
        assertEquals(emptyList<String>(), completed)
    }

    @Test
    fun `with every photo handed in done is the one button and the photos cannot be tapped by mistake`() {
        val handedIn = listOf(
            slip.copy(state = DocumentSlotState.PENDING_REVIEW, documentId = "d1"),
            containerPhoto.copy(state = DocumentSlotState.APPROVED, documentId = "d2"),
        )
        show(state(testExecution(actions = listOf(completion), documents = handedIn + other)))

        composeRule.onNodeWithTag("evidence_${slip.key}").performScrollTo().assertHasNoClickAction()
        composeRule.onNodeWithTag(PRIMARY_ACTION_TAG).assertIsDisplayed().performClick()
        assertEquals(listOf("s1"), completed)

        composeRule.onNodeWithTag("stop_flow_other").performScrollTo().performClick()
        assertEquals(listOf(other.key), photographed)
    }

    @Test
    fun `while a photo is uploading nothing else can be started`() {
        show(state(testExecution(actions = listOf(completion.copy(canExecute = false, blockingDocumentSlots = listOf(slip.key))), documents = listOf(slip, other)), uploading = slip.key))

        composeRule.onNodeWithTag(PRIMARY_ACTION_TAG).assertIsNotEnabled()
        composeRule.onNodeWithTag("stop_flow_other").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun `a rejected photo of a finished stop can be taken again and shows the reason`() {
        val rejected = slip.copy(state = DocumentSlotState.REJECTED, documentId = "d1", reviewNote = "Signature missing")
        val next = testAction(ExecutionActionCode.COMPLETE_STOP, "Container loading completed", "s2", "c1")
        show(state(testExecution(actions = listOf(next), documents = listOf(rejected)), stops = listOf(pickup.copy(status = StopStatus.COMPLETED), load, deliver)))

        composeRule.onNodeWithTag("evidence_${slip.key}").performScrollTo().assertTextContains("Signature missing", substring = true).performClick()
        assertEquals(listOf(slip.key), photographed)
    }

    @Test
    fun `while the plan is read there is no button and a failed read offers a retry`() {
        show(state(execution = null, tripState = TripState.ACCEPTED, refresh = null))
        composeRule.onNodeWithTag("stop_flow_plan_loading").assertIsDisplayed()
        composeRule.onAllNodesWithTag(PRIMARY_ACTION_TAG).assertCountEquals(0)
    }

    @Test
    fun `a failed plan read offers a retry`() {
        show(state(execution = null, tripState = TripState.ACCEPTED, refresh = RefreshResult.OFFLINE))
        composeRule.onNodeWithTag("stop_flow_plan_error").assertIsDisplayed()
        composeRule.onNodeWithTag(PRIMARY_ACTION_TAG).assertIsDisplayed()
    }

    @Test
    fun `a finished trip has no action area and the office can always be written to`() {
        show(
            state(
                testExecution(documents = emptyList()),
                stops = listOf(pickup, load, deliver).map { it.copy(status = StopStatus.COMPLETED) },
                tripState = TripState.FINISHED,
            ),
        )

        composeRule.onAllNodesWithTag(ACTION_BAR_TAG).assertCountEquals(0)
        composeRule.onNodeWithTag("tile_messages").performScrollTo().performClick()
        assertEquals(1, messagesOpened)
    }

    @Test
    fun `the stepper above the stops says how many are behind the driver`() {
        val stops = listOf(pickup.copy(status = StopStatus.COMPLETED), load.copy(status = StopStatus.EN_ROUTE), deliver)
        show(state(testExecution(actions = emptyList(), documents = listOf(other)), stops = stops))

        composeRule.onNodeWithTag(STOP_STEPPER_TAG).assertIsDisplayed().assertContentDescriptionEquals("Trip progress 1 / 3")
        composeRule.onNodeWithTag("stop_current_s2").assertIsDisplayed()
    }

    @Test
    fun `a trip with one stop has no stepper`() {
        show(state(testExecution(actions = listOf(completion), documents = listOf(other)), stops = listOf(pickup)))

        composeRule.onNodeWithTag("stop_current_s1").assertIsDisplayed()
        composeRule.onNodeWithTag(STOP_STEPPER_TAG).assertDoesNotExist()
    }
}
