package com.dynamictransport.dynamicone.feature.portexam

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Quiz
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Style
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.core.design.component.ClickableCard
import com.dynamictransport.dynamicone.core.design.component.DriverTopBar
import com.dynamictransport.dynamicone.core.design.component.EmptyState
import com.dynamictransport.dynamicone.core.design.component.PrimaryActionButton
import com.dynamictransport.dynamicone.core.design.component.SecondaryActionButton
import com.dynamictransport.dynamicone.core.design.component.SectionCard
import com.dynamictransport.dynamicone.core.design.component.StatusBanner
import com.dynamictransport.dynamicone.core.design.component.StatusTone
import com.dynamictransport.dynamicone.core.design.layout.readableWidth
import com.dynamictransport.dynamicone.core.design.theme.Dimens
import com.dynamictransport.dynamicone.core.design.theme.DriverTheme
import com.dynamictransport.dynamicone.domain.model.ExamLanguage
import com.dynamictransport.dynamicone.domain.model.PortExamContent
import com.dynamictransport.dynamicone.domain.model.PortExamProgress
import com.dynamictransport.dynamicone.domain.model.PortExamScore
import com.dynamictransport.dynamicone.domain.model.PortExamSet
import com.dynamictransport.dynamicone.domain.model.PortExamText
import com.dynamictransport.dynamicone.domain.model.StudyTranslation
import com.dynamictransport.dynamicone.domain.repository.PortExamRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** One set on the list and on its own screen: how much of it the driver knows. */
data class PortExamSetSummary(
    val id: String,
    val title: PortExamText,
    val total: Int,
    val known: Int,
    val lastExam: PortExamScore?,
) {
    val fraction: Float get() = if (total == 0) 0f else known.toFloat() / total
}

internal fun PortExamSet.summary(progress: PortExamProgress) = PortExamSetSummary(
    id = id,
    title = title,
    total = questions.size,
    known = progress.knownIn(this),
    lastExam = progress.lastExam[id],
)

/** What the study guide file inside the app gave: not read yet, unreadable, or its sets. */
internal sealed interface LoadedGuide {
    data object Loading : LoadedGuide
    data object Failed : LoadedGuide
    data class Ready(val content: PortExamContent) : LoadedGuide
}

data class PortExamHomeUiState(
    val loading: Boolean = true,
    /** The file inside the app could not be read. */
    val failed: Boolean = false,
    val sets: List<PortExamSetSummary> = emptyList(),
    val progress: PortExamProgress = PortExamProgress(),
)

/** The sets of the study guide with the driver's progress, and the two language choices (docs/36). */
@HiltViewModel
class PortExamHomeViewModel @Inject constructor(private val repository: PortExamRepository) : ViewModel() {

    private val guide = MutableStateFlow<LoadedGuide>(LoadedGuide.Loading)

    val uiState: StateFlow<PortExamHomeUiState> = combine(guide, repository.observeProgress()) { loaded, progress ->
        PortExamHomeUiState(
            loading = loaded is LoadedGuide.Loading,
            failed = loaded is LoadedGuide.Failed,
            sets = (loaded as? LoadedGuide.Ready)?.content?.sets.orEmpty().map { it.summary(progress) },
            progress = progress,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PortExamHomeUiState())

    init {
        viewModelScope.launch {
            guide.value = repository.content()?.let(LoadedGuide::Ready) ?: LoadedGuide.Failed
        }
    }

    fun onExamLanguage(language: ExamLanguage) {
        viewModelScope.launch { repository.setExamLanguage(language) }
    }

    fun onTranslation(translation: StudyTranslation) {
        viewModelScope.launch { repository.setTranslation(translation) }
    }
}

@Composable
fun PortExamHomeRoute(
    onBack: () -> Unit,
    onOpenSet: (String) -> Unit,
    viewModel: PortExamHomeViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    PortExamHomeScreen(
        state = state,
        onBack = onBack,
        onOpenSet = onOpenSet,
        onExamLanguage = viewModel::onExamLanguage,
        onTranslation = viewModel::onTranslation,
    )
}

@Composable
fun PortExamHomeScreen(
    state: PortExamHomeUiState,
    onBack: () -> Unit,
    onOpenSet: (String) -> Unit,
    onExamLanguage: (ExamLanguage) -> Unit,
    onTranslation: (StudyTranslation) -> Unit,
) {
    val languages = state.progress.languages()
    Scaffold(
        topBar = {
            DriverTopBar(
                title = stringResource(R.string.port_exam_title),
                onBack = onBack,
                backContentDescription = stringResource(R.string.common_back),
            )
        },
    ) { padding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(Dimens.CardGap),
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .readableWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Dimens.ScreenPadding, vertical = 12.dp),
        ) {
            when {
                state.loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                state.failed -> EmptyState(
                    icon = Icons.Filled.ErrorOutline,
                    title = stringResource(R.string.port_exam_load_failed),
                    body = null,
                    modifier = Modifier.testTag("port_exam_failed"),
                )
                else -> {
                    StatusBanner(
                        message = stringResource(R.string.port_exam_note),
                        icon = Icons.Filled.Info,
                        tone = StatusTone.Info,
                    )
                    SectionCard {
                        StudyLanguageChoices(languages, onExamLanguage, onTranslation)
                    }
                    state.sets.forEach { set -> SetRow(set, languages, onOpenSet) }
                }
            }
        }
    }
}

@Composable
private fun SetRow(set: PortExamSetSummary, languages: StudyLanguages, onOpenSet: (String) -> Unit) {
    ClickableCard(onClick = { onOpenSet(set.id) }, modifier = Modifier.testTag("port_exam_set_${set.id}")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(set.title.inExam(languages.exam), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(progress = { set.fraction }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.port_exam_set_progress, set.known, set.total),
                    style = MaterialTheme.typography.bodyMedium,
                    color = DriverTheme.colors.muted,
                )
            }
            Spacer(Modifier.width(12.dp))
            Icon(
                Icons.AutoMirrored.Filled.ArrowForwardIos,
                contentDescription = null,
                tint = DriverTheme.colors.muted,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

data class PortExamSetUiState(
    val loading: Boolean = true,
    /** Null with [loading] false: the guide has no such set (or could not be read). */
    val set: PortExamSetSummary? = null,
    val progress: PortExamProgress = PortExamProgress(),
)

/** One set: its progress and the two ways to study it. */
@HiltViewModel
class PortExamSetViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val repository: PortExamRepository,
) : ViewModel() {

    private val setId: String = checkNotNull(savedStateHandle[PORT_EXAM_SET_ID_ARG])
    private val guide = MutableStateFlow<LoadedGuide>(LoadedGuide.Loading)

    val uiState: StateFlow<PortExamSetUiState> = combine(guide, repository.observeProgress()) { loaded, progress ->
        PortExamSetUiState(
            loading = loaded is LoadedGuide.Loading,
            set = (loaded as? LoadedGuide.Ready)?.content?.set(setId)?.summary(progress),
            progress = progress,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PortExamSetUiState())

    init {
        viewModelScope.launch {
            guide.value = repository.content()?.let(LoadedGuide::Ready) ?: LoadedGuide.Failed
        }
    }

    fun onStartAgain() {
        viewModelScope.launch { repository.forgetSet(setId) }
    }
}

@Composable
fun PortExamSetRoute(
    onBack: () -> Unit,
    onStudyCards: (String) -> Unit,
    onPracticeExam: (String) -> Unit,
    viewModel: PortExamSetViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    PortExamSetScreen(
        state = state,
        onBack = onBack,
        onStudyCards = onStudyCards,
        onPracticeExam = onPracticeExam,
        onStartAgain = viewModel::onStartAgain,
    )
}

@Composable
fun PortExamSetScreen(
    state: PortExamSetUiState,
    onBack: () -> Unit,
    onStudyCards: (String) -> Unit,
    onPracticeExam: (String) -> Unit,
    onStartAgain: () -> Unit,
) {
    val languages = state.progress.languages()
    val set = state.set
    var confirmStartAgain by rememberSaveable { mutableStateOf(false) }
    Scaffold(
        topBar = {
            DriverTopBar(
                title = set?.title?.inExam(languages.exam) ?: stringResource(R.string.port_exam_title),
                onBack = onBack,
                backContentDescription = stringResource(R.string.common_back),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .readableWidth()
                .padding(horizontal = Dimens.ScreenPadding, vertical = 12.dp),
        ) {
            when {
                state.loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                set == null -> EmptyState(
                    icon = Icons.Filled.ErrorOutline,
                    title = stringResource(R.string.port_exam_load_failed),
                    body = null,
                    modifier = Modifier.testTag("port_exam_failed"),
                )
                else -> {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(Dimens.CardGap),
                        modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    ) {
                        SectionCard(modifier = Modifier.testTag("port_exam_set_progress")) {
                            Text(
                                text = stringResource(R.string.port_exam_set_progress, set.known, set.total),
                                style = MaterialTheme.typography.titleLarge,
                            )
                            Spacer(Modifier.height(10.dp))
                            LinearProgressIndicator(progress = { set.fraction }, modifier = Modifier.fillMaxWidth())
                            set.lastExam?.let { score ->
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    text = stringResource(R.string.port_exam_last_exam, score.correct, score.total),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = DriverTheme.colors.muted,
                                    modifier = Modifier.testTag("port_exam_last_exam"),
                                )
                            }
                        }
                        SecondaryActionButton(
                            text = stringResource(R.string.port_exam_practice_exam),
                            onClick = { onPracticeExam(set.id) },
                            icon = Icons.Filled.Quiz,
                            modifier = Modifier.testTag("port_exam_practice"),
                        )
                        if (set.known > 0) {
                            SecondaryActionButton(
                                text = stringResource(R.string.port_exam_start_again),
                                onClick = { confirmStartAgain = true },
                                icon = Icons.Filled.RestartAlt,
                                modifier = Modifier.testTag("port_exam_start_again"),
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    PrimaryActionButton(
                        text = stringResource(R.string.port_exam_study_cards),
                        onClick = { onStudyCards(set.id) },
                        icon = Icons.Filled.Style,
                        modifier = Modifier.testTag("port_exam_cards"),
                    )
                }
            }
        }
    }
    if (confirmStartAgain) {
        AlertDialog(
            onDismissRequest = { confirmStartAgain = false },
            title = { Text(stringResource(R.string.port_exam_start_again)) },
            text = { Text(stringResource(R.string.port_exam_start_again_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmStartAgain = false
                        onStartAgain()
                    },
                    modifier = Modifier.testTag("port_exam_start_again_confirm"),
                ) { Text(stringResource(R.string.port_exam_start_again)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmStartAgain = false }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }
}
