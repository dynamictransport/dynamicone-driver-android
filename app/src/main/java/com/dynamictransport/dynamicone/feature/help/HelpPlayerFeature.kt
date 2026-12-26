package com.dynamictransport.dynamicone.feature.help

import android.media.AudioManager
import android.os.Build
import android.widget.VideoView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.NavigateBefore
import androidx.compose.material.icons.automirrored.filled.NavigateNext
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.core.design.component.DriverTopBar
import com.dynamictransport.dynamicone.core.design.component.EmptyState
import com.dynamictransport.dynamicone.core.design.component.PrimaryActionButton
import com.dynamictransport.dynamicone.core.design.component.SecondaryActionButton
import com.dynamictransport.dynamicone.core.design.component.SectionCard
import com.dynamictransport.dynamicone.core.design.layout.readableWidth
import com.dynamictransport.dynamicone.core.design.theme.Dimens
import com.dynamictransport.dynamicone.core.design.theme.DriverTheme
import com.dynamictransport.dynamicone.domain.model.HelpVideo
import com.dynamictransport.dynamicone.domain.model.HelpVideoFile
import com.dynamictransport.dynamicone.domain.repository.HelpVideoRepository
import com.dynamictransport.dynamicone.domain.rules.HelpVideoRules
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

const val HELP_VIDEO_ID_ARG = "videoId"

data class HelpPlayerUiState(
    /** False until the repository answered: nothing is said about a missing video before. */
    val loaded: Boolean = false,
    val video: HelpVideo? = null,
    /** The file on the phone; null when the video is not downloaded (any more). */
    val path: String? = null,
)

@HiltViewModel
class HelpPlayerViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    repository: HelpVideoRepository,
) : ViewModel() {

    private val videoId: String = checkNotNull(savedStateHandle[HELP_VIDEO_ID_ARG])

    val uiState: StateFlow<HelpPlayerUiState> = repository.observe()
        .map { entries ->
            val entry = entries.firstOrNull { it.video.id == videoId }
            HelpPlayerUiState(loaded = true, video = entry?.video, path = (entry?.file as? HelpVideoFile.Ready)?.path)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HelpPlayerUiState())
}

@Composable
fun HelpPlayerRoute(onBack: () -> Unit, viewModel: HelpPlayerViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    HelpPlayerScreen(state = state, onBack = onBack)
}

/**
 * Plays one help video without sound. The step that belongs to the moment on screen is written under the picture;
 * "previous" and "next" jump between steps, so a driver can watch one step again without a seek bar.
 */
@Composable
fun HelpPlayerScreen(state: HelpPlayerUiState, onBack: () -> Unit) {
    val video = state.video
    val path = state.path
    var player by remember(path) { mutableStateOf<VideoView?>(null) }
    var playing by remember(path) { mutableStateOf(false) }
    var ended by remember(path) { mutableStateOf(false) }
    var failed by remember(path) { mutableStateOf(false) }
    var positionMillis by remember(path) { mutableLongStateOf(0L) }

    LaunchedEffect(player, playing) {
        while (playing) {
            player?.let { positionMillis = it.currentPosition.toLong() }
            delay(POSITION_POLL_MILLIS)
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        player?.pause()
        playing = false
    }
    DisposableEffect(path) { onDispose { player?.stopPlayback() } }

    val steps = video?.steps.orEmpty()
    val stepIndex = HelpVideoRules.stepIndexAt(steps, positionMillis)
    fun jumpTo(index: Int) {
        val start = HelpVideoRules.stepStartMillis(steps, index) ?: return
        player?.let {
            it.seekTo(start.toInt())
            positionMillis = start
            ended = false
            it.start()
            playing = true
        }
    }

    Scaffold(
        topBar = {
            DriverTopBar(
                title = video?.title ?: stringResource(R.string.help_title),
                onBack = onBack,
                backContentDescription = stringResource(R.string.common_back),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .readableWidth(),
        ) {
            when {
                !state.loaded -> Unit
                video == null || path == null || failed -> EmptyState(
                    icon = Icons.Filled.ErrorOutline,
                    title = stringResource(if (failed) R.string.help_player_error else R.string.help_player_missing),
                    body = null,
                    modifier = Modifier
                        .padding(Dimens.ScreenPadding)
                        .testTag("help_player_unavailable"),
                )
                else -> {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .background(Color.Black),
                    ) {
                        AndroidView(
                            factory = { context ->
                                VideoView(context).apply {
                                    keepScreenOn = true
                                    // Silent videos: music or navigation that is playing keeps playing.
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) setAudioFocusRequest(AudioManager.AUDIOFOCUS_NONE)
                                    setOnPreparedListener { media ->
                                        media.setVolume(0f, 0f)
                                        start()
                                        playing = true
                                    }
                                    setOnCompletionListener {
                                        playing = false
                                        ended = true
                                    }
                                    setOnErrorListener { _, _, _ ->
                                        playing = false
                                        failed = true
                                        true
                                    }
                                    setVideoPath(path)
                                    player = this
                                }
                            },
                            modifier = Modifier.testTag("help_player_video"),
                        )
                    }
                    HelpPlayerControls(
                        video = video,
                        stepIndex = stepIndex,
                        playing = playing,
                        ended = ended,
                        onPrevious = { jumpTo(stepIndex - 1) },
                        onNext = { jumpTo(stepIndex + 1) },
                        onPlayPause = {
                            val view = player ?: return@HelpPlayerControls
                            when {
                                ended -> {
                                    view.seekTo(0)
                                    positionMillis = 0
                                    ended = false
                                    view.start()
                                    playing = true
                                }
                                playing -> {
                                    view.pause()
                                    playing = false
                                }
                                else -> {
                                    view.start()
                                    playing = true
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}

/** The step text and the three buttons under the picture; one dominant action: play / pause / watch again. */
@Composable
fun HelpPlayerControls(
    video: HelpVideo,
    stepIndex: Int,
    playing: Boolean,
    ended: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onPlayPause: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.padding(horizontal = Dimens.ScreenPadding, vertical = 12.dp),
    ) {
        val step = video.steps.getOrNull(stepIndex)
        if (step != null) {
            SectionCard(modifier = Modifier.testTag("help_player_step")) {
                Text(
                    text = stringResource(R.string.help_step, stepIndex + 1, video.steps.size),
                    style = MaterialTheme.typography.labelLarge,
                    color = DriverTheme.colors.brand,
                )
                Text(
                    text = step.text,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
        PrimaryActionButton(
            text = stringResource(
                when {
                    ended -> R.string.help_replay
                    playing -> R.string.help_pause
                    else -> R.string.help_play
                },
            ),
            onClick = onPlayPause,
            icon = when {
                ended -> Icons.Filled.Replay
                playing -> Icons.Filled.Pause
                else -> Icons.Filled.PlayArrow
            },
            modifier = Modifier.testTag("help_player_play"),
        )
        if (video.steps.size > 1) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SecondaryActionButton(
                    text = stringResource(R.string.help_previous),
                    onClick = onPrevious,
                    icon = Icons.AutoMirrored.Filled.NavigateBefore,
                    enabled = stepIndex > 0,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("help_player_previous"),
                )
                SecondaryActionButton(
                    text = stringResource(R.string.help_next),
                    onClick = onNext,
                    icon = Icons.AutoMirrored.Filled.NavigateNext,
                    enabled = stepIndex < video.steps.lastIndex,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("help_player_next"),
                )
            }
        }
    }
}

private const val POSITION_POLL_MILLIS = 200L
