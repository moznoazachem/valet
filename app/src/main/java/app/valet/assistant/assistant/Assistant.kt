package app.valet.assistant.assistant

import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.view.View
import kotlinx.coroutines.flow.MutableStateFlow
import app.valet.assistant.app.MainActivity
import app.valet.assistant.App
import app.valet.assistant.core.LockScope
import app.valet.assistant.core.Modes
import app.valet.assistant.core.Primary
import app.valet.assistant.tr
import app.valet.assistant.R
import android.Manifest
import android.app.KeyguardManager
import android.content.pm.PackageManager
import java.util.concurrent.CopyOnWriteArrayList

/** Сервис помощника. Живёт, пока Valet выбран цифровым помощником. */
class AssistService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        Sheet.service = this
    }

    override fun onShutdown() {
        Sheet.service = null
        super.onShutdown()
    }

    /** Самая ранняя точка открытия (на 10–60 мс раньше onShow): здесь — ранний старт микрофона (веха 2). */
    override fun onPrepareToShowSession(args: Bundle, showFlags: Int) {
        Sheet.prepareHooks.forEach { runCatching(it) }
    }

    override fun onLaunchVoiceAssistFromKeyguard() {
        showSession(Bundle().apply { putString("src", "keyguard") }, 0)
    }
}

class SessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = AssistSession(this)
}

/** Связь сервиса, сессии и приложения — всё в одном процессе. */
object Sheet {
    @Volatile var service: AssistService? = null
    val visible = MutableStateFlow(false)
    @Volatile var session: AssistSession? = null
    /** Экран листа, пока он жив (на экране или в своей задаче за другим приложением). */
    @Volatile var activity: SheetActivity? = null
    val prepareHooks = CopyOnWriteArrayList<() -> Unit>()
    /** Счётчик «начать запись без рук» — меняется при вызове кнопкой. */
    val autoListen = MutableStateFlow(0)
    /** Камера в листе открыта. */
    val camera = MutableStateFlow(false)
    /** Что делает «назад», пока открыта камера (ставит экран камеры). */
    @Volatile var cameraBack: (() -> Unit)? = null

    /** Свернуть приложение обратно в лист. */
    fun show(args: Bundle = Bundle()) = service?.showSession(args, 0)

    /**
     * Открыть окно с экрана приложения. После обновления приложения телефон не сразу поднимает службу помощника заново
     * ([service] пуст), хотя помощником по-прежнему выбран Valet: тогда окно просим у системы напрямую (showAssist).
     * false: Valet не помощник, окна не будет.
     */
    fun showFrom(activity: android.app.Activity, args: Bundle): Boolean {
        service?.let { it.showSession(args, 0); return true }
        val held = runCatching { activity.getSystemService(android.app.role.RoleManager::class.java).isRoleHeld(android.app.role.RoleManager.ROLE_ASSISTANT) }.getOrDefault(false)
        return held && runCatching { activity.showAssist(args) }.getOrDefault(false)
    }

    /** Убрать лист сразу, без анимации (поверх уже нарисовано приложение). */
    fun close() { activity?.finishNow(); session?.hide() }

    /** Один раз — подсказка «Так открывается по боковой кнопке». */
    val sideCue = MutableStateFlow(false)
    /** Свернули из приложения: лист появляется во весь экран и садится на свою высоту. */
    @Volatile var shrinkOnShow = false
    /** При первом закрытии листа: «Valet на месте». */
    @Volatile var firstClose = false
    /** Камеру разрешили из листа (системное окно — в приложении): вернувшийся лист сразу открывает её, второй раз жать не нужно. */
    @Volatile var cameraAfterShow = false

    /** Экран мозга в приложении: из листа — с возвратом в лист, иначе — обычной страницей. */
    fun openBrain(ctx: Context) {
        val a = activity
        if (visible.value && a != null) a.openApp(settings = false, brain = true)
        else ctx.startActivity(Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_PAGE, MainActivity.brainPage()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/**
 * Сессия помощника — только вход: принимает вызов, решает режим, камеру и запись (как раньше) и открывает экран листа
 * [SheetActivity] через startAssistantActivity. Своего окна не рисует: окно сессии не задача — жесты листали приложение
 * под ним, а системные окна разрешений уходили под него.
 */
class AssistSession(context: Context) : VoiceInteractionSession(context) {

    override fun onCreate() {
        super.onCreate()
        Sheet.session = this
    }

    /** Своего окна у сессии нет: иначе оно лежит выше всех приложений — и листа, и системного окна разрешения (документация setUiEnabled). */
    override fun onPrepareShow(args: Bundle?, showFlags: Int) {
        super.onPrepareShow(args, showFlags)
        setUiEnabled(false)
    }

    override fun onCreateContentView(): View? = null

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        val app = App.instance
        val conv = app.conversation
        val settings = conv.state.value.settings
        val src = args?.getString("src")
        // На заблокированном экране по умолчанию ничего не открывается: сначала разблокировка.
        val locked = context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        if (locked && settings.lockScope == LockScope.OFF) {
            runCatching { startAssistantActivity(Intent(context, UnlockActivity::class.java)) }
            hide()
            return
        }
        // Заблокирован, но окно разрешено: только Ассистент с безобидными командами, без агентов.
        if (locked) { conv.selectMode(Modes.MAIN); conv.stopForLock() }
        // Вызов помощника: боковая кнопка, жест, экран блокировки, плитка в шторке. Уведомление, приложение, камера, выбор фото — не вызов.
        val call = src == null || src == "unlock" || src == "keyguard" || src == "tile" || src == "assist" || src == "test"
        // Режим запоминается; после 30 минут без дела кнопка снова открывает Ассистента.
        if (call && src != "unlock") {
            // Каждый вызов начинается с Ассистента: агент действует, пока окно открыто. Так не спросишь по ошибке у вчерашнего Переводчика.
            // Кроме случая, когда агент ещё занят прошлой просьбой или ответил только что (две минуты): окно свернули и вернулись за ответом.
            val st = conv.state.value
            val back = !(st.mode in st.busyModes || System.currentTimeMillis() - (st.saved.modeUse[st.mode] ?: 0L) < 120_000)
            // Чистый лист после 30 минут без дела — у всех режимов (Conversation.freshen; та же проверка — при каждом показе листа и приложения).
            conv.freshen()
            if (back) conv.selectMode(Modes.MAIN)
        }
        // Разблокировали кнопкой с карточки: окно перечитывает блокировку, отложенная просьба выполняется.
        val resumed = src == "unlock" && conv.afterUnlock()
        // Ответ своего сервера, который ждал за блокировкой, после разблокировки продолжается.
        if (src == "unlock") conv.resumePending()
        if (src == "unlock") Sheet.activity?.let { it.shows.intValue++ }
        // Вызов кнопкой (не из уведомления и не из приложения): голосовой режим сразу слушает без рук.
        val cur = conv.state.value.current
        if (call) {
            // Повторный вызов при открытой камере закрывает её; фото-режим откроет камеру заново ниже.
            Sheet.camera.value = false
            // Главное действие режима при вызове: фото — сразу камера; голос ждёт, пока зажмут микрофон.
            if (cur.primary == Primary.PHOTO && cur.accepts.photo &&
                context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) Sheet.camera.value = true
            // Вызов только открывает окно. Запись начинает человек: зажал микрофон и говорит, как в мессенджере.
            // Кроме «Слушать сразу» (Настройки → Как позвать Valet): вызов открывает окно уже слушающим.
            // Не для разблокировки, не на блокировке, не без микрофона и голоса, не когда запись уже идёт.
            if (src != "unlock" && settings.listenOnCall && !locked && !Sheet.camera.value && cur.accepts.voice &&
                context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
                app.voice.installed.value && !app.voice.recording.value) Sheet.autoListen.value++   // лист подхватит: TalkRow начинает запись без рук
        }
        if (Sheet.cameraAfterShow) {
            Sheet.cameraAfterShow = false
            if (!locked && context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) Sheet.camera.value = true
        }
        // Лист — экран своей задачи; уже открыт (за другим приложением) — тот же экран выходит вперёд (onNewIntent).
        // Обычный запуск, не startAssistantActivity: задача «помощника» (ACTIVITY_TYPE_ASSISTANT) лаунчер пропускает при
        // переключении свайпом — с листа уходили и не возвращались. Пока сессия показана, запуск из фона разрешён.
        val sheet = Intent(context, SheetActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(sheet) }.isFailure && runCatching { startAssistantActivity(sheet) }.isFailure) hide()
    }

    override fun onDestroy() {
        if (Sheet.session === this) Sheet.session = null
        super.onDestroy()
    }

    /** Блокировка: лист над ней не оставляем (разрешённое на блокировке открывается заново по кнопке). */
    override fun onLockscreenShown() { Sheet.activity?.finishNow(); hide() }
}

object SheetEvents {
    @Volatile var onHide: (() -> Unit)? = null
}
