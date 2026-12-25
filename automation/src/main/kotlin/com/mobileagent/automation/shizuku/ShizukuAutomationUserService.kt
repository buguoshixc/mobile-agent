package com.mobileagent.automation.shizuku

import android.content.Context
import android.os.ParcelFileDescriptor
import android.os.Process as AndroidProcess
import androidx.annotation.Keep
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.system.exitProcess

/**
 * Shizuku UserService running in a shell-uid process. Exposes shell-backed automation primitives
 * over [IShizukuAutomationService].
 *
 * Every command is executed through [ProcessBuilder] with an explicit argument list (no shell
 * interpolation) and a hard timeout so a stuck command can never block the user service forever.
 * Only [execCommand] intentionally runs an arbitrary caller-provided shell command.
 */
@Keep
class ShizukuAutomationUserService() : IShizukuAutomationService.Stub() {

    @Suppress("unused")
    private var appContext: Context? = null

    constructor(context: Context) : this() {
        appContext = context.applicationContext ?: context
    }

    override fun destroy() {
        exitProcess(0)
    }

    override fun execCommand(command: String?): String? {
        val cmd = command?.trim()
        if (cmd.isNullOrEmpty()) return "ERROR: empty command"
        val output = runCommand(COMMAND_TIMEOUT_MS, "/system/bin/sh", "-c", cmd)
        return formatCommandOutput(output)
    }

    private val screenshotSeq = AtomicLong(0)

    override fun takeScreenshotPng(): ByteArray? {
        val output = runCommand(SCREENSHOT_TIMEOUT_MS, "/system/bin/screencap", "-p")
        val pngBytes = output.snapshotStdout()
        return if (output.exitCode == 0 && pngBytes.isNotEmpty()) {
            pngBytes
        } else {
            null
        }
    }

    override fun takeScreenshotPfd(): ParcelFileDescriptor? {
        val file = File(
            "/data/local/tmp/mobile_agent_screencap_${AndroidProcess.myPid()}_${screenshotSeq.incrementAndGet()}.png",
        )
        runCatching { if (file.exists()) file.delete() }
        val output = runCommand(SCREENSHOT_TIMEOUT_MS, "/system/bin/screencap", "-p", file.absolutePath)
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

    override fun dumpUiHierarchyXml(): String? {
        val dumpFile = File(UI_DUMP_PATH)
        runCatching { if (dumpFile.exists()) dumpFile.delete() }
        runCommand(UI_DUMP_TIMEOUT_MS, "/system/bin/uiautomator", "dump", UI_DUMP_PATH)
        if (!dumpFile.exists()) return null
        val xml = runCatching { dumpFile.readText(Charsets.UTF_8) }.getOrNull()
        runCatching { dumpFile.delete() }
        return xml?.takeIf { it.isNotBlank() && it.contains("<hierarchy") }
    }

    override fun tap(x: Int, y: Int): Boolean {
        val output = runCommand(INPUT_TIMEOUT_MS, "/system/bin/input", "tap", x.toString(), y.toString())
        return output.exitCode == 0
    }

    override fun longPress(x: Int, y: Int, durationMs: Long): Boolean {
        val duration = durationMs.coerceAtLeast(1L)
        val output = runCommand(
            INPUT_TIMEOUT_MS + duration.coerceAtMost(MAX_GESTURE_DURATION_MS),
            "/system/bin/input",
            "swipe",
            x.toString(),
            y.toString(),
            x.toString(),
            y.toString(),
            duration.toString(),
        )
        return output.exitCode == 0
    }

    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean {
        val duration = durationMs.coerceAtLeast(1L)
        val output = runCommand(
            INPUT_TIMEOUT_MS + duration.coerceAtMost(MAX_GESTURE_DURATION_MS),
            "/system/bin/input",
            "swipe",
            x1.toString(),
            y1.toString(),
            x2.toString(),
            y2.toString(),
            duration.toString(),
        )
        return output.exitCode == 0
    }

    override fun inputTextAscii(text: String?): Boolean {
        if (text.isNullOrEmpty()) return false
        if (!isPrintableAscii(text) || text.contains("%s")) return false
        // `input text` expects spaces encoded as %s.
        val encoded = text.replace(" ", "%s")
        val output = runCommand(INPUT_TIMEOUT_MS, "/system/bin/input", "text", encoded)
        return output.exitCode == 0
    }

    override fun pressKeyCode(keyCode: Int): Boolean {
        if (keyCode <= 0) return false
        val output = runCommand(INPUT_TIMEOUT_MS, "/system/bin/input", "keyevent", keyCode.toString())
        return output.exitCode == 0
    }

    override fun startApp(packageName: String?): Boolean {
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty()) return false

        val component = resolveLauncherComponent(pkg)
        if (component != null) {
            val startOutput = runCommand(APP_LAUNCH_TIMEOUT_MS, "/system/bin/am", "start", "-n", component)
            if (startOutput.exitCode == 0 && !containsAmError(startOutput)) {
                return true
            }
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

    override fun getForegroundComponent(): String? {
        val windowDump = runCommand(FOREGROUND_TIMEOUT_MS, "/system/bin/dumpsys", "window", "displays")
        if (windowDump.exitCode == 0) {
            parseForegroundFromWindowDump(windowDump.stdoutText())?.let { return it }
        }
        val activityDump = runCommand(FOREGROUND_TIMEOUT_MS, "/system/bin/dumpsys", "activity", "activities")
        if (activityDump.exitCode == 0) {
            parseForegroundFromActivityDump(activityDump.stdoutText())?.let { return it }
        }
        return null
    }

    // region Command execution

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

    private fun parseForegroundFromActivityDump(text: String): String? {
        for (marker in ACTIVITY_FOCUS_MARKERS) {
            text.lineSequence().firstOrNull { it.contains(marker) }
                ?.let { parseComponentFromLine(it) }
                ?.let { return it }
        }
        return null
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
        private const val UI_DUMP_PATH = "/data/local/tmp/mobile_agent_uidump.xml"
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
        // Substring match covers both `mResumedActivity:` (older releases) and
        // `topResumedActivity=` (Android 13+) dump formats.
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
