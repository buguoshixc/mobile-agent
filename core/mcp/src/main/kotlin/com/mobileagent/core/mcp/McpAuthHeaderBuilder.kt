package com.mobileagent.core.mcp

import com.mobileagent.core.model.McpAuthType
import com.mobileagent.core.model.McpServerConfig
import com.mobileagent.core.model.SecretKeys
import com.mobileagent.core.model.SecretStore

object McpAuthHeaderBuilder {
    suspend fun buildHeaders(config: McpServerConfig, secretStore: SecretStore): Map<String, String> =
        when (config.authType) {
            McpAuthType.NONE -> emptyMap()
            McpAuthType.BEARER -> {
                val token = secretStore.getSecret(SecretKeys.mcpBearerToken(config.id))?.trim()
                if (token.isNullOrBlank()) emptyMap() else mapOf("Authorization" to "Bearer $token")
            }
            McpAuthType.CUSTOM_HEADERS -> secretStore.getHeaders(SecretKeys.mcpHeaders(config.id))
        }
}
