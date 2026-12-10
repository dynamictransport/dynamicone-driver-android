package com.dynamictransport.dynamicone.data.real

import com.dynamictransport.dynamicone.core.common.IdGenerator
import com.dynamictransport.dynamicone.core.database.LeavePlanCacheEntity
import com.dynamictransport.dynamicone.core.database.LeavePlanCommandEntity
import com.dynamictransport.dynamicone.core.database.LeavePlanDao
import com.dynamictransport.dynamicone.core.network.DriverErrorCodes
import com.dynamictransport.dynamicone.core.network.LeavePlanCommandDto
import com.dynamictransport.dynamicone.core.network.LeavePlanDto
import com.dynamictransport.dynamicone.core.network.LeavePlanListDto
import com.dynamictransport.dynamicone.core.network.LeavePlanRequestDto
import com.dynamictransport.dynamicone.core.network.MobileApi
import com.dynamictransport.dynamicone.core.network.RemoteException
import com.dynamictransport.dynamicone.core.security.SessionPreferences
import com.dynamictransport.dynamicone.core.sync.LeavePlanSyncScheduler
import com.dynamictransport.dynamicone.domain.model.LeavePlanCommandKind
import com.dynamictransport.dynamicone.domain.model.LeavePlanCommandState
import com.dynamictransport.dynamicone.domain.model.LeavePlanDraft
import com.dynamictransport.dynamicone.domain.model.LeavePlanFailure
import com.dynamictransport.dynamicone.domain.model.LeavePlanOverview
import com.dynamictransport.dynamicone.domain.model.LeavePlanReason
import com.dynamictransport.dynamicone.domain.model.LeavePlanSendResult
import com.dynamictransport.dynamicone.domain.model.LocalLeavePlanCommand
import com.dynamictransport.dynamicone.domain.model.RefreshResult
import com.dynamictransport.dynamicone.domain.repository.LeavePlanRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.time.Clock
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Leave planning against the Mobile API (docs/29_LEAVE_PLANNING.md). The last list is cached per account so the screen
 * works offline. A command is written to the phone with a new command id before it is sent; when the server cannot be
 * reached it goes again automatically with the same id (the server is idempotent: 201 the first time, 200 for the same
 * command again). Only the server's answer changes a request's state on screen.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class RealLeavePlanRepository @Inject constructor(
    private val api: MobileApi,
    private val tracker: ApiActivityTracker,
    private val dao: LeavePlanDao,
    private val sessionPreferences: SessionPreferences,
    private val scheduler: LeavePlanSyncScheduler,
    private val ids: IdGenerator,
    private val clock: Clock,
    private val json: Json,
) : LeavePlanRepository, LeavePlanSessionData {

    private val readMutex = Mutex()
    private val sendMutex = Mutex()

    override fun observeOverview(): Flow<LeavePlanOverview?> = sessionPreferences.userIdChanges.flatMapLatest { userId ->
        if (userId == null) {
            flowOf(null)
        } else {
            dao.observeCache(userId).map { cache ->
                cache?.let { row ->
                    runCatching { json.decodeFromString(LeavePlanListDto.serializer(), row.json) }.getOrNull()
                        ?.let { LeavePlanMapping.overview(it, row.readAt) }
                }
            }
        }
    }.distinctUntilChanged()

    override fun observeLocalCommands(): Flow<List<LocalLeavePlanCommand>> = sessionPreferences.userIdChanges.flatMapLatest { userId ->
        if (userId == null) flowOf(emptyList()) else dao.observeCommands(userId).map { rows -> rows.map(::toLocal) }
    }.distinctUntilChanged()

    override suspend fun refresh(): RefreshResult = readMutex.withLock {
        val userId = sessionPreferences.userId() ?: return@withLock RefreshResult.SESSION_EXPIRED
        // Safety net: a command still waiting on the phone is handed to the background send whenever the list is read.
        if (dao.getUnsent(userId).isNotEmpty()) scheduler.requestSend()
        try {
            val list = tracker.call { api.leavePlans() }
            dao.upsertCache(LeavePlanCacheEntity(userId, json.encodeToString(LeavePlanListDto.serializer(), list), clock.instant()))
            tracker.markReadSucceeded()
            RefreshResult.SUCCESS
        } catch (e: CancellationException) {
            throw e
        } catch (e: RemoteException) {
            when {
                e is RemoteException.Forbidden && e.problem?.code != DriverErrorCodes.PASSWORD_CHANGE_REQUIRED -> RefreshResult.ACCESS_REQUIRED
                e is RemoteException.NotFound && !e.isApiDisabled -> RefreshResult.NOT_SUPPORTED
                else -> e.toRefreshResult()
            }
        }
    }

    override suspend fun submit(draft: LeavePlanDraft): LeavePlanSendResult =
        store(LeavePlanCommandKind.SUBMIT, requestId = null, draft = draft)

    override suspend fun resubmit(requestId: String, draft: LeavePlanDraft): LeavePlanSendResult =
        store(LeavePlanCommandKind.RESUBMIT, requestId = requestId, draft = draft.copy(replacesRequestId = null))

    override suspend fun withdraw(requestId: String): LeavePlanSendResult =
        store(LeavePlanCommandKind.WITHDRAW, requestId = requestId, draft = null)

    override suspend fun dismissFailed(commandId: String) {
        val command = dao.getCommand(commandId) ?: return
        if (command.state == LeavePlanCommandState.FAILED) dao.deleteCommand(commandId)
    }

    override suspend fun sendPending(): Boolean = sendMutex.withLock {
        // Without the account's session nothing can be sent; signing in again starts the next attempt.
        val userId = sessionPreferences.userId() ?: return@withLock true
        for (command in dao.getUnsent(userId)) {
            // The server is not reachable: stop here, the worker tries again with backoff.
            if (send(command, scheduleRetry = false) is LeavePlanSendResult.Saved) return@withLock false
        }
        true
    }

    /** Signing out keeps nothing; an expired session keeps the waiting commands (same account signs in again). */
    override suspend fun clearStored() {
        dao.deleteAllCommands()
        dao.deleteAllCache()
    }

    override suspend fun keepOnly(userId: String) {
        dao.deleteCommandsForOtherUsers(userId)
        dao.deleteCacheForOtherUsers(userId)
    }

    private suspend fun store(kind: LeavePlanCommandKind, requestId: String?, draft: LeavePlanDraft?): LeavePlanSendResult {
        val userId = sessionPreferences.userId() ?: return LeavePlanSendResult.NotLoggedIn
        return sendMutex.withLock {
            // A second tap or a second screen: the same command for the same request is already waiting.
            val waiting = dao.getUnsent(userId).firstOrNull { it.kind == kind && kind != LeavePlanCommandKind.SUBMIT && it.requestId == requestId }
            val entity = waiting ?: newCommand(userId, kind, requestId, draft).also { dao.insertCommand(it) }
            send(entity, scheduleRetry = true)
        }
    }

    private fun newCommand(userId: String, kind: LeavePlanCommandKind, requestId: String?, draft: LeavePlanDraft?): LeavePlanCommandEntity {
        val now = clock.instant()
        return LeavePlanCommandEntity(
            commandId = ids.newId(),
            userId = userId,
            kind = kind,
            requestId = requestId,
            startDate = draft?.startDate?.toString(),
            endDate = draft?.endDate?.toString(),
            reasonCode = draft?.reason?.wireName,
            reasonText = draft?.reasonText?.trim()?.takeIf { draft.reason == LeavePlanReason.OTHER && it.isNotEmpty() },
            replacesRequestId = draft?.replacesRequestId,
            state = LeavePlanCommandState.PENDING,
            failure = null,
            createdAt = now,
            updatedAt = now,
        )
    }

    private suspend fun send(command: LeavePlanCommandEntity, scheduleRetry: Boolean): LeavePlanSendResult {
        dao.updateCommandState(command.commandId, LeavePlanCommandState.SENDING, null, clock.instant())
        val response: LeavePlanDto = try {
            tracker.call { call(command) }
        } catch (e: CancellationException) {
            // The screen was left while sending: the stored command goes in the background with the same command id.
            withContext(NonCancellable) {
                dao.updateCommandState(command.commandId, LeavePlanCommandState.PENDING, null, clock.instant())
                scheduler.requestSend()
            }
            throw e
        } catch (e: RemoteException) {
            return when (val outcome = LeavePlanMapping.outcome(e)) {
                is LeavePlanOutcome.Retry -> waitForRetry(command, scheduleRetry, outcome.delaySeconds)
                is LeavePlanOutcome.Rejected -> {
                    dao.updateCommandState(command.commandId, LeavePlanCommandState.FAILED, outcome.failure, clock.instant())
                    if (outcome.reread) refresh()
                    LeavePlanSendResult.Failed(outcome.failure)
                }
            }
        } catch (e: IllegalArgumentException) {
            // A row this version cannot send (broken dates): it can never succeed.
            dao.updateCommandState(command.commandId, LeavePlanCommandState.FAILED, LeavePlanFailure.INVALID, clock.instant())
            return LeavePlanSendResult.Failed(LeavePlanFailure.INVALID)
        }
        val plan = LeavePlanMapping.plan(response) ?: return waitForRetry(command, scheduleRetry)
        dao.deleteCommand(command.commandId)
        // The list is read again so every request (also a replaced one) shows the server's state.
        refresh()
        return LeavePlanSendResult.Sent(plan)
    }

    private suspend fun call(command: LeavePlanCommandEntity): LeavePlanDto = when (command.kind) {
        LeavePlanCommandKind.SUBMIT -> api.submitLeavePlan(request(command))
        LeavePlanCommandKind.RESUBMIT -> api.resubmitLeavePlan(requireNotNull(command.requestId), request(command))
        LeavePlanCommandKind.WITHDRAW -> api.withdrawLeavePlan(requireNotNull(command.requestId), LeavePlanCommandDto(command.commandId))
    }

    private fun request(command: LeavePlanCommandEntity) = LeavePlanRequestDto(
        commandId = command.commandId,
        startDate = requireNotNull(command.startDate),
        endDate = requireNotNull(command.endDate),
        reasonCode = requireNotNull(command.reasonCode),
        reasonText = command.reasonText,
        replacesRequestId = command.replacesRequestId,
    )

    private suspend fun waitForRetry(command: LeavePlanCommandEntity, scheduleRetry: Boolean, delaySeconds: Long = 0L): LeavePlanSendResult {
        dao.updateCommandState(command.commandId, LeavePlanCommandState.PENDING, null, clock.instant())
        if (scheduleRetry) scheduler.requestSend(delaySeconds)
        return LeavePlanSendResult.Saved
    }

    private fun toLocal(entity: LeavePlanCommandEntity): LocalLeavePlanCommand {
        val start = entity.startDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val end = entity.endDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val reason = LeavePlanReason.fromWire(entity.reasonCode)
        return LocalLeavePlanCommand(
            commandId = entity.commandId,
            kind = entity.kind,
            requestId = entity.requestId,
            draft = if (start != null && end != null && reason != null) {
                LeavePlanDraft(start, end, reason, entity.reasonText, entity.replacesRequestId)
            } else {
                null
            },
            state = entity.state,
            failure = entity.failure,
            createdAt = entity.createdAt,
        )
    }
}

/**
 * The account's leave plans on the phone (docs/29). Waiting commands survive an expired session (the same account sends
 * them after signing in again) but not an explicit sign-out or another account signing in.
 */
interface LeavePlanSessionData {
    suspend fun clearStored()

    suspend fun keepOnly(userId: String)

    object None : LeavePlanSessionData {
        override suspend fun clearStored() = Unit

        override suspend fun keepOnly(userId: String) = Unit
    }
}
