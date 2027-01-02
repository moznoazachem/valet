package app.valet.assistant.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/**
 * Как в Гига Писаре (ui/GigaPisarTheme.kt, ui/OneUi.kt): палитра настроек телефона — серый фон, почти белые карточки, синий #3D7CF7.
 * Шрифт — системный (на части телефонов — шрифт One UI): свои шрифты не встраиваем.
 */
object Ink {
    val page = Color(0xFFF2F2F4)
    val paper = Color(0xFFF2F2F4)
    val surf = Color(0xFFFCFCFE)
    val ink = Color(0xFF141416)
    val soft = Color(0xFF6F7178)
    val faint = Color(0xFFA9A9AF)
    val line = Color(0xFFE4E4E8)
    val local = Color(0xFF3D7CF7)
    val localD = Color(0xFF2F63D0)
    val localT = Color(0xFFDCE8FE)
    val server = Color(0xFF3D7CF7)
    val serverD = Color(0xFF3D7CF7)
    val danger = Color(0xFFFF3B30)
    val dangerT = Color(0xFFFFE5E3)
    val ok = Color(0xFF248A3D)
    /** Точка «работает»: яркий зелёный в пару к красному; [ok] темнее, он для текста. */
    val okDot = Color(0xFF34C759)
    val okT = Color(0xFFE3F5E8)

    // Нейтральные
    val me = Color(0xFFDCE8FE)        // .me
    val chipBg = Color(0xFFE4E4E8)
    /** Блок кода в ответе: чуть темнее бумаги, текст обычный [ink]. */
    val code = Color(0xFFEDEDF0)
    val swOff = Color(0xFFA9A9AF)
    val swOffThumb = Color(0xFFFFFFFF)
    val grab = Color(0xFFA9A9AF)
    val prog = Color(0xFFE4E4E8)
    val noteText = Color(0xFF0B2A66)
    val errText = Color(0xFFB3261E)
    val dlg = Color(0xFFFCFCFE)
    val brain = Color(0xFF3D7CF7)
    /** Синий Писаря (primary): заливка главных кнопок, включённых переключателей и выбранных чипов. */
    val accent = Color(0xFF3D7CF7)     // var(--brain) в полях режима и диалогах
}

/** Базовый текст: 15px, межстрочный 1.45, без разрядки. */
val BaseText = TextStyle(fontSize = 15.sp, lineHeight = 1.45.em, letterSpacing = 0.sp, color = Ink.ink)

@Composable
fun ValetTheme(content: @Composable () -> Unit) {
    val t = Typography()
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = Ink.accent, onPrimary = Color.White,
            background = Ink.paper, surface = Ink.surf, onSurface = Ink.ink, onBackground = Ink.ink,
            error = Ink.danger,
        ),
        typography = t.copy(bodyLarge = BaseText, bodyMedium = BaseText, bodySmall = BaseText.copy(fontSize = 13.sp)),
    ) { PlainCopy(content) }
}

/**
 * Выделил текст и нажал «Копировать»: в буфер уходит простой текст, без оформления. Иначе вместе с ним копируются шрифт и
 * жирность, и Telegram вставляет ответ жирным, а не как набранный рукой.
 */
@Suppress("DEPRECATION")
@Composable
private fun PlainCopy(content: @Composable () -> Unit) {
    fun plain(e: androidx.compose.ui.platform.ClipEntry?) = e?.let { c ->
        val d = c.clipData
        androidx.compose.ui.platform.ClipEntry(android.content.ClipData.newPlainText("", (0 until d.itemCount).joinToString("\n") { d.getItemAt(it).text?.toString().orEmpty() }))
    }
    val real = androidx.compose.ui.platform.LocalClipboard.current
    val now = androidx.compose.runtime.remember(real) { object : androidx.compose.ui.platform.Clipboard {
        override val nativeClipboard get() = real.nativeClipboard
        override suspend fun getClipEntry() = real.getClipEntry()
        override suspend fun setClipEntry(clipEntry: androidx.compose.ui.platform.ClipEntry?) = real.setClipEntry(plain(clipEntry))
    } }
    val old = androidx.compose.ui.platform.LocalClipboardManager.current
    val before = androidx.compose.runtime.remember(old) { object : androidx.compose.ui.platform.ClipboardManager by old {
        override fun setText(annotatedString: androidx.compose.ui.text.AnnotatedString) = old.setText(androidx.compose.ui.text.AnnotatedString(annotatedString.text))
        override fun setClip(clipEntry: androidx.compose.ui.platform.ClipEntry?) = old.setClip(plain(clipEntry))
    } }
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalClipboard provides now, androidx.compose.ui.platform.LocalClipboardManager provides before, content = content)
}
