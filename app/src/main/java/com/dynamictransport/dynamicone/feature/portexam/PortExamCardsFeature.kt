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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Quiz
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Visibility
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
import com.dynamictransport.dynamicone.core.design.layout.readableWidth
import com.dynamictransport.dynamicone.core.design.theme.Dimens
import com.dynamictransport.dynamicone.core.design.theme.DriverTheme
import com.dynamictransport.dynamicone.domain.model.PortExamProgress
import com.dynamictransport.dynamicone.domain.model.PortExamQuestion
import com.dynamictransport.dynamicone.domain.model.PortExamSet
import com.dynamictransport.dynamicone.domain.model.PortExamText
import com.dynamictransport.dynamicone.domain.repository.PortExamRepository
import com.dynamictransport.dynamicone.domain.rules.PortExamRules
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class PortExamCardsUiState(
    val loading: Boolean = true,
    /** The guide could not be read or has no such set. */
    val failed: Boolean = false,
    val title: PortExamText? = null,
    val total: Int = 0,
    /** The card on the screen; null with [loading] and [failed] false when no card is left. */
    val card: PortExamQuestion? = null,
    val revealed: Boolean = false,
    /** Cards still to go in this round, the one on the screen included. */
    val remaining: Int = 0,
    val progress: PortExamProgress = PortExamProgress(),
) {
    val finished: Boolean get() = !loading && !failed && card == null
}

/**
 * A round of study cards: the questions the driver does not know yet, in the order of the guide. The answer is
 * shown on a tap; "I know it" takes the card out for good, "Ask again" puts it at the end of the round.
 */
@HiltViewModel
class PortExamCardsViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val repository: PortExamRepository,
) : ViewModel() {

    private val setId: String = checkNotNull(savedStateHandle[PORT_EXAM_SET_ID_ARG])

    private data class Round(
        val loading: Boolean = true,
        val set: PortExamSet? = null,
        val queue: List<PortExamQuestion> = emptyList(),
        val revealed: Boolean = false,
    )

    private val round = MutableStateFlow(Round())

    val uiState: StateFlow<PortExamCardsUiState> = combine(round, repository.observeProgress()) { round, progress ->
        PortExamCardsUiState(
            loading = round.loading,
            failed = !round.loading && round.set == null,
            title = round.set?.title,
            total = round.set?.questions?.size ?: 0,
            card = round.queue.firstOrNull(),
            revealed = round.revealed,
            remaining = round.queue.size,
            progress = progress,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PortExamCardsUiState())

    init {
        viewModelScope.launch {
            val set = repository.content()?.set(setId)
            val known = repository.observeProgress().first().known
            round.value = Round(loading = false, set = set, queue = set?.let { PortExamRules.studyQueue(it, known) }.orEmpty())
        }
    }

    fun onReveal() = round.update { it.copy(revealed = true) }

    /** Counts only for the card whose answer is on the screen: a second tap finds the next card unrevealed. */
    fun onKnown() {
        val card = revealedCard() ?: return
        round.update { it.copy(queue = it.queue.drop(1), revealed = false) }
        viewModelScope.launch { repository.setKnown(card.id, known = true) }
    }

    fun onAskAgain() {
        val card = revealedCard() ?: return
        round.update { it.copy(queue = it.queue.drop(1) + card, revealed = false) }
    }

    /** Every card of the set from the start. */
    fun onStartAgain() {
        val set = round.value.set ?: return
        round.update { it.copy(queue = set.questions, revealed = false) }
        viewModelScope.launch { repository.forgetSet(setId) }
    }

    private fun revealedCard(): PortExamQuestion? = round.value.takeIf { it.revealed }?.queue?.firstOrNull()
}

@Composable
fun PortExamCardsRoute(
    onBack: () -> Unit,
    onPracticeExam: () -> Unit,
    viewModel: PortExamCardsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    PortExamCardsScreen(
        state = state,
        onBack = onBack,
        onReveal = viewModel::onReveal,
        onKnown = viewModel::onKnown,
        onAskAgain = viewModel::onAskAgain,
        onStartAgain = viewModel::onStartAgain,
        onPracticeExam = onPracticeExam,
    )
}

@Composable
fun PortExamCardsScreen(
    state: PortExamCardsUiState,
    onBack: () -> Unit,
    onReveal: () -> Unit,
    onKnown: () -> Unit,
    onAskAgain: () -> Unit,
    onStartAgain: () -> Unit,
    onPracticeExam: () -> Unit,
) {
    val languages = state.progress.languages()
    Scaffold(
        topBar = {
            DriverTopBar(
                title = state.title?.inExam(languages.exam) ?: stringResource(R.string.port_exam_title),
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
            val card = state.card
            when {
                state.loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                state.failed -> EmptyState(
                    icon = Icons.Filled.ErrorOutline,
                    title = stringResource(R.string.port_exam_load_failed),
                    body = null,
                    modifier = Modifier.testTag("port_exam_failed"),
                )
                card == null -> {
                    Column(modifier = Modifier.weight(1f)) {
                        EmptyState(
                            icon = Icons.Filled.CheckCircle,
                            title = stringResource(R.string.port_exam_cards_done_title),
                            body = stringResource(R.string.port_exam_cards_done_body),
                            modifier = Modifier.testTag("port_exam_cards_done"),
                        )
                    }
                    SecondaryActionButton(
                        text = stringResource(R.string.port_exam_start_again),
                        onClick = onStartAgain,
                        icon = Icons.Filled.RestartAlt,
                        modifier = Modifier.testTag("port_exam_start_again"),
                    )
                    Spacer(Modifier.height(8.dp))
                    PrimaryActionButton(
                        text = stringResource(R.string.port_exam_practice_exam),
                        onClick = onPracticeExam,
                        icon = Icons.Filled.Quiz,
                        modifier = Modifier.testTag("port_exam_practice"),
                    )
                }
                else -> {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(Dimens.CardGap),
                        modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    ) {
                        Text(
                            text = stringResource(R.string.port_exam_cards_left, state.remaining),
                            style = MaterialTheme.typography.labelLarge,
                            color = DriverTheme.colors.muted,
                            modifier = Modifier.testTag("port_exam_cards_left"),
                        )
                        SectionCard(modifier = Modifier.testTag("port_exam_question")) {
                            StudyText(card.question, languages, style = MaterialTheme.typography.titleLarge)
                        }
                        if (state.revealed) {
                            SectionCard(modifier = Modifier.testTag("port_exam_answer")) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.Filled.CheckCircle,
                                        contentDescription = null,
                                        tint = DriverTheme.colors.action,
                                        modifier = Modifier.size(22.dp),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = stringResource(R.string.port_exam_answer),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = DriverTheme.colors.muted,
                                    )
                                }
                                Spacer(Modifier.height(8.dp))
                                StudyText(card.answer, languages, style = MaterialTheme.typography.titleLarge)
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    if (state.revealed) {
                        SecondaryActionButton(
                            text = stringResource(R.string.port_exam_ask_again),
                            onClick = onAskAgain,
                            icon = Icons.Filled.Replay,
                            modifier = Modifier.testTag("port_exam_ask_again"),
                        )
                        Spacer(Modifier.height(8.dp))
                        PrimaryActionButton(
                            text = stringResource(R.string.port_exam_known),
                            onClick = onKnown,
                            icon = Icons.Filled.Check,
                            modifier = Modifier.testTag("port_exam_known"),
                        )
                    } else {
                        PrimaryActionButton(
                            text = stringResource(R.string.port_exam_show_answer),
                            onClick = onReveal,
                            icon = Icons.Filled.Visibility,
                            modifier = Modifier.testTag("port_exam_show_answer"),
                        )
                    }
                }
            }
        }
    }
}
