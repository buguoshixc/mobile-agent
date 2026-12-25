package com.mobileagent.automation.shizuku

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
 * Only [execCommand] intentionally runs an arbitrary caller-provided shell command.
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
        @Volatile var lastFramePng: ByteArray? = null,
    )

    private val virtualDisplays = ConcurrentHashMap<Int, VirtualDisplayHolder>()
    private val screenshotSeq = AtomicLong(0)

    @Volatile
    private var lastVirtualDisplayError: String? = null

    constructor(context: Context) : this() {
        appContext = context.applicationContext ?: context
    }

    override fun destroy() {
        releaseAllVirtualDisplays()
        exitProcess(0)
    }

    override fun execCommand(command: String?): String? {
        val cmd = command?.trim()
        if (cmd.isNullOrEmpty()) return "ERROR: empty command"
        val output = runCommand(COMMAND_TIMEOUT_MS, "/system/bin/sh", "-c", cmd)
        return formatCommandOutput(output)
    }

    override fun takeScreenshotPng(): ByteArray? {
        val output = runCommand(SCREENSHOT_TIMEOUT_MS, "/system/bin/screencap", "-p")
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
        val dumpFile = File(UI_DUMP_PATH)
        runCatching { if (dumpFile.exists()) dumpFile.delete() }
        if (displayId > DEFAULT_DISPLAY_ID) {
            val out = runCommand(
                UI_DUMP_TIMEOUT_MS,
                "/system/bin/uiautomator",
                "dump",
                "--display-id",
                displayId.toString(),
                UI_DUMP_PATH,
            )
            if (out.exitCode != 0 || !dumpFile.exists()) {
                return null
            }
        } else {
            runCommand(UI_DUMP_TIMEOUT_MS, "/system/bin/uiautomator", "dump", UI_DUMP_PATH)
        }
        if (!dumpFile.exists()) return null
        val xml = runCatching { dumpFile.readText(Charsets.UTF_8) }.getOrNull()
        runCatching { dumpFile.delete() }
        return xml?.takeIf { it.isNotBlank() && it.contains("<hierarchy") }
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
        if (pkg.isEmpty()) return false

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

    override fun bringAppToMainDisplay(packageName: String?): Boolean {
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty()) return false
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
        val safeWidth = width.coerceIn(360, 2160)
        val safeHeight = height.coerceIn(640, 3840)
        val safeDpi = densityDpi.coerceIn(120, 640)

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
        holder.lastFramePng = null
        runCatching { holder.virtualDisplay.release() }
        runCatching { holder.imageReader.close() }
        return true
    }

    override fun getLastVirtualDisplayError(): String? = lastVirtualDisplayError

    private fun releaseAllVirtualDisplays() {
        val keys = virtualDisplays.keys.toList()
        for (id in keys) {
            releaseVirtualDisplay(id)
        }
    }

    private fun resolveContextForDisplayManager(): Context? {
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
        var image = runCatching { holder.imageReader.acquireLatestImage() }.getOrNull()
        if (image == null && holder.lastFramePng == null) {
            // Give SurfaceFlinger a brief window to deliver the initial frame after launch.
            runCatching { Thread.sleep(120L) }
            image = runCatching { holder.imageReader.acquireLatestImage() }.getOrNull()
        }
        if (image == null) {
            return holder.lastFramePng
        }
        var rawBitmap: Bitmap? = null
        var croppedBitmap: Bitmap? = null
        return try {
            val planes = image.planes
            if (planes.isEmpty()) return holder.lastFramePng
            val buffer = planes[0].buffer ?: return holder.lastFramePng
            val pixelStride = planes[0].pixelStride
            val rowStride = planes[0].rowStride
            val rowPadding = rowStride - pixelStride * image.width
            val bitmapWidth = image.width + (if (pixelStride > 0) rowPadding / pixelStride else 0)
            if (bitmapWidth <= 0 || image.height <= 0) return holder.lastFramePng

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

            ByteArrayOutputStream().use { out ->
                if (!finalBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) return holder.lastFramePng
                out.toByteArray().takeIf { it.isNotEmpty() }?.also { fresh ->
                    holder.lastFramePng = fresh
                } ?: holder.lastFramePng
            }
        } catch (_: Throwable) {
            holder.lastFramePng
        } finally {
            runCatching { image.close() }
            runCatching { croppedBitmap?.recycle() }
            runCatching { rawBitmap?.recycle() }
        }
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

    private fun runCommand(timeoutMs: Long, vararg command: String): CommandOutput {
        val process: Process = try {
            ProcessBuilder(*command).redirectErrorStream(false).start()
        } catch (t: Throwable) {
            return CommandOutput(
                exitCode = EXIT_START_FAILED,
                stdoutBytes = ByteArray(0),
                stderrText = t.message ?: "failed to start process: ${command.firstOrNull()}",
            )
        }

        val stdout = ByteArrayOutputStream()
        val stderr = ByteArrayOutputStream()
        val stdoutDrainer = drainAsync(process.inputStream, stdout)
        val stderrDrainer = drainAsync(process.errorStream, stderr)

        val finished = try {
            process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }

        if (!finished) {
            process.destroyForcibly()
            runCatching { process.waitFor(WAIT_AFTER_DESTROY_MS, TimeUnit.MILLISECONDS) }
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

    private fun drainAsync(input: InputStream, sink: ByteArrayOutputStream): Thread {
        val thread = Thread {
            try {
                input.use { stream ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) break
                        if (read > 0) {
                            synchronized(sink) { sink.write(buffer, 0, read) }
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

    private fun formatCommandOutput(output: CommandOutput): String {
        val stdout = output.stdoutText().trimEnd()
        val stderr = output.stderrText.trim()
        return when {
            output.exitCode == 0 && stdout.isEmpty() && stderr.isNotEmpty() -> stderr
            output.exitCode == 0 -> stdout
            stderr.isNotEmpty() && stdout.isEmpty() -> "ERROR(exit=${output.exitCode}): $stderr"
            stderr.isNotEmpty() -> "$stdout\nERROR(exit=${output.exitCode}): $stderr"
            stdout.isEmpty() -> "ERROR(exit=${output.exitCode})"
            else -> "$stdout\nERROR(exit=${output.exitCode})"
        }
    }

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

    private fun parseForegroundFromWindowDump(text: String): String? {
        text.lineSequence().firstOrNull { it.contains("mCurrentFocus=") }
            ?.let { parseComponentFromLine(it) }
            ?.let { return it }
        text.lineSequence().firstOrNull { it.contains("mFocusedApp=") }
            ?.let { parseComponentFromLine(it) }
            ?.let { return it }
        return null
    }

    private fun parseForegroundFromWindowDumpForDisplay(text: String, displayId: Int): String? {
        var inTargetSection = false
        val targetMarker = "mDisplayId=$displayId"
        val sectionLines = mutableListOf<String>()
        for (line in text.lineSequence()) {
            if (line.contains("Display:") && line.contains("mDisplayId=")) {
                inTargetSection = line.contains(targetMarker)
            }
            if (inTargetSection) {
                sectionLines.add(line)
            }
        }
        if (sectionLines.isEmpty()) return null
        val sectionText = sectionLines.joinToString("\n")
        return parseForegroundFromWindowDump(sectionText)
    }

    private fun parseForegroundFromActivityDump(text: String): String? {
        for (marker in ACTIVITY_FOCUS_MARKERS) {
            text.lineSequence().firstOrNull { it.contains(marker) }
                ?.let { parseComponentFromLine(it) }
                ?.let { return it }
        }
        return null
    }

    private fun parseForegroundFromActivityDumpForDisplay(text: String, displayId: Int): String? {
        var inTargetSection = false
        val targetHeader = "Display #$displayId"
        val sectionLines = mutableListOf<String>()
        for (line in text.lineSequence()) {
            val trimmed = line.trimStart()
            if (trimmed.startsWith("Display #")) {
                inTargetSection = trimmed.startsWith(targetHeader)
            }
            if (inTargetSection) {
                sectionLines.add(line)
            }
        }
        if (sectionLines.isEmpty()) return null
        return parseForegroundFromActivityDump(sectionLines.joinToString("\n"))
    }

    private fun parseComponentFromLine(line: String): String? {
        return COMPONENT_IN_LINE_REGEX.find(line)?.value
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
        private const val UI_DUMP_PATH = "/data/local/tmp/mobile_agent_uidump.xml"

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
        private const val COMMAND_TIMEOUT_MS = 15_000L
        private const val SCREENSHOT_TIMEOUT_MS = 15_000L
        private const val UI_DUMP_TIMEOUT_MS = 20_000L
        private const val INPUT_TIMEOUT_MS = 10_000L
        private const val MAX_GESTURE_DURATION_MS = 60_000L
        private const val RESOLVE_TIMEOUT_MS = 8_000L
        private const val APP_LAUNCH_TIMEOUT_MS = 12_000L
        private const val FOREGROUND_TIMEOUT_MS = 8_000L
        private const val WAIT_AFTER_DESTROY_MS = 500L
        private const val STREAM_JOIN_TIMEOUT_MS = 1_500L
        private const val ASCII_PRINTABLE_MIN = 0x20
        private const val ASCII_PRINTABLE_MAX = 0x7E
        private val ACTIVITY_FOCUS_MARKERS = listOf(
            "mResumedActivity",
            "ResumedActivity",
            "mFocusedActivity",
        )
        private val COMPONENT_REGEX = Regex("^[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+/[A-Za-z0-9_.$]+$")
        private val COMPONENT_IN_LINE_REGEX = Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+/[A-Za-z0-9_.$]+")

        private fun isPrintableAscii(text: String): Boolean =
            text.all { it.code in ASCII_PRINTABLE_MIN..ASCII_PRINTABLE_MAX }
    }
}
