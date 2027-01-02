package app.valet.assistant

import app.valet.assistant.core.Providers
import app.valet.assistant.brain.ChatMsg
import app.valet.assistant.core.Modes
import app.valet.assistant.actions.DndTimer
import app.valet.assistant.actions.Immich
import app.valet.assistant.actions.Reminders
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.collectLatest
import app.valet.assistant.core.Provider
import kotlinx.coroutines.flow.first
import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import app.valet.assistant.actions.ImmichLink
import app.valet.assistant.actions.Faceter
import app.valet.assistant.actions.FaceterLink
import app.valet.assistant.actions.GmailLink
import app.valet.assistant.core.files
import kotlinx.coroutines.flow.MutableStateFlow
import app.valet.assistant.brain.ApiBrain
import app.valet.assistant.brain.Brain
import app.valet.assistant.brain.FakeBrain
import app.valet.assistant.brain.HermesBrain
import app.valet.assistant.brain.HermesLink
import app.valet.assistant.core.BrainDesc
import app.valet.assistant.core.Brains
import app.valet.assistant.core.Conversation
import app.valet.assistant.core.Mode
import app.valet.assistant.core.Secrets
import app.valet.assistant.core.Store
import app.valet.assistant.notify.Notifier
import app.valet.assistant.assistant.SheetEvents
import app.valet.assistant.voice.Voice
import android.content.pm.ApplicationInfo
import app.valet.assistant.assistant.Sheet
import app.valet.assistant.media.Attachments

/**
 * Строка интерфейса из ресурсов (мультиязычность). Работает и в Compose, и вне его —
 * тексты, которые раньше были зашиты в код, перенесены в res/values/strings.xml.
 */
fun tr(@androidx.annotation.StringRes id: Int, vararg args: Any?): String = App.instance.texts().getString(id, *args)

/** Язык, на котором сейчас тексты: русский или английский (на телефоне с любым третьим языком тексты английские). Даты и адреса идут по нему же. */
val appLocale: java.util.Locale get() = java.util.Locale.forLanguageTag(tr(R.string.lang))

/** Текст на обоих языках: карточка в разговоре могла быть записана до смены языка. */
fun trBoth(@androidx.annotation.StringRes id: Int): Set<String> = both.get().map { it.getString(id) }.toSet()
private val both = Localized { listOf("en", "ru").map { l ->
    App.instance.createConfigurationContext(android.content.res.Configuration(App.instance.resources.configuration).apply { setLocale(java.util.Locale.forLanguageTag(l)) }).resources
} }

/** Русские ли сейчас тексты: от этого зависят регион поиска и язык адресов. */
val isRu: Boolean get() = appLocale.language == "ru"

/** Список с текстами, собранный под язык: сменили язык, соберётся заново. Иначе названия остались бы на языке запуска. [key] — ещё одна причина пересобрать. */
class Localized<T : Any>(private val key: () -> Any? = { null }, private val make: () -> T) {
    private var tag: String? = null
    private var value: T? = null
    @Synchronized fun get(): T { val now = appLocale.toLanguageTag() + "|" + key(); if (value == null || tag != now) { value = make(); tag = now }; return value!! }
}

/** Слова с числом: «1 событие / 2 события / 5 событий», «1 event / 2 events». Форму выбирает язык текстов. */
fun trp(@androidx.annotation.PluralsRes id: Int, n: Int): String = plural.get().getQuantityString(id, n, n)
private val plural = Localized {
    App.instance.createConfigurationContext(android.content.res.Configuration(App.instance.resources.configuration).apply { setLocale(appLocale) }).resources
}

/** Один процесс: сервис помощника, лист и приложение делят один разговор. */
class App : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    lateinit var conversation: Conversation
        private set
    lateinit var secrets: Secrets
        private set
    lateinit var voice: Voice
        private set

    /** Приложение на экране — уведомление об ответе не нужно. */
    val appVisible = MutableStateFlow(false)
    /** Ключ мозга есть — меняется при вставке ключа. */
    val keyVersion = MutableStateFlow(0)

    private val fake = FakeBrain()
    private val fakeHermes = FakeBrain { tr(R.string.hermes_no_link) }
    private val apiBrains = mutableMapOf<String, ApiBrain>()

    fun apiBrain(d: BrainDesc) = apiBrains.getOrPut(d.url + "|" + d.model + "|" + d.project) { ApiBrain(d, { secrets.get("key:${d.id}") }) }

    /** Подключить мозг по ключу: сервис, адрес (только у своего сервера), модель и сам ключ. Сначала описание, потом настройки — экран перечитает уже новое. */
    fun setApiBrain(p: Provider, url: String, model: String, key: String, folder: String = "") {
        if (p.id != conversation.state.value.settings.brainService) conversation.forgetApiHistories()
        val s = conversation.state.value.settings.copy(brainService = p.id, brainUrl = if (p.custom) url else "", brainModel = model, brainFolder = folder)
        Brains.use(s)
        conversation.updateSettings { it.copy(brainService = s.brainService, brainUrl = s.brainUrl, brainModel = s.brainModel, brainFolder = s.brainFolder) }
        saveProvider(p.id, s.brainUrl, model, folder, key)
        setKey(Brains.API, key)
    }

    // Несколько нейросетей: ключ и настройки каждой лежат отдельно, работает одна, выбранная. Переключение ключ заново не спрашивает.
    private fun saveProvider(id: String, url: String, model: String, folder: String, key: String) {
        secrets.put("pkey:$id", key); secrets.put("pcfg:$id", listOf(url, model, folder).joinToString("\n"))
    }
    /** Запомнить ещё одну нейросеть, не делая её рабочей: разговор и его память при этом не трогаем. */
    fun keepProvider(p: Provider, model: String, key: String) = saveProvider(p.id, "", model, "", key)
    /** Нейросети, ключи которых сохранены на телефоне. */
    fun savedProviders(): List<Provider> = Providers.all.filter { secrets.has("pkey:${it.id}") }
    /** Какая версия модели сохранена у этой нейросети. */
    fun savedModel(id: String): String = secrets.get("pcfg:$id").orEmpty().split("\n").getOrElse(1) { "" }
    /** Сделать рабочей другую сохранённую нейросеть. */
    fun switchProvider(id: String): Boolean {
        val p = Providers.byId(id) ?: return false
        val k = secrets.get("pkey:$id") ?: return false
        val c = secrets.get("pcfg:$id").orEmpty().split("\n")
        setApiBrain(p, c.getOrElse(0) { "" }, c.getOrElse(1) { "" }, k, c.getOrElse(2) { "" })
        return true
    }
    /** Стереть ключ рабочей нейросети; если сохранена ещё одна, работать начинает она. */
    fun forgetProvider() {
        val id = Brains.provider.id
        secrets.put("pkey:$id", null); secrets.put("pcfg:$id", null)
        val next = savedProviders().firstOrNull()
        if (next == null || !switchProvider(next.id)) setKey(Brains.API, null)
    }

    /** Hermes: адрес — в настройках, ключ телефона — в Keystore; сессии режимов — в разговоре. */
    val hermesBrain: HermesBrain by lazy {
        HermesBrain(Brains.hermes, ::hermesLink, { id -> conversation.hermesSession(id) }, { id, sid -> conversation.setHermesSession(id, sid) }, Attachments.brainDir(this))
    }

    fun hermesLink(): HermesLink? {
        val url = conversation.state.value.settings.hermesUrl.takeIf { it.isNotBlank() } ?: return null
        val token = secrets.get("key:hermes") ?: return null
        return HermesLink(url, token)
    }

    /** Подключить или отключить (null) Hermes: адрес и ключ телефона вместе; сессии режимов на старом сервере забываем. */
    fun setHermes(link: HermesLink?) {
        secrets.put("key:hermes", link?.token)
        conversation.updateSettings { it.copy(hermesUrl = link?.url.orEmpty()) }
        conversation.clearHermesSessions()
        keyVersion.value++
    }

    fun immichLink(): ImmichLink? {
        val url = conversation.state.value.settings.immichUrl.takeIf { it.isNotBlank() } ?: return null
        return ImmichLink(url, secrets.get("key:immich") ?: return null)
    }

    /** Подключить или отключить (null) фотосервер Immich: адрес и ключ вместе. */
    fun setImmich(link: ImmichLink?) {
        secrets.put("key:immich", link?.key)
        conversation.updateSettings { it.copy(immichUrl = link?.url.orEmpty()) }
        if (link == null) conversation.leave(Modes.IMMICH)
        keyVersion.value++
    }

    fun faceterLink(): FaceterLink? {
        val url = conversation.state.value.settings.faceterUrl.takeIf { it.isNotBlank() } ?: return null
        return FaceterLink(url, secrets.get("key:faceter") ?: return null)
    }

    /** Подключить или отключить (null) камеры Faceter: адрес и ключ вместе. */
    fun setFaceter(link: FaceterLink?) {
        secrets.put("key:faceter", link?.key)
        conversation.updateSettings { it.copy(faceterUrl = link?.url.orEmpty()) }
        Faceter.forget()
        if (link == null) conversation.leave(Modes.FACETER)
        keyVersion.value++
    }

    fun gmailLink(): GmailLink? {
        val user = conversation.state.value.settings.gmailUser.takeIf { it.isNotBlank() } ?: return null
        return GmailLink(user, secrets.get("key:gmail") ?: return null)
    }

    /** Подключить или отключить (null) почту Gmail: адрес и пароль приложения вместе. */
    fun setGmail(link: GmailLink?) {
        secrets.put("key:gmail", link?.pass)
        conversation.updateSettings { it.copy(gmailUser = link?.user.orEmpty()) }
        if (link == null) conversation.leave(Modes.GMAIL)
        keyVersion.value++
    }

    fun hasKey(brainId: String) = secrets.has("key:$brainId")
    /** Сохранённый ключ мозга — для проверки при входе на страницу и «sk-…3f9a» (не показываем целиком). */
    fun storedKey(brainId: String): String? = secrets.get("key:$brainId")

    fun setKey(brainId: String, key: String?) {
        secrets.put("key:$brainId", key)
        if (key != null && brainId == Brains.API) conversation.dropConnectCards()
        keyVersion.value++
    }

    /** «Улучшить промт»: нейросеть переписывает текст пользователя в ясную инструкцию. Нужен ключ; Hermes сюда не ходит. */
    suspend fun improvePrompt(title: String, text: String): Result<String> {
        val d = Brains.api
        if (!hasKey(d.id)) return Result.failure(Exception(tr(R.string.brain_no_key)))
        val out = StringBuilder(); var err: String? = null
        val none = object : app.valet.assistant.brain.ToolHost {
            override fun specs(mode: Mode) = emptyList<app.valet.assistant.brain.ToolSpec>()
            override suspend fun call(name: String, argumentsJson: String) = ""
        }
        val turn = app.valet.assistant.brain.Turn(Modes.builtin.first().copy(tools = false, prompt = ""), listOf(ChatMsg("user", text)), system = tr(R.string.improve_system, title.ifBlank { tr(R.string.mode_assistant) }))
        apiBrain(d).send(turn, none).collect { e ->
            when (e) { is app.valet.assistant.brain.BrainEvent.Delta -> out.append(e.text); is app.valet.assistant.brain.BrainEvent.Error -> err = e.text; else -> {} }
        }
        val res = out.toString().trim().trim('"', '«', '»').trim()
        return if (res.isNotEmpty()) Result.success(res) else Result.failure(Exception(err ?: tr(R.string.improve_failed)))
    }

    /** На какой язык переводить страницу, решают правила Переводчика (их пишет человек), а не язык приложения. Правил нет: на язык приложения. */
    private fun readerSystem(rules: String) = if (rules.isBlank()) tr(R.string.reader_system) else tr(R.string.reader_system_rules, rules.take(2000))

    /** Перевод одного куска страницы для чтения: разовая просьба со своей инструкцией, без команд и без памяти разговора. */
    suspend fun translatePart(text: String): Result<String> {
        val d = Brains.api
        if (!hasKey(d.id)) return Result.failure(Exception(tr(R.string.brain_no_key)))
        val out = StringBuilder(); var err: String? = null
        val none = object : app.valet.assistant.brain.ToolHost {
            override fun specs(mode: Mode) = emptyList<app.valet.assistant.brain.ToolSpec>()
            override suspend fun call(name: String, argumentsJson: String) = ""
        }
        val turn = app.valet.assistant.brain.Turn(Modes.builtin.first().copy(tools = false, prompt = ""), listOf(ChatMsg("user", text)), system = readerSystem(conversation.state.value.modes.firstOrNull { it.id == "translate" }?.prompt.orEmpty()))
        apiBrain(d).send(turn, none).collect { e ->
            when (e) { is app.valet.assistant.brain.BrainEvent.Delta -> out.append(e.text); is app.valet.assistant.brain.BrainEvent.Error -> err = e.text; else -> {} }
        }
        val res = out.toString().trim()
        return if (res.isNotEmpty()) Result.success(res) else Result.failure(Exception(err ?: tr(R.string.reader_failed)))
    }

    private fun brainFor(mode: Mode): Brain {
        val d = Brains.byId(mode.brain)
        return when {
            d.kind == BrainDesc.Kind.HERMES -> if (hermesLink() != null) hermesBrain else fakeHermes
            hasKey(d.id) -> apiBrain(d)
            else -> fake
        }
    }

    /** Сменили язык (в настройках Valet или в телефоне): встроенные агенты берут названия и подсказки на новом языке. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshLang()
        val now = appLocale.toLanguageTag()
        if (now == shownLang || !::conversation.isInitialized) return   // поворот экрана и тёмная тема сюда тоже приходят
        shownLang = now
        conversation.updateModes { Modes.localize(it) }
        Notifier.init(this)
    }

    private var shownLang = ""

    /** Язык, выбранный для Valet в настройках (у системы), или null: как в телефоне. Перечитывается при запуске, смене настроек и показе экрана. */
    @Volatile private var chosenLang: String? = null
    @Volatile private var chosenTexts: Pair<String, android.content.Context>? = null
    fun refreshLang() {
        chosenLang = runCatching { getSystemService(android.app.LocaleManager::class.java).applicationLocales }.getOrNull()?.takeIf { !it.isEmpty }?.get(0)?.language
    }

    /**
     * Откуда брать тексты. Обычно система сама отдаёт приложению выбранный язык. Но после обновления процесс иногда стартует
     * с языком телефона, хотя в настройках стоит другой: тогда всё было по-английски, пока язык не переключишь туда и обратно.
     * Поэтому сверяемся с выбором сами и, если система отстала, берём тексты нужного языка.
     */
    fun texts(): android.content.Context {
        val want = chosenLang ?: return this
        if (resources.configuration.locales[0].language == want) return this
        chosenTexts?.takeIf { it.first == want }?.let { return it.second }
        return createConfigurationContext(android.content.res.Configuration(resources.configuration).apply { setLocale(java.util.Locale.forLanguageTag(want)) }).also { chosenTexts = want to it }
    }

    @OptIn(FlowPreview::class)
    override fun onCreate() {
        super.onCreate()
        instance = this
        refreshLang()
        shownLang = appLocale.toLanguageTag()
        secrets = Secrets(this)
        HermesBrain.debuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        Immich.debuggable = HermesBrain.debuggable
        Faceter.debuggable = HermesBrain.debuggable
        Notifier.init(this)
        conversation = Conversation(this, scope, Store(this), ::brainFor, { mode, text -> Notifier.answer(this, mode, text) }, { if (hermesLink() != null) hermesBrain else null })
        // Ходы Hermes переживают закрытие приложения: дочитать при запуске и каждый раз, когда приложение или лист снова на экране.
        conversation.resumePending()
        scope.launch { appVisible.collect { if (it) conversation.resumePending() } }
        scope.launch { Sheet.visible.collect { if (it) conversation.resumePending() } }
        // Уборка вложений: при запуске и после каждой перемены (тише 5 с) — стёртое из разговора стирается и с телефона.
        conversation.state.map { it.saved }.distinctUntilChanged { a, b -> a === b }.debounce(5_000)
            .onEach { s -> withContext(Dispatchers.IO) { runCatching { Attachments.sweep(this@App, s.files()) } } }.launchIn(scope)
        Brains.use(conversation.state.value.settings)
        if (hasKey(Brains.API)) conversation.dropConnectCards()
        // Ключ, подключённый до появления нескольких нейросетей, тоже попадает в их список.
        if (hasKey(Brains.API) && !secrets.has("pkey:${Brains.provider.id}")) conversation.state.value.settings.let { s ->
            secrets.get("key:${Brains.API}")?.let { saveProvider(Brains.provider.id, s.brainUrl, s.brainModel, s.brainFolder, it) }
        }
        voice = Voice(this, scope)
        // Запись останавливаем сами: после hide() система микрофон не выключает.
        SheetEvents.onHide = { voice.cancel() }
        // Модель голоса грузим, только когда приложение или лист на экране: процесс теперь стартует и без экрана
        // (будильник напоминания, перезагрузка телефона, запрос модели от Писаря) — там 172 МБ в памяти не нужны.
        // Показали: греем модель. Три минуты не на экране: выгружаем, чтобы не держать память весь день.
        scope.launch {
            kotlinx.coroutines.flow.combine(appVisible, Sheet.visible) { a, b -> a || b }.distinctUntilChanged().drop(1).collect { shown ->
                if (shown) { voice.keep(); voice.warmUp() } else voice.releaseLater()
            }
        }
        // Сроки «Не беспокоить» и напоминаний — не на главном потоке.
        scope.launch(Dispatchers.IO) { DndTimer.check(this@App); Reminders.restore(this@App) }
    }

    companion object {
        lateinit var instance: App
            private set
    }
}
