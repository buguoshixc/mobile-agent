package com.mobileagent.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.mobileagent.app.overlay.InAppDialogHostTracker
import com.mobileagent.app.runtime.AgentExecutionCoordinator
import com.mobileagent.app.runtime.AppLaunchCommand
import com.mobileagent.app.runtime.AppLaunchCommandBus
import com.mobileagent.app.runtime.ShareIntentParser
import com.mobileagent.app.service.AgentForegroundService
import com.mobileagent.app.ui.automation.AutomationScreen
import com.mobileagent.app.ui.automation.AutomationViewModel
import com.mobileagent.app.ui.chat.ChatScreen
import com.mobileagent.app.ui.chat.ChatViewModel
import com.mobileagent.app.ui.chat.HighRiskApprovalDialog
import com.mobileagent.app.ui.chat.HumanTakeoverDialog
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
import org.koin.compose.koinInject
import org.koin.core.parameter.parametersOf

class MainActivity : ComponentActivity() {
    private val overlayPreferencesRepository: OverlayPreferencesRepository by inject()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null &&
            overlayPreferencesRepository.floatingBallEnabled.value &&
            Settings.canDrawOverlays(this)
        ) {
            AgentForegroundService.enableFloatingBall(this)
        }
        if (savedInstanceState == null) {
            handleLaunchIntent(intent)
        }
        enableEdgeToEdge()
        window.decorView.isForceDarkAllowed = false
        setContent {
            MobileAgentTheme {
                MobileAgentAppRoot()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLaunchIntent(intent)
    }

    private fun handleLaunchIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_SEND -> {
                if (intent.type?.startsWith("text/") == true) {
                    val formatted = ShareIntentParser.formatSharedPrompt(
                        subject = intent.getStringExtra(Intent.EXTRA_SUBJECT),
                        text = intent.getStringExtra(Intent.EXTRA_TEXT),
                    )
                    if (formatted != null) {
                        AppLaunchCommandBus.emit(AppLaunchCommand.PrefillSharedText(formatted))
                    }
                }
            }

            ACTION_NEW_CHAT -> {
                AppLaunchCommandBus.emit(AppLaunchCommand.NewChatSession)
            }

            ACTION_TOGGLE_FLOATING_BALL -> {
                if (overlayPreferencesRepository.floatingBallEnabled.value) {
                    AgentForegroundService.disableFloatingBall(this)
                } else if (Settings.canDrawOverlays(this)) {
                    AgentForegroundService.enableFloatingBall(this)
                } else {
                    val settingsIntent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName"),
                    )
                    runCatching { startActivity(settingsIntent) }.onFailure {
                        runCatching { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)) }
                    }
                }
            }
        }
    }

    companion object {
        const val ACTION_NEW_CHAT = "com.mobileagent.app.action.NEW_CHAT"
        const val ACTION_TOGGLE_FLOATING_BALL = "com.mobileagent.app.action.TOGGLE_FLOATING_BALL"
    }
}

private enum class TopDestination(
    val route: String,
    val label: String,
    val icon: ImageVector,
    val unselectedIcon: ImageVector,
) {
    CHAT("chat", "对话", Icons.Default.ChatBubble, Icons.Outlined.ChatBubbleOutline),
    MCP("mcp", "MCP", Icons.Default.Extension, Icons.Outlined.Extension),
    MEMORY("memory", "记忆", Icons.Default.Bookmarks, Icons.Outlined.Bookmarks),
    MODELS("models", "模型", Icons.Default.Tune, Icons.Outlined.Tune),
    AUTOMATION("automation", "操屏", Icons.Default.TouchApp, Icons.Outlined.TouchApp),
}

@Composable
private fun AppBottomBar(
    currentRoute: String?,
    onNavigate: (TopDestination) -> Unit,
) {
    Column {
        HorizontalDivider(
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
        )
        NavigationBar(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 0.dp,
        ) {
            TopDestination.entries.forEach { dest ->
                val selected = currentRoute == dest.route
                NavigationBarItem(
                    selected = selected,
                    onClick = { onNavigate(dest) },
                    icon = {
                        Icon(
                            imageVector = if (selected) dest.icon else dest.unselectedIcon,
                            contentDescription = dest.label,
                        )
                    },
                    label = {
                        Text(
                            text = dest.label,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        )
                    },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        selectedTextColor = MaterialTheme.colorScheme.primary,
                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                )
            }
        }
    }
}

@Composable
private fun MobileAgentAppRoot() {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val showBottomBar = TopDestination.entries.any { it.route == currentRoute }

    val coordinator: AgentExecutionCoordinator = koinInject()
    val runtimeState by coordinator.runtimeState.collectAsStateWithLifecycle()
    val pendingLaunchCommand by AppLaunchCommandBus.pendingCommand.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(pendingLaunchCommand, currentRoute) {
        if (pendingLaunchCommand != null && currentRoute != TopDestination.CHAT.route) {
            navController.navigate(TopDestination.CHAT.route) {
                popUpTo(TopDestination.CHAT.route) { saveState = true }
                launchSingleTop = true
                restoreState = true
            }
        }
    }

    DisposableEffect(lifecycleOwner) {
        val isResumedNow = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        InAppDialogHostTracker.setChatDialogHostActive(isResumedNow)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> InAppDialogHostTracker.setChatDialogHostActive(true)
                Lifecycle.Event.ON_PAUSE,
                Lifecycle.Event.ON_STOP,
                Lifecycle.Event.ON_DESTROY,
                -> InAppDialogHostTracker.setChatDialogHostActive(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            InAppDialogHostTracker.setChatDialogHostActive(false)
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        // 顶部 insets 交给各页面自己的 TopAppBar 处理，避免嵌套 Scaffold 叠加两次状态栏高度
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (showBottomBar) {
                AppBottomBar(
                    currentRoute = currentRoute,
                    onNavigate = { dest ->
                        if (currentRoute != dest.route) {
                            navController.navigate(dest.route) {
                                popUpTo(TopDestination.CHAT.route) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        }
                    },
                )
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = TopDestination.CHAT.route,
            modifier = Modifier
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding),
            enterTransition = { fadeIn(tween(220)) + scaleIn(tween(220), initialScale = 0.985f) },
            exitTransition = { fadeOut(tween(150)) },
            popEnterTransition = { fadeIn(tween(220)) },
            popExitTransition = { fadeOut(tween(150)) },
        ) {
            composable(TopDestination.CHAT.route) {
                val chatViewModel: ChatViewModel = koinViewModel()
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
                val mcpViewModel: McpViewModel = koinViewModel()
                McpScreen(viewModel = mcpViewModel)
            }
            composable(TopDestination.MEMORY.route) {
                val memoryViewModel: MemoryViewModel = koinViewModel()
                MemoryScreen(viewModel = memoryViewModel)
            }
            composable(TopDestination.MODELS.route) {
                val modelsViewModel: ModelsViewModel = koinViewModel()
                ModelsScreen(viewModel = modelsViewModel)
            }
            composable(TopDestination.AUTOMATION.route) {
                val automationViewModel: AutomationViewModel = koinViewModel()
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

    runtimeState.pendingApproval?.let { req ->
        HighRiskApprovalDialog(
            request = req,
            onApprove = { coordinator.respondApproval(approved = true) },
            onDeny = { reason -> coordinator.respondApproval(approved = false, reason = reason) },
        )
    }

    runtimeState.pendingTakeover?.let { req ->
        HumanTakeoverDialog(
            request = req,
            isVirtualDisplayActive = runtimeState.displaySession.isVirtualDisplayActive,
            onBringToMainScreen = { coordinator.bringTargetAppToMainScreen() },
            onResume = { note -> coordinator.respondTakeover(resumed = true, userNote = note) },
            onCancel = { coordinator.respondTakeover(resumed = false) },
        )
    }
}
