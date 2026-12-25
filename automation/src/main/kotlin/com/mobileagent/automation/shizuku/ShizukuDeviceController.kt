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
import android.os.DeadObjectException
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.view.WindowManager
import com.mobileagent.automation.ActionResult
import com.mobileagent.automation.ControllerBackend
import com.mobileagent.automation.DeviceController
import com.mobileagent.automation.NoOpOverlayAvoidanceController
import com.mobileagent.automation.OverlayAvoidanceController
import com.mobileagent.automation.ScreenshotResult
import com.mobileagent.automation.SystemKey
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.max

/**
 * Optional high-privilege [DeviceController] backend that drives a shell-uid Shizuku UserService
 * ([ShizukuAutomationUserService]). When an [AccessibilityDeviceController] is supplied it is
 * reused for faster foreground/tree operations and for targeted text input.
 */
class ShizukuDeviceController(
    private val context: Context,
    private val overlayAvoidance: OverlayAvoidanceController = NoOpOverlayAvoidanceController,
    private val accessibilityFallback: AccessibilityDeviceController? = null,
    private val stabilityWaiter: UiStabilityWaiter = UiStabilityWaiter(),
) : DeviceController {
    override val backendType: ControllerBackend = ControllerBackend.SHIZUKU

    private val userServiceArgs: Shizuku.UserServiceArgs = Shizuku.UserServiceArgs(
        ComponentName(context, ShizukuAutomationUserService::class.java),
    ).daemon(false).processNameSuffix("automation").debuggable(false).version(USER_SERVICE_VERSION)

    private val ipcScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val bindMutex = Mutex()
    private val connectionLock = Any()

    @Volatile
    private var userService: IShizukuAutomationService? = null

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
        runCatching { Shizuku.addBinderDeadListener(binderDeadListener) }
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
            // Shizuku binder died between the liveness check and the request; nothing else to do.
        }
    }

    /**
     * Releases the bound UserService. Safe to call repeatedly (e.g. from a service's onDestroy).
     */
    fun unbind() {
        invalidateDeadService()
        try {
            Shizuku.unbindUserService(userServiceArgs, serviceConnection, true)
        } catch (_: Throwable) {
            // Shizuku is not running or was already unbound.
        }
    }

    override suspend fun isAvailable(): Boolean = isShizukuBinderAlive() && hasShizukuPermission()

    private fun invalidateDeadService() {
        synchronized(connectionLock) {
            unlinkBoundBinderLocked()
            userService = null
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
        currentLiveService()?.let { return it }
        if (!isShizukuBinderAlive() || !hasShizukuPermission()) return null
        return bindMutex.withLock {
            currentLiveService()?.let { return@withLock it }
            if (!isShizukuBinderAlive() || !hasShizukuPermission()) return@withLock null

            val waiter = CompletableDeferred<IShizukuAutomationService?>()
            synchronized(connectionLock) { pendingConnection = waiter }
            try {
                Shizuku.bindUserService(userServiceArgs, serviceConnection)
                val bound = withTimeoutOrNull(BIND_TIMEOUT_MS) { waiter.await() }
                if (bound == null) {
                    // Timed out or the service died while connecting: release the half-open binding.
                    runCatching { Shizuku.unbindUserService(userServiceArgs, serviceConnection, true) }
                }
                bound
            } catch (e: CancellationException) {
                withContext(NonCancellable) {
                    runCatching { Shizuku.unbindUserService(userServiceArgs, serviceConnection, true) }
                }
                throw e
            } catch (t: Throwable) {
                null
            } finally {
                synchronized(connectionLock) {
                    if (pendingConnection === waiter) pendingConnection = null
                }
            }
        }
    }

    /**
     * Executes a blocking Binder IPC call in a cancellable wrapper so Emergency Stop immediately
     * cancels waiting coroutines (and restores overlay visibility in `finally`) instead of blocking
     * for 15-20s on a hung shell command.
     */
    private suspend fun <T> runCancellableIpc(
        fallback: T,
        block: () -> T,
    ): T = suspendCancellableCoroutine { continuation ->
        val job = ipcScope.launch {
            val outcome = try {
                block()
            } catch (e: DeadObjectException) {
                invalidateDeadService()
                fallback
            } catch (e: RemoteException) {
                invalidateDeadService()
                fallback
            } catch (t: Throwable) {
                fallback
            }
            if (continuation.isActive) {
                continuation.resume(outcome)
            }
        }
        continuation.invokeOnCancellation {
            job.cancel()
        }
    }

    // endregion

    // region DeviceController implementation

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
                    fallback.getForegroundApp(includeOwnApp)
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
            runCancellableIpc(null) { service.getForegroundComponent() }
                ?.trim()
                ?.takeIf { it.contains('/') }
        } else {
            null
        }
        if (component != null) {
            val pkg = component.substringBefore('/').trim()
            if (pkg.isNotEmpty()) {
                return ForegroundAppInfo(
                    packageName = pkg,
                    appName = resolveAppLabel(pkg),
                    activityName = component,
                )
            }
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

    override suspend fun dumpUiNodes(includeOwnApp: Boolean): List<RawUiNode> {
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
                    fallback.dumpUiNodes(includeOwnApp)
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    emptyList()
                }
                if (nodes.isNotEmpty()) return nodes
            }
        }

        val service = obtainUserService() ?: return emptyList()
        val xml = runCancellableIpc(null) { service.dumpUiHierarchyXml() }
        if (xml.isNullOrBlank()) return emptyList()
        return withContext(Dispatchers.Default) {
            try {
                UiAutomatorXmlParser.parse(xml)
            } catch (t: Throwable) {
                emptyList()
            }
        }
    }

    override suspend fun takeScreenshot(): ScreenshotResult = overlayAvoidance.withHiddenForAction {
        val service = obtainUserService()
            ?: return@withHiddenForAction ScreenshotResult.Error("Shizuku 用户服务未连接")
        val pngBytes = runCancellableIpc(null) { readScreenshotBytesFromService(service) }
            ?: return@withHiddenForAction ScreenshotResult.Error("Shizuku 截屏失败：未返回数据")
        if (pngBytes.isEmpty()) return@withHiddenForAction ScreenshotResult.SecureScreenBlocked
        withContext(Dispatchers.Default) { decodeAndCompressScreenshot(pngBytes) }
    }

    override suspend fun click(x: Int, y: Int): ActionResult =
        runShellAction("click") { service -> service.tap(x, y) }

    override suspend fun longPress(x: Int, y: Int, durationMs: Long): ActionResult =
        runShellAction("longPress") { service -> service.longPress(x, y, durationMs.coerceAtLeast(1L)) }

    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult =
        runShellAction("swipe") { service ->
            service.swipe(x1, y1, x2, y2, durationMs.coerceAtLeast(1L))
        }

    override suspend fun inputText(text: String, targetNodeKey: String?, submit: Boolean): ActionResult {
        val fallback = accessibilityFallback
        if (fallback != null && targetNodeKey != null) {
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
                runCancellableIpc(false) { service.inputTextAscii(text) }
            } else {
                // Unicode text cannot be sent through `input text`; write the clipboard and paste.
                val clipboardOk = setClipboardOnMain(text)
                clipboardOk && runCancellableIpc(false) { service.pressKeyCode(KEYCODE_PASTE) }
            }
            if (!inputOk) return ActionResult.Failure("Shizuku 文本输入失败")
            if (submit) {
                val enterOk = runCancellableIpc(false) { service.pressKeyCode(KEYCODE_ENTER) }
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
        val keyCode = when (key) {
            SystemKey.BACK -> KEYCODE_BACK
            SystemKey.HOME -> KEYCODE_HOME
            SystemKey.RECENTS -> KEYCODE_APP_SWITCH
        }
        val service = obtainUserService()
        if (service == null) {
            return accessibilityFallback?.pressKey(key) ?: ActionResult.Failure("Shizuku 用户服务未连接")
        }
        val executed = runCancellableIpc(false) { service.pressKeyCode(keyCode) }
        if (executed) {
            waitForUiStable()
            return ActionResult.Success
        }
        return accessibilityFallback?.pressKey(key) ?: ActionResult.Failure("Shizuku 按键执行失败: $key")
    }

    override suspend fun openApp(packageName: String): ActionResult {
        if (packageName.isBlank()) return ActionResult.Failure("包名不能为空")
        val service = obtainUserService()
        if (service != null) {
            val started = runCancellableIpc(false) { service.startApp(packageName) }
            if (started) {
                waitForUiStable(minDelayMs = OPEN_APP_MIN_DELAY_MS)
                return ActionResult.Success
            }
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

    override suspend fun waitForUiStable(minDelayMs: Long, quietWindowMs: Long, maxTimeoutMs: Long) {
        stabilityWaiter.waitForStable(
            lastEventTimestamp = AccessibilityServiceHolder.lastUiChangeTimestampMs,
            minDelayMs = minDelayMs,
            quietWindowMs = quietWindowMs,
            maxTimeoutMs = maxTimeoutMs,
        )
    }

    // endregion

    // region Helpers

    private fun readScreenshotBytesFromService(service: IShizukuAutomationService): ByteArray? {
        // Prefer ParcelFileDescriptor transfer to avoid Android Binder's 1MB TransactionTooLargeException.
        val pfd: ParcelFileDescriptor? = try {
            service.takeScreenshotPfd()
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
        return service.takeScreenshotPng()
    }

    private suspend fun runShellAction(
        actionName: String,
        action: (IShizukuAutomationService) -> Boolean,
    ): ActionResult {
        val service = obtainUserService()
            ?: return ActionResult.Failure("Shizuku 用户服务未连接")
        val executed = overlayAvoidance.withHiddenForAction {
            runCancellableIpc(false) { action(service) }
        }
        if (!executed) return ActionResult.Failure("Shizuku $actionName 执行失败")
        waitForUiStable()
        return ActionResult.Success
    }

    private fun isPureAsciiText(text: String): Boolean {
        if (text.isEmpty() || text.contains("%s")) return false
        return text.all { it.code in ASCII_PRINTABLE_MIN..ASCII_PRINTABLE_MAX }
    }

    private suspend fun setClipboardOnMain(text: String): Boolean = withContext(Dispatchers.Main.immediate) {
        try {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            if (clipboard == null) {
                false
            } else {
                clipboard.setPrimaryClip(ClipData.newPlainText(CLIP_LABEL, text))
                true
            }
        } catch (t: Throwable) {
            false
        }
    }

    private fun decodeAndCompressScreenshot(pngBytes: ByteArray): ScreenshotResult {
        var decodedBitmap: Bitmap? = null
        var scaledBitmap: Bitmap? = null
        try {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size, boundsOpts)
            val sampleSize = BitmapDownsampleCalculator.calculateInSampleSize(
                srcWidth = boundsOpts.outWidth,
                srcHeight = boundsOpts.outHeight,
                maxLongEdgePx = MAX_SCREENSHOT_LONG_EDGE_PX,
            )
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bitmap = BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size, decodeOpts)
                ?: return ScreenshotResult.Error("Shizuku 截屏解码失败")
            decodedBitmap = bitmap

            val looksSecure = ScreenshotSecurityDetector.isBlankOrSecurePixels(bitmap.width, bitmap.height) { x, y ->
                bitmap.getPixel(x, y)
            }
            if (looksSecure) {
                return ScreenshotResult.SecureScreenBlocked
            }

            val targetBitmap = if (max(bitmap.width, bitmap.height) > MAX_SCREENSHOT_LONG_EDGE_PX) {
                val (scaledW, scaledH) = SomCoordinateMapper.scaleForSom(
                    originalWidth = bitmap.width,
                    originalHeight = bitmap.height,
                    maxLongEdgePx = MAX_SCREENSHOT_LONG_EDGE_PX,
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
                val compressed = targetBitmap.compress(Bitmap.CompressFormat.JPEG, SHIZUKU_SCREENSHOT_JPEG_QUALITY, out)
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
        private const val USER_SERVICE_VERSION = 2
        private const val BIND_TIMEOUT_MS = 5_000L
        private const val DEFAULT_PERMISSION_REQUEST_CODE = 1001
        private const val SHIZUKU_SCREENSHOT_JPEG_QUALITY = 85
        private const val MAX_SCREENSHOT_LONG_EDGE_PX = 1440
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
