package app.valet.assistant.actions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Составную фразу локальное правило не забирает. */
class RulesTest {
    @Test fun single() {
        assertFalse(Rules.isCompound("Поставь таймер на 5 минут"))
        assertFalse(Rules.isCompound("будильник на 7:30"))
        assertTrue(Rules.match("Поставь таймер на 5 минут") is Rules.Match.Timer)
    }

    @Test fun compound() {
        assertTrue(Rules.isCompound("Поставь будильник на 7:30 и таймер на одну минуту"))
        assertTrue(Rules.isCompound("таймер на 5 минут, а потом включи фонарик"))
        assertTrue(Rules.isCompound("будильник на 8:00 таймер на 2 минуты"))
        assertEquals(listOf("Поставь будильник на 7:30", "таймер на одну минуту"), Rules.parts("Поставь будильник на 7:30 и таймер на одну минуту"))
        val p = Rules.parts("таймер на 5 минут, а потом позвони маме")
        assertEquals(listOf("таймер на 5 минут", "позвони маме"), p)
        assertTrue(Rules.match(p[0]) is Rules.Match.Timer)
        assertEquals(null, Rules.match(p[1]))
    }

    @Test fun hhmm() {
        assertEquals(7 to 30, Rules.hhmm("7:30"))
        assertEquals(23 to 59, Rules.hhmm("23.59"))
        assertEquals(0 to 0, Rules.hhmm("00:00"))
        assertEquals(null, Rules.hhmm("25:70"))
        assertEquals(null, Rules.hhmm("24:00"))
        assertEquals(null, Rules.hhmm("7:60"))
        assertEquals(null, Rules.hhmm("7"))
        assertEquals(null, Rules.hhmm(null))
        assertEquals(Rules.Match.Alarm(7, 30), Rules.match("будильник на 7:30"))
        assertEquals(null, Rules.match("будильник на 25:70"))
    }

    @Test fun english() {
        assertEquals(Rules.Match.Torch(true), Rules.match("Turn on the flashlight"))
        assertEquals(Rules.Match.Torch(false), Rules.match("torch off"))
        assertEquals(Rules.Match.Timer(300, "5:00"), Rules.match("Set a timer for 5 minutes"))
        assertEquals(Rules.Match.Timer(30, "0:30"), Rules.match("timer for thirty seconds"))
        assertEquals(Rules.Match.Alarm(7, 0), Rules.match("Alarm at 7"))
        assertEquals(Rules.Match.Alarm(19, 30), Rules.match("set an alarm for 7:30 pm"))
        assertEquals(Rules.Match.Tool("ringer_set", """{"mode":"silent"}""", "volume.set"), Rules.match("Silent mode"))
        assertEquals(Rules.Match.Tool("dnd_set", """{"on":true,"minutes":120}""", "dnd.set"), Rules.match("Do not disturb for two hours"))
        assertEquals(Rules.Match.Tool("dnd_set", """{"on":false}""", "dnd.set"), Rules.match("turn off do not disturb"))
        assertEquals(Rules.Match.Tool("alarm_set", """{"time":"7:00","days":["mon","tue","wed","thu","fri"]}""", "alarm.set"), Rules.match("alarm at 7 am on weekdays"))
        assertEquals(null, Rules.match("what is the weather"))
        assertEquals(Rules.Match.Alarm(19, 30), Rules.match("alarm at 7 30 pm"))
        assertEquals(Rules.Match.Alarm(19, 0), Rules.match("Alarm at 7 p.m."))
        assertEquals(Rules.Match.Alarm(0, 0), Rules.match("alarm at 12 am"))
        assertEquals(Rules.Match.Alarm(6, 0), Rules.match("wake me up at 6"))
        assertEquals(Rules.Match.Timer(600, "10:00"), Rules.match("10 minute timer"))
        assertEquals(Rules.Match.Tool("dnd_set", """{"on":true,"minutes":120}""", "dnd.set"), Rules.match("turn on do not disturb for two hours"))
        assertEquals(Rules.Match.Tool("alarm_set", """{"time":"6:00","days":["mon","tue","wed","thu","fri"]}""", "alarm.set"), Rules.match("wake me up at 6 on weekdays"))
        assertEquals(false, Rules.isRestart("clear chat with mom"))
        // Всё, что не команда целиком, телефон сам не выполняет.
        for (p in listOf("set an alarm for a nap", "cancel the alarm at 7", "alarm for 10 minutes", "alarm at 7 tonight", "alarm at 13 am",
            "timer for half an hour", "timer for twenty five minutes", "set a second timer for 10 minutes", "timer for 0 minutes", "timer for 100000 hours",
            "is the flashlight on", "olympic torch relay", "remind me in 5 minutes to set a timer", "alarm at 7 every weekday", "timer for 1 hour 30 minutes", "what happens if I leave the timer on for 5 minutes"))
            assertEquals(p, null, Rules.match(p))
        assertEquals(true, Rules.isRestart("Start over"))
        assertEquals(true, Rules.isCompound("set a timer for 5 minutes and turn on the torch"))
    }

    /** «Скопируй в буфер»: только короткая просьба целиком, а не любая фраза со словом «копия». */
    @Test fun copy() {
        for (p in listOf("Скопируй", "скопируй это", "Сохраним его в буфер.", "сохрани перевод в буфер обмена", "копируй в буфер", "Copy it", "copy to clipboard", "save this to the clipboard", "please copy the translation"))
            assertEquals(p, true, Rules.isCopy(p))
        for (p in listOf("сохрани", "сохрани это в заметки", "скопируй файл на диск", "как скопировать текст на айфоне", "copy the file to the desktop", "save it"))
            assertEquals(p, false, Rules.isCopy(p))
        assertEquals("Заголовок\nжирный и код\n\nабзац", app.valet.assistant.core.plainAnswer("## Заголовок\n**жирный** и `код`\n\nабзац"))
    }

    /** «Открой перевод» у Переводчика: короткая просьба целиком. */
    @Test fun openPage() {
        for (p in listOf("Открой", "ну открой все", "Давай, открой её", "открой перевод", "покажи всю страницу", "открой полный перевод", "Open it", "show the full translation"))
            assertEquals(p, true, Rules.isOpenPage(p))
        for (p in listOf("открой телеграм", "покажи погоду", "как открыть счет в банке", "open the door", "переведи открой"))
            assertEquals(p, false, Rules.isOpenPage(p))
    }
}
