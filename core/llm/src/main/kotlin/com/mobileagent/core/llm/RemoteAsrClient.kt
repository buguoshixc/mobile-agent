package com.mobileagent.core.llm

import com.mobileagent.core.model.EndpointSecurityPolicy
import com.mobileagent.core.model.TraceSanitizer
import com.mobileagent.core.model.VoiceEngineType
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.util.Base64

data class RemoteAsrRequest(
    val audioBytes: ByteArray,
    val mimeType: String = "audio/wav",
    val fileName: String = "voice_input.wav",
    val engineType: VoiceEngineType,
    val baseUrl: String,
    val modelId: String,
    val apiKey: String,
    val languageTag: String = "zh-CN",
    val prompt: String = "",
)

class RemoteAsrClient(
    private val httpClient: HttpClient,
    private val requestTimeoutMs: Long = DEFAULT_REQUEST_TIMEOUT_MS,
) {
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    suspend fun transcribe(request: RemoteAsrRequest): Result<String> {
        if (request.engineType == VoiceEngineType.SYSTEM_SPEECH_RECOGNIZER) {
            return Result.failure(
                IllegalArgumentException(
                    "SYSTEM_SPEECH_RECOGNIZER 仅支持系统本地语音识别，不支持远程 ASR 转写",
                ),
            )
        }
        return try {
            val text = withContext(Dispatchers.IO) {
                withTimeoutOrNull(requestTimeoutMs.coerceAtLeast(100L)) {
                    when (request.engineType) {
                        VoiceEngineType.REMOTE_OPENAI_WHISPER -> transcribeWithOpenAiWhisper(request)
                        VoiceEngineType.REMOTE_GEMINI_AUDIO -> transcribeWithGeminiAudio(request)
                        VoiceEngineType.SYSTEM_SPEECH_RECOGNIZER -> error("Unreachable")
                    }
                }
            }
            if (text == null) {
                Result.failure(
                    IllegalStateException("远程语音转写请求超时（弱网或服务无响应），请检查网络后重试"),
                )
            } else {
                Result.success(text)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private suspend fun transcribeWithOpenAiWhisper(request: RemoteAsrRequest): String {
        val rawEndpoint = "${request.baseUrl.trim().trimEnd('/')}/audio/transcriptions"
        val endpoint = EndpointSecurityPolicy.validateEndpointUrl(rawEndpoint).getOrThrow()
        val safeFileName = sanitizeMultipartFileName(request.fileName)
        val languageCode = request.languageTag
            .trim()
            .substringBefore('-')
            .trim()
            .takeIf { it.isNotEmpty() }
        val response = httpClient.post(endpoint) {
            if (request.apiKey.isNotBlank()) {
                header(HttpHeaders.Authorization, "Bearer ${request.apiKey}")
            }
            setBody(
                MultiPartFormDataContent(
                    formData {
                        append(
                            "file",
                            request.audioBytes,
                            Headers.build {
                                append(HttpHeaders.ContentType, request.mimeType)
                                append(
                                    HttpHeaders.ContentDisposition,
                                    "filename=\"$safeFileName\"",
                                )
                            },
                        )
                        append("model", request.modelId)
                        if (languageCode != null) {
                            append("language", languageCode)
                        }
                        if (request.prompt.isNotBlank()) {
                            append("prompt", request.prompt)
                        }
                    },
                ),
            )
        }
        val rawBody = response.bodyAsText()
        if (!response.status.isSuccess()) {
            val safeBody = TraceSanitizer.sanitizeText(rawBody.take(500))
            throw IllegalStateException(
                "OpenAI Whisper 转写失败 (${response.status.value}): $safeBody",
            )
        }
        return parseWhisperResponse(rawBody)
    }

    private fun parseWhisperResponse(rawBody: String): String {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return ""
        val element = runCatching { json.parseToJsonElement(trimmed) }.getOrNull()
        val obj = element as? JsonObject
        if (obj != null) {
            val text = (obj["text"] as? JsonPrimitive)?.contentOrNull
                ?: throw IllegalStateException("OpenAI Whisper 响应缺少 text 字段")
            return text.trim()
        }
        return trimmed
    }

    private suspend fun transcribeWithGeminiAudio(request: RemoteAsrRequest): String {
        val baseUrl = request.baseUrl.trim().trimEnd('/')
        val cleanModelId = request.modelId.trim().removePrefix("models/")
        val endpoint = EndpointSecurityPolicy.validateEndpointUrl(
            "$baseUrl/models/$cleanModelId:generateContent",
        ).getOrThrow()
        val promptText = request.prompt.trim().ifBlank { DEFAULT_GEMINI_TRANSCRIPTION_PROMPT }
        val encodedAudio = Base64.getEncoder().encodeToString(request.audioBytes)
        val payload = buildJsonObject {
            put(
                "contents",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put(
                                "parts",
                                buildJsonArray {
                                    add(buildJsonObject { put("text", promptText) })
                                    add(
                                        buildJsonObject {
                                            put(
                                                "inline_data",
                                                buildJsonObject {
                                                    put("mime_type", request.mimeType)
                                                    put("data", encodedAudio)
                                                },
                                            )
                                        },
                                    )
                                },
                            )
                        },
                    )
                },
            )
            put("generationConfig", buildJsonObject { put("temperature", 0.0) })
        }
        val response = httpClient.post(endpoint) {
            contentType(ContentType.Application.Json)
            if (request.apiKey.isNotBlank()) {
                header("x-goog-api-key", request.apiKey)
            }
            setBody(json.encodeToString(JsonObject.serializer(), payload))
        }
        val rawBody = response.bodyAsText()
        if (!response.status.isSuccess()) {
            val safeBody = TraceSanitizer.sanitizeText(rawBody.take(500))
            throw IllegalStateException(
                "Gemini 音频转写失败 (${response.status.value}): $safeBody",
            )
        }
        return parseGeminiResponse(rawBody)
    }

    private fun parseGeminiResponse(rawBody: String): String {
        val root = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrElse {
            throw IllegalStateException("Gemini 转写响应解析失败: ${it.message ?: "无效 JSON"}")
        }
        val candidate = (root["candidates"] as? JsonArray)
            ?.firstOrNull()
            ?.let { it as? JsonObject }
            ?: throw IllegalStateException("Gemini 转写响应缺少 candidates 字段")
        val parts = ((candidate["content"] as? JsonObject)?.get("parts") as? JsonArray).orEmpty()
        return parts
            .mapNotNull { part ->
                ((part as? JsonObject)?.get("text") as? JsonPrimitive)?.contentOrNull
            }
            .joinToString("")
            .trim()
    }

    private fun sanitizeMultipartFileName(raw: String): String {
        val cleaned = raw.replace(Regex("""[\r\n"\\/]"""), "_").trim()
        return cleaned.ifEmpty { "voice_input.wav" }
    }

    companion object {
        const val DEFAULT_REQUEST_TIMEOUT_MS = 30_000L
        private const val DEFAULT_GEMINI_TRANSCRIPTION_PROMPT =
            "请准确转写以下音频中的语音内容，只输出转写后的文本，不要添加任何额外解释。"
    }
}
