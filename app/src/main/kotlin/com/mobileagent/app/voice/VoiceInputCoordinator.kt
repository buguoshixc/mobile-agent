package com.mobileagent.app.voice

import android.content.Context
import com.mobileagent.core.data.repository.VoiceSettingsRepository
import com.mobileagent.core.model.VoiceEngineType
import com.mobileagent.core.model.VoiceInputEngine
import com.mobileagent.core.model.VoiceState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onCompletion
import java.util.concurrent.atomic.AtomicLong

class VoiceInputCoordinator(
    context: Context,
    private val voiceSettingsRepository: VoiceSettingsRepository,
    private val systemEngine: AndroidSpeechRecognizerEngine,
    private val remoteEngine: RemoteAsrEngine,
) : VoiceInputEngine {

    private val appContext = context.applicationContext
    private val sessionGeneration = AtomicLong(0)

    @Volatile
    private var activeEngine: VoiceInputEngine? = null

    override fun startListening(): Flow<VoiceState> {
        if (!VoicePermissionBridge.hasRecordAudioPermission(appContext)) {
            return flowOf(
                VoiceState.Error(
                    "需要麦克风权限才能使用语音输入，请授权后重试或改用文字输入",
                    requiresPermission = true,
                ),
            )
        }

        val engine: VoiceInputEngine = when (voiceSettingsRepository.getSettings().engineType) {
            VoiceEngineType.SYSTEM_SPEECH_RECOGNIZER -> systemEngine
            VoiceEngineType.REMOTE_OPENAI_WHISPER,
            VoiceEngineType.REMOTE_GEMINI_AUDIO -> remoteEngine
        }
        val previousEngine = activeEngine
        val token = sessionGeneration.incrementAndGet()
        activeEngine = engine
        if (previousEngine != null && previousEngine !== engine) {
            runCatching { previousEngine.cancel() }
        }
        return engine.startListening().onCompletion {
            if (sessionGeneration.get() == token && activeEngine === engine) {
                activeEngine = null
            }
        }
    }

    override suspend fun stopListening() {
        activeEngine?.stopListening()
    }

    override fun cancel() {
        val engine = activeEngine
        activeEngine = null
        sessionGeneration.incrementAndGet()
        engine?.cancel()
    }

    fun hasPermission(): Boolean =
        VoicePermissionBridge.hasRecordAudioPermission(appContext)

    fun requestPermission(): Boolean =
        VoicePermissionBridge.launchPermissionRequest(appContext)

    fun openAppPermissionSettings(): Boolean =
        VoicePermissionBridge.openAppDetailsSettings(appContext)
}
