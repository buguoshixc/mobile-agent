package com.mobileagent.core.agent

import com.mobileagent.core.model.ToolDefinition
import com.mobileagent.core.model.ToolNamespace
import java.util.concurrent.ConcurrentHashMap

class ToolRegistry {
    private val tools = ConcurrentHashMap<String, AgentTool>()

    fun register(tool: AgentTool) {
        tools[tool.definition.name] = tool
    }

    fun registerAll(newTools: Collection<AgentTool>) {
        for (tool in newTools) {
            tools[tool.definition.name] = tool
        }
    }

    fun replaceServerTools(serverId: String, newTools: Collection<AgentTool>) {
        unregisterServer(serverId)
        for (tool in newTools) {
            val expectedPrefix = ToolNamespace.mcpToolName(serverId, "")
            val normalizedTool = if (tool.definition.name.startsWith(expectedPrefix)) {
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
            tools[normalizedTool.definition.name] = normalizedTool
        }
    }

    fun unregister(name: String) {
        tools.remove(name)
    }

    fun unregisterServer(serverId: String) {
        val keysToRemove = tools.values
            .filter { it.definition.serverId == serverId }
            .map { it.definition.name }
        keysToRemove.forEach { tools.remove(it) }
    }

    fun clear() {
        tools.clear()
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
