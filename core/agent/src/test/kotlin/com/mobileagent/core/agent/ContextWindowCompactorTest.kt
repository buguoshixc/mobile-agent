package com.mobileagent.core.agent

import com.mobileagent.core.model.ContentPart
import com.mobileagent.core.model.LlmMessage
import com.mobileagent.core.model.MessageRole
import com.mobileagent.core.model.ToolCall
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextWindowCompactorTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `compacts older screen compactTree payloads while preserving latest screens and metadata`() {
        val messages = mutableListOf(
            LlmMessage.system("sys"),
            LlmMessage.user("book coffee"),
        )
        for (i in 1..4) {
            val callId = "c$i"
            messages.add(
                LlmMessage.assistant(
                    toolCalls = listOf(ToolCall(callId, "device.click_node", buildJsonObject { put("node_id", i) })),
                ),
            )
            val screenPayload = buildJsonObject {
                put("success", true)
                put("message", "clicked #$i")
                put(
                    "updatedScreen",
                    buildJsonObject {
                        put("foregroundApp", "Meituan (com.sankuai.meituan)")
                        put("foregroundPackage", "com.sankuai.meituan")
                        put("compactTree", "App: Meituan | Screen: 1080x2400\n[1] btn \"Step $i Item\" (0,0,100,100)")
                        put("nodeCount", 10 + i)
                        put("screenSignature", "sig_$i")
                    },
                )
            }
            messages.add(
                LlmMessage.toolResult(
                    toolCallId = callId,
                    toolName = "device.click_node",
                    content = json.encodeToString(JsonObject.serializer(), screenPayload),
                ),
            )
        }

        val compacted = ContextWindowCompactor.compact(
            messages = messages,
            maxRetainedFullScreenToolResults = 2,
        )

        val toolResults = compacted.filter { it.role == MessageRole.TOOL }
        assertEquals(4, toolResults.size)

        // First two screens have compactTree omitted while keeping structured metadata
        for (idx in 0..1) {
            val obj = json.parseToJsonElement(toolResults[idx].textContent).jsonObject
            assertEquals(true, obj["success"]?.jsonPrimitive?.booleanOrNull)
            assertEquals("clicked #${idx + 1}", obj["message"]?.jsonPrimitive?.contentOrNull)
            val updated = obj["updatedScreen"]!!.jsonObject
            assertEquals(
                ContextWindowCompactor.OMITTED_UI_TREE_PLACEHOLDER,
                updated["compactTree"]?.jsonPrimitive?.contentOrNull,
            )
            assertEquals(true, updated["compactTreeOmitted"]?.jsonPrimitive?.booleanOrNull)
            assertEquals("com.sankuai.meituan", updated["foregroundPackage"]?.jsonPrimitive?.contentOrNull)
            assertEquals("sig_${idx + 1}", updated["screenSignature"]?.jsonPrimitive?.contentOrNull)
        }

        // Last two screens retain full compactTree verbatim
        for (idx in 2..3) {
            val obj = json.parseToJsonElement(toolResults[idx].textContent).jsonObject
            val updated = obj["updatedScreen"]!!.jsonObject
            val tree = updated["compactTree"]?.jsonPrimitive?.contentOrNull.orEmpty()
            assertTrue("Expected full tree for step ${idx + 1}, got: $tree", tree.contains("Step ${idx + 1} Item"))
            assertFalse(updated.containsKey("compactTreeOmitted"))
        }
    }

    @Test
    fun `truncates oversized non-screen tool result with head and tail preserved`() {
        val huge = "HEAD_MARKER_" + "x".repeat(20_000) + "_TAIL_MARKER"
        val messages = listOf(
            LlmMessage.system("sys"),
            LlmMessage.user("query"),
            LlmMessage.assistant(toolCalls = listOf(ToolCall("c1", "mcp.docs.search", buildJsonObject {}))),
            LlmMessage.toolResult("c1", "mcp.docs.search", huge),
        )

        val compacted = ContextWindowCompactor.compact(
            messages = messages,
            maxToolResultChars = 2_000,
        )

        val toolText = compacted.last().textContent
        assertTrue(toolText.startsWith("HEAD_MARKER_"))
        assertTrue(toolText.endsWith("_TAIL_MARKER"))
        assertTrue(toolText.contains("truncated"))
        assertTrue(toolText.length < 2_200)
    }

    @Test
    fun `context budget drops oldest middle atomic turns without splitting assistant tool pairs`() {
        val messages = mutableListOf(
            LlmMessage.system("SYSTEM_PROMPT"),
            LlmMessage.user("INITIAL_GOAL"),
        )
        for (i in 1..6) {
            val callId = "call_$i"
            messages.add(
                LlmMessage.assistant(
                    text = "plan $i " + "a".repeat(600),
                    toolCalls = listOf(ToolCall(callId, "mcp.demo.op", buildJsonObject { put("i", i) })),
                ),
            )
            messages.add(LlmMessage.toolResult(callId, "mcp.demo.op", "result $i " + "b".repeat(600)))
        }

        // Budget small enough to force dropping older middle turns while keeping system, goal, and tail 2 turns
        val compacted = ContextWindowCompactor.enforceCharacterBudget(messages, charBudget = 3_500)

        assertEquals(MessageRole.SYSTEM, compacted.first().role)
        assertEquals("INITIAL_GOAL", compacted[1].textContent)
        assertTrue(compacted.any { it.textContent.contains("Earlier conversation history compacted") })

        // Verify no orphaned TOOL messages and every assistant toolCall has its matching TOOL result immediately after
        for (idx in compacted.indices) {
            val msg = compacted[idx]
            if (msg.role == MessageRole.TOOL) {
                assertTrue(idx > 0)
                val prev = compacted[idx - 1]
                assertTrue(
                    prev.role == MessageRole.TOOL || (prev.role == MessageRole.ASSISTANT && prev.toolCalls.isNotEmpty()),
                )
            }
            if (msg.role == MessageRole.ASSISTANT && msg.toolCalls.isNotEmpty()) {
                val next = compacted.getOrNull(idx + 1)
                assertEquals(MessageRole.TOOL, next?.role)
                assertEquals(msg.toolCalls.first().id, next?.toolCallId)
            }
        }
        // Tail two turns (call_5 and call_6) must remain intact
        assertTrue(compacted.any { it.toolCallId == "call_5" })
        assertTrue(compacted.any { it.toolCallId == "call_6" })
    }

    @Test
    fun `also delegates image pruning when compacting`() {
        val messages = listOf(
            LlmMessage.system("sys"),
            LlmMessage.user("img1", images = listOf(ContentPart.Image("image/jpeg", "AAA"))),
            LlmMessage.user("img2", images = listOf(ContentPart.Image("image/jpeg", "BBB"))),
            LlmMessage.user("img3", images = listOf(ContentPart.Image("image/jpeg", "CCC"))),
        )

        val compacted = ContextWindowCompactor.compact(messages, maxRetainedImageMessages = 1)
        assertFalse(compacted[1].hasImages)
        assertFalse(compacted[2].hasImages)
        assertTrue(compacted[3].hasImages)
    }
}
