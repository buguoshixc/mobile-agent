package com.mobileagent.core.agent

import com.mobileagent.core.model.MemoryEntry
import com.mobileagent.core.model.MemoryScope

object MemoryPromptInjector {
    private val KEYWORD_SEPARATOR_REGEX = Regex("[/|,，、]")

    fun renderGlobalPreferences(memories: List<MemoryEntry>): String? {
        val entries = memories
            .filter { it.enabled && it.scope == MemoryScope.GLOBAL }
            .mapNotNull(::renderMemoryEntry)
        if (entries.isEmpty()) return null
        return buildString {
            appendLine("<user_preferences>")
            appendLine(entries.joinToString("\n\n"))
            append("</user_preferences>")
        }
    }

    fun matchRelevantAppHints(
        memories: List<MemoryEntry>,
        foregroundPackage: String?,
        conversationTexts: List<String>,
        alreadyInjectedIds: Set<String> = emptySet(),
    ): List<MemoryEntry> {
        val normalizedForeground = foregroundPackage?.trim()?.takeIf { it.isNotEmpty() }
        val normalizedTexts = conversationTexts.filter { it.isNotBlank() }
        return memories.filter { entry ->
            entry.enabled &&
                entry.scope == MemoryScope.APP_HINT &&
                entry.id !in alreadyInjectedIds &&
                matchesAppHint(entry, normalizedForeground, normalizedTexts)
        }
    }

    fun renderAppHintsBlock(
        hints: List<MemoryEntry>,
        foregroundPackage: String? = null,
    ): String? {
        if (hints.isEmpty()) return null
        val rendered = hints.mapNotNull(::renderAppHintEntry)
        if (rendered.isEmpty()) return null
        return buildString {
            appendLine("<app_hints>")
            val normalizedForeground = foregroundPackage?.trim()?.takeIf { it.isNotEmpty() }
            if (normalizedForeground != null) {
                appendLine("当前前台应用: $normalizedForeground")
            }
            appendLine(rendered.joinToString("\n\n"))
            append("</app_hints>")
        }
    }

    private fun matchesAppHint(
        entry: MemoryEntry,
        foregroundPackage: String?,
        conversationTexts: List<String>,
    ): Boolean {
        val entryPackage = entry.packageName?.trim()?.takeIf { it.isNotEmpty() }
        if (entryPackage != null &&
            foregroundPackage != null &&
            entryPackage.equals(foregroundPackage, ignoreCase = true)
        ) {
            return true
        }
        if (conversationTexts.isEmpty()) return false
        if (entryPackage != null &&
            conversationTexts.any { it.contains(entryPackage, ignoreCase = true) }
        ) {
            return true
        }
        val keywords = deriveKeywords(entry.title)
        if (keywords.isEmpty()) return false
        return conversationTexts.any { text ->
            keywords.any { keyword -> text.contains(keyword, ignoreCase = true) }
        }
    }

    private fun deriveKeywords(title: String): List<String> =
        title.split(KEYWORD_SEPARATOR_REGEX)
            .map { it.trim() }
            .filter { it.length >= 2 }
            .distinct()

    private fun renderMemoryEntry(entry: MemoryEntry): String? {
        val title = entry.title.trim()
        val content = entry.content.trim()
        return when {
            title.isNotEmpty() && content.isNotEmpty() -> "### $title\n$content"
            title.isNotEmpty() -> "### $title"
            content.isNotEmpty() -> content
            else -> null
        }
    }

    private fun renderAppHintEntry(entry: MemoryEntry): String? {
        val title = entry.title.trim()
        val content = entry.content.trim()
        val packageName = entry.packageName?.trim()?.takeIf { it.isNotEmpty() }
        val heading = when {
            packageName != null && title.isNotEmpty() -> "### [$packageName] $title"
            packageName != null -> "### [$packageName]"
            title.isNotEmpty() -> "### $title"
            else -> null
        }
        return when {
            heading != null && content.isNotEmpty() -> "$heading\n$content"
            heading != null -> heading
            content.isNotEmpty() -> content
            else -> null
        }
    }
}
