package com.mobileagent.core.llm

import com.mobileagent.core.model.ConnectionTestResult
import com.mobileagent.core.model.LlmRequest
import com.mobileagent.core.model.LlmResponse
import com.mobileagent.core.model.LlmStreamEvent
import com.mobileagent.core.model.ModelPresetCatalog
import com.mobileagent.core.model.ModelProfile
import com.mobileagent.core.model.ModelRoutingConfig
import com.mobileagent.core.model.ProviderType
import com.mobileagent.core.model.ResolvedModelConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelPresetSupportTest {

    @Test
    fun `testPresetConnection forwards draft profile, trimmed key, and preset default headers`() = runTest {
        var capturedProfile: ModelProfile? = null
        var capturedKey: String? = null
        var capturedHeaders: Map<String, String>? = null

        val fakeGateway = object : LlmGateway {
            override fun resolveTargetModel(
                routing: ModelRoutingConfig,
                request: LlmRequest,
            ): ResolvedModelConfig = routing.planner

            override suspend fun complete(
                routing: ModelRoutingConfig,
                request: LlmRequest,
            ): LlmResponse = LlmResponse(text = "ok")

            override fun stream(
                routing: ModelRoutingConfig,
                request: LlmRequest,
            ): Flow<LlmStreamEvent> = emptyFlow()

            override suspend fun testConnection(
                profile: ModelProfile,
                apiKey: String,
                customHeaders: Map<String, String>,
            ): ConnectionTestResult {
                capturedProfile = profile
                capturedKey = apiKey
                capturedHeaders = customHeaders
                return ConnectionTestResult(
                    success = true,
                    latencyMs = 42L,
                    message = "连接成功",
                    modelId = profile.modelId,
                )
            }
        }

        val openRouter = requireNotNull(ModelPresetCatalog.findById("openrouter"))
        val result = ModelPresetSupport.testPresetConnection(
            gateway = fakeGateway,
            preset = openRouter,
            apiKey = "  sk-or-v1-secret  ",
            modelIdOverride = "google/gemini-2.5-flash",
        )

        assertTrue(result.success)
        assertEquals(ProviderType.OPENAI_COMPATIBLE, capturedProfile?.providerType)
        assertEquals("https://openrouter.ai/api/v1", capturedProfile?.baseUrl)
        assertEquals("google/gemini-2.5-flash", capturedProfile?.modelId)
        assertEquals("sk-or-v1-secret", capturedKey)
        assertEquals(mapOf("X-Title" to "Mobile Agent"), capturedHeaders)
    }

    @Test
    fun `buildGuiVisionPromptAddendum returns null for general models and guidance for gui specialists`() {
        val openai = requireNotNull(ModelPresetCatalog.findById("openai")).toModelProfile("p-openai")
        val deepseek = requireNotNull(ModelPresetCatalog.findById("deepseek")).toModelProfile("p-deepseek")
        val autoGlm = requireNotNull(ModelPresetCatalog.findById("zhipu-autoglm-phone")).toModelProfile("p-autoglm")
        val uiTars = requireNotNull(ModelPresetCatalog.findById("ui-tars")).toModelProfile("p-uitars")

        assertNull(ModelPresetSupport.buildGuiVisionPromptAddendum(planner = openai, vision = null))
        assertNull(ModelPresetSupport.buildGuiVisionPromptAddendum(planner = deepseek, vision = openai))

        val autoGlmAddendum = ModelPresetSupport.buildGuiVisionPromptAddendum(
            planner = deepseek,
            vision = autoGlm,
        )
        assertNotNull(autoGlmAddendum)
        assertTrue(autoGlmAddendum!!.contains("autoglm-phone"))
        assertTrue(autoGlmAddendum.contains("[0, 1000]"))
        assertTrue(autoGlmAddendum.contains("device.click_node"))

        val uiTarsAddendum = ModelPresetSupport.buildGuiVisionPromptAddendum(
            planner = uiTars,
            vision = null,
        )
        assertNotNull(uiTarsAddendum)
        assertTrue(uiTarsAddendum!!.contains("doubao-1-5-ui-tars-250428"))
        assertTrue(uiTarsAddendum.contains("[0, 1000]"))
    }
}
