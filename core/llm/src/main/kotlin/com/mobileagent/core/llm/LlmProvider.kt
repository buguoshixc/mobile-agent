package com.mobileagent.core.llm

import com.mobileagent.core.model.ConnectionTestResult
import com.mobileagent.core.model.LlmRequest
import com.mobileagent.core.model.LlmResponse
import com.mobileagent.core.model.LlmStreamEvent
import com.mobileagent.core.model.ModelProfile
import com.mobileagent.core.model.ProviderType
import com.mobileagent.core.model.ResolvedModelConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.Json

val DefaultLlmJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

class LlmException(
    message: String,
    val httpStatus: Int? = null,
    val providerType: ProviderType? = null,
    cause: Throwable? = null,
    val retryAfterMs: Long? = null,
) : Exception(message, cause)

internal fun parseRetryAfterHeaderMs(
    headerValue: String?,
    maxMs: Long = 15_000L,
): Long? {
    val raw = headerValue?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val seconds = raw.toDoubleOrNull() ?: return null
    if (!seconds.isFinite() || seconds < 0.0) return null
    return (seconds * 1_000.0).toLong().coerceIn(0L, maxMs.coerceAtLeast(0L))
}

interface LlmProvider {
    val providerType: ProviderType

    suspend fun complete(
        config: ResolvedModelConfig,
        request: LlmRequest,
    ): LlmResponse

    fun stream(
        config: ResolvedModelConfig,
        request: LlmRequest,
    ): Flow<LlmStreamEvent>

    suspend fun testConnection(
        profile: ModelProfile,
        apiKey: String,
        customHeaders: Map<String, String> = emptyMap(),
    ): ConnectionTestResult
}

/**
 * Lossless wire-name translator for providers (OpenAI / Anthropic) whose tool name regex
 * disallows dots (`.`), while preserving canonical `mcp.<serverId>.<toolName>` everywhere inside the app.
 */
internal class ToolWireNameCodec(toolNames: Collection<String>) {
    private val canonicalToWire = mutableMapOf<String, String>()
    private val wireToCanonical = mutableMapOf<String, String>()

    init {
        val used = mutableSetOf<String>()
        for (canonical in toolNames) {
            var candidate = canonical
                .replace(".", "__")
                .replace(Regex("[^a-zA-Z0-9_-]"), "_")
                .take(64)
            if (candidate.isBlank()) candidate = "tool"
            if (!used.add(candidate)) {
                var idx = 2
                while (!used.add("${candidate.take(58)}_$idx")) {
                    idx++
                }
                candidate = "${candidate.take(58)}_$idx"
            }
            canonicalToWire[canonical] = candidate
            wireToCanonical[candidate] = canonical
        }
    }

    fun toWire(canonicalName: String): String =
        canonicalToWire[canonicalName] ?: canonicalName.replace(".", "__").replace(Regex("[^a-zA-Z0-9_-]"), "_").take(64)

    fun toCanonical(wireName: String): String =
        wireToCanonical[wireName] ?: wireName
}
