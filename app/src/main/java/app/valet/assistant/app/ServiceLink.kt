package app.valet.assistant.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.unit.dp
import app.valet.assistant.App
import app.valet.assistant.R
import app.valet.assistant.actions.Faceter
import app.valet.assistant.actions.FaceterLink
import app.valet.assistant.actions.Gmail
import app.valet.assistant.actions.GmailLink
import app.valet.assistant.actions.Immich
import app.valet.assistant.actions.ImmichLink
import app.valet.assistant.brain.CheckResult
import app.valet.assistant.brain.HermesBrain
import app.valet.assistant.core.Modes
import app.valet.assistant.tr
import app.valet.assistant.ui.Item
import app.valet.assistant.ui.MNote
import app.valet.assistant.ui.PrimaryButton
import app.valet.assistant.ui.SetCard
import app.valet.assistant.ui.StatusItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Подключение агента к его сервису (Faceter, Immich, Gmail) прямо на странице агента: адрес и ключ (у Gmail адрес почты и пароль приложения), «Подключить», итог проверки.
 * Подключён: состояние, адрес и «Отключить». Ключ лежит в защищённом хранилище телефона.
 */
@Composable
fun ServiceLink(modeId: String) {
    val me = App.instance
    val faceter = modeId == Modes.FACETER
    val gmail = modeId == Modes.GMAIL
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val state by me.conversation.state.collectAsState()
    val keyV by me.keyVersion.collectAsState()
    val saved = remember(keyV, state.settings.faceterUrl, state.settings.immichUrl, state.settings.gmailUser) { when { faceter -> me.faceterLink()?.let { it.url to it.key }; gmail -> me.gmailLink()?.let { it.user to it.pass }; else -> me.immichLink()?.let { it.url to it.key } } }
    var url by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    suspend fun check(u: String, k: String): CheckResult =
        if (faceter) Faceter.check(FaceterLink(u, k)) else if (gmail) Gmail.check(GmailLink(u, k)) else withContext(Dispatchers.IO) { Immich.check(ImmichLink(u, k)) }

    // Знак сервиса и пара слов, что умеет агент: на странице места много, в списке агентов значков нет.
    Column(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
        androidx.compose.material3.Icon(androidx.compose.ui.res.painterResource(when { faceter -> R.drawable.ic_faceter; gmail -> R.drawable.ic_gmail; else -> R.drawable.ic_immich }), null,
            Modifier.size(52.dp), tint = app.valet.assistant.ui.Ink.ink)
        androidx.compose.material3.Text(state.modes.firstOrNull { it.id == modeId }?.hint.orEmpty(), fontSize = 14.sp, lineHeight = 20.sp, color = app.valet.assistant.ui.Ink.soft,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp))
    }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    fun web(url: String) { runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } }
    // Что это за сервис, словами его сайта, и ссылка на сайт. У Gmail объяснять нечего.
    if (!gmail) app.valet.assistant.ui.PageSection(tr(R.string.svc_about)) {
        androidx.compose.material3.Text(tr(if (faceter) R.string.faceter_about else R.string.immich_about), fontSize = 15.sp, lineHeight = 21.sp, color = app.valet.assistant.ui.Ink.ink,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 14.dp))
        Item(tr(R.string.svc_site, if (faceter) "faceter.cam" else "immich.app"), divider = true) { web(if (faceter) "https://faceter.cam" else "https://immich.app") }
    }
    // Не подключён: по шагам, где взять адрес и ключ. У Gmail ссылкой служит сам второй шаг, у Faceter строка с инструкцией под шагами.
    if (saved == null) app.valet.assistant.ui.PageSection(tr(R.string.svc_how)) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            tr(when { faceter -> R.string.faceter_steps; gmail -> R.string.gmail_steps; else -> R.string.immich_steps }).split("\n").filter { it.isNotBlank() }.forEachIndexed { i, step ->
                Row {
                    androidx.compose.material3.Text("${i + 1}", fontSize = 15.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, color = app.valet.assistant.ui.Ink.accent, modifier = Modifier.width(24.dp))
                    // Шаг со знаком «@» в начале сам является ссылкой: синий, по нажатию открывает страницу, где выдают пароль.
                    val link = step.trim().startsWith("@")
                    androidx.compose.material3.Text(step.trim().removePrefix("@"), fontSize = 15.sp, lineHeight = 21.sp, color = if (link) app.valet.assistant.ui.Ink.accent else app.valet.assistant.ui.Ink.ink,
                        fontWeight = if (link) androidx.compose.ui.text.font.FontWeight.SemiBold else null,
                        modifier = Modifier.weight(1f).let { if (link) it.clickable { web("https://myaccount.google.com/apppasswords") } else it })
                }
            }
        }
        if (faceter) Item(tr(R.string.faceter_guide), divider = true) { web("https://faceter.cam/ru/mcp/") }
    }
    SetCard {
        if (saved == null) Column(Modifier.padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 14.dp)) {
            Field(url, tr(if (faceter) R.string.faceter_addr_ph else if (gmail) R.string.gmail_addr_ph else R.string.immich_addr_ph), bad = status?.first == false && url.isNotEmpty() && !(if (gmail) Gmail.okUser(url) else url.startsWith("https://"))) { url = it.trim(); status = null }
            Spacer(Modifier.height(8.dp))
            Field(key, tr(if (faceter) R.string.faceter_key_ph else if (gmail) R.string.gmail_key_ph else R.string.immich_key_ph), paste = { clipboard.getText()?.text?.trim()?.let { key = it; status = null } }) { key = if (gmail) it else it.trim(); status = null }
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.End) {
                PrimaryButton(tr(if (checking) R.string.key_checking else R.string.hermes_connect), enabled = !checking && url.length > 8 && key.length > 10) {
                    val u = if (faceter || gmail) url else url.trimEnd('/')
                    val k = if (gmail) Gmail.cleanPass(key) else key
                    checking = true; status = null
                    scope.launch {
                        val res = check(u, k)
                        checking = false; status = res.ok to res.text
                        if (res.ok) {
                            if (faceter) me.setFaceter(FaceterLink(u, k)) else if (gmail) me.setGmail(GmailLink(u, k)) else me.setImmich(ImmichLink(u, k))
                            // Подключили, значит агент нужен: включаем его кнопку в окне.
                            me.conversation.editMode(modeId) { it.copy(enabled = true) }
                            url = ""; key = ""
                        }
                    }
                }
            }
            StatusLine(checking, status.takeIf { it?.first == false }, "")
        } else {
            LaunchedEffect(saved) {
                checking = true
                val res = check(saved.first, saved.second)
                checking = false; status = res.ok to res.text
            }
            val st = status
            if (checking || st == null) StatusItem(null, tr(R.string.conn_checking))
            else StatusItem(st.first, if (st.first) st.second else tr(R.string.conn_bad, st.second))
            Item(tr(R.string.set_brain_url), if (gmail) saved.first else HermesBrain.host(saved.first).substringBefore('/'))
            Item(tr(R.string.hermes_disconnect), tr(if (faceter) R.string.faceter_disconnect_sub else if (gmail) R.string.gmail_disconnect_sub else R.string.immich_disconnect_sub), chevron = false, divider = false) {
                if (faceter) me.setFaceter(null) else if (gmail) me.setGmail(null) else me.setImmich(null)
                status = null
            }
        }
    }
    MNote(tr(when {
        faceter && saved == null -> R.string.faceter_note
        faceter -> R.string.faceter_note_on
        gmail && saved == null -> R.string.gmail_note
        gmail -> R.string.gmail_note_on
        saved == null -> R.string.photos_cloud_note
        else -> R.string.photos_cloud_note_on
    }))
}
