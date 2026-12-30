package com.dynamictransport.dynamicone.data.portexam

import com.dynamictransport.dynamicone.domain.model.AppModule
import com.dynamictransport.dynamicone.domain.model.ExamLanguage
import com.dynamictransport.dynamicone.domain.model.PortExamProgress
import com.dynamictransport.dynamicone.domain.model.PortExamScore
import com.dynamictransport.dynamicone.domain.model.StudyTranslation
import com.dynamictransport.dynamicone.domain.model.UserProfile
import com.dynamictransport.dynamicone.testing.FakeAuthRepository
import com.dynamictransport.dynamicone.testing.InMemoryPreferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BundledPortExamRepositoryTest {

    private val text = """{"en": "T", "de": "T", "nl": "T", "tr": "T", "ru": "T"}"""
    private fun question(n: Int) = """{"n": $n, "q": $text, "a": $text, "wrong": [$text]}"""
    private val file = """
        {"version": "v1", "sets": [
          {"id": "delta", "title": $text, "questions": [${question(1)}, ${question(2)}, ${question(3)}]},
          {"id": "rwg", "title": $text, "questions": [${question(1)}]}
        ]}
    """.trimIndent()

    private val dataStore = InMemoryPreferencesDataStore()
    private val auth = FakeAuthRepository()
    private var reads = 0

    private fun repository(content: String = file) = BundledPortExamRepository(
        source = {
            reads++
            content
        },
        dataStore = dataStore,
        authRepository = auth,
        io = UnconfinedTestDispatcher(),
    )

    @Test
    fun `the guide is read from the app once`() = runTest {
        val repository = repository()

        assertEquals(listOf("delta", "rwg"), repository.content()!!.sets.map { it.id })
        repository.content()

        assertEquals(1, reads)
    }

    @Test
    fun `a file that cannot be read gives no guide instead of a crash`() = runTest {
        assertNull(repository(content = "{ not json").content())
    }

    @Test
    fun `a new account starts with English, no chosen translation and nothing known`() = runTest {
        assertEquals(PortExamProgress(), repository().observeProgress().first())
    }

    @Test
    fun `known cards, languages and the last exam are kept across restarts`() = runTest {
        val repository = repository()
        repository.setKnown("delta-1", known = true)
        repository.setKnown("delta-2", known = true)
        repository.setKnown("delta-2", known = false)
        repository.setExamLanguage(ExamLanguage.GERMAN)
        repository.setExamLanguage(ExamLanguage.DUTCH)
        repository.setTranslation(StudyTranslation.RUSSIAN)
        repository.saveExam("delta", PortExamScore(2, 3), wrongQuestionIds = emptySet())

        // A second instance over the same file: the app after a restart.
        assertEquals(
            PortExamProgress(
                examLanguage = ExamLanguage.DUTCH,
                translation = StudyTranslation.RUSSIAN,
                known = setOf("delta-1"),
                lastExam = mapOf("delta" to PortExamScore(2, 3)),
            ),
            repository().observeProgress().first(),
        )
    }

    @Test
    fun `an exam puts its wrong answers back into the cards and replaces the last score of that set only`() = runTest {
        val repository = repository()
        listOf("delta-1", "delta-2", "rwg-1").forEach { repository.setKnown(it, known = true) }
        repository.saveExam("rwg", PortExamScore(1, 1), wrongQuestionIds = emptySet())
        repository.saveExam("delta", PortExamScore(1, 3), wrongQuestionIds = setOf("delta-2", "delta-3"))
        repository.saveExam("delta", PortExamScore(3, 3), wrongQuestionIds = emptySet())

        val progress = repository.observeProgress().first()
        assertEquals(setOf("delta-1", "rwg-1"), progress.known)
        assertEquals(mapOf("rwg" to PortExamScore(1, 1), "delta" to PortExamScore(3, 3)), progress.lastExam)
    }

    @Test
    fun `starting a set again forgets its cards and keeps the other sets`() = runTest {
        val repository = repository()
        listOf("delta-1", "delta-3", "rwg-1").forEach { repository.setKnown(it, known = true) }

        repository.forgetSet("delta")

        assertEquals(setOf("rwg-1"), repository.observeProgress().first().known)
    }

    @Test
    fun `drivers who share a tablet each have their own progress, kept while the other is signed in`() = runTest {
        val repository = repository()
        repository.setKnown("delta-1", known = true)

        auth.driver.value = UserProfile("drv-2", "Ivan Petrov", null, "ru", setOf(AppModule.DRIVER), "drv-2")
        assertEquals(emptySet<String>(), repository.observeProgress().first().known)
        repository.setKnown("rwg-1", known = true)

        auth.driver.value = UserProfile("drv-1", "Mehmet Demir", "1027", "tr", setOf(AppModule.DRIVER), "drv-1")
        assertEquals(setOf("delta-1"), repository.observeProgress().first().known)
    }
}
