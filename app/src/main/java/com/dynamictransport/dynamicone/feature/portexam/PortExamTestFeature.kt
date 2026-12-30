package com.dynamictransport.dynamicone.feature.portexam

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Style
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.core.design.component.DriverTopBar
import com.dynamictransport.dynamicone.core.design.component.EmptyState
import com.dynamictransport.dynamicone.core.design.component.PrimaryActionButton
import com.dynamictransport.dynamicone.core.design.component.SecondaryActionButton
import com.dynamictransport.dynamicone.core.design.component.SectionCard
import com.dynamictransport.dynamicone.core.design.component.StatusBadge
import com.dynamictransport.dynamicone.core.design.component.StatusTone
import com.dynamictransport.dynamicone.core.design.component.toneContainer
import com.dynamictransport.dynamicone.core.design.layout.readableWidth
import com.dynamictransport.dynamicone.core.design.theme.Dimens
import com.dynamictransport.dynamicone.core.design.theme.DriverTheme
import com.dynamictransport.dynamicone.domain.model.PortExamItem
import com.dynamictransport.dynamicone.domain.model.PortExamOption
import com.dynamictransport.dynamicone.domain.model.PortExamProgress
import com.dynamictransport.dynamicone.domain.model.PortExamQuestion
import com.dynamictransport.dynamicone.domain.model.PortExamScore
import com.dynamictransport.dynamicone.domain.model.PortExamSet
import com.dynamictransport.dynamicone.domain.model.PortExamText
import com.dynamictransport.dynamicone.domain.repository.PortExamRepository
import com.dynamictransport.dynamicone.domain.rules.PortExamRules
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class PortExamTestUiState(
    val loading: Boolean = true,
    /** The guide could not be read or has no such set. */
    val failed: Boolean = false,
    val title: PortExamText? = null,
    /** 1-based place of [item] in the exam. */
    val number: Int = 0,
    val total: Int = 0,
    /** The question on the screen; null once the exam is over. */
    val item: PortExamItem? = null,
    /** The option the driver tapped; null until then. */
    val selected: Int? = null,
    /** Set when the exam is over. */
    val result: PortExamResult? = null,
    val progress: PortExamProgress = PortExamProgress(),
) {
    val isLast: Boolean get() = number == total
}

data class PortExamResult(val score: PortExamScore, val wrong: List<PortExamQuestion>)

/**
 * A practice exam: questions of the set in random order, three options each. The driver sees at once whether the
 * answer was right; at the end the score is kept and the questions answered wrongly go back to the cards.
 */
@HiltViewModel
class PortExamTestViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val repository: PortExamRepository,
) : ViewModel() {

    private val setId: String = checkNotNull(savedStateHandle[PORT_EXAM_SET_ID_ARG])

    private data class Exam(
        val loading: Boolean = true,
        val set: PortExamSet? = null,
        val items: List<PortExamItem> = emptyList(),
        val index: Int = 0,
        val selected: Int? = null,
        val wrong: List<PortExamQuestion> = emptyList(),
        val finished: Boolean = false,
    )

    private val exam = MutableStateFlow(Exam())

    val uiState: StateFlow<PortExamTestUiState> = combine(exam, repository.observeProgress()) { exam, progress ->
        PortExamTestUiState(
            loading = exam.loading,
            failed = !exam.loading && exam.set == null,
            title = exam.set?.title,
            number = exam.index + 1,
            total = exam.items.size,
            item = exam.items.getOrNull(exam.index).takeUnless { exam.finished },
            selected = exam.selected,
            result = if (exam.finished) {
                PortExamResult(PortExamScore(correct = exam.items.size - exam.wrong.size, total = exam.items.size), exam.wrong)
            } else {
                null
            },
            progress = progress,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PortExamTestUiState())

    init {
        viewModelScope.launch {
            val set = repository.content()?.set(setId)
            exam.value = Exam(loading = false, set = set, items = set?.let { PortExamRules.buildExam(it) }.orEmpty())
        }
    }

    /** The first tap is the answer: a second one changes nothing. */
    fun onSelect(option: Int) = exam.update { current ->
        val item = current.items.getOrNull(current.index)
        if (item == null || current.finished || current.selected != null || option !in item.options.indices) {
            current
        } else {
            current.copy(
                selected = option,
                wrong = if (item.options[option].correct) current.wrong else current.wrong + item.question,
            )
        }
    }

    /** To the next question, or to the result after the last one; only once the question is answered. */
    fun onNext() {
        val current = exam.value
        if (current.selected == null || current.finished) return
        if (current.index < current.items.lastIndex) {
            exam.value = current.copy(index = current.index + 1, selected = null)
            return
        }
        exam.value = current.copy(finished = true)
        viewModelScope.launch {
            repository.saveExam(
                setId = setId,
                score = PortExamScore(correct = current.items.size - current.wrong.size, total = current.items.size),
                wrongQuestionIds = current.wrong.map { it.id }.toSet(),
            )
        }
    }

    fun onNewExam() {
        val set = exam.value.set ?: return
        exam.value = Exam(loading = false, set = set, items = PortExamRules.buildExam(set))
    }
}

@Composable
fun PortExamTestRoute(
    onBack: () -> Unit,
    onStudyCards: () -> Unit,
    viewModel: PortExamTestViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    PortExamTestScreen(
        state = state,
        onBack = onBack,
        onSelect = viewModel::onSelect,
        onNext = viewModel::onNext,
        onNewExam = viewModel::onNewExam,
        onStudyCards = onStudyCards,
    )
}

@Composable
fun PortExamTestScreen(
    state: PortExamTestUiState,
    onBack: () -> Unit,
    onSelect: (Int) -> Unit,
    onNext: () -> Unit,
    onNewExam: () -> Unit,
    onStudyCards: () -> Unit,
) {
    val languages = state.progress.languages()
    Scaffold(
        topBar = {
            DriverTopBar(
                title = stringResource(R.string.port_exam_practice_exam),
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
            val item = state.item
            val result = state.result
            when {
                state.loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                state.failed -> EmptyState(
                    icon = Icons.Filled.ErrorOutline,
                    title = stringResource(R.string.port_exam_load_failed),
                    body = null,
                    modifier = Modifier.testTag("port_exam_failed"),
                )
                result != null -> ExamResult(result, languages, onNewExam, onStudyCards)
                item != null -> {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(Dimens.CardGap),
                        modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    ) {
                        Text(
                            text = stringResource(R.string.port_exam_question_count, state.number, state.total),
                            style = MaterialTheme.typography.labelLarge,
                            color = DriverTheme.colors.muted,
                            modifier = Modifier.testTag("port_exam_question_count"),
                        )
                        LinearProgressIndicator(
                            progress = { state.number.toFloat() / state.total },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        SectionCard(modifier = Modifier.testTag("port_exam_question")) {
                            StudyText(item.question.question, languages, style = MaterialTheme.typography.titleLarge)
                        }
                        item.options.forEachIndexed { index, option ->
                            OptionRow(
                                option = option,
                                languages = languages,
                                answered = state.selected != null,
                                chosen = state.selected == index,
                                onSelect = { onSelect(index) },
                                modifier = Modifier.testTag("port_exam_option_$index"),
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    PrimaryActionButton(
                        text = stringResource(if (state.isLast) R.string.port_exam_see_result else R.string.port_exam_next),
                        onClick = onNext,
                        enabled = state.selected != null,
                        icon = Icons.AutoMirrored.Filled.ArrowForward,
                        modifier = Modifier.testTag("port_exam_next"),
                    )
                }
            }
        }
    }
}

/** An option: neutral until the driver answers, then the right one is marked and a wrong choice too. */
@Composable
private fun OptionRow(
    option: PortExamOption,
    languages: StudyLanguages,
    answered: Boolean,
    chosen: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tone = when {
        answered && option.correct -> StatusTone.Positive
        answered && chosen -> StatusTone.Danger
        else -> null
    }
    val colors = tone?.let { toneContainer(it) }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors?.container ?: MaterialTheme.colorScheme.surfaceContainerLowest,
        contentColor = colors?.content ?: MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(if (chosen) 2.dp else 1.dp, if (chosen) DriverTheme.colors.brand else MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .fillMaxWidth()
            .selectable(selected = chosen, enabled = !answered, onClick = onSelect, role = Role.RadioButton),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.heightIn(min = 64.dp).padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(option.text.inExam(languages.exam), style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(2.dp))
                Text(
                    text = option.text.translated(languages.translation),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors?.content ?: DriverTheme.colors.muted,
                )
                if (tone != null) {
                    Spacer(Modifier.height(6.dp))
                    // Never by colour alone: the mark says in words which option was right and which choice was wrong.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = if (tone == StatusTone.Positive) Icons.Filled.CheckCircle else Icons.Filled.Cancel,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(if (tone == StatusTone.Positive) R.string.port_exam_correct else R.string.port_exam_wrong),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.ExamResult(
    result: PortExamResult,
    languages: StudyLanguages,
    onNewExam: () -> Unit,
    onStudyCards: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(Dimens.CardGap),
        modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
    ) {
        SectionCard(modifier = Modifier.testTag("port_exam_result")) {
            Text(
                text = stringResource(R.string.port_exam_result, result.score.correct, result.score.total),
                style = MaterialTheme.typography.headlineSmall,
            )
            Spacer(Modifier.height(8.dp))
            if (result.wrong.isEmpty()) {
                StatusBadge(stringResource(R.string.port_exam_result_all_correct), Icons.Filled.CheckCircle, StatusTone.Positive)
            } else {
                Text(
                    text = stringResource(R.string.port_exam_result_wrong_note),
                    style = MaterialTheme.typography.bodyLarge,
                    color = DriverTheme.colors.muted,
                )
            }
        }
        result.wrong.forEach { question ->
            SectionCard(modifier = Modifier.testTag("port_exam_wrong_${question.id}")) {
                StudyText(question.question, languages)
                Spacer(Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.port_exam_answer),
                    style = MaterialTheme.typography.labelLarge,
                    color = DriverTheme.colors.muted,
                )
                Spacer(Modifier.height(4.dp))
                StudyText(question.answer, languages)
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    SecondaryActionButton(
        text = stringResource(R.string.port_exam_study_cards),
        onClick = onStudyCards,
        icon = Icons.Filled.Style,
        modifier = Modifier.testTag("port_exam_cards"),
    )
    Spacer(Modifier.height(8.dp))
    PrimaryActionButton(
        text = stringResource(R.string.port_exam_new_exam),
        onClick = onNewExam,
        icon = Icons.Filled.Replay,
        modifier = Modifier.testTag("port_exam_new_exam"),
    )
}
