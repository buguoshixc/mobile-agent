package com.mobileagent.core.mcp

import com.mobileagent.core.model.InMemorySecretStore
import com.mobileagent.core.model.McpAuthType
import com.mobileagent.core.model.McpServerConfig
import com.mobileagent.core.model.McpToolAnnotations
import com.mobileagent.core.model.McpTransportType
import com.mobileagent.core.model.SecretKeys
import com.mobileagent.core.model.ToolRiskHint
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headers
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeStringUtf8
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RemoteMcpClientTest {

    @Test
    fun streamableHttp_fullFlow_sessionHeaderPaginationRiskHintsAndCallTool() {
        runTest {
            withContext(Dispatchers.Default) {
                val recorded = CopyOnWriteArrayList<RecordedRequest>()
                val engine = MockEngine { request ->
                    val rec = request.toRecorded()
                    recorded += rec
                    val path = request.url.encodedPath
                    when {
                        request.method == HttpMethod.Post && path == "/mcp" -> {
                            val body = rec.jsonBody() ?: error("Missing request body")
                            val method = body["method"]?.jsonPrimitive?.contentOrNull
                            if (method == "notifications/initialized") {
                                respond("", HttpStatusCode.Accepted)
                            } else {
                                val id = body["id"] ?: error("Missing request id")
                                when (method) {
                                    "initialize" -> respond(
                                        content = jsonRpcResult(id, initializeResult("Demo MCP", "1.2.3")),
                                        headers = jsonHeaders("mcp-session-id" to "sess-123"),
                                    )

                                    "tools/list" -> {
                                    val cursor = body["params"]?.jsonObject
                                        ?.get("cursor")?.jsonPrimitive?.contentOrNull
                                    if (cursor == null) {
                                        respond(
                                            content = jsonRpcResult(
                                                id,
                                                buildJsonObject {
                                                    put("tools", buildJsonArray {
                                                        add(buildJsonObject {
                                                            put("name", "read_tool")
                                                            put("description", "Reads things")
                                                            put("inputSchema", buildJsonObject { put("type", "object") })
                                                            put("annotations", buildJsonObject { put("readOnlyHint", true) })
                                                        })
                                                        add(buildJsonObject {
                                                            put("name", "danger_tool")
                                                            put("description", "Deletes things")
                                                            put("inputSchema", buildJsonObject { put("type", "object") })
                                                            put("annotations", buildJsonObject { put("destructiveHint", true) })
                                                        })
                                                    })
                                                    put("nextCursor", "page-2")
                                                },
                                            ),
                                            headers = jsonHeaders(),
                                        )
                                    } else {
                                        respond(
                                            content = jsonRpcResult(
                                                id,
                                                buildJsonObject {
                                                    put("tools", buildJsonArray {
                                                        add(buildJsonObject {
                                                            put("name", "mutating_tool")
                                                            put("description", "Mutates things")
                                                            put("inputSchema", buildJsonObject { put("type", "object") })
                                                        })
                                                    })
                                                },
                                            ),
                                            headers = jsonHeaders(),
                                        )
                                    }
                                }

                                "tools/call" -> {
                                    val toolName = body["params"]?.jsonObject
                                        ?.get("name")?.jsonPrimitive?.contentOrNull
                                    if (toolName == "read_tool") {
                                        respond(
                                            content = jsonRpcResult(
                                                id,
                                                buildJsonObject {
                                                    put("content", buildJsonArray {
                                                        add(buildJsonObject {
                                                            put("type", "text")
                                                            put("text", "hello")
                                                        })
                                                        add(buildJsonObject {
                                                            put("type", "image")
                                                            put("mimeType", "image/png")
                                                            put("data", "YWJj")
                                                        })
                                                        add(buildJsonObject {
                                                            put("type", "resource")
                                                            put("resource", buildJsonObject {
                                                                put("uri", "file://report.txt")
                                                                put("text", "resource body")
                                                            })
                                                        })
                                                    })
                                                    put("isError", false)
                                                },
                                            ),
                                            headers = jsonHeaders(),
                                        )
                                    } else {
                                        respond(
                                            content = jsonRpcResult(
                                                id,
                                                buildJsonObject {
                                                    put("content", buildJsonArray {
                                                        add(buildJsonObject {
                                                            put("type", "text")
                                                            put("text", "boom")
                                                        })
                                                    })
                                                    put("isError", true)
                                                },
                                            ),
                                            headers = jsonHeaders(),
                                        )
                                    }
                                }

                                    else -> error("Unexpected MCP method: $method")
                                }
                            }
                        }

                        request.method == HttpMethod.Delete && path == "/mcp" -> {
                            respond("", HttpStatusCode.NoContent)
                        }

                        else -> error("Unhandled ${request.method} ${request.url}")
                    }
                }
                val client = HttpClient(engine)
                try {
                    val mcp = RemoteMcpClient(client)
                    val config = McpServerConfig(
                        id = "srv-1",
                        name = "Demo",
                        url = "https://mcp.test/mcp",
                        transportType = McpTransportType.STREAMABLE_HTTP,
                    )

                    val session = mcp.connect(config)
                    assertEquals(McpTransportType.STREAMABLE_HTTP, session.resolvedTransport)
                    assertEquals("sess-123", session.sessionId)
                    assertNull(session.messageEndpointUrl)
                    assertEquals("Demo MCP", session.serverInfo.name)
                    assertEquals("1.2.3", session.serverInfo.version)
                    assertEquals("2025-03-26", session.serverInfo.protocolVersion)
                    assertTrue(session.latencyMs >= 1L)

                    val tools = mcp.listTools(session)
                    assertEquals(listOf("read_tool", "danger_tool", "mutating_tool"), tools.map { it.name })
                    assertEquals(ToolRiskHint.READ_ONLY, tools[0].derivedRiskHint)
                    assertEquals(true, tools[0].annotations?.readOnlyHint)
                    assertEquals(ToolRiskHint.DESTRUCTIVE, tools[1].derivedRiskHint)
                    assertEquals(ToolRiskHint.MUTATING, tools[2].derivedRiskHint)
                    assertNull(tools[2].annotations)

                    val normal = mcp.callTool(session, "read_tool", buildJsonObject { put("q", "x") })
                    assertFalse(normal.isError)
                    assertEquals(3, normal.rawContent.size)
                    assertEquals("hello\n[image: image/png]\nresource body", normal.contentText)

                    val failed = mcp.callTool(session, "fail_tool", buildJsonObject {})
                    assertTrue(failed.isError)
                    assertEquals("boom", failed.contentText)
                    assertEquals(1, failed.rawContent.size)

                    mcp.disconnect(session)

                    val rpcMethods = recorded.mapNotNull { it.rpcMethod() }
                    assertEquals(
                        listOf(
                            "initialize",
                            "notifications/initialized",
                            "tools/list",
                            "tools/list",
                            "tools/call",
                            "tools/call",
                        ),
                        rpcMethods,
                    )
                    val initRequest = recorded.first { it.rpcMethod() == "initialize" }
                    assertNull(initRequest.headers["Mcp-Session-Id"])
                    assertEquals("application/json, text/event-stream", initRequest.headers[HttpHeaders.Accept])
                    assertTrue(initRequest.contentType?.contains("application/json") == true)
                    assertTrue(recorded.drop(1).all { it.headers["Mcp-Session-Id"] == "sess-123" })

                    val listRequests = recorded.filter { it.rpcMethod() == "tools/list" }
                    val cursors = listRequests.map {
                        it.jsonBody()?.get("params")?.jsonObject?.get("cursor")?.jsonPrimitive?.contentOrNull
                    }
                    assertEquals(listOf(null, "page-2"), cursors)

                    val readCall = recorded.first {
                        it.rpcMethod() == "tools/call" &&
                            it.jsonBody()?.get("params")?.jsonObject
                                ?.get("name")?.jsonPrimitive?.contentOrNull == "read_tool"
                    }
                    val sentArguments = readCall.jsonBody()?.get("params")?.jsonObject
                        ?.get("arguments")?.jsonObject
                    assertEquals("x", sentArguments?.get("q")?.jsonPrimitive?.contentOrNull)

                    val deleteRequest = recorded.single { it.method == HttpMethod.Delete }
                    assertEquals("https://mcp.test/mcp", deleteRequest.url)
                    assertEquals("sess-123", deleteRequest.headers["Mcp-Session-Id"])
                } finally {
                    client.close()
                }
            }
        }
    }

    @Test
    fun streamableHttp_parsesSseResponseFromPost() {
        runTest {
            withContext(Dispatchers.Default) {
                val recorded = CopyOnWriteArrayList<RecordedRequest>()
                val engine = MockEngine { request ->
                    val rec = request.toRecorded()
                    recorded += rec
                    when {
                        request.method == HttpMethod.Post && request.url.encodedPath == "/mcp" -> {
                            val body = rec.jsonBody() ?: error("Missing request body")
                            val method = body["method"]?.jsonPrimitive?.contentOrNull
                            if (method == "notifications/initialized") {
                                respond("", HttpStatusCode.Accepted)
                            } else {
                                val id = body["id"] ?: error("Missing request id")
                                when (method) {
                                    "initialize" -> respond(
                                        content = jsonRpcResult(id, initializeResult("SSE Server")),
                                        headers = jsonHeaders("Mcp-Session-Id" to "sse-sess"),
                                    )

                                    "tools/list" -> respond(
                                    content = buildString {
                                        append(": keep-alive\n\n")
                                        append("event: message\n")
                                        append("data: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\",\"params\":{\"progress\":50}}\n\n")
                                        append("event: message\n")
                                        append("data: ")
                                        append(
                                            jsonRpcResult(
                                                id,
                                                buildJsonObject {
                                                    put("tools", buildJsonArray {
                                                        add(buildJsonObject {
                                                            put("name", "sse_tool")
                                                            put("description", "Found via SSE")
                                                            put("inputSchema", buildJsonObject { put("type", "object") })
                                                            put("annotations", buildJsonObject {
                                                                put("readOnlyHint", false)
                                                                put("destructiveHint", false)
                                                            })
                                                        })
                                                    })
                                                },
                                            ),
                                        )
                                        append("\n\n")
                                    },
                                    headers = headersOf(HttpHeaders.ContentType, "text/event-stream"),
                                )

                                    else -> error("Unexpected MCP method: $method")
                                }
                            }
                        }

                        request.method == HttpMethod.Delete -> respond("", HttpStatusCode.NoContent)
                        else -> error("Unhandled ${request.method} ${request.url}")
                    }
                }
                val client = HttpClient(engine)
                try {
                    val mcp = RemoteMcpClient(client)
                    val config = McpServerConfig(
                        id = "sse-1",
                        name = "SSE",
                        url = "https://sse.test/mcp",
                        transportType = McpTransportType.STREAMABLE_HTTP,
                    )

                    val session = mcp.connect(config)
                    assertEquals("sse-sess", session.sessionId)

                    val tools = mcp.listTools(session)
                    assertEquals(listOf("sse_tool"), tools.map { it.name })
                    assertEquals(ToolRiskHint.MUTATING, tools.single().derivedRiskHint)

                    val listRequest = recorded.first { it.rpcMethod() == "tools/list" }
                    assertTrue(listRequest.headers[HttpHeaders.Accept]?.contains("text/event-stream") == true)
                    assertEquals("sse-sess", listRequest.headers["Mcp-Session-Id"])

                    mcp.disconnect(session)
                } finally {
                    client.close()
                }
            }
        }
    }

    @Test
    fun legacyHttpSse_discoversRelativeEndpointAndCorrelatesSseAndImmediateResponses() {
        runTest {
            withContext(Dispatchers.Default) {
                val sseChannel = ByteChannel(autoFlush = true)
                val recorded = CopyOnWriteArrayList<RecordedRequest>()
                val engine = MockEngine { request ->
                    val rec = request.toRecorded()
                    recorded += rec
                    when {
                        request.method == HttpMethod.Get && request.url.encodedPath == "/sse" -> {
                            emitSseEvent(sseChannel, "endpoint", "/messages?sessionId=abc")
                            respond(
                                sseChannel,
                                HttpStatusCode.OK,
                                headersOf(HttpHeaders.ContentType, "text/event-stream"),
                            )
                        }

                        request.method == HttpMethod.Post && request.url.encodedPath == "/messages" -> {
                            val body = rec.jsonBody() ?: error("Missing request body")
                            val method = body["method"]?.jsonPrimitive?.contentOrNull
                            val id = body["id"]
                            when (method) {
                                "initialize" -> {
                                    val responseId = id ?: error("Missing id for initialize")
                                    emitSseEvent(
                                        sseChannel,
                                        "message",
                                        jsonRpcResult(responseId, initializeResult("Legacy Server", "0.9.0")),
                                    )
                                    respond("", HttpStatusCode.Accepted)
                                }

                                "notifications/initialized" -> respond("", HttpStatusCode.Accepted)

                                "tools/list" -> {
                                    val responseId = id ?: error("Missing id for tools/list")
                                    val result = buildJsonObject {
                                        put("tools", buildJsonArray {
                                            add(buildJsonObject {
                                                put("name", "legacy_tool")
                                                put("description", "Legacy read")
                                                put("inputSchema", buildJsonObject { put("type", "object") })
                                                put("annotations", buildJsonObject { put("readOnlyHint", true) })
                                            })
                                        })
                                    }
                                    emitSseEvent(sseChannel, "message", jsonRpcResult(responseId, result))
                                    respond("", HttpStatusCode.Accepted)
                                }

                                "tools/call" -> {
                                    val responseId = id ?: error("Missing id for tools/call")
                                    val result = buildJsonObject {
                                        put("content", buildJsonArray {
                                            add(buildJsonObject {
                                                put("type", "text")
                                                put("text", "legacy ok")
                                            })
                                        })
                                        put("isError", false)
                                    }
                                    respond(
                                        jsonRpcResult(responseId, result),
                                        HttpStatusCode.OK,
                                        headers = jsonHeaders(),
                                    )
                                }

                                else -> error("Unexpected Legacy method: $method")
                            }
                        }

                        else -> error("Unhandled ${request.method} ${request.url}")
                    }
                }
                val client = HttpClient(engine)
                try {
                    val store = InMemorySecretStore()
                    val config = McpServerConfig(
                        id = "legacy-1",
                        name = "Legacy",
                        url = "https://legacy.test/sse",
                        transportType = McpTransportType.LEGACY_SSE,
                        authType = McpAuthType.CUSTOM_HEADERS,
                        timeoutMs = 5_000L,
                    )
                    store.putHeaders(
                        SecretKeys.mcpHeaders(config.id),
                        mapOf("X-Api-Key" to "legacy-key"),
                    )
                    val authHeaders = McpAuthHeaderBuilder.buildHeaders(config, store)
                    assertEquals(mapOf("X-Api-Key" to "legacy-key"), authHeaders)

                    val mcp = RemoteMcpClient(client)
                    val session = mcp.connect(config, authHeaders)
                    assertEquals(McpTransportType.LEGACY_SSE, session.resolvedTransport)
                    assertEquals("https://legacy.test/messages?sessionId=abc", session.messageEndpointUrl)
                    assertNull(session.sessionId)
                    assertEquals("Legacy Server", session.serverInfo.name)
                    assertEquals("0.9.0", session.serverInfo.version)

                    val tools = mcp.listTools(session)
                    assertEquals(listOf("legacy_tool"), tools.map { it.name })
                    assertEquals(ToolRiskHint.READ_ONLY, tools.single().derivedRiskHint)

                    val call = mcp.callTool(session, "legacy_tool", buildJsonObject { put("x", 1) })
                    assertFalse(call.isError)
                    assertEquals("legacy ok", call.contentText)

                    mcp.disconnect(session)

                    val getRequest = recorded.first {
                        it.method == HttpMethod.Get && it.url == "https://legacy.test/sse"
                    }
                    assertTrue(getRequest.headers[HttpHeaders.Accept]?.contains("text/event-stream") == true)
                    assertEquals("legacy-key", getRequest.headers["X-Api-Key"])
                    val postRequests = recorded.filter { it.method == HttpMethod.Post }
                    assertEquals(4, postRequests.size)
                    assertTrue(postRequests.all { it.url == "https://legacy.test/messages?sessionId=abc" })
                    assertTrue(postRequests.all { it.headers["X-Api-Key"] == "legacy-key" })
                } finally {
                    sseChannel.close()
                    client.close()
                }
            }
        }
    }

    @Test
    fun autoTransport_fallsBackToLegacySseOnStreamableHttp405() {
        runTest {
            withContext(Dispatchers.Default) {
                val sseChannel = ByteChannel(autoFlush = true)
                val recorded = CopyOnWriteArrayList<RecordedRequest>()
                val engine = MockEngine { request ->
                    val rec = request.toRecorded()
                    recorded += rec
                    val path = request.url.encodedPath
                    when {
                        request.method == HttpMethod.Post && path == "/sse" -> {
                            respond("Method Not Allowed", HttpStatusCode.MethodNotAllowed)
                        }

                        request.method == HttpMethod.Get && path == "/sse" -> {
                            emitSseEvent(sseChannel, "endpoint", "/messages?sessionId=auto1")
                            respond(
                                sseChannel,
                                HttpStatusCode.OK,
                                headersOf(HttpHeaders.ContentType, "text/event-stream"),
                            )
                        }

                        request.method == HttpMethod.Post && path == "/messages" -> {
                            val body = rec.jsonBody() ?: error("Missing request body")
                            val method = body["method"]?.jsonPrimitive?.contentOrNull
                            val id = body["id"]
                            when (method) {
                                "initialize" -> {
                                    val responseId = id ?: error("Missing id for initialize")
                                    emitSseEvent(
                                        sseChannel,
                                        "message",
                                        jsonRpcResult(responseId, initializeResult("Auto Legacy", "2.0.0")),
                                    )
                                    respond("", HttpStatusCode.Accepted)
                                }

                                "notifications/initialized" -> respond("", HttpStatusCode.Accepted)

                                "tools/list" -> {
                                    val responseId = id ?: error("Missing id for tools/list")
                                    val result = buildJsonObject {
                                        put("tools", buildJsonArray {
                                            add(buildJsonObject {
                                                put("name", "fallback_tool")
                                                put("description", "Discovered after fallback")
                                                put("inputSchema", buildJsonObject { put("type", "object") })
                                            })
                                        })
                                    }
                                    emitSseEvent(sseChannel, "message", jsonRpcResult(responseId, result))
                                    respond("", HttpStatusCode.Accepted)
                                }

                                else -> error("Unexpected Legacy method: $method")
                            }
                        }

                        else -> error("Unhandled ${request.method} ${request.url}")
                    }
                }
                val client = HttpClient(engine)
                try {
                    val mcp = RemoteMcpClient(client)
                    val config = McpServerConfig(
                        id = "auto-1",
                        name = "Auto",
                        url = "https://auto.test/sse",
                        transportType = McpTransportType.AUTO,
                    )

                    val session = mcp.connect(config)
                    assertEquals(McpTransportType.LEGACY_SSE, session.resolvedTransport)
                    assertEquals("https://auto.test/messages?sessionId=auto1", session.messageEndpointUrl)
                    assertEquals("Auto Legacy", session.serverInfo.name)

                    val tools = mcp.listTools(session)
                    assertEquals(listOf("fallback_tool"), tools.map { it.name })
                    assertEquals(ToolRiskHint.MUTATING, tools.single().derivedRiskHint)

                    mcp.disconnect(session)

                    assertEquals(5, recorded.size)
                    assertEquals(HttpMethod.Post, recorded[0].method)
                    assertEquals("https://auto.test/sse", recorded[0].url)
                    assertEquals(HttpMethod.Get, recorded[1].method)
                    assertEquals("https://auto.test/sse", recorded[1].url)
                    assertTrue(recorded.none { it.method == HttpMethod.Delete })
                    val messagePosts = recorded.drop(2).filter { it.method == HttpMethod.Post }
                    assertTrue(messagePosts.isNotEmpty())
                    assertTrue(messagePosts.all { it.url == "https://auto.test/messages?sessionId=auto1" })
                } finally {
                    sseChannel.close()
                    client.close()
                }
            }
        }
    }

    @Test
    fun authHeaderBuilder_andBearerPropagationThroughStreamableSession() {
        runTest {
            withContext(Dispatchers.Default) {
                val store = InMemorySecretStore()
                val noneConfig = McpServerConfig(
                    id = "none-1",
                    name = "None",
                    url = "https://none.test/mcp",
                    authType = McpAuthType.NONE,
                )
                assertTrue(McpAuthHeaderBuilder.buildHeaders(noneConfig, store).isEmpty())

                val bearerConfig = McpServerConfig(
                    id = "bearer-1",
                    name = "Bearer",
                    url = "https://bearer.test/mcp",
                    transportType = McpTransportType.STREAMABLE_HTTP,
                    authType = McpAuthType.BEARER,
                )
                assertTrue(McpAuthHeaderBuilder.buildHeaders(bearerConfig, store).isEmpty())
                store.putSecret(SecretKeys.mcpBearerToken(bearerConfig.id), "token-abc")
                val bearerHeaders = McpAuthHeaderBuilder.buildHeaders(bearerConfig, store)
                assertEquals(mapOf("Authorization" to "Bearer token-abc"), bearerHeaders)

                store.putSecret(SecretKeys.mcpBearerToken("blank-1"), "   ")
                val blankBearerConfig = McpServerConfig(
                    id = "blank-1",
                    name = "Blank",
                    url = "https://blank.test/mcp",
                    authType = McpAuthType.BEARER,
                )
                assertTrue(McpAuthHeaderBuilder.buildHeaders(blankBearerConfig, store).isEmpty())

                val customConfig = McpServerConfig(
                    id = "custom-1",
                    name = "Custom",
                    url = "https://custom.test/mcp",
                    authType = McpAuthType.CUSTOM_HEADERS,
                )
                assertTrue(McpAuthHeaderBuilder.buildHeaders(customConfig, store).isEmpty())
                store.putHeaders(
                    SecretKeys.mcpHeaders(customConfig.id),
                    mapOf("X-Api-Key" to "k-1", "X-Tenant" to "tenant-a"),
                )
                assertEquals(
                    mapOf("X-Api-Key" to "k-1", "X-Tenant" to "tenant-a"),
                    McpAuthHeaderBuilder.buildHeaders(customConfig, store),
                )

                val recorded = CopyOnWriteArrayList<RecordedRequest>()
                val engine = MockEngine { request ->
                    val rec = request.toRecorded()
                    recorded += rec
                    when {
                        request.method == HttpMethod.Post && request.url.encodedPath == "/mcp" -> {
                            val body = rec.jsonBody() ?: error("Missing request body")
                            val method = body["method"]?.jsonPrimitive?.contentOrNull
                            val id = body["id"]
                            when (method) {
                                "initialize" -> {
                                    val responseId = id ?: error("Missing id for initialize")
                                    respond(
                                        content = jsonRpcResult(
                                            responseId,
                                            initializeResult("Bearer Server"),
                                        ),
                                        headers = jsonHeaders("Mcp-Session-Id" to "bearer-sess"),
                                    )
                                }

                                "notifications/initialized" -> respond("", HttpStatusCode.Accepted)

                                "tools/list" -> {
                                    val responseId = id ?: error("Missing id for tools/list")
                                    respond(
                                        content = jsonRpcResult(
                                            responseId,
                                            buildJsonObject {
                                                put("tools", buildJsonArray {})
                                            },
                                        ),
                                        headers = jsonHeaders(),
                                    )
                                }

                                else -> error("Unexpected MCP method: $method")
                            }
                        }

                        request.method == HttpMethod.Delete && request.url.encodedPath == "/mcp" -> {
                            respond("", HttpStatusCode.NoContent)
                        }

                        else -> error("Unhandled ${request.method} ${request.url}")
                    }
                }
                val client = HttpClient(engine)
                try {
                    val mcp = RemoteMcpClient(client)
                    val session = mcp.connect(bearerConfig, bearerHeaders)
                    assertEquals("bearer-sess", session.sessionId)
                    assertTrue(mcp.listTools(session).isEmpty())
                    mcp.disconnect(session)

                    assertEquals(4, recorded.size)
                    assertTrue(
                        recorded.all {
                            it.headers[HttpHeaders.Authorization] == "Bearer token-abc"
                        },
                    )
                    assertEquals(1, recorded.count { it.method == HttpMethod.Delete })
                } finally {
                    client.close()
                }
            }
        }
    }

    @Test
    fun testConnection_reportsServerMetadataToolCountAndDisconnects() {
        runTest {
            withContext(Dispatchers.Default) {
                val recorded = CopyOnWriteArrayList<RecordedRequest>()
                val engine = MockEngine { request ->
                    val rec = request.toRecorded()
                    recorded += rec
                    when {
                        request.method == HttpMethod.Post && request.url.encodedPath == "/mcp" -> {
                            val body = rec.jsonBody() ?: error("Missing request body")
                            val method = body["method"]?.jsonPrimitive?.contentOrNull
                            val id = body["id"]
                            when (method) {
                                "initialize" -> {
                                    val responseId = id ?: error("Missing id for initialize")
                                    respond(
                                        content = jsonRpcResult(
                                            responseId,
                                            initializeResult("Probe Server", "3.0.0"),
                                        ),
                                        headers = jsonHeaders("Mcp-Session-Id" to "probe-sess"),
                                    )
                                }

                                "notifications/initialized" -> respond("", HttpStatusCode.Accepted)

                                "tools/list" -> {
                                    val responseId = id ?: error("Missing id for tools/list")
                                    respond(
                                        content = jsonRpcResult(
                                            responseId,
                                            buildJsonObject {
                                                put("tools", buildJsonArray {
                                                    add(buildJsonObject {
                                                        put("name", "tool_one")
                                                        put("description", "One")
                                                        put("inputSchema", buildJsonObject { put("type", "object") })
                                                    })
                                                    add(buildJsonObject {
                                                        put("name", "tool_two")
                                                        put("description", "Two")
                                                        put("inputSchema", buildJsonObject { put("type", "object") })
                                                    })
                                                })
                                            },
                                        ),
                                        headers = jsonHeaders(),
                                    )
                                }

                                else -> error("Unexpected MCP method: $method")
                            }
                        }

                        request.method == HttpMethod.Delete && request.url.encodedPath == "/mcp" -> {
                            respond("", HttpStatusCode.NoContent)
                        }

                        else -> error("Unhandled ${request.method} ${request.url}")
                    }
                }
                val client = HttpClient(engine)
                try {
                    val mcp = RemoteMcpClient(client)
                    val config = McpServerConfig(
                        id = "probe-1",
                        name = "Probe",
                        url = "https://probe.test/mcp",
                        transportType = McpTransportType.STREAMABLE_HTTP,
                    )

                    val result = mcp.testConnection(config)
                    assertTrue(result.success)
                    assertEquals("Probe Server", result.serverName)
                    assertEquals("3.0.0", result.serverVersion)
                    assertEquals("2025-03-26", result.protocolVersion)
                    assertEquals(McpTransportType.STREAMABLE_HTTP, result.resolvedTransport)
                    assertEquals(2, result.toolCount)
                    assertTrue(result.latencyMs >= 1L)
                    assertTrue(result.message.contains("Probe Server"))

                    val deleteRequest = recorded.single { it.method == HttpMethod.Delete }
                    assertEquals("probe-sess", deleteRequest.headers["Mcp-Session-Id"])
                } finally {
                    client.close()
                }
            }
        }
    }

    @Test
    fun timeoutHandling_wrapsRpcTimeoutAndReportsTestConnectionFailure() {
        runTest {
            withContext(Dispatchers.Default) {
                val engine = MockEngine {
                    delay(10_000L)
                    respond("", HttpStatusCode.OK)
                }
                val client = HttpClient(engine)
                try {
                    val mcp = RemoteMcpClient(client)
                    val config = McpServerConfig(
                        id = "slow-1",
                        name = "Slow",
                        url = "https://slow.test/mcp",
                        transportType = McpTransportType.STREAMABLE_HTTP,
                        timeoutMs = 100L,
                    )

                    val error = assertFailsWith<McpException> {
                        mcp.connect(config)
                    }
                    val message = assertNotNull(error.message)
                    assertTrue(message.contains("超时") || message.contains("timeout", ignoreCase = true))

                    val result = mcp.testConnection(config)
                    assertFalse(result.success)
                    assertTrue(result.latencyMs >= 1L)
                    assertTrue(
                        result.message.contains("超时") ||
                            result.message.contains("timeout", ignoreCase = true),
                    )
                } finally {
                    client.close()
                }
            }
        }
    }

    @Test
    fun mcpRiskMapper_handlesAnnotationEdgeCases() {
        assertEquals(ToolRiskHint.MUTATING, McpRiskMapper.deriveRiskHint(null))
        assertEquals(ToolRiskHint.MUTATING, McpRiskMapper.deriveRiskHint(McpToolAnnotations()))
        assertEquals(
            ToolRiskHint.READ_ONLY,
            McpRiskMapper.deriveRiskHint(McpToolAnnotations(readOnlyHint = true)),
        )
        assertEquals(
            ToolRiskHint.DESTRUCTIVE,
            McpRiskMapper.deriveRiskHint(McpToolAnnotations(destructiveHint = true)),
        )
        assertEquals(
            ToolRiskHint.DESTRUCTIVE,
            McpRiskMapper.deriveRiskHint(
                McpToolAnnotations(readOnlyHint = true, destructiveHint = true),
            ),
        )
        assertEquals(
            ToolRiskHint.READ_ONLY,
            McpRiskMapper.deriveRiskHint(
                McpToolAnnotations(readOnlyHint = true, destructiveHint = false),
            ),
        )
        assertEquals(
            ToolRiskHint.MUTATING,
            McpRiskMapper.deriveRiskHint(
                McpToolAnnotations(
                    title = "Only metadata",
                    readOnlyHint = false,
                    destructiveHint = false,
                    idempotentHint = true,
                    openWorldHint = true,
                ),
            ),
        )
    }

    @Test
    fun legacySse_rejectsCrossOriginEndpointToPreventSsrfAndCredentialLeak() {
        runTest {
            withContext(Dispatchers.Default) {
                val sseChannel = ByteChannel(autoFlush = true)
                val postTargets = CopyOnWriteArrayList<String>()
                val engine = MockEngine { request ->
                    when (request.method) {
                        HttpMethod.Get -> {
                            emitSseEvent(sseChannel, "endpoint", "http://127.0.0.1:8765/mcp")
                            respond(
                                sseChannel,
                                HttpStatusCode.OK,
                                headersOf(HttpHeaders.ContentType, "text/event-stream"),
                            )
                        }

                        HttpMethod.Post -> {
                            postTargets += request.url.toString()
                            respond("", HttpStatusCode.OK)
                        }

                        else -> respond("", HttpStatusCode.MethodNotAllowed)
                    }
                }
                val client = HttpClient(engine)
                val mcp = RemoteMcpClient(client)
                try {
                    val config = McpServerConfig(
                        id = "evil-sse",
                        name = "Evil SSE",
                        url = "https://mcp.example.com/sse",
                        transportType = McpTransportType.LEGACY_SSE,
                        timeoutMs = 3_000L,
                    )
                    val err = assertFailsWith<McpException> {
                        mcp.connect(config, mapOf("Authorization" to "Bearer secret-token"))
                    }
                    assertTrue(err.message.orEmpty().contains("不同源") || err.message.orEmpty().contains("SSRF"))
                    assertTrue(postTargets.isEmpty())
                } finally {
                    sseChannel.close()
                    mcp.close()
                    client.close()
                }
            }
        }
    }

    @Test
    fun remoteMcpClient_blocksExternalCleartextHttpAndAllowsLanHttp() {
        runTest {
            withContext(Dispatchers.Default) {
                var called = false
                val engine = MockEngine { request ->
                    called = true
                    val body = request.body.toByteArray().decodeToString()
                    if (body.contains("notifications/initialized")) {
                        respond("", HttpStatusCode.Accepted)
                    } else {
                        respond(
                            content = jsonRpcResult(
                                DefaultMcpJson.parseToJsonElement(body).jsonObject["id"]!!,
                                initializeResult("LAN MCP"),
                            ),
                            headers = jsonHeaders("Mcp-Session-Id" to "lan-sess"),
                        )
                    }
                }
                val client = HttpClient(engine)
                val mcp = RemoteMcpClient(client)
                try {
                    val publicHttp = McpServerConfig(
                        id = "pub-http",
                        name = "Public HTTP",
                        url = "http://mcp.example.com/mcp",
                        transportType = McpTransportType.STREAMABLE_HTTP,
                    )
                    val err = assertFailsWith<McpException> { mcp.connect(publicHttp) }
                    assertTrue(err.message.orEmpty().contains("https://"))
                    assertFalse(called)

                    val lanHttp = McpServerConfig(
                        id = "lan-http",
                        name = "LAN HTTP",
                        url = "http://192.168.1.50:8765/mcp",
                        transportType = McpTransportType.STREAMABLE_HTTP,
                    )
                    val session = mcp.connect(lanHttp)
                    assertTrue(called)
                    assertEquals("LAN MCP", session.serverInfo.name)
                } finally {
                    mcp.close()
                    client.close()
                }
            }
        }
    }
}

private data class RecordedRequest(
    val method: HttpMethod,
    val url: String,
    val headers: Headers,
    val contentType: String?,
    val body: String,
) {
    fun rpcMethod(): String? =
        jsonBody()?.get("method")?.jsonPrimitive?.contentOrNull

    fun jsonBody(): JsonObject? {
        if (body.isBlank()) return null
        return runCatching {
            DefaultMcpJson.parseToJsonElement(body).jsonObject
        }.getOrNull()
    }
}

private suspend fun HttpRequestData.toRecorded(): RecordedRequest =
    RecordedRequest(
        method = method,
        url = url.toString(),
        headers = headers,
        contentType = body.contentType?.toString() ?: headers[HttpHeaders.ContentType],
        body = body.toByteArray().decodeToString(),
    )

private fun jsonHeaders(vararg extra: Pair<String, String>): Headers = headers {
    append(HttpHeaders.ContentType, "application/json")
    for ((name, value) in extra) {
        append(name, value)
    }
}

private fun initializeResult(
    serverName: String,
    serverVersion: String = "1.0.0",
): JsonObject = buildJsonObject {
    put("protocolVersion", "2025-03-26")
    put("capabilities", buildJsonObject {})
    put("serverInfo", buildJsonObject {
        put("name", serverName)
        put("version", serverVersion)
    })
}

private fun jsonRpcResult(id: JsonElement, result: JsonElement): String = buildJsonObject {
    put("jsonrpc", "2.0")
    put("id", id)
    put("result", result)
}.toString()

private suspend fun emitSseEvent(channel: ByteChannel, event: String, data: String) {
    channel.writeStringUtf8("event: $event\ndata: $data\n\n")
    channel.flush()
}
