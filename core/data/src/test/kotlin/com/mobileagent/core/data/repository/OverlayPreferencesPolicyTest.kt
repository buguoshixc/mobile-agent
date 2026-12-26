package com.mobileagent.core.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayPreferencesPolicyTest {

    @Test
    fun normalizeBackendNameDefaultsToAccessibilityAndAcceptsShizuku() {
        assertEquals(
            OverlayPreferencesRepository.BACKEND_SHIZUKU,
            OverlayPreferencesRepository.normalizeBackendName("SHIZUKU"),
        )
        assertEquals(
            OverlayPreferencesRepository.BACKEND_SHIZUKU,
            OverlayPreferencesRepository.normalizeBackendName("  shizuku  "),
        )
        assertEquals(
            OverlayPreferencesRepository.BACKEND_ACCESSIBILITY,
            OverlayPreferencesRepository.normalizeBackendName("ACCESSIBILITY"),
        )
        assertEquals(
            OverlayPreferencesRepository.BACKEND_ACCESSIBILITY,
            OverlayPreferencesRepository.normalizeBackendName(null),
        )
        assertEquals(
            OverlayPreferencesRepository.BACKEND_ACCESSIBILITY,
            OverlayPreferencesRepository.normalizeBackendName("unknown"),
        )
    }

    @Test
    fun clampMaxAgentStepsEnforcesValidBoundsAndMatchesPresets() {
        assertEquals(
            OverlayPreferencesRepository.MIN_MAX_AGENT_STEPS,
            OverlayPreferencesRepository.clampMaxAgentSteps(1),
        )
        assertEquals(
            OverlayPreferencesRepository.DEFAULT_MAX_AGENT_STEPS,
            OverlayPreferencesRepository.clampMaxAgentSteps(25),
        )
        assertEquals(
            OverlayPreferencesRepository.MAX_MAX_AGENT_STEPS,
            OverlayPreferencesRepository.clampMaxAgentSteps(500),
        )
        assertTrue(
            OverlayPreferencesRepository.DEFAULT_MAX_AGENT_STEPS in OverlayPreferencesRepository.STEP_BUDGET_PRESETS,
        )
        assertTrue(
            OverlayPreferencesRepository.STEP_BUDGET_PRESETS.all {
                it in OverlayPreferencesRepository.MIN_MAX_AGENT_STEPS..OverlayPreferencesRepository.MAX_MAX_AGENT_STEPS
            },
        )
    }
}
