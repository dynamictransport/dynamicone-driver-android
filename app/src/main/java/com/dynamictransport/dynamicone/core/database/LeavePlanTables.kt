package com.dynamictransport.dynamicone.core.database

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import com.dynamictransport.dynamicone.domain.model.LeavePlanCommandKind
import com.dynamictransport.dynamicone.domain.model.LeavePlanCommandState
import com.dynamictransport.dynamicone.domain.model.LeavePlanFailure
import kotlinx.coroutines.flow.Flow
import java.time.Instant

/**
 * A leave plan command written before it is sent (docs/29, CLAUDE.md §4). The command id is the idempotency key: a lost
 * answer or a second tap never creates a second request. A command the server confirmed is deleted.
 */
@Entity(
    tableName = "leave_plan_commands",
    indices = [Index(value = ["userId", "state"])],
)
data class LeavePlanCommandEntity(
    @PrimaryKey val commandId: String,
    val userId: String,
    val kind: LeavePlanCommandKind,
    /** The request a resubmit or withdrawal is for; null for a new request. */
    val requestId: String?,
    /** ISO dates (`2027-03-01`). */
    val startDate: String?,
    val endDate: String?,
    /** [com.dynamictransport.dynamicone.domain.model.LeavePlanReason] wire name. */
    val reasonCode: String?,
    val reasonText: String?,
    val replacesRequestId: String?,
    val state: LeavePlanCommandState,
    val failure: LeavePlanFailure?,
    val createdAt: Instant,
    val updatedAt: Instant,
)

/** The last list the server returned, so the screen shows the requests offline and after a restart (JSON of the DTO). */
@Entity(tableName = "leave_plan_cache")
data class LeavePlanCacheEntity(
    @PrimaryKey val userId: String,
    val json: String,
    val readAt: Instant,
)

@Dao
interface LeavePlanDao {
    @Query("SELECT * FROM leave_plan_commands WHERE userId = :userId ORDER BY createdAt, commandId")
    fun observeCommands(userId: String): Flow<List<LeavePlanCommandEntity>>

    /** Waiting commands, oldest first; `SENDING` only remains after an interrupted send. */
    @Query("SELECT * FROM leave_plan_commands WHERE userId = :userId AND state IN ('PENDING', 'SENDING') ORDER BY createdAt, commandId")
    suspend fun getUnsent(userId: String): List<LeavePlanCommandEntity>

    @Query("SELECT * FROM leave_plan_commands WHERE commandId = :commandId")
    suspend fun getCommand(commandId: String): LeavePlanCommandEntity?

    @Insert
    suspend fun insertCommand(command: LeavePlanCommandEntity)

    @Query("UPDATE leave_plan_commands SET state = :state, failure = :failure, updatedAt = :updatedAt WHERE commandId = :commandId")
    suspend fun updateCommandState(commandId: String, state: LeavePlanCommandState, failure: LeavePlanFailure?, updatedAt: Instant)

    @Query("DELETE FROM leave_plan_commands WHERE commandId = :commandId")
    suspend fun deleteCommand(commandId: String)

    @Query("SELECT * FROM leave_plan_cache WHERE userId = :userId")
    fun observeCache(userId: String): Flow<LeavePlanCacheEntity?>

    @Upsert
    suspend fun upsertCache(cache: LeavePlanCacheEntity)

    @Query("DELETE FROM leave_plan_commands WHERE userId != :userId")
    suspend fun deleteCommandsForOtherUsers(userId: String)

    @Query("DELETE FROM leave_plan_cache WHERE userId != :userId")
    suspend fun deleteCacheForOtherUsers(userId: String)

    /** Signing out: the requests and the waiting commands leave the phone. */
    @Query("DELETE FROM leave_plan_commands")
    suspend fun deleteAllCommands()

    @Query("DELETE FROM leave_plan_cache")
    suspend fun deleteAllCache()
}
