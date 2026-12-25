package com.mobileagent.app.ui.trace

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mobileagent.core.data.repository.ChatRepository
import com.mobileagent.core.model.ExecutionRun
import com.mobileagent.core.model.ExecutionStep
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class ExportedTrace(
    val run: ExecutionRun,
    val steps: List<ExecutionStep>,
)

class TraceInspectorViewModel(
    val runId: String,
    chatRepository: ChatRepository,
) : ViewModel() {

    private val prettyJson = Json { prettyPrint = true; encodeDefaults = true }

    val run: StateFlow<ExecutionRun?> = chatRepository.observeRun(runId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val steps: StateFlow<List<ExecutionStep>> = chatRepository.observeSteps(runId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun buildExportJson(): String? {
        val currentRun = run.value ?: return null
        return prettyJson.encodeToString(
            ExportedTrace.serializer(),
            ExportedTrace(run = currentRun, steps = steps.value),
        )
    }
}
