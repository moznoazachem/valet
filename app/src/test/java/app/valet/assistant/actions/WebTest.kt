package app.valet.assistant.actions

import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress

class WebTest {
    @Test fun parsesResultsAndSkipsAds() {
        val html = """
            <a rel="nofollow" class="result__a" href="https://duckduckgo.com/y.js?ad=1">Реклама</a>
            <a class="result__snippet" href="x">купи</a>
            <a rel="nofollow" class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.org%2Fa%3Fb%3D1&amp;rut=zz">Первый &amp; <b>главный</b></a>
            <a class="result__snippet" href="x">Счёт <b>2:1</b>&nbsp;в пользу хозяев</a>
            <a rel="nofollow" class="result__a" href="https://example.com/">Без описания</a>
        """
        val hits = Web.parseHits(html)
        assertEquals(listOf(Web.Hit("Первый & главный", "https://example.org/a?b=1", "Счёт 2:1 в пользу хозяев"), Web.Hit("Без описания", "https://example.com/", "")), hits)
    }

    @Test fun stripsMarkup() {
        assertEquals("Заголовок Текст «в кавычках»", Web.plain("<head><title>x</title></head><h1>Заголовок</h1><script>var a = '<p>';</script>\n<p>Текст &laquo;в кавычках&raquo;</p>"))
    }

    @Test fun brokenPageDoesNotHang() {
        val t0 = System.nanoTime()
        assertEquals("начало", Web.plain("начало " + "<nav ".repeat(60_000)))
        assertEquals("а б", Web.plain("а<SCRIPT>x</script>б<style>без конца"))
        assertEquals(true, System.nanoTime() - t0 < 2_000_000_000L)
    }

    @Test fun homeNetworkIsNotPublic() {
        fun ip(s: String) = Web.publicAddress(InetAddress.getByName(s))
        listOf("127.0.0.1", "10.0.0.5", "192.168.1.1", "172.16.3.4", "169.254.169.254", "100.64.0.1", "0.0.0.0", "::1", "fd00::1", "fe80::1", "::ffff:192.168.1.1", "192.0.0.4", "64:ff9b::c0a8:101").forEach { assertEquals(it, false, ip(it)) }
        listOf("8.8.8.8", "93.184.216.34", "2606:4700:4700::1111").forEach { assertEquals(it, true, ip(it)) }
    }

    /** Главная картинка страницы: порядок атрибутов и кавычки у сайтов разные, «&amp;» в адресе раскрывается. */
    @Test fun mainPicture() {
        assertEquals("https://a.com/1.jpg?x=1&y=2", Web.mainPicture("""<head><meta property="og:image" content="https://a.com/1.jpg?x=1&amp;y=2"></head>"""))
        assertEquals("/2.png", Web.mainPicture("""<meta content='/2.png' name='twitter:image'/>"""))
        assertEquals("https://a.com/3.jpg", Web.mainPicture("""<meta property="og:image:width" content="1200"><meta property="og:image" content=""><meta property="og:image:secure_url" content="https://a.com/3.jpg">"""))
        assertEquals(null, Web.mainPicture("""<meta property="og:title" content="og:image"><img src="x.jpg">"""))
    }

    /** Логотип на ровном фоне не фото; снимок с разными цветами остаётся. */
    @Test fun logosAreSkipped() {
        assertEquals(true, Web.flat(IntArray(100) { if (it < 80) 0xFF2446FF.toInt() else -1 }))
        assertEquals(false, Web.flat(IntArray(256) { 0xFF000000.toInt() or (it shl 16) or (255 - it) }))
    }

    @Test fun commonsAnswer() {
        val s = """{"query":{"pages":{"7":{"index":2,"title":"File:Second.jpg","imageinfo":[{"url":"https://u.org/2.jpg"}]},"9":{"index":1,"title":"File:First_photo.a.jpg","imageinfo":[{"thumburl":"https://u.org/t1.jpg","url":"https://u.org/1.jpg"}]},"5":{"title":"File:None.jpg"}}}}"""
        assertEquals(listOf(Web.Hit("First photo.a", "https://u.org/t1.jpg", ""), Web.Hit("Second", "https://u.org/2.jpg", "")), Web.parseCommons(s))
        assertEquals(emptyList<Web.Hit>(), Web.parseCommons("""{"batchcomplete":""}"""))
    }

    /** Ссылки из реплики человека: без точки и скобки в конце. */
    @org.junit.Test fun linksFromText() {
        org.junit.Assert.assertEquals(listOf("https://www.kickoff.com/news/a-b", "http://x.io/p?q=1"),
            linksIn("глянь https://www.kickoff.com/news/a-b. и (http://x.io/p?q=1) тоже, а ftp://no не надо"))
    }

    /** Страница для чтения: абзацы сохраняются, длинный текст режется на куски по абзацам и ничего не теряет. */
    @org.junit.Test fun readerText() {
        org.junit.Assert.assertEquals("Title\n\nFirst line second\n\nItem", Web.paragraphs("<h1>Title</h1><script>x()</script><p>First line<br>second</p><ul><li>Item</li></ul>".replace("<br>", " ")))
        val text = (1..40).joinToString("\n\n") { "Paragraph $it. " + "word ".repeat(60).trim() + "." }
        val parts = app.valet.assistant.media.readerParts(text, 1000)
        org.junit.Assert.assertTrue(parts.size > 5 && parts.all { it.length <= 1400 })
        org.junit.Assert.assertEquals(text, parts.joinToString("\n\n"))
        val long = app.valet.assistant.media.readerParts("Sentence one. ".repeat(400).trim(), 1000)
        org.junit.Assert.assertTrue(long.size >= 5 && long.all { it.length <= 1000 })
    }
}
