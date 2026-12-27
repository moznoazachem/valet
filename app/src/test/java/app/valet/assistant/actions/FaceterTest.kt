package app.valet.assistant.actions

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceterTest {
    private fun cam(title: String, place: String = "") = Faceter.Cam(title, title, true, place, null)
    private val all = listOf(cam("Gate", "House, Yard"), cam("Gate 2", "House, Yard"), cam("Kitchen", "House"), cam("Ворота", "Дача"), cam("Гараж левый", "Дача"), cam("Гараж правый", "Дача"))

    @Test fun findByName() {
        assertEquals(listOf("Gate"), Faceter.find(all, "gate").map { it.title })
        assertEquals(listOf("Gate 2"), Faceter.find(all, "Gate 2").map { it.title })
        assertEquals(listOf("Kitchen"), Faceter.find(all, "the kitchen camera").map { it.title })
        assertEquals(listOf("Ворота"), Faceter.find(all, "камера у ворот").map { it.title })
        assertEquals(listOf("Гараж левый", "Гараж правый"), Faceter.find(all, "гараж").map { it.title })
        assertEquals(listOf("Гараж левый"), Faceter.find(all, "левый гараж").map { it.title })
        // По месту ищем, только когда по названию ничего нет.
        assertEquals(3, Faceter.find(all, "дача").size)
        assertTrue(Faceter.find(all, "бассейн").isEmpty())
        assertTrue(Faceter.find(all, "камера").isEmpty())
    }

    @Test fun answerPlainAndStream() {
        val inner = """{"cameras":[{"id":"1","title":" Gate ","isOnline":true,"locationId":"l","roomId":null,"cameraUrl":"https://x.example.com/c/1"}],"locations":[{"id":"l","title":"House"}],"rooms":[]}"""
        val body = """{"jsonrpc":"2.0","id":1,"result":{"content":[{"type":"text","text":${Json.encodeToString(kotlinx.serialization.serializer<String>(), inner)}}]}}"""
        val plain = Faceter.cams(Faceter.result(body))
        assertEquals(listOf(Faceter.Cam("1", "Gate", true, "House", "https://x.example.com/c/1")), plain)
        assertEquals(plain, Faceter.cams(Faceter.result("event: message\ndata: $body\n\n")))
    }

    @Test fun serverErrors() {
        assertThrows(Faceter.Failed::class.java) { Faceter.result("""{"jsonrpc":"2.0","id":1,"error":{"code":-1,"message":"no"}}""") }
        assertThrows(Faceter.Failed::class.java) { Faceter.result("""{"jsonrpc":"2.0","id":1,"result":{"isError":true,"content":[{"type":"text","text":"camera offline"}]}}""") }
        assertTrue(Faceter.cams(Json.parseToJsonElement("{}").jsonObject).isEmpty())
    }

    /** Сервер принимает запрос и отвечает [answer] (пусто: рвёт связь). Возвращает, сколько запросов дошло. */
    private fun hits(answer: String, repeat: Boolean): Int {
        val count = java.util.concurrent.atomic.AtomicInteger()
        java.net.ServerSocket(0, 10, java.net.InetAddress.getByName("127.0.0.1")).use { srv ->
            kotlin.concurrent.thread(isDaemon = true) { runCatching { while (true) srv.accept().use { s ->
                val r = s.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                var len = 0
                while (true) { val h = r.readLine() ?: break; if (h.isEmpty()) break; if (h.startsWith("Content-Length:", true)) len = h.substringAfter(':').trim().toInt() }
                repeat(len) { r.read() }
                count.incrementAndGet()
                s.getOutputStream().write(answer.toByteArray())
            } } }
            Faceter.debuggable = true
            try { kotlinx.coroutines.runBlocking { Faceter.call(FaceterLink("http://127.0.0.1:${srv.localPort}/", "k"), "t", repeat = repeat) } } catch (e: Exception) { } finally { Faceter.debuggable = false }
        }
        return count.get()
    }

    @Test fun moveIsNeverSentTwice() {
        assertEquals(1, hits("", repeat = false))
        assertEquals(1, hits("HTTP/1.1 502 Bad\r\nContent-Length: 0\r\nConnection: close\r\n\r\n", repeat = false))
        assertEquals(2, hits("HTTP/1.1 502 Bad\r\nContent-Length: 0\r\nConnection: close\r\n\r\n", repeat = true))
    }
}
