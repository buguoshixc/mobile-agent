package com.mobileagent.core.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface SessionDao {
    @Query("SELECT * FROM sessions ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<SessionEntity>>

    @Query("SELECT * FROM sessions WHERE id = :id")
    suspend fun getById(id: String): SessionEntity?

    @Upsert
    suspend fun upsert(entity: SessionEntity)

    @Query("UPDATE sessions SET title = :title, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateTitle(id: String, title: String, updatedAt: Long)

    @Query("UPDATE sessions SET updatedAt = :updatedAt WHERE id = :id")
    suspend fun touch(id: String, updatedAt: Long)

    @Query("DELETE FROM sessions WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE sessionId = :sessionId ORDER BY timestamp ASC")
    fun observeBySession(sessionId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE sessionId = :sessionId ORDER BY timestamp ASC")
    suspend fun getBySession(sessionId: String): List<MessageEntity>

    @Upsert
    suspend fun upsert(entity: MessageEntity)

    @Query("UPDATE sessions SET updatedAt = :updatedAt WHERE id = :sessionId")
    suspend fun touchSession(sessionId: String, updatedAt: Long)

    @Transaction
    suspend fun upsertMessageAndTouchSession(entity: MessageEntity) {
        upsert(entity)
        touchSession(entity.sessionId, entity.timestamp)
    }

    @Query("DELETE FROM messages WHERE sessionId = :sessionId")
    suspend fun deleteBySession(sessionId: String)
}

@Dao
interface ExecutionRunDao {
    @Query("SELECT * FROM execution_runs WHERE sessionId = :sessionId ORDER BY startedAt DESC")
    fun observeBySession(sessionId: String): Flow<List<ExecutionRunEntity>>

    @Query("SELECT * FROM execution_runs ORDER BY startedAt DESC LIMIT :limit")
    fun observeRecentRuns(limit: Int = 500): Flow<List<ExecutionRunEntity>>

    @Query("SELECT * FROM execution_runs WHERE id = :runId")
    fun observeById(runId: String): Flow<ExecutionRunEntity?>

    @Query("SELECT * FROM execution_runs WHERE id = :runId")
    suspend fun getById(runId: String): ExecutionRunEntity?

    @Upsert
    suspend fun upsert(entity: ExecutionRunEntity)
}

@Dao
interface ExecutionStepDao {
    @Query("SELECT * FROM execution_steps WHERE runId = :runId ORDER BY stepIndex ASC, timestamp ASC")
    fun observeByRun(runId: String): Flow<List<ExecutionStepEntity>>

    @Query("SELECT * FROM execution_steps WHERE runId = :runId ORDER BY stepIndex ASC, timestamp ASC")
    suspend fun getByRun(runId: String): List<ExecutionStepEntity>

    @Upsert
    suspend fun upsert(entity: ExecutionStepEntity)
}

@Dao
interface McpServerDao {
    @Query("SELECT * FROM mcp_servers ORDER BY createdAt ASC")
    fun observeAll(): Flow<List<McpServerEntity>>

    @Query("SELECT * FROM mcp_servers ORDER BY createdAt ASC")
    suspend fun getAll(): List<McpServerEntity>

    @Query("SELECT * FROM mcp_servers WHERE id = :id")
    suspend fun getById(id: String): McpServerEntity?

    @Upsert
    suspend fun upsert(entity: McpServerEntity)

    @Query("UPDATE mcp_servers SET enabled = :enabled, updatedAt = :updatedAt WHERE id = :id")
    suspend fun setEnabled(id: String, enabled: Boolean, updatedAt: Long)

    @Query("UPDATE mcp_servers SET lastLatencyMs = :latencyMs, lastError = :lastError, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateStatus(id: String, latencyMs: Long?, lastError: String?, updatedAt: Long)

    @Query("DELETE FROM mcp_servers WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface McpToolDao {
    @Query("SELECT * FROM mcp_tools ORDER BY serverId ASC, toolName ASC")
    fun observeAll(): Flow<List<McpToolEntity>>

    @Query("SELECT * FROM mcp_tools WHERE serverId = :serverId ORDER BY toolName ASC")
    fun observeByServer(serverId: String): Flow<List<McpToolEntity>>

    @Query("SELECT * FROM mcp_tools WHERE serverId = :serverId ORDER BY toolName ASC")
    suspend fun getByServer(serverId: String): List<McpToolEntity>

    @Upsert
    suspend fun upsertAll(entities: List<McpToolEntity>)

    @Query("UPDATE mcp_tools SET enabled = :enabled WHERE serverId = :serverId AND toolName = :toolName")
    suspend fun setEnabled(serverId: String, toolName: String, enabled: Boolean)

    @Query("UPDATE mcp_tools SET riskOverride = :riskOverride WHERE serverId = :serverId AND toolName = :toolName")
    suspend fun setRiskOverride(serverId: String, toolName: String, riskOverride: String)

    @Query("DELETE FROM mcp_tools WHERE serverId = :serverId")
    suspend fun deleteByServer(serverId: String)

    @Transaction
    suspend fun replaceServerToolsPreservingOverrides(
        serverId: String,
        freshTools: List<McpToolEntity>,
    ) {
        val existingByName = getByServer(serverId).associateBy { it.toolName }
        val merged = freshTools.map { fresh ->
            val old = existingByName[fresh.toolName]
            if (old != null) {
                fresh.copy(
                    enabled = old.enabled,
                    riskOverride = old.riskOverride,
                )
            } else {
                fresh
            }
        }
        deleteByServer(serverId)
        if (merged.isNotEmpty()) {
            upsertAll(merged)
        }
    }
}

@Dao
interface ModelProfileDao {
    @Query("SELECT * FROM model_profiles ORDER BY createdAt ASC")
    fun observeAll(): Flow<List<ModelProfileEntity>>

    @Query("SELECT * FROM model_profiles ORDER BY createdAt ASC")
    suspend fun getAll(): List<ModelProfileEntity>

    @Query("SELECT * FROM model_profiles WHERE id = :id")
    suspend fun getById(id: String): ModelProfileEntity?

    @Upsert
    suspend fun upsert(entity: ModelProfileEntity)

    @Query("UPDATE model_profiles SET isDefaultPlanner = 0")
    suspend fun clearDefaultPlanner()

    @Query("UPDATE model_profiles SET isDefaultPlanner = 1, updatedAt = :updatedAt WHERE id = :id")
    suspend fun markDefaultPlanner(id: String, updatedAt: Long)

    @Query("UPDATE model_profiles SET isDefaultVision = 0")
    suspend fun clearDefaultVision()

    @Query("UPDATE model_profiles SET isDefaultVision = 1, updatedAt = :updatedAt WHERE id = :id")
    suspend fun markDefaultVision(id: String, updatedAt: Long)

    @Query("DELETE FROM model_profiles WHERE id = :id")
    suspend fun deleteById(id: String)

    @Transaction
    suspend fun saveProfileAtomic(
        entity: ModelProfileEntity,
        now: Long,
    ) {
        val existing = getAll()
        val shouldBeDefaultPlanner = entity.isDefaultPlanner || existing.isEmpty()
        val shouldBeDefaultVision = entity.isDefaultVision && entity.supportsVision
        if (shouldBeDefaultPlanner) {
            clearDefaultPlanner()
        }
        if (shouldBeDefaultVision) {
            clearDefaultVision()
        }
        upsert(
            entity.copy(
                isDefaultPlanner = shouldBeDefaultPlanner,
                isDefaultVision = shouldBeDefaultVision,
                updatedAt = now,
            ),
        )
    }

    @Transaction
    suspend fun setDefaultPlannerAtomic(id: String, updatedAt: Long): Boolean {
        val target = getById(id) ?: return false
        clearDefaultPlanner()
        markDefaultPlanner(target.id, updatedAt)
        return true
    }

    @Transaction
    suspend fun setDefaultVisionAtomic(id: String?, updatedAt: Long): Boolean {
        if (id == null) {
            clearDefaultVision()
            return true
        }
        val target = getById(id) ?: return false
        if (!target.supportsVision) return false
        clearDefaultVision()
        markDefaultVision(target.id, updatedAt)
        return true
    }

    @Transaction
    suspend fun deleteProfileAndReassignDefault(id: String, updatedAt: Long): ModelProfileEntity? {
        val target = getById(id)
        deleteById(id)
        if (target?.isDefaultPlanner == true) {
            val remaining = getAll().firstOrNull()
            if (remaining != null) {
                markDefaultPlanner(remaining.id, updatedAt)
            }
        }
        return target
    }
}

@Dao
interface MemoryEntryDao {
    @Query("SELECT * FROM memory_entries ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<MemoryEntryEntity>>

    @Query("SELECT * FROM memory_entries WHERE enabled = 1 ORDER BY updatedAt DESC")
    suspend fun getEnabled(): List<MemoryEntryEntity>

    @Upsert
    suspend fun upsert(entity: MemoryEntryEntity)

    @Query("DELETE FROM memory_entries WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface SkillDao {
    @Query("SELECT * FROM skills ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<SkillEntity>>

    @Query("SELECT * FROM skills WHERE enabled = 1 ORDER BY updatedAt DESC")
    suspend fun getEnabled(): List<SkillEntity>

    @Query("SELECT * FROM skills WHERE id = :id")
    suspend fun getById(id: String): SkillEntity?

    @Upsert
    suspend fun upsert(entity: SkillEntity)

    @Upsert
    suspend fun upsertAll(entities: List<SkillEntity>)

    @Query("DELETE FROM skills WHERE id = :id")
    suspend fun deleteById(id: String)
}
