package com.dynamictransport.dynamicone

import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.LocaleList
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dynamictransport.dynamicone.core.design.theme.DynamicOneTheme
import com.dynamictransport.dynamicone.domain.model.MonthlyPayroll
import com.dynamictransport.dynamicone.domain.model.PayrollCurrency
import com.dynamictransport.dynamicone.domain.model.PayrollLine
import com.dynamictransport.dynamicone.feature.payroll.PayrollScreen
import com.dynamictransport.dynamicone.feature.payroll.PayrollUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale

/**
 * The payroll in the server's language on a real Android build (ICU month names, number formats, resource matching).
 * Run once with the app language set to Turkish and once to English (`cmd locale set-app-locales`); the screen's own
 * controls must follow that language, the payroll the server's. Screenshots land in the app's external files.
 */
@RunWith(AndroidJUnit4::class)
class PayrollLanguageDeviceTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val november = YearMonth.of(2026, 11)

    private fun published(languageCode: String?) = MonthlyPayroll.Published(
        month = november,
        publishedAt = Instant.parse("2026-12-02T09:30:00Z"),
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

    private fun show(payroll: MonthlyPayroll, name: String) {
        composeRule.setContent {
            DynamicOneTheme(darkTheme = false) {
                PayrollScreen(
                    state = PayrollUiState(november, canGoBack = true, canGoForward = false, payroll = payroll, languageCode = payroll.languageCode),
                    onBack = {},
                    onPreviousMonth = {},
                    onNextMonth = {},
                    onRefresh = {},
                )
            }
        }
        composeRule.waitForIdle()
        val app = context.resources.configuration.locales[0].toLanguageTag()
        File(context.getExternalFilesDir(null), "payroll-$name-app-$app.png").outputStream().use {
            composeRule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun spokenLanguage(text: String): String? = composeRule.onNodeWithText(text).fetchSemanticsNode().config
        .getOrNull(SemanticsProperties.Text)?.firstOrNull()?.spanStyles?.firstOrNull()?.item?.localeList?.firstOrNull()?.toLanguageTag()

    @Test
    fun ukrainianPayroll() {
        show(published("uk"), "uk")
        composeRule.onNodeWithText(context.getString(R.string.payroll_title)).assertExists()
        composeRule.onNodeWithContentDescription(context.getString(R.string.payroll_previous_month)).assertExists()
        composeRule.onNodeWithText("Листопад 2026").assertExists()
        composeRule.onNodeWithText("Нарахування брутто").assertExists()
        composeRule.onNodeWithText("Інше утримання").assertExists()
        assertEquals("uk", spokenLanguage("Нарахування брутто"))
    }

    @Test
    fun turkishPayroll() {
        show(published("tr"), "tr")
        composeRule.onNodeWithText(context.getString(R.string.payroll_title)).assertExists()
        composeRule.onNodeWithText("Kasım 2026").assertExists()
        composeRule.onNodeWithText("Brüt kazanç").assertExists()
        assertEquals("tr", spokenLanguage("Brüt kazanç"))
    }

    @Test
    fun payrollWithoutLanguageFollowsTheApp() {
        show(published(null), "none")
        composeRule.onNodeWithText(context.getString(R.string.payroll_gross_earnings)).assertExists()
    }

    @Test
    fun closedMonthShowsNoAmounts() {
        show(MonthlyPayroll.Unpublished(november, "uk"), "closed-uk")
        composeRule.onNodeWithText("Дані про виплати за цей місяць недоступні.").assertExists()
        composeRule.onNodeWithTag("payroll_currency_PLN").assertDoesNotExist()
    }

    @Test
    fun tajikOnlyForPayrollKeepsARussianSecondLanguage() {
        val resources = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply {
                setLocales(LocaleList(Locale.forLanguageTag("tg-TJ"), Locale.forLanguageTag("ru-RU")))
            },
        ).resources
        val russian = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag("ru")) },
        ).resources
        assertEquals(russian.getString(R.string.common_back), resources.getString(R.string.common_back))
    }
}
