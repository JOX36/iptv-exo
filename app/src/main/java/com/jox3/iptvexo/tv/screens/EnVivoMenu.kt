package com.jox3.iptvexo.tv.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.jox3.iptvexo.R
import com.jox3.iptvexo.tv.LocalShellChrome
import com.jox3.iptvexo.tv.Nav
import com.jox3.iptvexo.tv.Route
import com.jox3.iptvexo.tv.data.Category
import com.jox3.iptvexo.tv.data.Channel
import com.jox3.iptvexo.tv.data.ChannelLogos
import com.jox3.iptvexo.tv.data.NowOn
import com.jox3.iptvexo.tv.data.SavedItem
import com.jox3.iptvexo.tv.data.Section
import com.jox3.iptvexo.tv.data.TvRepo
import com.jox3.iptvexo.tv.player.LocalLive
import com.jox3.iptvexo.tv.ui.FocusSurface
import com.jox3.iptvexo.tv.ui.Jx
import com.jox3.iptvexo.tv.ui.JxIcon
import com.jox3.iptvexo.tv.ui.RemoteImage
import com.jox3.iptvexo.tv.ui.Type
import kotlinx.coroutines.delay

private val Neon = Color(0xFF00E5FF)
private val LiveRed = Color(0xFFFF2D55)
/** Fondo de los paneles: oscuro pero transparente, para seguir viendo el canal detrás. */
private val Glass = Color(0x99060A12)
private val GlassRail = Color(0xB3060A12)
/** Los paneles ocupan un tercio de la pantalla (el canal se sigue viendo en los otros dos). */
private val PaneW = 330.dp
private val CatText = Type.H2.copy(fontSize = 22.sp)
private val ChText = Type.H2.copy(fontSize = 17.sp)
private const val FAV = "__fav"
private const val RECENT = "__recent"

/**
 * Fondo de la sección En vivo en JOX3 En Vivo: el canal ocupa toda la pantalla y el menú
 * ([EnVivoMenu]) va encima, por la izquierda, con fondo semitransparente.
 */
/** El último canal que sonaba (para seguir en él al volver de Ajustes u otra pantalla). */
private object LastWatched { var ch: Channel? = null; var list: List<Channel> = emptyList(); var group = "" }

@Composable
fun OrbitBackdrop() {
    val live = LocalLive.current
    val chrome = LocalShellChrome.current
    LaunchedEffect(Unit) {
        chrome.railHidden = true
        // Al volver de Ajustes (o de cualquier pantalla) sigue el canal que se estaba viendo
        if (live.current == null) LastWatched.ch?.let { live.play(it, LastWatched.list.ifEmpty { listOf(it) }, LastWatched.group) }
    }
    LaunchedEffect(live.current?.id) { live.current?.let { LastWatched.ch = it; LastWatched.list = live.channels; LastWatched.group = live.group } }
    DisposableEffect(Unit) { onDispose { chrome.railHidden = false; live.previewBounds = null } }
    Box(Modifier.fillMaxSize().background(Color(0xFF05070D)).onGloballyPositioned { live.previewBounds = it.boundsInRoot() })
}

private enum class Pane { None, Now, Cats, Favs, Sports, Search }

/**
 * Menú de JOX3 En Vivo (sale con Atrás desde la pantalla completa):
 *  barra izquierda: Buscar · Qué dan ahora (casita) · Categorías · Favoritos · Partidos · Ajustes · perfil.
 *  Categorías: lista → al elegir una, sus canales (logo, nombre y lo que dan ahora).
 *  Elegir canal → pantalla completa sin nada encima. Atrás desde el menú vuelve al canal.
 */
@Composable
fun EnVivoMenu(repo: TvRepo, nav: Nav, accounts: List<com.jox3.iptvexo.tv.data.Account> = emptyList()) {
    val live = LocalLive.current
    var pane by remember { mutableStateOf(Pane.None) }
    var cat by remember { mutableStateOf<Category?>(null) }
    var theme by remember { mutableStateOf<String?>(null) }
    val railReq = remember { FocusRequester() }
    val paneReq = remember { FocusRequester() }

    fun watch(ch: Channel, list: List<Channel>, group: String) {
        if (live.current?.id != ch.id) live.play(ch, list, group)
        live.enterFullscreen()
    }
    fun open(p: Pane) { pane = p; cat = null; theme = null }

    LaunchedEffect(Unit) { delay(60); runCatching { railReq.requestFocus() } }

    Box(Modifier.fillMaxSize().onPreviewKeyEvent { ev ->
        if (ev.nativeKeyEvent.keyCode != android.view.KeyEvent.KEYCODE_BACK) return@onPreviewKeyEvent false
        // Atrás: canales → categorías → barra → volver al canal a pantalla completa
        if (ev.type == KeyEventType.KeyUp) when {
            pane == Pane.Cats && cat != null -> cat = null
            pane == Pane.Now && theme != null -> theme = null
            pane != Pane.None -> pane = Pane.None
            live.current != null -> live.enterFullscreen()
            else -> return@onPreviewKeyEvent false
        }
        true
    }) {
        if (pane == Pane.None) {
            // ── Barra izquierda (solo cuando no hay panel abierto) ──
            Column(Modifier.width(120.dp).fillMaxHeight().background(GlassRail).padding(vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("● EN VIVO", style = Type.Small, color = LiveRed, modifier = Modifier.padding(bottom = 12.dp))
                RailBtn(R.drawable.tv_ic_search, "Buscar", Modifier) { open(Pane.Search) }
                RailBtn(R.drawable.tv_ic_home, "Ahora", Modifier.focusRequester(railReq)) { open(Pane.Now) }
                RailBtn(R.drawable.tv_ic_list, "Categorías", Modifier) { open(Pane.Cats) }
                RailBtn(R.drawable.tv_ic_star, "Favoritos", Modifier) { open(Pane.Favs) }
                RailBtn(R.drawable.tv_ic_ball, "Partidos", Modifier) { open(Pane.Sports) }
                RailBtn(R.drawable.tv_ic_settings, "Ajustes", Modifier) { nav.open(Route.Settings) }
                Spacer(Modifier.weight(1f))
                val pc = com.jox3.iptvexo.tv.LocalProfile.current
                pc.profile?.let { p -> Box(Modifier.width(92.dp)) { com.jox3.iptvexo.tv.ProfileRailButton(p, false, pc.switch) } }
            }
        } else {
            // ── Un solo panel a la izquierda (semitransparente: el canal se sigue viendo) ──
            val c = cat; val t = theme
            when (pane) {
                Pane.Cats -> if (c == null) CatsPane(repo, accounts, paneReq) { cat = it } else ChannelsPane(repo, c, paneReq, ::watch)
                Pane.Favs -> ChannelsPane(repo, Category(FAV, "Favoritos"), paneReq, ::watch)
                Pane.Now -> NowPane(repo, t, paneReq, onTheme = { theme = it }) { ch, list -> watch(ch, list, t ?: "Qué dan ahora") }
                Pane.Sports -> Box(Modifier.width(720.dp).fillMaxHeight().background(Glass)) { MatchesScreen(repo) }
                Pane.Search -> SearchPane(repo, paneReq, ::watch)
                Pane.None -> Unit
            }
        }
    }
    // El foco entra en lo que se abrió; al cerrar, vuelve a la barra
    LaunchedEffect(pane, cat?.id, theme) {
        delay(140)
        runCatching { if (pane == Pane.None) railReq.requestFocus() else if (pane != Pane.Sports) paneReq.requestFocus() }
    }
}

@Composable
private fun RailBtn(icon: Int, label: String, modifier: Modifier, selected: Boolean = false, onClick: () -> Unit) {
    FocusSurface(onClick = onClick, modifier = modifier.width(92.dp).height(66.dp), shape = RoundedCornerShape(14.dp),
        container = if (selected) Color(0x3300E5FF) else Color.Transparent, content = if (selected) Neon else Jx.TextSoft,
        focusedContainer = Neon, focusedContent = Color(0xFF04121A), focusedScale = 1.05f) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            JxIcon(icon, 24.dp, androidx.tv.material3.LocalContentColor.current, label)
            Text(label, style = Type.Small, maxLines = 1, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

@Composable
private fun PaneTitle(t: String) = Text(t, style = Type.H1, color = Neon, maxLines = 1, overflow = TextOverflow.Ellipsis,
    modifier = Modifier.padding(start = 18.dp, end = 12.dp, top = 22.dp, bottom = 8.dp))

@Composable
private fun CatsPane(repo: TvRepo, accounts: List<com.jox3.iptvexo.tv.data.Account>, req: FocusRequester, onPick: (Category) -> Unit) {
    val sel: Category? = null
    val lib = repo.library
    val catV = lib.catVersion.intValue
    // Con varias listas: las categorías de todas, unidas por nombre y en orden alfabético
    // (primero se muestran las de esta lista y enseguida se completan con las demás)
    val lists = remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    val cats by produceState<List<Category>?>(null, catV, accounts.size) {
        value = runCatching { repo.shownCategories(Section.LIVE) }.getOrDefault(emptyList())
        if (accounts.size > 1) runCatching { com.jox3.iptvexo.tv.data.MergedCats.build(repo, accounts) }.getOrNull()?.let { m ->
            lists.value = m.associate { "merged:" + it.key to it.lists }
            value = m.map { it.asCategory() }
        }
    }
    Column(Modifier.width(PaneW).fillMaxHeight().background(Glass)) {
        PaneTitle("Categorías")
        val all = listOf(Category(FAV, "Favoritos"), Category(RECENT, "Recientes")) + cats.orEmpty()
        if (cats == null) Text("Cargando…", style = Type.Label, color = Jx.TextSoft, modifier = Modifier.padding(18.dp))
        else LazyColumn(Modifier.fillMaxSize().focusRequester(req), contentPadding = PaddingValues(start = 10.dp, end = 10.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            items(all, key = { it.id }) { c ->
                val on = c.id == sel?.id
                FocusSurface(onClick = { onPick(c) }, modifier = Modifier.fillMaxWidth().height(48.dp),
                    container = if (on) Color(0x3300E5FF) else Color.Transparent, content = if (on) Neon else Jx.Text,
                    focusedContainer = Neon, focusedContent = Color(0xFF04121A), focusedScale = 1.02f) {
                    Box(Modifier.fillMaxSize().padding(horizontal = 14.dp), contentAlignment = Alignment.CenterStart) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(com.jox3.iptvexo.tv.data.Names.categoryLabel(c.name), style = CatText, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false))
                            // En cuántas de tus listas está esta categoría
                            lists.value[c.id]?.takeIf { it > 1 }?.let { n -> Text("  ×$n", style = Type.Small, color = Jx.Muted) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChannelsPane(repo: TvRepo, cat: Category, req: FocusRequester, onWatch: (Channel, List<Channel>, String) -> Unit) {
    val lib = repo.library
    val live = LocalLive.current
    val favKey = if (cat.id == FAV) lib.favorites.size else -1
    val chans by produceState<List<Channel>?>(null, cat.id, favKey) {
        value = runCatching {
            when (cat.id) {
                FAV -> lib.favorites.filter { it.kind == "live" }.mapIndexed { i, s -> Channel(s.id, s.name, ChannelLogos.logoFor(s.image, s.name), s.categoryId, i + 1) }
                RECENT -> lib.recentChannels.mapIndexed { i, s -> Channel(s.id, s.name, ChannelLogos.logoFor(s.image, s.name), s.categoryId, i + 1) }
                else -> com.jox3.iptvexo.tv.data.MergedCats.find(cat.id)?.let { com.jox3.iptvexo.tv.data.MergedCats.channels(repo, it) }
                    ?: repo.channels(cat.id)
            }
        }.getOrDefault(emptyList())
    }
    val name = com.jox3.iptvexo.tv.data.Names.categoryLabel(cat.name)
    Column(Modifier.width(PaneW).fillMaxHeight().background(Glass)) {
        PaneTitle(name)
        val l = chans
        when {
            l == null -> Text("Cargando canales…", style = Type.Label, color = Jx.TextSoft, modifier = Modifier.padding(18.dp))
            l.isEmpty() -> Text(if (cat.id == FAV) "Aún no tienes favoritos. En un canal, mantén OK para agregarlo." else "Sin canales",
                style = Type.Label, color = Jx.TextSoft, modifier = Modifier.padding(18.dp))
            else -> LazyColumn(Modifier.fillMaxSize().focusRequester(req), contentPadding = PaddingValues(start = 10.dp, end = 10.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                itemsIndexed(l, key = { _, c -> c.id }) { _, ch ->
                    ChannelLine(repo, ch, playing = live.current?.id == ch.id, fav = lib.isFavorite("live", ch.id),
                        onClick = { onWatch(ch, l, name) },
                        onLong = { lib.toggleFavorite(SavedItem("live", ch.id, ch.name, ch.logo, categoryId = ch.categoryId)) })
                }
            }
        }
    }
}

/** Fila de canal: logo, número y nombre, y lo que dan ahora con su barra de avance. */
@Composable
private fun ChannelLine(repo: TvRepo, ch: Channel, playing: Boolean, fav: Boolean, onClick: () -> Unit, onLong: () -> Unit,
                        title: String? = null, start: Long = 0, end: Long = 0, next: String = "") {
    val epg by produceState(if (title != null) null else repo.cachedEpg(ch), ch.id) { if (title == null) value = runCatching { repo.epg(ch) }.getOrNull() }
    val nowMs = System.currentTimeMillis()
    val now = epg?.firstOrNull { nowMs in it.start until it.end }
    val label = title ?: now?.label
    val s = if (title != null) start else now?.start ?: 0
    val e = if (title != null) end else now?.end ?: 0
    FocusSurface(onClick = onClick, onLongClick = onLong, modifier = Modifier.fillMaxWidth().height(if (next.isNotBlank()) 80.dp else 64.dp),
        container = if (playing) Color(0x3300E5FF) else Color.Transparent,
        focusedContainer = Color(0xE6102030), focusedScale = 1.02f) {
        Row(Modifier.fillMaxSize().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            RemoteImage(ch.logo, ch.name, Modifier.size(46.dp, 34.dp).clip(RoundedCornerShape(8.dp)).background(Color(0x22FFFFFF)),
                scale = androidx.compose.ui.layout.ContentScale.Fit)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (ch.num > 0) Text("%02d".format(ch.num), style = Type.Small, color = Neon)
                    Text(ch.name, style = ChText, color = Jx.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (playing) Text("●", style = Type.Small, color = LiveRed)
                    if (fav) Text("★", style = Type.Small, color = Jx.Gold)
                }
                Text(label ?: "Sin guía", style = Type.Body, color = Jx.TextSoft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (e > s && s > 0) Box(Modifier.fillMaxWidth(0.9f).height(3.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x33FFFFFF))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(((nowMs - s).toFloat() / (e - s)).coerceIn(0f, 1f)).background(Neon))
                }
                if (next.isNotBlank()) Text("Luego · $next", style = Type.Small, color = Jx.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private val themeColor = mapOf(
    "Deportes" to Color(0xFF1B7F3A), "Películas" to Color(0xFF8E2B4A), "Series" to Color(0xFF5A3C9E), "Noticias" to Color(0xFF1F5E9E),
    "Infantil" to Color(0xFFD0802A), "Música" to Color(0xFFB0306A), "Documentales" to Color(0xFF2D7D7A), "Entretenimiento" to Color(0xFF4A5568),
)
private val themeIcon = mapOf("Deportes" to "⚽", "Películas" to "🎬", "Series" to "📺", "Noticias" to "📰", "Infantil" to "🧸",
    "Música" to "🎵", "Documentales" to "🌍", "Entretenimiento" to "⭐")

/** Casita: "Qué dan ahora". Primero tarjetas grandes por tema; al tocar una, lo que dan ahora y lo que sigue. */
@Composable
private fun NowPane(repo: TvRepo, theme: String?, req: FocusRequester, onTheme: (String) -> Unit, onWatch: (Channel, List<Channel>) -> Unit) {
    val lib = repo.library
    val live = LocalLive.current
    val groups by produceState<List<Pair<String, List<NowOn.Item>>>?>(null) { value = runCatching { NowOn.groups(repo) }.getOrDefault(emptyList()) }
    val g = groups
    if (theme == null) {
        Column(Modifier.width(PaneW).fillMaxHeight().background(Glass)) {
            PaneTitle("Qué dan ahora")
            when {
                g == null -> Text("Mirando la guía…", style = Type.H2, color = Jx.TextSoft, modifier = Modifier.padding(22.dp))
                g.isEmpty() -> Text("La guía todavía se está cargando. Prueba en un momento.", style = Type.H2, color = Jx.TextSoft, modifier = Modifier.padding(22.dp))
                else -> androidx.compose.foundation.lazy.grid.LazyVerticalGrid(androidx.compose.foundation.lazy.grid.GridCells.Fixed(1),
                    Modifier.fillMaxSize().focusRequester(req), contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(g.size) { i ->
                        val (t, items) = g[i]
                        FocusSurface(onClick = { onTheme(t) }, modifier = Modifier.fillMaxWidth().height(104.dp), shape = RoundedCornerShape(16.dp),
                            container = (themeColor[t] ?: Jx.Surface).copy(alpha = 0.78f), content = Color.White,
                            focusedContainer = themeColor[t] ?: Jx.Surface, focusedContent = Color.White, focusedScale = 1.05f) {
                            Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.SpaceBetween) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text(themeIcon[t] ?: "⭐", style = Type.H1)
                                    Text(t, style = Type.H1)
                                }
                                Text("${items.size} canales ahora", style = Type.Label)
                                Text(items.first().title, style = Type.Small, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
        return
    }
    val items = g?.firstOrNull { it.first == theme }?.second.orEmpty()
    val fmt = remember { java.text.SimpleDateFormat("h:mm a", java.util.Locale("es")) }
    Column(Modifier.width(PaneW).fillMaxHeight().background(Glass)) {
        PaneTitle((themeIcon[theme] ?: "") + " " + theme)
        val list = items.map { it.ch }
        LazyColumn(Modifier.fillMaxSize().focusRequester(req), contentPadding = PaddingValues(start = 10.dp, end = 10.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(items, key = { it.ch.id }) { it2 ->
                ChannelLine(repo, it2.ch, playing = live.current?.id == it2.ch.id, fav = lib.isFavorite("live", it2.ch.id),
                    onClick = { onWatch(it2.ch, list) },
                    onLong = { lib.toggleFavorite(SavedItem("live", it2.ch.id, it2.ch.name, it2.ch.logo, categoryId = it2.ch.categoryId)) },
                    title = it2.title, start = it2.start, end = it2.stop,
                    next = if (it2.next.isNotBlank()) (if (it2.nextStart > 0) fmt.format(java.util.Date(it2.nextStart)) + " " else "") + it2.next else "")
            }
        }
    }
}

/** Buscador encima del canal: teclado a la izquierda y los canales que coinciden debajo. */
@Composable
private fun SearchPane(repo: TvRepo, req: FocusRequester, onWatch: (Channel, List<Channel>, String) -> Unit) {
    val lib = repo.library
    val live = LocalLive.current
    var q by remember { mutableStateOf(com.jox3.iptvexo.tv.data.SearchMemory.query) }
    LaunchedEffect(q) { com.jox3.iptvexo.tv.data.SearchMemory.query = q }
    val idx by produceState<TvRepo.Index?>(repo.peekIndex()) { if (value == null) value = runCatching { repo.searchIndex() }.getOrNull() }
    val results by produceState<List<Channel>>(emptyList(), q, idx) {
        val ix = idx ?: return@produceState
        val words = TvRepo.normalize(q.trim()).split(' ').filter { it.isNotBlank() }
        if (words.isEmpty() || q.trim().length < 2) { value = emptyList(); return@produceState }
        delay(200)
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            ix.channels.filter { c -> val n = TvRepo.normalize(c.name); words.all { n.contains(it) } }.take(80)
        }
    }
    val voice = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { res -> res.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { q = it.lowercase() } }
    Row(Modifier.fillMaxHeight().background(Glass)) {
        Column(Modifier.width(380.dp).fillMaxHeight().padding(start = 18.dp, end = 10.dp)) {
            PaneTitle("Buscar")
            Text(q.ifBlank { "Escribe el canal…" }, style = Type.H2, color = if (q.isBlank()) Jx.Faint else Jx.Text, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .background(Color(0x55000000)).padding(horizontal = 14.dp, vertical = 10.dp))
            Spacer(Modifier.height(12.dp))
            val rows = listOf("abcdefg", "hijklmn", "ñopqrst", "uvwxyz+", "1234567", "890")
            rows.forEachIndexed { r, keys ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                    keys.forEachIndexed { k, ch ->
                        Key(ch.toString(), Modifier.width(42.dp).then(if (r == 0 && k == 0) Modifier.focusRequester(req) else Modifier)) { q += ch }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Key("Espacio", Modifier.width(110.dp)) { q += " " }
                Key("Borrar", Modifier.width(96.dp)) { q = q.dropLast(1) }
                Key("Limpiar", Modifier.width(96.dp)) { q = "" }
            }
            Spacer(Modifier.height(8.dp))
            Key("🎤 Hablar", Modifier.width(150.dp)) {
                runCatching { voice.launch(android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "es-CO")) }
            }
        }
        Column(Modifier.width(560.dp).fillMaxHeight()) {
            Spacer(Modifier.height(72.dp))
            when {
                q.trim().length < 2 -> Text("Escribe al menos 2 letras", style = Type.Body, color = Jx.TextSoft, modifier = Modifier.padding(14.dp))
                results.isEmpty() -> Text("Sin canales con \"$q\"", style = Type.Body, color = Jx.TextSoft, modifier = Modifier.padding(14.dp))
                else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(end = 10.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(results, key = { it.id }) { ch ->
                        ChannelLine(repo, ch, playing = live.current?.id == ch.id, fav = lib.isFavorite("live", ch.id),
                            onClick = { lib.addSearch(q); onWatch(ch, results, "Búsqueda") },
                            onLong = { lib.toggleFavorite(SavedItem("live", ch.id, ch.name, ch.logo, categoryId = ch.categoryId)) })
                    }
                }
            }
        }
    }
}
