package app.valet.assistant.actions

import app.valet.assistant.core.Brains
import app.valet.assistant.core.WebSearch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Интернет для нейросети. Кто ищет — решает подключённый мозг ([Brains.api.webSearch]): у DeepSeek поиск и чтение
 * страницы делает его сервис ([DeepSeekWeb]); остальным телефон ищет сам запасным путём — по HTML-выдаче DuckDuckGo.
 * Сбой своего пути в чужой не откатываем: нет баланса — значит нет.
 * Адреса домашней сети телефон не открывает: страница из интернета не должна уметь послать его к роутеру или домашнему серверу.
 */
object Web {
    data class Hit(val title: String, val url: String, val text: String)

    /** Чем ищет подключённый мозг — так и ищем. */
    suspend fun search(query: String): List<Hit> = when (Brains.api.webSearch) {
        WebSearch.DEEPSEEK_API -> DeepSeekWeb.search(query)
        WebSearch.DUCKDUCKGO_HTML -> duckDuckGo(query)
    }
    suspend fun read(url: String): String = when (Brains.api.webSearch) {
        WebSearch.DEEPSEEK_API -> DeepSeekWeb.read(url)
        WebSearch.DUCKDUCKGO_HTML -> fetchPage(url)
    }
    /** Чем ищет подключённый мозг — для подписи в настройках. */
    fun sourceName() = when (Brains.api.webSearch) {
        WebSearch.DEEPSEEK_API -> "DeepSeek"
        WebSearch.DUCKDUCKGO_HTML -> "DuckDuckGo"
    }

    private const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    private const val PAGE_BYTES = 700_000
    const val PAGE_CHARS = 6000

    /** Запасной путь: без ключа, через страницу DuckDuckGo. Русским текстам русский регион выдачи; остальным регион не задаём: с чужим регионом сервис отвечает проверкой вместо результатов. */
    private suspend fun duckDuckGo(query: String): List<Hit> {
        if (!app.valet.assistant.isRu) return post(query, "en-US,en;q=0.9", "")
        // Повторяем без региона, только если сервис отказал или вернул пусто; обрыв сети второй раз не ждём.
        val first = try { post(query, "ru,en;q=0.8", "&kl=ru-ru") } catch (e: Refused) { emptyList() }
        return first.ifEmpty { post(query, "ru,en;q=0.8", "") }
    }

    private class Refused(code: Int) : Exception("http $code")

    private suspend fun post(query: String, lang: String, region: String): List<Hit> = withContext(Dispatchers.IO) {
        val c = URL("https://html.duckduckgo.com/html/").openConnection() as HttpURLConnection
        // Ход остановили: чтение из сети само отмену не слышит, поэтому рвём соединение.
        val stop = launch { try { awaitCancellation() } finally { c.disconnect() } }
        try {
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 8000; c.readTimeout = 12000
            c.setRequestProperty("User-Agent", UA); c.setRequestProperty("Accept-Language", lang)
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            c.outputStream.use { it.write(("q=" + URLEncoder.encode(query, "UTF-8") + region).toByteArray()) }
            if (c.responseCode != 200) throw Refused(c.responseCode)
            parseHits(capped(c.inputStream).toString(Charsets.UTF_8)).take(6)
        } finally { stop.cancel(); c.disconnect() }
    }

    /** Запасной путь: текст страницы без разметки, не длиннее [PAGE_CHARS]. Переадресации проходим сами: каждый новый адрес проверяется заново. */
    private suspend fun fetchPage(url: String): String = withContext(Dispatchers.IO) {
        var u = URL(url)
        repeat(4) {
            // Открытый http на телефоне запрещён: пробуем тот же адрес по https.
            if (u.protocol == "http") u = URL("https" + u.toString().removePrefix("http"))
            // Только обычный https-адрес: без имени пользователя в адресе и без обратной черты (разные разборщики понимают её по-разному).
            if (u.protocol != "https" || u.userInfo != null || '\\' in u.toString()) error("bad_url")
            if (u.port != -1 && u.port != 443) error("bad_url")
            if (!publicHost(u.host)) error("private_address")
            val c = u.openConnection() as HttpURLConnection
            val stop = launch { try { awaitCancellation() } finally { c.disconnect() } }
            try {
                c.instanceFollowRedirects = false; c.connectTimeout = 8000; c.readTimeout = 12000
                c.setRequestProperty("User-Agent", UA); c.setRequestProperty("Accept-Language", if (app.valet.assistant.isRu) "ru,en;q=0.8" else "en-US,en;q=0.9")
                val code = c.responseCode
                if (code in 300..399) { u = URL(u, c.getHeaderField("Location") ?: error("http $code")); return@repeat }
                if (code != 200) error("http $code")
                val type = c.contentType.orEmpty().lowercase()
                if (!type.startsWith("text/") && !Regex("[/+](json|xml|xhtml)").containsMatchIn(type)) error("not_text")
                val cs = Regex("charset=([\\w-]+)").find(type)?.groupValues?.get(1)?.let { runCatching { charset(it) }.getOrNull() } ?: Charsets.UTF_8
                val bytes = capped(c.inputStream)
                // Старые сайты называют кодировку только внутри страницы (windows-1251): смотрим в её начало.
                val inPage = if ("charset=" in type) null else Regex("charset=[\"']?([\\w-]+)", RegexOption.IGNORE_CASE)
                    .find(String(bytes, 0, minOf(bytes.size, 2048), Charsets.ISO_8859_1))?.groupValues?.get(1)?.let { runCatching { charset(it) }.getOrNull() }
                return@withContext plain(bytes.toString(inPage ?: cs)).take(PAGE_CHARS)
            } finally { stop.cancel(); c.disconnect() }
        }
        error("too_many_redirects")
    }

    private fun capped(s: InputStream): ByteArray = s.use {
        val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(16_384)
        // Общий предел времени: сервер, который цедит по байту, не должен держать ход минутами.
        val until = System.nanoTime() + 20_000_000_000L
        while (out.size() < PAGE_BYTES && System.nanoTime() < until) { val n = it.read(buf); if (n < 0) break; out.write(buf, 0, n) }
        out.toByteArray()
    }

    private fun publicHost(host: String): Boolean = runCatching {
        InetAddress.getAllByName(host).let { all -> all.isNotEmpty() && all.all(::publicAddress) }
    }.getOrDefault(false)

    internal fun publicAddress(a: InetAddress): Boolean {
        if (a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress || a.isAnyLocalAddress || a.isMulticastAddress) return false
        val b = a.address
        if (a is Inet4Address) {
            val x = b[0].toInt() and 0xff; val y = b[1].toInt() and 0xff
            if (x == 0 || (x == 100 && y in 64..127) || (x == 198 && y in 18..19) || (x == 192 && y == 0 && b[2].toInt() == 0) || x >= 240) return false
        }
        // Локальные адреса IPv6 (fc00::/7) и IPv4, завёрнутый в IPv6.
        if (a is Inet6Address) {
            if ((b[0].toInt() and 0xfe) == 0xfc) return false
            if (b.take(10).all { it.toInt() == 0 } && (b[10].toInt() and 0xff) == 0xff && (b[11].toInt() and 0xff) == 0xff) return publicAddress(InetAddress.getByAddress(b.copyOfRange(12, 16)))
            // NAT64 (64:ff9b::/96): внутри обычный IPv4, проверяем его.
            if (b[0].toInt() == 0 && (b[1].toInt() and 0xff) == 0x64 && (b[2].toInt() and 0xff) == 0xff && (b[3].toInt() and 0xff) == 0x9b && b.slice(4..11).all { it.toInt() == 0 })
                return publicAddress(InetAddress.getByAddress(b.copyOfRange(12, 16)))
        }
        return true
    }

    private val TITLE = Regex("""<a[^>]*class="result__a"[^>]*href="([^"]*)"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
    private val SNIPPET = Regex("""<a[^>]*class="result__snippet"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)

    internal fun parseHits(html: String): List<Hit> {
        val titles = TITLE.findAll(html).toList()
        return titles.mapIndexedNotNull { i, m ->
            val end = titles.getOrNull(i + 1)?.range?.first ?: html.length
            val url = target(unescape(m.groupValues[1])) ?: return@mapIndexedNotNull null
            val text = SNIPPET.find(html, m.range.last)?.takeIf { it.range.first < end }?.groupValues?.get(1).orEmpty()
            Hit(plain(m.groupValues[2]), url, plain(text))
        }
    }

    /** Настоящий адрес результата: поисковик иногда заворачивает его в свою ссылку, рекламу пропускаем. */
    private fun target(href: String): String? {
        if ("duckduckgo.com/y.js" in href) return null
        val wrapped = Regex("[?&]uddg=([^&]+)").find(href)?.groupValues?.get(1)
        val url = if (wrapped != null) runCatching { URLDecoder.decode(wrapped, "UTF-8") }.getOrNull() ?: return null else href
        return url.takeIf { it.startsWith("https://") || it.startsWith("http://") }
    }

    private val BLOCKS = listOf("script", "style", "noscript", "svg", "head", "nav", "footer", "form")
    private val SPACE = Regex("\\s+")
    private const val PLAIN_CHARS = 300_000

    /** Текст без разметки. Один проход слева направо: на странице с тысячами незакрытых тегов время не растёт. */
    internal fun plain(html: String): String {
        val src = if (html.length > PLAIN_CHARS) html.substring(0, PLAIN_CHARS) else html
        val out = StringBuilder(); var i = 0
        while (i < src.length) {
            val lt = src.indexOf('<', i)
            if (lt < 0) { out.append(src, i, src.length); break }
            out.append(src, i, lt).append(' ')
            // Скрипты, стили, меню и подвал выбрасываем вместе с содержимым; блок без конца обрывает страницу.
            val block = BLOCKS.firstOrNull { src.startsWith(it, lt + 1, ignoreCase = true) && src.getOrNull(lt + 1 + it.length)?.isLetterOrDigit() != true }
            val from = if (block != null) src.indexOf("</$block", lt, ignoreCase = true).also { if (it < 0) return@plain finish(out) } else lt
            val gt = src.indexOf('>', from)
            if (gt < 0) break
            i = gt + 1
        }
        return finish(out)
    }
    private fun finish(out: StringBuilder) = unescape(out.toString()).replace(SPACE, " ").trim()

    private val ENTITY = Regex("&(#x?[0-9a-fA-F]+|[a-zA-Z]+);")
    private val NAMED = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ", "laquo" to "«", "raquo" to "»", "mdash" to "—", "ndash" to "–", "hellip" to "…")
    private fun unescape(s: String): String = ENTITY.replace(s) { m ->
        val e = m.groupValues[1]
        when {
            e.startsWith("#x") || e.startsWith("#X") -> e.drop(2).toIntOrNull(16)?.takeIf(Character::isValidCodePoint)?.let { String(Character.toChars(it)) }
            e.startsWith("#") -> e.drop(1).toIntOrNull()?.takeIf(Character::isValidCodePoint)?.let { String(Character.toChars(it)) }
            else -> NAMED[e]
        } ?: m.value
    }
}
