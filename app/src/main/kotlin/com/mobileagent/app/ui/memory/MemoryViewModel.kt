package com.mobileagent.app.ui.memory

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mobileagent.app.runtime.AgentExecutionCoordinator
import com.mobileagent.core.agent.SkillCodec
import com.mobileagent.core.agent.device.DeviceAutomationGateway
import com.mobileagent.core.data.repository.MemoryRepository
import com.mobileagent.core.data.repository.SkillRepository
import com.mobileagent.core.model.InstalledAppInfo
import com.mobileagent.core.model.MemoryEntry
import com.mobileagent.core.model.MemoryScope
import com.mobileagent.core.model.SkillDefinition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

class MemoryViewModel(
    private val memoryRepository: MemoryRepository,
    private val skillRepository: SkillRepository,
    private val deviceGateway: DeviceAutomationGateway,
    private val coordinator: AgentExecutionCoordinator,
) : ViewModel() {

    private val memories: StateFlow<List<MemoryEntry>> = memoryRepository.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val skills: StateFlow<List<SkillDefinition>> = skillRepository.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val globalPreferencesEntry: StateFlow<MemoryEntry?> = memories
        .map { entries -> selectPrimaryGlobalEntry(entries) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val extraGlobalEntries: StateFlow<List<MemoryEntry>> = memories
        .map { entries ->
            val primary = selectPrimaryGlobalEntry(entries) ?: return@map emptyList<MemoryEntry>()
            entries.filter { it.scope == MemoryScope.GLOBAL && it.id != primary.id }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val appHints: StateFlow<List<MemoryEntry>> = memories
        .map { entries ->
            entries
                .filter { it.scope == MemoryScope.APP_HINT }
                .sortedByDescending { it.updatedAt }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppInfo>> = _installedApps.asStateFlow()

    private val _installedAppsLoading = MutableStateFlow(false)
    val installedAppsLoading: StateFlow<Boolean> = _installedAppsLoading.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private var loadAppsJob: Job? = null
    private var loadAppsRequestSeq = 0L

    // region Skills & Macros

    fun saveSkill(
        existing: SkillDefinition?,
        name: String,
        description: String,
        triggersRaw: String,
        packagesRaw: String,
        mcpToolsRaw: String,
        instructionsMarkdown: String,
        enabled: Boolean,
    ) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) {
            _statusMessage.value = "请填写技能名称"
            return
        }
        val triggers = splitTagList(triggersRaw)
        val packages = splitTagList(packagesRaw)
        val mcpTools = splitTagList(mcpToolsRaw)
        viewModelScope.launch {
            try {
                val now = System.currentTimeMillis()
                val skill = SkillDefinition(
                    id = existing?.id ?: "skill_${UUID.randomUUID()}",
                    name = cleanName,
                    description = description.trim(),
                    triggerKeywords = triggers,
                    packageNames = packages,
                    instructionsMarkdown = instructionsMarkdown.trim(),
                    mcpTools = mcpTools,
                    macroPlan = existing?.macroPlan,
                    enabled = enabled,
                    createdAt = existing?.createdAt ?: now,
                    updatedAt = now,
                )
                skillRepository.upsert(skill)
                _statusMessage.value = if (existing == null) "已创建技能「$cleanName」" else "已更新技能「$cleanName」"
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _statusMessage.value = "保存技能失败：${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun toggleSkillEnabled(skill: SkillDefinition, enabled: Boolean) {
        if (skill.enabled == enabled) return
        viewModelScope.launch {
            try {
                skillRepository.upsert(skill.copy(enabled = enabled))
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _statusMessage.value = "切换技能状态失败：${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun deleteSkill(skill: SkillDefinition) {
        viewModelScope.launch {
            try {
                skillRepository.delete(skill.id)
                _statusMessage.value = "已删除技能「${skill.name}」"
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _statusMessage.value = "删除技能失败：${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun runSkillMacro(
        skill: SkillDefinition,
        parameterValues: Map<String, String> = emptyMap(),
    ) {
        if (coordinator.runtimeState.value.isRunning) {
            _statusMessage.value = "当前已有任务正在执行，请等待完成或先急停"
            return
        }
        if (skill.hasMacro) {
            coordinator.startSkillMacro(skill, parameterValues = parameterValues)
            _statusMessage.value = "已启动快捷宏「${skill.name}」（零 Token 快路径）"
        } else {
            val prompt = skill.triggerKeywords.firstOrNull()?.takeIf { it.isNotBlank() } ?: skill.name
            coordinator.startRun(sessionId = null, rawText = prompt)
            _statusMessage.value = "已按技能「${skill.name}」触发任务"
        }
    }

    fun exportSkillJson(skill: SkillDefinition): String = SkillCodec.encodeSkillToJson(skill)

    fun exportSkillMarkdown(skill: SkillDefinition): String = SkillCodec.encodeSkillToMarkdown(skill)

    fun exportAllSkillsJson(): String? {
        val current = skills.value
        if (current.isEmpty()) {
            _statusMessage.value = "当前暂无可导出的技能"
            return null
        }
        return SkillCodec.encodeBundleToJson(current)
    }

    fun exportAllSkillsMarkdown(): String? {
        val current = skills.value
        if (current.isEmpty()) {
            _statusMessage.value = "当前暂无可导出的技能"
            return null
        }
        return SkillCodec.encodeSkillsToMarkdown(current)
    }

    fun importSkillsText(rawText: String) {
        viewModelScope.launch {
            val parsed = SkillCodec.importAuto(rawText)
            parsed.onSuccess { imported ->
                skillRepository.upsertAll(imported)
                _statusMessage.value = "成功导入 ${imported.size} 个技能（支持 JSON / Markdown）"
            }.onFailure { err ->
                _statusMessage.value = "导入失败：${err.message ?: "格式无法识别"}"
            }
        }
    }

    // endregion

    // region Global Preferences & App Hints

    fun saveGlobalPreferences(content: String, enabled: Boolean) {
        val trimmedContent = content.trim()
        val existingId = globalPreferencesEntry.value?.id
        viewModelScope.launch {
            try {
                if (trimmedContent.isEmpty()) {
                    if (existingId != null) {
                        memoryRepository.delete(existingId)
                        _statusMessage.value = "已清空全局个人偏好"
                    } else {
                        _statusMessage.value = "未填写偏好内容，未保存"
                    }
                    return@launch
                }
                memoryRepository.upsert(
                    MemoryEntry(
                        id = existingId ?: GLOBAL_PREFERENCE_ID,
                        scope = MemoryScope.GLOBAL,
                        packageName = null,
                        title = GLOBAL_PREFERENCE_TITLE,
                        content = trimmedContent,
                        enabled = enabled,
                    ),
                )
                _statusMessage.value = if (enabled) {
                    "已保存全局个人偏好"
                } else {
                    "已保存全局个人偏好（已停用，不会注入 Prompt）"
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _statusMessage.value = "保存全局个人偏好失败：${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun saveAppHint(
        existingId: String?,
        packageName: String,
        title: String,
        content: String,
        enabled: Boolean,
    ) {
        val trimmedPackage = packageName.trim()
        val trimmedContent = content.trim()
        val normalizedTitle = title.trim().ifBlank { trimmedPackage }
        when {
            trimmedPackage.isEmpty() -> {
                _statusMessage.value = "请填写应用包名（packageName）"
                return
            }

            !isValidPackageName(trimmedPackage) -> {
                _statusMessage.value = "包名格式不正确，应类似 com.tencent.mm"
                return
            }

            trimmedContent.isEmpty() -> {
                _statusMessage.value = "请填写提示词内容"
                return
            }
        }

        viewModelScope.launch {
            try {
                val isUpdate = existingId != null && appHints.value.any { it.id == existingId }
                val targetId = existingId?.takeIf { it.isNotBlank() }
                    ?: "app_hint_${UUID.randomUUID()}"
                memoryRepository.upsert(
                    MemoryEntry(
                        id = targetId,
                        scope = MemoryScope.APP_HINT,
                        packageName = trimmedPackage,
                        title = normalizedTitle,
                        content = trimmedContent,
                        enabled = enabled,
                    ),
                )
                _statusMessage.value = if (isUpdate) {
                    "已更新 App 提示：$normalizedTitle"
                } else {
                    "已添加 App 提示：$normalizedTitle"
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _statusMessage.value = "保存 App 提示失败：${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun toggleMemoryEnabled(entry: MemoryEntry, enabled: Boolean) {
        if (entry.enabled == enabled) return
        viewModelScope.launch {
            try {
                memoryRepository.upsert(entry.copy(enabled = enabled))
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _statusMessage.value = "更新启用状态失败：${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun deleteMemory(id: String) {
        viewModelScope.launch {
            try {
                val title = appHints.value.firstOrNull { it.id == id }?.title
                    ?: extraGlobalEntries.value.firstOrNull { it.id == id }?.title
                    ?: globalPreferencesEntry.value?.takeIf { it.id == id }?.title
                memoryRepository.delete(id)
                _statusMessage.value = if (title != null) "已删除「$title」" else "已删除记忆条目"
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _statusMessage.value = "删除记忆条目失败：${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun loadInstalledApps(query: String? = null) {
        loadAppsJob?.cancel()
        val requestId = ++loadAppsRequestSeq
        val normalizedQuery = query?.trim()?.takeIf { it.isNotEmpty() }
        loadAppsJob = viewModelScope.launch {
            _installedAppsLoading.value = true
            try {
                val apps = deviceGateway.listApps(normalizedQuery)
                    .sortedWith(
                        compareBy<InstalledAppInfo> { it.appName.lowercase(Locale.ROOT) }
                            .thenBy { it.packageName },
                    )
                if (requestId == loadAppsRequestSeq) {
                    _installedApps.value = apps
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (requestId == loadAppsRequestSeq) {
                    _statusMessage.value = "读取已安装应用失败：${e.message ?: e.javaClass.simpleName}"
                }
            } finally {
                if (requestId == loadAppsRequestSeq) {
                    _installedAppsLoading.value = false
                }
            }
        }
    }

    fun notifyMessage(message: String) {
        _statusMessage.value = message
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    // endregion

    companion object {
        const val GLOBAL_PREFERENCE_ID = "global_markdown_preferences"
        private const val GLOBAL_PREFERENCE_TITLE = "全局个人偏好"
    }
}

private fun splitTagList(raw: String): List<String> =
    raw.split(Regex("[,，、|\\n]"))
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()

private fun selectPrimaryGlobalEntry(entries: List<MemoryEntry>): MemoryEntry? {
    val globalEntries = entries.filter { it.scope == MemoryScope.GLOBAL }
    return globalEntries.firstOrNull { it.id == MemoryViewModel.GLOBAL_PREFERENCE_ID }
        ?: globalEntries.firstOrNull()
}

internal fun isValidPackageName(packageName: String): Boolean {
    if (packageName.isEmpty() || !packageName.contains('.')) return false
    return packageName.split('.').all { segment ->
        segment.isNotEmpty() && segment.all { ch ->
            ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '_'
        }
    }
}
