package app.valet.assistant.actions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class MailTest {
    private fun l1(s: String) = String(s.toByteArray(Charsets.UTF_8), Charsets.ISO_8859_1)
    private fun b64(s: String) = Base64.getEncoder().encodeToString(s.toByteArray(Charsets.UTF_8))

    @Test fun headerWords() {
        assertEquals("Привет, мир", Mime.words("=?UTF-8?B?${b64("Привет, ")}?=\r\n =?UTF-8?B?${b64("мир")}?="))
        assertEquals("Иван <ivan@example.com>", Mime.words("=?utf-8?Q?=D0=98=D0=B2=D0=B0=D0=BD?= <ivan@example.com>"))
        assertEquals("Счёт", Mime.words(l1("Счёт")))
        assertEquals("Plain subject", Mime.words("Plain subject"))
    }

    @Test fun headersUnfold() {
        val h = Mime.headers("From: A <a@example.com>\r\nSubject: one\r\n two\r\nsubject: other\r\n\r\nBody: no")
        assertEquals("A <a@example.com>", h["from"]); assertEquals("one two", h["subject"]); assertNull(h["body"])
    }

    @Test fun plainBase64() {
        val m = Mime.letter("Content-Type: text/plain; charset=\"UTF-8\"\r\nContent-Transfer-Encoding: base64\r\n\r\n${b64("Добрый день!\n\n\n\nДо встречи")}\r\n")
        assertEquals("Добрый день!\n\nДо встречи", m.text)
    }

    @Test fun multipartPrefersPlainAndListsFiles() {
        val raw = "Content-Type: multipart/mixed; boundary=\"XX\"\r\n\r\npreamble\r\n" +
            "--XX\r\nContent-Type: multipart/alternative; boundary=YY\r\n\r\n" +
            "--YY\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\n=D0=94=D0=B0, =\r\nok\r\n" +
            "--YY\r\nContent-Type: text/html; charset=utf-8\r\n\r\n<b>html</b>\r\n--YY--\r\n" +
            "--XX\r\nContent-Type: application/pdf; name=\"=?UTF-8?B?${b64("счёт.pdf")}?=\"\r\nContent-Disposition: attachment; filename*=UTF-8''%D1%81%D1%87%D1%91%D1%82.pdf\r\nContent-Transfer-Encoding: base64\r\n\r\nAAAA\r\n--XX--\r\n"
        val m = Mime.letter(raw)
        assertEquals("Да, ok", m.text); assertEquals(listOf("счёт.pdf"), m.files)
    }

    @Test fun htmlOnlyAndCutOff() {
        val html = "<html><head><style>p{color:red}</style></head><body><p>Hello&nbsp;&amp; bye</p><div>Line&#8364;</div><script>x()</script></body></html>"
        assertEquals("Hello & bye\nLine€", Mime.letter("Content-Type: text/html; charset=utf-8\r\n\r\n$html").text)
        // Письмо обрезано посреди base64 и без закрывающей границы: читаем, что успело прийти.
        val cut = "Content-Type: multipart/mixed; boundary=B\r\n\r\n--B\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Transfer-Encoding: base64\r\n\r\n" + b64("abcdefghij").dropLast(3)
        assertTrue(Mime.letter(cut).text.startsWith("abcdef"))
    }

    @Test fun imapLines() {
        assertEquals("\"[Gmail]/All Mail\"", Gmail.box(Gmail.Line("* LIST (\\HasNoChildren \\All) \"/\" \"[Gmail]/All Mail\"", emptyList())))
        assertNull(Gmail.box(Gmail.Line("* LIST (\\HasNoChildren) \"/\" \"INBOX\"", emptyList())))
        val head = "From: =?UTF-8?B?${b64("Банк")}?= <bank@example.com>\r\nSubject: Hi\r\n\r\n".toByteArray()
        val h = Gmail.head(Gmail.Line("* 7 FETCH (UID 4242 FLAGS (\\Seen) INTERNALDATE \" 3-Dec-2026 10:15:00 +0300\" BODY[HEADER.FIELDS (FROM TO SUBJECT)] ${Gmail.MARK})", listOf(head)))!!
        assertEquals(4242L, h.id); assertEquals("Банк <bank@example.com>", h.from); assertEquals(false, h.unread); assertEquals(10, h.at!!.hour)
        assertTrue(Gmail.okUser("name@gmail.com")); assertTrue(!Gmail.okUser("name")); assertEquals("abcdefghijklmnop", Gmail.cleanPass("abcd efgh ijkl mnop"))
    }

    @Test fun hostileHtmlIsFastAndClean() {
        val t = System.nanoTime()
        assertEquals("", Mime.plain("<".repeat(300_000)).replace("<", "").trim())
        assertEquals("a", Mime.plain("a" + "<style".repeat(20_000)).trim())
        assertTrue((System.nanoTime() - t) / 1_000_000 < 3000)
        assertEquals("Title text", Mime.plain("<head><title>x</title></head><header>Title</header><!-- c --> <p>text</p><script>bad()</script>").replace(Regex("\\s+"), " ").trim())
    }

    @Test fun hugeSearchAnswer() {
        assertEquals(listOf(8L, 9L, 12L) to 5, Gmail.newest(listOf("* 3 EXISTS", "* SEARCH 9 2 12", "* SEARCH 8 1"), 3))
        assertEquals(emptyList<Long>() to 0, Gmail.newest(listOf("* SEARCH"), 15))
        val many = "* SEARCH " + (1L..600_000L).joinToString(" ")
        assertEquals((599_986L..600_000L).toList() to 600_000, Gmail.newest(listOf(many), 15))
    }
}
