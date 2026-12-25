package com.mobileagent.core.agent

enum class StuckEscalation {
    NONE,
    UPGRADE_TO_SOM,
    INJECT_RECOVERY_HINT,
}

class StuckDetector(threshold: Int = 3) {
    private val threshold: Int = threshold.coerceAtLeast(1)
    private var lastSignature: String? = null
    private var consecutiveCount: Int = 0
    private var upgradedForCurrentStall: Boolean = false

    fun recordPostActionSignature(signature: String, alreadyVisual: Boolean): StuckEscalation {
        if (signature.isBlank()) return StuckEscalation.NONE

        if (lastSignature != signature) {
            lastSignature = signature
            consecutiveCount = 1
            upgradedForCurrentStall = false
            return StuckEscalation.NONE
        }

        consecutiveCount++
        if (consecutiveCount == threshold) {
            return if (!alreadyVisual && !upgradedForCurrentStall) {
                upgradedForCurrentStall = true
                StuckEscalation.UPGRADE_TO_SOM
            } else {
                StuckEscalation.INJECT_RECOVERY_HINT
            }
        }
        if (consecutiveCount % threshold == 0) {
            return StuckEscalation.INJECT_RECOVERY_HINT
        }
        return StuckEscalation.NONE
    }

    fun reset() {
        lastSignature = null
        consecutiveCount = 0
        upgradedForCurrentStall = false
    }
}
