package app.valet.assistant.actions

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import app.valet.assistant.app.MainActivity
import app.valet.assistant.assistant.Sheet
import java.io.File

/**
 * Открыть экран другого приложения. Из листа — поверх листа (лист — экран своей задачи, SheetActivity).
 */
object Launch {
    fun activity(ctx: Context, intent: Intent): Result<Unit> = runCatching {
        // Проверяем заранее: «нет приложения» — ошибка сразу, а не тихо после hide().
        if (intent.resolveActivity(ctx.applicationContext.packageManager) == null && intent.`package` == null) error("no_activity")
        start(ctx, intent)
    }

    /** Из листа — с экрана листа: чужое окно ложится поверх, лист остаётся в своей задаче (свайп — назад к нему). */
    private fun start(ctx: Context, intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Два поиска подряд для Android одинаковы: запрос лежит в extras, а их он не сравнивает. Уже открытое приложение он просто
        // показал бы, а новый запрос потерял. Своя метка делает каждый поиск новым.
        if (intent.action in SEARCHES) intent.identifier = java.util.UUID.randomUUID().toString()
        val a = Sheet.activity
        if (Sheet.visible.value && a != null) a.startActivity(intent) else ctx.applicationContext.startActivity(intent)
    }

    /**
     * Открыть файл от мозга системным приложением (FileProvider «…files», кэш hermes/). Без проверки заранее: на content:// с
     * типом resolveActivity видит не все приложения (видимость пакетов Android 11+) — ловим «нет приложения» при запуске.
     */
    /** Телефон заблокирован: ничего не открываем, вместо этого просим разблокировать. */
    /** Страница для чтения с переводом (карточка «Читать перевод» у Переводчика). На заблокированном телефоне сначала разблокировка. */
    fun read(ctx: Context, url: String, title: String): Result<Unit> =
        if (askUnlock(ctx)) Result.success(Unit) else runCatching { start(ctx, app.valet.assistant.media.ReaderActivity.intent(ctx, url, title)) }

    private fun askUnlock(ctx: Context): Boolean {
        if (!ctx.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) return false
        runCatching { start(ctx, Intent(ctx, app.valet.assistant.assistant.UnlockActivity::class.java)) }
        return true
    }

    fun openFile(ctx: Context, path: String): Result<Unit> = if (askUnlock(ctx)) Result.success(Unit) else if (path.startsWith("content://")) openMedia(ctx, path) else runCatching {
        val f = File(path)
        // Снимок, найденный в Immich: у нас лежит только уменьшенная копия. Открываем сам снимок в Immich, там его можно листать с соседними.
        IMMICH.matchEntire(f.name)?.groupValues?.get(1)?.let { id ->
            val link = app.valet.assistant.App.instance.immichLink()
            if (link != null && inImmich(ctx, id)) return@runCatching
        }
        // Установочные файлы от сервера не открываем: один тап до установщика.
        if (f.extension.lowercase() in setOf("apk", "apks", "xapk", "apkm")) error("no_activity")
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"
        try { start(ctx, Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
        catch (e: ActivityNotFoundException) { error("no_activity") }
    }

    /** Открыть фото или видео из галереи телефона (content://media/…) системным просмотрщиком. */
    fun openMedia(ctx: Context, uri: String): Result<Unit> = if (askUnlock(ctx)) Result.success(Unit) else runCatching {
        val u = android.net.Uri.parse(uri)
        val mime = ctx.contentResolver.getType(u) ?: if ("/video/" in uri) "video/*" else "image/*"
        // Так камера открывает свой последний кадр в галерее: снимок встаёт на своё место среди соседних, и его можно листать в обе стороны.
        // Обычный просмотр показывает один снимок без листания, он остаётся запасным путём.
        try { start(ctx, Intent(REVIEW).setDataAndType(u, mime)) }
        catch (e: ActivityNotFoundException) {
            try { start(ctx, Intent(Intent.ACTION_VIEW).setDataAndType(u, mime)) }
            catch (e2: ActivityNotFoundException) { error("no_activity") }
        }
    }

    /** Снимок в приложении Immich. Приложения нет: false, и снимок открывается на телефоне. Страницу сервера в браузере не открываем. */
    private fun inImmich(ctx: Context, id: String): Boolean =
        // Ссылку отдаём только самому приложению Immich, а не любому, кто объявил такой же адрес.
        ASSET_ID.matches(id) && runCatching { start(ctx, Intent(Intent.ACTION_VIEW, android.net.Uri.parse("immich://asset?id=$id")).setPackage("app.alextran.immich")) }.isSuccess

    /** Снимки из разговора в своём просмотре: [index] открыт первым, остальные листаются. Снимки из галереи телефона сюда не идут. */
    fun view(ctx: Context, paths: List<String>, index: Int, captions: Map<String, String> = emptyMap(), links: Map<String, String> = emptyMap()): Result<Unit> =
        if (askUnlock(ctx)) Result.success(Unit)
        else runCatching { start(ctx, app.valet.assistant.media.ViewerActivity.intent(ctx, paths, index, paths.map { captions[it].orEmpty() }, paths.map { links[it].orEmpty() })) }

    /**
     * Камера или запись в приложении Faceter. Ссылку отдаём самому приложению; такую ссылку оно не знает, тогда просто открываем его.
     * Приложения на телефоне нет: остаётся страница в браузере.
     */
    fun faceter(ctx: Context, url: String): Result<Unit> = if (askUnlock(ctx)) Result.success(Unit) else runCatching {
        val uri = android.net.Uri.parse(url)
        if (uri.scheme != "https") error("no_activity")
        try { start(ctx, Intent(Intent.ACTION_VIEW, uri).setPackage(FACETER)) }
        catch (e: ActivityNotFoundException) {
            val app = ctx.packageManager.getLaunchIntentForPackage(FACETER)
            try { start(ctx, app ?: Intent(Intent.ACTION_VIEW, uri)) } catch (e2: ActivityNotFoundException) { error("no_activity") }
        }
    }
    private const val FACETER = "io.faceter.faceter"

    /** Этот снимок найден в Immich, и приложение Immich стоит на телефоне: в просмотре есть кнопка «Открыть в Immich». */
    fun inImmichApp(ctx: Context, path: String): Boolean = IMMICH.matches(File(path).name) &&
        runCatching { ctx.packageManager.getPackageInfo("app.alextran.immich", 0) }.isSuccess

    /**
     * Нажали на найденный снимок. Immich подключён: снимок из галереи телефона открываем тоже в Immich, если он там есть
     * (ищем по имени файла, недолго). Нет его там, сервер молчит или Immich не подключён, тогда галерея телефона.
     */
    suspend fun openPhoto(ctx: Context, path: String): Result<Unit> {
        if (askUnlock(ctx)) return Result.success(Unit)
        val me = app.valet.assistant.App.instance
        val link = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { me.immichLink() }
        if (link != null && path.startsWith("content://")) {
            val meta = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching {
                ctx.contentResolver.query(android.net.Uri.parse(path), arrayOf(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, android.provider.MediaStore.MediaColumns.DATE_TAKEN), null, null, null)
                    ?.use { c -> if (c.moveToFirst()) c.getString(0) to c.getLong(1) else null }
            }.getOrNull() }
            val id = meta?.first?.let { Immich.idByName(link, it, meta.second) }
            if (id != null && inImmich(ctx, id)) return Result.success(Unit)
        }
        return openFile(ctx, path)
    }

    /** Поиск в YouTube: сразу результаты в приложении; его нет, тогда страница поиска в браузере. */
    fun youtube(ctx: Context, query: String): Result<Unit> = runCatching {
        try { start(ctx, Intent(Intent.ACTION_SEARCH).setPackage("com.google.android.youtube").putExtra("query", query)) }
        catch (e: ActivityNotFoundException) { start(ctx, Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://www.youtube.com/results?search_query=" + android.net.Uri.encode(query)))) }
    }

    /**
     * Поиск в Gmail. Готовый запрос снаружи приложение не принимает (проверено на телефоне: закрывается само), а веб-версия
     * требует входа. Поэтому открываем Gmail и кладём запрос в буфер обмена: человеку остаётся нажать на поиск и вставить.
     */
    fun mail(ctx: Context, query: String): Result<Unit> = runCatching {
        val open = ctx.packageManager.getLaunchIntentForPackage("com.google.android.gm") ?: error("no_activity")
        start(ctx, open)
        // Запрос кладём после того, как Gmail открылся, одной строкой и с пометкой «личное»: система не покажет его в подсказке буфера.
        val clip = android.content.ClipData.newPlainText("Gmail", query.replace(Regex("\\s+"), " ").trim().take(200))
        clip.description.extras = android.os.PersistableBundle().apply { putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true) }
        ctx.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(clip)
    }

    private val SEARCHES = setOf(Intent.ACTION_SEARCH, android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
    private const val REVIEW = "com.android.camera.action.REVIEW"
    private val ASSET_ID = Regex("[0-9a-fA-F-]{20,}")
    private val IMMICH = Regex("""immich_([0-9a-fA-F-]{20,})\.jpg""")

    /** Спросить доступы Android. Из листа — прямо поверх листа; из приложения — приложение. */
    fun askPermissions(ctx: Context, perms: List<String>) {
        val a = Sheet.activity
        val list = perms.joinToString(",")
        if (Sheet.visible.value && a != null) a.askPermissions(perms)
        else ctx.applicationContext.startActivity(Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(MainActivity.EXTRA_ASK_PERM, list))
    }
}
