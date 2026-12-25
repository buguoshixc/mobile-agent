package com.mobileagent.app.di

import com.mobileagent.app.runtime.McpRuntimeManager
import com.mobileagent.app.ui.chat.ChatViewModel
import com.mobileagent.app.ui.mcp.McpViewModel
import com.mobileagent.app.ui.models.ModelsViewModel
import com.mobileagent.app.ui.trace.TraceInspectorViewModel
import com.mobileagent.automation.DeviceController
import com.mobileagent.automation.NoOpDeviceController
import com.mobileagent.core.agent.AgentOrchestrator
import com.mobileagent.core.agent.FlowApprovalHandler
import com.mobileagent.core.agent.ToolRegistry
import com.mobileagent.core.data.local.MobileAgentDatabase
import com.mobileagent.core.data.repository.ChatRepository
import com.mobileagent.core.data.repository.McpConfigRepository
import com.mobileagent.core.data.repository.MemoryRepository
import com.mobileagent.core.data.repository.ModelProfileRepository
import com.mobileagent.core.data.security.AndroidKeystoreSecretStore
import com.mobileagent.core.llm.LlmGateway
import com.mobileagent.core.llm.LlmRouter
import com.mobileagent.core.mcp.McpClient
import com.mobileagent.core.mcp.RemoteMcpClient
import com.mobileagent.core.model.SecretStore
import com.mobileagent.core.safety.SafetyGuard
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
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

    single<SecretStore> { AndroidKeystoreSecretStore(androidContext()) }

    single { ChatRepository(get(), get(), get(), get()) }
    single { ModelProfileRepository(get(), get()) }
    single { McpConfigRepository(get(), get(), get()) }
    single { MemoryRepository(get()) }

    single<LlmGateway> { LlmRouter(get<HttpClient>()) }
    single<McpClient> { RemoteMcpClient(get<HttpClient>()) }
    single { SafetyGuard() }
    single { ToolRegistry() }
    single { FlowApprovalHandler() }
    single { AgentOrchestrator(get(), get(), get()) }
    single<DeviceController> { NoOpDeviceController() }

    single { McpRuntimeManager(get(), get(), get(), get()) }

    viewModel { ChatViewModel(get(), get(), get(), get(), get(), get(), get()) }
    viewModel { ModelsViewModel(get(), get()) }
    viewModel { McpViewModel(get(), get()) }
    viewModel { (runId: String) -> TraceInspectorViewModel(runId, get()) }
}
