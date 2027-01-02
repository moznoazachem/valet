package app.valet.assistant.actions

import app.valet.assistant.core.Brains
import app.valet.assistant.core.WebSearch
import android.graphics.BitmapFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
    /** Страница целиком для чтения с переводом: текст с абзацами, до [ARTICLE_CHARS] знаков. */
    suspend fun article(url: String): String = when (Brains.api.webSearch) {
        // Сервис нейросети страницу не отдал: читаем её сами. Ссылку прислал человек, так что ходить по ней напрямую можно.
        WebSearch.DEEPSEEK_API -> runCatching { DeepSeekWeb.read(url, ARTICLE_CHARS) }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; "" }
            .ifBlank { fetchPage(url, ARTICLE_CHARS, paragraphs = true) }
        WebSearch.DUCKDUCKGO_HTML -> fetchPage(url, ARTICLE_CHARS, paragraphs = true)
    }
    const val ARTICLE_CHARS = 120_000
    private val BREAKS = Regex("</(p|div|h[1-6]|li|tr|blockquote|section|article|ul|ol)\\s*>|<br\\s*/?>", RegexOption.IGNORE_CASE)
    /** Текст без разметки, но с абзацами: конец абзаца, заголовка, пункта списка становится пустой строкой. */
    internal fun paragraphs(html: String): String =
        plain(html.replace(BREAKS) { it.value + "\u0001" }).split('\u0001').map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n\n")

    /**
     * Текст статьи со страницы: берём только её тело (article, а без него main), чтобы меню сайта не попало в перевод,
     * и отрезаем короткие строки до первого и после последнего настоящего абзаца (рубрики, «читайте также», кнопки).
     */
    private val QUOTES = mapOf("&rdquo;" to "”", "&ldquo;" to "“", "&rsquo;" to "’", "&lsquo;" to "‘", "&ndash;" to "–", "&mdash;" to "—", "&hellip;" to "…", "&nbsp;" to " ")
    internal fun articleText(html: String): String {
        fun inside(tag: String): String? {
            val a = html.indexOf("<$tag", ignoreCase = true); val b = html.lastIndexOf("</$tag>", ignoreCase = true)
            return if (a >= 0 && b > a) html.substring(a, b) else null
        }
        val all = paragraphs(inside("article") ?: inside("main") ?: html).split("\n\n").map { p -> QUOTES.entries.fold(unescape(p)) { s, (k, v) -> s.replace(k, v) } }
        val first = all.indexOfFirst { it.length >= 100 }
        if (first < 0) return all.joinToString("\n\n")
        // Четыре коротких строки подряд после начала статьи: это уже список других новостей, а не подзаголовки.
        var end = all.size; var short = 0
        for (i in first until all.size) { if (all[i].length < 100) { if (++short == 4) { end = i - 3; break } } else short = 0 }
        val body = all.subList(first, end)
        return body.subList(0, body.indexOfLast { it.length >= 100 } + 1).joinToString("\n\n")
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
    const val PAGE_CHARS = 12_000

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
    private suspend fun fetchPage(url: String, limit: Int = PAGE_CHARS, paragraphs: Boolean = false): String = get(url) { c ->
        val type = c.contentType.orEmpty().lowercase()
        if (!type.startsWith("text/") && !Regex("[/+](json|xml|xhtml)").containsMatchIn(type)) error("not_text")
        val cs = Regex("charset=([\\w-]+)").find(type)?.groupValues?.get(1)?.let { runCatching { charset(it) }.getOrNull() } ?: Charsets.UTF_8
        val bytes = capped(c.inputStream)
        // Старые сайты называют кодировку только внутри страницы (windows-1251): смотрим в её начало.
        val inPage = if ("charset=" in type) null else Regex("charset=[\"']?([\\w-]+)", RegexOption.IGNORE_CASE)
            .find(String(bytes, 0, minOf(bytes.size, 2048), Charsets.ISO_8859_1))?.groupValues?.get(1)?.let { runCatching { charset(it) }.getOrNull() }
        bytes.toString(inPage ?: cs).let { if (paragraphs) articleText(it) else plain(it) }.take(limit)
    }

    /** Картинка из интернета: файл в кэше, название страницы и сайт. */
    class Picture(val file: File, val title: String, val site: String)

    /**
     * Картинки по запросу, не больше [PICTURES]. Два источника сразу: главные картинки найденных страниц (`og:image`, та самая, что видна
     * в превью ссылки) и Викисклад, открытый фотоархив: он выручает, когда поисковик отказал. Качает сам телефон, с теми же проверками
     * адреса, что и при чтении страницы. Не вышло у одной, показываем остальные.
     */
    suspend fun pictures(query: String, dir: File): List<Picture> = coroutineScope {
        val archive = async { quiet { commons(query) }.orEmpty().map { h -> async { quiet { save(h.url, h.title, "Wikimedia Commons", dir) } } }.awaitAll().filterNotNull() }
        val pages = runCatching { search(query) }.onFailure { if (it is CancellationException) throw it }
        val seen = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        val own = pages.getOrDefault(emptyList()).map { h -> async { quiet {
            val (page, img) = get(h.url) { c ->
                if ("html" !in c.contentType.orEmpty().lowercase()) error("not_html")
                c.url to mainPicture(capped(c.inputStream).toString(Charsets.UTF_8))
            }
            img?.let { URL(page, it).toString() }?.takeIf(seen::add)?.let { save(it, h.title, page.host.removePrefix("www."), dir) }
        } } }.awaitAll().filterNotNull()
        val all = (own + archive.await()).take(PICTURES)
        if (all.isEmpty()) pages.getOrThrow()
        all
    }

    /** Неудача одной картинки остальным не мешает; остановленный ход останавливается. */
    private suspend fun <T> quiet(f: suspend () -> T?): T? =
        try { withTimeoutOrNull(PICTURE_MS) { f() } } catch (e: CancellationException) { throw e } catch (e: Exception) { null }

    /** Скачать картинку в [dir]. Мелочь и логотипы (почти вся площадь одного цвета) не берём: null. */
    private suspend fun save(src: String, title: String, site: String, dir: File): Picture? {
        val bytes = get(src) { c ->
            if (c.contentType.orEmpty().lowercase().substringBefore(';').trim() !in PICTURE_TYPES) error("not_picture")
            capped(c.inputStream, PICTURE_BYTES + 1)
        }
        if (bytes.size > PICTURE_BYTES) return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        val side = minOf(o.outWidth, o.outHeight)
        if (side < PICTURE_SIDE) return null
        val small = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = Integer.highestOneBit(maxOf(1, side / 48)) }) ?: return null
        val px = IntArray(small.width * small.height).also { small.getPixels(it, 0, small.width, 0, 0, small.width, small.height) }
        if (flat(px)) return null
        val f = File(dir.apply { mkdirs() }, "web-" + java.util.UUID.randomUUID() + ".jpg")
        f.writeBytes(bytes)
        return Picture(f, title, site)
    }

    /** Больше половины точек почти одного цвета: это логотип или заглушка, а не фото. */
    internal fun flat(px: IntArray): Boolean =
        px.isNotEmpty() && px.asList().groupingBy { (it shr 20 and 0xf) * 256 + (it shr 12 and 0xf) * 16 + (it shr 4 and 0xf) }.eachCount().values.max() * 2 > px.size

    /** Фото из Викисклада по запросу: уменьшенная копия и название. Ключ не нужен. */
    private suspend fun commons(query: String): List<Hit> {
        // Архив бывает перегружен и отвечает «занят»: через секунду обычно уже отвечает.
        repeat(2) { val s = askCommons(query); if ("\"error\"" !in s.take(40)) return parseCommons(s); delay(1200) }
        return emptyList()
    }

    private suspend fun askCommons(query: String): String = get("https://commons.wikimedia.org/w/api.php?action=query&format=json&generator=search&gsrnamespace=6" +
        "&gsrlimit=$PICTURES&prop=imageinfo&iiprop=url&iiurlwidth=1280&gsrsearch=" + URLEncoder.encode("filetype:bitmap $query", "UTF-8")) { c -> capped(c.inputStream).toString(Charsets.UTF_8) }

    internal fun parseCommons(s: String): List<Hit> = runCatching {
        Json.parseToJsonElement(s).jsonObject["query"]!!.jsonObject["pages"]!!.jsonObject.values.map { it.jsonObject }
            .sortedBy { it["index"]?.jsonPrimitive?.intOrNull ?: Int.MAX_VALUE }
            .mapNotNull { o ->
                val i = o["imageinfo"]?.jsonArray?.firstOrNull()?.jsonObject ?: return@mapNotNull null
                val url = i["thumburl"]?.jsonPrimitive?.contentOrNull ?: i["url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                Hit(o["title"]?.jsonPrimitive?.contentOrNull.orEmpty().substringAfter(':').substringBeforeLast('.').replace('_', ' '), url, "")
            }
    }.getOrDefault(emptyList())

    private const val PICTURES = 6
    private const val PICTURE_MS = 15_000L
    private const val PICTURE_BYTES = 8_000_000
    private const val PICTURE_SIDE = 200
    private val PICTURE_TYPES = setOf("image/jpeg", "image/jpg", "image/png", "image/webp")
    private val META = Regex("<meta\\b[^>]{0,3000}>", RegexOption.IGNORE_CASE)
    private val META_NAME = Regex("""\b(?:property|name)\s*=\s*["']?(og:image(?::secure_url|:url)?|twitter:image(?::src)?)["'\s/>]""", RegexOption.IGNORE_CASE)
    private val META_CONTENT = Regex("""\bcontent\s*=\s*(?:"([^"]*)"|'([^']*)')""", RegexOption.IGNORE_CASE)

    /** Адрес главной картинки страницы или null. Порядок атрибутов в теге у сайтов разный. */
    internal fun mainPicture(html: String): String? = META.findAll(html).firstNotNullOfOrNull { m ->
        if (META_NAME.find(m.value) == null) null
        else META_CONTENT.find(m.value)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }?.let { unescape(it).trim() }?.ifEmpty { null }
    }

    /** Обычный https-запрос наружу. */
    private suspend fun <T> get(url: String, read: (HttpURLConnection) -> T): T = withContext(Dispatchers.IO) {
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
                // Викисклад просит программы называть себя, а не притворяться браузером.
                c.setRequestProperty("User-Agent", if (u.host.endsWith(".wikimedia.org")) "ValetAssistant/1.0 (Android)" else UA)
                c.setRequestProperty("Accept-Language", if (app.valet.assistant.isRu) "ru,en;q=0.8" else "en-US,en;q=0.9")
                val code = c.responseCode
                if (code in 300..399) { u = URL(u, c.getHeaderField("Location") ?: error("http $code")); return@repeat }
                if (code != 200) error("http $code")
                return@withContext read(c)
            } finally { stop.cancel(); c.disconnect() }
        }
        error("too_many_redirects")
    }

    private fun capped(s: InputStream, limit: Int = PAGE_BYTES): ByteArray = s.use {
        val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(16_384)
        // Общий предел времени: сервер, который цедит по байту, не должен держать ход минутами.
        val until = System.nanoTime() + 20_000_000_000L
        while (out.size() < limit && System.nanoTime() < until) { val n = it.read(buf); if (n < 0) break; out.write(buf, 0, n) }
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
