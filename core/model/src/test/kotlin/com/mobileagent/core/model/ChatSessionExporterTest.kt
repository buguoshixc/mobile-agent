package com.mobileagent.core.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatSessionExporterTest {

    @Test
    fun exportsChronologicalSanitizedMarkdown() {
        val session = ChatSession(
            id = "sess-12345678",
            title = "检查账户 sk-secret1234567890abcdef",
        )
        val messages = listOf(
            ChatMessage(
                id = "m2",
                sessionId = session.id,
                role = MessageRole.ASSISTANT,
                content = "已联系 alice@example.com，Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig 有效。",
                runId = "run-abcdef123456",
                timestamp = 2_000L,
            ),
            ChatMessage(
                id = "m1",
                sessionId = session.id,
                role = MessageRole.USER,
                content = "帮我联系 13812345678 核对订单",
                timestamp = 1_000L,
            ),
        )

        val md = ChatSessionExporter.toSanitizedMarkdown(
            session = session,
            messages = messages,
            exportedAtMs = 3_000L,
        )

        assertTrue(md.startsWith("# 检查账户 "))
        assertFalse(md.contains("sk-secret1234567890abcdef"))
        assertFalse(md.contains("13812345678"))
        assertFalse(md.contains("alice@example.com"))
        assertFalse(md.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertTrue(md.contains("## 1. 用户"))
        assertTrue(md.contains("## 2. Mobile Agent"))
        assertTrue(md.contains("`run:run-abcd`"))
        assertTrue(md.indexOf("## 1. 用户") < md.indexOf("## 2. Mobile Agent"))
    }

    @Test
    fun handlesEmptySessionAndProducesSafeFileName() {
        val session = ChatSession(id = "abcd1234efgh", title = "我的测试 / 导出: *对话*")
        val md = ChatSessionExporter.toSanitizedMarkdown(session, emptyList(), exportedAtMs = 0L)
        assertTrue(md.contains("暂无消息记录"))

        val fileName = ChatSessionExporter.suggestedFileName(session)
        assertTrue(fileName.startsWith("mobile-agent-chat-"))
        assertTrue(fileName.endsWith(".md"))
        assertFalse(fileName.contains('/'))
        assertFalse(fileName.contains(':'))
        assertFalse(fileName.contains('*'))
    }
}
