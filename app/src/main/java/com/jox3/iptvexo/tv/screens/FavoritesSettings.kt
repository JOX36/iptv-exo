package com.jox3.iptvexo.tv.screens

import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.jox3.iptvexo.R
import com.jox3.iptvexo.tv.Nav
import com.jox3.iptvexo.tv.Route
import com.jox3.iptvexo.tv.TvHost
import com.jox3.iptvexo.tv.player.LocalLive
import com.jox3.iptvexo.tv.data.Account
import com.jox3.iptvexo.tv.data.Channel
import com.jox3.iptvexo.tv.data.Movie
import com.jox3.iptvexo.tv.data.ServerInfo
import com.jox3.iptvexo.tv.data.TvRepo
import com.jox3.iptvexo.tv.ui.ActionButton
import com.jox3.iptvexo.tv.ui.ChannelTile
import com.jox3.iptvexo.tv.ui.Jx
import com.jox3.iptvexo.tv.ui.PosterCard
import com.jox3.iptvexo.tv.ui.Safe
import com.jox3.iptvexo.tv.ui.ShelfRow
import com.jox3.iptvexo.tv.ui.StatusBox
import com.jox3.iptvexo.tv.ui.Type
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Favoritos: canales, películas y series. OK mantenido quita un favorito. */
@Composable
fun FavoritesScreen(repo: TvRepo, nav: Nav, host: TvHost) {
    val player = LocalLive.current
    val lib = repo.library
    val favs = lib.favorites.toList().filter { com.jox3.iptvexo.AppMode.allowsKind(it.kind) }
    val live = favs.filter { it.kind == "live" }
    val movies = favs.filter { it.kind == "movie" }
    val series = favs.filter { it.kind == "series" }

    if (favs.isEmpty()) {
        StatusBox("Aún no tienes favoritos.\nMantén pulsado OK sobre un canal, película o serie para agregarlo.")
        return
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = Safe.V, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        item(key = "title") {
            Text("Favoritos", style = Type.H1, color = Jx.Text, modifier = Modifier.padding(start = Safe.H))
        }
        if (live.isNotEmpty()) item(key = "live") {
            val chans = live.mapIndexed { i, s -> Channel(s.id, s.name, com.jox3.iptvexo.tv.data.ChannelLogos.logoFor(s.image, s.name), s.categoryId, i + 1) }
            ShelfRow("Canales") {
                itemsIndexed(chans, key = { _, c -> "c" + c.id }) { i, c ->
                    ChannelTile(c.name, c.logo, onClick = { player.playFullscreen(chans, i, "Favoritos") },
                        onLongClick = { lib.toggleFavorite(live[i]) })
                }
            }
        }
        if (movies.isNotEmpty()) item(key = "movies") {
            ShelfRow("Películas") {
                items(movies, key = { "m" + it.id }) { s ->
                    PosterCard(s.name, s.image, onClick = {
                        nav.open(Route.MovieDetail(Movie(s.id, s.name, s.image, "", s.ext, s.categoryId, 0)))
                    }, onLongClick = { lib.toggleFavorite(s) })
                }
            }
        }
        if (series.isNotEmpty()) item(key = "series") {
            ShelfRow("Series") {
                items(series, key = { "s" + it.id }) { s ->
                    PosterCard(s.name, s.image, onClick = { nav.open(Route.SeriesDetail(s.id, s.name, s.image)) },
                        onLongClick = { lib.toggleFavorite(s) })
                }
            }
        }
    }
}

/** Cuenta, actualizaciones y opciones de la app. */
@Composable
fun SettingsScreen(repo: TvRepo, host: TvHost, account: Account, onLogout: () -> Unit, onDelete: () -> Unit,
                   onImported: (Account) -> Unit = {}) {
    // Subir súper lista (.m3u): se guarda como una lista más y se abre
    val tctx0 = androidx.compose.ui.platform.LocalContext.current
    val scope0 = androidx.compose.runtime.rememberCoroutineScope()
    var importMsg by remember { mutableStateOf("") }
    val pickM3u = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { importMsg = "Leyendo la lista…"; scope0.launch {
            val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.jox3.iptvexo.tv.data.M3uLists.importUri(tctx0, uri) }
            r.onSuccess { importMsg = "Lista agregada: ${it.label}"; onImported(it) }
                .onFailure { importMsg = it.message ?: "No se pudo leer el archivo" }
        } }
    }
    var confirmDelete by remember { mutableStateOf(false) }
    var recordings by remember { mutableStateOf(false) }
    if (recordings) { RecordingsScreen(tv = true) { recordings = false }; return }
    var downloads by remember { mutableStateOf(false) }
    if (downloads) { DownloadsScreen(tv = true) { downloads = false }; return }
    var organize by remember { mutableStateOf(false) }
    if (organize) { CategoryOrganizer(repo, tv = true) { organize = false }; return }
    val info by produceState<Result<ServerInfo>?>(null) { value = runCatching { repo.api.serverInfo() } }
    val firstReq = remember { FocusRequester() }
    val date = SimpleDateFormat("d 'de' MMMM 'de' yyyy", Locale("es"))

    Row(Modifier.fillMaxSize().padding(horizontal = Safe.H, vertical = Safe.V), horizontalArrangement = Arrangement.spacedBy(48.dp)) {
        Column(Modifier.width(380.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Ajustes y cuenta", style = Type.H1, color = Jx.Text)
            ActionButton("📂 Subir súper lista (.m3u)", {
                runCatching { pickM3u.launch(arrayOf("*/*")) }.onFailure {
                    importMsg = "Este TV no tiene para elegir archivos. Envíala desde el celular: en Mis servidores → Agregar, escanea el QR y usa \"Enviar archivo al TV\"."
                }
            }, Modifier.fillMaxWidth())
            if (importMsg.isNotBlank()) Text(importMsg, style = Type.Small, color = Jx.Gold)
            Card {
                Line("Servidor", account.label)
                Line("Usuario", account.user)
                val i = info?.getOrNull()
                when {
                    info == null -> Line("Estado", "Consultando…")
                    i == null -> Line("Estado", "No se pudo consultar")
                    else -> {
                        Line("Estado", if (i.status.equals("Active", true)) "Activa" else i.status,
                            if (i.status.equals("Active", true)) Jx.Ok else Jx.Live)
                        val exp = i.expires
                        if (exp != null) {
                            val days = ((exp - System.currentTimeMillis()) / 86_400_000L).coerceAtLeast(0)
                            Line("Vence", date.format(Date(exp)))
                            Line("Días restantes", "$days", when { days < 7 -> Jx.Live; days < 30 -> Jx.Gold; else -> Jx.Ok })
                        } else Line("Vence", "Sin fecha")
                        Line("Conexiones", "${i.activeCons} / ${i.maxCons}")
                    }
                }
            }
        }
        Column(Modifier.width(320.dp).fillMaxHeight().verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(top = 52.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ActionButton("Buscar actualizaciones", host::checkUpdates, Modifier.fillMaxWidth().focusRequester(firstReq),
                icon = R.drawable.tv_ic_update)
            ActionButton("⏺ Grabaciones", { recordings = true }, Modifier.fillMaxWidth(), icon = R.drawable.ic_record)
            ActionButton("Descargas", { downloads = true }, Modifier.fillMaxWidth(), icon = R.drawable.ic_download)
            ActionButton("Organizar categorías", { organize = true }, Modifier.fillMaxWidth(), icon = R.drawable.tv_ic_list)
            // Zona horaria: automática (por internet) o la del equipo
            val tctx = androidx.compose.ui.platform.LocalContext.current
            var tzAuto by remember { mutableStateOf(com.jox3.iptvexo.tv.data.AppTime.isAuto(tctx)) }
            var tzTick by remember { mutableStateOf(0) }
            LaunchedEffect(tzAuto) { repeat(6) { kotlinx.coroutines.delay(1000); tzTick++ } }
            val nowLabel = remember(tzTick, tzAuto) { SimpleDateFormat("h:mm a", Locale("es")).format(Date()) }
            ActionButton("Hora: " + nowLabel, {
                tzAuto = !tzAuto; com.jox3.iptvexo.tv.data.AppTime.setAuto(tctx, tzAuto)
            }, Modifier.fillMaxWidth())
            Text("Zona: " + com.jox3.iptvexo.tv.data.AppTime.label(tctx) + ". OK para cambiar entre automática y la del equipo.",
                style = Type.Small, color = Jx.Faint)
            // Respaldo automático: si un canal se cae, otra señal del mismo canal
            var failover by remember { mutableStateOf(com.jox3.iptvexo.tv.player.Failover.enabled(tctx)) }
            ActionButton("Cambiar sola de señal si el canal falla: " + if (failover) "Sí" else "No", {
                failover = !failover; com.jox3.iptvexo.tv.player.Failover.setEnabled(tctx, failover)
            }, Modifier.fillMaxWidth())
            // Libreta del vigilante: qué hacer con los canales que salen caídos
            if (!com.jox3.iptvexo.AppMode.cine) {
                var deadMode by remember { mutableStateOf(com.jox3.iptvexo.tv.data.WatchBook.deadMode(tctx)) }
                ActionButton("Canales caídos (vigilante): " + listOf("Al final de la lista", "Escondidos", "Mostrar igual")[deadMode], {
                    deadMode = (deadMode + 1) % 3; com.jox3.iptvexo.tv.data.WatchBook.setDeadMode(tctx, deadMode)
                }, Modifier.fillMaxWidth())
                val wb = remember { com.jox3.iptvexo.tv.data.AccountStore(tctx).current()?.let { com.jox3.iptvexo.tv.data.WatchBook.summary(it) } }
                Text(if (wb == null || wb.first + wb.second + wb.third == 0) "Vigilante: aún no hay datos de esta lista (se llenan cuando el celular vigilante la revise)."
                    else "Vigilante en esta lista: ${wb.first} bien · ${wb.second} lentos · ${wb.third} caídos", style = Type.Small, color = Jx.Muted)
            }
            // Lo mejor de hoy (fila del Inicio) y avisos de partidos/programas
            var todayOn by remember { mutableStateOf(com.jox3.iptvexo.tv.data.Today.enabled(tctx)) }
            ActionButton("“Lo mejor de hoy” en el Inicio: " + if (todayOn) "Sí" else "No", {
                todayOn = !todayOn; com.jox3.iptvexo.tv.data.Today.setEnabled(tctx, todayOn); if (!todayOn) com.jox3.iptvexo.tv.data.Today.picks.value = emptyList()
            }, Modifier.fillMaxWidth())
            Text("Lo mejor de hoy: " + com.jox3.iptvexo.tv.data.Today.status.value, style = Type.Small, color = Jx.Muted)
            ActionButton("Volver a preparar “Lo mejor de hoy”", { com.jox3.iptvexo.tv.data.Today.refresh() }, Modifier.fillMaxWidth())
            LaunchedEffect(Unit) { com.jox3.iptvexo.tv.data.Today.loadAlerts(tctx) }
            com.jox3.iptvexo.tv.data.Today.alerts.toList().forEach { t ->
                ActionButton("🔔 Aviso: “$t” · quitar", { com.jox3.iptvexo.tv.data.Today.removeAlert(tctx, t) }, Modifier.fillMaxWidth())
            }
            // Vigilante: imagen negra o letrero de error → otra señal
            var watch by remember { mutableStateOf(com.jox3.iptvexo.tv.player.FrameWatch.enabled(tctx)) }
            ActionButton("Vigilar la imagen (letreros de error, pantalla negra): " + if (watch) "Sí" else "No", {
                watch = !watch; com.jox3.iptvexo.tv.player.FrameWatch.setEnabled(tctx, watch)
            }, Modifier.fillMaxWidth())
            // Guía automática: la IA busca y aplica la guía que corresponde a lo que se ve
            var autoGuide by remember { mutableStateOf(com.jox3.iptvexo.tv.player.AutoGuide.enabled(tctx)) }
            ActionButton("Guía automática con IA: " + if (autoGuide) "Sí" else "No", {
                autoGuide = !autoGuide; com.jox3.iptvexo.tv.player.AutoGuide.setEnabled(tctx, autoGuide)
            }, Modifier.fillMaxWidth())
            // Búsqueda con IA (frases como "pon el partido de Millonarios")
            var aiSearch by remember { mutableStateOf(com.jox3.iptvexo.tv.data.SmartSearch.enabled(tctx)) }
            ActionButton("Búsqueda con IA: " + if (aiSearch) "Sí" else "No", {
                aiSearch = !aiSearch; com.jox3.iptvexo.tv.data.SmartSearch.setEnabled(tctx, aiSearch)
            }, Modifier.fillMaxWidth())
            // Clic suave al mover el cursor (como TiviMate)
            var navSound by remember { mutableStateOf(com.jox3.iptvexo.tv.ui.NavSound.enabled(tctx)) }
            ActionButton("Sonido al navegar: " + if (navSound) "Sí" else "No", {
                navSound = !navSound; com.jox3.iptvexo.tv.ui.NavSound.setEnabled(tctx, navSound)
            }, Modifier.fillMaxWidth())
            // Series: saltar la intro solo / aprender intros y créditos
            var skipAuto by remember { mutableStateOf(com.jox3.iptvexo.tv.player.skip.SkipDetector.autoSkip(tctx)) }
            var skipLearn by remember { mutableStateOf(com.jox3.iptvexo.tv.player.skip.SkipDetector.detect(tctx)) }
            ActionButton("Saltar la intro solo: " + if (skipAuto) "Sí" else "No", {
                skipAuto = !skipAuto; com.jox3.iptvexo.tv.player.skip.SkipDetector.setAutoSkip(tctx, skipAuto)
            }, Modifier.fillMaxWidth())
            ActionButton("Aprender intros y créditos: " + if (skipLearn) "Sí" else "No", {
                skipLearn = !skipLearn; com.jox3.iptvexo.tv.player.skip.SkipDetector.setDetect(tctx, skipLearn)
            }, Modifier.fillMaxWidth())
            Text("En series aparece «Saltar intro» y, en los créditos, «Siguiente episodio». Se aprende al ver 2 capítulos y se comparte con todos los que usan la app.",
                style = Type.Small, color = Jx.Faint)
            ActionButton("Cambiar de cuenta", onLogout, Modifier.fillMaxWidth(), icon = R.drawable.tv_ic_logout)
            // Se pide confirmar: la primera pulsación solo cambia el texto
            ActionButton(if (confirmDelete) "OK otra vez para eliminar" else "Eliminar esta cuenta",
                { if (confirmDelete) onDelete() else confirmDelete = true },
                Modifier.fillMaxWidth().onFocusChanged { if (!it.isFocused) confirmDelete = false },
                icon = R.drawable.ic_delete)
            if (confirmDelete) Text("Se borra del equipo con sus favoritos e historial.", style = Type.Small, color = Jx.Live)
            // Ajuste automático de la frecuencia de la TV (películas y series)
            val sctx = androidx.compose.ui.platform.LocalContext.current
            var afr by remember { mutableStateOf(com.jox3.iptvexo.tv.GoogleTv.afrEnabled(sctx)) }
            ActionButton("Ajustar la TV al video: " + if (afr) "Sí" else "No", {
                afr = !afr; com.jox3.iptvexo.tv.GoogleTv.setAfr(sctx, afr)
            }, Modifier.fillMaxWidth())
            Text("Cambia la frecuencia de la TV (24, 25, 50, 60 Hz) a la de cada película para que se vea fluida. " +
                "Al empezar, la pantalla puede quedar negra un segundo.", style = Type.Small, color = Jx.Faint)
            // Video por túnel (experimental)
            var tunnel by remember { mutableStateOf(com.jox3.iptvexo.tv.GoogleTv.tunnelEnabled(sctx)) }
            ActionButton("Video por túnel: " + if (tunnel) "Sí" else "No", {
                tunnel = !tunnel; com.jox3.iptvexo.tv.GoogleTv.setTunnel(sctx, tunnel)
            }, Modifier.fillMaxWidth())
            Text("El video y el sonido van directo al chip de la TV: menos trabajo para el equipo y la imagen va más pareja. " +
                "Aplica al abrir el siguiente video. Si algo se ve negro o sin sonido, desactívalo.", style = Type.Small, color = Jx.Faint)
            // Diagnóstico: qué se publicó en la pantalla de inicio de la TV
            Text("INICIO DE LA TV", style = Type.Eyebrow, color = Jx.Muted, modifier = Modifier.padding(top = 6.dp))
            Text("Inicio del equipo: " + com.jox3.iptvexo.tv.GoogleTv.homeLauncher(sctx), style = Type.Small, color = Jx.TextSoft)
            Text(com.jox3.iptvexo.tv.GoogleTv.continueStatus, style = Type.Small, color = Jx.TextSoft)
            if (com.jox3.iptvexo.tv.GoogleTv.channelStatus.isNotBlank())
                Text(com.jox3.iptvexo.tv.GoogleTv.channelStatus, style = Type.Small, color = Jx.TextSoft)
            ActionButton("Publicar en el inicio ahora", {
                com.jox3.iptvexo.tv.GoogleTv.syncContinue(sctx, account, repo.library)
                com.jox3.iptvexo.tv.GoogleTv.syncFavoritesChannel(sctx, account, repo.library.favorites.toList()) { "" }
            }, Modifier.fillMaxWidth())
            var bgTrailer by remember { mutableStateOf(com.jox3.iptvexo.tv.data.Tmdb.backgroundTrailers(sctx)) }
            ActionButton("Tráiler de fondo: " + if (bgTrailer) "Sí" else "No", {
                bgTrailer = !bgTrailer; com.jox3.iptvexo.tv.data.Tmdb.setBackgroundTrailers(sctx, bgTrailer)
            }, Modifier.fillMaxWidth())
            Text("En la ficha de las películas, el tráiler oficial se ve sin sonido detrás del título.", style = Type.Small, color = Jx.Faint)
            Text("${com.jox3.iptvexo.AppMode.appName} ${host.appVersion()}", style = Type.Small, color = Jx.Faint, modifier = Modifier.padding(top = 8.dp))
            Text("Las versiones nuevas se instalan solas: la app avisa al abrirse.", style = Type.Small, color = Jx.Faint)
        }
    }
    LaunchedEffect(Unit) { runCatching { firstReq.requestFocus() } }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(Jx.Surface, RoundedCornerShape(12.dp)).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) { content() }
}

@Composable
private fun Line(label: String, value: String, color: androidx.compose.ui.graphics.Color = Jx.Text) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, style = Type.Label, color = Jx.Muted, modifier = Modifier.weight(1f))
        Text(value, style = Type.Label, color = color)
    }
}


