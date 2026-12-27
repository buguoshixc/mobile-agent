package com.mobileagent.core.llm

import com.mobileagent.core.model.VoiceEngineType
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class RemoteAsrClientTest {

    @Test
    fun whisperTranscribesJsonResponseWithMultipartFieldsAndLanguageSubtag() = runTest {
        var capturedUrl = ""
        var capturedAuth = ""
        var capturedBody = ""
        val engine = MockEngine { request ->
            capturedUrl = request.url.toString()
            capturedAuth = request.headers[HttpHeaders.Authorization].orEmpty()
            capturedBody = request.body.toByteArray().decodeToString()
            respond(
                content = """{"text":" 你好世界 "}""",
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
            )
        }
        val client = HttpClient(engine)
        try {
            val result = RemoteAsrClient(client).transcribe(
                RemoteAsrRequest(
                    audioBytes = byteArrayOf(1, 2, 3, 4),
                    mimeType = "audio/wav",
                    fileName = "sample.wav",
                    engineType = VoiceEngineType.REMOTE_OPENAI_WHISPER,
                    baseUrl = "https://api.example.com/v1/",
                    modelId = "whisper-1",
                    apiKey = "sk-test",
                    languageTag = "zh-CN",
                    prompt = "美团 外卖",
                ),
            )

            assertTrue(result.isSuccess)
            assertEquals("你好世界", result.getOrNull())
            assertEquals("https://api.example.com/v1/audio/transcriptions", capturedUrl)
            assertEquals("Bearer sk-test", capturedAuth)
            assertTrue(capturedBody.contains("sample.wav"))
            assertTrue(capturedBody.contains("whisper-1"))
            assertTrue(capturedBody.contains("audio/wav"))
            assertTrue(capturedBody.contains("美团 外卖"))
            assertTrue(capturedBody.contains("zh"))
            assertFalse(capturedBody.contains("zh-CN"))
        } finally {
            client.close()
        }
    }

    @Test
    fun whisperFallsBackToTrimmedPlainTextAndOmitsBlankOptionalFields() = runTest {
        var capturedAuth: String? = null
        var capturedBody = ""
        val engine = MockEngine { request ->
            capturedAuth = request.headers[HttpHeaders.Authorization]
            capturedBody = request.body.toByteArray().decodeToString()
            respond(
                content = "  纯文本转写结果  \n",
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "text/plain; charset=utf-8"),
            )
        }
        val client = HttpClient(engine)
        try {
            val result = RemoteAsrClient(client).transcribe(
                RemoteAsrRequest(
                    audioBytes = byteArrayOf(5, 6),
                    engineType = VoiceEngineType.REMOTE_OPENAI_WHISPER,
                    baseUrl = "https://api.example.com/v1",
                    modelId = "whisper-1",
                    apiKey = "   ",
                    languageTag = "  ",
                    prompt = "   ",
                ),
            )

            assertTrue(result.isSuccess)
            assertEquals("纯文本转写结果", result.getOrNull())
            assertEquals(null, capturedAuth)
            assertTrue(capturedBody.contains("whisper-1"))
            assertFalse(capturedBody.contains("language"))
            assertFalse(capturedBody.contains("prompt"))
        } finally {
            client.close()
        }
    }

    @Test
    fun whisperNon2xxReturnsFailureWithStatusAndResponseBody() = runTest {
        val engine = MockEngine {
            respond(
                content = """{"error":{"message":"invalid_api_key"}}""",
                status = HttpStatusCode.Unauthorized,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
            )
        }
        val client = HttpClient(engine)
        try {
            val result = RemoteAsrClient(client).transcribe(
                RemoteAsrRequest(
                    audioBytes = byteArrayOf(1),
                    engineType = VoiceEngineType.REMOTE_OPENAI_WHISPER,
                    baseUrl = "https://api.example.com/v1",
                    modelId = "whisper-1",
                    apiKey = "bad-key",
                ),
            )

            assertTrue(result.isFailure)
            val message = result.exceptionOrNull()?.message.orEmpty()
            assertTrue(message.contains("401"))
            assertTrue(message.contains("invalid_api_key"))
        } finally {
            client.close()
        }
    }

    @Test
    fun geminiAudioSendsInlineDataAndParsesJoinedCandidateText() = runTest {
        val audioBytes = "hello-audio".toByteArray()
        var capturedUrl = ""
        var capturedApiKeyHeader = ""
        var capturedBody = ""
        val engine = MockEngine { request ->
            capturedUrl = request.url.toString()
            capturedApiKeyHeader = request.headers["x-goog-api-key"].orEmpty()
            capturedBody = request.body.toByteArray().decodeToString()
            respond(
                content = """
                    {
                      "candidates": [
                        {
                          "content": {
                            "role": "model",
                            "parts": [
                              {"text": " 你好"},
                              {"text": "世界 "}
                            ]
                          }
                        }
                      ]
                    }
                """.trimIndent(),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
            )
        }
        val client = HttpClient(engine)
        try {
            val result = RemoteAsrClient(client).transcribe(
                RemoteAsrRequest(
                    audioBytes = audioBytes,
                    mimeType = "audio/wav",
                    engineType = VoiceEngineType.REMOTE_GEMINI_AUDIO,
                    baseUrl = "https://generativelanguage.googleapis.com/v1beta/",
                    modelId = "gemini-2.5-flash",
                    apiKey = "gem-test-key",
                    languageTag = "zh-CN",
                    prompt = "请转写这段音频",
                ),
            )

            assertTrue(result.isSuccess)
            assertEquals("你好世界", result.getOrNull())
            assertEquals(
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent",
                capturedUrl,
            )
            assertFalse(capturedUrl.contains("gem-test-key"))
            assertEquals("gem-test-key", capturedApiKeyHeader)
            val body = Json.parseToJsonElement(capturedBody).jsonObject
            val parts = body.getValue("contents").jsonArray[0].jsonObject
                .getValue("parts").jsonArray
            assertEquals(2, parts.size)
            assertEquals("请转写这段音频", parts[0].jsonObject.getValue("text").jsonPrimitive.content)
            val inlineData = parts[1].jsonObject.getValue("inline_data").jsonObject
            assertEquals("audio/wav", inlineData.getValue("mime_type").jsonPrimitive.content)
            assertEquals(
                Base64.getEncoder().encodeToString(audioBytes),
                inlineData.getValue("data").jsonPrimitive.content,
            )
            assertEquals(
                0.0,
                body.getValue("generationConfig").jsonObject
                    .getValue("temperature").jsonPrimitive.double,
                0.0,
            )
        } finally {
            client.close()
        }
    }

    @Test
    fun geminiAudioUsesDefaultPromptWhenPromptBlank() = runTest {
        var capturedBody = ""
        val engine = MockEngine { request ->
            capturedBody = request.body.toByteArray().decodeToString()
            respond(
                content = """{"candidates":[{"content":{"parts":[{"text":"ok"}]}}]}""",
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
            )
        }
        val client = HttpClient(engine)
        try {
            val result = RemoteAsrClient(client).transcribe(
                RemoteAsrRequest(
                    audioBytes = byteArrayOf(1, 2),
                    engineType = VoiceEngineType.REMOTE_GEMINI_AUDIO,
                    baseUrl = "https://generativelanguage.googleapis.com/v1beta",
                    modelId = "models/gemini-2.5-flash",
                    apiKey = "key",
                    prompt = "   ",
                ),
            )

            assertTrue(result.isSuccess)
            assertEquals("ok", result.getOrNull())
            val body = Json.parseToJsonElement(capturedBody).jsonObject
            val prompt = body.getValue("contents").jsonArray[0].jsonObject
                .getValue("parts").jsonArray[0].jsonObject
                .getValue("text").jsonPrimitive.content
            assertTrue(prompt.isNotBlank())
        } finally {
            client.close()
        }
    }

    @Test
    fun geminiNon2xxAndMalformedResponsesReturnFailure() = runTest {
        var callCount = 0
        val engine = MockEngine {
            callCount++
            if (callCount == 1) {
                respond(
                    content = """{"error":{"message":"API key not valid"}}""",
                    status = HttpStatusCode.BadRequest,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
            } else {
                respond(
                    content = "not-json",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "text/plain"),
                )
            }
        }
        val client = HttpClient(engine)
        try {
            val asr = RemoteAsrClient(client)
            val request = RemoteAsrRequest(
                audioBytes = byteArrayOf(1),
                engineType = VoiceEngineType.REMOTE_GEMINI_AUDIO,
                baseUrl = "https://generativelanguage.googleapis.com/v1beta",
                modelId = "gemini-2.5-flash",
                apiKey = "bad-key",
            )

            val errorResult = asr.transcribe(request)
            assertTrue(errorResult.isFailure)
            val errorMessage = errorResult.exceptionOrNull()?.message.orEmpty()
            assertTrue(errorMessage.contains("400"))
            assertTrue(errorMessage.contains("API key not valid"))

            val malformedResult = asr.transcribe(request)
            assertTrue(malformedResult.isFailure)
            assertTrue(malformedResult.exceptionOrNull()?.message.orEmpty().contains("Gemini"))
        } finally {
            client.close()
        }
    }

    @Test
    fun systemSpeechRecognizerIsRejectedWithoutCallingHttpClient() = runTest {
        var networkCalled = false
        val engine = MockEngine {
            networkCalled = true
            respond("", HttpStatusCode.OK)
        }
        val client = HttpClient(engine)
        try {
            val result = RemoteAsrClient(client).transcribe(
                RemoteAsrRequest(
                    audioBytes = byteArrayOf(1),
                    engineType = VoiceEngineType.SYSTEM_SPEECH_RECOGNIZER,
                    baseUrl = "",
                    modelId = "",
                    apiKey = "",
                ),
            )

            assertTrue(result.isFailure)
            assertFalse(networkCalled)
            assertTrue(
                result.exceptionOrNull()?.message.orEmpty()
                    .contains("SYSTEM_SPEECH_RECOGNIZER"),
            )
        } finally {
            client.close()
        }
    }

    @Test
    fun transcribeFailsFastWithFriendlyErrorOnWeakNetworkTimeout() = runTest {
        val engine = MockEngine {
            delay(1_500L)
            respond("""{"text":"late"}""", HttpStatusCode.OK)
        }
        val client = HttpClient(engine)
        try {
            val result = RemoteAsrClient(client, requestTimeoutMs = 150L).transcribe(
                RemoteAsrRequest(
                    audioBytes = byteArrayOf(1, 2, 3),
                    engineType = VoiceEngineType.REMOTE_OPENAI_WHISPER,
                    baseUrl = "https://api.example.com/v1",
                    modelId = "whisper-1",
                    apiKey = "sk-test",
                ),
            )
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("超时"))
        } finally {
            client.close()
        }
    }

    @Test
    fun transcribeBlocksExternalCleartextHttpAndSanitizesFilename() = runTest {
        var capturedBody = ""
        val engine = MockEngine { request ->
            capturedBody = request.body.toByteArray().decodeToString()
            respond("""{"text":"ok"}""", HttpStatusCode.OK)
        }
        val client = HttpClient(engine)
        try {
            val blocked = RemoteAsrClient(client).transcribe(
                RemoteAsrRequest(
                    audioBytes = byteArrayOf(1, 2),
                    engineType = VoiceEngineType.REMOTE_OPENAI_WHISPER,
                    baseUrl = "http://api.openai.com/v1",
                    modelId = "whisper-1",
                    apiKey = "sk-test",
                ),
            )
            assertTrue(blocked.isFailure)
            assertTrue(blocked.exceptionOrNull()?.message.orEmpty().contains("https://"))

            val ok = RemoteAsrClient(client).transcribe(
                RemoteAsrRequest(
                    audioBytes = byteArrayOf(1, 2),
                    fileName = "bad\"\r\nX-Injected: yes.wav",
                    engineType = VoiceEngineType.REMOTE_OPENAI_WHISPER,
                    baseUrl = "http://192.168.1.50:8000/v1",
                    modelId = "whisper-1",
                    apiKey = "sk-test",
                ),
            )
            assertTrue(ok.isSuccess)
            assertFalse(capturedBody.contains("\r\nX-Injected:"))
        } finally {
            client.close()
        }
    }
}
