package com.mobileagent.core.agent

enum class StuckEscalation {
    NONE,
    UPGRADE_TO_SOM,
    INJECT_RECOVERY_HINT,
}

enum class StuckCause {
    NONE,
    STATIC_SCREEN,
    SCREEN_OSCILLATION,
    REPEATED_TOOL_CALL,
}

/**
 * Multi-signal loop detector guarding the on-device ReAct loop against:
 * 1. Static screen stalls (`A -> A -> A`) after mutating GUI actions;
 * 2. Ping-pong screen oscillation (`A -> B -> A -> B`) across alternating pages/popups;
 * 3. Identical repeated tool calls (e.g., repeating the same failing MCP/device invocation).
 */
class StuckDetector(threshold: Int = 3) {
    private val threshold: Int = threshold.coerceAtLeast(1)
    private var lastSignature: String? = null
    private var consecutiveCount: Int = 0
    private var upgradedForCurrentStall: Boolean = false

    private val recentSignatures = ArrayDeque<String>(6)
    private var oscillationCount: Int = 0
    private var upgradedForCurrentOscillation: Boolean = false

    private var lastToolFingerprint: String? = null
    private var consecutiveSameToolCalls: Int = 0

    var lastCause: StuckCause = StuckCause.NONE
        private set

    fun recordPostActionSignature(signature: String, alreadyVisual: Boolean): StuckEscalation {
        if (signature.isBlank()) return StuckEscalation.NONE

        recentSignatures.addLast(signature)
        while (recentSignatures.size > MAX_SIGNATURE_WINDOW) {
            recentSignatures.removeFirst()
        }

        if (lastSignature != signature) {
            lastSignature = signature
            consecutiveCount = 1
            upgradedForCurrentStall = false

            if (isPingPongOscillation()) {
                oscillationCount++
                lastCause = StuckCause.SCREEN_OSCILLATION
                return if (!alreadyVisual && !upgradedForCurrentOscillation) {
                    upgradedForCurrentOscillation = true
                    StuckEscalation.UPGRADE_TO_SOM
                } else {
                    StuckEscalation.INJECT_RECOVERY_HINT
                }
            } else if (recentSignatures.size >= 4) {
                oscillationCount = 0
                upgradedForCurrentOscillation = false
            }
            return StuckEscalation.NONE
        }

        oscillationCount = 0
        upgradedForCurrentOscillation = false
        consecutiveCount++
        if (consecutiveCount == threshold) {
            lastCause = StuckCause.STATIC_SCREEN
            return if (!alreadyVisual && !upgradedForCurrentStall) {
                upgradedForCurrentStall = true
                StuckEscalation.UPGRADE_TO_SOM
            } else {
                StuckEscalation.INJECT_RECOVERY_HINT
            }
        }
        if (consecutiveCount % threshold == 0) {
            lastCause = StuckCause.STATIC_SCREEN
            return StuckEscalation.INJECT_RECOVERY_HINT
        }
        return StuckEscalation.NONE
    }

    /**
     * Tracks repeated identical `(toolName, argsJson)` invocations (useful for catching repeated
     * failing MCP calls or deterministic no-op actions even when no screen signature is produced).
     */
    fun recordToolCall(toolName: String, canonicalArgsJson: String): StuckEscalation {
        val fingerprint = "${toolName.trim()}|${canonicalArgsJson.trim()}"
        if (lastToolFingerprint != fingerprint) {
            lastToolFingerprint = fingerprint
            consecutiveSameToolCalls = 1
            return StuckEscalation.NONE
        }
        consecutiveSameToolCalls++
        val repeatLimit = maxOf(threshold, 3)
        if (consecutiveSameToolCalls >= repeatLimit && consecutiveSameToolCalls % repeatLimit == 0) {
            lastCause = StuckCause.REPEATED_TOOL_CALL
            return StuckEscalation.INJECT_RECOVERY_HINT
        }
        return StuckEscalation.NONE
    }

    fun reset() {
        lastSignature = null
        consecutiveCount = 0
        upgradedForCurrentStall = false
        recentSignatures.clear()
        oscillationCount = 0
        upgradedForCurrentOscillation = false
        lastToolFingerprint = null
        consecutiveSameToolCalls = 0
        lastCause = StuckCause.NONE
    }

    private fun isPingPongOscillation(): Boolean {
        if (recentSignatures.size < 4) return false
        val n = recentSignatures.size
        val a = recentSignatures[n - 4]
        val b = recentSignatures[n - 3]
        val c = recentSignatures[n - 2]
        val d = recentSignatures[n - 1]
        return a == c && b == d && a != b
    }

    private companion object {
        const val MAX_SIGNATURE_WINDOW = 6
    }
}
