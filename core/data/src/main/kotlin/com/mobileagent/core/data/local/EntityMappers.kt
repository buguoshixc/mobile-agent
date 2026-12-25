package com.mobileagent.core.data.local

import com.mobileagent.core.model.AgentState
import com.mobileagent.core.model.ChatMessage
import com.mobileagent.core.model.ChatSession
import com.mobileagent.core.model.ExecutionRun
import com.mobileagent.core.model.ExecutionStep
import com.mobileagent.core.model.ExecutionStepType
import com.mobileagent.core.model.MacroPlan
import com.mobileagent.core.model.McpAuthType
import com.mobileagent.core.model.McpServerConfig
import com.mobileagent.core.model.McpToolAnnotations
import com.mobileagent.core.model.McpToolConfig
import com.mobileagent.core.model.McpTransportType
import com.mobileagent.core.model.MemoryEntry
import com.mobileagent.core.model.MemoryScope
import com.mobileagent.core.model.MessageRole
import com.mobileagent.core.model.ModelProfile
import com.mobileagent.core.model.ProviderType
import com.mobileagent.core.model.SafetyDecision
import com.mobileagent.core.model.SkillDefinition
import com.mobileagent.core.model.ToolRiskHint
import com.mobileagent.core.model.ToolRiskOverride
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

internal val DataJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

private val stringListSerializer = ListSerializer(String.serializer())

fun SessionEntity.toModel(): ChatSession = ChatSession(
    id = id,
    title = title,
    activeMcpServerIds = runCatching { DataJson.decodeFromString(stringListSerializer, activeMcpServerIdsJson) }
        .getOrDefault(emptyList()),
    createdAt = createdAt,
    updatedAt = updatedAt,
)

fun ChatSession.toEntity(): SessionEntity = SessionEntity(
    id = id,
    title = title,
    activeMcpServerIdsJson = DataJson.encodeToString(stringListSerializer, activeMcpServerIds),
    createdAt = createdAt,
    updatedAt = updatedAt,
)

fun MessageEntity.toModel(): ChatMessage = ChatMessage(
    id = id,
    sessionId = sessionId,
    role = runCatching { MessageRole.valueOf(role) }.getOrDefault(MessageRole.USER),
    content = content,
    runId = runId,
    timestamp = timestamp,
)

fun ChatMessage.toEntity(): MessageEntity = MessageEntity(
    id = id,
    sessionId = sessionId,
    role = role.name,
    content = content,
    runId = runId,
    timestamp = timestamp,
)

fun ExecutionRunEntity.toModel(): ExecutionRun = ExecutionRun(
    id = id,
    sessionId = sessionId,
    status = runCatching { AgentState.valueOf(status) }.getOrDefault(AgentState.FAILED),
    plannerModel = plannerModel,
    visionModel = visionModel,
    totalInputTokens = totalInputTokens,
    totalOutputTokens = totalOutputTokens,
    errorMessage = errorMessage,
    startedAt = startedAt,
    finishedAt = finishedAt,
)

fun ExecutionRun.toEntity(): ExecutionRunEntity = ExecutionRunEntity(
    id = id,
    sessionId = sessionId,
    status = status.name,
    plannerModel = plannerModel,
    visionModel = visionModel,
    totalInputTokens = totalInputTokens,
    totalOutputTokens = totalOutputTokens,
    errorMessage = errorMessage,
    startedAt = startedAt,
    finishedAt = finishedAt,
)

fun ExecutionStepEntity.toModel(): ExecutionStep = ExecutionStep(
    id = id,
    runId = runId,
    stepIndex = stepIndex,
    stepType = runCatching { ExecutionStepType.valueOf(stepType) }.getOrDefault(ExecutionStepType.TOOL_CALL),
    foregroundPackage = foregroundPackage,
    uiTreeSnapshot = uiTreeSnapshot,
    screenshotPath = screenshotPath,
    toolName = toolName,
    toolArgsJson = toolArgsJson,
    toolResultJson = toolResultJson,
    thoughtText = thoughtText,
    safetyDecision = safetyDecision?.let { runCatching { SafetyDecision.valueOf(it) }.getOrNull() },
    inputTokens = inputTokens,
    outputTokens = outputTokens,
    durationMs = durationMs,
    timestamp = timestamp,
)

fun ExecutionStep.toEntity(): ExecutionStepEntity = ExecutionStepEntity(
    id = id,
    runId = runId,
    stepIndex = stepIndex,
    stepType = stepType.name,
    foregroundPackage = foregroundPackage,
    uiTreeSnapshot = uiTreeSnapshot,
    screenshotPath = screenshotPath,
    toolName = toolName,
    toolArgsJson = toolArgsJson,
    toolResultJson = toolResultJson,
    thoughtText = thoughtText,
    safetyDecision = safetyDecision?.name,
    inputTokens = inputTokens,
    outputTokens = outputTokens,
    durationMs = durationMs,
    timestamp = timestamp,
)

fun McpServerEntity.toModel(): McpServerConfig = McpServerConfig(
    id = id,
    name = name,
    url = url,
    transportType = runCatching { McpTransportType.valueOf(transportType) }.getOrDefault(McpTransportType.AUTO),
    authType = runCatching { McpAuthType.valueOf(authType) }.getOrDefault(McpAuthType.NONE),
    enabled = enabled,
    timeoutMs = timeoutMs,
    lastLatencyMs = lastLatencyMs,
    lastError = lastError,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

fun McpServerConfig.toEntity(): McpServerEntity = McpServerEntity(
    id = id,
    name = name,
    url = url,
    transportType = transportType.name,
    authType = authType.name,
    enabled = enabled,
    timeoutMs = timeoutMs,
    lastLatencyMs = lastLatencyMs,
    lastError = lastError,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

fun McpToolEntity.toModel(): McpToolConfig = McpToolConfig(
    serverId = serverId,
    toolName = toolName,
    description = description,
    inputSchemaJson = inputSchemaJson,
    annotations = annotationsJson?.let {
        runCatching { DataJson.decodeFromString(McpToolAnnotations.serializer(), it) }.getOrNull()
    },
    derivedRiskHint = runCatching { ToolRiskHint.valueOf(derivedRiskHint) }.getOrDefault(ToolRiskHint.MUTATING),
    enabled = enabled,
    riskOverride = runCatching { ToolRiskOverride.valueOf(riskOverride) }.getOrDefault(ToolRiskOverride.AUTO),
)

fun McpToolConfig.toEntity(): McpToolEntity = McpToolEntity(
    serverId = serverId,
    toolName = toolName,
    description = description,
    inputSchemaJson = inputSchemaJson,
    annotationsJson = annotations?.let { DataJson.encodeToString(McpToolAnnotations.serializer(), it) },
    derivedRiskHint = derivedRiskHint.name,
    enabled = enabled,
    riskOverride = riskOverride.name,
)

fun ModelProfileEntity.toModel(): ModelProfile = ModelProfile(
    id = id,
    name = name,
    providerType = runCatching { ProviderType.valueOf(providerType) }.getOrDefault(ProviderType.OPENAI_COMPATIBLE),
    baseUrl = baseUrl,
    modelId = modelId,
    supportsVision = supportsVision,
    maxContextTokens = maxContextTokens,
    temperature = temperature,
    isDefaultPlanner = isDefaultPlanner,
    isDefaultVision = isDefaultVision,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

fun ModelProfile.toEntity(): ModelProfileEntity = ModelProfileEntity(
    id = id,
    name = name,
    providerType = providerType.name,
    baseUrl = baseUrl,
    modelId = modelId,
    supportsVision = supportsVision,
    maxContextTokens = maxContextTokens,
    temperature = temperature,
    isDefaultPlanner = isDefaultPlanner,
    isDefaultVision = isDefaultVision,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

fun MemoryEntryEntity.toModel(): MemoryEntry = MemoryEntry(
    id = id,
    scope = runCatching { MemoryScope.valueOf(scope) }.getOrDefault(MemoryScope.GLOBAL),
    packageName = packageName,
    title = title,
    content = content,
    enabled = enabled,
    updatedAt = updatedAt,
)

fun MemoryEntry.toEntity(): MemoryEntryEntity = MemoryEntryEntity(
    id = id,
    scope = scope.name,
    packageName = packageName,
    title = title,
    content = content,
    enabled = enabled,
    updatedAt = updatedAt,
)

fun SkillEntity.toModel(): SkillDefinition = SkillDefinition(
    id = id,
    name = name,
    description = description,
    triggerKeywords = runCatching { DataJson.decodeFromString(stringListSerializer, triggerKeywordsJson) }
        .getOrDefault(emptyList()),
    packageNames = runCatching { DataJson.decodeFromString(stringListSerializer, packageNamesJson) }
        .getOrDefault(emptyList()),
    instructionsMarkdown = instructionsMarkdown,
    mcpTools = runCatching { DataJson.decodeFromString(stringListSerializer, mcpToolsJson) }
        .getOrDefault(emptyList()),
    macroPlan = macroPlanJson?.takeIf { it.isNotBlank() }?.let { raw ->
        runCatching { DataJson.decodeFromString(MacroPlan.serializer(), raw) }.getOrNull()
    },
    enabled = enabled,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

fun SkillDefinition.toEntity(): SkillEntity = SkillEntity(
    id = id,
    name = name,
    description = description,
    triggerKeywordsJson = DataJson.encodeToString(stringListSerializer, triggerKeywords),
    packageNamesJson = DataJson.encodeToString(stringListSerializer, packageNames),
    instructionsMarkdown = instructionsMarkdown,
    mcpToolsJson = DataJson.encodeToString(stringListSerializer, mcpTools),
    macroPlanJson = macroPlan?.let { DataJson.encodeToString(MacroPlan.serializer(), it) },
    enabled = enabled,
    createdAt = createdAt,
    updatedAt = updatedAt,
)
