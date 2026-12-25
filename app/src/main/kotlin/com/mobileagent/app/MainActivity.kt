package com.mobileagent.app

import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.mobileagent.app.service.AgentForegroundService
import com.mobileagent.app.ui.automation.AutomationScreen
import com.mobileagent.app.ui.automation.AutomationViewModel
import com.mobileagent.app.ui.chat.ChatScreen
import com.mobileagent.app.ui.chat.ChatViewModel
import com.mobileagent.app.ui.mcp.McpScreen
import com.mobileagent.app.ui.mcp.McpViewModel
import com.mobileagent.app.ui.memory.MemoryScreen
import com.mobileagent.app.ui.memory.MemoryViewModel
import com.mobileagent.app.ui.models.ModelsScreen
import com.mobileagent.app.ui.models.ModelsViewModel
import com.mobileagent.app.ui.theme.MobileAgentTheme
import com.mobileagent.app.ui.trace.TraceInspectorScreen
import com.mobileagent.app.ui.trace.TraceInspectorViewModel
import com.mobileagent.core.data.repository.OverlayPreferencesRepository
import org.koin.android.ext.android.inject
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

class MainActivity : ComponentActivity() {
    private val overlayPreferencesRepository: OverlayPreferencesRepository by inject()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (overlayPreferencesRepository.floatingBallEnabled.value && Settings.canDrawOverlays(this)) {
            AgentForegroundService.enableFloatingBall(this)
        }
        enableEdgeToEdge()
        setContent {
            MobileAgentTheme {
                MobileAgentAppRoot()
            }
        }
    }
}

private enum class TopDestination(
    val route: String,
    val label: String,
    val icon: ImageVector,
) {
    CHAT("chat", "对话", Icons.Default.ChatBubble),
    MCP("mcp", "MCP", Icons.Default.Extension),
    MEMORY("memory", "记忆", Icons.Default.Bookmarks),
    MODELS("models", "模型", Icons.Default.Tune),
    AUTOMATION("automation", "操屏", Icons.Default.TouchApp),
}

@Composable
private fun MobileAgentAppRoot() {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val showBottomBar = TopDestination.entries.any { it.route == currentRoute }

    val chatViewModel: ChatViewModel = koinViewModel()
    val modelsViewModel: ModelsViewModel = koinViewModel()
    val mcpViewModel: McpViewModel = koinViewModel()
    val memoryViewModel: MemoryViewModel = koinViewModel()
    val automationViewModel: AutomationViewModel = koinViewModel()

    Scaffold(
        bottomBar = {
            if (showBottomBar) {
                NavigationBar {
                    TopDestination.entries.forEach { dest ->
                        NavigationBarItem(
                            selected = currentRoute == dest.route,
                            onClick = {
                                if (currentRoute != dest.route) {
                                    navController.navigate(dest.route) {
                                        popUpTo(TopDestination.CHAT.route) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                }
                            },
                            icon = { Icon(dest.icon, contentDescription = dest.label) },
                            label = { Text(dest.label) },
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = TopDestination.CHAT.route,
            modifier = Modifier.padding(innerPadding),
        ) {
            composable(TopDestination.CHAT.route) {
                ChatScreen(
                    viewModel = chatViewModel,
                    onOpenTrace = { runId -> navController.navigate("trace/$runId") },
                    onNavigateToModels = {
                        navController.navigate(TopDestination.MODELS.route) {
                            popUpTo(TopDestination.CHAT.route) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                )
            }
            composable(TopDestination.MCP.route) {
                McpScreen(viewModel = mcpViewModel)
            }
            composable(TopDestination.MEMORY.route) {
                MemoryScreen(viewModel = memoryViewModel)
            }
            composable(TopDestination.MODELS.route) {
                ModelsScreen(viewModel = modelsViewModel)
            }
            composable(TopDestination.AUTOMATION.route) {
                AutomationScreen(viewModel = automationViewModel)
            }
            composable(
                route = "trace/{runId}",
                arguments = listOf(navArgument("runId") { type = NavType.StringType }),
            ) { entry ->
                val runId = entry.arguments?.getString("runId").orEmpty()
                val traceVm: TraceInspectorViewModel = koinViewModel(
                    key = runId,
                    parameters = { parametersOf(runId) },
                )
                TraceInspectorScreen(
                    viewModel = traceVm,
                    onBack = { navController.popBackStack() },
                )
            }
        }
    }
}
