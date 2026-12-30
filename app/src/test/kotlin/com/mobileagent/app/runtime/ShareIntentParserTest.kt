package com.mobileagent.app.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShareIntentParserTest {

    @Test
    fun formatsSubjectAndTextCleanlyWithoutDuplication() {
        assertNull(ShareIntentParser.formatSharedPrompt(null, null))
        assertNull(ShareIntentParser.formatSharedPrompt("   ", "\n"))
        assertEquals(
            "https://example.com/article",
            ShareIntentParser.formatSharedPrompt(null, "  https://example.com/article  "),
        )
        assertEquals(
            "好文推荐\nhttps://example.com/article",
            ShareIntentParser.formatSharedPrompt("好文推荐", "https://example.com/article"),
        )
        assertEquals(
            "好文推荐 https://example.com/article",
            ShareIntentParser.formatSharedPrompt("好文推荐", "好文推荐 https://example.com/article"),
        )
    }

    @Test
    fun launchCommandBusEmitsAndConsumesMatchingCommand() {
        val cmd = AppLaunchCommand.PrefillSharedText("总结这篇文章")
        AppLaunchCommandBus.emit(cmd)
        assertEquals(cmd, AppLaunchCommandBus.pendingCommand.value)

        // Mismatched consume does not clear newer command
        AppLaunchCommandBus.consume(AppLaunchCommand.NewChatSession)
        assertEquals(cmd, AppLaunchCommandBus.pendingCommand.value)

        AppLaunchCommandBus.consume(cmd)
        assertNull(AppLaunchCommandBus.pendingCommand.value)
    }
}
