package com.mobileagent.core.llm

import com.mobileagent.core.model.ConnectionTestResult
import com.mobileagent.core.model.ModelPreset
import com.mobileagent.core.model.ModelPresetCatalog
import com.mobileagent.core.model.ModelProfile
import com.mobileagent.core.model.SomCoordinateMapper

/**
 * Helper utilities bridging [ModelPreset] templates with [LlmGateway] connectivity tests
 * and GUI-specialist vision prompt alignment.
 */
object ModelPresetSupport {

    /**
     * Tests connectivity directly from a preset (or edited draft fields) without requiring
     * the profile to be persisted first.
     */
    suspend fun testPresetConnection(
        gateway: LlmGateway,
        preset: ModelPreset,
        apiKey: String,
        baseUrlOverride: String? = null,
        modelIdOverride: String? = null,
        customHeadersOverride: Map<String, String>? = null,
    ): ConnectionTestResult {
        val draftProfile = preset.toModelProfile(
            profileId = "preset-draft-${preset.id}",
            customBaseUrl = baseUrlOverride,
            customModelId = modelIdOverride,
        )
        val mergedHeaders = customHeadersOverride ?: preset.defaultHeaders
        return gateway.testConnection(
            profile = draftProfile,
            apiKey = apiKey.trim(),
            customHeaders = mergedHeaders,
        )
    }

    /**
     * Builds an optional system-prompt addendum when a GUI-specialist vision model
     * (such as AutoGLM-Phone, Qwen-VL, or UI-TARS) is active, reinforcing the exact
     * normalized [0, 1000] coordinate contract used by [SomCoordinateMapper].
     */
    fun buildGuiVisionPromptAddendum(
        planner: ModelProfile,
        vision: ModelProfile?,
    ): String? {
        val specialistProfiles = listOfNotNull(planner, vision)
            .filter { it.supportsVision && ModelPresetCatalog.isGuiSpecialistModel(it) }
            .distinctBy { it.modelId.lowercase() }
        if (specialistProfiles.isEmpty()) return null

        val modelNames = specialistProfiles.joinToString(", ") { it.modelId }
        return buildString {
            appendLine("7. GUI 专精视觉模型坐标兼容协议（当前启用：$modelNames）：")
            appendLine("   - 无论模型内部预训练坐标系为何，调用 device.click_point / device.long_press / device.swipe 时，所有坐标参数必须严格输出为整数归一化坐标 [${SomCoordinateMapper.NORMALIZED_MIN}, ${SomCoordinateMapper.NORMALIZED_MAX}]（左上角 (0, 0)，右下角 (1000, 1000)），不得输出原始像素值或 [0, 1] 浮点比例。")
            appendLine("   - 当观测消息附带 Set-of-Mark (SoM) 编号角标截图时，优先调用 device.click_node(node_id=...) 精确命中角标编号，仅在目标控件缺少标注框时回退到 [0, 1000] 归一化坐标点。")
            append("   - 所有动作必须通过标准工具调用（Tool Calls）返回，禁止仅在纯文本中输出伪动作标签（如 tap(x, y) / do(action=...)）。")
        }
    }
}
