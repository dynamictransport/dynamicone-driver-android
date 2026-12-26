package com.dynamictransport.dynamicone.feature.help

import androidx.lifecycle.SavedStateHandle
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.domain.model.HelpVideoEntry
import com.dynamictransport.dynamicone.domain.model.HelpVideoFile
import com.dynamictransport.dynamicone.domain.model.RefreshResult
import com.dynamictransport.dynamicone.testing.FakeHelpVideoRepository
import com.dynamictransport.dynamicone.testing.MainDispatcherRule
import com.dynamictransport.dynamicone.testing.helpVideo
import com.dynamictransport.dynamicone.testing.keepCollecting
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class HelpViewModelsTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repository = FakeHelpVideoRepository()
    private val tripFlow = helpVideo("trip-flow")
    private val loginHome = helpVideo("login-home", title = "Sign in and home")

    @Test
    fun `the profile offers help only once the server named a video`() = runTest {
        val viewModel = HelpEntryViewModel(repository)
        keepCollecting(viewModel.available)
        assertFalse(viewModel.available.value)

        repository.onRefresh = listOf(HelpVideoEntry(tripFlow, HelpVideoFile.NotDownloaded))
        viewModel.refresh()

        assertEquals(1, repository.reads)
        assertTrue(viewModel.available.value)
    }

    @Test
    fun `a visit reads the list and downloads what is not on the phone, one after the other`() = runTest {
        repository.onRefresh = listOf(
            HelpVideoEntry(tripFlow, HelpVideoFile.Ready("/files/a.mp4")),
            HelpVideoEntry(loginHome, HelpVideoFile.NotDownloaded),
        )
        val viewModel = HelpVideosViewModel(repository)
        keepCollecting(viewModel.uiState)

        viewModel.refresh()

        assertEquals(listOf("login-home"), repository.downloads)
        val videos = viewModel.uiState.value.videos.data!!
        assertTrue(videos.all { it.file is HelpVideoFile.Ready })
        assertFalse(viewModel.uiState.value.refreshing)
    }

    @Test
    fun `a download that failed is not repeated by itself but by a tap`() = runTest {
        repository.entries.value = listOf(HelpVideoEntry(tripFlow, HelpVideoFile.Failed(RefreshResult.OFFLINE)))
        val viewModel = HelpVideosViewModel(repository)
        keepCollecting(viewModel.uiState)

        viewModel.refresh()
        assertTrue(repository.downloads.isEmpty())

        viewModel.onDownload("trip-flow")
        assertEquals(listOf("trip-flow"), repository.downloads)
    }

    @Test
    fun `videos on the phone are shown although the list could not be read`() = runTest {
        repository.entries.value = listOf(HelpVideoEntry(tripFlow, HelpVideoFile.Ready("/files/a.mp4")))
        repository.refreshResult = RefreshResult.OFFLINE
        val viewModel = HelpVideosViewModel(repository)
        keepCollecting(viewModel.uiState)

        viewModel.refresh()

        val part = viewModel.uiState.value.videos
        assertEquals(listOf("trip-flow"), part.data?.map { it.video.id })
        assertNull(part.error)
        assertFalse(part.stale)
    }

    @Test
    fun `nothing on the phone and no connection reads as a failure, not as no videos`() = runTest {
        repository.refreshResult = RefreshResult.OFFLINE
        val viewModel = HelpVideosViewModel(repository)
        keepCollecting(viewModel.uiState)

        viewModel.refresh()

        assertNull(viewModel.uiState.value.videos.data)
        assertEquals(R.string.refresh_offline, viewModel.uiState.value.videos.error)
    }

    @Test
    fun `an empty answer from the server is shown as no videos`() = runTest {
        val viewModel = HelpVideosViewModel(repository)
        keepCollecting(viewModel.uiState)

        viewModel.refresh()

        assertEquals(emptyList<HelpVideoEntry>(), viewModel.uiState.value.videos.data)
    }

    @Test
    fun `the player shows the downloaded video it was opened for`() = runTest {
        repository.entries.value = listOf(
            HelpVideoEntry(tripFlow, HelpVideoFile.Ready("/files/a.mp4")),
            HelpVideoEntry(loginHome, HelpVideoFile.NotDownloaded),
        )
        val ready = HelpPlayerViewModel(SavedStateHandle(mapOf(HELP_VIDEO_ID_ARG to "trip-flow")), repository)
        val missing = HelpPlayerViewModel(SavedStateHandle(mapOf(HELP_VIDEO_ID_ARG to "login-home")), repository)
        val unknown = HelpPlayerViewModel(SavedStateHandle(mapOf(HELP_VIDEO_ID_ARG to "gone")), repository)
        keepCollecting(ready.uiState)
        keepCollecting(missing.uiState)
        keepCollecting(unknown.uiState)

        assertEquals("/files/a.mp4", ready.uiState.value.path)
        assertEquals("Trip flow", ready.uiState.value.video?.title)
        assertTrue(missing.uiState.value.loaded)
        assertNull(missing.uiState.value.path)
        assertNull(unknown.uiState.value.video)
    }
}
