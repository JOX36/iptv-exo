package com.jox3.iptvexo.tv.player

import android.view.KeyEvent as AndroidKey
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.jox3.iptvexo.tv.PlayerLauncher
import com.jox3.iptvexo.tv.data.Channel
import com.jox3.iptvexo.tv.data.EpgItem
import com.jox3.iptvexo.tv.data.Reminders
import com.jox3.iptvexo.tv.data.TvRepo
import com.jox3.iptvexo.tv.ui.Jx
import com.jox3.iptvexo.tv.ui.RemoteImage
import com.jox3.iptvexo.tv.ui.Type
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val MIN = 60_000L
private const val HALF = 30 * MIN
private const val SPAN = 150 * MIN          // se ven 2 h 30
private val gridClock = SimpleDateFormat("h:mm a", Locale("es", "CO"))
private fun hm(ms: Long) = gridClock.format(Date(ms)).lowercase()
private fun floorHalf(t: Long) = t - t % HALF

/**
 * Guía en mini grilla para la TV, al estilo TiviMate: los canales de la categoría que se está
 * viendo en filas, sus programas en una línea de tiempo y una raya roja en la hora actual.
 *
 * Para que no haya problemas de foco en los TV Box, la grilla es UN solo elemento con foco que
 * maneja las flechas por su cuenta (no se pasa el foco de cuadro en cuadro):
 *   ◀ ▶  programa anterior / siguiente de la fila
 *   ▲ ▼  canal anterior / siguiente (CH+ / CH− saltan de a 6)
 *   OK   lo de ahora: cambia a ese canal · lo que viene: pone o quita el aviso ·
 *        lo que ya pasó (si el canal lo guarda): lo ve desde el inicio · sin guía: cambia de canal
 * Atrás la cierra (lo maneja el reproductor).
 */
@Composable
fun TvMiniGuide(live: LivePlayback, repo: TvRepo, onClose: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val channels = live.channels
    if (channels.isEmpty()) { LaunchedEffect(Unit) { onClose() }; return }
    val req = remember { FocusRequester() }
    val start = remember { System.currentTimeMillis() }
    var row by remember { mutableIntStateOf(channels.indexOfFirst { it.id == live.current?.id }.coerceAtLeast(0)) }
    var cursor by remember { mutableLongStateOf(start) }               // el momento elegido
    var from by remember { mutableLongStateOf(floorHalf(start)) }      // dónde empieza la ventana
    var now by remember { mutableLongStateOf(start) }
    val epgs = remember { mutableStateMapOf<String, List<EpgItem>>() }
    val version by repo.epgVersion
    @Suppress("UNUSED_VARIABLE") val rv = Reminders.version.intValue
    val state = rememberLazyListState(initialFirstVisibleItemIndex = (row - 2).coerceAtLeast(0))

    LaunchedEffect(Unit) { delay(30); runCatching { req.requestFocus() } }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = System.currentTimeMillis() } }
    // La fila elegida siempre a la vista (con una de margen arriba y abajo)
    LaunchedEffect(row) {
        val first = state.firstVisibleItemIndex
        val shown = state.layoutInfo.visibleItemsInfo.size.coerceAtLeast(3)
        if (row <= first || row >= first + shown - 1) runCatching { state.animateScrollToItem((row - 1).coerceAtLeast(0)) }
    }

    fun rowEpg(i: Int): List<EpgItem> = channels.getOrNull(i)?.let { epgs[it.id] ?: repo.cachedEpg(it) }.orEmpty()
    fun selectedIn(i: Int): EpgItem? = rowEpg(i).firstOrNull { cursor in it.start until it.end }
    val ch = channels.getOrNull(row) ?: channels.first()
    val lower = start - maxOf(2 * 60 * MIN, ch.archiveDays * 86_400_000L)
    val upper = start + 3 * 86_400_000L

    fun moveTo(t: Long) {
        cursor = t.coerceIn(lower, upper)
        // La ventana sigue al momento elegido (se mueve de a media hora)
        if (cursor < from || cursor >= from + SPAN - HALF) from = (floorHalf(cursor) - HALF).coerceAtLeast(floorHalf(lower))
    }
    fun focusTime(p: EpgItem) = if (start in p.start until p.end) start else p.start

    fun act() {
        val c = channels.getOrNull(row) ?: return
        val p = selectedIn(row)
        val t = System.currentTimeMillis()
        when {
            p == null || t in p.start until p.end -> { live.play(c, channels, live.group); onClose() }
            p.start > t -> Reminders.toggleWithToast(ctx, repo.api.account, c, p)
            repo.canCatchup(c, p) -> { PlayerLauncher.current?.playCatchup(c, p); onClose() }
            else -> android.widget.Toast.makeText(ctx, "Este canal no guarda programas pasados.", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.7f)
                .background(Color(0xEB070A0F)).border(1.dp, Color(0x1AFFFFFF))
                .focusRequester(req)
                .focusable()
                .onKeyEvent { ev ->
                    if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
                    when (ev.nativeKeyEvent.keyCode) {
                        AndroidKey.KEYCODE_DPAD_RIGHT -> {
                            val cur = selectedIn(row)
                            val next = rowEpg(row).filter { it.start >= (cur?.end ?: (cursor + 1)) }.minByOrNull { it.start }
                            moveTo(if (next != null) focusTime(next) else floorHalf(cursor) + HALF); true
                        }
                        AndroidKey.KEYCODE_DPAD_LEFT -> {
                            val cur = selectedIn(row)
                            val prev = rowEpg(row).filter { it.end <= (cur?.start ?: cursor) }.maxByOrNull { it.start }
                            // Si el anterior es el de ahora, el momento elegido es "ahora" (no su comienzo): al bajar
                            // a otros canales se eligen sus programas en vivo, no los que ya pasaron
                            moveTo(if (prev != null && prev.end > lower) maxOf(focusTime(prev), lower) else floorHalf(cursor - 1)); true
                        }
                        AndroidKey.KEYCODE_DPAD_UP -> { if (row > 0) row--; true }
                        AndroidKey.KEYCODE_DPAD_DOWN -> { if (row < channels.lastIndex) row++; true }
                        AndroidKey.KEYCODE_CHANNEL_UP, AndroidKey.KEYCODE_PAGE_UP -> { row = (row - 6).coerceAtLeast(0); true }
                        AndroidKey.KEYCODE_CHANNEL_DOWN, AndroidKey.KEYCODE_PAGE_DOWN -> { row = (row + 6).coerceAtMost(channels.lastIndex); true }
                        AndroidKey.KEYCODE_DPAD_CENTER, AndroidKey.KEYCODE_ENTER, AndroidKey.KEYCODE_NUMPAD_ENTER -> { act(); true }
                        else -> false
                    }
                }
                .padding(start = 28.dp, end = 28.dp, top = 14.dp),
        ) {
            // ── Arriba: lo elegido (programa, horario, estado y descripción) ──
            val sel = selectedIn(row)
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                RemoteImage(ch.logo, ch.name, Modifier.size(width = 64.dp, height = 44.dp).clip(RoundedCornerShape(8.dp))
                    .background(Color(0x22FFFFFF)).padding(3.dp), scale = ContentScale.Fit)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(sel?.label ?: ch.name, style = Type.H2, color = Jx.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val status = when {
                        sel == null && rowEpg(row).isEmpty() -> "${ch.name} · sin guía · OK: ver el canal"
                        sel == null -> "${ch.name} · la guía no tiene nada a esta hora · OK: ver el canal"
                        now in sel.start until sel.end -> "${ch.name} · ${hm(sel.start)}–${hm(sel.end)} · EN VIVO · OK: ver"
                        sel.start > now -> "${ch.name} · ${hm(sel.start)}–${hm(sel.end)} · " +
                            (if (Reminders.has(ctx, repo.api.account, ch, sel)) "🔔 Te aviso · OK: quitar aviso" else "OK: avisarme")
                        repo.canCatchup(ch, sel) -> "${ch.name} · ${hm(sel.start)}–${hm(sel.end)} · ya pasó · OK: verlo desde el inicio"
                        else -> "${ch.name} · ${hm(sel.start)}–${hm(sel.end)} · ya pasó"
                    }
                    Text(status, style = Type.Small, color = Jx.Accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (sel != null && sel.description.isNotBlank()) Text(sel.description, style = Type.Small, color = Jx.TextSoft,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Text("◀▶ programas   ▲▼ canales   OK   Atrás: cerrar", style = Type.Small, color = Jx.Muted)
            }
            Spacer(Modifier.height(10.dp))
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val nameW = 210.dp
                val gridW = maxWidth - nameW - 8.dp
                Column(Modifier.fillMaxSize()) {
                    // ── Horas ──
                    Box(Modifier.fillMaxWidth().height(20.dp)) {
                        var t = from
                        while (t < from + SPAN) {
                            Text(hm(t), style = Type.Small, color = Jx.Muted, modifier = Modifier.offset(x = nameW + 8.dp + gridW * ((t - from).toFloat() / SPAN)))
                            t += HALF
                        }
                    }
                    Box(Modifier.fillMaxSize()) {
                        LazyColumn(state = state, contentPadding = PaddingValues(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            itemsIndexed(channels, key = { _, c -> c.id }) { i, c ->
                                // La guía de cada canal se carga al aparecer en pantalla
                                LaunchedEffect(c.id, version) {
                                    if (epgs[c.id] == null) repo.cachedEpg(c)?.let { epgs[c.id] = it }
                                    runCatching { repo.epg(c) }.getOrNull()?.let { epgs[c.id] = it }
                                }
                                GridRow(c, i + 1, epgs[c.id] ?: repo.cachedEpg(c), isRow = i == row, playing = c.id == live.current?.id,
                                    cursor = cursor, from = from, now = now, nameW = nameW, gridW = gridW,
                                    reminded = { p -> p.start > now && Reminders.has(ctx, repo.api.account, c, p) })
                            }
                        }
                        // Raya roja: la hora actual
                        if (now in from until from + SPAN) Box(Modifier.offset(x = nameW + 8.dp + gridW * ((now - from).toFloat() / SPAN))
                            .width(2.dp).fillMaxHeight().background(Jx.Live))
                    }
                }
            }
        }
    }
}

@Composable
private fun GridRow(c: Channel, num: Int, epg: List<EpgItem>?, isRow: Boolean, playing: Boolean, cursor: Long, from: Long, now: Long,
                    nameW: Dp, gridW: Dp, reminded: (EpgItem) -> Boolean) {
    fun x(t: Long) = gridW * ((t - from).toFloat() / SPAN)
    Row(Modifier.fillMaxWidth().height(46.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.width(nameW).fillMaxHeight().clip(RoundedCornerShape(10.dp))
            .background(when { isRow -> Color(0x3322C3EE); playing -> Color(0x1422C3EE); else -> Color(0x0DFFFFFF) })
            .padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("$num", style = Type.Small, color = if (isRow) Jx.Accent else Jx.Muted, modifier = Modifier.width(26.dp))
            RemoteImage(c.logo, c.name, Modifier.size(width = 38.dp, height = 28.dp), scale = ContentScale.Fit)
            Text(c.name, style = Type.Small, color = if (isRow || playing) Jx.Text else Jx.TextSoft, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        Box(Modifier.width(gridW).fillMaxHeight()) {
            val list = epg.orEmpty().filter { it.end > from && it.start < from + SPAN }
            if (list.isEmpty()) {
                Box(Modifier.fillMaxSize().clip(RoundedCornerShape(8.dp))
                    .background(if (isRow) Jx.Accent else Color(0x0DFFFFFF)).padding(horizontal = 10.dp),
                    contentAlignment = Alignment.CenterStart) {
                    Text(if (epg == null) "Cargando guía…" else "Sin guía", style = Type.Small, color = if (isRow) Jx.OnAccent else Jx.Faint)
                }
            }
            list.forEach { p ->
                val s = maxOf(p.start, from); val e = minOf(p.end, from + SPAN)
                val sel = isRow && cursor in p.start until p.end
                val live = now in p.start until p.end
                Box(Modifier.offset(x = x(s)).width((x(e) - x(s) - 3.dp).coerceAtLeast(3.dp)).fillMaxHeight()
                    .clip(RoundedCornerShape(8.dp))
                    .background(when {
                        sel -> Jx.Accent
                        live && playing -> Color(0x4D22C3EE)
                        live -> Color(0x2622C3EE)
                        p.end <= now -> Color(0x08FFFFFF)
                        else -> Color(0x14FFFFFF)
                    })
                    .padding(horizontal = 8.dp),
                    contentAlignment = Alignment.CenterStart) {
                    Text((if (reminded(p)) "🔔 " else "") + p.label, style = Type.Small, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = when { sel -> Jx.OnAccent; p.end <= now -> Jx.Faint; else -> Jx.Text })
                }
            }
        }
    }
}
