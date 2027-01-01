package app.valet.assistant.assistant

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.valet.assistant.App
import app.valet.assistant.R
import app.valet.assistant.actions.Launch
import app.valet.assistant.media.Attachments
import app.valet.assistant.tr
import app.valet.assistant.ui.Ink
import app.valet.assistant.ui.Ic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Скрепка, как в мессенджере: снизу выезжает панель с последними снимками. Первая плитка камера, дальше фото:
 * нажал, отметил, внизу «Прикрепить». Под сеткой «Вся галерея» и «Файл». Доступа к фото нет: камера и просьба его дать.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AttachPanel(photo: Boolean, onCamera: () -> Unit, onGallery: () -> Unit, onFile: (() -> Unit)?, onLocation: (() -> Unit)?, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    fun allowed() = ctx.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED ||
        ctx.checkSelfPermission("android.permission.READ_MEDIA_VISUAL_USER_SELECTED") == PackageManager.PERMISSION_GRANTED
    var granted by remember { mutableStateOf(allowed()) }
    var asked by remember { mutableStateOf(false) }
    if (!granted) LaunchedEffect(Unit) { while (!granted) { delay(700); granted = allowed() } }
    val recent by produceState(emptyList<Uri>(), granted) { value = if (granted && photo) withContext(Dispatchers.IO) { recentPhotos(ctx) } else emptyList() }
    val picked = remember { mutableStateListOf<Uri>() }
    val app = App.instance
    fun close(then: () -> Unit = {}) { onDismiss(); then() }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Color.White,
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            if (photo) LazyVerticalGrid(GridCells.Fixed(3), Modifier.fillMaxWidth().heightIn(max = 420.dp).padding(horizontal = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                item(key = "cam") {
                    Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(10.dp)).background(Ink.ink).clickable(onClickLabel = tr(R.string.cmp_camera)) { close(onCamera) }, contentAlignment = Alignment.Center) {
                        Icon(painterResource(Ic.cam), tr(R.string.cmp_camera), Modifier.size(30.dp), tint = Color.White)
                    }
                }
                items(recent, key = { it.toString() }) { uri ->
                    val n = picked.indexOf(uri)
                    Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(10.dp)).background(Ink.page).clickable {
                        if (n >= 0) picked.remove(uri) else if (picked.size < 10) picked.add(uri)
                    }) {
                        Thumb(uri)
                        Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp).clip(CircleShape)
                            .background(if (n >= 0) Ink.accent else Color.Black.copy(alpha = .25f)).border(1.5.dp, Color.White, CircleShape), contentAlignment = Alignment.Center) {
                            if (n >= 0) Text("${n + 1}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                        }
                    }
                }
            }
            if (photo && !granted) Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 12.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(tr(R.string.attach_no_access), fontSize = 14.sp, color = Ink.soft, modifier = Modifier.weight(1f))
                // Отказали дважды: Android окно с вопросом больше не покажет. Тогда ведём в настройки приложения, там доступ включают рукой.
                Link(tr(R.string.act_allow)) {
                    val act = Sheet.activity
                    if (asked && act != null && !act.shouldShowRequestPermissionRationale(Manifest.permission.READ_MEDIA_IMAGES))
                        runCatching { act.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null))) }
                    else { asked = true; Launch.askPermissions(ctx, listOf(Manifest.permission.READ_MEDIA_IMAGES)) }
                }
            }
            Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (photo) Link(tr(R.string.attach_all)) { close(onGallery) }
                if (onFile != null) Link(tr(R.string.cmp_file)) { close(onFile) }
                if (onLocation != null) Link(tr(R.string.cmp_location)) { close(onLocation) }
                Spacer(Modifier.weight(1f))
                if (picked.isNotEmpty()) Text(tr(R.string.attach_send, picked.size), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color.White,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(Ink.accent).clickable {
                        val uris = picked.toList()
                        close()
                        app.scope.launch {
                            val files = withContext(Dispatchers.IO) { uris.mapNotNull { runCatching { Attachments.fromUri(ctx.applicationContext, it) }.getOrNull() } }
                            if (files.isNotEmpty()) app.conversation.attach(files.map { it.path }, if (files.size > 1) tr(R.string.sheet_via_album, files.size) else tr(R.string.sheet_via_photo))
                        }
                    }.padding(horizontal = 18.dp, vertical = 10.dp))
            }
        }
    }
}

@Composable
private fun Link(text: String, onClick: () -> Unit) =
    Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink.accent,
        modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 10.dp))

/** Миниатюра снимка: система отдаёт готовую уменьшенную копию, сам файл не читаем. */
@Composable
private fun Thumb(uri: Uri) {
    val ctx = LocalContext.current
    val bmp by produceState<ImageBitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.loadThumbnail(uri, Size(320, 320), null).asImageBitmap() }.getOrNull() }
    }
    bmp?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
}

/** Последние снимки телефона, новые первыми. */
private fun recentPhotos(ctx: Context, limit: Int = 60): List<Uri> = runCatching {
    val base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val out = ArrayList<Uri>()
    ctx.contentResolver.query(base, arrayOf(MediaStore.MediaColumns._ID), null, null, MediaStore.MediaColumns.DATE_ADDED + " DESC")?.use { c ->
        while (c.moveToNext() && out.size < limit) out += ContentUris.withAppendedId(base, c.getLong(0))
    }
    out
}.getOrDefault(emptyList())
