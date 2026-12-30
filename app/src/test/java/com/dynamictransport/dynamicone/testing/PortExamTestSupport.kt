package com.dynamictransport.dynamicone.testing

import com.dynamictransport.dynamicone.domain.model.ExamLanguage
import com.dynamictransport.dynamicone.domain.model.PortExamContent
import com.dynamictransport.dynamicone.domain.model.PortExamProgress
import com.dynamictransport.dynamicone.domain.model.PortExamQuestion
import com.dynamictransport.dynamicone.domain.model.PortExamScore
import com.dynamictransport.dynamicone.domain.model.PortExamSet
import com.dynamictransport.dynamicone.domain.model.PortExamText
import com.dynamictransport.dynamicone.domain.model.StudyTranslation
import com.dynamictransport.dynamicone.domain.repository.PortExamRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** "Speed?" in the four languages: `en Speed?`, `de Speed?`, … so a test can tell which language is on the screen. */
fun examText(text: String) = PortExamText(en = "en $text", de = "de $text", nl = "nl $text", tr = "tr $text", ru = "ru $text")

fun examQuestion(setId: String, number: Int) = PortExamQuestion(
    id = "$setId-$number",
    number = number,
    question = examText("question $number"),
    answer = examText("answer $number"),
    wrongAnswers = listOf(examText("wrong $number a"), examText("wrong $number b")),
)

fun examSet(id: String = "ect-delta", questions: Int = 3) =
    PortExamSet(id = id, title = examText(id), questions = (1..questions).map { examQuestion(id, it) })

class FakePortExamRepository(
    var guide: PortExamContent? = PortExamContent("test", listOf(examSet("ect-delta", 3), examSet("rwg", 2))),
) : PortExamRepository {
    val progress = MutableStateFlow(PortExamProgress())
    val savedExams = mutableListOf<Triple<String, PortExamScore, Set<String>>>()

    override suspend fun content(): PortExamContent? = guide

    override fun observeProgress(): Flow<PortExamProgress> = progress

    override suspend fun setExamLanguage(language: ExamLanguage) = progress.update { it.copy(examLanguage = language) }

    override suspend fun setTranslation(translation: StudyTranslation) = progress.update { it.copy(translation = translation) }

    override suspend fun setKnown(questionId: String, known: Boolean) =
        progress.update { it.copy(known = if (known) it.known + questionId else it.known - questionId) }

    override suspend fun forgetSet(setId: String) =
        progress.update { current -> current.copy(known = current.known.filterNot { it.startsWith("$setId-") }.toSet()) }

    override suspend fun saveExam(setId: String, score: PortExamScore, wrongQuestionIds: Set<String>) {
        savedExams += Triple(setId, score, wrongQuestionIds)
        progress.update { it.copy(known = it.known - wrongQuestionIds, lastExam = it.lastExam + (setId to score)) }
    }
}
