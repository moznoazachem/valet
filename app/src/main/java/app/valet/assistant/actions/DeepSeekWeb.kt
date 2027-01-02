package app.valet.assistant.actions

import app.valet.assistant.App
import app.valet.assistant.core.Brains
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL

/**
 * Интернет для нейросети через DeepSeek ([WebSearch.DEEPSEEK_API]): Search и Fetch API под тем же ключом, что и мозг.
 * Сервис ищет и читает страницы сам — телефону приходят готовые JSON и Markdown, чужой HTML не разбирается.
 * Оплачено по числу успешных запросов; пустая выдача и ошибки не тарифицируются.
 */
object DeepSeekWeb {
    private val json = Json { ignoreUnknownKeys = true }

    /** Несколько результатов: заголовок, адрес и резюме страницы (600–800 знаков) — его и читает модель. */
    suspend fun search(query: String): List<Web.Hit> =
        call("search", buildJsonObject { put("query", query); put("count", RESULTS) }).let { parseHits(it.toString()) }

    /** Страница текстом в Markdown, не длиннее [Web.PAGE_CHARS]. */
    suspend fun read(url: String, limit: Int = Web.PAGE_CHARS): String = call("fetch", buildJsonObject { put("url", url) }).let { parsePage(it.toString(), limit) }

    /** Сервис — тот же адрес, что у мозга, тем же ключом; нет ключа — мозг не подключён, поиска тоже нет. */
    private fun tools() = Brains.api.url.trimEnd('/').let { if (it.endsWith("/v1")) it.dropLast(3) else it } + "/v1/tools"
    private fun key() = App.instance.storedKey(Brains.API) ?: throw Refused(401)

    /** Не 200 — исключение с кодом: ход честно скажет «поиск не сработал», в запасной путь не откатываемся. */
    private suspend fun call(tool: String, body: JsonObject): JsonObject = withContext(Dispatchers.IO) {
        val c = URL("${tools()}/$tool").openConnection() as HttpURLConnection
        // Ход остановили: блокирующее чтение отмену не слышит, поэтому рвём соединение.
        val stop = launch { try { awaitCancellation() } finally { c.disconnect() } }
        try {
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 8_000; c.readTimeout = 15_000
            c.setRequestProperty("Authorization", "Bearer ${key()}"); c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            if (c.responseCode != 200) throw Refused(c.responseCode)
            json.parseToJsonElement(c.inputStream.bufferedReader().readText()).jsonObject
        } finally { stop.cancel(); c.disconnect() }
    }

    class Refused(code: Int) : Exception("http $code")

    /** results: адрес обязателен; текст — резюме страницы, нет его — короткое описание. */
    internal fun parseHits(s: String): List<Web.Hit> = runCatching {
        ((json.parseToJsonElement(s) as? JsonObject)?.get("results") as? JsonArray).orEmpty().mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val url = o.text("url") ?: return@mapNotNull null
            Web.Hit(o.text("title").orEmpty(), url, o.text("summary")?.takeIf { it.isNotBlank() } ?: o.text("snippet").orEmpty())
        }
    }.getOrDefault(emptyList())

    /** Заголовок страницы — заголовком Markdown, дальше текст страницы. */
    internal fun parsePage(s: String, limit: Int = Web.PAGE_CHARS): String = runCatching {
        val o = json.parseToJsonElement(s) as? JsonObject
        listOfNotNull(o.text("title")?.takeIf { it.isNotBlank() }?.let { "# $it" }, o.text("content")).joinToString("\n\n")
    }.getOrDefault("").take(limit)

    private fun JsonObject?.text(k: String): String? = (this?.get(k) as? JsonPrimitive)?.contentOrNull
    private const val RESULTS = 6
}
