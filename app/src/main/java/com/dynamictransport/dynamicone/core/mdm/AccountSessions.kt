package com.dynamictransport.dynamicone.core.mdm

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
