package com.mobileagent.core.agent

import com.mobileagent.core.agent.device.DeviceToolNames
import com.mobileagent.core.model.AgentState
import com.mobileagent.core.model.ExecutionRun
import com.mobileagent.core.model.ExecutionStep
import com.mobileagent.core.model.ExecutionStepType
import com.mobileagent.core.model.MacroNodeSelector
import com.mobileagent.core.model.MacroPlan
import com.mobileagent.core.model.MacroStep
import com.mobileagent.core.model.MacroStepType
import com.mobileagent.core.model.SkillDefinition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkillCodecAndMatchingTest {

    private fun sampleSkillWithMacro(): SkillDefinition = SkillDefinition(
        id = "skill_coffee",
        name = "美团点瑞幸",
        description = "打开美团搜索瑞幸咖啡",
        triggerKeywords = listOf("点咖啡", "瑞幸"),
        packageNames = listOf("com.sankuai.meituan"),
        instructionsMarkdown = "1. 打开美团\n2. 搜索瑞幸咖啡\n3. 下单前等待用户确认",
        mcpTools = listOf("mcp.notion.log_expense"),
        macroPlan = MacroPlan(
            id = "macro_1",
            name = "美团点瑞幸",
            originalGoal = "帮我打开美团搜瑞幸",
            targetPackageName = "com.sankuai.meituan",
            steps = listOf(
                MacroStep(
                    stepIndex = 0,
                    actionType = MacroStepType.OPEN_APP,
                    toolName = DeviceToolNames.OPEN_APP,
                    description = "打开美团",
                    packageName = "com.sankuai.meituan",
                ),
                MacroStep(
                    stepIndex = 1,
                    actionType = MacroStepType.CLICK_NODE,
                    toolName = DeviceToolNames.CLICK_NODE,
                    description = "点击「外卖」",
                    selector = MacroNodeSelector(
                        label = "外卖",
                        role = "btn",
                        normalizedX = 150,
                        normalizedY = 390,
                    ),
                ),
            ),
        ),
    )

    @Test
    fun jsonRoundTripPreservesSkillAndMacroBundle() {
        val original = sampleSkillWithMacro()
        val singleJson = SkillCodec.encodeSkillToJson(original)
        val decodedSingle = SkillCodec.importAuto(singleJson).getOrThrow()
        assertEquals(1, decodedSingle.size)
        assertEquals(original.name, decodedSingle.first().name)
        assertEquals(original.triggerKeywords, decodedSingle.first().triggerKeywords)
        assertEquals(original.packageNames, decodedSingle.first().packageNames)
        assertEquals(original.mcpTools, decodedSingle.first().mcpTools)
        assertEquals(2, decodedSingle.first().macroPlan?.steps?.size)

        val bundleJson = SkillCodec.encodeBundleToJson(listOf(original, original.copy(id = "skill_2", name = "技能2")))
        val decodedBundle = SkillCodec.importAuto(bundleJson).getOrThrow()
        assertEquals(2, decodedBundle.size)
    }

    @Test
    fun markdownRoundTripPreservesFrontmatterInstructionsAndMacro() {
        val original = sampleSkillWithMacro()
        val md = SkillCodec.encodeSkillToMarkdown(original)
        assertTrue(md.contains("---"))
        assertTrue(md.contains("triggers: 点咖啡, 瑞幸"))
        assertTrue(md.contains("packages: com.sankuai.meituan"))
        assertTrue(md.contains("```mobile-agent-macro"))

        val imported = SkillCodec.importAuto(md).getOrThrow()
        assertEquals(1, imported.size)
        val parsed = imported.first()
        assertEquals("美团点瑞幸", parsed.name)
        assertEquals(listOf("点咖啡", "瑞幸"), parsed.triggerKeywords)
        assertEquals(listOf("com.sankuai.meituan"), parsed.packageNames)
        assertEquals(listOf("mcp.notion.log_expense"), parsed.mcpTools)
        assertTrue(parsed.instructionsMarkdown.contains("搜索瑞幸咖啡"))
        assertNotNull(parsed.macroPlan)
        assertEquals(2, parsed.macroPlan!!.steps.size)
    }

    @Test
    fun skillPromptInjectorMatchesByPackageOrTriggerAndRespectsDedupAndEnabled() {
        val coffee = sampleSkillWithMacro()
        val disabled = coffee.copy(id = "disabled", name = "停用技能", enabled = false)
        val other = SkillDefinition(
            id = "skill_wechat",
            name = "微信摘要",
            triggerKeywords = listOf("总结微信"),
            packageNames = listOf("com.tencent.mm"),
            instructionsMarkdown = "读取未读消息",
        )
        val all = listOf(coffee, disabled, other)

        // Match by foreground package
        val byPackage = SkillPromptInjector.matchRelevantSkills(
            skills = all,
            foregroundPackage = "com.sankuai.meituan",
            conversationTexts = listOf("随便看看"),
        )
        assertEquals(listOf("skill_coffee"), byPackage.map { it.id })

        // Deduplicate already injected IDs
        val deduped = SkillPromptInjector.matchRelevantSkills(
            skills = all,
            foregroundPackage = "com.sankuai.meituan",
            conversationTexts = listOf("帮我点咖啡"),
            alreadyInjectedIds = setOf("skill_coffee"),
        )
        assertTrue(deduped.isEmpty())

        // Match by trigger keyword
        val byTrigger = SkillPromptInjector.matchRelevantSkills(
            skills = all,
            foregroundPackage = null,
            conversationTexts = listOf("请帮我总结微信消息"),
        )
        assertEquals(listOf("skill_wechat"), byTrigger.map { it.id })

        // Render block
        val rendered = SkillPromptInjector.renderSkillsBlock(byPackage, "com.sankuai.meituan")
        assertNotNull(rendered)
        assertTrue(rendered!!.contains("<active_skills>"))
        assertTrue(rendered.contains("mcp.notion.log_expense"))

        // Direct macro matching only picks skills with macros
        val matchedMacro = SkillPromptInjector.findMatchingMacroSkill(all, "帮我点咖啡")
        assertEquals("skill_coffee", matchedMacro?.id)
        assertNull(SkillPromptInjector.findMatchingMacroSkill(all, "帮我总结微信"))
    }

    @Test
    fun macroPlanExtractorExtractsNormalizedSelectorsAndMcpStepsFromTrace() {
        val run = ExecutionRun(
            id = "run_100",
            sessionId = "sess_1",
            status = AgentState.COMPLETED,
            plannerModel = "gpt-4o",
        )
        val treeSnapshot = """
            App: 美团 (com.sankuai.meituan) | Screen: 1000x2000
            [1] btn "外卖" (100,400,300,600) [clickable]
            [2] input "搜索商家" (50,100,950,200) [editable]
        """.trimIndent()

        val steps = listOf(
            ExecutionStep(
                id = "s0",
                runId = run.id,
                stepIndex = 0,
                stepType = ExecutionStepType.TOOL_CALL,
                foregroundPackage = "com.sankuai.meituan",
                uiTreeSnapshot = treeSnapshot,
                toolName = DeviceToolNames.OPEN_APP,
                toolArgsJson = """{"package_name":"com.sankuai.meituan"}""",
                toolResultJson = """{"success":true}""",
            ),
            ExecutionStep(
                id = "s1",
                runId = run.id,
                stepIndex = 1,
                stepType = ExecutionStepType.TOOL_CALL,
                foregroundPackage = "com.sankuai.meituan",
                uiTreeSnapshot = treeSnapshot,
                toolName = DeviceToolNames.CLICK_NODE,
                toolArgsJson = """{"node_id":1}""",
                toolResultJson = """{"success":true}""",
            ),
            ExecutionStep(
                id = "s2",
                runId = run.id,
                stepIndex = 2,
                stepType = ExecutionStepType.TOOL_CALL,
                toolName = "mcp.notion.append_note",
                toolArgsJson = """{"text":"done"}""",
                toolResultJson = """{"ok":true}""",
            ),
        )

        val skill = MacroPlanExtractor.createSkillFromTrace(
            run = run,
            steps = steps,
            name = "美团外卖快捷宏",
            triggerKeywords = listOf("打开外卖"),
            originalGoal = "打开美团进入外卖",
        )
        assertNotNull(skill)
        val plan = skill!!.macroPlan!!
        assertEquals(3, plan.steps.size)
        assertEquals(MacroStepType.OPEN_APP, plan.steps[0].actionType)
        assertEquals(MacroStepType.CLICK_NODE, plan.steps[1].actionType)
        assertEquals("外卖", plan.steps[1].selector?.label)
        assertEquals(200, plan.steps[1].selector?.normalizedX)
        assertEquals(250, plan.steps[1].selector?.normalizedY)
        assertEquals(MacroStepType.MCP_TOOL, plan.steps[2].actionType)
        assertEquals(listOf("mcp.notion.append_note"), skill.mcpTools)
    }

    @Test
    fun macroPlanExtractorParsesOptionalViewIdFromCompactTreeSnapshot() {
        val run = ExecutionRun(
            id = "run_101",
            sessionId = "sess_1",
            status = AgentState.COMPLETED,
            plannerModel = "gpt-4o",
        )
        val treeWithViewId = """
            App: 示例商城 (com.demo.shop) | Screen: 1000x2000
            [1] btn "立即搜索" (100,200,300,400) [clickable, id=com.demo.shop:id/btn_search]
        """.trimIndent()
        val steps = listOf(
            ExecutionStep(
                id = "s0",
                runId = run.id,
                stepIndex = 0,
                stepType = ExecutionStepType.TOOL_CALL,
                foregroundPackage = "com.demo.shop",
                uiTreeSnapshot = treeWithViewId,
                toolName = DeviceToolNames.GET_SCREEN,
                toolArgsJson = "{}",
                toolResultJson = """{"success":true}""",
            ),
            ExecutionStep(
                id = "s1",
                runId = run.id,
                stepIndex = 1,
                stepType = ExecutionStepType.TOOL_CALL,
                foregroundPackage = "com.demo.shop",
                uiTreeSnapshot = treeWithViewId,
                toolName = DeviceToolNames.CLICK_NODE,
                toolArgsJson = """{"node_id":1}""",
                toolResultJson = """{"success":true}""",
            ),
        )
        val plan = MacroPlanExtractor.extractFromTrace(run, steps, name = "搜索宏")
        assertNotNull(plan)
        assertEquals("com.demo.shop:id/btn_search", plan!!.steps.single().selector?.viewId)
    }

    @Test
    fun screenStateAuditTreeSnapshotEndToEndPreservesViewIdForMacroExtraction() {
        val rawTree = """
            App: 示例商城 (com.demo.shop) | Screen: 1000x2000
            [1] btn "订单 id=42" (100,200,300,400) [clickable]
            [2] text "提示" (10,20,200,60)
        """.trimIndent()
        val screen = com.mobileagent.core.model.ScreenState(
            foregroundApp = com.mobileagent.core.model.ForegroundAppInfo(
                packageName = "com.demo.shop",
                appName = "示例商城",
            ),
            width = 1000,
            height = 2000,
            compactNodes = listOf(
                com.mobileagent.core.model.CompactUiNode(
                    nodeId = 1,
                    nodeKey = "n1",
                    role = "btn",
                    label = "订单 id=42",
                    bounds = com.mobileagent.core.model.UiBounds(100, 200, 300, 400),
                    normalizedBounds = com.mobileagent.core.model.NormalizedBounds(100, 100, 300, 200),
                    isClickable = true,
                    viewId = "com.demo.shop:id/order_confirm",
                ),
                com.mobileagent.core.model.CompactUiNode(
                    nodeId = 2,
                    nodeKey = "n2",
                    role = "text",
                    label = "提示",
                    bounds = com.mobileagent.core.model.UiBounds(10, 20, 200, 60),
                    normalizedBounds = com.mobileagent.core.model.NormalizedBounds(10, 10, 200, 30),
                    viewId = null,
                ),
            ),
            compactTreeText = rawTree,
        )

        val auditSnapshot = screen.buildAuditTreeSnapshot()
        // Prompt text itself remains unmodified (no extra tokens sent to LLM).
        assertEquals(rawTree, screen.compactTreeText)
        assertTrue(auditSnapshot.contains("id=com.demo.shop:id/order_confirm"))

        val run = ExecutionRun(
            id = "run_102",
            sessionId = "sess_1",
            status = AgentState.COMPLETED,
            plannerModel = "gpt-4o",
        )
        val steps = listOf(
            ExecutionStep(
                id = "s0",
                runId = run.id,
                stepIndex = 0,
                stepType = ExecutionStepType.TOOL_CALL,
                foregroundPackage = "com.demo.shop",
                uiTreeSnapshot = auditSnapshot,
                toolName = DeviceToolNames.GET_SCREEN,
                toolArgsJson = "{}",
                toolResultJson = """{"success":true}""",
            ),
            ExecutionStep(
                id = "s1",
                runId = run.id,
                stepIndex = 1,
                stepType = ExecutionStepType.TOOL_CALL,
                foregroundPackage = "com.demo.shop",
                uiTreeSnapshot = auditSnapshot,
                toolName = DeviceToolNames.CLICK_NODE,
                toolArgsJson = """{"node_id":1}""",
                toolResultJson = """{"success":true}""",
            ),
        )
        val plan = MacroPlanExtractor.extractFromTrace(run, steps, name = "订单确认宏")
        assertNotNull(plan)
        val selector = plan!!.steps.single().selector
        assertEquals("com.demo.shop:id/order_confirm", selector?.viewId)
        assertEquals("订单 id=42", selector?.label)
    }

    @Test
    fun skillCodecPreservesEmbeddedTripleBackticksAndSanitizesFrontmatterNewlines() {
        val skillWithBackticks = sampleSkillWithMacro().copy(
            name = "多行名称\n注入: false",
            description = "第一行\n第二行",
            macroPlan = sampleSkillWithMacro().macroPlan!!.copy(
                steps = listOf(
                    MacroStep(
                        stepIndex = 0,
                        actionType = MacroStepType.INPUT_TEXT,
                        toolName = DeviceToolNames.INPUT_TEXT,
                        description = "输入代码块",
                        textInput = "```kotlin\nprintln(1)\n```",
                    ),
                ),
            ),
        )
        val md = SkillCodec.encodeSkillToMarkdown(skillWithBackticks)
        val imported = SkillCodec.importAuto(md).getOrThrow().single()
        assertEquals("多行名称 注入: false", imported.name)
        assertEquals("第一行 第二行", imported.description)
        assertEquals(true, imported.enabled)
        assertNotNull(imported.macroPlan)
        assertEquals("```kotlin\nprintln(1)\n```", imported.macroPlan!!.steps.single().textInput)
    }

    @Test
    fun macroPlanExtractorParsesHeaderlessCompactTreeWithoutDroppingFirstNode() {
        val run = ExecutionRun(
            id = "run_103",
            sessionId = "sess_1",
            status = AgentState.COMPLETED,
            plannerModel = "gpt-4o",
        )
        val headerlessTree = """
            [1] btn "立即购买" (100,200,300,400) [clickable]
            [2] btn "取消" (400,200,600,400) [clickable]
        """.trimIndent()
        val steps = listOf(
            ExecutionStep(
                id = "s0",
                runId = run.id,
                stepIndex = 0,
                stepType = ExecutionStepType.TOOL_CALL,
                foregroundPackage = "com.demo.shop",
                uiTreeSnapshot = headerlessTree,
                toolName = DeviceToolNames.GET_SCREEN,
                toolArgsJson = "{}",
                toolResultJson = """{"success":true}""",
            ),
            ExecutionStep(
                id = "s1",
                runId = run.id,
                stepIndex = 1,
                stepType = ExecutionStepType.TOOL_CALL,
                foregroundPackage = "com.demo.shop",
                uiTreeSnapshot = headerlessTree,
                toolName = DeviceToolNames.CLICK_NODE,
                toolArgsJson = """{"node_id":1}""",
                toolResultJson = """{"success":true}""",
            ),
        )
        val plan = MacroPlanExtractor.extractFromTrace(run, steps, name = "无头树宏")
        assertNotNull(plan)
        assertEquals("立即购买", plan!!.steps.single().selector?.label)
    }
}
