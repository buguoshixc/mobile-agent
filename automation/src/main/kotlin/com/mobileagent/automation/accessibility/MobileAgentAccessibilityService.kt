package com.mobileagent.automation.accessibility

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import com.mobileagent.core.model.ForegroundAppInfo
import java.util.concurrent.ConcurrentHashMap

/**
 * Accessibility service that records UI activity timestamps and foreground app changes for the
 * automation layer. All state is published through [AccessibilityServiceHolder].
 */
class MobileAgentAccessibilityService : AccessibilityService() {

    private val appLabelCache = ConcurrentHashMap<String, String>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        AccessibilityServiceHolder.onServiceConnected(this)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        appLabelCache.clear()
        AccessibilityServiceHolder.onServiceDisconnected(this)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        appLabelCache.clear()
        AccessibilityServiceHolder.onServiceDisconnected(this)
        super.onDestroy()
    }

    override fun onInterrupt() = Unit

    @SuppressLint("SwitchIntDef")
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val pkg = event.packageName?.toString()?.takeIf { it.isNotBlank() }
                val cls = event.className?.toString()?.takeIf { it.isNotBlank() }
                if (shouldTrackForegroundWindow(pkg, cls, packageName)) {
                    val safePkg = pkg!!
                    AccessibilityServiceHolder.recordUiEvent(
                        foregroundApp = ForegroundAppInfo(
                            packageName = safePkg,
                            appName = resolveAppName(safePkg),
                            activityName = cls,
                        ),
                    )
                } else {
                    // Own-app, systemui, IME, and transient popup window changes must not
                    // overwrite the tracked foreground app.
                    AccessibilityServiceHolder.recordUiEvent()
                }
            }

            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_SCROLLED,
            -> AccessibilityServiceHolder.recordUiEvent()

            else -> Unit
        }
    }

    private fun resolveAppName(pkg: String): String {
        appLabelCache[pkg]?.let { return it }
        val resolved = try {
            val pm = packageManager
            val appInfo = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(appInfo)?.toString()?.takeIf { it.isNotBlank() } ?: pkg
        } catch (t: Throwable) {
            pkg
        }
        if (appLabelCache.size >= MAX_LABEL_CACHE_SIZE) {
            appLabelCache.clear()
        }
        appLabelCache[pkg] = resolved
        return resolved
    }

    companion object {
        private const val MAX_LABEL_CACHE_SIZE = 256
        private val IGNORED_PACKAGES = setOf(
            "com.android.systemui",
        )
        private val IGNORED_CLASS_TOKENS = listOf(
            "toast",
            "popupwindow",
            "inputmethod",
            "softinputwindow",
        )
        private val IME_PACKAGE_TOKENS = listOf(
            "inputmethod",
            ".ime",
            "keyboard",
            "gboard",
            "sogou.inputmethod",
            "baidu.input",
            "iflytek.inputmethod",
        )

        internal fun shouldTrackForegroundWindow(
            packageName: String?,
            className: String?,
            ownPackage: String,
        ): Boolean {
            val pkg = packageName?.trim().orEmpty()
            if (pkg.isEmpty() || pkg == ownPackage) return false
            val pkgLower = pkg.lowercase()
            if (pkgLower in IGNORED_PACKAGES) return false
            if (IME_PACKAGE_TOKENS.any { pkgLower.contains(it) }) return false
            val clsLower = className?.trim().orEmpty().lowercase()
            if (clsLower.isNotEmpty() && IGNORED_CLASS_TOKENS.any { clsLower.contains(it) }) {
                return false
            }
            return true
        }
    }
}
