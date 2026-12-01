package com.jox3.tvdesktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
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
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jox3.tvdesktop.data.Channel
import com.jox3.tvdesktop.data.EpgItem
import com.jox3.tvdesktop.data.TvRepo
import com.jox3.tvdesktop.player.Aspect
import com.jox3.tvdesktop.player.PlayState
import kotlinx.coroutines.delay
import java.awt.Point
import java.awt.Toolkit
import java.awt.image.BufferedImage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val clockFmt = SimpleDateFormat("h:mm a", Locale.forLanguageTag("es"))
// La zona se toma en cada llamada: puede cambiar con Ajustes → Hora
fun hhmm(ms: Long): String = if (ms > 0) synchronized(clockFmt) { clockFmt.timeZone = java.util.TimeZone.getDefault(); clockFmt.format(Date(ms)) } else ""

/** Cursor invisible (en pantalla completa, cuando los controles se ocultan). */
private val hiddenCursor: PointerIcon by lazy {
    PointerIcon(Toolkit.getDefaultToolkit().createCustomCursor(BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB), Point(0, 0), "oculto"))
}

/**
 * El reproductor en vivo con sus controles. Se usa en los tres modos:
 * vista previa (controles mínimos), ventana completa y mini reproductor.
 *
 * Clic = mostrar u ocultar la información y los controles (se ocultan solos a los 6 s) ·
 * doble clic = pantalla completa · rueda = volumen.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun PlayerView(
    live: LiveController, modifier: Modifier = Modifier,
    onToggleFull: () -> Unit, onToggleMini: () -> Unit, onExitVod: () -> Unit = {},
) {
    val player = live.player
    var lastMove by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var lastPos by remember { mutableStateOf<androidx.compose.ui.geometry.Offset?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(250); now = System.currentTimeMillis() } }

    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val pip = live.mode == ViewMode.PIP
    val embedded = live.mode == ViewMode.EMBEDDED || pip
    val paused = player.state == PlayState.Paused
    val ended = player.state == PlayState.Ended
    // La información y los controles: con clic, al cambiar de canal o en pausa; se van a los 6 s
    val overlay = live.panel != Panel.NONE || paused || ended || now - live.overlayAt < 6000
    // En la vista previa, los botones pequeños aparecen al pasar el mouse
    val hovering = now - lastMove < 2500
    // El aviso de Ver juntos aparece y se esconde junto con los controles (como en la TV)
    LaunchedEffect(overlay, live.vod) { com.jox3.tvdesktop.player.WatchTogether.controlsVisible = overlay && live.vod != null }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { com.jox3.tvdesktop.player.WatchTogether.controlsVisible = false } }

    Box(
        modifier
            .background(Color.Black)
            .onPointerEvent(PointerEventType.Move) { ev ->
                // Solo cuenta un movimiento real: al ocultar el cursor, Windows envía movimientos falsos
                val pos = ev.changes.firstOrNull()?.position ?: return@onPointerEvent
                val prev = lastPos
                lastPos = pos
                if (prev == null || (pos - prev).getDistance() > 3f) lastMove = System.currentTimeMillis()
            }
            .onPointerEvent(PointerEventType.Scroll) { ev ->
                val dy = ev.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                if (dy != 0f) live.changeVolume(if (dy < 0) 5 else -5)
            }
            .pointerInput(live.mode) {
                detectTapGestures(
                    onDoubleTap = { onToggleFull() },
                    onTap = {
                        focus.clearFocus() // deja de escribir en el buscador: vuelven los atajos
                        // Se calcula AHORA (no con el valor de cuando se armó la pantalla):
                        // clic con los controles visibles = ocultar; ocultos = mostrar.
                        val visibleNow = live.player.state == PlayState.Paused ||
                            System.currentTimeMillis() - live.overlayAt < 6000
                        when {
                            live.panel != Panel.NONE -> live.panel = Panel.NONE
                            live.mode != ViewMode.EMBEDDED && visibleNow -> live.overlayAt = 0
                            else -> live.poke()
                        }
                    },
                )
            }
            .then(if (!embedded && !overlay && !hovering) Modifier.pointerHoverIcon(hiddenCursor) else Modifier)
    ) {
        VideoSurface(player, Modifier.fillMaxSize())
        StatusLayer(live, onExitVod)

        // Número tecleado / aviso corto
        Column(Modifier.align(Alignment.TopEnd).padding(if (embedded) 10.dp else 28.dp), horizontalAlignment = Alignment.End) {
            if (live.typedNumber.isNotEmpty()) {
                Text(live.typedNumber, color = Jx.Accent, fontSize = if (embedded) 28.sp else 56.sp,
                    fontWeight = FontWeight.Bold, fontFamily = Exo2,
                    modifier = Modifier.background(Color(0xAA000000), RoundedCornerShape(10.dp)).padding(horizontal = 14.dp, vertical = 4.dp))
            }
            val t = live.toast
            if (t != null && now - t.second < 1800) {
                Spacer(Modifier.height(8.dp))
                Text(t.first, color = Jx.Text, fontSize = if (embedded) 13.sp else 17.sp, fontFamily = Exo2,
                    modifier = Modifier.background(Color(0xCC070A0F), RoundedCornerShape(10.dp)).padding(horizontal = 14.dp, vertical = 8.dp))
            }
        }

        if (pip) {
            // Ventanita de la esquina: título, ampliar, pausa y cerrar al pasar el mouse
            AnimatedVisibility(hovering || paused, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xAA000000), Color.Transparent, Color(0xAA000000))))) {
                    Text(live.vod?.title ?: live.current?.name.orEmpty(), color = Jx.Text, fontFamily = Exo2, fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.align(Alignment.TopStart).padding(start = 12.dp, top = 10.dp, end = 44.dp))
                    Box(Modifier.align(Alignment.TopEnd).padding(6.dp)) {
                        RoundButton(Ico.CLOSE, "Cerrar", small = true) { onExitVod() }
                    }
                    Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (live.vod != null) RoundButton(Ico.PREV, "Atrás 10 s", small = true) { live.seekBy(-10_000) }
                        RoundButton(if (paused) Ico.PLAY else Ico.PAUSE, "Pausa (espacio)", accent = true) { player.togglePause() }
                        if (live.vod != null) RoundButton(Ico.NEXT, "Adelante 10 s", small = true) { live.seekBy(10_000) }
                    }
                    Box(Modifier.align(Alignment.BottomEnd).padding(6.dp)) {
                        RoundButton(Ico.FULLSCREEN, "Ampliar (doble clic)", small = true) { onToggleFull() }
                    }
                    if (live.vod != null && player.lengthMs > 0) {
                        ProgressLine((player.timeMs.toFloat() / player.lengthMs).coerceIn(0f, 1f),
                            Modifier.align(Alignment.BottomStart).fillMaxWidth(0.8f).padding(start = 12.dp, bottom = 18.dp), height = 3.dp)
                    }
                }
            }
            return@Box
        }

        if (embedded) {
            // Vista previa: botones discretos al pasar el mouse
            AnimatedVisibility(live.hasMedia && (hovering || paused), enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomStart)) {
                Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    RoundButton(if (paused) Ico.PLAY else Ico.PAUSE, "Pausa (espacio)", small = true) { player.togglePause() }
                    RoundButton(Ico.FULLSCREEN, "Pantalla completa (F)", small = true) { onToggleFull() }
                    RoundButton(Ico.MINI, "Mini reproductor (T)", small = true) { onToggleMini() }
                    Text("Doble clic: pantalla completa", color = Jx.TextSoft, fontSize = 11.sp, fontFamily = Exo2,
                        modifier = Modifier.background(Color(0x99000000), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp))
                }
            }
            return@Box
        }

        // ── Ventana completa / mini: información y controles ──
        AnimatedVisibility(overlay, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize()) {
                if (live.mode == ViewMode.FULL) TopInfo(live, now, onExitVod, Modifier.align(Alignment.TopStart))
                BottomBar(live, now, onToggleFull, onToggleMini, Modifier.align(Alignment.BottomCenter))
            }
        }
        if (live.vod != null && !pip) SkipLayer(live, overlay, Modifier.align(Alignment.BottomEnd))
        if (live.panel != Panel.NONE && live.panel != Panel.MINIGUIDE && live.mode == ViewMode.FULL) {
            Box(Modifier.align(Alignment.CenterEnd).padding(end = 24.dp, top = 24.dp, bottom = 150.dp).fillMaxHeight()) {
                SidePanel(live)
            }
        }
        // Mini grilla (como TiviMate): abajo, con el video arriba. Clic en lo de ahora = cambiar de canal;
        // en lo que viene = aviso ⏰; en lo que ya pasó = verlo desde el inicio (si el canal lo guarda)
        if (live.panel == Panel.MINIGUIDE && live.mode == ViewMode.FULL && live.vod == null) {
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.46f)
                .background(Color(0xF0070A0F)).pointerInput(Unit) { detectTapGestures { } }) {
                LiveGuideGrid(live, live.list.ifEmpty { listOfNotNull(live.current) }, live.listName, mini = true,
                    onClose = { live.panel = Panel.NONE }, onList = { live.panel = Panel.PROGRAMS }) { ch ->
                    if (ch.id != live.current?.id) live.play(ch, live.list, live.listName)
                }
            }
        }
    }
}

/** Mensajes de estado: cargando, reconectando, error. */
@Composable
private fun BoxScope.StatusLayer(live: LiveController, onExitVod: () -> Unit) {
    val player = live.player
    val small = live.mode != ViewMode.FULL
    // Respaldo automático: buscando o cambiando de señal
    val ls = live.liveStatus
    if (ls != null && live.vod == null && player.state != PlayState.Playing) {
        Column(Modifier.align(Alignment.Center).padding(20.dp).widthIn(max = 520.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = Jx.Accent, modifier = Modifier.size(if (small) 28.dp else 44.dp), strokeWidth = 3.dp)
            Spacer(Modifier.height(10.dp))
            Text(ls, color = Jx.Text, fontFamily = Exo2, fontSize = if (small) 13.sp else 16.sp,
                modifier = Modifier.background(Color(0x99000000), RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 4.dp))
        }
        return
    }
    when (val s = player.state) {
        PlayState.Ended -> live.vod?.let { v -> EndedCard(live, v, onExitVod, Modifier.align(Alignment.Center)) }
        PlayState.Idle -> if (live.current == null) Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            JxIcon(Ico.LIVE, 30.dp, Jx.Muted)
            Spacer(Modifier.height(8.dp))
            Text("Haz clic en un canal para verlo aquí", color = Jx.TextSoft, fontFamily = Exo2, fontSize = 14.sp)
            Text("Doble clic: pantalla completa", color = Jx.Faint, fontFamily = Exo2, fontSize = 12.sp)
        }
        PlayState.Opening, is PlayState.Buffering, is PlayState.Reconnecting -> Column(
            Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CircularProgressIndicator(color = Jx.Accent, modifier = Modifier.size(if (small) 28.dp else 44.dp), strokeWidth = 3.dp)
            Spacer(Modifier.height(10.dp))
            val text = when (s) {
                is PlayState.Buffering -> "Cargando… ${s.percent} %"
                is PlayState.Reconnecting -> "Reconectando… (${s.attempt} de ${s.max})"
                else -> "Conectando…"
            }
            Text(text, color = Jx.Text, fontFamily = Exo2, fontSize = if (small) 13.sp else 16.sp,
                modifier = Modifier.background(Color(0x99000000), RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 4.dp))
        }
        is PlayState.Failed -> Column(
            Modifier.align(Alignment.Center).padding(20.dp).widthIn(max = 460.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val trailer = live.vod?.item?.kind == "trailer"
            Text(if (trailer) "YouTube no dejó reproducir el tráiler aquí." else s.message,
                color = Jx.Text, fontFamily = Exo2, fontSize = if (small) 13.sp else 16.sp)
            Spacer(Modifier.height(12.dp))
            if (trailer) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PillButton("Abrir en el navegador") {
                    com.jox3.tvdesktop.data.Tmdb.openTrailer(live.vod?.item?.id.orEmpty().removePrefix("yt:"))
                    onExitVod()
                }
                GhostButton("Volver") { onExitVod() }
            } else PillButton("Reintentar") { if (live.vod == null && live.current != null) live.reloadLive() else player.togglePause() }
        }
        else -> {}
    }
}

@Composable
private fun TopInfo(live: LiveController, now: Long, onExitVod: () -> Unit, modifier: Modifier) {
    val ch = live.current
    val vod = live.vod
    if (ch == null && vod == null) return
    Row(
        modifier.fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent)))
            .padding(horizontal = 28.dp, vertical = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (vod != null) {
            RoundButton(Ico.PREV, "Volver (Esc)") { onExitVod() }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(vod.title, color = Jx.Text, fontFamily = Exo2, fontWeight = FontWeight.SemiBold, fontSize = 22.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (vod.subtitle.isNotBlank()) Text(vod.subtitle, color = Jx.TextSoft, fontFamily = Exo2, fontSize = 14.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        } else if (ch != null) {
            RemoteImage(ch.logo, ch.name, Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)))
            Spacer(Modifier.width(14.dp))
            Text("${ch.num}", color = Jx.Accent, fontFamily = Exo2, fontWeight = FontWeight.Bold, fontSize = 22.sp)
            Spacer(Modifier.width(14.dp))
            Text(ch.name, color = Jx.Text, fontFamily = Exo2, fontWeight = FontWeight.SemiBold, fontSize = 22.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
        // Se está viendo una señal de respaldo
        live.backup?.let { b ->
            if (live.vod == null) {
                val other = b.account.key != live.repo.api.account.key
                Pill("⇄ Respaldo" + if (other) " · " + com.jox3.tvdesktop.data.ServerHub.letter(live.accounts, b.account) else "", Jx.Gold)
                Spacer(Modifier.width(10.dp))
            }
        }
        // Calidad del video que se está viendo ("1080p · Full HD")
        val w = live.player.videoWidth; val h = live.player.videoHeight
        if (w > 0 && h > 0) {
            Pill("${h}p · ${com.jox3.tvdesktop.player.VideoPlayer.qualityLabel(w, h)}", Jx.Accent)
            Spacer(Modifier.width(18.dp))
        }
        live.sleepAt?.let { at ->
            val min = ((at - now) / 60_000).coerceAtLeast(0) + 1
            Row(verticalAlignment = Alignment.CenterVertically) {
                JxIcon(Ico.SLEEP, 16.dp, Jx.Gold); Spacer(Modifier.width(6.dp))
                Text("$min min", color = Jx.Gold, fontFamily = Exo2, fontSize = 14.sp)
            }
            Spacer(Modifier.width(18.dp))
        }
        Text(hhmm(now), color = Jx.TextSoft, fontFamily = Exo2, fontSize = 18.sp)
    }
}

@Composable
private fun BottomBar(live: LiveController, now: Long, onToggleFull: () -> Unit, onToggleMini: () -> Unit, modifier: Modifier) {
    val player = live.player
    val ch = live.current
    val vod = live.vod
    val mini = live.mode == ViewMode.MINI
    val control = LocalWindowControl.current
    Column(
        modifier.fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000))))
            .padding(horizontal = if (mini) 10.dp else 28.dp, vertical = if (mini) 8.dp else 20.dp)
    ) {
        if (ch != null && !mini) {
            EpgNowNext(live.repo, ch, now)
            Spacer(Modifier.height(14.dp))
        }
        if (vod != null) {
            SeekBar(live, compact = mini)
            Spacer(Modifier.height(if (mini) 4.dp else 10.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (mini) 4.dp else 8.dp)) {
            val paused = player.state == PlayState.Paused
            if (vod != null) {
                RoundButton(Ico.PREV, "Atrás 10 s (←)", small = mini) { live.seekBy(-10_000) }
                RoundButton(if (paused) Ico.PLAY else Ico.PAUSE, "Pausa (espacio)", accent = true, small = mini) { player.togglePause() }
                RoundButton(Ico.NEXT, "Adelante 10 s (→)", small = mini) { live.seekBy(10_000) }
            } else {
                RoundButton(Ico.PREV, "Canal anterior (↑)", small = mini) { live.step(-1) }
                RoundButton(if (paused) Ico.PLAY else Ico.PAUSE, "Pausa (espacio)", accent = true, small = mini) { player.togglePause() }
                RoundButton(Ico.NEXT, "Canal siguiente (↓)", small = mini) { live.step(1) }
            }
            Spacer(Modifier.width(6.dp))
            RoundButton(if (player.muted || player.volume == 0) Ico.MUTE else Ico.VOLUME, "Silencio (M)", small = mini) { live.toggleMute() }
            if (!mini) {
                Slider(
                    value = player.volume.toFloat(), onValueChange = { player.setVolumeTo(it.toInt()) },
                    valueRange = 0f..200f, modifier = Modifier.width(140.dp),
                    colors = SliderDefaults.colors(thumbColor = Jx.Accent, activeTrackColor = Jx.Accent, inactiveTrackColor = Jx.Line),
                )
                Text("${player.volume} %", color = Jx.TextSoft, fontFamily = Exo2, fontSize = 12.sp, modifier = Modifier.width(44.dp))
            }
            Spacer(Modifier.weight(1f))
            if (!mini) {
                if (vod?.next != null) {
                    PillButton("Siguiente episodio") { vod.next.invoke() }
                    Spacer(Modifier.width(6.dp))
                }
                if (vod == null) RoundButton(Ico.LIST, "Canales (C)", selected = live.panel == Panel.CHANNELS) { live.toggle(Panel.CHANNELS) }
                if (vod == null) RoundButton(Ico.GUIDE, "Guía en grilla (G)", selected = live.panel == Panel.MINIGUIDE || live.panel == Panel.PROGRAMS) {
                    live.toggle(Panel.MINIGUIDE)
                }
                if (vod == null) RoundButton(Ico.RESTART, "Desde el inicio: el programa de ahora desde que empezó") { live.restartCurrent() }
                if (vod == null) RoundButton(Ico.GUIDE_PICK, "Elegir guía: si la guía no coincide con lo que ves", selected = live.panel == Panel.GUIDE_PICK) {
                    live.guideFor = null; live.toggle(Panel.GUIDE_PICK)
                }
                if (vod == null) RoundButton(Ico.RECORD, "Grabar", selected = live.panel == Panel.RECORD) { live.toggle(Panel.RECORD) }
                if (vod == null) RoundButton(Ico.SPARK, "¿Qué estoy viendo? (la IA mira la imagen)", selected = live.panel == Panel.WHAT) { live.toggle(Panel.WHAT) }
                if (vod == null && live.openMulti != null) RoundButton(Ico.GRID, "Multipantalla: este canal y hasta 3 más") { live.openMulti?.invoke(live.current) }
                RoundButton(Ico.AUDIO, "Audio (A)", selected = live.panel == Panel.AUDIO) { live.toggle(Panel.AUDIO) }
                RoundButton(Ico.SUBTITLES, "Subtítulos (S)", selected = live.panel == Panel.SUBTITLES) { live.toggle(Panel.SUBTITLES) }
                RoundButton(Ico.PICTURE, "Formato de imagen (Z)", selected = live.panel == Panel.PICTURE) { live.toggle(Panel.PICTURE) }
                if (vod != null) RoundButton(Ico.CLOCK, "Velocidad (V)", selected = live.panel == Panel.SPEED) { live.toggle(Panel.SPEED) }
                if (vod?.item?.kind == "episode") RoundButton(Ico.NEXT, "Intro y créditos", selected = live.panel == Panel.SKIP) { live.toggle(Panel.SKIP) }
                if (vod != null && vod.item.kind != "trailer") RoundButton(Ico.USER, if (com.jox3.tvdesktop.player.WatchTogether.phase == com.jox3.tvdesktop.player.WatchTogether.Phase.On)
                    "En la sala · ${com.jox3.tvdesktop.player.WatchTogether.pretty(com.jox3.tvdesktop.player.WatchTogether.code)}" else "Ver juntos (J)", selected = live.panel == Panel.TOGETHER) { live.toggle(Panel.TOGETHER) }
                RoundButton(Ico.SLEEP, "Apagado automático", selected = live.panel == Panel.SLEEP) { live.toggle(Panel.SLEEP) }
                RoundButton(Ico.INFO, "Información técnica (I)", selected = live.panel == Panel.INFO) { live.toggle(Panel.INFO) }
                Spacer(Modifier.width(6.dp))
            }
            RoundButton(Ico.MINI, if (mini) "Volver a la ventana (T)" else "Mini reproductor siempre encima (T)", selected = mini, small = mini) { onToggleMini() }
            RoundButton(
                if (control?.fullscreen == true) Ico.EXIT_FULLSCREEN else Ico.FULLSCREEN,
                "Pantalla completa (F)", small = mini,
            ) { onToggleFull() }
        }
    }
}

/** Barra de tiempo de la película: clic o arrastre para ir a otro momento. */
@Composable
private fun SeekBar(live: LiveController, compact: Boolean) {
    val player = live.player
    var dragging by remember { mutableStateOf<Float?>(null) }
    val len = player.lengthMs
    val pos = dragging?.let { (it * len).toLong() } ?: player.timeMs
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(clock(pos), color = Jx.TextSoft, fontFamily = Exo2, fontSize = 12.sp, modifier = Modifier.width(if (compact) 52.dp else 64.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            Slider(
                value = if (len > 0) (pos.toFloat() / len).coerceIn(0f, 1f) else 0f,
                onValueChange = { dragging = it; live.poke() },
                onValueChangeFinished = { dragging?.let { player.seekTo((it * len).toLong()) }; dragging = null },
                enabled = len > 0,
                modifier = Modifier.fillMaxWidth(),
                colors = SliderDefaults.colors(thumbColor = Jx.Accent, activeTrackColor = Jx.Accent, inactiveTrackColor = Jx.Line),
            )
            // La intro y los créditos marcados en amarillo (igual que la app)
            val intro = live.intro; val credits = live.creditsAt
            if (len > 0 && (intro != null || credits > 0)) androidx.compose.foundation.Canvas(
                Modifier.fillMaxWidth().height(4.dp).padding(horizontal = 10.dp)
            ) {
                fun x(ms: Long) = (ms.toFloat() / len).coerceIn(0f, 1f) * size.width
                val gold = Jx.Gold.copy(alpha = 0.85f)
                intro?.let { drawRect(gold, androidx.compose.ui.geometry.Offset(x(it.first), 0f),
                    androidx.compose.ui.geometry.Size((x(it.last) - x(it.first)).coerceAtLeast(2f), size.height)) }
                if (credits > 0) drawRect(gold, androidx.compose.ui.geometry.Offset(x(credits), 0f),
                    androidx.compose.ui.geometry.Size((size.width - x(credits)).coerceAtLeast(2f), size.height))
            }
        }
        Text(if (len > 0) "-" + clock(len - pos) else "", color = Jx.TextSoft, fontFamily = Exo2, fontSize = 12.sp,
            modifier = Modifier.width(if (compact) 58.dp else 70.dp).padding(start = 8.dp))
    }
}

/** Al terminar: seguir con el siguiente episodio (cuenta regresiva) o volver. */
@Composable
private fun EndedCard(live: LiveController, vod: VodSession, onExit: () -> Unit, modifier: Modifier) {
    var left by remember(vod.url) { mutableIntStateOf(10) }
    val next = vod.next
    if (next != null) LaunchedEffect(vod.url) {
        while (left > 0) { delay(1000); left-- }
        next()
    }
    Column(
        modifier.widthIn(max = 460.dp).background(Color(0xE60A0E14), RoundedCornerShape(16.dp)).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (next != null) {
            Text("Siguiente episodio en $left s", color = Jx.Accent, fontFamily = Exo2, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Spacer(Modifier.height(6.dp))
            Text(vod.nextLabel.orEmpty(), color = Jx.Text, fontFamily = Exo2, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PillButton("Ver ahora") { next() }
                PillButton("Volver") { onExit() }
            }
        } else {
            Text("Terminó", color = Jx.Text, fontFamily = Exo2, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PillButton("Ver de nuevo") { live.playVod(vod, 0) }
                PillButton("Volver") { onExit() }
            }
        }
    }
}

/** 1:02:03 o 02:03 */
fun clock(ms: Long): String {
    val t = (ms / 1000).coerceAtLeast(0)
    val h = t / 3600; val m = (t % 3600) / 60; val sec = t % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
}

/** AHORA y A CONTINUACIÓN del canal, con barra de avance. */
@Composable
fun EpgNowNext(repo: TvRepo, ch: Channel, now: Long, compact: Boolean = false) {
    val version by repo.epgVersion
    val epg by produceState(repo.cachedEpg(ch), ch.id, version) { value = repo.epg(ch) }
    val list = epg.orEmpty()
    val cur = TvRepo.nowPlaying(list, now)
    val next = TvRepo.nextAfter(list, cur)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (cur == null) {
            Text(if (epg == null) "Cargando guía…" else "Sin guía para este canal", color = Jx.Faint, fontFamily = Exo2, fontSize = 14.sp)
            return@Column
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("AHORA", color = Jx.Accent, fontFamily = Exo2, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            Spacer(Modifier.width(10.dp))
            Text("${hhmm(cur.start)} – ${hhmm(cur.end)}", color = Jx.Muted, fontFamily = Exo2, fontSize = 12.sp)
        }
        Text(cur.label, color = Jx.Text, fontFamily = Exo2, fontWeight = FontWeight.SemiBold,
            fontSize = if (compact) 16.sp else 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (cur.meta.isNotBlank()) Text(cur.meta, color = Jx.Accent, fontFamily = Exo2, fontSize = 12.sp, maxLines = 1)
        ProgressLine(cur.progress(now), Modifier.fillMaxWidth().padding(vertical = 3.dp))
        if (cur.description.isNotBlank()) {
            Text(cur.description, color = Jx.TextSoft, fontFamily = Exo2, fontSize = 13.sp,
                maxLines = if (compact) 3 else 2, overflow = TextOverflow.Ellipsis)
        }
        if (next != null) {
            Row(Modifier.padding(top = 2.dp)) {
                Text("DESPUÉS", color = Jx.Muted, fontFamily = Exo2, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.width(80.dp))
                Text("${hhmm(next.start)}  ${next.label}", color = Jx.TextSoft, fontFamily = Exo2, fontSize = 13.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
fun ProgressLine(fraction: Float, modifier: Modifier = Modifier, height: androidx.compose.ui.unit.Dp = 3.dp) {
    Box(modifier.height(height).clip(RoundedCornerShape(50)).background(Jx.Line)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0f, 1f)).background(Jx.Accent))
    }
}

// ═══ Paneles de opciones ═══

@Composable
private fun SidePanel(live: LiveController) {
    val player = live.player
    Column(
        Modifier.width(340.dp).fillMaxHeight()
            .background(Color(0xF00A0E14), RoundedCornerShape(16.dp))
            .padding(18.dp)
            .pointerInput(Unit) { detectTapGestures { } }, // los clics dentro del panel no lo cierran
    ) {
        val title = when (live.panel) {
            Panel.CHANNELS -> live.listName.ifBlank { "Canales" }
            Panel.AUDIO -> "Audio"
            Panel.SUBTITLES -> "Subtítulos"
            Panel.PICTURE -> "Formato de imagen"
            Panel.SPEED -> "Velocidad"
            Panel.SLEEP -> "Apagado automático"
            Panel.INFO -> "Información técnica"
            Panel.TOGETHER -> "👥 Ver juntos"
            Panel.PROGRAMS -> "Guía"
            Panel.GUIDE_PICK -> "Elegir guía"
            Panel.RECORD -> "⏺ Grabar"
            Panel.SKIP -> "Intro y créditos"
            Panel.WHAT -> "✨ ¿Qué estoy viendo?"
            Panel.MINIGUIDE -> "Guía"
            Panel.NONE -> ""
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = Jx.Text, fontFamily = Exo2, fontWeight = FontWeight.SemiBold, fontSize = 18.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            RoundButton(Ico.CLOSE, "Cerrar (Esc)", small = true) { live.panel = Panel.NONE }
        }
        Spacer(Modifier.height(12.dp))
        when (live.panel) {
            Panel.CHANNELS -> ChannelsPanel(live)
            Panel.AUDIO -> Column(Modifier.fillMaxWidth()) {
                if (player.audioTracks.isEmpty()) Note("Este canal no informa pistas de audio.")
                player.audioTracks.forEach { t -> Choice(t.name, t.id == player.audioTrack) { player.selectAudio(t.id) } }
            }
            Panel.SUBTITLES -> Column(Modifier.fillMaxWidth()) {
                Choice("Sin subtítulos", player.subTrack < 0) { player.selectSubtitle(-1) }
                if (player.subTracks.isEmpty()) Note("Este canal no trae subtítulos.")
                player.subTracks.forEach { t -> Choice(t.name, t.id == player.subTrack) { player.selectSubtitle(t.id) } }
            }
            Panel.PICTURE -> Column(Modifier.fillMaxWidth()) {
                Aspect.entries.forEach { a -> Choice(a.label + if (a == Aspect.STRETCH) " (recomendado)" else "", a == player.aspect) { player.setAspectMode(a) } }
                Note("Atajo: Z cambia de formato.")
            }
            Panel.SPEED -> Column(Modifier.fillMaxWidth()) {
                LiveController.SPEEDS.forEach { r ->
                    Choice(if (r == 1f) "Normal" else LiveController.speedLabel(r), kotlin.math.abs(r - player.rate) < 0.01f) { player.setSpeed(r) }
                }
            }
            Panel.SLEEP -> Column(Modifier.fillMaxWidth()) {
                val sel = live.sleepAt
                Choice("Desactivado", sel == null) { live.setSleep(null) }
                listOf(15, 30, 45, 60, 90, 120).forEach { m -> Choice("En $m minutos", false) { live.setSleep(m) } }
                if (sel != null) Note("Se detendrá a las ${hhmm(sel)}.")
            }
            Panel.INFO -> {
                var info by remember { mutableStateOf(player.techInfo()) }
                LaunchedEffect(Unit) { while (true) { delay(2000); info = player.techInfo() } }
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // Logo del canal (o carátula) con su nombre
                    val ch = live.current
                    val vod = live.vod
                    val img = ch?.logo ?: vod?.image.orEmpty()
                    val name = ch?.name ?: vod?.title.orEmpty()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RemoteImage(img, name, Modifier.size(width = if (vod != null) 48.dp else 64.dp, height = 64.dp)
                            .clip(RoundedCornerShape(10.dp)), scale = if (vod != null) androidx.compose.ui.layout.ContentScale.Crop else androidx.compose.ui.layout.ContentScale.Fit)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(name, color = Jx.Text, fontFamily = Exo2, fontWeight = FontWeight.SemiBold, fontSize = 15.sp,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (ch != null) Text("Canal ${ch.num}", color = Jx.Faint, fontFamily = Exo2, fontSize = 12.sp)
                        }
                    }
                    info.forEach { (k, v) ->
                        Column {
                            Text(k.uppercase(), color = Jx.Muted, fontFamily = Exo2, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            Text(v, color = Jx.Text, fontFamily = Exo2, fontSize = 14.sp)
                        }
                    }
                }
            }
            Panel.TOGETHER -> TogetherPanel()
            Panel.PROGRAMS -> live.current?.let { ProgramsPanel(live, it) }
            Panel.RECORD -> live.current?.let { RecordPanel(live, it) }
            Panel.GUIDE_PICK -> (live.guideFor ?: live.current)?.let { ch ->
                Column {
                    if (live.guideFor != null) GhostButton("← Volver a los canales") { live.guideFor = null; live.panel = Panel.CHANNELS }
                    GuidePickPanel(live.repo, ch)
                }
            }
            Panel.SKIP -> SkipPanel(live)
            Panel.WHAT -> live.current?.let { WhatPanel(live, it) }
            Panel.MINIGUIDE -> {}
            Panel.NONE -> {}
        }
    }
}

@Composable
private fun ChannelsPanel(live: LiveController) {
    val list = live.list
    val state = rememberLazyListState()
    LaunchedEffect(Unit) {
        val i = list.indexOfFirst { it.id == live.current?.id }
        if (i > 0) state.scrollToItem((i - 3).coerceAtLeast(0))
    }
    LazyColumn(state = state, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        itemsIndexed(list, key = { _, c -> c.id }) { _, c -> PanelChannelRow(live, c, list) }
    }
}

/**
 * Un canal de la lista dentro del reproductor: con lo que dan ahora y su avance (como en la lista
 * de En vivo). Al pasar el mouse aparece el botón para elegir su guía; también con clic derecho.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun PanelChannelRow(live: LiveController, c: Channel, list: List<Channel>) {
    val repo = live.repo
    val playing = c.id == live.current?.id
    val version by repo.epgVersion
    // Se pide solo si la fila queda visible un instante (al bajar rápido no se piden todas)
    val epg by produceState(repo.cachedEpg(c), c.id, version) {
        if (value.isNullOrEmpty()) { kotlinx.coroutines.delay(250); value = repo.epg(c) }
    }
    val now = epg?.let { TvRepo.nowPlaying(it) }
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    fun pickGuide() { live.guideFor = c; live.panel = Panel.GUIDE_PICK }
    androidx.compose.foundation.ContextMenuArea(items = {
        listOf(androidx.compose.foundation.ContextMenuItem("Elegir guía de este canal") { pickGuide() })
    }) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                .background(when { playing -> Jx.SurfaceHi; hovered -> Jx.Surface; else -> Color.Transparent })
                .hoverable(source)
                .clickable { live.play(c, list, live.listName) }
                .pointerHoverIcon(PointerIcon.Hand)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("${c.num}", color = if (playing) Jx.Accent else Jx.Faint, fontFamily = Exo2, fontSize = 13.sp, modifier = Modifier.width(34.dp))
            RemoteImage(c.logo, c.name, Modifier.size(30.dp).clip(RoundedCornerShape(6.dp)))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(c.name, color = if (playing) Jx.Accent else Jx.Text, fontFamily = Exo2, fontSize = 14.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (now != null) {
                    Text(now.label, color = if (hovered || playing) Jx.TextSoft else Jx.Faint, fontFamily = Exo2, fontSize = 12.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    ProgressLine(now.progress(), Modifier.fillMaxWidth(), height = 2.dp)
                }
            }
            if (hovered) {
                Spacer(Modifier.width(6.dp))
                RoundButton(Ico.GUIDE_PICK, "Elegir guía de este canal", small = true) { pickGuide() }
            }
        }
    }
}

@Composable
private fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .background(if (selected) Jx.SurfaceHi else Color.Transparent)
            .clickable(onClick = onClick).pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(if (selected) Jx.Accent else Jx.Line))
        Spacer(Modifier.width(12.dp))
        Text(label, color = if (selected) Jx.Accent else Jx.Text, fontFamily = Exo2, fontSize = 14.sp)
    }
}

@Composable
private fun Note(text: String) {
    Text(text, color = Jx.Faint, fontFamily = Exo2, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
}

/** Botón redondo con icono y descripción al pasar el mouse. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun RoundButton(
    ico: Ico, tip: String, small: Boolean = false, accent: Boolean = false, selected: Boolean = false, onClick: () -> Unit,
) {
    val size = if (small) 30.dp else 42.dp
    androidx.compose.foundation.TooltipArea(
        tooltip = {
            Text(tip, color = Jx.Text, fontFamily = Exo2, fontSize = 12.sp,
                modifier = Modifier.background(Jx.SurfaceHi, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 4.dp))
        },
        delayMillis = 500,
    ) {
        Box(
            Modifier.size(size).clip(CircleShape)
                .background(when { accent -> Jx.Accent; selected -> Jx.Accent.copy(alpha = 0.25f); else -> Color(0x66000000) })
                .then(hoverTint())
                .clickable(onClick = onClick)
                .pointerHoverIcon(PointerIcon.Hand),
            contentAlignment = Alignment.Center,
        ) {
            JxIcon(ico, if (small) 15.dp else 20.dp, if (accent) Jx.OnAccent else Jx.Text)
        }
    }
}

/** Botón de texto en forma de píldora. */
@Composable
fun PillButton(text: String, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(Jx.Accent).clickable(onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand).padding(horizontal = 18.dp, vertical = 8.dp),
    ) {
        Text(text, color = Jx.OnAccent, fontFamily = Exo2, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
    }
}

/** Aclara un poco el fondo cuando el mouse pasa por encima. */
@Composable
private fun hoverTint(): Modifier {
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    return Modifier.background(if (hovered) Color(0x33FFFFFF) else Color.Transparent).hoverable(source)
}

private fun LiveController.toggle(p: Panel) { panel = if (panel == p) Panel.NONE else p }

/** "Guía": lo que dan ahora y lo que sigue en el canal. Clic en un programa = su descripción. */
@Composable
private fun ProgramsPanel(live: LiveController, ch: Channel) {
    val repo = live.repo
    val version by repo.epgVersion
    val epg by produceState(repo.cachedEpg(ch), ch.id, version) { value = repo.epg(ch) }
    val now = System.currentTimeMillis()
    // Con archivo: también los programas que ya pasaron hoy (para verlos desde el inicio)
    val list = remember(epg) {
        val all = epg.orEmpty()
        val coming = all.filter { it.end > now }
        (if (ch.archiveDays > 0) all.filter { it.end <= now && it.start > now - 12 * 3_600_000L }.takeLast(8) + coming else coming).take(38)
    }
    var open by remember(ch.id) { mutableStateOf<Long?>(list.firstOrNull { now in it.start until it.end }?.start) }
    @Suppress("UNUSED_VARIABLE") val rv = com.jox3.tvdesktop.data.Reminders.version.intValue
    @Suppress("UNUSED_VARIABLE") val recV = com.jox3.tvdesktop.data.Recorder.version.intValue
    Text(if (ch.archiveDays > 0) "⏪ Este canal guarda ${ch.archiveDays} día(s): abre un programa para verlo desde el inicio."
        else "Este canal no guarda programas pasados en tu servidor (no se puede ver desde el inicio).",
        color = if (ch.archiveDays > 0) Jx.Accent else Jx.Faint, fontFamily = Exo2, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp))
    if (epg == null) { Note("Cargando guía…"); return }
    if (list.isEmpty()) {
        Note("Sin guía para este canal.")
        Choice("Elegir guía", false) { live.guideFor = null; live.panel = Panel.GUIDE_PICK }
        return
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items(list, key = { it.start }) { p ->
            val airing = now in p.start until p.end
            val expanded = open == p.start
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .background(if (expanded) Jx.SurfaceHi else Color.Transparent)
                    .clickable { open = if (expanded) null else p.start }.pointerHoverIcon(PointerIcon.Hand)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val past = p.end <= now
                    val rem = p.start > now && com.jox3.tvdesktop.data.Reminders.has(repo.api.account, ch, p)
                    Text(if (airing) "AHORA" else hhmm(p.start), color = if (airing) Jx.Accent else Jx.Muted, fontFamily = Exo2,
                        fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.width(56.dp))
                    Text((if (rem) "⏰ " else "") + p.label, color = if (past) Jx.TextSoft else Jx.Text, fontFamily = Exo2, fontSize = 14.sp,
                        fontWeight = if (airing) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = if (expanded) 3 else 1, overflow = TextOverflow.Ellipsis)
                }
                if (airing) ProgressLine(p.progress(now), Modifier.fillMaxWidth().padding(top = 6.dp), height = 2.dp)
                if (expanded) {
                    Spacer(Modifier.height(6.dp))
                    if (p.icon.isNotBlank()) {
                        RemoteImage(p.icon, p.title, Modifier.fillMaxWidth().height(150.dp).clip(RoundedCornerShape(8.dp)),
                            scale = androidx.compose.ui.layout.ContentScale.Crop)
                        Spacer(Modifier.height(6.dp))
                    }
                    Text("${hhmm(p.start)} – ${hhmm(p.end)}" + if (p.meta.isNotBlank()) " · ${p.meta}" else "",
                        color = Jx.Accent, fontFamily = Exo2, fontSize = 12.sp)
                    if (p.description.isNotBlank()) Text(p.description, color = Jx.TextSoft, fontFamily = Exo2, fontSize = 13.sp,
                        modifier = Modifier.padding(top = 4.dp))
                    ProgramActions(live, ch, p, now)
                }
            }
        }
    }
}

/** "Elegir guía": las guías más parecidas con lo que dan ahora, "Automática" o "Sin guía". Queda guardado. */
@Composable
private fun GuidePickPanel(repo: TvRepo, ch: Channel) {
    var reload by remember { mutableStateOf(0) }
    val version by repo.epgVersion
    val choices by produceState<List<TvRepo.GuideChoice>?>(null, ch.id, reload, version) { value = repo.guideChoices(ch) }
    val list = choices
    if (list == null) { Note("Buscando guías parecidas…"); return }
    Column(Modifier.fillMaxWidth()) {
        Note("Si la guía de «${ch.name}» no coincide con lo que ves, elige la correcta.")
        if (list.size <= 2) Note("La guía de internet aún no ha cargado o no hay guías parecidas.")
        LazyColumn {
            items(list, key = { it.key }) { c ->
                Choice(c.label, c.selected) { repo.chooseGuide(ch, c.key); reload++ }
            }
        }
    }
}

/** Lo que se puede hacer con un programa de la guía: ⏪ verlo desde el inicio, ⏰ avisarme, ⏺ grabar. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun ProgramActions(live: LiveController, ch: Channel, p: com.jox3.tvdesktop.data.EpgItem, now: Long) {
    val repo = live.repo
    val acc = repo.api.account
    @Suppress("UNUSED_VARIABLE") val rv = com.jox3.tvdesktop.data.Reminders.version.intValue
    @Suppress("UNUSED_VARIABLE") val recV = com.jox3.tvdesktop.data.Recorder.version.intValue
    val canCu = TvRepo.canCatchup(ch, p, now)
    val future = p.start > now
    val rem = future && com.jox3.tvdesktop.data.Reminders.has(acc, ch, p)
    val recorded = p.end > now && com.jox3.tvdesktop.data.Recorder.hasFor(acc.key, ch.id, maxOf(p.start, now))
    if (!canCu && !future && p.end <= now) return
    androidx.compose.foundation.layout.FlowRow(
        Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (canCu) PillButton("⏪ Ver desde el inicio") { live.panel = Panel.NONE; live.playCatchup(ch, p) }
        if (future) GhostButton(if (rem) "⏰ Quitar aviso" else "⏰ Avisarme") { live.notice(com.jox3.tvdesktop.data.Reminders.toggle(acc, ch, p)) }
        if (p.end > now) GhostButton(if (recorded) "⏺ Ya se graba" else "⏺ Grabar") {
            if (!recorded) live.notice(com.jox3.tvdesktop.data.Recorder.schedule(acc, ch, p.cleanTitle, p.start, p.end))
        }
    }
}

/** Grabar este canal: el programa de ahora o un tiempo fijo. Si ya graba, detener. */
@Composable
private fun RecordPanel(live: LiveController, ch: Channel) {
    val repo = live.repo
    @Suppress("UNUSED_VARIABLE") val v = com.jox3.tvdesktop.data.Recorder.version.intValue
    val version by repo.epgVersion
    val epg by produceState(repo.cachedEpg(ch), ch.id, version) { value = repo.epg(ch) }
    val nowMs = System.currentTimeMillis()
    val cur = epg?.firstOrNull { nowMs in it.start until it.end }
    val rec = com.jox3.tvdesktop.data.Recorder.recordingNow(repo.api.account.key, ch.id)
    fun go(title: String, end: Long) {
        live.notice(com.jox3.tvdesktop.data.Recorder.schedule(repo.api.account, ch, title, System.currentTimeMillis(), end))
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (rec != null) {
            Text("Grabando «${rec.title}»", color = Jx.Live, fontFamily = Exo2, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Note("Termina a las ${hhmm(rec.end)}")
            Choice("■ Detener grabación", false) { com.jox3.tvdesktop.data.Recorder.stop(rec.id) }
        } else {
            Note("Se guarda en .ts con la misma calidad. Puedes seguir viendo este canal mientras graba, y sigue grabando aunque minimices el programa.")
            if (cur != null) Choice("Este programa (hasta las ${hhmm(cur.end)})", false) { go(cur.cleanTitle, cur.end) }
            listOf(30, 60, 120).forEach { m ->
                Choice(if (m < 60) "$m minutos" else "${m / 60} hora${if (m > 60) "s" else ""}", false) {
                    go(cur?.cleanTitle ?: ch.name, System.currentTimeMillis() + m * 60_000L)
                }
            }
        }
        Note("Tus grabaciones: Ajustes → Grabaciones")
    }
}

/**
 * "Saltar intro" y "Siguiente episodio" (abajo a la derecha, como en Netflix y en la app de TV).
 * En los créditos cuenta 10 s y pasa solo al siguiente; "Ver créditos" se queda.
 */
@Composable
private fun SkipLayer(live: LiveController, overlay: Boolean, modifier: Modifier) {
    LaunchedEffect(live.vod?.url) { while (true) { live.skipTick(); delay(500) } }
    val showCredits = live.creditsVisible
    val showSkip = !showCredits && live.introVisible
    var left by remember { mutableIntStateOf(10) }
    LaunchedEffect(showCredits, live.vod?.url) {
        if (!showCredits) return@LaunchedEffect
        left = 10
        while (left > 0) { delay(1000); left-- }
        if (live.creditsVisible) live.vod?.next?.invoke()
    }
    val bottom = if (overlay) 120.dp else 40.dp
    if (showCredits || showSkip) Column(
        modifier.padding(end = 40.dp, bottom = bottom).pointerInput(Unit) { detectTapGestures { } },
        horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (showCredits) {
            Text("SIGUIENTE EPISODIO EN $left s", color = Jx.Accent, fontFamily = Exo2, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            live.vod?.nextLabel?.let { Text(it, color = Jx.Text, fontFamily = Exo2, fontSize = 14.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 360.dp)) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GhostButton("Ver créditos") { live.watchCredits() }
                PillButton("Siguiente episodio") { live.vod?.next?.invoke() }
            }
        } else PillButton("Saltar intro") { live.skipIntro() }
    } else if (live.undoVisible) Box(modifier.padding(end = 40.dp, bottom = bottom)) {
        // 6 s después de saltar la intro, por si se comió algo (igual que Android)
        PillButton("↩ Volver") { live.undoSkip() }
    }
    else if (live.skipNotice.isNotEmpty()) Text(live.skipNotice, color = Jx.Text, fontFamily = Exo2, fontSize = 14.sp,
        modifier = modifier.padding(end = 40.dp, bottom = bottom)
            .background(Color(0xCC070A0F), RoundedCornerShape(20.dp)).padding(horizontal = 16.dp, vertical = 8.dp))
}

/** Panel "Intro y créditos": qué se sabe de este capítulo, saltar solo y reportar si está mal. */
@Composable
private fun SkipPanel(live: LiveController) {
    val st = com.jox3.tvdesktop.player.Skips.state
    var auto by remember { mutableStateOf(com.jox3.tvdesktop.player.Skips.autoSkip) }
    Column(Modifier.fillMaxWidth()) {
        val intro = live.intro
        Note(buildString {
            append(if (intro != null) "Intro: ${clock(intro.first)} a ${clock(intro.last)}" else "Intro: aún no se conoce")
            append("\n")
            append(if (live.creditsAt > 0) "Créditos desde ${clock(live.creditsAt)}" else "Créditos: aún no se conocen")
            if (st.note.isNotBlank()) append("\n").append(st.note)
        })
        var ai by remember { mutableStateOf(com.jox3.tvdesktop.player.SkipVision.enabled) }
        Choice("Saltar la intro solo", auto) { auto = !auto; com.jox3.tvdesktop.player.Skips.autoSkip = auto }
        Choice("Aprender intros y créditos con la IA", ai) { ai = !ai; com.jox3.tvdesktop.player.SkipVision.enabled = ai }
        if (intro != null) Choice("La intro está mal (la IA la corrige)", false) { com.jox3.tvdesktop.player.Skips.reportWrong("intro") }
        if (live.creditsAt > 0) Choice("Los créditos están mal", false) { com.jox3.tvdesktop.player.Skips.reportWrong("credits") }
        Note("La IA mira fotos chicas del comienzo (a los 4 min) y del final del capítulo para encontrar la intro y los créditos " +
            "(máximo 40 consultas al día). Lo aprendido se comparte con la app del TV y del celular: si alguien ya vio el capítulo, aparece desde el inicio.")
    }
}

/** "¿Qué estoy viendo?": la IA mira la imagen (3 fotos) y la guía, y lo explica. Igual que Android. */
@Composable
private fun WhatPanel(live: LiveController, ch: Channel) {
    var ask by remember(ch.id) { mutableStateOf(0) }
    val res by produceState<Result<com.jox3.tvdesktop.player.FrameWatch.What>?>(null, ch.id, ask) {
        value = null
        val now = live.repo.cachedEpg(ch)?.let { TvRepo.nowPlaying(it) }
        value = com.jox3.tvdesktop.player.FrameWatch.identify(live.player, ch.name, now?.label.orEmpty(), now?.description.orEmpty(), now?.episode.orEmpty())
    }
    Column(Modifier.fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val r = res
        when {
            r == null -> Note("✨ Mirando la imagen…")
            r.isFailure -> Note(r.exceptionOrNull()?.message ?: "No se pudo.")
            else -> r.getOrNull()?.let { w ->
                Text(w.title.ifBlank { "Esto es lo que veo" }, color = Jx.Accent, fontFamily = Exo2, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                if (w.episodeLine.isNotBlank()) Text("📺 " + w.episodeLine, color = Jx.Text, fontFamily = Exo2, fontSize = 14.sp)
                if (w.why.isNotBlank()) Text("✔ " + w.why, color = Jx.Muted, fontFamily = Exo2, fontSize = 13.sp)
                if (w.alternatives.isNotEmpty()) Text("No estoy seguro del capítulo. Podría ser: " + w.alternatives.joinToString(" · "),
                    color = Jx.TextSoft, fontFamily = Exo2, fontSize = 13.sp)
                Text(w.text, color = Jx.Text, fontFamily = Exo2, fontSize = 14.sp)
                w.facts.forEach { f -> Text("• $f", color = Jx.TextSoft, fontFamily = Exo2, fontSize = 13.sp) }
            }
        }
        if (res != null) GhostButton("Preguntar de nuevo") { ask++ }
        Note("Hasta 40 consultas al día en este equipo. No reconoce personas por la cara: solo nombra a alguien si su nombre sale en pantalla o en la guía.")
    }
}
