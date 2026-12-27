package app.valet.assistant.media

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.valet.assistant.R
import app.valet.assistant.actions.Launch
import app.valet.assistant.tr
import app.valet.assistant.ui.Ic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Просмотр снимков из разговора: один снимок на весь экран, соседние листаются вправо и влево, два пальца или двойное
 * нажатие приближают. Показывает только файлы из своего кэша: чужой путь снаружи сюда не подсунуть.
 */
class ViewerActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        val roots = listOfNotNull(cacheDir, filesDir).map { it.canonicalPath + File.separator }
        val all = intent.getStringArrayListExtra(EXTRA_PATHS).orEmpty()
        val notes = intent.getStringArrayListExtra(EXTRA_CAPTIONS).orEmpty(); val links = intent.getStringArrayListExtra(EXTRA_LINKS).orEmpty()
        val shots = all.mapIndexed { i, p -> Shot(p, notes.getOrNull(i).orEmpty(), links.getOrNull(i).orEmpty()) }
            .filter { s -> runCatching { File(s.path).canonicalPath }.getOrNull()?.let { c -> roots.any { c.startsWith(it) } } == true }
        if (shots.isEmpty()) { finish(); return }
        val first = (shots.indexOfFirst { it.path == all.getOrNull(intent.getIntExtra(EXTRA_INDEX, 0)) }).coerceAtLeast(0)
        setContent { Viewer(shots, first, onClose = ::finish) }
    }

    companion object {
        private const val EXTRA_PATHS = "paths"
        private const val EXTRA_INDEX = "index"
        private const val EXTRA_CAPTIONS = "captions"
        private const val EXTRA_LINKS = "links"
        fun intent(ctx: Context, paths: List<String>, index: Int, captions: List<String>, links: List<String>) = Intent(ctx, ViewerActivity::class.java)
            .putStringArrayListExtra(EXTRA_PATHS, ArrayList(paths)).putExtra(EXTRA_INDEX, index)
            .putStringArrayListExtra(EXTRA_CAPTIONS, ArrayList(captions)).putStringArrayListExtra(EXTRA_LINKS, ArrayList(links))
    }
}

/** Снимок в просмотре: файл, подпись (первая строка — название, вторая — подробность) и ссылка на камеру в Faceter. */
private class Shot(val path: String, val caption: String, val link: String)

@Composable
private fun Viewer(shots: List<Shot>, first: Int, onClose: () -> Unit) {
    val paths = shots.map { it.path }
    val pager = rememberPagerState(first) { paths.size }
    // Приблизили снимок: листание выключаем, палец двигает сам снимок.
    var zoomed by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = !zoomed, pageSpacing = 16.dp) { page ->
            Page(paths[page], active = pager.currentPage == page, onZoom = { if (pager.currentPage == page) zoomed = it })
        }
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Round(Ic.x, tr(R.string.ui_close), onClose)
            Text(if (paths.size > 1) "${pager.currentPage + 1} / ${paths.size}" else "", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            // Снимок из Immich у нас уменьшенный: сам снимок или видео открывается в приложении Immich.
            val ctx = androidx.compose.ui.platform.LocalContext.current
            val shot = shots[pager.currentPage]; val path = shot.path
            if (shot.link.isNotEmpty()) Round(Ic.openext, tr(R.string.viewer_in_faceter)) { Launch.faceter(ctx, shot.link) }
            else if (remember(path) { Launch.inImmichApp(ctx, path) }) Round(Ic.openext, tr(R.string.viewer_in_immich)) { Launch.openFile(ctx, path) }
            else Spacer(Modifier.size(44.dp))
        }
        val note = shots[pager.currentPage].caption
        if (note.isNotBlank() && !zoomed) androidx.compose.foundation.layout.Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .7f))))
            .navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 28.dp, bottom = 18.dp)) {
            Text(note.substringBefore('\n'), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            note.substringAfter('\n', "").takeIf { it.isNotBlank() }?.let { Text(it, color = Color.White.copy(alpha = .75f), fontSize = 14.sp) }
        }
    }
}

@Composable
private fun Round(icon: Int, label: String, onClick: () -> Unit) =
    Box(Modifier.size(44.dp).clip(CircleShape).background(Color.White.copy(alpha = .16f)).clickable(onClickLabel = label, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), label, Modifier.size(20.dp), tint = Color.White)
    }

@Composable
private fun Page(path: String, active: Boolean, onZoom: (Boolean) -> Unit) {
    val bmp by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, path) {
        value = withContext(Dispatchers.IO) { Attachments.thumb(path, 2400)?.asImageBitmap() }
    }
    var scale by remember { mutableFloatStateOf(1f) }
    var shift by remember { mutableStateOf(Offset.Zero) }
    fun set(s: Float, o: Offset, w: Float, h: Float) {
        scale = s.coerceIn(1f, 5f)
        val mx = w * (scale - 1) / 2; val my = h * (scale - 1) / 2
        shift = if (scale == 1f) Offset.Zero else Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
        onZoom(scale > 1f)
    }
    // Ушли на соседний снимок: этот возвращается к обычному размеру.
    LaunchedEffect(active) { if (!active) { scale = 1f; shift = Offset.Zero } }
    Box(Modifier.fillMaxSize()
        .pointerInput(Unit) { detectTapGestures(onDoubleTap = { set(if (scale > 1f) 1f else 2.5f, Offset.Zero, size.width.toFloat(), size.height.toFloat()) }) }
        .pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                do {
                    val e = awaitPointerEvent()
                    if (e.changes.size > 1 || scale > 1f) {
                        set(scale * e.calculateZoom(), shift + e.calculatePan(), size.width.toFloat(), size.height.toFloat())
                        e.changes.forEach { if (it.positionChanged()) it.consume() }
                    }
                } while (e.changes.any { it.pressed })
            }
        }, contentAlignment = Alignment.Center) {
        bmp?.let { Image(it, null, Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = shift.x; translationY = shift.y }, contentScale = ContentScale.Fit) }
    }
}
