package com.jox3.iptvexo.tv.player

import com.jox3.iptvexo.phone.glass
import android.view.KeyEvent as AndroidKey
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.border
import androidx.compose.ui.zIndex
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.widthIn
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import com.jox3.iptvexo.R
import com.jox3.iptvexo.tv.data.Channel
import com.jox3.iptvexo.tv.data.EpgItem
import com.jox3.iptvexo.tv.data.SavedItem
import com.jox3.iptvexo.tv.data.TvRepo
import com.jox3.iptvexo.tv.ui.FocusSurface
import com.jox3.iptvexo.tv.ui.JxIcon
import com.jox3.iptvexo.tv.ui.Jx
import com.jox3.iptvexo.tv.ui.RemoteImage
import com.jox3.iptvexo.tv.ui.ThinProgress
import com.jox3.iptvexo.tv.ui.Type
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private val timeFmt get() = SimpleDateFormat("h:mm a", Locale("es"))
private fun hhmm(ms: Long) = if (ms > 0) timeFmt.format(Date(ms)) else ""

/**
 * Capa de video: un solo PlayerView que se dibuja en la ventanita de vista
 * previa o a pantalla completa. Cambiar de tamaño no recarga el canal.
 */
@OptIn(UnstableApi::class)
@Composable
fun VideoLayer(live: LivePlayback, modifier: Modifier = Modifier) {
    val bounds = live.previewBounds
    val full = live.fullscreen
    if (live.current == null || (!full && bounds == null)) return
    val density = LocalDensity.current
    val box = if (full || bounds == null) modifier.fillMaxSize() else with(density) {
        modifier
            .offset { IntOffset(bounds.left.roundToInt(), bounds.top.roundToInt()) }
            .size(bounds.width.toDp(), bounds.height.toDp())
            .clip(RoundedCornerShape(12.dp))
    }
    Box(box.background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    setKeepContentOnPlayerReset(true)   // al cambiar de canal no parpadea en negro
                    isFocusable = false
                    isFocusableInTouchMode = false
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                }
            },
            update = { v ->
                if (v.player !== live.player) v.player = live.player
                FrameWatch.attach(v.videoSurfaceView)   // el vigilante mira esta imagen
                v.resizeMode = if (full) live.resizeMode else AspectRatioFrameLayout.RESIZE_MODE_FIT
                // Mientras el canal se reproduce, el TV no entra en reposo ni en protector de pantalla
                v.keepScreenOn = live.keepAwake
            },
            modifier = Modifier.fillMaxSize(),
        )
        // Respaldo automático: aviso corto de que cambió de señal
        live.notice?.let { n ->
            Box(Modifier.align(Alignment.TopCenter).padding(top = if (full) 28.dp else 8.dp)
                .background(Color(0xE6070A0F), RoundedCornerShape(10.dp)).padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text("⇄ $n", style = if (full) Type.Label else Type.Small, color = Jx.Accent)
            }
        }
        val st = live.status
        if (st != null) {
            Box(Modifier.align(Alignment.Center).background(Color(0xCC070A0F), RoundedCornerShape(10.dp))
                .padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text(st, style = if (full) Type.Label else Type.Small, color = Jx.Text)
            }
        }
    }
}

/** Opciones de la barra inferior. Las que tienen panel lo muestran apenas reciben el foco. */
private enum class Opt(val label: String, val hasPanel: Boolean) {
    Channels("Canales", true),
    // La guía va al principio, junto a Canales (antes quedaba fuera de la pantalla en el TV Box)
    Programs("Guía", false),   // abre la mini grilla (no un panel)
    // La IA mira la imagen y dice qué se está viendo (película, partido y marcador…)
    What("¿Qué estoy viendo?", true),
    // Ver el programa de ahora desde que empezó (si el canal guarda archivo; si no, lo explica)
    Restart("Desde el inicio", false),
    Guide("Elegir guía", true),
    Record("Grabar", true),
    Info("Información", true),
    Audio("Audio", true),
    Subtitles("Subtítulos", true),
    Picture("Imagen", true),
    Favorite("Favorito", false),
    Reload("Recargar", false),
    More("Más", false),   // solo en la Cabina (JOX3 En Vivo)
}

/** Botones de la Cabina: los de uso diario y, con "Más", el resto. */
private val CabinaMain = listOf(Opt.Channels, Opt.Programs, Opt.Guide, Opt.Record, Opt.Audio, Opt.More)
private val CabinaMore = listOf(Opt.More, Opt.What, Opt.Restart, Opt.Info, Opt.Subtitles, Opt.Picture, Opt.Favorite, Opt.Reload)

/** En la Cabina la Guía es un panel a la derecha (no la mini grilla). */
private fun Opt.panel() = hasPanel || (com.jox3.iptvexo.AppMode.live && this == Opt.Programs)

/** Fondo translúcido de los paneles: se sigue viendo el video detrás. */
internal val PanelBrush = Brush.horizontalGradient(listOf(Color(0xB3070A0F), Color(0x80070A0F), Color(0x33070A0F)))

/**
 * Controles a pantalla completa, al estilo del reproductor de JOX3 Verifier:
 * arriba el canal y la guía (AHORA / DESPUÉS con avance), abajo una barra de
 * opciones. Al moverte por las opciones, su panel (canales, audio, subtítulos,
 * imagen) aparece al instante; con ▲ u OK entras en él.
 *
 * Con los controles ocultos: ▲▼ cambian de canal, ◀▶ abren la lista de canales,
 * OK muestra las opciones, los números van directo a un canal y Atrás vuelve a
 * la guía (el video sigue sin cortarse).
 */
@Composable
fun LiveFullscreen(live: LivePlayback, repo: TvRepo, onExit: () -> Unit) {
    // Pasando canales seguidos: se muestra el que se va a poner (se conecta cuando se detiene)
    val ch = live.zapTarget ?: live.current ?: return
    val cabina = com.jox3.iptvexo.AppMode.live
    var more by remember { mutableStateOf(false) }   // Cabina: "Más" muestra el resto de botones
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var bars by remember { mutableStateOf(true) }
    // Guía automática: a los 40 s de ver el canal, revisa si su guía corresponde a lo que se ve
    LaunchedEffect(ch.id) {
        delay(40_000)
        if (live.current?.id != ch.id || live.status != null) return@LaunchedEffect
        AutoGuide.check(ctx, repo, ch)?.let { msg -> android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show() }
    }
    var option by remember { mutableStateOf<Opt?>(null) }        // opción con el foco (decide el panel)
    var inPanel by remember { mutableStateOf(false) }            // el foco está dentro del panel
    var rootFocused by remember { mutableStateOf(false) }
    var anyFocus by remember { mutableStateOf(false) }      // el reproductor o algo dentro tiene el foco
    var activity by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val rootReq = remember { FocusRequester() }
    val optReqs = remember { Opt.values().associateWith { FocusRequester() } }
    val panelReq = remember { FocusRequester() }
    var pendingPanelFocus by remember { mutableStateOf(false) }
    // El panel de la opción solo se abre al elegirla (OK o ▲). Con OK en el video
    // aparecen primero la información del canal y los botones, sin panel.
    var panelOpen by remember { mutableStateOf(false) }
    val lib = repo.library
    val index = live.channels.indexOfFirst { it.id == ch.id }

    // Pedidos de foco "diferidos": se cumplen en el cuadro siguiente, cuando lo que
    // iba a desaparecer (un panel, una opción) ya no está. Así el foco nunca queda
    // en un elemento borrado (era lo que a veces dejaba el OK sin responder).
    var focusRootTick by remember { mutableIntStateOf(0) }
    var focusOptTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(focusRootTick) {
        if (focusRootTick == 0) return@LaunchedEffect
        delay(16); runCatching { rootReq.requestFocus() }
    }
    LaunchedEffect(focusOptTick) {
        if (focusOptTick == 0) return@LaunchedEffect
        delay(16); option?.let { o -> runCatching { optReqs.getValue(o).requestFocus() } }
    }

    // Mini grilla de la guía (◀▶ con los controles ocultos, el botón GUÍA del control o la opción "Guía")
    var grid by remember { mutableStateOf(false) }
    fun openGrid() {
        bars = false; option = null; inPanel = false; panelOpen = false
        grid = true   // la grilla toma el foco sola al aparecer
    }
    fun closeGrid() { grid = false; focusRootTick++ }

    fun hideAll() {
        bars = false; option = null; inPanel = false; panelOpen = false; more = false
        runCatching { rootReq.requestFocus() }
        focusRootTick++
    }

    /** Atrás, de adentro hacia afuera: panel → opciones → información → volver a la guía. */
    fun goBack() {
        when {
            grid -> closeGrid()
            inPanel && option != null -> { panelOpen = false; focusOptTick++ }
            panelOpen && option != null -> panelOpen = false
            option != null || bars -> hideAll()
            else -> onExit()
        }
    }
    fun openOptions(focus: Opt, enterPanel: Boolean = false) {
        bars = true
        option = focus
        panelOpen = enterPanel
        pendingPanelFocus = enterPanel
        // El foco se mueve en el siguiente cuadro, cuando la barra ya existe
    }

    /** OK sobre un botón de opciones (mismo comportamiento en JOX3 TV y en la Cabina). */
    fun onOptClick(opt: Opt) {
        when (opt) {
            Opt.Favorite -> lib.toggleFavorite(SavedItem("live", ch.id, ch.name, ch.logo, categoryId = ch.categoryId))
            Opt.Reload -> live.reload()
            Opt.More -> { more = !more; option = if (more) CabinaMore[1] else Opt.More; focusOptTick++ }
            Opt.Programs -> if (cabina) { panelOpen = true; pendingPanelFocus = true } else openGrid()
            Opt.Restart -> {
                val now = System.currentTimeMillis()
                val cur = repo.cachedEpg(ch)?.firstOrNull { now in it.start until it.end }
                val msg = when {
                    ch.archiveDays <= 0 -> "Este canal no guarda programas pasados en tu servidor, así que no se puede ver desde el inicio. Busca los canales con ⏪."
                    cur == null -> "No encuentro qué programa dan ahora en la guía de este canal."
                    !repo.canCatchup(ch, cur) -> "El programa acaba de empezar. Prueba en un minuto."
                    else -> null
                }
                if (msg != null) android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show()
                else com.jox3.iptvexo.tv.PlayerLauncher.current?.playCatchup(ch, cur!!)
            }
            // OK abre el panel y entra en él
            else -> { panelOpen = true; pendingPanelFocus = true }
        }
    }

    // Número de canal escrito con el control
    var digits by remember { mutableStateOf("") }
    LaunchedEffect(digits) {
        if (digits.isEmpty()) return@LaunchedEffect
        delay(1500)
        val n = digits.toIntOrNull() ?: 0
        digits = ""
        if (n in 1..live.channels.size) live.playIndex(n - 1)
    }

    // Al cambiar de canal se muestra la información unos segundos (sin opciones)
    LaunchedEffect(ch.id) {
        if (option == null) { bars = true; activity = System.currentTimeMillis() }
    }
    // Todo se oculta solo tras 6 s sin tocar el control
    LaunchedEffect(bars, activity) {
        if (!bars) return@LaunchedEffect
        // "¿Qué estoy viendo?" abierto: no se cierra solo (hay que poder leerlo); se cierra con Atrás
        if (option == Opt.What && panelOpen) return@LaunchedEffect
        delay(if (option != null) 8000 else 5000)
        hideAll()
    }
    // Llevar el foco a la opción (o dentro de su panel) cuando se abren las opciones
    LaunchedEffect(bars, option, pendingPanelFocus) {
        val o = option ?: return@LaunchedEffect
        if (!bars) return@LaunchedEffect
        delay(50)
        if (pendingPanelFocus) {
            pendingPanelFocus = false
            runCatching { panelReq.requestFocus() }
        } else if (rootFocused) {
            runCatching { optReqs.getValue(o).requestFocus() }
        }
    }

    // Red de seguridad: si el foco se pierde (un panel desapareció con el foco dentro),
    // vuelve al reproductor para que OK y las flechas sigan respondiendo.
    LaunchedEffect(anyFocus) {
        if (anyFocus) return@LaunchedEffect
        delay(120)
        if (!anyFocus) runCatching { rootReq.requestFocus() }
    }

    // Respaldo: si el foco se perdiera, Atrás igual llega por aquí
    BackHandler { goBack() }

    Box(
        Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { ev ->
                activity = System.currentTimeMillis()
                val code = ev.nativeKeyEvent.keyCode
                if (code == AndroidKey.KEYCODE_BACK || code == AndroidKey.KEYCODE_ESCAPE) {
                    // Se atiende al soltar la tecla y se consume entera (bajada y subida)
                    if (ev.type == KeyEventType.KeyUp && !ev.nativeKeyEvent.isCanceled) goBack()
                    true
                } else false
            }
            .onFocusChanged { anyFocus = it.hasFocus }
            .focusRequester(rootReq)
            .onFocusChanged { rootFocused = it.isFocused }
            .focusable()
            .onKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown || !rootFocused) return@onKeyEvent false
                when (val code = ev.nativeKeyEvent.keyCode) {
                    AndroidKey.KEYCODE_DPAD_UP, AndroidKey.KEYCODE_CHANNEL_UP -> { live.zap(+1); true }
                    AndroidKey.KEYCODE_DPAD_DOWN, AndroidKey.KEYCODE_CHANNEL_DOWN -> { live.zap(-1); true }
                    // ▶ o GUÍA: la mini grilla (como en TiviMate); ◀: la lista de canales
                    AndroidKey.KEYCODE_DPAD_RIGHT, AndroidKey.KEYCODE_GUIDE -> {
                        if (cabina) openOptions(Opt.Programs, enterPanel = true) else openGrid(); true
                    }
                    AndroidKey.KEYCODE_DPAD_LEFT, AndroidKey.KEYCODE_TV_INPUT -> { openOptions(Opt.Channels, enterPanel = true); true }
                    AndroidKey.KEYCODE_DPAD_CENTER, AndroidKey.KEYCODE_ENTER, AndroidKey.KEYCODE_NUMPAD_ENTER,
                    AndroidKey.KEYCODE_INFO, AndroidKey.KEYCODE_MENU -> { openOptions(option ?: Opt.Channels); true }
                    AndroidKey.KEYCODE_MEDIA_PLAY_PAUSE, AndroidKey.KEYCODE_MEDIA_PAUSE, AndroidKey.KEYCODE_MEDIA_PLAY -> {
                        live.player?.let { if (it.isPlaying) it.pause() else it.play() }; true
                    }
                    in AndroidKey.KEYCODE_0..AndroidKey.KEYCODE_9 -> {
                        if (digits.length < 4) digits += (code - AndroidKey.KEYCODE_0).toString(); true
                    }
                    else -> false
                }
            }
    ) {
        // JOX3 En Vivo: estilo "Cabina" (tablero tipo HUD sobre el canal), con el marcador dentro
        val score = if (cabina) rememberMatch(repo, ch) else null
        if (cabina && bars) {
            CabinaHud(live, repo, ch, index, showZap = option == null, score = score, withGuide = option != null)
        } else if (cabina && score != null) GoalCard(score) else if (bars) {
            // ── Arriba: franja delgada con lo del CANAL (cuál es, calidad, hora) ──
            TopStrip(live, ch, index, repo, withGuide = option != null)
        }

        // ── Panel de la opción enfocada (translúcido, encima del video) ──
        val o = option
        if (bars && o != null && o.panel() && panelOpen) {
            Box(
                (if (cabina)
                    Modifier.align(Alignment.TopStart).padding(start = 28.dp, top = CABINA_TOP, bottom = CABINA_BOTTOM)
                        .then(if (o == Opt.Info || o == Opt.What) Modifier.fillMaxWidth(0.6f) else Modifier.width(if (o == Opt.Channels) 420.dp else 360.dp))
                        .fillMaxHeight().hud(16.dp)
                else if (!cabina)
                    // JOX3 TV: entre la franja de arriba y la banda de abajo, pegado a la izquierda y
                    // siempre del mismo alto (Información y "¿Qué estoy viendo?" más anchos: traen más texto)
                    Modifier.align(Alignment.TopStart).padding(start = 24.dp, top = PANEL_TOP, bottom = PANEL_BOTTOM)
                        .then(if (o == Opt.Info || o == Opt.What) Modifier.fillMaxWidth(0.6f) else Modifier.width(if (o == Opt.Channels) 400.dp else 340.dp))
                        .fillMaxHeight()
                else if (cabina)
                    // Cabina: paneles a la derecha, con borde neón (el partido se sigue viendo en el centro)
                    Modifier.align(Alignment.TopEnd).padding(top = 92.dp, bottom = 112.dp, end = 28.dp)
                        .width(if (o == Opt.Channels) 420.dp else 400.dp).fillMaxHeight().hud(16.dp)
                else Modifier)
                    .onFocusChanged { inPanel = it.hasFocus }
                    // Al salir del panel hacia abajo se vuelve a SU opción (no a la más cercana);
                    // por los costados o arriba no se sale.
                    .focusProperties {
                        exit = { d ->
                            when (d) {
                                FocusDirection.Down -> optReqs.getValue(o)
                                FocusDirection.Left, FocusDirection.Right, FocusDirection.Up -> FocusRequester.Cancel
                                else -> FocusRequester.Default
                            }
                        }
                    }
                    .focusGroup()
            ) {
                when (o) {
                    Opt.Channels -> ChannelPanel(live, repo, panelReq) { hideAll() }
                    Opt.Audio -> TrackPanel(live.player, live.tracksVersion, C.TRACK_TYPE_AUDIO, panelReq)
                    Opt.Subtitles -> TrackPanel(live.player, live.tracksVersion, C.TRACK_TYPE_TEXT, panelReq)
                    Opt.Picture -> PicturePanel(live.resizeMode, { live.resizeMode = it }, panelReq)
                    Opt.Info -> LiveInfoPanel(live, repo, ch)
                    Opt.What -> WhatPanel(live, repo, ch, panelReq)
                    Opt.Guide -> GuidePickPanel(repo, ch, panelReq)
                    Opt.Programs -> ProgramsPanel(repo, ch, panelReq)
                    Opt.Record -> RecordPanel(repo, ch, panelReq)
                    else -> Unit
                }
            }
        }

        // ── Abajo (JOX3 TV): banda del PROGRAMA. Al entrar: ahora, avance y después.
        //    Con OK: el programa en una línea y, debajo, los 12 botones (la misma pieza que crece) ──
        if (!cabina && bars) {
            Column(
                Modifier.align(Alignment.BottomStart).fillMaxWidth()
                    .padding(start = 24.dp, end = 24.dp, bottom = 16.dp)
                    // ▲ sobre un botón con panel lo abre y entra en él (si el panel aún no está abierto)
                    .onPreviewKeyEvent { ev ->
                        val k = ev.nativeKeyEvent.keyCode
                        if (k == AndroidKey.KEYCODE_DPAD_UP && option != null && !panelOpen && option?.panel() == true) {
                            if (ev.type == KeyEventType.KeyDown) { panelOpen = true; pendingPanelFocus = true }
                            true
                        } else false
                    }
                    .glass(18.dp)
                    .padding(start = 14.dp, end = 14.dp, top = if (option != null) 4.dp else 10.dp, bottom = if (option != null) 4.dp else 12.dp),
            ) {
                if (option == null) EpgLines(ch, repo)
                else {
                    OptionButtons(option = option, cabina = false, more = false, isFav = lib.isFavorite("live", ch.id),
                        resizeMode = live.resizeMode, optReqs = optReqs,
                        onFocused = { option = it }, onClick = { onOptClick(it) })
                }
            }
        }

        // ── Abajo (JOX3 En Vivo · Cabina): su barra de opciones ──
        if (cabina && bars && option != null) {
            Column(
                Modifier.align(Alignment.BottomStart).fillMaxWidth()
                    // ▲ sobre un botón con panel lo abre y entra en él (si el panel aún no está abierto)
                    .onPreviewKeyEvent { ev ->
                        val k = ev.nativeKeyEvent.keyCode
                        if (k == AndroidKey.KEYCODE_DPAD_UP && !panelOpen && option?.panel() == true) {
                            if (ev.type == KeyEventType.KeyDown) { panelOpen = true; pendingPanelFocus = true }
                            true
                        } else false
                    }
                    .padding(start = 28.dp, end = 28.dp, bottom = 22.dp)
                    .hud(14.dp).padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                OptionButtons(option = option, cabina = true, more = more, isFav = lib.isFavorite("live", ch.id),
                    resizeMode = live.resizeMode, optReqs = optReqs,
                    onFocused = { option = it }, onClick = { onOptClick(it) })
            }
        }

        if (grid) TvMiniGuide(live, repo, onClose = { closeGrid() })

        if (digits.isNotEmpty()) {
            Text(digits, style = Type.Hero, color = Jx.Text,
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 90.dp, end = 48.dp)
                    .background(Color(0xCC070A0F), RoundedCornerShape(12.dp)).padding(horizontal = 18.dp, vertical = 6.dp))
        }
    }

    LaunchedEffect(Unit) { runCatching { rootReq.requestFocus() } }
}

/** Pestaña de la barra de opciones: al recibir el foco muestra su panel. */
@Composable
internal fun OptionTab(
    label: String, icon: Int, selected: Boolean, modifier: Modifier,
    onFocused: () -> Unit, onClick: () -> Unit, cabina: Boolean = false,
) {
    // Estilo "dock": ícono con su nombre debajo; el enfocado se pinta de celeste (en la Cabina, de neón)
    // JOX3 TV: botones compactos para que los 12 quepan sin deslizar; el enfocado crece,
    // se pinta de celeste con un aro blanco y queda por encima de sus vecinos
    var focused by remember { mutableStateOf(false) }
    FocusSurface(
        onClick = onClick,
        modifier = modifier.height(48.dp)
            .zIndex(if (focused) 1f else 0f)
            .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocused() },
        shape = RoundedCornerShape(if (cabina) 12.dp else 12.dp),
        focusedScale = 1.22f,
        container = if (selected) (if (cabina) Color(0x2600E5FF) else Color(0x2E22C3EE)) else Color.Transparent,
        content = if (selected) (if (cabina) Neon else Jx.Accent) else Jx.TextSoft,
        focusedContainer = if (cabina) Neon else Jx.Accent,
        focusedContent = if (cabina) Color(0xFF04121A) else Jx.OnAccent,
        ring = false,
    ) {
        if (focused) Box(Modifier.matchParentSize().border(1.5.dp, Color.White, RoundedCornerShape(12.dp)))
        Column(Modifier.fillMaxHeight().padding(horizontal = 7.dp), verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally) {
            JxIcon(icon, 17.dp)
            Text(label, style = Type.Small.copy(fontSize = 10.sp,
                    fontWeight = if (focused) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Normal),
                maxLines = 1, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

@Composable
internal fun Clock() {
    val now by produceState(System.currentTimeMillis()) {
        while (true) { value = System.currentTimeMillis(); delay(20_000) }
    }
    Text(hhmm(now), style = Type.H2, color = Jx.Text)
}

/** Alto que dejan libre la franja de arriba y la banda de abajo (con botones) para los paneles. */
private val PANEL_TOP = 150.dp
private val PANEL_BOTTOM = 104.dp
/** Lo mismo en JOX3 En Vivo (su franja es un poco más alta y puede traer el marcador). */
private val CABINA_TOP = 172.dp
private val CABINA_BOTTOM = 96.dp

/**
 * Lo del PROGRAMA, en la banda de abajo.
 * Completo (al entrar): "AHORA 7:30–9:15 Título", avance con lo que queda y "DESPUÉS 9:15 Título".
 * [compact] (con los botones abiertos): todo en una sola línea.
 */
@Composable
private fun EpgLines(ch: Channel, repo: TvRepo, compact: Boolean = false) {
    val version by repo.epgVersion
    val epg by produceState<List<EpgItem>?>(repo.cachedEpg(ch), ch.id, version) {
        value = repo.epg(ch)
        // Se actualiza sola cada minuto (cambio de programa, avance de la barra)
        while (true) { delay(60_000); value = repo.epg(ch) }
    }
    val list = epg.orEmpty()
    val now = repo.nowPlaying(list)
    if (now == null) {
        Text(if (epg == null) "Buscando la guía…" else "Sin guía de programación para este canal", style = Type.Small, color = Jx.Muted)
        return
    }
    val left = ((now.end - System.currentTimeMillis()) / 60_000L).coerceAtLeast(0)
    val leftTxt = if (left >= 60) "quedan ${left / 60} h ${left % 60}" else "quedan $left min"
    if (compact) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("AHORA", style = Type.Eyebrow, color = Jx.Accent)
            Text("${hhmm(now.start)} – ${hhmm(now.end)}", style = Type.Small, color = Jx.Muted)
            Text(now.label, style = Type.Label, color = Jx.Text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false))
            ThinProgress(now.progress(), Modifier.width(160.dp), height = 3.dp)
            Text(leftTxt, style = Type.Small, color = Jx.Muted, maxLines = 1)
        }
        return
    }
    val next = repo.nextAfter(list, now)
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("AHORA", style = Type.Eyebrow, color = Jx.Accent)
            Text("${hhmm(now.start)} – ${hhmm(now.end)}", style = Type.Small, color = Jx.Muted)
            Text(now.label, style = Type.Label, color = Jx.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ThinProgress(now.progress(), Modifier.width(300.dp), height = 3.dp)
            Text(leftTxt, style = Type.Small, color = Jx.Muted)
            if (next != null) {
                Text("DESPUÉS", style = Type.Eyebrow, color = Jx.Muted, modifier = Modifier.padding(start = 14.dp))
                Text(hhmm(next.start), style = Type.Small, color = Jx.Muted)
                Text(next.label, style = Type.Small, color = Jx.TextSoft, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * Arriba (JOX3 TV): número, logo, canal y categoría a la izquierda · EN VIVO, calidad, respaldo
 * y hora pegados a la derecha. Con [withGuide] (al dar OK) trae debajo lo que están dando.
 */
@Composable
private fun TopStrip(live: LivePlayback, ch: Channel, index: Int, repo: TvRepo, withGuide: Boolean) {
    Column(
        Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp).fillMaxWidth()
            .glass(16.dp).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = if (withGuide) 12.dp else 8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (index >= 0) Text("${index + 1}", style = Type.H2, color = Jx.Accent)
            RemoteImage(ch.logo, ch.name, Modifier.size(34.dp).clip(RoundedCornerShape(8.dp)), scale = ContentScale.Fit)
            // Nombre y categoría ocupan todo el espacio libre: lo de la derecha queda pegado al borde
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(ch.name, style = Type.H2, color = Jx.Text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false))
                if (live.group.isNotBlank()) Text(live.group, style = Type.Small, color = Jx.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text("EN VIVO", style = Type.Eyebrow, color = Color.White,
                modifier = Modifier.background(Jx.Live, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp))
            if (live.quality.isNotEmpty()) {
                Text(live.quality, style = Type.Small, color = Jx.Accent,
                    modifier = Modifier.background(Color(0x33081626), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp))
            }
            // Señal de respaldo en uso (cambió sola porque la original falló)
            live.backup?.let { b ->
                val all = com.jox3.iptvexo.tv.data.AccountStore(androidx.compose.ui.platform.LocalContext.current).all()
                Text("⇄ Respaldo · " + com.jox3.iptvexo.tv.data.ServerHub.letter(all, b.account), style = Type.Small, color = Jx.Text,
                    modifier = Modifier.background(Color(0x55FFB020), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp))
            }
            Clock()
        }
        if (withGuide) Box(Modifier.padding(start = 46.dp, top = 8.dp)) { EpgLines(ch, repo) }
    }
}

/** Los botones de opciones (12 en JOX3 TV; en la Cabina los principales y "Más"). */
@Composable
private fun OptionButtons(
    option: Opt?, cabina: Boolean, more: Boolean, isFav: Boolean, resizeMode: Int,
    optReqs: Map<Opt, FocusRequester>, onFocused: (Opt) -> Unit, onClick: (Opt) -> Unit,
) {
    // Los 12 a la vista (sin "Más"). En la Cabina primero los que más se usan ahí.
    val shown = if (!cabina) Opt.values().filter { it != Opt.More }
        else (CabinaMain + CabinaMore).filter { it != Opt.More }.distinct()
    // JOX3 TV: los 12 botones a la vista, repartidos a lo ancho, dentro de la banda (sin fondo propio)
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        shown.forEach { opt ->
            OptionTab(
                cabina = cabina,
                label = when (opt) {
                    Opt.Favorite -> if (isFav) "En favoritos" else "Favorito"
                    Opt.Picture -> resizeLabel(resizeMode)
                    Opt.More -> if (more) "◀ Volver" else "Más"
                    else -> opt.label
                },
                icon = when (opt) {
                    Opt.Channels -> R.drawable.tv_ic_list
                    Opt.Audio -> R.drawable.ic_audio
                    Opt.Subtitles -> R.drawable.ic_subs
                    Opt.Picture -> R.drawable.ic_resize
                    Opt.Favorite -> if (isFav) R.drawable.tv_ic_star_filled else R.drawable.tv_ic_star
                    Opt.Reload -> R.drawable.tv_ic_restart
                    Opt.Info -> R.drawable.tv_ic_info
                    Opt.What -> R.drawable.ic_sparkles
                    Opt.Guide -> R.drawable.tv_ic_check
                    Opt.Programs -> R.drawable.ic_guide
                    Opt.Record -> R.drawable.ic_record
                    Opt.Restart -> R.drawable.tv_ic_restart
                    Opt.More -> if (more) R.drawable.ic_back else R.drawable.ic_more
                },
                selected = option == opt,
                modifier = Modifier.focusRequester(optReqs.getValue(opt)),
                onFocused = { onFocused(opt) },
                onClick = { onClick(opt) },
            )
        }
    }
}

/** Lista de canales con lo que pasan ahora. OK cambia de canal. */
@Composable
private fun ChannelPanel(live: LivePlayback, repo: TvRepo, entryReq: FocusRequester, onPicked: () -> Unit) {
    val list = live.channels
    val currentIndex = list.indexOfFirst { it.id == live.current?.id }.coerceAtLeast(0)
    val state = rememberLazyListState(initialFirstVisibleItemIndex = (currentIndex - 3).coerceAtLeast(0))
    Column(Modifier.fillMaxSize().background(PanelBrush, RoundedCornerShape(topEnd = 14.dp, bottomEnd = 14.dp)).padding(top = 14.dp)) {
        Text(live.group.ifBlank { "Canales" }, style = Type.H2, color = Jx.Text,
            modifier = Modifier.padding(start = 24.dp, bottom = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        LazyColumn(
            state = state,
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            itemsIndexed(list, key = { _, c -> c.id }) { i, c ->
                val playing = c.id == live.current?.id
                PanelRow(i + 1, c, repo, playing,
                    if (i == currentIndex) Modifier.focusRequester(entryReq) else Modifier) {
                    live.play(c, list, live.group)
                    onPicked()
                }
            }
        }
    }
}

@Composable
private fun PanelRow(num: Int, c: Channel, repo: TvRepo, playing: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val version by repo.epgVersion
    val epg by produceState(repo.cachedEpg(c), c.id, version) {
        if (value.isNullOrEmpty()) delay(250)
        value = repo.epg(c)
    }
    val now = epg?.let { repo.nowPlaying(it) }
    FocusSurface(onClick = onClick, modifier = modifier.fillMaxWidth().height(54.dp), focusedScale = 1.02f,
        focusedContainer = Color(0xCC152131)) {
        Row(Modifier.fillMaxSize().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("$num", style = Type.Number, color = if (playing) Jx.Accent else Jx.Muted, modifier = Modifier.width(34.dp))
            RemoteImage(c.logo, c.name, Modifier.size(34.dp).clip(RoundedCornerShape(7.dp)), scale = ContentScale.Fit)
            Column(Modifier.weight(1f)) {
                Text(c.name, style = Type.Label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (playing) Jx.Accent else androidx.tv.material3.LocalContentColor.current)
                if (now != null) Text(now.label, style = Type.Small, color = Jx.TextSoft, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Opción elegible dentro de un panel (pista, formato de imagen). */
@Composable
internal fun ChoiceRow(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    FocusSurface(onClick = onClick, modifier = modifier.fillMaxWidth().height(40.dp), focusedScale = 1.02f,
        focusedContainer = Color(0xCC152131)) {
        Row(Modifier.fillMaxSize().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = Type.Label, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (selected) JxIcon(R.drawable.tv_ic_check, 16.dp, Jx.Ok, "Seleccionado")
        }
    }
}

@Composable
internal fun PanelBox(title: String, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(PanelBrush, RoundedCornerShape(topEnd = 14.dp, bottomEnd = 14.dp))
            // Con muchas opciones (velocidad, apagado) el panel se desplaza: ninguna queda cortada
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(title, style = Type.H2, color = Jx.Text)
        Spacer(Modifier.height(4.dp))
        content()
    }
}

/** Audio o subtítulos: la pista elegida se aplica al instante y el panel sigue abierto. */
@OptIn(UnstableApi::class)
@Composable
internal fun TrackPanel(
    player: androidx.media3.exoplayer.ExoPlayer?, tracksVersion: Int, type: Int, entryReq: FocusRequester,
    what: String = "Este canal",
) {
    val p = player ?: return
    @Suppress("UNUSED_VARIABLE") val v = tracksVersion
    data class Choice(val label: String, val selected: Boolean, val apply: () -> Unit)
    val opts = buildList {
        if (type == C.TRACK_TYPE_TEXT) {
            val off = p.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
            add(Choice("Desactivados", off) {
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            })
        }
        var n = 0
        p.currentTracks.groups.filter { it.type == type }.forEach { g ->
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                n++
                val f = g.getTrackFormat(i)
                add(Choice(trackLabel(f, type, n), g.isTrackSelected(i)) {
                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(type, false)
                        .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i))
                        .build()
                })
            }
        }
    }
    PanelBox(if (type == C.TRACK_TYPE_AUDIO) "Audio" else "Subtítulos") {
        if (opts.isEmpty()) {
            // Siempre hay algo enfocable: así ▲ desde la opción nunca apunta a un panel vacío
            ChoiceRow(if (type == C.TRACK_TYPE_AUDIO) "Audio principal" else "Sin subtítulos", true,
                Modifier.focusRequester(entryReq)) { }
        } else if (type == C.TRACK_TYPE_TEXT && opts.size == 1) {
            Text("$what no trae subtítulos.", style = Type.Body, color = Jx.TextSoft)
        }
        opts.forEachIndexed { i, o ->
            ChoiceRow(o.label, o.selected, if (o.selected || (i == 0 && opts.none { it.selected })) Modifier.focusRequester(entryReq) else Modifier) { o.apply() }
        }
    }
}

/** Formato de imagen: ajustar, ampliar o estirar. */
@Composable
internal fun PicturePanel(mode: Int, onSet: (Int) -> Unit, entryReq: FocusRequester) {
    val modes = listOf(
        AspectRatioFrameLayout.RESIZE_MODE_FIT to "Ajustar (sin recortar)",
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM to "Ampliar (llenar recortando)",
        AspectRatioFrameLayout.RESIZE_MODE_FILL to "Estirar",
    )
    PanelBox("Imagen") {
        modes.forEach { (m, label) ->
            val sel = mode == m
            ChoiceRow(label, sel, if (sel) Modifier.focusRequester(entryReq) else Modifier) { onSet(m) }
        }
    }
}

internal fun trackLabel(f: Format, type: Int, n: Int): String {
    val lang = f.language?.takeIf { it.isNotBlank() && it != "und" }?.let {
        Locale(it).getDisplayLanguage(Locale("es")).replaceFirstChar { c -> c.uppercase() }
    }
    val name = f.label?.takeIf { it.isNotBlank() } ?: lang ?: "Pista $n"
    if (type != C.TRACK_TYPE_AUDIO) return name
    val ch = when (f.channelCount) { 1 -> "Mono"; 2 -> "Estéreo"; 6 -> "5.1"; 8 -> "7.1"; else -> "" }
    return listOf(name, ch).filter { it.isNotEmpty() }.joinToString(" · ")
}

private fun resizeLabel(mode: Int) = when (mode) {
    AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> "Imagen: ampliar"
    AspectRatioFrameLayout.RESIZE_MODE_FILL -> "Imagen: estirar"
    else -> "Imagen"
}

/** Información del canal: lo que dan ahora y después, y la información técnica. */
@Composable
private fun LiveInfoPanel(live: LivePlayback, repo: TvRepo, ch: Channel) {
    @Suppress("UNUSED_VARIABLE") val v = live.tracksVersion
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val version by repo.epgVersion
    val epg by produceState(repo.cachedEpg(ch), ch.id, version) { value = repo.epg(ch) }
    val list = epg.orEmpty()
    val now = repo.nowPlaying(list)
    val next = repo.nextAfter(list, now)
    // Refresco cada 2 s (búfer, resolución)
    val tick by produceState(0) { while (true) { delay(2000); value++ } }
    @Suppress("UNUSED_VARIABLE") val t = tick
    InfoBox(
        title = now?.label ?: ch.name,
        meta = buildString {
            append(ch.name)
            if (live.group.isNotBlank()) append(" · ").append(live.group)
        },
        eyebrow = now?.let { "AHORA · ${hhmm(it.start)} – ${hhmm(it.end)}" },
        progress = now?.let { ((System.currentTimeMillis() - it.start).toFloat() / (it.end - it.start).coerceAtLeast(1)).coerceIn(0f, 1f) },
        body = now?.description?.takeIf { it.isNotBlank() } ?: if (now == null) "Este canal no tiene guía." else "",
        after = next?.let { "DESPUÉS · ${hhmm(it.start)}  ${it.label}" },
        tech = techInfo(ctx, live.player, repo.api.liveUrl(ch.id)),
    )
}


/**
 * Información a pantalla completa (izquierda, de arriba a abajo, translúcida):
 * a la izquierda el programa o título con su sinopsis completa y a la derecha la
 * información técnica. Así nada queda cortado como en el panel pequeño.
 */
@Composable
internal fun InfoBox(
    title: String, meta: String, eyebrow: String?, progress: Float?, body: String, after: String?,
    tech: List<Pair<String, String>>,
) {
    Row(
        Modifier.fillMaxSize()
            .background(Brush.horizontalGradient(listOf(Color(0xF0070A0F), Color(0xD9070A0F), Color(0x99070A0F))),
                RoundedCornerShape(bottomEnd = 16.dp))
            .padding(start = 48.dp, top = 30.dp, end = 28.dp, bottom = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(32.dp),
    ) {
        Column(Modifier.weight(1.2f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = Type.H1, color = Jx.Text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (meta.isNotBlank()) Text(meta, style = Type.Small, color = Jx.Muted)
            if (eyebrow != null) Text(eyebrow, style = Type.Eyebrow, color = Jx.Accent)
            if (progress != null) {
                Box(Modifier.width(220.dp).height(3.dp).background(Color(0x33FFFFFF), RoundedCornerShape(2.dp))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(progress).background(Jx.Accent, RoundedCornerShape(2.dp)))
                }
            }
            if (body.isNotBlank()) Text(body, style = Type.Body, color = Jx.TextSoft)
            if (after != null) Text(after, style = Type.Small, color = Jx.Muted, modifier = Modifier.padding(top = 4.dp))
        }
        Column(Modifier.weight(1f).padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("INFORMACIÓN TÉCNICA", style = Type.Eyebrow, color = Jx.Muted)
            Spacer(Modifier.height(2.dp))
            tech.forEach { (k, v) ->
                Row(Modifier.fillMaxWidth()) {
                    Text(k, style = Type.Label, color = Jx.Muted, modifier = Modifier.width(130.dp))
                    Text(v.ifBlank { "—" }, style = Type.Label, color = Jx.Text)
                }
            }
        }
    }
}


/** Elegir a mano qué guía usa este canal (cuando la automática no acierta o no hay). */
@Composable
private fun GuidePickPanel(repo: TvRepo, ch: com.jox3.iptvexo.tv.data.Channel, req: FocusRequester) {
    val version by repo.epgVersion
    val choices by produceState<List<TvRepo.GuideChoice>?>(null, ch.id, version) { value = repo.guideChoices(ch) }
    PanelBox("Elegir guía") {
        val list = choices
        if (list == null) { Text("Buscando guías parecidas…", style = Type.Small, color = Jx.Muted); return@PanelBox }
        Text("Si la guía no corresponde al canal, elige la correcta. Queda guardado.", style = Type.Small, color = Jx.Muted)
        list.forEachIndexed { i, c ->
            GuideChoiceRow(c, if (i == 0) Modifier.focusRequester(req) else Modifier) { repo.chooseGuide(ch, c.key) }
        }
    }
}


/** Una guía para elegir, al estilo EXO: barra de avance arriba, el programa de ahora y luego el que sigue. */
@Composable
private fun GuideChoiceRow(c: TvRepo.GuideChoice, modifier: Modifier, onClick: () -> Unit) {
    FocusSurface(onClick = onClick, modifier = modifier.fillMaxWidth(), focusedScale = 1.02f,
        container = if (c.selected) Color(0x3300E5FF) else Color.Transparent, focusedContainer = Color(0xCC152131)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(c.name, style = Type.Label, color = if (c.selected) Jx.Accent else Jx.Text, modifier = Modifier.weight(1f))
                if (c.selected) JxIcon(R.drawable.tv_ic_check, 16.dp, Jx.Ok, "Seleccionado")
            }
            if (c.match.isNotBlank()) Text("⚽ Dando ahora: ${c.match}", style = Type.Small, color = Jx.Gold)
            if (c.progress >= 0f) {
                Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x33FFFFFF))) {
                    Box(Modifier.fillMaxWidth(c.progress).fillMaxHeight().background(Neon))
                }
            }
            if (c.now.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(c.now, style = Type.Body, color = Jx.Text, modifier = Modifier.weight(1f))
                if (c.nowTime.isNotBlank()) Text(c.nowTime, style = Type.Small, color = Jx.Muted, modifier = Modifier.padding(start = 8.dp))
            }
            if (c.next.isNotBlank()) Text("Luego · ${c.next}", style = Type.Small, color = Jx.Muted)
        }
    }
}

/** Guía del canal: lo que dan ahora y lo que sigue (como en el celular). */
@Composable
private fun ProgramsPanel(repo: TvRepo, ch: com.jox3.iptvexo.tv.data.Channel, req: FocusRequester) {
    val version by repo.epgVersion
    val epg by produceState(repo.cachedEpg(ch), ch.id, version) { value = repo.epg(ch) }
    val nowMs = System.currentTimeMillis()
    PanelBox("Guía · ${ch.name}") {
        val list = epg?.filter { it.end > nowMs }
        Text(if (ch.archiveDays > 0) "⏪ Este canal guarda ${ch.archiveDays} día(s): elige un programa para verlo desde el inicio."
            else "Este canal no guarda programas pasados en tu servidor (no se puede ver desde el inicio).",
            style = Type.Small, color = if (ch.archiveDays > 0) Jx.Accent else Jx.Faint)
        when {
            list == null -> Text("Cargando guía…", style = Type.Small, color = Jx.Muted)
            list.isEmpty() -> {
                Text("Este canal no tiene guía. Prueba con «Elegir guía».", style = Type.Small, color = Jx.Muted)
                // Algo enfocable para que el panel reciba el foco
                ChoiceRow("Entendido", false, Modifier.focusRequester(req)) {}
            }
            // Con archivo: también los programas que ya pasaron hoy (para verlos desde el inicio)
            else -> (if (ch.archiveDays > 0) (epg.orEmpty().filter { it.end <= nowMs && it.start > nowMs - 12 * 3_600_000L }.takeLast(8) + list) else list)
                .take(38).forEachIndexed { i, p ->
                var focused by remember { mutableStateOf(false) }
                val isNow = nowMs in p.start until p.end
                val canCu = repo.canCatchup(ch, p)
                val ctx = androidx.compose.ui.platform.LocalContext.current
                val future = p.start > nowMs
                @Suppress("UNUSED_VARIABLE") val rv = com.jox3.iptvexo.tv.data.Reminders.version.intValue
                val rem = future && com.jox3.iptvexo.tv.data.Reminders.has(ctx, repo.api.account, ch, p)
                FocusSurface(onClick = {
                    if (canCu) com.jox3.iptvexo.tv.PlayerLauncher.current?.playCatchup(ch, p)
                    else if (future) com.jox3.iptvexo.tv.data.Reminders.toggleWithToast(ctx, repo.api.account, ch, p)
                },
                    // Mantener OK: grabar este programa (el de ahora o uno que viene)
                    onLongClick = if (p.end > nowMs) ({
                        android.widget.Toast.makeText(ctx, com.jox3.iptvexo.tv.data.Recorder.schedule(ctx, repo.api.account, ch, p.cleanTitle, p.start, p.end),
                            android.widget.Toast.LENGTH_LONG).show()
                    }) else null,
                    modifier = Modifier.fillMaxWidth().then(if (i == 0) Modifier.focusRequester(req) else Modifier)
                    .onFocusChanged { focused = it.isFocused },
                    focusedScale = 1.02f, focusedContainer = Color(0xCC152131)) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text((if (isNow) "AHORA · " else "") + "${hhmm(p.start)} – ${hhmm(p.end)}",
                            style = Type.Small, color = if (isNow) Jx.Accent else Jx.Muted)
                        Text(p.label, style = Type.Label, color = Jx.Text, maxLines = if (focused || isNow) 2 else 1, overflow = TextOverflow.Ellipsis)
                        if (isNow) Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x33FFFFFF))) {
                            Box(Modifier.fillMaxHeight().fillMaxWidth(((nowMs - p.start).toFloat() / (p.end - p.start).coerceAtLeast(1)).coerceIn(0f, 1f)).background(Neon))
                        }
                        if (focused && p.meta.isNotBlank()) Text(p.meta, style = Type.Small, color = Jx.Accent, maxLines = 1)
                        if (focused && p.description.isNotBlank()) Text(p.description, style = Type.Small, color = Jx.TextSoft,
                            maxLines = 4, overflow = TextOverflow.Ellipsis)
                        if (focused && canCu) Text("OK: ⏪ ver desde el inicio", style = Type.Small, color = Jx.Accent)
                        if (rem) Text("⏰ Te aviso cuando empiece", style = Type.Small, color = Jx.Gold)
                        if (focused && future) Text(if (rem) "OK: quitar el aviso" else "OK: ⏰ avisarme cuando empiece", style = Type.Small, color = Jx.Accent)
                        if (focused && p.end > nowMs) Text("Mantén OK: ⏺ grabar", style = Type.Small, color = Jx.Faint)
                    }
                }
            }
        }
    }
}


/** Grabar este canal: el programa de ahora, o un tiempo fijo. Si ya graba, detener. */
@Composable
private fun RecordPanel(repo: TvRepo, ch: com.jox3.iptvexo.tv.data.Channel, req: FocusRequester) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    @Suppress("UNUSED_VARIABLE") val v = com.jox3.iptvexo.tv.data.Recorder.version.intValue
    val version by repo.epgVersion
    val epg by produceState(repo.cachedEpg(ch), ch.id, version) { value = repo.epg(ch) }
    val now = epg?.let { repo.nowPlaying(it) }
    val rec = com.jox3.iptvexo.tv.data.Recorder.recordingNow(ctx, repo.api.account.key, ch.id)
    fun go(title: String, end: Long) {
        android.widget.Toast.makeText(ctx, com.jox3.iptvexo.tv.data.Recorder.schedule(ctx, repo.api.account, ch, title,
            System.currentTimeMillis(), end), android.widget.Toast.LENGTH_LONG).show()
    }
    PanelBox("⏺ Grabar") {
        if (rec != null) {
            Text("Grabando «${rec.title}»", style = Type.Label, color = Jx.Live)
            Text("Termina a las ${hhmm(rec.end)}", style = Type.Small, color = Jx.Muted)
            ChoiceRow("■ Detener grabación", false, Modifier.focusRequester(req)) { com.jox3.iptvexo.tv.data.Recorder.stop(ctx, rec.id) }
        } else {
            Text("Se guarda en .ts con la misma calidad. Puedes seguir viendo este canal mientras graba.", style = Type.Small, color = Jx.Muted)
            if (now != null && nowMsIn(now)) ChoiceRow("Este programa (hasta las ${hhmm(now.end)})", false, Modifier.focusRequester(req)) { go(now.cleanTitle, now.end) }
            listOf(30, 60, 120).forEachIndexed { i, m ->
                ChoiceRow(if (m < 60) "$m minutos" else "${m / 60} hora${if (m > 60) "s" else ""}", false,
                    if (i == 0 && (now == null || !nowMsIn(now))) Modifier.focusRequester(req) else Modifier) {
                    go(now?.cleanTitle?.takeIf { nowMsIn(now) } ?: ch.name, System.currentTimeMillis() + m * 60_000L)
                }
            }
        }
        Text("Tus grabaciones: Ajustes → Grabaciones", style = Type.Small, color = Jx.Faint)
    }
}

private fun nowMsIn(p: com.jox3.iptvexo.tv.data.EpgItem) = System.currentTimeMillis() in p.start until p.end


/** "¿Qué estoy viendo?": la IA mira la imagen y la guía y lo explica. */
@Composable
private fun WhatPanel(live: LivePlayback, repo: TvRepo, ch: Channel, focus: FocusRequester) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var ask by remember(ch.id) { mutableStateOf(0) }
    val res by produceState<Result<FrameWatch.What>?>(null, ch.id, ask) {
        value = null
        val now = repo.cachedEpg(ch)?.let { repo.nowPlaying(it) }
        value = FrameWatch.identify(ctx, ch.name, now?.label.orEmpty(), now?.description.orEmpty(), now?.episode.orEmpty())
    }
    Column(Modifier.fillMaxSize().background(Color(0xE6101722), RoundedCornerShape(14.dp)).padding(start = 22.dp, end = 22.dp, top = 22.dp, bottom = 18.dp)
        .verticalScroll(androidx.compose.foundation.rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val r = res
        when {
            r == null -> Text("✨ Mirando y escuchando…", style = Type.Label, color = Jx.Accent)
            r.isFailure -> Text(r.exceptionOrNull()?.message ?: "No se pudo.", style = Type.Small, color = Jx.Muted)
            else -> r.getOrNull()?.let { w ->
                Text("✨ " + w.title.ifBlank { "Esto es lo que veo" }, style = Type.Label, color = Jx.Accent)
                // Serie: el capítulo exacto (si se pudo saber)
                if (w.episodeLine.isNotBlank()) Text("📺 " + w.episodeLine, style = Type.Label, color = Jx.Text)
                if (w.why.isNotBlank()) Text("✔ " + w.why, style = Type.Small, color = Jx.Muted)
                if (w.alternatives.isNotEmpty()) Text("No estoy seguro del capítulo. Podría ser: " + w.alternatives.joinToString(" · "),
                    style = Type.Small, color = Jx.TextSoft)
                Text(w.text, style = Type.Body, color = Jx.Text)
                w.facts.forEach { f -> Text("• $f", style = Type.Body, color = Jx.TextSoft) }
            }
        }
        FocusSurface(onClick = { ask++ }, modifier = Modifier.focusRequester(focus).padding(top = 6.dp).width(260.dp).height(44.dp), container = Jx.Surface) {
            Text("Preguntar de nuevo", style = Type.Label, modifier = Modifier.align(Alignment.Center))
        }
        Text("Atrás: cerrar", style = Type.Small, color = Jx.Faint)
    }
}


// ───────────────────────── JOX3 En Vivo: "Cabina" ─────────────────────────

private val Neon = Color(0xFF00E5FF)

/** Vidrio oscuro con borde de neón (las piezas del tablero). */
private fun Modifier.hud(radius: androidx.compose.ui.unit.Dp = 12.dp) = this
    .clip(RoundedCornerShape(radius))
    .background(Color(0xB8081018))
    .border(1.dp, Neon.copy(alpha = 0.38f), RoundedCornerShape(radius))

/**
 * Tablero sobre el canal: número grande + logo + programa (arriba a la izquierda), hora y
 * señal (arriba a la derecha) y, abajo, el canal anterior y el siguiente con el avance del
 * programa. El "EN VIVO" late. Un marco fino de neón enmarca la pantalla.
 */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.CabinaHud(
    live: LivePlayback, repo: TvRepo, ch: Channel, index: Int, showZap: Boolean, score: MatchUi? = null,
    withGuide: Boolean = false,
) {
    val pulse by androidx.compose.animation.core.rememberInfiniteTransition(label = "vivo").animateFloat(
        initialValue = 1f, targetValue = 0.25f, label = "punto",
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            androidx.compose.animation.core.tween(900), androidx.compose.animation.core.RepeatMode.Reverse))
    val version by repo.epgVersion
    // Se vuelve a leer al cambiar la guía (Elegir guía): antes se quedaba con la vieja
    val epg by produceState(repo.cachedEpg(ch), ch.id, version) { value = repo.epg(ch) }
    val now = epg?.let { repo.nowPlaying(it) }
    val next = epg?.let { l -> now?.let { repo.nextAfter(l, it) } }

    // Marco de neón
    Box(Modifier.matchParentSize().padding(8.dp).border(1.dp, Neon.copy(alpha = 0.22f), RoundedCornerShape(10.dp)))

    // Arriba: UNA franja de lado a lado. Izquierda: número, logo, canal, EN VIVO y categoría.
    // Derecha (pegado al borde): calidad/respaldo y hora. Con OK trae debajo lo que dan; si pasa
    // un partido, su marcador.
    Column(Modifier.align(Alignment.TopStart).padding(start = 28.dp, end = 28.dp, top = 22.dp).fillMaxWidth().hud(14.dp)
        .padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = if (withGuide || score != null) 10.dp else 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (index >= 0) "%02d".format(index + 1) else "--", style = Type.H1, color = Neon)
            RemoteImage(ch.logo, ch.name, Modifier.size(width = 50.dp, height = 34.dp).clip(RoundedCornerShape(8.dp))
                .background(Color(0x22FFFFFF)).padding(3.dp), scale = ContentScale.Fit)
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(ch.name, style = Type.H2, color = Jx.Text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(9.dp).graphicsLayer { alpha = pulse }.background(Jx.Live, androidx.compose.foundation.shape.CircleShape))
                    Text(" EN VIVO", style = Type.Eyebrow, color = Jx.Live)
                }
                if (live.group.isNotBlank()) Text(live.group, style = Type.Small, color = Jx.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val sig = buildString {
                if (live.quality.isNotEmpty()) append(live.quality)
                if (live.backup != null) { if (isNotEmpty()) append(" · "); append("⇄ respaldo") }
            }
            if (sig.isNotEmpty()) Text(sig, style = Type.Small, color = Neon,
                modifier = Modifier.background(Color(0x2200E5FF), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp))
            Clock()
        }
        if (withGuide) Box(Modifier.padding(start = 50.dp, top = 8.dp)) { EpgLines(ch, repo) }
        if (score != null) Box(Modifier.padding(start = 50.dp, top = 6.dp)) { ScoreRow(score) }
    }

    // Abajo: anterior · avance del programa · siguiente
    if (showZap) {
        val list = live.channels
        val prev = if (index > 0) list.getOrNull(index - 1) else list.lastOrNull()
        val nxt = if (index >= 0) list.getOrNull(index + 1) ?: list.firstOrNull() else null
        Row(Modifier.align(Alignment.BottomCenter).padding(start = 28.dp, end = 28.dp, bottom = 22.dp).fillMaxWidth()
            .hud(14.dp).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(prev?.let { "▼ %02d  %s".format(list.indexOf(it) + 1, it.name) } ?: "", style = Type.Small, color = Jx.Muted,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Column(Modifier.weight(2f), horizontalAlignment = Alignment.CenterHorizontally) {
                val p = now?.let { ((System.currentTimeMillis() - it.start).toFloat() / (it.end - it.start).coerceAtLeast(1)).coerceIn(0f, 1f) } ?: 0f
                Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)).background(Color(0xFF1B2A38))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(p).background(Neon))
                }
                Spacer(Modifier.height(5.dp))
                Text(when {
                    now == null -> "OK: opciones · ▶ guía"
                    next != null -> "Termina ${hhmm(now.end)} · luego: ${next.label}"
                    else -> "Termina ${hhmm(now.end)}"
                }, style = Type.Small, color = Jx.TextSoft, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(nxt?.let { "%s  %02d ▲".format(it.name, list.indexOf(it) + 1) } ?: "", style = Type.Small, color = Jx.Muted,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.End)
        }
    }
}

/** Marcador del partido que pasa este canal (si hay uno) y el aviso de gol ("" si no hay). */
private class MatchUi(val match: com.jox3.iptvexo.tv.data.Matches.Match?, val goal: String, val scorer: String)

@Composable
private fun rememberMatch(repo: TvRepo, ch: Channel): MatchUi {
    var match by remember(ch.id) { mutableStateOf<com.jox3.iptvexo.tv.data.Matches.Match?>(null) }
    var goal by remember(ch.id) { mutableStateOf("") }
    var scorer by remember(ch.id) { mutableStateOf("") }
    LaunchedEffect(ch.id) {
        var m = runCatching { com.jox3.iptvexo.tv.data.Matches.forChannel(repo, ch) }.getOrNull() ?: return@LaunchedEffect
        match = m
        while (!m.over) {
            // En juego: cada 8 s (el gol aparece apenas ESPN lo registra). Antes de empezar o en el
            // entretiempo no hace falta tan seguido.
            delay(if (m.live) 8_000 else 30_000)
            val f = runCatching { com.jox3.iptvexo.tv.data.Matches.refresh(m) }.getOrNull() ?: continue
            if (f.home.score != m.home.score || f.away.score != m.away.score) {
                goal = "¡GOL!"; scorer = f.lastGoal
            }
            m = f; match = f
        }
    }
    LaunchedEffect(goal) { if (goal.isNotBlank()) { delay(8_000); goal = ""; scorer = "" } }
    return MatchUi(match, goal, scorer)
}

/** Fila del marcador dentro del tablero (se ilumina en neón con un gol). */
@Composable
private fun ScoreRow(ui: MatchUi) {
    val m = ui.match ?: return
    val hot = ui.goal.isNotBlank()
    Column(Modifier.padding(top = 8.dp)
        .clip(RoundedCornerShape(10.dp))
        .background(if (hot) Neon else Color(0x2200E5FF))
        .padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val txt = if (hot) Color(0xFF04121A) else Jx.Text
            if (hot) Text("⚽ ¡GOL!", style = Type.Label, color = txt)
            RemoteImage(m.home.logo, m.home.short, Modifier.size(22.dp), scale = ContentScale.Fit, showInitials = false)
            Text(m.home.abbr.ifBlank { m.home.short }, style = Type.Label, color = txt)
            Text(m.scoreText, style = Type.H2, color = txt)
            Text(m.away.abbr.ifBlank { m.away.short }, style = Type.Label, color = txt)
            RemoteImage(m.away.logo, m.away.short, Modifier.size(22.dp), scale = ContentScale.Fit, showInitials = false)
            Text(m.whenText(), style = Type.Label, color = if (hot) txt else if (m.live) Color(0xFFFF2D55) else Jx.Muted)
        }
        if (hot && ui.scorer.isNotBlank()) Text(ui.scorer, style = Type.Small, color = Color(0xFF04121A), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Con el tablero oculto, un gol se avisa en el mismo rincón del tablero (no en el centro). */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.GoalCard(ui: MatchUi) {
    if (ui.match == null || ui.goal.isBlank()) return
    Box(Modifier.align(Alignment.TopStart).padding(start = 28.dp, top = 22.dp).widthIn(max = 460.dp).hud(14.dp).padding(8.dp)) {
        ScoreRow(ui)
    }
}
