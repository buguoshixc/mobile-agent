package com.mobileagent.core.agent.device

import com.mobileagent.core.agent.AgentTool
import com.mobileagent.core.model.ForegroundAppInfo
import com.mobileagent.core.model.ScreenState
import com.mobileagent.core.model.ToolDefinition
import com.mobileagent.core.model.ToolExecutionResult
import com.mobileagent.core.model.ToolRiskHint
import com.mobileagent.core.model.ToolSource
import com.mobileagent.core.safety.UrlRiskAssessment
import com.mobileagent.core.safety.UrlSafetyPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

object DeviceToolNames {
    const val GET_SCREEN = "device.get_screen"
    const val LIST_APPS = "device.list_apps"
    const val OPEN_APP = "device.open_app"
    const val OPEN_URL = "device.open_url"
    const val CLICK_NODE = "device.click_node"
    const val CLICK_POINT = "device.click_point"
    const val LONG_PRESS = "device.long_press"
    const val INPUT_TEXT = "device.input_text"
    const val SWIPE = "device.swipe"
    const val SCROLL_TO_TEXT = "device.scroll_to_text"
    const val NAVIGATE = "device.navigate"
    const val WAIT = "device.wait"
    const val REQUEST_HUMAN_TAKEOVER = "device.request_human_takeover"

    val ALL: Set<String> = setOf(
        GET_SCREEN,
        LIST_APPS,
        OPEN_APP,
        OPEN_URL,
        CLICK_NODE,
        CLICK_POINT,
        LONG_PRESS,
        INPUT_TEXT,
        SWIPE,
        SCROLL_TO_TEXT,
        NAVIGATE,
        WAIT,
        REQUEST_HUMAN_TAKEOVER,
    )
}

object DeviceToolFactory {
    fun createAll(gateway: DeviceAutomationGateway): List<AgentTool> = listOf(
        GetScreenTool(gateway),
        ListAppsTool(gateway),
        OpenAppTool(gateway),
        OpenUrlTool(gateway),
        ClickNodeTool(gateway),
        ClickPointTool(gateway),
        LongPressTool(gateway),
        InputTextTool(gateway),
        SwipeTool(gateway),
        ScrollToTextTool(gateway),
        NavigateTool(gateway),
        WaitTool(gateway),
        RequestHumanTakeoverTool(gateway),
    )
}

internal fun foregroundAppLabel(info: ForegroundAppInfo?): String {
    if (info == null) return "unknown"
    val appName = info.appName?.takeIf { it.isNotBlank() }
    return if (appName != null) "$appName (${info.packageName})" else info.packageName
}

private val toolJson = Json { encodeDefaults = true }

private abstract class DeviceAgentTool(
    override val definition: ToolDefinition,
    protected val gateway: DeviceAutomationGateway,
) : AgentTool {
    final override suspend fun execute(
        callId: String,
        arguments: JsonObject,
    ): ToolExecutionResult {
        return try {
            executeDeviceTool(callId, arguments)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            errorResult(
                callId = callId,
                errorCode = "TOOL_EXECUTION_ERROR",
                message = e.message ?: e::class.simpleName ?: "未知错误",
            )
        }
    }

    protected abstract suspend fun executeDeviceTool(
        callId: String,
        arguments: JsonObject,
    ): ToolExecutionResult

    protected fun successResult(
        callId: String,
        payload: JsonObject,
        metadata: Map<String, String> = emptyMap(),
    ): ToolExecutionResult = ToolExecutionResult(
        callId = callId,
        toolName = definition.name,
        content = toolJson.encodeToString(JsonObject.serializer(), payload),
        metadata = metadata,
    )

    protected fun actionResult(
        callId: String,
        outcome: DeviceActionOutcome,
        extra: JsonObjectBuilder.() -> Unit = {},
    ): ToolExecutionResult {
        val payload = buildJsonObject {
            put("success", outcome.success)
            put("message", outcome.message)
            extra()
            outcome.updatedScreen?.let { screen ->
                put("updatedScreen", buildScreenSummary(screen))
            }
        }
        val metadata = outcome.updatedScreen?.let { screen ->
            mapOf(
                "screenSignature" to screen.screenSignature,
                "foregroundPackage" to (screen.foregroundApp?.packageName ?: ""),
                "isSecureScreen" to screen.isSecureScreen.toString(),
            )
        } ?: emptyMap()
        return successResult(callId, payload, metadata).copy(isError = !outcome.success)
    }

    protected fun invalidArgs(callId: String, message: String): ToolExecutionResult =
        errorResult(callId, "INVALID_ARGUMENTS", message)

    protected fun errorResult(
        callId: String,
        errorCode: String,
        message: String,
    ): ToolExecutionResult = ToolExecutionResult(
        callId = callId,
        toolName = definition.name,
        content = toolJson.encodeToString(
            JsonObject.serializer(),
            buildJsonObject {
                put("success", false)
                put("error", errorCode)
                put("message", message)
            },
        ),
        isError = true,
    )
}

private class GetScreenTool(gateway: DeviceAutomationGateway) : DeviceAgentTool(
    definition = ToolDefinition(
        name = DeviceToolNames.GET_SCREEN,
        description = "获取当前屏幕的精简 UI 树；include_visual=true 时按需附带 Set-of-Mark 标注截图。",
        inputSchema = objectSchema(
            properties = buildJsonObject {
                put(
                    "include_visual",
                    booleanProperty(
                        description = "是否附带 SoM 视觉标注截图，默认 false",
                        default = false,
                    ),
                )
            },
        ),
        riskHint = ToolRiskHint.READ_ONLY,
        source = ToolSource.DEVICE,
    ),
    gateway = gateway,
) {
    override suspend fun executeDeviceTool(
        callId: String,
        arguments: JsonObject,
    ): ToolExecutionResult {
        val includeVisual = arguments.booleanOrDefault("include_visual", false)
        val screen = gateway.captureScreen(includeVisual = includeVisual)
        val foregroundPackage = screen.foregroundApp?.packageName ?: ""
        val payload = buildJsonObject {
            put("foregroundApp", foregroundAppLabel(screen.foregroundApp))
            put("foregroundPackage", foregroundPackage)
            put("screenWidth", screen.width)
            put("screenHeight", screen.height)
            put("compactTree", screen.compactTreeText)
            put("nodeCount", screen.compactNodes.size)
            put("visualIncluded", screen.hasSomImage)
            put("isSecureScreen", screen.isSecureScreen)
            put("coordinateSpace", "[0, 1000]")
            put("treeBoundsSpace", "pixel")
            put("hasSomImage", screen.hasSomImage)
            put("screenSignature", screen.screenSignature)
            put("screenshotPath", screen.screenshotPath ?: "")
        }
        return successResult(
            callId = callId,
            payload = payload,
            metadata = mapOf(
                "hasSomImage" to screen.hasSomImage.toString(),
                "screenSignature" to screen.screenSignature,
                "isSecureScreen" to screen.isSecureScreen.toString(),
                "foregroundPackage" to foregroundPackage,
                "screenshotPath" to (screen.screenshotPath ?: ""),
            ),
        )
    }
}

private class ListAppsTool(gateway: DeviceAutomationGateway) : DeviceAgentTool(
    definition = ToolDefinition(
        name = DeviceToolNames.LIST_APPS,
        description = "列出已安装可启动应用，可按关键词过滤并返回包名与应用名。",
        inputSchema = objectSchema(
            properties = buildJsonObject {
                put(
                    "query",
                    stringProperty("可选的应用名/包名过滤关键词"),
                )
            },
        ),
        riskHint = ToolRiskHint.READ_ONLY,
        source = ToolSource.DEVICE,
    ),
    gateway = gateway,
) {
    override suspend fun executeDeviceTool(
        callId: String,
        arguments: JsonObject,
    ): ToolExecutionResult {
        val query = arguments.stringOrNull("query")?.trim()?.takeIf { it.isNotBlank() }
        val apps = gateway.listApps(query)
        val payload = buildJsonObject {
            put("count", apps.size)
            if (query != null) put("query", query)
            put(
                "apps",
                buildJsonArray {
                    apps.forEach { app ->
                        add(
                            buildJsonObject {
                                put("packageName", app.packageName)
                                put("appName", app.appName)
                            },
                        )
                    }
                },
            )
        }
        return successResult(callId, payload)
    }
}

private class OpenAppTool(gateway: DeviceAutomationGateway) : DeviceAgentTool(
    definition = ToolDefinition(
        name = DeviceToolNames.OPEN_APP,
        description = "通过包名拉起目标 App。",
        inputSchema = objectSchema(
            properties = buildJsonObject {
                put("package_name", stringProperty("目标应用包名，例如 com.sankuai.meituan"))
            },
            required = listOf("package_name"),
        ),
        riskHint = ToolRiskHint.MUTATING,
        source = ToolSource.DEVICE,
    ),
    gateway = gateway,
) {
    override suspend fun executeDeviceTool(
        callId: String,
        arguments: JsonObject,
    ): ToolExecutionResult {
        val packageName = arguments.stringOrNull("package_name")?.trim()?.takeIf { it.isNotBlank() }
            ?: return invalidArgs(callId, "缺少必填参数 package_name")
        val outcome = gateway.openApp(packageName)
        return actionResult(callId, outcome) {
            put("packageName", packageName)
        }
    }
}

private class OpenUrlTool(gateway: DeviceAutomationGateway) : DeviceAgentTool(
    definition = ToolDefinition(
        name = DeviceToolNames.OPEN_URL,
        description = "通过系统 ACTION_VIEW 直接打开 https:// 网页或应用深链（如 bilibili://、meituan://），一步直达目标页面，禁止危险协议。",
        inputSchema = objectSchema(
            properties = buildJsonObject {
                put("url", stringProperty("要打开的完整 URL 或应用 Deep Link，例如 https://example.com"))
            },
            required = listOf("url"),
        ),
        riskHint = ToolRiskHint.MUTATING,
        source = ToolSource.DEVICE,
    ),
    gateway = gateway,
) {
    override suspend fun executeDeviceTool(
        callId: String,
        arguments: JsonObject,
    ): ToolExecutionResult {
        val url = arguments.stringOrNull("url")?.trim()?.takeIf { it.isNotBlank() }
            ?: return invalidArgs(callId, "缺少必填参数 url")
        val risk = UrlSafetyPolicy.assess(url)
        if (risk is UrlRiskAssessment.Blocked) {
            return errorResult(callId, "URL_BLOCKED", risk.reason)
        }
        val outcome = gateway.openUrl(url)
        return actionResult(callId, outcome) {
            put("url", url)
        }
    }
}

private class ClickNodeTool(gateway: DeviceAutomationGateway) : DeviceAgentTool(
    definition = ToolDefinition(
        name = DeviceToolNames.CLICK_NODE,
        description = "点击当前 UI 树中指定 node_id 对应的元素。",
        inputSchema = objectSchema(
            properties = buildJsonObject {
                put("node_id", integerProperty("UI 树节点编号"))
            },
            required = listOf("node_id"),
        ),
        riskHint = ToolRiskHint.MUTATING,
        source = ToolSource.DEVICE,
    ),
    gateway = gateway,
) {
    override suspend fun executeDeviceTool(
        callId: String,
        arguments: JsonObject,
    ): ToolExecutionResult {
        val nodeId = arguments.intOrNull("node_id")
            ?: return invalidArgs(callId, "缺少必填整数参数 node_id")
        val outcome = gateway.clickNode(nodeId)
        return actionResult(callId, outcome) {
            put("nodeId", nodeId)
        }
    }
}

private class ClickPointTool(gateway: DeviceAutomationGateway) : DeviceAgentTool(
    definition = ToolDefinition(
        name = DeviceToolNames.CLICK_POINT,
        description = "点击归一化坐标 (x, y)，坐标空间为 [0, 1000]，用于无 UI 节点的纯视觉场景。",
        inputSchema = objectSchema(
            properties = buildJsonObject {
                put("x", integerProperty("归一化横坐标，范围 0..1000", minimum = 0, maximum = 1000))
                put("y", integerProperty("归一化纵坐标，范围 0..1000", minimum = 0, maximum = 1000))
            },
            required = listOf("x", "y"),
        ),
        riskHint = ToolRiskHint.MUTATING,
        source = ToolSource.DEVICE,
    ),
    gateway = gateway,
) {
    override suspend fun executeDeviceTool(
        callId: String,
        arguments: JsonObject,
    ): ToolExecutionResult {
        val x = arguments.intOrNull("x")
            ?: return invalidArgs(callId, "缺少必填整数参数 x")
        val y = arguments.intOrNull("y")
            ?: return invalidArgs(callId, "缺少必填整数参数 y")
        if (x !in 0..1000 || y !in 0..1000) {
            return invalidArgs(callId, "坐标 x/y 必须在 [0, 1000] 范围内")
        }
        val outcome = gateway.clickPoint(x, y)
        return actionResult(callId, outcome) {
            put("x", x)
            put("y", y)
        }
    }
}

private class LongPressTool(gateway: DeviceAutomationGateway) : DeviceAgentTool(
    definition = ToolDefinition(
        name = DeviceToolNames.LONG_PRESS,
        description = "长按指定节点或归一化坐标，坐标空间为 [0, 1000]。",
        inputSchema = objectSchema(
            properties = buildJsonObject {
                put("node_id", integerProperty("可选的 UI 树节点编号"))
                put("x", integerProperty("可选的归一化横坐标，范围 0..1000", minimum = 0, maximum = 1000))
                put("y", integerProperty("可选的归一化纵坐标，范围 0..1000", minimum = 0, maximum = 1000))
                put("duration_ms", integerProperty("长按时长（毫秒），默认 600", default = 600))
            },
        ),
        riskHint = ToolRiskHint.MUTATING,
        source = ToolSource.DEVICE,
    ),
    gateway = gateway,
) {
    override suspend fun executeDeviceTool(
        callId: String,
        arguments: JsonObject,
    ): ToolExecutionResult {
        val nodeId = arguments.intOrNull("node_id")
        val x = arguments.intOrNull("x")
        val y = arguments.intOrNull("y")
        if ((x == null) != (y == null)) {
            return invalidArgs(callId, "参数 x 和 y 必须同时提供")
        }
        if (nodeId == null && (x == null || y == null)) {
            return invalidArgs(callId, "必须提供 node_id 或成对的归一化坐标 (x, y)")
        }
        if ((x != null && x !in 0..1000) || (y != null && y !in 0..1000)) {
            return invalidArgs(callId, "坐标 x/y 必须在 [0, 1000] 范围内")
        }
        val durationMs = arguments.longOrNull("duration_ms") ?: 600L
        val outcome = gateway.longPress(
            nodeId = nodeId,
            normX = x,
            normY = y,
            durationMs = durationMs,
        )
        return actionResult(callId, outcome) {
            if (nodeId != null) put("nodeId", nodeId)
            if (x != null) put("x", x)
            if (y != null) put("y", y)
            put("durationMs", durationMs)
        }
    }
}

private class InputTextTool(gateway: DeviceAutomationGateway) : DeviceAgentTool(
    definition = ToolDefinition(
        name = DeviceToolNames.INPUT_TEXT,
        description = "向指定节点或当前焦点输入文本，可选 submit=true 提交。",
        inputSchema = objectSchema(
            properties = buildJsonObject {
                put("text", stringProperty("要输入的文本"))
                put("node_id", integerProperty("可选的目标节点编号"))
                put("submit", booleanProperty("输入后是否立即提交，默认 false", default = false))
            },
            required = listOf("text"),
        ),
        riskHint = ToolRiskHint.MUTATING,
        source = ToolSource.DEVICE,
    ),
    gateway = gateway,
) {
    override suspend fun executeDeviceTool(
        callId: String,
        arguments: JsonObject,
    ): ToolExecutionResult {
        val text = arguments.stringOrNull("text")
            ?: return invalidArgs(callId, "缺少必填参数 text")
        val nodeId = arguments.intOrNull("node_id")
        val submit = arguments.booleanOrDefault("submit", false)
        val outcome = gateway.inputText(
            text = text,
            nodeId = nodeId,
            submit = submit,
        )
        return actionResult(callId, outcome) {
            if (nodeId != null) put("nodeId", nodeId)
            put("submit", submit)
        }
    }
}

private class SwipeTool(gateway: DeviceAutomationGateway) : DeviceAgentTool(
    definition = ToolDefinition(
        name = DeviceToolNames.SWIPE,
        description = "滑动屏幕，支持语义方向 up/down/left/right 或归一化起止坐标 [0, 1000]。",
        inputSchema = objectSchema(
            properties = buildJsonObject {
                put(
                    "direction",
                    stringProperty(
                        description = "语义滑动方向",
                        enumValues = listOf("up", "down", "left", "right"),
                    ),
                )
                put("start_x", integerProperty("起点归一化 x，范围 0..1000", minimum = 0, maximum = 1000))
                put("start_y", integerProperty("起点归一化 y，范围 0..1000", minimum = 0, maximum = 1000))
                put("end_x", integerProperty("终点归一化 x，范围 0..1000", minimum = 0, maximum = 1000))
                put("end_y", integerProperty("终点归一化 y，范围 0..1000", minimum = 0, maximum = 1000))
                put("duration_ms", integerProperty("滑动时长（毫秒），默认 350", default = 350))
            },
        ),
        riskHint = ToolRiskHint.MUTATING,
        source = ToolSource.DEVICE,
    ),
    gateway = gateway,
) {
    override suspend fun executeDeviceTool(
        callId: String,
        arguments: JsonObject,
    ): ToolExecutionResult {
        val direction = arguments.stringOrNull("direction")?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
        if (direction != null && direction !in swipeDirections) {
            return invalidArgs(callId, "direction 必须是 up/down/left/right 之一")
        }
        val startX = arguments.intOrNull("start_x")
        val startY = arguments.intOrNull("start_y")
        val endX = arguments.intOrNull("end_x")
        val endY = arguments.intOrNull("end_y")
        val coordCount = listOfNotNull(startX, startY, endX, endY).size
        if (coordCount in 1..3) {
            return invalidArgs(callId, "坐标滑动必须同时提供 start_x, start_y, end_x, end_y")
        }
        if (direction == null && coordCount != 4) {
            return invalidArgs(callId, "必须提供 direction 或完整的起止坐标 (start_x, start_y, end_x, end_y)")
        }
        if (listOfNotNull(startX, startY, endX, endY).any { it !in 0..1000 }) {
            return invalidArgs(callId, "滑动坐标必须在 [0, 1000] 范围内")
        }
        val durationMs = arguments.longOrNull("duration_ms") ?: 350L
        val outcome = gateway.swipe(
            direction = direction,
            startX = startX,
            startY = startY,
            endX = endX,
            endY = endY,
            durationMs = durationMs,
        )
        return actionResult(callId, outcome) {
            if (direction != null) put("direction", direction)
            if (startX != null) put("startX", startX)
            if (startY != null) put("startY", startY)
            if (endX != null) put("endX", endX)
            if (endY != null) put("endY", endY)
            put("durationMs", durationMs)
        }
    }

    private companion object {
        val swipeDirections = setOf("up", "down", "left", "right")
    }
}

private class ScrollToTextTool(gateway: DeviceAutomationGateway) : DeviceAgentTool(
    definition = ToolDefinition(
        name = DeviceToolNames.SCROLL_TO_TEXT,
        description = "端侧自动循环滚动列表直到目标文本出现在屏幕中（或到达列表边界），显著减少多轮 LLM 滚动交互。",
        inputSchema = objectSchema(
            properties = buildJsonObject {
                put("text", stringProperty("要在屏幕上查找的目标文本（不区分大小写子串匹配）"))
                put(
                    "direction",
                    stringProperty(
                        description = "滚动方向（默认 up 表示手指上滑以向下浏览列表）",
                        enumValues = listOf("up", "down", "left", "right"),
                    ),
                )
                put(
                    "max_swipes",
                    integerProperty("最大滚动次数，范围 1..8，默认 5", minimum = 1, maximum = 8, default = 5),
                )
            },
            required = listOf("text"),
        ),
        riskHint = ToolRiskHint.MUTATING,
        source = ToolSource.DEVICE,
    ),
    gateway = gateway,
) {
    override suspend fun executeDeviceTool(
        callId: String,
        arguments: JsonObject,
    ): ToolExecutionResult {
        val text = arguments.stringOrNull("text")?.trim()?.takeIf { it.isNotBlank() }
            ?: return invalidArgs(callId, "缺少必填非空参数 text")
        val direction = arguments.stringOrNull("direction")?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
            ?: "up"
        if (direction !in allowedDirections) {
            return invalidArgs(callId, "direction 必须是 up/down/left/right 之一")
        }
        val maxSwipes = arguments.intOrNull("max_swipes") ?: 5
        if (maxSwipes !in 1..8) {
            return invalidArgs(callId, "max_swipes 必须在 1..8 范围内")
        }
        val outcome = gateway.scrollToText(
            text = text,
            direction = direction,
            maxSwipes = maxSwipes,
        )
        val payload = buildJsonObject {
            put("success", outcome.success)
            put("found", outcome.found)
            put("text", text)
            put("direction", direction)
            put("swipesPerformed", outcome.swipesPerformed)
            put("reachedEdge", outcome.reachedEdge)
            put("message", outcome.message)
            outcome.matchedNodeId?.let { put("matchedNodeId", it) }
            outcome.matchedLabel?.let { put("matchedLabel", it) }
            outcome.updatedScreen?.let { screen ->
                put("updatedScreen", buildScreenSummary(screen))
            }
        }
        val metadata = outcome.updatedScreen?.let { screen ->
            mapOf(
                "screenSignature" to screen.screenSignature,
                "foregroundPackage" to (screen.foregroundApp?.packageName ?: ""),
                "isSecureScreen" to screen.isSecureScreen.toString(),
                "found" to outcome.found.toString(),
            )
        } ?: mapOf("found" to outcome.found.toString())
        return successResult(callId, payload, metadata).copy(isError = !outcome.success)
    }

    private companion object {
        val allowedDirections = setOf("up", "down", "left", "right")
    }
}

private class NavigateTool(gateway: DeviceAutomationGateway) : DeviceAgentTool(
    definition = ToolDefinition(
        name = DeviceToolNames.NAVIGATE,
        description = "执行系统导航键：back / home / recents。",
        inputSchema = objectSchema(
            properties = buildJsonObject {
                put(
                    "action",
                    stringProperty(
                        description = "系统导航动作",
                        enumValues = listOf("back", "home", "recents"),
                    ),
                )
            },
            required = listOf("action"),
        ),
        riskHint = ToolRiskHint.MUTATING,
        source = ToolSource.DEVICE,
    ),
    gateway = gateway,
) {
    override suspend fun executeDeviceTool(
        callId: String,
        arguments: JsonObject,
    ): ToolExecutionResult {
        val action = arguments.stringOrNull("action")?.trim()?.lowercase()
            ?: return invalidArgs(callId, "缺少必填参数 action")
        if (action !in navigateActions) {
            return invalidArgs(callId, "action 必须是 back/home/recents 之一")
        }
        val outcome = gateway.navigate(action)
        return actionResult(callId, outcome) {
            put("action", action)
        }
    }

    private companion object {
        val navigateActions = setOf("back", "home", "recents")
    }
}

private class WaitTool(gateway: DeviceAutomationGateway) : DeviceAgentTool(
    definition = ToolDefinition(
        name = DeviceToolNames.WAIT,
        description = "显式等待 seconds 秒（1~10 秒），用于等待页面加载。",
        inputSchema = objectSchema(
            properties = buildJsonObject {
                put("seconds", numberProperty("等待秒数，范围 1..10", minimum = 1, maximum = 10))
            },
            required = listOf("seconds"),
        ),
        riskHint = ToolRiskHint.READ_ONLY,
        source = ToolSource.DEVICE,
    ),
    gateway = gateway,
) {
    override suspend fun executeDeviceTool(
        callId: String,
        arguments: JsonObject,
    ): ToolExecutionResult {
        val seconds = arguments.doubleOrNull("seconds")
            ?: return invalidArgs(callId, "缺少必填数字参数 seconds")
        if (!seconds.isFinite() || seconds !in 1.0..10.0) {
            return invalidArgs(callId, "seconds 必须在 1~10 范围内")
        }
        val outcome = gateway.waitSeconds(seconds)
        return actionResult(callId, outcome) {
            put("seconds", seconds)
        }
    }
}

private class RequestHumanTakeoverTool(gateway: DeviceAutomationGateway) : DeviceAgentTool(
    definition = ToolDefinition(
        name = DeviceToolNames.REQUEST_HUMAN_TAKEOVER,
        description = "主动暂停并请求用户人工接管，需提供清晰的原因说明。",
        inputSchema = objectSchema(
            properties = buildJsonObject {
                put("reason", stringProperty("需要用户人工接管的具体原因"))
            },
            required = listOf("reason"),
        ),
        riskHint = ToolRiskHint.HUMAN_TAKEOVER,
        source = ToolSource.DEVICE,
    ),
    gateway = gateway,
) {
    override suspend fun executeDeviceTool(
        callId: String,
        arguments: JsonObject,
    ): ToolExecutionResult {
        val reason = arguments.stringOrNull("reason")?.trim()?.takeIf { it.isNotBlank() }
            ?: return invalidArgs(callId, "缺少必填参数 reason")
        val payload = buildJsonObject {
            put("status", "human_takeover_requested")
            put("reason", reason)
        }
        return successResult(callId, payload)
    }
}

private fun buildScreenSummary(screen: ScreenState): JsonObject = buildJsonObject {
    put("foregroundApp", foregroundAppLabel(screen.foregroundApp))
    put("foregroundPackage", screen.foregroundApp?.packageName ?: "")
    put("screenWidth", screen.width)
    put("screenHeight", screen.height)
    put("compactTree", screen.compactTreeText)
    put("nodeCount", screen.compactNodes.size)
    put("screenSignature", screen.screenSignature)
    put("isSecureScreen", screen.isSecureScreen)
    put("hasSomImage", screen.hasSomImage)
    put("screenshotPath", screen.screenshotPath ?: "")
    put("coordinateSpace", "[0, 1000]")
    put("treeBoundsSpace", "pixel")
}

private fun objectSchema(
    properties: JsonObject,
    required: List<String> = emptyList(),
): JsonObject = buildJsonObject {
    put("type", "object")
    put("properties", properties)
    if (required.isNotEmpty()) {
        put(
            "required",
            buildJsonArray {
                required.forEach { add(JsonPrimitive(it)) }
            },
        )
    }
}

private fun stringProperty(
    description: String,
    enumValues: List<String>? = null,
): JsonObject = buildJsonObject {
    put("type", "string")
    put("description", description)
    if (enumValues != null) {
        put(
            "enum",
            buildJsonArray {
                enumValues.forEach { add(JsonPrimitive(it)) }
            },
        )
    }
}

private fun integerProperty(
    description: String,
    minimum: Int? = null,
    maximum: Int? = null,
    default: Int? = null,
): JsonObject = buildJsonObject {
    put("type", "integer")
    put("description", description)
    if (minimum != null) put("minimum", minimum)
    if (maximum != null) put("maximum", maximum)
    if (default != null) put("default", default)
}

private fun numberProperty(
    description: String,
    minimum: Int? = null,
    maximum: Int? = null,
): JsonObject = buildJsonObject {
    put("type", "number")
    put("description", description)
    if (minimum != null) put("minimum", minimum)
    if (maximum != null) put("maximum", maximum)
}

private fun booleanProperty(
    description: String,
    default: Boolean,
): JsonObject = buildJsonObject {
    put("type", "boolean")
    put("description", description)
    put("default", default)
}

private fun JsonObject.stringOrNull(name: String): String? =
    (this[name] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.intOrNull(name: String): Int? {
    val raw = stringOrNull(name)?.trim() ?: return null
    raw.toIntOrNull()?.let { return it }
    val doubleVal = raw.toDoubleOrNull() ?: return null
    if (!doubleVal.isFinite() || doubleVal < Int.MIN_VALUE || doubleVal > Int.MAX_VALUE) return null
    val rounded = kotlin.math.round(doubleVal)
    return if (kotlin.math.abs(doubleVal - rounded) < 1e-6) rounded.toInt() else null
}

private fun JsonObject.longOrNull(name: String): Long? {
    val raw = stringOrNull(name)?.trim() ?: return null
    raw.toLongOrNull()?.let { return it }
    val doubleVal = raw.toDoubleOrNull() ?: return null
    if (!doubleVal.isFinite() || doubleVal < Long.MIN_VALUE.toDouble() || doubleVal > Long.MAX_VALUE.toDouble()) {
        return null
    }
    val rounded = kotlin.math.round(doubleVal)
    return if (kotlin.math.abs(doubleVal - rounded) < 1e-6) rounded.toLong() else null
}

private fun JsonObject.doubleOrNull(name: String): Double? =
    stringOrNull(name)?.trim()?.toDoubleOrNull()

private fun JsonObject.booleanOrDefault(name: String, default: Boolean): Boolean =
    stringOrNull(name)?.trim()?.toBooleanStrictOrNull() ?: default
