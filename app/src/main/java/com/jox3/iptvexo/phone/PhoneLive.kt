package com.jox3.iptvexo.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jox3.iptvexo.R
import com.jox3.iptvexo.tv.data.Category
import com.jox3.iptvexo.tv.data.Channel
import com.jox3.iptvexo.tv.data.EpgItem
import com.jox3.iptvexo.tv.data.SavedItem
import com.jox3.iptvexo.tv.data.Section
import com.jox3.iptvexo.tv.data.TvRepo
import com.jox3.iptvexo.tv.player.LivePlayback
import com.jox3.iptvexo.tv.ui.Jx
import com.jox3.iptvexo.tv.ui.RemoteImage
import kotlinx.coroutines.delay

private const val FAV_ID = "__fav"
private const val RECENT_ID = "__recent"

/**
 * Lo último elegido en En vivo, en memoria mientras la app está abierta: al volver de
 * pantalla completa la pantalla se arma ya con esa categoría (sin pasar por la primera)
 * y la lista en el mismo lugar. Las preferencias lo guardan para la próxima vez.
 */
private object LiveUiMemory {
    var category: Category? = null
    var listIndex = 0
    var listOffset = 0
}

/** Video en vivo con controles (vertical u horizontal). */
@Composable
fun LiveVideo(live: LivePlayback, fullscreen: Boolean, onFullscreen: () -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier,
              onOption: (String) -> Unit = {}, isFavorite: Boolean = false, repo: TvRepo? = null) {
    var controls by remember { mutableStateOf(true) }
    var touched by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(controls, touched, live.current?.id) {
        if (controls) { delay(3500); controls = false }
    }
    val ch = live.current
    var locked by remember { mutableStateOf(false) }
    var castSheet by remember { mutableStateOf(false) }
    if (castSheet) CastSheet { castSheet = false }
    // ¿Qué estoy viendo? (la IA mira la imagen)
    var whatSheet by remember { mutableStateOf(false) }
    val whatCh = live.current
    // En pantalla completa sale como los demás menús: panel translúcido a la izquierda con el video detrás
    if (whatSheet && whatCh != null) androidx.compose.runtime.CompositionLocalProvider(LocalSidePanels provides (fullscreen || LocalSidePanels.current)) { PlayerSheet({ whatSheet = false }) {
        val wctx = LocalContext.current
        var ask by remember(whatCh.id) { mutableStateOf(0) }
        val res by produceState<Result<com.jox3.iptvexo.tv.player.FrameWatch.What>?>(null, whatCh.id, ask) {
            value = null
            val now = repo?.cachedEpg(whatCh)?.let { repo.nowPlaying(it) }
            value = com.jox3.iptvexo.tv.player.FrameWatch.identify(wctx, whatCh.name, now?.label.orEmpty(), now?.description.orEmpty(), now?.episode.orEmpty())
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val r = res
            when {
                r == null -> Text("✨ Mirando y escuchando…", style = PType.Label, color = Jx.Accent)
                r.isFailure -> Text(r.exceptionOrNull()?.message ?: "No se pudo.", style = PType.Body, color = Jx.Muted)
                else -> r.getOrNull()?.let { w ->
                    Text("✨ " + w.title.ifBlank { "Esto es lo que veo" }, style = PType.H2, color = Jx.Text)
                    if (w.episodeLine.isNotBlank()) Text("📺 " + w.episodeLine, style = PType.Label, color = Jx.Accent)
                    if (w.why.isNotBlank()) Text("✔ " + w.why, style = PType.Tiny, color = Jx.Muted)
                    if (w.alternatives.isNotEmpty()) Text("No estoy seguro del capítulo. Podría ser: " + w.alternatives.joinToString(" · "),
                        style = PType.Small, color = Jx.TextSoft)
                    Text(w.text, style = PType.Body, color = Jx.TextSoft)
                    w.facts.forEach { f -> Text("• $f", style = PType.Small, color = Jx.Muted) }
                }
            }
            PButton("Preguntar de nuevo", Modifier.fillMaxWidth(), primary = false) { ask++ }
        }
    } }
    val casting = LocalCast.current?.connectedTo != null
    Box(modifier.background(Color.Black)) {
        if (ch == null) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Elige un canal para verlo aquí", style = PType.Label, color = Jx.TextSoft)
                Text("Gira el celular para verlo en grande", style = PType.Tiny, color = Jx.Faint)
            }
            return@Box
        }
        PlayerSurface(live.player, Modifier.fillMaxSize(), live.resizeMode, keepOn = live.playingNow, live = true)
        // Transmitiendo al Chromecast: en lugar del video, sus controles
        if (casting) {
            CastingOverlay(ch.name, live = true, onOpenSheet = { castSheet = true })
            if (fullscreen) RoundIcon(R.drawable.ic_back, "Salir de pantalla completa", Modifier.align(Alignment.TopStart).padding(4.dp), onClick = onBack)
            return@Box
        }
        if (locked) { LockOverlay { locked = false; controls = true; touched = System.currentTimeMillis() }; return@Box }
        GestureLayer(onTap = { controls = !controls; touched = System.currentTimeMillis() }, onSeek = null)
        live.notice?.let { n ->
            Text("⇄ $n", style = PType.Small, color = Jx.Accent, modifier = Modifier.align(Alignment.TopCenter).padding(top = 52.dp)
                .background(Color(0xE6070A0F), RoundedCornerShape(10.dp)).padding(horizontal = 14.dp, vertical = 8.dp))
        }
        live.status?.let { st ->
            Text(st, style = PType.Small, color = Jx.Text, modifier = Modifier.align(Alignment.Center)
                .background(Color(0xCC070A0F), RoundedCornerShape(10.dp)).padding(horizontal = 14.dp, vertical = 8.dp))
        }
        if (controls) {
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0x99000000), Color.Transparent, Color.Transparent, Color(0xB3000000)))))
            if (fullscreen) {
                // Arriba a la izquierda, en un recuadro de vidrio: canal, EN VIVO, lo que dan ahora y lo que sigue
                Row(Modifier.align(Alignment.TopStart).padding(start = 10.dp, top = 8.dp), verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassIcon(R.drawable.ic_back, "Salir de pantalla completa", onClick = onBack)
                    Row(Modifier.widthIn(max = 400.dp).glass(14.dp).padding(start = 8.dp, end = 12.dp, top = 8.dp, bottom = 9.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        RemoteImage(ch.logo, ch.name, Modifier.size(width = 48.dp, height = 34.dp).clip(RoundedCornerShape(8.dp))
                            .background(Color(0x33FFFFFF)).padding(3.dp), scale = androidx.compose.ui.layout.ContentScale.Fit)
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                Text(ch.name, style = PType.Label, color = Jx.Text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false))
                                Text("EN VIVO", style = PType.Tiny, color = Color.White,
                                    modifier = Modifier.background(Jx.Live, RoundedCornerShape(5.dp)).padding(horizontal = 5.dp, vertical = 1.dp))
                                if (live.quality.isNotEmpty()) Text(live.quality, style = PType.Tiny, color = Jx.Accent)
                            }
                            if (repo != null) FullscreenEpg(ch, repo)
                            else if (live.group.isNotBlank()) Text(live.group, style = PType.Tiny, color = Jx.Muted, maxLines = 1)
                        }
                    }
                }
                // Arriba a la derecha: ¿Qué estoy viendo?, Chromecast, ventana flotante y bloquear (en una cápsula)
                Row(Modifier.align(Alignment.TopEnd).padding(end = 10.dp, top = 8.dp).glass(22.dp).padding(horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    RoundIcon(R.drawable.ic_sparkles, "¿Qué estoy viendo?", size = 40.dp, tint = Jx.Accent) { whatSheet = true; controls = false }
                    CastButton { castSheet = true }
                    PipButton()
                    RoundIcon(R.drawable.ic_lock_open, "Bloquear pantalla", size = 40.dp, iconSize = 18.dp) { locked = true; controls = false }
                }
            } else {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("EN VIVO", style = PType.Tiny, color = Color.White,
                        modifier = Modifier.padding(start = 10.dp, top = 10.dp).background(Jx.Live, RoundedCornerShape(6.dp)).padding(horizontal = 7.dp, vertical = 2.dp))
                    Spacer(Modifier.weight(1f))
                    if (live.quality.isNotEmpty()) Text(live.quality, style = PType.Tiny, color = Jx.Accent, modifier = Modifier.padding(end = 4.dp, top = 10.dp))
                    CastButton { castSheet = true }
                    PipButton()
                }
            }
            Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(if (fullscreen) 28.dp else 32.dp),
                verticalAlignment = Alignment.CenterVertically) {
                GlassIcon(R.drawable.ic_prev, "Canal anterior", size = 44.dp) { live.zap(-1); touched = System.currentTimeMillis() }
                val playing = live.player?.isPlaying == true || live.playingNow
                RoundIcon(if (playing) R.drawable.ic_pause else R.drawable.ic_play, if (playing) "Pausa" else "Reproducir",
                    size = if (fullscreen) 56.dp else 52.dp, bg = Jx.Accent, tint = Jx.OnAccent, iconSize = 24.dp) {
                    live.player?.let { if (it.isPlaying) it.pause() else it.play() }; touched = System.currentTimeMillis()
                }
                GlassIcon(R.drawable.ic_next, "Canal siguiente", size = 44.dp) { live.zap(+1); touched = System.currentTimeMillis() }
            }
            if (fullscreen) {
                // Abajo al centro: las 4 que más se usan con su nombre, y "Más" para el resto
                Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp).glass(18.dp).padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    DOCK.forEach { (key, label, icon) ->
                        DockItem(label, icon, highlight = key == "record") { touched = System.currentTimeMillis(); onOption(key) }
                    }
                    DockItem("Más", R.drawable.ic_more) { touched = System.currentTimeMillis(); onOption("more") }
                }
                GlassIcon(R.drawable.ic_fullscreen_exit, "Salir de pantalla completa", Modifier.align(Alignment.BottomEnd).padding(end = 10.dp, bottom = 14.dp),
                    onClick = onBack)
            } else {
                RoundIcon(R.drawable.ic_fullscreen, "Pantalla completa", Modifier.align(Alignment.BottomEnd).padding(end = 4.dp, bottom = 4.dp),
                    onClick = onFullscreen)
            }
        }
    }
}

/**
 * En vivo: el video queda fijo arriba; debajo, el canal y lo que dan ahora, y dos
 * pestañas: Canales (categorías en pastillas + lista) y Guía (programación del canal).
 */
@Composable
fun PhoneLiveScreen(repo: TvRepo, live: LivePlayback, onFullscreen: () -> Unit) {
    val lib = repo.library
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("ui_prefs", android.content.Context.MODE_PRIVATE) }
    var tab by remember { mutableIntStateOf(0) }
    var catSheet by remember { mutableStateOf(false) }
    val catV = repo.library.catVersion.intValue
    val cats by produceState<List<Category>?>(null, catV) { value = runCatching { repo.shownCategories(Section.LIVE) }.getOrDefault(emptyList()) }
    val allCats = remember(cats) { listOf(Category(FAV_ID, "★ Favoritos"), Category(RECENT_ID, "Recientes")) + cats.orEmpty() }
    var selected by remember { mutableStateOf(LiveUiMemory.category) }
    // Ojo: se usa la lista de ESTA composición (loaded/all), no se vuelve a leer `cats` dentro del
    // efecto. Antes se mezclaban: la lista nueva con la copia vieja (vacía) de allCats, la categoría
    // recordada "no existía" y se saltaba a la primera al volver de pantalla completa.
    val loaded = cats
    LaunchedEffect(loaded) {
        if (loaded == null) return@LaunchedEffect
        val all = listOf(Category(FAV_ID, "★ Favoritos"), Category(RECENT_ID, "Recientes")) + loaded
        val cur = selected
        // Solo se elige otra si la recordada de verdad no existe en esta cuenta
        if (cur != null && all.any { it.id == cur.id }) return@LaunchedEffect
        val saved = prefs.getString("phone_live_cat", null)
        selected = all.firstOrNull { it.id == saved }
            ?: if (lib.favorites.any { it.kind == "live" }) all[0] else loaded.firstOrNull() ?: all[0]
    }
    LaunchedEffect(selected?.id) {
        val c = selected ?: return@LaunchedEffect
        if (LiveUiMemory.category?.id != c.id) { LiveUiMemory.listIndex = 0; LiveUiMemory.listOffset = 0 }
        LiveUiMemory.category = c
        prefs.edit().putString("phone_live_cat", c.id).apply()
    }
    val favKey = if (selected?.id == FAV_ID) lib.favorites.size else -1
    val channels by produceState<List<Channel>?>(null, selected, favKey) {
        val c = selected ?: return@produceState
        value = null
        value = runCatching {
            when (c.id) {
                FAV_ID -> lib.favorites.filter { it.kind == "live" }.mapIndexed { i, s -> Channel(s.id, s.name, s.image, s.categoryId, i + 1) }
                RECENT_ID -> lib.recentChannels.mapIndexed { i, s -> Channel(s.id, s.name, s.image, s.categoryId, i + 1) }
                else -> repo.channels(c.id)
            }
        }.getOrDefault(emptyList())
    }

    Column(Modifier.fillMaxSize()) {
        LiveVideo(live, fullscreen = false, onFullscreen = onFullscreen, onBack = {}, modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f))

        // Canal actual
        val ch = live.current
        if (ch != null) NowPlayingRow(ch, repo, lib.isFavorite("live", ch.id)) {
            lib.toggleFavorite(SavedItem("live", ch.id, ch.name, ch.logo, categoryId = ch.categoryId))
        }

        var sheet by remember { mutableStateOf<String?>(null) }
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Pill("Canales", tab == 0) { tab = 0 } }
            item { Pill("Guía", tab == 1) { tab = 1 } }
            if (ch != null) {
                item { Pill("Información", false, icon = R.drawable.tv_ic_info, glass = true) { sheet = "info" } }
                item { Pill("Audio", false, icon = R.drawable.ic_audio, glass = true) { sheet = "audio" } }
                item { Pill("Subtítulos", false, icon = R.drawable.ic_subs, glass = true) { sheet = "subs" } }
                item { Pill("Imagen", false, icon = R.drawable.ic_resize, glass = true) { sheet = "picture" } }
                item { Pill("Recargar", false, icon = R.drawable.tv_ic_restart, glass = true) { live.reload() } }
            }
        }
        LiveSheets(live, repo, sheet) { sheet = null }
        if (catSheet) CategorySheet(allCats, selected?.id, onPick = { selected = it; tab = 0 }) { catSheet = false }

        if (tab == 0) {
            val chipState = rememberLazyListState()
            LazyRow(state = chipState, contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // Todas las categorías en una lista vertical (sin desplazar tanto de lado)
                item(key = "__all") { Pill("Categorías", false, icon = R.drawable.tv_ic_list) { catSheet = true } }
                items(allCats, key = { it.id }) { c -> Pill(c.name, c.id == selected?.id) { selected = c } }
            }
            LaunchedEffect(allCats, selected?.id) {
                val i = allCats.indexOfFirst { it.id == selected?.id }
                if (i > 0) runCatching { chipState.scrollToItem((i - 1).coerceAtLeast(0)) }
            }
            val list = channels
            when {
                cats == null || list == null -> CenterText("Cargando…")
                list.isEmpty() -> CenterText(if (selected?.id == FAV_ID) "Mantén pulsado un canal para agregarlo a favoritos" else "Sin canales")
                else -> {
                    val listState = rememberLazyListState(LiveUiMemory.listIndex, LiveUiMemory.listOffset)
                    val listCat = selected?.id
                    DisposableEffect(listState) {
                        onDispose {
                            // Solo si sigue siendo la misma categoría (al cambiarla, la lista nueva empieza arriba)
                            if (LiveUiMemory.category?.id == listCat) {
                                LiveUiMemory.listIndex = listState.firstVisibleItemIndex
                                LiveUiMemory.listOffset = listState.firstVisibleItemScrollOffset
                            }
                        }
                    }
                    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 16.dp)) {
                    itemsIndexed(list, key = { _, c -> c.id }) { _, c ->
                        ChannelRow(c, repo, playing = live.current?.id == c.id, favorite = lib.isFavorite("live", c.id),
                            onClick = {
                                lib.addRecentChannel(SavedItem("live", c.id, c.name, c.logo, categoryId = c.categoryId))
                                live.play(c, list, selected?.name.orEmpty())
                            },
                            onLongClick = { lib.toggleFavorite(SavedItem("live", c.id, c.name, c.logo, categoryId = c.categoryId)) })
                    }
                }
                }
            }
        } else {
            if (ch == null) CenterText("Elige un canal para ver su guía") else ChannelGuideList(ch, repo)
        }
    }
}

@Composable
private fun NowPlayingRow(ch: Channel, repo: TvRepo, favorite: Boolean, onFav: () -> Unit) {
    val version by repo.epgVersion
    val epg by produceState(repo.cachedEpg(ch), ch.id, version) { value = repo.epg(ch) }
    val now = epg?.let { repo.nowPlaying(it) }
    Column(Modifier.padding(start = 16.dp, end = 6.dp, top = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            RemoteImage(ch.logo, ch.name, Modifier.size(46.dp).clip(RoundedCornerShape(12.dp)).background(Jx.SurfaceHi), scale = ContentScale.Fit)
            Column(Modifier.weight(1f)) {
                Text("${ch.num} · ${ch.name}", style = PType.Small, color = Jx.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(now?.title ?: "Sin guía", style = PType.H2, color = Jx.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            RoundIcon(if (favorite) R.drawable.tv_ic_star_filled else R.drawable.tv_ic_star, if (favorite) "En favoritos" else "Agregar a favoritos",
                tint = if (favorite) Jx.Gold else Jx.Muted, onClick = onFav)
        }
        if (now != null) Row(Modifier.padding(top = 6.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(clock(now.start), style = PType.Tiny, color = Jx.Faint)
            Box(Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Jx.Line)) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(now.progress()).background(Jx.Accent))
            }
            Text(clock(now.end), style = PType.Tiny, color = Jx.Faint)
        }
    }
}

@Composable
private fun ChannelRow(c: Channel, repo: TvRepo, playing: Boolean, favorite: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val version by repo.epgVersion
    val epg by produceState(repo.cachedEpg(c), c.id, version) {
        if (value.isNullOrEmpty()) { delay(250); value = repo.epg(c) }
    }
    val now = epg?.let { repo.nowPlaying(it) }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .then(if (playing) Modifier.background(Jx.SurfaceHi).border(1.dp, Jx.Accent, RoundedCornerShape(14.dp)) else Modifier)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RemoteImage(c.logo, c.name, Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(Jx.Surface), scale = ContentScale.Fit)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("${c.num} · ${c.name}" + (if (c.archiveDays > 0) "  ⏪" else ""), style = PType.Label, color = if (playing) Jx.Accent else Jx.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (now != null) {
                Text(now.label, style = PType.Small, color = Jx.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Box(Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(Jx.Line)) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(now.progress()).background(if (playing) Jx.Accent else Jx.Muted))
                }
            }
        }
        if (favorite) androidx.compose.material3.Icon(androidx.compose.ui.res.painterResource(R.drawable.tv_ic_star_filled), "Favorito",
            Modifier.size(16.dp), tint = Jx.Gold)
    }
}

@Composable
private fun ChannelGuideList(ch: Channel, repo: TvRepo) {
    val ctx = LocalContext.current
    val version by repo.epgVersion
    val epg by produceState<List<EpgItem>?>(repo.cachedEpg(ch), ch.id, version) { value = repo.epg(ch) }
    val list = epg
    val nowMs = System.currentTimeMillis()
    val nowItem = list?.let { repo.nowPlaying(it) }
    when {
        list == null -> CenterText("Cargando guía…")
        list.isEmpty() -> CenterText("Este canal no tiene guía")
        else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item {
                Text(if (ch.archiveDays > 0) "⏪ Este canal guarda ${ch.archiveDays} día(s): toca un programa para verlo desde el inicio."
                    else "Este canal no guarda programas pasados en tu servidor (no se puede ver desde el inicio).",
                    style = PType.Small, color = if (ch.archiveDays > 0) Jx.Accent else Jx.Faint, modifier = Modifier.padding(vertical = 4.dp))
            }
            // Con archivo, también lo que ya pasó (para verlo desde el inicio)
            items(list.filter { it.end > nowMs || ch.archiveDays > 0 }) { p ->
                val isNow = p == nowItem
                val canCu = repo.canCatchup(ch, p)
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .then(when {
                            canCu -> Modifier.clickable { com.jox3.iptvexo.tv.PlayerLauncher.current?.playCatchup(ch, p) }
                            p.start > nowMs -> Modifier.clickable { com.jox3.iptvexo.tv.data.Reminders.toggleWithToast(ctx, repo.api.account, ch, p) }
                            else -> Modifier
                        })
                        .then(if (isNow) Modifier.background(Jx.SurfaceHi).border(1.dp, Jx.Accent, RoundedCornerShape(14.dp)) else Modifier)
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Column(Modifier.width(74.dp)) {
                        Text(if (isNow) "AHORA" else clock(p.start), style = PType.Label, color = if (isNow) Jx.Accent else Jx.TextSoft)
                        if (isNow) Text(clock(p.start), style = PType.Tiny, color = Jx.Muted)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(p.label, style = PType.Label, color = if (p.end <= nowMs) Jx.Muted else Jx.Text)
                        if (canCu) Text(if (p.end <= nowMs) "⏪ Toca para verlo (ya pasó)" else "⏪ Toca para verlo desde el inicio",
                            style = PType.Tiny, color = Jx.Accent)
                        if (p.start > nowMs) {
                            @Suppress("UNUSED_VARIABLE") val rv = com.jox3.iptvexo.tv.data.Reminders.version.intValue
                            val rem = com.jox3.iptvexo.tv.data.Reminders.has(ctx, repo.api.account, ch, p)
                            Text(if (rem) "⏰ Te aviso cuando empiece (toca para quitar)" else "Toca para que te avise ⏰",
                                style = PType.Tiny, color = if (rem) Jx.Gold else Jx.Faint)
                        }
                        if (p.meta.isNotBlank()) Text(p.meta, style = PType.Tiny, color = Jx.Accent)
                        if (isNow && p.icon.isNotBlank()) com.jox3.iptvexo.tv.ui.RemoteImage(p.icon, p.cleanTitle,
                            Modifier.padding(vertical = 4.dp).width(160.dp).height(90.dp).clip(RoundedCornerShape(10.dp)))
                        if (p.description.isNotBlank()) Text(p.description, style = PType.Small, color = Jx.Muted, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        if (isNow) Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(Jx.Line)) {
                            Box(Modifier.fillMaxHeight().fillMaxWidth(p.progress()).background(Jx.Accent))
                        }
                    }
                }
            }
        }
    }
}

/** Opciones del reproductor en vivo (las mismas de la TV). */
internal fun liveOptions(favorite: Boolean): List<Triple<String, String, Int>> = listOf(
    Triple("channels", "Canales", R.drawable.tv_ic_list),
    Triple("guide", "Guía", R.drawable.tv_ic_live),
    Triple("info", "Información", R.drawable.tv_ic_info),
    Triple("pickguide", "Elegir guía", R.drawable.ic_guide),
    Triple("record", "Grabar", R.drawable.ic_record),
    Triple("audio", "Audio", R.drawable.ic_audio),
    Triple("subs", "Subtítulos", R.drawable.ic_subs),
    Triple("picture", "Imagen", R.drawable.ic_resize),
    Triple("fav", if (favorite) "En favoritos" else "Favorito", if (favorite) R.drawable.tv_ic_star_filled else R.drawable.tv_ic_star),
    Triple("reload", "Recargar", R.drawable.tv_ic_restart),
)

/** Hojas de opciones del canal en vivo. */
@Composable
fun LiveSheets(live: LivePlayback, repo: TvRepo, sheet: String?, onOpen: (String) -> Unit = {}, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val ch = live.current
    when (sheet) {
        "more" -> MoreSheet(ch != null && repo.library.isFavorite("live", ch.id), onPick = { key ->
            when (key) {
                "fav" -> ch?.let { repo.library.toggleFavorite(SavedItem("live", it.id, it.name, it.logo, categoryId = it.categoryId)) }
                "reload" -> { live.reload(); onDismiss() }
                else -> onOpen(key)
            }
        }, onDismiss = onDismiss)
        "audio" -> TrackSheet(live.player, live.tracksVersion, androidx.media3.common.C.TRACK_TYPE_AUDIO, onDismiss)
        "subs" -> TrackSheet(live.player, live.tracksVersion, androidx.media3.common.C.TRACK_TYPE_TEXT, onDismiss)
        "picture" -> PictureSheet(live.resizeMode, { live.resizeMode = it }, onDismiss)
        "info" -> if (ch != null) {
            val version by repo.epgVersion
            val epg by produceState(repo.cachedEpg(ch), ch.id, version) { value = repo.epg(ch) }
            val list = epg.orEmpty()
            val now = repo.nowPlaying(list)
            val next = repo.nextAfter(list, now)
            InfoSheet(
                title = now?.title ?: ch.name,
                subtitle = listOfNotNull(ch.name, now?.let { "${clock(it.start)} – ${clock(it.end)}" },
                    next?.let { "Después: ${clock(it.start)} ${it.title}" }).joinToString(" · "),
                body = now?.description.orEmpty(),
                tech = techInfoFor(ctx, live, repo, ch), onDismiss = onDismiss)
        }
        "record" -> if (ch != null) {
            @Suppress("UNUSED_VARIABLE") val v = com.jox3.iptvexo.tv.data.Recorder.version.intValue
            val version by repo.epgVersion
            val epg by produceState(repo.cachedEpg(ch), ch.id, version) { value = repo.epg(ch) }
            val now = epg?.let { repo.nowPlaying(it) }?.takeIf { System.currentTimeMillis() in it.start until it.end }
            val rec = com.jox3.iptvexo.tv.data.Recorder.recordingNow(ctx, repo.api.account.key, ch.id)
            fun go(title: String, end: Long) = android.widget.Toast.makeText(ctx, com.jox3.iptvexo.tv.data.Recorder.schedule(ctx, repo.api.account, ch,
                title, System.currentTimeMillis(), end), android.widget.Toast.LENGTH_LONG).show()
            ChoiceSheet("⏺ Grabar · ${ch.name}", buildList {
                if (rec != null) add(Triple("■ Detener grabación («${rec.title}»)", true) { com.jox3.iptvexo.tv.data.Recorder.stop(ctx, rec.id) })
                else {
                    if (now != null) add(Triple("Este programa (hasta las ${clock(now.end)})", false) { go(now.cleanTitle, now.end) })
                    listOf(30, 60, 120).forEach { m -> add(Triple(if (m < 60) "$m minutos" else "${m / 60} hora${if (m > 60) "s" else ""}", false) {
                        go(now?.cleanTitle ?: ch.name, System.currentTimeMillis() + m * 60_000L) }) }
                }
            }, onDismiss)
        }
        "pickguide" -> if (ch != null) {
            val version by repo.epgVersion
            val choices by produceState<List<TvRepo.GuideChoice>?>(null, ch.id, version) { value = repo.guideChoices(ch) }
            val list = choices
            if (list == null) PlayerSheet(onDismiss) {
                Text("Buscando guías parecidas…", style = PType.Body, color = Jx.Muted, modifier = Modifier.padding(22.dp))
            } else ChoiceSheet("Elegir guía · ${ch.name}", list.map { c -> Triple(c.label, c.selected) { repo.chooseGuide(ch, c.key) } }, onDismiss)
        }
        "guide" -> if (ch != null) PlayerSheet(onDismiss) {
            Text("Guía · ${ch.name}", style = PType.H2, color = Jx.Text, modifier = Modifier.padding(horizontal = 22.dp, vertical = 6.dp))
            Box(Modifier.fillMaxWidth().fillMaxHeight(if (LocalSidePanels.current) 1f else 0.9f)) { ChannelGuideList(ch, repo) }
        }
        "channels" -> PlayerSheet(onDismiss) {
            val list = live.channels
            val start = list.indexOfFirst { it.id == ch?.id }.coerceAtLeast(0)
            val state = rememberLazyListState(initialFirstVisibleItemIndex = (start - 2).coerceAtLeast(0))
            Text(live.group.ifBlank { "Canales" }, style = PType.H2, color = Jx.Text, modifier = Modifier.padding(horizontal = 22.dp, vertical = 6.dp))
            LazyColumn(state = state, contentPadding = PaddingValues(start = 10.dp, end = 10.dp, bottom = 24.dp)) {
                itemsIndexed(list, key = { _, c -> c.id }) { _, c ->
                    ChannelRow(c, repo, playing = c.id == ch?.id, favorite = repo.library.isFavorite("live", c.id),
                        onClick = { live.play(c, list, live.group); onDismiss() },
                        onLongClick = { repo.library.toggleFavorite(SavedItem("live", c.id, c.name, c.logo, categoryId = c.categoryId)) })
                }
            }
        }
    }
}

private fun techInfoFor(ctx: android.content.Context, live: LivePlayback, repo: TvRepo, ch: Channel) =
    com.jox3.iptvexo.tv.player.techInfo(ctx, live.player, repo.api.liveUrl(ch.id))

/** Canal en vivo a pantalla completa (horizontal), con sus hojas de opciones. */
@Composable
fun LiveFullscreenPhone(live: LivePlayback, repo: TvRepo, onBack: () -> Unit) {
    var sheet by remember { mutableStateOf<String?>(null) }
    val ch = live.current
    val fav = ch != null && repo.library.isFavorite("live", ch.id)
    LiveVideo(live, fullscreen = true, onFullscreen = {}, onBack = onBack, modifier = Modifier.fillMaxSize(), isFavorite = fav, repo = repo,
        onOption = { key ->
            when (key) {
                "fav" -> ch?.let { repo.library.toggleFavorite(SavedItem("live", it.id, it.name, it.logo, categoryId = it.categoryId)) }
                "reload" -> live.reload()
                else -> sheet = key
            }
        })
    androidx.compose.runtime.CompositionLocalProvider(LocalSidePanels provides true) {
        LiveSheets(live, repo, sheet, onOpen = { sheet = it }) { sheet = null }
    }
}

/** Lo que dan ahora, su avance con cuánto falta y lo que sigue (compacto, dentro del recuadro de vidrio). */
@Composable
private fun FullscreenEpg(ch: Channel, repo: TvRepo, modifier: Modifier = Modifier) {
    val version by repo.epgVersion
    val epg by produceState(repo.cachedEpg(ch), ch.id, version) { value = repo.epg(ch) }
    val list = epg.orEmpty()
    val now = repo.nowPlaying(list) ?: return
    val next = repo.nextAfter(list, now)
    Column(modifier.widthIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(now.label, style = PType.Small, color = Jx.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f).height(3.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x33FFFFFF))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(now.progress()).background(Jx.Accent))
            }
            val left = ((now.end - System.currentTimeMillis()) / 60_000L).coerceAtLeast(0)
            Text(if (left >= 60) "quedan ${left / 60} h ${left % 60}" else "quedan $left min", style = PType.Tiny, color = Jx.Muted)
        }
        if (next != null) Text("Después ${clock(next.start)} · ${next.label}", style = PType.Tiny, color = Jx.Muted,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Las 4 opciones que se ven en el dock (el resto va en "Más"). */
private val DOCK = listOf(
    Triple("channels", "Canales", R.drawable.tv_ic_list),
    Triple("guide", "Guía", R.drawable.tv_ic_live),
    Triple("info", "Info", R.drawable.tv_ic_info),
    Triple("record", "Grabar", R.drawable.ic_record),
)

/** Vidrio oscuro translúcido con borde fino (el estilo de los controles sobre el video). */
fun Modifier.glass(radius: androidx.compose.ui.unit.Dp): Modifier = this
    .clip(RoundedCornerShape(radius))
    .background(Color(0xA8080C12))
    .border(1.dp, Color(0x1AFFFFFF), RoundedCornerShape(radius))

/** Botón redondo de vidrio. */
@Composable
fun GlassIcon(icon: Int, description: String, modifier: Modifier = Modifier, size: androidx.compose.ui.unit.Dp = 38.dp,
              tint: Color = Jx.Text, onClick: () -> Unit) {
    Box(modifier.size(size).clip(androidx.compose.foundation.shape.CircleShape).background(Color(0xA8080C12))
        .border(1.dp, Color(0x1AFFFFFF), androidx.compose.foundation.shape.CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center) {
        androidx.compose.material3.Icon(androidx.compose.ui.res.painterResource(icon), description, Modifier.size(size * 0.45f), tint = tint)
    }
}

/** Botón del dock: ícono con su nombre chico debajo. */
@Composable
private fun DockItem(label: String, icon: Int, highlight: Boolean = false, onClick: () -> Unit) {
    Column(Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        androidx.compose.material3.Icon(androidx.compose.ui.res.painterResource(icon), null, Modifier.size(20.dp),
            tint = if (highlight) Jx.Live else Jx.Text)
        Text(label, style = PType.Tiny, color = Jx.TextSoft, maxLines = 1)
    }
}

/** "Más": las demás opciones en cuadrícula (panel translúcido a la izquierda). */
@Composable
private fun MoreSheet(favorite: Boolean, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val items = listOf(
        Triple("audio", "Audio", R.drawable.ic_audio),
        Triple("subs", "Subtítulos", R.drawable.ic_subs),
        Triple("picture", "Imagen", R.drawable.ic_resize),
        Triple("pickguide", "Elegir guía", R.drawable.ic_guide),
        Triple("fav", if (favorite) "En favoritos" else "Favorito", if (favorite) R.drawable.tv_ic_star_filled else R.drawable.tv_ic_star),
        Triple("reload", "Recargar", R.drawable.tv_ic_restart),
    )
    PlayerSheet(onDismiss) {
        Text("Más opciones", style = PType.H2, color = Jx.Text, modifier = Modifier.padding(horizontal = 22.dp, vertical = 6.dp))
        Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items.chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { (key, label, icon) ->
                        Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(Color(0x14FFFFFF))
                            .clickable { onPick(key) }.padding(vertical = 14.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            androidx.compose.material3.Icon(androidx.compose.ui.res.painterResource(icon), null, Modifier.size(22.dp),
                                tint = if (key == "fav" && favorite) Color(0xFFF5B83D) else Jx.Text)
                            Text(label, style = PType.Small, color = Jx.TextSoft, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}
