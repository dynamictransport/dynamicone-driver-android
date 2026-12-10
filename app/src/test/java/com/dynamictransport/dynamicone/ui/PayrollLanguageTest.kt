package com.dynamictransport.dynamicone.ui

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.core.design.theme.DynamicOneTheme
import com.dynamictransport.dynamicone.domain.model.MonthlyPayroll
import com.dynamictransport.dynamicone.domain.model.PayrollCurrency
import com.dynamictransport.dynamicone.domain.model.PayrollLine
import com.dynamictransport.dynamicone.feature.payroll.PayrollLanguages
import com.dynamictransport.dynamicone.feature.payroll.PayrollScreen
import com.dynamictransport.dynamicone.feature.payroll.PayrollUiState
import com.dynamictransport.dynamicone.testing.TEST_NOW
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale

/** The payroll follows the server's `languageCode`; the app and its other screens keep the phone's language. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class PayrollLanguageTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val november = YearMonth.of(2026, 11)

    private fun published(languageCode: String?) = MonthlyPayroll.Published(
        month = november,
        publishedAt = TEST_NOW,
        currencies = listOf(
            PayrollCurrency(
                currencyCode = "PLN",
                baseGross = BigDecimal("5000.10"),
                additions = listOf(PayrollLine("Bonus", BigDecimal("50.00"), LocalDate.of(2026, 11, 3))),
                deductions = listOf(PayrollLine("OtherDeduction", BigDecimal("120.00"), null)),
                grossEarnings = BigDecimal("5050.10"),
                totalDeductions = BigDecimal("120.00"),
                balanceBeforeStatutoryDeductions = BigDecimal("4930.10"),
            ),
        ),
        finalized = null,
        languageCode = languageCode,
    )

    private fun setScreen(payroll: MonthlyPayroll?, languageCode: String? = payroll?.languageCode) {
        composeRule.setContent {
            DynamicOneTheme(darkTheme = false) {
                PayrollScreen(
                    state = PayrollUiState(
                        month = november,
                        canGoBack = true,
                        canGoForward = false,
                        payroll = payroll,
                        languageCode = languageCode,
                    ),
                    onBack = {},
                    onPreviousMonth = {},
                    onNextMonth = {},
                    onRefresh = {},
                )
            }
        }
    }

    /** The language TalkBack is told for the text (a LocaleSpan built from the Compose span). */
    private fun SemanticsNodeInteraction.spokenLanguage(): String? =
        fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)?.firstOrNull()
            ?.spanStyles?.firstOrNull()?.item?.localeList?.firstOrNull()?.toLanguageTag()

    @Test
    @Config(qualifiers = "+tr")
    fun turkishPhoneShowsAUkrainianPayrollInUkrainian() {
        setScreen(published("uk"))

        // The screen's own controls stay in the phone's language.
        composeRule.onNodeWithText("Ücretlerim").assertExists()
        composeRule.onNodeWithContentDescription("Önceki ay").assertExists()
        // The document: month, headings, line types and the screen reader language.
        composeRule.onNodeWithText("Листопад 2026").assertExists()
        composeRule.onNodeWithText("Нарахування брутто").assertExists()
        assertEquals("uk", composeRule.onNodeWithText("Нарахування брутто").spokenLanguage())
        composeRule.onNodeWithText("Залишок до обов’язкових утримань").assertExists()
        composeRule.onNodeWithText("Премія").performScrollTo()
        composeRule.onNodeWithText("Інше утримання").performScrollTo()
        composeRule.onNodeWithText("Brüt kazanç").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "+en")
    fun englishPhoneShowsATurkishPayrollInTurkish() {
        setScreen(published("tr"))

        composeRule.onNodeWithText("My pay").assertExists()
        composeRule.onNodeWithText("Kasım 2026").assertExists()
        composeRule.onNodeWithText("Brüt kazanç").assertExists()
        assertEquals("tr", composeRule.onNodeWithText("Brüt kazanç").spokenLanguage())
        composeRule.onNodeWithText("Diğer kesinti").performScrollTo()
        composeRule.onNodeWithText("Gross earnings").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "+tr")
    fun withoutALanguageFromTheServerThePhoneLanguageIsUsed() {
        setScreen(published(null))

        composeRule.onNodeWithText("Kasım 2026").assertExists()
        composeRule.onNodeWithText("Brüt kazanç").assertExists()
    }

    @Test
    @Config(qualifiers = "+tr")
    fun aLanguageWithoutTranslationFallsBackToEnglishThroughout() {
        setScreen(published("ka-GE"))

        composeRule.onNodeWithText("Ücretlerim").assertExists()
        composeRule.onNodeWithText("November 2026").assertExists()
        composeRule.onNodeWithText("Gross earnings").assertExists()
        assertEquals("en", composeRule.onNodeWithText("Gross earnings").spokenLanguage())
    }

    @Test
    @Config(qualifiers = "+tr")
    fun aClosedMonthSaysSoInThePayrollLanguageAndShowsNoAmounts() {
        setScreen(MonthlyPayroll.Unpublished(november, "uk"))

        composeRule.onNodeWithText("Дані про виплати за цей місяць недоступні.").assertExists()
        composeRule.onNodeWithTag("payroll_currency_PLN").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "+tr")
    fun whileTheMonthLoadsTheLastServerLanguageNamesIt() {
        setScreen(payroll = null, languageCode = "uk")

        composeRule.onNodeWithText("Листопад 2026").assertExists()
        composeRule.onNodeWithTag("payroll_loading").assertExists()
    }

    // --- resources ---

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun resourcesFor(vararg tags: String) = context.createConfigurationContext(
        Configuration(context.resources.configuration).apply {
            setLocales(LocaleList(*tags.map(Locale::forLanguageTag).toTypedArray()))
        },
    ).resources

    @Test
    fun payrollOnlyTranslationsDoNotChangeTheLanguageOfTheOtherScreens() {
        // Android uses the first phone language the APK has any resource for. AndroidX already brings uk, be, uz,
        // ky and az, but not tg: a plain values-tg would turn a phone set to [Tajik, Russian] from Russian to English.
        val russian = resourcesFor("ru").getString(R.string.common_back)
        assertEquals(russian, resourcesFor("tg-TJ", "ru-RU").getString(R.string.common_back))
        assertEquals("Geri", resourcesFor("tg", "tr").getString(R.string.common_back))
        val appLocales = context.assets.javaClass.getMethod("getNonSystemLocales").invoke(context.assets) as Array<*>
        assertFalse(appLocales.contains("tg"))
        assertTrue(appLocales.contains("tg-Qaaa"))
    }

    @Test
    fun everyPayrollLanguageTranslatesEveryPayrollText() {
        val english = resourcesFor("en")
        val documentKeys = R.string::class.java.fields
            .filter { it.name.startsWith("payroll_") && it.name !in setOf("payroll_title", "payroll_previous_month", "payroll_next_month") }
            .map { it.name to it.getInt(null) }
        assertTrue(documentKeys.size >= 37)
        val languages = PayrollLanguages.APP_LANGUAGES - "en" + PayrollLanguages.PAYROLL_ONLY_LANGUAGES.keys
        languages.forEach { tag ->
            val language = PayrollLanguages.resolve(tag)!!
            assertTrue(language.translated)
            val resources = context.createConfigurationContext(
                Configuration(context.resources.configuration).apply { setLocale(language.resourceLocale) },
            ).resources
            documentKeys.forEach { (name, id) ->
                assertNotEquals("$tag $name", english.getString(id), resources.getString(id))
            }
        }
    }

    @Test
    fun theServerTagIsMappedOntoTheTranslations() {
        assertNull(PayrollLanguages.resolve(null))
        assertNull(PayrollLanguages.resolve(" "))
        PayrollLanguages.resolve("tr-TR")!!.let {
            assertEquals(Locale.forLanguageTag("tr-TR"), it.formatLocale)
            assertEquals(Locale.forLanguageTag("tr"), it.resourceLocale)
        }
        PayrollLanguages.resolve("uk-UA")!!.let {
            assertEquals(Locale.forLanguageTag("uk-UA"), it.formatLocale)
            assertEquals(Locale.forLanguageTag("uk-Qaaa"), it.resourceLocale)
        }
        assertEquals(Locale.forLanguageTag("uz-Latn-UZ"), PayrollLanguages.resolve("uz-UZ")!!.formatLocale)
        assertEquals(Locale.forLanguageTag("az-Latn"), PayrollLanguages.resolve("az")!!.formatLocale)
        PayrollLanguages.resolve("de")!!.let {
            assertFalse(it.translated)
            assertEquals(Locale.ENGLISH, it.formatLocale)
            assertEquals(Locale.ENGLISH, it.resourceLocale)
        }
    }
}
