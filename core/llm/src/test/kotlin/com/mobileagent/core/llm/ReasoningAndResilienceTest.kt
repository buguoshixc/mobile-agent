package com.mobileagent.core.llm

import com.mobileagent.core.model.LlmMessage
import com.mobileagent.core.model.LlmRequest
import com.mobileagent.core.model.LlmResponse
import com.mobileagent.core.model.LlmStreamEvent
import com.mobileagent.core.model.ModelProfile
import com.mobileagent.core.model.ModelRoutingConfig
import com.mobileagent.core.model.ProviderType
import com.mobileagent.core.model.ResolvedModelConfig
import com.mobileagent.core.model.ToolCall
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.content.TextContent
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReasoningAndResilienceTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `openai stream captures reasoning_content deltas and echoes reasoning_content on tool calls`() = runTest {
        val capturedBodies = mutableListOf<String>()
        val sse = listOf(
            """data: {"id":"1","model":"deepseek-reasoner","choices":[{"index":0,"delta":{"reasoning_content":"先分析目标"}}]}""",
            """data: {"id":"2","model":"deepseek-reasoner","choices":[{"index":0,"delta":{"reasoning_content":"，再回答。"}}]}""",
            """data: {"id":"3","model":"deepseek-reasoner","choices":[{"index":0,"delta":{"content":"最终结论"}}]}""",
            """data: {"id":"4","model":"deepseek-reasoner","choices":[{"index":0,"delta":{},"finish_reason":"stop"}],"usage":{"prompt_tokens":12,"completion_tokens":8}}""",
            "data: [DONE]",
        ).joinToString("\n\n") + "\n\n"

        val client = HttpClient(
            MockEngine { request ->
                capturedBodies.add((request.body as TextContent).text)
                respond(
                    content = sse,
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Text.EventStream.toString()),
                )
            },
        )
        val provider = OpenAiCompatibleProvider(client)
        val profile = ModelProfile(
            id = "ds",
            name = "DeepSeek Reasoner",
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://api.deepseek.com/v1",
            modelId = "deepseek-reasoner",
            supportsVision = false,
        )
        val request = LlmRequest(
            messages = listOf(
                LlmMessage.user("帮我查一下"),
                LlmMessage.assistant(
                    text = "",
                    toolCalls = listOf(ToolCall("call_1", "device.get_screen", buildJsonObject {})),
                    reasoningContent = "需要先读取屏幕",
                ),
                LlmMessage.toolResult("call_1", "device.get_screen", "{}"),
            ),
        )

        val events = provider.stream(ResolvedModelConfig(profile, "sk-test"), request).toList()
        val reasoningDeltas = events.filterIsInstance<LlmStreamEvent.ReasoningDelta>().joinToString("") { it.delta }
        val completed = events.filterIsInstance<LlmStreamEvent.Completed>().single().response

        assertEquals("先分析目标，再回答。", reasoningDeltas)
        assertEquals("先分析目标，再回答。", completed.reasoningText)
        assertEquals("最终结论", completed.text)

        val sentPayload = json.parseToJsonElement(capturedBodies.single()).jsonObject
        val assistantMsg = sentPayload["messages"]!!.jsonArray[1].jsonObject
        assertEquals("需要先读取屏幕", assistantMsg["reasoning_content"]?.jsonPrimitive?.content)
    }

    @Test
    fun `openai stream retries automatically without stream_options when gateway rejects it with 400`() = runTest {
        val requests = mutableListOf<HttpRequestData>()
        var attempts = 0
        val client = HttpClient(
            MockEngine { request ->
                requests.add(request)
                attempts++
                if (attempts == 1) {
                    respond(
                        content = """{"error":{"message":"Extra inputs are not permitted: stream_options"}}""",
                        status = HttpStatusCode.BadRequest,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                } else {
                    respond(
                        content = """data: {"choices":[{"index":0,"delta":{"content":"OK"},"finish_reason":"stop"}]}""" + "\n\ndata: [DONE]\n\n",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Text.EventStream.toString()),
                    )
                }
            },
        )
        val provider = OpenAiCompatibleProvider(client)
        val profile = ModelProfile(
            id = "local",
            name = "Self-hosted",
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "http://127.0.0.1:11434/v1",
            modelId = "qwen2.5",
        )

        val events = provider.stream(
            ResolvedModelConfig(profile, "sk-local"),
            LlmRequest(messages = listOf(LlmMessage.user("hi"))),
        ).toList()

        assertEquals(2, attempts)
        val firstBody = json.parseToJsonElement((requests[0].body as TextContent).text).jsonObject
        val secondBody = json.parseToJsonElement((requests[1].body as TextContent).text).jsonObject
        assertTrue(firstBody.containsKey("stream_options"))
        assertFalse(secondBody.containsKey("stream_options"))
        assertEquals("OK", events.filterIsInstance<LlmStreamEvent.Completed>().single().response.text)
    }

    @Test
    fun `gemini stream captures thought parts into ReasoningDelta and reasoningText`() = runTest {
        val sse = listOf(
            """data: {"candidates":[{"content":{"parts":[{"text":"thinking step 1","thought":true}]}}]}""",
            """data: {"candidates":[{"content":{"parts":[{"text":"final answer"}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":5,"candidatesTokenCount":4}}""",
        ).joinToString("\n\n") + "\n\n"

        val client = HttpClient(
            MockEngine {
                respond(
                    content = sse,
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Text.EventStream.toString()),
                )
            },
        )
        val provider = GeminiNativeProvider(client)
        val profile = ModelProfile(
            id = "gem",
            name = "Gemini",
            providerType = ProviderType.GEMINI_NATIVE,
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            modelId = "gemini-2.5-pro",
        )

        val events = provider.stream(
            ResolvedModelConfig(profile, "AIza-test"),
            LlmRequest(messages = listOf(LlmMessage.user("solve"))),
        ).toList()

        assertEquals(
            "thinking step 1",
            events.filterIsInstance<LlmStreamEvent.ReasoningDelta>().joinToString("") { it.delta },
        )
        val completed = events.filterIsInstance<LlmStreamEvent.Completed>().single().response
        assertEquals("thinking step 1", completed.reasoningText)
        assertEquals("final answer", completed.text)
    }

    @Test
    fun `anthropic stream captures thinking_delta into ReasoningDelta and reasoningText`() = runTest {
        val sse = listOf(
            """data: {"type":"message_start","message":{"model":"claude-sonnet-4","usage":{"input_tokens":10,"output_tokens":0}}}""",
            """data: {"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"pondering..."}}""",
            """data: {"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"done"}}""",
            """data: {"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":6}}""",
        ).joinToString("\n\n") + "\n\n"

        val client = HttpClient(
            MockEngine {
                respond(
                    content = sse,
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Text.EventStream.toString()),
                )
            },
        )
        val provider = AnthropicNativeProvider(client)
        val profile = ModelProfile(
            id = "ant",
            name = "Claude",
            providerType = ProviderType.ANTHROPIC_NATIVE,
            baseUrl = "https://api.anthropic.com",
            modelId = "claude-sonnet-4-20250514",
        )

        val events = provider.stream(
            ResolvedModelConfig(profile, "sk-ant-test"),
            LlmRequest(messages = listOf(LlmMessage.user("hi"))),
        ).toList()

        assertEquals(
            "pondering...",
            events.filterIsInstance<LlmStreamEvent.ReasoningDelta>().joinToString("") { it.delta },
        )
        val completed = events.filterIsInstance<LlmStreamEvent.Completed>().single().response
        assertEquals("pondering...", completed.reasoningText)
        assertEquals("done", completed.text)
    }

    @Test
    fun `llm router honors Retry-After delay on HTTP 429`() = runTest {
        var calls = 0
        val recordedDelays = mutableListOf<Long>()
        val fakeProvider = object : LlmProvider {
            override val providerType: ProviderType = ProviderType.OPENAI_COMPATIBLE
            override suspend fun complete(config: ResolvedModelConfig, request: LlmRequest): LlmResponse {
                calls++
                if (calls == 1) {
                    throw LlmException(
                        message = "Rate limited",
                        httpStatus = 429,
                        providerType = providerType,
                        retryAfterMs = 4_000L,
                    )
                }
                return LlmResponse(text = "recovered")
            }

            override fun stream(config: ResolvedModelConfig, request: LlmRequest): Flow<LlmStreamEvent> = flow {
                emit(LlmStreamEvent.Completed(complete(config, request)))
            }

            override suspend fun testConnection(
                profile: ModelProfile,
                apiKey: String,
                customHeaders: Map<String, String>,
            ) = error("unused")
        }

        val router = LlmRouter(
            providers = listOf(fakeProvider),
            maxTransientRetries = 2,
            retryDelaysMs = longArrayOf(600L, 1_500L),
            delayFn = { recordedDelays.add(it) },
        )
        val profile = ModelProfile(
            id = "p1",
            name = "Test",
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://api.openai.com/v1",
            modelId = "gpt-4o",
        )
        val routing = ModelRoutingConfig(planner = ResolvedModelConfig(profile, "sk-test"))
        val response = router.complete(routing, LlmRequest(messages = listOf(LlmMessage.user("hello"))))

        assertEquals("recovered", response.text)
        assertEquals(listOf(4_000L), recordedDelays)
    }
}
