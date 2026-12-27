package com.mobileagent.core.data.repository

import android.content.Context
import com.mobileagent.core.model.ExecutionDisplayMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

class OverlayPreferencesRepository(context: Context) {
    private val appContext = context.applicationContext
    private val prefs by lazy {
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val stringListSerializer = ListSerializer(String.serializer())

    private val _floatingBallEnabled: MutableStateFlow<Boolean> by lazy {
        MutableStateFlow(prefs.getBoolean(KEY_FLOATING_BALL_ENABLED, false))
    }
    val floatingBallEnabled: StateFlow<Boolean>
        get() = _floatingBallEnabled.asStateFlow()

    private val _recentCommands: MutableStateFlow<List<String>> by lazy {
        MutableStateFlow(loadRecentCommands())
    }
    val recentCommands: StateFlow<List<String>>
        get() = _recentCommands.asStateFlow()

    private val _selectedMcpServerIds: MutableStateFlow<Set<String>?> by lazy {
        MutableStateFlow(loadSelectedMcpServerIds())
    }
    val selectedMcpServerIds: StateFlow<Set<String>?>
        get() = _selectedMcpServerIds.asStateFlow()

    private val _executionDisplayMode: MutableStateFlow<ExecutionDisplayMode> by lazy {
        MutableStateFlow(loadExecutionDisplayMode())
    }
    val executionDisplayMode: StateFlow<ExecutionDisplayMode>
        get() = _executionDisplayMode.asStateFlow()

    private val _preferredBackendName: MutableStateFlow<String> by lazy {
        MutableStateFlow(loadPreferredBackendName())
    }
    val preferredBackendName: StateFlow<String>
        get() = _preferredBackendName.asStateFlow()

    private val _maxAgentSteps: MutableStateFlow<Int> by lazy {
        MutableStateFlow(loadMaxAgentSteps())
    }
    val maxAgentSteps: StateFlow<Int>
        get() = _maxAgentSteps.asStateFlow()

    @Synchronized
    fun setExecutionDisplayMode(mode: ExecutionDisplayMode) {
        prefs.edit().putString(KEY_EXECUTION_DISPLAY_MODE, mode.name).apply()
        _executionDisplayMode.value = mode
    }

    @Synchronized
    fun setPreferredBackendName(backendName: String) {
        val normalized = normalizeBackendName(backendName)
        prefs.edit().putString(KEY_PREFERRED_BACKEND, normalized).apply()
        _preferredBackendName.value = normalized
    }

    @Synchronized
    fun setMaxAgentSteps(maxSteps: Int) {
        val clamped = clampMaxAgentSteps(maxSteps)
        prefs.edit().putInt(KEY_MAX_AGENT_STEPS, clamped).apply()
        _maxAgentSteps.value = clamped
    }

    @Synchronized
    fun setFloatingBallEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_FLOATING_BALL_ENABLED, enabled).apply()
        _floatingBallEnabled.value = enabled
    }

    @Synchronized
    fun recordRecentCommand(command: String) {
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return
        val updated = (listOf(trimmed) + _recentCommands.value.filterNot { it == trimmed })
            .take(MAX_RECENT_COMMANDS)
        prefs.edit()
            .putString(KEY_RECENT_COMMANDS, json.encodeToString(stringListSerializer, updated))
            .apply()
        _recentCommands.value = updated
    }

    @Synchronized
    fun setSelectedMcpServerIds(serverIds: Set<String>?) {
        val editor = prefs.edit().putBoolean(KEY_HAS_CUSTOM_MCP_SELECTION, serverIds != null)
        if (serverIds != null) {
            editor.putString(
                KEY_SELECTED_MCP_SERVER_IDS,
                json.encodeToString(stringListSerializer, serverIds.toList()),
            )
        } else {
            editor.remove(KEY_SELECTED_MCP_SERVER_IDS)
        }
        editor.apply()
        _selectedMcpServerIds.value = serverIds
    }

    private fun loadRecentCommands(): List<String> {
        val raw = prefs.getString(KEY_RECENT_COMMANDS, null) ?: return emptyList()
        return runCatching {
            json.decodeFromString(stringListSerializer, raw)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(MAX_RECENT_COMMANDS)
        }.getOrDefault(emptyList())
    }

    private fun loadSelectedMcpServerIds(): Set<String>? {
        if (!prefs.getBoolean(KEY_HAS_CUSTOM_MCP_SELECTION, false)) return null
        val raw = prefs.getString(KEY_SELECTED_MCP_SERVER_IDS, null) ?: return emptySet()
        return runCatching {
            json.decodeFromString(stringListSerializer, raw).toSet()
        }.getOrDefault(emptySet())
    }

    private fun loadExecutionDisplayMode(): ExecutionDisplayMode {
        val raw = prefs.getString(KEY_EXECUTION_DISPLAY_MODE, null) ?: return ExecutionDisplayMode.MAIN_SCREEN
        return runCatching { ExecutionDisplayMode.valueOf(raw) }.getOrDefault(ExecutionDisplayMode.MAIN_SCREEN)
    }

    private fun loadPreferredBackendName(): String {
        val raw = prefs.getString(KEY_PREFERRED_BACKEND, null)
        return normalizeBackendName(raw)
    }

    private fun loadMaxAgentSteps(): Int {
        val stored = prefs.getInt(KEY_MAX_AGENT_STEPS, DEFAULT_MAX_AGENT_STEPS)
        return clampMaxAgentSteps(stored)
    }

    companion object {
        const val BACKEND_ACCESSIBILITY = "ACCESSIBILITY"
        const val BACKEND_SHIZUKU = "SHIZUKU"
        const val DEFAULT_MAX_AGENT_STEPS = 25
        const val MIN_MAX_AGENT_STEPS = 10
        const val MAX_MAX_AGENT_STEPS = 100
        val STEP_BUDGET_PRESETS = listOf(15, 25, 40, 60)

        fun normalizeBackendName(raw: String?): String = when (raw?.trim()?.uppercase()) {
            BACKEND_SHIZUKU -> BACKEND_SHIZUKU
            else -> BACKEND_ACCESSIBILITY
        }

        fun clampMaxAgentSteps(steps: Int): Int = steps.coerceIn(MIN_MAX_AGENT_STEPS, MAX_MAX_AGENT_STEPS)

        private const val PREFS_NAME = "mobile_agent_overlay_prefs"
        private const val KEY_FLOATING_BALL_ENABLED = "floatingBallEnabled"
        private const val KEY_RECENT_COMMANDS = "recentCommands"
        private const val KEY_SELECTED_MCP_SERVER_IDS = "selectedMcpServerIds"
        private const val KEY_HAS_CUSTOM_MCP_SELECTION = "hasCustomMcpSelection"
        private const val KEY_EXECUTION_DISPLAY_MODE = "executionDisplayMode"
        private const val KEY_PREFERRED_BACKEND = "preferredBackend"
        private const val KEY_MAX_AGENT_STEPS = "maxAgentSteps"
        private const val MAX_RECENT_COMMANDS = 6
    }
}
