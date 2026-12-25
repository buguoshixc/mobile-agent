package com.mobileagent.automation.accessibility

internal data class AccessibilityWindowCandidate(
    val packageName: String,
    val isApplicationWindow: Boolean,
    val isActive: Boolean,
    val isFocused: Boolean,
    val isInteractive: Boolean,
)

internal object WindowSelectionPolicy {
    /**
     * Picks the best foreground package name from visible accessibility windows:
     * - Never selects own-app non-application windows (floating ball / status overlay).
     * - Never selects passive system windows (such as status bar / navigation bar in com.android.systemui).
     * - Prefers active third-party application windows, then active interactive system dialogs
     *   (e.g. permission controller), then other third-party application windows.
     * - Falls back to own-app application window when Mobile Agent itself is the active app in foreground.
     */
    fun selectForegroundPackage(
        candidates: List<AccessibilityWindowCandidate>,
        ownPackage: String,
    ): String? {
        val usable = candidates.filter { candidate ->
            if (candidate.packageName.isBlank()) return@filter false
            if (candidate.packageName == ownPackage) {
                candidate.isApplicationWindow
            } else {
                candidate.isApplicationWindow || ((candidate.isActive || candidate.isFocused) && candidate.isInteractive)
            }
        }
        if (usable.isEmpty()) return null
        val thirdParty = usable.filter { it.packageName != ownPackage }
        return thirdParty.firstOrNull { it.isApplicationWindow && it.isActive }?.packageName
            ?: thirdParty.firstOrNull { it.isActive || it.isFocused }?.packageName
            ?: thirdParty.firstOrNull { it.isApplicationWindow }?.packageName
            ?: usable.firstOrNull { it.packageName == ownPackage && it.isApplicationWindow && (it.isActive || it.isFocused) }?.packageName
            ?: usable.firstOrNull { it.packageName == ownPackage && it.isApplicationWindow }?.packageName
    }
}
