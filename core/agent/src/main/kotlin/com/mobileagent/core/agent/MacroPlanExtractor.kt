package com.mobileagent.core.agent

import com.mobileagent.core.agent.device.DeviceToolNames
import com.mobileagent.core.model.ExecutionRun
import com.mobileagent.core.model.ExecutionStep
import com.mobileagent.core.model.ExecutionStepType
import com.mobileagent.core.model.MacroNodeSelector
import com.mobileagent.core.model.MacroParameter
import com.mobileagent.core.model.MacroPlan
import com.mobileagent.core.model.MacroScreenExpectation
import com.mobileagent.core.model.MacroStep
import com.mobileagent.core.model.MacroStepType
import com.mobileagent.core.model.SafetyDecision
import com.mobileagent.core.model.SkillDefinition
import com.mobileagent.core.model.SomCoordinateMapper
import com.mobileagent.core.model.ToolNamespace
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.util.UUID

internal data class ParsedCompactNode(
    val nodeId: Int,
    val role: String,
    val label: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val viewId: String? = null,
) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
}

internal data class ParsedCompactScreen(
    val packageName: String?,
    val width: Int,
    val height: Int,
    val nodes: Map<Int, ParsedCompactNode>,
    val anchorLabels: List<String>,
)

/**
 * Parses compact UI tree text produced by `UiTreePruner` back into structured node metadata so
 * historical [ExecutionStep] snapshots can be solidified into deterministic [MacroPlan] steps.
 */
internal object CompactTreeSnapshotParser {
    private val HEADER_PKG_REGEX = Regex("\\(([A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+)\\)")
    private val HEADER_SCREEN_REGEX = Regex("Screen:\\s*(\\d+)x(\\d+)")
    private val NODE_LINE_REGEX = Regex(
        """^\[(\d+)]\s+(\S+)(?:\s+"((?:\\.|[^"\\])*)")?\s+\((\d+),(\d+),(\d+),(\d+)\)(.*)$""",
    )
    private val VIEW_ID_REGEX = Regex("""\bid=([^\s,\]]+)""")

    fun parse(snapshotText: String?): ParsedCompactScreen? {
        if (snapshotText.isNullOrBlank()) return null
        val lines = snapshotText.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.isEmpty()) return null

        val firstLine = lines.first()
        val hasHeader = !NODE_LINE_REGEX.matches(firstLine)
        val pkg = if (hasHeader) HEADER_PKG_REGEX.find(firstLine)?.groupValues?.getOrNull(1) else null
        val screenMatch = if (hasHeader) HEADER_SCREEN_REGEX.find(firstLine) else null
        val width = screenMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1080
        val height = screenMatch?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 2400

        val nodes = LinkedHashMap<Int, ParsedCompactNode>()
        val anchors = mutableListOf<String>()
        val nodeLines = if (hasHeader) lines.drop(1) else lines
        for (line in nodeLines) {
            val m = NODE_LINE_REGEX.matchEntire(line) ?: continue
            val nodeId = m.groupValues[1].toIntOrNull() ?: continue
            val role = m.groupValues[2]
            val label = m.groupValues[3].replace("\\\"", "\"").trim()
            val left = m.groupValues[4].toIntOrNull() ?: continue
            val top = m.groupValues[5].toIntOrNull() ?: continue
            val right = m.groupValues[6].toIntOrNull() ?: continue
            val bottom = m.groupValues[7].toIntOrNull() ?: continue
            val suffix = m.groupValues.getOrNull(8).orEmpty()
            val viewId = VIEW_ID_REGEX.find(suffix)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
            nodes[nodeId] = ParsedCompactNode(nodeId, role, label, left, top, right, bottom, viewId)
            if (label.length in 2..20 && anchors.size < 3 && label !in anchors) {
                anchors.add(label)
            }
        }
        return ParsedCompactScreen(
            packageName = pkg,
            width = width,
            height = height,
            nodes = nodes,
            anchorLabels = anchors,
        )
    }
}

/**
 * Extracts deterministic [MacroPlan] and structured [SkillDefinition] artifacts from a completed
 * [ExecutionRun] trace.
 */
object MacroPlanExtractor {
    private val json = Json { ignoreUnknownKeys = true }

    private val nonReusableDeviceTools = setOf(
        DeviceToolNames.GET_SCREEN,
        DeviceToolNames.LIST_APPS,
        DeviceToolNames.REQUEST_HUMAN_TAKEOVER,
    )

    fun extractFromTrace(
        run: ExecutionRun,
        steps: List<ExecutionStep>,
        name: String,
        originalGoal: String = "",
        parameterizeInputs: Boolean = false,
        parameterOverrides: Map<String, MacroParameter> = emptyMap(),
    ): MacroPlan? {
        val sortedSteps = steps.sortedWith(compareBy<ExecutionStep> { it.stepIndex }.thenBy { it.timestamp })
        val macroSteps = mutableListOf<MacroStep>()
        var lastParsedScreen: ParsedCompactScreen? = null
        var firstTargetPackage: String? = null

        for (step in sortedSteps) {
            val preScreen = lastParsedScreen
            val postScreen = CompactTreeSnapshotParser.parse(step.uiTreeSnapshot)

            if (step.stepType == ExecutionStepType.TOOL_CALL &&
                step.safetyDecision != SafetyDecision.DENIED &&
                step.safetyDecision != SafetyDecision.BLOCKED &&
                !isErrorResult(step.toolResultJson)
            ) {
                val toolName = step.toolName.orEmpty()
                val args = parseArgsObject(step.toolArgsJson)
                val extracted = extractSingleStep(
                    macroIndex = macroSteps.size,
                    toolName = toolName,
                    args = args,
                    step = step,
                    preScreen = preScreen,
                    postScreen = postScreen,
                )
                if (extracted != null) {
                    macroSteps.add(extracted)
                    if (firstTargetPackage == null) {
                        firstTargetPackage = extracted.packageName
                            ?: extracted.postExpectation?.expectedPackageName
                            ?: step.foregroundPackage
                    }
                }
            }

            if (postScreen != null) {
                lastParsedScreen = postScreen
            }
        }

        if (macroSteps.isEmpty()) return null

        val parameters = mutableListOf<MacroParameter>()
        val finalSteps = if (!parameterizeInputs) {
            macroSteps
        } else {
            val inputStepIndices = macroSteps.indices.filter { idx ->
                val s = macroSteps[idx]
                s.actionType == MacroStepType.INPUT_TEXT && !s.textInput.isNullOrBlank()
            }
            val singleInput = inputStepIndices.size == 1
            var paramOrdinal = 0
            macroSteps.map { step ->
                if (step.actionType == MacroStepType.INPUT_TEXT && !step.textInput.isNullOrBlank()) {
                    paramOrdinal++
                    val defaultKey = if (singleInput) "query" else "input_$paramOrdinal"
                    val override = parameterOverrides[defaultKey]
                    val key = override?.key?.trim()?.takeIf { it.isNotEmpty() } ?: defaultKey
                    val defaultLabel = step.selector?.label?.trim()?.take(18)?.takeIf { it.isNotEmpty() }
                        ?: if (singleInput) "输入内容" else "输入内容 #$paramOrdinal"
                    val param = MacroParameter(
                        key = key,
                        label = override?.label?.trim()?.takeIf { it.isNotEmpty() } ?: defaultLabel,
                        defaultValue = override?.defaultValue ?: step.textInput.orEmpty(),
                        description = override?.description ?: "替换步骤 #${step.stepIndex + 1} 的输入文本",
                    )
                    if (parameters.none { it.key == param.key }) {
                        parameters.add(param)
                    }
                    step.copy(
                        textInput = "{{$key}}",
                        description = "输入参数「${param.label}」" + if (step.submit) "并提交" else "",
                    )
                } else {
                    step
                }
            }
        }

        return MacroPlan(
            id = "macro_${UUID.randomUUID()}",
            name = name.trim().ifEmpty { "快捷宏 ${run.id.take(6)}" },
            sourceRunId = run.id,
            originalGoal = originalGoal.trim(),
            targetPackageName = firstTargetPackage,
            steps = finalSteps,
            parameters = parameters,
            createdAt = System.currentTimeMillis(),
        )
    }

    fun createSkillFromTrace(
        run: ExecutionRun,
        steps: List<ExecutionStep>,
        name: String,
        triggerKeywords: List<String> = emptyList(),
        originalGoal: String = "",
        parameterizeInputs: Boolean = false,
        parameterOverrides: Map<String, MacroParameter> = emptyMap(),
    ): SkillDefinition? {
        val plan = extractFromTrace(
            run = run,
            steps = steps,
            name = name,
            originalGoal = originalGoal,
            parameterizeInputs = parameterizeInputs,
            parameterOverrides = parameterOverrides,
        ) ?: return null
        val packages = buildList {
            plan.targetPackageName?.let(::add)
            plan.steps.forEach { s ->
                s.packageName?.let(::add)
                s.preCondition?.expectedPackageName?.let(::add)
                s.postExpectation?.expectedPackageName?.let(::add)
            }
        }.map { it.trim() }.filter { it.isNotEmpty() }.distinct()

        val mcpTools = plan.steps
            .filter { it.actionType == MacroStepType.MCP_TOOL }
            .map { it.toolName }
            .distinct()

        val instructions = buildString {
            if (originalGoal.isNotBlank()) {
                appendLine("目标：${originalGoal.trim()}")
                appendLine()
            }
            appendLine("执行步骤参考：")
            plan.steps.forEachIndexed { idx, s ->
                appendLine("${idx + 1}. ${s.description.ifBlank { s.toolName }}")
            }
        }.trimEnd()

        val cleanName = name.trim().ifEmpty { plan.name }
        val cleanTriggers = triggerKeywords
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf(cleanName) }
            .distinct()

        val now = System.currentTimeMillis()
        return SkillDefinition(
            id = "skill_${UUID.randomUUID()}",
            name = cleanName,
            description = if (originalGoal.isNotBlank()) {
                "由执行轨迹固化（${plan.steps.size} 步）：${originalGoal.take(60)}"
            } else {
                "由执行轨迹固化的确定性快捷宏（${plan.steps.size} 步）"
            },
            triggerKeywords = cleanTriggers,
            packageNames = packages,
            instructionsMarkdown = instructions,
            mcpTools = mcpTools,
            macroPlan = plan,
            enabled = true,
            createdAt = now,
            updatedAt = now,
        )
    }

    private fun extractSingleStep(
        macroIndex: Int,
        toolName: String,
        args: JsonObject,
        step: ExecutionStep,
        preScreen: ParsedCompactScreen?,
        postScreen: ParsedCompactScreen?,
    ): MacroStep? {
        if (toolName.isBlank() || toolName in nonReusableDeviceTools) return null

        val preExpectation = preScreen?.let { screen ->
            val pkg = screen.packageName?.takeIf { it.isNotBlank() }
            if (pkg != null) {
                MacroScreenExpectation(
                    expectedPackageName = pkg,
                    requiredNodeLabels = screen.anchorLabels.take(1),
                )
            } else {
                null
            }
        }
        val postPkg = (postScreen?.packageName ?: step.foregroundPackage)?.takeIf { it.isNotBlank() }
        val postExpectation = postPkg?.let { MacroScreenExpectation(expectedPackageName = it) }

        return when {
            toolName == DeviceToolNames.OPEN_APP -> {
                val pkg = args.stringField("package_name") ?: return null
                MacroStep(
                    stepIndex = macroIndex,
                    actionType = MacroStepType.OPEN_APP,
                    toolName = toolName,
                    description = "打开应用 $pkg",
                    packageName = pkg,
                    postExpectation = MacroScreenExpectation(expectedPackageName = pkg),
                )
            }

            toolName == DeviceToolNames.OPEN_URL -> {
                val url = args.stringField("url") ?: return null
                MacroStep(
                    stepIndex = macroIndex,
                    actionType = MacroStepType.OPEN_URL,
                    toolName = toolName,
                    description = "打开链接 ${url.take(48)}",
                    url = url,
                    postExpectation = postExpectation,
                )
            }

            toolName == DeviceToolNames.CLICK_NODE -> {
                val nodeId = args.intField("node_id") ?: return null
                val selector = buildSelectorFromPreScreen(nodeId, preScreen) ?: return null
                val labelHint = selector.label?.takeIf { it.isNotBlank() } ?: "节点 #$nodeId"
                MacroStep(
                    stepIndex = macroIndex,
                    actionType = MacroStepType.CLICK_NODE,
                    toolName = toolName,
                    description = "点击「$labelHint」",
                    selector = selector,
                    preCondition = preExpectation,
                    postExpectation = postExpectation,
                )
            }

            toolName == DeviceToolNames.CLICK_POINT -> {
                val x = args.intField("x") ?: return null
                val y = args.intField("y") ?: return null
                MacroStep(
                    stepIndex = macroIndex,
                    actionType = MacroStepType.CLICK_POINT,
                    toolName = toolName,
                    description = "点击归一化坐标 ($x, $y)",
                    selector = MacroNodeSelector(normalizedX = x, normalizedY = y),
                    preCondition = preExpectation,
                    postExpectation = postExpectation,
                )
            }

            toolName == DeviceToolNames.LONG_PRESS -> {
                val nodeId = args.intField("node_id")
                val x = args.intField("x")
                val y = args.intField("y")
                val durationMs = args.longField("duration_ms") ?: 600L
                val selector = when {
                    nodeId != null -> buildSelectorFromPreScreen(nodeId, preScreen)
                    x != null && y != null -> MacroNodeSelector(normalizedX = x, normalizedY = y)
                    else -> null
                } ?: return null
                MacroStep(
                    stepIndex = macroIndex,
                    actionType = MacroStepType.LONG_PRESS,
                    toolName = toolName,
                    description = "长按「${selector.label ?: "坐标(${selector.normalizedX},${selector.normalizedY})"}」",
                    selector = selector,
                    durationMs = durationMs,
                    preCondition = preExpectation,
                    postExpectation = postExpectation,
                )
            }

            toolName == DeviceToolNames.INPUT_TEXT -> {
                val text = args.stringField("text") ?: return null
                val nodeId = args.intField("node_id")
                val submit = args.booleanField("submit") ?: false
                val selector = nodeId?.let { buildSelectorFromPreScreen(it, preScreen) }
                MacroStep(
                    stepIndex = macroIndex,
                    actionType = MacroStepType.INPUT_TEXT,
                    toolName = toolName,
                    description = "输入文本「${text.take(24)}」" + if (submit) "并提交" else "",
                    selector = selector,
                    textInput = text,
                    submit = submit,
                    preCondition = preExpectation,
                    postExpectation = postExpectation,
                )
            }

            toolName == DeviceToolNames.SWIPE -> {
                val direction = args.stringField("direction")
                val sx = args.intField("start_x")
                val sy = args.intField("start_y")
                val ex = args.intField("end_x")
                val ey = args.intField("end_y")
                if (direction == null && (sx == null || sy == null || ex == null || ey == null)) {
                    return null
                }
                MacroStep(
                    stepIndex = macroIndex,
                    actionType = MacroStepType.SWIPE,
                    toolName = toolName,
                    description = direction?.let { "向 $it 滑动" } ?: "滑动 ($sx,$sy)->($ex,$ey)",
                    swipeDirection = direction,
                    swipeStartX = sx,
                    swipeStartY = sy,
                    swipeEndX = ex,
                    swipeEndY = ey,
                    durationMs = args.longField("duration_ms") ?: 350L,
                    preCondition = preExpectation,
                )
            }

            toolName == DeviceToolNames.SCROLL_TO_TEXT -> {
                val targetText = args.stringField("text") ?: return null
                val direction = args.stringField("direction") ?: "up"
                val maxSwipes = args.intField("max_swipes") ?: 5
                MacroStep(
                    stepIndex = macroIndex,
                    actionType = MacroStepType.SCROLL_TO_TEXT,
                    toolName = toolName,
                    description = "滚动查找「${targetText.take(20)}」",
                    swipeDirection = direction,
                    targetText = targetText,
                    maxSwipes = maxSwipes,
                    preCondition = preExpectation,
                    postExpectation = postExpectation,
                )
            }

            toolName == DeviceToolNames.NAVIGATE -> {
                val action = args.stringField("action") ?: return null
                MacroStep(
                    stepIndex = macroIndex,
                    actionType = MacroStepType.NAVIGATE,
                    toolName = toolName,
                    description = "系统导航：$action",
                    navigateAction = action,
                )
            }

            toolName == DeviceToolNames.WAIT -> {
                val seconds = args.doubleField("seconds") ?: 1.0
                MacroStep(
                    stepIndex = macroIndex,
                    actionType = MacroStepType.WAIT,
                    toolName = toolName,
                    description = "等待 ${seconds} 秒",
                    waitSeconds = seconds,
                )
            }

            toolName.startsWith(ToolNamespace.MCP_PREFIX) -> {
                MacroStep(
                    stepIndex = macroIndex,
                    actionType = MacroStepType.MCP_TOOL,
                    toolName = toolName,
                    description = "调用 MCP 工具 $toolName",
                    mcpArgumentsJson = step.toolArgsJson ?: "{}",
                )
            }

            else -> null
        }
    }

    private fun buildSelectorFromPreScreen(
        nodeId: Int,
        preScreen: ParsedCompactScreen?,
    ): MacroNodeSelector? {
        val node = preScreen?.nodes?.get(nodeId) ?: return null
        val (normX, normY) = SomCoordinateMapper.toNormalized(
            pixelX = node.centerX,
            pixelY = node.centerY,
            screenWidth = preScreen.width,
            screenHeight = preScreen.height,
        )
        return MacroNodeSelector(
            label = node.label.takeIf { it.isNotBlank() },
            viewId = node.viewId?.takeIf { it.isNotBlank() },
            role = node.role.takeIf { it.isNotBlank() },
            normalizedX = normX,
            normalizedY = normY,
        )
    }

    private fun parseArgsObject(raw: String?): JsonObject {
        if (raw.isNullOrBlank()) return JsonObject(emptyMap())
        return runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: JsonObject(emptyMap())
    }

    private fun isErrorResult(rawResult: String?): Boolean {
        if (rawResult.isNullOrBlank()) return false
        val obj = runCatching { json.parseToJsonElement(rawResult) as? JsonObject }.getOrNull()
            ?: return false
        val success = (obj["success"] as? JsonPrimitive)?.booleanOrNull
        if (success == false) return true
        return obj.containsKey("error")
    }

    private fun JsonObject.stringField(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.intField(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.longField(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull

    private fun JsonObject.doubleField(key: String): Double? =
        (this[key] as? JsonPrimitive)?.doubleOrNull

    private fun JsonObject.booleanField(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull
}
