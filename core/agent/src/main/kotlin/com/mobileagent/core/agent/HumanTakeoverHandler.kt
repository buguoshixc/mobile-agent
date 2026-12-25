package com.mobileagent.core.agent

import com.mobileagent.core.model.TakeoverRequest
import com.mobileagent.core.model.TakeoverResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface HumanTakeoverHandler {
    suspend fun requestTakeover(request: TakeoverRequest): TakeoverResponse
}

class FlowHumanTakeoverHandler : HumanTakeoverHandler {
    private val mutex = Mutex()
    private val _pendingRequest = MutableStateFlow<TakeoverRequest?>(null)
    val pendingRequest: StateFlow<TakeoverRequest?> = _pendingRequest.asStateFlow()

    @Volatile
    private var currentDeferred: CompletableDeferred<TakeoverResponse>? = null

    override suspend fun requestTakeover(request: TakeoverRequest): TakeoverResponse = mutex.withLock {
        val deferred = CompletableDeferred<TakeoverResponse>()
        currentDeferred = deferred
        _pendingRequest.value = request
        try {
            deferred.await()
        } finally {
            if (currentDeferred === deferred) {
                currentDeferred = null
                _pendingRequest.value = null
            }
        }
    }

    fun submitResume(userNote: String? = null) {
        val request = _pendingRequest.value ?: return
        currentDeferred?.complete(
            TakeoverResponse(
                requestId = request.id,
                resumed = true,
                userNote = userNote,
            ),
        )
    }

    fun submitCancel() {
        val request = _pendingRequest.value ?: return
        currentDeferred?.complete(
            TakeoverResponse(
                requestId = request.id,
                resumed = false,
            ),
        )
    }

    fun cancelPending() {
        currentDeferred?.cancel()
        currentDeferred = null
        _pendingRequest.value = null
    }
}

class RunPauseController {
    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    fun pause() {
        _isPaused.value = true
    }

    fun resume() {
        _isPaused.value = false
    }

    fun toggle(): Boolean {
        val newValue = !_isPaused.value
        _isPaused.value = newValue
        return newValue
    }

    fun reset() {
        _isPaused.value = false
    }

    suspend fun awaitIfPaused(
        onPaused: suspend () -> Unit = {},
        onResumed: suspend () -> Unit = {},
    ) {
        if (!_isPaused.value) return
        onPaused()
        _isPaused.first { !it }
        onResumed()
    }
}
