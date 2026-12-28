package com.mobileagent.core.mcp

import com.mobileagent.core.model.EndpointSecurityPolicy
import com.mobileagent.core.model.McpConnectionTestResult
import com.mobileagent.core.model.McpServerConfig
import com.mobileagent.core.model.McpToolAnnotations
import com.mobileagent.core.model.McpTransportType
import com.mobileagent.core.model.TraceSanitizer
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.delete
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.request.preparePost
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readUTF8Line
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.io.Closeable
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

private const val MCP_SESSION_ID_HEADER = "Mcp-Session-Id"
private const val MCP_JSON_AND_SSE_ACCEPT = "application/json, text/event-stream"
private const val MAX_TRACKED_AUTH_SESSIONS = 128
private val STREAMABLE_FALLBACK_HTTP_STATUSES = setOf(400, 404, 405, 406, 501)

class RemoteMcpClient(
    private val httpClient: HttpClient,
    private val json: Json = DefaultMcpJson,
    private val clientName: String = "mobile-agent",
    private val clientVersion: String = "0.3.0",
) : McpClient, Closeable {

    private val clientScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val nextRequestId = AtomicLong(1L)
    private val legacySessions = ConcurrentHashMap<String, LegacySseState>()
    private val sessionAuthHeaders = ConcurrentHashMap<String, TrackedSessionAuth>()

    override fun close() {
        val states = legacySessions.values.toList()
        legacySessions.clear()
        sessionAuthHeaders.clear()
        states.forEach { runCatching { it.close() } }
        clientScope.cancel(CancellationException("RemoteMcpClient closed"))
    }

    override suspend fun connect(
        config: McpServerConfig,
        authHeaders: Map<String, String>,
    ): McpSession = when (config.transportType) {
        McpTransportType.STREAMABLE_HTTP -> connectStreamable(config, authHeaders)
        McpTransportType.LEGACY_SSE -> connectLegacy(config, authHeaders)
        McpTransportType.AUTO -> connectAuto(config, authHeaders)
    }

    private suspend fun connectAuto(
        config: McpServerConfig,
        authHeaders: Map<String, String>,
    ): McpSession {
        return try {
            connectStreamable(config, authHeaders)
        } catch (e: McpException) {
            if (shouldFallbackToLegacy(e)) {
                connectLegacy(config, authHeaders)
            } else {
                throw e
            }
        }
    }

    private fun shouldFallbackToLegacy(e: McpException): Boolean =
        e.httpStatus?.let { it in STREAMABLE_FALLBACK_HTTP_STATUSES } == true ||
            e.cause is TransportRejectedException

    private suspend fun connectStreamable(
        config: McpServerConfig,
        authHeaders: Map<String, String>,
    ): McpSession {
        validateEndpointUrl(config.url)
        val start = System.currentTimeMillis()
        var issuedSessionId: String? = null
        try {
            val handshake = withRpcTimeout(config) {
                val initOutcome = postStreamableRequest(
                    config = config,
                    sessionId = null,
                    authHeaders = authHeaders,
                    method = "initialize",
                    params = initializeParams(),
                )
                issuedSessionId = initOutcome.sessionId
                val serverInfo = parseServerInfo(initOutcome.response.result, config)
                val notificationSessionId = postStreamableNotification(
                    config = config,
                    sessionId = initOutcome.sessionId,
                    authHeaders = authHeaders,
                    notification = JsonRpcNotification(method = "notifications/initialized"),
                )
                val resolvedSessionId = notificationSessionId ?: initOutcome.sessionId
                if (issuedSessionId == null) issuedSessionId = resolvedSessionId
                StreamableHandshake(sessionId = resolvedSessionId, serverInfo = serverInfo)
            }
            val session = McpSession(
                serverConfig = config,
                resolvedTransport = McpTransportType.STREAMABLE_HTTP,
                sessionId = handshake.sessionId,
                messageEndpointUrl = null,
                serverInfo = handshake.serverInfo,
                latencyMs = (System.currentTimeMillis() - start).coerceAtLeast(1L),
            )
            recordSessionAuth(sessionKey(session), authHeaders)
            return session
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            val fallback = config.transportType == McpTransportType.AUTO &&
                e is McpException &&
                shouldFallbackToLegacy(e)
            val sid = issuedSessionId
            if (!fallback && !sid.isNullOrBlank()) {
                deleteStreamableSessionSilently(config, sid, authHeaders)
            }
            throw e
        }
    }

    private suspend fun connectLegacy(
        config: McpServerConfig,
        authHeaders: Map<String, String>,
    ): McpSession {
        validateEndpointUrl(config.url)
        val start = System.currentTimeMillis()
        val state = LegacySseState(config, authHeaders.toMap())
        val readerJob = clientScope.launch { runLegacySseReader(state) }
        state.job = readerJob
        try {
            val session = withRpcTimeout(config) {
                val endpointUrl = state.endpointDeferred.await()
                val initResponse = postLegacyRpc(
                    state = state,
                    authHeaders = authHeaders,
                    method = "initialize",
                    params = initializeParams(),
                )
                val serverInfo = parseServerInfo(initResponse.result, config)
                sendLegacyNotification(
                    state = state,
                    authHeaders = authHeaders,
                    notification = JsonRpcNotification(method = "notifications/initialized"),
                )
                McpSession(
                    serverConfig = config,
                    resolvedTransport = McpTransportType.LEGACY_SSE,
                    sessionId = null,
                    messageEndpointUrl = endpointUrl,
                    serverInfo = serverInfo,
                    latencyMs = (System.currentTimeMillis() - start).coerceAtLeast(1L),
                )
            }
            val key = sessionKey(session)
            val attached = state.attachIfOpen(
                onAttach = {
                    legacySessions.put(key, state)?.close()
                    recordSessionAuth(key, authHeaders)
                },
                onCloseCallback = {
                    legacySessions.remove(key, state)
                    sessionAuthHeaders.remove(key)
                },
            )
            if (!attached) {
                state.close()
                throw McpException("MCP Legacy SSE 会话在握手后已断开")
            }
            return session
        } catch (e: Throwable) {
            state.close()
            if (e is CancellationException) throw e
            throw e
        }
    }

    override suspend fun listTools(
        session: McpSession,
        authHeaders: Map<String, String>,
    ): List<McpDiscoveredTool> {
        val tools = mutableListOf<McpDiscoveredTool>()
        val seenCursors = mutableSetOf<String>()
        var cursor: String? = null
        while (true) {
            val params = buildJsonObject {
                cursor?.let { put("cursor", it) }
            }
            val response = sendRpc(session, authHeaders, "tools/list", params)
            val result = response.result as? JsonObject
                ?: throw McpException("MCP tools/list 响应缺少 result 对象")
            val pageTools = result["tools"] as? JsonArray
            if (pageTools != null) {
                for (item in pageTools) {
                    parseDiscoveredTool(item)?.let { tools.add(it) }
                }
            }
            val nextCursor = result["nextCursor"].asStringOrNull()?.takeIf { it.isNotBlank() } ?: break
            if (!seenCursors.add(nextCursor)) break
            cursor = nextCursor
        }
        return tools
    }

    override suspend fun callTool(
        session: McpSession,
        toolName: String,
        arguments: JsonObject,
        authHeaders: Map<String, String>,
    ): McpToolCallResult {
        val params = buildJsonObject {
            put("name", toolName)
            put("arguments", arguments)
        }
        val response = sendRpc(session, authHeaders, "tools/call", params)
        return parseToolCallResult(response)
    }

    override suspend fun testConnection(
        config: McpServerConfig,
        authHeaders: Map<String, String>,
    ): McpConnectionTestResult {
        val start = System.currentTimeMillis()
        var session: McpSession? = null
        return try {
            val connected = connect(config, authHeaders)
            session = connected
            val tools = listTools(connected, authHeaders)
            McpConnectionTestResult(
                success = true,
                latencyMs = (System.currentTimeMillis() - start).coerceAtLeast(1L),
                serverName = connected.serverInfo.name,
                serverVersion = connected.serverInfo.version,
                protocolVersion = connected.serverInfo.protocolVersion,
                resolvedTransport = connected.resolvedTransport,
                toolCount = tools.size,
                message = "MCP 连接成功：${connected.serverInfo.name}（${tools.size} 个工具）",
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            McpConnectionTestResult(
                success = false,
                latencyMs = (System.currentTimeMillis() - start).coerceAtLeast(1L),
                message = e.message ?: "MCP 连接失败",
            )
        } finally {
            session?.let { connected ->
                try {
                    disconnect(connected, authHeaders)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // 测试连接结果已经确定，清理失败不影响返回结果。
                }
            }
        }
    }

    override suspend fun disconnect(
        session: McpSession,
        authHeaders: Map<String, String>,
    ) {
        val key = sessionKey(session)
        val effectiveAuth = effectiveAuthHeaders(session, authHeaders)
        legacySessions.remove(key)?.close()
        sessionAuthHeaders.remove(key)
        val isStreamable = session.resolvedTransport == McpTransportType.STREAMABLE_HTTP ||
            (session.resolvedTransport == McpTransportType.AUTO && !session.sessionId.isNullOrBlank())
        if (isStreamable) {
            val sid = session.sessionId
            if (!sid.isNullOrBlank()) {
                deleteStreamableSessionSilently(session.serverConfig, sid, effectiveAuth)
            }
        }
    }

    override fun isSessionAlive(session: McpSession): Boolean {
        val key = sessionKey(session)
        return when (session.resolvedTransport) {
            McpTransportType.LEGACY_SSE -> {
                val state = legacySessions[key]
                state != null && !state.closed && state.job?.isActive != false
            }

            McpTransportType.STREAMABLE_HTTP -> sessionAuthHeaders.containsKey(key)
            McpTransportType.AUTO -> false
        }
    }

    private suspend fun sendRpc(
        session: McpSession,
        authHeaders: Map<String, String>,
        method: String,
        params: JsonObject,
    ): JsonRpcResponse {
        val effectiveAuth = effectiveAuthHeaders(session, authHeaders)
        return when (session.resolvedTransport) {
            McpTransportType.STREAMABLE_HTTP -> withRpcTimeout(session.serverConfig) {
                postStreamableRequest(
                    config = session.serverConfig,
                    sessionId = session.sessionId,
                    authHeaders = effectiveAuth,
                    method = method,
                    params = params,
                ).response
            }

            McpTransportType.LEGACY_SSE -> {
                val state = legacySessions[sessionKey(session)]
                    ?: throw McpException("MCP Legacy SSE 会话已关闭或不存在")
                withRpcTimeout(session.serverConfig) {
                    postLegacyRpc(state, effectiveAuth, method, params)
                }
            }

            McpTransportType.AUTO -> throw McpException("MCP 会话未解析具体传输类型")
        }
    }

    private suspend fun postStreamableRequest(
        config: McpServerConfig,
        sessionId: String?,
        authHeaders: Map<String, String>,
        method: String,
        params: JsonObject?,
    ): StreamableRpcOutcome {
        val endpoint = validateEndpointUrl(config.url)
        val request = JsonRpcRequest(
            id = nextRequestId.getAndIncrement(),
            method = method,
            params = params,
        )
        val payload = json.encodeToString(JsonRpcRequest.serializer(), request)
        return try {
            httpClient.preparePost(endpoint) {
                contentType(ContentType.Application.Json)
                header(HttpHeaders.Accept, MCP_JSON_AND_SSE_ACCEPT)
                applyAuthHeaders(authHeaders)
                if (!sessionId.isNullOrBlank()) header(MCP_SESSION_ID_HEADER, sessionId)
                setBody(payload)
            }.execute { response ->
                val responseSessionId = headerCaseInsensitive(response.headers, MCP_SESSION_ID_HEADER)
                if (!response.status.isSuccess()) {
                    val errorBody = TraceSanitizer.sanitizeText(response.bodyAsText().take(500))
                    throw McpException(
                        message = "MCP Streamable HTTP 请求失败 (${response.status.value}): $errorBody",
                        httpStatus = response.status.value,
                    )
                }
                val contentType = response.headers[HttpHeaders.ContentType].orEmpty()
                val rpcResponse = if (contentType.contains("text/event-stream", ignoreCase = true)) {
                    readStreamableSseResponse(
                        channel = response.bodyAsChannel(),
                        expectedIdKey = request.id.toString(),
                        method = method,
                    )
                } else {
                    if (contentType.isNotBlank() &&
                        !contentType.contains("application/json", ignoreCase = true) &&
                        !contentType.contains("+json", ignoreCase = true)
                    ) {
                        val body = TraceSanitizer.sanitizeText(response.bodyAsText().take(200))
                        throw McpException(
                            message = "MCP Streamable HTTP 返回了不支持的 Content-Type: $contentType ($body)",
                            cause = TransportRejectedException("Unsupported content type: $contentType"),
                        )
                    }
                    val rawBody = response.bodyAsText()
                    if (rawBody.isBlank()) {
                        throw McpException(
                            message = "MCP Streamable HTTP 返回了空响应体",
                            cause = TransportRejectedException("Empty response body"),
                        )
                    }
                    parseJsonRpcResponse(rawBody, request.id.toString())
                }
                ensureRpcSuccess(rpcResponse, method)
                StreamableRpcOutcome(response = rpcResponse, sessionId = responseSessionId)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: McpException) {
            throw e
        } catch (e: Exception) {
            throw McpException(
                message = "MCP Streamable HTTP 请求失败: ${e.message ?: e::class.simpleName}",
                cause = e,
            )
        }
    }

    private suspend fun postStreamableNotification(
        config: McpServerConfig,
        sessionId: String?,
        authHeaders: Map<String, String>,
        notification: JsonRpcNotification,
    ): String? {
        val endpoint = validateEndpointUrl(config.url)
        val payload = json.encodeToString(JsonRpcNotification.serializer(), notification)
        return try {
            httpClient.preparePost(endpoint) {
                contentType(ContentType.Application.Json)
                header(HttpHeaders.Accept, MCP_JSON_AND_SSE_ACCEPT)
                applyAuthHeaders(authHeaders)
                if (!sessionId.isNullOrBlank()) header(MCP_SESSION_ID_HEADER, sessionId)
                setBody(payload)
            }.execute { response ->
                val responseSessionId = headerCaseInsensitive(response.headers, MCP_SESSION_ID_HEADER)
                if (!response.status.isSuccess()) {
                    val errorBody = TraceSanitizer.sanitizeText(response.bodyAsText().take(500))
                    throw McpException(
                        message = "MCP Streamable HTTP 通知失败 (${response.status.value}): $errorBody",
                        httpStatus = response.status.value,
                    )
                }
                response.bodyAsText()
                responseSessionId
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: McpException) {
            throw e
        } catch (e: Exception) {
            throw McpException(
                message = "MCP Streamable HTTP 通知失败: ${e.message ?: e::class.simpleName}",
                cause = e,
            )
        }
    }

    private suspend fun readStreamableSseResponse(
        channel: ByteReadChannel,
        expectedIdKey: String,
        method: String,
    ): JsonRpcResponse {
        var matched: JsonRpcResponse? = null
        readSseEvents(channel) { event ->
            if (event.event != "message") {
                false
            } else {
                val obj = runCatching {
                    json.parseToJsonElement(event.data) as? JsonObject
                }.getOrNull()
                if (obj == null || (!obj.containsKey("result") && !obj.containsKey("error"))) {
                    false
                } else {
                    val response = parseRpcResponseObject(obj)
                    if (response != null && rpcIdKey(response.id) == expectedIdKey) {
                        matched = response
                        true
                    } else {
                        false
                    }
                }
            }
        }
        return matched ?: throw McpException(
            "MCP Streamable HTTP SSE 流未返回 $method 的 JSON-RPC 响应 (id=$expectedIdKey)",
        )
    }

    private suspend fun runLegacySseReader(state: LegacySseState) {
        try {
            val sseUrl = validateEndpointUrl(state.config.url)
            httpClient.prepareGet(sseUrl) {
                header(HttpHeaders.Accept, "text/event-stream")
                applyAuthHeaders(state.authHeaders)
            }.execute { response ->
                if (!response.status.isSuccess()) {
                    val errorBody = TraceSanitizer.sanitizeText(response.bodyAsText().take(500))
                    throw McpException(
                        message = "MCP Legacy SSE 连接失败 (${response.status.value}): $errorBody",
                        httpStatus = response.status.value,
                    )
                }
                val contentType = response.headers[HttpHeaders.ContentType].orEmpty()
                if (contentType.isNotBlank() && !contentType.contains("text/event-stream", ignoreCase = true)) {
                    val body = TraceSanitizer.sanitizeText(response.bodyAsText().take(300))
                    throw McpException(
                        message = "MCP Legacy SSE 响应不是 text/event-stream (Content-Type: $contentType): $body",
                        cause = TransportRejectedException("Unsupported content type: $contentType"),
                    )
                }
                readSseEvents(response.bodyAsChannel()) { event ->
                    when (event.event) {
                        "endpoint" -> {
                            val endpoint = resolveSameOriginEndpointUrl(sseUrl, event.data)
                            state.messageEndpointUrl = endpoint
                            state.endpointDeferred.complete(endpoint)
                            false
                        }

                        "message" -> {
                            handleLegacySseMessage(state, event.data)
                            false
                        }

                        else -> false
                    }
                }
            }
            state.failStream("MCP Legacy SSE 流已结束")
        } catch (e: CancellationException) {
            state.failStream("MCP Legacy SSE 连接已取消", e)
            throw e
        } catch (e: Exception) {
            val failure = if (e is McpException) {
                e
            } else {
                McpException("MCP Legacy SSE 连接失败: ${e.message ?: e::class.simpleName}", cause = e)
            }
            state.failStream(failure.message ?: "MCP Legacy SSE 连接失败", failure)
        }
    }

    private fun handleLegacySseMessage(state: LegacySseState, data: String) {
        val element = runCatching { json.parseToJsonElement(data) }.getOrNull() ?: return
        val obj = element as? JsonObject ?: return
        if (!obj.containsKey("result") && !obj.containsKey("error")) return
        val response = parseRpcResponseObject(obj) ?: return
        val idKey = rpcIdKey(response.id) ?: return
        state.pending.remove(idKey)?.complete(response)
    }

    private suspend fun postLegacyRpc(
        state: LegacySseState,
        authHeaders: Map<String, String>,
        method: String,
        params: JsonObject?,
    ): JsonRpcResponse {
        if (state.closed) throw McpException("MCP Legacy SSE 会话已关闭")
        val endpoint = state.messageEndpointUrl
            ?: throw McpException("MCP Legacy SSE 尚未收到 endpoint 事件")
        val request = JsonRpcRequest(
            id = nextRequestId.getAndIncrement(),
            method = method,
            params = params,
        )
        val idKey = request.id.toString()
        val deferred = CompletableDeferred<JsonRpcResponse>()
        if (!state.registerPending(idKey, deferred)) {
            throw McpException("MCP Legacy SSE 会话已关闭")
        }
        try {
            val response = httpClient.post(endpoint) {
                contentType(ContentType.Application.Json)
                header(HttpHeaders.Accept, MCP_JSON_AND_SSE_ACCEPT)
                applyAuthHeaders(authHeaders)
                setBody(json.encodeToString(JsonRpcRequest.serializer(), request))
            }
            val rawBody = response.bodyAsText()
            if (!response.status.isSuccess()) {
                val safeBody = TraceSanitizer.sanitizeText(rawBody.take(500))
                throw McpException(
                    message = "MCP Legacy HTTP 请求失败 (${response.status.value}): $safeBody",
                    httpStatus = response.status.value,
                )
            }
            val immediate = parseImmediateLegacyResponse(rawBody, idKey)
            val resolved = if (immediate != null) immediate else deferred.await()
            ensureRpcSuccess(resolved, method)
            return resolved
        } catch (e: CancellationException) {
            throw e
        } catch (e: McpException) {
            throw e
        } catch (e: Exception) {
            throw McpException(
                message = "MCP Legacy HTTP 请求失败: ${e.message ?: e::class.simpleName}",
                cause = e,
            )
        } finally {
            state.pending.remove(idKey)
        }
    }

    private suspend fun sendLegacyNotification(
        state: LegacySseState,
        authHeaders: Map<String, String>,
        notification: JsonRpcNotification,
    ) {
        if (state.closed) throw McpException("MCP Legacy SSE 会话已关闭")
        val endpoint = state.messageEndpointUrl
            ?: throw McpException("MCP Legacy SSE 尚未收到 endpoint 事件")
        val payload = json.encodeToString(JsonRpcNotification.serializer(), notification)
        try {
            val response = httpClient.post(endpoint) {
                contentType(ContentType.Application.Json)
                header(HttpHeaders.Accept, MCP_JSON_AND_SSE_ACCEPT)
                applyAuthHeaders(authHeaders)
                setBody(payload)
            }
            val rawBody = response.bodyAsText()
            if (!response.status.isSuccess()) {
                val safeBody = TraceSanitizer.sanitizeText(rawBody.take(500))
                throw McpException(
                    message = "MCP Legacy HTTP 通知失败 (${response.status.value}): $safeBody",
                    httpStatus = response.status.value,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: McpException) {
            throw e
        } catch (e: Exception) {
            throw McpException(
                message = "MCP Legacy HTTP 通知失败: ${e.message ?: e::class.simpleName}",
                cause = e,
            )
        }
    }

    private fun parseImmediateLegacyResponse(rawBody: String, expectedIdKey: String): JsonRpcResponse? {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return null
        val element = runCatching { json.parseToJsonElement(trimmed) }.getOrNull() ?: return null
        val obj = element as? JsonObject ?: return null
        if (!obj.containsKey("result") && !obj.containsKey("error")) return null
        val response = parseRpcResponseObject(obj)
            ?: throw McpException("MCP Legacy HTTP 响应不是有效的 JSON-RPC 响应: ${trimmed.take(300)}")
        val actualIdKey = rpcIdKey(response.id)
        if (actualIdKey != null && actualIdKey != expectedIdKey) {
            throw McpException("MCP Legacy HTTP 响应 id 不匹配: expected=$expectedIdKey, actual=$actualIdKey")
        }
        return response
    }

    private fun parseJsonRpcResponse(rawBody: String, expectedIdKey: String): JsonRpcResponse {
        val element = try {
            json.parseToJsonElement(rawBody)
        } catch (e: Exception) {
            throw McpException(
                message = "MCP 响应不是有效 JSON: ${rawBody.take(300)}",
                cause = TransportRejectedException("Invalid JSON response"),
            )
        }
        val obj = element as? JsonObject ?: throw McpException(
            message = "MCP 响应不是 JSON 对象: ${rawBody.take(300)}",
            cause = TransportRejectedException("Non-object JSON-RPC response"),
        )
        val response = parseRpcResponseObject(obj) ?: throw McpException(
            message = "MCP 响应不是有效的 JSON-RPC 响应: ${rawBody.take(300)}",
            cause = TransportRejectedException("Invalid JSON-RPC response"),
        )
        val actualIdKey = rpcIdKey(response.id)
        if (actualIdKey != null && actualIdKey != expectedIdKey) {
            throw McpException("MCP 响应 id 不匹配: expected=$expectedIdKey, actual=$actualIdKey")
        }
        return response
    }

    private fun parseRpcResponseObject(obj: JsonObject): JsonRpcResponse? =
        runCatching {
            json.decodeFromString(JsonRpcResponse.serializer(), obj.toString())
        }.getOrNull()

    private fun ensureRpcSuccess(response: JsonRpcResponse, method: String) {
        response.error?.let { error ->
            throw McpException(
                message = "MCP $method 失败 (code ${error.code}): ${error.message}",
                code = error.code,
            )
        }
        if (response.result == null) {
            throw McpException("MCP $method 响应缺少 result 字段")
        }
    }

    private fun parseServerInfo(result: JsonElement?, config: McpServerConfig): McpServerInfo {
        val root = result as? JsonObject
            ?: throw McpException("MCP initialize 响应缺少 result 对象")
        val serverInfo = root["serverInfo"] as? JsonObject
        val name = serverInfo?.get("name").asStringOrNull()?.takeIf { it.isNotBlank() } ?: config.name
        val version = serverInfo?.get("version").asStringOrNull().orEmpty()
        val protocolVersion = root["protocolVersion"].asStringOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: "2025-03-26"
        return McpServerInfo(
            name = name,
            version = version,
            protocolVersion = protocolVersion,
        )
    }

    private fun parseDiscoveredTool(element: JsonElement): McpDiscoveredTool? {
        val obj = element as? JsonObject ?: return null
        val name = obj["name"].asStringOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val description = obj["description"].asStringOrNull().orEmpty()
        val inputSchema = (obj["inputSchema"] as? JsonObject) ?: buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {})
        }
        val annotations = (obj["annotations"] as? JsonObject)?.let { annotationsObj ->
            runCatching {
                json.decodeFromString(McpToolAnnotations.serializer(), annotationsObj.toString())
            }.getOrNull()
        }
        return McpDiscoveredTool(
            name = name,
            description = description,
            inputSchema = inputSchema,
            annotations = annotations,
            derivedRiskHint = McpRiskMapper.deriveRiskHint(annotations),
        )
    }

    private fun parseToolCallResult(response: JsonRpcResponse): McpToolCallResult {
        val resultObj = response.result as? JsonObject
            ?: throw McpException("MCP tools/call 响应缺少 result 对象")
        val content = (resultObj["content"] as? JsonArray) ?: JsonArray(emptyList())
        val isError = resultObj["isError"].asBooleanOrNull() ?: false
        val contentText = content.mapNotNull { element ->
            val item = element as? JsonObject ?: return@mapNotNull null
            extractContentText(item)
        }.joinToString("\n")
        return McpToolCallResult(
            contentText = contentText,
            rawContent = content,
            isError = isError,
        )
    }

    private fun extractContentText(item: JsonObject): String? {
        return when (item["type"].asStringOrNull()) {
            "text" -> item["text"].asStringOrNull()

            "image" -> {
                val mimeType = item["mimeType"].asStringOrNull()?.takeIf { it.isNotBlank() } ?: "image"
                "[image: $mimeType]"
            }

            "resource" -> {
                val resource = item["resource"] as? JsonObject
                if (resource != null) {
                    val text = resource["text"].asStringOrNull()
                    if (!text.isNullOrEmpty()) return text
                    val uri = resource["uri"].asStringOrNull()
                    if (!uri.isNullOrBlank()) return "[resource: $uri]"
                    val blob = resource["blob"].asStringOrNull()
                    if (!blob.isNullOrEmpty()) return "[resource: binary ${blob.length} chars]"
                    null
                } else {
                    val uri = item["uri"].asStringOrNull()
                    if (!uri.isNullOrBlank()) "[resource: $uri]" else null
                }
            }

            else -> null
        }
    }

    private suspend fun deleteStreamableSessionSilently(
        config: McpServerConfig,
        sessionId: String,
        authHeaders: Map<String, String>,
    ) {
        if (sessionId.isBlank()) return
        try {
            val endpoint = validateEndpointUrl(config.url)
            val timeoutMs = config.timeoutMs.coerceAtLeast(1L)
            withTimeoutOrNull(timeoutMs) {
                val response = httpClient.delete(endpoint) {
                    applyAuthHeaders(authHeaders)
                    header(MCP_SESSION_ID_HEADER, sessionId)
                }
                response.bodyAsText()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // DELETE 仅用于尽力释放服务端会话，失败不影响本地状态清理。
        }
    }

    private fun initializeParams(): JsonObject = buildJsonObject {
        put("protocolVersion", "2025-03-26")
        put("capabilities", buildJsonObject {})
        put("clientInfo", buildJsonObject {
            put("name", clientName)
            put("version", clientVersion)
        })
    }

    private fun effectiveAuthHeaders(
        session: McpSession,
        authHeaders: Map<String, String>,
    ): Map<String, String> {
        val key = sessionKey(session)
        val stored = sessionAuthHeaders[key]?.headers ?: legacySessions[key]?.authHeaders
        return (stored ?: emptyMap()) + authHeaders
    }

    private fun recordSessionAuth(key: String, authHeaders: Map<String, String>) {
        if (sessionAuthHeaders.size >= MAX_TRACKED_AUTH_SESSIONS) {
            val overflow = sessionAuthHeaders.size - MAX_TRACKED_AUTH_SESSIONS + 1
            sessionAuthHeaders.entries
                .sortedBy { it.value.recordedAtMs }
                .take(overflow)
                .forEach { entry ->
                    if (!legacySessions.containsKey(entry.key)) {
                        sessionAuthHeaders.remove(entry.key, entry.value)
                    }
                }
        }
        sessionAuthHeaders[key] = TrackedSessionAuth(
            headers = authHeaders.toMap(),
            recordedAtMs = System.currentTimeMillis(),
        )
    }

    private fun validateEndpointUrl(rawUrl: String): String =
        EndpointSecurityPolicy.validateEndpointUrl(rawUrl).getOrElse { err ->
            throw McpException(
                message = err.message ?: "无效的 MCP 服务地址",
                cause = err,
            )
        }

    private fun sessionKey(session: McpSession): String =
        "${session.serverConfig.id}|${session.resolvedTransport.name}|" +
            "${session.sessionId.orEmpty()}|${session.messageEndpointUrl.orEmpty()}"

    private suspend fun <T> withRpcTimeout(
        config: McpServerConfig,
        block: suspend () -> T,
    ): T {
        val timeoutMs = config.timeoutMs.coerceAtLeast(1L)
        var timedOut = true
        var result: T? = null
        withTimeoutOrNull(timeoutMs) {
            result = block()
            timedOut = false
        }
        if (timedOut) {
            throw McpException(
                message = "MCP 请求超时（timeout ${config.timeoutMs}ms）",
            )
        }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun HttpRequestBuilder.applyAuthHeaders(headers: Map<String, String>) {
        headers.forEach { (name, value) ->
            if (name.isNotBlank()) header(name, value)
        }
    }

    private data class TrackedSessionAuth(
        val headers: Map<String, String>,
        val recordedAtMs: Long,
    )

    private data class StreamableHandshake(
        val sessionId: String?,
        val serverInfo: McpServerInfo,
    )

    private data class StreamableRpcOutcome(
        val response: JsonRpcResponse,
        val sessionId: String?,
    )

    private class LegacySseState(
        val config: McpServerConfig,
        val authHeaders: Map<String, String>,
    ) {
        private val lock = Any()
        val pending = ConcurrentHashMap<String, CompletableDeferred<JsonRpcResponse>>()
        val endpointDeferred = CompletableDeferred<String>()

        @Volatile
        var messageEndpointUrl: String? = null

        @Volatile
        var closed: Boolean = false

        var job: Job? = null

        @Volatile
        var onClosed: (() -> Unit)? = null

        fun attachIfOpen(
            onAttach: () -> Unit,
            onCloseCallback: () -> Unit,
        ): Boolean = synchronized(lock) {
            if (closed) {
                false
            } else {
                onClosed = onCloseCallback
                onAttach()
                true
            }
        }

        fun registerPending(
            idKey: String,
            deferred: CompletableDeferred<JsonRpcResponse>,
        ): Boolean = synchronized(lock) {
            if (closed) {
                false
            } else {
                if (pending.putIfAbsent(idKey, deferred) != null) {
                    throw McpException("MCP JSON-RPC 请求 id 冲突: $idKey")
                }
                true
            }
        }

        fun failStream(message: String, cause: Throwable? = null) {
            val failure = cause as? McpException ?: McpException(message, cause = cause)
            var didClose = false
            synchronized(lock) {
                if (closed) return
                closed = true
                didClose = true
                pending.values.forEach { it.completeExceptionally(failure) }
                pending.clear()
            }
            if (!endpointDeferred.isCompleted) {
                endpointDeferred.completeExceptionally(failure)
            }
            if (didClose) {
                onClosed?.invoke()
            }
        }

        fun close() {
            val failure = McpException("MCP Legacy SSE 会话已关闭")
            var didClose = false
            synchronized(lock) {
                if (!closed) {
                    closed = true
                    didClose = true
                    pending.values.forEach { it.completeExceptionally(failure) }
                    pending.clear()
                }
            }
            if (!endpointDeferred.isCompleted) {
                endpointDeferred.completeExceptionally(failure)
            }
            job?.cancel(CancellationException("MCP Legacy SSE 会话已关闭"))
            if (didClose) {
                onClosed?.invoke()
            }
        }
    }
}

private class TransportRejectedException(message: String) : Exception(message)

private data class SseEvent(
    val event: String,
    val data: String,
)

private suspend fun readSseEvents(
    channel: ByteReadChannel,
    onEvent: suspend (SseEvent) -> Boolean,
) {
    var eventName: String? = null
    val dataLines = mutableListOf<String>()

    suspend fun dispatch(): Boolean {
        if (dataLines.isEmpty()) {
            eventName = null
            return false
        }
        val data = dataLines.joinToString("\n")
        val event = eventName?.takeIf { it.isNotBlank() } ?: "message"
        eventName = null
        dataLines.clear()
        return onEvent(SseEvent(event, data))
    }

    while (true) {
        currentCoroutineContext().ensureActive()
        val line = channel.readUTF8Line() ?: break
        if (line.isEmpty()) {
            if (dispatch()) return
            continue
        }
        if (line.startsWith(":")) continue
        val colonIndex = line.indexOf(':')
        val field: String
        var value: String
        if (colonIndex >= 0) {
            field = line.substring(0, colonIndex)
            value = line.substring(colonIndex + 1)
            if (value.startsWith(" ")) value = value.substring(1)
        } else {
            field = line
            value = ""
        }
        when (field) {
            "event" -> eventName = value
            "data" -> dataLines.add(value)
            else -> Unit
        }
    }
    dispatch()
}

private fun resolveSameOriginEndpointUrl(baseUrl: String, endpointData: String): String {
    val raw = endpointData.trim()
    if (raw.isEmpty()) {
        throw McpException("MCP Legacy SSE endpoint 事件为空")
    }
    val baseUri = runCatching { URI(baseUrl.trim()) }.getOrElse { e ->
        throw McpException("MCP 服务端地址格式无效: ${e.message}", cause = e)
    }
    val resolvedUri = runCatching { baseUri.resolve(raw) }.getOrElse { e ->
        throw McpException("MCP Legacy SSE endpoint 地址格式无效: ${e.message}", cause = e)
    }
    val baseScheme = baseUri.scheme?.lowercase()
    val resolvedScheme = resolvedUri.scheme?.lowercase()
    val baseHost = baseUri.host?.lowercase()
    val resolvedHost = resolvedUri.host?.lowercase()
    if (baseScheme.isNullOrBlank() ||
        baseHost.isNullOrBlank() ||
        resolvedScheme != baseScheme ||
        resolvedHost != baseHost ||
        effectivePort(baseUri) != effectivePort(resolvedUri)
    ) {
        throw McpException(
            "安全策略拦截：MCP Legacy SSE 返回的 endpoint 与服务端不同源（拒绝跨源重定向以防止凭据泄露或 SSRF）",
        )
    }
    val resolvedString = resolvedUri.toString()
    EndpointSecurityPolicy.validateEndpointUrl(resolvedString).getOrElse { err ->
        throw McpException(err.message ?: "MCP Legacy SSE endpoint 地址无效", cause = err)
    }
    return resolvedString
}

private fun effectivePort(uri: URI): Int {
    if (uri.port >= 0) return uri.port
    return when (uri.scheme?.lowercase()) {
        "https" -> 443
        "http" -> 80
        else -> -1
    }
}

private fun headerCaseInsensitive(headers: Headers, name: String): String? {
    val actualName = headers.names().firstOrNull { it.equals(name, ignoreCase = true) } ?: return null
    return headers.getAll(actualName)?.firstOrNull { it.isNotBlank() }?.trim()
}

private fun rpcIdKey(id: JsonElement?): String? = (id as? JsonPrimitive)?.contentOrNull

private fun JsonElement?.asStringOrNull(): String? = (this as? JsonPrimitive)?.contentOrNull

private fun JsonElement?.asBooleanOrNull(): Boolean? = (this as? JsonPrimitive)?.booleanOrNull
