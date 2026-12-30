package com.dynamictransport.dynamicone.data.portexam

import com.dynamictransport.dynamicone.domain.model.PortExamContent
import com.dynamictransport.dynamicone.domain.model.PortExamQuestion
import com.dynamictransport.dynamicone.domain.model.PortExamSet
import com.dynamictransport.dynamicone.domain.model.PortExamText
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Reads `res/raw/port_exam.json`, the study guide that comes with the app (docs/36). The file is edited by hand, so
 * a text that is missing in one language is an error of the file (the unit test stops it), not something to show.
 */
object PortExamContentParser {

    private val json = Json { ignoreUnknownKeys = true }

    /** @throws IllegalArgumentException or a serialization error when the file does not hold a usable guide. */
    fun parse(text: String): PortExamContent {
        val file = json.decodeFromString(FileDto.serializer(), text)
        val sets = file.sets.map { set ->
            PortExamSet(
                id = set.id,
                title = set.title.toText("${set.id} title"),
                questions = set.questions.map { question ->
                    val id = "${set.id}-${question.n}"
                    require(question.wrong.isNotEmpty()) { "$id has no wrong answer" }
                    PortExamQuestion(
                        id = id,
                        number = question.n,
                        question = question.q.toText("$id question"),
                        answer = question.a.toText("$id answer"),
                        wrongAnswers = question.wrong.map { it.toText("$id wrong answer") },
                    )
                },
            )
        }
        require(sets.isNotEmpty() && sets.all { it.questions.isNotEmpty() }) { "a set without questions" }
        val ids = sets.flatMap { set -> set.questions.map { it.id } }
        require(ids.size == ids.toSet().size) { "a question number is used twice in a set" }
        return PortExamContent(version = file.version, sets = sets)
    }

    private fun TextDto.toText(what: String): PortExamText {
        require(listOf(en, de, nl, tr, ru).none { it.isBlank() }) { "$what is missing a language" }
        return PortExamText(en = en, de = de, nl = nl, tr = tr, ru = ru)
    }

    @Serializable
    private data class FileDto(val version: String, val sets: List<SetDto>)

    @Serializable
    private data class SetDto(val id: String, val title: TextDto, val questions: List<QuestionDto>)

    @Serializable
    private data class QuestionDto(val n: Int, val q: TextDto, val a: TextDto, val wrong: List<TextDto>)

    @Serializable
    private data class TextDto(
        val en: String = "",
        val de: String = "",
        val nl: String = "",
        val tr: String = "",
        val ru: String = "",
    )
}
