package com.mobileagent.core.model

import kotlinx.serialization.Serializable

@Serializable
data class ForegroundAppInfo(
    val packageName: String,
    val appName: String? = null,
    val activityName: String? = null,
)

@Serializable
data class InstalledAppInfo(
    val packageName: String,
    val appName: String,
)

@Serializable
data class UiBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val area: Long get() = width.toLong() * height.toLong()

    fun contains(x: Int, y: Int): Boolean = x in left..right && y in top..bottom

    fun intersects(other: UiBounds): Boolean =
        left < other.right && right > other.left && top < other.bottom && bottom > other.top

    fun clipTo(maxWidth: Int, maxHeight: Int): UiBounds = UiBounds(
        left = left.coerceIn(0, maxWidth.coerceAtLeast(0)),
        top = top.coerceIn(0, maxHeight.coerceAtLeast(0)),
        right = right.coerceIn(0, maxWidth.coerceAtLeast(0)),
        bottom = bottom.coerceIn(0, maxHeight.coerceAtLeast(0)),
    )
}

@Serializable
data class NormalizedPoint(
    val x: Int,
    val y: Int,
)

@Serializable
data class NormalizedBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val area: Long get() = width.toLong() * height.toLong()

    fun contains(x: Int, y: Int): Boolean = x in left..right && y in top..bottom
}

@Serializable
data class RawUiNode(
    val nodeKey: String,
    val parentKey: String? = null,
    val packageName: String? = null,
    val viewIdResourceName: String? = null,
    val className: String? = null,
    val text: String? = null,
    val contentDescription: String? = null,
    val hintText: String? = null,
    val bounds: UiBounds = UiBounds(0, 0, 0, 0),
    val isClickable: Boolean = false,
    val isLongClickable: Boolean = false,
    val isEditable: Boolean = false,
    val isCheckable: Boolean = false,
    val isChecked: Boolean = false,
    val isScrollable: Boolean = false,
    val isFocusable: Boolean = false,
    val isFocused: Boolean = false,
    val isPassword: Boolean = false,
    val isEnabled: Boolean = true,
    val isVisibleToUser: Boolean = true,
    val windowId: Int = 0,
)

@Serializable
data class CompactUiNode(
    val nodeId: Int,
    val nodeKey: String,
    val role: String,
    val label: String,
    val bounds: UiBounds,
    val normalizedBounds: NormalizedBounds,
    val isClickable: Boolean = false,
    val isLongClickable: Boolean = false,
    val isEditable: Boolean = false,
    val isCheckable: Boolean = false,
    val isChecked: Boolean = false,
    val isScrollable: Boolean = false,
    val isPassword: Boolean = false,
    val className: String? = null,
    val viewId: String? = null,
) {
    val isInteractive: Boolean
        get() = isClickable || isLongClickable || isEditable || isCheckable || isScrollable
}

@Serializable
data class ScreenState(
    val foregroundApp: ForegroundAppInfo? = null,
    val width: Int = 0,
    val height: Int = 0,
    val nodes: List<RawUiNode> = emptyList(),
    val compactNodes: List<CompactUiNode> = emptyList(),
    val compactTreeText: String = "",
    val screenSignature: String = "",
    val hasPasswordField: Boolean = false,
    val isSecureScreen: Boolean = false,
    val visualRecommended: Boolean = false,
    val visualRecommendationReason: String? = null,
    val somImageBase64: String? = null,
    val somImageMimeType: String? = null,
    val screenshotPath: String? = null,
    val timestamp: Long = System.currentTimeMillis(),
) {
    val hasSomImage: Boolean
        get() = !somImageBase64.isNullOrBlank()

    fun findNodeById(nodeId: Int): CompactUiNode? =
        compactNodes.firstOrNull { it.nodeId == nodeId }

    fun findSmallestNodeAtNormalizedPoint(normX: Int, normY: Int): CompactUiNode? =
        compactNodes
            .filter { it.normalizedBounds.contains(normX, normY) }
            .minByOrNull { it.normalizedBounds.area }

    /**
     * Enriches [compactTreeText] with per-node `id=<viewId>` annotations from [compactNodes] for
     * persisted execution trace snapshots and deterministic macro extraction, without adding
     * verbose resource ID tokens to LLM prompts.
     */
    fun buildAuditTreeSnapshot(): String {
        if (compactTreeText.isBlank() || compactNodes.isEmpty()) return compactTreeText
        val viewIdByNodeId = buildMap {
            for (node in compactNodes) {
                val sanitized = node.viewId
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.replace(AUDIT_VIEW_ID_UNSAFE_REGEX, "_")
                if (sanitized != null) {
                    put(node.nodeId, sanitized)
                }
            }
        }
        if (viewIdByNodeId.isEmpty()) return compactTreeText

        return compactTreeText.lineSequence().joinToString("\n") { line ->
            val nodeId = AUDIT_NODE_PREFIX_REGEX
                .find(line.trimStart())
                ?.groupValues
                ?.getOrNull(1)
                ?.toIntOrNull()
            val viewId = nodeId?.let { viewIdByNodeId[it] }
            val suffix = line.substringAfterLast(')', missingDelimiterValue = "")
            if (viewId != null && !AUDIT_VIEW_ID_ATTR_REGEX.containsMatchIn(suffix)) {
                "$line id=$viewId"
            } else {
                line
            }
        }
    }

    companion object {
        private val AUDIT_NODE_PREFIX_REGEX = Regex("""^\[(\d+)]\s+""")
        private val AUDIT_VIEW_ID_ATTR_REGEX = Regex("""\bid=[^\s,\]]+""")
        private val AUDIT_VIEW_ID_UNSAFE_REGEX = Regex("""[\s,\]]+""")
    }
}
