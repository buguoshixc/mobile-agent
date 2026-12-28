package com.mobileagent.core.mcp.server

import com.mobileagent.core.model.ToolDefinition
import com.mobileagent.core.model.ToolRiskHint
import com.mobileagent.core.model.ToolSource
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.delete
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneMcpServerTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun fakeToolHandler(): PhoneMcpToolHandler = object : PhoneMcpToolHandler {
        override fun listTools(): List<ToolDefinition> = listOf(
            ToolDefinition(
                name = "device.get_screen",
                description = "获取屏幕 UI 树和可选 SoM 截图",
                inputSchema = buildJsonObject {
                    put("type", "object")
                    put(
                        "properties",
                        buildJsonObject {
                            put(
                                "include_visual",
                                buildJsonObject {
                                    put("type", "boolean")
                                },
                            )
                        },
                    )
                },
                riskHint = ToolRiskHint.READ_ONLY,
                source = ToolSource.DEVICE,
            ),
            ToolDefinition(
                name = "device.click_node",
                description = "点击节点",
                inputSchema = buildJsonObject {
                    put("type", "object")
                    put(
                        "properties",
                        buildJsonObject {
                            put("node_id", buildJsonObject { put("type", "integer") })
                        },
                    )
                },
                riskHint = ToolRiskHint.DESTRUCTIVE,
                source = ToolSource.DEVICE,
            ),
        )

        override suspend fun callTool(
            name: String,
            arguments: JsonObject,
            sessionId: String?,
        ): PhoneMcpToolCallResult {
            return if (name == "device.get_screen") {
                PhoneMcpToolCallResult(
                    textContent = """{"foregroundPackage":"com.demo.app","nodeCount":2}""",
                    isError = false,
                    images = listOf(PhoneMcpImageContent(base64Data = "AQIDBA==", mimeType = "image/jpeg")),
                )
            } else {
                PhoneMcpToolCallResult(
                    textContent = """{"clicked":true,"args":$arguments}""",
                    isError = false,
                )
            }
        }
    }

    @Test
    fun bearerAuthRejectsInvalidAndAcceptsValidToken() {
        val token = PhoneMcpBearerAuth.generateSecureToken()
        assertTrue(token.length >= 32)
        assertTrue(PhoneMcpBearerAuth.verifyAuthorizationHeader("Bearer $token", token))
        assertTrue(PhoneMcpBearerAuth.verifyAuthorizationHeader("bearer $token", token))
        assertFalse(PhoneMcpBearerAuth.verifyAuthorizationHeader(null, token))
        assertFalse(PhoneMcpBearerAuth.verifyAuthorizationHeader("Basic $token", token))
        assertFalse(PhoneMcpBearerAuth.verifyAuthorizationHeader("Bearer wrong", token))
        assertFalse(PhoneMcpBearerAuth.verifyAuthorizationHeader("Bearer $token", ""))
    }

    @Test
    fun jsonRpcHandlerRoutesLifecycleToolsListToolsCallAndErrors() = runTest {
        val handler = PhoneMcpJsonRpcHandler(fakeToolHandler())

        // 1. initialize
        val initRes = handler.handlePost(
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26"}}""",
            null,
        )
        assertEquals(200, initRes.statusCode)
        assertNotNull(initRes.sessionId)
        val initObj = json.parseToJsonElement(initRes.bodyJson!!).jsonObject
        assertEquals("mobile-agent-phone", initObj["result"]!!.jsonObject["serverInfo"]!!.jsonObject["name"]!!.jsonPrimitive.content)

        // 2. notifications/initialized -> 202 Accepted
        val notifyRes = handler.handlePost(
            """{"jsonrpc":"2.0","method":"notifications/initialized"}""",
            initRes.sessionId,
        )
        assertEquals(202, notifyRes.statusCode)

        // 3. tools/list exposes schemas & annotations
        val listRes = handler.handlePost(
            """{"jsonrpc":"2.0","id":2,"method":"tools/list"}""",
            initRes.sessionId,
        )
        val toolsArr = json.parseToJsonElement(listRes.bodyJson!!).jsonObject["result"]!!.jsonObject["tools"]!!.jsonArray
        assertEquals(2, toolsArr.size)
        val getScreenTool = toolsArr.first { it.jsonObject["name"]!!.jsonPrimitive.content == "device.get_screen" }.jsonObject
        assertEquals(true, getScreenTool["annotations"]!!.jsonObject["readOnlyHint"]!!.jsonPrimitive.booleanOrNull)
        val clickTool = toolsArr.first { it.jsonObject["name"]!!.jsonPrimitive.content == "device.click_node" }.jsonObject
        assertEquals(true, clickTool["annotations"]!!.jsonObject["destructiveHint"]!!.jsonPrimitive.booleanOrNull)

        // 4. tools/call returns text + SoM image content blocks
        val callRes = handler.handlePost(
            """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"device.get_screen","arguments":{"include_visual":true}}}""",
            initRes.sessionId,
        )
        val contentArr = json.parseToJsonElement(callRes.bodyJson!!).jsonObject["result"]!!.jsonObject["content"]!!.jsonArray
        assertEquals(2, contentArr.size)
        assertEquals("text", contentArr[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("image", contentArr[1].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("AQIDBA==", contentArr[1].jsonObject["data"]!!.jsonPrimitive.content)

        // 5. Unknown method -> -32601
        val badMethod = handler.handlePost("""{"jsonrpc":"2.0","id":4,"method":"unknown/op"}""", initRes.sessionId)
        val badErrCode = json.parseToJsonElement(badMethod.bodyJson!!).jsonObject["error"]!!.jsonObject["code"]!!.jsonPrimitive.content.toInt()
        assertEquals(PhoneMcpJsonRpcHandler.METHOD_NOT_FOUND, badErrCode)

        // 6. Malformed JSON -> 400 + -32700
        val badJson = handler.handlePost("{not-json", initRes.sessionId)
        assertEquals(400, badJson.statusCode)
        val parseErrCode = json.parseToJsonElement(badJson.bodyJson!!).jsonObject["error"]!!.jsonObject["code"]!!.jsonPrimitive.content.toInt()
        assertEquals(PhoneMcpJsonRpcHandler.PARSE_ERROR, parseErrCode)
    }

    @Test
    fun embeddedKtorServerEnforcesBearerAuthAndServesStreamableHttp() = runTest {
        val secretToken = PhoneMcpBearerAuth.generateSecureToken()
        val rpcHandler = PhoneMcpJsonRpcHandler(fakeToolHandler())
        val server = KtorPhoneMcpServer(
            rpcHandler = rpcHandler,
            tokenProvider = { secretToken },
            host = "127.0.0.1",
            port = 0,
        )
        val client = HttpClient(OkHttp)
        try {
            val port = server.start()
            assertTrue(port > 0)
            val endpoint = "http://127.0.0.1:$port/mcp"

            // Missing Bearer token -> 401
            val unauth = client.post(endpoint) {
                contentType(ContentType.Application.Json)
                setBody("""{"jsonrpc":"2.0","id":1,"method":"ping"}""")
            }
            assertEquals(HttpStatusCode.Unauthorized, unauth.status)

            // Wrong Bearer token -> 401
            val wrongAuth = client.post(endpoint) {
                header(HttpHeaders.Authorization, "Bearer invalid-token")
                contentType(ContentType.Application.Json)
                setBody("""{"jsonrpc":"2.0","id":1,"method":"ping"}""")
            }
            assertEquals(HttpStatusCode.Unauthorized, wrongAuth.status)

            // Valid Bearer token -> initialize + session header
            val initResp = client.post(endpoint) {
                header(HttpHeaders.Authorization, "Bearer $secretToken")
                contentType(ContentType.Application.Json)
                setBody("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26"}}""")
            }
            assertEquals(HttpStatusCode.OK, initResp.status)
            val sessionId = initResp.headers[KtorPhoneMcpServer.HEADER_MCP_SESSION_ID]
            assertNotNull(sessionId)

            // Valid Bearer token -> tools/list
            val listResp = client.post(endpoint) {
                header(HttpHeaders.Authorization, "Bearer $secretToken")
                header(KtorPhoneMcpServer.HEADER_MCP_SESSION_ID, sessionId!!)
                contentType(ContentType.Application.Json)
                setBody("""{"jsonrpc":"2.0","id":2,"method":"tools/list"}""")
            }
            assertEquals(HttpStatusCode.OK, listResp.status)
            assertTrue(listResp.bodyAsText().contains("device.get_screen"))

            // DELETE session -> 204
            val deleteResp = client.delete(endpoint) {
                header(HttpHeaders.Authorization, "Bearer $secretToken")
                header(KtorPhoneMcpServer.HEADER_MCP_SESSION_ID, sessionId!!)
            }
            assertEquals(HttpStatusCode.NoContent, deleteResp.status)
            assertEquals(0, rpcHandler.activeSessionCount())

            // Closed session must be rejected with 404 and not echoed back
            val closedSessionResp = client.post(endpoint) {
                header(HttpHeaders.Authorization, "Bearer $secretToken")
                header(KtorPhoneMcpServer.HEADER_MCP_SESSION_ID, sessionId)
                contentType(ContentType.Application.Json)
                setBody("""{"jsonrpc":"2.0","id":3,"method":"tools/list"}""")
            }
            assertEquals(HttpStatusCode.NotFound, closedSessionResp.status)
            assertEquals(null, closedSessionResp.headers[KtorPhoneMcpServer.HEADER_MCP_SESSION_ID])

            // Verify config generator output
            val cfgJson = McpClientConfigGenerator.generateClientConfigJson("192.168.1.42", port, secretToken)
            assertTrue(cfgJson.contains("http://192.168.1.42:$port/mcp"))
            assertTrue(cfgJson.contains("Bearer $secretToken"))
        } finally {
            client.close()
            server.stop()
        }
    }

    @Test
    fun jsonRpcHandlerValidatesSessionLifecycleTtlCapAndPropagatesCoroutineCancellation() = runTest {
        var now = 1_000L
        val started = CompletableDeferred<Unit>()
        val cancellingHandler = object : PhoneMcpToolHandler {
            override fun listTools(): List<ToolDefinition> = fakeToolHandler().listTools()
            override suspend fun callTool(
                name: String,
                arguments: JsonObject,
                sessionId: String?,
            ): PhoneMcpToolCallResult {
                started.complete(Unit)
                delay(30_000L)
                return PhoneMcpToolCallResult("never")
            }
        }
        val handler = PhoneMcpJsonRpcHandler(
            toolHandler = cancellingHandler,
            sessionTtlMs = 5_000L,
            maxActiveSessions = 2,
            clock = { now },
        )

        // Missing session for tools/list -> 400
        val missingSess = handler.handlePost("""{"jsonrpc":"2.0","id":1,"method":"tools/list"}""", null)
        assertEquals(400, missingSess.statusCode)

        // Unknown session -> 404 and no echo
        val unknownSess = handler.handlePost("""{"jsonrpc":"2.0","id":2,"method":"tools/list"}""", "bogus")
        assertEquals(404, unknownSess.statusCode)
        assertEquals(null, unknownSess.sessionId)

        // Session cap evicts oldest session
        val s1 = handler.handlePost("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}""", null).sessionId!!
        now += 10
        val s2 = handler.handlePost("""{"jsonrpc":"2.0","id":2,"method":"initialize","params":{}}""", null).sessionId!!
        now += 10
        val s3 = handler.handlePost("""{"jsonrpc":"2.0","id":3,"method":"initialize","params":{}}""", null).sessionId!!
        assertEquals(2, handler.activeSessionCount())
        assertEquals(404, handler.handlePost("""{"jsonrpc":"2.0","id":4,"method":"tools/list"}""", s1).statusCode)
        assertEquals(200, handler.handlePost("""{"jsonrpc":"2.0","id":5,"method":"tools/list"}""", s2).statusCode)

        // Coroutine cancellation during tools/call must propagate instead of returning HTTP 200
        var propagatedCancellation = false
        val job = launch {
            try {
                handler.handlePost(
                    """{"jsonrpc":"2.0","id":6,"method":"tools/call","params":{"name":"device.get_screen","arguments":{}}}""",
                    s3,
                )
            } catch (ce: CancellationException) {
                propagatedCancellation = true
                throw ce
            }
        }
        started.await()
        job.cancel()
        job.join()
        assertTrue("Coroutine cancellation must propagate from handleToolsCall", propagatedCancellation)

        // TTL expiry invalidates sessions
        now += 10_000L
        assertEquals(0, handler.activeSessionCount())
        assertEquals(404, handler.handlePost("""{"jsonrpc":"2.0","id":7,"method":"tools/list"}""", s3).statusCode)
    }

    @Test
    fun originGuardBlocksUntrustedOriginsAndRebindingHosts() {
        // Native non-browser clients (no Origin) are allowed
        assertTrue(PhoneMcpOriginGuard.isOriginAllowed(null, "192.168.1.42"))
        assertTrue(PhoneMcpOriginGuard.isOriginAllowed("", "127.0.0.1"))
        // Loopback & exact bound LAN host origins are allowed
        assertTrue(PhoneMcpOriginGuard.isOriginAllowed("http://127.0.0.1:8765", "127.0.0.1"))
        assertTrue(PhoneMcpOriginGuard.isOriginAllowed("http://localhost:3000", "127.0.0.1"))
        assertTrue(PhoneMcpOriginGuard.isOriginAllowed("http://192.168.1.42:8765", "192.168.1.42"))
        // Cross-origin & null origins are blocked
        assertFalse(PhoneMcpOriginGuard.isOriginAllowed("https://evil.example.com", "127.0.0.1"))
        assertFalse(PhoneMcpOriginGuard.isOriginAllowed("http://192.168.1.99:8765", "192.168.1.42"))
        assertFalse(PhoneMcpOriginGuard.isOriginAllowed("null", "127.0.0.1"))
        // Host header DNS rebinding defense
        assertTrue(PhoneMcpOriginGuard.isHostHeaderAllowed("127.0.0.1:8765", "127.0.0.1"))
        assertTrue(PhoneMcpOriginGuard.isHostHeaderAllowed("localhost:8765", "127.0.0.1"))
        assertTrue(PhoneMcpOriginGuard.isHostHeaderAllowed("192.168.1.42:8765", "192.168.1.42"))
        assertFalse(PhoneMcpOriginGuard.isHostHeaderAllowed("evil.rebind.attacker:8765", "127.0.0.1"))
    }

    @Test
    fun embeddedKtorServerRejectsUntrustedOriginWith403AndSupportsAdbForwardConfig() = runTest {
        val secretToken = PhoneMcpBearerAuth.generateSecureToken()
        val server = KtorPhoneMcpServer(
            rpcHandler = PhoneMcpJsonRpcHandler(fakeToolHandler()),
            tokenProvider = { secretToken },
            host = "127.0.0.1",
            port = 0,
        )
        val client = HttpClient(OkHttp)
        try {
            val port = server.start()
            val endpoint = "http://127.0.0.1:$port/mcp"

            val crossOriginResp = client.post(endpoint) {
                header(HttpHeaders.Origin, "https://attacker.example.com")
                header(HttpHeaders.Authorization, "Bearer $secretToken")
                contentType(ContentType.Application.Json)
                setBody("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}""")
            }
            assertEquals(HttpStatusCode.Forbidden, crossOriginResp.status)

            val localOriginResp = client.post(endpoint) {
                header(HttpHeaders.Origin, "http://127.0.0.1:$port")
                header(HttpHeaders.Authorization, "Bearer $secretToken")
                contentType(ContentType.Application.Json)
                setBody("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}""")
            }
            assertEquals(HttpStatusCode.OK, localOriginResp.status)

            assertEquals("adb forward tcp:$port tcp:$port", McpClientConfigGenerator.adbForwardCommand(port))
        } finally {
            client.close()
            server.stop()
        }
    }
}
