package com.mobileagent.core.model

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Pure-Kotlin serializer that converts a local [ChatSession] and its [ChatMessage] timeline into
 * clean, privacy-sanitized GitHub-Flavored Markdown suitable for archiving or sharing.
 */
object ChatSessionExporter {

    fun toSanitizedMarkdown(
        session: ChatSession,
        messages: List<ChatMessage>,
        exportedAtMs: Long = System.currentTimeMillis(),
    ): String {
        val safeTitle = TraceSanitizer.sanitizeText(session.title.trim().ifEmpty { "Mobile Agent 对话" })
        val isoFormatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val sortedMessages = messages.sortedBy { it.timestamp }
        return buildString {
            appendLine("# $safeTitle")
            appendLine()
            appendLine("> 导出自 **Mobile Agent** · 导出时间：${isoFormatter.format(Date(exportedAtMs))} · 消息数：${sortedMessages.size}（敏感凭据与个人隐私已自动脱敏）")
            appendLine()
            appendLine("---")
            appendLine()
            if (sortedMessages.isEmpty()) {
                appendLine("_该会话暂无消息记录。_")
            } else {
                sortedMessages.forEachIndexed { idx, msg ->
                    val roleHeading = when (msg.role) {
                        MessageRole.USER -> "用户"
                        MessageRole.ASSISTANT -> "Mobile Agent"
                        MessageRole.SYSTEM -> "系统"
                        MessageRole.TOOL -> "工具"
                    }
                    val ts = isoFormatter.format(Date(msg.timestamp))
                    append("## ${idx + 1}. $roleHeading")
                    append(" · `$ts`")
                    msg.runId?.takeIf { it.isNotBlank() }?.let { runId ->
                        append(" · `run:${runId.take(8)}`")
                    }
                    appendLine()
                    appendLine()
                    val sanitizedBody = TraceSanitizer.sanitizeText(msg.content.trim())
                    appendLine(sanitizedBody.ifEmpty { "_(空内容)_" })
                    appendLine()
                }
            }
        }.trimEnd() + "\n"
    }

    fun suggestedFileName(session: ChatSession): String {
        val rawSlug = session.title
            .trim()
            .lowercase(Locale.ROOT)
            .replace(Regex("""[^a-z0-9\u4e00-\u9fa5_-]+"""), "-")
            .trim('-')
            .take(28)
            .ifEmpty { session.id.take(8) }
        return "mobile-agent-chat-$rawSlug.md"
    }
}
