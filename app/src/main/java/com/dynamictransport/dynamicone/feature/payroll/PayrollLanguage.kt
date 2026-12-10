package com.dynamictransport.dynamicone.feature.payroll

import java.util.Locale

/**
 * The language a payroll is shown in. The server chooses it (`languageCode`, BCP 47, from the employee's citizenship);
 * the app only maps it onto the translations it has and never derives a language from anything else.
 *
 * - [formatLocale] formats the month, dates and numbers and tells the screen reader which language the text is in.
 * - [resourceLocale] selects the payroll string resources.
 */
data class PayrollDocumentLanguage(
    val formatLocale: Locale,
    val resourceLocale: Locale,
    /** False when the server asked for a language the app has no payroll translation for (English is shown). */
    val translated: Boolean,
)

object PayrollLanguages {

    /** Languages the whole app is translated into (`values-xx`). */
    val APP_LANGUAGES: Set<String> = setOf("en", "pl", "tr", "ru")

    /**
     * Languages with a payroll-only translation, stored as `values-b+xx+Qaaa`. The private-use script `Qaaa` keeps
     * Android from ever matching these folders to the phone's own language list: a partial `values-uk` would make a
     * phone set to [Ukrainian, Polish] show every other screen in English instead of Polish. Value: the script the
     * translation is written in, null for the language's default script.
     */
    val PAYROLL_ONLY_LANGUAGES: Map<String, String?> = mapOf(
        "be" to null,
        "uk" to null,
        "uz" to "Latn",
        "ky" to null,
        "tg" to null,
        "az" to "Latn",
    )

    const val PAYROLL_ONLY_SCRIPT = "Qaaa"

    /**
     * Null without a server tag: an older server, the screen keeps the app's language. An unknown language falls back
     * to English, the company's common language and that of the finance PDF, so that text and formats stay in one
     * language.
     */
    fun resolve(languageCode: String?): PayrollDocumentLanguage? {
        val requested = languageCode?.trim()?.takeIf { it.isNotEmpty() }?.let(Locale::forLanguageTag)
            ?.takeIf { it.language.isNotEmpty() } ?: return null
        val language = requested.language
        return when {
            language in APP_LANGUAGES -> PayrollDocumentLanguage(
                formatLocale = requested,
                resourceLocale = Locale.forLanguageTag(language),
                translated = true,
            )
            language in PAYROLL_ONLY_LANGUAGES -> PayrollDocumentLanguage(
                formatLocale = Locale.Builder()
                    .setLanguage(language)
                    .setScript(PAYROLL_ONLY_LANGUAGES[language].orEmpty())
                    .setRegion(requested.country)
                    .build(),
                resourceLocale = Locale.Builder().setLanguage(language).setScript(PAYROLL_ONLY_SCRIPT).build(),
                translated = true,
            )
            else -> PayrollDocumentLanguage(formatLocale = Locale.ENGLISH, resourceLocale = Locale.ENGLISH, translated = false)
        }
    }
}
