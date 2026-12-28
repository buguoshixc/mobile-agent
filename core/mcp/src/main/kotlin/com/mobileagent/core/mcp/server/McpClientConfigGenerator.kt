package com.mobileagent.core.mcp.server

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Generates ready-to-paste Streamable HTTP MCP client configuration JSON for desktop agents
 * (Claude Code, Cursor, Antigravity, etc.).
 */
object McpClientConfigGenerator {
    private val prettyJson = Json { prettyPrint = true }

    fun adbForwardCommand(port: Int): String = "adb forward tcp:$port tcp:$port"

    fun generateClientConfigJson(
        lanIp: String,
        port: Int,
        bearerToken: String,
        serverKey: String = "mobile-agent-phone",
    ): String {
        val host = lanIp.trim().ifEmpty { "192.168.1.100" }
        val url = "http://$host:$port${KtorPhoneMcpServer.MCP_PATH}"
        val root = buildJsonObject {
            put(
                "mcpServers",
                buildJsonObject {
                    put(
                        serverKey,
                        buildJsonObject {
                            put("type", "http")
                            put("url", url)
                            put(
                                "headers",
                                buildJsonObject {
                                    put("Authorization", "Bearer $bearerToken")
                                },
                            )
                        },
                    )
                },
            )
        }
        return prettyJson.encodeToString(JsonObject.serializer(), root)
    }
}
