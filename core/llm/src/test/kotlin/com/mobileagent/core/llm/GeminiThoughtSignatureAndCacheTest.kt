package com.mobileagent.core.llm

import com.mobileagent.core.model.LlmMessage
import com.mobileagent.core.model.LlmRequest
import com.mobileagent.core.model.LlmStreamEvent
import com.mobileagent.core.model.ModelProfile
import com.mobileagent.core.model.ProviderType
import com.mobileagent.core.model.ResolvedModelConfig
import com.mobileagent.core.model.ToolCall
import com.mobileagent.core.model.ToolDefinition
import com.mobileagent.core.model.ToolRiskHint
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.content.TextContent
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test

class GeminiThoughtSignatureAndCacheTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun geminiRoundTripsThoughtSignatureAndParsesCachedContentTokenCount() = runTest {
        val capturedPayloads = mutableListOf<String>()
        val sseResponse = """
            data: {"candidates":[{"content":{"role":"model","parts":[{"thought":true,"text":"先查屏幕"},{"functionCall":{"name":"device__get_screen","args":{"include_visual":false}},"thoughtSignature":"sig_gemini_3_opaque_token"}]}}],"usageMetadata":{"promptTokenCount":500,"candidatesTokenCount":40,"cachedContentTokenCount":320}}

        """.trimIndent()

        val client = HttpClient(
            MockEngine { req ->
                capturedPayloads.add((req.body as TextContent).text)
                respond(
                    content = sseResponse,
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
        val tool = ToolDefinition(
            name = "device.get_screen",
            description = "Get screen",
            inputSchema = buildJsonObject { put("type", "object") },
            riskHint = ToolRiskHint.READ_ONLY,
        )

        val turn1 = provider.stream(
            config = ResolvedModelConfig(profile, "AIza-test"),
            request = LlmRequest(
                messages = listOf(LlmMessage.user("看下当前页面")),
                tools = listOf(tool),
            ),
        ).toList().filterIsInstance<LlmStreamEvent.Completed>().single().response

        assertEquals(1, turn1.toolCalls.size)
        assertEquals("sig_gemini_3_opaque_token", turn1.toolCalls.single().thoughtSignature)
        assertEquals(500, turn1.usage.inputTokens)
        assertEquals(40, turn1.usage.outputTokens)
        assertEquals(320, turn1.usage.cachedInputTokens)

        // Second turn: echo assistant tool call with thoughtSignature back to Gemini
        provider.stream(
            config = ResolvedModelConfig(profile, "AIza-test"),
            request = LlmRequest(
                messages = listOf(
                    LlmMessage.user("看下当前页面"),
                    LlmMessage.assistant(toolCalls = turn1.toolCalls),
                    LlmMessage.toolResult(turn1.toolCalls.single().id, "device.get_screen", """{"nodeCount":2}"""),
                ),
                tools = listOf(tool),
            ),
        ).toList()

        val turn2Payload = json.parseToJsonElement(capturedPayloads[1]).jsonObject
        val modelTurn = turn2Payload["contents"]!!.jsonArray[1].jsonObject
        assertEquals("model", modelTurn["role"]!!.jsonPrimitive.content)
        val fcPart = modelTurn["parts"]!!.jsonArray.single().jsonObject
        assertEquals("sig_gemini_3_opaque_token", fcPart["thoughtSignature"]!!.jsonPrimitive.content)
    }

    @Test
    fun openAiAndAnthropicParseCachedPromptTokensAccurately() = runTest {
        val openAiClient = HttpClient(
            MockEngine {
                respond(
                    content = """
                        {
                          "model": "deepseek-chat",
                          "choices": [{"index": 0, "finish_reason": "stop", "message": {"role": "assistant", "content": "OK"}}],
                          "usage": {"prompt_tokens": 1000, "completion_tokens": 20, "prompt_cache_hit_tokens": 750}
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
            },
        )
        val openAiProvider = OpenAiCompatibleProvider(openAiClient)
        val openAiProfile = ModelProfile(
            id = "ds",
            name = "DeepSeek",
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://api.deepseek.com/v1",
            modelId = "deepseek-chat",
        )
        val dsResp = openAiProvider.complete(
            ResolvedModelConfig(openAiProfile, "sk-test"),
            LlmRequest(messages = listOf(LlmMessage.user("hi"))),
        )
        assertEquals(1000, dsResp.usage.inputTokens)
        assertEquals(750, dsResp.usage.cachedInputTokens)

        val anthropicClient = HttpClient(
            MockEngine {
                respond(
                    content = """
                        {
                          "model": "claude-sonnet-4-20250514",
                          "stop_reason": "end_turn",
                          "content": [{"type": "text", "text": "Done"}],
                          "usage": {
                            "input_tokens": 200,
                            "cache_creation_input_tokens": 100,
                            "cache_read_input_tokens": 800,
                            "output_tokens": 45
                          }
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
            },
        )
        val anthropicProvider = AnthropicNativeProvider(anthropicClient)
        val claudeProfile = ModelProfile(
            id = "claude",
            name = "Claude",
            providerType = ProviderType.ANTHROPIC_NATIVE,
            baseUrl = "https://api.anthropic.com",
            modelId = "claude-sonnet-4-20250514",
        )
        val claudeResp = anthropicProvider.complete(
            ResolvedModelConfig(claudeProfile, "sk-ant-test"),
            LlmRequest(messages = listOf(LlmMessage.user("hi"))),
        )
        assertEquals(1100, claudeResp.usage.inputTokens)
        assertEquals(800, claudeResp.usage.cachedInputTokens)
        assertEquals(45, claudeResp.usage.outputTokens)
    }
}
