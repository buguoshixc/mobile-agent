package com.mobileagent.automation.shizuku

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShizukuVirtualDisplayConfigTest {

    @Test
    fun `shell uid requires com_android_shell package context for DisplayManager`() {
        assertTrue(ShizukuAutomationUserService.shouldUseShellPackageContext(2000))
        assertFalse(ShizukuAutomationUserService.shouldUseShellPackageContext(10260))
        assertFalse(ShizukuAutomationUserService.shouldUseShellPackageContext(0))
        assertEquals("com.android.shell", ShizukuAutomationUserService.SHELL_PACKAGE_NAME)
    }

    @Test
    fun `primary virtual display flags include destroy-on-removal touch and trusted with graceful fallbacks`() {
        val candidates = ShizukuAutomationUserService.buildVirtualDisplayFlagCandidates()
        assertTrue("Expected multiple fallback flag candidates", candidates.size >= 4)

        val primary = candidates.first()
        val requiredPrimaryFlags =
            ShizukuAutomationUserService.VIRTUAL_DISPLAY_FLAG_PUBLIC_VALUE or
                ShizukuAutomationUserService.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY_VALUE or
                ShizukuAutomationUserService.VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH or
                ShizukuAutomationUserService.VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL or
                ShizukuAutomationUserService.VIRTUAL_DISPLAY_FLAG_TRUSTED
        assertEquals(requiredPrimaryFlags, primary)

        val lastFallback = candidates.last()
        val minimalFlags =
            ShizukuAutomationUserService.VIRTUAL_DISPLAY_FLAG_PUBLIC_VALUE or
                ShizukuAutomationUserService.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY_VALUE
        assertEquals(minimalFlags, lastFallback)
    }
}
