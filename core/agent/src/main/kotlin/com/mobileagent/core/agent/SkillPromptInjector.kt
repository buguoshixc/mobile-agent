package com.mobileagent.core.agent

import com.mobileagent.core.model.SkillDefinition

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
    ): SkillDefinition? {
        val normalizedInput = userText.trim()
        if (normalizedInput.isEmpty()) return null

        var bestSkill: SkillDefinition? = null
        var bestScore = 0
        for (skill in skills) {
            if (!skill.enabled || !skill.hasMacro) continue
            val score = matchScoreForDirectTrigger(skill, normalizedInput)
            if (score > bestScore) {
                bestScore = score
                bestSkill = skill
            }
        }
        return bestSkill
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

    private fun matchScoreForDirectTrigger(skill: SkillDefinition, userText: String): Int {
        var score = 0
        val cleanName = skill.name.trim()
        if (cleanName.equals(userText, ignoreCase = true)) {
            return 10_000 + cleanName.length
        }
        for (kw in skill.triggerKeywords) {
            val clean = kw.trim()
            if (clean.isEmpty()) continue
            if (clean.equals(userText, ignoreCase = true)) {
                score = maxOf(score, 9_000 + clean.length)
            } else if (userText.contains(clean, ignoreCase = true)) {
                score = maxOf(score, 1_000 + clean.length)
            }
        }
        if (cleanName.length >= 2 && userText.contains(cleanName, ignoreCase = true)) {
            score = maxOf(score, 500 + cleanName.length)
        }
        return score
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
