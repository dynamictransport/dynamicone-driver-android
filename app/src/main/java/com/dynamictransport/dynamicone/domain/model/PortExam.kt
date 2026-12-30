package com.dynamictransport.dynamicone.domain.model

/** The language the terminal's own test is taken in and the questions are shown in (docs/36). */
enum class ExamLanguage(val tag: String) {
    ENGLISH("en"),
    GERMAN("de"),
    DUTCH("nl"),
    ;

    companion object {
        fun forTag(tag: String?): ExamLanguage? = entries.firstOrNull { it.tag == tag }
    }
}

/** The driver's own language, shown under every question and answer as a help to understand it. */
enum class StudyTranslation(val tag: String) {
    TURKISH("tr"),
    RUSSIAN("ru"),
    ;

    companion object {
        fun forTag(tag: String?): StudyTranslation? = entries.firstOrNull { it.tag == tag }

        /** Without a choice: Turkish for a Turkish (or Azerbaijani) app, Russian for every other app language. */
        fun forAppLanguage(languageTag: String?): StudyTranslation =
            if (languageTag == "tr" || languageTag == "az") TURKISH else RUSSIAN
    }
}

/** One text of the study guide in the three exam languages and the two translations. */
data class PortExamText(val en: String, val de: String, val nl: String, val tr: String, val ru: String) {
    fun inExam(language: ExamLanguage): String = when (language) {
        ExamLanguage.ENGLISH -> en
        ExamLanguage.GERMAN -> de
        ExamLanguage.DUTCH -> nl
    }
    fun translated(translation: StudyTranslation): String = if (translation == StudyTranslation.RUSSIAN) ru else tr
}

data class PortExamQuestion(
    /** Stable over content updates: the progress on the phone is kept by it (`ect-delta-12`). */
    val id: String,
    val number: Int,
    val question: PortExamText,
    val answer: PortExamText,
    /** Options of the practice exam that are not the answer. */
    val wrongAnswers: List<PortExamText>,
)

/** The questions of one terminal (or the scenario questions). */
data class PortExamSet(val id: String, val title: PortExamText, val questions: List<PortExamQuestion>)

data class PortExamContent(val version: String, val sets: List<PortExamSet>) {
    fun set(id: String): PortExamSet? = sets.firstOrNull { it.id == id }
}

data class PortExamScore(val correct: Int, val total: Int)

/** What this account did with the study guide on this phone. */
data class PortExamProgress(
    val examLanguage: ExamLanguage = ExamLanguage.ENGLISH,
    /** Null until the driver chooses: the app language decides ([StudyTranslation.forAppLanguage]). */
    val translation: StudyTranslation? = null,
    /** Questions the driver marked as known. */
    val known: Set<String> = emptySet(),
    /** The last practice exam per set. */
    val lastExam: Map<String, PortExamScore> = emptyMap(),
) {
    fun knownIn(set: PortExamSet): Int = set.questions.count { it.id in known }
}

/** One question of a practice exam with its options in the order they are shown. */
data class PortExamItem(val question: PortExamQuestion, val options: List<PortExamOption>)

data class PortExamOption(val text: PortExamText, val correct: Boolean)
