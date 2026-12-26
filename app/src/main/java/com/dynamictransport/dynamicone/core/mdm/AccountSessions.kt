package com.dynamictransport.dynamicone.core.mdm

import com.dynamictransport.dynamicone.domain.model.SessionState
import com.dynamictransport.dynamicone.domain.repository.DeviceManagementRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** How the phone answered an `account.signIn` command (docs/34 §3.1). */
enum class AccountSignInOutcome {
    SIGNED_IN,

    /** The account the office named is the one that is signed in: nothing changed. */
    ALREADY_SIGNED_IN,

    /** The account has no module this app can show. */
    NO_APP_ACCESS,

    /** The session could not be fetched now; the command is over and the office sends a new one. */
    OFFLINE,
    FAILED,
}

/**
 * The account side of the office's commands (docs/34 §3), implemented by `data/real`. The office never sends a
 * password or a token in a command: the phone fetches the session with its own device credential.
 */
interface AccountSessionCommands {
    /**
     * Signs the account of [commandId] in. Whoever is signed in is signed out first, unless it is [userId].
     */
    suspend fun signIn(commandId: String, userId: String?): AccountSignInOutcome

    /** @return false when nobody was signed in. */
    suspend fun signOut(): Boolean

    /** A build without the real backend: the office cannot manage accounts on it. */
    object Unavailable : AccountSessionCommands {
        override suspend fun signIn(commandId: String, userId: String?) = AccountSignInOutcome.FAILED

        override suspend fun signOut() = false
    }
}

/** Who uses the app on this phone, as every check-in reports it (docs/34 §2). */
data class DeviceAccountReport(
    val signedIn: Boolean,
    /** Null while the account still has to change its password: `me` was not read yet. */
    val userId: String?,
    val displayName: String?,
)

fun interface DeviceAccountSource {
    /** Null: this build reports nothing about accounts. */
    suspend fun current(): DeviceAccountReport?

    object None : DeviceAccountSource {
        override suspend fun current(): DeviceAccountReport? = null
    }
}

/**
 * docs/34 §2: the office reads who is signed in from the check-in. A sign-in, a sign-out and a session that ended are
 * therefore told at once and not with the next periodic check-in: until then the office would see the account that
 * was there before and could not sign a driver in again.
 */
@Singleton
class DeviceAccountChanges @Inject constructor(
    private val repository: DeviceManagementRepository,
    private val scheduler: DeviceCheckInScheduler,
) {
    /** Runs until cancelled. The account that is there at process start is reported by the start-up check-in. */
    suspend fun follow(sessions: Flow<SessionState>) {
        sessions
            .filter { it !is SessionState.Loading }
            .map { (it as? SessionState.LoggedIn)?.userId }
            .distinctUntilChanged()
            .drop(1)
            .collect { if (repository.isEnrolled()) scheduler.requestCheckIn() }
    }
}
