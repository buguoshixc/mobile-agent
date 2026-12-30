package com.mobileagent.app.di

import com.mobileagent.app.overlay.RuntimeOverlayManager
import com.mobileagent.app.runtime.AgentExecutionCoordinator
import com.mobileagent.app.runtime.AndroidDeviceAutomationGateway
import com.mobileagent.app.runtime.McpRuntimeManager
import com.mobileagent.app.runtime.PhoneMcpServerManager
import com.mobileagent.app.ui.automation.AutomationViewModel
import com.mobileagent.app.ui.chat.ChatViewModel
import com.mobileagent.app.ui.mcp.McpViewModel
import com.mobileagent.app.ui.memory.MemoryViewModel
import com.mobileagent.app.ui.models.ModelsViewModel
import com.mobileagent.app.ui.trace.TraceInspectorViewModel
import com.mobileagent.app.voice.AndroidSpeechRecognizerEngine
import com.mobileagent.app.voice.RemoteAsrEngine
import com.mobileagent.app.voice.VoiceInputCoordinator
import com.mobileagent.automation.ControllerBackend
import com.mobileagent.automation.DeviceController
import com.mobileagent.automation.DeviceControllerRouter
import com.mobileagent.automation.OverlayAvoidanceController
import com.mobileagent.automation.accessibility.AccessibilityDeviceController
import com.mobileagent.automation.perception.HybridScreenPerceptor
import com.mobileagent.automation.shizuku.ShizukuDeviceController
import com.mobileagent.core.agent.AgentOrchestrator
import com.mobileagent.core.agent.FlowApprovalHandler
import com.mobileagent.core.agent.FlowHumanTakeoverHandler
import com.mobileagent.core.agent.MacroReplayEngine
import com.mobileagent.core.agent.RunPauseController
import com.mobileagent.core.agent.ToolRegistry
import com.mobileagent.core.agent.device.DeviceAutomationGateway
import com.mobileagent.core.data.local.MobileAgentDatabase
import com.mobileagent.core.data.repository.ChatRepository
import com.mobileagent.core.data.repository.McpConfigRepository
import com.mobileagent.core.data.repository.MemoryRepository
import com.mobileagent.core.data.repository.ModelProfileRepository
import com.mobileagent.core.data.repository.OverlayPreferencesRepository
import com.mobileagent.core.data.repository.PhoneMcpServerRepository
import com.mobileagent.core.data.repository.SkillRepository
import com.mobileagent.core.data.repository.VoiceSettingsRepository
import com.mobileagent.core.data.security.AndroidKeystoreSecretStore
import com.mobileagent.core.llm.LlmGateway
import com.mobileagent.core.llm.LlmRouter
import com.mobileagent.core.llm.RemoteAsrClient
import com.mobileagent.core.mcp.McpClient
import com.mobileagent.core.mcp.RemoteMcpClient
import com.mobileagent.core.model.SecretStore
import com.mobileagent.core.model.TraceAttachmentCacheManager
import com.mobileagent.core.model.VoiceInputEngine
import com.mobileagent.core.safety.SafetyGuard
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
import java.io.File
import java.util.concurrent.TimeUnit

val appModule = module {
    single {
        HttpClient(OkHttp) {
            engine {
                config {
                    connectTimeout(20, TimeUnit.SECONDS)
                    readTimeout(120, TimeUnit.SECONDS)
                    writeTimeout(30, TimeUnit.SECONDS)
                }
            }
        }
    }

    single { MobileAgentDatabase.create(androidContext()) }
    single { get<MobileAgentDatabase>().sessionDao() }
    single { get<MobileAgentDatabase>().messageDao() }
    single { get<MobileAgentDatabase>().executionRunDao() }
    single { get<MobileAgentDatabase>().executionStepDao() }
    single { get<MobileAgentDatabase>().mcpServerDao() }
    single { get<MobileAgentDatabase>().mcpToolDao() }
    single { get<MobileAgentDatabase>().modelProfileDao() }
    single { get<MobileAgentDatabase>().memoryEntryDao() }
    single { get<MobileAgentDatabase>().skillDao() }

    single<SecretStore> { AndroidKeystoreSecretStore(androidContext()) }

    single { ChatRepository(get(), get(), get(), get()) }
    single { ModelProfileRepository(get(), get()) }
    single { McpConfigRepository(get(), get(), get()) }
    single { MemoryRepository(get()) }
    single { SkillRepository(get()) }
    single { VoiceSettingsRepository(androidContext(), get()) }
    single { OverlayPreferencesRepository(androidContext()) }
    single { PhoneMcpServerRepository(androidContext(), get()) }

    single<LlmGateway> { LlmRouter(get<HttpClient>()) }
    single { RemoteAsrClient(get<HttpClient>()) }
    single<McpClient> { RemoteMcpClient(get<HttpClient>()) }
    single { SafetyGuard() }
    single { ToolRegistry() }
    single { FlowApprovalHandler() }
    single { FlowHumanTakeoverHandler() }
    single { RunPauseController() }
    single { AgentOrchestrator(get(), get(), get()) }
    single { MacroReplayEngine(get(), get(), get()) }
    single { McpRuntimeManager(get(), get(), get(), get()) }

    single {
        RuntimeOverlayManager(
            context = androidContext(),
            mcpConfigRepository = get<McpConfigRepository>(),
            overlayPreferencesRepository = get<OverlayPreferencesRepository>(),
            voiceInputEngine = get<VoiceInputCoordinator>(),
            skillRepository = get<SkillRepository>(),
        )
    }
    single<OverlayAvoidanceController> { get<RuntimeOverlayManager>() }

    single {
        AccessibilityDeviceController(
            context = androidContext(),
            overlayAvoidance = get<OverlayAvoidanceController>(),
        )
    }
    single {
        ShizukuDeviceController(
            context = androidContext(),
            overlayAvoidance = get<OverlayAvoidanceController>(),
            accessibilityFallback = get<AccessibilityDeviceController>(),
        )
    }
    single {
        val prefs = get<OverlayPreferencesRepository>()
        DeviceControllerRouter(
            accessibilityController = get<AccessibilityDeviceController>(),
            shizukuController = get<ShizukuDeviceController>(),
        ).apply {
            val savedBackend = if (
                prefs.preferredBackendName.value.equals(
                    OverlayPreferencesRepository.BACKEND_SHIZUKU,
                    ignoreCase = true,
                )
            ) {
                ControllerBackend.SHIZUKU
            } else {
                ControllerBackend.ACCESSIBILITY
            }
            setPreferredBackend(savedBackend)
            setExecutionDisplayMode(prefs.executionDisplayMode.value)
        }
    }
    single<DeviceController> { get<DeviceControllerRouter>() }

    single {
        TraceAttachmentCacheManager(
            cacheDir = File(androidContext().filesDir, "traces"),
        )
    }
    single {
        HybridScreenPerceptor(
            deviceController = get<DeviceController>(),
            ownPackageName = androidContext().packageName,
            traceCacheDir = get<TraceAttachmentCacheManager>().cacheDir,
        )
    }
    single {
        AndroidDeviceAutomationGateway(
            deviceController = get<DeviceController>(),
            perceptor = get<HybridScreenPerceptor>(),
        )
    }
    single<DeviceAutomationGateway> { get<AndroidDeviceAutomationGateway>() }

    single {
        PhoneMcpServerManager(
            context = androidContext(),
            repository = get<PhoneMcpServerRepository>(),
            deviceGateway = get<DeviceAutomationGateway>(),
            deviceRouter = get<DeviceControllerRouter>(),
            safetyGuard = get<SafetyGuard>(),
            approvalHandler = get<FlowApprovalHandler>(),
            skillRepository = get<SkillRepository>(),
        )
    }

    single {
        AndroidSpeechRecognizerEngine(androidContext()) {
            get<VoiceSettingsRepository>().getSettings()
        }
    }
    single {
        RemoteAsrEngine(
            context = androidContext(),
            remoteAsrClient = get<RemoteAsrClient>(),
            voiceSettingsRepository = get<VoiceSettingsRepository>(),
            modelProfileRepository = get<ModelProfileRepository>(),
        )
    }
    single {
        VoiceInputCoordinator(
            context = androidContext(),
            voiceSettingsRepository = get<VoiceSettingsRepository>(),
            systemEngine = get<AndroidSpeechRecognizerEngine>(),
            remoteEngine = get<RemoteAsrEngine>(),
        )
    }
    single<VoiceInputEngine> { get<VoiceInputCoordinator>() }

    single {
        AgentExecutionCoordinator(
            context = androidContext(),
            chatRepository = get<ChatRepository>(),
            modelProfileRepository = get<ModelProfileRepository>(),
            memoryRepository = get<MemoryRepository>(),
            skillRepository = get<SkillRepository>(),
            mcpRuntimeManager = get<McpRuntimeManager>(),
            orchestrator = get<AgentOrchestrator>(),
            macroReplayEngine = get<MacroReplayEngine>(),
            approvalHandler = get<FlowApprovalHandler>(),
            takeoverHandler = get<FlowHumanTakeoverHandler>(),
            pauseController = get<RunPauseController>(),
            toolRegistry = get<ToolRegistry>(),
            deviceGateway = get<DeviceAutomationGateway>(),
            deviceRouter = get<DeviceControllerRouter>(),
            overlayPreferencesRepository = get<OverlayPreferencesRepository>(),
            phoneMcpServerManager = get<PhoneMcpServerManager>(),
        )
    }

    viewModel {
        ChatViewModel(
            savedStateHandle = get(),
            chatRepository = get<ChatRepository>(),
            modelProfileRepository = get<ModelProfileRepository>(),
            coordinator = get<AgentExecutionCoordinator>(),
            mcpConfigRepository = get<McpConfigRepository>(),
            overlayPreferencesRepository = get<OverlayPreferencesRepository>(),
            voiceInputEngine = get<VoiceInputCoordinator>(),
            skillRepository = get<SkillRepository>(),
        )
    }
    viewModel {
        ModelsViewModel(
            repository = get<ModelProfileRepository>(),
            llmGateway = get<LlmGateway>(),
            voiceSettingsRepository = get<VoiceSettingsRepository>(),
        )
    }
    viewModel {
        McpViewModel(
            repository = get<McpConfigRepository>(),
            runtimeManager = get<McpRuntimeManager>(),
            phoneMcpServerManager = get<PhoneMcpServerManager>(),
        )
    }
    viewModel {
        MemoryViewModel(
            memoryRepository = get<MemoryRepository>(),
            skillRepository = get<SkillRepository>(),
            deviceGateway = get<DeviceAutomationGateway>(),
            coordinator = get<AgentExecutionCoordinator>(),
        )
    }
    viewModel { (runId: String) ->
        TraceInspectorViewModel(
            runId = runId,
            chatRepository = get<ChatRepository>(),
            skillRepository = get<SkillRepository>(),
            cacheManager = get<TraceAttachmentCacheManager>(),
        )
    }
    viewModel {
        AutomationViewModel(
            context = androidContext(),
            deviceGateway = get<DeviceAutomationGateway>(),
            deviceRouter = get<DeviceControllerRouter>(),
            shizukuController = get<ShizukuDeviceController>(),
            toolRegistry = get<ToolRegistry>(),
            overlayPreferencesRepository = get<OverlayPreferencesRepository>(),
            traceAttachmentCacheManager = get<TraceAttachmentCacheManager>(),
            chatRepository = get<ChatRepository>(),
        )
    }
}
