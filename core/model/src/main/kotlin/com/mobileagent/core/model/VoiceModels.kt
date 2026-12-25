package com.mobileagent.core.model

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Serializable
enum class VoiceEngineType {
    SYSTEM_SPEECH_RECOGNIZER,
    REMOTE_OPENAI_WHISPER,
    REMOTE_GEMINI_AUDIO;

    fun displayName(): String = when (this) {
        SYSTEM_SPEECH_RECOGNIZER -> "系统语音识别"
        REMOTE_OPENAI_WHISPER -> "OpenAI Whisper API"
        REMOTE_GEMINI_AUDIO -> "Gemini 音频转写"
    }

    fun defaultBaseUrl(): String = when (this) {
        SYSTEM_SPEECH_RECOGNIZER -> ""
        REMOTE_OPENAI_WHISPER -> "https://api.openai.com/v1"
        REMOTE_GEMINI_AUDIO -> "https://generativelanguage.googleapis.com/v1beta"
    }

    fun defaultModelId(): String = when (this) {
        SYSTEM_SPEECH_RECOGNIZER -> ""
        REMOTE_OPENAI_WHISPER -> "whisper-1"
        REMOTE_GEMINI_AUDIO -> "gemini-2.5-flash"
    }
}

@Serializable
data class VoiceSettings(
    val engineType: VoiceEngineType = VoiceEngineType.SYSTEM_SPEECH_RECOGNIZER,
    val languageTag: String = "zh-CN",
    val remoteBaseUrl: String = "https://api.openai.com/v1",
    val remoteModelId: String = "whisper-1",
    val remotePrompt: String = "",
    val reuseProfileId: String? = null,
)

sealed interface VoiceState {
    data object Idle : VoiceState
    data object Preparing : VoiceState
    data class Recording(val amplitude: Float = 0f) : VoiceState
    data class Partial(val text: String, val amplitude: Float = 0f) : VoiceState
    data object Transcribing : VoiceState
    data class Final(val text: String) : VoiceState
    data class Error(val message: String, val requiresPermission: Boolean = false) : VoiceState
}

interface VoiceInputEngine {
    fun startListening(): Flow<VoiceState>
    suspend fun stopListening()
    fun cancel()
}
