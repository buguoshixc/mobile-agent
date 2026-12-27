package com.mobileagent.core.agent

import com.mobileagent.core.model.ToolDefinition
import com.mobileagent.core.model.ToolNamespace
import java.util.concurrent.ConcurrentHashMap

class ToolRegistry {
    private val tools = ConcurrentHashMap<String, AgentTool>()
    private val mutationLock = Any()

    fun register(tool: AgentTool) {
        synchronized(mutationLock) {
            tools[tool.definition.name] = tool
        }
    }

    fun registerAll(newTools: Collection<AgentTool>) {
        synchronized(mutationLock) {
            for (tool in newTools) {
                tools[tool.definition.name] = tool
            }
        }
    }

    fun replaceServerTools(serverId: String, newTools: Collection<AgentTool>) {
        val expectedPrefix = ToolNamespace.mcpToolName(serverId, "")
        val normalized = newTools.map { tool ->
            if (tool.definition.name.startsWith(expectedPrefix) && tool.definition.serverId == serverId) {
                tool
            } else {
                val canonical = ToolNamespace.mcpToolName(serverId, tool.definition.originalName)
                object : AgentTool by tool {
                    override val definition: ToolDefinition = tool.definition.copy(
                        name = canonical,
                        serverId = serverId,
                    )
                }
            }
        }
        val newNames = normalized.mapTo(HashSet(normalized.size)) { it.definition.name }
        synchronized(mutationLock) {
            // Upsert replacements first so concurrent readers never observe a transient empty gap.
            for (tool in normalized) {
                tools[tool.definition.name] = tool
            }
            val obsoleteKeys = tools.values
                .filter { it.definition.serverId == serverId && it.definition.name !in newNames }
                .map { it.definition.name }
            obsoleteKeys.forEach { tools.remove(it) }
        }
    }

    fun unregister(name: String) {
        synchronized(mutationLock) {
            tools.remove(name)
        }
    }

    fun unregisterServer(serverId: String) {
        synchronized(mutationLock) {
            val keysToRemove = tools.values
                .filter { it.definition.serverId == serverId }
                .map { it.definition.name }
            keysToRemove.forEach { tools.remove(it) }
        }
    }

    fun clear() {
        synchronized(mutationLock) {
            tools.clear()
        }
    }

    fun getTool(name: String): AgentTool? = tools[name]

    fun listDefinitions(serverIdsFilter: Set<String>? = null): List<ToolDefinition> =
        tools.values
            .asSequence()
            .filter { tool ->
                val sid = tool.definition.serverId
                serverIdsFilter == null || sid == null || sid in serverIdsFilter
            }
            .map { it.definition }
            .sortedBy { it.name }
            .toList()

    fun size(): Int = tools.size
}
