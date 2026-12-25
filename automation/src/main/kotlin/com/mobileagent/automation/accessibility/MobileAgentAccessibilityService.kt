package com.mobileagent.automation.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import com.mobileagent.core.model.ForegroundAppInfo

/**
 * Accessibility service that records UI activity timestamps and foreground app changes for the
 * automation layer. All state is published through [AccessibilityServiceHolder].
 */
class MobileAgentAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        AccessibilityServiceHolder.onServiceConnected(this)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        AccessibilityServiceHolder.onServiceDisconnected(this)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        AccessibilityServiceHolder.onServiceDisconnected(this)
        super.onDestroy()
    }

    override fun onInterrupt() = Unit

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val pkg = event.packageName?.toString()?.takeIf { it.isNotBlank() }
                if (pkg != null && pkg != packageName) {
                    AccessibilityServiceHolder.recordUiEvent(
                        foregroundApp = ForegroundAppInfo(
                            packageName = pkg,
                            appName = resolveAppName(pkg),
                            activityName = event.className?.toString(),
                        ),
                    )
                } else {
                    // Window changes inside our own app must not overwrite the tracked foreground app.
                    AccessibilityServiceHolder.recordUiEvent()
                }
            }

            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_SCROLLED,
            -> AccessibilityServiceHolder.recordUiEvent()
        }
    }

    private fun resolveAppName(pkg: String): String? {
        return try {
            val pm = packageManager
            val appInfo = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(appInfo)?.toString()?.takeIf { it.isNotBlank() } ?: pkg
        } catch (t: Throwable) {
            pkg
        }
    }
}
