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

    /** Разговор в окне общий: агент знает, что говорили другим агентам, по порядку и только пока это не стёрто. */
    @Test fun otherAgents() {
        val feeds = mapOf(
            "main" to listOf(me(1, "Привет"), ai(2, "Привет!"), me(9, "а что там было?")),
            "translate" to listOf(me(3, "меню", listOf("a.jpg")), ai(4, "Суп дня"), FeedItem.Err(5, "нет сети")),
            "gone" to listOf(me(6, "секрет")),
        )
        val titles = mapOf("main" to "Ассистент", "translate" to "Переводчик")
        assertEquals("Person, to \"Переводчик\": [photo] меню\n\"Переводчик\": Суп дня", elsewhere(feeds, "main", titles))
        assertEquals("Person, to \"Ассистент\": Привет\n\"Ассистент\": Привет!\nPerson, to \"Ассистент\": а что там было?", elsewhere(feeds, "translate", titles))
        assertEquals("", elsewhere(feeds - "translate", "main", titles))
    }

    /** Фото, присланное другому агенту после последнего ответа этого, уходит с новым вопросом один раз. */
    @Test fun photosFollow() {
        val feeds = mapOf(
            "main" to listOf(me(1, "Привет"), ai(2, "Привет!"), me(9, "что на фото?")),
            "translate" to listOf(me(0, "старое", listOf("old.jpg")), me(3, "", listOf("a.jpg", "b.jpg")), ai(4, "Суп дня")),
        )
        assertEquals(listOf("a.jpg", "b.jpg"), carried(feeds, "main", setOf("main", "translate")))
        assertEquals(emptyList<String>(), carried(feeds + ("main" to feeds["main"]!! + ai(10, "Суп")), "main", setOf("main", "translate")))
    }
}
