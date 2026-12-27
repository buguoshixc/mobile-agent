package com.mobileagent.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMarkdownParserTest {

    @Test
    fun parsesHeadingsBulletsParagraphsAndCodeBlocks() {
        val sample = """
            ## 执行结果
            已完成以下操作：
            - 打开 **美团** 应用
            1. 点击 `外卖` 按钮

            ```json
            {"status": "ok"}
            ```
        """.trimIndent()

        val blocks = ChatMarkdownParser.parseBlocks(sample)
        assertEquals(5, blocks.size)
        assertEquals(MarkdownBlock.Heading(2, "执行结果"), blocks[0])
        assertEquals(MarkdownBlock.Paragraph("已完成以下操作："), blocks[1])
        assertEquals(MarkdownBlock.BulletItem("•", "打开 **美团** 应用"), blocks[2])
        assertEquals(MarkdownBlock.BulletItem("1.", "点击 `外卖` 按钮"), blocks[3])
        assertEquals(MarkdownBlock.CodeBlock("json", """{"status": "ok"}"""), blocks[4])
    }

    @Test
    fun parsesUnclosedCodeFenceGracefully() {
        val blocks = ChatMarkdownParser.parseBlocks("```kotlin\nval x = 1")
        assertEquals(1, blocks.size)
        assertEquals(MarkdownBlock.CodeBlock("kotlin", "val x = 1"), blocks.first())
    }

    @Test
    fun parsesInlineBoldItalicAndCodeSpans() {
        val spans = ChatMarkdownParser.parseInline("请点击 **确认** 并输入 `1234`（*可选*）")
        assertEquals(
            listOf(
                InlineMarkdownSpan.Plain("请点击 "),
                InlineMarkdownSpan.Bold("确认"),
                InlineMarkdownSpan.Plain(" 并输入 "),
                InlineMarkdownSpan.InlineCode("1234"),
                InlineMarkdownSpan.Plain("（"),
                InlineMarkdownSpan.Italic("可选"),
                InlineMarkdownSpan.Plain("）"),
            ),
            spans,
        )
    }

    @Test
    fun keepsUnmatchedMarkersAsPlainText() {
        val spans = ChatMarkdownParser.parseInline("2 * 3 = 6 and `unclosed")
        assertTrue(spans.all { it is InlineMarkdownSpan.Plain })
        assertEquals("2 * 3 = 6 and `unclosed", spans.joinToString("") { (it as InlineMarkdownSpan.Plain).text })
    }

    @Test
    fun parsesBlockquotesAndHorizontalDividers() {
        val sample = """
            > 第一行引用
            > 第二行引用
            ---
            - - -
            * * *
            正文内容
        """.trimIndent()

        val blocks = ChatMarkdownParser.parseBlocks(sample)
        assertEquals(
            listOf(
                MarkdownBlock.Blockquote("第一行引用\n第二行引用"),
                MarkdownBlock.Divider,
                MarkdownBlock.Divider,
                MarkdownBlock.Divider,
                MarkdownBlock.Paragraph("正文内容"),
            ),
            blocks,
        )
    }

    @Test
    fun parsesHeadingsUpToLevel6AndBoldItalicSpans() {
        val blocks = ChatMarkdownParser.parseBlocks(
            """
            #### 四级标题
            ###### 六级标题
            """.trimIndent(),
        )
        assertEquals(
            listOf(
                MarkdownBlock.Heading(4, "四级标题"),
                MarkdownBlock.Heading(6, "六级标题"),
            ),
            blocks,
        )

        val spans = ChatMarkdownParser.parseInline("这是 ***加粗斜体*** 和 **加粗** 以及 *斜体*")
        assertEquals(
            listOf(
                InlineMarkdownSpan.Plain("这是 "),
                InlineMarkdownSpan.BoldItalic("加粗斜体"),
                InlineMarkdownSpan.Plain(" 和 "),
                InlineMarkdownSpan.Bold("加粗"),
                InlineMarkdownSpan.Plain(" 以及 "),
                InlineMarkdownSpan.Italic("斜体"),
            ),
            spans,
        )
    }
}
