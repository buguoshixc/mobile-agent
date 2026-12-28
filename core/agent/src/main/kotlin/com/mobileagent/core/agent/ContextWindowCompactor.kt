package com.mobileagent.core.agent

import com.mobileagent.core.model.ContentPart
import com.mobileagent.core.model.LlmMessage
import com.mobileagent.core.model.MessageRole
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Multi-stage outbound LLM context compactor that keeps long-running Android GUI + MCP sessions
 * fast, affordable, and well within model context limits without losing audit fidelity (full UI
 * trees and screenshots are always persisted separately in Room / Trace Inspector).
 *
 * Stages:
 * 1. Image pruning via [ContextImageTrimmer] (keeps only the most recent N visual observations).
 * 2. Historical UI-tree compaction: keeps full `compactTree` payloads for only the most recent
 *    [maxRetainedFullScreenToolResults] screen-bearing tool results; older screen results retain
 *    structured action metadata (`success`, `message`, `foregroundApp`, `nodeCount`,
 *    `screenSignature`, etc.) while replacing bulky `compactTree` text with a compact marker.
 * 3. Oversized tool result guard: head+tail truncates any non-screen tool output exceeding
 *    [maxToolResultChars].
 * 4. Context budget sliding window: when total estimated characters still exceed the model's
 *    context budget, collapses oldest droppable atomic turns (never splitting assistant toolCalls
 *    from their paired TOOL results) into a single compact summary marker.
 */
object ContextWindowCompactor {
    const val OMITTED_UI_TREE_PLACEHOLDER = "[Historical UI tree omitted to save context window]"
    const val DEFAULT_MAX_RETAINED_FULL_SCREENS = 2
    const val DEFAULT_MAX_TOOL_RESULT_CHARS = 12_000
    const val DEFAULT_MAX_CONTEXT_TOKENS = 128_000

    private const val CHARS_PER_TOKEN_CONSERVATIVE = 3.2
    private const val CONTEXT_BUDGET_UTILIZATION = 0.72
    private const val MIN_PROTECTED_TAIL_TURNS = 2

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun compact(
        messages: List<LlmMessage>,
        maxRetainedImageMessages: Int = 2,
        maxRetainedFullScreenToolResults: Int = DEFAULT_MAX_RETAINED_FULL_SCREENS,
        maxToolResultChars: Int = DEFAULT_MAX_TOOL_RESULT_CHARS,
        maxContextTokens: Int = DEFAULT_MAX_CONTEXT_TOKENS,
    ): List<LlmMessage> {
        if (messages.isEmpty()) return messages

        // Stage 1: Image trimming
        val imageTrimmed = ContextImageTrimmer.trimImages(
            messages = messages,
            maxRetainedImageMessages = maxRetainedImageMessages,
        )

        // Stage 2: Historical UI tree compaction
        val screenCompacted = compactHistoricalScreenTrees(
            messages = imageTrimmed,
            maxRetainedFullScreens = maxRetainedFullScreenToolResults.coerceAtLeast(0),
        )

        // Stage 3: Oversized tool result guard
        val toolGuarded = guardOversizedToolResults(
            messages = screenCompacted,
            maxToolResultChars = maxToolResultChars.coerceAtLeast(512),
        )

        // Stage 4: Context window sliding compaction
        val charBudget = (maxContextTokens.coerceAtLeast(1024) * CONTEXT_BUDGET_UTILIZATION * CHARS_PER_TOKEN_CONSERVATIVE)
            .toInt()
            .coerceAtLeast(2_048)
        return enforceCharacterBudget(toolGuarded, charBudget)
    }

    internal fun compactHistoricalScreenTrees(
        messages: List<LlmMessage>,
        maxRetainedFullScreens: Int,
    ): List<LlmMessage> {
        val screenToolIndices = mutableListOf<Int>()
        val parsedPayloads = HashMap<Int, JsonObject>()

        messages.forEachIndexed { idx, msg ->
            if (msg.role != MessageRole.TOOL) return@forEachIndexed
            val text = msg.textContent
            if (!text.contains("compactTree")) return@forEachIndexed
            val obj = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
                ?: return@forEachIndexed
            if (hasCompactTree(obj)) {
                screenToolIndices.add(idx)
                parsedPayloads[idx] = obj
            }
        }

        if (screenToolIndices.size <= maxRetainedFullScreens) return messages

        val retainedIndices = if (maxRetainedFullScreens <= 0) {
            emptySet()
        } else {
            screenToolIndices.takeLast(maxRetainedFullScreens).toSet()
        }

        return messages.mapIndexed { idx, msg ->
            if (idx !in parsedPayloads || idx in retainedIndices) {
                msg
            } else {
                val compactedObj = stripCompactTreeFromPayload(parsedPayloads.getValue(idx))
                val encoded = json.encodeToString(JsonObject.serializer(), compactedObj)
                msg.copy(parts = listOf(ContentPart.Text(encoded)))
            }
        }
    }

    internal fun guardOversizedToolResults(
        messages: List<LlmMessage>,
        maxToolResultChars: Int,
    ): List<LlmMessage> {
        var changed = false
        val updated = messages.map { msg ->
            if (msg.role != MessageRole.TOOL) return@map msg
            val text = msg.textContent
            if (text.length <= maxToolResultChars) return@map msg
            changed = true
            val headLen = (maxToolResultChars * 0.70).toInt().coerceAtLeast(256)
            val tailLen = (maxToolResultChars * 0.22).toInt().coerceAtLeast(128)
            val omitted = (text.length - headLen - tailLen).coerceAtLeast(0)
            val truncated = buildString(headLen + tailLen + 96) {
                append(text.substring(0, headLen))
                append("\n... [truncated ")
                append(omitted)
                append(" chars of tool output to preserve context window] ...\n")
                append(text.substring(text.length - tailLen))
            }
            msg.copy(parts = listOf(ContentPart.Text(truncated)))
        }
        return if (changed) updated else messages
    }

    internal fun enforceCharacterBudget(
        messages: List<LlmMessage>,
        charBudget: Int,
    ): List<LlmMessage> {
        if (estimateMessagesChars(messages) <= charBudget) return messages

        val systemPrefix = messages.takeWhile { it.role == MessageRole.SYSTEM }
        val rest = messages.drop(systemPrefix.size)
        if (rest.size <= 2) return messages

        val atomicTurns = groupIntoAtomicTurns(rest)
        if (atomicTurns.size <= MIN_PROTECTED_TAIL_TURNS + 1) return messages

        // Always keep the first turn (initial user goal) and the latest MIN_PROTECTED_TAIL_TURNS turns.
        val headTurn = atomicTurns.first()
        val tailTurns = atomicTurns.takeLast(MIN_PROTECTED_TAIL_TURNS)
        val middleTurns = atomicTurns.subList(1, atomicTurns.size - MIN_PROTECTED_TAIL_TURNS)
        if (middleTurns.isEmpty()) return messages

        var dropCount = 0
        while (dropCount < middleTurns.size) {
            val remainingMiddle = middleTurns.drop(dropCount)
            val candidate = buildList {
                addAll(systemPrefix)
                addAll(headTurn)
                if (dropCount > 0) {
                    add(
                        LlmMessage.user(
                            "[Earlier conversation history compacted: $dropCount intermediate turn(s) omitted to stay within model context window]",
                        ),
                    )
                }
                remainingMiddle.forEach { addAll(it) }
                tailTurns.forEach { addAll(it) }
            }
            if (estimateMessagesChars(candidate) <= charBudget) {
                return candidate
            }
            dropCount++
        }

        return buildList {
            addAll(systemPrefix)
            addAll(headTurn)
            add(
                LlmMessage.user(
                    "[Earlier conversation history compacted: ${middleTurns.size} intermediate turn(s) omitted to stay within model context window]",
                ),
            )
            tailTurns.forEach { addAll(it) }
        }
    }

    /**
     * Groups messages into atomic turns so an ASSISTANT message with `toolCalls` is NEVER
     * separated from its immediately following `TOOL` result messages (and any immediate
     * system/SoM observation `USER` messages attached to that step).
     */
    internal fun groupIntoAtomicTurns(messages: List<LlmMessage>): List<List<LlmMessage>> {
        val turns = mutableListOf<List<LlmMessage>>()
        var i = 0
        while (i < messages.size) {
            val current = messages[i]
            if (current.role == MessageRole.ASSISTANT && current.toolCalls.isNotEmpty()) {
                val group = mutableListOf(current)
                i++
                while (i < messages.size && messages[i].role == MessageRole.TOOL) {
                    group.add(messages[i])
                    i++
                }
                turns.add(group)
            } else {
                turns.add(listOf(current))
                i++
            }
        }
        return turns
    }

    private fun hasCompactTree(obj: JsonObject): Boolean {
        val topTree = (obj["compactTree"] as? JsonPrimitive)?.content
        if (!topTree.isNullOrEmpty() && topTree != OMITTED_UI_TREE_PLACEHOLDER) return true
        val nested = obj["updatedScreen"] as? JsonObject ?: return false
        val nestedTree = (nested["compactTree"] as? JsonPrimitive)?.content
        return !nestedTree.isNullOrEmpty() && nestedTree != OMITTED_UI_TREE_PLACEHOLDER
    }

    private fun stripCompactTreeFromPayload(obj: JsonObject): JsonObject = buildJsonObject {
        for ((k, v) in obj) {
            when {
                k == "compactTree" -> {
                    put("compactTree", OMITTED_UI_TREE_PLACEHOLDER)
                    put("compactTreeOmitted", true)
                }

                k == "updatedScreen" && v is JsonObject -> {
                    put(
                        "updatedScreen",
                        buildJsonObject {
                            for ((nk, nv) in v) {
                                if (nk == "compactTree") {
                                    put("compactTree", OMITTED_UI_TREE_PLACEHOLDER)
                                    put("compactTreeOmitted", true)
                                } else {
                                    put(nk, nv)
                                }
                            }
                        },
                    )
                }

                else -> put(k, v)
            }
        }
    }

    private fun estimateMessagesChars(messages: List<LlmMessage>): Int {
        var total = 0
        for (msg in messages) {
            for (part in msg.parts) {
                total += when (part) {
                    is ContentPart.Text -> part.text.length
                    is ContentPart.Image -> 1_200 // Approximate token-equivalent weight per image
                }
            }
            msg.reasoningContent?.let { total += it.length }
            for (tc in msg.toolCalls) {
                total += tc.name.length + tc.arguments.toString().length + 24
            }
        }
        return total
    }
}
