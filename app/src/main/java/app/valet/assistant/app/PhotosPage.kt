package app.valet.assistant.app

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.valet.assistant.App
import app.valet.assistant.R
import app.valet.assistant.actions.Launch
import app.valet.assistant.actions.Registry
import app.valet.assistant.core.Policy
import app.valet.assistant.tr
import app.valet.assistant.ui.Group
import app.valet.assistant.ui.Item
import app.valet.assistant.ui.MNote
import app.valet.assistant.ui.ScrollPage
import app.valet.assistant.ui.Sw
import app.valet.assistant.ui.TopBar

/**
 * «Фото и видео»: Ассистент ищет снимки в телефоне по дате, альбому и геометке, без сети.
 * Поиск в своём фотосервере Immich живёт у агента Immich: он подключается на своей странице.
 */
@Composable
fun PhotosPage(a: MainActivity) {
    val app = App.instance
    val state by app.conversation.state.collectAsState()
    @Suppress("UNUSED_VARIABLE") val r = a.resumed.intValue // перечитать доступы после системного окна

    TopBar(tr(R.string.reg_photos), onBack = a::back)
    ScrollPage {
        Group(null) {
            val t = Registry.byId("photos.search")
            val on = Registry.policy(state.settings, t.id) != Policy.OFF
            Item(tr(R.string.photos_phone), tr(R.string.photos_phone_sub), end = { Sw(on) }) {
                app.conversation.updateSettings { it.copy(policy = it.policy + (t.id to if (on) Policy.OFF else Policy.AUTO)) }
            }
            val miss = Registry.runtimeMissing(a, t)
            if (on) {
                if (miss.isEmpty()) Item(tr(R.string.photos_access), tr(R.string.photos_access_ok))
                else Item(tr(R.string.photos_access), tr(R.string.photos_access_no), trailing = tr(R.string.act_allow)) { Launch.askPermissions(a, miss) }
            }
        }
        MNote(tr(R.string.photos_phone_note), Modifier.padding(start = 26.dp, end = 22.dp, top = 4.dp, bottom = 20.dp))
    }
}
