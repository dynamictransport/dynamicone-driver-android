package com.dynamictransport.dynamicone.feature.portexam

import androidx.lifecycle.SavedStateHandle
import com.dynamictransport.dynamicone.domain.model.ExamLanguage
import com.dynamictransport.dynamicone.domain.model.PortExamContent
import com.dynamictransport.dynamicone.domain.model.PortExamScore
import com.dynamictransport.dynamicone.domain.model.StudyTranslation
import com.dynamictransport.dynamicone.domain.rules.PortExamRules
import com.dynamictransport.dynamicone.testing.FakePortExamRepository
import com.dynamictransport.dynamicone.testing.MainDispatcherRule
import com.dynamictransport.dynamicone.testing.examSet
import com.dynamictransport.dynamicone.testing.keepCollecting
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PortExamViewModelsTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repository = FakePortExamRepository()
    private fun handle(setId: String = "ect-delta") = SavedStateHandle(mapOf(PORT_EXAM_SET_ID_ARG to setId))

    @Test
    fun `the list shows every set with what the driver knows of it`() = runTest {
        repository.progress.value = repository.progress.value.copy(
            known = setOf("ect-delta-1", "ect-delta-3", "rwg-2"),
            lastExam = mapOf("rwg" to PortExamScore(1, 2)),
        )
        val viewModel = PortExamHomeViewModel(repository)
        keepCollecting(viewModel.uiState)

        val state = viewModel.uiState.value
        assertFalse(state.loading)
        assertEquals(listOf("ect-delta" to 2, "rwg" to 1), state.sets.map { it.id to it.known })
        assertEquals(listOf(3, 2), state.sets.map { it.total })
        assertEquals(PortExamScore(1, 2), state.sets[1].lastExam)
    }

    @Test
    fun `the language choices are kept`() = runTest {
        val viewModel = PortExamHomeViewModel(repository)
        keepCollecting(viewModel.uiState)

        viewModel.onExamLanguage(ExamLanguage.GERMAN)
        viewModel.onTranslation(StudyTranslation.RUSSIAN)

        assertEquals(ExamLanguage.GERMAN, viewModel.uiState.value.progress.examLanguage)
        assertEquals(StudyTranslation.RUSSIAN, viewModel.uiState.value.progress.translation)
    }

    @Test
    fun `a guide that cannot be read is told, not shown as an empty list`() = runTest {
        repository.guide = null
        val viewModel = PortExamHomeViewModel(repository)
        keepCollecting(viewModel.uiState)

        assertTrue(viewModel.uiState.value.failed)
        assertFalse(viewModel.uiState.value.loading)
    }

    @Test
    fun `a card round asks what is not known yet, in the order of the guide`() = runTest {
        repository.progress.value = repository.progress.value.copy(known = setOf("ect-delta-1"))
        val viewModel = PortExamCardsViewModel(handle(), repository)
        keepCollecting(viewModel.uiState)

        val state = viewModel.uiState.value
        assertEquals("ect-delta-2", state.card?.id)
        assertEquals(2, state.remaining)
        assertFalse(state.revealed)
    }

    @Test
    fun `I know it takes the card out and keeps that, Ask again puts it at the end`() = runTest {
        val viewModel = PortExamCardsViewModel(handle(), repository)
        keepCollecting(viewModel.uiState)

        viewModel.onReveal()
        assertTrue(viewModel.uiState.value.revealed)
        viewModel.onAskAgain()
        assertEquals("ect-delta-2", viewModel.uiState.value.card?.id)
        assertEquals(3, viewModel.uiState.value.remaining)
        assertFalse(viewModel.uiState.value.revealed)

        viewModel.onReveal()
        viewModel.onKnown()
        assertEquals(setOf("ect-delta-2"), repository.progress.value.known)
        assertEquals(listOf("ect-delta-3", 2), listOf(viewModel.uiState.value.card?.id, viewModel.uiState.value.remaining))

        viewModel.onReveal()
        viewModel.onKnown()
        // The card asked again comes back last.
        assertEquals("ect-delta-1", viewModel.uiState.value.card?.id)
    }

    @Test
    fun `a second tap on I know it does not swallow the next card`() = runTest {
        val viewModel = PortExamCardsViewModel(handle(), repository)
        keepCollecting(viewModel.uiState)

        viewModel.onReveal()
        viewModel.onKnown()
        viewModel.onKnown()
        viewModel.onAskAgain()

        assertEquals(setOf("ect-delta-1"), repository.progress.value.known)
        assertEquals("ect-delta-2", viewModel.uiState.value.card?.id)
        assertEquals(2, viewModel.uiState.value.remaining)
    }

    @Test
    fun `when every card is known the round is over and can start again from the first card`() = runTest {
        repository.progress.value = repository.progress.value.copy(known = setOf("ect-delta-1", "ect-delta-2", "ect-delta-3", "rwg-1"))
        val viewModel = PortExamCardsViewModel(handle(), repository)
        keepCollecting(viewModel.uiState)
        assertTrue(viewModel.uiState.value.finished)

        viewModel.onStartAgain()

        assertFalse(viewModel.uiState.value.finished)
        assertEquals("ect-delta-1", viewModel.uiState.value.card?.id)
        assertEquals(3, viewModel.uiState.value.remaining)
        assertEquals(setOf("rwg-1"), repository.progress.value.known)
    }

    @Test
    fun `a set the guide does not have is an error, not an endless wait`() = runTest {
        val cards = PortExamCardsViewModel(handle("gone"), repository)
        val exam = PortExamTestViewModel(handle("gone"), repository)
        keepCollecting(cards.uiState)
        keepCollecting(exam.uiState)

        assertTrue(cards.uiState.value.failed)
        assertFalse(cards.uiState.value.finished)
        assertTrue(exam.uiState.value.failed)
    }

    @Test
    fun `a practice exam asks every question once with one right option among three`() = runTest {
        val viewModel = PortExamTestViewModel(handle(), repository)
        keepCollecting(viewModel.uiState)

        val asked = mutableListOf<String>()
        repeat(3) {
            val state = viewModel.uiState.value
            val item = state.item!!
            asked += item.question.id
            assertEquals(3, item.options.size)
            assertEquals(1, item.options.count { it.correct })
            assertEquals(asked.size, state.number)
            viewModel.onSelect(item.options.indexOfFirst { it.correct })
            viewModel.onNext()
        }

        assertEquals(setOf("ect-delta-1", "ect-delta-2", "ect-delta-3"), asked.toSet())
        assertEquals(PortExamScore(3, 3), viewModel.uiState.value.result?.score)
        assertNull(viewModel.uiState.value.item)
    }

    @Test
    fun `the first tap is the answer and the next question waits for it`() = runTest {
        val viewModel = PortExamTestViewModel(handle(), repository)
        keepCollecting(viewModel.uiState)
        val first = viewModel.uiState.value.item!!
        val wrong = first.options.indexOfFirst { !it.correct }

        viewModel.onNext()
        assertEquals(1, viewModel.uiState.value.number)

        viewModel.onSelect(wrong)
        viewModel.onSelect(first.options.indexOfFirst { it.correct })
        assertEquals(wrong, viewModel.uiState.value.selected)

        viewModel.onNext()
        assertEquals(2, viewModel.uiState.value.number)
        assertNull(viewModel.uiState.value.selected)
    }

    @Test
    fun `the result is kept once and the wrong answers go back to the cards`() = runTest {
        repository.progress.value = repository.progress.value.copy(known = setOf("ect-delta-1", "ect-delta-2", "ect-delta-3"))
        val viewModel = PortExamTestViewModel(handle(), repository)
        keepCollecting(viewModel.uiState)

        val missed = mutableSetOf<String>()
        repeat(3) { round ->
            val item = viewModel.uiState.value.item!!
            // The first question is answered wrongly, the others right.
            if (round == 0) missed += item.question.id
            viewModel.onSelect(item.options.indexOfFirst { it.correct != (round == 0) })
            viewModel.onNext()
        }
        viewModel.onNext()

        val result = viewModel.uiState.value.result!!
        assertEquals(PortExamScore(2, 3), result.score)
        assertEquals(missed, result.wrong.map { it.id }.toSet())
        assertEquals(listOf(Triple("ect-delta", PortExamScore(2, 3), missed.toSet())), repository.savedExams)
        assertEquals(setOf("ect-delta-1", "ect-delta-2", "ect-delta-3") - missed, repository.progress.value.known)
    }

    @Test
    fun `a new practice exam starts at the first question with nothing answered`() = runTest {
        repository.guide = PortExamContent("test", listOf(examSet("ect-delta", 30)))
        val viewModel = PortExamTestViewModel(handle(), repository)
        keepCollecting(viewModel.uiState)
        assertEquals(PortExamRules.EXAM_SIZE, viewModel.uiState.value.total)
        repeat(PortExamRules.EXAM_SIZE) {
            viewModel.onSelect(0)
            viewModel.onNext()
        }
        assertTrue(viewModel.uiState.value.result != null)

        viewModel.onNewExam()

        val state = viewModel.uiState.value
        assertNull(state.result)
        assertEquals(1, state.number)
        assertNull(state.selected)
        assertEquals(1, repository.savedExams.size)
    }

    @Test
    fun `the set screen shows progress and the last exam and starts the set again`() = runTest {
        repository.progress.value = repository.progress.value.copy(
            known = setOf("ect-delta-1", "rwg-1"),
            lastExam = mapOf("ect-delta" to PortExamScore(2, 3)),
        )
        val viewModel = PortExamSetViewModel(handle(), repository)
        keepCollecting(viewModel.uiState)

        val set = viewModel.uiState.value.set!!
        assertEquals(listOf(1, 3), listOf(set.known, set.total))
        assertEquals(PortExamScore(2, 3), set.lastExam)

        viewModel.onStartAgain()
        assertEquals(0, viewModel.uiState.value.set!!.known)
        assertEquals(setOf("rwg-1"), repository.progress.value.known)
    }
}
