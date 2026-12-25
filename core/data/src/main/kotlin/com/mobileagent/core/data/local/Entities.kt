package com.mobileagent.core.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "sessions")
data class SessionEntity(
    @PrimaryKey val id: String,
    val title: String,
    val activeMcpServerIdsJson: String,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(
    tableName = "messages",
    foreignKeys = [
        ForeignKey(
            entity = SessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("sessionId"), Index("runId")],
)
data class MessageEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val role: String,
    val content: String,
    val runId: String?,
    val timestamp: Long,
)

@Entity(
    tableName = "execution_runs",
    foreignKeys = [
        ForeignKey(
            entity = SessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("sessionId")],
)
data class ExecutionRunEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val status: String,
    val plannerModel: String,
    val visionModel: String?,
    val totalInputTokens: Int,
    val totalOutputTokens: Int,
    val errorMessage: String?,
    val startedAt: Long,
    val finishedAt: Long?,
)

@Entity(
    tableName = "execution_steps",
    foreignKeys = [
        ForeignKey(
            entity = ExecutionRunEntity::class,
            parentColumns = ["id"],
            childColumns = ["runId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("runId")],
)
data class ExecutionStepEntity(
    @PrimaryKey val id: String,
    val runId: String,
    val stepIndex: Int,
    val stepType: String,
    val foregroundPackage: String?,
    val uiTreeSnapshot: String?,
    val screenshotPath: String?,
    val toolName: String?,
    val toolArgsJson: String?,
    val toolResultJson: String?,
    val thoughtText: String?,
    val safetyDecision: String?,
    val inputTokens: Int,
    val outputTokens: Int,
    val durationMs: Long,
    val timestamp: Long,
)

@Entity(tableName = "mcp_servers")
data class McpServerEntity(
    @PrimaryKey val id: String,
    val name: String,
    val url: String,
    val transportType: String,
    val authType: String,
    val enabled: Boolean,
    val timeoutMs: Long,
    val lastLatencyMs: Long?,
    val lastError: String?,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(
    tableName = "mcp_tools",
    primaryKeys = ["serverId", "toolName"],
    foreignKeys = [
        ForeignKey(
            entity = McpServerEntity::class,
            parentColumns = ["id"],
            childColumns = ["serverId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("serverId")],
)
data class McpToolEntity(
    val serverId: String,
    val toolName: String,
    val description: String,
    val inputSchemaJson: String,
    val annotationsJson: String?,
    val derivedRiskHint: String,
    val enabled: Boolean,
    val riskOverride: String,
)

@Entity(tableName = "model_profiles")
data class ModelProfileEntity(
    @PrimaryKey val id: String,
    val name: String,
    val providerType: String,
    val baseUrl: String,
    val modelId: String,
    val supportsVision: Boolean,
    val maxContextTokens: Int,
    val temperature: Float?,
    val isDefaultPlanner: Boolean,
    val isDefaultVision: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(tableName = "memory_entries")
data class MemoryEntryEntity(
    @PrimaryKey val id: String,
    val scope: String,
    val packageName: String?,
    val title: String,
    val content: String,
    val enabled: Boolean,
    val updatedAt: Long,
)

@Entity(tableName = "skills")
data class SkillEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String,
    val triggerKeywordsJson: String,
    val packageNamesJson: String,
    val instructionsMarkdown: String,
    val mcpToolsJson: String,
    val macroPlanJson: String?,
    val enabled: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
)
