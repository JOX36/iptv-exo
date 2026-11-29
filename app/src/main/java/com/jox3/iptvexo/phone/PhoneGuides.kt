package com.jox3.iptvexo.phone

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jox3.iptvexo.R
import com.jox3.iptvexo.tv.PlayerLauncher
import com.jox3.iptvexo.tv.data.Channel
import com.jox3.iptvexo.tv.data.EpgItem
import com.jox3.iptvexo.tv.data.Reminders
import com.jox3.iptvexo.tv.data.TvRepo
import com.jox3.iptvexo.tv.player.LivePlayback
import com.jox3.iptvexo.tv.ui.Jx
import com.jox3.iptvexo.tv.ui.RemoteImage

private const val HOUR = 3_600_000L
private const val DAY = 86_400_000L

/** Cuánto falta para que termine ("quedan 1 h 32" / "quedan 25 min"). */
internal fun leftText(end: Long, now: Long = System.currentTimeMillis()): String {
    val m = ((end - now) / 60_000L).coerceAtLeast(0)
    return if (m >= 60) "quedan ${m / 60} h ${m % 60}" else "quedan $m min"
}

/**
 * Guía en mini grilla (como TiviMate): los canales de la categoría que se está viendo, con sus
 * programas en una línea de tiempo y una raya roja en la hora actual. Ocupa la parte de abajo y
 * el video sigue arriba. Tocar lo que dan ahora cambia de canal; lo que viene, pone un aviso; lo
 * que ya pasó (si el canal lo guarda), se ve desde el inicio.
 */
@Composable
fun MiniGuide(live: LivePlayback, repo: TvRepo, onDismiss: () -> Unit) {
    BackHandler(onBack = onDismiss)
    val ctx = LocalContext.current
    val none = remember { MutableInteractionSource() }
    val channels = live.channels
    val current = live.current
    val now = System.currentTimeMillis()
    // Ventana de 2 h 30 que empieza en la media hora anterior; se mueve de a 1 hora
    val base = remember { now - now % (HOUR / 2) }
    var shift by remember { mutableIntStateOf(0) }
    val from = base + shift * HOUR
    val span = HOUR * 5 / 2
    @Suppress("UNUSED_VARIABLE") val rv = Reminders.version.intValue

    Box(Modifier.fillMaxSize().clickable(interactionSource = none, indication = null, onClick = onDismiss)) {
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.64f)
                .background(Color(0xE6080C12)).border(1.dp, Color(0x1AFFFFFF))
                .clickable(interactionSource = none, indication = null) { }
                .padding(start = 12.dp, end = 12.dp, top = 8.dp),
        ) {
            // Encabezado: categoría, aviso de uso, mover la hora y cerrar
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(live.group.ifBlank { "Canales" }, style = PType.Label, color = Jx.Text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false))
                Text("Toca un programa: ahora = cambiar · luego = avisar", style = PType.Tiny, color = Jx.Muted, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                GuideChip("◀ Antes", enabled = shift > -2) { shift-- }
                GuideChip(if (shift == 0) "Ahora" else "Volver a ahora", enabled = shift != 0) { shift = 0 }
                GuideChip("Después ▶", enabled = shift < 24) { shift++ }
                GlassIcon(R.drawable.ic_close, "Cerrar guía", size = 32.dp, onClick = onDismiss)
            }
            BoxWithConstraints(Modifier.fillMaxSize().padding(top = 6.dp)) {
                val nameW = 118.dp
                val gridW = maxWidth - nameW - 6.dp
                fun x(t: Long) = gridW * ((t - from).toFloat() / span)
                Column(Modifier.fillMaxSize()) {
                    // Horas
                    Box(Modifier.fillMaxWidth().height(16.dp)) {
                        var t = from
                        while (t < from + span) {
                            Text(clock(t), style = PType.Tiny, color = Jx.Muted, modifier = Modifier.offset(x = nameW + 6.dp + x(t)))
                            t += HOUR / 2
                        }
                    }
                    val start = channels.indexOfFirst { it.id == current?.id }.coerceAtLeast(0)
                    val state = rememberLazyListState(initialFirstVisibleItemIndex = (start - 1).coerceAtLeast(0))
                    Box(Modifier.fillMaxSize()) {
                        LazyColumn(state = state, contentPadding = PaddingValues(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            itemsIndexed(channels, key = { _, c -> c.id }) { _, c ->
                                GuideRow(c, repo, playing = c.id == current?.id, from = from, span = span, nameW = nameW, gridW = gridW, now = now,
                                    onTap = { p ->
                                        when {
                                            now in p.start until p.end -> { live.play(c, channels, live.group); onDismiss() }
                                            p.start > now -> Reminders.toggleWithToast(ctx, repo.api.account, c, p)
                                            repo.canCatchup(c, p) -> { PlayerLauncher.current?.playCatchup(c, p); onDismiss() }
                                        }
                                    },
                                    onChannel = { live.play(c, channels, live.group); onDismiss() })
                            }
                        }
                        // Raya roja: la hora actual
                        if (now in from until from + span) Box(Modifier.offset(x = nameW + 6.dp + x(now)).width(2.dp).fillMaxHeight()
                            .background(Jx.Live))
                    }
                }
            }
        }
    }
}

@Composable
private fun GuideChip(label: String, enabled: Boolean, onClick: () -> Unit) {
    Text(label, style = PType.Tiny, color = if (enabled) Jx.Text else Jx.Faint, maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(Color(0x14FFFFFF))
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp))
}

@Composable
private fun GuideRow(c: Channel, repo: TvRepo, playing: Boolean, from: Long, span: Long, nameW: androidx.compose.ui.unit.Dp,
                     gridW: androidx.compose.ui.unit.Dp, now: Long, onTap: (EpgItem) -> Unit, onChannel: () -> Unit) {
    val ctx = LocalContext.current
    val version by repo.epgVersion
    val epg by produceState(repo.cachedEpg(c), c.id, version) { value = runCatching { repo.epg(c) }.getOrNull() ?: value }
    fun x(t: Long) = gridW * ((t - from).toFloat() / span)
    Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.width(nameW).fillMaxHeight().clip(RoundedCornerShape(8.dp))
            .background(if (playing) Color(0x2622C3EE) else Color.Transparent).clickable(onClick = onChannel).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            RemoteImage(c.logo, c.name, Modifier.size(width = 30.dp, height = 22.dp), scale = ContentScale.Fit)
            Text(c.name, style = PType.Tiny, color = if (playing) Jx.Accent else Jx.Text, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(6.dp))
        Box(Modifier.width(gridW).fillMaxHeight()) {
            val list = epg.orEmpty().filter { it.end > from && it.start < from + span }
            if (epg != null && list.isEmpty()) Text("Sin guía", style = PType.Tiny, color = Jx.Faint,
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp))
            list.forEach { p ->
                val s = maxOf(p.start, from); val e = minOf(p.end, from + span)
                val isNow = now in p.start until p.end
                val rem = p.start > now && Reminders.has(ctx, repo.api.account, c, p)
                Box(Modifier.offset(x = x(s)).width((x(e) - x(s) - 3.dp).coerceAtLeast(2.dp)).fillMaxHeight()
                    .clip(RoundedCornerShape(7.dp))
                    .background(when { isNow && playing -> Color(0x5522C3EE); isNow -> Color(0x2E22C3EE); p.end <= now -> Color(0x0AFFFFFF); else -> Color(0x14FFFFFF) })
                    .clickable { onTap(p) }.padding(horizontal = 6.dp),
                    contentAlignment = Alignment.CenterStart) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (rem) Text("🔔", style = PType.Tiny)
                        Text(p.label, style = PType.Tiny, color = if (p.end <= now) Jx.Faint else Jx.Text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/**
 * Panel del canal (botón "Info"): lo que dan ahora con su imagen, descripción, avance y "Desde el
 * inicio"; debajo, la programación de hoy o mañana con la campanita para que avise. Los datos
 * técnicos quedan al final, plegados.
 */
@Composable
fun ChannelPanel(live: LivePlayback, repo: TvRepo, ch: Channel, tech: List<Pair<String, String>>, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val version by repo.epgVersion
    val epg by produceState(repo.cachedEpg(ch), ch.id, version) { value = runCatching { repo.epg(ch) }.getOrNull() ?: value }
    var day by remember { mutableIntStateOf(0) }
    var showTech by remember { mutableStateOf(false) }
    var tick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    @Suppress("UNUSED_VARIABLE") val rv = Reminders.version.intValue
    val now = tick
    val list = epg.orEmpty()
    val cur = repo.nowPlaying(list)
    val today0 = run { val c = java.util.Calendar.getInstance(); c.timeInMillis = now
        c.set(java.util.Calendar.HOUR_OF_DAY, 0); c.set(java.util.Calendar.MINUTE, 0); c.set(java.util.Calendar.SECOND, 0); c.set(java.util.Calendar.MILLISECOND, 0); c.timeInMillis }
    val dayFrom = today0 + day * DAY
    val shown = list.filter { it.start < dayFrom + DAY && it.end > dayFrom && it != cur && (it.end > now || ch.archiveDays > 0) }
    PlayerSheet(onDismiss) {
        LazyColumn(contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    RemoteImage(ch.logo, ch.name, Modifier.size(width = 46.dp, height = 32.dp).clip(RoundedCornerShape(8.dp))
                        .background(Color(0x22FFFFFF)).padding(3.dp), scale = ContentScale.Fit)
                    Column(Modifier.weight(1f)) {
                        Text(ch.name, style = PType.H2, color = Jx.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (live.group.isNotBlank()) Text(live.group, style = PType.Tiny, color = Jx.Muted, maxLines = 1)
                    }
                }
            }
            // Ahora
            if (cur != null) item {
                Column(Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(14.dp)).background(Color(0x1A22C3EE))
                    .border(1.dp, Color(0x7322C3EE), RoundedCornerShape(14.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Ahora · ${clock(cur.start)}–${clock(cur.end)}", style = PType.Tiny, color = Jx.Accent)
                        Spacer(Modifier.weight(1f))
                        Text(leftText(cur.end, now), style = PType.Tiny, color = Jx.Muted)
                    }
                    Text(cur.label, style = PType.Label, color = Jx.Text)
                    if (cur.meta.isNotBlank()) Text(cur.meta, style = PType.Tiny, color = Jx.Accent)
                    if (cur.icon.isNotBlank()) RemoteImage(cur.icon, cur.cleanTitle, Modifier.width(200.dp).height(112.dp).clip(RoundedCornerShape(10.dp)))
                    if (cur.description.isNotBlank()) Text(cur.description, style = PType.Small, color = Jx.TextSoft)
                    Box(Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x33FFFFFF))) {
                        Box(Modifier.fillMaxHeight().fillMaxWidth(cur.progress()).background(Jx.Accent))
                    }
                    if (repo.canCatchup(ch, cur)) Row(Modifier.clip(RoundedCornerShape(10.dp)).background(Color(0x22FFFFFF))
                        .clickable { PlayerLauncher.current?.playCatchup(ch, cur); onDismiss() }.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(painterResource(R.drawable.ic_rew10), null, Modifier.size(16.dp), tint = Jx.Text)
                        Text("Ver desde el inicio", style = PType.Small, color = Jx.Text)
                    }
                }
            } else if (epg != null) item {
                Text("Este canal no tiene guía.", style = PType.Small, color = Jx.Muted, modifier = Modifier.padding(vertical = 8.dp))
            }
            // Hoy / Mañana
            if (list.isNotEmpty()) item {
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Programación", style = PType.Label, color = Jx.Text, modifier = Modifier.weight(1f))
                    listOf("Hoy", "Mañana").forEachIndexed { i, l ->
                        Text(l, style = PType.Tiny, color = if (day == i) Jx.Accent else Jx.Muted,
                            modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(if (day == i) Color(0x2E22C3EE) else Color(0x14FFFFFF))
                                .clickable { day = i; tick = System.currentTimeMillis() }.padding(horizontal = 12.dp, vertical = 5.dp))
                    }
                }
            }
            items(shown) { p ->
                val future = p.start > now
                val canCu = !future && repo.canCatchup(ch, p)
                val rem = future && Reminders.has(ctx, repo.api.account, ch, p)
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .clickable(enabled = future || canCu) {
                        if (future) Reminders.toggleWithToast(ctx, repo.api.account, ch, p)
                        else { PlayerLauncher.current?.playCatchup(ch, p); onDismiss() }
                    }.padding(horizontal = 6.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(clock(p.start), style = PType.Tiny, color = if (future) Jx.TextSoft else Jx.Faint, modifier = Modifier.width(52.dp))
                    Column(Modifier.weight(1f)) {
                        Text(p.label, style = PType.Small, color = if (future) Jx.Text else Jx.Faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (canCu) Text("Toca para verlo", style = PType.Tiny, color = Jx.Accent)
                    }
                    if (future) Text(if (rem) "🔔" else "🔕", style = PType.Small, color = if (rem) Jx.Gold else Jx.Faint)
                }
            }
            if (list.isNotEmpty() && shown.isEmpty()) item {
                Text(if (day == 0) "No hay más programas hoy." else "Todavía no hay guía de mañana.", style = PType.Small, color = Jx.Muted)
            }
            // Datos técnicos (plegados)
            if (tech.isNotEmpty()) item {
                Text(if (showTech) "▾ Datos técnicos" else "▸ Datos técnicos", style = PType.Small, color = Jx.Muted,
                    modifier = Modifier.padding(top = 10.dp).clickable { showTech = !showTech }.padding(vertical = 6.dp))
                if (showTech) Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    tech.forEach { (k, v) ->
                        Row { Text(k, style = PType.Tiny, color = Jx.Muted, modifier = Modifier.width(110.dp)); Text(v, style = PType.Tiny, color = Jx.TextSoft) }
                    }
                }
            }
        }
    }
}
