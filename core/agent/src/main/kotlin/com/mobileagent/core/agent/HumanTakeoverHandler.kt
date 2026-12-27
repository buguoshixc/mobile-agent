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
    private val stateLock = Any()
    private val _pendingRequest = MutableStateFlow<TakeoverRequest?>(null)
    val pendingRequest: StateFlow<TakeoverRequest?> = _pendingRequest.asStateFlow()

    private var activeEntry: PendingEntry? = null

    override suspend fun requestTakeover(request: TakeoverRequest): TakeoverResponse = mutex.withLock {
        val deferred = CompletableDeferred<TakeoverResponse>()
        val entry = PendingEntry(request, deferred)
        synchronized(stateLock) {
            activeEntry = entry
            _pendingRequest.value = request
        }
        try {
            deferred.await()
        } finally {
            synchronized(stateLock) {
                if (activeEntry === entry) {
                    activeEntry = null
                    _pendingRequest.value = null
                } else if (_pendingRequest.value?.id == request.id) {
                    _pendingRequest.value = null
                }
            }
        }
    }

    fun submitResume(userNote: String? = null) {
        val entry = synchronized(stateLock) { activeEntry } ?: return
        entry.deferred.complete(
            TakeoverResponse(
                requestId = entry.request.id,
                resumed = true,
                userNote = userNote,
            ),
        )
    }

    fun submitCancel() {
        val entry = synchronized(stateLock) { activeEntry } ?: return
        entry.deferred.complete(
            TakeoverResponse(
                requestId = entry.request.id,
                resumed = false,
            ),
        )
    }

    fun cancelPending() {
        val entry = synchronized(stateLock) {
            val current = activeEntry
            activeEntry = null
            _pendingRequest.value = null
            current
        }
        entry?.deferred?.cancel()
    }

    private class PendingEntry(
        val request: TakeoverRequest,
        val deferred: CompletableDeferred<TakeoverResponse>,
    )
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
