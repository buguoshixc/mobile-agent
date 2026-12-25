package com.mobileagent.core.data.repository

import com.mobileagent.core.data.local.McpServerDao
import com.mobileagent.core.data.local.McpToolDao
import com.mobileagent.core.data.local.toEntity
import com.mobileagent.core.data.local.toModel
import com.mobileagent.core.model.McpAuthType
import com.mobileagent.core.model.McpServerConfig
import com.mobileagent.core.model.McpToolConfig
import com.mobileagent.core.model.SecretKeys
import com.mobileagent.core.model.SecretStore
import com.mobileagent.core.model.ToolRiskOverride
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class McpConfigRepository(
    private val serverDao: McpServerDao,
    private val toolDao: McpToolDao,
    private val secretStore: SecretStore,
) {
    fun observeServers(): Flow<List<McpServerConfig>> =
        serverDao.observeAll().map { list -> list.map { it.toModel() } }

    fun observeAllTools(): Flow<List<McpToolConfig>> =
        toolDao.observeAll().map { list -> list.map { it.toModel() } }

    fun observeToolsByServer(serverId: String): Flow<List<McpToolConfig>> =
        toolDao.observeByServer(serverId).map { list -> list.map { it.toModel() } }

    suspend fun getAllServers(): List<McpServerConfig> =
        serverDao.getAll().map { it.toModel() }

    suspend fun getToolsByServer(serverId: String): List<McpToolConfig> =
        toolDao.getByServer(serverId).map { it.toModel() }

    suspend fun saveServer(
        config: McpServerConfig,
        bearerToken: String? = null,
        customHeaders: Map<String, String>? = null,
    ) {
        serverDao.upsert(config.copy(updatedAt = System.currentTimeMillis()).toEntity())
        when (config.authType) {
            McpAuthType.NONE -> {
                secretStore.removeSecret(SecretKeys.mcpBearerToken(config.id))
                secretStore.removeHeaders(SecretKeys.mcpHeaders(config.id))
            }

            McpAuthType.BEARER -> {
                if (bearerToken != null) {
                    secretStore.putSecret(SecretKeys.mcpBearerToken(config.id), bearerToken.trim())
                }
                secretStore.removeHeaders(SecretKeys.mcpHeaders(config.id))
            }

            McpAuthType.CUSTOM_HEADERS -> {
                secretStore.removeSecret(SecretKeys.mcpBearerToken(config.id))
                if (customHeaders != null) {
                    secretStore.putHeaders(SecretKeys.mcpHeaders(config.id), customHeaders)
                }
            }
        }
    }

    suspend fun getBearerToken(serverId: String): String =
        secretStore.getSecret(SecretKeys.mcpBearerToken(serverId)).orEmpty()

    suspend fun getCustomHeaders(serverId: String): Map<String, String> =
        secretStore.getHeaders(SecretKeys.mcpHeaders(serverId))

    suspend fun setServerEnabled(serverId: String, enabled: Boolean) {
        serverDao.setEnabled(serverId, enabled, System.currentTimeMillis())
    }

    suspend fun updateServerStatus(serverId: String, latencyMs: Long?, error: String?) {
        serverDao.updateStatus(serverId, latencyMs, error, System.currentTimeMillis())
    }

    suspend fun deleteServer(serverId: String) {
        serverDao.deleteById(serverId)
        secretStore.removeSecret(SecretKeys.mcpBearerToken(serverId))
        secretStore.removeHeaders(SecretKeys.mcpHeaders(serverId))
    }

    /**
     * 刷新工具列表时保留用户对单个工具设置的启停开关与风险覆盖标记。
     */
    suspend fun replaceServerToolsPreservingOverrides(
        serverId: String,
        freshTools: List<McpToolConfig>,
    ) {
        val existingByName = toolDao.getByServer(serverId).associateBy { it.toolName }
        val merged = freshTools.map { fresh ->
            val old = existingByName[fresh.toolName]
            if (old != null) {
                fresh.copy(
                    enabled = old.enabled,
                    riskOverride = runCatching { ToolRiskOverride.valueOf(old.riskOverride) }
                        .getOrDefault(ToolRiskOverride.AUTO),
                )
            } else {
                fresh
            }
        }
        toolDao.deleteByServer(serverId)
        if (merged.isNotEmpty()) {
            toolDao.upsertAll(merged.map { it.toEntity() })
        }
    }

    suspend fun setToolEnabled(serverId: String, toolName: String, enabled: Boolean) {
        toolDao.setEnabled(serverId, toolName, enabled)
    }

    suspend fun setToolRiskOverride(serverId: String, toolName: String, override: ToolRiskOverride) {
        toolDao.setRiskOverride(serverId, toolName, override.name)
    }
}
