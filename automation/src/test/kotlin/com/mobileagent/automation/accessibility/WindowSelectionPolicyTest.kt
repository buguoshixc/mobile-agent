package com.mobileagent.automation.accessibility

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WindowSelectionPolicyTest {

    private val ownPkg = "com.mobileagent.app"

    @Test
    fun `ignores passive systemui bar and selects own application window when own app is in foreground`() {
        val selected = WindowSelectionPolicy.selectForegroundPackage(
            candidates = listOf(
                AccessibilityWindowCandidate(
                    packageName = "com.android.systemui",
                    isApplicationWindow = false,
                    isActive = false,
                    isFocused = false,
                    isInteractive = false,
                ),
                AccessibilityWindowCandidate(
                    packageName = ownPkg,
                    isApplicationWindow = true,
                    isActive = true,
                    isFocused = true,
                    isInteractive = true,
                ),
            ),
            ownPackage = ownPkg,
        )
        assertEquals(ownPkg, selected)
    }

    @Test
    fun `prefers third party app over own overlay and system bars`() {
        val selected = WindowSelectionPolicy.selectForegroundPackage(
            candidates = listOf(
                AccessibilityWindowCandidate(
                    packageName = ownPkg,
                    isApplicationWindow = false,
                    isActive = true,
                    isFocused = true,
                    isInteractive = true,
                ),
                AccessibilityWindowCandidate(
                    packageName = "com.android.systemui",
                    isApplicationWindow = false,
                    isActive = false,
                    isFocused = false,
                    isInteractive = false,
                ),
                AccessibilityWindowCandidate(
                    packageName = "com.android.settings",
                    isApplicationWindow = true,
                    isActive = true,
                    isFocused = true,
                    isInteractive = true,
                ),
            ),
            ownPackage = ownPkg,
        )
        assertEquals("com.android.settings", selected)
    }

    @Test
    fun `selects active interactive permission dialog over background app`() {
        val selected = WindowSelectionPolicy.selectForegroundPackage(
            candidates = listOf(
                AccessibilityWindowCandidate(
                    packageName = "com.android.settings",
                    isApplicationWindow = true,
                    isActive = false,
                    isFocused = false,
                    isInteractive = true,
                ),
                AccessibilityWindowCandidate(
                    packageName = "com.android.permissioncontroller",
                    isApplicationWindow = false,
                    isActive = true,
                    isFocused = true,
                    isInteractive = true,
                ),
            ),
            ownPackage = ownPkg,
        )
        assertEquals("com.android.permissioncontroller", selected)
    }

    @Test
    fun `returns null when only passive systemui and own overlay exist`() {
        val selected = WindowSelectionPolicy.selectForegroundPackage(
            candidates = listOf(
                AccessibilityWindowCandidate(
                    packageName = "com.android.systemui",
                    isApplicationWindow = false,
                    isActive = false,
                    isFocused = false,
                    isInteractive = false,
                ),
                AccessibilityWindowCandidate(
                    packageName = ownPkg,
                    isApplicationWindow = false,
                    isActive = true,
                    isFocused = false,
                    isInteractive = true,
                ),
            ),
            ownPackage = ownPkg,
        )
        assertNull(selected)
    }
}
