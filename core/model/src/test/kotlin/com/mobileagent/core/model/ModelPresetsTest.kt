package com.mobileagent.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelPresetsTest {

    @Test
    fun `catalog contains all required providers and gui specialists with unique ids`() {
        val presets = ModelPresetCatalog.all()
        val ids = presets.map { it.id }

        assertEquals(ids.size, ids.toSet().size)
        val requiredIds = listOf(
            "openai",
            "gemini-native",
            "anthropic-native",
            "openrouter",
            "deepseek",
            "siliconflow",
            "zhipu-glm",
            "zhipu-autoglm-phone",
            "qwen-vl-dashscope",
            "ui-tars",
        )
        requiredIds.forEach { id ->
            assertNotNull("Missing required preset: $id", ModelPresetCatalog.findById(id))
        }
    }

    @Test
    fun `native provider presets use matching native ProviderType and valid urls`() {
        val gemini = requireNotNull(ModelPresetCatalog.findById("gemini-native"))
        assertEquals(ProviderType.GEMINI_NATIVE, gemini.providerType)
        assertTrue(gemini.baseUrl.startsWith("https://"))
        assertTrue(gemini.supportsVision)

        val claude = requireNotNull(ModelPresetCatalog.findById("anthropic-native"))
        assertEquals(ProviderType.ANTHROPIC_NATIVE, claude.providerType)
        assertTrue(claude.baseUrl.startsWith("https://"))
        assertTrue(claude.supportsVision)

        ModelPresetCatalog.all().forEach { preset ->
            assertTrue("Base URL must be https for ${preset.id}", preset.baseUrl.startsWith("https://"))
            assertTrue("Recommended modelId blank for ${preset.id}", preset.recommendedModelId.isNotBlank())
            assertTrue("Context tokens must be positive for ${preset.id}", preset.maxContextTokens >= 1024)
            assertTrue("Recommended modelId must be first suggestion", preset.allModelIdSuggestions.first() == preset.recommendedModelId)
        }
    }

    @Test
    fun `deepseek preset defaults to planner only and never enables default vision`() {
        val deepseek = requireNotNull(ModelPresetCatalog.findById("deepseek"))
        assertFalse(deepseek.supportsVision)
        assertEquals(RecommendedModelRole.PLANNER_ONLY, deepseek.recommendedRole)

        val profile = deepseek.toModelProfile(
            profileId = "p-deepseek",
            setAsDefaultVision = true,
            nowMs = 1_000L,
        )
        assertTrue(profile.isDefaultPlanner)
        assertFalse(profile.supportsVision)
        assertFalse(profile.isDefaultVision)
    }

    @Test
    fun `gui specialist presets align with normalized 0 to 1000 coordinate contract`() {
        val guiPresets = ModelPresetCatalog.byCategory(ModelPresetCategory.GUI_VISION_SPECIALIST)
        assertEquals(3, guiPresets.size)

        guiPresets.forEach { preset ->
            assertTrue(preset.isGuiSpecialist)
            assertTrue(preset.supportsVision)
            assertEquals(RecommendedModelRole.VISION_SPECIALIST, preset.recommendedRole)
            assertNotNull(preset.coordinateSpec)
            val note = requireNotNull(preset.guiCompatibilityNote)
            assertTrue(
                "GUI compatibility note for ${preset.id} must mention [0, 1000]",
                note.contains("[0, 1000]"),
            )

            val profile = preset.toModelProfile(profileId = "p-${preset.id}", nowMs = 2_000L)
            assertFalse(profile.isDefaultPlanner)
            assertTrue(profile.isDefaultVision)
            assertTrue(ModelPresetCatalog.isGuiSpecialistModel(profile))
        }
    }

    @Test
    fun `toModelProfile applies overrides cleanly and findMatchingPreset matches`() {
        val uiTars = requireNotNull(ModelPresetCatalog.findById("ui-tars"))
        val customProfile = uiTars.toModelProfile(
            profileId = "custom-uitars",
            customName = "My Local UI-TARS",
            customBaseUrl = "http://192.168.1.50:8000/v1",
            customModelId = "ByteDance-Seed/UI-TARS-1.5-7B",
            setAsDefaultPlanner = false,
            setAsDefaultVision = true,
            nowMs = 3_000L,
        )

        assertEquals("My Local UI-TARS", customProfile.name)
        assertEquals("http://192.168.1.50:8000/v1", customProfile.baseUrl)
        assertEquals("ByteDance-Seed/UI-TARS-1.5-7B", customProfile.modelId)
        assertTrue(ModelPresetCatalog.isGuiSpecialistModel(customProfile))
        assertEquals("ui-tars", ModelPresetCatalog.findMatchingPreset(customProfile)?.id)

        val plainOpenAi = requireNotNull(ModelPresetCatalog.findById("openai")).toModelProfile("p-openai")
        assertFalse(ModelPresetCatalog.isGuiSpecialistModel(plainOpenAi))
        assertNull(ModelPresetCatalog.findById("non-existent"))
    }
}
