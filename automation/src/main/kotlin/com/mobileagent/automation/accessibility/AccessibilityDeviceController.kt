package com.mobileagent.automation.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.ScreenshotResult as AndroidScreenshotResult
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.mobileagent.automation.ActionResult
import com.mobileagent.automation.ControllerBackend
import com.mobileagent.automation.DeviceController
import com.mobileagent.automation.NoOpOverlayAvoidanceController
import com.mobileagent.automation.OverlayAvoidanceController
import com.mobileagent.automation.ScreenshotResult
import com.mobileagent.automation.SystemKey
import com.mobileagent.core.model.ForegroundAppInfo
import com.mobileagent.core.model.InstalledAppInfo
import com.mobileagent.core.model.RawUiNode
import com.mobileagent.core.model.UiBounds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.coroutines.resume

/**
 * Default [DeviceController] backend built on Android's AccessibilityService API.
 *
 * All UI tree collection, gesture dispatch, text input and screenshot capture go through the
 * currently connected [MobileAgentAccessibilityService] exposed by [AccessibilityServiceHolder].
 */
class AccessibilityDeviceController(
    private val context: Context,
    private val overlayAvoidance: OverlayAvoidanceController = NoOpOverlayAvoidanceController,
    private val stabilityWaiter: UiStabilityWaiter = UiStabilityWaiter(),
) : DeviceController {
    override val backendType: ControllerBackend = ControllerBackend.ACCESSIBILITY

    override suspend fun isAvailable(): Boolean = AccessibilityServiceHolder.getService() != null

    override suspend fun getDisplaySize(): Pair<Int, Int> {
        val bounds = try {
            context.getSystemService(WindowManager::class.java)?.currentWindowMetrics?.bounds
        } catch (t: Throwable) {
            null
        }
        if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
            return bounds.width() to bounds.height()
        }
        val metrics = Resources.getSystem().displayMetrics
        return metrics.widthPixels to metrics.heightPixels
    }

    override suspend fun getForegroundApp(): ForegroundAppInfo? {
        val service = AccessibilityServiceHolder.getService() ?: return null
        val ownPackage = context.packageName
        val windowPackage = try {
            findForegroundPackageFromWindows(service, ownPackage)
        } catch (t: Throwable) {
            null
        }
        val rootPackage = try {
            service.rootInActiveWindow?.packageName?.toString()
                ?.takeIf { it.isNotBlank() && it != ownPackage }
        } catch (t: Throwable) {
            null
        }
        val packageName = windowPackage ?: rootPackage
        if (packageName != null) {
            val cached = AccessibilityServiceHolder.lastForegroundApp.value
                ?.takeIf { it.packageName == packageName }
            return ForegroundAppInfo(
                packageName = packageName,
                appName = cached?.appName?.takeIf { it.isNotBlank() } ?: resolveAppLabel(packageName),
                activityName = cached?.activityName,
            )
        }
        val cached = AccessibilityServiceHolder.lastForegroundApp.value ?: return null
        return if (cached.appName.isNullOrBlank()) {
            cached.copy(appName = resolveAppLabel(cached.packageName))
        } else {
            cached
        }
    }

    override suspend fun listInstalledApps(query: String?): List<InstalledAppInfo> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolveInfos = try {
            pm.queryIntentActivities(launcherIntent, 0)
        } catch (t: Throwable) {
            emptyList()
        }
        val filter = query?.trim().orEmpty()
        val seenPackages = HashSet<String>()
        val apps = ArrayList<InstalledAppInfo>()
        for (info in resolveInfos) {
            val pkg = info.activityInfo?.packageName?.takeIf { it.isNotBlank() } ?: continue
            if (!seenPackages.add(pkg)) continue
            val appName = try {
                info.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() }
            } catch (t: Throwable) {
                null
            } ?: pkg
            apps.add(InstalledAppInfo(packageName = pkg, appName = appName))
        }
        val filtered = if (filter.isEmpty()) {
            apps
        } else {
            apps.filter {
                it.appName.contains(filter, ignoreCase = true) ||
                    it.packageName.contains(filter, ignoreCase = true)
            }
        }
        filtered.sortedWith(
            compareBy<InstalledAppInfo> { it.appName.lowercase(Locale.ROOT) }
                .thenBy { it.packageName },
        )
    }

    override suspend fun dumpUiNodes(): List<RawUiNode> {
        val service = AccessibilityServiceHolder.getService() ?: return emptyList()
        val ownPackage = context.packageName
        return try {
            val roots = collectWindowRoots(service, ownPackage)
            val result = ArrayList<RawUiNode>()
            for ((windowId, root) in roots) {
                if (result.size >= MAX_TREE_NODES) break
                collectNodes(
                    node = root,
                    windowId = windowId,
                    parentKey = null,
                    path = ROOT_PATH,
                    depth = 0,
                    ownPackage = ownPackage,
                    output = result,
                )
            }
            result
        } catch (t: Throwable) {
            emptyList()
        }
    }

    override suspend fun takeScreenshot(): ScreenshotResult = overlayAvoidance.withHiddenForAction {
        val service = AccessibilityServiceHolder.getService()
            ?: return@withHiddenForAction ScreenshotResult.Error("无障碍服务未连接")
        takeScreenshotInternal(service, retriesLeft = 1)
    }

    override suspend fun click(x: Int, y: Int): ActionResult = performGesture {
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, CLICK_DURATION_MS))
            .build()
    }

    override suspend fun longPress(x: Int, y: Int, durationMs: Long): ActionResult = performGesture {
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        GestureDescription.Builder()
            .addStroke(
                GestureDescription.StrokeDescription(
                    path,
                    0L,
                    durationMs.coerceIn(1L, MAX_GESTURE_DURATION_MS),
                ),
            )
            .build()
    }

    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult = performGesture {
        val path = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
        }
        GestureDescription.Builder()
            .addStroke(
                GestureDescription.StrokeDescription(
                    path,
                    0L,
                    durationMs.coerceIn(1L, MAX_GESTURE_DURATION_MS),
                ),
            )
            .build()
    }

    override suspend fun inputText(text: String, targetNodeKey: String?, submit: Boolean): ActionResult {
        val service = AccessibilityServiceHolder.getService()
            ?: return ActionResult.Failure("无障碍服务未连接")
        val target = try {
            resolveInputTarget(service, targetNodeKey)
        } catch (t: Throwable) {
            null
        } ?: return ActionResult.Failure("未找到可输入文本的目标节点")

        focusNode(target)

        val setTextArgs = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val setTextOk = try {
            target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setTextArgs)
        } catch (t: Throwable) {
            false
        }
        val inputOk = if (setTextOk) {
            true
        } else {
            pasteFromClipboard(target, text)
        }
        if (!inputOk) {
            return ActionResult.Failure("设置文本失败：ACTION_SET_TEXT 与剪贴板粘贴均未生效")
        }

        if (submit) {
            // Best effort: the node may be refreshed by the app after the text change.
            try {
                target.refresh()
            } catch (_: Throwable) {
                // Ignore stale-node refresh failures and still try to submit.
            }
            try {
                target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            } catch (_: Throwable) {
                // ACTION_IME_ENTER is best effort; some IMEs/fields do not support it.
            }
        }

        waitForUiStable()
        return ActionResult.Success
    }

    override suspend fun pressKey(key: SystemKey): ActionResult {
        val service = AccessibilityServiceHolder.getService()
            ?: return ActionResult.Failure("无障碍服务未连接")
        val globalAction = when (key) {
            SystemKey.BACK -> AccessibilityService.GLOBAL_ACTION_BACK
            SystemKey.HOME -> AccessibilityService.GLOBAL_ACTION_HOME
            SystemKey.RECENTS -> AccessibilityService.GLOBAL_ACTION_RECENTS
        }
        val performed = try {
            service.performGlobalAction(globalAction)
        } catch (t: Throwable) {
            false
        }
        if (!performed) return ActionResult.Failure("系统导航键执行失败: $key")
        waitForUiStable()
        return ActionResult.Success
    }

    override suspend fun openApp(packageName: String): ActionResult {
        if (packageName.isBlank()) return ActionResult.Failure("包名不能为空")
        val launchIntent = try {
            context.packageManager.getLaunchIntentForPackage(packageName)
        } catch (t: Throwable) {
            null
        } ?: return ActionResult.Failure("未找到可启动的应用: $packageName")
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(launchIntent)
            waitForUiStable(minDelayMs = OPEN_APP_MIN_DELAY_MS)
            ActionResult.Success
        } catch (t: Throwable) {
            ActionResult.Failure("启动应用失败: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    override suspend fun waitForUiStable(minDelayMs: Long, quietWindowMs: Long, maxTimeoutMs: Long) {
        stabilityWaiter.waitForStable(
            lastEventTimestamp = AccessibilityServiceHolder.lastUiChangeTimestampMs,
            minDelayMs = minDelayMs,
            quietWindowMs = quietWindowMs,
            maxTimeoutMs = maxTimeoutMs,
        )
    }

    // region Screenshot

    private suspend fun takeScreenshotInternal(service: AccessibilityService, retriesLeft: Int): ScreenshotResult {
        return when (val capture = captureOnce(service)) {
            is ScreenshotCapture.Success -> encodeScreenshot(capture.result)
            is ScreenshotCapture.Failure -> when {
                capture.errorCode == ERROR_CODE_SECURE_WINDOW -> ScreenshotResult.SecureScreenBlocked
                capture.errorCode == ERROR_CODE_INTERVAL_TOO_SHORT && retriesLeft > 0 -> {
                    delay(SCREENSHOT_INTERVAL_RETRY_DELAY_MS)
                    takeScreenshotInternal(service, retriesLeft - 1)
                }
                capture.errorReason != null ->
                    ScreenshotResult.Error("takeScreenshot failed: ${capture.errorReason}")
                else -> ScreenshotResult.Error("takeScreenshot failed: code=${capture.errorCode}")
            }
        }
    }

    private suspend fun captureOnce(service: AccessibilityService): ScreenshotCapture =
        suspendCancellableCoroutine { continuation ->
            val callback = object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(screenshot: AndroidScreenshotResult) {
                    if (continuation.isActive) {
                        continuation.resume(ScreenshotCapture.Success(screenshot))
                    }
                }

                override fun onFailure(errorCode: Int) {
                    if (continuation.isActive) {
                        continuation.resume(ScreenshotCapture.Failure(errorCode))
                    }
                }
            }
            try {
                service.takeScreenshot(Display.DEFAULT_DISPLAY, context.mainExecutor, callback)
            } catch (t: Throwable) {
                if (continuation.isActive) {
                    continuation.resume(
                        ScreenshotCapture.Failure(
                            errorCode = ERROR_CODE_LOCAL_FAILURE,
                            errorReason = t.message ?: t.javaClass.simpleName,
                        ),
                    )
                }
            }
        }

    private fun encodeScreenshot(result: AndroidScreenshotResult): ScreenshotResult {
        val hardwareBuffer = result.hardwareBuffer
        var hardwareBitmap: Bitmap? = null
        var softwareBitmap: Bitmap? = null
        try {
            val wrapped = Bitmap.wrapHardwareBuffer(hardwareBuffer, result.colorSpace)
                ?: return ScreenshotResult.Error("takeScreenshot returned an unusable hardware buffer")
            hardwareBitmap = wrapped
            val copied = wrapped.copy(Bitmap.Config.ARGB_8888, false)
                ?: return ScreenshotResult.Error("takeScreenshot failed to copy hardware bitmap")
            softwareBitmap = copied
            val bytes = ByteArrayOutputStream().use { out ->
                val compressed = copied.compress(Bitmap.CompressFormat.JPEG, SCREENSHOT_JPEG_QUALITY, out)
                if (!compressed) return ScreenshotResult.Error("takeScreenshot failed to compress JPEG")
                out.toByteArray()
            }
            if (bytes.isEmpty()) return ScreenshotResult.Error("takeScreenshot produced empty JPEG data")
            return ScreenshotResult.Success(
                width = copied.width,
                height = copied.height,
                imageBytes = bytes,
                mimeType = JPEG_MIME_TYPE,
            )
        } catch (t: Throwable) {
            return ScreenshotResult.Error("takeScreenshot encode failed: ${t.message ?: t.javaClass.simpleName}")
        } finally {
            runCatching { hardwareBitmap?.recycle() }
            runCatching { softwareBitmap?.recycle() }
            runCatching { hardwareBuffer.close() }
        }
    }

    // endregion

    // region Gestures

    private suspend fun performGesture(buildGesture: () -> GestureDescription): ActionResult {
        val service = AccessibilityServiceHolder.getService()
            ?: return ActionResult.Failure("无障碍服务未连接")
        val gesture = try {
            buildGesture()
        } catch (t: Throwable) {
            return ActionResult.Failure("无效的手势参数: ${t.message ?: t.javaClass.simpleName}")
        }
        val dispatchResult = overlayAvoidance.withHiddenForAction {
            dispatchGestureAndAwait(service, gesture)
        }
        if (dispatchResult !is ActionResult.Success) return dispatchResult
        waitForUiStable()
        return ActionResult.Success
    }

    private suspend fun dispatchGestureAndAwait(
        service: AccessibilityService,
        gesture: GestureDescription,
    ): ActionResult = suspendCancellableCoroutine { continuation ->
        val callback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                if (continuation.isActive) {
                    continuation.resume(ActionResult.Success)
                }
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                if (continuation.isActive) {
                    continuation.resume(ActionResult.Failure("手势执行被系统取消"))
                }
            }
        }
        val accepted = try {
            service.dispatchGesture(gesture, callback, null)
        } catch (t: Throwable) {
            if (continuation.isActive) {
                continuation.resume(
                    ActionResult.Failure("手势分发异常: ${t.message ?: t.javaClass.simpleName}"),
                )
            }
            return@suspendCancellableCoroutine
        }
        if (!accepted && continuation.isActive) {
            continuation.resume(ActionResult.Failure("系统拒绝分发手势"))
        }
    }

    // endregion

    // region Text input helpers

    private fun resolveInputTarget(service: AccessibilityService, targetNodeKey: String?): AccessibilityNodeInfo? {
        val direct = targetNodeKey?.let { findNodeByKey(service, it, context.packageName) }
        val focused = try {
            service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        } catch (t: Throwable) {
            null
        }
        val base = direct ?: focused ?: return null
        if (base.isEditable) return base
        return findEditableDescendant(base) ?: base
    }

    /**
     * Resolves a node key of the form `w<windowId>:0.1.2` produced by [dumpUiNodes].
     * Returns null when the key is malformed, stale or points into a different window.
     */
    private fun findNodeByKey(
        service: AccessibilityService,
        nodeKey: String,
        ownPackage: String,
    ): AccessibilityNodeInfo? {
        val separator = nodeKey.indexOf(':')
        if (!nodeKey.startsWith("w") || separator <= 1) return null
        val windowId = nodeKey.substring(1, separator).toIntOrNull() ?: return null
        val segments = nodeKey.substring(separator + 1).split('.')
        if (segments.isEmpty() || segments.any { it.toIntOrNull() == null }) return null

        val windows = try {
            service.windows
        } catch (t: Throwable) {
            null
        }.orEmpty()
        val matchingWindow = windows.firstOrNull { it.id == windowId }
        val root = when {
            matchingWindow != null -> try {
                matchingWindow.root
            } catch (t: Throwable) {
                null
            }

            windows.isEmpty() -> try {
                service.rootInActiveWindow
            } catch (t: Throwable) {
                null
            }

            else -> null
        } ?: return null
        if (root.packageName?.toString() == ownPackage) return null

        var current: AccessibilityNodeInfo = root
        // The first path segment is the window root ("0"); the rest are child indices.
        val childIndices = if (segments.first().toIntOrNull() == 0) segments.drop(1) else segments
        for (segment in childIndices) {
            val index = segment.toIntOrNull() ?: return null
            if (index < 0) return null
            val child = try {
                current.getChild(index)
            } catch (t: Throwable) {
                null
            } ?: return null
            current = child
        }
        return current
    }

    private fun findEditableDescendant(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        while (queue.isNotEmpty()) {
            val (node, depth) = queue.removeFirst()
            if (node.isEditable) return node
            if (depth >= MAX_EDITABLE_SEARCH_DEPTH) continue
            val childCount = try {
                node.childCount
            } catch (t: Throwable) {
                0
            }
            for (i in 0 until childCount) {
                val child = try {
                    node.getChild(i)
                } catch (t: Throwable) {
                    null
                } ?: continue
                queue.add(child to depth + 1)
            }
        }
        return null
    }

    private fun focusNode(node: AccessibilityNodeInfo): Boolean {
        if (node.isFocused) return true
        val focused = try {
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        } catch (t: Throwable) {
            false
        }
        if (focused) return true
        return try {
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } catch (t: Throwable) {
            false
        }
    }

    private suspend fun pasteFromClipboard(target: AccessibilityNodeInfo, text: String): Boolean {
        val clipboardWritten = withContext(Dispatchers.Main) {
            try {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                if (clipboard == null) {
                    false
                } else {
                    clipboard.setPrimaryClip(ClipData.newPlainText(INPUT_CLIP_LABEL, text))
                    true
                }
            } catch (t: Throwable) {
                false
            }
        }
        if (!clipboardWritten) return false
        return try {
            target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        } catch (t: Throwable) {
            false
        }
    }

    // endregion

    // region UI tree collection

    private fun collectWindowRoots(
        service: AccessibilityService,
        ownPackage: String,
    ): List<Pair<Int, AccessibilityNodeInfo>> {
        val windows = try {
            service.windows
        } catch (t: Throwable) {
            null
        }.orEmpty()
        val roots = ArrayList<Pair<Int, AccessibilityNodeInfo>>()
        if (windows.isNotEmpty()) {
            // Active window first, then application windows, then window id for deterministic order.
            val ordered = windows.sortedWith(
                compareByDescending<AccessibilityWindowInfo> { it.isActive }
                    .thenByDescending { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                    .thenBy { it.id },
            )
            for (window in ordered) {
                val root = try {
                    window.root
                } catch (t: Throwable) {
                    null
                } ?: continue
                if (root.packageName?.toString() == ownPackage) continue
                if (!shouldIncludeWindow(window, root, ownPackage)) continue
                roots.add(window.id to root)
            }
        }
        if (roots.isEmpty()) {
            val activeRoot = try {
                service.rootInActiveWindow
            } catch (t: Throwable) {
                null
            }
            if (activeRoot != null && activeRoot.packageName?.toString() != ownPackage) {
                val windowId = try {
                    activeRoot.windowId
                } catch (t: Throwable) {
                    0
                }
                roots.add(windowId to activeRoot)
            }
        }
        return roots
    }

    private fun shouldIncludeWindow(
        window: AccessibilityWindowInfo,
        root: AccessibilityNodeInfo,
        ownPackage: String,
    ): Boolean {
        return when (window.type) {
            AccessibilityWindowInfo.TYPE_APPLICATION -> true
            AccessibilityWindowInfo.TYPE_INPUT_METHOD,
            AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY,
            AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER,
            AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY,
            -> false
            else -> {
                // Keep interactive foreground dialogs (permission/volume/quick settings, etc.)
                // and drop passive system bars.
                (window.isActive || window.isFocused) && hasInteractiveNode(root, ownPackage)
            }
        }
    }

    private fun hasInteractiveNode(root: AccessibilityNodeInfo, ownPackage: String): Boolean {
        var remaining = DIALOG_INTERACTIVE_SCAN_BUDGET
        fun visit(node: AccessibilityNodeInfo, depth: Int): Boolean {
            if (depth > MAX_DIALOG_SCAN_DEPTH || remaining <= 0) return false
            remaining--
            if (node.packageName?.toString() == ownPackage) return false
            if (node.isClickable || node.isLongClickable || node.isEditable ||
                node.isCheckable || node.isScrollable || node.isFocused
            ) {
                return true
            }
            val childCount = try {
                node.childCount
            } catch (t: Throwable) {
                0
            }
            for (i in 0 until childCount) {
                if (remaining <= 0) break
                val child = try {
                    node.getChild(i)
                } catch (t: Throwable) {
                    null
                } ?: continue
                if (visit(child, depth + 1)) return true
            }
            return false
        }
        return visit(root, 0)
    }

    private fun collectNodes(
        node: AccessibilityNodeInfo,
        windowId: Int,
        parentKey: String?,
        path: String,
        depth: Int,
        ownPackage: String,
        output: MutableList<RawUiNode>,
    ) {
        if (output.size >= MAX_TREE_NODES || depth > MAX_TREE_DEPTH) return
        val nodePackage = node.packageName?.toString()
        if (nodePackage == ownPackage) return

        val nodeKey = "w$windowId:$path"
        output.add(node.toRawUiNode(nodeKey, parentKey, windowId))

        if (depth >= MAX_TREE_DEPTH || output.size >= MAX_TREE_NODES) return
        val childCount = try {
            node.childCount
        } catch (t: Throwable) {
            0
        }
        for (i in 0 until childCount) {
            if (output.size >= MAX_TREE_NODES) break
            val child = try {
                node.getChild(i)
            } catch (t: Throwable) {
                null
            } ?: continue
            collectNodes(
                node = child,
                windowId = windowId,
                parentKey = nodeKey,
                path = "$path.$i",
                depth = depth + 1,
                ownPackage = ownPackage,
                output = output,
            )
        }
    }

    private fun AccessibilityNodeInfo.toRawUiNode(
        nodeKey: String,
        parentKey: String?,
        windowId: Int,
    ): RawUiNode {
        val rect = Rect()
        try {
            getBoundsInScreen(rect)
        } catch (_: Throwable) {
            // Leave bounds as an empty rect when the node is already gone.
        }
        return RawUiNode(
            nodeKey = nodeKey,
            parentKey = parentKey,
            packageName = packageName?.toString(),
            viewIdResourceName = viewIdResourceName,
            className = className?.toString(),
            text = text?.toString()?.takeIf { it.isNotBlank() },
            contentDescription = contentDescription?.toString()?.takeIf { it.isNotBlank() },
            hintText = hintText?.toString()?.takeIf { it.isNotBlank() },
            bounds = UiBounds(rect.left, rect.top, rect.right, rect.bottom),
            isClickable = isClickable,
            isLongClickable = isLongClickable,
            isEditable = isEditable,
            isCheckable = isCheckable,
            isChecked = isChecked,
            isScrollable = isScrollable,
            isFocusable = isFocusable,
            isFocused = isFocused,
            isPassword = isPassword,
            isEnabled = isEnabled,
            isVisibleToUser = isVisibleToUser,
            windowId = windowId,
        )
    }

    // endregion

    // region Foreground app helpers

    private fun findForegroundPackageFromWindows(service: AccessibilityService, ownPackage: String): String? {
        val windows = service.windows ?: return null
        val candidates = windows.mapNotNull { window ->
            val pkg = window.root?.packageName?.toString()
                ?.takeIf { it.isNotBlank() && it != ownPackage }
                ?: return@mapNotNull null
            WindowPackage(window = window, packageName = pkg)
        }
        if (candidates.isEmpty()) return null
        return candidates.firstOrNull {
            it.window.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.window.isActive
        }?.packageName
            ?: candidates.firstOrNull { it.window.isActive }?.packageName
            ?: candidates.firstOrNull { it.window.type == AccessibilityWindowInfo.TYPE_APPLICATION }?.packageName
            ?: candidates.first().packageName
    }

    private fun resolveAppLabel(pkg: String): String {
        return try {
            val pm = context.packageManager
            val appInfo = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(appInfo)?.toString()?.takeIf { it.isNotBlank() } ?: pkg
        } catch (t: Throwable) {
            pkg
        }
    }

    // endregion

    private sealed interface ScreenshotCapture {
        data class Success(val result: AndroidScreenshotResult) : ScreenshotCapture
        data class Failure(val errorCode: Int, val errorReason: String? = null) : ScreenshotCapture
    }

    private data class WindowPackage(
        val window: AccessibilityWindowInfo,
        val packageName: String,
    )

    companion object {
        private const val ROOT_PATH = "0"
        private const val MAX_TREE_DEPTH = 40
        private const val MAX_TREE_NODES = 1500
        private const val MAX_EDITABLE_SEARCH_DEPTH = 6
        private const val MAX_DIALOG_SCAN_DEPTH = 12
        private const val DIALOG_INTERACTIVE_SCAN_BUDGET = 80

        private const val CLICK_DURATION_MS = 60L
        private const val MAX_GESTURE_DURATION_MS = 60_000L
        private const val OPEN_APP_MIN_DELAY_MS = 600L
        private const val SCREENSHOT_JPEG_QUALITY = 85
        private const val SCREENSHOT_INTERVAL_RETRY_DELAY_MS = 1050L
        private const val JPEG_MIME_TYPE = "image/jpeg"
        private const val INPUT_CLIP_LABEL = "mobile_agent_input"

        // Values match AccessibilityService.ERROR_TAKE_SCREENSHOT_* constants across API 30-35.
        private const val ERROR_CODE_INTERVAL_TOO_SHORT = 3
        private const val ERROR_CODE_SECURE_WINDOW = 6
        private const val ERROR_CODE_LOCAL_FAILURE = -1
    }
}
