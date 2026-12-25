package com.dynamictransport.dynamicone.core.mdm

import android.accounts.AccountManager
import android.accounts.AuthenticatorException
import android.accounts.OperationCanceledException
import android.app.Activity
import android.content.Context
import com.dynamictransport.dynamicone.core.common.AppLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * The Google account step of a phone's set-up (docs/29 §13.3). Android lets no app, device owner or not, add a
 * Google account by itself: the system's own screens open and a person types the password there. The app never sees
 * the password; it only learns the name of the account that was added.
 */
interface GoogleAccountAdder {
    /**
     * Opens the system's "add a Google account" screens on top of [activity] and waits for them to close.
     * @return the name of the added account, or null when nothing was added (closed, no network, no Google services).
     */
    suspend fun add(activity: Activity): String?
}

@Singleton
class AndroidGoogleAccountAdder @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val logger: AppLogger,
) : GoogleAccountAdder {

    override suspend fun add(activity: Activity): String? = suspendCancellableCoroutine { continuation ->
        val future = try {
            AccountManager.get(context).addAccount(
                GOOGLE_ACCOUNT_TYPE,
                null,
                null,
                null,
                activity,
                { done ->
                    val name = try {
                        done.result.getString(AccountManager.KEY_ACCOUNT_NAME)?.trim()?.takeIf { it.isNotEmpty() }
                    } catch (_: OperationCanceledException) {
                        null
                    } catch (e: AuthenticatorException) {
                        logger.warn("google account add", e)
                        null
                    } catch (e: IOException) {
                        logger.warn("google account add", e)
                        null
                    }
                    if (continuation.isActive) continuation.resume(name)
                },
                null,
            )
        } catch (e: RuntimeException) {
            // SecurityException where a policy forbids accounts, or a phone without account services.
            logger.warn("google account add", e)
            continuation.resume(null)
            return@suspendCancellableCoroutine
        }
        continuation.invokeOnCancellation { future.cancel(true) }
    }

    private companion object {
        const val GOOGLE_ACCOUNT_TYPE = "com.google"
    }
}
