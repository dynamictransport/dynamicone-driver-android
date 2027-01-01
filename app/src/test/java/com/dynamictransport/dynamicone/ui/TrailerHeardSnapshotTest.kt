package com.dynamictransport.dynamicone.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dynamictransport.dynamicone.core.design.theme.DynamicOneTheme
import com.dynamictransport.dynamicone.domain.model.HeardTrailer
import com.dynamictransport.dynamicone.domain.model.TrailerSignal
import com.dynamictransport.dynamicone.feature.common.PRIMARY_ACTION_TAG
import com.dynamictransport.dynamicone.feature.trailer.ConfirmTrailerScreen
import com.dynamictransport.dynamicone.feature.trailer.ConfirmTrailerUiState
import com.dynamictransport.dynamicone.testing.testTrailer
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The heard trailer question and the list behind it, in Turkish on a phone and on the vehicle tablet (docs/20).
 * With `TRAILER_SHOT_DIR` set, every screen is also written there as a PNG for a look at it.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrailerHeardSnapshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val options = listOf(
        testTrailer("tr1", "PZ5T390", "Dyna202"),
        testTrailer("tr2", "PZ8W605", "Dyna231"),
        testTrailer("tr3", "PZ5T391", "Dyna203"),
        testTrailer("tr4", "OP 06 DB", "Dyna118"),
        testTrailer("tr5", "OR 22 PF", "Dyna124"),
        testTrailer("tr6", "OT 10 JY", "Dyna140"),
        testTrailer("tr7", "OT 13 JY", "Dyna141"),
        testTrailer("tr8", "PZ8L072", "Dyna188"),
    )

    private val heard = listOf(HeardTrailer(options[0], TrailerSignal.VERY_CLOSE), HeardTrailer(options[1], TrailerSignal.CLOSE))

    private fun state(plannedId: String, heard: List<HeardTrailer> = this.heard, choosingOther: Boolean = false, selectedId: String? = null) =
        ConfirmTrailerUiState(
            loading = false,
            tripNo = "TRP-261245",
            options = options,
            plannedId = plannedId,
            canConfirm = true,
            heard = heard,
            suggestedId = heard.firstOrNull()?.option?.id,
            choosingOther = choosingOther,
            selectedId = selectedId,
        )

    private fun show(state: ConfirmTrailerUiState, name: String) {
        composeRule.setContent {
            DynamicOneTheme(darkTheme = false) {
                ConfirmTrailerScreen(state = state, onBack = {}, onQueryChanged = {}, onSelect = {}, onConfirm = {}, onRetry = {}, onMessageShown = {})
            }
        }
        composeRule.onNodeWithTag(PRIMARY_ACTION_TAG).assertIsDisplayed()
        val directory = System.getenv("TRAILER_SHOT_DIR")?.takeIf { it.isNotBlank() } ?: return
        File(directory).mkdirs()
        File(directory, "$name.png").outputStream().use {
            composeRule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test
    @Config(qualifiers = "tr-w411dp-h891dp-xhdpi")
    fun phoneAsksAboutTheHeardTrailer() {
        show(state(plannedId = "tr1"), "phone-question")
        composeRule.onNodeWithTag("trailer_heard_planned_same").assertIsDisplayed()
        composeRule.onNodeWithTag("trailer_other").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "tr-w411dp-h891dp-xhdpi")
    fun phoneListsTheHeardTrailersFirst() {
        show(state(plannedId = "tr3", choosingOther = true, selectedId = "tr2"), "phone-list")
        composeRule.onNodeWithTag("trailer_heard_section").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "tr-w411dp-h891dp-xhdpi")
    fun phoneWithNothingHeardShowsTheList() {
        show(state(plannedId = "tr3", heard = emptyList()), "phone-none-heard")
        composeRule.onNodeWithTag("trailer_none_heard").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "tr-sw600dp-w1024dp-h600dp-land-hdpi")
    fun tabletAsksAboutAHeardTrailerThatWasNotPlanned() {
        show(state(plannedId = "tr3", heard = listOf(heard[1])), "tablet-question")
        composeRule.onNodeWithTag("trailer_heard_planned_other").assertIsDisplayed()
        // Both answers stay on the screen of the vehicle tablet, lying on its side.
        composeRule.onNodeWithTag("trailer_other").assertIsDisplayed()
    }
}
