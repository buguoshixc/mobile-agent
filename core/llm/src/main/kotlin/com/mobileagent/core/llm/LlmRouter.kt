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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.IOException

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
    private val maxTransientRetries: Int = DEFAULT_MAX_TRANSIENT_RETRIES,
    private val retryDelaysMs: LongArray = DEFAULT_RETRY_DELAYS_MS,
    private val delayFn: suspend (Long) -> Unit = { delay(it) },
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
        var attempt = 0
        while (true) {
            try {
                return provider.complete(target, request)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (!shouldRetry(t, attempt)) throw t
                delayFn(retryDelayForError(t, attempt))
                attempt++
            }
        }
    }

    override fun stream(
        routing: ModelRoutingConfig,
        request: LlmRequest,
    ): Flow<LlmStreamEvent> = flow {
        val target = resolveTargetModel(routing, request)
        val provider = requireProvider(target.profile.providerType)
        var attempt = 0
        while (true) {
            var emittedAnyEvent = false
            try {
                provider.stream(target, request).collect { event ->
                    emittedAnyEvent = true
                    emit(event)
                }
                return@flow
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (emittedAnyEvent || !shouldRetry(t, attempt)) throw t
                delayFn(retryDelayForError(t, attempt))
                attempt++
            }
        }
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

    private fun shouldRetry(error: Throwable, attempt: Int): Boolean {
        if (attempt >= maxTransientRetries.coerceAtLeast(0)) return false
        return isRetryableError(error)
    }

    private fun retryDelayForAttempt(attempt: Int): Long {
        if (retryDelaysMs.isEmpty()) return 0L
        return retryDelaysMs[attempt.coerceIn(0, retryDelaysMs.lastIndex)]
    }

    private fun retryDelayForError(error: Throwable, attempt: Int): Long {
        val baseDelay = retryDelayForAttempt(attempt)
        val retryAfter = (error as? LlmException)?.retryAfterMs
            ?.coerceIn(0L, MAX_RETRY_AFTER_MS)
        return if (retryAfter != null) maxOf(baseDelay, retryAfter) else baseDelay
    }

    companion object {
        const val DEFAULT_MAX_TRANSIENT_RETRIES = 2
        const val MAX_RETRY_AFTER_MS = 15_000L
        val DEFAULT_RETRY_DELAYS_MS = longArrayOf(600L, 1_500L)
        private val RETRYABLE_HTTP_STATUSES = setOf(408, 429, 500, 502, 503, 504)

        internal fun isRetryableError(error: Throwable): Boolean = when (error) {
            is CancellationException -> false
            is LlmException -> error.httpStatus in RETRYABLE_HTTP_STATUSES
            is IOException -> true
            else -> error.cause?.let { it !== error && isRetryableError(it) } == true
        }
    }
}
