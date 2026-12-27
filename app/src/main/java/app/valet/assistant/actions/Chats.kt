package app.valet.assistant.actions

import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.os.Process

/**
 * Чаты мессенджеров по названию. Мессенджеры сами сообщают системе ярлыки недавних и частых чатов (долгое нажатие на значок,
 * меню «Поделиться»); помощнику по умолчанию система их показывает. Берём только названия, сверяем на телефоне
 * и открываем чат самим ярлыком. Переписку не читаем и читать не можем.
 */
object Chats {
    class Chat(val app: String, val title: String, val info: ShortcutInfo)

    private val APPS = listOf(
        "org.telegram.messenger", "org.telegram.messenger.web", "org.telegram.plus", "org.thunderdog.challegram",
        "com.whatsapp", "com.whatsapp.w4b", "com.viber.voip", "org.thoughtcrime.securesms", "com.vkontakte.android", "com.vk.im", "ru.oneme.app",
    )

    /** Система показывает ярлыки только помощнику по умолчанию (и главному экрану). */
    fun allowed(ctx: Context) = runCatching { ctx.getSystemService(LauncherApps::class.java).hasShortcutHostPermission() }.getOrDefault(false)

    fun list(ctx: Context): List<Chat> {
        val la = ctx.getSystemService(LauncherApps::class.java)
        val pm = ctx.packageManager
        return APPS.flatMap { pkg ->
            val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrNull() ?: return@flatMap emptyList()
            fun ask(flags: Int) = la.getShortcuts(LauncherApps.ShortcutQuery().setPackage(pkg).setQueryFlags(flags), Process.myUserHandle()).orEmpty()
            val base = LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED
            // Ярлыки из уведомлений о сообщениях система отдаёт не всем: не дала, берём обычные.
            val found = runCatching { ask(base or LauncherApps.ShortcutQuery.FLAG_MATCH_CACHED) }.getOrElse { runCatching { ask(base) }.getOrDefault(emptyList()) }
            found.filter { it.isEnabled }.mapNotNull { s ->
                val title = (s.longLabel ?: s.shortLabel)?.toString()?.trim().orEmpty()
                if (title.isEmpty()) null else Chat(label, title, s)
            }
        }.distinctBy { it.info.`package` + "|" + it.info.id }
    }

    fun open(ctx: Context, c: Chat): Result<Unit> = runCatching { ctx.getSystemService(LauncherApps::class.java).startShortcut(c.info, null, null) }

    private val NOISE = setOf("группа", "группу", "группе", "чат", "чате", "канал", "канале", "переписка", "переписку", "беседа", "беседу", "диалог", "про", "the", "group", "chat", "channel", "conversation")
    internal fun words(s: String) = s.lowercase().replace('ё', 'е').split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 2 && it !in NOISE }

    /** Подходит ли название: каждое слово просьбы встречается в названии (началом слова; так «стройк» найдёт «Стройка»). */
    internal fun matches(title: String, query: String): Boolean {
        val q = words(query); val t = words(title)
        return q.any { it.length >= 3 } && q.all { w -> t.any { like(w, it) } }
    }

    /** Одно ли это слово в разных формах: «стройку» и «Стройка», «Машей» и «Маша». «Маша» и «Машина» уже разные: расходятся больше чем на два знака. */
    internal fun like(a: String, b: String): Boolean {
        if (a == b) return true
        val common = a.commonPrefixWith(b).length
        return common >= 3 && common >= maxOf(a.length, b.length) - 2
    }

    /** Чаты, подходящие под слова человека; [app] сужает до одного мессенджера. Точное совпадение названия побеждает остальные. */
    fun find(all: List<Chat>, query: String, app: String?): List<Chat> {
        val pool = if (app.isNullOrBlank()) all else all.filter { c -> words(app).any { c.app.lowercase().contains(it) } || translit(app).any { c.app.lowercase().contains(it) } }
        val hits = pool.filter { matches(it.title, query) }
        val exact = hits.filter { words(it.title) == words(query) }
        // Дальше те, где слова просьбы стоят в названии как есть, и только потом похожие формы.
        val whole = hits.filter { c -> words(c.title).let { t -> words(query).all { it in t } } }
        return exact.ifEmpty { whole.ifEmpty { hits } }
    }

    /** «телеграм», «ватсап» по-русски: названия приложений в системе латиницей. */
    private fun translit(app: String): List<String> = words(app).mapNotNull { w ->
        when { w.startsWith("телег") -> "telegram"; w.startsWith("ватс") || w.startsWith("вотс") || w.startsWith("уотс") -> "whatsapp"; w.startsWith("вайб") -> "viber"; w.startsWith("сигн") -> "signal"; w.startsWith("вк") || w.startsWith("вконт") -> "vk"; else -> null }
    }
}
