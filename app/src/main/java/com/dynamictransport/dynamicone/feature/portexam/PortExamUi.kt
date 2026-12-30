package com.dynamictransport.dynamicone.feature.portexam

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.core.design.theme.DriverTheme
import com.dynamictransport.dynamicone.domain.model.ExamLanguage
import com.dynamictransport.dynamicone.domain.model.PortExamProgress
import com.dynamictransport.dynamicone.domain.model.PortExamText
import com.dynamictransport.dynamicone.domain.model.StudyTranslation
import com.dynamictransport.dynamicone.feature.common.currentLocale

/** Navigation argument of the set screens; the ViewModels read it by this name. */
const val PORT_EXAM_SET_ID_ARG = "setId"

/** The two languages a study screen writes its texts in. */
data class StudyLanguages(val exam: ExamLanguage, val translation: StudyTranslation)

/** The driver's choices; without a chosen translation the app language decides. */
@Composable
fun PortExamProgress.languages(): StudyLanguages =
    StudyLanguages(examLanguage, translation ?: StudyTranslation.forAppLanguage(currentLocale().language))

/** A text in the exam language with the driver's own language under it. */
@Composable
fun StudyText(
    text: PortExamText,
    languages: StudyLanguages,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.titleMedium,
) {
    Column(modifier = modifier) {
        Text(text.inExam(languages.exam), style = style)
        Spacer(Modifier.height(4.dp))
        Text(
            text = text.translated(languages.translation),
            style = MaterialTheme.typography.bodyMedium,
            color = DriverTheme.colors.muted,
        )
    }
}

/** Exam language (one of three) and translation (one of two). */
@Composable
fun StudyLanguageChoices(
    languages: StudyLanguages,
    onExamLanguage: (ExamLanguage) -> Unit,
    onTranslation: (StudyTranslation) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = modifier) {
        Choices(
            label = stringResource(R.string.port_exam_exam_language),
            options = ExamLanguage.entries.map { it to stringResource(it.label()) },
            selected = languages.exam,
            onSelect = onExamLanguage,
            tag = "port_exam_language",
        )
        Choices(
            label = stringResource(R.string.port_exam_translation),
            options = StudyTranslation.entries.map { it to stringResource(it.label()) },
            selected = languages.translation,
            onSelect = onTranslation,
            tag = "port_exam_translation",
        )
    }
}

private fun ExamLanguage.label(): Int = when (this) {
    ExamLanguage.ENGLISH -> R.string.language_en
    ExamLanguage.GERMAN -> R.string.port_exam_language_de
    ExamLanguage.DUTCH -> R.string.port_exam_language_nl
}

private fun StudyTranslation.label(): Int = when (this) {
    StudyTranslation.TURKISH -> R.string.language_tr
    StudyTranslation.RUSSIAN -> R.string.language_ru
}

@Composable
private fun <T : Enum<T>> Choices(
    label: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    tag: String,
) {
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge, color = DriverTheme.colors.muted)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().selectableGroup()) {
            options.forEach { (value, name) ->
                val isSelected = value == selected
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (isSelected) DriverTheme.colors.infoContainer else MaterialTheme.colorScheme.surfaceContainerLowest,
                    border = BorderStroke(
                        if (isSelected) 2.dp else 1.dp,
                        if (isSelected) DriverTheme.colors.brand else MaterialTheme.colorScheme.outlineVariant,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .selectable(selected = isSelected, onClick = { onSelect(value) }, role = Role.RadioButton)
                        .testTag("${tag}_${value.name}"),
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.heightIn(min = 52.dp).padding(horizontal = 8.dp)) {
                        Text(name, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}
