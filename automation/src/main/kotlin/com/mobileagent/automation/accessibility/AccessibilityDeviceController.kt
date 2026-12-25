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
import com.mobileagent.automation.perception.ScreenshotRetryPolicy
import com.mobileagent.automation.perception.ScreenshotSecurityDetector
import com.mobileagent.core.model.ForegroundAppInfo
import com.mobileagent.core.model.InstalledAppInfo
import com.mobileagent.core.model.RawUiNode
import com.mobileagent.core.model.SomCoordinateMapper
import com.mobileagent.core.model.UiBounds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.math.max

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
    private val screenshotRetryPolicy: ScreenshotRetryPolicy = ScreenshotRetryPolicy(),
) : DeviceController {
    override val backendType: ControllerBackend = ControllerBackend.ACCESSIBILITY
    private val lastScreenshotAttemptMs = AtomicLong(0L)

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

    override suspend fun getForegroundApp(): ForegroundAppInfo? =
        getForegroundApp(includeOwnApp = false)

    override suspend fun getForegroundApp(includeOwnApp: Boolean): ForegroundAppInfo? {
        val service = AccessibilityServiceHolder.getService() ?: return null
        val ownPackage = context.packageName
        val windowPackage = try {
            findForegroundPackageFromWindows(service, ownPackage)
        } catch (t: Throwable) {
            null
        }
        val rootPackage = try {
            service.rootInActiveWindow?.packageName?.toString()
                ?.takeIf { it.isNotBlank() && (includeOwnApp || it != ownPackage) }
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

    override suspend fun dumpUiNodes(): List<RawUiNode> =
        dumpUiNodes(includeOwnApp = false)

    override suspend fun dumpUiNodes(includeOwnApp: Boolean): List<RawUiNode> =
        dumpUiNodesForDisplay(Display.DEFAULT_DISPLAY, includeOwnApp)

    suspend fun getForegroundAppForDisplay(
        displayId: Int,
        includeOwnApp: Boolean = false,
    ): ForegroundAppInfo? {
        if (displayId <= Display.DEFAULT_DISPLAY) {
            return getForegroundApp(includeOwnApp)
        }
        val service = AccessibilityServiceHolder.getService() ?: return null
        val ownPackage = context.packageName
        val windows = runCatching { service.windowsOnAllDisplays?.get(displayId) }.getOrNull().orEmpty()
        if (windows.isEmpty()) return null
        val ordered = windows.sortedWith(
            compareByDescending<AccessibilityWindowInfo> { it.isActive }
                .thenByDescending { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                .thenBy { it.id },
        )
        for (window in ordered) {
            val root = runCatching { window.root }.getOrNull() ?: continue
            val pkg = root.packageName?.toString()?.takeIf { it.isNotBlank() } ?: continue
            if (!includeOwnApp && pkg == ownPackage) continue
            if (!shouldIncludeWindow(window, root, ownPackage)) continue
            return ForegroundAppInfo(
                packageName = pkg,
                appName = resolveAppLabel(pkg),
            )
        }
        return null
    }

    suspend fun dumpUiNodesForDisplay(
        displayId: Int,
        includeOwnApp: Boolean = false,
    ): List<RawUiNode> {
        val service = AccessibilityServiceHolder.getService() ?: return emptyList()
        val ownPackage = context.packageName
        val excludedPackage = if (includeOwnApp) null else ownPackage
        return try {
            val roots = if (displayId > Display.DEFAULT_DISPLAY) {
                collectWindowRootsForDisplay(service, displayId, ownPackage, includeOwnApp)
            } else {
                collectWindowRoots(service, ownPackage, includeOwnApp)
            }
            val result = ArrayList<RawUiNode>()
            for ((windowId, root) in roots) {
                if (result.size >= MAX_TREE_NODES) break
                collectNodes(
                    node = root,
                    windowId = windowId,
                    parentKey = null,
                    path = ROOT_PATH,
                    depth = 0,
                    excludedPackage = excludedPackage,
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
        takeScreenshotInternal(service)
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

        val wasFocused = runCatching { target.isFocused }.getOrDefault(false)
        val wasEditable = runCatching { target.isEditable }.getOrDefault(false)
        focusNode(target)
        var activeTarget = target
        if (!wasEditable) {
            // Non-editable search containers (e.g. OEM Settings/browser fake search bars) often
            // launch or expand a real EditText asynchronously after being clicked.
            activeTarget = awaitEditableInputNode(service, target) ?: target
        } else if (!wasFocused) {
            delay(FOCUS_SETTLE_DELAY_MS)
            runCatching { activeTarget.refresh() }
            if (!runCatching { activeTarget.isFocused }.getOrDefault(false)) {
                val newlyFocused = runCatching {
                    service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                }.getOrNull()
                if (newlyFocused != null && runCatching { newlyFocused.isEditable }.getOrDefault(false)) {
                    activeTarget = newlyFocused
                }
            }
        }

        val setTextArgs = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val setTextOk = try {
            activeTarget.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setTextArgs)
        } catch (t: Throwable) {
            false
        }
        val inputOk = if (setTextOk) {
            true
        } else {
            pasteFromClipboard(service, activeTarget, text)
        }
        if (!inputOk) {
            return ActionResult.Failure("设置文本失败：ACTION_SET_TEXT 与剪贴板粘贴均未生效")
        }

        if (submit) {
            // Best effort: the node may be refreshed by the app after the text change.
            try {
                activeTarget.refresh()
            } catch (_: Throwable) {
                // Ignore stale-node refresh failures and still try to submit.
            }
            val imeEnterOk = try {
                activeTarget.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            } catch (_: Throwable) {
                false
            }
            if (!imeEnterOk) {
                // Fallback for Chinese IMEs / custom search screens that ignore ACTION_IME_ENTER:
                // look for an explicit search/submit button in the same window.
                delay(SUBMIT_FALLBACK_DELAY_MS)
                tryClickSubmitButtonFallback(service, activeTarget)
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
            awaitPackageForeground(packageName)
            waitForUiStable(minDelayMs = OPEN_APP_SETTLE_DELAY_MS)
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

    private suspend fun takeScreenshotInternal(service: AccessibilityService): ScreenshotResult {
        val proactiveDelay = screenshotRetryPolicy.requiredProactiveDelayMs(
            lastAttemptMs = lastScreenshotAttemptMs.get(),
            nowMs = System.currentTimeMillis(),
        )
        if (proactiveDelay > 0L) {
            delay(proactiveDelay)
        }

        var attempt = 0
        while (true) {
            lastScreenshotAttemptMs.set(System.currentTimeMillis())
            when (val capture = captureOnce(service)) {
                is ScreenshotCapture.Success -> {
                    return withContext(Dispatchers.Default) {
                        encodeScreenshot(capture.result)
                    }
                }

                is ScreenshotCapture.Failure -> when {
                    capture.errorCode == ERROR_CODE_SECURE_WINDOW -> return ScreenshotResult.SecureScreenBlocked
                    capture.errorCode == ERROR_CODE_INTERVAL_TOO_SHORT -> {
                        val backoffMs = screenshotRetryPolicy.retryDelayForAttempt(attempt)
                        if (backoffMs != null) {
                            attempt++
                            delay(backoffMs)
                            continue
                        }
                        return ScreenshotResult.Error(
                            "takeScreenshot failed: rate-limited after $attempt retries (code=${capture.errorCode})",
                        )
                    }

                    capture.errorReason != null ->
                        return ScreenshotResult.Error("takeScreenshot failed: ${capture.errorReason}")

                    else -> return ScreenshotResult.Error("takeScreenshot failed: code=${capture.errorCode}")
                }
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun captureOnce(service: AccessibilityService): ScreenshotCapture =
        suspendCancellableCoroutine { continuation ->
            val callback = object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(screenshot: AndroidScreenshotResult) {
                    if (continuation.isActive) {
                        continuation.resume(ScreenshotCapture.Success(screenshot)) { _, _, _ ->
                            // Coroutine cancelled concurrently with resume: prevent HardwareBuffer FD leak.
                            runCatching { screenshot.hardwareBuffer.close() }
                        }
                    } else {
                        runCatching { screenshot.hardwareBuffer.close() }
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
        var scaledBitmap: Bitmap? = null
        try {
            val wrapped = Bitmap.wrapHardwareBuffer(hardwareBuffer, result.colorSpace)
                ?: return ScreenshotResult.Error("takeScreenshot returned an unusable hardware buffer")
            hardwareBitmap = wrapped
            val copied = wrapped.copy(Bitmap.Config.ARGB_8888, false)
                ?: return ScreenshotResult.Error("takeScreenshot failed to copy hardware bitmap")
            softwareBitmap = copied
            // Release hardware wrapper eagerly so native graphics memory drops before scaling/encoding.
            runCatching { wrapped.recycle() }
            hardwareBitmap = null

            // Android 11-13 returns an all-black content surface instead of ERROR_TAKE_SCREENSHOT_SECURE_WINDOW.
            val looksSecure = ScreenshotSecurityDetector.isBlankOrSecurePixels(copied.width, copied.height) { x, y ->
                copied.getPixel(x, y)
            }
            if (looksSecure) {
                return ScreenshotResult.SecureScreenBlocked
            }

            val targetBitmap = if (max(copied.width, copied.height) > MAX_SCREENSHOT_LONG_EDGE_PX) {
                val (scaledW, scaledH) = SomCoordinateMapper.scaleForSom(
                    originalWidth = copied.width,
                    originalHeight = copied.height,
                    maxLongEdgePx = MAX_SCREENSHOT_LONG_EDGE_PX,
                )
                val scaled = Bitmap.createScaledBitmap(copied, scaledW, scaledH, true)
                scaledBitmap = scaled
                if (scaled !== copied) {
                    runCatching { copied.recycle() }
                    softwareBitmap = null
                }
                scaled
            } else {
                copied
            }

            val bytes = ByteArrayOutputStream().use { out ->
                val compressed = targetBitmap.compress(Bitmap.CompressFormat.JPEG, SCREENSHOT_JPEG_QUALITY, out)
                if (!compressed) return ScreenshotResult.Error("takeScreenshot failed to compress JPEG")
                out.toByteArray()
            }
            if (bytes.isEmpty()) return ScreenshotResult.Error("takeScreenshot produced empty JPEG data")
            return ScreenshotResult.Success(
                width = targetBitmap.width,
                height = targetBitmap.height,
                imageBytes = bytes,
                mimeType = JPEG_MIME_TYPE,
            )
        } catch (t: Throwable) {
            return ScreenshotResult.Error("takeScreenshot encode failed: ${t.message ?: t.javaClass.simpleName}")
        } finally {
            runCatching { hardwareBitmap?.recycle() }
            runCatching { softwareBitmap?.recycle() }
            runCatching { scaledBitmap?.recycle() }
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

    private suspend fun pasteFromClipboard(
        service: AccessibilityService,
        target: AccessibilityNodeInfo,
        text: String,
    ): Boolean {
        val (clipboardWritten, previousClip) = withContext(Dispatchers.Main.immediate) {
            try {
                // Prefer the AccessibilityService context over bare Application context for better
                // Android 10+ background clipboard write reliability across OEM ROMs.
                val clipboard = (service.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                    ?: (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                if (clipboard == null) {
                    false to null
                } else {
                    val saved = runCatching { clipboard.primaryClip }.getOrNull()
                    clipboard.setPrimaryClip(ClipData.newPlainText(INPUT_CLIP_LABEL, text))
                    true to saved
                }
            } catch (t: Throwable) {
                false to null
            }
        }
        if (!clipboardWritten) return false

        var pasted = false
        try {
            delay(CLIPBOARD_SETTLE_DELAY_MS)
            runCatching { target.refresh() }
            // Select existing text before pasting so browser URL bars / search boxes are replaced
            // cleanly instead of appending to stale text.
            selectAllIfPopulated(target)
            pasted = try {
                target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            } catch (t: Throwable) {
                false
            }
            if (!pasted) {
                val focused = runCatching {
                    service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                }.getOrNull()
                if (focused != null) {
                    selectAllIfPopulated(focused)
                    pasted = try {
                        focused.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                    } catch (t: Throwable) {
                        false
                    }
                }
            }
            return pasted
        } finally {
            if (previousClip != null) {
                withContext(NonCancellable) {
                    if (pasted) {
                        delay(CLIPBOARD_RESTORE_DELAY_MS)
                    }
                    withContext(Dispatchers.Main.immediate) {
                        runCatching {
                            val clipboard = (service.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                                ?: (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                            clipboard?.setPrimaryClip(previousClip)
                        }
                    }
                }
            }
        }
    }

    private suspend fun awaitPackageForeground(packageName: String) {
        val deadline = System.currentTimeMillis() + OPEN_APP_FOREGROUND_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            val currentPkg = runCatching { getForegroundApp(includeOwnApp = false)?.packageName }.getOrNull()
            if (currentPkg == packageName) return
            delay(OPEN_APP_POLL_INTERVAL_MS)
        }
    }

    private suspend fun awaitEditableInputNode(
        service: AccessibilityService,
        fallback: AccessibilityNodeInfo,
    ): AccessibilityNodeInfo? {
        val deadline = System.currentTimeMillis() + EDITABLE_EXPAND_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            delay(EDITABLE_EXPAND_POLL_MS)
            val focused = runCatching { service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
            if (focused != null && runCatching { focused.isEditable }.getOrDefault(false)) {
                return focused
            }
            val activeRoot = runCatching { service.rootInActiveWindow }.getOrNull()
            if (activeRoot != null && activeRoot.packageName?.toString() != context.packageName) {
                val editable = findEditableDescendant(activeRoot)
                if (editable != null) {
                    focusNode(editable)
                    return editable
                }
            }
            runCatching { fallback.refresh() }
            if (runCatching { fallback.isEditable }.getOrDefault(false)) {
                return fallback
            }
        }
        return null
    }

    private fun selectAllIfPopulated(node: AccessibilityNodeInfo) {
        val existing = runCatching { node.text?.toString() }.getOrNull().orEmpty()
        val hint = runCatching { node.hintText?.toString() }.getOrNull().orEmpty()
        if (existing.isEmpty() || existing == hint) return
        runCatching {
            val args = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, existing.length)
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args)
        }
    }

    private fun tryClickSubmitButtonFallback(
        service: AccessibilityService,
        inputNode: AccessibilityNodeInfo,
    ): Boolean {
        val root = runCatching { service.rootInActiveWindow }.getOrNull() ?: return false
        if (root.packageName?.toString() == context.packageName) return false
        val inputRect = Rect().also { runCatching { inputNode.getBoundsInScreen(it) } }
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var visited = 0
        while (queue.isNotEmpty() && visited < SUBMIT_BUTTON_SCAN_BUDGET) {
            val (node, depth) = queue.removeFirst()
            visited++
            if (node.isClickable && !node.isEditable && node.isVisibleToUser) {
                val label = listOfNotNull(
                    node.text?.toString()?.trim(),
                    node.contentDescription?.toString()?.trim(),
                ).firstOrNull { it.isNotEmpty() }.orEmpty().lowercase(Locale.ROOT)
                if (label in SUBMIT_BUTTON_LABELS) {
                    val btnRect = Rect().also { runCatching { node.getBoundsInScreen(it) } }
                    // Avoid clicking unrelated buttons far below when input bar is at top; prefer
                    // same-screen submit controls that don't overlap the input field itself.
                    if (btnRect != inputRect) {
                        val clicked = runCatching { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                            .getOrDefault(false)
                        if (clicked) return true
                    }
                }
            }
            if (depth >= MAX_SUBMIT_SCAN_DEPTH) continue
            val childCount = runCatching { node.childCount }.getOrDefault(0)
            for (i in 0 until childCount) {
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                queue.add(child to depth + 1)
            }
        }
        return false
    }

    // endregion

    // region UI tree collection

    private fun collectWindowRootsForDisplay(
        service: AccessibilityService,
        displayId: Int,
        ownPackage: String,
        includeOwnApp: Boolean,
    ): List<Pair<Int, AccessibilityNodeInfo>> {
        val windows = runCatching { service.windowsOnAllDisplays?.get(displayId) }.getOrNull().orEmpty()
        if (windows.isEmpty()) return emptyList()
        val roots = ArrayList<Pair<Int, AccessibilityNodeInfo>>()
        val ordered = windows.sortedWith(
            compareByDescending<AccessibilityWindowInfo> { it.isActive }
                .thenByDescending { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                .thenBy { it.id },
        )
        for (window in ordered) {
            val root = runCatching { window.root }.getOrNull() ?: continue
            val rootPackage = root.packageName?.toString()
            if (rootPackage == ownPackage) {
                if (!includeOwnApp || window.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            }
            if (!shouldIncludeWindow(window, root, ownPackage)) continue
            roots.add(window.id to root)
        }
        return roots
    }

    private fun collectWindowRoots(
        service: AccessibilityService,
        ownPackage: String,
        includeOwnApp: Boolean,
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
                val rootPackage = root.packageName?.toString()
                if (rootPackage == ownPackage) {
                    if (!includeOwnApp || window.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                }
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
            if (activeRoot != null && (includeOwnApp || activeRoot.packageName?.toString() != ownPackage)) {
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
        excludedPackage: String?,
        output: MutableList<RawUiNode>,
    ) {
        if (output.size >= MAX_TREE_NODES || depth > MAX_TREE_DEPTH) return
        val nodePackage = node.packageName?.toString()
        if (excludedPackage != null && nodePackage == excludedPackage) return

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
                excludedPackage = excludedPackage,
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
            val root = try {
                window.root
            } catch (t: Throwable) {
                null
            } ?: return@mapNotNull null
            val pkg = root.packageName?.toString()?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val isApp = window.type == AccessibilityWindowInfo.TYPE_APPLICATION
            val isExcludedType = when (window.type) {
                AccessibilityWindowInfo.TYPE_INPUT_METHOD,
                AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY,
                AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER,
                AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY,
                -> true
                else -> false
            }
            if (isExcludedType) return@mapNotNull null
            val isInteractive = if (isApp) {
                true
            } else {
                (window.isActive || window.isFocused) && hasInteractiveNode(root, ownPackage)
            }
            AccessibilityWindowCandidate(
                packageName = pkg,
                isApplicationWindow = isApp,
                isActive = window.isActive,
                isFocused = window.isFocused,
                isInteractive = isInteractive,
            )
        }
        return WindowSelectionPolicy.selectForegroundPackage(candidates, ownPackage)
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

    companion object {
        private const val ROOT_PATH = "0"
        private const val MAX_TREE_DEPTH = 40
        private const val MAX_TREE_NODES = 1500
        private const val MAX_EDITABLE_SEARCH_DEPTH = 6
        private const val MAX_DIALOG_SCAN_DEPTH = 12
        private const val DIALOG_INTERACTIVE_SCAN_BUDGET = 80

        private const val CLICK_DURATION_MS = 60L
        private const val MAX_GESTURE_DURATION_MS = 60_000L
        private const val OPEN_APP_SETTLE_DELAY_MS = 400L
        private const val OPEN_APP_FOREGROUND_TIMEOUT_MS = 1_500L
        private const val OPEN_APP_POLL_INTERVAL_MS = 100L
        private const val FOCUS_SETTLE_DELAY_MS = 120L
        private const val EDITABLE_EXPAND_TIMEOUT_MS = 800L
        private const val EDITABLE_EXPAND_POLL_MS = 80L
        private const val SUBMIT_FALLBACK_DELAY_MS = 80L
        private const val MAX_SUBMIT_SCAN_DEPTH = 12
        private const val SUBMIT_BUTTON_SCAN_BUDGET = 120
        private val SUBMIT_BUTTON_LABELS = setOf("搜索", "search", "前往", "go", "发送", "send", "确认", "done")
        private const val CLIPBOARD_SETTLE_DELAY_MS = 60L
        private const val CLIPBOARD_RESTORE_DELAY_MS = 150L
        private const val SCREENSHOT_JPEG_QUALITY = 85
        private const val MAX_SCREENSHOT_LONG_EDGE_PX = 1440
        private const val JPEG_MIME_TYPE = "image/jpeg"
        private const val INPUT_CLIP_LABEL = "mobile_agent_input"

        // Values match AccessibilityService.ERROR_TAKE_SCREENSHOT_* constants across API 30-35.
        private const val ERROR_CODE_INTERVAL_TOO_SHORT = 3
        private const val ERROR_CODE_SECURE_WINDOW = 6
        private const val ERROR_CODE_LOCAL_FAILURE = -1
    }
}
