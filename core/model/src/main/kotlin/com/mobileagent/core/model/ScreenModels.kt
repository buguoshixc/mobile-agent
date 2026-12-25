package com.mobileagent.core.model

import kotlinx.serialization.Serializable

@Serializable
data class ForegroundAppInfo(
    val packageName: String,
    val appName: String? = null,
    val activityName: String? = null,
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
}

@Serializable
data class RawUiNode(
    val nodeKey: String,
    val className: String? = null,
    val text: String? = null,
    val contentDescription: String? = null,
    val bounds: UiBounds = UiBounds(0, 0, 0, 0),
    val isClickable: Boolean = false,
    val isLongClickable: Boolean = false,
    val isEditable: Boolean = false,
    val isCheckable: Boolean = false,
    val isScrollable: Boolean = false,
    val isPassword: Boolean = false,
    val isVisibleToUser: Boolean = true,
)

@Serializable
data class ScreenState(
    val foregroundApp: ForegroundAppInfo? = null,
    val width: Int = 0,
    val height: Int = 0,
    val nodes: List<RawUiNode> = emptyList(),
    val compactTreeText: String = "",
    val timestamp: Long = System.currentTimeMillis(),
)
