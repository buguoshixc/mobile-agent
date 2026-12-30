package com.mobileagent.app.runtime

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * External entry-point commands delivered into the Compose UI from Android Share Sheet
 * (`ACTION_SEND`), Launcher App Shortcuts (`shortcuts.xml`), or Quick Settings Tile.
 */
sealed interface AppLaunchCommand {
    data class PrefillSharedText(val prompt: String) : AppLaunchCommand
    data object NewChatSession : AppLaunchCommand
}

/**
 * Pure-Kotlin helper that turns Android `ACTION_SEND` (`EXTRA_SUBJECT` + `EXTRA_TEXT`) payloads
 * into a clean, editable prompt prefilled in the Chat composer.
 */
object ShareIntentParser {
    private const val MAX_SHARED_TEXT_CHARS = 8_000

    fun formatSharedPrompt(subject: String?, text: String?): String? {
        val cleanText = text?.trim()?.take(MAX_SHARED_TEXT_CHARS).orEmpty()
        val cleanSubject = subject?.trim()?.take(200).orEmpty()
        if (cleanText.isEmpty() && cleanSubject.isEmpty()) return null

        val combined = when {
            cleanSubject.isEmpty() -> cleanText
            cleanText.isEmpty() -> cleanSubject
            cleanText.contains(cleanSubject, ignoreCase = true) -> cleanText
            else -> "$cleanSubject\n$cleanText"
        }
        return combined
    }
}

/**
 * Process-scoped one-shot command bus connecting [com.mobileagent.app.MainActivity] intent intake
 * to the Compose UI tree without coupling ViewModels to Android Intents.
 */
object AppLaunchCommandBus {
    private val _pendingCommand = MutableStateFlow<AppLaunchCommand?>(null)
    val pendingCommand: StateFlow<AppLaunchCommand?> = _pendingCommand.asStateFlow()

    fun emit(command: AppLaunchCommand) {
        _pendingCommand.value = command
    }

    fun consume(expected: AppLaunchCommand) {
        if (_pendingCommand.value == expected) {
            _pendingCommand.value = null
        }
    }
}
