package com.mobileagent.core.data.repository

import com.mobileagent.core.data.local.McpServerDao
import com.mobileagent.core.data.local.McpServerEntity
import com.mobileagent.core.data.local.McpToolDao
import com.mobileagent.core.data.local.McpToolEntity
import com.mobileagent.core.data.local.ModelProfileDao
import com.mobileagent.core.data.local.ModelProfileEntity
import com.mobileagent.core.model.InMemorySecretStore
import com.mobileagent.core.model.McpToolConfig
import com.mobileagent.core.model.ModelProfile
import com.mobileagent.core.model.ProviderType
import com.mobileagent.core.model.ToolRiskHint
import com.mobileagent.core.model.ToolRiskOverride
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreDataRepositoriesTest {

    private class FakeMcpServerDao : McpServerDao {
        private val items = MutableStateFlow<Map<String, McpServerEntity>>(emptyMap())
        override fun observeAll(): Flow<List<McpServerEntity>> = items.map { it.values.toList() }
        override suspend fun getAll(): List<McpServerEntity> = items.value.values.toList()
        override suspend fun getById(id: String): McpServerEntity? = items.value[id]
        override suspend fun upsert(entity: McpServerEntity) {
            items.value = items.value + (entity.id to entity)
        }

        override suspend fun setEnabled(id: String, enabled: Boolean, updatedAt: Long) {
            items.value[id]?.let { upsert(it.copy(enabled = enabled, updatedAt = updatedAt)) }
        }

        override suspend fun updateStatus(id: String, latencyMs: Long?, lastError: String?, updatedAt: Long) {
            items.value[id]?.let {
                upsert(it.copy(lastLatencyMs = latencyMs, lastError = lastError, updatedAt = updatedAt))
            }
        }

        override suspend fun deleteById(id: String) {
            items.value = items.value - id
        }
    }

    private class FakeMcpToolDao : McpToolDao {
        private val items = MutableStateFlow<Map<Pair<String, String>, McpToolEntity>>(emptyMap())
        override fun observeAll(): Flow<List<McpToolEntity>> = items.map { it.values.toList() }
        override fun observeByServer(serverId: String): Flow<List<McpToolEntity>> =
            items.map { map -> map.values.filter { it.serverId == serverId } }

        override suspend fun getByServer(serverId: String): List<McpToolEntity> =
            items.value.values.filter { it.serverId == serverId }

        override suspend fun upsertAll(entities: List<McpToolEntity>) {
            val next = items.value.toMutableMap()
            entities.forEach { next[it.serverId to it.toolName] = it }
            items.value = next
        }

        override suspend fun setEnabled(serverId: String, toolName: String, enabled: Boolean) {
            val key = serverId to toolName
            items.value[key]?.let { items.value = items.value + (key to it.copy(enabled = enabled)) }
        }

        override suspend fun setRiskOverride(serverId: String, toolName: String, riskOverride: String) {
            val key = serverId to toolName
            items.value[key]?.let { items.value = items.value + (key to it.copy(riskOverride = riskOverride)) }
        }

        override suspend fun deleteByServer(serverId: String) {
            items.value = items.value.filterKeys { it.first != serverId }
        }
    }

    private class FakeModelProfileDao : ModelProfileDao {
        private val items = MutableStateFlow<LinkedHashMap<String, ModelProfileEntity>>(LinkedHashMap())
        override fun observeAll(): Flow<List<ModelProfileEntity>> = items.map { it.values.toList() }
        override suspend fun getAll(): List<ModelProfileEntity> = items.value.values.toList()
        override suspend fun getById(id: String): ModelProfileEntity? = items.value[id]
        override suspend fun upsert(entity: ModelProfileEntity) {
            val next = LinkedHashMap(items.value)
            next[entity.id] = entity
            items.value = next
        }

        override suspend fun clearDefaultPlanner() {
            val next = LinkedHashMap<String, ModelProfileEntity>()
            items.value.forEach { (k, v) -> next[k] = v.copy(isDefaultPlanner = false) }
            items.value = next
        }

        override suspend fun markDefaultPlanner(id: String, updatedAt: Long) {
            val current = items.value[id] ?: return
            upsert(current.copy(isDefaultPlanner = true, updatedAt = updatedAt))
        }

        override suspend fun clearDefaultVision() {
            val next = LinkedHashMap<String, ModelProfileEntity>()
            items.value.forEach { (k, v) -> next[k] = v.copy(isDefaultVision = false) }
            items.value = next
        }

        override suspend fun markDefaultVision(id: String, updatedAt: Long) {
            val current = items.value[id] ?: return
            upsert(current.copy(isDefaultVision = true, updatedAt = updatedAt))
        }

        override suspend fun deleteById(id: String) {
            val next = LinkedHashMap(items.value)
            next.remove(id)
            items.value = next
        }
    }

    @Test
    fun mcpConfigRepositoryPreservesToolEnabledAndRiskOverrideAtomically() = runTest {
        val serverDao = FakeMcpServerDao()
        val toolDao = FakeMcpToolDao()
        val repo = McpConfigRepository(serverDao, toolDao, InMemorySecretStore())

        repo.replaceServerToolsPreservingOverrides(
            serverId = "srv1",
            freshTools = listOf(
                McpToolConfig(serverId = "srv1", toolName = "delete_item", derivedRiskHint = ToolRiskHint.DESTRUCTIVE),
                McpToolConfig(serverId = "srv1", toolName = "stale_tool", derivedRiskHint = ToolRiskHint.READ_ONLY),
            ),
        )
        repo.setToolEnabled("srv1", "delete_item", enabled = false)
        repo.setToolRiskOverride("srv1", "delete_item", ToolRiskOverride.ALWAYS_CONFIRM)

        repo.replaceServerToolsPreservingOverrides(
            serverId = "srv1",
            freshTools = listOf(
                McpToolConfig(
                    serverId = "srv1",
                    toolName = "delete_item",
                    description = "Updated description",
                    derivedRiskHint = ToolRiskHint.MUTATING,
                ),
                McpToolConfig(serverId = "srv1", toolName = "new_tool", derivedRiskHint = ToolRiskHint.READ_ONLY),
            ),
        )

        val tools = repo.getToolsByServer("srv1").associateBy { it.toolName }
        assertEquals(setOf("delete_item", "new_tool"), tools.keys)
        val preserved = tools.getValue("delete_item")
        assertFalse(preserved.enabled)
        assertEquals(ToolRiskOverride.ALWAYS_CONFIRM, preserved.riskOverride)
        assertEquals("Updated description", preserved.description)
    }

    @Test
    fun modelProfileRepositoryEnforcesSingleDefaultsVisionSupportAndReassignsOnDelete() = runTest {
        val dao = FakeModelProfileDao()
        val secrets = InMemorySecretStore()
        val repo = ModelProfileRepository(dao, secrets)

        val textOnly = ModelProfile(
            id = "p-text",
            name = "DeepSeek",
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://api.deepseek.com/v1",
            modelId = "deepseek-chat",
            supportsVision = false,
            isDefaultPlanner = false,
            isDefaultVision = true, // Must be coerced to false because supportsVision=false
        )
        repo.saveProfile(textOnly, apiKey = "sk-ds")

        val savedText = repo.getAllProfiles().single()
        assertTrue("First profile becomes default planner", savedText.isDefaultPlanner)
        assertFalse("Non-vision profile must never become default vision", savedText.isDefaultVision)

        val visionModel = ModelProfile(
            id = "p-vis",
            name = "Vision",
            providerType = ProviderType.GEMINI_NATIVE,
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            modelId = "gemini-2.5-flash",
            supportsVision = true,
            isDefaultVision = true,
        )
        repo.saveProfile(visionModel, apiKey = "AIza-vis")

        // Attempting to set non-vision profile as default vision must not wipe existing vision default
        repo.setDefaultVision("p-text")
        val routingBeforeDelete = repo.resolveRoutingConfig()!!
        assertEquals("p-text", routingBeforeDelete.planner.profile.id)
        assertEquals("p-vis", routingBeforeDelete.vision?.profile?.id)

        // Deleting default planner reassigns remaining profile as default planner and removes secrets
        repo.deleteProfile("p-text")
        assertEquals("", repo.getApiKey("p-text"))
        val routingAfterDelete = repo.resolveRoutingConfig()!!
        assertEquals("p-vis", routingAfterDelete.planner.profile.id)

        // Clearing vision default works cleanly
        repo.setDefaultVision(null)
        assertNull(repo.resolveRoutingConfig()?.vision)
    }
}
