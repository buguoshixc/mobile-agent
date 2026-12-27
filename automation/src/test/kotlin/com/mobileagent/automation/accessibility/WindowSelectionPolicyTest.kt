package com.mobileagent.automation.accessibility

import com.mobileagent.core.model.UiBounds
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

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

    @Test
    fun `prefers active own application window over inactive background third party window`() {
        val selected = WindowSelectionPolicy.selectForegroundPackage(
            candidates = listOf(
                AccessibilityWindowCandidate(
                    packageName = "com.miui.home",
                    isApplicationWindow = true,
                    isActive = false,
                    isFocused = false,
                    isInteractive = true,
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
    fun `accessibility event foreground filter skips systemui ime toasts and own package`() {
        assertFalse(MobileAgentAccessibilityService.shouldTrackForegroundWindow(ownPkg, "MainActivity", ownPkg))
        assertFalse(MobileAgentAccessibilityService.shouldTrackForegroundWindow("com.android.systemui", "StatusBar", ownPkg))
        assertFalse(
            MobileAgentAccessibilityService.shouldTrackForegroundWindow(
                "com.google.android.inputmethod.latin",
                "android.inputmethodservice.SoftInputWindow",
                ownPkg,
            ),
        )
        assertFalse(
            MobileAgentAccessibilityService.shouldTrackForegroundWindow(
                "com.example.shop",
                "android.widget.Toast",
                ownPkg,
            ),
        )
        assertTrue(
            MobileAgentAccessibilityService.shouldTrackForegroundWindow(
                "com.example.shop",
                "com.example.shop.HomeActivity",
                ownPkg,
            ),
        )
    }

    @Test
    fun `parseNodeKey parses display 0 and virtual display keys and rejects invalid inputs`() {
        assertEquals(42 to listOf(1, 2, 0), AccessibilityDeviceController.parseNodeKey("w42:0.1.2.0"))
        assertEquals(9 to emptyList(), AccessibilityDeviceController.parseNodeKey("w9:0"))
        assertEquals(7 to listOf(2, 3), AccessibilityDeviceController.parseNodeKey("w7:2.3"))
        assertNull(AccessibilityDeviceController.parseNodeKey("invalid"))
        assertNull(AccessibilityDeviceController.parseNodeKey("w:0.1"))
        assertNull(AccessibilityDeviceController.parseNodeKey("w1:0.-1"))
        assertNull(AccessibilityDeviceController.parseNodeKey("w1:0.abc"))
    }

    @Test
    fun `isSubmitButtonCandidate enforces proximity and blocks destructive confirm labels`() {
        val inputBounds = UiBounds(40, 120, 820, 200)
        val nearbySearch = UiBounds(840, 120, 1020, 200)
        val distantSearch = UiBounds(840, 1800, 1020, 1880)
        val nearbyConfirm = UiBounds(840, 120, 1020, 200)

        assertTrue(AccessibilityDeviceController.isSubmitButtonCandidate(inputBounds, nearbySearch, "搜索"))
        assertTrue(AccessibilityDeviceController.isSubmitButtonCandidate(inputBounds, nearbySearch, "Search"))
        assertFalse(AccessibilityDeviceController.isSubmitButtonCandidate(inputBounds, distantSearch, "搜索"))
        assertFalse(AccessibilityDeviceController.isSubmitButtonCandidate(inputBounds, nearbyConfirm, "确认"))
        assertFalse(AccessibilityDeviceController.isSubmitButtonCandidate(inputBounds, inputBounds, "搜索"))
    }
}
