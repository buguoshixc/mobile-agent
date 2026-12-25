package com.mobileagent.core.agent

import com.mobileagent.core.model.MemoryEntry
import com.mobileagent.core.model.MemoryScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryPromptInjectorTest {

    private fun memory(
        id: String,
        scope: MemoryScope,
        title: String,
        content: String,
        packageName: String? = null,
        enabled: Boolean = true,
    ) = MemoryEntry(
        id = id,
        scope = scope,
        packageName = packageName,
        title = title,
        content = content,
        enabled = enabled,
        updatedAt = 1_000L,
    )

    @Test
    fun renderGlobalPreferencesRendersOnlyEnabledGlobalMemoriesAndPreservesMarkdown() {
        val memories = listOf(
            memory(
                id = "g1",
                scope = MemoryScope.GLOBAL,
                title = "个人偏好",
                content = "## 回答风格\n- 喝美式\n- 少糖",
            ),
            memory(
                id = "g2",
                scope = MemoryScope.GLOBAL,
                title = "已禁用偏好",
                content = "不应出现",
                enabled = false,
            ),
            memory(
                id = "a1",
                scope = MemoryScope.APP_HINT,
                packageName = "com.tencent.mm",
                title = "微信提示",
                content = "不应出现在全局偏好中",
            ),
        )

        val block = MemoryPromptInjector.renderGlobalPreferences(memories)

        assertNotNull(block)
        assertTrue(block!!.contains("<user_preferences>"))
        assertTrue(block.contains("</user_preferences>"))
        assertTrue(block.contains("### 个人偏好"))
        assertTrue(block.contains("## 回答风格\n- 喝美式\n- 少糖"))
        assertFalse(block.contains("已禁用偏好"))
        assertFalse(block.contains("不应出现"))
        assertFalse(block.contains("微信提示"))
        assertFalse(block.contains("不应出现在全局偏好中"))

        assertNull(MemoryPromptInjector.renderGlobalPreferences(emptyList()))
        assertNull(
            MemoryPromptInjector.renderGlobalPreferences(
                listOf(
                    memory(
                        id = "g3",
                        scope = MemoryScope.GLOBAL,
                        title = "禁用",
                        content = "内容",
                        enabled = false,
                    ),
                ),
            ),
        )
        assertNull(
            MemoryPromptInjector.renderGlobalPreferences(
                listOf(
                    memory(
                        id = "a2",
                        scope = MemoryScope.APP_HINT,
                        packageName = "com.demo",
                        title = "提示",
                        content = "内容",
                    ),
                ),
            ),
        )
    }

    @Test
    fun matchRelevantAppHintsMatchesForegroundPackageCaseInsensitivelyAndSkipsInjectedOrDisabled() {
        val foregroundHint = memory(
            id = "h1",
            scope = MemoryScope.APP_HINT,
            packageName = "com.tencent.mm",
            title = "微信",
            content = "发送前确认",
        )
        val disabledHint = memory(
            id = "h2",
            scope = MemoryScope.APP_HINT,
            packageName = "com.tencent.mm",
            title = "禁用提示",
            content = "不应注入",
            enabled = false,
        )
        val alreadyInjectedHint = memory(
            id = "h3",
            scope = MemoryScope.APP_HINT,
            packageName = "com.tencent.mm",
            title = "已注入提示",
            content = "不要重复",
        )
        val otherHint = memory(
            id = "h4",
            scope = MemoryScope.APP_HINT,
            packageName = "com.other.app",
            title = "其他",
            content = "其他提示",
        )
        val globalMemory = memory(
            id = "g1",
            scope = MemoryScope.GLOBAL,
            title = "全局",
            content = "全局内容",
        )
        val memories = listOf(foregroundHint, disabledHint, alreadyInjectedHint, otherHint, globalMemory)

        val matched = MemoryPromptInjector.matchRelevantAppHints(
            memories = memories,
            foregroundPackage = "COM.TENCENT.MM",
            conversationTexts = emptyList(),
            alreadyInjectedIds = setOf("h3"),
        )

        assertEquals(listOf(foregroundHint), matched)
        assertTrue(
            MemoryPromptInjector.matchRelevantAppHints(
                memories = memories,
                foregroundPackage = "   ",
                conversationTexts = emptyList(),
            ).isEmpty(),
        )
        assertTrue(
            MemoryPromptInjector.matchRelevantAppHints(
                memories = memories,
                foregroundPackage = null,
                conversationTexts = emptyList(),
            ).isEmpty(),
        )
    }

    @Test
    fun matchRelevantAppHintsMatchesConversationByPackageOrTitleKeywords() {
        val packageHint = memory(
            id = "pkg",
            scope = MemoryScope.APP_HINT,
            packageName = "com.sankuai.meituan",
            title = "美团",
            content = "外卖提示",
        )
        val keywordHint = memory(
            id = "kw",
            scope = MemoryScope.APP_HINT,
            packageName = "com.tencent.mm",
            title = "WeChat / 微信 | 聊天，消息、社交",
            content = "聊天提示",
        )
        val shortTitleHint = memory(
            id = "short",
            scope = MemoryScope.APP_HINT,
            packageName = "com.foo.app",
            title = "A / B",
            content = "短标题",
        )
        val memories = listOf(packageHint, keywordHint, shortTitleHint)

        val byPackageMention = MemoryPromptInjector.matchRelevantAppHints(
            memories = memories,
            foregroundPackage = null,
            conversationTexts = listOf("请打开 com.sankuai.meituan 看看"),
        )
        assertEquals(listOf("pkg"), byPackageMention.map { it.id })

        val byChineseKeyword = MemoryPromptInjector.matchRelevantAppHints(
            memories = memories,
            foregroundPackage = null,
            conversationTexts = listOf("用微信发消息给朋友"),
        )
        assertEquals(listOf("kw"), byChineseKeyword.map { it.id })

        val byCaseInsensitiveKeyword = MemoryPromptInjector.matchRelevantAppHints(
            memories = memories,
            foregroundPackage = null,
            conversationTexts = emptyList(),
        )
        assertTrue(byCaseInsensitiveKeyword.isEmpty())
        assertEquals(
            listOf("kw"),
            MemoryPromptInjector.matchRelevantAppHints(
                memories = memories,
                foregroundPackage = null,
                conversationTexts = listOf("open WECHAT app"),
            ).map { it.id },
        )

        assertEquals(
            listOf("kw"),
            MemoryPromptInjector.matchRelevantAppHints(
                memories = memories,
                foregroundPackage = null,
                conversationTexts = listOf("帮我看看消息"),
            ).map { it.id },
        )

        assertTrue(
            MemoryPromptInjector.matchRelevantAppHints(
                memories = memories,
                foregroundPackage = null,
                conversationTexts = listOf("请打开 A 应用", "   "),
            ).isEmpty(),
        )
        assertEquals(
            listOf("short"),
            MemoryPromptInjector.matchRelevantAppHints(
                memories = memories,
                foregroundPackage = "com.foo.app",
                conversationTexts = emptyList(),
            ).map { it.id },
        )
    }

    @Test
    fun renderAppHintsBlockReturnsNullForEmptyListAndRendersTagsAndMarkdown() {
        assertNull(MemoryPromptInjector.renderAppHintsBlock(emptyList()))
        val hints = listOf(
            memory(
                id = "h1",
                scope = MemoryScope.APP_HINT,
                packageName = "com.tencent.mm",
                title = "微信操作提示",
                content = "## 规则\n- 发送前确认\n- 不群发",
            ),
        )

        val block = MemoryPromptInjector.renderAppHintsBlock(
            hints = hints,
            foregroundPackage = "com.tencent.mm",
        )

        assertNotNull(block)
        assertTrue(block!!.startsWith("<app_hints>"))
        assertTrue(block.endsWith("</app_hints>"))
        assertTrue(block.contains("com.tencent.mm"))
        assertTrue(block.contains("微信操作提示"))
        assertTrue(block.contains("## 规则\n- 发送前确认\n- 不群发"))
        assertTrue(block.contains("当前前台应用: com.tencent.mm"))

        val withoutForeground = MemoryPromptInjector.renderAppHintsBlock(hints)
        assertNotNull(withoutForeground)
        assertTrue(withoutForeground!!.contains("<app_hints>"))
        assertTrue(withoutForeground.contains("微信操作提示"))
        assertFalse(withoutForeground.contains("当前前台应用"))
    }
}
