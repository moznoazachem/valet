package app.valet.assistant.media

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import app.valet.assistant.App
import app.valet.assistant.R
import app.valet.assistant.actions.Launch
import app.valet.assistant.actions.Web
import app.valet.assistant.tr
import app.valet.assistant.ui.Ic
import app.valet.assistant.ui.Ink
import app.valet.assistant.ui.Markdown
import app.valet.assistant.ui.ValetTheme
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Кусок страницы для одного запроса перевода: пара экранов текста. */
private const val PART_CHARS = 2200

/**
 * Страница режется на куски по абзацам: каждый кусок переводится отдельным запросом, когда до него долистали.
 * Абзац длиннее двух кусков делится по предложениям, а если их нет, по словам.
 */
internal fun readerParts(text: String, size: Int = PART_CHARS): List<String> {
    val paras = text.split(Regex("\\n\\s*\\n")).map { it.trim() }.filter { it.isNotEmpty() }.flatMap { p ->
        if (p.length <= size * 2) listOf(p) else {
            val out = mutableListOf<String>(); var rest = p
            while (rest.length > size) {
                val cut = rest.lastIndexOfAny(charArrayOf('.', '!', '?', '。'), size).takeIf { it > size / 2 } ?: rest.lastIndexOf(' ', size).takeIf { it > size / 2 } ?: (size - 1)
                out += rest.substring(0, cut + 1).trim(); rest = rest.substring(cut + 1).trim()
            }
            if (rest.isNotEmpty()) out += rest
            out
        }
    }
    val parts = mutableListOf<String>(); val cur = StringBuilder()
    for (p in paras) {
        if (cur.isNotEmpty() && cur.length + p.length > size) { parts += cur.toString(); cur.clear() }
        if (cur.isNotEmpty()) cur.append("\n\n")
        cur.append(p)
    }
    if (cur.isNotEmpty()) parts += cur.toString()
    return parts
}

/**
 * Страница для чтения: текст статьи по ссылке, которую человек прислал Переводчику, в переводе. Перевод идёт кусками по мере
 * прокрутки: непрочитанное не переводится и не оплачивается. Пока кусок переводится, на его месте бледный оригинал.
 * Открывает только адреса http и https; сам адрес приходит из карточки разговора, снаружи экран не вызвать.
 */
class ReaderActivity : ComponentActivity() {
    private var parts by mutableStateOf<List<String>?>(null)
    private var failed by mutableStateOf(false)
    private var done: SnapshotStateMap<Int, String> = mutableStateMapOf()
    private val broken = mutableStateMapOf<Int, Boolean>()
    private val asked = HashSet<Int>()
    private val one = Mutex()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra(EXTRA_URL).orEmpty()
        if (!url.startsWith("https://") && !url.startsWith("http://")) { finish(); return }
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        // Ту же страницу открыли снова: текст и готовый перевод берём из памяти, второй раз не платим.
        kept?.takeIf { it.url == url }?.let { parts = it.parts; done = it.done }
        if (parts == null) load(url)
        setContent { ValetTheme { Page(url, title) } }
    }

    private fun load(url: String) {
        failed = false
        lifecycleScope.launch {
            val text = runCatching { Web.article(url) }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; "" }
            val p = readerParts(text.lineSequence().dropWhile { it.isBlank() }.let { l -> if (l.firstOrNull()?.startsWith("# ") == true) l.drop(1) else l }.joinToString("\n"))
            if (p.isEmpty()) failed = true else { parts = p; kept = Kept(url, p, done) }
        }
    }

    /** Перевести кусок, если ещё не просили. По одному за раз и по порядку просьб: сервис не любит десяток запросов сразу. */
    private fun want(i: Int) {
        val p = parts ?: return
        if (i !in p.indices || done.containsKey(i) || !asked.add(i)) return
        broken.remove(i)
        lifecycleScope.launch {
            one.withLock {
                App.instance.translatePart(p[i]).fold({ done[i] = it }, { broken[i] = true })
                asked.remove(i)
            }
        }
    }

    @Composable
    private fun Page(url: String, title: String) {
        val p = parts
        Column(Modifier.fillMaxSize().background(Color.White).statusBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 16.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(44.dp).clip(CircleShape).clickable(onClickLabel = tr(R.string.ui_close)) { finish() }, contentAlignment = Alignment.Center) {
                    Icon(painterResource(Ic.back), tr(R.string.ui_close), Modifier.size(22.dp), tint = Ink.ink)
                }
                Text(tr(R.string.reader_title), fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Ink.ink, modifier = Modifier.weight(1f).padding(start = 4.dp))
                if (p != null) Text(tr(R.string.reader_progress, done.size, p.size), fontSize = 13.sp, color = Ink.soft)
            }
            when {
                failed -> Column(Modifier.fillMaxWidth().padding(24.dp)) {
                    Text(tr(R.string.reader_no_page), fontSize = 16.sp, color = Ink.ink)
                    Row(Modifier.padding(top = 8.dp)) {
                        Link(tr(R.string.upd_retry)) { load(url) }
                        Link(tr(R.string.reader_original)) { openOriginal(url) }
                    }
                }
                p == null -> Text(tr(R.string.reader_loading), fontSize = 15.sp, color = Ink.soft, modifier = Modifier.padding(24.dp))
                else -> SelectionContainer {
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 32.dp)) {
                        item(key = "head") {
                            Column(Modifier.padding(bottom = 14.dp)) {
                                if (title.isNotBlank()) Text(title, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, color = Ink.ink)
                                Text(runCatching { Uri.parse(url).host.orEmpty().removePrefix("www.") }.getOrDefault(""), fontSize = 13.sp, color = Ink.soft, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(top = 6.dp).clip(RoundedCornerShape(6.dp)).clickable(onClickLabel = tr(R.string.reader_original)) { openOriginal(url) })
                            }
                        }
                        itemsIndexed(p, key = { i, _ -> i }) { i, src ->
                            // Долистали до куска: переводим его и следующий, чтобы чтение не упиралось в ожидание.
                            LaunchedEffect(i) { want(i); want(i + 1) }
                            val ready = done[i]
                            Column(Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
                                if (ready != null) Markdown(ready) else {
                                    Text(src, fontSize = 16.sp, lineHeight = 23.sp, color = Ink.faint)
                                    if (broken[i] == true) Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(tr(R.string.reader_failed), fontSize = 13.sp, color = Ink.danger)
                                        Link(tr(R.string.upd_retry)) { want(i) }
                                    } else Text(tr(R.string.reader_translating), fontSize = 13.sp, color = Ink.soft, modifier = Modifier.padding(top = 4.dp))
                                }
                            }
                        }
                        item(key = "foot") { Box(Modifier.navigationBarsPadding()) { Link(tr(R.string.reader_original)) { openOriginal(url) } } }
                    }
                }
            }
        }
    }

    private fun openOriginal(url: String) { Launch.activity(this, Intent(Intent.ACTION_VIEW, Uri.parse(url))) }

    @Composable
    private fun Link(text: String, onClick: () -> Unit) =
        Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink.accent,
            modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 8.dp))

    private class Kept(val url: String, val parts: List<String>, val done: SnapshotStateMap<Int, String>)

    companion object {
        private const val EXTRA_URL = "url"
        private const val EXTRA_TITLE = "title"
        /** Последняя открытая страница и её перевод: живут, пока живо приложение. */
        private var kept: Kept? = null
        fun intent(ctx: Context, url: String, title: String) = Intent(ctx, ReaderActivity::class.java).putExtra(EXTRA_URL, url).putExtra(EXTRA_TITLE, title)
    }
}
