package com.dynamictransport.dynamicone.feature.tripdetail

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dynamictransport.dynamicone.core.design.theme.DynamicOneTheme
import com.dynamictransport.dynamicone.domain.model.GeoPoint
import com.dynamictransport.dynamicone.domain.model.StopActivity
import com.dynamictransport.dynamicone.domain.model.StopStatus
import com.dynamictransport.dynamicone.domain.model.TripContainer
import com.dynamictransport.dynamicone.domain.model.TripState
import com.dynamictransport.dynamicone.domain.model.TripWorkflow
import com.dynamictransport.dynamicone.feature.common.PRIMARY_ACTION_TAG
import com.dynamictransport.dynamicone.testing.testAction
import com.dynamictransport.dynamicone.testing.testExecution
import com.dynamictransport.dynamicone.testing.testSlot
import com.dynamictransport.dynamicone.testing.testStop
import com.dynamictransport.dynamicone.testing.testTrip
import com.dynamictransport.dynamicone.domain.model.DocumentSlotState
import com.dynamictransport.dynamicone.domain.model.DocumentType
import com.dynamictransport.dynamicone.domain.model.ExecutionActionCode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The trip on the tablet in the truck: it shows the trip and hands a stop to the navigation, and offers no
 * photo and no step, whatever the server plan lists (owner decision 17.12.2026).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "tr-sw640dp-w1024dp-h640dp-land-mdpi")
class TabletTripScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val pickup = testStop("s1", 1, StopActivity.PICKUP, "DCT Gdańsk", StopStatus.COMPLETED)
    private val load = testStop("s2", 2, StopActivity.LOAD, "Fabryka Mebli Toruń", coordinates = GeoPoint(53.0138, 18.5984))
    private val deliver = testStop("s3", 3, StopActivity.DELIVER, "BCT Gdynia", coordinates = GeoPoint(54.5412, 18.5107))
    private val unknown = testStop("s4", 4, StopActivity.EMPTY_RETURN, "Depo", coordinates = null)

    private val trip = testTrip(
        state = TripState.STARTED,
        workflow = TripWorkflow.TRIP_ACTIONS,
        stops = listOf(pickup, load, deliver, unknown),
        containers = listOf(TripContainer("c1", "MSKU 123456 7", null), TripContainer("c2", "TCLU 765432 1", null)),
    )

    /** A plan that, on the phone, would ask for a photo and offer the completion of the stop. */
    private val state = StopFlowUiState(
        loading = false,
        trip = trip,
        execution = testExecution(
            actions = listOf(testAction(ExecutionActionCode.COMPLETE_STOP, stopId = "s2")),
            documents = listOf(testSlot("Cmr:trip:all", DocumentType.CMR, DocumentSlotState.MISSING)),
        ),
    )

    private val navigated = mutableListOf<Pair<GeoPoint, String?>>()

    private fun show(shown: StopFlowUiState = state) {
        composeRule.setContent {
            DynamicOneTheme(darkTheme = false) {
                TabletTripScreen(
                    state = shown,
                    onBack = {},
                    onOpenNavigation = { point, label -> navigated += point to label },
                    onCopyTar = {},
                    onRetry = {},
                    onMessageShown = {},
                )
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun `the current stop starts the navigation and nothing asks for a photo or a step`() {
        show()

        composeRule.onNodeWithTag("stop_current_s2").assertExists()
        composeRule.onNodeWithTag("tablet_trip_phone_hint").assertExists()
        composeRule.onAllNodes(hasText("TAMAMLADIM", ignoreCase = true)).assertCountEquals(0)
        composeRule.onAllNodesWithTag("evidence_Cmr:trip:all").assertCountEquals(0)
        composeRule.onAllNodesWithTag("stop_flow_other").assertCountEquals(0)
        composeRule.onAllNodesWithTag("tile_messages").assertCountEquals(0)

        composeRule.onNodeWithTag(PRIMARY_ACTION_TAG).performClick()
        assertEquals(listOf(GeoPoint(53.0138, 18.5984) to "Fabryka Mebli Toruń"), navigated)
        snapshot()
    }

    @Test
    fun `a later stop can be sent to the navigation, a finished one and one without coordinates cannot`() {
        show()

        composeRule.onNodeWithTag("stop_navigate_s3").performClick()
        assertEquals(listOf(GeoPoint(54.5412, 18.5107) to "BCT Gdynia"), navigated)
        composeRule.onAllNodesWithTag("stop_navigate_s1").assertCountEquals(0)
        composeRule.onAllNodesWithTag("stop_navigate_s4").assertCountEquals(0)
        composeRule.onNodeWithTag("stop_location_missing_s4").assertExists()
    }

    @Test
    fun `a trip that is still loading shows progress instead of an empty plan`() {
        show(StopFlowUiState(loading = true))

        composeRule.onNodeWithTag("trip_loading").assertExists()
        composeRule.onAllNodesWithTag(PRIMARY_ACTION_TAG).assertCountEquals(0)
    }

    /** Writes the screen as a picture when `TABLET_TRIP_SHOT` names a file; for showing the design, not a check. */
    private fun snapshot() {
        val target = System.getenv("TABLET_TRIP_SHOT")?.takeIf { it.isNotBlank() } ?: return
        File(target).outputStream().use { composeRule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
