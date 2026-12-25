package com.mobileagent.core.agent

import com.mobileagent.core.model.ContentPart
import com.mobileagent.core.model.LlmMessage

object ContextImageTrimmer {
    const val OMITTED_PLACEHOLDER = "[Historical screenshot omitted to save context window]"

    fun trimImages(
        messages: List<LlmMessage>,
        maxRetainedImageMessages: Int = 2,
    ): List<LlmMessage> {
        val imageMessageIndices = messages.indices.filter { messages[it].hasImages }
        if (imageMessageIndices.isEmpty()) return messages

        val maxRetained = maxRetainedImageMessages.coerceAtLeast(0)
        val retainedIndices = if (maxRetained == 0) {
            emptySet()
        } else {
            imageMessageIndices.takeLast(maxRetained).toSet()
        }
        if (retainedIndices.size == imageMessageIndices.size) return messages

        return messages.mapIndexed { index, message ->
            if (index in retainedIndices) {
                message
            } else {
                message.copy(
                    parts = message.parts.map { part ->
                        if (part is ContentPart.Image) {
                            ContentPart.Text(OMITTED_PLACEHOLDER)
                        } else {
                            part
                        }
                    },
                )
            }
        }
    }
}
