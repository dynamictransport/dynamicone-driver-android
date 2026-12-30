package com.dynamictransport.dynamicone.domain.rules

import com.dynamictransport.dynamicone.domain.model.PortExamItem
import com.dynamictransport.dynamicone.domain.model.PortExamOption
import com.dynamictransport.dynamicone.domain.model.PortExamQuestion
import com.dynamictransport.dynamicone.domain.model.PortExamSet
import kotlin.random.Random

/** How the study cards and the practice exam of the port entrance study guide are put together (docs/36). */
object PortExamRules {

    /** Questions of one practice exam; a smaller set is asked whole. */
    const val EXAM_SIZE = 20

    /** The cards of a study round: what the driver does not know yet, in the order of the guide. */
    fun studyQueue(set: PortExamSet, known: Set<String>): List<PortExamQuestion> =
        set.questions.filterNot { it.id in known }

    /** A practice exam: random questions of the set, each with its options in random order. */
    fun buildExam(set: PortExamSet, random: Random = Random.Default, size: Int = EXAM_SIZE): List<PortExamItem> =
        set.questions.shuffled(random).take(size).map { question ->
            val options = question.wrongAnswers.map { PortExamOption(it, correct = false) } +
                PortExamOption(question.answer, correct = true)
            PortExamItem(question, options.shuffled(random))
        }
}
