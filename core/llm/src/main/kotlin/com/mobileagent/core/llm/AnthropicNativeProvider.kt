package com.mobileagent.core.llm

import com.mobileagent.core.model.ConnectionTestResult
import com.mobileagent.core.model.ContentPart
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID

class AnthropicNativeProvider(
    private val httpClient: HttpClient,
    private val json: Json = DefaultLlmJson,
    private val anthropicVersion: String = "2023-06-01",
) : LlmProvider {

    override val providerType: ProviderType = ProviderType.ANTHROPIC_NATIVE

    override suspend fun complete(
        config: ResolvedModelConfig,
        request: LlmRequest,
    ): LlmResponse {
        val codec = ToolWireNameCodec(request.tools.map { it.name })
        val payload = buildRequestPayload(config.profile, request, codec, stream = false)
        val endpoint = resolveEndpoint(config.profile.baseUrl)

        val response = httpClient.post(endpoint) {
            contentType(ContentType.Application.Json)
            applyAuthAndHeaders(config)
            setBody(json.encodeToString(JsonObject.serializer(), payload))
        }
        val rawBody = response.bodyAsText()
        if (!response.status.isSuccess()) {
            throw LlmException(
                message = "Anthropic 原生请求失败 (${response.status.value}): ${rawBody.take(500)}",
                httpStatus = response.status.value,
                providerType = providerType,
            )
        }
        return parseCompleteResponse(rawBody, codec, config.profile.modelId)
    }

    override fun stream(
        config: ResolvedModelConfig,
        request: LlmRequest,
    ): Flow<LlmStreamEvent> = flow {
        val codec = ToolWireNameCodec(request.tools.map { it.name })
        val payload = buildRequestPayload(config.profile, request, codec, stream = true)
        val endpoint = resolveEndpoint(config.profile.baseUrl)

        val textBuilder = StringBuilder()
        val toolAccumulators = sortedMapOf<Int, MutableToolUseBlock>()
        var inputTokens = 0
        var outputTokens = 0
        var finishReason: String? = null
        var responseModel = config.profile.modelId

        httpClient.preparePost(endpoint) {
            contentType(ContentType.Application.Json)
            header(HttpHeaders.Accept, "text/event-stream")
            applyAuthAndHeaders(config)
            setBody(json.encodeToString(JsonObject.serializer(), payload))
        }.execute { response ->
            if (!response.status.isSuccess()) {
                val errBody = response.bodyAsText()
                throw LlmException(
                    message = "Anthropic 流式请求失败 (${response.status.value}): ${errBody.take(500)}",
                    httpStatus = response.status.value,
                    providerType = providerType,
                )
            }

            val contentTypeHeader = response.headers[HttpHeaders.ContentType].orEmpty()
            if (contentTypeHeader.contains("application/json", ignoreCase = true) &&
                !contentTypeHeader.contains("text/event-stream", ignoreCase = true)
            ) {
                val parsed = parseCompleteResponse(response.bodyAsText(), codec, config.profile.modelId)
                if (parsed.text.isNotEmpty()) emit(LlmStreamEvent.TextDelta(parsed.text))
                emit(LlmStreamEvent.Completed(parsed))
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

                val eventObj = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: continue
                when (eventObj["type"]?.jsonPrimitive?.contentOrNull) {
                    "message_start" -> {
                        val msg = eventObj["message"]?.takeIf { it is JsonObject }?.jsonObject
                        msg?.get("model")?.jsonPrimitive?.contentOrNull?.let { responseModel = it }
                        val usage = msg?.get("usage")?.takeIf { it is JsonObject }?.jsonObject
                        usage?.get("input_tokens")?.jsonPrimitive?.intOrNull?.let { inputTokens = it }
                        usage?.get("output_tokens")?.jsonPrimitive?.intOrNull?.let { outputTokens = it }
                    }

                    "content_block_start" -> {
                        val idx = eventObj["index"]?.jsonPrimitive?.intOrNull ?: toolAccumulators.size
                        val block = eventObj["content_block"]?.takeIf { it is JsonObject }?.jsonObject
                        if (block?.get("type")?.jsonPrimitive?.contentOrNull == "tool_use") {
                            val acc = MutableToolUseBlock(
                                id = block["id"]?.jsonPrimitive?.contentOrNull ?: "toolu_${UUID.randomUUID().toString().take(8)}",
                                wireName = block["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                            )
                            block["input"]?.takeIf { it is JsonObject && it.isNotEmpty() }?.let {
                                acc.initialInput = it.jsonObject
                            }
                            toolAccumulators[idx] = acc
                        }
                    }

                    "content_block_delta" -> {
                        val idx = eventObj["index"]?.jsonPrimitive?.intOrNull ?: -1
                        val delta = eventObj["delta"]?.takeIf { it is JsonObject }?.jsonObject ?: continue
                        when (delta["type"]?.jsonPrimitive?.contentOrNull) {
                            "text_delta" -> {
                                val text = delta["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                if (text.isNotEmpty()) {
                                    textBuilder.append(text)
                                    emit(LlmStreamEvent.TextDelta(text))
                                }
                            }

                            "input_json_delta" -> {
                                val partial = delta["partial_json"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                toolAccumulators[idx]?.partialJson?.append(partial)
                            }
                        }
                    }

                    "message_delta" -> {
                        val delta = eventObj["delta"]?.takeIf { it is JsonObject }?.jsonObject
                        delta?.get("stop_reason")?.jsonPrimitive?.contentOrNull?.let { finishReason = it }
                        val usage = eventObj["usage"]?.takeIf { it is JsonObject }?.jsonObject
                        usage?.get("output_tokens")?.jsonPrimitive?.intOrNull?.let { outputTokens = it }
                    }

                    "error" -> {
                        val errObj = eventObj["error"]?.takeIf { it is JsonObject }?.jsonObject
                        val errMsg = errObj?.get("message")?.jsonPrimitive?.contentOrNull
                            ?: eventObj.toString()
                        throw LlmException(
                            message = "Anthropic 流式响应返回错误: ${errMsg.take(500)}",
                            providerType = providerType,
                        )
                    }
                }
            }

            val toolCalls = toolAccumulators.values.map { acc ->
                val rawArgs = acc.partialJson.toString()
                val argsObj = if (rawArgs.isNotBlank()) {
                    runCatching { json.parseToJsonElement(rawArgs).jsonObject }
                        .getOrElse { buildJsonObject { put("_raw", rawArgs) } }
                } else {
                    acc.initialInput ?: buildJsonObject {}
                }
                ToolCall(
                    id = acc.id,
                    name = codec.toCanonical(acc.wireName),
                    arguments = argsObj,
                )
            }

            emit(
                LlmStreamEvent.Completed(
                    LlmResponse(
                        text = textBuilder.toString(),
                        toolCalls = toolCalls,
                        usage = TokenUsage(inputTokens = inputTokens, outputTokens = outputTokens),
                        finishReason = finishReason,
                        modelId = responseModel,
                    ),
                ),
            )
        }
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
                    maxTokens = 16,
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
    ): JsonObject = buildJsonObject {
        put("model", profile.modelId)
        put("max_tokens", request.maxTokens ?: 4096)
        put("stream", stream)
        (request.temperature ?: profile.temperature)?.let { put("temperature", it) }

        val systemText = request.messages
            .filter { it.role == MessageRole.SYSTEM }
            .joinToString("\n\n") { it.textContent }
            .trim()
        if (systemText.isNotEmpty()) {
            put("system", systemText)
        }

        // Merge consecutive user/tool messages into a single Anthropic user message so tool_result
        // blocks and follow-up text/image observations never violate Anthropic's alternating-role rule.
        val encodedMessages = mutableListOf<JsonObject>()
        val nonSystem = request.messages.filter { it.role != MessageRole.SYSTEM }
        var i = 0
        while (i < nonSystem.size) {
            val msg = nonSystem[i]
            if (msg.role != MessageRole.ASSISTANT) {
                val userGroup = mutableListOf<LlmMessage>()
                while (i < nonSystem.size && nonSystem[i].role != MessageRole.ASSISTANT) {
                    userGroup.add(nonSystem[i])
                    i++
                }
                encodedMessages.add(encodeMergedUserMessage(userGroup))
            } else {
                encodedMessages.add(encodeStandardMessage(msg, codec))
                i++
            }
        }
        put("messages", JsonArray(encodedMessages))

        if (request.tools.isNotEmpty()) {
            put("tools", buildJsonArray {
                for (tool in request.tools) {
                    add(
                        buildJsonObject {
                            put("name", codec.toWire(tool.name))
                            put("description", tool.description)
                            put("input_schema", tool.inputSchema)
                        },
                    )
                }
            })
        }
    }

    private fun encodeMergedUserMessage(messages: List<LlmMessage>): JsonObject = buildJsonObject {
        put("role", "user")
        put("content", buildJsonArray {
            // Place tool_result blocks before follow-up text/image parts within the same user turn.
            val ordered = messages.filter { it.role == MessageRole.TOOL } +
                messages.filter { it.role != MessageRole.TOOL }
            for (msg in ordered) {
                if (msg.role == MessageRole.TOOL) {
                    add(
                        buildJsonObject {
                            put("type", "tool_result")
                            put("tool_use_id", msg.toolCallId ?: "")
                            put("content", msg.textContent)
                        },
                    )
                } else {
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
                                    put("type", "image")
                                    put("source", buildJsonObject {
                                        put("type", "base64")
                                        put("media_type", part.mimeType)
                                        put("data", part.base64Data)
                                    })
                                },
                            )
                        }
                    }
                }
            }
        })
    }

    private fun encodeStandardMessage(msg: LlmMessage, codec: ToolWireNameCodec): JsonObject = buildJsonObject {
        put("role", if (msg.role == MessageRole.ASSISTANT) "assistant" else "user")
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
                            put("type", "image")
                            put("source", buildJsonObject {
                                put("type", "base64")
                                put("media_type", part.mimeType)
                                put("data", part.base64Data)
                            })
                        },
                    )
                }
            }
            if (msg.role == MessageRole.ASSISTANT) {
                for (call in msg.toolCalls) {
                    add(
                        buildJsonObject {
                            put("type", "tool_use")
                            put("id", call.id)
                            put("name", codec.toWire(call.name))
                            put("input", call.arguments)
                        },
                    )
                }
            }
        })
    }

    internal fun parseCompleteResponse(
        rawBody: String,
        codec: ToolWireNameCodec,
        fallbackModelId: String,
    ): LlmResponse {
        val root = json.parseToJsonElement(rawBody).jsonObject
        val modelId = root["model"]?.jsonPrimitive?.contentOrNull ?: fallbackModelId
        val stopReason = root["stop_reason"]?.jsonPrimitive?.contentOrNull
        val usageObj = root["usage"]?.takeIf { it is JsonObject }?.jsonObject
        val usage = TokenUsage(
            inputTokens = usageObj?.get("input_tokens")?.jsonPrimitive?.intOrNull ?: 0,
            outputTokens = usageObj?.get("output_tokens")?.jsonPrimitive?.intOrNull ?: 0,
        )

        val contentBlocks = root["content"]?.takeIf { it is JsonArray }?.jsonArray.orEmpty()
        val textParts = mutableListOf<String>()
        val toolCalls = mutableListOf<ToolCall>()

        for (blockElement in contentBlocks) {
            val block = blockElement.jsonObject
            when (block["type"]?.jsonPrimitive?.contentOrNull) {
                "text" -> block["text"]?.jsonPrimitive?.contentOrNull?.let { textParts.add(it) }
                "tool_use" -> {
                    val id = block["id"]?.jsonPrimitive?.contentOrNull ?: "toolu_${UUID.randomUUID().toString().take(8)}"
                    val wireName = block["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val input = block["input"]?.takeIf { it is JsonObject }?.jsonObject ?: buildJsonObject {}
                    toolCalls.add(
                        ToolCall(
                            id = id,
                            name = codec.toCanonical(wireName),
                            arguments = input,
                        ),
                    )
                }
            }
        }

        return LlmResponse(
            text = textParts.joinToString("\n"),
            toolCalls = toolCalls,
            usage = usage,
            finishReason = stopReason,
            modelId = modelId,
        )
    }

    private fun io.ktor.client.request.HttpRequestBuilder.applyAuthAndHeaders(config: ResolvedModelConfig) {
        if (config.apiKey.isNotBlank()) {
            header("x-api-key", config.apiKey)
        }
        header("anthropic-version", anthropicVersion)
        config.customHeaders.forEach { (k, v) ->
            if (k.isNotBlank()) header(k, v)
        }
    }

    private fun resolveEndpoint(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        return when {
            trimmed.endsWith("/messages") -> trimmed
            trimmed.endsWith("/v1") -> "$trimmed/messages"
            else -> "$trimmed/v1/messages"
        }
    }

    private class MutableToolUseBlock(
        val id: String,
        val wireName: String,
        var initialInput: JsonObject? = null,
        val partialJson: StringBuilder = StringBuilder(),
    )
}
