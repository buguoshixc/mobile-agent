package com.mobileagent.app.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import com.mobileagent.core.data.repository.ModelProfileRepository
import com.mobileagent.core.data.repository.VoiceSettingsRepository
import com.mobileagent.core.llm.RemoteAsrClient
import com.mobileagent.core.llm.RemoteAsrRequest
import com.mobileagent.core.llm.WavAudioEncoder
import com.mobileagent.core.model.TraceSanitizer
import com.mobileagent.core.model.VoiceEngineType
import com.mobileagent.core.model.VoiceInputEngine
import com.mobileagent.core.model.VoiceSettings
import com.mobileagent.core.model.VoiceState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class RemoteAsrEngine(
    context: Context,
    private val remoteAsrClient: RemoteAsrClient,
    private val voiceSettingsRepository: VoiceSettingsRepository,
    private val modelProfileRepository: ModelProfileRepository,
) : VoiceInputEngine {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private val activeSession = AtomicReference<RecordingSession?>(null)

    @SuppressLint("MissingPermission")
    override fun startListening(): Flow<VoiceState> = channelFlow {
        val session = RecordingSession(
            audioManager = appContext.getSystemService(AudioManager::class.java),
            mainHandler = mainHandler,
        )
        // Atomically stop any prior overlapping recording session so two AudioRecords never fight.
        activeSession.getAndSet(session)?.cancelAndUnblock()
        try {
            send(VoiceState.Preparing)
            val settings = voiceSettingsRepository.getSettings()
            if (settings.engineType == VoiceEngineType.SYSTEM_SPEECH_RECOGNIZER) {
                send(VoiceState.Error("当前语音识别引擎为系统语音识别，请在「模型」页切换为远程 ASR 引擎后再试"))
                return@channelFlow
            }

            val remoteConfig = resolveRemoteConfig(settings)
            if (remoteConfig.apiKey.isBlank()) {
                send(
                    VoiceState.Error(
                        "请先在「模型」页的语音识别设置中配置远程 ASR API Key（或选择复用已有模型配置）。",
                    ),
                )
                return@channelFlow
            }

            session.requestAudioFocus()
            val pcmBytes = withContext(Dispatchers.IO) {
                recordPcm(session)
            }
            session.abandonAudioFocus()
            if (session.interruptedByAudioFocus.get()) {
                send(VoiceState.Error("录音被来电或其他应用音频抢占中断，请重试"))
                return@channelFlow
            }
            if (session.cancelled.get()) {
                return@channelFlow
            }
            if (pcmBytes == null) {
                if (!session.errorEmitted.get()) {
                    send(VoiceState.Error("录音时间过短，请按住说话并重试"))
                }
                return@channelFlow
            }
            if (pcmBytes.size < MIN_PCM_BYTES) {
                send(VoiceState.Error("录音时间过短，请按住说话并重试"))
                return@channelFlow
            }

            val wavBytes = WavAudioEncoder.encodePcm16ToWav(pcmBytes)
            send(VoiceState.Transcribing)
            val result = remoteAsrClient.transcribe(
                RemoteAsrRequest(
                    audioBytes = wavBytes,
                    mimeType = "audio/wav",
                    fileName = "voice_input.wav",
                    engineType = settings.engineType,
                    baseUrl = remoteConfig.baseUrl,
                    modelId = remoteConfig.modelId,
                    apiKey = remoteConfig.apiKey,
                    languageTag = settings.languageTag,
                    prompt = settings.remotePrompt,
                ),
            )
            if (session.cancelled.get()) {
                return@channelFlow
            }
            result.fold(
                onSuccess = { text ->
                    val trimmed = text.trim()
                    if (trimmed.isEmpty()) {
                        send(VoiceState.Error("未识别到有效语音内容，请重试"))
                    } else {
                        send(VoiceState.Final(trimmed))
                    }
                },
                onFailure = { error ->
                    if (error is CancellationException) throw error
                    val rawDetail = error.message?.takeIf { it.isNotBlank() } ?: "请检查网络与 API 配置"
                    val detail = TraceSanitizer.sanitizeText(rawDetail)
                    send(VoiceState.Error("语音转写失败：$detail"))
                },
            )
        } finally {
            session.abandonAudioFocus()
            session.cancelAndUnblock()
            activeSession.compareAndSet(session, null)
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun stopListening() {
        activeSession.get()?.stopGracefully()
    }

    override fun cancel() {
        activeSession.get()?.cancelAndUnblock()
    }

    private suspend fun resolveRemoteConfig(settings: VoiceSettings): ResolvedRemoteConfig {
        val defaultBaseUrl = settings.engineType.defaultBaseUrl()
        val defaultModelId = settings.engineType.defaultModelId()
        val configuredBaseUrl = settings.remoteBaseUrl.trim()
        val configuredModelId = settings.remoteModelId.trim()
        var baseUrl = configuredBaseUrl.ifBlank { defaultBaseUrl }
        var apiKey = voiceSettingsRepository.getApiKey()

        val reuseProfileId = settings.reuseProfileId
        if (reuseProfileId != null) {
            val profile = modelProfileRepository.getAllProfiles().firstOrNull { it.id == reuseProfileId }
            if (profile != null) {
                val profileApiKey = modelProfileRepository.getApiKey(profile.id)
                if (profileApiKey.isNotBlank()) {
                    if (configuredBaseUrl.isBlank() || configuredBaseUrl == defaultBaseUrl) {
                        baseUrl = profile.baseUrl.trim().ifBlank { baseUrl }
                    }
                    if (apiKey.isBlank()) {
                        apiKey = profileApiKey
                    }
                }
            }
        }
        return ResolvedRemoteConfig(
            baseUrl = baseUrl,
            modelId = configuredModelId.ifBlank { defaultModelId },
            apiKey = apiKey,
        )
    }

    @SuppressLint("MissingPermission")
    private suspend fun kotlinx.coroutines.channels.ProducerScope<VoiceState>.recordPcm(
        session: RecordingSession,
    ): ByteArray? {
        val output = ByteArrayOutputStream()
        try {
            if (session.cancelled.get() || !currentCoroutineContext().isActive) return null
            val minBufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_ENCODING)
            if (minBufferSize <= 0) {
                session.errorEmitted.set(true)
                send(VoiceState.Error("当前设备无法初始化录音，请检查麦克风后重试"))
                return null
            }
            val bufferSize = maxOf(minBufferSize, CHUNK_BYTES * 2)
            val record = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                CHANNEL_CONFIG,
                AUDIO_ENCODING,
                bufferSize,
            )
            session.attachAudioRecord(record)
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                session.errorEmitted.set(true)
                send(VoiceState.Error("无法启动麦克风录音，请检查麦克风是否被占用后重试"))
                return null
            }
            if (session.cancelled.get() || !session.isRecording.get() || !currentCoroutineContext().isActive) {
                return null
            }

            val buffer = ByteArray(CHUNK_BYTES)
            var totalBytes = 0
            record.startRecording()
            while (
                session.isRecording.get() &&
                !session.cancelled.get() &&
                currentCoroutineContext().isActive &&
                totalBytes < MAX_PCM_BYTES
            ) {
                val remaining = MAX_PCM_BYTES - totalBytes
                val read = record.read(buffer, 0, minOf(buffer.size, remaining))
                if (read > 0) {
                    output.write(buffer, 0, read)
                    totalBytes += read
                    val amplitude = WavAudioEncoder.calculateNormalizedAmplitude(buffer, read)
                    send(VoiceState.Recording(amplitude))
                } else if (read < 0) {
                    if (totalBytes == 0 && !session.cancelled.get() && session.isRecording.get()) {
                        session.errorEmitted.set(true)
                        send(VoiceState.Error("麦克风录音读取异常（错误码 $read），请重试"))
                        return null
                    }
                    break
                }
            }
            if (session.cancelled.get() || !currentCoroutineContext().isActive) return null
            return output.toByteArray()
        } catch (ce: CancellationException) {
            throw ce
        } catch (se: SecurityException) {
            session.errorEmitted.set(true)
            send(
                VoiceState.Error(
                    "需要麦克风权限才能使用语音输入，请授权后重试",
                    requiresPermission = true,
                ),
            )
            return null
        } catch (t: Throwable) {
            session.errorEmitted.set(true)
            val detail = TraceSanitizer.sanitizeText(t.message ?: "未知错误")
            send(VoiceState.Error("录音失败：$detail"))
            return null
        } finally {
            session.releaseAudioRecord()
        }
    }

    private data class ResolvedRemoteConfig(
        val baseUrl: String,
        val modelId: String,
        val apiKey: String,
    )

    private class RecordingSession(
        private val audioManager: AudioManager?,
        private val mainHandler: Handler,
    ) {
        val isRecording = AtomicBoolean(true)
        val cancelled = AtomicBoolean(false)
        val interruptedByAudioFocus = AtomicBoolean(false)
        val errorEmitted = AtomicBoolean(false)

        private val recordLock = Any()
        private var audioRecord: AudioRecord? = null
        private var released = false
        private var focusRequest: AudioFocusRequest? = null

        private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
            if (focusChange == AudioManager.AUDIOFOCUS_LOSS ||
                focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
            ) {
                interruptedByAudioFocus.set(true)
                cancelAndUnblock()
            }
        }

        fun requestAudioFocus() {
            val manager = audioManager ?: return
            synchronized(recordLock) {
                if (released || cancelled.get()) return
                runCatching {
                    val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build(),
                        )
                        .setOnAudioFocusChangeListener(audioFocusListener, mainHandler)
                        .build()
                    focusRequest = request
                    manager.requestAudioFocus(request)
                }
            }
        }

        fun abandonAudioFocus() {
            val manager = audioManager ?: return
            val request = synchronized(recordLock) {
                val existing = focusRequest
                focusRequest = null
                existing
            } ?: return
            runCatching { manager.abandonAudioFocusRequest(request) }
        }

        fun attachAudioRecord(record: AudioRecord) {
            synchronized(recordLock) {
                if (released) {
                    runCatching { record.release() }
                    return
                }
                audioRecord = record
            }
        }

        fun stopGracefully() {
            isRecording.set(false)
            synchronized(recordLock) {
                val record = audioRecord ?: return
                if (!released && record.state == AudioRecord.STATE_INITIALIZED &&
                    record.recordingState == AudioRecord.RECORDSTATE_RECORDING
                ) {
                    runCatching { record.stop() }
                }
            }
        }

        fun cancelAndUnblock() {
            cancelled.set(true)
            stopGracefully()
        }

        fun releaseAudioRecord() {
            isRecording.set(false)
            synchronized(recordLock) {
                if (released) return
                released = true
                val record = audioRecord
                audioRecord = null
                if (record != null) {
                    runCatching {
                        if (record.state == AudioRecord.STATE_INITIALIZED &&
                            record.recordingState == AudioRecord.RECORDSTATE_RECORDING
                        ) {
                            record.stop()
                        }
                    }
                    runCatching { record.release() }
                }
            }
        }
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
        const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        const val AUDIO_ENCODING = AudioFormat.ENCODING_PCM_16BIT
        const val BYTES_PER_SAMPLE = 2
        const val MAX_RECORDING_SECONDS = 60
        const val MAX_PCM_BYTES = SAMPLE_RATE * BYTES_PER_SAMPLE * MAX_RECORDING_SECONDS
        const val MIN_PCM_BYTES = 3_200
        const val CHUNK_BYTES = 3_200
    }
}
