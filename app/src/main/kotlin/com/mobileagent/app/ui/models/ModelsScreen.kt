package com.mobileagent.app.ui.models

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobileagent.core.model.ConnectionTestResult
import com.mobileagent.core.model.ModelProfile
import com.mobileagent.core.model.ProviderType
import com.mobileagent.core.model.VoiceEngineType
import com.mobileagent.core.model.VoiceSettings
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelsScreen(
    viewModel: ModelsViewModel,
    modifier: Modifier = Modifier,
) {
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val voiceSettings by viewModel.voiceSettings.collectAsStateWithLifecycle()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var editingProfile by remember { mutableStateOf<ModelProfile?>(null) }
    var editingApiKey by remember { mutableStateOf("") }
    var editingHeaders by remember { mutableStateOf("") }
    var showEditor by remember { mutableStateOf(false) }
    var showVoiceEditor by remember { mutableStateOf(false) }
    var editingVoiceApiKey by remember { mutableStateOf("") }

    LaunchedEffect(uiState.message) {
        uiState.message?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearMessage()
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(title = { Text("模型配置与路由") })
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    editingProfile = null
                    editingApiKey = ""
                    editingHeaders = ""
                    showEditor = true
                },
            ) {
                Icon(Icons.Default.Add, contentDescription = "添加模型")
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        val planner = profiles.firstOrNull { it.isDefaultPlanner } ?: profiles.firstOrNull()
        val vision = profiles.firstOrNull { it.isDefaultVision }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "routing-summary") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "双模型路由策略",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "默认规划模型 (Planner)：${planner?.let { "${it.name} (${it.modelId})" } ?: "未配置"}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            text = "可选视觉模型 (Vision)：${vision?.let { "${it.name} (${it.modelId})" } ?: "未独立设置（默认复用规划模型）"}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            item(key = "voice-engine-summary") {
                val voiceEngineType = voiceSettings.engineType
                val reusedProfile = voiceSettings.reuseProfileId?.let { id ->
                    profiles.firstOrNull { it.id == id }
                }
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                    ),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "语音识别引擎 (VoiceInputEngine)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "当前引擎：${voiceEngineType.displayName()}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            text = "识别语言：${voiceSettings.languageTag}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (voiceEngineType != VoiceEngineType.SYSTEM_SPEECH_RECOGNIZER) {
                            Text(
                                text = "远程模型：${voiceSettings.remoteModelId.ifBlank { voiceEngineType.defaultModelId() }}" +
                                    (reusedProfile?.let { " · 复用「${it.name}」" } ?: ""),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                text = "Base URL：${voiceSettings.remoteBaseUrl.ifBlank { voiceEngineType.defaultBaseUrl() }}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    editingVoiceApiKey = viewModel.loadVoiceApiKey()
                                    showVoiceEditor = true
                                }
                            },
                        ) {
                            Text("配置语音引擎")
                        }
                    }
                }
            }

            if (profiles.isEmpty()) {
                item {
                    Text(
                        text = "尚未配置模型，请点击右下角 + 添加 OpenAI-Compatible、Gemini 或 Anthropic 模型。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            items(profiles, key = { it.id }) { profile ->
                ModelProfileCard(
                    profile = profile,
                    isTesting = profile.id in uiState.testingProfileIds,
                    testResult = uiState.testResults[profile.id],
                    onSetPlanner = { viewModel.setDefaultPlanner(profile.id) },
                    onToggleVision = { viewModel.toggleDefaultVision(profile) },
                    onTest = { viewModel.testProfile(profile) },
                    onEdit = {
                        scope.launch {
                            val (key, headers) = viewModel.loadSecrets(profile.id)
                            editingProfile = profile
                            editingApiKey = key
                            editingHeaders = headers.entries.joinToString("\n") { "${it.key}: ${it.value}" }
                            showEditor = true
                        }
                    },
                    onDelete = { viewModel.deleteProfile(profile.id) },
                )
            }
        }
    }

    if (showEditor) {
        ModelProfileEditorDialog(
            initialProfile = editingProfile,
            initialApiKey = editingApiKey,
            initialHeadersText = editingHeaders,
            onDismiss = { showEditor = false },
            onSave = { name, providerType, baseUrl, modelId, apiKey, supportsVision, maxCtx, headers ->
                viewModel.saveProfile(
                    existingId = editingProfile?.id,
                    name = name,
                    providerType = providerType,
                    baseUrl = baseUrl,
                    modelId = modelId,
                    apiKey = apiKey,
                    supportsVision = supportsVision,
                    maxContextTokens = maxCtx,
                    customHeaders = headers,
                )
                showEditor = false
            },
        )
    }

    if (showVoiceEditor) {
        VoiceSettingsEditorDialog(
            initialSettings = voiceSettings,
            initialApiKey = editingVoiceApiKey,
            profiles = profiles,
            onDismiss = { showVoiceEditor = false },
            onSave = { settings, apiKey ->
                viewModel.saveVoiceSettings(settings, apiKey)
                showVoiceEditor = false
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelProfileCard(
    profile: ModelProfile,
    isTesting: Boolean,
    testResult: ConnectionTestResult?,
    onSetPlanner: () -> Unit,
    onToggleVision: () -> Unit,
    onTest: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = profile.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "${profile.providerType.displayName()} · ${profile.modelId}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = profile.baseUrl,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onEdit) {
                    Icon(Icons.Default.Edit, contentDescription = "编辑")
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Default.Delete, contentDescription = "删除")
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = profile.isDefaultPlanner,
                    onClick = onSetPlanner,
                    label = { Text(if (profile.isDefaultPlanner) "默认规划模型" else "设为规划模型") },
                )
                FilterChip(
                    selected = profile.isDefaultVision,
                    onClick = onToggleVision,
                    enabled = profile.supportsVision,
                    label = { Text(if (profile.isDefaultVision) "当前视觉模型" else "设为视觉模型") },
                )
                AssistChip(
                    onClick = onTest,
                    enabled = !isTesting,
                    label = { Text(if (isTesting) "测试中..." else "连通性测试") },
                    leadingIcon = {
                        if (isTesting) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.NetworkCheck, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                    },
                )
            }

            testResult?.let { res ->
                Text(
                    text = (if (res.success) "✓ " else "✗ ") + "${res.message} (${res.latencyMs}ms)",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (res.success) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelProfileEditorDialog(
    initialProfile: ModelProfile?,
    initialApiKey: String,
    initialHeadersText: String,
    onDismiss: () -> Unit,
    onSave: (
        name: String,
        providerType: ProviderType,
        baseUrl: String,
        modelId: String,
        apiKey: String?,
        supportsVision: Boolean,
        maxContextTokens: Int,
        customHeaders: Map<String, String>,
    ) -> Unit,
) {
    var providerType by remember { mutableStateOf(initialProfile?.providerType ?: ProviderType.OPENAI_COMPATIBLE) }
    var name by remember { mutableStateOf(initialProfile?.name ?: "") }
    var baseUrl by remember { mutableStateOf(initialProfile?.baseUrl ?: providerType.defaultBaseUrl()) }
    var modelId by remember { mutableStateOf(initialProfile?.modelId ?: "") }
    var apiKey by remember { mutableStateOf(initialApiKey) }
    var showApiKey by remember { mutableStateOf(false) }
    var supportsVision by remember { mutableStateOf(initialProfile?.supportsVision ?: true) }
    var maxContextText by remember { mutableStateOf((initialProfile?.maxContextTokens ?: 128_000).toString()) }
    var headersText by remember { mutableStateOf(initialHeadersText) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initialProfile == null) "添加模型配置" else "编辑模型配置") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("供应商协议", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ProviderType.entries.forEach { type ->
                        FilterChip(
                            selected = providerType == type,
                            onClick = {
                                val oldDefault = providerType.defaultBaseUrl()
                                providerType = type
                                if (baseUrl.isBlank() || baseUrl == oldDefault) {
                                    baseUrl = type.defaultBaseUrl()
                                }
                            },
                            label = { Text(type.displayName()) },
                        )
                    }
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("配置名称") },
                    placeholder = { Text("例如 DeepSeek / Gemini 2.5 / Claude") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("Base URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = modelId,
                    onValueChange = { modelId = it },
                    label = { Text("Model ID") },
                    placeholder = { Text("例如 gpt-4o / gemini-2.5-flash / claude-sonnet-4-20250514") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("API Key（Keystore 加密存储）") },
                    singleLine = true,
                    visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showApiKey = !showApiKey }) {
                            Icon(
                                if (showApiKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = null,
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = maxContextText,
                    onValueChange = { maxContextText = it.filter { ch -> ch.isDigit() } },
                    label = { Text("最大上下文 Tokens") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("支持多模态视觉理解 (Vision)", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = supportsVision, onCheckedChange = { supportsVision = it })
                }
                OutlinedTextField(
                    value = headersText,
                    onValueChange = { headersText = it },
                    label = { Text("自定义 Headers（每行 Key: Value，可选）") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val headers = parseHeadersLines(headersText)
                    onSave(
                        name,
                        providerType,
                        baseUrl,
                        modelId,
                        apiKey,
                        supportsVision,
                        maxContextText.toIntOrNull() ?: 128_000,
                        headers,
                    )
                },
                enabled = modelId.isNotBlank() && baseUrl.isNotBlank(),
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

internal fun parseHeadersLines(raw: String): Map<String, String> =
    raw.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && it.contains(':') }
        .associate { line ->
            val idx = line.indexOf(':')
            line.substring(0, idx).trim() to line.substring(idx + 1).trim()
        }
        .filterKeys { it.isNotBlank() }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoiceSettingsEditorDialog(
    initialSettings: VoiceSettings,
    initialApiKey: String,
    profiles: List<ModelProfile>,
    onDismiss: () -> Unit,
    onSave: (VoiceSettings, String?) -> Unit,
) {
    var engineType by remember { mutableStateOf(initialSettings.engineType) }
    var languageTag by remember { mutableStateOf(initialSettings.languageTag) }
    var reuseProfileId by remember { mutableStateOf(initialSettings.reuseProfileId) }
    var remoteBaseUrl by remember { mutableStateOf(initialSettings.remoteBaseUrl) }
    var remoteModelId by remember { mutableStateOf(initialSettings.remoteModelId) }
    var remotePrompt by remember { mutableStateOf(initialSettings.remotePrompt) }
    var apiKey by remember { mutableStateOf(initialApiKey) }
    var showApiKey by remember { mutableStateOf(false) }

    val compatibleProfiles = profiles.filter { isProfileCompatible(it, engineType) }
    val isRemote = engineType != VoiceEngineType.SYSTEM_SPEECH_RECOGNIZER

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("配置语音识别引擎") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("引擎类型", style = MaterialTheme.typography.labelMedium)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    VoiceEngineType.entries.forEach { type ->
                        FilterChip(
                            selected = engineType == type,
                            onClick = {
                                engineType = type
                                if (type == VoiceEngineType.SYSTEM_SPEECH_RECOGNIZER) {
                                    reuseProfileId = null
                                } else {
                                    val knownBaseDefaults = VoiceEngineType.entries
                                        .map { it.defaultBaseUrl() }
                                        .filter { it.isNotBlank() }
                                    val knownModelDefaults = VoiceEngineType.entries
                                        .map { it.defaultModelId() }
                                        .filter { it.isNotBlank() }
                                    if (remoteBaseUrl.isBlank() || remoteBaseUrl in knownBaseDefaults) {
                                        remoteBaseUrl = type.defaultBaseUrl()
                                    }
                                    if (remoteModelId.isBlank() || remoteModelId in knownModelDefaults) {
                                        remoteModelId = type.defaultModelId()
                                    }
                                    if (reuseProfileId != null &&
                                        profiles.none { it.id == reuseProfileId && isProfileCompatible(it, type) }
                                    ) {
                                        reuseProfileId = null
                                    }
                                }
                            },
                            label = { Text(type.displayName()) },
                        )
                    }
                }
                OutlinedTextField(
                    value = languageTag,
                    onValueChange = { languageTag = it },
                    label = { Text("识别语言 Language Tag") },
                    placeholder = { Text("例如 zh-CN 或 en-US") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (isRemote) {
                    Text("复用已有模型配置（可选）", style = MaterialTheme.typography.labelMedium)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FilterChip(
                            selected = reuseProfileId == null,
                            onClick = { reuseProfileId = null },
                            label = { Text("独立填写") },
                        )
                        compatibleProfiles.forEach { profile ->
                            FilterChip(
                                selected = reuseProfileId == profile.id,
                                onClick = { reuseProfileId = profile.id },
                                label = { Text(profile.name) },
                            )
                        }
                    }
                    Text(
                        text = if (compatibleProfiles.isEmpty()) {
                            "当前没有兼容的模型配置，可独立填写下方 Base URL 与 API Key。"
                        } else {
                            "选择兼容模型可复用其 API Key 与 Base URL；下方单独填写的 API Key 优先。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = remoteBaseUrl,
                        onValueChange = { remoteBaseUrl = it },
                        label = { Text("远程 ASR Base URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = remoteModelId,
                        onValueChange = { remoteModelId = it },
                        label = { Text("远程模型 ID") },
                        placeholder = { Text("例如 whisper-1 / gemini-2.5-flash") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = remotePrompt,
                        onValueChange = { remotePrompt = it },
                        label = { Text("转写提示词 Prompt（可选）") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        label = { Text("远程 ASR API Key（Keystore 加密存储）") },
                        singleLine = true,
                        visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showApiKey = !showApiKey }) {
                                Icon(
                                    if (showApiKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (showApiKey) "隐藏 API Key" else "显示 API Key",
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val selectedReuseId = if (isRemote) {
                        reuseProfileId?.takeIf { id -> compatibleProfiles.any { it.id == id } }
                    } else {
                        null
                    }
                    val normalizedBaseUrl = if (isRemote) {
                        remoteBaseUrl.trim().ifBlank { engineType.defaultBaseUrl() }
                    } else {
                        remoteBaseUrl.trim()
                    }
                    val normalizedModelId = if (isRemote) {
                        remoteModelId.trim().ifBlank { engineType.defaultModelId() }
                    } else {
                        remoteModelId.trim()
                    }
                    onSave(
                        VoiceSettings(
                            engineType = engineType,
                            languageTag = languageTag.trim().ifBlank { "zh-CN" },
                            remoteBaseUrl = normalizedBaseUrl,
                            remoteModelId = normalizedModelId,
                            remotePrompt = remotePrompt.trim(),
                            reuseProfileId = selectedReuseId,
                        ),
                        apiKey,
                    )
                },
                enabled = languageTag.isNotBlank() && (
                    !isRemote || (
                        remoteBaseUrl.isNotBlank() &&
                            remoteModelId.isNotBlank() &&
                            (apiKey.isNotBlank() || reuseProfileId != null)
                        )
                    ),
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

internal fun isProfileCompatible(
    profile: ModelProfile,
    engineType: VoiceEngineType,
): Boolean = when (engineType) {
    VoiceEngineType.SYSTEM_SPEECH_RECOGNIZER -> false
    VoiceEngineType.REMOTE_OPENAI_WHISPER -> profile.providerType == ProviderType.OPENAI_COMPATIBLE
    VoiceEngineType.REMOTE_GEMINI_AUDIO -> profile.providerType == ProviderType.GEMINI_NATIVE
}
