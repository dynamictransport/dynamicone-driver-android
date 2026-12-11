package com.dynamictransport.dynamicone.app

import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.dynamictransport.dynamicone.core.common.ApplicationScope
import com.dynamictransport.dynamicone.core.security.SessionPreferences
import com.dynamictransport.dynamicone.domain.repository.AuthRepository
import com.dynamictransport.dynamicone.feature.common.AppLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** The per-app language of Android (AppCompat). A null tag is the phone language. */
interface AppLocales {
    fun current(): String?

    suspend fun apply(tag: String?)
}

class AndroidAppLocales @Inject constructor() : AppLocales {
    override fun current(): String? {
        val locales = AppCompatDelegate.getApplicationLocales()
        return if (locales.isEmpty) null else locales[0]?.language?.takeIf { it.isNotEmpty() }
    }

    override suspend fun apply(tag: String?) = withContext(Dispatchers.Main.immediate) {
        AppCompatDelegate.setApplicationLocales(tag?.let { LocaleListCompat.forLanguageTags(it) } ?: LocaleListCompat.getEmptyLocaleList())
    }
}

/** Records the person's own language pick for the signed-in account (or the next one) and applies it. */
interface AppLanguageChooser {
    suspend fun choose(language: AppLanguage)
}

/**
 * App language (docs/30): the person's own pick for the signed-in account on this device wins; without one the app opens
 * in `me.languageCode` (citizenship language chosen by the server) when the app has that language, otherwise in the
 * phone language.
 */
@Singleton
class AppLanguageController @Inject constructor(
    private val authRepository: AuthRepository,
    private val preferences: SessionPreferences,
    private val locales: AppLocales,
    @param:ApplicationScope private val scope: CoroutineScope,
) : AppLanguageChooser {
    private val mutex = Mutex()
    private var started = false

    /** Called by the activity: AppCompat knows the per-app language only once an activity exists. Runs once. */
    fun start() {
        if (started) return
        started = true
        scope.launch {
            mutex.withLock { keepEarlierPick() }
            authRepository.observeProfile()
                .map { profile -> profile?.let { it.id to it.languageCode } }
                .distinctUntilChanged()
                .collect { account -> if (account != null) mutex.withLock { applyFor(account.first, account.second) } }
        }
    }

    /** A pick in Profile or on the sign-in screen. */
    override suspend fun choose(language: AppLanguage) = mutex.withLock {
        val tag = language.tag.orEmpty()
        val userId = authRepository.observeProfile().first()?.id
        if (userId == null) preferences.setPendingLanguageChoice(tag) else preferences.setLanguageChoice(userId, tag)
        apply(language.tag)
    }

    /** Before this version a language picked on the device was the only setting: it stays the person's choice. */
    private suspend fun keepEarlierPick() {
        if (preferences.languageChoicesMigrated()) return
        val earlier = locales.current()
        if (earlier != null) {
            val userId = preferences.userId()
            if (userId == null) preferences.setPendingLanguageChoice(earlier) else preferences.setLanguageChoice(userId, earlier)
        }
        preferences.setLanguageChoicesMigrated()
    }

    private suspend fun applyFor(userId: String, serverLanguage: String?) {
        preferences.takePendingLanguageChoice()?.let { preferences.setLanguageChoice(userId, it) }
        // Changed in the phone's settings (Apps → language) since the app last set it: that is the person's pick too.
        val applied = preferences.appliedLanguage()
        val current = locales.current()
        if (applied != null && current != languageOf(applied.ifEmpty { null })) preferences.setLanguageChoice(userId, current.orEmpty())
        val target = when (val choice = preferences.languageChoice(userId)) {
            null -> AppLanguage.forTag(serverLanguage)?.tag
            else -> choice.ifEmpty { null }
        }
        apply(target)
    }

    private suspend fun apply(tag: String?) {
        // Changing the language recreates the screens: only when it really changes.
        val language = languageOf(tag)
        preferences.setAppliedLanguage(language.orEmpty())
        if (locales.current() != language) locales.apply(tag)
    }

    private fun languageOf(tag: String?): String? = tag?.let { Locale.forLanguageTag(it).language }?.takeIf { it.isNotEmpty() }
}
