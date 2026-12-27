package com.mobileagent.core.agent

import com.mobileagent.core.model.ApprovalRequest
import com.mobileagent.core.model.ApprovalResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface ApprovalHandler {
    suspend fun requestApproval(request: ApprovalRequest): ApprovalResponse
}

class FlowApprovalHandler : ApprovalHandler {
    private val mutex = Mutex()
    private val stateLock = Any()
    private val _pendingRequest = MutableStateFlow<ApprovalRequest?>(null)
    val pendingRequest: StateFlow<ApprovalRequest?> = _pendingRequest.asStateFlow()

    private var activeEntry: PendingEntry? = null

    override suspend fun requestApproval(request: ApprovalRequest): ApprovalResponse = mutex.withLock {
        val deferred = CompletableDeferred<ApprovalResponse>()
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

    fun submitDecision(approved: Boolean, reason: String? = null) {
        val entry = synchronized(stateLock) { activeEntry } ?: return
        entry.deferred.complete(
            ApprovalResponse(
                requestId = entry.request.id,
                approved = approved,
                reason = reason,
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
        val request: ApprovalRequest,
        val deferred: CompletableDeferred<ApprovalResponse>,
    )
}
