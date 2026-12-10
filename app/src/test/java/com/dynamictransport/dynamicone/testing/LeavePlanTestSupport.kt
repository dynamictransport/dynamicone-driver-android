package com.dynamictransport.dynamicone.testing

import com.dynamictransport.dynamicone.core.database.LeavePlanCacheEntity
import com.dynamictransport.dynamicone.core.database.LeavePlanCommandEntity
import com.dynamictransport.dynamicone.core.database.LeavePlanDao
import com.dynamictransport.dynamicone.core.sync.LeavePlanSyncScheduler
import com.dynamictransport.dynamicone.domain.model.LeavePlanCommandState
import com.dynamictransport.dynamicone.domain.model.LeavePlanFailure
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.time.Instant

class InMemoryLeavePlanDao : LeavePlanDao {
    private val commands = MutableStateFlow<List<LeavePlanCommandEntity>>(emptyList())
    private val cache = MutableStateFlow<Map<String, LeavePlanCacheEntity>>(emptyMap())

    val storedCommands: List<LeavePlanCommandEntity> get() = commands.value
    val storedCache: Map<String, LeavePlanCacheEntity> get() = cache.value

    private fun List<LeavePlanCommandEntity>.ordered() = sortedWith(compareBy<LeavePlanCommandEntity> { it.createdAt }.thenBy { it.commandId })

    override fun observeCommands(userId: String): Flow<List<LeavePlanCommandEntity>> = commands.map { list -> list.filter { it.userId == userId }.ordered() }

    override suspend fun getUnsent(userId: String): List<LeavePlanCommandEntity> = commands.value
        .filter { it.userId == userId && (it.state == LeavePlanCommandState.PENDING || it.state == LeavePlanCommandState.SENDING) }
        .ordered()

    override suspend fun getCommand(commandId: String): LeavePlanCommandEntity? = commands.value.firstOrNull { it.commandId == commandId }

    override suspend fun insertCommand(command: LeavePlanCommandEntity) {
        check(commands.value.none { it.commandId == command.commandId }) { "duplicate command id" }
        commands.update { it + command }
    }

    override suspend fun updateCommandState(commandId: String, state: LeavePlanCommandState, failure: LeavePlanFailure?, updatedAt: Instant) =
        commands.update { list -> list.map { if (it.commandId == commandId) it.copy(state = state, failure = failure, updatedAt = updatedAt) else it } }

    override suspend fun deleteCommand(commandId: String) = commands.update { list -> list.filterNot { it.commandId == commandId } }

    override fun observeCache(userId: String): Flow<LeavePlanCacheEntity?> = cache.map { it[userId] }

    override suspend fun upsertCache(cache: LeavePlanCacheEntity) = this.cache.update { it + (cache.userId to cache) }

    override suspend fun deleteCommandsForOtherUsers(userId: String) = commands.update { list -> list.filter { it.userId == userId } }

    override suspend fun deleteCacheForOtherUsers(userId: String) = cache.update { map -> map.filterKeys { it == userId } }

    override suspend fun deleteAllCommands() {
        commands.value = emptyList()
    }

    override suspend fun deleteAllCache() {
        cache.value = emptyMap()
    }
}

class RecordingLeavePlanSyncScheduler : LeavePlanSyncScheduler {
    val delaysSeconds = mutableListOf<Long>()
    val requests: Int get() = delaysSeconds.size

    override fun requestSend(delaySeconds: Long) {
        delaysSeconds += delaySeconds
    }
}

/** docs/29 §3 response bodies. Identifiers and dates are invented samples, not production data. */
object LeavePlanJson {
    private fun q(value: String?) = value?.let { "\"$it\"" } ?: "null"

    fun plan(
        id: String,
        start: String = "2027-03-01",
        end: String = "2027-03-20",
        state: String = "Pending",
        reason: String = "familyVisit",
        reasonText: String? = null,
        note: String? = null,
        suggestedStart: String? = null,
        suggestedEnd: String? = null,
        replaces: String? = null,
        pendingChange: String? = null,
        canResubmit: Boolean = state == "ChangesRequested",
        canWithdraw: Boolean = state == "Pending" || state == "ChangesRequested",
        canRequestChange: Boolean = state == "Approved",
    ) = """{"id":"$id","startDate":"$start","endDate":"$end","calendarDays":20,"reasonCode":"$reason","reasonText":${q(reasonText)},""" +
        """"state":"$state","submittedAtUtc":"2026-12-01T08:00:00Z","decidedAtUtc":null,"decidedByName":${q(if (state == "Pending") null else "Adem Uzun")},""" +
        """"decisionNote":${q(note)},"suggestedStartDate":${q(suggestedStart)},"suggestedEndDate":${q(suggestedEnd)},""" +
        """"replacesRequestId":${q(replaces)},"pendingChangeRequestId":${q(pendingChange)},""" +
        """"canResubmit":$canResubmit,"canWithdraw":$canWithdraw,"canRequestChange":$canRequestChange}"""

    fun list(vararg plans: String, year: Int = 2027, deadline: String = "2027-01-31", isOpen: Boolean = true) =
        """{"period":{"year":$year,"deadline":"$deadline","isOpen":$isOpen,"hasRequests":${plans.isNotEmpty()}},"items":[${plans.joinToString(",")}]}"""
}
