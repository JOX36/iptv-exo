package com.jox3.iptvexo.phone

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import androidx.lifecycle.repeatOnLifecycle
import com.jox3.iptvexo.R
import com.jox3.iptvexo.tv.PlayerLauncher
import com.jox3.iptvexo.tv.data.Account
import com.jox3.iptvexo.tv.data.AccountStore
import com.jox3.iptvexo.tv.data.ServerHub
import com.jox3.iptvexo.tv.data.LibraryStore
import com.jox3.iptvexo.tv.data.Movie
import com.jox3.iptvexo.tv.data.SavedItem
import com.jox3.iptvexo.tv.data.Section
import com.jox3.iptvexo.tv.data.TvRepo
import com.jox3.iptvexo.tv.data.XtreamApi
import com.jox3.iptvexo.tv.player.LivePlayback
import com.jox3.iptvexo.tv.player.VodPlayback
import com.jox3.iptvexo.tv.ui.Jx

private enum class Tab(val label: String, @DrawableRes val icon: Int) {
    Home("Inicio", R.drawable.tv_ic_home),
    Live("En vivo", R.drawable.tv_ic_live),
    Matches("Partidos", R.drawable.tv_ic_ball),
    Movies("Películas", R.drawable.tv_ic_movie),
    Series("Series", R.drawable.tv_ic_series),
    Search("Buscar", R.drawable.tv_ic_search),
    Settings("Ajustes", R.drawable.tv_ic_settings),   // fija abajo solo en JOX3 En Vivo
}

/** Cada app muestra solo sus pestañas; JOX3 En Vivo arranca en los canales. */
private fun Tab.allowed() = when (this) {
    Tab.Home -> !com.jox3.iptvexo.AppMode.live
    Tab.Live -> !com.jox3.iptvexo.AppMode.cine
    Tab.Movies, Tab.Series -> !com.jox3.iptvexo.AppMode.live
    Tab.Search -> true
    Tab.Matches -> com.jox3.iptvexo.AppMode.live
    Tab.Settings -> com.jox3.iptvexo.AppMode.live
}
private val homeTab: Tab get() = if (com.jox3.iptvexo.AppMode.live) Tab.Live else Tab.Home

/** Pantallas que se abren encima de la pestaña actual. */
private sealed interface Page {
    data class MovieDetail(val movie: Movie) : Page
    data class SeriesDetail(val id: String, val name: String, val poster: String) : Page
    data object Settings : Page
    data object Servers : Page
}

@Composable
fun PhoneApp(act: PhoneActivity) {
    val context = LocalContext.current
    val accounts = remember { AccountStore(context) }
    var account by remember { mutableStateOf(accounts.current()) }
    var adding by remember { mutableStateOf(false) }
    // Lista enviada por otra app (jox3://add): confirmar, comprobar y abrirla
    com.jox3.iptvexo.tv.screens.AddListPrompt(tv = false, accounts) { a, isNew, chosen ->
        accounts.use(a)
        if (chosen != null) {
            // Se eligió perfil en la ventana: si ese perfil ya tiene servidores propios, este queda suyo
            val others = accounts.all().filter { it.key != a.key }
            if (isNew && com.jox3.iptvexo.tv.data.ServerAccess.hasOwn(context, others, chosen))
                com.jox3.iptvexo.tv.data.ServerAccess.setOwner(context, a.key, chosen.id)
            // Entrar directo en ese perfil (si tiene PIN, igual lo pide)
            if (!chosen.hasPin) com.jox3.iptvexo.tv.data.Profiles.current = chosen
        } else if (isNew) com.jox3.iptvexo.tv.data.ServerAccess.claimNew(context, accounts, a)
        account = a; adding = false
    }
    val acc = account
    if (acc == null || adding) {
        PhoneLogin(accounts, onLogin = { a ->
                val isNew = accounts.all().none { it.key == a.key }
                accounts.use(a)
                if (isNew) com.jox3.iptvexo.tv.data.ServerAccess.claimNew(context, accounts, a)
                account = a; adding = false
            },
            onCancel = if (adding) ({ adding = false }) else null)
        BackHandler(enabled = adding) { adding = false }
        return
    }
    key(acc.key) {
        val profiles = remember { com.jox3.iptvexo.tv.data.ProfileStore(context.applicationContext, acc) }
        // En el celular entra directo si se marcó "Recordar en este celular"
        var profile by remember { mutableStateOf(profiles.autoPick(tv = false)) }
        var previous by remember { mutableStateOf<com.jox3.iptvexo.tv.data.Profile?>(null) }
        val prof = profile
        if (prof == null) {
            com.jox3.iptvexo.tv.screens.ProfileGate(profiles, tv = false, onPick = { profile = it },
                onCancel = previous?.let { p -> { profile = p } })
        } else key(prof.id) {
            val repo = remember { TvRepo(context.applicationContext, XtreamApi(acc), LibraryStore(context, acc.key, prof.id)) }
            // Código JOX3 del perfil: trae servidores agregados en otros equipos y sube contraseñas cambiadas
            LaunchedEffect(prof.id) {
                delay(4000)
                profiles.byId(prof.id)?.takeIf { it.vaultId.isNotEmpty() }?.let {
                    com.jox3.iptvexo.tv.data.Vault.refresh(context.applicationContext, it, accounts)
                }
            }
            // Historial en la nube: se sincroniza mientras la app está en pantalla
            val syncOwner = LocalLifecycleOwner.current
            LaunchedEffect(repo) {
                syncOwner.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                    com.jox3.iptvexo.tv.data.CloudSync.run(context.applicationContext, acc, repo.library, profiles)
                }
            }
            androidx.compose.runtime.CompositionLocalProvider(
                com.jox3.iptvexo.tv.LocalProfile provides com.jox3.iptvexo.tv.ProfileCtx(profiles.byId(prof.id) ?: prof) {
                    previous = prof; profile = null
                }) {
                com.jox3.iptvexo.tv.screens.VaultUnlockGate(profiles, tv = false, profileId = prof.id,
                    onSwitch = { a -> val isNew = accounts.all().none { it.key == a.key }; accounts.use(a); if (isNew) com.jox3.iptvexo.tv.data.ServerAccess.claimNew(context, accounts, a); account = a }) {
                    PhoneShell(act, repo, accounts, acc,
                        onSwitch = { a -> val isNew = accounts.all().none { it.key == a.key }; accounts.use(a); if (isNew) com.jox3.iptvexo.tv.data.ServerAccess.claimNew(context, accounts, a); account = a },
                        onAdd = { adding = true },
                        onLogout = { accounts.delete(acc); account = accounts.shown().firstOrNull()?.also { accounts.use(it) } })
                }
            }
        }
    }
}

@Composable
private fun PhoneShell(
    act: PhoneActivity, repo: TvRepo, accounts: AccountStore, account: Account,
    onSwitch: (Account) -> Unit, onAdd: () -> Unit, onLogout: () -> Unit,
) {
    val context = LocalContext.current
    val live = remember { LivePlayback(context.applicationContext, repo) }
    val vod = remember { VodPlayback(context.applicationContext, repo.library) }
    // Intro y créditos: lo aprendido se comparte con todos los que usan la app
    vod.skip.account = repo.api.account
    val launcher = remember { PlayerLauncher().also { it.repo = repo; it.vod = vod } }
    PlayerLauncher.current = launcher
    vod.beforeOpen = { live.stop() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                // En la ventana flotante (PiP) la app queda "en pausa" pero el video debe seguir
                Lifecycle.Event.ON_PAUSE -> if (!act.isPipNow()) { live.onPause(); vod.onPause() }
                // Al cerrar la ventanita (o salir de la app) sí se detiene
                Lifecycle.Event.ON_STOP -> { live.onPause(); vod.onPause() }
                Lifecycle.Event.ON_RESUME -> { live.onResume(); vod.onResume() }
                else -> Unit
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs); live.release(); vod.release() }
    }
    // La guía de internet empieza a prepararse en segundo plano
    LaunchedEffect(repo) { runCatching { repo.categories(Section.LIVE) } }

    // ── Ventana flotante (PiP) ──
    val livePb = live   // (dentro del objeto, "live" es la propiedad de PipControls)
    act.pipControls = object : PhoneActivity.PipControls {
        override val active get() = (vod.open && vod.player != null) || livePb.current != null
        override val playing get() = if (vod.open) vod.playing else livePb.playingNow
        override val live get() = !vod.open && livePb.current != null
        override fun playPause() {
            if (vod.open) vod.togglePlay() else livePb.player?.let { if (it.isPlaying) it.pause() else it.play() }
        }
        override fun next() { if (!vod.open) livePb.zap(+1) }
        override fun prev() { if (!vod.open) livePb.zap(-1) }
    }
    LaunchedEffect(vod.open, vod.playing, live.current?.id, live.playingNow) { act.updatePip() }

    // ── Chromecast ──
    val cast = remember { PhoneCast(context) }
    DisposableEffect(cast) {
        cast.onDisconnected = { pos ->
            // Al cortar, se sigue en el celular (películas y series, en el minuto del TV)
            live.player?.volume = 1f; vod.player?.volume = 1f
            if (vod.open) vod.player?.let { p -> if (pos > 0) p.seekTo(pos); p.play() }
            else live.player?.play()
        }
        cast.start()
        onDispose { cast.release() }
    }
    val castingTo = cast.connectedTo
    // Lo que se ve (canal, película o episodio) se manda al Chromecast; al cambiar de canal o episodio, también
    LaunchedEffect(castingTo, live.current?.id, vod.item?.id, vod.open) {
        if (castingTo == null) return@LaunchedEffect
        val item = vod.item
        val ch = live.current
        when {
            vod.open && item != null -> cast.load(CastMedia(item.url, item.subtitle.takeIf { it.isNotBlank() && it != "Película" }
                ?.let { "${item.title} · $it" } ?: item.title, item.image, live = false, startMs = vod.position))
            ch != null -> cast.load(CastMedia(repo.api.liveUrl(ch.id), ch.name, ch.logo, live = true))
        }
    }
    // Mientras se transmite, el celular no suena ni reproduce (evita el audio doble)
    LaunchedEffect(castingTo, live.playingNow, vod.playing) {
        if (castingTo == null) return@LaunchedEffect
        live.player?.let { it.volume = 0f; it.pause() }
        vod.player?.let { it.volume = 0f; it.pause() }
    }

    var tab by remember { mutableStateOf(homeTab) }
    val pages = remember { mutableStateListOf<Page>() }
    // Fuera de En vivo el canal se corta (salvo que se esté viendo a pantalla completa)
    LaunchedEffect(tab) { if (tab != Tab.Live) live.stop() }

    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val liveActive = tab == Tab.Live && live.current != null && !vod.open
    val fullscreen = landscape && (vod.open || liveActive)
    LaunchedEffect(fullscreen) { act.setFullscreenMode(fullscreen) }

    fun openMovie(m: Movie) { pages.add(Page.MovieDetail(m)) }
    // "Porque viste…" al terminar una película o serie
    var because by remember { mutableStateOf<SavedItem?>(null) }
    vod.onFinished = { because = it; act.exitLandscape() }
    // Ver juntos: escuchar el reproductor y abrir lo que ve la sala
    var joinTogether by remember { mutableStateOf(false) }
    com.jox3.iptvexo.tv.player.WatchTogether.opener = { m -> com.jox3.iptvexo.tv.player.WatchTogether.openHere(m, repo, launcher) }
    LaunchedEffect(vod.open, vod.index) { com.jox3.iptvexo.tv.player.WatchTogether.bind(vod) }
    LaunchedEffect(vod.open) { if (vod.open) joinTogether = false }
    com.jox3.iptvexo.tv.player.WatchTogether.appContext = context.applicationContext

    // Llegó un enlace de invitación: unirse a la sala y mostrar cómo va
    val pendingJoin = com.jox3.iptvexo.tv.player.WatchTogether.pendingJoin
    LaunchedEffect(pendingJoin) {
        val c = pendingJoin ?: return@LaunchedEffect
        com.jox3.iptvexo.tv.player.WatchTogether.pendingJoin = null
        com.jox3.iptvexo.tv.player.WatchTogether.join(c)
        joinTogether = true
    }
    fun openSeries(id: String, name: String, poster: String) { pages.add(Page.SeriesDetail(id, name, poster)) }
    // Pestaña a la que vuelve Atrás desde En vivo (el buscador, si el canal se eligió ahí)
    var backTab by remember { mutableStateOf<Tab?>(null) }
    fun playChannel(list: List<com.jox3.iptvexo.tv.data.Channel>, i: Int, label: String = "", from: Tab? = null) {
        val c = list.getOrNull(i) ?: return
        if (!c.id.startsWith("ext:")) repo.library.addRecentChannel(SavedItem("live", c.id, c.name, c.logo, categoryId = c.categoryId))
        backTab = from ?: if (com.jox3.iptvexo.tv.data.SearchMemory.fromSearch) Tab.Search else null
        com.jox3.iptvexo.tv.data.SearchMemory.fromSearch = false
        vod.close(); pages.clear(); tab = Tab.Live
        live.play(c, list, label)
    }
    // JOX3 En Vivo: al abrir, ya está pasando un canal
    if (com.jox3.iptvexo.AppMode.live) LaunchedEffect(Unit) {
        com.jox3.iptvexo.tv.player.LiveAutoStart.startOnce(repo, live, fullscreen = false)
    }
    // Recordatorios: revisar cada 20 s si algo empieza
    LaunchedEffect(Unit) { while (true) { com.jox3.iptvexo.tv.data.Reminders.checkDue(context); kotlinx.coroutines.delay(20_000) } }
    // Libreta del vigilante: qué canales funcionan (se trae lo nuevo cada 10 min)
    if (!com.jox3.iptvexo.AppMode.cine) LaunchedEffect(Unit) {
        while (true) {
            runCatching { com.jox3.iptvexo.tv.data.WatchBook.refresh(context, com.jox3.iptvexo.tv.data.AccountStore(context).all()) }
            kotlinx.coroutines.delay(10 * 60_000L)
        }
    }
    // Se tocó la notificación de un recordatorio (jox3://open?kind=live…): poner ese canal
    val openLink = com.jox3.iptvexo.tv.GoogleTv.pendingLink
    LaunchedEffect(openLink) {
        val (accKey, item) = com.jox3.iptvexo.tv.GoogleTv.parse(openLink) ?: return@LaunchedEffect
        com.jox3.iptvexo.tv.GoogleTv.pendingLink = null
        // De otro servidor: se cambia a ese y se abre allá
        if (accKey != account.key) {
            accounts.shown().firstOrNull { it.key == accKey }?.let { a ->
                val kind = when (item.kind) { "episode" -> "series"; else -> item.kind }
                val id = if (item.kind == "episode") item.seriesId.ifBlank { item.id } else item.id
                ServerHub.pendingOpen = ServerHub.Copy(a, kind, id, item.name.substringBefore(" · "), item.image, item.ext, item.categoryId); onSwitch(a)
            }
            return@LaunchedEffect
        }
        // Recordatorio o widget: poner el canal, seguir la película o abrir la serie
        when (item.kind) {
            "live" -> playChannel(listOf(com.jox3.iptvexo.tv.data.Channel(item.id, item.name, item.image, item.categoryId, 1)), 0)
            "movie" -> launcher.playMovie(item.id, item.name, item.image, item.ext, item.categoryId)
            "episode", "series" -> openSeries(item.seriesId.ifBlank { item.id }, item.name.substringBefore(" · "), item.image)
        }
    }
    // Widget del celular: se deja al día con lo que se ve (seguir viendo, favoritos)
    val widgetTick = repo.library.progressVersion.value + repo.library.favorites.size * 31 + (repo.library.recentChannels.firstOrNull()?.id?.hashCode() ?: 0) +
        com.jox3.iptvexo.tv.data.Today.picks.value.size * 7 + com.jox3.iptvexo.tv.data.Today.alerts.size * 13 +
        repo.epgVersion.value * 17   // cuando llega la guía, los canales del widget dejan de decir "Sin guía"
    LaunchedEffect(account.key, widgetTick) {
        kotlinx.coroutines.delay(3000)
        runCatching { com.jox3.iptvexo.phone.widget.HomeWidget.publish(context, repo, com.jox3.iptvexo.tv.data.Profiles.current?.name.orEmpty()) }
    }

    // ── Varios servidores ──
    LaunchedEffect(account.key) {
        val all = accounts.shown()
        ServerHub.refresh(all)
        // El catálogo de este servidor se lee (del equipo o de internet) apenas abre: el buscador responde al instante
        kotlinx.coroutines.delay(4000)
        runCatching { repo.searchIndex() }
        if (all.size > 1 && ServerHub.searchAllEnabled(context)) {
            kotlinx.coroutines.delay(3000)
            ServerHub.ensureIndexes(context, all.filter { it.key != account.key }, keep = !ServerHub.lowMemory(context))
        }
    }
    // Se llegó aquí desde el buscador de otro servidor: abrir lo que se eligió
    LaunchedEffect(account.key) {
        val p = ServerHub.pendingOpen ?: return@LaunchedEffect
        if (p.account.key != account.key) return@LaunchedEffect
        ServerHub.pendingOpen = null
        // Venía del buscador: dejarlo debajo para que Atrás vuelva a los resultados
        if (com.jox3.iptvexo.tv.data.SearchMemory.fromSearch && p.kind != "live") { tab = Tab.Search; com.jox3.iptvexo.tv.data.SearchMemory.fromSearch = false }
        when (p.kind) {
            "movie" -> openMovie(Movie(p.id, p.name, p.image, p.rating, p.ext, p.categoryId, 0L))
            "series" -> openSeries(p.id, p.name, p.image)
            "live" -> playChannel(listOf(com.jox3.iptvexo.tv.data.Channel(p.id, p.name, p.image, p.categoryId, 1)), 0)
        }
    }

    BackHandler {
        when {
            fullscreen -> act.exitLandscape()
            vod.open -> vod.close()
            pages.isNotEmpty() -> pages.removeAt(pages.lastIndex)
            tab == Tab.Live && backTab != null -> { tab = backTab!!; backTab = null }
            tab != homeTab -> tab = homeTab
            else -> act.finish()
        }
    }

    val serverCtx = remember(account) {
        com.jox3.iptvexo.tv.data.ServerCtx(account, accounts.shown()) { c -> ServerHub.pendingOpen = c; onSwitch(c.account) }
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalCast provides cast, com.jox3.iptvexo.tv.data.LocalServers provides serverCtx) {
    Box(Modifier.fillMaxSize().background(if (fullscreen || act.inPip) androidx.compose.ui.graphics.Color.Black else Jx.Bg)) {
        // "Avísame cuando juegue…": aviso arriba cuando empieza lo que se pidió vigilar
        com.jox3.iptvexo.tv.data.Today.repo = repo
        LaunchedEffect(Unit) { com.jox3.iptvexo.tv.data.Today.watch(context) }
        val alert = com.jox3.iptvexo.tv.data.Today.banner.value
        if (alert != null && !act.inPip) {
            LaunchedEffect(alert) { kotlinx.coroutines.delay(45_000); if (com.jox3.iptvexo.tv.data.Today.banner.value == alert) com.jox3.iptvexo.tv.data.Today.banner.value = null }
            Row(Modifier.zIndex(10f).align(Alignment.TopCenter).statusBarsPadding().padding(10.dp).fillMaxWidth()
                .clip(RoundedCornerShape(16.dp)).background(androidx.compose.ui.graphics.Color(0xF2101722)).padding(12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("🔔 " + (if (alert.liveNow) "Ya empezó" else "Empieza " + alert.whenText().lowercase()) + " · " + alert.guide,
                        style = PType.Tiny, color = Jx.Accent, maxLines = 1)
                    Text(alert.title, style = PType.Label, color = Jx.Text, maxLines = 2)
                }
                PButton("Ver", Modifier) { com.jox3.iptvexo.tv.data.Today.banner.value = null; playChannel(listOf(alert.prepare()), 0) }
                RoundIcon(R.drawable.ic_close, "Después", tint = Jx.Muted, iconSize = 16.dp) { com.jox3.iptvexo.tv.data.Today.banner.value = null }
            }
        }
        // En la ventana flotante solo se ve el video (sin botones)
        if (act.inPip) {
            if (vod.open) PlayerSurface(vod.player, Modifier.fillMaxSize(), vod.resizeMode, keepOn = vod.playing)
            else PlayerSurface(live.player, Modifier.fillMaxSize(), live.resizeMode, keepOn = live.keepAwake, live = true)
            return@Box
        }
        if (fullscreen) {
            if (vod.open) VodFullscreenPhone(vod) { act.exitLandscape() }
            else LiveFullscreenPhone(live, repo) { act.exitLandscape() }
            com.jox3.iptvexo.tv.player.TogetherBadge(Modifier.align(Alignment.TopCenter).padding(top = 14.dp), big = false,
                onLeave = { com.jox3.iptvexo.tv.player.WatchTogether.leave() })
            return@Box
        }
        // Recordatorio que empieza ahora
        com.jox3.iptvexo.tv.data.Reminders.due.value?.let { r ->
            Box(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = 12.dp, end = 12.dp, bottom = 76.dp).zIndex(11f)) {
                com.jox3.iptvexo.tv.screens.ReminderBanner(tv = false, r = r,
                    onWatch = {
                        com.jox3.iptvexo.tv.data.Reminders.due.value = null
                        if (r.acc == account.key) playChannel(listOf(r.channel()), 0)
                        else accounts.shown().firstOrNull { it.key == r.acc }?.let { a ->
                            ServerHub.pendingOpen = ServerHub.Copy(a, "live", r.chId, r.chName, r.logo, "", r.cat); onSwitch(a)
                        }
                    },
                    onClose = { com.jox3.iptvexo.tv.data.Reminders.due.value = null })
            }
        }
        // Ver juntos: aviso de la sala (encima de todo) y ventana para unirse
        com.jox3.iptvexo.tv.player.TogetherBadge(
            Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 56.dp).zIndex(10f), big = false,
            onLeave = { com.jox3.iptvexo.tv.player.WatchTogether.leave() })
        if (joinTogether) PhoneTogetherJoin(onDismiss = { joinTogether = false })
        Column(Modifier.fillMaxSize().navigationBarsPadding()) {
            val page = pages.lastOrNull()
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    vod.open -> Box(Modifier.statusBarsPadding()) {
                        VodScreen(vod, repo.library, onFullscreen = { act.enterLandscape() }, onClose = { vod.close() }, repo = repo,
                            onPlayMovie = { m -> launcher.playMovie(m.id, m.name, m.poster, m.ext, m.categoryId) })
                    }
                    because != null -> because?.let { b ->
                        PhoneBecause(repo, b,
                            onOpen = { r ->
                                because = null
                                if (r.kind == "series") openSeries(r.id, r.name, r.image)
                                else openMovie(Movie(r.id, r.name, r.image, "", r.ext, r.categoryId, 0L))
                            },
                            onClose = { because = null; pages.clear(); tab = homeTab })
                    }
                    page is Page.MovieDetail -> key(page.movie.id) {
                        PhoneMovieDetail(repo, launcher, page.movie, onOpenMovie = ::openMovie) { pages.removeAt(pages.lastIndex) }
                    }
                    page is Page.SeriesDetail -> PhoneSeriesDetail(repo, launcher, page.id, page.name, page.poster) { pages.removeAt(pages.lastIndex) }
                    page is Page.Servers -> Box(Modifier.statusBarsPadding()) {
                        PhoneServers(accounts, account, onSwitch = onSwitch, onAdd = onAdd,
                            onDeleted = { a -> if (a.key == account.key) onLogout() }) { pages.removeAt(pages.lastIndex) }
                    }
                    page is Page.Settings -> Box(Modifier.statusBarsPadding()) {
                        PhoneSettings(repo, act, account, onAddAccount = onAdd, onLogout = onLogout,
                            onServers = { pages.add(Page.Servers) }, onImported = onSwitch) { pages.removeAt(pages.lastIndex) }
                    }
                    tab == Tab.Matches -> Box(Modifier.statusBarsPadding()) {
                        PhoneMatches(repo, onSearch = { q ->
                            com.jox3.iptvexo.tv.data.SearchMemory.query = q
                            com.jox3.iptvexo.tv.data.SearchMemory.only = null
                            pages.clear(); tab = Tab.Search
                        }) { chans, i, label -> playChannel(chans, i, label, from = Tab.Matches) }
                    }
                    tab == Tab.Settings -> Box(Modifier.statusBarsPadding()) {
                        PhoneSettings(repo, act, account, onAddAccount = onAdd, onLogout = onLogout,
                            onServers = { pages.add(Page.Servers) }, onImported = onSwitch) { tab = Tab.Live }
                    }
                    tab == Tab.Live -> Box(Modifier.statusBarsPadding()) {
                        PhoneLiveScreen(repo, live, onFullscreen = { act.enterLandscape() })
                    }
                    else -> Column(Modifier.statusBarsPadding()) {
                        Header(accounts, account, onSwitch, onAdd, onSettings = { pages.add(Page.Settings) },
                            onServers = { pages.add(Page.Servers) }, onTogether = { joinTogether = true })
                        Box(Modifier.weight(1f)) {
                            when (tab) {
                                Tab.Home -> PhoneHome(repo, launcher, ::openMovie, ::openSeries, ::playChannel)
                                Tab.Movies -> PhoneCatalog(repo, Section.VOD, ::openMovie, ::openSeries)
                                Tab.Series -> PhoneCatalog(repo, Section.SERIES, ::openMovie, ::openSeries)
                                Tab.Search -> PhoneSearch(repo, ::openMovie, ::openSeries, ::playChannel,
                                    account = account, accounts = accounts.shown(), onSwitch = onSwitch)
                                Tab.Live -> Unit
                                Tab.Matches, Tab.Settings -> Unit
                            }
                        }
                    }
                }
            }
            if (!vod.open) BottomBar(tab) { t -> pages.clear(); backTab = null; tab = t }
        }
    }
    }
}

@Composable
private fun Header(accounts: AccountStore, account: Account, onSwitch: (Account) -> Unit, onAdd: () -> Unit, onSettings: () -> Unit,
                   onServers: () -> Unit, onTogether: () -> Unit = {}) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 6.dp, top = 8.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("J3", style = PType.H1, color = Jx.Accent)
        Spacer(Modifier.size(12.dp))
        Box {
            Row(
                Modifier.clip(RoundedCornerShape(18.dp)).background(Jx.Surface).clickable { menu = true }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(account.label, style = PType.Label, color = Jx.TextSoft, maxLines = 1)
                Icon(painterResource(R.drawable.ic_chevron_down), "Cambiar de cuenta", Modifier.size(14.dp), tint = Jx.Muted)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = Jx.Surface) {
                accounts.shown().forEach { a ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(a.label, style = PType.Label, color = if (a.key == account.key) Jx.Accent else Jx.Text)
                                Text(a.user, style = PType.Tiny, color = Jx.Muted)
                            }
                        },
                        onClick = { menu = false; if (a.key != account.key) onSwitch(a) },
                    )
                }
                DropdownMenuItem(text = { Text("Mis servidores", style = PType.Label, color = Jx.Text) }, onClick = { menu = false; onServers() })
                DropdownMenuItem(text = { Text("👥 Ver juntos (unirme)", style = PType.Label, color = Jx.Text) }, onClick = { menu = false; onTogether() })
                DropdownMenuItem(text = { Text("+ Agregar servidor", style = PType.Label, color = Jx.Accent) }, onClick = { menu = false; onAdd() })
            }
        }
        Spacer(Modifier.weight(1f))
        // Ver juntos: unirse con un código (siempre a la vista)
        RoundIcon(R.drawable.ic_together, "Ver juntos", tint = Jx.TextSoft, onClick = onTogether)
        // Perfil activo: tocarlo lleva a "¿Quién está viendo?"
        val pc = com.jox3.iptvexo.tv.LocalProfile.current
        pc.profile?.let { p ->
            com.jox3.iptvexo.tv.screens.ProfileBadge(p, 36.dp,
                Modifier.clip(androidx.compose.foundation.shape.CircleShape).clickable(onClickLabel = "Cambiar perfil") { pc.switch() })
            Spacer(Modifier.size(6.dp))
        }
        RoundIcon(R.drawable.tv_ic_settings, "Ajustes y cuenta", tint = Jx.TextSoft, onClick = onSettings)
    }
}

@Composable
private fun BottomBar(current: Tab, onSelect: (Tab) -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(Jx.Rail).height(64.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Tab.values().filter { it.allowed() }.forEach { t ->
            val sel = t == current
            Column(
                Modifier.weight(1f).height(64.dp).clickable { onSelect(t) },
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
            ) {
                Box(Modifier.clip(RoundedCornerShape(14.dp)).background(if (sel) Jx.SurfaceHi else androidx.compose.ui.graphics.Color.Transparent)
                    .padding(horizontal = 14.dp, vertical = 4.dp)) {
                    Icon(painterResource(t.icon), null, Modifier.size(22.dp), tint = if (sel) Jx.Accent else Jx.Muted)
                }
                Text(t.label, style = PType.Tiny, color = if (sel) Jx.Accent else Jx.Muted, modifier = Modifier.padding(top = 2.dp))
            }
        }
    }
}
