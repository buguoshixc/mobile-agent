package com.mobileagent.core.mcp

import com.mobileagent.core.model.McpServerConfig
import com.mobileagent.core.model.McpTransportType
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeStringUtf8
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpSessionLifecycleTest {

    @Test
    fun streamableSessionLivenessTracksConnectAndDisconnect() = runTest {
        withContext(Dispatchers.Default) {
            val engine = MockEngine { request ->
                when (request.method) {
                    HttpMethod.Post -> {
                        val body = request.body.toByteArray().decodeToString()
                        if (body.contains("notifications/initialized")) {
                            respond(
                                content = "",
                                status = HttpStatusCode.Accepted,
                                headers = headersOf("Mcp-Session-Id", "sess-live-1"),
                            )
                        } else {
                            respond(
                                content = """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-03-26","serverInfo":{"name":"demo","version":"1.0"}}}""",
                                status = HttpStatusCode.OK,
                                headers = headersOf(
                                    HttpHeaders.ContentType to listOf(ContentType.Application.Json.toString()),
                                    "Mcp-Session-Id" to listOf("sess-live-1"),
                                ),
                            )
                        }
                    }

                    HttpMethod.Delete -> respond("", HttpStatusCode.NoContent)
                    else -> respond("", HttpStatusCode.MethodNotAllowed)
                }
            }
            val httpClient = HttpClient(engine)
            try {
                val mcp = RemoteMcpClient(httpClient)
                val cfg = McpServerConfig(
                    id = "srv-life",
                    name = "Demo",
                    url = "https://mcp.example.com/mcp",
                    transportType = McpTransportType.STREAMABLE_HTTP,
                )
                val session = mcp.connect(cfg, mapOf("Authorization" to "Bearer tok"))
                assertTrue(mcp.isSessionAlive(session))
                mcp.disconnect(session)
                assertFalse(mcp.isSessionAlive(session))
            } finally {
                httpClient.close()
            }
        }
    }

    @Test
    fun legacySseSessionBecomesNotAliveImmediatelyWhenStreamDrops() = runTest {
        withContext(Dispatchers.Default) {
            val sseChannel = ByteChannel(autoFlush = true)
            val engine = MockEngine { request ->
                when {
                    request.method == HttpMethod.Get -> {
                        sseChannel.writeStringUtf8("event: endpoint\ndata: /messages?session=abc\n\n")
                        respond(
                            content = sseChannel,
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "text/event-stream"),
                        )
                    }

                    request.method == HttpMethod.Post -> {
                        val body = request.body.toByteArray().decodeToString()
                        if (body.contains("\"initialize\"")) {
                            sseChannel.writeStringUtf8(
                                "event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-03-26\",\"serverInfo\":{\"name\":\"sse-demo\",\"version\":\"1.0\"}}}\n\n",
                            )
                        }
                        respond("", HttpStatusCode.Accepted)
                    }

                    else -> respond("", HttpStatusCode.MethodNotAllowed)
                }
            }
            val httpClient = HttpClient(engine)
            try {
                val mcp = RemoteMcpClient(httpClient)
                val cfg = McpServerConfig(
                    id = "srv-sse",
                    name = "SSE Demo",
                    url = "https://mcp.example.com/sse",
                    transportType = McpTransportType.LEGACY_SSE,
                )
                val session = mcp.connect(cfg)
                assertTrue(mcp.isSessionAlive(session))

                // Simulate remote SSE disconnect
                sseChannel.close()
                var dropped = false
                repeat(30) {
                    if (!mcp.isSessionAlive(session)) {
                        dropped = true
                        return@repeat
                    }
                    delay(20)
                }
                assertTrue("Legacy SSE session must report not alive once stream closes", dropped)
            } finally {
                httpClient.close()
            }
        }
    }
}
