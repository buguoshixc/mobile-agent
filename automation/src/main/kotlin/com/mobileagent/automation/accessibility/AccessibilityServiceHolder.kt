package com.mobileagent.automation.accessibility

import com.mobileagent.core.model.ForegroundAppInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Process-wide bridge between [MobileAgentAccessibilityService] (which is instantiated by the
 * system) and the automation controllers/perceptors that need to observe its state.
 */
object AccessibilityServiceHolder {
    private val lock = Any()

    @Volatile
    private var service: MobileAgentAccessibilityService? = null

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _lastUiChangeTimestampMs = MutableStateFlow(0L)
    val lastUiChangeTimestampMs: StateFlow<Long> = _lastUiChangeTimestampMs.asStateFlow()

    private val _lastForegroundApp = MutableStateFlow<ForegroundAppInfo?>(null)
    val lastForegroundApp: StateFlow<ForegroundAppInfo?> = _lastForegroundApp.asStateFlow()

    fun getService(): MobileAgentAccessibilityService? = service

    fun onServiceConnected(service: MobileAgentAccessibilityService) {
        synchronized(lock) {
            this.service = service
            _isConnected.value = true
        }
    }

    fun onServiceDisconnected(service: MobileAgentAccessibilityService) {
        synchronized(lock) {
            // Ignore stale callbacks from a previous instance that has already been replaced.
            if (this.service === service) {
                this.service = null
                _isConnected.value = false
                _lastForegroundApp.value = null
            }
        }
    }

    fun recordUiEvent(
        timestampMs: Long = System.currentTimeMillis(),
        foregroundApp: ForegroundAppInfo? = null,
    ) {
        _lastUiChangeTimestampMs.value = timestampMs
        if (foregroundApp != null) {
            _lastForegroundApp.value = foregroundApp
        }
    }
}
