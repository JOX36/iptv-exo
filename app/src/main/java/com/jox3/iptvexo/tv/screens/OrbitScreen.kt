package com.jox3.iptvexo.tv.screens

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.jox3.iptvexo.tv.LocalShellChrome
import com.jox3.iptvexo.tv.Nav
import com.jox3.iptvexo.tv.Route
import com.jox3.iptvexo.tv.data.Category
import com.jox3.iptvexo.tv.data.Channel
import com.jox3.iptvexo.tv.data.ChannelLogos
import com.jox3.iptvexo.tv.data.SavedItem
import com.jox3.iptvexo.tv.data.Section
import com.jox3.iptvexo.tv.data.TvRepo
import com.jox3.iptvexo.tv.player.LivePlayback
import com.jox3.iptvexo.tv.player.LocalLive
import com.jox3.iptvexo.tv.ui.FocusSurface
import com.jox3.iptvexo.tv.ui.Jx
import com.jox3.iptvexo.tv.ui.RemoteImage
import com.jox3.iptvexo.tv.ui.Type
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val Neon = Color(0xFF00E5FF)
private val Live = Color(0xFFFF2D55)
private const val FAV = "__fav"
private const val RECENT = "__recent"
private const val GO_MATCHES = "__go_matches"
private const val GO_SEARCH = "__go_search"
private const val GO_SETTINGS = "__go_settings"

private fun Modifier.glassHud(r: Int = 14) = this.clip(RoundedCornerShape(r.dp)).background(Color(0xB8081018))
    .border(1.dp, Neon.copy(alpha = 0.38f), RoundedCornerShape(r.dp))

/** Dónde quedó la Órbita (categoría y canal), para volver igual al salir de pantalla completa. */
private object OrbitMemory { var catId: String? = null; var index = -1 }

/**
 * JOX3 En Vivo — "Órbita": el canal se ve a pantalla completa de fondo y encima:
 *  - abajo, un carrusel de canales (◀▶ gira; al detenerse 1,5 s empieza a sonar; OK = Cabina);
 *  - ▲ sube al anillo de categorías (◀▶ cambia; los canales cambian al momento; OK o ▼ baja);
 *  - manteniendo OK en las categorías: rejilla con todas.
 * El anillo también lleva a Partidos de hoy, Buscar y Ajustes (aquí no hay barra lateral).
 *
 * Esta pantalla solo marca el hueco del video; los controles van en [OrbitOverlay], que se dibuja
 * por encima de la capa de video.
 */
@Composable
fun OrbitBackdrop() {
    val live = LocalLive.current
    val chrome = LocalShellChrome.current
    LaunchedEffect(Unit) { chrome.railHidden = true }
    DisposableEffect(Unit) { onDispose { chrome.railHidden = false; live.previewBounds = null } }
    Box(Modifier.fillMaxSize().background(Color(0xFF05070D)).onGloballyPositioned { live.previewBounds = it.boundsInRoot() })
}

private enum class Level { Channels, Cats, Grid }

@Composable
fun OrbitOverlay(repo: TvRepo, nav: Nav) {
    val live = LocalLive.current
    val lib = repo.library
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("ui_prefs", android.content.Context.MODE_PRIVATE) }
    val catV = lib.catVersion.intValue
    val cats by produceState<List<Category>?>(null, catV) { value = runCatching { repo.shownCategories(Section.LIVE) }.getOrNull() }
    val ring = remember(cats) {
        listOf(Category(GO_MATCHES, "⚽ Partidos de hoy"), Category(GO_SEARCH, "Buscar"),
            Category(FAV, "Favoritos"), Category(RECENT, "Recientes")) + cats.orEmpty() + listOf(Category(GO_SETTINGS, "Ajustes"))
    }
    var level by remember { mutableStateOf(Level.Channels) }
    var catIdx by remember { mutableIntStateOf(-1) }
    // Categoría inicial: la que se recuerda (o Favoritos / la primera)
    LaunchedEffect(ring) {
        if (catIdx >= 0 || cats == null) return@LaunchedEffect
        val want = OrbitMemory.catId ?: prefs.getString("live_cat", null)
        catIdx = ring.indexOfFirst { it.id == want }.takeIf { it >= 0 }
            ?: ring.indexOfFirst { it.id == FAV }.takeIf { lib.favorites.any { f -> f.kind == "live" } }
            ?: ring.indexOfFirst { it.id !in setOf(GO_MATCHES, GO_SEARCH, FAV, RECENT, GO_SETTINGS) }.coerceAtLeast(0)
    }
    val cat = ring.getOrNull(catIdx)
    // La categoría se carga al detenerse 350 ms en ella
    var shownCat by remember { mutableStateOf<Category?>(null) }
    LaunchedEffect(cat?.id) {
        val c = cat ?: return@LaunchedEffect
        if (c.id.startsWith("__go")) return@LaunchedEffect
        if (shownCat != null) delay(350)
        shownCat = c
        OrbitMemory.catId = c.id
        prefs.edit().putString("live_cat", c.id).apply()
    }
    val favKey = if (shownCat?.id == FAV) lib.favorites.size else -1
    val chans by produceState<List<Channel>?>(null, shownCat?.id, favKey) {
        val c = shownCat ?: return@produceState
        value = null
        value = runCatching {
            when (c.id) {
                FAV -> lib.favorites.filter { it.kind == "live" }.mapIndexed { i, s -> Channel(s.id, s.name, ChannelLogos.logoFor(s.image, s.name), s.categoryId, i + 1) }
                RECENT -> lib.recentChannels.mapIndexed { i, s -> Channel(s.id, s.name, ChannelLogos.logoFor(s.image, s.name), s.categoryId, i + 1) }
                else -> repo.channels(c.id)
            }
        }.getOrDefault(emptyList())
    }
    val list = chans.orEmpty()
    var idx by remember { mutableIntStateOf(OrbitMemory.index) }
    // Al cambiar de lista: el canal que se está viendo (si está) o el primero
    LaunchedEffect(chans) {
        val l = chans ?: return@LaunchedEffect
        val playing = l.indexOfFirst { it.id == live.current?.id }
        idx = when { playing >= 0 -> playing; OrbitMemory.index in l.indices && OrbitMemory.catId == shownCat?.id -> OrbitMemory.index; else -> 0 }
    }
    LaunchedEffect(idx) { OrbitMemory.index = idx }
    val focusCh = list.getOrNull(idx)
    // Zapping: al quedarse 1,5 s en un canal, empieza a sonar
    LaunchedEffect(focusCh?.id, level) {
        val c = focusCh ?: return@LaunchedEffect
        if (level != Level.Channels || c.id == live.current?.id) return@LaunchedEffect
        delay(1_500)
        live.play(c, list, shownCat?.name.orEmpty())
    }

    val req = remember { FocusRequester() }
    LaunchedEffect(level) { if (level != Level.Grid) { delay(30); runCatching { req.requestFocus() } } }
    var longPressed by remember { mutableStateOf(false) }

    fun goSpecial(c: Category): Boolean = when (c.id) {
        GO_MATCHES -> { nav.open(Route.Matches); true }
        GO_SEARCH -> { nav.open(Route.Search); true }
        GO_SETTINGS -> { nav.open(Route.Settings); true }
        else -> false
    }

    val bounds = live.previewBounds
    val density = LocalDensity.current
    val area = if (bounds == null) Modifier.fillMaxSize() else with(density) {
        Modifier.offset { IntOffset(bounds.left.roundToInt(), bounds.top.roundToInt()) }.size(bounds.width.toDp(), bounds.height.toDp())
    }
    Box(area.focusRequester(req).focusable().onPreviewKeyEvent { ev ->
        val k = ev.nativeKeyEvent.keyCode
        val down = ev.type == KeyEventType.KeyDown
        val up = ev.type == KeyEventType.KeyUp
        val ok = k == android.view.KeyEvent.KEYCODE_DPAD_CENTER || k == android.view.KeyEvent.KEYCODE_ENTER
        // Atrás: rejilla → categorías → canales (y desde los canales, lo normal de la app)
        if (k == android.view.KeyEvent.KEYCODE_BACK && level != Level.Channels) {
            if (up) level = if (level == Level.Grid) Level.Cats else Level.Channels
            return@onPreviewKeyEvent true
        }
        if (level == Level.Grid) return@onPreviewKeyEvent false
        when {
            // Mantener OK: en canales = favorito; en categorías = todas las categorías
            ok && down && ev.nativeKeyEvent.repeatCount > 0 -> {
                if (!longPressed) {
                    longPressed = true
                    if (level == Level.Channels) focusCh?.let { c -> lib.toggleFavorite(SavedItem("live", c.id, c.name, c.logo, categoryId = c.categoryId)) }
                    else level = Level.Grid
                }
                true
            }
            ok && up -> {
                if (longPressed) { longPressed = false; return@onPreviewKeyEvent true }
                if (level == Level.Cats) {
                    val c = cat
                    if (c != null && !goSpecial(c)) level = Level.Channels
                } else focusCh?.let { c ->
                    if (c.id == live.current?.id) live.enterFullscreen() else { live.play(c, list, shownCat?.name.orEmpty()); live.enterFullscreen() }
                }
                true
            }
            ok -> true
            !down -> false
            k == android.view.KeyEvent.KEYCODE_DPAD_LEFT || k == android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val d = if (k == android.view.KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
                if (level == Level.Channels) { if (list.isNotEmpty()) idx = (idx + d + list.size) % list.size }
                else if (ring.isNotEmpty()) catIdx = (catIdx + d + ring.size) % ring.size
                true
            }
            k == android.view.KeyEvent.KEYCODE_DPAD_UP -> { level = Level.Cats; true }
            k == android.view.KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (level == Level.Cats) { val c = cat; if (c != null && !goSpecial(c)) level = Level.Channels }
                true
            }
            k == android.view.KeyEvent.KEYCODE_CHANNEL_UP -> { if (list.isNotEmpty()) idx = (idx + 1) % list.size; true }
            k == android.view.KeyEvent.KEYCODE_CHANNEL_DOWN -> { if (list.isNotEmpty()) idx = (idx - 1 + list.size) % list.size; true }
            else -> false
        }
    }) {
        // Sombras para que se lean los textos sobre el video
        Box(Modifier.fillMaxWidth().height(150.dp).background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent))))
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(260.dp)
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000)))))

        // ── Arriba: el canal enfocado (o el que suena) ──
        val info = focusCh ?: live.current
        if (info != null) InfoHud(repo, live, info, Modifier.align(Alignment.TopStart).padding(start = 28.dp, top = 22.dp))
        Text(SimpleDateFormat("h:mm a", Locale("es")).format(Date()), style = Type.H2, color = Jx.Text,
            modifier = Modifier.align(Alignment.TopEnd).padding(end = 28.dp, top = 22.dp).glassHud(12).padding(horizontal = 14.dp, vertical = 8.dp))
        if (live.current == null && info == null)
            Text("Elige un canal con ◀ ▶ y espera un momento para verlo", style = Type.H2, color = Jx.TextSoft,
                modifier = Modifier.align(Alignment.Center))

        // ── Abajo: anillo de categorías y órbita de canales ──
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(if (level == Level.Cats) 14.dp else 10.dp)) {
            CategoryRing(ring, catIdx, level == Level.Cats, list.size.takeIf { chans != null })
            ChannelOrbit(list, idx, live.current?.id, dim = level == Level.Cats, loading = chans == null && shownCat != null)
            Text(when (level) {
                Level.Cats -> "◀ ▶ categoría   OK o ▼ ver sus canales   mantén OK: todas"
                else -> "◀ ▶ canales   OK: pantalla completa   ▲ categorías   mantén OK: favorito"
            }, style = Type.Small, color = Jx.Faint)
        }

        if (level == Level.Grid) CategoryGrid(ring, catIdx) { i ->
            catIdx = i
            if (!goSpecial(ring[i])) level = Level.Channels
        }
    }
}

@Composable
private fun InfoHud(repo: TvRepo, live: LivePlayback, ch: Channel, modifier: Modifier) {
    val epg by produceState(repo.cachedEpg(ch), ch.id) { value = repo.epg(ch) }
    val nowMs = System.currentTimeMillis()
    val now = epg?.firstOrNull { nowMs in it.start until it.end }
    val playing = live.current?.id == ch.id
    Row(modifier.widthIn(max = 640.dp).glassHud().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("%02d".format(ch.num.coerceAtLeast(0)), style = Type.Hero, color = Neon)
        RemoteImage(ch.logo, ch.name, Modifier.size(54.dp).clip(RoundedCornerShape(10.dp)).background(Color(0x33FFFFFF)))
        Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(ch.name, style = Type.H2, color = Jx.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (playing) Text("● EN VIVO", style = Type.Small, color = Live)
            }
            Text(now?.label ?: "Sin guía", style = Type.Body, color = Jx.TextSoft, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (now != null) Box(Modifier.width(260.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x33FFFFFF))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(((nowMs - now.start).toFloat() / (now.end - now.start).coerceAtLeast(1)).coerceIn(0f, 1f)).background(Neon))
            }
        }
    }
}

@Composable
private fun CategoryRing(ring: List<Category>, sel: Int, active: Boolean, count: Int?) {
    if (ring.isEmpty() || sel < 0) return
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        for (d in -2..2) {
            val i = (sel + d + ring.size) % ring.size
            if (ring.size < 5 && abs(d) > ring.size / 2) continue
            val c = ring[i]
            val center = d == 0
            val label = com.jox3.iptvexo.tv.data.Names.categoryLabel(c.name) + if (center && count != null && !c.id.startsWith("__go")) " · $count" else ""
            Text(label, style = if (center && active) Type.H2 else Type.Label,
                color = if (center) (if (active) Color(0xFF04121A) else Neon) else Jx.TextSoft,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 260.dp).alpha(if (abs(d) == 2) 0.5f else 1f)
                    .clip(RoundedCornerShape(20.dp))
                    .background(if (center && active) Neon else Color(0xB8081018))
                    .border(1.dp, if (center) Neon else Color.Transparent, RoundedCornerShape(20.dp))
                    .padding(horizontal = if (center && active) 18.dp else 12.dp, vertical = if (center && active) 7.dp else 5.dp))
        }
    }
}

@Composable
private fun ChannelOrbit(list: List<Channel>, sel: Int, playingId: String?, dim: Boolean, loading: Boolean) {
    Box(Modifier.fillMaxWidth().height(150.dp).alpha(if (dim) 0.55f else 1f), contentAlignment = Alignment.BottomCenter) {
        when {
            loading -> Text("Cargando canales…", style = Type.Label, color = Jx.TextSoft, modifier = Modifier.padding(bottom = 50.dp))
            list.isEmpty() -> Text("Sin canales aquí", style = Type.Label, color = Jx.TextSoft, modifier = Modifier.padding(bottom = 50.dp))
            else -> Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Bottom) {
                val span = if (list.size >= 7) 3 else (list.size - 1) / 2
                for (d in -span..span) {
                    val i = ((sel + d) % list.size + list.size) % list.size
                    if (list.size < 2 * span + 1 && d != 0 && abs(d) > list.size / 2) continue
                    androidx.compose.runtime.key(list[i].id + "@" + d) {
                        OrbitTile(list[i], distance = abs(d), playing = list[i].id == playingId)
                    }
                }
            }
        }
    }
}

@Composable
private fun OrbitTile(ch: Channel, distance: Int, playing: Boolean) {
    val w by animateDpAsState(when (distance) { 0 -> 210.dp; 1 -> 150.dp; 2 -> 118.dp; else -> 96.dp }, label = "w")
    val a by animateFloatAsState(when (distance) { 0 -> 1f; 1 -> 0.85f; 2 -> 0.6f; else -> 0.4f }, label = "a")
    val center = distance == 0
    Column(Modifier.width(w).alpha(a), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().height(w * 0.56f).clip(RoundedCornerShape(14.dp))
            .background(if (center) Color(0xE6101C2B) else Color(0xCC0B1420))
            .border(if (center) 2.dp else 1.dp, if (center) Neon else Color(0x3300E5FF), RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center) {
            RemoteImage(ch.logo, ch.name, Modifier.fillMaxSize().padding(if (center) 18.dp else 12.dp),
                scale = androidx.compose.ui.layout.ContentScale.Fit)
            Text("%02d".format(ch.num.coerceAtLeast(0)), style = Type.Small, color = if (center) Neon else Jx.Faint,
                modifier = Modifier.align(Alignment.TopStart).padding(6.dp))
            if (playing) Text("●", style = Type.Small, color = Live, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp))
        }
        if (center) Text(ch.name, style = Type.Label, color = Jx.Text, maxLines = 1, overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun CategoryGrid(ring: List<Category>, sel: Int, onPick: (Int) -> Unit) {
    val first = remember { FocusRequester() }
    Box(Modifier.fillMaxSize().background(Color(0xEE05070D))) {
        Column(Modifier.fillMaxSize().padding(horizontal = 40.dp, vertical = 28.dp)) {
            Text("Todas las categorías · ${ring.count { !it.id.startsWith("__go") }}", style = Type.H1, color = Neon)
            Spacer(Modifier.height(14.dp))
            LazyVerticalGrid(GridCells.Fixed(4), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                items(ring.size) { i ->
                    val c = ring[i]
                    FocusSurface(onClick = { onPick(i) },
                        modifier = Modifier.fillMaxWidth().height(64.dp).then(if (i == sel.coerceAtLeast(0)) Modifier.focusRequester(first) else Modifier),
                        container = Color(0xCC0B1420), focusedContainer = Neon, focusedContent = Color(0xFF04121A), focusedScale = 1.04f) {
                        Box(Modifier.fillMaxSize().padding(horizontal = 14.dp), contentAlignment = Alignment.CenterStart) {
                            Text(com.jox3.iptvexo.tv.data.Names.categoryLabel(c.name), style = Type.Label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(Unit) { delay(60); runCatching { first.requestFocus() } }
}
