package com.mobileagent.core.mcp.server

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.header
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.CancellationException

/**
 * Lightweight embedded Ktor CIO server exposing a Streamable HTTP MCP endpoint at `/mcp`
 * protected by mandatory Bearer Token authentication.
 */
class KtorPhoneMcpServer(
    private val rpcHandler: PhoneMcpJsonRpcHandler,
    private val tokenProvider: () -> String,
    private val host: String = "0.0.0.0",
    private val port: Int = 8765,
) {
    private var engine: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null

    @Volatile
    private var started: Boolean = false

    val isRunning: Boolean
        get() = started && engine != null

    suspend fun start(): Int {
        if (engine != null && started) {
            return actualPort()
        }
        val server = embeddedServer(CIO, host = host, port = port) {
            routing {
                post(MCP_PATH) {
                    if (!verifyRequestOriginAndHost(call)) return@post
                    val authHeader = call.request.header(HttpHeaders.Authorization)
                    if (!PhoneMcpBearerAuth.verifyAuthorizationHeader(authHeader, tokenProvider())) {
                        call.response.header(HttpHeaders.WWWAuthenticate, WWW_AUTH_CHALLENGE)
                        call.respondText(
                            text = UNAUTHORIZED_JSON,
                            contentType = ContentType.Application.Json,
                            status = HttpStatusCode.Unauthorized,
                        )
                        return@post
                    }

                    val body = try {
                        call.receiveText()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        ""
                    }
                    val incomingSession = call.request.header(HEADER_MCP_SESSION_ID)
                    val outcome = rpcHandler.handlePost(body, incomingSession)
                    outcome.sessionId?.takeIf { it.isNotBlank() }?.let { sid ->
                        call.response.header(HEADER_MCP_SESSION_ID, sid)
                    }
                    if (outcome.bodyJson == null) {
                        call.respond(HttpStatusCode.fromValue(outcome.statusCode))
                    } else {
                        call.respondText(
                            text = outcome.bodyJson,
                            contentType = ContentType.Application.Json,
                            status = HttpStatusCode.fromValue(outcome.statusCode),
                        )
                    }
                }

                get(MCP_PATH) {
                    if (!verifyRequestOriginAndHost(call)) return@get
                    val authHeader = call.request.header(HttpHeaders.Authorization)
                    if (!PhoneMcpBearerAuth.verifyAuthorizationHeader(authHeader, tokenProvider())) {
                        call.response.header(HttpHeaders.WWWAuthenticate, WWW_AUTH_CHALLENGE)
                        call.respondText(
                            text = UNAUTHORIZED_JSON,
                            contentType = ContentType.Application.Json,
                            status = HttpStatusCode.Unauthorized,
                        )
                        return@get
                    }
                    call.response.header(HttpHeaders.Allow, "POST, DELETE")
                    call.respond(HttpStatusCode.MethodNotAllowed)
                }

                delete(MCP_PATH) {
                    if (!verifyRequestOriginAndHost(call)) return@delete
                    val authHeader = call.request.header(HttpHeaders.Authorization)
                    if (!PhoneMcpBearerAuth.verifyAuthorizationHeader(authHeader, tokenProvider())) {
                        call.response.header(HttpHeaders.WWWAuthenticate, WWW_AUTH_CHALLENGE)
                        call.respondText(
                            text = UNAUTHORIZED_JSON,
                            contentType = ContentType.Application.Json,
                            status = HttpStatusCode.Unauthorized,
                        )
                        return@delete
                    }
                    val incomingSession = call.request.header(HEADER_MCP_SESSION_ID)
                    rpcHandler.closeSession(incomingSession)
                    call.respond(HttpStatusCode.NoContent)
                }
            }
        }
        server.start(wait = false)
        engine = server
        started = true
        return actualPort()
    }

    suspend fun actualPort(): Int {
        val current = engine ?: return port
        return runCatching { current.engine.resolvedConnectors().firstOrNull()?.port ?: port }
            .getOrDefault(port)
    }

    fun stop(gracePeriodMillis: Long = 300L, timeoutMillis: Long = 1000L) {
        val current = engine
        engine = null
        started = false
        rpcHandler.clearAllSessions()
        if (current != null) {
            runCatching { current.stop(gracePeriodMillis, timeoutMillis) }
        }
    }

    private suspend fun verifyRequestOriginAndHost(call: ApplicationCall): Boolean {
        val origin = call.request.header(HttpHeaders.Origin)
        val requestHost = call.request.header(HttpHeaders.Host)
        if (!PhoneMcpOriginGuard.isOriginAllowed(origin, host) ||
            !PhoneMcpOriginGuard.isHostHeaderAllowed(requestHost, host)
        ) {
            call.respondText(
                text = FORBIDDEN_ORIGIN_JSON,
                contentType = ContentType.Application.Json,
                status = HttpStatusCode.Forbidden,
            )
            return false
        }
        return true
    }

    companion object {
        const val MCP_PATH = "/mcp"
        const val HEADER_MCP_SESSION_ID = "Mcp-Session-Id"
        private const val WWW_AUTH_CHALLENGE = """Bearer realm="mobile-agent-mcp""""
        private const val UNAUTHORIZED_JSON =
            """{"jsonrpc":"2.0","error":{"code":-32000,"message":"Unauthorized: missing or invalid Bearer token"}}"""
        private const val FORBIDDEN_ORIGIN_JSON =
            """{"jsonrpc":"2.0","error":{"code":-32003,"message":"Forbidden: untrusted Origin or Host header"}}"""
    }
}
