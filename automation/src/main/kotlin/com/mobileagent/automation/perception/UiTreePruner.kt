package com.mobileagent.automation.perception

import com.mobileagent.core.model.CompactUiNode
import com.mobileagent.core.model.ForegroundAppInfo
import com.mobileagent.core.model.RawUiNode
import com.mobileagent.core.model.SomCoordinateMapper
import com.mobileagent.core.model.UiBounds
import java.security.MessageDigest

data class PrunedScreenResult(
    val compactNodes: List<CompactUiNode>,
    val compactTreeText: String,
    val screenSignature: String,
    val hasPasswordField: Boolean,
    val visualRecommended: Boolean,
    val visualRecommendationReason: String?,
)

/**
 * Heuristic policy deciding when the UI tree alone is likely insufficient and Set-of-Mark visual
 * perception should be recommended automatically.
 */
object VisualUpgradePolicy {
    private val OPAQUE_CONTAINER_CLASS_NAMES = setOf(
        "WebView",
        "X5WebView",
        "SystemWebView",
        "FlutterView",
        "FlutterSurfaceView",
        "FlutterTextureView",
        "SurfaceView",
        "TextureView",
        "UnityPlayer",
        "GameView",
    )

    private val LAUNCHER_PACKAGE_HINTS = setOf(
        "com.miui.home",
        "com.huawei.android.launcher",
        "com.hihonor.android.launcher",
        "com.oppo.launcher",
        "com.coloros.launcher",
        "com.vivo.launcher",
        "com.bbk.launcher2",
        "com.sec.android.app.launcher",
        "com.google.android.apps.nexuslauncher",
        "com.android.launcher",
        "com.android.launcher2",
        "com.android.launcher3",
        "com.oneplus.launcher",
        "com.teslacoilsw.launcher",
        "com.microsoft.launcher",
    )

    const val MIN_EFFECTIVE_INTERACTIVE_NODES = 3
    const val MIN_UNLABELED_CLICKABLE_ICONS = 3
    const val MIN_LABELED_SCROLL_LIST_ITEMS = 4

    data class Evaluation(
        val visualRecommended: Boolean,
        val reason: String?,
    )

    fun evaluate(
        rawVisibleNodes: List<RawUiNode>,
        compactNodes: List<CompactUiNode>,
        foregroundApp: ForegroundAppInfo?,
    ): Evaluation {
        findOpaqueContainer(rawVisibleNodes)?.let { opaqueNode ->
            return Evaluation(
                visualRecommended = true,
                reason = "opaque_container:${simpleClassName(opaqueNode.className)}",
            )
        }

        val interactiveNodes = compactNodes.filter { it.isInteractive }
        val interactiveCount = interactiveNodes.size
        val onLauncherOrHome = isLauncherOrHome(foregroundApp, rawVisibleNodes)
        val hasRichScrollableList = compactNodes.any { it.isScrollable } &&
            compactNodes.count { it.label.isNotBlank() } >= MIN_LABELED_SCROLL_LIST_ITEMS

        if (!onLauncherOrHome && !hasRichScrollableList && interactiveCount < MIN_EFFECTIVE_INTERACTIVE_NODES) {
            return Evaluation(
                visualRecommended = true,
                reason = "few_interactive_nodes:$interactiveCount",
            )
        }

        val unlabeledClickableCount = compactNodes.count { node ->
            (node.isClickable || node.isLongClickable) && !node.isEditable && node.label.isBlank()
        }
        if (unlabeledClickableCount >= MIN_UNLABELED_CLICKABLE_ICONS &&
            unlabeledClickableCount * 2 >= interactiveCount
        ) {
            return Evaluation(
                visualRecommended = true,
                reason = "unlabeled_clickable_icons:$unlabeledClickableCount/$interactiveCount",
            )
        }

        return Evaluation(visualRecommended = false, reason = null)
    }

    fun findOpaqueContainer(rawVisibleNodes: List<RawUiNode>): RawUiNode? {
        return rawVisibleNodes.firstOrNull { node ->
            node.isVisibleToUser &&
                node.bounds.width > 0 &&
                node.bounds.height > 0 &&
                simpleClassName(node.className) in OPAQUE_CONTAINER_CLASS_NAMES
        }
    }

    fun isLauncherOrHome(
        foregroundApp: ForegroundAppInfo?,
        rawVisibleNodes: List<RawUiNode> = emptyList(),
    ): Boolean {
        val packageName = foregroundApp?.packageName?.takeIf { it.isNotBlank() }
            ?: rawVisibleNodes.firstNotNullOfOrNull { it.packageName?.takeIf { pkg -> pkg.isNotBlank() } }
            ?: return false
        val normalizedPackage = packageName.lowercase()
        if (normalizedPackage in LAUNCHER_PACKAGE_HINTS) return true
        if (normalizedPackage.contains("launcher")) return true
        if (normalizedPackage.endsWith(".home")) return true

        val activityName = foregroundApp?.activityName.orEmpty().lowercase()
        if (activityName.contains("launcher")) return true
        if (activityName.contains(".home.") || activityName.endsWith(".home")) return true
        return false
    }
}

/**
 * Pure-Kotlin UI tree compressor turning a raw accessibility node dump into a compact, token
 * efficient node list and prompt text suitable for an on-device LLM agent.
 */
class UiTreePruner(private val maxNodes: Int = 120) {

    fun prune(
        rawNodes: List<RawUiNode>,
        screenWidth: Int,
        screenHeight: Int,
        foregroundApp: ForegroundAppInfo? = null,
        excludedPackages: Set<String> = emptySet(),
    ): PrunedScreenResult {
        val hasViewport = screenWidth > 0 && screenHeight > 0

        // Step 1 + Step 2: package exclusion, visibility filter and viewport clipping.
        val visibleNodes = ArrayList<WorkNode>(rawNodes.size)
        val seenKeys = HashSet<String>(rawNodes.size)
        for ((inputOrder, raw) in rawNodes.withIndex()) {
            if (raw.packageName != null && raw.packageName in excludedPackages) continue
            if (!raw.isVisibleToUser) continue
            val rawBounds = raw.bounds
            if (rawBounds.width <= 0 || rawBounds.height <= 0) continue
            val clippedBounds = if (hasViewport) rawBounds.clipTo(screenWidth, screenHeight) else rawBounds
            if (clippedBounds.width <= 0 || clippedBounds.height <= 0) continue
            if (!seenKeys.add(raw.nodeKey)) continue
            visibleNodes.add(WorkNode(raw = raw, order = inputOrder, bounds = clippedBounds))
        }

        // Step 3a: build the parent/child forest via parentKey.
        val nodeByKey = HashMap<String, WorkNode>(visibleNodes.size * 2)
        for (node in visibleNodes) nodeByKey[node.raw.nodeKey] = node
        val roots = ArrayList<WorkNode>()
        for (node in visibleNodes) {
            val parent = node.raw.parentKey?.let { nodeByKey[it] }
            if (parent != null && parent !== node && !wouldCreateCycle(node, parent, nodeByKey)) {
                parent.children.add(node)
            } else {
                roots.add(node)
            }
        }

        // Step 3b: merge pure-display descendants into label-less clickable/long-clickable parents.
        for (node in visibleNodes) {
            if (node.suppressed) continue
            val isMergeCandidate = (node.isClickable || node.isLongClickable) && node.ownLabels.isEmpty()
            if (!isMergeCandidate) continue
            val collectedLabels = LinkedHashSet<String>()
            val contributors = ArrayList<WorkNode>()
            collectDisplayLabels(node, collectedLabels, contributors)
            if (collectedLabels.isNotEmpty()) {
                node.effectiveLabel = collectedLabels.joinToString(LABEL_JOINER)
                node.mergedLabelCount = collectedLabels.size
                for (contributor in contributors) contributor.suppressed = true
            }
        }

        // Step 3c: collapse redundant single-child identical-bounds clickable wrappers (bottom-up).
        val collapsedRoots = ArrayList<WorkNode>(roots.size)
        for (root in roots) collapsedRoots.addAll(collapseNode(root))

        // Step 4: keep nodes that are interactive or carry display semantics.
        val keptNodes = ArrayList<WorkNode>()
        for (root in collapsedRoots) collectKept(root, keptNodes)

        // Step 5: sort in reading order, cap to maxNodes prioritizing interactive nodes, assign ids.
        val sortedNodes = keptNodes.sortedWith(READING_ORDER)
        val selectedNodes = if (sortedNodes.size <= maxNodes) {
            sortedNodes
        } else {
            val prioritized = sortedNodes.filter { it.isInteractive } + sortedNodes.filterNot { it.isInteractive }
            prioritized.take(maxNodes.coerceAtLeast(0)).sortedWith(READING_ORDER)
        }

        val compactNodes = ArrayList<CompactUiNode>(selectedNodes.size)
        selectedNodes.forEachIndexed { index, node ->
            compactNodes.add(
                CompactUiNode(
                    nodeId = index + 1,
                    nodeKey = node.raw.nodeKey,
                    role = assignRole(node),
                    label = node.effectiveLabel,
                    bounds = node.bounds,
                    normalizedBounds = SomCoordinateMapper.toNormalizedBounds(
                        bounds = node.bounds,
                        screenWidth = screenWidth,
                        screenHeight = screenHeight,
                    ),
                    isClickable = node.isClickable,
                    isLongClickable = node.isLongClickable,
                    isEditable = node.isEditable,
                    isCheckable = node.isCheckable,
                    isChecked = node.isChecked,
                    isScrollable = node.isScrollable,
                    isPassword = node.isPassword,
                    className = node.raw.className,
                    viewId = node.raw.viewIdResourceName,
                ),
            )
        }

        // Step 6: compact prompt text.
        val compactTreeText = buildCompactTreeText(
            compactNodes = compactNodes,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            foregroundApp = foregroundApp,
            visibleNodes = visibleNodes,
        )

        // Step 7: deterministic screen signature.
        val screenSignature = computeScreenSignature(foregroundApp, compactNodes)

        // Step 8: password field detection (respects package exclusions and visible viewport).
        val hasPasswordField = visibleNodes.any { it.isPassword } ||
            compactNodes.any { it.isPassword }

        val visualEvaluation = VisualUpgradePolicy.evaluate(
            rawVisibleNodes = visibleNodes.map { it.raw },
            compactNodes = compactNodes,
            foregroundApp = foregroundApp,
        )

        return PrunedScreenResult(
            compactNodes = compactNodes,
            compactTreeText = compactTreeText,
            screenSignature = screenSignature,
            hasPasswordField = hasPasswordField,
            visualRecommended = visualEvaluation.visualRecommended,
            visualRecommendationReason = visualEvaluation.reason,
        )
    }

    // region Tree construction & pruning helpers

    private fun wouldCreateCycle(
        node: WorkNode,
        parent: WorkNode,
        nodeByKey: Map<String, WorkNode>,
    ): Boolean {
        var current: WorkNode? = parent
        val visited = HashSet<String>()
        while (current != null) {
            if (current === node) return true
            if (!visited.add(current.raw.nodeKey)) return true
            current = current.raw.parentKey?.let { nodeByKey[it] }
        }
        return false
    }

    private fun collectDisplayLabels(
        parent: WorkNode,
        labels: LinkedHashSet<String>,
        contributors: MutableList<WorkNode>,
    ) {
        for (child in parent.children) {
            // Never absorb content across an interactive boundary; nested controls stay separate.
            if (child.isInteractive) continue
            if (child.ownLabels.isNotEmpty()) {
                labels.addAll(child.ownLabels)
                contributors.add(child)
            }
            collectDisplayLabels(child, labels, contributors)
        }
    }

    /**
     * Collapses a subtree bottom-up and returns the surviving nodes that should take this node's
     * place in its parent's children list (empty when a merged display-only node is dropped,
     * the inner node when a redundant wrapper is dropped, otherwise the node itself).
     */
    private fun collapseNode(node: WorkNode): List<WorkNode> {
        if (node.children.isNotEmpty()) {
            val survivingChildren = ArrayList<WorkNode>(node.children.size)
            for (child in node.children) survivingChildren.addAll(collapseNode(child))
            node.children.clear()
            node.children.addAll(survivingChildren)
        }
        if (node.suppressed) return node.children

        val isClickableWrapper = (node.isClickable || node.isLongClickable) && !node.isEditable
        if (isClickableWrapper && node.children.size == 1) {
            val child = node.children[0]
            val isChildClickable = (child.isClickable || child.isLongClickable) && !child.isEditable
            if (isChildClickable && child.bounds == node.bounds) {
                return collapseIdenticalWrapper(node, child)
            }
        }
        return listOf(node)
    }

    private fun collapseIdenticalWrapper(wrapper: WorkNode, child: WorkNode): List<WorkNode> {
        if (wrapper.effectiveLabel.isBlank() && child.effectiveLabel.isNotBlank()) {
            // Keep the labeled inner node, discard the label-less outer wrapper while preserving flags.
            child.isClickable = child.isClickable || wrapper.isClickable
            child.isLongClickable = child.isLongClickable || wrapper.isLongClickable
            child.isChecked = child.isChecked || wrapper.isChecked
            child.isCheckable = child.isCheckable || wrapper.isCheckable
            child.isScrollable = child.isScrollable || wrapper.isScrollable
            child.isPassword = child.isPassword || wrapper.isPassword
            wrapper.children.clear()
            return listOf(child)
        }
        // Keep the wrapper and fold the child's label, flags and children into it.
        if (child.effectiveLabel.isNotBlank() && child.effectiveLabel != wrapper.effectiveLabel) {
            wrapper.effectiveLabel = if (wrapper.effectiveLabel.isBlank()) {
                child.effectiveLabel
            } else {
                "${wrapper.effectiveLabel}$LABEL_JOINER${child.effectiveLabel}"
            }
        }
        wrapper.mergedLabelCount += child.mergedLabelCount
        wrapper.isClickable = wrapper.isClickable || child.isClickable
        wrapper.isLongClickable = wrapper.isLongClickable || child.isLongClickable
        wrapper.isChecked = wrapper.isChecked || child.isChecked
        wrapper.isCheckable = wrapper.isCheckable || child.isCheckable
        wrapper.isScrollable = wrapper.isScrollable || child.isScrollable
        wrapper.isPassword = wrapper.isPassword || child.isPassword
        wrapper.children.clear()
        wrapper.children.addAll(child.children)
        child.children.clear()
        return listOf(wrapper)
    }

    private fun collectKept(node: WorkNode, output: MutableList<WorkNode>) {
        if (node.suppressed) {
            for (child in node.children) collectKept(child, output)
            return
        }
        if (node.isInteractive || node.effectiveLabel.isNotBlank()) output.add(node)
        for (child in node.children) collectKept(child, output)
    }

    // endregion

    // region Roles & formatting

    private fun assignRole(node: WorkNode): String {
        val simpleName = simpleClassName(node.raw.className)
        return when {
            node.isEditable || simpleName.contains("EditText") -> ROLE_INPUT
            node.isCheckable -> if (isSwitchClass(simpleName)) ROLE_SWITCH else ROLE_CHECK
            node.isScrollable -> ROLE_LIST
            node.isClickable || node.isLongClickable -> when {
                node.effectiveLabel.isBlank() -> ROLE_ICON
                isCardLike(node, simpleName) -> ROLE_CARD
                else -> ROLE_BTN
            }
            else -> ROLE_TEXT
        }
    }

    private fun isSwitchClass(simpleName: String): Boolean {
        val lower = simpleName.lowercase()
        return lower.contains("switch") || lower.contains("toggle")
    }

    private fun isCardLike(node: WorkNode, simpleName: String): Boolean {
        if (node.mergedLabelCount > 0) return true
        if (node.effectiveLabel.contains(LABEL_JOINER)) return true
        if (node.children.any { !it.suppressed }) return true
        return simpleName.lowercase().contains("card")
    }

    private fun buildCompactTreeText(
        compactNodes: List<CompactUiNode>,
        screenWidth: Int,
        screenHeight: Int,
        foregroundApp: ForegroundAppInfo?,
        visibleNodes: List<WorkNode>,
    ): String {
        val packageName = foregroundApp?.packageName?.takeIf { it.isNotBlank() }
            ?: visibleNodes.firstNotNullOfOrNull { it.raw.packageName?.takeIf { pkg -> pkg.isNotBlank() } }
        val appName = foregroundApp?.appName?.takeIf { it.isNotBlank() } ?: packageName
        val header = if (packageName != null) {
            "App: $appName ($packageName) | Screen: ${screenWidth}x${screenHeight}"
        } else {
            "App: unknown | Screen: ${screenWidth}x${screenHeight}"
        }
        if (compactNodes.isEmpty()) return header

        val builder = StringBuilder(header)
        for (node in compactNodes) {
            builder.append('\n')
            builder.append('[').append(node.nodeId).append("] ")
            builder.append(node.role).append(" \"").append(escapeLabelForPrompt(node.label)).append("\" ")
            builder.append('(')
                .append(node.bounds.left).append(',')
                .append(node.bounds.top).append(',')
                .append(node.bounds.right).append(',')
                .append(node.bounds.bottom)
                .append(')')
            val flags = interactiveFlags(node)
            if (flags.isNotEmpty()) {
                builder.append(" [").append(flags.joinToString(", ")).append(']')
            }
        }
        return builder.toString()
    }

    private fun escapeLabelForPrompt(label: String): String {
        val collapsed = WHITESPACE_REGEX.replace(label, " ").trim()
        return collapsed.replace("\"", "\\\"")
    }

    private fun interactiveFlags(node: CompactUiNode): List<String> {
        val flags = ArrayList<String>(3)
        if (node.isEditable) flags.add(FLAG_EDITABLE)
        if (node.isClickable && !node.isEditable) flags.add(FLAG_CLICKABLE)
        if (node.isLongClickable) flags.add(FLAG_LONG_CLICKABLE)
        if (node.isCheckable) flags.add(FLAG_CHECKABLE)
        if (node.isScrollable) flags.add(FLAG_SCROLLABLE)
        return flags
    }

    private fun computeScreenSignature(
        foregroundApp: ForegroundAppInfo?,
        compactNodes: List<CompactUiNode>,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fun update(value: String) {
            digest.update(value.toByteArray(Charsets.UTF_8))
            digest.update(0)
        }
        update(SIGNATURE_VERSION)
        update(foregroundApp?.packageName.orEmpty())
        update(foregroundApp?.activityName.orEmpty())
        for (node in compactNodes) {
            update(node.role)
            update(node.label)
            val normalized = node.normalizedBounds
            update(
                "${quantizeNormalized(normalized.left)},${quantizeNormalized(normalized.top)}," +
                    "${quantizeNormalized(normalized.right)},${quantizeNormalized(normalized.bottom)}",
            )
        }
        return digest.digest().joinToString("") { byte ->
            val value = byte.toInt() and 0xFF
            "${HEX_DIGITS[value ushr 4]}${HEX_DIGITS[value and 0x0F]}"
        }
    }

    private fun quantizeNormalized(value: Int): Int {
        val clamped = value.coerceIn(0, SomCoordinateMapper.NORMALIZED_MAX)
        // Round to the nearest 10 so tiny layout jitter does not change the screen signature.
        return ((clamped + 5) / 10) * 10
    }

    // endregion

    private class WorkNode(
        val raw: RawUiNode,
        val order: Int,
        val bounds: UiBounds,
    ) {
        val ownLabels: List<String> = extractOwnLabels(raw)
        var effectiveLabel: String = ownLabels.joinToString(LABEL_JOINER)
        var mergedLabelCount: Int = 0
        var suppressed: Boolean = false
        var isClickable: Boolean = raw.isClickable
        var isLongClickable: Boolean = raw.isLongClickable
        var isEditable: Boolean = raw.isEditable
        var isCheckable: Boolean = raw.isCheckable
        var isChecked: Boolean = raw.isChecked
        var isScrollable: Boolean = raw.isScrollable
        var isPassword: Boolean = raw.isPassword
        val children: MutableList<WorkNode> = ArrayList()

        val isInteractive: Boolean
            get() = isClickable || isLongClickable || isEditable || isCheckable || isScrollable
    }

    companion object {
        private const val ROLE_INPUT = "input"
        private const val ROLE_SWITCH = "switch"
        private const val ROLE_CHECK = "check"
        private const val ROLE_CARD = "card"
        private const val ROLE_BTN = "btn"
        private const val ROLE_LIST = "list"
        private const val ROLE_ICON = "icon"
        private const val ROLE_TEXT = "text"

        private const val FLAG_EDITABLE = "editable"
        private const val FLAG_CLICKABLE = "clickable"
        private const val FLAG_LONG_CLICKABLE = "long-clickable"
        private const val FLAG_CHECKABLE = "checkable"
        private const val FLAG_SCROLLABLE = "scrollable"

        private const val LABEL_JOINER = " | "
        private const val ROW_BUCKET_PX = 24
        private const val SIGNATURE_VERSION = "mobile-agent-screen-v1"
        private const val HEX_DIGITS = "0123456789abcdef"
        private val WHITESPACE_REGEX = Regex("\\s+")

        private val READING_ORDER: Comparator<WorkNode> = Comparator { a, b ->
            val rowA = a.bounds.top.coerceAtLeast(0) / ROW_BUCKET_PX
            val rowB = b.bounds.top.coerceAtLeast(0) / ROW_BUCKET_PX
            var result = rowA.compareTo(rowB)
            if (result == 0) result = a.bounds.left.compareTo(b.bounds.left)
            if (result == 0) result = a.bounds.top.compareTo(b.bounds.top)
            if (result == 0) result = a.bounds.right.compareTo(b.bounds.right)
            if (result == 0) result = a.bounds.bottom.compareTo(b.bounds.bottom)
            if (result == 0) result = a.raw.nodeKey.compareTo(b.raw.nodeKey)
            if (result == 0) result = a.order.compareTo(b.order)
            result
        }
    }
}

private fun simpleClassName(className: String?): String {
    val trimmed = className?.trim().orEmpty()
    if (trimmed.isEmpty()) return ""
    return trimmed.substringAfterLast('.').substringAfterLast('$')
}

private fun extractOwnLabels(raw: RawUiNode): List<String> {
    val labels = LinkedHashSet<String>()
    raw.text?.trim()?.takeIf { it.isNotEmpty() }?.let { labels.add(it) }
    raw.contentDescription?.trim()?.takeIf { it.isNotEmpty() }?.let { labels.add(it) }
    raw.hintText?.trim()?.takeIf { it.isNotEmpty() }?.let { labels.add(it) }
    return labels.toList()
}
