package com.mobileagent.core.data.repository

import com.mobileagent.core.data.local.ExecutionRunDao
import com.mobileagent.core.data.local.ExecutionStepDao
import com.mobileagent.core.data.local.MessageDao
import com.mobileagent.core.data.local.SessionDao
import com.mobileagent.core.data.local.toEntity
import com.mobileagent.core.data.local.toModel
import com.mobileagent.core.model.ChatMessage
import com.mobileagent.core.model.ChatSession
import com.mobileagent.core.model.ExecutionRun
import com.mobileagent.core.model.ExecutionStep
import com.mobileagent.core.model.RunUsageOverview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID

class ChatRepository(
    private val sessionDao: SessionDao,
    private val messageDao: MessageDao,
    private val executionRunDao: ExecutionRunDao,
    private val executionStepDao: ExecutionStepDao,
) {
    fun observeSessions(): Flow<List<ChatSession>> =
        sessionDao.observeAll().map { list -> list.map { it.toModel() } }

    fun observeMessages(sessionId: String): Flow<List<ChatMessage>> =
        messageDao.observeBySession(sessionId).map { list -> list.map { it.toModel() } }

    suspend fun getMessages(sessionId: String): List<ChatMessage> =
        messageDao.getBySession(sessionId).map { it.toModel() }

    suspend fun createSession(title: String = "新对话"): ChatSession {
        val now = System.currentTimeMillis()
        val session = ChatSession(
            id = UUID.randomUUID().toString(),
            title = title,
            createdAt = now,
            updatedAt = now,
        )
        sessionDao.upsert(session.toEntity())
        return session
    }

    suspend fun renameSession(sessionId: String, title: String) {
        sessionDao.updateTitle(sessionId, title.trim().ifBlank { "未命名对话" }, System.currentTimeMillis())
    }

    suspend fun deleteSession(sessionId: String) {
        sessionDao.deleteById(sessionId)
    }

    suspend fun addMessage(message: ChatMessage) {
        messageDao.upsertMessageAndTouchSession(message.toEntity())
    }

    fun observeRun(runId: String): Flow<ExecutionRun?> =
        executionRunDao.observeById(runId).map { it?.toModel() }

    suspend fun getRun(runId: String): ExecutionRun? =
        executionRunDao.getById(runId)?.toModel()

    fun observeRunsBySession(sessionId: String): Flow<List<ExecutionRun>> =
        executionRunDao.observeBySession(sessionId).map { list -> list.map { it.toModel() } }

    fun observeUsageOverview(limit: Int = 500): Flow<RunUsageOverview> =
        executionRunDao.observeRecentRuns(limit).map { list ->
            RunUsageOverview.fromRuns(list.map { it.toModel() })
        }

    suspend fun upsertRun(run: ExecutionRun) {
        executionRunDao.upsert(run.toEntity())
    }

    fun observeSteps(runId: String): Flow<List<ExecutionStep>> =
        executionStepDao.observeByRun(runId).map { list -> list.map { it.toModel() } }

    suspend fun getSteps(runId: String): List<ExecutionStep> =
        executionStepDao.getByRun(runId).map { it.toModel() }

    suspend fun recordStep(step: ExecutionStep) {
        executionStepDao.upsert(step.toEntity())
    }
}
