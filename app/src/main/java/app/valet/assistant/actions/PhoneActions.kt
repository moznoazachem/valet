package app.valet.assistant.actions

import android.content.Context
import android.content.Intent
import android.provider.AlarmClock

/**
 * Действия на телефоне через интенты «Часов» (класс D: отмена не гарантирована).
 * Google DeskClock принимает все шесть интентов.
 */
object PhoneActions {

    fun setTimer(context: Context, seconds: Int, label: String? = null): Result<Unit> = runCatching {
        val intent = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (label != null) intent.putExtra(AlarmClock.EXTRA_MESSAGE, label)
        context.startActivity(intent)
    }

    /** [days] — дни повтора (java.util.Calendar.MONDAY…); пусто — один раз. */
    fun setAlarm(context: Context, hour: Int, minute: Int, label: String? = null, days: List<Int> = emptyList()): Result<Unit> = runCatching {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (days.isNotEmpty()) intent.putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, ArrayList(days))
        if (label != null) intent.putExtra(AlarmClock.EXTRA_MESSAGE, label)
        context.startActivity(intent)
    }

    fun showTimers(context: Context) = runCatching {
        context.startActivity(Intent(AlarmClock.ACTION_SHOW_TIMERS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

}

/** Локальные правила: короткие точные команды, без сети и без мозга. */
object Rules {
    sealed interface Match {
        data class Timer(val seconds: Int, val title: String) : Match
        data class Alarm(val hour: Int, val minute: Int) : Match
        data class Torch(val on: Boolean) : Match
        /**
         * Действие телефона с готовыми параметрами: выполняется тем же кодом, что и по просьбе мозга ([PhoneTools]),
         * только без мозга и без сети. [toolId] — строка в «Действиях на телефоне», чью настройку слушаем.
         */
        data class Tool(val fn: String, val args: String, val toolId: String) : Match
    }

    /** «до семи», «до девяти» — числительные в родительном падеже; цифры и именительный берёт [number]. */
    private val hoursGen = mapOf("часа" to 1, "двух" to 2, "трех" to 3, "четырех" to 4, "пяти" to 5, "шести" to 6, "семи" to 7, "восьми" to 8,
        "девяти" to 9, "десяти" to 10, "одиннадцати" to 11, "двенадцати" to 12)

    /**
     * Короткие однозначные команды, которые телефон выполняет сам: «Не беспокоить» (в том числе «до 9 утра» и «на два часа»),
     * режим звука, будильник по дням. Фраза должна совпасть целиком — всё, что длиннее или
     * сказано иначе, уходит мозгу.
     */
    private fun tool(phrase: String, now: Long): Match.Tool? {
        val w = phrase.lowercase().replace('ё', 'е').replace(Regex("[.,!?«»\"]"), " ").replace(Regex("\\s+"), " ").trim()
        if (w.split(' ').size > 10) return null   // правила ниже сверяют фразу целиком, лишнего не возьмут
        fun m(re: String) = Regex("^(?:$re)$").find(w)
        val please = "(?:пожалуйста )?"

        // — Не беспокоить
        val dnd = "(?:режим )?не беспоко(?:ить|й)(?: меня)?"
        m("$please(?:выключи|отключи|сними|убери) $dnd")?.let { return Match.Tool("dnd_set", """{"on":false}""", "dnd.set") }
        m("$please(?:включи |поставь )?$dnd")?.let { return Match.Tool("dnd_set", """{"on":true}""", "dnd.set") }
        m("$please(?:включи |поставь )?$dnd на (\\S+) (минут\\S*|час\\S*)")?.let { r ->
            val n = number(r.groupValues[1]) ?: return null
            return Match.Tool("dnd_set", """{"on":true,"minutes":${if (r.groupValues[2].startsWith("час")) n * 60 else n}}""", "dnd.set")
        }
        m("$please(?:включи |поставь )?$dnd на (час|полчаса)")?.let { r ->
            return Match.Tool("dnd_set", """{"on":true,"minutes":${if (r.groupValues[1] == "час") 60 else 30}}""", "dnd.set")
        }
        m("$please(?:включи |поставь )?$dnd до (\\S+)(?: час\\S*)?(?: (утра|дня|вечера|ночи))?(?: (завтра|завтрашнего дня))?")?.let { r ->
            val t = r.groupValues[1]
            var (h, min) = hhmm(t) ?: ((number(t) ?: hoursGen[t])?.let { it to 0 } ?: return null)
            if (h !in 0..23) return null
            when (r.groupValues[2]) { "вечера", "дня" -> if (h < 12) h += 12; "ночи" -> if (h == 12) h = 0 }
            val c = java.util.Calendar.getInstance().apply { timeInMillis = now; set(java.util.Calendar.HOUR_OF_DAY, h); set(java.util.Calendar.MINUTE, min); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0) }
            // Время уже прошло — значит, речь о завтрашнем дне («до 9 утра» вечером).
            if (c.timeInMillis <= now + 60_000) c.add(java.util.Calendar.DAY_OF_YEAR, 1)
            return Match.Tool("dnd_set", """{"on":true,"until":"${Phone.iso(c.timeInMillis)}"}""", "dnd.set")
        }

        // — Режим звука
        m("$please(?:включи|поставь)(?: на)? (?:вибрацию|виброрежим|вибро)|на вибрацию|вибрация")?.let { return Match.Tool("ringer_set", """{"mode":"vibrate"}""", "volume.set") }
        m("$please(?:включи |поставь (?:на )?)?(?:без звука|беззвучный(?: режим)?)|выключи звук")?.let { return Match.Tool("ringer_set", """{"mode":"silent"}""", "volume.set") }
        m("$please(?:включи звук|со звуком|верни звук|режим со звуком)")?.let { return Match.Tool("ringer_set", """{"mode":"sound"}""", "volume.set") }

        // — Будильник по дням
        m("$please(?:поставь |заведи )?будильник на (\\S+)(?: (утра|вечера))? (по будням|каждый день|по выходным|ежедневно)")?.let { r ->
            val t = r.groupValues[1]
            var (h, min) = hhmm(t) ?: (number(t)?.let { it to 0 } ?: return null)
            if (r.groupValues[2] == "вечера" && h < 12) h += 12
            if (h !in 0..23) return null
            val days = when (r.groupValues[3]) { "по будням" -> """"mon","tue","wed","thu","fri""""; "по выходным" -> """"sat","sun""""; else -> """"mon","tue","wed","thu","fri","sat","sun"""" }
            return Match.Tool("alarm_set", """{"time":"%d:%02d","days":[$days]}""".format(h, min), "alarm.set")
        }
        return toolEn(w, now)
    }

    /** Те же короткие команды по-английски: «do not disturb until 9 am», «silent mode», «alarm at 7 on weekdays». */
    private fun toolEn(w: String, now: Long): Match.Tool? {
        fun m(re: String) = Regex("^(?:$re)$").find(w)
        val please = "(?:please )?"
        val dnd = "(?:do not disturb|don\\W?t disturb(?: me)?|dnd)(?: mode)?"
        m("$please(?:turn off|switch off|disable|stop) $dnd|$please$dnd off")?.let { return Match.Tool("dnd_set", """{"on":false}""", "dnd.set") }
        m("$please(?:turn on |switch on |enable |set )?$dnd(?: on)?")?.let { return Match.Tool("dnd_set", """{"on":true}""", "dnd.set") }
        m("$please(?:turn on |switch on |enable |set )?$dnd for (\\S+) (minute\\S*|hour\\S*)")?.let { r ->
            val n = number(r.groupValues[1]) ?: return null
            return Match.Tool("dnd_set", """{"on":true,"minutes":${if (r.groupValues[2].startsWith("hour")) n * 60 else n}}""", "dnd.set")
        }
        m("$please(?:turn on |switch on |enable |set )?$dnd for (half an hour|an hour)")?.let { r -> return Match.Tool("dnd_set", """{"on":true,"minutes":${if (r.groupValues[1] == "an hour") 60 else 30}}""", "dnd.set") }
        m("$please(?:turn on |switch on |enable |set )?$dnd (?:until|till) (.+)")?.let { r ->
            var (h, min) = clockEn(r.groupValues[1]) ?: return null
            val c = java.util.Calendar.getInstance().apply { timeInMillis = now; set(java.util.Calendar.HOUR_OF_DAY, h); set(java.util.Calendar.MINUTE, min); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0) }
            if (c.timeInMillis <= now + 60_000) c.add(java.util.Calendar.DAY_OF_YEAR, 1)
            return Match.Tool("dnd_set", """{"on":true,"until":"${Phone.iso(c.timeInMillis)}"}""", "dnd.set")
        }
        m("$please(?:turn on |switch to |set |put (?:it |the phone )?on )?(?:vibrate|vibration)(?: mode)?")?.let { return Match.Tool("ringer_set", """{"mode":"vibrate"}""", "volume.set") }
        m("$please(?:turn on |switch to |set |put (?:it |the phone )?on )?(?:silent|mute)(?: mode)?|${please}mute(?: the phone)?|${please}turn off (?:the )?sound")?.let { return Match.Tool("ringer_set", """{"mode":"silent"}""", "volume.set") }
        m("$please(?:turn on (?:the )?sound|sound on|unmute(?: the phone)?|turn (?:the )?sound (?:back )?on)")?.let { return Match.Tool("ringer_set", """{"mode":"sound"}""", "volume.set") }
        m("$please(?:set |wake me up )?(?:an? )?alarm (?:at|for) (.+?) (on weekdays|every day|daily|on weekends)|${please}wake me (?:up )?at (.+?) (on weekdays|every day|daily|on weekends)")?.let { r ->
            val (h, min) = clockEn(r.groupValues[1].ifEmpty { r.groupValues[3] }) ?: return null
            val days = when (r.groupValues[2].ifEmpty { r.groupValues[4] }) { "on weekdays" -> """"mon","tue","wed","thu","fri""""; "on weekends" -> """"sat","sun""""; else -> """"mon","tue","wed","thu","fri","sat","sun"""" }
            return Match.Tool("alarm_set", """{"time":"%d:%02d","days":[$days]}""".format(h, min), "alarm.set")
        }
        return null
    }

    /** «7», «7:30», «7 30», «7 pm», «7:30pm», «seven am», «7 p.m.» → часы и минуты в сутках. Всё остальное («7 tonight», «10 minutes») не время. */
    internal fun clockEn(s: String): Pair<Int, Int>? {
        val r = Regex("^(\\d{1,2}|[a-z]+)(?:[:. ](\\d{2}))? ?(am|pm|a m|p m|a\\.m\\.?|p\\.m\\.?|o\\W?clock)?$").find(s.trim()) ?: return null
        var h = number(r.groupValues[1]) ?: return null
        val min = r.groupValues[2].toIntOrNull() ?: 0
        val half = r.groupValues[3].filter { it.isLetter() }
        if (half == "am" || half == "pm") { if (h !in 1..12) return null; if (half == "pm" && h < 12) h += 12; if (half == "am" && h == 12) h = 0 }
        return if (h in 0..23 && min in 0..59) h to min else null
    }

    private val numbers = mapOf(
        "одну" to 1, "одна" to 1, "один" to 1, "две" to 2, "два" to 2, "три" to 3, "четыре" to 4, "пять" to 5,
        "шесть" to 6, "семь" to 7, "восемь" to 8, "девять" to 9, "десять" to 10, "пятнадцать" to 15,
        "двадцать" to 20, "тридцать" to 30, "сорок" to 40,
        "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10,
        "eleven" to 11, "twelve" to 12, "fifteen" to 15, "twenty" to 20, "thirty" to 30, "forty" to 40, "forty-five" to 45, "sixty" to 60,
    )

    private fun number(word: String): Int? = word.toIntOrNull() ?: numbers[word]

    /** «7:30», «07.30» → часы и минуты; вне 0–23 и 0–59 («25:70») — null. Одно место и для правил, и для alarm_set мозга. */
    fun hhmm(s: String?): Pair<Int, Int>? {
        val m = Regex("^(\\d{1,2})[:.](\\d{2})$").find(s ?: return null) ?: return null
        val h = m.groupValues[1].toInt(); val min = m.groupValues[2].toInt()
        return if (h in 0..23 && min in 0..59) h to min else null
    }

    /** «Скопируй», «сохрани в буфер», «copy it»: последний ответ кладётся в буфер обмена. Только короткая фраза целиком. */
    fun isCopy(phrase: String): Boolean {
        val w = phrase.lowercase().replace('ё', 'е').replace(Regex("[.,!?]"), " ").trim().replace(Regex("\\s+"), " ")
        if (w.split(' ').size > 7) return false
        val what = "( (это|его|ее|их|перевод|ответ|текст|все|сюда|мне|пожалуйста))*"
        val it = "( (it|this|that|the translation|the answer|the text|the reply|everything))?"
        return Regex("^(пожалуйста )?(с?копируй|скопировать|скопируем)$what( в буфер( обмена)?)?( пожалуйста)?$" +
            "|^(пожалуйста )?(сохрани|сохраним|сохранить|положи|закинь|добавь|запиши|отправь)$what в буфер( обмена)?( пожалуйста)?$" +
            "|^(please )?copy$it( (to|into) (the |my )?clipboard)?( please)?$" +
            "|^(please )?(save|put)$it (to|in|into|on) (the |my )?clipboard( please)?$").matches(w)
    }

    /** «Открой», «открой перевод», «покажи всю страницу», «open it»: у Переводчика это значит открыть страницу с переводом. Только короткая фраза целиком. */
    fun isOpenPage(phrase: String): Boolean {
        val w = phrase.lowercase().replace('ё', 'е').replace(Regex("[.,!?]"), " ").trim().replace(Regex("\\s+"), " ")
        if (w.split(' ').size > 7) return false
        return Regex("^(ну )?(давай )?(ну )?(пожалуйста )?(открой|открывай|открыть|откроем|покажи|показать|давай)( (мне|ее|его|это|эту|все|всю|весь|страницу|страничку|статью|перевод|полный|полностью|целиком|пожалуйста))*$" +
            "|^(please )?(open|show)( (me|it|this|that|the|page|article|translation|full|whole|everything|all))*( please)?$").matches(w)
    }

    /** «Начни заново», «забудь разговор», «очисти чат» — стереть разговор режима (с подтверждением). */
    fun isRestart(phrase: String): Boolean {
        val w = phrase.lowercase().replace('ё', 'е').replace(Regex("[.,!?]"), " ").trim()
        if (w.split(Regex("\\s+")).size > 5) return false
        return Regex("(начн(и|ем)|давай) (все |разговор )?(заново|сначала|с начала)|(забудь|сотри|очисти|удали) (этот |весь |наш )?(разговор|чат|переписку|историю|контекст)|новый (разговор|чат)" +
            "|^(let\\W?s )?start (over|again|from scratch)$|^(please )?(forget|clear|erase|delete|wipe) (this |the |our |whole )?(conversation|chat|history|context)$|^new (conversation|chat)$").containsMatchIn(w)
    }

    /** Связки между просьбами: «и», «а ещё», «потом», «затем», «плюс», запятая, точка с запятой. */
    private val joiner = Regex("(?iu)\\s*(?:[,;]\\s*(?:а потом|а затем|а ещё|а еще|а также|и потом|и ещё|и еще|потом|затем|и|а)?|\\s(?:а потом|а затем|а ещё|а еще|а также|и потом|и ещё|и еще|потом|затем|плюс|и|and then|and also|then|and|plus|also)\\s)\\s*")

    /** Части составной фразы; одна часть — фраза одиночная. */
    fun parts(phrase: String): List<String> = phrase.split(joiner).map { it.trim(' ', '.', '!', '?') }.filter { it.isNotBlank() }

    /** В фразе больше одной просьбы: по связке или по двум разным действиям — такую фразу локальное правило не берёт. */
    fun isCompound(phrase: String): Boolean {
        val w = phrase.lowercase()
        val kinds = listOf("таймер", "будильник", "фонар").count { w.contains(it) } + listOf("timer", "alarm", "torch", "flashlight").count { w.contains(it) }
        return kinds > 1 || parts(phrase).size > 1
    }

    fun match(phrase: String, now: Long = System.currentTimeMillis()): Match? {
        tool(phrase, now)?.let { return it }
        val words = phrase.lowercase().replace(Regex("[.,!?]"), " ").split(Regex("\\s+")).filter { it.isNotBlank() }
        // «включи / выключи фонарик» — коротко и без вариантов
        if (words.size <= 3 && words.any { it.startsWith("фонар") }) {
            if (words.any { it.startsWith("выкл") || it == "погаси" || it == "убери" }) return Match.Torch(false)
            if (words.any { it.startsWith("вкл") || it == "зажги" || it == "посвети" } || words.size == 1) return Match.Torch(true)
        }
        if ("таймер" in words) {
            val i = words.indexOfFirst { it.startsWith("минут") || it.startsWith("секунд") || it.startsWith("час") }
            if (i > 0) {
                val n = number(words[i - 1]) ?: return null
                val unit = words[i]
                val seconds = when {
                    unit.startsWith("секунд") -> n
                    unit.startsWith("час") -> n * 3600
                    else -> n * 60
                }
                if (n !in 1..86_400 || seconds !in 1..86_400) return null
                val title = when {
                    unit.startsWith("секунд") -> "0:%02d".format(n)
                    unit.startsWith("час") -> "$n:00:00"
                    else -> "$n:00"
                }
                return Match.Timer(seconds, title)
            }
        }
        // То же по-английски, и только фраза целиком: «turn on the flashlight», «timer for 5 minutes», «alarm at 7:30 pm».
        // Вопрос («is the flashlight on»), отмена («cancel the alarm at 7») и всё с лишними словами уходят нейросети.
        val en = phrase.lowercase().replace(Regex("[,!?\"]"), " ").replace(Regex("\\s+"), " ").trim().trimEnd('.')
        fun e(re: String) = Regex("^(?:please )?(?:$re)(?: please)?$").find(en)
        val light = "(?:the |my )?(?:torch|flashlight|flash light)"
        e("(?:turn|switch) off $light|(?:turn|switch) $light off|$light off")?.let { return Match.Torch(false) }
        e("(?:turn|switch) on $light|(?:turn|switch) $light on|$light on|$light")?.let { return Match.Torch(true) }
        e("(?:set |start )?(?:a |the )?timer (?:for |of )?(\\S+) (seconds?|secs?|minutes?|mins?|hours?)|(\\S+)[ -](second|minute|hour) timer")?.let { r ->
            val n = number(r.groupValues[1].ifEmpty { r.groupValues[3] }) ?: return null
            val unit = r.groupValues[2].ifEmpty { r.groupValues[4] }
            val seconds = when { unit.startsWith("sec") -> n.toLong(); unit.startsWith("hour") -> n * 3600L; else -> n * 60L }
            if (seconds !in 1..86_400) return null
            return Match.Timer(seconds.toInt(), when { unit.startsWith("sec") -> "0:%02d".format(n); unit.startsWith("hour") -> "$n:00:00"; else -> "$n:00" })
        }
        e("(?:set |wake me up |wake me )?(?:an? |the )?alarm (?:at|for) (.+)|wake me (?:up )?at (.+)")?.let { r ->
            clockEn(r.groupValues[1].ifEmpty { r.groupValues[2] })?.let { (h, m) -> return Match.Alarm(h, m) }
        }
        if ("будильник" in words) {
            val na = words.indexOf("на")
            if (na >= 0 && na + 1 < words.size) {
                val t = words[na + 1]
                hhmm(t)?.let { (h, m) -> return Match.Alarm(h, m) }
                number(t)?.takeIf { it in 0..23 }?.let { return Match.Alarm(it, 0) }
            }
        }
        return null
    }
}
