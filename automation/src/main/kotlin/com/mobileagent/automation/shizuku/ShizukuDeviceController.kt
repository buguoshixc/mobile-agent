package com.mobileagent.automation.shizuku

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.display.DisplayManager
import android.os.DeadObjectException
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.view.Display
import android.view.WindowManager
import com.mobileagent.automation.ActionResult
import com.mobileagent.automation.ControllerBackend
import com.mobileagent.automation.NoOpOverlayAvoidanceController
import com.mobileagent.automation.OverlayAvoidanceController
import com.mobileagent.automation.ScreenshotResult
import com.mobileagent.automation.SystemKey
import com.mobileagent.automation.VirtualDisplayAllocation
import com.mobileagent.automation.VirtualDisplayCapableController
import com.mobileagent.automation.VirtualDisplayCreateResult
import com.mobileagent.automation.accessibility.AccessibilityDeviceController
import com.mobileagent.automation.accessibility.AccessibilityServiceHolder
import com.mobileagent.automation.accessibility.UiStabilityWaiter
import com.mobileagent.automation.perception.BitmapDownsampleCalculator
import com.mobileagent.automation.perception.ScreenshotSecurityDetector
import com.mobileagent.core.model.ForegroundAppInfo
import com.mobileagent.core.model.InstalledAppInfo
import com.mobileagent.core.model.RawUiNode
import com.mobileagent.core.model.SomCoordinateMapper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.max

/**
 * Optional high-privilege [VirtualDisplayCapableController] backend that drives a shell-uid
 * Shizuku UserService ([ShizukuAutomationUserService]). Supports both main display (Display 0)
 * and isolated headless VirtualDisplay routing (`--display <id>` / `input -d <id>`).
 */
class ShizukuDeviceController(
    private val context: Context,
    private val overlayAvoidance: OverlayAvoidanceController = NoOpOverlayAvoidanceController,
    private val accessibilityFallback: AccessibilityDeviceController? = null,
    private val stabilityWaiter: UiStabilityWaiter = UiStabilityWaiter(),
) : VirtualDisplayCapableController, Closeable {
    override val backendType: ControllerBackend = ControllerBackend.SHIZUKU

    private val userServiceArgs: Shizuku.UserServiceArgs = Shizuku.UserServiceArgs(
        ComponentName(context, ShizukuAutomationUserService::class.java),
    ).daemon(false).processNameSuffix("automation").debuggable(false).version(USER_SERVICE_VERSION)

    private val ipcScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val bindMutex = Mutex()
    private val virtualDisplayMutex = Mutex()
    private val connectionLock = Any()
    private val binderDeadListenerRegistered = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)

    @Volatile
    private var userService: IShizukuAutomationService? = null

    @Volatile
    private var activeAllocation: VirtualDisplayAllocation? = null

    @Volatile
    private var targetDisplayId: Int = VirtualDisplayCapableController.DEFAULT_DISPLAY_ID

    private var boundBinder: IBinder? = null
    private var pendingConnection: CompletableDeferred<IShizukuAutomationService?>? = null

    private val deathRecipient = IBinder.DeathRecipient {
        invalidateDeadService()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        invalidateDeadService()
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val service = binder?.let { rawBinder ->
                try {
                    IShizukuAutomationService.Stub.asInterface(rawBinder)
                } catch (t: Throwable) {
                    null
                }
            }
            synchronized(connectionLock) {
                unlinkBoundBinderLocked()
                if (binder != null && service != null) {
                    val linked = runCatching {
                        binder.linkToDeath(deathRecipient, 0)
                        true
                    }.getOrDefault(false)
                    if (linked) {
                        boundBinder = binder
                    }
                }
                userService = service
                pendingConnection?.let { waiter ->
                    if (!waiter.isCompleted) waiter.complete(service)
                }
                pendingConnection = null
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            invalidateDeadService()
        }
    }

    init {
        registerBinderDeadListenerIfNeeded()
    }

    private fun registerBinderDeadListenerIfNeeded() {
        if (closed.get()) return
        if (binderDeadListenerRegistered.compareAndSet(false, true)) {
            val added = runCatching {
                Shizuku.addBinderDeadListener(binderDeadListener)
                true
            }.getOrDefault(false)
            if (!added) {
                binderDeadListenerRegistered.set(false)
            }
        }
    }

    private fun unregisterBinderDeadListener() {
        if (binderDeadListenerRegistered.compareAndSet(true, false)) {
            runCatching { Shizuku.removeBinderDeadListener(binderDeadListener) }
        }
    }

    // region Shizuku availability & lifecycle

    fun isShizukuBinderAlive(): Boolean = try {
        Shizuku.pingBinder()
    } catch (t: Throwable) {
        false
    }

    fun hasShizukuPermission(): Boolean = try {
        isShizukuBinderAlive() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (t: Throwable) {
        false
    }

    fun requestShizukuPermission(requestCode: Int = DEFAULT_PERMISSION_REQUEST_CODE) {
        if (!isShizukuBinderAlive()) return
        try {
            Shizuku.requestPermission(requestCode)
        } catch (_: Throwable) {
            // Shizuku binder died between the liveness check and the request.
        }
    }

    fun unbind() {
        val activeId = activeAllocation?.displayId
        val svc = currentLiveService()
        invalidateDeadService()
        unregisterBinderDeadListener()
        ipcScope.coroutineContext.cancelChildren()
        if (activeId != null && svc != null && !closed.get()) {
            // Release on IO thread so unbind() called from Service.onDestroy() on Main never blocks.
            ipcScope.launch {
                runCatching { svc.releaseVirtualDisplay(activeId) }
                runCatching { Shizuku.unbindUserService(userServiceArgs, serviceConnection, true) }
            }
        } else {
            runCatching { Shizuku.unbindUserService(userServiceArgs, serviceConnection, true) }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val activeId = activeAllocation?.displayId
        val svc = currentLiveService()
        invalidateDeadService()
        unregisterBinderDeadListener()
        ipcScope.cancel()
        if (activeId != null && svc != null) {
            runCatching { svc.releaseVirtualDisplay(activeId) }
        }
        runCatching { Shizuku.unbindUserService(userServiceArgs, serviceConnection, true) }
    }

    override suspend fun isAvailable(): Boolean = isShizukuBinderAlive() && hasShizukuPermission()

    private fun invalidateDeadService() {
        synchronized(connectionLock) {
            unlinkBoundBinderLocked()
            userService = null
            activeAllocation = null
            targetDisplayId = VirtualDisplayCapableController.DEFAULT_DISPLAY_ID
            pendingConnection?.let { waiter ->
                if (!waiter.isCompleted) waiter.complete(null)
            }
            pendingConnection = null
        }
    }

    private fun unlinkBoundBinderLocked() {
        val currentBinder = boundBinder
        boundBinder = null
        if (currentBinder != null) {
            runCatching { currentBinder.unlinkToDeath(deathRecipient, 0) }
        }
    }

    private fun currentLiveService(): IShizukuAutomationService? {
        val existing = userService ?: return null
        val alive = runCatching {
            val binder = existing.asBinder()
            binder != null && binder.isBinderAlive && binder.pingBinder()
        }.getOrDefault(false)
        if (!alive) {
            invalidateDeadService()
            return null
        }
        return existing
    }

    private suspend fun obtainUserService(): IShizukuAutomationService? {
        if (closed.get()) return null
        currentLiveService()?.let { return it }
        if (!isShizukuBinderAlive() || !hasShizukuPermission()) return null
        registerBinderDeadListenerIfNeeded()
        return bindMutex.withLock {
            if (closed.get()) return@withLock null
            currentLiveService()?.let { return@withLock it }
            if (!isShizukuBinderAlive() || !hasShizukuPermission()) return@withLock null

            val waiter = CompletableDeferred<IShizukuAutomationService?>()
            synchronized(connectionLock) { pendingConnection = waiter }
            try {
                Shizuku.bindUserService(userServiceArgs, serviceConnection)
                val bound = withTimeoutOrNull(BIND_TIMEOUT_MS) { waiter.await() }
                if (bound == null) {
                    invalidateDeadService()
                    runCatching { Shizuku.unbindUserService(userServiceArgs, serviceConnection, true) }
                }
                bound
            } catch (e: CancellationException) {
                withContext(NonCancellable) {
                    invalidateDeadService()
                    runCatching { Shizuku.unbindUserService(userServiceArgs, serviceConnection, true) }
                }
                throw e
            } catch (t: Throwable) {
                invalidateDeadService()
                null
            } finally {
                synchronized(connectionLock) {
                    if (pendingConnection === waiter) pendingConnection = null
                }
            }
        }
    }

    private suspend fun <T> runCancellableIpc(
        fallback: T,
        timeoutMs: Long = DEFAULT_IPC_TIMEOUT_MS,
        onAbandonedResult: ((T) -> Unit)? = null,
        block: () -> T,
    ): T {
        if (closed.get()) return fallback
        val timedResult = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<T> { continuation ->
                val job = ipcScope.launch {
                    val outcome = try {
                        block()
                    } catch (e: DeadObjectException) {
                        invalidateDeadService()
                        fallback
                    } catch (e: RemoteException) {
                        // Do NOT invalidate a healthy UserService on non-fatal RemoteExceptions
                        // such as TransactionTooLargeException.
                        fallback
                    } catch (t: Throwable) {
                        fallback
                    }
                    if (continuation.isActive) {
                        continuation.resume(outcome)
                    } else if (onAbandonedResult != null) {
                        runCatching { onAbandonedResult(outcome) }
                    }
                }
                continuation.invokeOnCancellation {
                    job.cancel()
                }
            }
        }
        return timedResult ?: fallback
    }

    // endregion

    // region VirtualDisplayCapableController

    override suspend fun ensureVirtualDisplay(
        name: String,
        width: Int,
        height: Int,
        densityDpi: Int,
    ): VirtualDisplayCreateResult = virtualDisplayMutex.withLock {
        val existing = activeAllocation
        if (existing != null && currentLiveService() != null) {
            targetDisplayId = existing.displayId
            return@withLock VirtualDisplayCreateResult.Created(existing)
        }
        if (!isShizukuBinderAlive()) {
            return@withLock VirtualDisplayCreateResult.Unavailable("Shizuku 服务未运行")
        }
        if (!hasShizukuPermission()) {
            return@withLock VirtualDisplayCreateResult.Unavailable("Shizuku 尚未授权")
        }
        val service = obtainUserService()
            ?: return@withLock VirtualDisplayCreateResult.Unavailable("Shizuku UserService 绑定超时或失败")

        val (clampedWidth, clampedHeight, clampedDpi) =
            ShizukuAutomationUserService.clampVirtualDisplaySpec(width, height, densityDpi)

        val displayId = runCancellableIpc(
            fallback = -1,
            timeoutMs = CREATE_VD_TIMEOUT_MS,
            onAbandonedResult = { orphanedDisplayId ->
                if (orphanedDisplayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID) {
                    runCatching { service.releaseVirtualDisplay(orphanedDisplayId) }
                }
            },
        ) {
            service.createVirtualDisplay(name, clampedWidth, clampedHeight, clampedDpi)
        }
        if (displayId <= VirtualDisplayCapableController.DEFAULT_DISPLAY_ID) {
            val detail = runCancellableIpc(null) { service.getLastVirtualDisplayError() }
                ?.takeIf { it.isNotBlank() }
                ?: "当前系统或 ROM 限制创建虚拟屏"
            activeAllocation = null
            targetDisplayId = VirtualDisplayCapableController.DEFAULT_DISPLAY_ID
            return@withLock VirtualDisplayCreateResult.Unavailable(detail)
        }

        val allocation = VirtualDisplayAllocation(
            displayId = displayId,
            width = clampedWidth,
            height = clampedHeight,
            densityDpi = clampedDpi,
        )
        activeAllocation = allocation
        targetDisplayId = displayId
        VirtualDisplayCreateResult.Created(allocation)
    }

    override suspend fun releaseVirtualDisplay(): Boolean = withContext(NonCancellable) {
        virtualDisplayMutex.withLock {
            val allocation = activeAllocation
            activeAllocation = null
            targetDisplayId = VirtualDisplayCapableController.DEFAULT_DISPLAY_ID
            if (allocation == null) return@withLock false
            val service = currentLiveService() ?: return@withLock false
            runCancellableIpc(false) { service.releaseVirtualDisplay(allocation.displayId) }
        }
    }

    override fun activeVirtualDisplayId(): Int? = activeAllocation?.displayId

    override suspend fun setTargetDisplayId(displayId: Int) {
        targetDisplayId = displayId.coerceAtLeast(VirtualDisplayCapableController.DEFAULT_DISPLAY_ID)
    }

    override fun resetTargetDisplayIdImmediate() {
        targetDisplayId = VirtualDisplayCapableController.DEFAULT_DISPLAY_ID
    }

    override fun requestReleaseVirtualDisplayAsync() {
        targetDisplayId = VirtualDisplayCapableController.DEFAULT_DISPLAY_ID
        if (activeAllocation == null || closed.get()) return
        ipcScope.launch {
            runCatching { releaseVirtualDisplay() }
        }
    }

    override suspend fun bringAppToMainDisplay(packageName: String): ActionResult {
        if (packageName.isBlank()) return ActionResult.Failure("包名不能为空")
        val service = obtainUserService()
        if (service != null) {
            val moved = runCancellableIpc(false) { service.bringAppToMainDisplay(packageName) }
            if (moved) {
                return ActionResult.Success
            }
        }
        val fallback = accessibilityFallback
        val fallbackAvailable = if (fallback != null) {
            try {
                fallback.isAvailable()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                false
            }
        } else {
            false
        }
        if (fallbackAvailable) {
            return fallback!!.openApp(packageName)
        }
        return ActionResult.Failure("无法将应用 $packageName 切回主屏")
    }

    override suspend fun captureDisplayPreviewJpeg(displayId: Int): ByteArray? {
        if (displayId <= VirtualDisplayCapableController.DEFAULT_DISPLAY_ID) return null
        val service = obtainUserService() ?: return null
        val pngBytes = runCancellableIpc(null) { readScreenshotBytesFromService(service, displayId) }
            ?: return null
        if (pngBytes.isEmpty()) return null
        return withContext(Dispatchers.Default) {
            val result = decodeAndCompressScreenshot(
                pngBytes = pngBytes,
                maxLongEdgePx = PREVIEW_MAX_LONG_EDGE_PX,
                jpegQuality = PREVIEW_JPEG_QUALITY,
                checkSecureBlank = false,
            )
            (result as? ScreenshotResult.Success)?.imageBytes
        }
    }

    // endregion

    // region DeviceController implementation

    override suspend fun getDisplaySize(): Pair<Int, Int> {
        val currentDisplay = targetDisplayId
        val alloc = activeAllocation
        if (currentDisplay > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID &&
            alloc != null &&
            alloc.displayId == currentDisplay
        ) {
            return alloc.width to alloc.height
        }
        val wm = try {
            context.getSystemService(WindowManager::class.java)
        } catch (t: Throwable) {
            null
        }
        val bounds = try {
            wm?.currentWindowMetrics?.bounds
        } catch (t: Throwable) {
            null
        } ?: try {
            wm?.maximumWindowMetrics?.bounds
        } catch (t: Throwable) {
            null
        }
        if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
            return bounds.width() to bounds.height()
        }
        val displayMode = try {
            context.getSystemService(DisplayManager::class.java)
                ?.getDisplay(Display.DEFAULT_DISPLAY)
                ?.mode
        } catch (t: Throwable) {
            null
        }
        if (displayMode != null && displayMode.physicalWidth > 0 && displayMode.physicalHeight > 0) {
            return displayMode.physicalWidth to displayMode.physicalHeight
        }
        val metrics = Resources.getSystem().displayMetrics
        return metrics.widthPixels to metrics.heightPixels
    }

    override suspend fun getForegroundApp(): ForegroundAppInfo? =
        getForegroundApp(includeOwnApp = false)

    override suspend fun getForegroundApp(includeOwnApp: Boolean): ForegroundAppInfo? {
        val displayId = targetDisplayId
        val fallback = accessibilityFallback
        if (fallback != null) {
            val fallbackAvailable = try {
                fallback.isAvailable()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                false
            }
            if (fallbackAvailable) {
                val foreground = try {
                    if (displayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID) {
                        fallback.getForegroundAppForDisplay(displayId, includeOwnApp)
                    } else {
                        fallback.getForegroundApp(includeOwnApp)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    null
                }
                if (foreground != null) return foreground
            }
        }

        val service = obtainUserService()
        val component = if (service != null) {
            runCancellableIpc(null) {
                if (displayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID) {
                    service.getForegroundComponentForDisplay(displayId)
                } else {
                    service.getForegroundComponent()
                }
            }?.trim()?.takeIf { it.contains('/') }
        } else {
            null
        }
        if (component != null) {
            val pkg = component.substringBefore('/').trim()
            if (pkg.isNotEmpty() && (includeOwnApp || pkg != context.packageName)) {
                return ForegroundAppInfo(
                    packageName = pkg,
                    appName = resolveAppLabel(pkg),
                    activityName = component,
                )
            }
        }

        if (displayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID) {
            // Never return main-screen cached foreground app when querying a virtual display.
            return null
        }

        if (!AccessibilityServiceHolder.isConnected.value) return null
        val cached = AccessibilityServiceHolder.lastForegroundApp.value ?: return null
        if (!includeOwnApp && cached.packageName == context.packageName) return null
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

    override suspend fun dumpUiNodes(includeOwnApp: Boolean): List<RawUiNode> {
        val displayId = targetDisplayId
        val fallback = accessibilityFallback
        if (fallback != null) {
            val fallbackAvailable = try {
                fallback.isAvailable()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                false
            }
            if (fallbackAvailable) {
                val nodes = try {
                    if (displayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID) {
                        fallback.dumpUiNodesForDisplay(displayId, includeOwnApp)
                    } else {
                        fallback.dumpUiNodes(includeOwnApp)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    emptyList()
                }
                if (nodes.isNotEmpty()) return nodes
            }
        }

        val service = obtainUserService() ?: return emptyList()
        val xml = runCancellableIpc(null, timeoutMs = UI_DUMP_IPC_TIMEOUT_MS) {
            readUiHierarchyXmlFromService(service, displayId)
        }
        if (xml.isNullOrBlank()) return emptyList()
        val ownPackage = context.packageName
        return withContext(Dispatchers.Default) {
            try {
                val parsed = UiAutomatorXmlParser.parse(xml)
                if (includeOwnApp) parsed else parsed.filterNot { it.packageName == ownPackage }
            } catch (t: Throwable) {
                emptyList()
            }
        }
    }

    override suspend fun takeScreenshot(): ScreenshotResult {
        val displayId = targetDisplayId
        if (displayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID &&
            activeAllocation?.displayId != displayId
        ) {
            return ScreenshotResult.Error("Shizuku 虚拟屏会话已失效")
        }
        val captureBlock: suspend () -> ScreenshotResult = {
            val service = obtainUserService()
                ?: ScreenshotResult.Error("Shizuku 用户服务未连接").let { return@let it }
            if (service is ScreenshotResult) {
                service
            } else {
                val svc = service as IShizukuAutomationService
                val pngBytes = runCancellableIpc(null, timeoutMs = SCREENSHOT_IPC_TIMEOUT_MS) {
                    readScreenshotBytesFromService(svc, displayId)
                }
                when {
                    pngBytes == null -> ScreenshotResult.Error("Shizuku 截屏失败：未返回数据")
                    pngBytes.isEmpty() -> ScreenshotResult.SecureScreenBlocked
                    else -> {
                        val decoded = withContext(Dispatchers.Default) {
                            decodeAndCompressScreenshot(pngBytes)
                        }
                        if (decoded is ScreenshotResult.SecureScreenBlocked &&
                            displayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID
                        ) {
                            // A freshly created virtual display with no launched activity renders
                            // all-black before first draw; avoid false FLAG_SECURE takeover.
                            val fg = runCancellableIpc(null) { svc.getForegroundComponentForDisplay(displayId) }
                            if (fg.isNullOrBlank()) {
                                ScreenshotResult.Error("虚拟屏尚未渲染应用首帧")
                            } else {
                                decoded
                            }
                        } else {
                            decoded
                        }
                    }
                }
            }
        }
        return if (displayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID) {
            // Virtual display is isolated from Display 0; no need to hide the main-screen overlay.
            captureBlock()
        } else {
            overlayAvoidance.withHiddenForAction { captureBlock() }
        }
    }

    override suspend fun click(x: Int, y: Int): ActionResult {
        val displayId = targetDisplayId
        return runShellAction("click", displayId) { service ->
            if (displayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID) {
                service.tapOnDisplay(displayId, x, y)
            } else {
                service.tap(x, y)
            }
        }
    }

    override suspend fun longPress(x: Int, y: Int, durationMs: Long): ActionResult {
        val displayId = targetDisplayId
        val duration = durationMs.coerceAtLeast(1L)
        return runShellAction("longPress", displayId) { service ->
            if (displayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID) {
                service.longPressOnDisplay(displayId, x, y, duration)
            } else {
                service.longPress(x, y, duration)
            }
        }
    }

    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult {
        val displayId = targetDisplayId
        val duration = durationMs.coerceAtLeast(1L)
        return runShellAction("swipe", displayId) { service ->
            if (displayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID) {
                service.swipeOnDisplay(displayId, x1, y1, x2, y2, duration)
            } else {
                service.swipe(x1, y1, x2, y2, duration)
            }
        }
    }

    override suspend fun inputText(text: String, targetNodeKey: String?, submit: Boolean): ActionResult {
        if (text.isEmpty()) return ActionResult.Failure("输入文本不能为空")
        val displayId = targetDisplayId
        if (displayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID &&
            activeAllocation?.displayId != displayId
        ) {
            return ActionResult.Failure("Shizuku 虚拟屏会话已失效")
        }
        val fallback = accessibilityFallback
        if (displayId <= VirtualDisplayCapableController.DEFAULT_DISPLAY_ID &&
            fallback != null &&
            targetNodeKey != null
        ) {
            val fallbackAvailable = try {
                fallback.isAvailable()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                false
            }
            if (fallbackAvailable) {
                val delegated = try {
                    fallback.inputText(text, targetNodeKey, submit)
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    null
                }
                if (delegated is ActionResult.Success) return delegated
            }
        }

        val service = obtainUserService()
            ?: return ActionResult.Failure("Shizuku 用户服务未连接")
        return try {
            val inputOk = if (isPureAsciiText(text)) {
                runCancellableIpc(false) {
                    if (displayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID) {
                        service.inputTextAsciiOnDisplay(displayId, text)
                    } else {
                        service.inputTextAscii(text)
                    }
                }
            } else {
                pasteViaClipboard(service, displayId, text)
            }
            if (!inputOk) return ActionResult.Failure("Shizuku 文本输入失败")
            if (submit) {
                val enterOk = runCancellableIpc(false) {
                    if (displayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID) {
                        service.pressKeyCodeOnDisplay(displayId, KEYCODE_ENTER)
                    } else {
                        service.pressKeyCode(KEYCODE_ENTER)
                    }
                }
                if (!enterOk) return ActionResult.Failure("文本已输入，但 Shizuku 发送回车键失败")
            }
            waitForUiStable()
            ActionResult.Success
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            ActionResult.Failure("Shizuku 文本输入异常: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    override suspend fun pressKey(key: SystemKey): ActionResult {
        val displayId = targetDisplayId
        if (displayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID &&
            activeAllocation?.displayId != displayId
        ) {
            return ActionResult.Failure("Shizuku 虚拟屏会话已失效")
        }
        val keyCode = when (key) {
            SystemKey.BACK -> KEYCODE_BACK
            SystemKey.HOME -> KEYCODE_HOME
            SystemKey.RECENTS -> KEYCODE_APP_SWITCH
        }
        val service = obtainUserService()
        if (service == null) {
            if (displayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID) {
                return ActionResult.Failure("Shizuku 用户服务未连接")
            }
            return accessibilityFallback?.pressKey(key) ?: ActionResult.Failure("Shizuku 用户服务未连接")
        }
        val executed = runCancellableIpc(false) {
            if (displayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID) {
                service.pressKeyCodeOnDisplay(displayId, keyCode)
            } else {
                service.pressKeyCode(keyCode)
            }
        }
        if (executed) {
            waitForUiStable()
            return ActionResult.Success
        }
        if (displayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID) {
            return ActionResult.Failure("Shizuku 虚拟屏按键执行失败: $key")
        }
        return accessibilityFallback?.pressKey(key) ?: ActionResult.Failure("Shizuku 按键执行失败: $key")
    }

    override suspend fun openApp(packageName: String): ActionResult {
        if (packageName.isBlank()) return ActionResult.Failure("包名不能为空")
        val displayId = targetDisplayId
        if (displayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID &&
            activeAllocation?.displayId != displayId
        ) {
            return ActionResult.Failure("Shizuku 虚拟屏会话已失效")
        }
        val service = obtainUserService()
        if (service != null) {
            val started = runCancellableIpc(false) {
                if (displayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID) {
                    service.startAppOnDisplay(displayId, packageName)
                } else {
                    service.startApp(packageName)
                }
            }
            if (started) {
                waitForUiStable(minDelayMs = OPEN_APP_MIN_DELAY_MS)
                return ActionResult.Success
            }
        }
        if (displayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID) {
            return ActionResult.Failure("Shizuku 虚拟屏启动应用失败: $packageName")
        }
        val fallback = accessibilityFallback
        if (fallback != null) {
            val fallbackAvailable = try {
                fallback.isAvailable()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                false
            }
            if (fallbackAvailable) return fallback.openApp(packageName)
        }
        return ActionResult.Failure("Shizuku 启动应用失败: $packageName")
    }

    override suspend fun openUrl(url: String): ActionResult {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty()) return ActionResult.Failure("URL 不能为空")
        val displayId = targetDisplayId
        if (displayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID &&
            activeAllocation?.displayId != displayId
        ) {
            return ActionResult.Failure("Shizuku 虚拟屏会话已失效")
        }
        val service = obtainUserService()
        if (service != null) {
            val opened = runCancellableIpc(false) {
                service.openUrlOnDisplay(displayId, cleanUrl)
            }
            if (opened) {
                waitForUiStable(minDelayMs = OPEN_APP_MIN_DELAY_MS)
                return ActionResult.Success
            }
        }
        if (displayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID) {
            return ActionResult.Failure("Shizuku 虚拟屏打开链接失败: $cleanUrl")
        }
        val fallback = accessibilityFallback
        if (fallback != null) {
            val fallbackAvailable = try {
                fallback.isAvailable()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                false
            }
            if (fallbackAvailable) return fallback.openUrl(cleanUrl)
        }
        return ActionResult.Failure("Shizuku 打开链接失败: $cleanUrl")
    }

    override suspend fun waitForUiStable(minDelayMs: Long, quietWindowMs: Long, maxTimeoutMs: Long) {
        if (targetDisplayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID) {
            // Virtual display transitions do not always deliver main-screen accessibility timestamps.
            delay(minDelayMs.coerceIn(250L, 1200L))
            return
        }
        stabilityWaiter.waitForStable(
            lastEventTimestamp = AccessibilityServiceHolder.lastUiChangeTimestampMs,
            minDelayMs = minDelayMs,
            quietWindowMs = quietWindowMs,
            maxTimeoutMs = maxTimeoutMs,
        )
    }

    // endregion

    // region Helpers

    private fun readUiHierarchyXmlFromService(
        service: IShizukuAutomationService,
        displayId: Int,
    ): String? {
        val pfd: ParcelFileDescriptor? = try {
            service.dumpUiHierarchyPfdForDisplay(displayId)
        } catch (e: DeadObjectException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        if (pfd != null) {
            return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                input.readBytes().toString(Charsets.UTF_8)
            }
        }
        if (displayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID) {
            return null
        }
        return service.dumpUiHierarchyXml()
    }

    private fun readScreenshotBytesFromService(
        service: IShizukuAutomationService,
        displayId: Int,
    ): ByteArray? {
        val pfd: ParcelFileDescriptor? = try {
            if (displayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID) {
                service.takeScreenshotPfdForDisplay(displayId)
            } else {
                service.takeScreenshotPfd()
            }
        } catch (e: DeadObjectException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        if (pfd != null) {
            return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                input.readBytes()
            }
        }
        if (displayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID) {
            return null
        }
        return service.takeScreenshotPng()
    }

    private suspend fun runShellAction(
        actionName: String,
        displayId: Int,
        action: (IShizukuAutomationService) -> Boolean,
    ): ActionResult {
        if (displayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID &&
            activeAllocation?.displayId != displayId
        ) {
            return ActionResult.Failure("Shizuku 虚拟屏会话已失效")
        }
        val service = obtainUserService()
            ?: return ActionResult.Failure("Shizuku 用户服务未连接")
        val executed = if (displayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID) {
            runCancellableIpc(false) { action(service) }
        } else {
            overlayAvoidance.withHiddenForAction {
                runCancellableIpc(false) { action(service) }
            }
        }
        if (!executed) return ActionResult.Failure("Shizuku $actionName 执行失败")
        waitForUiStable()
        return ActionResult.Success
    }

    private fun isPureAsciiText(text: String): Boolean {
        if (text.isEmpty() || text.contains("%s")) return false
        return text.all { it.code in ASCII_PRINTABLE_MIN..ASCII_PRINTABLE_MAX }
    }

    private suspend fun pasteViaClipboard(
        service: IShizukuAutomationService,
        displayId: Int,
        text: String,
    ): Boolean {
        val (clipboardWritten, previousClip) = setClipboardOnMain(text)
        if (!clipboardWritten) return false
        var pasted = false
        return try {
            delay(CLIPBOARD_SETTLE_DELAY_MS)
            pasted = runCancellableIpc(false) {
                if (displayId > VirtualDisplayCapableController.DEFAULT_DISPLAY_ID) {
                    service.pressKeyCodeOnDisplay(displayId, KEYCODE_PASTE)
                } else {
                    service.pressKeyCode(KEYCODE_PASTE)
                }
            }
            pasted
        } finally {
            if (previousClip != null) {
                withContext(NonCancellable) {
                    if (pasted) {
                        delay(CLIPBOARD_RESTORE_DELAY_MS)
                    }
                    withContext(Dispatchers.Main.immediate) {
                        runCatching {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            clipboard?.setPrimaryClip(previousClip)
                        }
                    }
                }
            }
        }
    }

    private suspend fun setClipboardOnMain(text: String): Pair<Boolean, ClipData?> =
        withContext(Dispatchers.Main.immediate) {
            try {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                if (clipboard == null) {
                    false to null
                } else {
                    val saved = runCatching { clipboard.primaryClip }.getOrNull()
                    clipboard.setPrimaryClip(ClipData.newPlainText(CLIP_LABEL, text))
                    true to saved
                }
            } catch (t: Throwable) {
                false to null
            }
        }

    private fun decodeAndCompressScreenshot(
        pngBytes: ByteArray,
        maxLongEdgePx: Int = MAX_SCREENSHOT_LONG_EDGE_PX,
        jpegQuality: Int = SHIZUKU_SCREENSHOT_JPEG_QUALITY,
        checkSecureBlank: Boolean = true,
    ): ScreenshotResult {
        var decodedBitmap: Bitmap? = null
        var scaledBitmap: Bitmap? = null
        try {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size, boundsOpts)
            val sampleSize = BitmapDownsampleCalculator.calculateInSampleSize(
                srcWidth = boundsOpts.outWidth,
                srcHeight = boundsOpts.outHeight,
                maxLongEdgePx = maxLongEdgePx,
            )
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bitmap = BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size, decodeOpts)
                ?: return ScreenshotResult.Error("Shizuku 截屏解码失败")
            decodedBitmap = bitmap

            if (checkSecureBlank) {
                val looksSecure = ScreenshotSecurityDetector.isBlankOrSecurePixels(bitmap.width, bitmap.height) { x, y ->
                    bitmap.getPixel(x, y)
                }
                if (looksSecure) {
                    return ScreenshotResult.SecureScreenBlocked
                }
            }

            val targetBitmap = if (max(bitmap.width, bitmap.height) > maxLongEdgePx) {
                val (scaledW, scaledH) = SomCoordinateMapper.scaleForSom(
                    originalWidth = bitmap.width,
                    originalHeight = bitmap.height,
                    maxLongEdgePx = maxLongEdgePx,
                )
                val scaled = Bitmap.createScaledBitmap(bitmap, scaledW, scaledH, true)
                scaledBitmap = scaled
                if (scaled !== bitmap) {
                    runCatching { bitmap.recycle() }
                    decodedBitmap = null
                }
                scaled
            } else {
                bitmap
            }

            val bytes = ByteArrayOutputStream().use { out ->
                val compressed = targetBitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality, out)
                if (!compressed) return ScreenshotResult.Error("Shizuku 截屏压缩失败")
                out.toByteArray()
            }
            if (bytes.isEmpty()) return ScreenshotResult.Error("Shizuku 截屏压缩结果为空")
            return ScreenshotResult.Success(
                width = targetBitmap.width,
                height = targetBitmap.height,
                imageBytes = bytes,
                mimeType = JPEG_MIME_TYPE,
            )
        } catch (t: Throwable) {
            return ScreenshotResult.Error("Shizuku 截屏处理异常: ${t.message ?: t.javaClass.simpleName}")
        } finally {
            runCatching { decodedBitmap?.recycle() }
            runCatching { scaledBitmap?.recycle() }
        }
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

    companion object {
        private const val USER_SERVICE_VERSION = 5
        private const val BIND_TIMEOUT_MS = 5_000L
        private const val DEFAULT_IPC_TIMEOUT_MS = 18_000L
        private const val SCREENSHOT_IPC_TIMEOUT_MS = 20_000L
        private const val UI_DUMP_IPC_TIMEOUT_MS = 24_000L
        private const val CREATE_VD_TIMEOUT_MS = 10_000L
        private const val CLIPBOARD_SETTLE_DELAY_MS = 60L
        private const val CLIPBOARD_RESTORE_DELAY_MS = 150L
        private const val DEFAULT_PERMISSION_REQUEST_CODE = 1001
        private const val SHIZUKU_SCREENSHOT_JPEG_QUALITY = 85
        private const val MAX_SCREENSHOT_LONG_EDGE_PX = 1440
        private const val PREVIEW_MAX_LONG_EDGE_PX = 720
        private const val PREVIEW_JPEG_QUALITY = 68
        private const val OPEN_APP_MIN_DELAY_MS = 600L
        private const val JPEG_MIME_TYPE = "image/jpeg"
        private const val CLIP_LABEL = "mobile_agent_input"
        private const val ASCII_PRINTABLE_MIN = 0x20
        private const val ASCII_PRINTABLE_MAX = 0x7E
        private const val KEYCODE_HOME = 3
        private const val KEYCODE_BACK = 4
        private const val KEYCODE_ENTER = 66
        private const val KEYCODE_APP_SWITCH = 187
        private const val KEYCODE_PASTE = 279
    }
}
