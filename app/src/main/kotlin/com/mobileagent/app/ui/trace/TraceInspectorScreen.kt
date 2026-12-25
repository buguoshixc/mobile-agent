package com.mobileagent.app.ui.trace

import android.graphics.BitmapFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobileagent.core.model.ExecutionRun
import com.mobileagent.core.model.ExecutionStep
import com.mobileagent.core.model.SafetyDecision
import kotlinx.coroutines.launch
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TraceInspectorScreen(
    viewModel: TraceInspectorViewModel,
    onBack: () -> Unit,
) {
    val run by viewModel.run.collectAsStateWithLifecycle()
    val steps by viewModel.steps.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("执行轨迹回放 (Trace Inspector)") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            val exported = viewModel.buildExportJson()
                            if (exported != null) {
                                clipboard.setText(AnnotatedString(exported))
                                scope.launch {
                                    snackbarHostState.showSnackbar("已复制 JSON 执行轨迹到剪贴板")
                                }
                            }
                        },
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "复制 JSON")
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
                    RunSummaryCard(run = r, stepCount = steps.size)
                }
            }

            if (steps.isEmpty()) {
                item {
                    Text(
                        text = "暂无执行步骤记录",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            items(steps, key = { it.id }) { step ->
                StepTraceCard(step = step)
            }
        }
    }
}

@Composable
private fun RunSummaryCard(
    run: ExecutionRun,
    stepCount: Int,
) {
    val totalMs = ((run.finishedAt ?: System.currentTimeMillis()) - run.startedAt).coerceAtLeast(0)
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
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
                    text = "$stepCount 步 · ${totalMs}ms",
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            Text(
                text = "规划模型：${run.plannerModel}" + (run.visionModel?.let { " | 视觉模型：$it" } ?: ""),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = "Token 消耗：输入 ${run.totalInputTokens} / 输出 ${run.totalOutputTokens}（总计 ${run.totalInputTokens + run.totalOutputTokens}）",
                style = MaterialTheme.typography.bodySmall,
            )
            if (!run.errorMessage.isNullOrBlank()) {
                Text(
                    text = "错误信息：${run.errorMessage}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun StepTraceCard(step: ExecutionStep) {
    var expanded by remember(step.id) { mutableStateOf(true) }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "#${step.stepIndex + 1} · ${step.stepType.name}" +
                            (step.toolName?.let { " · $it" } ?: ""),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = buildString {
                            append("耗时 ${step.durationMs}ms")
                            if (step.inputTokens > 0 || step.outputTokens > 0) {
                                append(" | Tokens: ${step.inputTokens} in / ${step.outputTokens} out")
                            }
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                step.safetyDecision?.let { decision ->
                    val bgColor = when (decision) {
                        SafetyDecision.SAFE, SafetyDecision.APPROVED -> MaterialTheme.colorScheme.secondaryContainer
                        SafetyDecision.DENIED, SafetyDecision.CONFIRM_REQUIRED -> MaterialTheme.colorScheme.errorContainer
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
                    contentDescription = null,
                )
            }

            if (expanded) {
                Spacer(modifier = Modifier.height(10.dp))
                step.foregroundPackage?.takeIf { it.isNotBlank() }?.let { pkg ->
                    Text(
                        text = "前台应用：$pkg",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                }
                step.thoughtText?.takeIf { it.isNotBlank() }?.let { thought ->
                    TraceBlock(label = "思考 / 说明", content = thought)
                }
                step.toolArgsJson?.takeIf { it.isNotBlank() }?.let { args ->
                    Spacer(modifier = Modifier.height(6.dp))
                    TraceBlock(label = "工具入参 (JSON)", content = args, monospace = true)
                }
                step.toolResultJson?.takeIf { it.isNotBlank() }?.let { result ->
                    Spacer(modifier = Modifier.height(6.dp))
                    TraceBlock(label = "工具出参 / 结果", content = result, monospace = true)
                }
                SomScreenshotPreview(screenshotPath = step.screenshotPath)
                step.uiTreeSnapshot?.takeIf { it.isNotBlank() }?.let { tree ->
                    Spacer(modifier = Modifier.height(6.dp))
                    CollapsibleTraceBlock(
                        label = "UI 树快照（${tree.length} 字符）",
                        content = tree,
                    )
                }
            }
        }
    }
}

@Composable
private fun SomScreenshotPreview(screenshotPath: String?) {
    val bitmap = remember(screenshotPath) {
        screenshotPath?.takeIf { it.isNotBlank() }?.let { path ->
            val file = File(path)
            if (file.exists()) {
                runCatching { BitmapFactory.decodeFile(path)?.asImageBitmap() }.getOrNull()
            } else {
                null
            }
        }
    }
    if (bitmap != null) {
        Spacer(modifier = Modifier.height(6.dp))
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "SoM 标注截图",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Image(
                bitmap = bitmap,
                contentDescription = "SoM 标注截图预览",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .background(
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                        RoundedCornerShape(8.dp),
                    ),
            )
        }
    }
}

@Composable
private fun CollapsibleTraceBlock(
    label: String,
    content: String,
) {
    var expanded by remember(label, content) { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (expanded) "收起 UI 树快照" else "展开 UI 树快照",
                modifier = Modifier.size(18.dp),
            )
        }
        if (expanded) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = content,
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
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Medium,
        )
        Spacer(modifier = Modifier.height(4.dp))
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
