package com.mobileagent.app.ui.trace

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mobileagent.core.agent.MacroPlanExtractor
import com.mobileagent.core.data.repository.ChatRepository
import com.mobileagent.core.data.repository.SkillRepository
import com.mobileagent.core.model.ExecutionRun
import com.mobileagent.core.model.ExecutionStep
import com.mobileagent.core.model.ExecutionStepType
import com.mobileagent.core.model.MacroPlan
import com.mobileagent.core.model.SafetyDecision
import com.mobileagent.core.model.SkillDefinition
import com.mobileagent.core.model.ToolNamespace
import com.mobileagent.core.model.TraceAttachmentCacheManager
import com.mobileagent.core.model.TraceCacheCleanupReport
import com.mobileagent.core.model.TraceCacheStats
import com.mobileagent.core.model.TraceExportSummary
import com.mobileagent.core.model.TraceSanitizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class TraceStepFilter(val label: String) {
    ALL("全部"),
    LLM("LLM"),
    MCP("MCP 报文"),
    GUI("GUI 操屏"),
    SAFETY("审批/接管"),
    ERROR("错误"),
}

object TraceStepClassifier {
    fun matches(step: ExecutionStep, filter: TraceStepFilter): Boolean = when (filter) {
        TraceStepFilter.ALL -> true
        TraceStepFilter.LLM -> step.stepType == ExecutionStepType.PLANNING ||
            step.stepType == ExecutionStepType.LLM_RESPONSE ||
            step.stepType == ExecutionStepType.FINAL_ANSWER

        TraceStepFilter.MCP -> step.toolName?.startsWith(ToolNamespace.MCP_PREFIX) == true
        TraceStepFilter.GUI -> step.toolName?.startsWith(ToolNamespace.DEVICE_PREFIX) == true
        TraceStepFilter.SAFETY -> step.stepType == ExecutionStepType.APPROVAL ||
            step.stepType == ExecutionStepType.HUMAN_TAKEOVER ||
            step.stepType == ExecutionStepType.SAFETY_CHECK ||
            step.safetyDecision == SafetyDecision.CONFIRM_REQUIRED ||
            step.safetyDecision == SafetyDecision.APPROVED ||
            step.safetyDecision == SafetyDecision.DENIED ||
            step.safetyDecision == SafetyDecision.BLOCKED ||
            step.safetyDecision == SafetyDecision.HUMAN_TAKEOVER

        TraceStepFilter.ERROR -> step.stepType == ExecutionStepType.ERROR
    }

    fun isMcpStep(step: ExecutionStep): Boolean =
        step.toolName?.startsWith(ToolNamespace.MCP_PREFIX) == true

    fun isGuiStep(step: ExecutionStep): Boolean =
        step.toolName?.startsWith(ToolNamespace.DEVICE_PREFIX) == true
}

class TraceInspectorViewModel(
    val runId: String,
    chatRepository: ChatRepository,
    private val skillRepository: SkillRepository? = null,
    private val cacheManager: TraceAttachmentCacheManager? = null,
) : ViewModel() {

    val run: StateFlow<ExecutionRun?> = chatRepository.observeRun(runId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val steps: StateFlow<List<ExecutionStep>> = chatRepository.observeSteps(runId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _selectedFilter = MutableStateFlow(TraceStepFilter.ALL)
    val selectedFilter: StateFlow<TraceStepFilter> = _selectedFilter.asStateFlow()

    private val _expandGeneration = MutableStateFlow(0)
    val expandGeneration: StateFlow<Int> = _expandGeneration.asStateFlow()

    private val _defaultExpanded = MutableStateFlow(false)
    val defaultExpanded: StateFlow<Boolean> = _defaultExpanded.asStateFlow()

    private val _cacheStats = MutableStateFlow<TraceCacheStats?>(null)
    val cacheStats: StateFlow<TraceCacheStats?> = _cacheStats.asStateFlow()

    val summary: StateFlow<TraceExportSummary?> = combine(run, steps) { currentRun, currentSteps ->
        currentRun?.let { TraceSanitizer.buildSummary(it, currentSteps) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val filteredSteps: StateFlow<List<ExecutionStep>> = combine(steps, selectedFilter) { list, filter ->
        list.filter { TraceStepClassifier.matches(it, filter) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        refreshCacheStats()
    }

    fun setFilter(filter: TraceStepFilter) {
        _selectedFilter.value = filter
    }

    fun toggleAllExpanded() {
        _defaultExpanded.value = !_defaultExpanded.value
        _expandGeneration.value += 1
    }

    fun refreshCacheStats() {
        val manager = cacheManager ?: return
        viewModelScope.launch {
            val stats = withContext(Dispatchers.IO) { manager.getStats() }
            _cacheStats.value = stats
        }
    }

    fun touchAttachment(path: String) {
        val manager = cacheManager ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { manager.touch(File(path)) }
        }
    }

    suspend fun runCacheCleanup(): TraceCacheCleanupReport? {
        val manager = cacheManager ?: return null
        return withContext(Dispatchers.IO) {
            val report = manager.cleanup()
            _cacheStats.value = manager.getStats()
            report
        }
    }

    suspend fun buildExportJson(): String? {
        val currentRun = run.value ?: return null
        val currentSteps = steps.value
        return withContext(Dispatchers.Default) {
            TraceSanitizer.exportPrettyJson(
                run = currentRun,
                steps = currentSteps,
            )
        }
    }

    fun suggestedExportFileName(): String {
        val shortId = runId.replace(Regex("[^A-Za-z0-9_-]"), "").take(8).ifBlank { "trace" }
        return "mobile_agent_trace_${shortId}_sanitized.json"
    }

    fun previewExtractedMacro(
        defaultName: String = "快捷宏",
        parameterizeInputs: Boolean = false,
    ): MacroPlan? {
        val currentRun = run.value ?: return null
        return MacroPlanExtractor.extractFromTrace(
            run = currentRun,
            steps = steps.value,
            name = defaultName,
            parameterizeInputs = parameterizeInputs,
        )
    }

    suspend fun solidifyAsSkillMacro(
        name: String,
        triggersCsv: String,
        originalGoal: String,
        parameterizeInputs: Boolean = false,
    ): Result<SkillDefinition> {
        val repo = skillRepository
            ?: return Result.failure(IllegalStateException("SkillRepository 未初始化"))
        val currentRun = run.value
            ?: return Result.failure(IllegalStateException("当前轨迹尚未加载完成"))
        val triggers = triggersCsv.split(Regex("[,，、|]"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        val skill = MacroPlanExtractor.createSkillFromTrace(
            run = currentRun,
            steps = steps.value,
            name = name,
            triggerKeywords = triggers,
            originalGoal = originalGoal,
            parameterizeInputs = parameterizeInputs,
        ) ?: return Result.failure(IllegalStateException("当前轨迹中没有可复用的操屏或 MCP 工具步骤"))
        return try {
            repo.upsert(skill)
            Result.success(skill)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun writeSanitizedExportFile(context: Context): Result<File> {
        val jsonText = buildExportJson()
            ?: return Result.failure(IllegalStateException("当前轨迹尚未加载完成"))
        return withContext(Dispatchers.IO) {
            try {
                TraceExportCacheCleaner.prune(context.cacheDir)
                val exportDir = File(context.cacheDir, TraceExportCacheCleaner.EXPORTS_DIR_NAME).apply { mkdirs() }
                val file = File(exportDir, suggestedExportFileName())
                file.writeText(jsonText, Charsets.UTF_8)
                Result.success(file)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }
}

object TraceExportCacheCleaner {
    const val EXPORTS_DIR_NAME = "exports"
    private const val MAX_AGE_MS = 24L * 60L * 60L * 1000L
    private const val MAX_FILES = 10

    fun prune(
        cacheDir: File,
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = MAX_AGE_MS,
        maxFiles: Int = MAX_FILES,
    ): Int {
        val exportDir = File(cacheDir, EXPORTS_DIR_NAME)
        if (!exportDir.isDirectory) return 0
        val files = exportDir.listFiles()?.filter { it.isFile }.orEmpty()
        if (files.isEmpty()) return 0

        var deleted = 0
        val remaining = mutableListOf<File>()
        for (file in files) {
            if ((nowMs - file.lastModified()) > maxAgeMs) {
                if (file.delete()) deleted++
            } else {
                remaining.add(file)
            }
        }
        val excess = remaining.size - maxFiles.coerceAtLeast(0)
        if (excess > 0) {
            remaining
                .sortedBy { it.lastModified() }
                .take(excess)
                .forEach { file ->
                    if (file.delete()) deleted++
                }
        }
        return deleted
    }
}
