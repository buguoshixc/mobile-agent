package com.mobileagent.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class ModelPresetCategory {
    GENERAL_PROVIDER,
    GUI_VISION_SPECIALIST;

    fun displayName(): String = when (this) {
        GENERAL_PROVIDER -> "常用模型供应商"
        GUI_VISION_SPECIALIST -> "GUI / 视觉专精模型"
    }
}

@Serializable
enum class RecommendedModelRole {
    PLANNER_AND_VISION,
    PLANNER_ONLY,
    VISION_SPECIALIST;

    fun displayName(): String = when (this) {
        PLANNER_AND_VISION -> "推荐：Planner + Vision"
        PLANNER_ONLY -> "推荐：仅 Planner（纯文本规划）"
        VISION_SPECIALIST -> "推荐：独立 Vision（GUI 视觉定位）"
    }

    val defaultPlanner: Boolean
        get() = this == PLANNER_AND_VISION || this == PLANNER_ONLY

    val defaultVision: Boolean
        get() = this == VISION_SPECIALIST
}

@Serializable
enum class GuiCoordinateSpec {
    NORMALIZED_0_1000,
    SOM_AND_NORMALIZED_0_1000;

    fun displayLabel(): String = when (this) {
        NORMALIZED_0_1000 -> "归一化 [0, 1000]"
        SOM_AND_NORMALIZED_0_1000 -> "SoM 角标 + 归一化 [0, 1000]"
    }
}

@Serializable
data class ModelPreset(
    val id: String,
    val displayName: String,
    val vendor: String,
    val category: ModelPresetCategory,
    val providerType: ProviderType,
    val baseUrl: String,
    val recommendedModelId: String,
    val alternativeModelIds: List<String> = emptyList(),
    val supportsVision: Boolean,
    val maxContextTokens: Int,
    val recommendedRole: RecommendedModelRole,
    val apiKeyHint: String,
    val summary: String,
    val guiCompatibilityNote: String? = null,
    val coordinateSpec: GuiCoordinateSpec? = null,
    val defaultHeaders: Map<String, String> = emptyMap(),
) {
    val isGuiSpecialist: Boolean
        get() = category == ModelPresetCategory.GUI_VISION_SPECIALIST

    val allModelIdSuggestions: List<String>
        get() = (listOf(recommendedModelId) + alternativeModelIds).distinct()

    fun toModelProfile(
        profileId: String,
        customName: String? = null,
        customBaseUrl: String? = null,
        customModelId: String? = null,
        setAsDefaultPlanner: Boolean = recommendedRole.defaultPlanner,
        setAsDefaultVision: Boolean = recommendedRole.defaultVision && supportsVision,
        nowMs: Long = System.currentTimeMillis(),
    ): ModelProfile = ModelProfile(
        id = profileId,
        name = customName?.trim()?.takeIf { it.isNotEmpty() } ?: displayName,
        providerType = providerType,
        baseUrl = customBaseUrl?.trim()?.takeIf { it.isNotEmpty() } ?: baseUrl,
        modelId = customModelId?.trim()?.takeIf { it.isNotEmpty() } ?: recommendedModelId,
        supportsVision = supportsVision,
        maxContextTokens = maxContextTokens.coerceAtLeast(1024),
        isDefaultPlanner = setAsDefaultPlanner,
        isDefaultVision = setAsDefaultVision && supportsVision,
        createdAt = nowMs,
        updatedAt = nowMs,
    )
}

/**
 * Curated built-in presets for mainstream LLM providers and GUI/Vision specialist models.
 * All presets remain BYOK (Bring Your Own Key) and preserve the unified [0, 1000] normalized
 * coordinate space defined in [SomCoordinateMapper].
 */
object ModelPresetCatalog {

    const val GUI_COORDINATE_COMPATIBILITY_SUMMARY: String =
        "所有内置 GUI 操屏原语（device.click_point / long_press / swipe）均采用归一化 [0, 1000] 整数坐标" +
            "（左上角 (0, 0)，右下角 (1000, 1000)），与 AutoGLM-Phone、Qwen-VL、UI-TARS 等视觉模型的主流坐标系保持一致。" +
            "当界面携带 Set-of-Mark (SoM) 编号角标时，Agent 会优先按 node_id 执行 device.click_node，仅在无标注节点时回退至归一化坐标。" +
            "推荐将强工具调用模型设为 Planner（处理 MCP 与 ReAct 决策），将 GUI 专精模型设为独立 Vision 模型。"

    val PRESETS: List<ModelPreset> = listOf(
        ModelPreset(
            id = "openai",
            displayName = "OpenAI",
            vendor = "OpenAI",
            category = ModelPresetCategory.GENERAL_PROVIDER,
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://api.openai.com/v1",
            recommendedModelId = "gpt-4o",
            alternativeModelIds = listOf("gpt-4.1", "gpt-4o-mini"),
            supportsVision = true,
            maxContextTokens = 128_000,
            recommendedRole = RecommendedModelRole.PLANNER_AND_VISION,
            apiKeyHint = "sk-...",
            summary = "通用多模态旗舰，单模型即可兼顾 MCP 工具调用、ReAct 规划与 SoM 看图。",
        ),
        ModelPreset(
            id = "gemini-native",
            displayName = "Google Gemini (Native)",
            vendor = "Google",
            category = ModelPresetCategory.GENERAL_PROVIDER,
            providerType = ProviderType.GEMINI_NATIVE,
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            recommendedModelId = "gemini-2.5-flash",
            alternativeModelIds = listOf("gemini-2.5-pro", "gemini-2.0-flash"),
            supportsVision = true,
            maxContextTokens = 1_000_000,
            recommendedRole = RecommendedModelRole.PLANNER_AND_VISION,
            apiKeyHint = "AIza...",
            summary = "原生 Gemini 协议，超长上下文与多模态速度快，并可直接复用为 Gemini 语音转写引擎。",
        ),
        ModelPreset(
            id = "anthropic-native",
            displayName = "Anthropic Claude (Native)",
            vendor = "Anthropic",
            category = ModelPresetCategory.GENERAL_PROVIDER,
            providerType = ProviderType.ANTHROPIC_NATIVE,
            baseUrl = "https://api.anthropic.com",
            recommendedModelId = "claude-sonnet-4-20250514",
            alternativeModelIds = listOf("claude-3-7-sonnet-20250219", "claude-3-5-haiku-20241022"),
            supportsVision = true,
            maxContextTokens = 200_000,
            recommendedRole = RecommendedModelRole.PLANNER_AND_VISION,
            apiKeyHint = "sk-ant-...",
            summary = "原生 Messages API，复杂多步规划、安全边界遵循与函数调用表现稳健。",
        ),
        ModelPreset(
            id = "openrouter",
            displayName = "OpenRouter",
            vendor = "OpenRouter",
            category = ModelPresetCategory.GENERAL_PROVIDER,
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://openrouter.ai/api/v1",
            recommendedModelId = "anthropic/claude-sonnet-4",
            alternativeModelIds = listOf(
                "google/gemini-2.5-flash",
                "openai/gpt-4o",
                "qwen/qwen2.5-vl-72b-instruct",
            ),
            supportsVision = true,
            maxContextTokens = 200_000,
            recommendedRole = RecommendedModelRole.PLANNER_AND_VISION,
            apiKeyHint = "sk-or-v1-...",
            summary = "单一 Key 聚合多家主流大模型与多模态模型，适合快速切换与横向对比。",
            defaultHeaders = mapOf("X-Title" to "Mobile Agent"),
        ),
        ModelPreset(
            id = "deepseek",
            displayName = "DeepSeek",
            vendor = "DeepSeek",
            category = ModelPresetCategory.GENERAL_PROVIDER,
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://api.deepseek.com/v1",
            recommendedModelId = "deepseek-chat",
            alternativeModelIds = listOf("deepseek-reasoner"),
            supportsVision = false,
            maxContextTokens = 64_000,
            recommendedRole = RecommendedModelRole.PLANNER_ONLY,
            apiKeyHint = "sk-...",
            summary = "高性价比纯文本规划与工具调用模型，推荐作为 Planner 搭配下方视觉模型处理 SoM 截图。",
        ),
        ModelPreset(
            id = "siliconflow",
            displayName = "SiliconFlow（硅基流动）",
            vendor = "SiliconFlow",
            category = ModelPresetCategory.GENERAL_PROVIDER,
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://api.siliconflow.cn/v1",
            recommendedModelId = "Qwen/Qwen2.5-VL-72B-Instruct",
            alternativeModelIds = listOf(
                "deepseek-ai/DeepSeek-V3",
                "Qwen/Qwen2.5-VL-32B-Instruct",
                "THUDM/GLM-4.1V-9B-Thinking",
            ),
            supportsVision = true,
            maxContextTokens = 128_000,
            recommendedRole = RecommendedModelRole.PLANNER_AND_VISION,
            apiKeyHint = "sk-...",
            summary = "国内直连 OpenAI 兼容推理平台，提供 Qwen-VL、DeepSeek、GLM 等多模态与文本模型。",
        ),
        ModelPreset(
            id = "zhipu-glm",
            displayName = "智谱 GLM",
            vendor = "Zhipu AI",
            category = ModelPresetCategory.GENERAL_PROVIDER,
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://open.bigmodel.cn/api/paas/v4",
            recommendedModelId = "glm-4.5v",
            alternativeModelIds = listOf("glm-4v-plus-0111", "glm-4.5"),
            supportsVision = true,
            maxContextTokens = 128_000,
            recommendedRole = RecommendedModelRole.PLANNER_AND_VISION,
            apiKeyHint = "智谱开放平台 API Key",
            summary = "智谱开放平台通用多模态大模型，国内直连稳定，支持中文语义理解与视觉问答。",
        ),
        ModelPreset(
            id = "zhipu-autoglm-phone",
            displayName = "智谱 AutoGLM-Phone",
            vendor = "Zhipu AI",
            category = ModelPresetCategory.GUI_VISION_SPECIALIST,
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://open.bigmodel.cn/api/paas/v4",
            recommendedModelId = "autoglm-phone",
            alternativeModelIds = listOf("autoglm-phone-9b", "glm-4.5v"),
            supportsVision = true,
            maxContextTokens = 64_000,
            recommendedRole = RecommendedModelRole.VISION_SPECIALIST,
            apiKeyHint = "智谱开放平台 API Key（或自托管 vLLM Key）",
            summary = "面向中文移动 App 操屏优化的 GUI 专精模型，擅长识别复杂国产应用界面控件。",
            coordinateSpec = GuiCoordinateSpec.SOM_AND_NORMALIZED_0_1000,
            guiCompatibilityNote = "坐标规范：与系统归一化 [0, 1000] 坐标空间一致（左上 (0,0)、右下 (1000,1000)）。" +
                "使用智谱云端接口或自托管 AutoGLM-Phone-9B（替换 Base URL 为本地 vLLM 地址）时，" +
                "建议将其设为「独立视觉模型 (Vision)」，搭配具备完整 Function Calling 能力的 Planner 共同完成 MCP + 操屏混合任务。",
        ),
        ModelPreset(
            id = "qwen-vl-dashscope",
            displayName = "通义千问 Qwen-VL（DashScope）",
            vendor = "Alibaba Cloud",
            category = ModelPresetCategory.GUI_VISION_SPECIALIST,
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
            recommendedModelId = "qwen-vl-max-latest",
            alternativeModelIds = listOf("qwen2.5-vl-72b-instruct", "qwen2.5-vl-7b-instruct", "qwen3-vl-plus"),
            supportsVision = true,
            maxContextTokens = 128_000,
            recommendedRole = RecommendedModelRole.VISION_SPECIALIST,
            apiKeyHint = "sk-... (百炼 DashScope API Key)",
            summary = "阿里云百炼 OpenAI 兼容模式，Qwen-VL 系列对移动端文字、图标与控件定位精度出色。",
            coordinateSpec = GuiCoordinateSpec.SOM_AND_NORMALIZED_0_1000,
            guiCompatibilityNote = "坐标规范：Qwen-VL 视觉定位结果已对齐系统归一化 [0, 1000] 坐标系（由 SomCoordinateMapper 统一映射至真实屏幕像素）。" +
                "收到 SoM 标注截图时将优先通过 node_id 点击，复杂 WebView/Flutter 无节点区域自动使用 [0, 1000] 坐标点击；也可直接兼任单模型 Planner。",
        ),
        ModelPreset(
            id = "ui-tars",
            displayName = "UI-TARS（OpenAI-Compatible）",
            vendor = "ByteDance / Self-Hosted",
            category = ModelPresetCategory.GUI_VISION_SPECIALIST,
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://ark.cn-beijing.volces.com/api/v3",
            recommendedModelId = "doubao-1-5-ui-tars-250428",
            alternativeModelIds = listOf("ByteDance-Seed/UI-TARS-1.5-7B", "UI-TARS-72B-DPO"),
            supportsVision = true,
            maxContextTokens = 32_768,
            recommendedRole = RecommendedModelRole.VISION_SPECIALIST,
            apiKeyHint = "火山方舟 Ark API Key 或自托管 OpenAI 兼容 Key",
            summary = "开源/商用 GUI Grounding 专精视觉模型，支持火山方舟 Ark 或自建 vLLM / SGLang 端点。",
            coordinateSpec = GuiCoordinateSpec.NORMALIZED_0_1000,
            guiCompatibilityNote = "坐标规范：UI-TARS 相对坐标已对齐 Mobile Agent 统一归一化 [0, 1000] 坐标系（(0,0) 为左上角，(1000,1000) 为右下角）。" +
                "若使用自托管 vLLM / OpenRouter 端点，请将 Base URL 替换为对应 `/v1` 地址并填入部署的 Model ID。" +
                "强烈推荐在双模型路由中将其设为独立 Vision 模型，由强函数调用 Planner 负责 MCP 与全局规划。",
        ),
    )

    fun all(): List<ModelPreset> = PRESETS

    fun byCategory(category: ModelPresetCategory): List<ModelPreset> =
        PRESETS.filter { it.category == category }

    fun findById(id: String): ModelPreset? =
        PRESETS.firstOrNull { it.id == id }

    /**
     * Best-effort detection of whether a configured [ModelProfile] is a GUI-specialist vision model
     * (based on modelId or profile name keywords), so the UI and prompt layer can surface aligned
     * [0, 1000] coordinate guidance consistently.
     */
    fun isGuiSpecialistModel(profile: ModelProfile): Boolean {
        val haystack = "${profile.modelId} ${profile.name}".lowercase()
        return GUI_SPECIALIST_KEYWORDS.any { keyword -> haystack.contains(keyword) }
    }

    fun findMatchingPreset(profile: ModelProfile): ModelPreset? {
        val normalizedModel = profile.modelId.trim().lowercase()
        val normalizedBaseUrl = profile.baseUrl.trim().trimEnd('/').lowercase()
        return PRESETS.firstOrNull { preset ->
            preset.providerType == profile.providerType &&
                preset.allModelIdSuggestions.any { it.equals(normalizedModel, ignoreCase = true) }
        } ?: PRESETS.firstOrNull { preset ->
            preset.providerType == profile.providerType &&
                preset.baseUrl.trimEnd('/').equals(normalizedBaseUrl, ignoreCase = true)
        }
    }

    private val GUI_SPECIALIST_KEYWORDS = listOf(
        "autoglm",
        "ui-tars",
        "uitars",
        "qwen-vl",
        "qwen2-vl",
        "qwen2.5-vl",
        "qwen3-vl",
        "os-atlas",
        "showui",
        "uground",
    )
}
