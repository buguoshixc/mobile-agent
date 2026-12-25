package com.mobileagent.core.mcp.server

import com.mobileagent.core.mcp.DefaultMcpJson
import com.mobileagent.core.mcp.JsonRpcError
import com.mobileagent.core.mcp.JsonRpcResponse
import com.mobileagent.core.model.ToolDefinition
import com.mobileagent.core.model.ToolRiskHint
import kotlinx.coroutines.CancellationException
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
 * Exposes `initialize`, `notifications/initialized`, `ping`, `tools/list`, and `tools/call`.
 */
class PhoneMcpJsonRpcHandler(
    private val toolHandler: PhoneMcpToolHandler,
    private val serverName: String = "mobile-agent-phone",
    private val serverVersion: String = "0.2.0",
    private val protocolVersion: String = "2025-03-26",
    private val json: Json = DefaultMcpJson,
) {
    private val activeSessions = ConcurrentHashMap.newKeySet<String>()

    fun activeSessionCount(): Int = activeSessions.size

    fun closeSession(sessionId: String?): Boolean {
        val clean = sessionId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return activeSessions.remove(clean)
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

        // Notifications (no id) return 202 Accepted per MCP Streamable HTTP spec.
        if (idElement == null) {
            return when (method) {
                "notifications/initialized",
                "notifications/cancelled",
                -> PhoneMcpHttpOutcome(statusCode = 202, bodyJson = null, sessionId = incomingSessionId)

                else -> PhoneMcpHttpOutcome(statusCode = 202, bodyJson = null, sessionId = incomingSessionId)
            }
        }

        return when (method) {
            "initialize" -> handleInitialize(idElement, params)
            "ping" -> PhoneMcpHttpOutcome(
                statusCode = 200,
                bodyJson = encodeResult(idElement, buildJsonObject {}),
                sessionId = incomingSessionId,
            )

            "tools/list" -> handleToolsList(idElement, incomingSessionId)
            "tools/call" -> handleToolsCall(idElement, params, incomingSessionId)
            else -> PhoneMcpHttpOutcome(
                statusCode = 200,
                bodyJson = encodeError(idElement, METHOD_NOT_FOUND, "Unsupported MCP method: $method"),
                sessionId = incomingSessionId,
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
        val sessionId = UUID.randomUUID().toString()
        activeSessions.add(sessionId)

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

    companion object {
        const val PARSE_ERROR = -32700
        const val INVALID_REQUEST = -32600
        const val METHOD_NOT_FOUND = -32601
        const val INVALID_PARAMS = -32602
        const val SERVER_CANCELLED_ERROR = -32001
    }
}
