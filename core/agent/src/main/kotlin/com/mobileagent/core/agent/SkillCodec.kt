package com.mobileagent.core.agent

import com.mobileagent.core.model.MacroPlan
import com.mobileagent.core.model.SkillBundle
import com.mobileagent.core.model.SkillDefinition
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * Lossless JSON and community-friendly Markdown (YAML-style frontmatter + optional fenced
 * `mobile-agent-macro` block) serializer/parser for [SkillDefinition] packages.
 */
object SkillCodec {
    private val prettyJson = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private val compactJson = Json {
        prettyPrint = false
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private const val MACRO_FENCE_START = "```mobile-agent-macro"
    private const val FENCE_END = "```"
    private const val MULTI_DOC_DELIMITER = "\n===MOBILE_AGENT_SKILL===\n"

    fun encodeSkillToJson(skill: SkillDefinition): String =
        prettyJson.encodeToString(SkillDefinition.serializer(), skill)

    fun encodeBundleToJson(skills: List<SkillDefinition>): String =
        prettyJson.encodeToString(SkillBundle.serializer(), SkillBundle(skills = skills))

    fun decodeFromJson(rawJson: String): Result<List<SkillDefinition>> = runCatching {
        val trimmed = rawJson.trim()
        require(trimmed.isNotEmpty()) { "导入内容为空" }
        val parsed = runCatching {
            compactJson.decodeFromString(SkillBundle.serializer(), trimmed).skills
        }.getOrElse {
            listOf(compactJson.decodeFromString(SkillDefinition.serializer(), trimmed))
        }
        val normalized = parsed.mapNotNull(::normalizeSkill)
        require(normalized.isNotEmpty()) { "未解析到有效的 Skill 定义" }
        normalized
    }

    fun encodeSkillToMarkdown(skill: SkillDefinition): String = buildString {
        appendLine("---")
        appendLine("id: ${sanitizeFrontmatterScalar(skill.id)}")
        appendLine("name: ${sanitizeFrontmatterScalar(skill.name)}")
        if (skill.description.isNotBlank()) {
            appendLine("description: ${sanitizeFrontmatterScalar(skill.description)}")
        }
        if (skill.triggerKeywords.isNotEmpty()) {
            appendLine("triggers: ${skill.triggerKeywords.joinToString(", ") { sanitizeFrontmatterScalar(it) }}")
        }
        if (skill.packageNames.isNotEmpty()) {
            appendLine("packages: ${skill.packageNames.joinToString(", ") { sanitizeFrontmatterScalar(it) }}")
        }
        if (skill.mcpTools.isNotEmpty()) {
            appendLine("mcp_tools: ${skill.mcpTools.joinToString(", ") { sanitizeFrontmatterScalar(it) }}")
        }
        appendLine("enabled: ${skill.enabled}")
        appendLine("---")
        val body = skill.instructionsMarkdown.trim()
        if (body.isNotEmpty()) {
            appendLine()
            appendLine(body)
        }
        skill.macroPlan?.let { plan ->
            appendLine()
            appendLine(MACRO_FENCE_START)
            appendLine(prettyJson.encodeToString(MacroPlan.serializer(), plan))
            appendLine(FENCE_END)
        }
    }.trimEnd() + "\n"

    fun encodeSkillsToMarkdown(skills: List<SkillDefinition>): String =
        skills.joinToString(MULTI_DOC_DELIMITER) { encodeSkillToMarkdown(it).trimEnd() } + "\n"

    fun decodeFromMarkdown(rawMarkdown: String): Result<List<SkillDefinition>> = runCatching {
        val trimmed = rawMarkdown.trim()
        require(trimmed.isNotEmpty()) { "Markdown 导入内容为空" }
        val docs = trimmed.split(Regex("\\r?\\n===MOBILE_AGENT_SKILL===\\r?\\n"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val skills = docs.map { parseSingleMarkdownSkill(it) }
        require(skills.isNotEmpty()) { "未解析到有效的 Markdown Skill" }
        skills
    }

    /**
     * Auto-detects JSON (single Skill or SkillBundle) vs Markdown frontmatter format.
     */
    fun importAuto(rawText: String): Result<List<SkillDefinition>> {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("导入内容为空"))
        }
        return if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            decodeFromJson(trimmed)
        } else {
            decodeFromMarkdown(trimmed)
        }
    }

    private fun parseSingleMarkdownSkill(raw: String): SkillDefinition {
        val lines = raw.replace("\r\n", "\n").split("\n")
        val metadata = LinkedHashMap<String, String>()
        var bodyStartIndex = 0

        if (lines.firstOrNull()?.trim() == "---") {
            val closingIdx = lines.drop(1).indexOfFirst { it.trim() == "---" }
            if (closingIdx >= 0) {
                val headerLines = lines.subList(1, closingIdx + 1)
                for (line in headerLines) {
                    val colonIdx = line.indexOf(':')
                    if (colonIdx <= 0) continue
                    val key = line.substring(0, colonIdx).trim().lowercase()
                    val value = line.substring(colonIdx + 1).trim().trim('"', '\'')
                    if (key.isNotEmpty()) {
                        metadata[key] = value
                    }
                }
                bodyStartIndex = closingIdx + 2
            }
        }

        val rawBody = lines.drop(bodyStartIndex).joinToString("\n").trim()
        var macroPlan: MacroPlan? = null
        val cleanedBody = extractMacroFence(rawBody) { macroJson ->
            macroPlan = runCatching {
                compactJson.decodeFromString(MacroPlan.serializer(), macroJson)
            }.getOrNull()
        }

        val headingTitle = cleanedBody.lineSequence()
            .firstOrNull { it.trimStart().startsWith("#") }
            ?.trimStart('#', ' ')
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

        val name = metadata["name"]?.takeIf { it.isNotBlank() }
            ?: headingTitle
            ?: error("Markdown Skill 缺少 name 字段或标题")

        val now = System.currentTimeMillis()
        return SkillDefinition(
            id = metadata["id"]?.takeIf { it.isNotBlank() } ?: "skill_${UUID.randomUUID()}",
            name = name,
            description = metadata["description"].orEmpty(),
            triggerKeywords = parseCsvList(metadata["triggers"] ?: metadata["trigger_keywords"]),
            packageNames = parseCsvList(metadata["packages"] ?: metadata["package_names"]),
            instructionsMarkdown = cleanedBody.trim(),
            mcpTools = parseCsvList(metadata["mcp_tools"] ?: metadata["tools"]),
            macroPlan = macroPlan,
            enabled = metadata["enabled"]?.toBooleanStrictOrNull() ?: true,
            createdAt = now,
            updatedAt = now,
        )
    }

    private fun extractMacroFence(
        body: String,
        onMacroJson: (String) -> Unit,
    ): String {
        val startIdx = body.indexOf(MACRO_FENCE_START)
        if (startIdx < 0) return body
        val contentStart = body.indexOf('\n', startIdx)
        if (contentStart < 0) return body
        // Locate the first standalone closing ``` fence line so triple backticks embedded inside
        // JSON string values (where newlines are escaped as \n) never truncate the macro payload,
        // and any subsequent Markdown code fences remain untouched.
        val afterStart = body.substring(contentStart + 1)
        val closingMatch = CLOSING_FENCE_LINE_REGEX.find(afterStart) ?: return body
        val endIdx = contentStart + 1 + closingMatch.range.first
        val endAfterFence = contentStart + 1 + closingMatch.range.last + 1
        val macroJson = body.substring(contentStart + 1, endIdx).trim()
        if (macroJson.isNotEmpty()) {
            onMacroJson(macroJson)
        }
        val before = body.substring(0, startIdx).trimEnd()
        val after = body.substring(endAfterFence).trimStart()
        return listOf(before, after).filter { it.isNotEmpty() }.joinToString("\n\n")
    }

    private fun sanitizeFrontmatterScalar(value: String): String =
        value.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ').trim()

    private val CLOSING_FENCE_LINE_REGEX = Regex("""(?m)^```[ \t]*$""")

    private fun parseCsvList(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        val cleaned = raw.trim().removePrefix("[").removeSuffix("]")
        return cleaned.split(Regex("[,，、|]"))
            .map { it.trim().trim('"', '\'') }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    private fun normalizeSkill(skill: SkillDefinition): SkillDefinition? {
        val name = skill.name.trim()
        if (name.isEmpty()) return null
        return skill.copy(
            id = skill.id.trim().ifEmpty { "skill_${UUID.randomUUID()}" },
            name = name,
            description = skill.description.trim(),
            triggerKeywords = skill.triggerKeywords.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            packageNames = skill.packageNames.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            mcpTools = skill.mcpTools.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            instructionsMarkdown = skill.instructionsMarkdown.trim(),
        )
    }
}
