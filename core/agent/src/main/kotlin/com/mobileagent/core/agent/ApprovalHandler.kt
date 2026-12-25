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
    private val _pendingRequest = MutableStateFlow<ApprovalRequest?>(null)
    val pendingRequest: StateFlow<ApprovalRequest?> = _pendingRequest.asStateFlow()

    @Volatile
    private var currentDeferred: CompletableDeferred<ApprovalResponse>? = null

    override suspend fun requestApproval(request: ApprovalRequest): ApprovalResponse = mutex.withLock {
        val deferred = CompletableDeferred<ApprovalResponse>()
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

    fun submitDecision(approved: Boolean, reason: String? = null) {
        val request = _pendingRequest.value ?: return
        currentDeferred?.complete(
            ApprovalResponse(
                requestId = request.id,
                approved = approved,
                reason = reason,
            ),
        )
    }

    fun cancelPending() {
        currentDeferred?.cancel()
        currentDeferred = null
        _pendingRequest.value = null
    }
}
