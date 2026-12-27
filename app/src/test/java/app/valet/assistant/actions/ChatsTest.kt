package app.valet.assistant.actions

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatsTest {
    @Test fun matchesByWordsOfTheTitle() {
        assertEquals(true, Chats.matches("Ремонт кухни", "группу про кухню"))
        assertEquals(true, Chats.matches("Family weekend plans", "weekend"))
        assertEquals(true, Chats.matches("Ёлка в школе", "елку"))
        assertEquals(false, Chats.matches("Ремонт кухни", "дача"))
        assertEquals(false, Chats.matches("Ремонт кухни", "группа"))
        assertEquals(true, Chats.matches("Маша", "чат с Машей"))
        assertEquals(false, Chats.matches("Машина времени", "Маша"))
        assertEquals(false, Chats.matches("World news", "team"))
        // Двух букв мало: так названия можно было бы перебирать по кусочкам.
        assertEquals(false, Chats.matches("Ремонт кухни", "ре"))
    }
}
