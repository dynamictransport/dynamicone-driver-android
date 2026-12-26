package com.dynamictransport.dynamicone.feature.help

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Downloading
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.outlined.OndemandVideo
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.core.design.component.ClickableCard
import com.dynamictransport.dynamicone.core.design.component.DriverTopBar
import com.dynamictransport.dynamicone.core.design.component.EmptyState
import com.dynamictransport.dynamicone.core.design.component.StatusBadge
import com.dynamictransport.dynamicone.core.design.component.StatusTone
import com.dynamictransport.dynamicone.core.design.layout.readableWidth
import com.dynamictransport.dynamicone.core.design.theme.Dimens
import com.dynamictransport.dynamicone.core.design.theme.DriverTheme
import com.dynamictransport.dynamicone.domain.model.HelpVideoEntry
import com.dynamictransport.dynamicone.domain.model.HelpVideoFile
import com.dynamictransport.dynamicone.domain.model.RefreshResult
import com.dynamictransport.dynamicone.domain.repository.HelpVideoRepository
import com.dynamictransport.dynamicone.feature.personnelfiles.LoadError
import com.dynamictransport.dynamicone.feature.personnelfiles.LoadedPart
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Whether the profile offers "How to use the app": only when the server has a video for this account (docs/35). */
@HiltViewModel
class HelpEntryViewModel @Inject constructor(private val repository: HelpVideoRepository) : ViewModel() {

    val available: StateFlow<Boolean> = repository.observe()
        .map { it.isNotEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun refresh() {
        viewModelScope.launch { repository.refresh() }
    }
}

data class HelpVideosUiState(
    val videos: LoadedPart<List<HelpVideoEntry>> = LoadedPart(),
    val refreshing: Boolean = false,
)

/**
 * The list of help videos. Every visit reads the list again and then downloads the videos that are not on the phone
 * yet, one after the other, so they are there when the driver has no connection. A failed download waits for a tap.
 */
@HiltViewModel
class HelpVideosViewModel @Inject constructor(private val repository: HelpVideoRepository) : ViewModel() {

    private val lastRead = MutableStateFlow<RefreshResult?>(null)
    private val refreshing = MutableStateFlow(false)
    private var downloads: Job? = null

    val uiState: StateFlow<HelpVideosUiState> = combine(repository.observe(), lastRead, refreshing) { entries, result, isRefreshing ->
        // Videos on the phone are shown whatever the last read said; "no videos" is believed only from the server.
        val known = entries.takeIf { it.isNotEmpty() || result == RefreshResult.SUCCESS }
        HelpVideosUiState(videos = LoadedPart.of(known, result).copy(stale = false), refreshing = isRefreshing)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HelpVideosUiState())

    fun refresh() {
        if (refreshing.value) return
        refreshing.value = true
        viewModelScope.launch {
            lastRead.value = repository.refresh()
            refreshing.value = false
            downloadMissing()
        }
    }

    /** A tap on a video that is not on the phone: download it now (again, after a failure). */
    fun onDownload(videoId: String) {
        viewModelScope.launch { repository.download(videoId) }
    }

    private fun downloadMissing() {
        if (downloads?.isActive == true) return
        downloads = viewModelScope.launch {
            repository.observe().first()
                .filter { it.file is HelpVideoFile.NotDownloaded }
                .forEach { repository.download(it.video.id) }
        }
    }
}

@Composable
fun HelpVideosRoute(
    onBack: () -> Unit,
    onPlay: (String) -> Unit,
    viewModel: HelpVideosViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LifecycleResumeEffect(viewModel) {
        viewModel.refresh()
        onPauseOrDispose { }
    }
    HelpVideosScreen(state = state, onBack = onBack, onPlay = onPlay, onDownload = viewModel::onDownload, onRetry = viewModel::refresh)
}

@Composable
fun HelpVideosScreen(
    state: HelpVideosUiState,
    onBack: () -> Unit,
    onPlay: (String) -> Unit,
    onDownload: (String) -> Unit,
    onRetry: () -> Unit,
) {
    Scaffold(
        topBar = {
            DriverTopBar(
                title = stringResource(R.string.help_title),
                onBack = onBack,
                backContentDescription = stringResource(R.string.common_back),
            )
        },
    ) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(
                start = Dimens.ScreenPadding,
                end = Dimens.ScreenPadding,
                top = padding.calculateTopPadding() + 12.dp,
                bottom = padding.calculateBottomPadding() + 12.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(Dimens.CardGap),
            modifier = Modifier
                .fillMaxSize()
                .readableWidth(),
        ) {
            if (state.refreshing) item(key = "refreshing") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            val videos = state.videos.data
            val error = state.videos.error
            when {
                videos == null && error != null -> item(key = "error") { LoadError(error, onRetry, Modifier.testTag("help_error")) }
                videos == null -> item(key = "loading") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                videos.isEmpty() -> item(key = "none") {
                    EmptyState(
                        icon = Icons.Outlined.OndemandVideo,
                        title = stringResource(R.string.help_empty_title),
                        body = stringResource(R.string.help_empty_body),
                        modifier = Modifier.testTag("help_none"),
                    )
                }
                else -> items(videos, key = { it.video.id }) { entry ->
                    HelpVideoRow(entry, onPlay, onDownload)
                }
            }
        }
    }
}

@Composable
private fun HelpVideoRow(entry: HelpVideoEntry, onPlay: (String) -> Unit, onDownload: (String) -> Unit) {
    val video = entry.video
    val file = entry.file
    val ready = file is HelpVideoFile.Ready
    ClickableCard(
        onClick = {
            when (file) {
                is HelpVideoFile.Ready -> onPlay(video.id)
                is HelpVideoFile.Downloading -> Unit
                else -> onDownload(video.id)
            }
        },
        modifier = Modifier.testTag("help_video_${video.id}"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 64.dp)) {
            Icon(
                imageVector = if (ready) Icons.Filled.PlayCircle else Icons.Filled.Download,
                contentDescription = null,
                tint = if (ready) DriverTheme.colors.brand else DriverTheme.colors.muted,
                modifier = Modifier.size(44.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(video.title, style = MaterialTheme.typography.titleMedium)
                video.summary?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = DriverTheme.colors.muted) }
                Spacer(Modifier.height(6.dp))
                when (file) {
                    is HelpVideoFile.Ready -> StatusBadge(
                        text = video.durationSeconds?.let { stringResource(R.string.help_video_ready_duration, helpDuration(it)) }
                            ?: stringResource(R.string.help_video_ready),
                        icon = Icons.Filled.CheckCircle,
                        tone = StatusTone.Positive,
                    )
                    is HelpVideoFile.Downloading -> {
                        val fraction = file.fraction
                        StatusBadge(
                            text = fraction?.let { stringResource(R.string.help_video_downloading_percent, (it * 100).toInt()) }
                                ?: stringResource(R.string.help_video_downloading),
                            icon = Icons.Filled.Downloading,
                            tone = StatusTone.Neutral,
                        )
                        Spacer(Modifier.height(6.dp))
                        if (fraction != null) {
                            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                        } else {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                    is HelpVideoFile.Failed -> StatusBadge(stringResource(R.string.help_video_failed), Icons.Filled.ErrorOutline, StatusTone.Warning)
                    HelpVideoFile.NotDownloaded -> StatusBadge(stringResource(R.string.help_video_download), Icons.Filled.Download, StatusTone.Neutral)
                }
            }
        }
    }
}

/** 135 -> "2:15". */
internal fun helpDuration(seconds: Int): String = "%d:%02d".format(seconds / 60, seconds % 60)
