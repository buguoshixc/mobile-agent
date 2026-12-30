package com.mobileagent.core.llm

import com.mobileagent.core.model.ConnectionTestResult
import com.mobileagent.core.model.ContentPart
import com.mobileagent.core.model.EndpointSecurityPolicy
import com.mobileagent.core.model.LlmMessage
import com.mobileagent.core.model.LlmRequest
import com.mobileagent.core.model.LlmResponse
import com.mobileagent.core.model.LlmStreamEvent
import com.mobileagent.core.model.MessageRole
import com.mobileagent.core.model.ModelProfile
import com.mobileagent.core.model.ProviderType
import com.mobileagent.core.model.ResolvedModelConfig
import com.mobileagent.core.model.TokenUsage
import com.mobileagent.core.model.ToolCall
import com.mobileagent.core.model.TraceSanitizer
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.readUTF8Line
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID

class OpenAiCompatibleProvider(
    private val httpClient: HttpClient,
    private val json: Json = DefaultLlmJson,
) : LlmProvider {

    override val providerType: ProviderType = ProviderType.OPENAI_COMPATIBLE

    override suspend fun complete(
        config: ResolvedModelConfig,
        request: LlmRequest,
    ): LlmResponse {
        val codec = ToolWireNameCodec(request.tools.map { it.name })
        val payload = buildRequestPayload(config.profile, request, codec, stream = false)
        val endpoint = validateEndpoint(resolveEndpoint(config.profile.baseUrl))

        val response = httpClient.post(endpoint) {
            contentType(ContentType.Application.Json)
            applyAuthAndHeaders(config)
            setBody(json.encodeToString(JsonObject.serializer(), payload))
        }
        val rawBody = response.bodyAsText()
        if (!response.status.isSuccess()) {
            val safeBody = TraceSanitizer.sanitizeText(rawBody.take(500))
            throw LlmException(
                message = "OpenAI-Compatible 请求失败 (${response.status.value}): $safeBody",
                httpStatus = response.status.value,
                providerType = providerType,
                retryAfterMs = parseRetryAfterHeaderMs(response.headers[HttpHeaders.RetryAfter]),
            )
        }
        return parseCompleteResponse(rawBody, codec, config.profile.modelId)
    }

    override fun stream(
        config: ResolvedModelConfig,
        request: LlmRequest,
    ): Flow<LlmStreamEvent> = flow {
        val codec = ToolWireNameCodec(request.tools.map { it.name })
        val endpoint = validateEndpoint(resolveEndpoint(config.profile.baseUrl))
        val shouldRetryWithoutStreamOptions = executeStreamAttempt(
            config = config,
            request = request,
            codec = codec,
            endpoint = endpoint,
            includeStreamOptions = true,
            emitEvent = { emit(it) },
        )
        if (shouldRetryWithoutStreamOptions) {
            executeStreamAttempt(
                config = config,
                request = request,
                codec = codec,
                endpoint = endpoint,
                includeStreamOptions = false,
                emitEvent = { emit(it) },
            )
        }
    }

    private suspend fun executeStreamAttempt(
        config: ResolvedModelConfig,
        request: LlmRequest,
        codec: ToolWireNameCodec,
        endpoint: String,
        includeStreamOptions: Boolean,
        emitEvent: suspend (LlmStreamEvent) -> Unit,
    ): Boolean {
        val payload = buildRequestPayload(
            profile = config.profile,
            request = request,
            codec = codec,
            stream = true,
            includeStreamOptions = includeStreamOptions,
        )

        val textBuilder = StringBuilder()
        val reasoningBuilder = StringBuilder()
        val toolAccumulators = sortedMapOf<Int, MutableToolCallAccumulator>()
        var usage = TokenUsage()
        var finishReason: String? = null
        var responseModel = config.profile.modelId
        var retryWithoutStreamOptions = false

        httpClient.preparePost(endpoint) {
            contentType(ContentType.Application.Json)
            header(HttpHeaders.Accept, "text/event-stream")
            applyAuthAndHeaders(config)
            setBody(json.encodeToString(JsonObject.serializer(), payload))
        }.execute { response ->
            if (!response.status.isSuccess()) {
                val rawErrBody = response.bodyAsText().take(500)
                if (includeStreamOptions && isStreamOptionsRejected(response.status.value, rawErrBody)) {
                    retryWithoutStreamOptions = true
                    return@execute
                }
                val errBody = TraceSanitizer.sanitizeText(rawErrBody)
                throw LlmException(
                    message = "OpenAI-Compatible 流式请求失败 (${response.status.value}): $errBody",
                    httpStatus = response.status.value,
                    providerType = providerType,
                    retryAfterMs = parseRetryAfterHeaderMs(response.headers[HttpHeaders.RetryAfter]),
                )
            }

            val contentTypeHeader = response.headers[HttpHeaders.ContentType].orEmpty()
            if (contentTypeHeader.contains("application/json", ignoreCase = true) &&
                !contentTypeHeader.contains("text/event-stream", ignoreCase = true)
            ) {
                val parsed = parseCompleteResponse(response.bodyAsText(), codec, config.profile.modelId)
                if (parsed.reasoningText.isNotEmpty()) emitEvent(LlmStreamEvent.ReasoningDelta(parsed.reasoningText))
                if (parsed.text.isNotEmpty()) emitEvent(LlmStreamEvent.TextDelta(parsed.text))
                emitEvent(LlmStreamEvent.Completed(parsed))
                return@execute
            }

            val channel = response.bodyAsChannel()
            while (true) {
                currentCoroutineContext().ensureActive()
                val line = channel.readUTF8Line() ?: break
                val trimmed = line.trim()
                if (!trimmed.startsWith("data:")) continue
                val data = trimmed.removePrefix("data:").trim()
                if (data.isEmpty() || data == "[DONE]") continue

                val chunk = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: continue
                chunk["error"]?.let { errorEl ->
                    val errMsg = (errorEl as? JsonObject)?.get("message")
                        ?.takeIf { it is JsonPrimitive }?.jsonPrimitive?.contentOrNull
                        ?: errorEl.toString()
                    val safeMsg = TraceSanitizer.sanitizeText(errMsg.take(500))
                    throw LlmException(
                        message = "OpenAI-Compatible 流式响应返回错误: $safeMsg",
                        providerType = providerType,
                    )
                }
                chunk["model"]?.takeIf { it is JsonPrimitive }?.jsonPrimitive?.contentOrNull?.let { responseModel = it }

                chunk["usage"]?.takeIf { it is JsonObject }?.jsonObject?.let { usageObj ->
                    val cached = extractCachedPromptTokens(usageObj)
                    usage = TokenUsage(
                        inputTokens = usageObj["prompt_tokens"]?.takeIf { it is JsonPrimitive }?.jsonPrimitive?.intOrNull ?: usage.inputTokens,
                        outputTokens = usageObj["completion_tokens"]?.takeIf { it is JsonPrimitive }?.jsonPrimitive?.intOrNull ?: usage.outputTokens,
                        cachedInputTokens = cached ?: usage.cachedInputTokens,
                    )
                }

                val choices = chunk["choices"]?.takeIf { it is JsonArray }?.jsonArray ?: continue
                val firstChoice = choices.firstOrNull()?.takeIf { it is JsonObject }?.jsonObject ?: continue
                firstChoice["finish_reason"]?.takeIf { it is JsonPrimitive }?.jsonPrimitive?.contentOrNull?.let { finishReason = it }

                val delta = firstChoice["delta"]?.takeIf { it is JsonObject }?.jsonObject ?: continue
                val reasoningDelta = extractContentText(delta["reasoning_content"] ?: delta["reasoning"])
                if (reasoningDelta.isNotEmpty()) {
                    reasoningBuilder.append(reasoningDelta)
                    emitEvent(LlmStreamEvent.ReasoningDelta(reasoningDelta))
                }
                val textDelta = extractContentText(delta["content"])
                if (textDelta.isNotEmpty()) {
                    textBuilder.append(textDelta)
                    emitEvent(LlmStreamEvent.TextDelta(textDelta))
                }

                val deltaTools = delta["tool_calls"]?.takeIf { it is JsonArray }?.jsonArray
                if (deltaTools != null) {
                    for (item in deltaTools) {
                        val tcObj = item.takeIf { it is JsonObject }?.jsonObject ?: continue
                        val tcId = tcObj["id"]?.takeIf { it is JsonPrimitive }?.jsonPrimitive?.contentOrNull
                            ?.takeIf { it.isNotBlank() }
                        val idx = tcObj["index"]?.takeIf { it is JsonPrimitive }?.jsonPrimitive?.intOrNull
                            ?: if (tcId == null && toolAccumulators.isNotEmpty()) {
                                toolAccumulators.lastKey()
                            } else {
                                toolAccumulators.size
                            }
                        val acc = toolAccumulators.getOrPut(idx) { MutableToolCallAccumulator() }
                        tcId?.let { acc.id = it }
                        val fn = tcObj["function"]?.takeIf { it is JsonObject }?.jsonObject
                        fn?.get("name")?.takeIf { it is JsonPrimitive }?.jsonPrimitive?.contentOrNull?.let { acc.name.append(it) }
                        fn?.get("arguments")?.let { argEl ->
                            when (argEl) {
                                is JsonPrimitive -> argEl.contentOrNull?.let { acc.arguments.append(it) }
                                is JsonObject -> acc.arguments.append(json.encodeToString(JsonObject.serializer(), argEl))
                                else -> Unit
                            }
                        }
                    }
                }
            }

            val finalToolCalls = toolAccumulators.values.map { acc ->
                val rawArgs = acc.arguments.toString().ifBlank { "{}" }
                ToolCall(
                    id = acc.id.ifBlank { "call_${UUID.randomUUID().toString().take(8)}" },
                    name = codec.toCanonical(acc.name.toString()),
                    arguments = parseArgumentsObject(rawArgs),
                )
            }
            emitEvent(
                LlmStreamEvent.Completed(
                    LlmResponse(
                        text = textBuilder.toString(),
                        toolCalls = finalToolCalls,
                        usage = usage,
                        finishReason = finishReason,
                        modelId = responseModel,
                        reasoningText = reasoningBuilder.toString(),
                    ),
                ),
            )
        }
        return retryWithoutStreamOptions
    }

    private fun isStreamOptionsRejected(httpStatus: Int, errorBody: String): Boolean {
        if (httpStatus != 400 && httpStatus != 422) return false
        val lower = errorBody.lowercase()
        return lower.contains("stream_options") || lower.contains("include_usage")
    }

    override suspend fun testConnection(
        profile: ModelProfile,
        apiKey: String,
        customHeaders: Map<String, String>,
    ): ConnectionTestResult {
        val start = System.currentTimeMillis()
        return try {
            val response = complete(
                config = ResolvedModelConfig(profile, apiKey, customHeaders),
                request = LlmRequest(
                    messages = listOf(LlmMessage.user("Reply with OK.")),
                    maxTokens = 64,
                ),
            )
            ConnectionTestResult(
                success = true,
                latencyMs = (System.currentTimeMillis() - start).coerceAtLeast(1),
                message = "连接成功：${response.text.take(80).ifBlank { "收到有效响应" }}",
                modelId = response.modelId.ifBlank { profile.modelId },
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            ConnectionTestResult(
                success = false,
                latencyMs = (System.currentTimeMillis() - start).coerceAtLeast(1),
                message = e.message ?: "连接失败",
                modelId = profile.modelId,
            )
        }
    }

    internal fun buildRequestPayload(
        profile: ModelProfile,
        request: LlmRequest,
        codec: ToolWireNameCodec,
        stream: Boolean,
        includeStreamOptions: Boolean = true,
    ): JsonObject = buildJsonObject {
        put("model", profile.modelId)
        put("stream", stream)
        if (stream && includeStreamOptions) {
            put("stream_options", buildJsonObject { put("include_usage", true) })
        }
        (request.temperature ?: profile.temperature)?.let { put("temperature", it) }
        request.maxTokens?.let { put("max_tokens", it) }

        put("messages", buildJsonArray {
            for (msg in request.messages) {
                add(encodeMessage(msg, codec, supportsVision = profile.supportsVision))
            }
        })

        if (request.tools.isNotEmpty()) {
            put("tools", buildJsonArray {
                for (tool in request.tools) {
                    add(
                        buildJsonObject {
                            put("type", "function")
                            put("function", buildJsonObject {
                                put("name", codec.toWire(tool.name))
                                put("description", tool.description)
                                put("parameters", tool.inputSchema)
                            })
                        },
                    )
                }
            })
        }
    }

    private fun encodeMessage(
        msg: LlmMessage,
        codec: ToolWireNameCodec,
        supportsVision: Boolean = true,
    ): JsonObject = buildJsonObject {
        put(
            "role",
            when (msg.role) {
                MessageRole.SYSTEM -> "system"
                MessageRole.USER -> "user"
                MessageRole.ASSISTANT -> "assistant"
                MessageRole.TOOL -> "tool"
            },
        )

        if (msg.role == MessageRole.TOOL) {
            put("tool_call_id", msg.toolCallId ?: "")
            msg.toolName?.let { put("name", codec.toWire(it)) }
            put("content", msg.textContent)
            return@buildJsonObject
        }

        if (msg.hasImages && supportsVision) {
            put("content", buildJsonArray {
                for (part in msg.parts) {
                    when (part) {
                        is ContentPart.Text -> add(
                            buildJsonObject {
                                put("type", "text")
                                put("text", part.text)
                            },
                        )

                        is ContentPart.Image -> add(
                            buildJsonObject {
                                put("type", "image_url")
                                put("image_url", buildJsonObject {
                                    put("url", "data:${part.mimeType};base64,${part.base64Data}")
                                })
                            },
                        )
                    }
                }
            })
        } else {
            val text = if (msg.hasImages) {
                msg.parts.joinToString("\n") { part ->
                    when (part) {
                        is ContentPart.Text -> part.text
                        is ContentPart.Image -> UNSUPPORTED_VISION_IMAGE_PLACEHOLDER
                    }
                }
            } else {
                msg.textContent
            }
            if (text.isNotEmpty() || msg.toolCalls.isEmpty()) {
                put("content", text)
            } else {
                put("content", JsonPrimitive(null as String?))
            }
        }

        if (msg.role == MessageRole.ASSISTANT && msg.toolCalls.isNotEmpty()) {
            msg.reasoningContent?.takeIf { it.isNotBlank() }?.let {
                put("reasoning_content", it)
            }
            put("tool_calls", buildJsonArray {
                for (call in msg.toolCalls) {
                    add(
                        buildJsonObject {
                            put("id", call.id)
                            put("type", "function")
                            put("function", buildJsonObject {
                                put("name", codec.toWire(call.name))
                                put("arguments", json.encodeToString(JsonObject.serializer(), call.arguments))
                            })
                        },
                    )
                }
            })
        }
    }

    internal fun parseCompleteResponse(
        rawBody: String,
        codec: ToolWireNameCodec,
        fallbackModelId: String,
    ): LlmResponse {
        val root = (runCatching { json.parseToJsonElement(rawBody) }.getOrNull() as? JsonObject)
            ?: throw LlmException("OpenAI-Compatible 响应不是有效的 JSON 对象", providerType = providerType)
        val modelId = (root["model"] as? JsonPrimitive)?.contentOrNull ?: fallbackModelId
        val usageObj = root["usage"] as? JsonObject
        val usage = TokenUsage(
            inputTokens = (usageObj?.get("prompt_tokens") as? JsonPrimitive)?.intOrNull ?: 0,
            outputTokens = (usageObj?.get("completion_tokens") as? JsonPrimitive)?.intOrNull ?: 0,
            cachedInputTokens = usageObj?.let(::extractCachedPromptTokens) ?: 0,
        )
        val choice = (root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
            ?: throw LlmException("OpenAI-Compatible 响应缺少 choices 字段", providerType = providerType)
        val finishReason = (choice["finish_reason"] as? JsonPrimitive)?.contentOrNull
        val message = choice["message"] as? JsonObject
            ?: throw LlmException("OpenAI-Compatible 响应缺少 message 字段", providerType = providerType)

        val text = extractContentText(message["content"])
        val reasoningText = extractContentText(message["reasoning_content"] ?: message["reasoning"])
        val toolCalls = (message["tool_calls"] as? JsonArray).orEmpty().mapNotNull { item ->
            val tcObj = item as? JsonObject ?: return@mapNotNull null
            val id = (tcObj["id"] as? JsonPrimitive)?.contentOrNull
                ?: "call_${UUID.randomUUID().toString().take(8)}"
            val fn = tcObj["function"] as? JsonObject ?: buildJsonObject {}
            val wireName = (fn["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val argsObj = when (val argEl = fn["arguments"]) {
                is JsonObject -> argEl
                is JsonPrimitive -> parseArgumentsObject(argEl.contentOrNull ?: "{}")
                else -> buildJsonObject {}
            }
            ToolCall(
                id = id,
                name = codec.toCanonical(wireName),
                arguments = argsObj,
            )
        }
        return LlmResponse(
            text = text,
            toolCalls = toolCalls,
            usage = usage,
            finishReason = finishReason,
            modelId = modelId,
            reasoningText = reasoningText,
        )
    }

    private fun extractContentText(element: JsonElement?): String = when (element) {
        null -> ""
        is JsonPrimitive -> element.contentOrNull.orEmpty()
        is JsonArray -> element.mapNotNull { part ->
            ((part as? JsonObject)?.get("text") as? JsonPrimitive)?.contentOrNull
        }.joinToString("\n")
        else -> ""
    }

    private fun parseArgumentsObject(raw: String): JsonObject =
        runCatching { json.parseToJsonElement(raw).jsonObject }
            .getOrElse { buildJsonObject { put("_raw", raw) } }

    private fun extractCachedPromptTokens(usageObj: JsonObject): Int? {
        val details = usageObj["prompt_tokens_details"] as? JsonObject
        val fromDetails = (details?.get("cached_tokens") as? JsonPrimitive)?.intOrNull
        if (fromDetails != null) return fromDetails.coerceAtLeast(0)
        // DeepSeek / compatible gateways expose top-level prompt_cache_hit_tokens
        return (usageObj["prompt_cache_hit_tokens"] as? JsonPrimitive)?.intOrNull?.coerceAtLeast(0)
    }

    private fun validateEndpoint(endpoint: String): String =
        EndpointSecurityPolicy.validateEndpointUrl(endpoint).getOrElse { err ->
            throw LlmException(
                message = err.message ?: "无效的接口地址",
                providerType = providerType,
                cause = err,
            )
        }

    private fun io.ktor.client.request.HttpRequestBuilder.applyAuthAndHeaders(config: ResolvedModelConfig) {
        val hasCustomAuth = config.customHeaders.keys.any {
            it.trim().equals(HttpHeaders.Authorization, ignoreCase = true)
        }
        if (config.apiKey.isNotBlank() && !hasCustomAuth) {
            headers.remove(HttpHeaders.Authorization)
            header(HttpHeaders.Authorization, "Bearer ${config.apiKey}")
        }
        config.customHeaders.forEach { (k, v) ->
            val cleanKey = k.trim()
            if (cleanKey.isNotEmpty()) {
                headers.names()
                    .filter { it.equals(cleanKey, ignoreCase = true) }
                    .forEach { headers.remove(it) }
                header(cleanKey, v)
            }
        }
    }

    private fun resolveEndpoint(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        return if (trimmed.endsWith("/chat/completions")) {
            trimmed
        } else {
            "$trimmed/chat/completions"
        }
    }

    private class MutableToolCallAccumulator {
        var id: String = ""
        val name = StringBuilder()
        val arguments = StringBuilder()
    }

    private companion object {
        const val UNSUPPORTED_VISION_IMAGE_PLACEHOLDER = "[图片已省略：当前模型不支持视觉输入]"
    }
}
