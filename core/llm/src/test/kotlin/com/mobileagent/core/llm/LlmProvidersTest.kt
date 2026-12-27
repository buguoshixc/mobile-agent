package com.mobileagent.core.llm

import com.mobileagent.core.model.ContentPart
import com.mobileagent.core.model.LlmMessage
import com.mobileagent.core.model.LlmRequest
import com.mobileagent.core.model.LlmResponse
import com.mobileagent.core.model.LlmStreamEvent
import com.mobileagent.core.model.ModelProfile
import com.mobileagent.core.model.ModelRoutingConfig
import com.mobileagent.core.model.ProviderType
import com.mobileagent.core.model.ResolvedModelConfig
import com.mobileagent.core.model.ToolCall
import com.mobileagent.core.model.ToolDefinition
import com.mobileagent.core.model.ToolRiskHint
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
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
import java.io.IOException

class LlmProvidersTest {

    private val sampleTool = ToolDefinition(
        name = "mcp.github.list_issues",
        description = "List GitHub issues for a repository",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("repo", buildJsonObject { put("type", "string") })
            })
        },
        riskHint = ToolRiskHint.READ_ONLY,
    )

    @Test
    fun openAiCompleteEncodesMultimodalAndToolCallingAndMapsWireToolNameBack() = runTest {
        var capturedBody = ""
        var capturedAuth = ""
        var capturedCustomHeader = ""
        var capturedUrl = ""

        val mockEngine = MockEngine { request ->
            capturedUrl = request.url.toString()
            capturedAuth = request.headers[HttpHeaders.Authorization].orEmpty()
            capturedCustomHeader = request.headers["X-Trace-Id"].orEmpty()
            capturedBody = (request.body as TextContent).text

            respond(
                content = """
                    {
                      "id": "chatcmpl-1",
                      "model": "gpt-4o-mini",
                      "choices": [
                        {
                          "index": 0,
                          "finish_reason": "tool_calls",
                          "message": {
                            "role": "assistant",
                            "content": "Let me check issues.",
                            "tool_calls": [
                              {
                                "id": "call_abc",
                                "type": "function",
                                "function": {
                                  "name": "mcp__github__list_issues",
                                  "arguments": "{\"repo\":\"owner/app\"}"
                                }
                              }
                            ]
                          }
                        }
                      ],
                      "usage": { "prompt_tokens": 120, "completion_tokens": 35 }
                    }
                """.trimIndent(),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
            )
        }

        val provider = OpenAiCompatibleProvider(HttpClient(mockEngine))
        val profile = ModelProfile(
            id = "p-openai",
            name = "OpenAI",
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://api.example.com/v1",
            modelId = "gpt-4o-mini",
        )
        val request = LlmRequest(
            messages = listOf(
                LlmMessage.system("You are a helpful agent."),
                LlmMessage.user(
                    text = "Describe image and list issues",
                    images = listOf(ContentPart.Image("image/png", "iVBORw0KGgo=")),
                ),
            ),
            tools = listOf(sampleTool),
        )

        val response = provider.complete(
            config = ResolvedModelConfig(profile, apiKey = "sk-test", customHeaders = mapOf("X-Trace-Id" to "t-1")),
            request = request,
        )

        assertEquals("https://api.example.com/v1/chat/completions", capturedUrl)
        assertEquals("Bearer sk-test", capturedAuth)
        assertEquals("t-1", capturedCustomHeader)

        val bodyJson = Json.parseToJsonElement(capturedBody).jsonObject
        val userContent = bodyJson["messages"]!!.jsonArray[1].jsonObject["content"]!!.jsonArray
        assertEquals("text", userContent[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("image_url", userContent[1].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals(
            "mcp__github__list_issues",
            bodyJson["tools"]!!.jsonArray[0].jsonObject["function"]!!.jsonObject["name"]!!.jsonPrimitive.content,
        )

        assertEquals("Let me check issues.", response.text)
        assertEquals(1, response.toolCalls.size)
        assertEquals("call_abc", response.toolCalls[0].id)
        assertEquals("mcp.github.list_issues", response.toolCalls[0].name)
        assertEquals("owner/app", response.toolCalls[0].arguments["repo"]!!.jsonPrimitive.content)
        assertEquals(120, response.usage.inputTokens)
        assertEquals(35, response.usage.outputTokens)
    }

    @Test
    fun openAiStreamAccumulatesTextAndChunkedToolCalls() = runTest {
        val ssePayload = """
            data: {"id":"1","model":"gpt-4o","choices":[{"index":0,"delta":{"content":"Hello "}}]}

            data: {"id":"1","model":"gpt-4o","choices":[{"index":0,"delta":{"content":"world!"}}]}

            data: {"id":"1","model":"gpt-4o","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"mcp__github__list_issues","arguments":"{\"repo\":"}}]}}]}

            data: {"id":"1","model":"gpt-4o","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"a/b\"}"}}]},"finish_reason":"tool_calls"}]}

            data: {"id":"1","model":"gpt-4o","choices":[],"usage":{"prompt_tokens":50,"completion_tokens":20}}

            data: [DONE]

        """.trimIndent()

        val mockEngine = MockEngine {
            respond(
                content = ssePayload,
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Text.EventStream.toString()),
            )
        }
        val provider = OpenAiCompatibleProvider(HttpClient(mockEngine))
        val profile = ModelProfile(
            id = "p-openai",
            name = "OpenAI",
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://api.example.com/v1",
            modelId = "gpt-4o",
        )

        val events = provider.stream(
            ResolvedModelConfig(profile, "sk-test"),
            LlmRequest(messages = listOf(LlmMessage.user("hi")), tools = listOf(sampleTool)),
        ).toList()

        val deltas = events.filterIsInstance<LlmStreamEvent.TextDelta>().joinToString("") { it.delta }
        val completed = events.filterIsInstance<LlmStreamEvent.Completed>().single().response

        assertEquals("Hello world!", deltas)
        assertEquals("Hello world!", completed.text)
        assertEquals(1, completed.toolCalls.size)
        assertEquals("mcp.github.list_issues", completed.toolCalls[0].name)
        assertEquals("a/b", completed.toolCalls[0].arguments["repo"]!!.jsonPrimitive.content)
        assertEquals(50, completed.usage.inputTokens)
        assertEquals(20, completed.usage.outputTokens)
    }

    @Test
    fun geminiCompleteAndStreamEncodeSystemInstructionMultimodalAndFunctionCall() = runTest {
        var capturedBody = ""
        var capturedApiKey = ""
        var capturedUrl = ""

        val mockEngine = MockEngine { request ->
            capturedUrl = request.url.toString()
            capturedApiKey = request.headers["x-goog-api-key"].orEmpty()
            capturedBody = (request.body as TextContent).text

            if (capturedUrl.contains("streamGenerateContent")) {
                respond(
                    content = """
                        data: {"candidates":[{"content":{"role":"model","parts":[{"text":"Thinking..."}]}}]}

                        data: {"candidates":[{"content":{"role":"model","parts":[{"functionCall":{"name":"mcp__github__list_issues","args":{"repo":"google/agent"}}}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":88,"candidatesTokenCount":19}}

                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Text.EventStream.toString()),
                )
            } else {
                respond(
                    content = """
                        {
                          "candidates": [
                            {
                              "content": {
                                "role": "model",
                                "parts": [
                                  {"text": "Checking repo"},
                                  {"functionCall": {"name": "mcp__github__list_issues", "args": {"repo": "google/agent"}}}
                                ]
                              },
                              "finishReason": "STOP"
                            }
                          ],
                          "usageMetadata": { "promptTokenCount": 77, "candidatesTokenCount": 11 }
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
            }
        }

        val provider = GeminiNativeProvider(HttpClient(mockEngine))
        val profile = ModelProfile(
            id = "p-gemini",
            name = "Gemini",
            providerType = ProviderType.GEMINI_NATIVE,
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            modelId = "gemini-2.5-flash",
        )
        val request = LlmRequest(
            messages = listOf(
                LlmMessage.system("Prefer MCP tools."),
                LlmMessage.user("Analyze screenshot", listOf(ContentPart.Image("image/jpeg", "AAAA"))),
                LlmMessage.assistant(
                    toolCalls = listOf(
                        ToolCall("c1", "mcp.github.list_issues", buildJsonObject { put("repo", "x/y") }),
                    ),
                ),
                LlmMessage.toolResult("c1", "mcp.github.list_issues", """{"issues":[]}"""),
            ),
            tools = listOf(sampleTool),
        )

        val completeResp = provider.complete(ResolvedModelConfig(profile, "gem-key"), request)
        assertEquals("gem-key", capturedApiKey)
        assertTrue(capturedUrl.endsWith("/models/gemini-2.5-flash:generateContent"))
        val reqObj = Json.parseToJsonElement(capturedBody).jsonObject
        assertTrue(reqObj.containsKey("systemInstruction"))
        val userParts = reqObj["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray
        assertTrue(userParts[1].jsonObject.containsKey("inlineData"))
        assertEquals("mcp.github.list_issues", completeResp.toolCalls.single().name)
        assertEquals(77, completeResp.usage.inputTokens)

        val streamEvents = provider.stream(ResolvedModelConfig(profile, "gem-key"), request).toList()
        val streamDone = streamEvents.filterIsInstance<LlmStreamEvent.Completed>().single().response
        assertEquals("Thinking...", streamDone.text)
        assertEquals("mcp.github.list_issues", streamDone.toolCalls.single().name)
        assertEquals("google/agent", streamDone.toolCalls.single().arguments["repo"]!!.jsonPrimitive.content)
        assertEquals(88, streamDone.usage.inputTokens)
    }

    @Test
    fun anthropicCompleteAndStreamHandleMultimodalToolUseAndToolResultMerge() = runTest {
        var capturedBody = ""
        var capturedKey = ""
        var capturedVersion = ""

        val mockEngine = MockEngine { request ->
            capturedKey = request.headers["x-api-key"].orEmpty()
            capturedVersion = request.headers["anthropic-version"].orEmpty()
            capturedBody = (request.body as TextContent).text
            val reqJson = Json.parseToJsonElement(capturedBody).jsonObject
            val isStream = reqJson["stream"]?.jsonPrimitive?.content == "true"

            if (isStream) {
                respond(
                    content = """
                        event: message_start
                        data: {"type":"message_start","message":{"id":"msg_1","model":"claude-sonnet-4","usage":{"input_tokens":64,"output_tokens":1}}}

                        event: content_block_start
                        data: {"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}

                        event: content_block_delta
                        data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Calling tool"}}

                        event: content_block_start
                        data: {"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"toolu_99","name":"mcp__github__list_issues","input":{}}}

                        event: content_block_delta
                        data: {"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{\"repo\":\"anthro/sdk\"}"}}

                        event: message_delta
                        data: {"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":28}}

                        event: message_stop
                        data: {"type":"message_stop"}

                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Text.EventStream.toString()),
                )
            } else {
                respond(
                    content = """
                        {
                          "id": "msg_1",
                          "model": "claude-sonnet-4",
                          "stop_reason": "tool_use",
                          "content": [
                            {"type": "text", "text": "Sure"},
                            {"type": "tool_use", "id": "toolu_1", "name": "mcp__github__list_issues", "input": {"repo": "anthro/sdk"}}
                          ],
                          "usage": {"input_tokens": 100, "output_tokens": 42}
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
            }
        }

        val provider = AnthropicNativeProvider(HttpClient(mockEngine))
        val profile = ModelProfile(
            id = "p-claude",
            name = "Claude",
            providerType = ProviderType.ANTHROPIC_NATIVE,
            baseUrl = "https://api.anthropic.com",
            modelId = "claude-sonnet-4",
        )
        val request = LlmRequest(
            messages = listOf(
                LlmMessage.system("System prompt"),
                LlmMessage.user("Inspect", listOf(ContentPart.Image("image/png", "BBBB"))),
                LlmMessage.assistant(
                    toolCalls = listOf(
                        ToolCall("toolu_0", "mcp.github.list_issues", buildJsonObject { put("repo", "a/b") }),
                    ),
                ),
                LlmMessage.toolResult("toolu_0", "mcp.github.list_issues", "ok"),
            ),
            tools = listOf(sampleTool),
        )

        val completeResp = provider.complete(ResolvedModelConfig(profile, "sk-ant"), request)
        assertEquals("sk-ant", capturedKey)
        assertEquals("2023-06-01", capturedVersion)
        val bodyObj = Json.parseToJsonElement(capturedBody).jsonObject
        assertEquals("System prompt", bodyObj["system"]!!.jsonPrimitive.content)
        val lastMsg = bodyObj["messages"]!!.jsonArray.last().jsonObject
        assertEquals("user", lastMsg["role"]!!.jsonPrimitive.content)
        assertEquals("tool_result", lastMsg["content"]!!.jsonArray[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("mcp.github.list_issues", completeResp.toolCalls.single().name)
        assertEquals(100, completeResp.usage.inputTokens)

        val streamEvents = provider.stream(ResolvedModelConfig(profile, "sk-ant"), request).toList()
        val completed = streamEvents.filterIsInstance<LlmStreamEvent.Completed>().single().response
        assertEquals("Calling tool", completed.text)
        assertEquals("toolu_99", completed.toolCalls.single().id)
        assertEquals("mcp.github.list_issues", completed.toolCalls.single().name)
        assertEquals("anthro/sdk", completed.toolCalls.single().arguments["repo"]!!.jsonPrimitive.content)
        assertEquals(64, completed.usage.inputTokens)
        assertEquals(28, completed.usage.outputTokens)
    }

    @Test
    fun llmRouterRoutesVisionRequestsToOptionalVisionModel() = runTest {
        val calledUrls = mutableListOf<String>()
        val mockEngine = MockEngine { request ->
            calledUrls.add(request.url.toString())
            if (request.url.toString().contains("generativelanguage")) {
                respond(
                    content = """{"candidates":[{"content":{"role":"model","parts":[{"text":"vision ok"}]}}]}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
            } else {
                respond(
                    content = """{"model":"deepseek-chat","choices":[{"message":{"role":"assistant","content":"planner ok"}}]}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
            }
        }

        val router = LlmRouter(HttpClient(mockEngine))
        val planner = ResolvedModelConfig(
            profile = ModelProfile(
                id = "planner",
                name = "Planner",
                providerType = ProviderType.OPENAI_COMPATIBLE,
                baseUrl = "https://api.deepseek.com/v1",
                modelId = "deepseek-chat",
                supportsVision = false,
                isDefaultPlanner = true,
            ),
            apiKey = "pk",
        )
        val vision = ResolvedModelConfig(
            profile = ModelProfile(
                id = "vision",
                name = "Vision",
                providerType = ProviderType.GEMINI_NATIVE,
                baseUrl = "https://generativelanguage.googleapis.com/v1beta",
                modelId = "gemini-2.5-flash",
                supportsVision = true,
                isDefaultVision = true,
            ),
            apiKey = "vk",
        )
        val routing = ModelRoutingConfig(planner = planner, vision = vision)

        val textResp = router.complete(routing, LlmRequest(messages = listOf(LlmMessage.user("plain text"))))
        assertEquals("planner ok", textResp.text)
        assertTrue(calledUrls.last().contains("deepseek"))

        val imageResp = router.complete(
            routing,
            LlmRequest(messages = listOf(LlmMessage.user("look", listOf(ContentPart.Image("image/png", "AA=="))))),
        )
        assertEquals("vision ok", imageResp.text)
        assertTrue(calledUrls.last().contains("generativelanguage"))

        // When no vision model is configured, image requests fall back to planner model.
        val fallbackRouting = ModelRoutingConfig(planner = planner, vision = null)
        assertEquals(planner, router.resolveTargetModel(fallbackRouting, LlmRequest(messages = emptyList(), preferVision = true)))
    }

    @Test
    fun geminiAndAnthropicMergeConsecutiveToolResultsAndFollowUpUserIntoSingleTurn() = runTest {
        val messages = listOf(
            LlmMessage.system("sys"),
            LlmMessage.user("open app"),
            LlmMessage.assistant(
                toolCalls = listOf(
                    ToolCall("c1", "mcp.github.list_issues", buildJsonObject { put("repo", "a/b") }),
                    ToolCall("c2", "mcp.github.list_issues", buildJsonObject { put("repo", "c/d") }),
                ),
            ),
            LlmMessage.toolResult("c1", "mcp.github.list_issues", """{"ok":1}"""),
            LlmMessage.toolResult("c2", "mcp.github.list_issues", """{"ok":2}"""),
            LlmMessage.user("[SoM observation]", listOf(ContentPart.Image("image/jpeg", "AAAA"))),
        )
        val req = LlmRequest(messages = messages, tools = listOf(sampleTool))
        val codec = ToolWireNameCodec(listOf(sampleTool.name))

        val geminiProfile = ModelProfile(
            id = "g",
            name = "Gemini",
            providerType = ProviderType.GEMINI_NATIVE,
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            modelId = "gemini-2.5-flash",
        )
        val geminiPayload = GeminiNativeProvider(HttpClient(MockEngine { error("unused") }))
            .buildRequestPayload(geminiProfile, req, codec)
        val geminiContents = geminiPayload["contents"]!!.jsonArray
        assertEquals(3, geminiContents.size)
        assertEquals("user", geminiContents[2].jsonObject["role"]!!.jsonPrimitive.content)
        val mergedGeminiParts = geminiContents[2].jsonObject["parts"]!!.jsonArray
        assertEquals(4, mergedGeminiParts.size)
        assertTrue(mergedGeminiParts[0].jsonObject.containsKey("functionResponse"))
        assertTrue(mergedGeminiParts[1].jsonObject.containsKey("functionResponse"))
        assertTrue(mergedGeminiParts[2].jsonObject.containsKey("text"))
        assertTrue(mergedGeminiParts[3].jsonObject.containsKey("inlineData"))

        val anthropicProfile = ModelProfile(
            id = "a",
            name = "Claude",
            providerType = ProviderType.ANTHROPIC_NATIVE,
            baseUrl = "https://api.anthropic.com",
            modelId = "claude-sonnet-4",
        )
        val anthropicPayload = AnthropicNativeProvider(HttpClient(MockEngine { error("unused") }))
            .buildRequestPayload(anthropicProfile, req, codec, stream = false)
        val anthropicMessages = anthropicPayload["messages"]!!.jsonArray
        assertEquals(3, anthropicMessages.size)
        assertEquals("user", anthropicMessages[2].jsonObject["role"]!!.jsonPrimitive.content)
        val mergedAnthropicBlocks = anthropicMessages[2].jsonObject["content"]!!.jsonArray
        assertEquals(4, mergedAnthropicBlocks.size)
        assertEquals("tool_result", mergedAnthropicBlocks[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("tool_result", mergedAnthropicBlocks[1].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("text", mergedAnthropicBlocks[2].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("image", mergedAnthropicBlocks[3].jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun openAiStreamSurfacesSseErrorAndRouterRetriesTransient429() = runTest {
        var attempts = 0
        val mockEngine = MockEngine {
            attempts++
            if (attempts == 1) {
                respond(
                    content = """{"error":{"message":"rate limit"}}""",
                    status = HttpStatusCode.TooManyRequests,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
            } else {
                respond(
                    content = """
                        data: {"id":"1","model":"gpt-4o","choices":[{"index":0,"delta":{"content":"recovered"}}]}

                        data: [DONE]

                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Text.EventStream.toString()),
                )
            }
        }
        val profile = ModelProfile(
            id = "p-openai",
            name = "OpenAI",
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://api.example.com/v1",
            modelId = "gpt-4o",
        )
        val router = LlmRouter(
            providers = listOf(OpenAiCompatibleProvider(HttpClient(mockEngine))),
            delayFn = { },
        )
        val events = router.stream(
            ModelRoutingConfig(ResolvedModelConfig(profile, "sk-test")),
            LlmRequest(messages = listOf(LlmMessage.user("hi"))),
        ).toList()
        assertEquals(2, attempts)
        assertEquals("recovered", events.filterIsInstance<LlmStreamEvent.Completed>().single().response.text)

        val errEngine = MockEngine {
            respond(
                content = "data: {\"error\":{\"message\":\"upstream overloaded\"}}\n\n",
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Text.EventStream.toString()),
            )
        }
        val errProvider = OpenAiCompatibleProvider(HttpClient(errEngine))
        var caught: Throwable? = null
        try {
            errProvider.stream(
                ResolvedModelConfig(profile, "sk-test"),
                LlmRequest(messages = listOf(LlmMessage.user("hi"))),
            ).toList()
        } catch (t: Throwable) {
            caught = t
        }
        assertTrue(caught is LlmException)
        assertTrue(caught!!.message.orEmpty().contains("upstream overloaded"))
    }

    @Test
    fun providersBlockExternalCleartextHttpAndSanitizeErrorBodiesAndReplaceDuplicateHeaders() = runTest {
        val cleartextProfile = ModelProfile(
            id = "p-clear",
            name = "Public HTTP",
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "http://api.openai.com/v1",
            modelId = "gpt-4o",
        )
        var networkCalled = false
        val openAi = OpenAiCompatibleProvider(
            HttpClient(
                MockEngine {
                    networkCalled = true
                    respond("{}", HttpStatusCode.OK)
                },
            ),
        )
        var blockedErr: Throwable? = null
        try {
            openAi.complete(ResolvedModelConfig(cleartextProfile, "sk-test"), LlmRequest(listOf(LlmMessage.user("hi"))))
        } catch (t: Throwable) {
            blockedErr = t
        }
        assertFalse(networkCalled)
        assertTrue(blockedErr is LlmException)
        assertTrue(blockedErr!!.message.orEmpty().contains("https://"))

        // Error bodies are sanitized and conflicting Authorization headers are not duplicated.
        var authHeaderValues: List<String> = emptyList()
        val headerAndSanitizeEngine = MockEngine { request ->
            authHeaderValues = request.headers.getAll(HttpHeaders.Authorization).orEmpty()
            respond(
                content = """{"error":{"message":"invalid api_key sk-proj-supersecret123456"}}""",
                status = HttpStatusCode.Unauthorized,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
            )
        }
        val provider = OpenAiCompatibleProvider(HttpClient(headerAndSanitizeEngine))
        val httpsProfile = cleartextProfile.copy(baseUrl = "https://api.openai.com/v1")
        var errMsg = ""
        try {
            provider.complete(
                ResolvedModelConfig(
                    profile = httpsProfile,
                    apiKey = "sk-default",
                    customHeaders = mapOf("authorization" to "Bearer custom-override"),
                ),
                LlmRequest(listOf(LlmMessage.user("hi"))),
            )
        } catch (e: LlmException) {
            errMsg = e.message.orEmpty()
        }
        assertEquals(listOf("Bearer custom-override"), authHeaderValues)
        assertFalse("Upstream API key must be redacted in exception", errMsg.contains("sk-proj-supersecret123456"))
    }

    @Test
    fun geminiSkipsThoughtPartsHandlesSafetyBlockedCandidatesAndStripsImagesWhenTextOnly() = runTest {
        val provider = GeminiNativeProvider(HttpClient(MockEngine { error("unused") }))
        val codec = ToolWireNameCodec(emptyList())

        val thoughtPayload = """
            {
              "candidates": [
                {
                  "content": {
                    "role": "model",
                    "parts": [
                      {"text": "internal chain of thought", "thought": true},
                      {"text": "Final answer"}
                    ]
                  },
                  "finishReason": "STOP"
                }
              ]
            }
        """.trimIndent()
        val parsed = provider.parseResponseChunk(thoughtPayload, codec, "gemini-2.5-flash")
        assertEquals("Final answer", parsed.text)

        val safetyBlocked = """{"candidates":[{"finishReason":"SAFETY"}]}"""
        val blockedParsed = provider.parseResponseChunk(safetyBlocked, codec, "gemini-2.5-flash")
        assertEquals("", blockedParsed.text)
        assertEquals("SAFETY", blockedParsed.finishReason)

        val textOnlyProfile = ModelProfile(
            id = "p-text",
            name = "TextOnly",
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://api.deepseek.com/v1",
            modelId = "deepseek-chat",
            supportsVision = false,
        )
        val openAiPayload = OpenAiCompatibleProvider(HttpClient(MockEngine { error("unused") }))
            .buildRequestPayload(
                textOnlyProfile,
                LlmRequest(
                    messages = listOf(
                        LlmMessage.user("inspect", listOf(ContentPart.Image("image/jpeg", "AAAA"))),
                    ),
                ),
                codec,
                stream = false,
            )
        val encodedContent = openAiPayload["messages"]!!.jsonArray[0].jsonObject["content"]!!
        assertTrue(encodedContent is kotlinx.serialization.json.JsonPrimitive)
        assertFalse(encodedContent.toString().contains("image_url"))
    }

    @Test
    fun anthropicMergesConsecutiveAssistantsAndSkipsEmptyAssistantTurns() = runTest {
        val provider = AnthropicNativeProvider(HttpClient(MockEngine { error("unused") }))
        val profile = ModelProfile(
            id = "a",
            name = "Claude",
            providerType = ProviderType.ANTHROPIC_NATIVE,
            baseUrl = "https://api.anthropic.com",
            modelId = "claude-sonnet-4",
        )
        val payload = provider.buildRequestPayload(
            profile = profile,
            request = LlmRequest(
                messages = listOf(
                    LlmMessage.user("hi"),
                    LlmMessage.assistant(""),
                    LlmMessage.assistant("part 1"),
                    LlmMessage.assistant("part 2"),
                    LlmMessage.user("next"),
                ),
            ),
            codec = ToolWireNameCodec(emptyList()),
            stream = false,
        )
        val msgs = payload["messages"]!!.jsonArray
        assertEquals(3, msgs.size)
        assertEquals("user", msgs[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("assistant", msgs[1].jsonObject["role"]!!.jsonPrimitive.content)
        val assistantBlocks = msgs[1].jsonObject["content"]!!.jsonArray
        assertEquals(2, assistantBlocks.size)
        assertEquals("part 1", assistantBlocks[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals("part 2", assistantBlocks[1].jsonObject["text"]!!.jsonPrimitive.content)
    }

    @Test
    fun llmRouterStreamDoesNotRetryAfterEmittingCompletedForToolOnlyResponse() = runTest {
        var attempts = 0
        val fakeProvider = object : LlmProvider {
            override val providerType: ProviderType = ProviderType.OPENAI_COMPATIBLE
            override suspend fun complete(config: ResolvedModelConfig, request: LlmRequest) =
                LlmResponse(text = "")

            override fun stream(config: ResolvedModelConfig, request: LlmRequest) = flow {
                attempts++
                emit(
                    LlmStreamEvent.Completed(
                        LlmResponse(
                            text = "",
                            toolCalls = listOf(ToolCall("c1", "mcp.demo.ping", buildJsonObject {})),
                        ),
                    ),
                )
            }

            override suspend fun testConnection(
                profile: ModelProfile,
                apiKey: String,
                customHeaders: Map<String, String>,
            ) = com.mobileagent.core.model.ConnectionTestResult(true, 1, "ok", profile.modelId)
        }
        val router = LlmRouter(providers = listOf(fakeProvider), delayFn = {})
        val profile = ModelProfile(
            id = "p",
            name = "OpenAI",
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://api.openai.com/v1",
            modelId = "gpt-4o",
        )
        var caughtIo = false
        try {
            router.stream(
                ModelRoutingConfig(ResolvedModelConfig(profile, "sk-test")),
                LlmRequest(listOf(LlmMessage.user("call tool"))),
            ).collect { event ->
                if (event is LlmStreamEvent.Completed) {
                    throw IOException("downstream failure after Completed")
                }
            }
        } catch (_: IOException) {
            caughtIo = true
        }
        assertTrue(caughtIo)
        assertEquals(1, attempts)
    }
}
