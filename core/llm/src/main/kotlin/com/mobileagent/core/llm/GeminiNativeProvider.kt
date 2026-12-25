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

class GeminiNativeProvider(
    private val httpClient: HttpClient,
    private val json: Json = DefaultLlmJson,
) : LlmProvider {

    override val providerType: ProviderType = ProviderType.GEMINI_NATIVE

    override suspend fun complete(
        config: ResolvedModelConfig,
        request: LlmRequest,
    ): LlmResponse {
        val codec = ToolWireNameCodec(request.tools.map { it.name })
        val payload = buildRequestPayload(config.profile, request, codec)
        val endpoint = resolveEndpoint(config.profile.baseUrl, config.profile.modelId, stream = false)

        val response = httpClient.post(endpoint) {
            contentType(ContentType.Application.Json)
            applyAuthAndHeaders(config)
            setBody(json.encodeToString(JsonObject.serializer(), payload))
        }
        val rawBody = response.bodyAsText()
        if (!response.status.isSuccess()) {
            throw LlmException(
                message = "Gemini 原生请求失败 (${response.status.value}): ${rawBody.take(500)}",
                httpStatus = response.status.value,
                providerType = providerType,
            )
        }
        return parseResponseChunk(rawBody, codec, config.profile.modelId)
    }

    override fun stream(
        config: ResolvedModelConfig,
        request: LlmRequest,
    ): Flow<LlmStreamEvent> = flow {
        val codec = ToolWireNameCodec(request.tools.map { it.name })
        val payload = buildRequestPayload(config.profile, request, codec)
        val endpoint = resolveEndpoint(config.profile.baseUrl, config.profile.modelId, stream = true)

        val textBuilder = StringBuilder()
        val toolCalls = mutableListOf<ToolCall>()
        var usage = TokenUsage()
        var finishReason: String? = null

        httpClient.preparePost(endpoint) {
            contentType(ContentType.Application.Json)
            header(HttpHeaders.Accept, "text/event-stream")
            applyAuthAndHeaders(config)
            setBody(json.encodeToString(JsonObject.serializer(), payload))
        }.execute { response ->
            if (!response.status.isSuccess()) {
                val errBody = response.bodyAsText()
                throw LlmException(
                    message = "Gemini 流式请求失败 (${response.status.value}): ${errBody.take(500)}",
                    httpStatus = response.status.value,
                    providerType = providerType,
                )
            }

            val contentTypeHeader = response.headers[HttpHeaders.ContentType].orEmpty()
            if (contentTypeHeader.contains("application/json", ignoreCase = true) &&
                !contentTypeHeader.contains("text/event-stream", ignoreCase = true)
            ) {
                val parsed = parseResponseChunk(response.bodyAsText(), codec, config.profile.modelId)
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

                val rootObj = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: continue
                rootObj["error"]?.let { errorEl ->
                    val errMsg = (errorEl as? JsonObject)?.get("message")
                        ?.takeIf { it is kotlinx.serialization.json.JsonPrimitive }?.jsonPrimitive?.contentOrNull
                        ?: errorEl.toString()
                    throw LlmException(
                        message = "Gemini 流式响应返回错误: ${errMsg.take(500)}",
                        providerType = providerType,
                    )
                }
                val parsed = runCatching { parseResponseChunk(data, codec, config.profile.modelId) }.getOrNull() ?: continue
                if (parsed.text.isNotEmpty()) {
                    textBuilder.append(parsed.text)
                    emit(LlmStreamEvent.TextDelta(parsed.text))
                }
                if (parsed.toolCalls.isNotEmpty()) {
                    toolCalls.addAll(parsed.toolCalls)
                }
                if (parsed.usage.inputTokens > 0 || parsed.usage.outputTokens > 0) {
                    usage = parsed.usage
                }
                parsed.finishReason?.let { finishReason = it }
            }

            emit(
                LlmStreamEvent.Completed(
                    LlmResponse(
                        text = textBuilder.toString(),
                        toolCalls = toolCalls,
                        usage = usage,
                        finishReason = finishReason,
                        modelId = config.profile.modelId,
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
                modelId = profile.modelId,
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
    ): JsonObject = buildJsonObject {
        val systemText = request.messages
            .filter { it.role == MessageRole.SYSTEM }
            .joinToString("\n\n") { it.textContent }
            .trim()
        if (systemText.isNotEmpty()) {
            put("systemInstruction", buildJsonObject {
                put("parts", buildJsonArray {
                    add(buildJsonObject { put("text", systemText) })
                })
            })
        }

        put("contents", buildJsonArray {
            val nonSystem = request.messages.filter { it.role != MessageRole.SYSTEM }
            var i = 0
            while (i < nonSystem.size) {
                val msg = nonSystem[i]
                val role = if (msg.role == MessageRole.ASSISTANT) "model" else "user"
                if (role == "user") {
                    val userGroup = mutableListOf<LlmMessage>()
                    while (i < nonSystem.size && nonSystem[i].role != MessageRole.ASSISTANT) {
                        userGroup.add(nonSystem[i])
                        i++
                    }
                    add(encodeMergedUserContent(userGroup, codec))
                } else {
                    add(encodeContent(msg, codec))
                    i++
                }
            }
        })

        if (request.tools.isNotEmpty()) {
            put("tools", buildJsonArray {
                add(
                    buildJsonObject {
                        put("functionDeclarations", buildJsonArray {
                            for (tool in request.tools) {
                                add(
                                    buildJsonObject {
                                        put("name", codec.toWire(tool.name))
                                        put("description", tool.description)
                                        put("parameters", sanitizeGeminiSchema(tool.inputSchema))
                                    },
                                )
                            }
                        })
                    },
                )
            })
        }

        val temp = request.temperature ?: profile.temperature
        val maxTokens = request.maxTokens
        if (temp != null || maxTokens != null) {
            put("generationConfig", buildJsonObject {
                temp?.let { put("temperature", it) }
                maxTokens?.let { put("maxOutputTokens", it) }
            })
        }
    }

    private fun encodeMergedUserContent(
        messages: List<LlmMessage>,
        codec: ToolWireNameCodec,
    ): JsonObject = buildJsonObject {
        put("role", "user")
        put("parts", buildJsonArray {
            for (msg in messages) {
                if (msg.role == MessageRole.TOOL) {
                    val parsedResult = runCatching { json.parseToJsonElement(msg.textContent).jsonObject }
                        .getOrElse { buildJsonObject { put("result", msg.textContent) } }
                    add(
                        buildJsonObject {
                            put("functionResponse", buildJsonObject {
                                put("name", codec.toWire(msg.toolName ?: "tool"))
                                put("response", parsedResult)
                            })
                        },
                    )
                } else {
                    for (part in msg.parts) {
                        when (part) {
                            is ContentPart.Text -> add(buildJsonObject { put("text", part.text) })
                            is ContentPart.Image -> add(
                                buildJsonObject {
                                    put("inlineData", buildJsonObject {
                                        put("mimeType", part.mimeType)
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

    private fun encodeContent(msg: LlmMessage, codec: ToolWireNameCodec): JsonObject = buildJsonObject {
        val role = when (msg.role) {
            MessageRole.ASSISTANT -> "model"
            MessageRole.USER, MessageRole.TOOL, MessageRole.SYSTEM -> "user"
        }
        put("role", role)
        put("parts", buildJsonArray {
            if (msg.role == MessageRole.TOOL) {
                val parsedResult = runCatching { json.parseToJsonElement(msg.textContent).jsonObject }
                    .getOrElse { buildJsonObject { put("result", msg.textContent) } }
                add(
                    buildJsonObject {
                        put("functionResponse", buildJsonObject {
                            put("name", codec.toWire(msg.toolName ?: "tool"))
                            put("response", parsedResult)
                        })
                    },
                )
                return@buildJsonArray
            }

            for (part in msg.parts) {
                when (part) {
                    is ContentPart.Text -> add(buildJsonObject { put("text", part.text) })
                    is ContentPart.Image -> add(
                        buildJsonObject {
                            put("inlineData", buildJsonObject {
                                put("mimeType", part.mimeType)
                                put("data", part.base64Data)
                            })
                        },
                    )
                }
            }

            for (call in msg.toolCalls) {
                add(
                    buildJsonObject {
                        put("functionCall", buildJsonObject {
                            put("name", codec.toWire(call.name))
                            put("args", call.arguments)
                        })
                    },
                )
            }
        })
    }

    internal fun parseResponseChunk(
        rawBody: String,
        codec: ToolWireNameCodec,
        modelId: String,
    ): LlmResponse {
        val root = json.parseToJsonElement(rawBody).jsonObject
        val usageMeta = root["usageMetadata"]?.takeIf { it is JsonObject }?.jsonObject
        val usage = TokenUsage(
            inputTokens = usageMeta?.get("promptTokenCount")?.jsonPrimitive?.intOrNull ?: 0,
            outputTokens = usageMeta?.get("candidatesTokenCount")?.jsonPrimitive?.intOrNull ?: 0,
        )

        val candidate = root["candidates"]?.takeIf { it is JsonArray }?.jsonArray?.firstOrNull()?.jsonObject
        val finishReason = candidate?.get("finishReason")?.jsonPrimitive?.contentOrNull
        val parts = candidate?.get("content")?.jsonObject?.get("parts")?.takeIf { it is JsonArray }?.jsonArray.orEmpty()

        val textParts = mutableListOf<String>()
        val toolCalls = mutableListOf<ToolCall>()

        for (partElement in parts) {
            val partObj = partElement.jsonObject
            partObj["text"]?.jsonPrimitive?.contentOrNull?.let { textParts.add(it) }
            partObj["functionCall"]?.takeIf { it is JsonObject }?.jsonObject?.let { fc ->
                val wireName = fc["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val args = fc["args"]?.takeIf { it is JsonObject }?.jsonObject ?: buildJsonObject {}
                val id = fc["id"]?.jsonPrimitive?.contentOrNull ?: "gemini_call_${UUID.randomUUID().toString().take(8)}"
                toolCalls.add(
                    ToolCall(
                        id = id,
                        name = codec.toCanonical(wireName),
                        arguments = args,
                    ),
                )
            }
        }

        return LlmResponse(
            text = textParts.joinToString(""),
            toolCalls = toolCalls,
            usage = usage,
            finishReason = finishReason,
            modelId = modelId,
        )
    }

    private fun sanitizeGeminiSchema(schema: JsonObject): JsonObject {
        val unsupportedKeys = setOf("\$schema", "additionalProperties", "\$id", "default")
        return buildJsonObject {
            for ((k, v) in schema) {
                if (k in unsupportedKeys) continue
                when (v) {
                    is JsonObject -> put(k, sanitizeGeminiSchema(v))
                    is JsonArray -> put(k, buildJsonArray {
                        v.forEach { el ->
                            if (el is JsonObject) add(sanitizeGeminiSchema(el)) else add(el)
                        }
                    })
                    else -> put(k, v)
                }
            }
        }
    }

    private fun io.ktor.client.request.HttpRequestBuilder.applyAuthAndHeaders(config: ResolvedModelConfig) {
        if (config.apiKey.isNotBlank()) {
            header("x-goog-api-key", config.apiKey)
        }
        config.customHeaders.forEach { (k, v) ->
            if (k.isNotBlank()) header(k, v)
        }
    }

    private fun resolveEndpoint(baseUrl: String, modelId: String, stream: Boolean): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        val cleanModel = modelId.removePrefix("models/")
        val action = if (stream) "streamGenerateContent?alt=sse" else "generateContent"
        return "$trimmed/models/$cleanModel:$action"
    }
}
