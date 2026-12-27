package app.valet.assistant.brain

import org.junit.Assert.assertEquals
import org.junit.Test

class PlainTalkTest {
    @Test fun keepsOnlyWords() {
        val h = listOf(
            ChatMsg("assistant", "Привет"),
            ChatMsg("user", "Поставь таймер"),
            ChatMsg("assistant", null, toolCalls = listOf(ToolCallMsg("1", "timer_set", "{}"))),
            ChatMsg("tool", "{\"ok\":true}", toolCallId = "1"),
            ChatMsg("assistant", "Готово"),
            ChatMsg("assistant", " И ещё "),
            ChatMsg("user", null, images = listOf("a.jpg")),
            ChatMsg("user", "Что это?", images = listOf("b.jpg")),
        )
        val t = plainTalk(h)
        assertEquals(listOf("user" to "Поставь таймер", "assistant" to "Готово\nИ ещё", "user" to "Что это?"), t.map { it.role to it.content })
        assertEquals(true, t.all { it.images.isEmpty() && it.toolCalls.isEmpty() && it.toolCallId == null })
    }
}
