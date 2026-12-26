package com.dynamictransport.dynamicone.data.real

import com.dynamictransport.dynamicone.core.mdm.AccountSessionCommands
import com.dynamictransport.dynamicone.core.mdm.AccountSignInOutcome
import com.dynamictransport.dynamicone.core.mdm.DeviceAccountReport
import com.dynamictransport.dynamicone.core.mdm.DeviceAccountSource
import com.dynamictransport.dynamicone.core.network.MdmAccountSessionRequestDto
import com.dynamictransport.dynamicone.core.network.MdmApi
import com.dynamictransport.dynamicone.core.security.SessionPreferences
import com.dynamictransport.dynamicone.core.security.TokenManager
import com.dynamictransport.dynamicone.domain.model.LoginResult
import com.dynamictransport.dynamicone.domain.model.SessionState
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/**
 * The office signs accounts in and out on a managed phone (docs/34 §3) and sees who is signed in (§2). The session
 * of a sign-in is fetched with the device credential; a password never reaches the phone this way.
 */
@Singleton
class OfficeAccountSessions @Inject constructor(
    // Only built once a command arrives: device management exists only with the real backend.
    private val auth: Provider<RealAuthRepository>,
    private val api: MdmApi,
    private val tokenManager: TokenManager,
    private val sessionPreferences: SessionPreferences,
) : AccountSessionCommands, DeviceAccountSource {

    override suspend fun signIn(commandId: String, userId: String?): AccountSignInOutcome {
        val repository = auth.get()
        val current = repository.sessionState.value
        if (userId != null && current is SessionState.LoggedIn && current.userId == userId) {
            // The office asks for an account this phone shows as signed in: only a session that still works on the
            // server is left alone. One that ended there is replaced by the command's session.
            when (repository.sessionWorks()) {
                true -> return AccountSignInOutcome.ALREADY_SIGNED_IN
                null -> return AccountSignInOutcome.OFFLINE
                false -> Unit
            }
        }
        return when (repository.signInByOffice { api.accountSession(MdmAccountSessionRequestDto(commandId)) }) {
            LoginResult.SUCCESS -> AccountSignInOutcome.SIGNED_IN
            LoginResult.APP_ACCESS_REQUIRED -> AccountSignInOutcome.NO_APP_ACCESS
            LoginResult.OFFLINE, LoginResult.SERVICE_UNAVAILABLE -> AccountSignInOutcome.OFFLINE
            else -> AccountSignInOutcome.FAILED
        }
    }

    override suspend fun signOut(): Boolean = auth.get().signOutByOffice()

    override suspend fun current(): DeviceAccountReport {
        val userId = sessionPreferences.userId()
        return DeviceAccountReport(
            signedIn = tokenManager.hasSession(),
            userId = userId,
            displayName = sessionPreferences.displayName()?.takeIf { userId != null },
        )
    }
}
