package com.mobileagent.app.ui.trace

import android.content.ClipData
import android.content.Intent
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.ImageNotSupported
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.UnfoldLess
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobileagent.app.ui.theme.appCardBorder
import com.mobileagent.app.ui.theme.appCardColors
import com.mobileagent.app.ui.theme.appTintedCardBorder
import com.mobileagent.app.ui.theme.appTopAppBarColors
import com.mobileagent.core.model.AgentState
import com.mobileagent.core.model.ExecutionRun
import com.mobileagent.core.model.ExecutionStep
import com.mobileagent.core.model.ExecutionStepType
import com.mobileagent.core.model.MacroPlan
import com.mobileagent.core.model.SafetyDecision
import com.mobileagent.core.model.ToolNamespace
import com.mobileagent.core.model.TraceCacheStats
import com.mobileagent.core.model.TraceExportSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.io.File
import java.util.Locale

private val PrettyFormatterJson = Json { prettyPrint = true }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TraceInspectorScreen(
    viewModel: TraceInspectorViewModel,
    onBack: () -> Unit,
) {
    val run by viewModel.run.collectAsStateWithLifecycle()
    val allSteps by viewModel.steps.collectAsStateWithLifecycle()
    val filteredSteps by viewModel.filteredSteps.collectAsStateWithLifecycle()
    val selectedFilter by viewModel.selectedFilter.collectAsStateWithLifecycle()
    val summary by viewModel.summary.collectAsStateWithLifecycle()
    val cacheStats by viewModel.cacheStats.collectAsStateWithLifecycle()
    val defaultExpanded by viewModel.defaultExpanded.collectAsStateWithLifecycle()
    val expandGeneration by viewModel.expandGeneration.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var fullscreenScreenshotPath by remember { mutableStateOf<String?>(null) }
    var showSolidifyDialog by remember { mutableStateOf(false) }
    var extractedMacroPreview by remember { mutableStateOf<MacroPlan?>(null) }
    var extractedParameterizedPreview by remember { mutableStateOf<MacroPlan?>(null) }

    val saveDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val exported = viewModel.buildExportJson()
            if (exported == null) {
                snackbarHostState.showSnackbar("当前轨迹尚未就绪")
                return@launch
            }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { stream ->
                        stream.write(exported.toByteArray(Charsets.UTF_8))
                    } ?: error("无法打开目标文件输出流")
                }
            }
            if (result.isSuccess) {
                snackbarHostState.showSnackbar("已导出脱敏 JSON 排错日志")
            } else {
                snackbarHostState.showSnackbar("导出失败：${result.exceptionOrNull()?.message ?: "未知错误"}")
            }
        }
    }

    val maxStepDurationMs = remember(allSteps) {
        allSteps.maxOfOrNull { it.durationMs }?.coerceAtLeast(1L) ?: 1L
    }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = appTopAppBarColors(),
                title = {
                    Text(
                        text = "轨迹回放",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.toggleAllExpanded() }) {
                        Icon(
                            imageVector = if (defaultExpanded) Icons.Default.UnfoldLess else Icons.Default.UnfoldMore,
                            contentDescription = if (defaultExpanded) "全部收起" else "全部展开",
                        )
                    }
                    IconButton(
                        onClick = {
                            scope.launch {
                                val exported = viewModel.buildExportJson()
                                if (exported != null) {
                                    clipboard.setText(AnnotatedString(exported))
                                    snackbarHostState.showSnackbar("已复制脱敏 JSON 排错日志到剪贴板")
                                }
                            }
                        },
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "复制脱敏 JSON")
                    }
                    IconButton(
                        onClick = {
                            saveDocumentLauncher.launch(viewModel.suggestedExportFileName())
                        },
                    ) {
                        Icon(Icons.Default.SaveAlt, contentDescription = "保存脱敏 JSON 文件")
                    }
                    IconButton(
                        onClick = {
                            scope.launch {
                                val fileResult = viewModel.writeSanitizedExportFile(context)
                                fileResult.onSuccess { file ->
                                    runCatching {
                                        val uri = FileProvider.getUriForFile(
                                            context,
                                            "${context.packageName}.fileprovider",
                                            file,
                                        )
                                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                            type = "application/json"
                                            putExtra(Intent.EXTRA_STREAM, uri)
                                            putExtra(Intent.EXTRA_SUBJECT, "Mobile Agent 脱敏排错日志")
                                            clipData = ClipData.newRawUri(file.name, uri)
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        val chooserIntent = Intent.createChooser(shareIntent, "分享脱敏 JSON 日志").apply {
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        context.startActivity(chooserIntent)
                                    }.onFailure { err ->
                                        snackbarHostState.showSnackbar("分享失败：${err.message ?: "无法启动分享"}")
                                    }
                                }.onFailure { err ->
                                    snackbarHostState.showSnackbar("导出失败：${err.message ?: "未知错误"}")
                                }
                            }
                        },
                    ) {
                        Icon(Icons.Default.Share, contentDescription = "分享脱敏 JSON")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            run?.let { r ->
                item(key = "run-summary") {
                    RunSummaryCard(
                        run = r,
                        summary = summary,
                        cacheStats = cacheStats,
                        onSolidifyMacro = {
                            val plan = viewModel.previewExtractedMacro(parameterizeInputs = false)
                            if (plan == null) {
                                scope.launch {
                                    snackbarHostState.showSnackbar("当前轨迹不含可复用的操屏或 MCP 工具步骤，无法固化")
                                }
                            } else {
                                extractedMacroPreview = plan
                                extractedParameterizedPreview = viewModel.previewExtractedMacro(parameterizeInputs = true)
                                showSolidifyDialog = true
                            }
                        },
                        onCleanupCache = {
                            scope.launch {
                                val report = viewModel.runCacheCleanup()
                                if (report != null) {
                                    val deleted = report.deletedExpiredCount + report.deletedLruCount
                                    val msg = if (deleted > 0) {
                                        "已清理 $deleted 个过期/旧截图，释放 ${formatByteSize(report.freedBytes)}"
                                    } else {
                                        "本地缓存状态健康（${report.remainingFiles} 个文件，${formatByteSize(report.remainingBytes)}）"
                                    }
                                    snackbarHostState.showSnackbar(msg)
                                }
                            }
                        },
                    )
                }
            }

            if (allSteps.isNotEmpty()) {
                item(key = "step-filters") {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(TraceStepFilter.entries) { filter ->
                            val count = remember(allSteps, filter) {
                                allSteps.count { TraceStepClassifier.matches(it, filter) }
                            }
                            FilterChip(
                                selected = selectedFilter == filter,
                                onClick = { viewModel.setFilter(filter) },
                                label = { Text("${filter.label} ($count)") },
                            )
                        }
                    }
                }
            }

            if (filteredSteps.isEmpty()) {
                item(key = "empty-steps") {
                    Text(
                        text = if (allSteps.isEmpty()) "暂无执行步骤记录" else "当前筛选条件下无匹配步骤",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            items(filteredSteps, key = { it.id }) { step ->
                StepTraceCard(
                    step = step,
                    maxStepDurationMs = maxStepDurationMs,
                    defaultExpanded = defaultExpanded,
                    expandGeneration = expandGeneration,
                    onCopyText = { label, text ->
                        clipboard.setText(AnnotatedString(text))
                        scope.launch { snackbarHostState.showSnackbar("已复制 $label") }
                    },
                    onOpenScreenshot = { path ->
                        viewModel.touchAttachment(path)
                        fullscreenScreenshotPath = path
                    },
                    onTouchAttachment = { path -> viewModel.touchAttachment(path) },
                )
            }
        }
    }

    fullscreenScreenshotPath?.let { path ->
        FullscreenSomImageDialog(
            screenshotPath = path,
            onDismiss = { fullscreenScreenshotPath = null },
        )
    }

    if (showSolidifyDialog) {
        val preview = extractedMacroPreview
        if (preview != null) {
            SolidifyMacroDialog(
                preview = preview,
                parameterizedPreview = extractedParameterizedPreview,
                onDismiss = { showSolidifyDialog = false },
                onConfirm = { name, triggers, goal, parameterize ->
                    scope.launch {
                        val result = viewModel.solidifyAsSkillMacro(
                            name = name,
                            triggersCsv = triggers,
                            originalGoal = goal,
                            parameterizeInputs = parameterize,
                        )
                        showSolidifyDialog = false
                        result.onSuccess { skill ->
                            val paramCount = skill.macroPlan?.parameters?.size ?: 0
                            val paramHint = if (paramCount > 0) "，含 $paramCount 个动态参数" else ""
                            snackbarHostState.showSnackbar(
                                "已固化为技能「${skill.name}」（${skill.macroPlan?.steps?.size ?: 0} 步$paramHint），可在「记忆」页或对话快捷宏运行",
                            )
                        }.onFailure { err ->
                            snackbarHostState.showSnackbar("固化失败：${err.message ?: "未知错误"}")
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun SolidifyMacroDialog(
    preview: MacroPlan,
    parameterizedPreview: MacroPlan?,
    onDismiss: () -> Unit,
    onConfirm: (name: String, triggersCsv: String, originalGoal: String, parameterizeInputs: Boolean) -> Unit,
) {
    val detectableParams = parameterizedPreview?.parameters.orEmpty()
    var name by remember(preview.id) { mutableStateOf(preview.name) }
    var triggers by remember(preview.id) { mutableStateOf(preview.name) }
    var goal by remember(preview.id) { mutableStateOf(preview.originalGoal) }
    var parameterizeInputs by remember(preview.id) { mutableStateOf(detectableParams.isNotEmpty()) }
    val activePreview = if (parameterizeInputs && parameterizedPreview != null) parameterizedPreview else preview

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Bolt, contentDescription = null) },
        title = { Text("固化为快捷宏 / 技能") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "已从轨迹中提取 ${activePreview.steps.size} 步确定性操作。再次触发时将优先走零 Token 快路径重放，遇到弹窗或界面变动自动交回 LLM 接管纠偏。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("技能 / 快捷宏名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = triggers,
                    onValueChange = { triggers = it },
                    label = { Text("触发词（逗号分隔）") },
                    placeholder = { Text("例如：点瑞幸, 每日签到") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = goal,
                    onValueChange = { goal = it },
                    label = { Text("任务目标说明（失败交回 LLM 时作为纠偏目标）") },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (detectableParams.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "将文本输入转为可复用参数（${detectableParams.size} 个）",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = detectableParams.joinToString("、") { "{{${it.key}}}（默认：${it.defaultValue.take(12)}）" },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Switch(
                            checked = parameterizeInputs,
                            onCheckedChange = { parameterizeInputs = it },
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(
                            text = "提取步骤预览：",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        activePreview.steps.take(6).forEachIndexed { idx, step ->
                            Text(
                                text = "${idx + 1}. ${step.description.ifBlank { step.toolName }}",
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (activePreview.steps.size > 6) {
                            Text(
                                text = "… 共 ${activePreview.steps.size} 步",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(name, triggers, goal, parameterizeInputs) },
                enabled = name.isNotBlank(),
            ) {
                Text("保存固化")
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
private fun RunSummaryCard(
    run: ExecutionRun,
    summary: TraceExportSummary?,
    cacheStats: TraceCacheStats?,
    onSolidifyMacro: () -> Unit,
    onCleanupCache: () -> Unit,
) {
    val totalMs = summary?.totalDurationMs
        ?: ((run.finishedAt ?: System.currentTimeMillis()) - run.startedAt).coerceAtLeast(0L)
    val totalTokens = run.totalInputTokens + run.totalOutputTokens
    val inputRatio = if (totalTokens > 0) run.totalInputTokens.toFloat() / totalTokens.toFloat() else 0f

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)),
        border = appTintedCardBorder(MaterialTheme.colorScheme.primary),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Run 状态：${run.status.name}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "${summary?.stepCount ?: 0} 步 · ${formatDuration(totalMs)}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(
                text = "规划模型：${run.plannerModel}" + (run.visionModel?.let { " | 视觉模型：$it" } ?: ""),
                style = MaterialTheme.typography.bodySmall,
            )

            summary?.let { s ->
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    StatBadge("MCP 调用 ${s.mcpCallCount}")
                    StatBadge("GUI 操屏 ${s.guiActionCount}")
                    StatBadge("平均耗时 ${formatDuration(s.averageStepDurationMs)}")
                    if (s.approvalCount > 0) StatBadge("审批 ${s.approvalCount}")
                    if (s.takeoverCount > 0) StatBadge("人工接管 ${s.takeoverCount}")
                    if (s.errorCount > 0) StatBadge("错误 ${s.errorCount}", isError = true)
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Token 统计：输入 ${run.totalInputTokens} / 输出 ${run.totalOutputTokens}（总计 $totalTokens）",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (totalTokens > 0) {
                    LinearProgressIndicator(
                        progress = { inputRatio },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(999.dp)),
                    )
                }
            }

            cacheStats?.let { stats ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "SoM 附件缓存：${stats.fileCount} 张 · ${formatByteSize(stats.totalBytes)} / ${formatByteSize(stats.maxBytes)}（${stats.maxAgeDays}天 LRU）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onCleanupCache,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.CleaningServices,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("清理", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            if (!run.errorMessage.isNullOrBlank()) {
                Text(
                    text = "错误信息：${run.errorMessage}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (run.status == AgentState.COMPLETED) {
                Button(
                    onClick = onSolidifyMacro,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        imageVector = Icons.Default.Bolt,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("固化为快捷宏 / 技能（零 Token 重放）")
                }
            }
            Text(
                text = "导出 JSON 自动对 API Key / Bearer / 密码 / 手机号 / 邮箱 / 绝对路径脱敏。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun StatBadge(
    text: String,
    isError: Boolean = false,
) {
    Surface(
        color = if (isError) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.surface.copy(alpha = 0.78f)
        },
        contentColor = if (isError) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        shape = RoundedCornerShape(999.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun StepTraceCard(
    step: ExecutionStep,
    maxStepDurationMs: Long,
    defaultExpanded: Boolean,
    expandGeneration: Int,
    onCopyText: (label: String, text: String) -> Unit,
    onOpenScreenshot: (String) -> Unit,
    onTouchAttachment: (String) -> Unit,
) {
    var expanded by remember(step.id, expandGeneration) {
        mutableStateOf(
            if (expandGeneration == 0) {
                step.stepType == ExecutionStepType.FINAL_ANSWER ||
                    step.stepType == ExecutionStepType.ERROR ||
                    !step.screenshotPath.isNullOrBlank()
            } else {
                defaultExpanded
            },
        )
    }
    val isMcp = remember(step.toolName) { TraceStepClassifier.isMcpStep(step) }
    val isGui = remember(step.toolName) { TraceStepClassifier.isGuiStep(step) }
    val categoryBadge = when {
        isMcp -> "MCP"
        isGui -> "GUI"
        step.stepType == ExecutionStepType.APPROVAL -> "审批"
        step.stepType == ExecutionStepType.HUMAN_TAKEOVER -> "接管"
        step.stepType == ExecutionStepType.ERROR -> "错误"
        step.stepType == ExecutionStepType.FINAL_ANSWER -> "最终回复"
        else -> "LLM"
    }
    val durationFraction = (step.durationMs.toFloat() / maxStepDurationMs.toFloat()).coerceIn(0f, 1f)

    Card(modifier = Modifier.fillMaxWidth(), colors = appCardColors(), border = appCardBorder()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Surface(
                            color = when {
                                isMcp -> MaterialTheme.colorScheme.primaryContainer
                                isGui -> MaterialTheme.colorScheme.tertiaryContainer
                                step.stepType == ExecutionStepType.ERROR -> MaterialTheme.colorScheme.errorContainer
                                else -> MaterialTheme.colorScheme.secondaryContainer
                            },
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Text(
                                text = categoryBadge,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                        Text(
                            text = "#${step.stepIndex + 1} · ${step.toolName ?: step.stepType.name}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = buildString {
                            append("耗时 ${formatDuration(step.durationMs)}")
                            if (step.inputTokens > 0 || step.outputTokens > 0) {
                                append(" · Tokens ${step.inputTokens} in / ${step.outputTokens} out")
                            }
                            if (!step.screenshotPath.isNullOrBlank()) {
                                append(" · 含 SoM 截图")
                            }
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (step.durationMs > 0) {
                        Spacer(modifier = Modifier.height(4.dp))
                        LinearProgressIndicator(
                            progress = { durationFraction },
                            modifier = Modifier
                                .fillMaxWidth(0.75f)
                                .height(3.dp)
                                .clip(RoundedCornerShape(999.dp)),
                        )
                    }
                }

                step.safetyDecision?.let { decision ->
                    val bgColor = when (decision) {
                        SafetyDecision.SAFE, SafetyDecision.APPROVED -> MaterialTheme.colorScheme.secondaryContainer
                        SafetyDecision.DENIED, SafetyDecision.CONFIRM_REQUIRED, SafetyDecision.BLOCKED -> MaterialTheme.colorScheme.errorContainer
                        SafetyDecision.HUMAN_TAKEOVER -> MaterialTheme.colorScheme.tertiaryContainer
                    }
                    Surface(
                        color = bgColor,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.padding(end = 6.dp),
                    ) {
                        Text(
                            text = decision.name,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }

                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "收起步骤" else "展开步骤",
                )
            }

            if (expanded) {
                Spacer(modifier = Modifier.height(10.dp))

                if (isMcp) {
                    val parsed = remember(step.toolName) {
                        step.toolName?.let { ToolNamespace.parseMcpToolName(it) }
                    }
                    parsed?.let { (serverId, rawToolName) ->
                        Text(
                            text = "MCP Server：$serverId · 原始工具：$rawToolName",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontFamily = FontFamily.Monospace,
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                    }
                }

                step.foregroundPackage?.takeIf { it.isNotBlank() }?.let { pkg ->
                    Text(
                        text = "前台应用：$pkg",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                }

                step.thoughtText?.takeIf { it.isNotBlank() }?.let { thought ->
                    TraceBlock(
                        label = "思考 / 说明",
                        content = thought,
                        onCopy = { onCopyText("思考说明", thought) },
                    )
                }

                step.toolArgsJson?.takeIf { it.isNotBlank() }?.let { args ->
                    val formatted = remember(args) { formatJsonIfPossible(args) }
                    val label = if (isMcp) "MCP 请求报文 (JSON)" else "工具入参 (JSON)"
                    Spacer(modifier = Modifier.height(6.dp))
                    TraceBlock(
                        label = label,
                        content = formatted,
                        monospace = true,
                        onCopy = { onCopyText(label, formatted) },
                    )
                }

                step.toolResultJson?.takeIf { it.isNotBlank() }?.let { result ->
                    val formatted = remember(result) { formatJsonIfPossible(result) }
                    val label = if (isMcp) "MCP 响应报文" else "工具出参 / 结果"
                    Spacer(modifier = Modifier.height(6.dp))
                    TraceBlock(
                        label = label,
                        content = formatted,
                        monospace = true,
                        onCopy = { onCopyText(label, formatted) },
                    )
                }

                SomScreenshotPreview(
                    screenshotPath = step.screenshotPath,
                    onOpenFullscreen = onOpenScreenshot,
                    onTouchAttachment = onTouchAttachment,
                )

                step.uiTreeSnapshot?.takeIf { it.isNotBlank() }?.let { tree ->
                    Spacer(modifier = Modifier.height(6.dp))
                    UiTreeTraceBlock(
                        content = tree,
                        onCopy = { onCopyText("UI 树快照", tree) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SomScreenshotPreview(
    screenshotPath: String?,
    onOpenFullscreen: (String) -> Unit,
    onTouchAttachment: (String) -> Unit,
) {
    val cleanPath = screenshotPath?.takeIf { it.isNotBlank() } ?: return
    var imageState by remember(cleanPath) { mutableStateOf<SomBitmapLoadState>(SomBitmapLoadState.Loading) }
    LaunchedEffect(cleanPath) {
        imageState = withContext(Dispatchers.IO) {
            val file = File(cleanPath)
            if (!file.exists()) {
                SomBitmapLoadState.Missing
            } else {
                val bmp = runCatching { BitmapFactory.decodeFile(cleanPath)?.asImageBitmap() }.getOrNull()
                if (bmp != null) {
                    onTouchAttachment(cleanPath)
                    SomBitmapLoadState.Loaded(bmp)
                } else {
                    SomBitmapLoadState.Missing
                }
            }
        }
    }

    Spacer(modifier = Modifier.height(8.dp))
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "SoM 标注截图预览",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium,
            )
            if (imageState is SomBitmapLoadState.Loaded) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.clickable { onOpenFullscreen(cleanPath) },
                ) {
                    Icon(
                        imageVector = Icons.Default.ZoomIn,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(3.dp))
                    Text(
                        text = "点击全屏缩放",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        when (val state = imageState) {
            SomBitmapLoadState.Loading -> {
                Text(
                    text = "正在加载 SoM 截图...",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SomBitmapLoadState.Missing -> {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.ImageNotSupported,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "本地 SoM 截图附件已由 LRU 策略自动清理或不存在（${File(cleanPath).name}）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            is SomBitmapLoadState.Loaded -> {
                Image(
                    bitmap = state.bitmap,
                    contentDescription = "SoM 标注截图预览",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                        .clickable { onOpenFullscreen(cleanPath) },
                )
            }
        }
    }
}

private sealed interface SomBitmapLoadState {
    data object Loading : SomBitmapLoadState
    data object Missing : SomBitmapLoadState
    data class Loaded(val bitmap: ImageBitmap) : SomBitmapLoadState
}

@Composable
private fun FullscreenSomImageDialog(
    screenshotPath: String,
    onDismiss: () -> Unit,
) {
    var bitmap by remember(screenshotPath) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(screenshotPath) {
        bitmap = withContext(Dispatchers.IO) {
            runCatching { BitmapFactory.decodeFile(screenshotPath)?.asImageBitmap() }.getOrNull()
        }
    }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.94f)),
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap!!,
                    contentDescription = "SoM 全屏截图",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val newScale = (scale * zoom).coerceIn(1f, 4f)
                                scale = newScale
                                offset = if (newScale > 1f) {
                                    offset + pan
                                } else {
                                    Offset.Zero
                                }
                            }
                        }
                        .graphicsLayer(
                            scaleX = scale,
                            scaleY = scale,
                            translationX = offset.x,
                            translationY = offset.y,
                        ),
                )
            } else {
                Text(
                    text = "截图无法加载",
                    color = Color.White,
                    modifier = Modifier.align(Alignment.Center),
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "双指缩放查看标注编号（${String.format(Locale.US, "%.1fx", scale)}）",
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium,
                )
                Row {
                    if (scale > 1.05f) {
                        TextButton(
                            onClick = {
                                scale = 1f
                                offset = Offset.Zero
                            },
                        ) {
                            Text("重置", color = Color.White)
                        }
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "关闭", tint = Color.White)
                    }
                }
            }
        }
    }
}

@Composable
private fun UiTreeTraceBlock(
    content: String,
    onCopy: () -> Unit,
) {
    var expanded by remember(content) { mutableStateOf(false) }
    var keyword by remember(content) { mutableStateOf("") }
    val totalLines = remember(content) { content.lineSequence().count() }
    val displayedText = remember(content, keyword) {
        val q = keyword.trim()
        if (q.isEmpty()) {
            content
        } else {
            content.lineSequence()
                .filter { it.contains(q, ignoreCase = true) }
                .joinToString("\n")
                .ifBlank { "（无包含 \"$q\" 的节点行）" }
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "UI 树快照（$totalLines 行 · ${content.length} 字符）",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onCopy, modifier = Modifier.size(26.dp)) {
                Icon(
                    imageVector = Icons.Default.ContentCopy,
                    contentDescription = "复制 UI 树",
                    modifier = Modifier.size(15.dp),
                )
            }
            Icon(
                imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (expanded) "收起 UI 树快照" else "展开 UI 树快照",
                modifier = Modifier.size(18.dp),
            )
        }
        if (expanded) {
            Spacer(modifier = Modifier.height(4.dp))
            OutlinedTextField(
                value = keyword,
                onValueChange = { keyword = it },
                placeholder = { Text("按节点编号/文本过滤 UI 树...", style = MaterialTheme.typography.labelSmall) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = displayedText,
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                        RoundedCornerShape(8.dp),
                    )
                    .padding(8.dp),
            )
        }
    }
}

@Composable
private fun TraceBlock(
    label: String,
    content: String,
    monospace: Boolean = false,
    onCopy: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onCopy, modifier = Modifier.size(26.dp)) {
                Icon(
                    imageVector = Icons.Default.ContentCopy,
                    contentDescription = "复制 $label",
                    modifier = Modifier.size(15.dp),
                )
            }
        }
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = content,
            fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    RoundedCornerShape(8.dp),
                )
                .padding(8.dp),
        )
    }
}

private fun formatJsonIfPossible(raw: String): String {
    val trimmed = raw.trim()
    if (!(trimmed.startsWith("{") || trimmed.startsWith("["))) return raw
    return runCatching {
        val element = PrettyFormatterJson.parseToJsonElement(trimmed)
        PrettyFormatterJson.encodeToString(JsonElement.serializer(), element)
    }.getOrDefault(raw)
}

private fun formatDuration(ms: Long): String = when {
    ms < 1000L -> "${ms}ms"
    ms < 60_000L -> String.format(Locale.US, "%.2fs", ms / 1000.0)
    else -> {
        val minutes = ms / 60_000L
        val seconds = (ms % 60_000L) / 1000L
        "${minutes}m${seconds}s"
    }
}

internal fun formatByteSize(bytes: Long): String = when {
    bytes < 1024L -> "${bytes}B"
    bytes < 1024L * 1024L -> String.format(Locale.US, "%.1fKB", bytes / 1024.0)
    else -> String.format(Locale.US, "%.1fMB", bytes / (1024.0 * 1024.0))
}
