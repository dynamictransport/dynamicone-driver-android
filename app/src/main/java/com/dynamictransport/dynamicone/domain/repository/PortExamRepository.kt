package com.dynamictransport.dynamicone.domain.repository

import com.dynamictransport.dynamicone.domain.model.ExamLanguage
import com.dynamictransport.dynamicone.domain.model.PortExamContent
import com.dynamictransport.dynamicone.domain.model.PortExamProgress
import com.dynamictransport.dynamicone.domain.model.PortExamScore
import com.dynamictransport.dynamicone.domain.model.StudyTranslation
import kotlinx.coroutines.flow.Flow

/**
 * The port entrance exam study guide (docs/36): questions that come with the app, and what the signed-in account
 * did with them on this phone. Nothing of it is sent to a server.
 */
interface PortExamRepository {

    /** The questions; null when the file inside the app cannot be read. */
    suspend fun content(): PortExamContent?

    fun observeProgress(): Flow<PortExamProgress>

    suspend fun setExamLanguage(language: ExamLanguage)

    suspend fun setTranslation(translation: StudyTranslation)

    suspend fun setKnown(questionId: String, known: Boolean)

    /** Every card of the set is asked again. */
    suspend fun forgetSet(setId: String)

    /** Keeps the score of a practice exam; the questions answered wrongly go back to the cards. */
    suspend fun saveExam(setId: String, score: PortExamScore, wrongQuestionIds: Set<String>)
}
