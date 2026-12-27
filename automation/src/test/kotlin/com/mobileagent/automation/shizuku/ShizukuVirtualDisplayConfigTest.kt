package com.mobileagent.automation.shizuku

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    @Test
    fun `clampVirtualDisplaySpec enforces consistent bounds`() {
        assertEquals(Triple(720, 1600, 320), ShizukuAutomationUserService.clampVirtualDisplaySpec(720, 1600, 320))
        assertEquals(Triple(360, 640, 120), ShizukuAutomationUserService.clampVirtualDisplaySpec(100, 200, 50))
        assertEquals(Triple(2160, 3840, 640), ShizukuAutomationUserService.clampVirtualDisplaySpec(5000, 9000, 999))
    }

    @Test
    fun `isValidPackageName rejects flag injection and malformed package names`() {
        assertTrue(ShizukuAutomationUserService.isValidPackageName("com.example.shop"))
        assertTrue(ShizukuAutomationUserService.isValidPackageName("com.sankuai.meituan_v2"))
        assertFalse(ShizukuAutomationUserService.isValidPackageName(""))
        assertFalse(ShizukuAutomationUserService.isValidPackageName("--user"))
        assertFalse(ShizukuAutomationUserService.isValidPackageName("-a"))
        assertFalse(ShizukuAutomationUserService.isValidPackageName("com.example;rm -rf /"))
        assertFalse(ShizukuAutomationUserService.isValidPackageName("singleword"))
        assertFalse(ShizukuAutomationUserService.isValidPackageName("com.example..bad"))
    }

    @Test
    fun `parseForegroundFromWindowDumpForDisplay distinguishes display 1 from display 10 and 11`() {
        val dump = """
            WINDOW MANAGER DISPLAY CONTENTS (dumpsys window displays)
              Display: mDisplayId=0 (organized=true)
                mCurrentFocus=null
                mFocusedApp=ActivityRecord{111 u0 com.main.home/.Launcher t1}
              Display: mDisplayId=10 (organized=true)
                mCurrentFocus=Window{222 u0 com.display.ten/com.display.ten.TenActivity}
              Display: mDisplayId=11 (organized=true)
                mCurrentFocus=Window{333 u0 com.display.eleven/com.display.eleven.ElevenActivity}
              Display: mDisplayId=1 (organized=true)
                mCurrentFocus=Window{444 u0 com.display.one/com.display.one.OneActivity}
        """.trimIndent()

        assertEquals(
            "com.main.home/.Launcher",
            ShizukuAutomationUserService.parseForegroundFromWindowDump(dump),
        )
        assertEquals(
            "com.display.one/com.display.one.OneActivity",
            ShizukuAutomationUserService.parseForegroundFromWindowDumpForDisplay(dump, 1),
        )
        assertEquals(
            "com.display.ten/com.display.ten.TenActivity",
            ShizukuAutomationUserService.parseForegroundFromWindowDumpForDisplay(dump, 10),
        )
        assertEquals(
            "com.display.eleven/com.display.eleven.ElevenActivity",
            ShizukuAutomationUserService.parseForegroundFromWindowDumpForDisplay(dump, 11),
        )
        assertNull(ShizukuAutomationUserService.parseForegroundFromWindowDumpForDisplay(dump, 2))
    }

    @Test
    fun `parseForegroundFromActivityDumpForDisplay distinguishes display 1 from display 10`() {
        val dump = """
            Display #0 (activities from top to bottom):
              mResumedActivity: ActivityRecord{aaa u0 com.main.app/.MainActivity t1}
            Display #10 (activities from top to bottom):
              mResumedActivity: ActivityRecord{bbb u0 com.ten.app/.TenActivity t2}
            Display #1 (activities from top to bottom):
              mResumedActivity: ActivityRecord{ccc u0 com.one.app/.OneActivity t3}
        """.trimIndent()

        assertEquals(
            "com.main.app/.MainActivity",
            ShizukuAutomationUserService.parseForegroundFromActivityDump(dump),
        )
        assertEquals(
            "com.one.app/.OneActivity",
            ShizukuAutomationUserService.parseForegroundFromActivityDumpForDisplay(dump, 1),
        )
        assertEquals(
            "com.ten.app/.TenActivity",
            ShizukuAutomationUserService.parseForegroundFromActivityDumpForDisplay(dump, 10),
        )
        assertNull(ShizukuAutomationUserService.parseForegroundFromActivityDumpForDisplay(dump, 99))
    }

    @Test
    fun `parseHasSecureWindowForDisplay detects FLAG_SECURE only on matching display`() {
        val dump = """
            Display: mDisplayId=0 (organized=true)
              mCurrentFocus=Window{100 u0 com.bank.app/com.bank.app.PayActivity}
              Window #0 Window{100 u0 com.bank.app/com.bank.app.PayActivity}:
                mAttrs={(0,0)(fillxfill) fl=0x81812100}
            Display: mDisplayId=9 (organized=true)
              mCurrentFocus=Window{200 u0 com.shop.app/com.shop.app.HomeActivity}
              Window #0 Window{200 u0 com.shop.app/com.shop.app.HomeActivity}:
                mAttrs={(0,0)(fillxfill) fl=0x81810100}
            Display: mDisplayId=19 (organized=true)
              mCurrentFocus=Window{300 u0 com.wallet.app/com.wallet.app.PinActivity}
              Window #0 Window{300 u0 com.wallet.app/com.wallet.app.PinActivity}:
                mAttrs={(0,0)(fillxfill) flags=[FLAG_SECURE]}
        """.trimIndent()

        assertTrue(ShizukuAutomationUserService.parseHasSecureWindowForDisplay(dump, 0))
        assertFalse(ShizukuAutomationUserService.parseHasSecureWindowForDisplay(dump, 9))
        assertTrue(ShizukuAutomationUserService.parseHasSecureWindowForDisplay(dump, 19))
    }
}
