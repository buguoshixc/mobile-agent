package com.mobileagent.core.llm

import com.mobileagent.core.model.ConnectionTestResult
import com.mobileagent.core.model.LlmRequest
import com.mobileagent.core.model.LlmResponse
import com.mobileagent.core.model.LlmStreamEvent
import com.mobileagent.core.model.ModelProfile
import com.mobileagent.core.model.ModelRoutingConfig
import com.mobileagent.core.model.ProviderType
import com.mobileagent.core.model.ResolvedModelConfig
import io.ktor.client.HttpClient
import kotlinx.coroutines.flow.Flow

interface LlmGateway {
    fun resolveTargetModel(
        routing: ModelRoutingConfig,
        request: LlmRequest,
    ): ResolvedModelConfig

    suspend fun complete(
        routing: ModelRoutingConfig,
        request: LlmRequest,
    ): LlmResponse

    fun stream(
        routing: ModelRoutingConfig,
        request: LlmRequest,
    ): Flow<LlmStreamEvent>

    suspend fun testConnection(
        profile: ModelProfile,
        apiKey: String,
        customHeaders: Map<String, String> = emptyMap(),
    ): ConnectionTestResult
}

class LlmRouter(
    providers: List<LlmProvider>,
) : LlmGateway {

    private val providerMap: Map<ProviderType, LlmProvider> = providers.associateBy { it.providerType }

    constructor(httpClient: HttpClient) : this(
        listOf(
            OpenAiCompatibleProvider(httpClient),
            GeminiNativeProvider(httpClient),
            AnthropicNativeProvider(httpClient),
        ),
    )

    override fun resolveTargetModel(
        routing: ModelRoutingConfig,
        request: LlmRequest,
    ): ResolvedModelConfig {
        val vision = routing.vision
        return if (request.requiresVision && vision != null && vision.profile.supportsVision) {
            vision
        } else {
            routing.planner
        }
    }

    override suspend fun complete(
        routing: ModelRoutingConfig,
        request: LlmRequest,
    ): LlmResponse {
        val target = resolveTargetModel(routing, request)
        val provider = requireProvider(target.profile.providerType)
        return provider.complete(target, request)
    }

    override fun stream(
        routing: ModelRoutingConfig,
        request: LlmRequest,
    ): Flow<LlmStreamEvent> {
        val target = resolveTargetModel(routing, request)
        val provider = requireProvider(target.profile.providerType)
        return provider.stream(target, request)
    }

    override suspend fun testConnection(
        profile: ModelProfile,
        apiKey: String,
        customHeaders: Map<String, String>,
    ): ConnectionTestResult {
        val provider = requireProvider(profile.providerType)
        return provider.testConnection(profile, apiKey, customHeaders)
    }

    private fun requireProvider(type: ProviderType): LlmProvider =
        providerMap[type] ?: throw LlmException("未注册供应商适配器: $type", providerType = type)
}
