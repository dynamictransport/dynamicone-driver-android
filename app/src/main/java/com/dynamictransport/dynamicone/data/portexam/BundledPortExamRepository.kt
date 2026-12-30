package com.dynamictransport.dynamicone.data.portexam

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.dynamictransport.dynamicone.domain.model.ExamLanguage
import com.dynamictransport.dynamicone.domain.model.PortExamContent
import com.dynamictransport.dynamicone.domain.model.PortExamProgress
import com.dynamictransport.dynamicone.domain.model.PortExamScore
import com.dynamictransport.dynamicone.domain.model.StudyTranslation
import com.dynamictransport.dynamicone.domain.repository.AuthRepository
import com.dynamictransport.dynamicone.domain.repository.PortExamRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Qualifier

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class PortExamDataStore

/** Opens the study guide file that comes with the app. */
fun interface PortExamContentSource {
    fun read(): String
}

/**
 * The study guide from inside the app and the progress in a file of its own on the phone. Progress is kept per
 * account, so drivers who share a vehicle tablet do not see each other's cards; it stays at sign-out.
 */
class BundledPortExamRepository(
    private val source: PortExamContentSource,
    private val dataStore: DataStore<Preferences>,
    private val authRepository: AuthRepository,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : PortExamRepository {

    private val loading = Mutex()
    private var loaded: PortExamContent? = null

    override suspend fun content(): PortExamContent? = loading.withLock {
        loaded ?: withContext(io) {
            runCatching { PortExamContentParser.parse(source.read()) }.getOrNull()
        }.also { loaded = it }
    }

    private val accountId: Flow<String> =
        authRepository.observeProfile().map { it?.id ?: NO_ACCOUNT }.distinctUntilChanged()

    override fun observeProgress(): Flow<PortExamProgress> =
        combine(accountId, dataStore.data) { account, prefs -> read(prefs, account) }.distinctUntilChanged()

    override suspend fun setExamLanguage(language: ExamLanguage) {
        val account = accountId.first()
        dataStore.edit { it[examLanguageKey(account)] = language.tag }
    }

    override suspend fun setTranslation(translation: StudyTranslation) {
        val account = accountId.first()
        dataStore.edit { it[translationKey(account)] = translation.tag }
    }

    override suspend fun setKnown(questionId: String, known: Boolean) {
        val account = accountId.first()
        dataStore.edit { prefs ->
            val current = prefs[knownKey(account)].orEmpty()
            prefs[knownKey(account)] = if (known) current + questionId else current - questionId
        }
    }

    override suspend fun forgetSet(setId: String) {
        val ids = content()?.set(setId)?.questions?.map { it.id }.orEmpty().toSet()
        val account = accountId.first()
        dataStore.edit { prefs -> prefs[knownKey(account)] = prefs[knownKey(account)].orEmpty() - ids }
    }

    override suspend fun saveExam(setId: String, score: PortExamScore, wrongQuestionIds: Set<String>) {
        val account = accountId.first()
        dataStore.edit { prefs ->
            prefs[knownKey(account)] = prefs[knownKey(account)].orEmpty() - wrongQuestionIds
            val others = prefs[lastExamKey(account)].orEmpty().filterNot { it.startsWith("$setId$SCORE_SEPARATOR") }
            prefs[lastExamKey(account)] = (others + "$setId$SCORE_SEPARATOR${score.correct}/${score.total}").toSet()
        }
    }

    private fun read(prefs: Preferences, account: String) = PortExamProgress(
        examLanguage = ExamLanguage.forTag(prefs[examLanguageKey(account)]) ?: ExamLanguage.ENGLISH,
        translation = StudyTranslation.forTag(prefs[translationKey(account)]),
        known = prefs[knownKey(account)].orEmpty(),
        lastExam = prefs[lastExamKey(account)].orEmpty().mapNotNull(::score).toMap(),
    )

    /** `ect-delta=17/20` */
    private fun score(stored: String): Pair<String, PortExamScore>? {
        val setId = stored.substringBefore(SCORE_SEPARATOR, "").takeIf { it.isNotEmpty() } ?: return null
        val numbers = stored.substringAfter(SCORE_SEPARATOR).split("/").mapNotNull { it.toIntOrNull() }
        if (numbers.size != 2) return null
        return setId to PortExamScore(correct = numbers[0], total = numbers[1])
    }

    private companion object {
        const val NO_ACCOUNT = "none"
        const val SCORE_SEPARATOR = "="
        fun examLanguageKey(account: String) = stringPreferencesKey("exam_language:$account")
        fun translationKey(account: String) = stringPreferencesKey("translation:$account")
        fun knownKey(account: String) = stringSetPreferencesKey("known:$account")
        fun lastExamKey(account: String) = stringSetPreferencesKey("last_exam:$account")
    }
}
