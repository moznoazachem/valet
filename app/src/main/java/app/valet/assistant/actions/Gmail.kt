package app.valet.assistant.actions

import app.valet.assistant.R
import app.valet.assistant.brain.CheckResult
import app.valet.assistant.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Подключение к почте Gmail: адрес и пароль приложения (не обычный пароль Google). */
data class GmailLink(val user: String, val pass: String)

/**
 * Почта Gmail: поиск писем и чтение одного письма. Ходим прямо в Gmail по защищённому соединению (IMAP),
 * пароль приложения лежит в защищённом хранилище. Ящик открываем только для чтения: ничего не отправляем,
 * не удаляем и не помечаем прочитанным.
 */
object Gmail {
    data class Head(val id: Long, val from: String, val to: String, val subject: String, val at: ZonedDateTime?, val unread: Boolean,
        /** Для ответа: номер письма, цепочка до него и адрес для ответа, если отправитель просит отвечать на другой. */
        val msgId: String = "", val refs: String = "", val replyTo: String = "")
    data class Letter(val head: Head, val text: String, val files: List<String>, val cut: Boolean)
    data class Found(val heads: List<Head>, val total: Int)

    /** Gmail не принял адрес или пароль. */
    class Refused(message: String) : Exception(message)
    class Failed(message: String) : Exception(message)

    private const val HOST = "imap.gmail.com"
    private const val PORT = 993
    /** Сколько байт письма читаем: текст почти всегда в начале, вложения идут после него. */
    private const val PART = 300_000
    private const val MAX_LITERAL = 2_000_000
    private val L1 = Charsets.ISO_8859_1
    private const val SEARCH = "* SEARCH"
    private const val MAX_SEARCH = 24_000_000

    fun okUser(user: String) = Regex("""[^\s@"\\]+@[^\s@"\\]+\.[^\s@"\\]+""").matches(user)
    /** Пароль приложения Google показывает четырьмя группами через пробел: пробелы не нужны. */
    fun cleanPass(pass: String) = pass.filterNot { it.isWhitespace() }

    internal class Line(val text: String, val lits: List<ByteArray>)

    /** Один разговор с сервером. Ответы читаем байтами: внутри бывают куски заданной длины ({123}), их кладём отдельно. */
    private class Session(sock: Socket) {
        private val inp = BufferedInputStream(sock.getInputStream(), 16_384)
        private val out: OutputStream = sock.getOutputStream()
        private var n = 0

        private fun raw(): String {
            val b = ByteArrayOutputStream(256)
            while (true) {
                val c = inp.read()
                if (c < 0) throw IOException("closed")
                if (c == '\n'.code) break
                // Список найденных писем приходит одной строкой: в большом ящике это сотни тысяч номеров.
                if (b.size() == 1_000_000 && !String(b.toByteArray(), 0, SEARCH.length, L1).equals(SEARCH) || b.size() > MAX_SEARCH) throw IOException("long line")
                b.write(c)
            }
            return String(b.toByteArray(), L1).trimEnd('\r')
        }

        fun line(): Line {
            val sb = StringBuilder(); val lits = ArrayList<ByteArray>()
            while (true) {
                val s = raw()
                val m = LITERAL.find(s)
                if (m == null) { sb.append(s); return Line(sb.toString(), lits) }
                val k = m.groupValues[1].toInt()
                if (k > MAX_LITERAL) throw IOException("big literal")
                val buf = ByteArray(k); var got = 0
                while (got < k) { val r = inp.read(buf, got, k - got); if (r < 0) throw IOException("closed"); got += r }
                sb.append(s, 0, m.range.first).append(MARK); lits += buf
            }
        }

        private fun send(s: String) { out.write((s + "\r\n").toByteArray(L1)); out.flush() }

        /** Команда и её ответы до итоговой строки. Текст с любыми знаками передаём отдельным куском после приглашения «+». */
        fun cmd(text: String, literal: ByteArray? = null): List<Line> {
            val tag = "v${++n}"
            send("$tag $text" + if (literal != null) " {${literal.size}}" else "")
            val got = ArrayList<Line>()
            var sent = literal == null
            while (true) {
                val r = line()
                if (!sent && r.text.startsWith("+")) { out.write(literal!!); send(""); sent = true; continue }
                if (r.text.startsWith("$tag ")) {
                    if (!r.text.startsWith("$tag OK")) throw Failed(r.text.removePrefix("$tag ").take(200))
                    return got
                }
                got += r
            }
        }
    }

    internal const val MARK = '\u0000'
    private val LITERAL = Regex("""\{(\d+)\}$""")
    private fun quoted(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    /** Вход, ящик «Вся почта» только для чтения, работа, выход. Ход остановили: рвём соединение, чтение отмену не слышит. */
    private suspend fun <T> session(l: GmailLink, work: (Session) -> T): T = withContext(Dispatchers.IO) {
        if (!okUser(l.user) || l.pass.any { it == '\r' || it == '\n' }) throw Refused("address")
        val plain = Socket()
        val stop = launch { try { awaitCancellation() } finally { runCatching { plain.close() } } }
        try {
            plain.connect(InetSocketAddress(HOST, PORT), 10_000)
            plain.soTimeout = 30_000
            val sock = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(plain, HOST, PORT, true) as SSLSocket
            try {
                // Пароль уходит только настоящему Gmail: сверяем имя в сертификате сервера.
                sock.sslParameters = sock.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                sock.startHandshake()
                val s = Session(sock)
                s.line()
                try { s.cmd("LOGIN ${quoted(l.user)} ${quoted(l.pass)}") } catch (e: Failed) { throw Refused(e.message.orEmpty()) }
                val all = s.cmd("LIST \"\" \"*\"").firstNotNullOfOrNull { box(it) } ?: "INBOX"
                try { s.cmd("EXAMINE $all") } catch (e: Failed) { s.cmd("EXAMINE INBOX") }
                val res = work(s)
                runCatching { s.cmd("LOGOUT") }
                res
            } finally { runCatching { sock.close() } }
        } finally { stop.cancel(); runCatching { plain.close() } }
    }

    private val LIST = Regex("""^\* LIST \(([^)]*)\) (?:"[^"]*"|NIL) (.+)$""")
    /** Название ящика «Вся почта» в том виде, как его прислал сервер: оно зависит от языка аккаунта. */
    internal fun box(l: Line): String? {
        if (l.lits.isNotEmpty()) return null
        val m = LIST.find(l.text) ?: return null
        return m.groupValues[2].trim().takeIf { m.groupValues[1].split(' ').any { f -> f.equals("\\All", true) } && !it.contains(MARK) }
    }

    private val UID = Regex("""\bUID (\d+)""")
    private val FLAGS = Regex("""\bFLAGS \(([^)]*)\)""")
    private val DATE = Regex("""\bINTERNALDATE "([^"]+)"""")
    private val STAMP = DateTimeFormatter.ofPattern("d-MMM-yyyy HH:mm:ss Z", Locale.US)

    internal fun head(l: Line): Head? {
        if (!l.text.contains(" FETCH (")) return null
        val id = UID.find(l.text)?.groupValues?.get(1)?.toLongOrNull() ?: return null
        val h = Mime.headers(String(l.lits.firstOrNull() ?: return null, L1))
        return Head(id, Mime.words(h["from"].orEmpty()), Mime.words(h["to"].orEmpty()), Mime.words(h["subject"].orEmpty()),
            DATE.find(l.text)?.groupValues?.get(1)?.trim()?.let { runCatching { ZonedDateTime.parse(it, STAMP) }.getOrNull() },
            FLAGS.find(l.text)?.groupValues?.get(1)?.contains("\\Seen") != true,
            h["message-id"].orEmpty().trim(), h["references"].orEmpty().trim(), Mime.words(h["reply-to"].orEmpty()))
    }

    /** Самые свежие номера из ответа на поиск (по возрастанию) и сколько всего нашлось. Идём по строке без разбивки: номеров бывает очень много. */
    internal fun newest(lines: List<String>, limit: Int): Pair<List<Long>, Int> {
        val top = java.util.PriorityQueue<Long>()
        var total = 0
        for (t in lines) {
            if (!t.startsWith(SEARCH)) continue
            var n = -1L
            for (i in SEARCH.length..t.length) {
                val c = if (i < t.length) t[i] else ' '
                if (c in '0'..'9') n = maxOf(n, 0L) * 10 + (c - '0')
                else if (n >= 0) { total++; top.add(n); if (top.size > limit) top.poll(); n = -1L }
            }
        }
        return top.sorted() to total
    }

    /** Поиск словами и условиями Gmail (from:, subject:, newer_than:7d, is:unread). Сначала свежие. */
    suspend fun search(l: GmailLink, query: String, limit: Int = 15): Found = session(l) { s ->
        val (take, total) = newest(s.cmd("UID SEARCH CHARSET UTF-8 X-GM-RAW", query.toByteArray(Charsets.UTF_8)).map { it.text }, limit)
        if (take.isEmpty()) Found(emptyList(), 0) else {
            val heads = s.cmd("UID FETCH ${take.joinToString(",")} (UID FLAGS INTERNALDATE BODY.PEEK[HEADER.FIELDS (FROM TO SUBJECT)])").mapNotNull { head(it) }
            Found(heads.sortedByDescending { it.id }, total)
        }
    }

    /** Одно письмо по номеру из поиска: заголовки, текст и названия вложений. Нет такого: null. */
    suspend fun read(l: GmailLink, id: Long): Letter? = session(l) { s ->
        val line = s.cmd("UID FETCH $id (UID FLAGS INTERNALDATE BODY.PEEK[]<0.$PART>)").firstOrNull { it.text.contains(" FETCH (") && it.lits.isNotEmpty() }
        line?.let { head(it) }?.let { h ->
            val raw = line.lits[0]
            val m = Mime.letter(String(raw, L1))
            Letter(h, m.text, m.files, raw.size >= PART)
        }
    }

    private val ADDRESS = Regex("""[^\s@"\\<>,;]+@[^\s@"\\<>,;]+\.[^\s@"\\<>,;]+""")
    /** Адрес из строки вида «Имя <a@b.c>». */
    fun address(s: String): String? = ADDRESS.find(s.substringAfterLast('<'))?.value ?: ADDRESS.find(s)?.value
    /** Имя из строки вида «Имя <a@b.c>»; имени нет, тогда адрес. */
    fun name(s: String): String = s.substringBefore('<').trim().trim('"').ifEmpty { address(s) ?: s.trim() }

    private const val SMTP = "smtp.gmail.com"
    private const val MAX_FILES = 20_000_000L

    private fun b64(b: ByteArray) = java.util.Base64.getEncoder().encodeToString(b)
    /** Заголовок с любыми буквами: кусками =?UTF-8?B?…?=, чтобы строка не вышла длинной и буква не разорвалась. */
    internal fun header(s: String): String {
        if (s.all { it.code in 32..126 }) return s
        val out = ArrayList<String>(); val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i); val ch = String(Character.toChars(cp))
            if ((sb.toString() + ch).toByteArray(Charsets.UTF_8).size > 39) { out += sb.toString(); sb.setLength(0) }
            sb.append(ch); i += ch.length
        }
        if (sb.isNotEmpty()) out += sb.toString()
        return out.joinToString("\r\n ") { "=?UTF-8?B?" + b64(it.toByteArray(Charsets.UTF_8)) + "?=" }
    }
    private fun clean(s: String) = s.replace(Regex("[\\r\\n]+"), " ").trim()

    /**
     * Отправить письмо от имени человека. Вызывается только по его нажатию «Отправить», нейросеть сюда не дотягивается.
     * [files]: файл и его название. Письмо появляется в «Отправленных» Gmail само.
     */
    suspend fun send(l: GmailLink, to: String, subject: String, text: String, replyTo: String = "", refs: String = "", files: List<Pair<java.io.File, String>> = emptyList()) = withContext(Dispatchers.IO) {
        val rcpt = address(to) ?: throw Failed("address")
        if (!okUser(l.user) || l.pass.any { it == '\r' || it == '\n' }) throw Refused("address")
        if (files.sumOf { it.first.length() } > MAX_FILES) throw Failed("big")
        val plain = Socket()
        val stop = launch { try { awaitCancellation() } finally { runCatching { plain.close() } } }
        try {
            plain.connect(InetSocketAddress(SMTP, 465), 10_000)
            plain.soTimeout = 60_000
            val sock = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(plain, SMTP, 465, true) as SSLSocket
            try {
                sock.sslParameters = sock.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                sock.startHandshake()
                val inp = sock.getInputStream().bufferedReader(L1); val out = java.io.BufferedOutputStream(sock.getOutputStream(), 32_768)
                fun put(s: String) { out.write((s + "\r\n").toByteArray(L1)) }
                // Ответ сервера: строки «250-…» продолжаются, строка «250 …» последняя.
                fun reply(ok: Char, auth: Boolean = false) {
                    out.flush()
                    while (true) {
                        val s = inp.readLine() ?: throw IOException("closed")
                        if (s.length >= 4 && s[3] == '-') continue
                        if (s.isEmpty() || s[0] != ok) { if (auth) throw Refused(s.take(120)) else throw Failed(s.take(200)) }
                        return
                    }
                }
                reply('2')
                put("EHLO valet"); reply('2')
                put("AUTH PLAIN " + b64(("\u0000" + l.user + "\u0000" + l.pass).toByteArray(Charsets.UTF_8))); reply('2', auth = true)
                put("MAIL FROM:<${l.user}>"); reply('2')
                put("RCPT TO:<$rcpt>"); reply('2')
                put("DATA"); reply('3')
                val boundary = "valet-" + java.util.UUID.randomUUID()
                put("From: <${l.user}>")
                put("To: <$rcpt>")
                put("Subject: " + header(clean(subject)))
                put("Date: " + DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now()))
                put("Message-ID: <" + java.util.UUID.randomUUID() + "@" + l.user.substringAfter('@') + ">")
                if (MSGID.matches(replyTo)) { put("In-Reply-To: $replyTo"); put("References: " + (MSGID.findAll(refs).map { it.value }.toList().takeLast(8) + replyTo).distinct().joinToString("\r\n ")) }
                put("MIME-Version: 1.0")
                // Всё содержимое идёт в base64: в нём нет строк с точкой в начале, которые почтовый сервер понял бы как конец письма.
                fun body(bytes: java.io.InputStream) {
                    val buf = ByteArray(57 * 200)
                    while (true) {
                        var n = 0
                        while (n < buf.size) { val r = bytes.read(buf, n, buf.size - n); if (r < 0) break; n += r }
                        if (n == 0) break
                        var o = 0
                        while (o < n) { val k = minOf(57, n - o); put(b64(buf.copyOfRange(o, o + k))); o += k }
                        if (n < buf.size) break
                    }
                }
                val textBytes = text.replace("\r\n", "\n").replace("\n", "\r\n").toByteArray(Charsets.UTF_8)
                if (files.isEmpty()) {
                    put("Content-Type: text/plain; charset=UTF-8"); put("Content-Transfer-Encoding: base64"); put("")
                    body(textBytes.inputStream())
                } else {
                    put("Content-Type: multipart/mixed; boundary=\"$boundary\""); put("")
                    put("--$boundary"); put("Content-Type: text/plain; charset=UTF-8"); put("Content-Transfer-Encoding: base64"); put("")
                    body(textBytes.inputStream())
                    for ((f, name) in files) {
                        val n = clean(name).ifEmpty { "file" }
                        val type = runCatching { java.net.URLConnection.guessContentTypeFromName(n) }.getOrNull() ?: "application/octet-stream"
                        put("--$boundary")
                        put("Content-Type: $type; name=\"" + header(n.replace("\"", "'")) + "\"")
                        put("Content-Disposition: attachment; filename*=UTF-8''" + java.net.URLEncoder.encode(n, "UTF-8").replace("+", "%20"))
                        put("Content-Transfer-Encoding: base64"); put("")
                        f.inputStream().use { body(it) }
                    }
                    put("--$boundary--")
                }
                put("."); reply('2')
                runCatching { put("QUIT"); out.flush() }
                Unit
            } finally { runCatching { sock.close() } }
        } finally { stop.cancel(); runCatching { plain.close() } }
    }
    private val MSGID = Regex("""<[^<>\s]{1,300}>""")

    fun why(e: Throwable): String = when (e) {
        is Refused -> tr(if (e.message == "address") R.string.gmail_check_addr else R.string.gmail_check_auth)
        is Failed -> tr(when (e.message) { "address" -> R.string.mail_bad_to; "big" -> R.string.mail_big; else -> R.string.act_mail_failed_query })
        is SSLException -> tr(R.string.hermes_check_tls)
        else -> tr(R.string.gmail_check_net)
    }

    /** Проверка адреса и пароля: Gmail пускает и открывает ящик. */
    suspend fun check(l: GmailLink): CheckResult =
        try { session(l) { }; CheckResult(true, tr(R.string.immich_check_ok_plain)) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { CheckResult(false, why(e)) }
}
