package com.mobileagent.app.voice

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.mobileagent.core.model.VoiceInputEngine
import com.mobileagent.core.model.VoiceSettings
import com.mobileagent.core.model.VoiceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class AndroidSpeechRecognizerEngine(
    context: Context,
    private val settingsProvider: () -> VoiceSettings,
) : VoiceInputEngine {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val sessionSeq = AtomicLong(0L)

    // All recognizer interactions happen strictly on the main thread.
    @Volatile
    private var session: RecognizerSession? = null

    override fun startListening(): Flow<VoiceState> = callbackFlow {
        if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
            trySend(
                VoiceState.Error(
                    "当前设备未提供系统语音识别服务，请在「模型」页切换为 OpenAI Whisper 或 Gemini 远程 ASR。",
                ),
            )
            close()
            awaitClose { }
            return@callbackFlow
        }

        val settings = settingsProvider()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, settings.languageTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, settings.languageTag)
        }

        session?.let { previous ->
            session = null
            previous.cancelAndDestroy()
            previous.closeFlow()
        }

        val recognizer = try {
            SpeechRecognizer.createSpeechRecognizer(appContext)
        } catch (t: Throwable) {
            trySend(VoiceState.Error("无法启动系统语音识别服务：${t.message ?: "未知错误"}"))
            close()
            awaitClose { }
            return@callbackFlow
        }
        val sessionId = sessionSeq.incrementAndGet()
        val audioManager = appContext.getSystemService(AudioManager::class.java)
        lateinit var currentSession: RecognizerSession
        currentSession = RecognizerSession(
            id = sessionId,
            recognizer = recognizer,
            audioManager = audioManager,
            mainHandler = mainHandler,
            closeChannel = { close() },
            onWatchdogTimeout = {
                if (session === currentSession) session = null
                trySend(VoiceState.Error("系统语音识别响应超时，请重试"))
                close()
            },
            onAudioFocusLost = {
                if (session === currentSession) session = null
                trySend(VoiceState.Error("语音输入被来电或其他应用音频抢占中断，请重试"))
                close()
            },
            onShortPressCancelled = {
                if (session === currentSession) session = null
                trySend(VoiceState.Error("录音时间过短，请按住说话并重试"))
                close()
            },
        )
        session = currentSession

        var lastAmplitude = 0f
        var lastPartialText: String? = null

        val listener = object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (currentSession.isDestroyed) return
                currentSession.clearStartWatchdog()
                if (currentSession.stopRequested.get()) {
                    // User already released before the recognizer became ready (short tap):
                    // cancel cleanly instead of hanging in Recording until watchdog timeout.
                    currentSession.abortForShortPress()
                    return
                }
                currentSession.readyForSpeech.set(true)
                lastAmplitude = 0f
                trySend(VoiceState.Recording(0f))
            }

            override fun onBeginningOfSpeech() = Unit

            override fun onRmsChanged(rmsdB: Float) {
                if (currentSession.isDestroyed) return
                val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                lastAmplitude = normalized
                val partial = lastPartialText
                if (partial != null) {
                    trySend(VoiceState.Partial(partial, normalized))
                } else {
                    trySend(VoiceState.Recording(normalized))
                }
            }

            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                if (currentSession.isDestroyed) return
                trySend(VoiceState.Transcribing)
                currentSession.armResultWatchdog()
            }

            override fun onError(error: Int) {
                if (currentSession.isDestroyed) return
                currentSession.clearAllWatchdogs()
                currentSession.abandonAudioFocus()
                trySend(
                    VoiceState.Error(
                        message = friendlyErrorMessage(error),
                        requiresPermission = error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS,
                    ),
                )
                close()
            }

            override fun onResults(results: Bundle?) {
                if (currentSession.isDestroyed) return
                currentSession.clearAllWatchdogs()
                currentSession.abandonAudioFocus()
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (text.isEmpty()) {
                    trySend(VoiceState.Error("未识别到有效语音内容，请重试"))
                } else {
                    trySend(VoiceState.Final(text))
                }
                close()
            }

            override fun onPartialResults(partialResults: Bundle?) {
                if (currentSession.isDestroyed) return
                val text = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                lastPartialText = text
                trySend(VoiceState.Partial(text, lastAmplitude))
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        }

        try {
            currentSession.requestAudioFocus()
            recognizer.setRecognitionListener(listener)
            currentSession.armStartWatchdog()
            recognizer.startListening(intent)
        } catch (t: Throwable) {
            if (session === currentSession) {
                session = null
            }
            currentSession.destroy()
            trySend(VoiceState.Error("启动系统语音识别失败：${t.message ?: "未知错误"}"))
            close()
            awaitClose { }
            return@callbackFlow
        }

        awaitClose {
            if (session === currentSession) {
                session = null
            }
            currentSession.cancelAndDestroy()
        }
    }.flowOn(Dispatchers.Main.immediate)

    override suspend fun stopListening() {
        withContext(Dispatchers.Main.immediate) {
            val current = session ?: return@withContext
            current.stopRequested.set(true)
            if (!current.readyForSpeech.get()) {
                // Calling SpeechRecognizer.stopListening() before onReadyForSpeech is often ignored
                // by Android/OEM recognition services, leaving the mic open until timeout.
                current.abortForShortPress()
                return@withContext
            }
            current.armResultWatchdog()
            runCatching { current.recognizer.stopListening() }
        }
    }

    override fun cancel() {
        // Capture target session BEFORE posting to Main so an off-main cancel() can never kill a
        // newer session started synchronously on the Main thread.
        val target = session ?: return
        runOnMain {
            if (session === target) {
                session = null
            }
            target.cancelAndDestroy()
            target.closeFlow()
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun friendlyErrorMessage(error: Int): String = when (error) {
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "语音识别网络超时，请检查网络连接后重试"
        SpeechRecognizer.ERROR_NETWORK -> "语音识别网络错误，请检查网络连接后重试"
        SpeechRecognizer.ERROR_AUDIO -> "录音出现错误，请检查麦克风是否被占用后重试"
        SpeechRecognizer.ERROR_SERVER -> "语音识别服务返回错误，请稍后重试"
        SpeechRecognizer.ERROR_CLIENT -> "语音识别客户端异常，请重试"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "未检测到语音输入，请靠近麦克风后重试"
        SpeechRecognizer.ERROR_NO_MATCH -> "未识别到匹配的语音内容，请重试"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "语音识别服务正忙，请稍后重试"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "需要麦克风权限才能使用语音输入，请授权后重试"
        else -> "语音识别失败（错误码 $error），请重试"
    }

    private class RecognizerSession(
        val id: Long,
        val recognizer: SpeechRecognizer,
        private val audioManager: AudioManager?,
        private val mainHandler: Handler,
        private val closeChannel: () -> Unit,
        private val onWatchdogTimeout: () -> Unit,
        private val onAudioFocusLost: () -> Unit,
        private val onShortPressCancelled: () -> Unit,
    ) {
        val readyForSpeech = AtomicBoolean(false)
        val stopRequested = AtomicBoolean(false)
        private val destroyed = AtomicBoolean(false)
        private var focusRequest: AudioFocusRequest? = null

        val isDestroyed: Boolean
            get() = destroyed.get()

        private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
            if (focusChange == AudioManager.AUDIOFOCUS_LOSS ||
                focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
            ) {
                runOnMain {
                    if (!destroyed.get()) {
                        cancelAndDestroy()
                        onAudioFocusLost()
                    }
                }
            }
        }

        private val startWatchdogRunnable = Runnable {
            if (!destroyed.get() && !readyForSpeech.get()) {
                cancelAndDestroy()
                onWatchdogTimeout()
            }
        }

        private val resultWatchdogRunnable = Runnable {
            if (!destroyed.get()) {
                cancelAndDestroy()
                onWatchdogTimeout()
            }
        }

        fun requestAudioFocus() {
            val manager = audioManager ?: return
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

        fun abandonAudioFocus() {
            val manager = audioManager ?: return
            val request = focusRequest ?: return
            focusRequest = null
            runCatching { manager.abandonAudioFocusRequest(request) }
        }

        fun armStartWatchdog() {
            if (destroyed.get()) return
            runOnMain {
                if (destroyed.get()) return@runOnMain
                mainHandler.removeCallbacks(startWatchdogRunnable)
                mainHandler.postDelayed(startWatchdogRunnable, START_READY_TIMEOUT_MS)
            }
        }

        fun clearStartWatchdog() {
            mainHandler.removeCallbacks(startWatchdogRunnable)
        }

        fun armResultWatchdog() {
            if (destroyed.get()) return
            runOnMain {
                if (destroyed.get()) return@runOnMain
                mainHandler.removeCallbacks(resultWatchdogRunnable)
                mainHandler.postDelayed(resultWatchdogRunnable, STOP_RESULT_TIMEOUT_MS)
            }
        }

        fun clearAllWatchdogs() {
            mainHandler.removeCallbacks(startWatchdogRunnable)
            mainHandler.removeCallbacks(resultWatchdogRunnable)
        }

        fun abortForShortPress() {
            if (destroyed.get()) return
            cancelAndDestroy()
            onShortPressCancelled()
        }

        fun cancelAndDestroy() {
            if (!destroyed.compareAndSet(false, true)) return
            runOnMain {
                clearAllWatchdogs()
                abandonAudioFocus()
                runCatching { recognizer.cancel() }
                runCatching { recognizer.setRecognitionListener(null) }
                runCatching { recognizer.destroy() }
            }
        }

        fun destroy() {
            if (!destroyed.compareAndSet(false, true)) return
            runOnMain {
                clearAllWatchdogs()
                abandonAudioFocus()
                runCatching { recognizer.setRecognitionListener(null) }
                runCatching { recognizer.destroy() }
            }
        }

        fun closeFlow() {
            runCatching { closeChannel() }
        }

        private fun runOnMain(block: () -> Unit) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                block()
            } else {
                mainHandler.post(block)
            }
        }
    }

    private companion object {
        const val START_READY_TIMEOUT_MS = 5_000L
        const val STOP_RESULT_TIMEOUT_MS = 10_000L
    }
}
