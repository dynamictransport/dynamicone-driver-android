package com.dynamictransport.dynamicone.data.portexam

import com.dynamictransport.dynamicone.domain.model.ExamLanguage
import com.dynamictransport.dynamicone.domain.model.StudyTranslation
import com.dynamictransport.dynamicone.domain.rules.PortExamRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

/** The study guide that ships inside the app (docs/36): the real file must be complete in all four languages. */
class PortExamContentTest {

    private val guide = PortExamContentParser.parse(File("src/main/res/raw/port_exam.json").readText())

    @Test
    fun `the guide holds every set of the study guide with its questions`() {
        assertEquals(
            listOf("ect-delta" to 105, "ect-euromax" to 71, "scenarios" to 14, "delta2" to 10, "apm2" to 8, "rwg" to 15),
            guide.sets.map { it.id to it.questions.size },
        )
        guide.sets.forEach { set ->
            assertEquals("numbers of ${set.id}", (1..set.questions.size).toList(), set.questions.map { it.number })
        }
    }

    @Test
    fun `every question can be asked in the practice exam in every exam language and both translations`() {
        guide.sets.flatMap { it.questions }.forEach { question ->
            assertEquals("${question.id} wrong answers", 2, question.wrongAnswers.size)
            val options = question.wrongAnswers + question.answer
            val texts = ExamLanguage.entries.map { language -> options.map { it.inExam(language) } } +
                StudyTranslation.entries.map { translation -> options.map { it.translated(translation) } }
            // An option that reads like another one would make the question unanswerable in that language.
            texts.forEach { shown -> assertEquals("${question.id} options $shown", 3, shown.toSet().size) }
        }
    }

    @Test
    fun `a practice exam of the largest set asks twenty questions, a small set is asked whole`() {
        assertEquals(PortExamRules.EXAM_SIZE, PortExamRules.buildExam(guide.set("ect-delta")!!, Random(1)).size)
        assertEquals(8, PortExamRules.buildExam(guide.set("apm2")!!, Random(1)).size)
    }

    @Test
    fun `a text that is missing a language is an error of the file`() {
        val broken = """
            {"version": "x", "sets": [{"id": "s", "title": {"en": "S", "de": "S", "nl": "S", "tr": "S", "ru": "S"}, "questions": [
              {"n": 1, "q": {"en": "Q", "de": "Q", "tr": "Q", "ru": "Q"}, "a": {"en": "A", "de": "A", "nl": "A", "tr": "A", "ru": "A"},
               "wrong": [{"en": "W", "de": "W", "nl": "W", "tr": "W", "ru": "W"}]}
            ]}]}
        """.trimIndent()

        val error = assertThrows(IllegalArgumentException::class.java) { PortExamContentParser.parse(broken) }
        assertTrue(error.message!!.contains("s-1 question"))
    }

    @Test
    fun `a question without a wrong answer or a number used twice is refused`() {
        fun file(questions: String) =
            """{"version": "x", "sets": [{"id": "s", "title": {"en": "S", "de": "S", "nl": "S", "tr": "S", "ru": "S"}, "questions": [$questions]}]}"""
        val text = """{"en": "T", "de": "T", "nl": "T", "tr": "T", "ru": "T"}"""

        assertThrows(IllegalArgumentException::class.java) {
            PortExamContentParser.parse(file("""{"n": 1, "q": $text, "a": $text, "wrong": []}"""))
        }
        assertThrows(IllegalArgumentException::class.java) {
            val question = """{"n": 1, "q": $text, "a": $text, "wrong": [$text]}"""
            PortExamContentParser.parse(file("$question, $question"))
        }
    }
}
