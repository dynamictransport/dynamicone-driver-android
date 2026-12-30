package com.dynamictransport.dynamicone.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dynamictransport.dynamicone.core.design.theme.DynamicOneTheme
import com.dynamictransport.dynamicone.domain.model.AppModule
import com.dynamictransport.dynamicone.domain.model.ExamLanguage
import com.dynamictransport.dynamicone.domain.model.PortExamItem
import com.dynamictransport.dynamicone.domain.model.PortExamOption
import com.dynamictransport.dynamicone.domain.model.PortExamProgress
import com.dynamictransport.dynamicone.domain.model.PortExamScore
import com.dynamictransport.dynamicone.domain.model.StudyTranslation
import com.dynamictransport.dynamicone.feature.portexam.PortExamCardsScreen
import com.dynamictransport.dynamicone.feature.portexam.PortExamCardsUiState
import com.dynamictransport.dynamicone.feature.portexam.PortExamHomeScreen
import com.dynamictransport.dynamicone.feature.portexam.PortExamHomeUiState
import com.dynamictransport.dynamicone.feature.portexam.PortExamResult
import com.dynamictransport.dynamicone.feature.portexam.PortExamSetSummary
import com.dynamictransport.dynamicone.feature.portexam.PortExamTestScreen
import com.dynamictransport.dynamicone.feature.portexam.PortExamTestUiState
import com.dynamictransport.dynamicone.feature.profile.ProfileScreen
import com.dynamictransport.dynamicone.feature.profile.ProfileUiState
import com.dynamictransport.dynamicone.testing.examQuestion
import com.dynamictransport.dynamicone.testing.examText
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Port entrance exam study guide (docs/36): the texts in two languages, the one dominant action, the marked answer. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "tr-w411dp-h891dp")
class PortExamScreensTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val question = examQuestion("ect-delta", 1)
    private val german = PortExamProgress(examLanguage = ExamLanguage.GERMAN, translation = StudyTranslation.RUSSIAN)

    @Test
    fun theListShowsSetsInTheExamLanguageAndKeepsALanguageChoice() {
        var examLanguage: ExamLanguage? = null
        var opened: String? = null
        composeRule.setContent {
            DynamicOneTheme {
                PortExamHomeScreen(
                    state = PortExamHomeUiState(
                        loading = false,
                        sets = listOf(PortExamSetSummary("ect-delta", examText("ECT Delta"), total = 105, known = 12, lastExam = null)),
                    ),
                    onBack = {},
                    onOpenSet = { opened = it },
                    onExamLanguage = { examLanguage = it },
                    onTranslation = {},
                )
            }
        }

        // A Turkish app without a chosen translation: English questions, Turkish under them.
        composeRule.onNodeWithTag("port_exam_language_ENGLISH").assertIsSelected()
        composeRule.onNodeWithTag("port_exam_translation_TURKISH").assertIsSelected()
        composeRule.onNodeWithText("en ECT Delta").assertIsDisplayed()
        composeRule.onNodeWithText("105 sorudan 12 biliniyor").assertIsDisplayed()

        composeRule.onNodeWithTag("port_exam_language_GERMAN").performClick()
        assertEquals(ExamLanguage.GERMAN, examLanguage)
        // The third exam language of the Rotterdam terminals.
        composeRule.onNodeWithText("Nederlands").assertIsDisplayed()
        composeRule.onNodeWithTag("port_exam_language_DUTCH").assertHeightIsAtLeast(48.dp).performClick()
        composeRule.onNodeWithTag("port_exam_set_ect-delta").performClick()
        assertEquals(ExamLanguage.DUTCH, examLanguage)
        assertEquals("ect-delta", opened)
    }

    @Test
    fun aCardShowsTheQuestionInBothLanguagesAndTheAnswerOnlyAfterATap() {
        var state by mutableStateOf(PortExamCardsUiState(loading = false, card = question, remaining = 3, total = 3, progress = german))
        var known = 0
        composeRule.setContent {
            DynamicOneTheme {
                PortExamCardsScreen(
                    state = state,
                    onBack = {},
                    onReveal = { state = state.copy(revealed = true) },
                    onKnown = { known++ },
                    onAskAgain = {},
                    onStartAgain = {},
                    onPracticeExam = {},
                )
            }
        }

        composeRule.onNodeWithText("de question 1").assertIsDisplayed()
        composeRule.onNodeWithText("ru question 1").assertIsDisplayed()
        composeRule.onNodeWithText("de answer 1").assertDoesNotExist()
        composeRule.onNodeWithTag("port_exam_known").assertDoesNotExist()
        composeRule.onNodeWithText("Kalan kart: 3").assertIsDisplayed()

        composeRule.onNodeWithTag("port_exam_show_answer").assertHeightIsAtLeast(64.dp).performClick()

        composeRule.onNodeWithText("de answer 1").assertIsDisplayed()
        composeRule.onNodeWithText("ru answer 1").assertIsDisplayed()
        composeRule.onNodeWithTag("port_exam_ask_again").assertIsDisplayed()
        composeRule.onNodeWithTag("port_exam_known").assertHeightIsAtLeast(64.dp).performClick()
        assertEquals(1, known)
    }

    @Test
    fun aFinishedRoundOffersThePracticeExam() {
        var exam = 0
        composeRule.setContent {
            DynamicOneTheme {
                PortExamCardsScreen(
                    state = PortExamCardsUiState(loading = false, card = null, total = 3),
                    onBack = {},
                    onReveal = {},
                    onKnown = {},
                    onAskAgain = {},
                    onStartAgain = {},
                    onPracticeExam = { exam++ },
                )
            }
        }

        composeRule.onNodeWithTag("port_exam_cards_done").assertIsDisplayed()
        composeRule.onNodeWithTag("port_exam_practice").performClick()
        assertEquals(1, exam)
    }

    @Test
    fun anExamQuestionWaitsForAnAnswerThenMarksRightAndWrongInWords() {
        val item = PortExamItem(
            question,
            listOf(
                PortExamOption(question.wrongAnswers[0], correct = false),
                PortExamOption(question.answer, correct = true),
                PortExamOption(question.wrongAnswers[1], correct = false),
            ),
        )
        var state by mutableStateOf(PortExamTestUiState(loading = false, number = 1, total = 20, item = item))
        var next = 0
        composeRule.setContent {
            DynamicOneTheme {
                PortExamTestScreen(
                    state = state,
                    onBack = {},
                    onSelect = { state = state.copy(selected = it) },
                    onNext = { next++ },
                    onNewExam = {},
                    onStudyCards = {},
                )
            }
        }

        composeRule.onNodeWithText("Soru 1 / 20").assertIsDisplayed()
        composeRule.onNodeWithText("en answer 1").assertIsDisplayed()
        composeRule.onNodeWithText("tr answer 1").assertIsDisplayed()
        composeRule.onNodeWithText("Doğru").assertDoesNotExist()
        composeRule.onNodeWithTag("port_exam_next").assertIsNotEnabled()

        composeRule.onNodeWithTag("port_exam_option_0").performClick()

        composeRule.onNodeWithText("Yanlış").assertIsDisplayed()
        composeRule.onNodeWithText("Doğru").assertIsDisplayed()
        composeRule.onNodeWithTag("port_exam_next").performClick()
        assertEquals(1, next)
    }

    @Test
    fun theResultListsWhatWasWrongWithTheRightAnswer() {
        composeRule.setContent {
            DynamicOneTheme {
                PortExamTestScreen(
                    state = PortExamTestUiState(
                        loading = false,
                        number = 20,
                        total = 20,
                        result = PortExamResult(PortExamScore(19, 20), listOf(question)),
                    ),
                    onBack = {},
                    onSelect = {},
                    onNext = {},
                    onNewExam = {},
                    onStudyCards = {},
                )
            }
        }

        composeRule.onNodeWithText("Sonuç: 20 sorudan 19 doğru").assertIsDisplayed()
        composeRule.onNodeWithTag("port_exam_wrong_ect-delta-1").assertIsDisplayed()
        composeRule.onNodeWithText("en answer 1").assertIsDisplayed()
        composeRule.onNodeWithTag("port_exam_new_exam").assertIsDisplayed()
    }

    @Test
    fun onlyDriversGetTheStudyGuideOnTheProfile() {
        var modules by mutableStateOf(setOf(AppModule.DRIVER))
        var opened = 0
        composeRule.setContent {
            DynamicOneTheme {
                ProfileScreen(
                    state = ProfileUiState(modules = modules),
                    onOpenPortExam = { opened++ },
                    onRetryAll = {},
                    onAcknowledgeFailure = {},
                    onLogoutRequested = {},
                    onLogoutConfirmed = {},
                    onLogoutDismissed = {},
                    onSimulateOfflineChanged = {},
                    onResetDemoData = {},
                )
            }
        }

        composeRule.onNodeWithTag("profile_port_exam").performScrollTo().performClick()
        assertEquals(1, opened)

        modules = setOf(AppModule.OFFICE_ATTENDANCE)
        composeRule.onNodeWithTag("profile_port_exam").assertDoesNotExist()
    }
}
