package app.valet.assistant.app

import app.valet.assistant.ui.Led
import app.valet.assistant.brain.ApiBrain
import app.valet.assistant.core.Brains
import app.valet.assistant.core.Providers
import app.valet.assistant.core.Provider
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.layout.Spacer
import app.valet.assistant.ui.PrimaryButton
import androidx.compose.foundation.shape.RoundedCornerShape
import kotlinx.coroutines.Dispatchers
import app.valet.assistant.R
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import app.valet.assistant.tr
import androidx.compose.ui.graphics.Color
import app.valet.assistant.App
import androidx.compose.foundation.shape.CircleShape
import app.valet.assistant.ui.H2
import app.valet.assistant.ui.BaseText
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import app.valet.assistant.ui.Ink
import androidx.compose.foundation.layout.Row
import app.valet.assistant.ui.Ic
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.withContext
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Box
import kotlinx.coroutines.launch
import app.valet.assistant.core.BrainDesc
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import app.valet.assistant.ui.IconBtn
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import androidx.compose.foundation.clickable
import androidx.compose.runtime.LaunchedEffect
import app.valet.assistant.voice.PisarLink

/** Состояние ключа: поле, проверка, итог. Состояние держится снаружи, чтобы кнопку можно было поставить отдельно. */
class KeyCtl(val brain: BrainDesc) {
    var key by mutableStateOf("")
    var checking by mutableStateOf(false)
    /** Итог одной строкой: true — подключено (text = «отвечает за 0,4 с»), false — что не так. */
    var status by mutableStateOf<Pair<Boolean, String>?>(null)
    val canCheck get() = !checking && key.length > 10
    fun connect(scope: CoroutineScope, onDone: (() -> Unit)? = null) = connect(scope, key, onDone)

    /** [k] — проверяемый ключ: из поля или взятый у Писаря (тот в поле не показываем вовсе). */
    /** Сервис выбран руками ([Providers]); пусто — узнаём по виду ключа. */
    var service by mutableStateOf("")
    /** Адрес своего сервера (сервис «Свой сервер»). */
    var url by mutableStateOf("")
    /** Яндекс: идентификатор каталога. */
    var folder by mutableStateOf("")

    /** [k] — проверяемый ключ: из поля или взятый у Писаря (тот в поле не показываем вовсе). [forced] — сервис известен заранее. */
    private fun connect(scope: CoroutineScope, k: String, onDone: (() -> Unit)?, forced: Provider? = null) {
        if (checking || k.length <= 10) return
        val app = App.instance
        val p = forced ?: Providers.byId(service) ?: Providers.fromKey(k) ?: run { status = false to tr(R.string.key_whose); return }
        val base = if (p.custom) Providers.customUrl(url) ?: run { status = false to tr(R.string.key_bad_url); return } else p.url
        val fold = folder.trim()
        if (p.dialect == "yandex" && fold.isEmpty()) { status = false to tr(R.string.key_need_folder); return }
        checking = true; status = null
        scope.launch {
            // Спрашиваем у сервиса его модели, берём подходящую и пробуем ею ответить.
            val (desc, r) = withContext(Dispatchers.IO) {
                // У GigaChat и Яндекса список моделей спрашивается по-своему: берём нашу первую, запасная подставится сама.
                val d = Brains.apiDesc(p, base, if (p.dialect.isEmpty()) Providers.pick(p, ApiBrain.models(base, k)) else p.models.first(), fold)
                d to ApiBrain(d, { k }).check(k)
            }
            checking = false
            status = r.ok to r.text
            okTitle = tr(R.string.key_ok, desc.title)
            if (r.ok) { app.setApiBrain(p, base, desc.model, k, fold); key = ""; onDone?.invoke() }
        }
    }
    /** «DeepSeek подключён» — с именем сервиса, который узнали по ключу. */
    var okTitle by mutableStateOf("")

    /** В Гига Писаре уже есть ключ одного из сервисов (voice/PisarLink.kt): можно взять его, а не вводить второй раз. */
    private var pisarHas: List<Provider> = emptyList()
    var inPisar by mutableStateOf(false)
    /** Сколько ключей можно взять у Писаря (тех нейросетей, которых здесь ещё нет). */
    var pisarCount by mutableStateOf(0)
    suspend fun lookInPisar() {
        val saved = App.instance.savedProviders().map { it.id }.toSet()
        pisarHas = withContext(Dispatchers.IO) { Providers.all.filterNot { it.custom || it.dialect.isNotEmpty() || it.id in saved }.filter { PisarLink.hasBrainKey(App.instance, it.id) } }
        pisarCount = pisarHas.size
        inPisar = pisarHas.isNotEmpty()
    }

    /**
     * «Скопировать» ключи из Гига Писаря: все, какие у него есть и которых здесь ещё нет. Каждый проверяется и сохраняется;
     * рабочей остаётся та нейросеть, что была, а если не было никакой, то первая из принятых.
     */
    fun takeFromPisar(scope: CoroutineScope, onDone: (() -> Unit)? = null) {
        if (checking) return
        val list = pisarHas.ifEmpty { return }
        val app = App.instance
        val wasOn = if (app.hasKey(Brains.API)) Brains.provider.id else null
        checking = true; status = null
        // Копируем на общем потоке приложения, а не страницы: страница перерисовывается после первого же принятого ключа,
        // и её собственная работа оборвалась бы на полпути, оставив «Проверяю» навсегда.
        app.scope.launch {
            var firstOk: Provider? = null
            var okText: String? = null
            var last: Pair<Boolean, String>? = null
            try {
            for (p in list) {
                val k = withContext(Dispatchers.IO) { PisarLink.brainKey(app, p.id) }?.trim()
                if (k.isNullOrBlank()) continue
                val (desc, r) = withContext(Dispatchers.IO) {
                    val d = Brains.apiDesc(p, p.url, Providers.pick(p, ApiBrain.models(p.url, k)))
                    d to ApiBrain(d, { k }).check(k)
                }
                last = r.ok to r.text
                // Принятый ключ только запоминаем. Рабочей нейросеть становится один раз, в конце, и только если до этого не было никакой.
                if (r.ok) { app.keepProvider(p, desc.model, k); if (firstOk == null) { firstOk = p; okText = r.text; okTitle = tr(R.string.key_ok, desc.title) } }
            }
            if (wasOn == null) firstOk?.let { app.switchProvider(it.id) } else if (firstOk != null) app.keyVersion.value++
            } finally {
                checking = false
                status = if (firstOk != null) true to okText!! else last ?: (false to tr(R.string.key_pisar_gone))
            }
            lookInPisar()
            if (firstOk != null) onDone?.invoke()
        }
    }
}

@Composable
fun rememberKeyCtl(brain: BrainDesc) = remember(brain.id) { KeyCtl(brain) }

/** Строка итога подключения — общая для ключа API и для Hermes: [status] = подключено → (true, «отвечает за 0,4 с»), иначе (false, что не так). */
@Composable
fun StatusLine(checking: Boolean, status: Pair<Boolean, String>?, okTitle: String, okExtra: String? = null, reserve: Boolean = false) {
    val st = status
    Box(Modifier.fillMaxWidth().then(if (reserve) Modifier.heightIn(min = 66.dp) else Modifier)) {
        if (!checking && st == null) return@Box
        val fg = if (!checking && st?.first == false) Ink.danger else Ink.ink
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Led(when { checking -> Ink.local; st?.first == true -> Ink.okDot; else -> Ink.danger })
            Spacer(Modifier.width(10.dp))
            Column {
                when {
                    checking -> Text(tr(R.string.key_connecting), fontSize = 14.sp, color = fg)
                    st?.first == true -> {
                        Text(okTitle, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(st.second + if (okExtra != null) " · $okExtra" else "", fontSize = 12.5.sp, color = Ink.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    else -> Text(st?.second.orEmpty(), fontSize = 14.sp, color = fg)
                }
            }
        }
    }
}
