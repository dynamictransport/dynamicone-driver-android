package com.dynamictransport.dynamicone.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.core.design.theme.DynamicOneTheme
import com.dynamictransport.dynamicone.domain.model.AppModule
import com.dynamictransport.dynamicone.domain.model.HelpVideoEntry
import com.dynamictransport.dynamicone.domain.model.HelpVideoFile
import com.dynamictransport.dynamicone.domain.model.RefreshResult
import com.dynamictransport.dynamicone.domain.model.UserProfile
import com.dynamictransport.dynamicone.feature.help.HelpPlayerControls
import com.dynamictransport.dynamicone.feature.help.HelpPlayerScreen
import com.dynamictransport.dynamicone.feature.help.HelpPlayerUiState
import com.dynamictransport.dynamicone.feature.help.HelpVideosScreen
import com.dynamictransport.dynamicone.feature.help.HelpVideosUiState
import com.dynamictransport.dynamicone.feature.personnelfiles.LoadedPart
import com.dynamictransport.dynamicone.feature.profile.ProfileScreen
import com.dynamictransport.dynamicone.feature.profile.ProfileUiState
import com.dynamictransport.dynamicone.testing.helpVideo
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-w411dp-h891dp")
class HelpScreensTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val played = mutableListOf<String>()
    private val downloaded = mutableListOf<String>()
    private var retries = 0
    private var helpOpened = 0

    private fun setList(state: HelpVideosUiState) {
        composeRule.setContent {
            DynamicOneTheme(darkTheme = false) {
                HelpVideosScreen(state = state, onBack = {}, onPlay = { played += it }, onDownload = { downloaded += it }, onRetry = { retries++ })
            }
        }
    }

    private fun assertShows(tag: String, text: String) {
        composeRule.onNode(hasTestTag(tag).and(hasAnyDescendant(hasText(text, substring = true))), useUnmergedTree = true).assertExists()
    }

    @Test
    fun aDownloadedVideoPlaysAndTheOthersSayWhereTheyStand() {
        setList(
            HelpVideosUiState(
                LoadedPart(
                    listOf(
                        HelpVideoEntry(helpVideo("ready"), HelpVideoFile.Ready("/files/a.mp4")),
                        HelpVideoEntry(helpVideo("waiting"), HelpVideoFile.NotDownloaded),
                        HelpVideoEntry(helpVideo("moving"), HelpVideoFile.Downloading(0.4f)),
                        HelpVideoEntry(helpVideo("failed"), HelpVideoFile.Failed(RefreshResult.OFFLINE)),
                    ),
                ),
            ),
        )

        assertShows("help_video_ready", "Ready to watch · 2:15")
        assertShows("help_video_waiting", "Tap to download")
        assertShows("help_video_moving", "Downloading… 40%")
        assertShows("help_video_failed", "Could not download")

        composeRule.onNodeWithTag("help_video_ready").performClick()
        composeRule.onNodeWithTag("help_video_waiting").performClick()
        composeRule.onNodeWithTag("help_video_moving").performClick()
        composeRule.onNodeWithTag("help_video_failed").performClick()

        assertEquals(listOf("ready"), played)
        assertEquals(listOf("waiting", "failed"), downloaded)
    }

    @Test
    fun withoutAnyVideoTheListSaysSoAndAFailedReadOffersARetry() {
        setList(HelpVideosUiState(LoadedPart(emptyList())))
        composeRule.onNodeWithTag("help_none").assertIsDisplayed()
    }

    @Test
    fun aFailedReadWithNothingOnThePhoneOffersARetry() {
        setList(HelpVideosUiState(LoadedPart(data = null, error = R.string.refresh_offline)))

        composeRule.onNodeWithTag("help_error").assertIsDisplayed()
        composeRule.onNodeWithText("Retry").performClick()
        assertEquals(1, retries)
    }

    @Test
    fun theStepUnderThePictureAndTheStepButtonsFollowThePosition() {
        val video = helpVideo()
        var previous = 0
        var next = 0
        var toggles = 0
        composeRule.setContent {
            DynamicOneTheme(darkTheme = false) {
                HelpPlayerControls(video, stepIndex = 0, playing = true, ended = false, onPrevious = { previous++ }, onNext = { next++ }, onPlayPause = { toggles++ })
            }
        }

        assertShows("help_player_step", "Step 1 / 3")
        assertShows("help_player_step", "Open the trip")
        composeRule.onNodeWithText("Pause").assertIsDisplayed()
        composeRule.onNodeWithTag("help_player_previous").assertIsNotEnabled()
        composeRule.onNodeWithTag("help_player_next").assertIsEnabled().performClick()
        composeRule.onNodeWithTag("help_player_play").performClick()

        assertEquals(0, previous)
        assertEquals(1, next)
        assertEquals(1, toggles)
    }

    @Test
    fun atTheEndTheMainButtonOffersToWatchAgain() {
        composeRule.setContent {
            DynamicOneTheme(darkTheme = false) {
                HelpPlayerControls(helpVideo(), stepIndex = 2, playing = false, ended = true, onPrevious = {}, onNext = {}, onPlayPause = {})
            }
        }

        composeRule.onNodeWithText("Watch again").assertIsDisplayed()
        composeRule.onNodeWithTag("help_player_next").assertIsNotEnabled()
        composeRule.onNodeWithTag("help_player_previous").assertIsEnabled()
    }

    @Test
    fun aVideoThatIsNotOnThePhoneIsNotPlayed() {
        composeRule.setContent {
            DynamicOneTheme(darkTheme = false) {
                HelpPlayerScreen(HelpPlayerUiState(loaded = true, video = helpVideo(), path = null), onBack = {})
            }
        }

        composeRule.onNodeWithTag("help_player_unavailable").assertIsDisplayed()
        composeRule.onNodeWithTag("help_player_video").assertDoesNotExist()
    }

    private fun setProfile(helpAvailable: Boolean) {
        val modules = setOf(AppModule.DRIVER)
        composeRule.setContent {
            DynamicOneTheme(darkTheme = false) {
                ProfileScreen(
                    state = ProfileUiState(profile = UserProfile("user-1", "Anna Nowak", null, null, modules, null), modules = modules, versionName = "1.0"),
                    helpAvailable = helpAvailable,
                    onOpenHelp = { helpOpened++ },
                    onRetryAll = {},
                    onAcknowledgeFailure = {},
                    onLogoutRequested = {},
                    onLogoutConfirmed = {},
                    onLogoutDismissed = {},
                    onSimulateOfflineChanged = {},
                    onResetDemoData = {},
                    onRetryAssignedVehicle = {},
                )
            }
        }
    }

    @Test
    fun theProfileOffersHelpOnlyWhenTheServerHasAVideo() {
        setProfile(helpAvailable = true)

        composeRule.onNodeWithTag("profile_help").performScrollTo().performClick()
        assertEquals(1, helpOpened)
    }

    @Test
    fun withoutVideosTheProfileHasNoHelpEntry() {
        setProfile(helpAvailable = false)

        composeRule.onNodeWithTag("profile_help").assertDoesNotExist()
    }
}
