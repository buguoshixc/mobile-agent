package com.mobileagent.app.ui.memory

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
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobileagent.core.model.InstalledAppInfo
import com.mobileagent.core.model.MemoryEntry
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MemoryScreen(
    viewModel: MemoryViewModel,
    modifier: Modifier = Modifier,
) {
    val globalEntry by viewModel.globalPreferencesEntry.collectAsStateWithLifecycle()
    val extraGlobalEntries by viewModel.extraGlobalEntries.collectAsStateWithLifecycle()
    val appHints by viewModel.appHints.collectAsStateWithLifecycle()
    val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()
    val installedAppsLoading by viewModel.installedAppsLoading.collectAsStateWithLifecycle()
    val statusMessage by viewModel.statusMessage.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }

    var globalContent by rememberSaveable(globalEntry?.id, globalEntry?.updatedAt) {
        mutableStateOf(globalEntry?.content.orEmpty())
    }
    var globalEnabled by rememberSaveable(globalEntry?.id, globalEntry?.updatedAt) {
        mutableStateOf(globalEntry?.enabled ?: true)
    }

    var editingHint by remember { mutableStateOf<MemoryEntry?>(null) }
    var editorPreset by remember { mutableStateOf<AppHintPreset?>(null) }
    var showEditor by remember { mutableStateOf(false) }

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
            TopAppBar(title = { Text("轻量记忆与 App 提示") })
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    editingHint = null
                    editorPreset = null
                    showEditor = true
                },
            ) {
                Icon(Icons.Default.Add, contentDescription = "添加 App 提示词")
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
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
                                    editingHint = null
                                    editorPreset = preset
                                    showEditor = true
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
                        editingHint = hint
                        editorPreset = null
                        showEditor = true
                    },
                    onDelete = { viewModel.deleteMemory(hint.id) },
                )
            }
        }
    }

    if (showEditor) {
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
            onDismiss = { showEditor = false },
            onSave = { title, packageName, content, enabled ->
                viewModel.saveAppHint(
                    existingId = editing?.id,
                    packageName = packageName,
                    title = title,
                    content = content,
                    enabled = enabled,
                )
                showEditor = false
            },
        )
    }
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
    Card(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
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

            Text(
                text = if (enabled) {
                    "当前状态：启用（保存后生效）"
                } else {
                    "当前状态：停用（内容会保留，但不会注入 Prompt）"
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (enabled) {
                    MaterialTheme.colorScheme.secondary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )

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
                Text(
                    text = "以下额外 GLOBAL 条目启用时也会一并注入 <user_preferences>，可在此启停或删除。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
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
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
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
    var title by remember { mutableStateOf(initialTitle) }
    var packageName by remember { mutableStateOf(initialPackageName) }
    var content by remember { mutableStateOf(initialContent) }
    var enabled by remember { mutableStateOf(initialEnabled) }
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
                Text(
                    text = "仅在检测到该应用在前台或指令提及关键词 / 包名时按需注入。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                        {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                            )
                        }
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
                            CircularProgressIndicator(
                                modifier = Modifier.size(28.dp),
                                strokeWidth = 3.dp,
                            )
                        }
                    }

                    apps.isEmpty() -> {
                        Text(
                            text = "未找到匹配的已安装应用。可清空搜索词重试，或关闭弹窗后直接手动填写 packageName。",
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
                                InstalledAppRow(
                                    app = app,
                                    onClick = { onSelect(app) },
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭")
            }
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
            Text(
                text = app.appName,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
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
            "- 发朋友圈前确认文案与可见范围，不要代替用户点赞或评论。\n" +
            "- 找不到联系人时优先使用顶部搜索框按备注或昵称查找。",
    ),
    AppHintPreset(
        chipLabel = "美团示例",
        title = "美团",
        packageName = "com.sankuai.meituan",
        content = "- 下单外卖或团购前必须复述商品、数量、价格与配送地址，等待用户确认后再提交支付。\n" +
            "- 勾选规格与备注时保留用户的忌口和餐具偏好。\n" +
            "- 不开启免密支付或自动扣款。",
    ),
    AppHintPreset(
        chipLabel = "淘宝示例",
        title = "淘宝",
        packageName = "com.taobao.taobao",
        content = "- 搜索商品时优先按用户给出的型号、规格与预算筛选，不随意替换为广告推荐商品。\n" +
            "- 提交订单前必须确认收货地址、规格与实付金额，得到用户确认后再付款。\n" +
            "- 不点击未知来源的优惠券或外部跳转链接。",
    ),
)

private fun appendMarkdownLine(base: String, addition: String): String = when {
    base.isBlank() -> addition
    base.contains(addition) -> base
    base.endsWith("\n") -> base + addition
    else -> "$base\n$addition"
}
