package app.valet.assistant.actions

import android.content.Context
import app.valet.assistant.App
import app.valet.assistant.R
import app.valet.assistant.brain.ToolSpec
import app.valet.assistant.core.FeedItem
import app.valet.assistant.media.Attachments
import app.valet.assistant.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * Команды агента Faceter: только просмотр (камеры, события, снимки, клипы, баланс) и поворот камеры, всегда с вопросом.
 * Стирания карты, приглашений и смены настроек здесь нет совсем. Камеру нейросеть называет словами, номер находим сами.
 */
class CameraTools(
    private val context: Context,
    private val confirm: suspend (title: String, detail: String) -> Boolean,
    private val report: (FeedItem) -> Unit,
) {
    companion object {
        fun owns(fn: String) = fn.startsWith("cam_")

        private fun spec(name: String, desc: String, props: String, required: String = "") = ToolSpec(name, desc,
            """{"type":"object","properties":{$props}${if (required.isNotEmpty()) ""","required":[$required]""" else ""}}""")

        private const val CAM = """"camera":{"type":"string","description":"Camera name as the person said it, or the exact name from cam_list"}"""
        private const val WHEN = "local time YYYY-MM-DDTHH:MM"

        val specs = listOf(
            spec("cam_list", "List the person's Faceter cameras: name, place and whether each is online. Call it when the person asks which cameras there are or which are offline.", ""),
            spec("cam_view", "Show the latest frames from one or several cameras, up to 9 in one call. Several cameras: pass them all in one call, never one call per camera. The person sees the pictures in the conversation and can swipe through them; you do not see them, so do not describe them.",
                """"cameras":{"type":"array","items":{"type":"string"},"description":"Camera names as the person said them, or exact names from cam_list"}""", "\"cameras\""),
            spec("cam_snapshot", "Show a snapshot from the camera archive at a past moment. The person sees the picture; you do not.",
                """$CAM,"at":{"type":"string","description":"Moment, $WHEN"}""", "\"camera\",\"at\""),
            spec("cam_clip", "Get a video clip from the camera archive. The person gets a button that opens the clip.",
                """$CAM,"start":{"type":"string","description":"Clip start, $WHEN"},"minutes":{"type":"integer","description":"Clip length in minutes, 1 to 10; 1 by default"}""", "\"camera\",\"start\""),
            spec("cam_events", "Search camera events (motion, person, vehicle, face, license plate) in a period, newest first. Use it for questions like who came, was there motion, what happened. Without a period it covers the last 24 hours.",
                """"from":{"type":"string","description":"Period start, $WHEN or a day YYYY-MM-DD"},"to":{"type":"string","description":"Period end, $WHEN or a day YYYY-MM-DD, inclusive"},"camera":{"type":"string","description":"Camera name, only if the person asked about one camera"}"""),
            spec("cam_balance", "Read the balance of the person's Faceter account.", ""),
            spec("cam_move", "Turn a PTZ camera a little or zoom. The person is always asked first.",
                """$CAM,"direction":{"type":"string","enum":["left","right","up","down","zoom_in","zoom_out"]}""", "\"camera\",\"direction\""),
        )
    }

    private val zone get() = ZoneId.systemDefault()
    private fun res(ok: Boolean, b: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject { put("ok", ok); b() }.toString()
    private fun err(code: String, message: String) = res(false) { put("error", code); put("message", message) }
    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.contentOrNull?.trim()?.ifEmpty { null }
    private fun act(title: String, sub: String, button: String? = null, action: String? = null, state: String = "info") =
        report(FeedItem.Act(0, "🎥", title, sub, button, action, state))
    private fun status(text: String) = report(FeedItem.Steps(0, listOf(text), running = true))

    /** Ссылку от сервера открываем кнопкой, только если это обычный https-адрес. */
    private fun link(url: String?) = url?.takeIf { it.startsWith("https://") }?.let { "faceter:$it" }
    /** Снимок с подписью и ссылкой на камеру: в просмотре видно, что это за камера, и есть переход в приложение Faceter. */
    private fun pictures(items: List<Triple<String, String, String?>>) = report(FeedItem.Files(0, images = items.map { it.first },
        captions = items.associate { it.first to it.second }, links = items.mapNotNull { (p, _, u) -> u?.takeIf { it.startsWith("https://") }?.let { p to it } }.toMap()))

    private fun moment(s: String?, end: Boolean = false): ZonedDateTime? = s?.let { runCatching {
        if (it.length <= 10) LocalDate.parse(it).let { d -> if (end) d.plusDays(1).atStartOfDay(zone).minusSeconds(1) else d.atStartOfDay(zone) }
        else LocalDateTime.parse(it.take(16)).atZone(zone)
    }.getOrNull() }
    private fun iso(z: ZonedDateTime) = z.toOffsetDateTime().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
    private fun shown(z: ZonedDateTime) = Phone.dayHm(z.toInstant().toEpochMilli())
    private fun local(serverTime: String?) = serverTime?.let { runCatching { OffsetDateTime.parse(it).atZoneSameInstant(zone) }.getOrNull() }
    private fun file(tag: String) = File(Attachments.brainDir(context), "faceter_${tag.filter { it.isLetterOrDigit() }.take(40)}_${System.currentTimeMillis()}.jpg")

    private var lastFail: String? = null

    suspend fun call(fn: String, a: JsonObject): String {
        val l = App.instance.faceterLink() ?: return err("not_connected", "Faceter is not connected. The person connects it in Valet settings, on the Faceter agent page.")
        return try { run(l, fn, a) } catch (e: CancellationException) { throw e } catch (e: Exception) {
            val why = Faceter.why(e)
            // Одна и та же беда несколько раз подряд: карточку показываем один раз, а не стеной.
            val sub = if (e is Faceter.Failed) e.message.orEmpty().take(120) else why
            if (sub != lastFail) { lastFail = sub; act(tr(R.string.act_cam_failed), sub, state = "fail") }
            err("faceter_failed", if (e is Faceter.Failed) e.message.orEmpty() else why)
        }
    }

    /** Камера по словам человека: нашлась одна, иначе готовый ответ нейросети (нет такой или уточнить, какая). */
    private suspend fun camera(l: FaceterLink, a: JsonObject): Pair<Faceter.Cam?, String> {
        val name = a.str("camera") ?: return null to err("no_camera", "Name the camera.")
        val hits = Faceter.find(Faceter.cameras(l), name)
        return when {
            hits.size == 1 -> hits[0] to ""
            hits.isEmpty() -> null to err("not_found", "No camera named \"$name\". Call cam_list to see the names.")
            else -> null to res(false) { put("error", "several"); put("message", "Several cameras match. Ask the person which one."); put("cameras", hits.take(20).joinToString("; ") { label(it) }) }
        }
    }

    private fun label(c: Faceter.Cam) = if (c.place.isEmpty()) c.title else "${c.title} (${c.place})"

    private suspend fun run(l: FaceterLink, fn: String, a: JsonObject): String = when (fn) {
        "cam_list" -> {
            val all = Faceter.cameras(l)
            act(tr(R.string.act_cam_list, all.size), tr(R.string.act_cam_list_sub, all.count { it.online }))
            res(true) {
                put("count", all.size)
                put("cameras", buildJsonArray { all.forEach { c -> add(buildJsonObject { put("name", c.title); if (c.place.isNotEmpty()) put("place", c.place); put("online", c.online) }) } })
            }
        }
        "cam_view" -> {
            val names = ((a["cameras"] as? JsonArray).orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.ifEmpty { null } } + listOfNotNull(a.str("camera"))).distinct()
            if (names.isEmpty()) err("no_camera", "Name the camera.") else {
                val all = Faceter.cameras(l)
                val found = names.map { it to Faceter.find(all, it) }
                val cams = found.filter { it.second.size == 1 }.map { it.second[0] }.distinctBy { it.id }.take(9)
                val unclear = found.filter { it.second.size != 1 }
                if (cams.isEmpty()) res(false) {
                    put("error", "not_found"); put("message", "No single camera matches. Call cam_list to see the names, or ask the person which one.")
                    put("unclear", unclear.joinToString("; ") { (n, hits) -> if (hits.isEmpty()) "$n: none" else "$n: " + hits.take(8).joinToString(", ") { label(it) } })
                } else {
                    status(tr(R.string.act_cam_loading_n, cams.size))
                    // По три камеры сразу: быстрее, чем по одной, и сервер не считает это наплывом запросов.
                    val gate = kotlinx.coroutines.sync.Semaphore(3)
                    val got = coroutineScope { cams.map { c -> async { gate.acquire(); try {
                        runCatching {
                            val d = Faceter.call(l, "get_camera_preview", buildJsonObject { put("camera_id", c.id) })
                            val online = d["isOnline"]?.jsonPrimitive?.booleanOrNull ?: c.online
                            // Свежий кадр сервер готовит не мгновенно: не скачался сразу, пробуем ещё раз чуть позже.
                            d["previewUrl"]?.jsonPrimitive?.contentOrNull?.let { u -> Faceter.picture(u, file(c.id)) ?: run { kotlinx.coroutines.delay(1500); Faceter.picture(u, file(c.id)) } }
                                ?.let { Triple(it, label(c) + "\n" + tr(if (online) R.string.act_cam_now else R.string.act_cam_offline), c.page) }
                        }.onFailure { if (it is CancellationException) throw it }
                    } finally { gate.release() } } }.awaitAll() }
                    val shown = got.mapNotNull { it.getOrNull() }
                    val lost = cams.filterIndexed { i, _ -> got[i].getOrNull() == null }
                    // Ни одного кадра и сервер ответил ошибкой: говорим причину, как при любом сбое.
                    if (shown.isEmpty()) got.firstNotNullOfOrNull { it.exceptionOrNull() }?.let { throw it }
                    if (cams.size == 1 && shown.size == 1) act(label(cams[0]), shown[0].second.substringAfter('\n'), tr(R.string.ui_open).takeIf { link(cams[0].page) != null }, link(cams[0].page))
                    else act(tr(R.string.act_cam_frames, shown.size), if (lost.isEmpty()) "" else tr(R.string.act_cam_frames_lost, lost.joinToString(", ") { it.title }), state = if (shown.isEmpty()) "fail" else "info")
                    if (shown.isNotEmpty()) pictures(shown)
                    res(true) {
                        put("shown", shown.size)
                        if (lost.isNotEmpty()) put("no_picture", lost.joinToString("; ") { it.title })
                        if (unclear.isNotEmpty()) put("unclear", unclear.joinToString("; ") { (n, hits) -> if (hits.isEmpty()) "$n: none" else "$n: " + hits.take(8).joinToString(", ") { label(it) } })
                        put("note", "The person sees the pictures and can swipe through them; you do not. Do not describe what is on them.")
                    }
                }
            }
        }
        "cam_snapshot" -> {
            val (c, no) = camera(l, a)
            val at = moment(a.str("at"))
            if (c == null) no else if (at == null) err("bad_time", "Time must be $WHEN.") else {
                val d = Faceter.call(l, "get_image", buildJsonObject { put("camera_id", c.id); put("at", iso(at)) })
                val url = d["imageUrl"]?.jsonPrimitive?.contentOrNull
                if (d["status"]?.jsonPrimitive?.contentOrNull != "ok" || url == null) {
                    act(label(c), tr(R.string.act_cam_no_record)); err("not_found", "There is no recording at that time.")
                } else {
                    status(tr(R.string.act_cam_loading))
                    val path = Faceter.picture(url, file(c.id))
                    val open = link(d["archiveUrl"]?.jsonPrimitive?.contentOrNull)
                    act(label(c), shown(at), tr(R.string.ui_open).takeIf { open != null }, open)
                    if (path != null) pictures(listOf(Triple(path, label(c) + "\n" + shown(at), d["archiveUrl"]?.jsonPrimitive?.contentOrNull ?: c.page)))
                    res(true) { put("camera", c.title); put("picture_shown", path != null); put("note", "The person sees the picture; you do not. Do not describe what is on it.") }
                }
            }
        }
        "cam_clip" -> {
            val (c, no) = camera(l, a)
            val start = moment(a.str("start"))
            if (c == null) no else if (start == null) err("bad_time", "Time must be $WHEN.") else {
                val end = start.plusMinutes((a["minutes"]?.jsonPrimitive?.intOrNull ?: 1).coerceIn(1, 10).toLong())
                val d = Faceter.call(l, "get_video", buildJsonObject { put("camera_id", c.id); put("start", iso(start)); put("end", iso(end)) })
                val open = link(d["videoUrl"]?.jsonPrimitive?.contentOrNull)
                if (d["status"]?.jsonPrimitive?.contentOrNull != "ok" || open == null) {
                    act(label(c), tr(R.string.act_cam_no_record)); err("not_found", "There is no recording at that time.")
                } else {
                    val sec = d["durationSeconds"]?.jsonPrimitive?.intOrNull ?: 0
                    act(tr(R.string.act_cam_clip, label(c)), listOfNotNull(shown(start), "%d:%02d".format(sec / 60, sec % 60).takeIf { sec > 0 }).joinToString(" · "), tr(R.string.ui_open), open)
                    res(true) { put("camera", c.title); put("seconds", sec); put("note", "The person got a button that opens the clip.") }
                }
            }
        }
        "cam_events" -> {
            val to = moment(a.str("to"), end = true) ?: ZonedDateTime.now(zone)
            val from = moment(a.str("from")) ?: to.minusHours(24)
            val (c, no) = if (a.str("camera") == null) null to "" else camera(l, a)
            if (a.str("camera") != null && c == null) no else if (!from.isBefore(to)) err("bad_time", "The period start must be before its end.") else {
                val d = Faceter.call(l, "search_events", buildJsonObject { put("start", iso(from)); put("end", iso(to)); put("limit", 40); c?.let { put("camera_id", it.id) } })
                val events = (d["events"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                val more = d["truncated"]?.jsonPrimitive?.booleanOrNull == true
                val period = tr(R.string.act_photos_span, shown(from), shown(to))
                if (events.isEmpty()) { act(tr(R.string.act_cam_events_none), period); res(true) { put("count", 0) } } else {
                    act(tr(if (more) R.string.act_cam_events_more else R.string.act_cam_events, events.size), listOfNotNull(c?.let { label(it) }, period).joinToString(" · "))
                    status(tr(R.string.act_cam_events_loading, events.size))
                    // В ленту идут кадры шести самых свежих событий: этого хватает, чтобы понять, что было.
                    val pages = runCatching { Faceter.cameras(l) }.getOrDefault(emptyList()).associate { it.id to it.page }
                    // Время у каждого кадра своё: один медленный не прячет остальные.
                    val got = coroutineScope {
                        events.filter { it["preview_url"]?.jsonPrimitive?.contentOrNull != null }.take(6).map { e -> async {
                            withTimeoutOrNull(25_000) { Faceter.picture(e["preview_url"]!!.jsonPrimitive.content, file(e.str("event_id") ?: "e")) }?.let { p ->
                                val time = local(e.str("started_at"))?.let { shown(it) }
                                Triple(p, listOfNotNull(e.str("camera_name"), listOfNotNull(time, e.str("event_type")).joinToString(" · ").ifEmpty { null }).joinToString("\n"), pages[e.str("camera_id")])
                            }
                        } }.awaitAll().filterNotNull()
                    }
                    val paths = got.map { it.first }
                    if (got.isNotEmpty()) pictures(got)
                    res(true) {
                        put("count", events.size); if (more) put("more", "There are more events than returned. Narrow the period or name a camera.")
                        put("pictures_shown", paths.size)
                        put("events", buildJsonArray { events.forEach { e -> add(buildJsonObject {
                            put("time", local(e.str("started_at"))?.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")) ?: e.str("started_at").orEmpty())
                            put("camera", e.str("camera_name").orEmpty()); put("type", e.str("event_type").orEmpty())
                            e.str("description")?.let { put("description", it.take(300)) }
                        }) } })
                    }
                }
            }
        }
        "cam_balance" -> {
            val d = Faceter.call(l, "get_billing", buildJsonObject { put("section", "balance") })
            val amount = d["amount"]?.jsonPrimitive?.doubleOrNull
            val text = listOfNotNull(amount?.let { "%.2f".format(it) }, d.str("currency")).joinToString(" ")
            act(tr(R.string.act_cam_balance, text), "Faceter")
            res(true) { amount?.let { put("amount", it) }; d.str("currency")?.let { put("currency", it) } }
        }
        "cam_move" -> {
            val (c, no) = camera(l, a)
            val dirs = listOf("left", "right", "up", "down", "zoom_in", "zoom_out")
            val dir = a.str("direction")?.takeIf { it in dirs }
            if (c == null) no else if (dir == null) err("bad_direction", "Direction must be one of: ${dirs.joinToString(", ")}.") else {
                val word = tr(R.string.act_cam_dirs).split(",")[dirs.indexOf(dir)]
                // Поворот меняет то, что видит камера, поэтому вопрос задаём всегда, что бы ни стояло в настройках.
                if (!confirm(tr(R.string.act_cam_move_ask), label(c) + " · " + word)) err("declined_by_user", tr(R.string.act_user_declined)) else {
                    val zoom = dir.startsWith("zoom")
                    fun cmd(action: String) = buildJsonObject {
                        put("camera_id", c.id); put("command", if (zoom) "zoom" else "pan_tilt"); put("action", action)
                        if (action == "start") put("direction", dir.removePrefix("zoom_"))
                    }
                    // Камера едет, пока её не остановят: остановку шлём в любом случае, даже если ход прервали
                    // или ответ на поворот потерялся (сама команда могла дойти).
                    try { Faceter.call(l, "control_camera_ptz", cmd("start"), repeat = false); delay(1000) } finally { withContext(NonCancellable) { runCatching { Faceter.call(l, "control_camera_ptz", cmd("stop")) } } }
                    act(tr(R.string.act_cam_moved), label(c) + " · " + word, state = "done")
                    res(true) { put("camera", c.title); put("moved", dir) }
                }
            }
        }
        else -> err("unknown_tool", tr(R.string.act_no_such_tool))
    }
}
