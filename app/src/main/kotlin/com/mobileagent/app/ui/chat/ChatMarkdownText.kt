package com.mobileagent.app.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

sealed interface MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
    data class BulletItem(val marker: String, val text: String) : MarkdownBlock
    data class Blockquote(val text: String) : MarkdownBlock
    data object Divider : MarkdownBlock
    data class CodeBlock(val language: String?, val code: String) : MarkdownBlock
}

sealed interface InlineMarkdownSpan {
    data class Plain(val text: String) : InlineMarkdownSpan
    data class Bold(val text: String) : InlineMarkdownSpan
    data class Italic(val text: String) : InlineMarkdownSpan
    data class BoldItalic(val text: String) : InlineMarkdownSpan
    data class InlineCode(val text: String) : InlineMarkdownSpan
}

object ChatMarkdownParser {
    private val HEADING_REGEX = Regex("""^(#{1,6})\s+(.+)$""")
    private val UNORDERED_LIST_REGEX = Regex("""^\s*[-*•]\s+(.+)$""")
    private val ORDERED_LIST_REGEX = Regex("""^\s*(\d+[.)])\s+(.+)$""")
    private val BLOCKQUOTE_REGEX = Regex("""^>\s?(.*)$""")
    private val DIVIDER_REGEX = Regex("""^([-*_])(?:\s*\1){2,}$""")

    fun parseBlocks(raw: String): List<MarkdownBlock> {
        if (raw.isEmpty()) return emptyList()
        val lines = raw.replace("\r\n", "\n").split('\n')
        val blocks = mutableListOf<MarkdownBlock>()
        val paragraphLines = mutableListOf<String>()
        var inCodeFence = false
        var codeLang: String? = null
        val codeLines = mutableListOf<String>()

        fun flushParagraph() {
            if (paragraphLines.isNotEmpty()) {
                blocks.add(MarkdownBlock.Paragraph(paragraphLines.joinToString("\n")))
                paragraphLines.clear()
            }
        }

        for (line in lines) {
            val trimmedStart = line.trimStart()
            if (trimmedStart.startsWith("```")) {
                if (!inCodeFence) {
                    flushParagraph()
                    inCodeFence = true
                    codeLang = trimmedStart.removePrefix("```").trim().takeIf { it.isNotEmpty() }
                    codeLines.clear()
                } else {
                    blocks.add(MarkdownBlock.CodeBlock(codeLang, codeLines.joinToString("\n")))
                    inCodeFence = false
                    codeLang = null
                    codeLines.clear()
                }
                continue
            }

            if (inCodeFence) {
                codeLines.add(line)
                continue
            }

            if (line.isBlank()) {
                flushParagraph()
                continue
            }

            if (DIVIDER_REGEX.matches(trimmedStart.trimEnd())) {
                flushParagraph()
                blocks.add(MarkdownBlock.Divider)
                continue
            }

            val quoteMatch = BLOCKQUOTE_REGEX.matchEntire(trimmedStart)
            if (quoteMatch != null) {
                flushParagraph()
                val quoteText = quoteMatch.groupValues[1].trim()
                val previous = blocks.lastOrNull()
                if (previous is MarkdownBlock.Blockquote) {
                    blocks[blocks.lastIndex] = MarkdownBlock.Blockquote(
                        if (previous.text.isEmpty()) quoteText else "${previous.text}\n$quoteText",
                    )
                } else {
                    blocks.add(MarkdownBlock.Blockquote(quoteText))
                }
                continue
            }

            val headingMatch = HEADING_REGEX.matchEntire(trimmedStart)
            if (headingMatch != null) {
                flushParagraph()
                blocks.add(
                    MarkdownBlock.Heading(
                        level = headingMatch.groupValues[1].length,
                        text = headingMatch.groupValues[2].trim(),
                    ),
                )
                continue
            }

            val unorderedMatch = UNORDERED_LIST_REGEX.matchEntire(line)
            if (unorderedMatch != null) {
                flushParagraph()
                blocks.add(MarkdownBlock.BulletItem("•", unorderedMatch.groupValues[1].trim()))
                continue
            }

            val orderedMatch = ORDERED_LIST_REGEX.matchEntire(line)
            if (orderedMatch != null) {
                flushParagraph()
                blocks.add(
                    MarkdownBlock.BulletItem(
                        marker = orderedMatch.groupValues[1],
                        text = orderedMatch.groupValues[2].trim(),
                    ),
                )
                continue
            }

            paragraphLines.add(line)
        }

        if (inCodeFence) {
            // Gracefully render unclosed code fence (common while streaming or truncated output).
            blocks.add(MarkdownBlock.CodeBlock(codeLang, codeLines.joinToString("\n")))
        } else {
            flushParagraph()
        }

        return blocks
    }

    fun parseInline(text: String): List<InlineMarkdownSpan> {
        if (text.isEmpty()) return emptyList()
        val spans = mutableListOf<InlineMarkdownSpan>()
        val plain = StringBuilder()
        var idx = 0

        fun flushPlain() {
            if (plain.isNotEmpty()) {
                spans.add(InlineMarkdownSpan.Plain(plain.toString()))
                plain.clear()
            }
        }

        while (idx < text.length) {
            when {
                text[idx] == '`' -> {
                    val end = text.indexOf('`', idx + 1)
                    if (end > idx + 1) {
                        flushPlain()
                        spans.add(InlineMarkdownSpan.InlineCode(text.substring(idx + 1, end)))
                        idx = end + 1
                    } else {
                        plain.append('`')
                        idx++
                    }
                }

                text.startsWith("***", idx) -> {
                    val end = text.indexOf("***", idx + 3)
                    if (end > idx + 3 && !text.substring(idx + 3, end).contains('\n')) {
                        flushPlain()
                        spans.add(InlineMarkdownSpan.BoldItalic(text.substring(idx + 3, end)))
                        idx = end + 3
                    } else {
                        plain.append("***")
                        idx += 3
                    }
                }

                text.startsWith("**", idx) -> {
                    val end = text.indexOf("**", idx + 2)
                    if (end > idx + 2) {
                        flushPlain()
                        spans.add(InlineMarkdownSpan.Bold(text.substring(idx + 2, end)))
                        idx = end + 2
                    } else {
                        plain.append("**")
                        idx += 2
                    }
                }

                text[idx] == '*' && !text.startsWith("**", idx) -> {
                    val end = text.indexOf('*', idx + 1)
                    if (end > idx + 1 && !text.substring(idx + 1, end).contains('\n')) {
                        flushPlain()
                        spans.add(InlineMarkdownSpan.Italic(text.substring(idx + 1, end)))
                        idx = end + 1
                    } else {
                        plain.append('*')
                        idx++
                    }
                }

                else -> {
                    plain.append(text[idx])
                    idx++
                }
            }
        }
        flushPlain()
        return spans
    }
}

@Composable
fun ChatMarkdownText(
    content: String,
    textColor: Color,
    modifier: Modifier = Modifier,
) {
    val blocks = remember(content) { ChatMarkdownParser.parseBlocks(content) }
    val colors = MaterialTheme.colorScheme
    val clipboard = LocalClipboardManager.current

    if (blocks.isEmpty()) {
        Text(
            text = content,
            color = textColor,
            style = MaterialTheme.typography.bodyMedium,
            modifier = modifier,
        )
        return
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        blocks.forEach { block ->
            when (block) {
                is MarkdownBlock.Heading -> {
                    val style = when (block.level) {
                        1 -> MaterialTheme.typography.titleMedium
                        2 -> MaterialTheme.typography.titleSmall
                        else -> MaterialTheme.typography.labelLarge
                    }
                    val inlineText = remember(block.text, colors.surfaceContainerHighest) {
                        buildInlineAnnotatedString(block.text, colors.surfaceContainerHighest)
                    }
                    Text(
                        text = inlineText,
                        color = textColor,
                        style = style,
                        fontWeight = FontWeight.Bold,
                    )
                }

                is MarkdownBlock.Paragraph -> {
                    val inlineText = remember(block.text, colors.surfaceContainerHighest) {
                        buildInlineAnnotatedString(block.text, colors.surfaceContainerHighest)
                    }
                    Text(
                        text = inlineText,
                        color = textColor,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }

                is MarkdownBlock.BulletItem -> {
                    val inlineText = remember(block.text, colors.surfaceContainerHighest) {
                        buildInlineAnnotatedString(block.text, colors.surfaceContainerHighest)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            text = block.marker,
                            color = colors.primary,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = inlineText,
                            color = textColor,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                is MarkdownBlock.Blockquote -> {
                    val inlineText = remember(block.text, colors.surfaceContainerHighest) {
                        buildInlineAnnotatedString(block.text, colors.surfaceContainerHighest)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min)
                            .padding(vertical = 2.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(2.dp))
                                .background(colors.primary.copy(alpha = 0.7f)),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = inlineText,
                            color = textColor.copy(alpha = 0.85f),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                MarkdownBlock.Divider -> {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 4.dp),
                        color = colors.outlineVariant.copy(alpha = 0.7f),
                    )
                }

                is MarkdownBlock.CodeBlock -> {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.surfaceContainerHighest.copy(alpha = 0.85f),
                        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.6f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = block.language ?: "code",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.onSurfaceVariant,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(
                                    onClick = { clipboard.setText(AnnotatedString(block.code)) },
                                    modifier = Modifier.size(24.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ContentCopy,
                                        contentDescription = "复制代码",
                                        tint = colors.onSurfaceVariant,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                            }
                            Text(
                                text = block.code,
                                color = colors.onSurface,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun buildInlineAnnotatedString(
    text: String,
    inlineCodeBg: Color,
): AnnotatedString = buildAnnotatedString {
    ChatMarkdownParser.parseInline(text).forEach { span ->
        when (span) {
            is InlineMarkdownSpan.Plain -> append(span.text)
            is InlineMarkdownSpan.Bold -> {
                pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                append(span.text)
                pop()
            }

            is InlineMarkdownSpan.Italic -> {
                pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                append(span.text)
                pop()
            }

            is InlineMarkdownSpan.BoldItalic -> {
                pushStyle(SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic))
                append(span.text)
                pop()
            }

            is InlineMarkdownSpan.InlineCode -> {
                pushStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        background = inlineCodeBg,
                    ),
                )
                append(" ${span.text} ")
                pop()
            }
        }
    }
}
