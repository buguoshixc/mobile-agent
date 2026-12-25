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
import android.graphics.Color
import android.os.IBinder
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
import com.mobileagent.core.model.ForegroundAppInfo
import com.mobileagent.core.model.InstalledAppInfo
import com.mobileagent.core.model.RawUiNode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream
import java.util.Locale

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
    ).daemon(false).processNameSuffix("automation").debuggable(false).version(1)

    private val bindMutex = Mutex()
    private val connectionLock = Any()

    @Volatile
    private var userService: IShizukuAutomationService? = null

    private var pendingConnection: CompletableDeferred<IShizukuAutomationService?>? = null

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val service = binder?.let { rawBinder ->
                try {
                    IShizukuAutomationService.Stub.asInterface(rawBinder)
                } catch (t: Throwable) {
                    null
                }
            }
            userService = service
            synchronized(connectionLock) {
                pendingConnection?.let { waiter ->
                    if (!waiter.isCompleted) waiter.complete(service)
                }
                pendingConnection = null
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            userService = null
            synchronized(connectionLock) {
                pendingConnection?.let { waiter ->
                    if (!waiter.isCompleted) waiter.complete(null)
                }
                pendingConnection = null
            }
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
            // Shizuku binder died between the liveness check and the request; nothing else to do.
        }
    }

    /**
     * Releases the bound UserService. Safe to call repeatedly (e.g. from a service's onDestroy).
     */
    fun unbind() {
        synchronized(connectionLock) {
            pendingConnection?.let { waiter ->
                if (!waiter.isCompleted) waiter.complete(null)
            }
            pendingConnection = null
        }
        userService = null
        try {
            Shizuku.unbindUserService(userServiceArgs, serviceConnection, true)
        } catch (_: Throwable) {
            // Shizuku is not running or was already unbound.
        }
    }

    override suspend fun isAvailable(): Boolean = isShizukuBinderAlive() && hasShizukuPermission()

    private suspend fun obtainUserService(): IShizukuAutomationService? {
        userService?.let { return it }
        if (!isShizukuBinderAlive() || !hasShizukuPermission()) return null
        return bindMutex.withLock {
            userService?.let { return@withLock it }
            if (!isShizukuBinderAlive() || !hasShizukuPermission()) return@withLock null

            val waiter = CompletableDeferred<IShizukuAutomationService?>()
            synchronized(connectionLock) { pendingConnection = waiter }
            try {
                Shizuku.bindUserService(userServiceArgs, serviceConnection)
                val bound = withTimeoutOrNull(BIND_TIMEOUT_MS) { waiter.await() }
                if (bound == null) {
                    // Timed out or the service died while connecting: release the half-open binding.
                    try {
                        Shizuku.unbindUserService(userServiceArgs, serviceConnection, true)
                    } catch (_: Throwable) {
                        // Best effort cleanup.
                    }
                }
                bound
            } catch (e: CancellationException) {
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

    override suspend fun getForegroundApp(): ForegroundAppInfo? {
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
                    fallback.getForegroundApp()
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    null
                }
                if (foreground != null) return foreground
            }
        }

        val component = try {
            obtainUserService()?.getForegroundComponent()
        } catch (t: Throwable) {
            null
        }?.trim()?.takeIf { it.contains('/') }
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

    override suspend fun dumpUiNodes(): List<RawUiNode> {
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
                    fallback.dumpUiNodes()
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    emptyList()
                }
                if (nodes.isNotEmpty()) return nodes
            }
        }

        val service = obtainUserService() ?: return emptyList()
        val xml = withContext(Dispatchers.IO) {
            try {
                service.dumpUiHierarchyXml()
            } catch (t: Throwable) {
                null
            }
        }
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
        val pngBytes = withContext(Dispatchers.IO) {
            try {
                service.takeScreenshotPng()
            } catch (t: Throwable) {
                null
            }
        } ?: return@withHiddenForAction ScreenshotResult.Error("Shizuku 截屏失败：未返回数据")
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
                withContext(Dispatchers.IO) { service.inputTextAscii(text) }
            } else {
                // Unicode text cannot be sent through `input text`; write the clipboard and paste.
                val clipboardOk = setClipboardOnMain(text)
                clipboardOk && withContext(Dispatchers.IO) { service.pressKeyCode(KEYCODE_PASTE) }
            }
            if (!inputOk) return ActionResult.Failure("Shizuku 文本输入失败")
            if (submit) {
                val enterOk = withContext(Dispatchers.IO) { service.pressKeyCode(KEYCODE_ENTER) }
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
        val executed = withContext(Dispatchers.IO) {
            try {
                service.pressKeyCode(keyCode)
            } catch (t: Throwable) {
                false
            }
        }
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
            val started = withContext(Dispatchers.IO) {
                try {
                    service.startApp(packageName)
                } catch (t: Throwable) {
                    false
                }
            }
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

    private suspend fun runShellAction(
        actionName: String,
        action: (IShizukuAutomationService) -> Boolean,
    ): ActionResult {
        val service = obtainUserService()
            ?: return ActionResult.Failure("Shizuku 用户服务未连接")
        val executed = overlayAvoidance.withHiddenForAction {
            withContext(Dispatchers.IO) {
                try {
                    action(service)
                } catch (t: Throwable) {
                    false
                }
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

    private suspend fun setClipboardOnMain(text: String): Boolean = withContext(Dispatchers.Main) {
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
        val bitmap = try {
            BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size)
        } catch (t: Throwable) {
            null
        } ?: return ScreenshotResult.Error("Shizuku 截屏解码失败")
        try {
            if (looksLikeBlankOrSecureScreen(bitmap)) {
                return ScreenshotResult.SecureScreenBlocked
            }
            val bytes = ByteArrayOutputStream().use { out ->
                val compressed = bitmap.compress(Bitmap.CompressFormat.JPEG, SHIZUKU_SCREENSHOT_JPEG_QUALITY, out)
                if (!compressed) return ScreenshotResult.Error("Shizuku 截屏压缩失败")
                out.toByteArray()
            }
            if (bytes.isEmpty()) return ScreenshotResult.Error("Shizuku 截屏压缩结果为空")
            return ScreenshotResult.Success(
                width = bitmap.width,
                height = bitmap.height,
                imageBytes = bytes,
                mimeType = JPEG_MIME_TYPE,
            )
        } catch (t: Throwable) {
            return ScreenshotResult.Error("Shizuku 截屏处理异常: ${t.message ?: t.javaClass.simpleName}")
        } finally {
            runCatching { bitmap.recycle() }
        }
    }

    /**
     * `screencap` returns an all-black frame for secure (FLAG_SECURE) content on most devices;
     * treat a uniformly black/transparent grid as a blocked capture so the caller can request
     * human takeover instead of blindly tapping.
     */
    private fun looksLikeBlankOrSecureScreen(bitmap: Bitmap): Boolean {
        if (bitmap.width <= 0 || bitmap.height <= 0) return true
        val stepX = (bitmap.width / SECURE_SCREEN_SAMPLE_GRID).coerceAtLeast(1)
        val stepY = (bitmap.height / SECURE_SCREEN_SAMPLE_GRID).coerceAtLeast(1)
        var y = 0
        while (y < bitmap.height) {
            var x = 0
            while (x < bitmap.width) {
                val pixel = bitmap.getPixel(x, y)
                val alpha = Color.alpha(pixel)
                val rgb = Color.red(pixel) or Color.green(pixel) or Color.blue(pixel)
                if (alpha != 0 && rgb != 0) return false
                x += stepX
            }
            y += stepY
        }
        return true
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
        private const val BIND_TIMEOUT_MS = 5_000L
        private const val DEFAULT_PERMISSION_REQUEST_CODE = 1001
        private const val SHIZUKU_SCREENSHOT_JPEG_QUALITY = 85
        private const val OPEN_APP_MIN_DELAY_MS = 600L
        private const val JPEG_MIME_TYPE = "image/jpeg"
        private const val CLIP_LABEL = "mobile_agent_input"
        private const val SECURE_SCREEN_SAMPLE_GRID = 24
        private const val ASCII_PRINTABLE_MIN = 0x20
        private const val ASCII_PRINTABLE_MAX = 0x7E
        private const val KEYCODE_HOME = 3
        private const val KEYCODE_BACK = 4
        private const val KEYCODE_ENTER = 66
        private const val KEYCODE_APP_SWITCH = 187
        private const val KEYCODE_PASTE = 279
    }
}
