package app.valet.assistant.actions

import java.nio.charset.Charset
import java.util.Base64

/**
 * Разбор письма: заголовки, текст и названия вложений. Письмо держим строкой, где один знак равен одному байту
 * (ISO-8859-1), и переводим в нужную кодировку только готовый кусок. Письмо может быть обрезано: читаем, что есть.
 */
object Mime {
    data class Letter(val text: String, val files: List<String>)

    private val L1 = Charsets.ISO_8859_1

    private fun charset(name: String?) = runCatching { Charset.forName(name!!.trim().trim('"')) }.getOrDefault(Charsets.UTF_8)
    /** Знаки не из ASCII прямо в заголовке: это почти всегда UTF-8. */
    private fun utf(s: String) = if (s.any { it.code > 127 }) String(s.toByteArray(L1), Charsets.UTF_8) else s

    /** Заголовки до первой пустой строки: имя строчными буквами, перенесённые строки склеены. Берём первое вхождение. */
    fun headers(raw: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        var name: String? = null
        val value = StringBuilder()
        fun flush() { name?.let { out.putIfAbsent(it, value.toString().trim()) }; name = null; value.setLength(0) }
        for (line in raw.lineSequence()) {
            val l = line.trimEnd('\r')
            if (l.isEmpty()) break
            if (l[0] == ' ' || l[0] == '\t') { if (name != null) value.append(' ').append(l.trim()); continue }
            flush()
            val i = l.indexOf(':')
            if (i > 0) { name = l.substring(0, i).trim().lowercase(); value.append(l.substring(i + 1).trim()) }
        }
        flush()
        return out
    }

    private val WORD = Regex("""=\?([^?\s]+)\?([bBqQ])\?([^?]*)\?=""")
    private val BETWEEN = Regex("""(\?=)\s+(=\?)""")

    /** Заголовок, как его видит человек: куски вида =?UTF-8?B?…?= раскодированы. */
    fun words(value: String): String {
        if (!value.contains("=?")) return utf(value)
        return WORD.replace(BETWEEN.replace(value, "$1$2")) { m ->
            val cs = charset(m.groupValues[1].substringBefore('*'))
            val body = m.groupValues[3]
            runCatching {
                if (m.groupValues[2].lowercase() == "b") String(Base64.getMimeDecoder().decode(body), cs)
                else String(qp(body.replace('_', ' ')).toByteArray(L1), cs)
            }.getOrDefault(m.value)
        }
    }

    /** Quoted-printable: =D0=9F в байты, мягкие переносы строк убраны. */
    internal fun qp(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c != '=') { sb.append(c); i++; continue }
            if (i + 1 < s.length && s[i + 1] == '\n') { i += 2; continue }
            if (i + 2 < s.length && s[i + 1] == '\r' && s[i + 2] == '\n') { i += 3; continue }
            val hex = if (i + 2 < s.length) s.substring(i + 1, i + 3).toIntOrNull(16) else null
            if (hex != null) { sb.append(hex.toChar()); i += 3 } else { sb.append(c); i++ }
        }
        return sb.toString()
    }

    // Письмо чужое: значения в кавычках разбираем без возвратов и только в начале заголовка, чтобы огромная строка не подвесила разбор.
    private val PARAM = Regex("""(?i);\s*([a-z0-9*_-]+)\s*=\s*(?:"((?:[^"\\]++|\\.)*+)"|([^;\s]*))""")
    private fun params(header: String?): Map<String, String> =
        if (header == null) emptyMap() else PARAM.findAll(header.take(4000)).associate { it.groupValues[1].lowercase() to (it.groupValues[2].ifEmpty { it.groupValues[3] }) }

    /** Название вложения: обычное, закодированное куском =?…?= или по правилу name*=UTF-8''%D0%9F. */
    private fun fileName(h: Map<String, String>): String? {
        val p = params(h["content-disposition"]) + params(h["content-type"]).filterKeys { it.startsWith("name") }
        p["filename*"]?.let { v -> return ext(v) }
        p["name*"]?.let { v -> return ext(v) }
        // Длинное название, разрезанное на части: filename*0*=, filename*1*=.
        (0..9).mapNotNull { i -> p["filename*$i*"] ?: p["filename*$i"] }.takeIf { it.isNotEmpty() }?.let { return ext(it.joinToString("")) }
        return (p["filename"] ?: p["name"])?.let { words(it) }?.trim()?.ifEmpty { null }
    }

    private fun ext(v: String): String {
        val parts = v.split("'")
        if (parts.size < 3) return words(v)
        val bytes = java.io.ByteArrayOutputStream()
        val s = parts.drop(2).joinToString("'")
        var i = 0
        while (i < s.length) {
            val hex = if (s[i] == '%' && i + 2 < s.length) s.substring(i + 1, i + 3).toIntOrNull(16) else null
            if (hex != null) { bytes.write(hex); i += 3 } else { bytes.write(s[i].code); i++ }
        }
        return String(bytes.toByteArray(), charset(parts[0]))
    }

    private fun body(raw: String): String {
        val a = raw.indexOf("\r\n\r\n"); val b = raw.indexOf("\n\n")
        return when { a >= 0 && (b < 0 || a <= b) -> raw.substring(a + 4); b >= 0 -> raw.substring(b + 2); else -> "" }
    }

    private fun decoded(h: Map<String, String>, body: String): String {
        val cs = charset(params(h["content-type"])["charset"])
        val bytes = when (h["content-transfer-encoding"]?.trim()?.lowercase()) {
            "base64" -> {
                // Обрезанное письмо: берём целые четвёрки знаков, остаток отбрасываем.
                val clean = body.filter { it.isLetterOrDigit() || it == '+' || it == '/' }
                // Знаки «=» в конце уже отброшены, декодер обходится без них. Лишний одиночный знак (письмо обрезано) убираем.
                runCatching { Base64.getDecoder().decode(if (clean.length % 4 == 1) clean.dropLast(1) else clean) }.getOrDefault(ByteArray(0))
            }
            "quoted-printable" -> qp(body).toByteArray(L1)
            else -> body.toByteArray(L1)
        }
        return String(bytes, cs)
    }

    private class Found { var plain: String? = null; var html: String? = null; val files = ArrayList<String>() }

    private fun walk(raw: String, f: Found, depth: Int) {
        val h = headers(raw)
        val type = h["content-type"]?.substringBefore(';')?.trim()?.lowercase() ?: "text/plain"
        if (type.startsWith("multipart/") && depth < 8) {
            val boundary = params(h["content-type"])["boundary"] ?: return
            val parts = body(raw).split("--$boundary")
            // Первый кусок до первой границы пустой, последний после закрывающей границы начинается с «--».
            parts.drop(1).forEach { p -> if (!p.startsWith("--")) walk(p.trimStart('\r', '\n'), f, depth + 1) }
            return
        }
        val name = fileName(h)
        val attached = h["content-disposition"]?.trim()?.lowercase()?.startsWith("attachment") == true
        when {
            name != null && (attached || !type.startsWith("text/")) -> f.files += name
            attached -> Unit
            type == "text/plain" && f.plain == null -> f.plain = decoded(h, body(raw))
            type == "text/html" && f.html == null -> f.html = decoded(h, body(raw))
            type == "message/rfc822" && depth < 8 -> walk(body(raw), f, depth + 1)
        }
    }

    /** Текст письма и названия вложений. Есть обычный текст, берём его; иначе текст из страницы без разметки. */
    fun letter(raw: String): Letter {
        val f = Found()
        walk(raw, f, 0)
        val text = f.plain?.takeIf { it.isNotBlank() } ?: f.html?.let { plain(it) }.orEmpty()
        return Letter(tidy(text), f.files.distinct())
    }

    /**
     * Убирает из страницы письма стили, скрипты, заголовок и комментарии. Делается простым поиском, а не выражением:
     * письмо чужое, и на тысячах незакрытых тегов выражение работало бы минутами. Незакрытый блок срезается до конца.
     */
    private fun drop(html: String): String {
        var s = html
        for ((a, b) in listOf("<style" to "</style", "<script" to "</script", "<head" to "</head", "<title" to "</title", "<!--" to "-->")) {
            val sb = StringBuilder(s.length)
            var i = 0
            while (true) {
                val st = s.indexOf(a, i, ignoreCase = true)
                if (st < 0) { sb.append(s, i, s.length); break }
                // «<head» не должен съесть «<header»: после имени тега идёт не буква.
                if (b != "-->" && s.getOrNull(st + a.length)?.isLetterOrDigit() == true) { sb.append(s, i, st + a.length); i = st + a.length; continue }
                sb.append(s, i, st).append(' ')
                val en = s.indexOf(b, st + a.length, ignoreCase = true)
                if (en < 0) break
                i = if (b == "-->") en + 3 else s.indexOf('>', en).let { if (it < 0) s.length else it + 1 }
            }
            s = sb.toString()
        }
        return s
    }
    private val BREAK = Regex("""(?i)<br\s*/?>|</(p|div|tr|li|h[1-6]|table|blockquote)\s*>""")
    private val CELL = Regex("""(?i)</t[dh]\s*>""")
    private val TAG = Regex("""<[^<>]*+>""")
    private val ENTITY = Regex("""&(#x?[0-9a-fA-F]+|[a-zA-Z]+);""")
    private val NAMED = mapOf("nbsp" to " ", "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "laquo" to "«", "raquo" to "»",
        "mdash" to "-", "ndash" to "-", "hellip" to "…", "copy" to "©", "zwnj" to "", "zwj" to "", "shy" to "")

    /** Страница письма как простой текст: без стилей, скриптов и тегов. */
    fun plain(html: String): String = ENTITY.replace(TAG.replace(CELL.replace(BREAK.replace(drop(html.take(400_000)), "\n"), " "), "")) { m ->
        val e = m.groupValues[1]
        when {
            e.startsWith("#x") || e.startsWith("#X") -> e.drop(2).toIntOrNull(16)?.takeIf { it in 1..0x10FFFF }?.let { String(Character.toChars(it)) } ?: ""
            e.startsWith("#") -> e.drop(1).toIntOrNull()?.takeIf { it in 1..0x10FFFF }?.let { String(Character.toChars(it)) } ?: ""
            else -> NAMED[e.lowercase()] ?: m.value
        }
    }

    private val SPACES = Regex("""[ \t\u00A0\u200B\u200C\u200D\uFEFF\u034F\u00AD]+""")
    private val BLANKS = Regex("""\n{3,}""")
    private fun tidy(s: String) = BLANKS.replace(s.replace("\r", "").lineSequence().joinToString("\n") { SPACES.replace(it, " ").trim() }, "\n\n").trim()
}
