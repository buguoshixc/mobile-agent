package com.mobileagent.app.ui.memory

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobileagent.app.ui.common.MacroParameterInputDialog
import com.mobileagent.app.ui.theme.AppEmptyStateCard
import com.mobileagent.app.ui.theme.AppFabShape
import com.mobileagent.app.ui.theme.appCardBorder
import com.mobileagent.app.ui.theme.appCardColors
import com.mobileagent.app.ui.theme.appSegmentedButtonColors
import com.mobileagent.app.ui.theme.appTopAppBarColors
import com.mobileagent.core.model.InstalledAppInfo
import com.mobileagent.core.model.MemoryEntry
import com.mobileagent.core.model.SkillDefinition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class MemoryTab(val label: String) {
    SKILLS("Skills 技能与宏"),
    PREFERENCES("偏好与 App 提示"),
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MemoryScreen(
    viewModel: MemoryViewModel,
    modifier: Modifier = Modifier,
) {
    val skills by viewModel.skills.collectAsStateWithLifecycle()
    val globalEntry by viewModel.globalPreferencesEntry.collectAsStateWithLifecycle()
    val extraGlobalEntries by viewModel.extraGlobalEntries.collectAsStateWithLifecycle()
    val appHints by viewModel.appHints.collectAsStateWithLifecycle()
    val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()
    val installedAppsLoading by viewModel.installedAppsLoading.collectAsStateWithLifecycle()
    val statusMessage by viewModel.statusMessage.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var selectedTab by rememberSaveable { mutableStateOf(MemoryTab.SKILLS) }

    var globalContent by rememberSaveable(globalEntry?.id, globalEntry?.updatedAt) {
        mutableStateOf(globalEntry?.content.orEmpty())
    }
    var globalEnabled by rememberSaveable(globalEntry?.id, globalEntry?.updatedAt) {
        mutableStateOf(globalEntry?.enabled ?: true)
    }

    var editingHintId by rememberSaveable { mutableStateOf<String?>(null) }
    var editorPresetPackage by rememberSaveable { mutableStateOf<String?>(null) }
    var showHintEditor by rememberSaveable { mutableStateOf(false) }

    var editingSkillId by rememberSaveable { mutableStateOf<String?>(null) }
    var showSkillEditor by rememberSaveable { mutableStateOf(false) }
    var showSkillImportDialog by rememberSaveable { mutableStateOf(false) }
    var pendingParamMacroSkill by remember { mutableStateOf<SkillDefinition?>(null) }

    val editingHint = editingHintId?.let { id -> appHints.firstOrNull { it.id == id } }
    val editorPreset = editorPresetPackage?.let { pkg -> APP_HINT_PRESETS.firstOrNull { it.packageName == pkg } }
    val editingSkill = editingSkillId?.let { id -> skills.firstOrNull { it.id == id } }

    val openSkillFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val content = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                }.getOrNull()
            }
            if (content.isNullOrBlank()) {
                viewModel.notifyMessage("读取文件失败或文件内容为空")
            } else {
                viewModel.importSkillsText(content)
            }
        }
    }

    LaunchedEffect(statusMessage) {
        statusMessage?.let { message ->
            snackbarHostState.showSnackbar(message)
            viewModel.clearStatusMessage()
        }
    }

    val persistedGlobalContent = globalEntry?.content.orEmpty()
    val persistedGlobalEnabled = globalEntry?.enabled ?: true
    val hasGlobalChanges = globalContent != persistedGlobalContent ||
        globalEnabled != persistedGlobalEnabled

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("Skills 技能包与记忆") },
                colors = appTopAppBarColors(),
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    if (selectedTab == MemoryTab.SKILLS) {
                        editingSkillId = null
                        showSkillEditor = true
                    } else {
                        editingHintId = null
                        editorPresetPackage = null
                        showHintEditor = true
                    }
                },
                shape = AppFabShape,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ) {
                Icon(
                    Icons.Default.Add,
                    contentDescription = if (selectedTab == MemoryTab.SKILLS) "新建 Skill" else "添加 App 提示词",
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "tab-switcher") {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    MemoryTab.entries.forEachIndexed { index, tab ->
                        SegmentedButton(
                            selected = selectedTab == tab,
                            onClick = { selectedTab = tab },
                            colors = appSegmentedButtonColors(),
                            shape = SegmentedButtonDefaults.itemShape(
                                index = index,
                                count = MemoryTab.entries.size,
                            ),
                            label = { Text(tab.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
            }

            if (selectedTab == MemoryTab.SKILLS) {
                item(key = "skills-toolbar") {
                    SkillsImportExportCard(
                        skillCount = skills.size,
                        macroCount = skills.count { it.hasMacro },
                        onImportPaste = { showSkillImportDialog = true },
                        onImportFile = {
                            openSkillFileLauncher.launch(arrayOf("application/json", "text/*", "*/*"))
                        },
                        onExportAllJson = {
                            viewModel.exportAllSkillsJson()?.let { payload ->
                                clipboard.setText(AnnotatedString(payload))
                                viewModel.notifyMessage("已复制全部技能 JSON（${skills.size} 个）到剪贴板")
                            }
                        },
                        onExportAllMarkdown = {
                            viewModel.exportAllSkillsMarkdown()?.let { payload ->
                                clipboard.setText(AnnotatedString(payload))
                                viewModel.notifyMessage("已复制全部技能 Markdown（${skills.size} 个）到剪贴板")
                            }
                        },
                    )
                }

                if (skills.isEmpty()) {
                    item(key = "skills-empty") {
                        AppEmptyStateCard(
                            icon = Icons.Default.AutoAwesome,
                            title = "尚未创建 Skills 技能包",
                            description = "可手动创建结构化技能，或在「轨迹回放」页将成功任务一键固化为确定性快捷宏（支持 JSON / Markdown 导入导出）。",
                            actionLabel = "新建 Skill",
                            onAction = {
                                editingSkillId = null
                                showSkillEditor = true
                            },
                        )
                    }
                }

                items(skills, key = { it.id }) { skill ->
                    SkillCard(
                        skill = skill,
                        onRun = {
                            if (skill.macroPlan?.hasParameters == true) {
                                pendingParamMacroSkill = skill
                            } else {
                                viewModel.runSkillMacro(skill)
                            }
                        },
                        onToggleEnabled = { enabled -> viewModel.toggleSkillEnabled(skill, enabled) },
                        onCopyJson = {
                            clipboard.setText(AnnotatedString(viewModel.exportSkillJson(skill)))
                            viewModel.notifyMessage("已复制技能「${skill.name}」的 JSON 配置")
                        },
                        onCopyMarkdown = {
                            clipboard.setText(AnnotatedString(viewModel.exportSkillMarkdown(skill)))
                            viewModel.notifyMessage("已复制技能「${skill.name}」的 Markdown 文本")
                        },
                        onEdit = {
                            editingSkillId = skill.id
                            showSkillEditor = true
                        },
                        onDelete = { viewModel.deleteSkill(skill) },
                    )
                }
            } else {
                item(key = "global-preferences") {
                    GlobalPreferencesCard(
                        entry = globalEntry,
                        extraEntries = extraGlobalEntries,
                        content = globalContent,
                        enabled = globalEnabled,
                        hasUnsavedChanges = hasGlobalChanges,
                        onContentChange = { globalContent = it },
                        onEnabledChange = { globalEnabled = it },
                        onSave = { viewModel.saveGlobalPreferences(globalContent, globalEnabled) },
                        onToggleExtraEnabled = { entry, enabled ->
                            viewModel.toggleMemoryEnabled(entry, enabled)
                        },
                        onDeleteExtra = { id -> viewModel.deleteMemory(id) },
                    )
                }

                item(key = "app-hints-header") {
                    Column(
                        modifier = Modifier.padding(end = 68.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "按包名 App 提示词（按需注入）",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "仅当检测到对应 packageName 处于前台或指令提及该应用时按需注入，避免无关规则浪费上下文 Token。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                item(key = "app-hint-presets") {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "示例模板（点击填入编辑器）",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            APP_HINT_PRESETS.forEach { preset ->
                                AssistChip(
                                    onClick = {
                                        editingHintId = null
                                        editorPresetPackage = preset.packageName
                                        showHintEditor = true
                                    },
                                    label = { Text(preset.chipLabel) },
                                )
                            }
                        }
                    }
                }

                if (appHints.isEmpty()) {
                    item(key = "app-hints-empty") {
                        Text(
                            text = "尚未配置 App 提示词。点击右下角 + 新建，或选择上方示例模板快速开始。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                items(appHints, key = { it.id }) { hint ->
                    AppHintCard(
                        hint = hint,
                        onToggleEnabled = { enabled ->
                            viewModel.toggleMemoryEnabled(hint, enabled)
                        },
                        onEdit = {
                            editingHintId = hint.id
                            editorPresetPackage = null
                            showHintEditor = true
                        },
                        onDelete = { viewModel.deleteMemory(hint.id) },
                    )
                }
            }
        }
    }

    pendingParamMacroSkill?.let { skill ->
        MacroParameterInputDialog(
            skill = skill,
            onDismiss = { pendingParamMacroSkill = null },
            onConfirm = { params ->
                pendingParamMacroSkill = null
                viewModel.runSkillMacro(skill, parameterValues = params)
            },
        )
    }

    if (showSkillEditor) {
        SkillEditorDialog(
            initial = editingSkill,
            onDismiss = { showSkillEditor = false },
            onSave = { name, desc, triggers, packages, mcpTools, markdown, enabled ->
                viewModel.saveSkill(
                    existing = editingSkill,
                    name = name,
                    description = desc,
                    triggersRaw = triggers,
                    packagesRaw = packages,
                    mcpToolsRaw = mcpTools,
                    instructionsMarkdown = markdown,
                    enabled = enabled,
                )
                showSkillEditor = false
            },
        )
    }

    if (showSkillImportDialog) {
        SkillImportDialog(
            onDismiss = { showSkillImportDialog = false },
            onImport = { raw ->
                viewModel.importSkillsText(raw)
                showSkillImportDialog = false
            },
        )
    }

    if (showHintEditor) {
        val editing = editingHint
        val preset = editorPreset
        AppHintEditorDialog(
            initialEntry = editing,
            initialTitle = editing?.title ?: preset?.title.orEmpty(),
            initialPackageName = editing?.packageName ?: preset?.packageName.orEmpty(),
            initialContent = editing?.content ?: preset?.content.orEmpty(),
            initialEnabled = editing?.enabled ?: true,
            installedApps = installedApps,
            installedAppsLoading = installedAppsLoading,
            onLoadInstalledApps = { query -> viewModel.loadInstalledApps(query) },
            onDismiss = { showHintEditor = false },
            onSave = { title, packageName, content, enabled ->
                viewModel.saveAppHint(
                    existingId = editing?.id,
                    packageName = packageName,
                    title = title,
                    content = content,
                    enabled = enabled,
                )
                showHintEditor = false
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SkillsImportExportCard(
    skillCount: Int,
    macroCount: Int,
    onImportPaste: () -> Unit,
    onImportFile: () -> Unit,
    onExportAllJson: () -> Unit,
    onExportAllMarkdown: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth(), colors = appCardColors(), border = appCardBorder()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "结构化 Skills 与确定性快捷宏",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "已保存 $skillCount 个技能（其中 $macroCount 个含零 Token 快捷宏）。命中触发词或前台包名时按需注入 System Prompt，含宏技能支持确定性快路径重放与失败自动交回 LLM 纠偏。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val buttonShape = RoundedCornerShape(12.dp)
                val buttonPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onImportPaste,
                        shape = buttonShape,
                        border = appCardBorder(),
                        contentPadding = buttonPadding,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.FileUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("粘贴导入", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = onImportFile,
                        shape = buttonShape,
                        border = appCardBorder(),
                        contentPadding = buttonPadding,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("文件导入", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onExportAllJson,
                        enabled = skillCount > 0,
                        shape = buttonShape,
                        border = appCardBorder(),
                        contentPadding = buttonPadding,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("导出 JSON", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = onExportAllMarkdown,
                        enabled = skillCount > 0,
                        shape = buttonShape,
                        border = appCardBorder(),
                        contentPadding = buttonPadding,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("导出 MD", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SkillCard(
    skill: SkillDefinition,
    onRun: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onCopyJson: () -> Unit,
    onCopyMarkdown: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth(), colors = appCardColors(), border = appCardBorder()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = skill.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (skill.hasMacro) {
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                shape = RoundedCornerShape(999.dp),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Icon(Icons.Default.Bolt, contentDescription = null, modifier = Modifier.size(12.dp))
                                    val paramCount = skill.macroPlan?.parameters?.size ?: 0
                                    Text(
                                        text = buildString {
                                            append("宏 ${skill.macroPlan?.steps?.size ?: 0} 步")
                                            if (paramCount > 0) append(" · $paramCount 参")
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                }
                            }
                        }
                    }
                    if (skill.description.isNotBlank()) {
                        Text(
                            text = skill.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Switch(checked = skill.enabled, onCheckedChange = onToggleEnabled)
            }

            if (skill.triggerKeywords.isNotEmpty() || skill.packageNames.isNotEmpty() || skill.mcpTools.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    skill.triggerKeywords.forEach { kw ->
                        SkillTagPill(text = "#$kw")
                    }
                    skill.packageNames.forEach { pkg ->
                        SkillTagPill(text = pkg, monospace = true)
                    }
                    skill.mcpTools.forEach { tool ->
                        SkillTagPill(text = tool, monospace = true)
                    }
                }
            }

            if (skill.instructionsMarkdown.isNotBlank()) {
                Text(
                    text = skill.instructionsMarkdown,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Button(
                    onClick = onRun,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (skill.hasMacro) "重放快捷宏" else "触发运行", style = MaterialTheme.typography.labelMedium)
                }
                Spacer(modifier = Modifier.weight(1f))
                TextButton(
                    onClick = onCopyMarkdown,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text("MD", style = MaterialTheme.typography.labelSmall)
                }
                TextButton(
                    onClick = onCopyJson,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text("JSON", style = MaterialTheme.typography.labelSmall)
                }
                IconButton(onClick = onEdit, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.Edit, contentDescription = "编辑技能", modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.Delete, contentDescription = "删除技能", modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

@Composable
private fun SkillTagPill(
    text: String,
    monospace: Boolean = false,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(6.dp),
    ) {
        Text(
            text = text,
            fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun SkillEditorDialog(
    initial: SkillDefinition?,
    onDismiss: () -> Unit,
    onSave: (
        name: String,
        description: String,
        triggers: String,
        packages: String,
        mcpTools: String,
        instructionsMarkdown: String,
        enabled: Boolean,
    ) -> Unit,
) {
    var name by rememberSaveable(initial?.id) { mutableStateOf(initial?.name.orEmpty()) }
    var description by rememberSaveable(initial?.id) { mutableStateOf(initial?.description.orEmpty()) }
    var triggers by rememberSaveable(initial?.id) { mutableStateOf(initial?.triggerKeywords?.joinToString(", ").orEmpty()) }
    var packages by rememberSaveable(initial?.id) { mutableStateOf(initial?.packageNames?.joinToString(", ").orEmpty()) }
    var mcpTools by rememberSaveable(initial?.id) { mutableStateOf(initial?.mcpTools?.joinToString(", ").orEmpty()) }
    var instructions by rememberSaveable(initial?.id) { mutableStateOf(initial?.instructionsMarkdown.orEmpty()) }
    var enabled by rememberSaveable(initial?.id) { mutableStateOf(initial?.enabled ?: true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "新建 Skill 技能包" else "编辑 Skill 技能包") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("技能名称") },
                    placeholder = { Text("例如：美团点瑞幸咖啡") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("一句话简介（可选）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = triggers,
                    onValueChange = { triggers = it },
                    label = { Text("触发词（逗号分隔）") },
                    placeholder = { Text("点咖啡, 瑞幸") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = packages,
                    onValueChange = { packages = it },
                    label = { Text("关联包名（逗号分隔，可选）") },
                    placeholder = { Text("com.sankuai.meituan") },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = mcpTools,
                    onValueChange = { mcpTools = it },
                    label = { Text("可选关联 MCP 工具（逗号分隔）") },
                    placeholder = { Text("mcp.notion.create_page") },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = instructions,
                    onValueChange = { instructions = it },
                    label = { Text("Markdown 操作步骤指南") },
                    placeholder = { Text("1. 打开目标 App\n2. 搜索关键词并筛选...\n3. 下单前暂停等待确认") },
                    minLines = 4,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (initial?.hasMacro == true) {
                    Text(
                        text = "已关联确定性快捷宏（${initial.macroPlan?.steps?.size ?: 0} 步），编辑元信息不会丢失已固化步骤。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("启用该技能", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(name, description, triggers, packages, mcpTools, instructions, enabled) },
                enabled = name.isNotBlank(),
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}

@Composable
private fun SkillImportDialog(
    onDismiss: () -> Unit,
    onImport: (String) -> Unit,
) {
    var rawText by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("导入 Skill（自动识别 JSON / Markdown）") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "粘贴社区共享的 JSON SkillBundle、单个 Skill JSON，或带 YAML Frontmatter 的 Markdown 技能文本。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = rawText,
                    onValueChange = { rawText = it },
                    label = { Text("JSON 或 Markdown 内容") },
                    minLines = 6,
                    maxLines = 12,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onImport(rawText) },
                enabled = rawText.isNotBlank(),
            ) {
                Text("导入")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GlobalPreferencesCard(
    entry: MemoryEntry?,
    extraEntries: List<MemoryEntry>,
    content: String,
    enabled: Boolean,
    hasUnsavedChanges: Boolean,
    onContentChange: (String) -> Unit,
    onEnabledChange: (Boolean) -> Unit,
    onSave: () -> Unit,
    onToggleExtraEnabled: (MemoryEntry, Boolean) -> Unit,
    onDeleteExtra: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(modifier = modifier.fillMaxWidth(), colors = appCardColors(), border = appCardBorder()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "全局个人偏好（Markdown）",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "始终注入 System Prompt 的 <user_preferences> 区块，适用于所有任务。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Switch(checked = enabled, onCheckedChange = onEnabledChange)
            }

            OutlinedTextField(
                value = content,
                onValueChange = onContentChange,
                label = { Text("Markdown 偏好内容") },
                placeholder = { Text("例如：\n- 默认使用简洁中文回复\n- 发送消息前先确认") },
                minLines = 5,
                maxLines = 10,
                textStyle = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.fillMaxWidth(),
            )

            Text(
                text = "快捷模板（点击追加 Markdown 列表项）",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                GLOBAL_TEMPLATES.forEach { template ->
                    AssistChip(
                        onClick = { onContentChange(appendMarkdownLine(content, template.markdown)) },
                        label = { Text(template.label) },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = when {
                        hasUnsavedChanges -> "● 有未保存修改"
                        entry == null -> "尚未保存全局偏好"
                        !enabled -> "已停用"
                        else -> "已保存并生效"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = when {
                        hasUnsavedChanges -> MaterialTheme.colorScheme.error
                        entry == null || !enabled -> MaterialTheme.colorScheme.onSurfaceVariant
                        else -> MaterialTheme.colorScheme.secondary
                    },
                )
                Button(
                    onClick = onSave,
                    enabled = hasUnsavedChanges,
                ) {
                    Text(if (hasUnsavedChanges) "保存修改" else "保存全局偏好")
                }
            }

            if (extraEntries.isNotEmpty()) {
                HorizontalDivider()
                Text(
                    text = "其他全局偏好条目（${extraEntries.size}）",
                    style = MaterialTheme.typography.labelLarge,
                )
                extraEntries.forEach { extra ->
                    ExtraGlobalEntryRow(
                        entry = extra,
                        onToggleEnabled = { enabledValue -> onToggleExtraEnabled(extra, enabledValue) },
                        onDelete = { onDeleteExtra(extra.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ExtraGlobalEntryRow(
    entry: MemoryEntry,
    onToggleEnabled: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = entry.title.ifBlank { "未命名全局条目" },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "id: ${entry.id}",
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = entry.enabled, onCheckedChange = onToggleEnabled)
                IconButton(onClick = onDelete) {
                    Icon(Icons.Default.Delete, contentDescription = "删除全局条目")
                }
            }
            if (entry.content.isNotBlank()) {
                Text(
                    text = entry.content.trim(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun AppHintCard(
    hint: MemoryEntry,
    onToggleEnabled: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth(), colors = appCardColors(), border = appCardBorder()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = hint.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    hint.packageName?.takeIf { it.isNotBlank() }?.let { pkg ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Text(
                                text = pkg,
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                Switch(checked = hint.enabled, onCheckedChange = onToggleEnabled)
            }

            Text(
                text = hint.content.trim().ifBlank { "（无提示内容）" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End,
            ) {
                Text(
                    text = if (hint.enabled) "已启用" else "已停用",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (hint.enabled) {
                        MaterialTheme.colorScheme.secondary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onEdit) {
                    Icon(Icons.Default.Edit, contentDescription = "编辑 App 提示")
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Default.Delete, contentDescription = "删除 App 提示")
                }
            }
        }
    }
}

@Composable
private fun AppHintEditorDialog(
    initialEntry: MemoryEntry?,
    initialTitle: String,
    initialPackageName: String,
    initialContent: String,
    initialEnabled: Boolean,
    installedApps: List<InstalledAppInfo>,
    installedAppsLoading: Boolean,
    onLoadInstalledApps: (String?) -> Unit,
    onDismiss: () -> Unit,
    onSave: (title: String, packageName: String, content: String, enabled: Boolean) -> Unit,
) {
    var title by rememberSaveable(initialEntry?.id, initialPackageName) { mutableStateOf(initialTitle) }
    var packageName by rememberSaveable(initialEntry?.id, initialPackageName) { mutableStateOf(initialPackageName) }
    var content by rememberSaveable(initialEntry?.id, initialPackageName) { mutableStateOf(initialContent) }
    var enabled by rememberSaveable(initialEntry?.id, initialPackageName) { mutableStateOf(initialEnabled) }
    var showAppPicker by remember { mutableStateOf(false) }

    val trimmedPackageName = packageName.trim()
    val packageNameInvalid = trimmedPackageName.isNotEmpty() && !isValidPackageName(trimmedPackageName)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initialEntry == null) "添加 App 提示词" else "编辑 App 提示词") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("应用名称 / 关键词") },
                    placeholder = { Text("例如 微信 / WeChat") },
                    supportingText = { Text("多个关键词可用 /、逗号或顿号分隔") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = packageName,
                    onValueChange = { packageName = it },
                    label = { Text("packageName") },
                    placeholder = { Text("com.tencent.mm") },
                    singleLine = true,
                    isError = packageNameInvalid,
                    supportingText = if (packageNameInvalid) {
                        { Text("包名格式应类似 com.tencent.mm") }
                    } else {
                        null
                    },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = FontFamily.Monospace,
                    ),
                    trailingIcon = {
                        TextButton(
                            onClick = { showAppPicker = true },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = "选择已安装应用",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text("提示词内容") },
                    placeholder = { Text("例如：\n- 发消息前必须先展示内容并等待确认\n- 不要代替用户完成支付") },
                    minLines = 5,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("启用该 App 提示词", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(title, packageName, content, enabled) },
                enabled = isValidPackageName(trimmedPackageName) && content.isNotBlank(),
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )

    if (showAppPicker) {
        InstalledAppPickerDialog(
            apps = installedApps,
            loading = installedAppsLoading,
            onSearch = onLoadInstalledApps,
            onDismiss = { showAppPicker = false },
            onSelect = { app ->
                packageName = app.packageName
                if (title.isBlank()) {
                    title = app.appName
                }
                showAppPicker = false
            },
        )
    }
}

@Composable
private fun InstalledAppPickerDialog(
    apps: List<InstalledAppInfo>,
    loading: Boolean,
    onSearch: (String?) -> Unit,
    onDismiss: () -> Unit,
    onSelect: (InstalledAppInfo) -> Unit,
) {
    var query by remember { mutableStateOf("") }

    LaunchedEffect(query) {
        if (query.isNotBlank()) {
            delay(250L)
        }
        onSearch(query.trim().takeIf { it.isNotEmpty() })
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("选择已安装应用") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("搜索应用名称或包名") },
                    placeholder = { Text("例如 微信 / com.tencent.mm") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = if (loading) {
                        { CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp) }
                    } else {
                        null
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                when {
                    loading && apps.isEmpty() -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(140.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
                        }
                    }

                    apps.isEmpty() -> {
                        Text(
                            text = "未找到匹配的已安装应用。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    else -> {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 340.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            items(apps, key = { it.packageName }) { app ->
                                InstalledAppRow(app = app, onClick = { onSelect(app) })
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}

@Composable
private fun InstalledAppRow(
    app: InstalledAppInfo,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(text = app.appName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                text = app.packageName,
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private data class GlobalTemplate(
    val label: String,
    val markdown: String,
)

private data class AppHintPreset(
    val chipLabel: String,
    val title: String,
    val packageName: String,
    val content: String,
)

private val GLOBAL_TEMPLATES = listOf(
    GlobalTemplate(
        label = "简洁中文回复",
        markdown = "- 默认使用简洁的简体中文回复，先给结论再补充必要说明。",
    ),
    GlobalTemplate(
        label = "发消息前先确认",
        markdown = "- 发送消息、提交订单或删除内容前，必须先展示将要执行的内容并等待用户确认。",
    ),
    GlobalTemplate(
        label = "外卖忌口偏好",
        markdown = "- 点外卖时备注不吃香菜、少辣；下单前确认收货地址与配送时间。",
    ),
)

private val APP_HINT_PRESETS = listOf(
    AppHintPreset(
        chipLabel = "微信示例",
        title = "微信 / WeChat",
        packageName = "com.tencent.mm",
        content = "- 除非用户明确要求「直接发送」，否则发送消息前必须展示收件人与消息内容并等待确认。\n" +
            "- 发朋友圈前确认文案与可见范围，不要代替用户点赞或评论。",
    ),
    AppHintPreset(
        chipLabel = "美团示例",
        title = "美团",
        packageName = "com.sankuai.meituan",
        content = "- 下单外卖或团购前必须复述商品、数量、价格与配送地址，等待用户确认后再提交支付。\n" +
            "- 勾选规格与备注时保留用户的忌口和餐具偏好。",
    ),
    AppHintPreset(
        chipLabel = "淘宝示例",
        title = "淘宝",
        packageName = "com.taobao.taobao",
        content = "- 搜索商品时优先按用户给出的型号、规格与预算筛选，不随意替换为广告推荐商品。\n" +
            "- 提交订单前必须确认收货地址、规格与实付金额。",
    ),
)

private fun appendMarkdownLine(current: String, line: String): String {
    val trimmed = current.trimEnd()
    if (trimmed.isEmpty()) return line
    if (trimmed.lineSequence().any { it.trim() == line.trim() }) return current
    return "$trimmed\n$line"
}
