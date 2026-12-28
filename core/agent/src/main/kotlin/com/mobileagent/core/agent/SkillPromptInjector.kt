package com.mobileagent.core.agent

import com.mobileagent.core.model.SkillDefinition

data class MacroTriggerMatch(
    val skill: SkillDefinition,
    val extractedParameters: Map<String, String> = emptyMap(),
)

/**
 * Selects enabled [SkillDefinition] entries on demand based on active foreground package names
 * and conversation trigger keywords, keeping System Prompt context focused and token-efficient.
 */
object SkillPromptInjector {

    fun matchRelevantSkills(
        skills: List<SkillDefinition>,
        foregroundPackage: String?,
        conversationTexts: List<String>,
        alreadyInjectedIds: Set<String> = emptySet(),
    ): List<SkillDefinition> {
        val normalizedForeground = foregroundPackage?.trim()?.takeIf { it.isNotEmpty() }
        val normalizedTexts = conversationTexts.filter { it.isNotBlank() }
        return skills.filter { skill ->
            skill.enabled &&
                skill.id !in alreadyInjectedIds &&
                matchesSkill(skill, normalizedForeground, normalizedTexts)
        }
    }

    /**
     * Finds the highest-priority enabled skill with an attached deterministic [MacroPlan]
     * matching [userText] (by trigger keyword or skill name).
     */
    fun findMatchingMacroSkill(
        skills: List<SkillDefinition>,
        userText: String,
    ): SkillDefinition? = findMatchingMacroSkillWithParams(skills, userText)?.skill

    /**
     * Finds the best matching macro skill and extracts inline template parameters if the user
     * invoked a parameterized macro with trailing arguments (e.g. `"美团搜索 霸王茶姬"` or
     * `"发消息 收件人=张三 内容=你好"`).
     */
    fun findMatchingMacroSkillWithParams(
        skills: List<SkillDefinition>,
        userText: String,
    ): MacroTriggerMatch? {
        val normalizedInput = userText.trim()
        if (normalizedInput.isEmpty()) return null

        var bestSkill: SkillDefinition? = null
        var bestScore = 0
        var bestMatchedTrigger: String? = null
        for (skill in skills) {
            if (!skill.enabled || !skill.hasMacro) continue
            val (score, trigger) = matchScoreAndTrigger(skill, normalizedInput)
            if (score > bestScore) {
                bestScore = score
                bestSkill = skill
                bestMatchedTrigger = trigger
            }
        }
        val matched = bestSkill ?: return null
        val params = extractInlineParameters(
            skill = matched,
            matchedTrigger = bestMatchedTrigger,
            userText = normalizedInput,
        )
        return MacroTriggerMatch(skill = matched, extractedParameters = params)
    }

    fun renderSkillsBlock(
        skills: List<SkillDefinition>,
        foregroundPackage: String? = null,
    ): String? {
        if (skills.isEmpty()) return null
        val rendered = skills.mapNotNull(::renderSkillEntry)
        if (rendered.isEmpty()) return null
        return buildString {
            appendLine("<active_skills>")
            val pkg = foregroundPackage?.trim()?.takeIf { it.isNotEmpty() }
            if (pkg != null) {
                appendLine("当前关联前台应用: $pkg")
            }
            appendLine(rendered.joinToString("\n\n"))
            append("</active_skills>")
        }
    }

    private fun matchesSkill(
        skill: SkillDefinition,
        foregroundPackage: String?,
        conversationTexts: List<String>,
    ): Boolean {
        if (foregroundPackage != null &&
            skill.packageNames.any { it.equals(foregroundPackage, ignoreCase = true) }
        ) {
            return true
        }
        if (conversationTexts.isEmpty()) return false
        if (skill.packageNames.any { pkg ->
                pkg.isNotBlank() && conversationTexts.any { it.contains(pkg, ignoreCase = true) }
            }
        ) {
            return true
        }
        if (skill.triggerKeywords.any { kw ->
                kw.isNotBlank() && conversationTexts.any { it.contains(kw, ignoreCase = true) }
            }
        ) {
            return true
        }
        val cleanName = skill.name.trim()
        if (cleanName.length >= 2 && conversationTexts.any { it.contains(cleanName, ignoreCase = true) }) {
            return true
        }
        return false
    }

    private fun matchScoreAndTrigger(skill: SkillDefinition, userText: String): Pair<Int, String?> {
        var bestScore = 0
        var bestTrigger: String? = null
        val cleanName = skill.name.trim()
        if (cleanName.equals(userText, ignoreCase = true)) {
            return (10_000 + cleanName.length) to cleanName
        }
        for (kw in skill.triggerKeywords) {
            val clean = kw.trim()
            if (clean.isEmpty()) continue
            val candidateScore = when {
                clean.equals(userText, ignoreCase = true) -> 9_000 + clean.length
                userText.startsWith(clean, ignoreCase = true) -> 4_000 + clean.length
                userText.contains(clean, ignoreCase = true) -> 1_000 + clean.length
                else -> 0
            }
            if (candidateScore > bestScore) {
                bestScore = candidateScore
                bestTrigger = clean
            }
        }
        if (cleanName.length >= 2) {
            val nameScore = when {
                userText.startsWith(cleanName, ignoreCase = true) -> 3_500 + cleanName.length
                userText.contains(cleanName, ignoreCase = true) -> 500 + cleanName.length
                else -> 0
            }
            if (nameScore > bestScore) {
                bestScore = nameScore
                bestTrigger = cleanName
            }
        }
        return bestScore to bestTrigger
    }

    private fun extractInlineParameters(
        skill: SkillDefinition,
        matchedTrigger: String?,
        userText: String,
    ): Map<String, String> {
        val parameters = skill.macroPlan?.parameters.orEmpty()
        if (parameters.isEmpty()) return emptyMap()
        val trigger = matchedTrigger?.takeIf { it.isNotEmpty() } ?: return emptyMap()

        val triggerIdx = userText.indexOf(trigger, ignoreCase = true)
        if (triggerIdx < 0) return emptyMap()
        val trailing = userText.substring(triggerIdx + trigger.length)
            .trim()
            .trimStart(':', '：', '-', '—', ',', '，')
            .trim()
        if (trailing.isEmpty()) return emptyMap()

        val result = LinkedHashMap<String, String>()
        val keyValuePattern = Regex("""([^\s=:：=]+)\s*[=:：]\s*("([^"]*)"|'([^']*)'|(\S+))""")
        val matches = keyValuePattern.findAll(trailing).toList()
        if (matches.isNotEmpty()) {
            for (match in matches) {
                val rawKey = match.groupValues[1].trim()
                val rawVal = match.groupValues[3].ifEmpty {
                    match.groupValues[4].ifEmpty { match.groupValues[5] }
                }.trim()
                if (rawVal.isEmpty()) continue
                val param = parameters.firstOrNull {
                    it.key.equals(rawKey, ignoreCase = true) ||
                        it.label.equals(rawKey, ignoreCase = true)
                }
                if (param != null) {
                    result[param.key] = rawVal
                }
            }
        }
        if (result.isEmpty()) {
            result[parameters.first().key] = trailing
        }
        return result
    }

    private fun renderSkillEntry(skill: SkillDefinition): String? {
        val name = skill.name.trim()
        val body = skill.instructionsMarkdown.trim()
        if (name.isEmpty() && body.isEmpty()) return null
        return buildString {
            append("### Skill: ")
            appendLine(name.ifEmpty { skill.id })
            if (skill.description.isNotBlank()) {
                appendLine("简介: ${skill.description.trim()}")
            }
            if (skill.packageNames.isNotEmpty()) {
                appendLine("关联应用: ${skill.packageNames.joinToString(", ")}")
            }
            if (skill.mcpTools.isNotEmpty()) {
                appendLine("推荐关联 MCP 工具: ${skill.mcpTools.joinToString(", ")}")
            }
            if (body.isNotEmpty()) {
                append(body)
            }
        }.trimEnd()
    }
}
