package com.mobileagent.core.mcp.server

import com.mobileagent.core.mcp.DefaultMcpJson
import com.mobileagent.core.mcp.JsonRpcError
import com.mobileagent.core.mcp.JsonRpcResponse
import com.mobileagent.core.model.ToolDefinition
import com.mobileagent.core.model.ToolRiskHint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class PhoneMcpHttpOutcome(
    val statusCode: Int,
    val bodyJson: String? = null,
    val sessionId: String? = null,
)

/**
 * Pure-Kotlin Streamable HTTP JSON-RPC 2.0 handler for the on-device Phone MCP Server.
 * Exposes `initialize`, `notifications/initialized`, `ping`, `tools/list`, `tools/call`,
 * and (when configured) `resources/list` and `resources/read`.
 */
class PhoneMcpJsonRpcHandler(
    private val toolHandler: PhoneMcpToolHandler,
    private val resourceHandler: PhoneMcpResourceHandler? = null,
    private val serverName: String = "mobile-agent-phone",
    private val serverVersion: String = "0.4.0",
    private val protocolVersion: String = "2025-03-26",
    private val json: Json = DefaultMcpJson,
    private val sessionTtlMs: Long = DEFAULT_SESSION_TTL_MS,
    private val maxActiveSessions: Int = DEFAULT_MAX_ACTIVE_SESSIONS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val activeSessions = ConcurrentHashMap<String, Long>()

    fun activeSessionCount(): Int {
        pruneExpiredSessions(clock())
        return activeSessions.size
    }

    fun closeSession(sessionId: String?): Boolean {
        val clean = sessionId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return activeSessions.remove(clean) != null
    }

    fun clearAllSessions() {
        activeSessions.clear()
    }

    suspend fun handlePost(
        rawBody: String,
        incomingSessionId: String?,
    ): PhoneMcpHttpOutcome {
        val root = try {
            json.parseToJsonElement(rawBody) as? JsonObject
        } catch (t: Throwable) {
            return PhoneMcpHttpOutcome(
                statusCode = 400,
                bodyJson = encodeError(null, PARSE_ERROR, "Invalid JSON payload: ${t.message}"),
            )
        } ?: return PhoneMcpHttpOutcome(
            statusCode = 400,
            bodyJson = encodeError(null, INVALID_REQUEST, "JSON-RPC payload must be a JSON object"),
        )

        val idElement: JsonElement? = root["id"]?.takeUnless { it is JsonNull }
        val method = (root["method"] as? JsonPrimitive)?.contentOrNull?.trim()
        if (method.isNullOrEmpty()) {
            return PhoneMcpHttpOutcome(
                statusCode = 400,
                bodyJson = encodeError(idElement, INVALID_REQUEST, "Missing JSON-RPC method"),
            )
        }
        val params = root["params"] as? JsonObject ?: JsonObject(emptyMap())

        // Notifications (no id) return 202 Accepted per MCP Streamable HTTP spec,
        // but still reject closed/unknown Mcp-Session-Id values with 404.
        if (idElement == null) {
            val sessionCheck = validateSession(incomingSessionId, requireSession = false)
            if (sessionCheck is SessionCheck.Invalid) {
                return PhoneMcpHttpOutcome(
                    statusCode = 404,
                    bodyJson = encodeError(null, SESSION_NOT_FOUND, "Invalid or expired MCP session"),
                    sessionId = null,
                )
            }
            val verifiedSessionId = (sessionCheck as? SessionCheck.Valid)?.sessionId
            return when (method) {
                "notifications/initialized",
                "notifications/cancelled",
                -> PhoneMcpHttpOutcome(statusCode = 202, bodyJson = null, sessionId = verifiedSessionId)

                else -> PhoneMcpHttpOutcome(statusCode = 202, bodyJson = null, sessionId = verifiedSessionId)
            }
        }

        if (method == "initialize") {
            return handleInitialize(idElement, params)
        }

        val requireSession = method == "tools/list" ||
            method == "tools/call" ||
            method == "resources/list" ||
            method == "resources/read"
        val verifiedSessionId = when (val check = validateSession(incomingSessionId, requireSession = requireSession)) {
            is SessionCheck.Valid -> check.sessionId
            SessionCheck.Missing -> return PhoneMcpHttpOutcome(
                statusCode = 400,
                bodyJson = encodeError(
                    idElement,
                    INVALID_REQUEST,
                    "Missing Mcp-Session-Id header; initialize a session first",
                ),
                sessionId = null,
            )

            SessionCheck.Invalid -> return PhoneMcpHttpOutcome(
                statusCode = 404,
                bodyJson = encodeError(idElement, SESSION_NOT_FOUND, "Invalid or expired MCP session"),
                sessionId = null,
            )
        }

        return when (method) {
            "ping" -> PhoneMcpHttpOutcome(
                statusCode = 200,
                bodyJson = encodeResult(idElement, buildJsonObject {}),
                sessionId = verifiedSessionId,
            )

            "tools/list" -> handleToolsList(idElement, verifiedSessionId)
            "tools/call" -> handleToolsCall(idElement, params, verifiedSessionId)
            "resources/list" -> handleResourcesList(idElement, verifiedSessionId)
            "resources/read" -> handleResourcesRead(idElement, params, verifiedSessionId)
            else -> PhoneMcpHttpOutcome(
                statusCode = 200,
                bodyJson = encodeError(idElement, METHOD_NOT_FOUND, "Unsupported MCP method: $method"),
                sessionId = verifiedSessionId,
            )
        }
    }

    private fun handleInitialize(
        id: JsonElement,
        params: JsonObject,
    ): PhoneMcpHttpOutcome {
        val requestedVersion = (params["protocolVersion"] as? JsonPrimitive)?.contentOrNull
            ?.takeIf { it.isNotBlank() }
        val negotiatedVersion = when (requestedVersion) {
            "2024-11-05", "2025-03-26", "2025-06-18" -> requestedVersion
            else -> protocolVersion
        }
        val now = clock()
        pruneExpiredSessions(now)
        val cap = maxActiveSessions.coerceAtLeast(1)
        if (activeSessions.size >= cap) {
            val overflow = activeSessions.size - cap + 1
            activeSessions.entries
                .sortedBy { it.value }
                .take(overflow)
                .forEach { entry -> activeSessions.remove(entry.key, entry.value) }
        }
        val sessionId = UUID.randomUUID().toString()
        activeSessions[sessionId] = now

        val result = buildJsonObject {
            put("protocolVersion", negotiatedVersion)
            put(
                "capabilities",
                buildJsonObject {
                    put(
                        "tools",
                        buildJsonObject {
                            put("listChanged", false)
                        },
                    )
                    if (resourceHandler != null) {
                        put(
                            "resources",
                            buildJsonObject {
                                put("subscribe", false)
                                put("listChanged", false)
                            },
                        )
                    }
                },
            )
            put(
                "serverInfo",
                buildJsonObject {
                    put("name", serverName)
                    put("version", serverVersion)
                },
            )
        }
        return PhoneMcpHttpOutcome(
            statusCode = 200,
            bodyJson = encodeResult(id, result),
            sessionId = sessionId,
        )
    }

    private fun handleToolsList(
        id: JsonElement,
        sessionId: String?,
    ): PhoneMcpHttpOutcome {
        val tools = toolHandler.listTools()
        val result = buildJsonObject {
            put(
                "tools",
                buildJsonArray {
                    tools.forEach { tool ->
                        add(serializeToolDefinition(tool))
                    }
                },
            )
        }
        return PhoneMcpHttpOutcome(
            statusCode = 200,
            bodyJson = encodeResult(id, result),
            sessionId = sessionId,
        )
    }

    private suspend fun handleToolsCall(
        id: JsonElement,
        params: JsonObject,
        sessionId: String?,
    ): PhoneMcpHttpOutcome {
        val toolName = (params["name"] as? JsonPrimitive)?.contentOrNull?.trim()
        if (toolName.isNullOrEmpty()) {
            return PhoneMcpHttpOutcome(
                statusCode = 200,
                bodyJson = encodeError(id, INVALID_PARAMS, "Missing required parameter: name"),
                sessionId = sessionId,
            )
        }
        val arguments = when (val rawArgs = params["arguments"]) {
            null, is JsonNull -> JsonObject(emptyMap())
            is JsonObject -> rawArgs
            else -> {
                return PhoneMcpHttpOutcome(
                    statusCode = 200,
                    bodyJson = encodeError(id, INVALID_PARAMS, "Parameter 'arguments' must be a JSON object"),
                    sessionId = sessionId,
                )
            }
        }

        val knownTools = toolHandler.listTools()
        if (knownTools.none { it.name == toolName }) {
            return PhoneMcpHttpOutcome(
                statusCode = 200,
                bodyJson = encodeError(id, INVALID_PARAMS, "Unknown tool: $toolName"),
                sessionId = sessionId,
            )
        }

        val callResult = try {
            toolHandler.callTool(toolName, arguments, sessionId)
        } catch (ce: CancellationException) {
            currentCoroutineContext().ensureActive()
            return PhoneMcpHttpOutcome(
                statusCode = 200,
                bodyJson = encodeError(
                    id,
                    SERVER_CANCELLED_ERROR,
                    ce.message?.takeIf { it.isNotBlank() } ?: "Tool execution was cancelled by user",
                ),
                sessionId = sessionId,
            )
        } catch (t: Throwable) {
            PhoneMcpToolCallResult(
                textContent = "工具执行异常: ${t.message ?: t.javaClass.simpleName}",
                isError = true,
            )
        }

        val resultPayload = buildJsonObject {
            put(
                "content",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("type", "text")
                            put("text", callResult.textContent)
                        },
                    )
                    callResult.images.forEach { image ->
                        add(
                            buildJsonObject {
                                put("type", "image")
                                put("data", image.base64Data)
                                put("mimeType", image.mimeType)
                            },
                        )
                    }
                },
            )
            put("isError", callResult.isError)
        }
        return PhoneMcpHttpOutcome(
            statusCode = 200,
            bodyJson = encodeResult(id, resultPayload),
            sessionId = sessionId,
        )
    }

    private fun handleResourcesList(
        id: JsonElement,
        sessionId: String?,
    ): PhoneMcpHttpOutcome {
        val resources = resourceHandler?.listResources().orEmpty()
        val result = buildJsonObject {
            put(
                "resources",
                buildJsonArray {
                    resources.forEach { res ->
                        add(
                            buildJsonObject {
                                put("uri", res.uri)
                                put("name", res.name)
                                put("description", res.description)
                                put("mimeType", res.mimeType)
                            },
                        )
                    }
                },
            )
        }
        return PhoneMcpHttpOutcome(
            statusCode = 200,
            bodyJson = encodeResult(id, result),
            sessionId = sessionId,
        )
    }

    private suspend fun handleResourcesRead(
        id: JsonElement,
        params: JsonObject,
        sessionId: String?,
    ): PhoneMcpHttpOutcome {
        val uri = (params["uri"] as? JsonPrimitive)?.contentOrNull?.trim()
        if (uri.isNullOrEmpty()) {
            return PhoneMcpHttpOutcome(
                statusCode = 200,
                bodyJson = encodeError(id, INVALID_PARAMS, "Missing required parameter: uri"),
                sessionId = sessionId,
            )
        }
        val handler = resourceHandler
            ?: return PhoneMcpHttpOutcome(
                statusCode = 200,
                bodyJson = encodeError(id, RESOURCE_NOT_FOUND, "Resources are not enabled on this server"),
                sessionId = sessionId,
            )
        val content = try {
            handler.readResource(uri, sessionId)
        } catch (ce: CancellationException) {
            currentCoroutineContext().ensureActive()
            return PhoneMcpHttpOutcome(
                statusCode = 200,
                bodyJson = encodeError(
                    id,
                    SERVER_CANCELLED_ERROR,
                    ce.message?.takeIf { it.isNotBlank() } ?: "Resource read was cancelled",
                ),
                sessionId = sessionId,
            )
        } catch (t: Throwable) {
            return PhoneMcpHttpOutcome(
                statusCode = 200,
                bodyJson = encodeError(
                    id,
                    RESOURCE_NOT_FOUND,
                    "Failed to read resource '$uri': ${t.message ?: t.javaClass.simpleName}",
                ),
                sessionId = sessionId,
            )
        } ?: return PhoneMcpHttpOutcome(
            statusCode = 200,
            bodyJson = encodeError(id, RESOURCE_NOT_FOUND, "Resource not found: $uri"),
            sessionId = sessionId,
        )

        val result = buildJsonObject {
            put(
                "contents",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("uri", content.uri)
                            put("mimeType", content.mimeType)
                            put("text", content.text)
                        },
                    )
                },
            )
        }
        return PhoneMcpHttpOutcome(
            statusCode = 200,
            bodyJson = encodeResult(id, result),
            sessionId = sessionId,
        )
    }

    private fun serializeToolDefinition(tool: ToolDefinition): JsonObject = buildJsonObject {
        put("name", tool.name)
        put("description", tool.description)
        put("inputSchema", tool.inputSchema)
        put(
            "annotations",
            buildJsonObject {
                put("readOnlyHint", tool.riskHint == ToolRiskHint.READ_ONLY)
                put(
                    "destructiveHint",
                    tool.riskHint == ToolRiskHint.DESTRUCTIVE || tool.riskHint == ToolRiskHint.HUMAN_TAKEOVER,
                )
                put("openWorldHint", false)
            },
        )
    }

    private fun encodeResult(id: JsonElement, result: JsonElement): String =
        json.encodeToString(
            JsonRpcResponse.serializer(),
            JsonRpcResponse(id = id, result = result),
        )

    private fun encodeError(id: JsonElement?, code: Int, message: String): String =
        json.encodeToString(
            JsonRpcResponse.serializer(),
            JsonRpcResponse(id = id, error = JsonRpcError(code = code, message = message)),
        )

    private fun pruneExpiredSessions(nowMs: Long) {
        val ttl = sessionTtlMs.coerceAtLeast(1L)
        activeSessions.entries.removeIf { (_, lastSeen) -> nowMs - lastSeen > ttl }
    }

    private fun validateSession(
        incomingSessionId: String?,
        requireSession: Boolean,
    ): SessionCheck {
        val now = clock()
        pruneExpiredSessions(now)
        val clean = incomingSessionId?.trim()?.takeIf { it.isNotEmpty() }
            ?: return if (requireSession) SessionCheck.Missing else SessionCheck.Valid(null)
        val existing = activeSessions[clean] ?: return SessionCheck.Invalid
        if (now - existing > sessionTtlMs.coerceAtLeast(1L)) {
            activeSessions.remove(clean, existing)
            return SessionCheck.Invalid
        }
        activeSessions[clean] = now
        return SessionCheck.Valid(clean)
    }

    private sealed interface SessionCheck {
        data class Valid(val sessionId: String?) : SessionCheck
        data object Missing : SessionCheck
        data object Invalid : SessionCheck
    }

    companion object {
        const val PARSE_ERROR = -32700
        const val INVALID_REQUEST = -32600
        const val METHOD_NOT_FOUND = -32601
        const val INVALID_PARAMS = -32602
        const val SESSION_NOT_FOUND = -32000
        const val SERVER_CANCELLED_ERROR = -32001
        const val RESOURCE_NOT_FOUND = -32002
        const val DEFAULT_SESSION_TTL_MS = 2L * 60L * 60L * 1000L
        const val DEFAULT_MAX_ACTIVE_SESSIONS = 64
    }
}
