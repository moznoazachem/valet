package app.valet.assistant.core

import app.valet.assistant.brain.ChatMsg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Прошлый разговор для нейросети: только слова, последние, от вопроса человека до ответа. */
class RecallTest {
    private fun me(id: Long, t: String, images: List<String> = emptyList()) = FeedItem.Me(id, t, "", images)
    private fun ai(id: Long, t: String) = FeedItem.Ai(id, t, true)

    @Test fun wordsOnly() {
        assertEquals(listOf(ChatMsg("user", "Как зовут кота?"), ChatMsg("assistant", "Барсик"), ChatMsg("user", "[photo]"), ChatMsg("assistant", "Это кот")),
            recall(listOf(ai(1, "Хвост ответа"), me(2, "Как зовут кота?"), FeedItem.Err(3, "нет сети"), ai(4, "Барсик"), me(5, "", listOf("a.jpg")), ai(6, "Это кот"), me(7, "без ответа"))))
        assertEquals(emptyList<ChatMsg>(), recall(emptyList()))
    }

    /** Длинное прошлое не уходит целиком: остаётся конец разговора. */
    @Test fun longPastIsCut() {
        val r = recall((1L..60L).flatMap { listOf(me(it * 2, "вопрос $it"), ai(it * 2 + 1, "ответ $it " + "я".repeat(3000))) })
        assertTrue(r.sumOf { it.content!!.length } <= 6000)
        assertTrue(r.last().content!!.startsWith("ответ 60")); assertEquals("user", r.first().role)
    }
}
