package com.mobileagent.app.overlay

import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.Choreographer
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.mobileagent.app.MainActivity
import com.mobileagent.app.R
import com.mobileagent.app.runtime.AgentRuntimeState
import com.mobileagent.app.service.AgentForegroundService
import com.mobileagent.app.voice.VoiceInputCoordinator
import com.mobileagent.app.voice.VoicePermissionBridge
import com.mobileagent.automation.OverlayAvoidanceController
import com.mobileagent.core.data.repository.McpConfigRepository
import com.mobileagent.core.data.repository.OverlayPreferencesRepository
import com.mobileagent.core.data.repository.SkillRepository
import com.mobileagent.core.model.McpServerConfig
import com.mobileagent.core.model.SkillDefinition
import com.mobileagent.core.model.VoiceState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.roundToInt

data class OverlayUiSnapshot(
    val overlayMode: OverlayMode = OverlayMode.HIDDEN,
    val voiceState: VoiceState = VoiceState.Idle,
    val quickInputText: String = "",
    val enabledMcpServers: List<McpServerConfig> = emptyList(),
    val selectedMcpServerIds: Set<String>? = null,
    val recentCommands: List<String> = emptyList(),
    val macroSkills: List<SkillDefinition> = emptyList(),
    val directVoiceActive: Boolean = false,
    val permissionNotice: String? = null,
    val showPermissionSettingsAction: Boolean = false,
    val ballEdge: SnapEdge = SnapEdge.RIGHT,
)

private data class OverlayCallbacks(
    val onSubmitCommand: (String, Set<String>?) -> Boolean,
    val onRunMacroSkill: (SkillDefinition, Set<String>?) -> Boolean,
    val onTogglePause: () -> Unit,
    val onEmergencyStop: () -> Unit,
    val onApprove: () -> Unit,
    val onDeny: () -> Unit,
    val onTakeoverResume: () -> Unit,
    val onTakeoverCancel: () -> Unit,
    val onBringToMainScreen: () -> Unit,
    val onRefreshVirtualPreview: () -> Unit,
    val onDisconnectPhoneMcp: () -> Unit,
    val onDismissError: () -> Unit,
)

/**
 * Owns the single application-overlay [ComposeView] used for the persistent floating ball, the
 * quick-input panel (text + hold-to-talk voice + MCP selection) and the running control pill.
 * Also implements [OverlayAvoidanceController] so screenshots and gestures never capture or hit
 * the overlay itself.
 */
class RuntimeOverlayManager(
    context: Context,
    private val mcpConfigRepository: McpConfigRepository,
    private val overlayPreferencesRepository: OverlayPreferencesRepository,
    private val voiceInputEngine: VoiceInputCoordinator,
    private val skillRepository: SkillRepository,
) : OverlayAvoidanceController {

    private val appContext = context.applicationContext
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val avoidanceGate = OverlayAvoidanceGate(
        onHide = { setOverlayHidden(true) },
        onRestore = { setOverlayHidden(false) },
    )

    // All view/WindowManager fields are only touched on the main thread.
    private var windowManager: WindowManager? = null
    private var overlayView: OverlayRootView? = null
    private var composeView: ComposeView? = null
    private var layoutChangeListener: View.OnLayoutChangeListener? = null
    private var configCallbacks: ComponentCallbacks? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var viewTreeOwner: OverlayViewTreeOwner? = null
    private var callbacks: OverlayCallbacks? = null

    private var ballAnchorInitialized = false
    private val _ballAnchor = MutableStateFlow(BallAnchor(SnapEdge.RIGHT, 0, 0))

    private var runningX = 0
    private var runningY: Int? = null

    private val _overlayMode = MutableStateFlow(OverlayMode.HIDDEN)
    val overlayMode: StateFlow<OverlayMode> = _overlayMode.asStateFlow()

    private val _voiceState = MutableStateFlow<VoiceState>(VoiceState.Idle)
    val voiceState: StateFlow<VoiceState> = _voiceState.asStateFlow()

    private val _quickInputText = MutableStateFlow("")
    val quickInputText: StateFlow<String> = _quickInputText.asStateFlow()

    private val _directVoiceActive = MutableStateFlow(false)
    val directVoiceActive: StateFlow<Boolean> = _directVoiceActive.asStateFlow()

    private val _permissionNotice = MutableStateFlow<String?>(null)
    val permissionNotice: StateFlow<String?> = _permissionNotice.asStateFlow()

    private val _showPermissionSettingsAction = MutableStateFlow(false)

    val enabledMcpServers: StateFlow<List<McpServerConfig>> = mcpConfigRepository.observeServers()
        .map { servers -> servers.filter { it.enabled } }
        .stateIn(mainScope, SharingStarted.Eagerly, emptyList())

    val selectedMcpServerIds: StateFlow<Set<String>?> =
        overlayPreferencesRepository.selectedMcpServerIds

    val recentCommands: StateFlow<List<String>> = overlayPreferencesRepository.recentCommands

    val macroSkills: StateFlow<List<SkillDefinition>> = skillRepository.observeAll()
        .map { skills -> skills.filter { it.enabled && it.hasMacro }.take(8) }
        .stateIn(mainScope, SharingStarted.Eagerly, emptyList())

    val uiSnapshot: StateFlow<OverlayUiSnapshot> = combine(
        combine(
            _overlayMode,
            _voiceState,
            _quickInputText,
            enabledMcpServers,
            selectedMcpServerIds,
        ) { mode, voice, text, servers, selected ->
            OverlayUiSnapshot(
                overlayMode = mode,
                voiceState = voice,
                quickInputText = text,
                enabledMcpServers = servers,
                selectedMcpServerIds = selected,
            )
        },
        combine(recentCommands, macroSkills) { recent, macros -> recent to macros },
        _directVoiceActive,
        combine(_permissionNotice, _showPermissionSettingsAction) { notice, showSettings ->
            notice to showSettings
        },
        _ballAnchor,
    ) { snapshot, (recent, macros), direct, (notice, showSettings), anchor ->
        snapshot.copy(
            recentCommands = recent,
            macroSkills = macros,
            directVoiceActive = direct,
            permissionNotice = notice,
            showPermissionSettingsAction = showSettings,
            ballEdge = anchor.edge,
        )
    }.stateIn(mainScope, SharingStarted.Eagerly, OverlayUiSnapshot(overlayMode = _overlayMode.value))

    private enum class VoiceSource {
        DIRECT_BALL,
        QUICK_INPUT,
    }

    private var voiceJob: Job? = null
    private var voiceGeneration = 0L
    private var voiceListeningActive = false

    init {
        mainScope.launch {
            VoicePermissionBridge.results.collect { granted ->
                if (granted) {
                    _showPermissionSettingsAction.value = false
                    AgentForegroundService.refreshForegroundServiceTypeIfRunning(appContext)
                    if (_overlayMode.value == OverlayMode.QUICK_INPUT) {
                        val current = _voiceState.value
                        if (current is VoiceState.Error && current.requiresPermission) {
                            _voiceState.value = VoiceState.Idle
                        }
                        _permissionNotice.value = "麦克风权限已授予，按住麦克风按钮即可开始语音输入"
                    }
                } else {
                    _showPermissionSettingsAction.value = true
                    if (_overlayMode.value == OverlayMode.QUICK_INPUT) {
                        _voiceState.value = VoiceState.Error(
                            "未授予麦克风权限。若已被系统永久拒绝，请点击「应用设置」手动开启。",
                            requiresPermission = true,
                        )
                    }
                }
            }
        }
    }

    fun show(
        stateFlow: StateFlow<AgentRuntimeState>,
        previewBytesFlow: StateFlow<ByteArray?> = MutableStateFlow(null),
        onSubmitCommand: (String, Set<String>?) -> Boolean,
        onRunMacroSkill: (SkillDefinition, Set<String>?) -> Boolean = { _, _ -> false },
        onTogglePause: () -> Unit,
        onEmergencyStop: () -> Unit,
        onApprove: () -> Unit,
        onDeny: () -> Unit,
        onTakeoverResume: () -> Unit,
        onTakeoverCancel: () -> Unit,
        onBringToMainScreen: () -> Unit = {},
        onRefreshVirtualPreview: () -> Unit = {},
        onDisconnectPhoneMcp: () -> Unit = {},
        onDismissError: () -> Unit = {},
        mode: OverlayMode,
    ) {
        mainScope.launch {
            callbacks = OverlayCallbacks(
                onSubmitCommand = onSubmitCommand,
                onRunMacroSkill = onRunMacroSkill,
                onTogglePause = onTogglePause,
                onEmergencyStop = onEmergencyStop,
                onApprove = onApprove,
                onDeny = onDeny,
                onTakeoverResume = onTakeoverResume,
                onTakeoverCancel = onTakeoverCancel,
                onBringToMainScreen = onBringToMainScreen,
                onRefreshVirtualPreview = onRefreshVirtualPreview,
                onDisconnectPhoneMcp = onDisconnectPhoneMcp,
                onDismissError = onDismissError,
            )
            if (!Settings.canDrawOverlays(appContext)) {
                updateOverlayModeInternal(OverlayMode.HIDDEN)
                return@launch
            }
            if (mode == OverlayMode.HIDDEN) {
                updateOverlayModeInternal(OverlayMode.HIDDEN)
                return@launch
            }
            if (overlayView == null) {
                attachOverlayInternal(stateFlow, previewBytesFlow, mode)
            } else {
                updateOverlayModeInternal(mode)
            }
        }
    }

    fun setMode(mode: OverlayMode) {
        mainScope.launch {
            updateOverlayModeInternal(mode)
        }
    }

    fun hide() {
        mainScope.launch {
            updateOverlayModeInternal(OverlayMode.HIDDEN)
        }
    }

    override suspend fun <T> withHiddenForAction(block: suspend () -> T): T =
        avoidanceGate.withHidden(block)

    private fun attachOverlayInternal(
        stateFlow: StateFlow<AgentRuntimeState>,
        previewBytesFlow: StateFlow<ByteArray?>,
        mode: OverlayMode,
    ) {
        if (!Settings.canDrawOverlays(appContext)) return
        val wm = appContext.getSystemService(WindowManager::class.java) ?: return

        val owner = OverlayViewTreeOwner()
        val themedContext = ContextThemeWrapper(appContext, R.style.Theme_MobileAgent)
        val content = ComposeView(themedContext).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setViewTreeLifecycleOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent {
                RuntimeOverlayContent(
                    uiSnapshot = uiSnapshot,
                    stateFlow = stateFlow,
                    previewBytesFlow = previewBytesFlow,
                    onBallTap = { handleBallTap() },
                    onBallLongPressStart = { handleBallLongPressStart() },
                    onBallLongPressEnd = { handleBallLongPressEnd() },
                    onBallDrag = { dx, dy -> moveBallBy(dx, dy) },
                    onBallDragEnd = { snapBallToEdge() },
                    onQuickInputTextChange = { text -> _quickInputText.value = text },
                    onCollapseQuickInput = { handleCollapseQuickInput() },
                    onOpenApp = { openMainActivity() },
                    onStartVoiceInput = { startVoiceInput(VoiceSource.QUICK_INPUT) },
                    onStopVoiceInput = { stopVoiceInput() },
                    onCancelVoiceInput = { cancelVoiceInput() },
                    onRequestVoicePermission = { requestVoicePermissionFromOverlay() },
                    onOpenVoicePermissionSettings = { openVoicePermissionSettingsFromOverlay() },
                    onDismissVoiceError = { dismissVoiceError() },
                    onDismissRuntimeError = { callbacks?.onDismissError?.invoke() },
                    onToggleMcpServer = { serverId -> toggleMcpServerSelection(serverId) },
                    onSelectAllMcpServers = {
                        overlayPreferencesRepository.setSelectedMcpServerIds(null)
                    },
                    onRecentCommandSelected = { command -> _quickInputText.value = command },
                    onRunMacroSkill = { skill -> runMacroFromQuickInput(skill) },
                    onSubmitCommand = { text -> submitQuickInput(text) },
                    onTogglePause = { callbacks?.onTogglePause?.invoke() },
                    onEmergencyStop = { callbacks?.onEmergencyStop?.invoke() },
                    onApprove = { callbacks?.onApprove?.invoke() },
                    onDeny = { callbacks?.onDeny?.invoke() },
                    onTakeoverResume = { callbacks?.onTakeoverResume?.invoke() },
                    onTakeoverCancel = { callbacks?.onTakeoverCancel?.invoke() },
                    onBringToMainScreen = { callbacks?.onBringToMainScreen?.invoke() },
                    onRefreshVirtualPreview = { callbacks?.onRefreshVirtualPreview?.invoke() },
                    onDisconnectPhoneMcp = { callbacks?.onDisconnectPhoneMcp?.invoke() },
                )
            }
        }
        val view = OverlayRootView(themedContext).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            onOutsideTouch = { handleOutsideTouch() }
            onBackPressed = { handleCollapseQuickInput() }
            addView(
                content,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        )

        overlayView = view
        composeView = content
        windowManager = wm
        layoutParams = params
        viewTreeOwner = owner
        _overlayMode.value = mode
        configureLayoutParamsForMode(params, mode)
        val hidden = avoidanceGate.isHidden
        view.alpha = if (hidden) 0f else 1f
        view.visibility = if (hidden) View.GONE else View.VISIBLE
        try {
            wm.addView(view, params)
            owner.markResumed()
        } catch (_: Throwable) {
            runCatching { content.disposeComposition() }
            clearViewTreeOwners(content)
            clearViewTreeOwners(view)
            view.onOutsideTouch = null
            view.onBackPressed = null
            view.removeAllViews()
            overlayView = null
            composeView = null
            windowManager = null
            layoutParams = null
            viewTreeOwner = null
            _overlayMode.value = OverlayMode.HIDDEN
            owner.destroy()
            return
        }
        val listener = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            val oldWidth = or - ol
            val oldHeight = ob - ot
            val newWidth = r - l
            val newHeight = b - t
            if (newWidth != oldWidth || newHeight != oldHeight) {
                onFloatingBallLayoutSizeChanged(newWidth, newHeight)
            }
        }
        layoutChangeListener = listener
        view.addOnLayoutChangeListener(listener)

        val callbacksListener = object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) {
                mainScope.launch {
                    reclampForDisplayBoundsChange()
                }
            }

            override fun onLowMemory() = Unit
        }
        configCallbacks = callbacksListener
        appContext.registerComponentCallbacks(callbacksListener)
    }

    private fun detachOverlayInternal() {
        val view = overlayView
        val content = composeView
        val listener = layoutChangeListener
        val cfgCb = configCallbacks
        val wm = windowManager
        val owner = viewTreeOwner
        overlayView = null
        composeView = null
        layoutChangeListener = null
        configCallbacks = null
        windowManager = null
        layoutParams = null
        viewTreeOwner = null
        callbacks = null
        if (cfgCb != null) {
            runCatching { appContext.unregisterComponentCallbacks(cfgCb) }
        }
        if (view != null) {
            hideSoftInputFromOverlay(view)
            listener?.let { view.removeOnLayoutChangeListener(it) }
            view.onOutsideTouch = null
            view.onBackPressed = null
        }
        if (content != null) {
            runCatching { content.disposeComposition() }
        }
        if (view != null && wm != null) {
            try {
                wm.removeViewImmediate(view)
            } catch (_: Throwable) {
                try {
                    wm.removeView(view)
                } catch (_: Throwable) {
                    // Window was already removed by the system.
                }
            }
        }
        if (content != null) {
            clearViewTreeOwners(content)
        }
        if (view != null) {
            clearViewTreeOwners(view)
        }
        view?.removeAllViews()
        owner?.destroy()
    }

    private fun clearViewTreeOwners(view: View) {
        view.setViewTreeLifecycleOwner(null)
        view.setViewTreeViewModelStoreOwner(null)
        view.setViewTreeSavedStateRegistryOwner(null)
    }

    private fun hideSoftInputFromOverlay(view: View) {
        runCatching {
            view.clearFocus()
            val imm = appContext.getSystemService(InputMethodManager::class.java)
            val token = view.windowToken
            if (imm != null && token != null) {
                imm.hideSoftInputFromWindow(token, 0)
            }
        }
    }

    private fun updateOverlayModeInternal(mode: OverlayMode) {
        val previousMode = _overlayMode.value
        _overlayMode.value = mode
        if (mode == OverlayMode.HIDDEN) {
            cancelVoiceInternal()
            _quickInputText.value = ""
            _permissionNotice.value = null
            detachOverlayInternal()
            return
        }
        val view = overlayView ?: return
        val params = layoutParams ?: return
        val wm = windowManager ?: return
        if (OverlayWindowFocusPolicy.shouldDismissImeOnTransition(previousMode, mode)) {
            hideSoftInputFromOverlay(view)
        }
        configureLayoutParamsForMode(params, mode)
        val hidden = avoidanceGate.isHidden
        view.alpha = if (hidden) 0f else 1f
        view.visibility = if (hidden) View.GONE else View.VISIBLE
        try {
            wm.updateViewLayout(view, params)
        } catch (_: Throwable) {
            // Ignore layout updates racing with window removal.
        }
    }

    private fun configureLayoutParamsForMode(
        params: WindowManager.LayoutParams,
        mode: OverlayMode,
    ) {
        val hidden = avoidanceGate.isHidden
        val fitIme = OverlayWindowFocusPolicy.shouldFitImeInsets(mode, hidden)
        var flags = if (fitIme) 0 else WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (!OverlayWindowFocusPolicy.isFocusable(mode, hidden)) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        if (!OverlayWindowFocusPolicy.isTouchable(mode, hidden)) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        if (OverlayWindowFocusPolicy.isNotTouchModal(mode, hidden)) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        }
        if (OverlayWindowFocusPolicy.watchesOutsideTouch(mode, hidden)) {
            flags = flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        }
        params.fitInsetsTypes = if (fitIme) {
            WindowInsets.Type.statusBars() or
                WindowInsets.Type.navigationBars() or
                WindowInsets.Type.ime()
        } else {
            WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars()
        }
        params.isFitInsetsIgnoringVisibility = false
        when (mode) {
            OverlayMode.HIDDEN -> Unit

            OverlayMode.FLOATING_BALL -> {
                params.width = WindowManager.LayoutParams.WRAP_CONTENT
                params.height = WindowManager.LayoutParams.WRAP_CONTENT
                params.flags = flags
                params.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_UNSPECIFIED
                params.gravity = Gravity.TOP or Gravity.START
                val anchor = ensureBallAnchor()
                params.x = anchor.x
                params.y = anchor.y
            }

            OverlayMode.QUICK_INPUT -> {
                params.width = WindowManager.LayoutParams.MATCH_PARENT
                params.height = WindowManager.LayoutParams.WRAP_CONTENT
                params.flags = flags
                @Suppress("DEPRECATION")
                params.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                params.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                params.x = 0
                params.y = 0
            }

            OverlayMode.RUNNING -> {
                params.width = WindowManager.LayoutParams.WRAP_CONTENT
                params.height = WindowManager.LayoutParams.WRAP_CONTENT
                params.flags = flags
                params.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_UNSPECIFIED
                params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                if (runningY == null) {
                    runningY = dpToPx(RUNNING_DEFAULT_TOP_DP)
                }
                params.x = runningX
                params.y = runningY ?: 0
            }
        }
    }

    private fun currentScreenBounds(): Pair<Int, Int> {
        val wm = windowManager ?: appContext.getSystemService(WindowManager::class.java)
        val bounds = runCatching { wm?.currentWindowMetrics?.bounds }.getOrNull()
        if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
            return bounds.width() to bounds.height()
        }
        val metrics = appContext.resources.displayMetrics
        return metrics.widthPixels to metrics.heightPixels
    }

    private fun reclampForDisplayBoundsChange() {
        val view = overlayView ?: return
        val params = layoutParams ?: return
        val wm = windowManager ?: return
        val (screenWidth, screenHeight) = currentScreenBounds()
        when (_overlayMode.value) {
            OverlayMode.FLOATING_BALL -> {
                val viewWidth = view.width.takeIf { it > 0 } ?: dpToPx(BALL_SIZE_DP)
                val viewHeight = view.height.takeIf { it > 0 } ?: dpToPx(BALL_SIZE_DP)
                val edgeMargin = dpToPx(BALL_EDGE_MARGIN_DP)
                val topMargin = dpToPx(BALL_TOP_MARGIN_DP)
                val bottomMargin = dpToPx(BALL_BOTTOM_MARGIN_DP)
                val anchor = _ballAnchor.value
                val x = when (anchor.edge) {
                    SnapEdge.LEFT -> edgeMargin.coerceAtLeast(0)
                    SnapEdge.RIGHT -> (screenWidth - viewWidth - edgeMargin).coerceAtLeast(0)
                }
                val maxY = (screenHeight - viewHeight - bottomMargin).coerceAtLeast(topMargin)
                val y = anchor.y.coerceIn(topMargin, maxY)
                val updated = anchor.copy(x = x, y = y)
                _ballAnchor.value = updated
                params.x = x
                params.y = y
                runCatching { wm.updateViewLayout(view, params) }
            }

            OverlayMode.RUNNING -> {
                val viewWidth = view.width.takeIf { it > 0 } ?: dpToPx(RUNNING_MIN_WIDTH_DP)
                val viewHeight = view.height.takeIf { it > 0 } ?: dpToPx(BALL_SIZE_DP)
                val currentY = runningY ?: params.y
                val (clampedX, clampedY) = OverlayEdgeSnapper.clampRunningPosition(
                    x = runningX,
                    y = currentY,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight,
                    viewWidth = viewWidth,
                    viewHeight = viewHeight,
                    topMargin = dpToPx(BALL_TOP_MARGIN_DP),
                    bottomMargin = dpToPx(BALL_BOTTOM_MARGIN_DP),
                )
                runningX = clampedX
                runningY = clampedY
                params.x = clampedX
                params.y = clampedY
                runCatching { wm.updateViewLayout(view, params) }
            }

            else -> Unit
        }
    }

    private fun ensureBallAnchor(): BallAnchor {
        val (screenWidth, screenHeight) = currentScreenBounds()
        val edgeMargin = dpToPx(BALL_EDGE_MARGIN_DP)
        val topMargin = dpToPx(BALL_TOP_MARGIN_DP)
        val bottomMargin = dpToPx(BALL_BOTTOM_MARGIN_DP)
        val ballSize = dpToPx(BALL_SIZE_DP)
        val maxY = (screenHeight - ballSize - bottomMargin).coerceAtLeast(topMargin)
        val base = if (ballAnchorInitialized) {
            _ballAnchor.value
        } else {
            ballAnchorInitialized = true
            BallAnchor(
                edge = SnapEdge.RIGHT,
                x = (screenWidth - ballSize - edgeMargin).coerceAtLeast(0),
                y = (screenHeight * 0.55f).roundToInt().coerceIn(topMargin, maxY),
            )
        }
        val x = when (base.edge) {
            SnapEdge.LEFT -> edgeMargin.coerceAtLeast(0)
            SnapEdge.RIGHT -> (screenWidth - ballSize - edgeMargin).coerceAtLeast(0)
        }
        val anchor = BallAnchor(
            edge = base.edge,
            x = x,
            y = base.y.coerceIn(topMargin, maxY),
        )
        _ballAnchor.value = anchor
        return anchor
    }

    private fun onFloatingBallLayoutSizeChanged(width: Int, height: Int) {
        if (_overlayMode.value != OverlayMode.FLOATING_BALL) return
        if (width <= 0 || height <= 0) return
        val view = overlayView ?: return
        val params = layoutParams ?: return
        val wm = windowManager ?: return
        val (screenWidth, screenHeight) = currentScreenBounds()
        val edgeMargin = dpToPx(BALL_EDGE_MARGIN_DP)
        val topMargin = dpToPx(BALL_TOP_MARGIN_DP)
        val bottomMargin = dpToPx(BALL_BOTTOM_MARGIN_DP)
        val anchor = _ballAnchor.value
        val x = when (anchor.edge) {
            SnapEdge.LEFT -> edgeMargin.coerceAtLeast(0)
            SnapEdge.RIGHT -> (screenWidth - width - edgeMargin).coerceAtLeast(0)
        }
        val maxY = (screenHeight - height - bottomMargin).coerceAtLeast(topMargin)
        val y = anchor.y.coerceIn(topMargin, maxY)
        if (params.x != x || params.y != y) {
            params.x = x
            params.y = y
            try {
                wm.updateViewLayout(view, params)
            } catch (_: Throwable) {
                // Ignore layout updates racing with window removal.
            }
        }
        val updated = anchor.copy(x = x, y = y)
        if (_ballAnchor.value != updated) {
            _ballAnchor.value = updated
        }
    }

    private fun moveBallBy(dx: Float, dy: Float) {
        when (_overlayMode.value) {
            OverlayMode.RUNNING -> moveRunningOverlayBy(dx, dy)
            OverlayMode.FLOATING_BALL -> moveFloatingBallBy(dx, dy)
            else -> Unit
        }
    }

    private fun moveFloatingBallBy(dx: Float, dy: Float) {
        val view = overlayView ?: return
        val params = layoutParams ?: return
        val wm = windowManager ?: return
        val (screenWidth, screenHeight) = currentScreenBounds()
        val viewWidth = view.width.takeIf { it > 0 } ?: dpToPx(BALL_SIZE_DP)
        val viewHeight = view.height.takeIf { it > 0 } ?: dpToPx(BALL_SIZE_DP)
        val (newX, newY) = OverlayEdgeSnapper.clampPosition(
            x = params.x + dx.roundToInt(),
            y = params.y + dy.roundToInt(),
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            viewWidth = viewWidth,
            viewHeight = viewHeight,
            topMargin = dpToPx(BALL_TOP_MARGIN_DP),
            bottomMargin = dpToPx(BALL_BOTTOM_MARGIN_DP),
        )
        params.x = newX
        params.y = newY
        try {
            wm.updateViewLayout(view, params)
        } catch (_: Throwable) {
            // Ignore layout updates racing with window removal.
        }
    }

    private fun snapBallToEdge() {
        if (_overlayMode.value != OverlayMode.FLOATING_BALL) return
        val view = overlayView ?: return
        val params = layoutParams ?: return
        val wm = windowManager ?: return
        val (screenWidth, screenHeight) = currentScreenBounds()
        val viewWidth = view.width.takeIf { it > 0 } ?: dpToPx(BALL_SIZE_DP)
        val viewHeight = view.height.takeIf { it > 0 } ?: dpToPx(BALL_SIZE_DP)
        val anchor = OverlayEdgeSnapper.snapToNearestEdge(
            currentX = params.x,
            currentY = params.y,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            viewWidth = viewWidth,
            viewHeight = viewHeight,
            edgeMarginPx = dpToPx(BALL_EDGE_MARGIN_DP),
            topMargin = dpToPx(BALL_TOP_MARGIN_DP),
            bottomMargin = dpToPx(BALL_BOTTOM_MARGIN_DP),
        )
        _ballAnchor.value = anchor
        params.x = anchor.x
        params.y = anchor.y
        try {
            wm.updateViewLayout(view, params)
        } catch (_: Throwable) {
            // Ignore layout updates racing with window removal.
        }
    }

    private fun moveRunningOverlayBy(dx: Float, dy: Float) {
        if (_overlayMode.value != OverlayMode.RUNNING) return
        val view = overlayView ?: return
        val params = layoutParams ?: return
        val wm = windowManager ?: return
        val (screenWidth, screenHeight) = currentScreenBounds()
        val viewWidth = view.width.takeIf { it > 0 } ?: dpToPx(RUNNING_MIN_WIDTH_DP)
        val viewHeight = view.height.takeIf { it > 0 } ?: dpToPx(BALL_SIZE_DP)
        val currentY = runningY ?: params.y
        val (clampedX, clampedY) = OverlayEdgeSnapper.clampRunningPosition(
            x = params.x + dx.roundToInt(),
            y = currentY + dy.roundToInt(),
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            viewWidth = viewWidth,
            viewHeight = viewHeight,
            topMargin = dpToPx(BALL_TOP_MARGIN_DP),
            bottomMargin = dpToPx(BALL_BOTTOM_MARGIN_DP),
        )
        runningX = clampedX
        runningY = clampedY
        params.x = clampedX
        params.y = clampedY
        try {
            wm.updateViewLayout(view, params)
        } catch (_: Throwable) {
            // Ignore layout updates racing with window removal.
        }
    }

    private fun handleBallTap() {
        if (_overlayMode.value != OverlayMode.FLOATING_BALL) return
        _permissionNotice.value = null
        updateOverlayModeInternal(OverlayModeReducer.onBallTap())
    }

    private fun handleBallLongPressStart() {
        if (_overlayMode.value != OverlayMode.FLOATING_BALL) return
        startVoiceInput(VoiceSource.DIRECT_BALL)
    }

    private fun handleBallLongPressEnd() {
        _directVoiceActive.value = false
        stopVoiceInput()
    }

    private fun handleCollapseQuickInput() {
        if (_overlayMode.value != OverlayMode.QUICK_INPUT) return
        cancelVoiceInternal()
        _permissionNotice.value = null
        val target = OverlayModeReducer.onCollapseQuickInput(
            overlayPreferencesRepository.floatingBallEnabled.value,
        )
        updateOverlayModeInternal(target)
    }

    private fun handleOutsideTouch() {
        if (_overlayMode.value == OverlayMode.QUICK_INPUT) {
            handleCollapseQuickInput()
        }
    }

    private fun openMainActivity() {
        val intent = Intent(appContext, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP,
            )
        }
        runCatching { appContext.startActivity(intent) }
    }

    private fun toggleMcpServerSelection(serverId: String) {
        val allIds = enabledMcpServers.value.map { it.id }.toSet()
        val selected = overlayPreferencesRepository.selectedMcpServerIds.value
        val current = if (selected == null) allIds else selected.intersect(allIds)
        val updated = if (serverId in current) current - serverId else current + serverId
        overlayPreferencesRepository.setSelectedMcpServerIds(if (updated == allIds) null else updated)
    }

    private fun effectiveSelectedMcpServerIds(): Set<String>? {
        val allIds = enabledMcpServers.value.map { it.id }.toSet()
        val selected = overlayPreferencesRepository.selectedMcpServerIds.value ?: return null
        val normalized = selected.intersect(allIds)
        return if (normalized == allIds) null else normalized
    }

    private fun requestVoicePermissionFromOverlay() {
        val launched = voiceInputEngine.requestPermission()
        if (!launched) {
            _showPermissionSettingsAction.value = true
            _voiceState.value = VoiceState.Error(
                "当前系统限制后台弹出授权窗，请打开主界面或点击「应用设置」手动开启麦克风权限。",
                requiresPermission = true,
            )
        }
    }

    private fun openVoicePermissionSettingsFromOverlay() {
        val opened = voiceInputEngine.openAppPermissionSettings()
        if (!opened) {
            openMainActivity()
        }
    }

    private fun runMacroFromQuickInput(skill: SkillDefinition) {
        if (_overlayMode.value != OverlayMode.QUICK_INPUT) return
        val selected = effectiveSelectedMcpServerIds()
        val accepted = callbacks?.onRunMacroSkill?.invoke(skill, selected) == true
        if (!accepted) return
        cancelVoiceInternal()
        _permissionNotice.value = null
        _quickInputText.value = ""
        if (_overlayMode.value == OverlayMode.QUICK_INPUT) {
            updateOverlayModeInternal(OverlayMode.RUNNING)
        }
    }

    private fun submitQuickInput(rawText: String) {
        if (_overlayMode.value != OverlayMode.QUICK_INPUT) return
        val text = rawText.trim()
        if (text.isEmpty()) return
        val selected = effectiveSelectedMcpServerIds()
        val accepted = callbacks?.onSubmitCommand?.invoke(text, selected) == true
        if (!accepted) return
        cancelVoiceInternal()
        _permissionNotice.value = null
        _quickInputText.value = ""
        if (_overlayMode.value == OverlayMode.QUICK_INPUT) {
            updateOverlayModeInternal(OverlayMode.RUNNING)
        }
    }

    private fun startVoiceInput(source: VoiceSource) {
        val generation = ++voiceGeneration
        voiceJob?.cancel()
        voiceJob = null
        voiceInputEngine.cancel()
        voiceListeningActive = true
        _permissionNotice.value = null
        _voiceState.value = VoiceState.Preparing
        _directVoiceActive.value = source == VoiceSource.DIRECT_BALL
        voiceJob = mainScope.launch {
            var terminal = false
            try {
                voiceInputEngine.startListening().collect { state ->
                    if (voiceGeneration != generation) return@collect
                    _voiceState.value = state
                    when (state) {
                        is VoiceState.Final -> {
                            terminal = true
                            voiceListeningActive = false
                            _directVoiceActive.value = false
                            handleVoiceFinalText(state.text)
                        }

                        is VoiceState.Error -> {
                            terminal = true
                            voiceListeningActive = false
                            _directVoiceActive.value = false
                            if (_overlayMode.value == OverlayMode.FLOATING_BALL) {
                                updateOverlayModeInternal(OverlayMode.QUICK_INPUT)
                            }
                        }

                        else -> Unit
                    }
                }
            } finally {
                if (voiceGeneration == generation) {
                    voiceListeningActive = false
                    if (!terminal && _voiceState.value.isActiveCapture()) {
                        _voiceState.value = VoiceState.Idle
                    }
                    voiceJob = null
                }
            }
        }
    }

    private fun stopVoiceInput() {
        if (!voiceListeningActive) return
        mainScope.launch {
            runCatching { voiceInputEngine.stopListening() }
        }
    }

    private fun cancelVoiceInput() {
        cancelVoiceInternal()
    }

    private fun cancelVoiceInternal() {
        voiceGeneration++
        voiceJob?.cancel()
        voiceJob = null
        voiceListeningActive = false
        _directVoiceActive.value = false
        voiceInputEngine.cancel()
        if (_voiceState.value != VoiceState.Idle) {
            _voiceState.value = VoiceState.Idle
        }
    }

    private fun handleVoiceFinalText(rawText: String) {
        val text = rawText.trim()
        if (text.isNotEmpty()) {
            val existing = _quickInputText.value
            _quickInputText.value = if (existing.isBlank()) {
                text
            } else {
                existing.trimEnd() + " " + text
            }
        }
        if (_overlayMode.value == OverlayMode.FLOATING_BALL) {
            updateOverlayModeInternal(OverlayMode.QUICK_INPUT)
        }
    }

    private fun dismissVoiceError() {
        if (_voiceState.value is VoiceState.Error) {
            _voiceState.value = VoiceState.Idle
        }
    }

    private suspend fun setOverlayHidden(hidden: Boolean): Boolean =
        withContext(Dispatchers.Main.immediate) {
            val view = overlayView ?: return@withContext false
            val params = layoutParams ?: return@withContext false
            val wm = windowManager ?: return@withContext false
            if (hidden) {
                view.alpha = 0f
                view.visibility = View.GONE
                params.flags = params.flags or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                try {
                    wm.updateViewLayout(view, params)
                } catch (_: Throwable) {
                    // Window may be mid-detach; nothing else to hide.
                }
                // Wait for 2 Choreographer VSYNC commits plus a short compositor settle so
                // SurfaceFlinger finishes removing the overlay before screenshot or click fires.
                awaitChoreographerFrames(OVERLAY_HIDE_VSYNC_FRAMES)
                delay(OVERLAY_HIDE_SETTLE_DELAY_MS)
                true
            } else {
                val mode = _overlayMode.value
                if (mode == OverlayMode.HIDDEN) return@withContext false
                configureLayoutParamsForMode(params, mode)
                view.alpha = 1f
                view.visibility = View.VISIBLE
                try {
                    wm.updateViewLayout(view, params)
                } catch (_: Throwable) {
                    // Window may have been detached while the action was running.
                }
                true
            }
        }

    private suspend fun awaitChoreographerFrames(frameCount: Int) {
        repeat(frameCount.coerceAtLeast(0)) {
            withTimeoutOrNull(OVERLAY_VSYNC_TIMEOUT_MS) {
                suspendCancellableCoroutine<Unit> { continuation ->
                    val choreographer = runCatching { Choreographer.getInstance() }.getOrNull()
                    if (choreographer == null) {
                        if (continuation.isActive) continuation.resume(Unit)
                        return@suspendCancellableCoroutine
                    }
                    val callback = Choreographer.FrameCallback {
                        if (continuation.isActive) continuation.resume(Unit)
                    }
                    continuation.invokeOnCancellation {
                        runCatching { choreographer.removeFrameCallback(callback) }
                    }
                    choreographer.postFrameCallback(callback)
                }
            }
        }
    }

    private fun dpToPx(dp: Float): Int =
        (dp * appContext.resources.displayMetrics.density).roundToInt()

    private fun VoiceState.isActiveCapture(): Boolean =
        this is VoiceState.Preparing ||
            this is VoiceState.Recording ||
            this is VoiceState.Partial ||
            this is VoiceState.Transcribing

    private class OverlayRootView(context: Context) : FrameLayout(context) {
        var onOutsideTouch: (() -> Unit)? = null
        var onBackPressed: (() -> Unit)? = null

        init {
            clipChildren = false
            clipToPadding = false
        }

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            if (ev.action == MotionEvent.ACTION_OUTSIDE) {
                onOutsideTouch?.invoke()
                return true
            }
            return super.dispatchTouchEvent(ev)
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                    onBackPressed?.invoke()
                }
                return true
            }
            return super.dispatchKeyEvent(event)
        }
    }

    private companion object {
        const val OVERLAY_HIDE_VSYNC_FRAMES = 2
        const val OVERLAY_VSYNC_TIMEOUT_MS = 60L
        const val OVERLAY_HIDE_SETTLE_DELAY_MS = 40L
        const val BALL_SIZE_DP = 56f
        const val RUNNING_MIN_WIDTH_DP = 220f
        const val BALL_EDGE_MARGIN_DP = 4f
        const val BALL_TOP_MARGIN_DP = 36f
        const val BALL_BOTTOM_MARGIN_DP = 72f
        const val RUNNING_DEFAULT_TOP_DP = 72f
    }
}

internal class OverlayViewTreeOwner :
    LifecycleOwner,
    ViewModelStoreOwner,
    SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateRegistryController = SavedStateRegistryController.create(this)
    private val destroyed = AtomicBoolean(false)

    override val lifecycle: Lifecycle
        get() = lifecycleRegistry

    override val viewModelStore: ViewModelStore = ViewModelStore()

    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateRegistryController.savedStateRegistry

    init {
        savedStateRegistryController.performAttach()
        savedStateRegistryController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
    }

    fun markResumed() {
        if (destroyed.get()) return
        if (lifecycleRegistry.currentState == Lifecycle.State.CREATED) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
    }

    fun destroy() {
        if (!destroyed.compareAndSet(false, true)) return
        runCatching {
            when (lifecycleRegistry.currentState) {
                Lifecycle.State.RESUMED -> {
                    lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
                    lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
                    lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
                }

                Lifecycle.State.STARTED -> {
                    lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
                    lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
                }

                Lifecycle.State.CREATED -> {
                    lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
                }

                else -> Unit
            }
        }
        viewModelStore.clear()
    }
}
