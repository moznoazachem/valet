package app.valet.assistant.assistant

import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.RepeatMode
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.width
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import android.net.Network
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import app.valet.assistant.R
import app.valet.assistant.core.Conversation
import app.valet.assistant.tr
import app.valet.assistant.ui.BaseText
import app.valet.assistant.ui.Ic
import app.valet.assistant.ui.Ink
import app.valet.assistant.ui.LineMode
import app.valet.assistant.ui.RecUi
import app.valet.assistant.ui.StateLine
import app.valet.assistant.voice.Voice

/** Вызов боковой кнопкой уже отработан (счётчик [Sheet.autoListen] живёт дольше экрана). */
private var autoSeen = 0

/** Агенты вверху окна: простые кнопки с названием, выбранный синий. */
@Composable
internal fun AgentChips(state: Conversation.State, onSelect: (String) -> Unit) {
    // Кнопки не влезли: ряд листается, а у краёв растворяется, обрубленной кнопки не видно.
    val scroll = rememberScrollState()
    Row(Modifier.fillMaxWidth().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
            drawContent()
            val e = 28.dp.toPx()
            if (scroll.canScrollBackward) drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), 0f, e), size = Size(e, size.height), blendMode = BlendMode.DstIn)
            if (scroll.canScrollForward) drawRect(Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), size.width - e, size.width), topLeft = Offset(size.width - e, 0f), size = Size(e, size.height), blendMode = BlendMode.DstIn)
        }.horizontalScroll(scroll).padding(horizontal = 14.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        state.tabs.forEach { m ->
            val on = m.id == state.mode
            Text(m.title, fontSize = 13.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium, color = if (on) Color.White else Ink.ink, maxLines = 1,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(if (on) Ink.accent else Ink.page).clickable { onSelect(m.id) }
                    .padding(horizontal = 12.dp, vertical = 8.dp))
        }
    }
}

/** Есть ли интернет: система сама сообщает, когда сеть появилась или пропала. */
@Composable
private fun rememberOnline(): Boolean {
    val ctx = LocalContext.current
    val cm = remember { ctx.getSystemService(ConnectivityManager::class.java) }
    var on by remember { mutableStateOf(runCatching { cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true }.getOrDefault(true)) }
    DisposableEffect(cm) {
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { on = true }
            override fun onLost(network: Network) { on = cm.activeNetwork != null }
        }
        runCatching { cm.registerDefaultNetworkCallback(cb) }
        onDispose { runCatching { cm.unregisterNetworkCallback(cb) } }
    }
    return on
}

/** Круглая боковая кнопка ряда: 44, бледно-синий фон, синий значок. */
@Composable
private fun Side(icon: Int, label: String, filled: Boolean = false, onClick: () -> Unit) =
    // Скрепка, клавиатура и микрофон: просто значок, без круга. Круг остаётся только у «Отправить», это главное действие.
    Box(Modifier.size(44.dp).clip(CircleShape).let { if (filled) it.background(Ink.accent) else it }.clickable(onClickLabel = label, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), label, Modifier.size(if (filled) 20.dp else 24.dp), tint = if (filled) Color.White else Ink.soft)
    }

/**
 * Нижний ряд окна: скрепка, линия состояния, клавиатура. Линия и есть кнопка разговора:
 * держишь и говоришь, отпустил, ушло; короткое нажатие включает запись без рук, она уходит сама после полутора секунд тишины
 * или по второму нажатию. Клавиатура меняет линию на поле ввода.
 */
@Composable
internal fun TalkRow(
    state: Conversation.State, voice: Voice, st: SheetSt, autoListen: StateFlow<Int>, placeholder: String,
    onDraft: (String) -> Unit, onSend: (String, String) -> Unit, onMessage: (String) -> Unit, onNeedMic: () -> Unit,
    onCamera: () -> Unit, onGallery: () -> Unit, onFile: (() -> Unit)?, locked: Boolean = false,
) {
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val installed by voice.installed.collectAsState()
    val recording by voice.recording.collectAsState()
    var handsFree by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val online = rememberOnline()
    val onSendNow by rememberUpdatedState(onSend)
    val onMessageNow by rememberUpdatedState(onMessage)
    val onNeedMicNow by rememberUpdatedState(onNeedMic)

    fun buzz() { view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK) }

    val draftNow by rememberUpdatedState(state.draft)
    val onDraftNow by rememberUpdatedState(onDraft)
    /** [toField]: сказанное не уходит сразу, а встаёт текстом в поле, отправляешь кнопкой (так кончается запись с удержанием). */
    fun finish(send: Boolean, toField: Boolean = false) {
        handsFree = false
        if (RecUi.phase.value == RecUi.Phase.PROCESSING) return   // прошлая фраза ещё распознаётся
        if (!voice.recording.value) { RecUi.phase.value = RecUi.Phase.IDLE; return }
        if (!send) { voice.cancel(); RecUi.phase.value = RecUi.Phase.IDLE; return }
        RecUi.phase.value = RecUi.Phase.PROCESSING; buzz()
        scope.launch {
            val r = voice.stop()
            if (RecUi.phase.value == RecUi.Phase.PROCESSING) RecUi.phase.value = RecUi.Phase.IDLE
            when (r) {
                // Набранный, но не отправленный текст остаётся в поле: к сказанному он не приклеивается.
                is Voice.Result.Text -> if (toField) onDraftNow(listOf(draftNow.trim(), r.text).filter { it.isNotEmpty() }.joinToString(" ")) else onSendNow(r.text, tr(R.string.sheet_via_voice))
                Voice.Result.TooShort -> Unit
                Voice.Result.Empty -> onMessageNow(tr(R.string.cmp_empty_record))
                is Voice.Result.Failed -> onMessageNow(tr(R.string.cmp_not_recognized, r.message))
            }
        }
    }

    fun start(free: Boolean): Boolean {
        if (voice.recording.value || RecUi.phase.value != RecUi.Phase.IDLE) return false
        if (!voice.hasMic()) { onNeedMicNow(); return false }
        if (!voice.installed.value) { onMessageNow(tr(R.string.cmp_no_voice)); return false }
        if (!voice.start()) { onMessageNow(tr(R.string.cmp_mic_failed)); return false }
        handsFree = free
        RecUi.phase.value = RecUi.Phase.LISTENING; buzz()
        return true
    }

    DisposableEffect(Unit) {
        voice.onTimeout = { finish(send = true) }
        onDispose { if (voice.recording.value) voice.cancel(); RecUi.phase.value = RecUi.Phase.IDLE; voice.onTimeout = null }
    }
    // Качелька громкости (SheetActivity): лист открыт — нажатие начинает диктовку без рук, пока идёт — отправляет.
    DisposableEffect(Unit) {
        RecUi.rocker = {
            if (RecUi.phase.value == RecUi.Phase.IDLE) start(free = true)
            else if (RecUi.phase.value == RecUi.Phase.LISTENING) finish(send = true)
        }
        onDispose { RecUi.rocker = null }
    }
    // Микрофон остановили снаружи (окно спрятано, экран погас): линия возвращается в «жду».
    LaunchedEffect(recording) { if (!recording && RecUi.phase.value == RecUi.Phase.LISTENING) RecUi.phase.value = RecUi.Phase.IDLE }
    // Смена агента выбрасывает запись, ничего не уходит.
    LaunchedEffect(state.mode) { if (voice.recording.value) finish(send = false) }
    // Вызов боковой кнопкой с «Слушать сразу»: запись без рук.
    val auto by autoListen.collectAsState()
    LaunchedEffect(auto) { if (auto > autoSeen) { autoSeen = auto; start(free = true) } }
    // Без рук: заговорили и замолчали на полторы секунды, фраза уходит сама.
    LaunchedEffect(recording, handsFree) {
        if (!recording || !handsFree) return@LaunchedEffect
        var spoke = false; var quiet = 0; var total = 0
        while (true) {
            delay(50); total += 50
            if (total < 300) continue   // вибрация при старте не считается речью
            if (voice.level > SPEECH_LEVEL) { spoke = true; quiet = 0 }
            else if (spoke) { quiet += 50; if (quiet >= SILENCE_MS) { finish(send = true); break } }
            // Никто так и не заговорил: микрофон не держим, ничего не уходит.
            else if (total >= NO_SPEECH_MS) { finish(send = false); break }
        }
    }

    val mode = when {
        st == SheetSt.REC -> LineMode.LISTEN
        st != SheetSt.IDLE -> LineMode.THINK
        !online -> LineMode.OFFLINE
        else -> LineMode.IDLE
    }
    // Геопозицию можно прислать любому агенту, кроме агентов сервисов: почте и камерам она ни к чему.
    val onLocation: ((android.location.Location?, String?) -> Unit)? = if (app.valet.assistant.core.Modes.service(state.mode)) null else ({ l, a -> app.valet.assistant.App.instance.conversation.sendLocation(l, a) })
    val canAttach = !locked && (state.current.accepts.photo || onFile != null || onLocation != null)   // заблокирован: ни камеры, ни галереи
    // Запись идёт: насколько палец увели влево (отмена, как в мессенджерах).
    var slide by remember { mutableStateOf(0f) }
    var held by remember { mutableStateOf(false) }
    // Палец увели вверх: запись закреплена, руку можно убрать. Идёт, пока не нажмёшь «Отправить» или «Отмена».
    var lift by remember { mutableStateOf(0f) }
    // Запись кончилась без нашего жеста (сработал предел времени, кнопку убрали с экрана): следы удержания не оставляем.
    LaunchedEffect(recording) { if (!recording) { held = false; slide = 0f; lift = 0f } }
    val lockPx = with(LocalDensity.current) { 64.dp.toPx() }
    val cancelPx = with(LocalDensity.current) { 110.dp.toPx() }
    val busy = st != SheetSt.IDLE && st != SheetSt.REC
    fun send() { if (state.draft.isNotBlank()) onSend(state.draft, tr(R.string.cmp_via_keyboard)) }

    // Ряд как в мессенджере: скрепка, поле «Сообщение», справа главная кнопка. Она микрофон, а с набранным текстом «Отправить».
    Row(Modifier.fillMaxWidth().padding(start = if (canAttach) 6.dp else 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.Bottom) {
        if (canAttach && !recording) Box {
            Side(Ic.clip, tr(R.string.cmp_attach)) { menu = true }
            // Панель как в мессенджере: последние снимки, первой плиткой камера, ниже вся галерея и файл.
            if (menu) AttachPanel(state.current.accepts.photo, onCamera, onGallery, onFile, onLocation) { menu = false }
        } else if (recording) Spacer(Modifier.width(10.dp))

        Box(Modifier.weight(1f).padding(end = 8.dp).heightIn(min = 44.dp).clip(RoundedCornerShape(22.dp)).background(Ink.page), contentAlignment = Alignment.CenterStart) {
            when {
                // Запись: мигающая точка, время, посередине подсказка про отмену.
                recording -> Row(Modifier.fillMaxWidth().height(44.dp).padding(start = 14.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    // Как в мессенджере: точка мигает, время с десятыми, посередине подсказка, она уезжает за пальцем и гаснет.
                    val blink by rememberInfiniteTransition(label = "rec").animateFloat(1f, .15f, infiniteRepeatable(tween(600), RepeatMode.Reverse), label = "dot")
                    val nudge by rememberInfiniteTransition(label = "rec").animateFloat(0f, -5f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "nudge")
                    Box(Modifier.size(9.dp).graphicsLayer { alpha = blink }.clip(CircleShape).background(Ink.danger))
                    RecTimer()
                    Box(Modifier.weight(1f).height(44.dp).clipToBounds(), contentAlignment = Alignment.Center) {
                        if (held) Text(tr(R.string.rec_slide), fontSize = 15.sp, color = Ink.soft, maxLines = 1,
                            modifier = Modifier.graphicsLayer { translationX = slide + nudge.dp.toPx(); alpha = (1f + slide / cancelPx).coerceIn(.12f, 1f) })
                        else Text(tr(R.string.ui_cancel), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink.accent,
                            modifier = Modifier.clip(RoundedCornerShape(50)).clickable { finish(send = false) }.padding(horizontal = 14.dp, vertical = 8.dp))
                    }
                    Spacer(Modifier.width(30.dp))
                }
                // Распознаёт или ждёт ответа: линия «думаю» на месте поля.
                busy -> StateLine(LineMode.THINK, Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 14.dp), level = { 0f })
                else -> Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).padding(vertical = 11.dp), contentAlignment = Alignment.CenterStart) {
                        if (state.draft.isEmpty()) Text(if (online) placeholder else tr(R.string.sheet_offline), color = Ink.faint, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        BasicTextField(state.draft, onDraft, textStyle = BaseText.copy(fontSize = 16.sp), cursorBrush = SolidColor(Ink.accent),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { send() }),
                            maxLines = 4, modifier = Modifier.fillMaxWidth())
                    }
                    Spacer(Modifier.width(12.dp))
                }
            }
        }

        if (state.draft.isNotBlank() && !recording) Side(Ic.send, tr(R.string.ui_send), filled = true) { send() }
        else {
            // Микрофон: держишь и говоришь, отпустил, ушло; увёл палец влево, отменил. Короткое нажатие: запись без рук,
            // она уходит сама после паузы или по второму нажатию (тогда на кнопке стрелка).
            val talk = tr(R.string.sheet_to_voice)
            val big by animateFloatAsState(if (recording) 1.85f else 1f, spring(dampingRatio = .6f, stiffness = 380f), label = "mic")
            Box(contentAlignment = Alignment.Center) {
            // Ореол вокруг микрофона дышит вместе с голосом: видно, что тебя слышно. Линии в поле при записи нет.
            var lv by remember { mutableStateOf(0f) }
            LaunchedEffect(recording) { if (recording) while (true) { withFrameNanos { }; lv += (voice.level.coerceIn(0f, 1f) - lv) * .22f } else lv = 0f }
            if (recording) {
                Box(Modifier.size(44.dp).graphicsLayer { val s = big * (1.45f + lv * .75f); scaleX = s; scaleY = s; translationX = slide }.clip(CircleShape).background(Ink.accent.copy(alpha = .14f)))
                Box(Modifier.size(44.dp).graphicsLayer { val s = big * (1.2f + lv * .4f); scaleX = s; scaleY = s; translationX = slide }.clip(CircleShape).background(Ink.accent.copy(alpha = .26f)))
            }
            // Замок над кнопкой, пока держишь: тянешь палец вверх, запись закрепляется.
            if (recording && held) Box(Modifier.size(36.dp).graphicsLayer { translationY = -84.dp.toPx() - lift * .35f; translationX = slide; alpha = .55f + (lift / lockPx).coerceIn(0f, 1f) * .45f }
                .clip(CircleShape).background(Ink.page), contentAlignment = Alignment.Center) {
                Icon(painterResource(Ic.lock), null, Modifier.size(18.dp), tint = Ink.soft)
            }
            // Жест считаем по самой кнопке, до увеличения и сдвига: иначе путь пальца мерился бы внутри выросшего круга и отмена требовала бы вдвое больше.
            Box(Modifier.size(44.dp)
                .semantics { contentDescription = talk; onClick(label = talk) { if (voice.recording.value) finish(send = true) else start(free = true); true } }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        // Запись уже идёт (окно слушает с открытия или её закрепили): короткое нажатие отправляет,
                        // а если кнопку зажали, запись продолжается как обычное удержание.
                        val was = voice.recording.value
                        if (!was && !start(free = false)) return@awaitEachGesture
                        if (was) handsFree = false
                        val t0 = SystemClock.uptimeMillis()
                        held = true; slide = 0f
                        var cancelled = false; var pinned = false
                        lift = 0f
                        while (true) {
                            val ch = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            // Сначала смотрим, куда палец ушёл, и только потом, отпущен ли он: быстрый взмах приходит одним событием вместе с отпусканием.
                            slide = (ch.position.x - down.position.x).coerceAtMost(0f)
                            lift = (down.position.y - ch.position.y).coerceAtLeast(0f)
                            // Палец идёт по дуге: считаем то направление, куда он ушёл дальше. Иначе взмах влево-вверх закреплял запись вместо отмены.
                            if (slide < -cancelPx && -slide >= lift) { cancelled = true; break }
                            if (lift > lockPx && lift > -slide) { pinned = true; break }
                            // Палец отпущен. Если нажатие у нас отобрала система (звонок, чужое окно), оно приходит уже погашенным: это отмена, а не отправка.
                            if (!ch.pressed) { if (ch.isConsumed) cancelled = true; break }
                            ch.consume()
                        }
                        held = false; slide = 0f; lift = 0f
                        if (cancelled) { buzz(); finish(send = false) }
                        else if (pinned) buzz()
                        // Как в мессенджере: держал и отпустил, ушло сразу. Коротко нажал, когда запись закреплена: отправка.
                        else if (SystemClock.uptimeMillis() - t0 >= HOLD_MS) finish(send = true)
                        // Короткое нажатие записью не считается: подсказываем, что кнопку держат.
                        else if (was) finish(send = true) else { finish(send = false); onMessageNow(tr(R.string.rec_hold_hint)) }
                    }
                }
                .graphicsLayer { scaleX = big; scaleY = big; translationX = slide }.clip(CircleShape).background(Ink.accent.copy(alpha = if (installed && !busy) 1f else .4f)), contentAlignment = Alignment.Center) {
                // Круг записи растёт, пиктограмма — нет: обратным масштабом остаётся прежнего размера в центре круга.
                Icon(painterResource(if (recording && !held) Ic.send else Ic.mic), talk, Modifier.size(22.dp).graphicsLayer { val k = 1f / big; scaleX = k; scaleY = k }, tint = Color.White)
            }
            }
        }
    }
}

/** Громче этого уровня считаем речью, как в распознавании для других приложений (RecognizerService). */
private const val SPEECH_LEVEL = 0.3f
private const val SILENCE_MS = 1500
private const val NO_SPEECH_MS = 8000
private const val HOLD_MS = 400L

/** Время записи с десятыми. Отдельной частью, чтобы десять раз в секунду перерисовывались только цифры, а не вся строка ввода. */
@Composable
private fun RecTimer() {
    var tenths by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) { val t0 = System.nanoTime(); while (true) { delay(100); tenths = ((System.nanoTime() - t0) / 100_000_000L).toInt() } }
    Text("%d:%02d,%d".format(tenths / 600, tenths / 10 % 60, tenths % 10), fontSize = 15.sp, color = Ink.ink, modifier = Modifier.padding(start = 8.dp))
}
