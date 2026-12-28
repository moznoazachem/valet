package app.valet.assistant.brain

import org.junit.Assert.assertEquals
import org.junit.Test

/** Ссылка-приглашение: страница у каждого своя (/valet/connect, у другого бота /mybot/connect), схема — тоже. */
class InviteTest {
    private fun link(s: String) = HermesBrain.invite(s)

    @Test fun schemeLinkAnyScheme() {
        assertEquals(HermesLink("https://hermes.example.ru", "k1"), link("valet://connect?url=https%3A%2F%2Fhermes.example.ru&token=k1"))
        assertEquals(HermesLink("https://hermes.example.ru", "k1"), link("mybot://connect?url=https%3A%2F%2Fhermes.example.ru%2F&token=k1"))
    }

    @Test fun pageLinkAnyConnectPage() {
        assertEquals(HermesLink("https://bot.example.ru", "k2"), link("https://bot.example.ru/mybot/connect#k2"))
        assertEquals(HermesLink("https://hermes.example.ru", "k3"), link(" https://hermes.example.ru/valet/connect#k3\n"))
        assertEquals(HermesLink("https://hermes.example.ru:9443", "k4"), link("https://hermes.example.ru:9443/connect#k4"))
    }

    /** Плюс в ключе остаётся плюсом, а не превращается в пробел. */
    @Test fun plusInKeyStays() {
        assertEquals(HermesLink("https://hermes.example.ru", "a+b/c="), link("https://hermes.example.ru/valet/connect#a+b/c="))
    }

    @Test fun notAnInvite() {
        listOf(
            "https://hermes.example.ru/other#k",              // не страница приглашения
            "https://hermes.example.ru/valet/connect",        // без ключа
            "https://user@hermes.example.ru/valet/connect#k", // имя@хост — показывался бы чужим сервером
            "valet://connect?url=https%3A%2F%2Fuser%40hermes.example.ru&token=k",
            "valet://connect?url=https%3A%2F%2Fhermes.example.ru",   // без ключа
            "valet://other?url=https%3A%2F%2Fhermes.example.ru&token=k",
            "просто текст",
        ).forEach { assertEquals(it, null, link(it)) }
    }
}
