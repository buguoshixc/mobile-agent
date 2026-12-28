package com.mobileagent.automation.shizuku

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.ParcelFileDescriptor
import android.os.Process as AndroidProcess
import androidx.annotation.Keep
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.system.exitProcess

/**
 * Shizuku UserService running in a shell-uid process. Exposes shell-backed automation primitives
 * and headless VirtualDisplay lifecycle/routing over [IShizukuAutomationService].
 *
 * Every command is executed through [ProcessBuilder] with an explicit argument list (no shell
 * interpolation) and a hard timeout so a stuck command can never block the user service forever.
 */
@Keep
class ShizukuAutomationUserService() : IShizukuAutomationService.Stub() {

    @Suppress("unused")
    private var appContext: Context? = null

    private data class VirtualDisplayHolder(
        val displayId: Int,
        val width: Int,
        val height: Int,
        val virtualDisplay: VirtualDisplay,
        val imageReader: ImageReader,
        val lock: Any = Any(),
        var closed: Boolean = false,
        var lastFramePng: ByteArray? = null,
    )

    private val virtualDisplays = ConcurrentHashMap<Int, VirtualDisplayHolder>()
    private val screenshotSeq = AtomicLong(0)
    private val uiDumpSeq = AtomicLong(0)

    @Volatile
    private var lastVirtualDisplayError: String? = null

    constructor(context: Context) : this() {
        appContext = context.applicationContext ?: context
    }

    override fun destroy() {
        releaseAllVirtualDisplays()
        exitProcess(0)
    }

    override fun takeScreenshotPng(): ByteArray? {
        val output = runCommand(
            timeoutMs = SCREENSHOT_TIMEOUT_MS,
            maxOutputBytes = MAX_BINARY_OUTPUT_BYTES,
            "/system/bin/screencap",
            "-p",
        )
        val pngBytes = output.snapshotStdout()
        return if (output.exitCode == 0 && pngBytes.isNotEmpty()) {
            pngBytes
        } else {
            null
        }
    }

    override fun takeScreenshotPfd(): ParcelFileDescriptor? =
        takeScreenshotPfdForDisplay(DEFAULT_DISPLAY_ID)

    override fun takeScreenshotPfdForDisplay(displayId: Int): ParcelFileDescriptor? {
        if (displayId > DEFAULT_DISPLAY_ID) {
            // Prefer reading directly from the VirtualDisplay's ImageReader surface when a frame
            // is available, since Android's `screencap -d` expects physical display IDs on many ROMs.
            captureFromVirtualDisplayImageReader(displayId)?.let { pngBytes ->
                // Empty ByteArray signals confirmed FLAG_SECURE on this virtual display.
                if (pngBytes.isEmpty()) {
                    return writePngBytesToPfd(pngBytes)
                }
                writePngBytesToPfd(pngBytes)?.let { return it }
            }
        }

        val file = File(
            "/data/local/tmp/mobile_agent_screencap_${AndroidProcess.myPid()}_${screenshotSeq.incrementAndGet()}.png",
        )
        runCatching { if (file.exists()) file.delete() }
        val output = if (displayId > DEFAULT_DISPLAY_ID) {
            runCommand(
                SCREENSHOT_TIMEOUT_MS,
                "/system/bin/screencap",
                "-d",
                displayId.toString(),
                "-p",
                file.absolutePath,
            )
        } else {
            runCommand(SCREENSHOT_TIMEOUT_MS, "/system/bin/screencap", "-p", file.absolutePath)
        }
        return try {
            if (output.exitCode != 0 || !file.exists() || file.length() <= 0L) {
                null
            } else {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            }
        } catch (_: Throwable) {
            null
        } finally {
            // Unlink immediately while the returned FD keeps the underlying inode alive.
            runCatching { if (file.exists()) file.delete() }
        }
    }

    override fun dumpUiHierarchyXml(): String? =
        dumpUiHierarchyXmlForDisplay(DEFAULT_DISPLAY_ID)

    override fun dumpUiHierarchyXmlForDisplay(displayId: Int): String? {
        if (displayId > DEFAULT_DISPLAY_ID) {
            // Stock AOSP `/system/bin/uiautomator dump` does not support `--display-id` and
            // always dumps Display 0. VirtualDisplay UI trees are served via Accessibility
            // `windowsOnAllDisplays` instead of risking Display-0 contamination.
            return null
        }
        val dumpFile = createUniqueUiDumpFile()
        return try {
            val out = runCommand(UI_DUMP_TIMEOUT_MS, "/system/bin/uiautomator", "dump", dumpFile.absolutePath)
            if (out.exitCode != 0 || !dumpFile.exists() || dumpFile.length() <= 0L) {
                return null
            }
            val xml = runCatching { dumpFile.readText(Charsets.UTF_8) }.getOrNull()
            xml?.takeIf { it.isNotBlank() && it.contains("<hierarchy") }
        } finally {
            runCatching { if (dumpFile.exists()) dumpFile.delete() }
        }
    }

    override fun dumpUiHierarchyPfdForDisplay(displayId: Int): ParcelFileDescriptor? {
        if (displayId > DEFAULT_DISPLAY_ID) {
            // Stock AOSP `uiautomator dump` only targets Display 0.
            return null
        }
        val dumpFile = createUniqueUiDumpFile()
        return try {
            val out = runCommand(UI_DUMP_TIMEOUT_MS, "/system/bin/uiautomator", "dump", dumpFile.absolutePath)
            if (out.exitCode != 0 || !dumpFile.exists() || dumpFile.length() <= 0L) {
                null
            } else {
                ParcelFileDescriptor.open(dumpFile, ParcelFileDescriptor.MODE_READ_ONLY)
            }
        } catch (_: Throwable) {
            null
        } finally {
            // Unlink immediately while the returned FD keeps the underlying inode alive.
            runCatching { if (dumpFile.exists()) dumpFile.delete() }
        }
    }

    private fun createUniqueUiDumpFile(): File {
        val file = File(
            "/data/local/tmp/mobile_agent_uidump_${AndroidProcess.myPid()}_${uiDumpSeq.incrementAndGet()}.xml",
        )
        runCatching { if (file.exists()) file.delete() }
        return file
    }

    override fun tap(x: Int, y: Int): Boolean = tapOnDisplay(DEFAULT_DISPLAY_ID, x, y)

    override fun tapOnDisplay(displayId: Int, x: Int, y: Int): Boolean {
        val cmd = buildInputArgs(displayId, "tap", x.toString(), y.toString())
        val output = runCommand(INPUT_TIMEOUT_MS, *cmd)
        return output.exitCode == 0
    }

    override fun longPress(x: Int, y: Int, durationMs: Long): Boolean =
        longPressOnDisplay(DEFAULT_DISPLAY_ID, x, y, durationMs)

    override fun longPressOnDisplay(displayId: Int, x: Int, y: Int, durationMs: Long): Boolean {
        val duration = durationMs.coerceAtLeast(1L)
        val cmd = buildInputArgs(
            displayId,
            "swipe",
            x.toString(),
            y.toString(),
            x.toString(),
            y.toString(),
            duration.toString(),
        )
        val output = runCommand(
            INPUT_TIMEOUT_MS + duration.coerceAtMost(MAX_GESTURE_DURATION_MS),
            *cmd,
        )
        return output.exitCode == 0
    }

    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean =
        swipeOnDisplay(DEFAULT_DISPLAY_ID, x1, y1, x2, y2, durationMs)

    override fun swipeOnDisplay(
        displayId: Int,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Long,
    ): Boolean {
        val duration = durationMs.coerceAtLeast(1L)
        val cmd = buildInputArgs(
            displayId,
            "swipe",
            x1.toString(),
            y1.toString(),
            x2.toString(),
            y2.toString(),
            duration.toString(),
        )
        val output = runCommand(
            INPUT_TIMEOUT_MS + duration.coerceAtMost(MAX_GESTURE_DURATION_MS),
            *cmd,
        )
        return output.exitCode == 0
    }

    override fun inputTextAscii(text: String?): Boolean =
        inputTextAsciiOnDisplay(DEFAULT_DISPLAY_ID, text)

    override fun inputTextAsciiOnDisplay(displayId: Int, text: String?): Boolean {
        if (text.isNullOrEmpty()) return false
        if (!isPrintableAscii(text) || text.contains("%s")) return false
        val encoded = text.replace(" ", "%s")
        val cmd = buildInputArgs(displayId, "text", encoded)
        val output = runCommand(INPUT_TIMEOUT_MS, *cmd)
        return output.exitCode == 0
    }

    override fun pressKeyCode(keyCode: Int): Boolean =
        pressKeyCodeOnDisplay(DEFAULT_DISPLAY_ID, keyCode)

    override fun pressKeyCodeOnDisplay(displayId: Int, keyCode: Int): Boolean {
        if (keyCode <= 0) return false
        val cmd = buildInputArgs(displayId, "keyevent", keyCode.toString())
        val output = runCommand(INPUT_TIMEOUT_MS, *cmd)
        return output.exitCode == 0
    }

    override fun startApp(packageName: String?): Boolean =
        startAppOnDisplay(DEFAULT_DISPLAY_ID, packageName)

    override fun startAppOnDisplay(displayId: Int, packageName: String?): Boolean {
        val pkg = packageName?.trim().orEmpty()
        if (!isValidPackageName(pkg)) return false

        val component = resolveLauncherComponent(pkg)
        if (component != null) {
            val startOutput = if (displayId > DEFAULT_DISPLAY_ID) {
                runCommand(
                    APP_LAUNCH_TIMEOUT_MS,
                    "/system/bin/am",
                    "start",
                    "--display",
                    displayId.toString(),
                    "-f",
                    "0x10000000",
                    "-n",
                    component,
                )
            } else {
                runCommand(APP_LAUNCH_TIMEOUT_MS, "/system/bin/am", "start", "-n", component)
            }
            if (startOutput.exitCode == 0 && !containsAmError(startOutput)) {
                return true
            }
        }

        if (displayId > DEFAULT_DISPLAY_ID) {
            // Do not fall back to `monkey` for virtual displays because monkey launches on display 0.
            val fallbackAm = runCommand(
                APP_LAUNCH_TIMEOUT_MS,
                "/system/bin/am",
                "start",
                "--display",
                displayId.toString(),
                "-a",
                "android.intent.action.MAIN",
                "-c",
                "android.intent.category.LAUNCHER",
                "-p",
                pkg,
            )
            return fallbackAm.exitCode == 0 && !containsAmError(fallbackAm)
        }

        val monkeyOutput = runCommand(
            APP_LAUNCH_TIMEOUT_MS,
            "/system/bin/monkey",
            "-p",
            pkg,
            "-c",
            "android.intent.category.LAUNCHER",
            "1",
        )
        if (monkeyOutput.exitCode != 0) return false
        val combined = monkeyOutput.stdoutText() + "\n" + monkeyOutput.stderrText
        return !combined.contains("No activities found", ignoreCase = true) &&
            !combined.contains("monkey aborted", ignoreCase = true)
    }

    override fun openUrlOnDisplay(displayId: Int, url: String?): Boolean {
        val cleanUrl = url?.trim().orEmpty()
        if (cleanUrl.isEmpty() || cleanUrl.length > 2048 || cleanUrl.any { it.code < 0x20 || it.code == 0x7F }) {
            return false
        }
        val colonIdx = cleanUrl.indexOf(':')
        if (colonIdx <= 0) return false
        val scheme = cleanUrl.substring(0, colonIdx).lowercase()
        if (scheme in setOf("javascript", "vbscript", "file", "content", "intent", "data", "blob", "about")) {
            return false
        }
        val cmd = if (displayId > DEFAULT_DISPLAY_ID) {
            arrayOf(
                "/system/bin/am",
                "start",
                "--display",
                displayId.toString(),
                "-f",
                "0x10000000",
                "-a",
                "android.intent.action.VIEW",
                "-d",
                cleanUrl,
            )
        } else {
            arrayOf(
                "/system/bin/am",
                "start",
                "-f",
                "0x10000000",
                "-a",
                "android.intent.action.VIEW",
                "-d",
                cleanUrl,
            )
        }
        val output = runCommand(APP_LAUNCH_TIMEOUT_MS, *cmd)
        return output.exitCode == 0 && !containsAmError(output)
    }

    override fun bringAppToMainDisplay(packageName: String?): Boolean {
        val pkg = packageName?.trim().orEmpty()
        if (!isValidPackageName(pkg)) return false
        val component = resolveLauncherComponent(pkg)
        if (component != null) {
            val out = runCommand(
                APP_LAUNCH_TIMEOUT_MS,
                "/system/bin/am",
                "start",
                "--display",
                DEFAULT_DISPLAY_ID.toString(),
                "-f",
                "0x10200000",
                "-n",
                component,
            )
            if (out.exitCode == 0 && !containsAmError(out)) {
                return true
            }
        }
        return startAppOnDisplay(DEFAULT_DISPLAY_ID, pkg)
    }

    override fun getForegroundComponent(): String? =
        getForegroundComponentForDisplay(DEFAULT_DISPLAY_ID)

    override fun getForegroundComponentForDisplay(displayId: Int): String? {
        val windowDump = runCommand(FOREGROUND_TIMEOUT_MS, "/system/bin/dumpsys", "window", "displays")
        if (windowDump.exitCode == 0) {
            val text = windowDump.stdoutText()
            val parsed = if (displayId > DEFAULT_DISPLAY_ID) {
                parseForegroundFromWindowDumpForDisplay(text, displayId)
            } else {
                parseForegroundFromWindowDump(text)
            }
            if (parsed != null) return parsed
        }
        val activityDump = runCommand(FOREGROUND_TIMEOUT_MS, "/system/bin/dumpsys", "activity", "activities")
        if (activityDump.exitCode == 0) {
            val text = activityDump.stdoutText()
            val parsed = if (displayId > DEFAULT_DISPLAY_ID) {
                parseForegroundFromActivityDumpForDisplay(text, displayId)
            } else {
                parseForegroundFromActivityDump(text)
            }
            if (parsed != null) return parsed
        }
        return null
    }

    // region Virtual Display lifecycle

    override fun createVirtualDisplay(name: String?, width: Int, height: Int, densityDpi: Int): Int {
        lastVirtualDisplayError = null
        val safeName = name?.trim()?.takeIf { it.isNotEmpty() } ?: "MobileAgentVirtualDisplay"
        val (safeWidth, safeHeight, safeDpi) = clampVirtualDisplaySpec(width, height, densityDpi)

        val ctx = resolveContextForDisplayManager()
        if (ctx == null) {
            lastVirtualDisplayError = "Shizuku Shell 进程无法获取系统 Context，当前系统/ROM 不支持创建后台虚拟屏"
            return -1
        }
        val displayManager = runCatching {
            ctx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        }.getOrNull()
        if (displayManager == null) {
            lastVirtualDisplayError = "无法获取 DisplayManager 服务"
            return -1
        }

        val imageReader = try {
            ImageReader.newInstance(safeWidth, safeHeight, PixelFormat.RGBA_8888, 2)
        } catch (t: Throwable) {
            lastVirtualDisplayError = "创建 ImageReader 失败: ${t.message ?: t.javaClass.simpleName}"
            return -1
        }

        val flagCandidates = buildVirtualDisplayFlagCandidates()

        var created: VirtualDisplay? = null
        var lastError: Throwable? = null
        for (flags in flagCandidates) {
            try {
                created = displayManager.createVirtualDisplay(
                    safeName,
                    safeWidth,
                    safeHeight,
                    safeDpi,
                    imageReader.surface,
                    flags,
                )
                if (created != null) break
            } catch (t: Throwable) {
                lastError = t
            }
        }

        if (created == null) {
            runCatching { imageReader.close() }
            val reason = lastError?.let { "${it.javaClass.simpleName}: ${it.message}" }
                ?: "DisplayManager 返回空虚拟屏"
            lastVirtualDisplayError = "系统/ROM 限制后台虚拟屏创建（$reason）"
            return -1
        }

        val displayId = runCatching { created.display?.displayId ?: -1 }.getOrDefault(-1)
        if (displayId <= DEFAULT_DISPLAY_ID) {
            runCatching { created.release() }
            runCatching { imageReader.close() }
            lastVirtualDisplayError = "虚拟屏分配了无效的 displayId=$displayId"
            return -1
        }

        virtualDisplays[displayId] = VirtualDisplayHolder(
            displayId = displayId,
            width = safeWidth,
            height = safeHeight,
            virtualDisplay = created,
            imageReader = imageReader,
        )
        return displayId
    }

    override fun releaseVirtualDisplay(displayId: Int): Boolean {
        val holder = virtualDisplays.remove(displayId) ?: return false
        synchronized(holder.lock) {
            if (holder.closed) return false
            holder.closed = true
            holder.lastFramePng = null
            runCatching { holder.virtualDisplay.release() }
            runCatching { holder.imageReader.close() }
        }
        return true
    }

    override fun getLastVirtualDisplayError(): String? = lastVirtualDisplayError

    private fun releaseAllVirtualDisplays() {
        val keys = virtualDisplays.keys.toList()
        for (id in keys) {
            releaseVirtualDisplay(id)
        }
    }

    @SuppressLint("PrivateApi")
    private fun resolveContextForDisplayManager(): Context? {
        // ActivityThread reflection is only used as a fallback if Shizuku instantiates the
        // no-arg constructor without injecting a Context.
        val base = appContext ?: runCatching {
            val activityThreadClass = Class.forName("android.app.ActivityThread")
            val currentThread = activityThreadClass.getMethod("currentActivityThread").invoke(null)
                ?: activityThreadClass.getMethod("systemMain").invoke(null)
            activityThreadClass.getMethod("getSystemContext").invoke(currentThread) as? Context
        }.getOrNull() ?: return null

        if (shouldUseShellPackageContext(AndroidProcess.myUid())) {
            // In Shizuku's shell-uid (2000) process, DisplayManagerService enforces that the
            // calling packageName matches uid 2000 ("com.android.shell"). Using systemContext
            // ("android") or the host app context triggers SecurityException.
            runCatching {
                base.createPackageContext(SHELL_PACKAGE_NAME, Context.CONTEXT_IGNORE_SECURITY)
            }.getOrNull()?.let { return it }

            return object : android.content.ContextWrapper(base) {
                override fun getPackageName(): String = SHELL_PACKAGE_NAME
                override fun getOpPackageName(): String = SHELL_PACKAGE_NAME
            }
        }
        return base
    }

    private fun captureFromVirtualDisplayImageReader(displayId: Int): ByteArray? {
        val holder = virtualDisplays[displayId] ?: return null
        val cachedFallback: ByteArray? = synchronized(holder.lock) {
            if (holder.closed) return null
            var image = runCatching { holder.imageReader.acquireLatestImage() }.getOrNull()
            if (image == null && holder.lastFramePng == null) {
                // Give SurfaceFlinger a brief window to deliver the initial frame after launch.
                runCatching { Thread.sleep(120L) }
                if (holder.closed) return null
                image = runCatching { holder.imageReader.acquireLatestImage() }.getOrNull()
            }
            if (image == null) {
                return@synchronized holder.lastFramePng
            }
            var rawBitmap: Bitmap? = null
            var croppedBitmap: Bitmap? = null
            try {
                val planes = image.planes
                if (planes.isEmpty()) return null
                val buffer = planes[0].buffer ?: return null
                val pixelStride = planes[0].pixelStride
                val rowStride = planes[0].rowStride
                val rowPadding = rowStride - pixelStride * image.width
                val bitmapWidth = image.width + (if (pixelStride > 0) rowPadding / pixelStride else 0)
                if (bitmapWidth <= 0 || image.height <= 0 || bitmapWidth < image.width) return null

                val fullBitmap = Bitmap.createBitmap(bitmapWidth, image.height, Bitmap.Config.ARGB_8888)
                rawBitmap = fullBitmap
                fullBitmap.copyPixelsFromBuffer(buffer)

                val finalBitmap = if (bitmapWidth != image.width) {
                    Bitmap.createBitmap(fullBitmap, 0, 0, image.width, image.height).also {
                        croppedBitmap = it
                    }
                } else {
                    fullBitmap
                }

                val fresh = ByteArrayOutputStream().use { out ->
                    if (!finalBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) return null
                    out.toByteArray().takeIf { it.isNotEmpty() }
                } ?: return null
                holder.lastFramePng = fresh
                return fresh
            } catch (_: Throwable) {
                return null
            } finally {
                runCatching { image.close() }
                runCatching { croppedBitmap?.recycle() }
                runCatching { rawBitmap?.recycle() }
            }
        }
        // When no new frame arrived since the last capture, check whether a FLAG_SECURE window is
        // now active on this virtual display so we never serve a stale pre-secure frame.
        if (cachedFallback != null && hasSecureWindowOnDisplay(displayId)) {
            synchronized(holder.lock) {
                holder.lastFramePng = null
            }
            return ByteArray(0)
        }
        return cachedFallback
    }

    private fun hasSecureWindowOnDisplay(displayId: Int): Boolean {
        val dump = runCommand(FOREGROUND_TIMEOUT_MS, "/system/bin/dumpsys", "window", "displays")
        if (dump.exitCode != 0) return false
        return parseHasSecureWindowForDisplay(dump.stdoutText(), displayId)
    }

    private fun writePngBytesToPfd(pngBytes: ByteArray): ParcelFileDescriptor? {
        val file = File(
            "/data/local/tmp/mobile_agent_vdcap_${AndroidProcess.myPid()}_${screenshotSeq.incrementAndGet()}.png",
        )
        return try {
            file.writeBytes(pngBytes)
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { if (file.exists()) file.delete() }
        }
    }

    // endregion

    // region Command execution

    private fun buildInputArgs(displayId: Int, vararg args: String): Array<String> {
        return if (displayId > DEFAULT_DISPLAY_ID) {
            arrayOf("/system/bin/input", "-d", displayId.toString(), *args)
        } else {
            arrayOf("/system/bin/input", *args)
        }
    }

    private fun runCommand(
        timeoutMs: Long,
        vararg command: String,
    ): CommandOutput = runCommand(timeoutMs, MAX_TEXT_OUTPUT_BYTES, *command)

    private fun runCommand(
        timeoutMs: Long,
        maxOutputBytes: Int,
        vararg command: String,
    ): CommandOutput {
        val process: Process = try {
            ProcessBuilder(*command).redirectErrorStream(false).start()
        } catch (t: Throwable) {
            return CommandOutput(
                exitCode = EXIT_START_FAILED,
                stdoutBytes = ByteArray(0),
                stderrText = t.message ?: "failed to start process: ${command.firstOrNull()}",
            )
        }

        // Close stdin immediately so commands that probe stdin never stall until timeout.
        runCatching { process.outputStream.close() }

        val stdout = ByteArrayOutputStream()
        val stderr = ByteArrayOutputStream()
        val stdoutDrainer = drainAsync(process.inputStream, stdout, maxOutputBytes)
        val stderrDrainer = drainAsync(process.errorStream, stderr, MAX_STDERR_OUTPUT_BYTES)

        val finished = try {
            process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }

        if (!finished) {
            process.destroyForcibly()
            runCatching { process.waitFor(WAIT_AFTER_DESTROY_MS, TimeUnit.MILLISECONDS) }
            // Close pipes so drainer threads unblock even if a grandchild inherited stdout/stderr.
            runCatching { process.inputStream.close() }
            runCatching { process.errorStream.close() }
            joinQuietly(stdoutDrainer)
            joinQuietly(stderrDrainer)
            return CommandOutput(
                exitCode = EXIT_TIMEOUT,
                stdoutBytes = stdout.snapshot(),
                stderrText = "command timed out after ${timeoutMs}ms",
            )
        }

        joinQuietly(stdoutDrainer)
        joinQuietly(stderrDrainer)
        val exitCode = runCatching { process.exitValue() }.getOrDefault(EXIT_START_FAILED)
        return CommandOutput(
            exitCode = exitCode,
            stdoutBytes = stdout.snapshot(),
            stderrText = stderr.snapshot().toString(Charsets.UTF_8),
        )
    }

    private fun drainAsync(
        input: InputStream,
        sink: ByteArrayOutputStream,
        maxBytes: Int,
    ): Thread {
        val thread = Thread {
            try {
                input.use { stream ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var captured = 0
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) break
                        if (read > 0 && captured < maxBytes) {
                            val toWrite = minOf(read, maxBytes - captured)
                            synchronized(sink) { sink.write(buffer, 0, toWrite) }
                            captured += toWrite
                        }
                    }
                }
            } catch (_: Throwable) {
                // Stream closed because the process exited or was forcibly destroyed on timeout.
            }
        }
        thread.isDaemon = true
        thread.name = "shizuku-automation-io"
        thread.start()
        return thread
    }

    private fun joinQuietly(thread: Thread) {
        try {
            thread.join(STREAM_JOIN_TIMEOUT_MS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun ByteArrayOutputStream.snapshot(): ByteArray = synchronized(this) { toByteArray() }

    // endregion

    // region App launch & foreground helpers

    private fun resolveLauncherComponent(pkg: String): String? {
        val output = runCommand(
            RESOLVE_TIMEOUT_MS,
            "/system/bin/cmd",
            "package",
            "resolve-activity",
            "--brief",
            pkg,
        )
        if (output.exitCode != 0) return null
        return output.stdoutText()
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.contains('/') && !it.contains(' ') }
            .lastOrNull { COMPONENT_REGEX.matches(it) }
    }

    private fun containsAmError(output: CommandOutput): Boolean {
        val combined = output.stdoutText() + "\n" + output.stderrText
        return combined.contains("Error:", ignoreCase = true) ||
            combined.contains("Exception", ignoreCase = true)
    }

    // endregion

    private class CommandOutput(
        val exitCode: Int,
        val stdoutBytes: ByteArray,
        val stderrText: String,
    ) {
        fun snapshotStdout(): ByteArray = stdoutBytes.copyOf()

        fun stdoutText(): String = stdoutBytes.toString(Charsets.UTF_8)
    }

    companion object {
        private const val DEFAULT_DISPLAY_ID = 0
        internal const val SHELL_UID_VALUE = 2000
        internal const val SHELL_PACKAGE_NAME = "com.android.shell"
        internal const val VIRTUAL_DISPLAY_FLAG_PUBLIC_VALUE = 1 shl 0
        internal const val VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY_VALUE = 1 shl 3
        internal const val VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH = 1 shl 6
        internal const val VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
        internal const val VIRTUAL_DISPLAY_FLAG_TRUSTED = 1 shl 10
        internal const val MIN_VIRTUAL_DISPLAY_WIDTH = 360
        internal const val MAX_VIRTUAL_DISPLAY_WIDTH = 2160
        internal const val MIN_VIRTUAL_DISPLAY_HEIGHT = 640
        internal const val MAX_VIRTUAL_DISPLAY_HEIGHT = 3840
        internal const val MIN_VIRTUAL_DISPLAY_DPI = 120
        internal const val MAX_VIRTUAL_DISPLAY_DPI = 640

        internal fun clampVirtualDisplaySpec(
            width: Int,
            height: Int,
            densityDpi: Int,
        ): Triple<Int, Int, Int> = Triple(
            width.coerceIn(MIN_VIRTUAL_DISPLAY_WIDTH, MAX_VIRTUAL_DISPLAY_WIDTH),
            height.coerceIn(MIN_VIRTUAL_DISPLAY_HEIGHT, MAX_VIRTUAL_DISPLAY_HEIGHT),
            densityDpi.coerceIn(MIN_VIRTUAL_DISPLAY_DPI, MAX_VIRTUAL_DISPLAY_DPI),
        )

        internal fun isValidPackageName(packageName: String): Boolean =
            PACKAGE_NAME_REGEX.matches(packageName)

        internal fun parseForegroundFromWindowDump(text: String): String? {
            if (WINDOW_DISPLAY_ID_REGEX.containsMatchIn(text)) {
                parseForegroundFromWindowDumpForDisplay(text, DEFAULT_DISPLAY_ID)?.let { return it }
            }
            return parseForegroundFromWindowSection(text)
        }

        internal fun parseForegroundFromWindowDumpForDisplay(text: String, displayId: Int): String? {
            val sectionText = extractWindowDisplaySection(text, displayId) ?: return null
            return parseForegroundFromWindowSection(sectionText)
        }

        internal fun parseHasSecureWindowForDisplay(text: String, displayId: Int): Boolean {
            val sectionText = extractWindowDisplaySection(text, displayId) ?: return false
            val currentFocusLine = sectionText.lineSequence()
                .firstOrNull { it.contains("mCurrentFocus=") }
                ?: return false
            if (currentFocusLine.contains("mCurrentFocus=null")) return false
            val focusedComponent = parseComponentFromLine(currentFocusLine)
            var inFocusedWindowBlock = focusedComponent == null
            for (line in sectionText.lineSequence()) {
                val trimmed = line.trimStart()
                if (trimmed.startsWith("Window #")) {
                    inFocusedWindowBlock = focusedComponent != null && line.contains(focusedComponent)
                }
                if (!inFocusedWindowBlock) continue
                if (FLAG_SECURE_TOKEN_REGEX.containsMatchIn(line)) return true
                val hexFlags = WINDOW_FLAGS_HEX_REGEX.find(line)?.groupValues?.getOrNull(1)
                val parsedFlags = hexFlags?.toLongOrNull(16)
                if (parsedFlags != null && (parsedFlags and WINDOW_FLAG_SECURE_BIT) != 0L) {
                    return true
                }
            }
            return false
        }

        private fun extractWindowDisplaySection(text: String, displayId: Int): String? {
            var inTargetSection = false
            val sectionLines = mutableListOf<String>()
            for (line in text.lineSequence()) {
                if (line.contains("Display:") && line.contains("mDisplayId=")) {
                    val matchedId = WINDOW_DISPLAY_ID_REGEX.find(line)
                        ?.groupValues
                        ?.getOrNull(1)
                        ?.toIntOrNull()
                    inTargetSection = matchedId == displayId
                }
                if (inTargetSection) {
                    sectionLines.add(line)
                }
            }
            return sectionLines.takeIf { it.isNotEmpty() }?.joinToString("\n")
        }

        private fun parseForegroundFromWindowSection(sectionText: String): String? {
            sectionText.lineSequence()
                .filter { it.contains("mCurrentFocus=") }
                .firstNotNullOfOrNull { parseComponentFromLine(it) }
                ?.let { return it }
            sectionText.lineSequence()
                .filter { it.contains("mFocusedApp=") }
                .firstNotNullOfOrNull { parseComponentFromLine(it) }
                ?.let { return it }
            return null
        }

        internal fun parseForegroundFromActivityDump(text: String): String? {
            if (ACTIVITY_DISPLAY_HEADER_REGEX.containsMatchIn(text)) {
                parseForegroundFromActivityDumpForDisplay(text, DEFAULT_DISPLAY_ID)?.let { return it }
            }
            return parseForegroundFromActivitySection(text)
        }

        internal fun parseForegroundFromActivityDumpForDisplay(text: String, displayId: Int): String? {
            var inTargetSection = false
            val sectionLines = mutableListOf<String>()
            for (line in text.lineSequence()) {
                val trimmed = line.trimStart()
                val headerMatch = ACTIVITY_DISPLAY_HEADER_REGEX.find(trimmed)
                if (headerMatch != null) {
                    val matchedId = headerMatch.groupValues[1].toIntOrNull()
                    inTargetSection = matchedId == displayId
                }
                if (inTargetSection) {
                    sectionLines.add(line)
                }
            }
            if (sectionLines.isEmpty()) return null
            return parseForegroundFromActivitySection(sectionLines.joinToString("\n"))
        }

        private fun parseForegroundFromActivitySection(text: String): String? {
            for (marker in ACTIVITY_FOCUS_MARKERS) {
                text.lineSequence()
                    .filter { it.contains(marker) }
                    .firstNotNullOfOrNull { parseComponentFromLine(it) }
                    ?.let { return it }
            }
            return null
        }

        private fun parseComponentFromLine(line: String): String? {
            return COMPONENT_IN_LINE_REGEX.find(line)?.value
        }

        /**
         * In Shizuku's shell-uid (2000) process, DisplayManagerService enforces that the calling
         * packageName matches uid 2000 ("com.android.shell").
         */
        internal fun shouldUseShellPackageContext(uid: Int): Boolean = uid == SHELL_UID_VALUE

        /**
         * Ordered flag candidates for VirtualDisplay creation.
         * Prefers TRUSTED + SUPPORTS_TOUCH + DESTROY_CONTENT_ON_REMOVAL so background apps stay
         * interactive and do not jump back onto Display 0 as letterboxed windows on release.
         */
        internal fun buildVirtualDisplayFlagCandidates(): IntArray = intArrayOf(
            VIRTUAL_DISPLAY_FLAG_PUBLIC_VALUE or
                VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY_VALUE or
                VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH or
                VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL or
                VIRTUAL_DISPLAY_FLAG_TRUSTED,
            VIRTUAL_DISPLAY_FLAG_PUBLIC_VALUE or
                VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY_VALUE or
                VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH or
                VIRTUAL_DISPLAY_FLAG_TRUSTED,
            VIRTUAL_DISPLAY_FLAG_PUBLIC_VALUE or
                VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY_VALUE or
                VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH or
                VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL,
            VIRTUAL_DISPLAY_FLAG_PUBLIC_VALUE or
                VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY_VALUE or
                VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH,
            VIRTUAL_DISPLAY_FLAG_PUBLIC_VALUE or
                VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY_VALUE,
        )
        private const val EXIT_START_FAILED = -1
        private const val EXIT_TIMEOUT = -2
        private const val SCREENSHOT_TIMEOUT_MS = 15_000L
        private const val UI_DUMP_TIMEOUT_MS = 20_000L
        private const val INPUT_TIMEOUT_MS = 10_000L
        private const val MAX_GESTURE_DURATION_MS = 60_000L
        private const val RESOLVE_TIMEOUT_MS = 8_000L
        private const val APP_LAUNCH_TIMEOUT_MS = 12_000L
        private const val FOREGROUND_TIMEOUT_MS = 8_000L
        private const val WAIT_AFTER_DESTROY_MS = 500L
        private const val STREAM_JOIN_TIMEOUT_MS = 1_500L
        private const val MAX_TEXT_OUTPUT_BYTES = 4 * 1024 * 1024
        private const val MAX_BINARY_OUTPUT_BYTES = 24 * 1024 * 1024
        private const val MAX_STDERR_OUTPUT_BYTES = 512 * 1024
        private const val ASCII_PRINTABLE_MIN = 0x20
        private const val ASCII_PRINTABLE_MAX = 0x7E
        private const val WINDOW_FLAG_SECURE_BIT = 0x00002000L
        private val ACTIVITY_FOCUS_MARKERS = listOf(
            "mResumedActivity",
            "ResumedActivity",
            "mFocusedActivity",
        )
        private val PACKAGE_NAME_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+$")
        private val WINDOW_DISPLAY_ID_REGEX = Regex("""\bmDisplayId=(\d+)\b""")
        private val ACTIVITY_DISPLAY_HEADER_REGEX = Regex("""^Display #(\d+)\b""", RegexOption.MULTILINE)
        private val WINDOW_FLAGS_HEX_REGEX = Regex("""\bfl=0x([0-9a-fA-F]+)\b""")
        private val FLAG_SECURE_TOKEN_REGEX = Regex("""\b(?:FLAG_)?SECURE\b""")
        private val COMPONENT_REGEX = Regex("^[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+/[A-Za-z0-9_.$]+$")
        private val COMPONENT_IN_LINE_REGEX = Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+/[A-Za-z0-9_.$]+")

        private fun isPrintableAscii(text: String): Boolean =
            text.all { it.code in ASCII_PRINTABLE_MIN..ASCII_PRINTABLE_MAX }
    }
}
