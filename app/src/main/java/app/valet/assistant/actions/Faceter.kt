package app.valet.assistant.actions

import app.valet.assistant.R
import app.valet.assistant.brain.CheckResult
import app.valet.assistant.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.SSLException

/** Подключение к камерам Faceter: адрес сервера команд (MCP, `https://…`) и ключ доступа. */
data class FaceterLink(val url: String, val key: String)

/**
 * Камеры Faceter: список, события, снимки, клипы, баланс, поворот. Ходим к серверу напрямую, ключом из защищённого
 * хранилища. Картинки качаем по временным ссылкам без ключа и показываем человеку; нейросети уходят только слова.
 */
object Faceter {
    data class Cam(val id: String, val title: String, val online: Boolean, val place: String, val page: String?)
    class Refused(val code: Int) : Exception("http $code")
    class Failed(message: String) : Exception(message)

    /** Отладочная сборка может ходить по http (проверка на заглушке); выпускная только по https. */
    var debuggable = false

    private val json = Json { ignoreUnknownKeys = true }

    fun okUrl(url: String) = url.startsWith("https://") || (debuggable && url.startsWith("http://"))

    /** Ответ сервера бывает обычным JSON или потоком событий: в потоке нужна последняя строка data. */
    internal fun payload(raw: String): String {
        val t = raw.trimStart()
        return if (t.startsWith("event:") || t.startsWith("data:")) t.lineSequence().filter { it.startsWith("data:") }.lastOrNull()?.removePrefix("data:")?.trim().orEmpty() else t
    }

    /** Разбор ответа на вызов команды: текст результата как объект JSON. */
    internal fun result(raw: String): JsonObject {
        val d = json.parseToJsonElement(payload(raw)).jsonObject
        (d["error"] as? JsonObject)?.let { throw Failed(it["message"]?.jsonPrimitive?.contentOrNull ?: "error") }
        val res = d["result"]?.jsonObject ?: throw Failed("empty")
        val text = (res["content"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.takeIf { c -> c["type"]?.jsonPrimitive?.contentOrNull == "text" }?.get("text")?.jsonPrimitive?.contentOrNull }.joinToString("")
        if (res["isError"]?.jsonPrimitive?.booleanOrNull == true) throw Failed(text.take(300))
        return runCatching { json.parseToJsonElement(text).jsonObject }.getOrElse { throw Failed(text.take(300)) }
    }

    /**
     * Вызов одной команды сервера. Ход остановили: чтение из сети отмену не слышит, поэтому рвём соединение.
     * [repeat] = false для команд, которые нельзя выполнить дважды (поворот): повторяем, только если сервер их точно не взял (429).
     */
    suspend fun call(l: FaceterLink, tool: String, args: JsonObject = JsonObject(emptyMap()), repeat: Boolean = true): JsonObject =
        // Связь моргнула или сервер занят: одна повторная попытка через секунду, прежде чем говорить человеку о сбое.
        try { once(l, tool, args, repeat) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
            if ((repeat && e is java.io.IOException) || (e is Refused && (e.code == 429 || (repeat && e.code >= 500)))) { kotlinx.coroutines.delay(1200); once(l, tool, args, repeat) } else throw e
        }

    private suspend fun once(l: FaceterLink, tool: String, args: JsonObject, repeat: Boolean): JsonObject = withContext(Dispatchers.IO) {
        if (!okUrl(l.url)) throw Failed("https")
        val c = URL(l.url).openConnection() as HttpURLConnection
        val stop = launch { try { awaitCancellation() } finally { c.disconnect() } }
        try {
            c.requestMethod = "POST"; c.connectTimeout = 10_000; c.readTimeout = 60_000; c.useCaches = false
            // Ключ уходит только на тот адрес, который ввёл человек: по чужим переадресациям не ходим.
            c.instanceFollowRedirects = false
            c.setRequestProperty("Authorization", "Bearer " + l.key)
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("Accept", "application/json, text/event-stream")
            c.setRequestProperty("MCP-Protocol-Version", "2025-06-18")
            c.doOutput = true
            val body = buildJsonObject {
                put("jsonrpc", "2.0"); put("id", 1); put("method", "tools/call")
                put("params", buildJsonObject { put("name", tool); put("arguments", args) })
            }.toString().toByteArray()
            // Без этого сама система при обрыве может молча отправить запрос ещё раз.
            if (!repeat) c.setFixedLengthStreamingMode(body.size)
            c.outputStream.use { it.write(body) }
            val code = c.responseCode
            if (code !in 200..299) throw Refused(code)
            result(c.inputStream.bufferedReader().use { r ->
                val sb = StringBuilder(); val buf = CharArray(8192)
                while (sb.length < MAX_ANSWER) { val k = r.read(buf); if (k < 0) break; sb.append(buf, 0, k) }
                sb.toString()
            })
        } finally { stop.cancel(); c.disconnect() }
    }

    private const val MAX_ANSWER = 2_000_000

    /** Что сказать человеку, когда сервер не ответил. */
    fun why(e: Throwable): String = when {
        e is Refused && (e.code == 401 || e.code == 403) -> tr(R.string.immich_check_auth)
        e is Refused && e.code == 404 -> tr(R.string.faceter_check_404)
        e is Refused && e.code == 429 -> tr(R.string.act_cam_busy)
        e is Refused -> tr(R.string.hermes_check_http, e.code)
        e is Failed && e.message == "https" -> tr(R.string.faceter_check_https)
        e is Failed -> tr(R.string.act_cam_failed)
        e is SSLException -> tr(R.string.hermes_check_tls)
        else -> tr(R.string.hermes_check_net)
    }

    /** Проверка адреса и ключа: сервер отвечает и отдаёт список камер. */
    suspend fun check(l: FaceterLink): CheckResult {
        if (!okUrl(l.url)) return CheckResult(false, tr(R.string.faceter_check_https))
        return try { CheckResult(true, tr(R.string.faceter_check_ok, load(l).size)) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { CheckResult(false, why(e)) }
    }

    @Volatile private var cached: Triple<String, Long, List<Cam>>? = null

    private suspend fun load(l: FaceterLink): List<Cam> {
        val list = cams(call(l, "get_cameras"))
        cached = Triple(l.url, System.currentTimeMillis(), list)
        return list
    }

    /** Список камер; пять минут держим в памяти, чтобы на каждый вопрос не ходить за ним заново. */
    suspend fun cameras(l: FaceterLink): List<Cam> =
        cached?.takeIf { it.first == l.url && System.currentTimeMillis() - it.second < 5 * 60_000 }?.third ?: load(l)

    fun forget() { cached = null }

    internal fun cams(d: JsonObject): List<Cam> {
        fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.contentOrNull
        fun titles(k: String) = (d[k] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.associate { it.s("id") to it.s("title") }
        val locations = titles("locations"); val rooms = titles("rooms")
        return (d["cameras"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { c ->
            Cam(c.s("id") ?: return@mapNotNull null, c.s("title").orEmpty().trim(), c["isOnline"]?.jsonPrimitive?.booleanOrNull == true,
                listOfNotNull(locations[c.s("locationId")], rooms[c.s("roomId")]).joinToString(", "), c.s("cameraUrl"))
        }
    }

    private fun norm(s: String) = s.lowercase().replace('ё', 'е').replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    /**
     * Камера по названию, как его сказал человек: точное название, иначе все слова запроса есть в названии или месте.
     * Одна камера в списке: нашли. Несколько: пусть нейросеть переспросит. Пусто: такой нет.
     */
    fun find(all: List<Cam>, name: String): List<Cam> {
        val q = norm(name)
        if (q.isEmpty()) return emptyList()
        all.filter { norm(it.title) == q }.takeIf { it.isNotEmpty() }?.let { return it }
        val words = q.split(' ').filter { it !in NOISE }
        if (words.isEmpty()) return emptyList()
        fun hit(text: String, w: String) = norm(text).split(' ').any { it == w || (w.length >= 3 && it.startsWith(w.take(maxOf(3, w.length - 2)))) }
        return all.filter { c -> words.all { w -> hit(c.title, w) } }.ifEmpty { all.filter { c -> words.all { w -> hit(c.title + " " + c.place, w) } } }
    }

    private val NOISE = setOf("камера", "камеру", "камеры", "камере", "camera", "cam", "the", "на", "в", "у", "с", "at", "in", "on")

    /** Картинка по временной ссылке сервера: без ключа, только https, не больше 12 МБ. Не скачалась, значит null. */
    suspend fun picture(url: String, file: File): String? = withContext(Dispatchers.IO) {
        if (!okUrl(url)) return@withContext null
        val c = URL(url).openConnection() as HttpURLConnection
        val stop = launch { try { awaitCancellation() } finally { c.disconnect() } }
        try {
            c.connectTimeout = 10_000; c.readTimeout = 30_000
            if (c.responseCode !in 200..299) return@withContext null
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".part")
            var total = 0L
            c.inputStream.use { i -> tmp.outputStream().use { o ->
                val buf = ByteArray(16_384)
                while (true) { val n = i.read(buf); if (n < 0) break; total += n; if (total > 12_000_000) { tmp.delete(); return@withContext null }; o.write(buf, 0, n) }
            } }
            if (total == 0L || !tmp.renameTo(file)) { tmp.delete(); null } else file.absolutePath
        } catch (e: java.io.IOException) { null } finally { stop.cancel(); c.disconnect() }
    }
}
