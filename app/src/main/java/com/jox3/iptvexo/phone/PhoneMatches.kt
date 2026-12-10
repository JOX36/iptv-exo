package com.jox3.iptvexo.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jox3.iptvexo.tv.data.Channel
import com.jox3.iptvexo.tv.data.Matches
import com.jox3.iptvexo.tv.data.TvRepo
import com.jox3.iptvexo.tv.player.LivePlayback
import com.jox3.iptvexo.tv.ui.Jx
import com.jox3.iptvexo.tv.ui.RemoteImage
import kotlinx.coroutines.delay

private val Neon = Color(0xFF00E5FF)
private val Red = Color(0xFFFF2D55)
private val Card = Color(0xFF0E1A26)

/** Lo que se está viendo desde Partidos (para mostrar sus opciones de canal). */
private object MatchMemory { var matchId: String? = null }

/**
 * ⚽ Partidos de hoy en el celular (JOX3 En Vivo):
 *  arriba se ve el partido elegido (media pantalla) con sus opciones de canal como botones;
 *  debajo: EN JUEGO (tarjetas grandes), MÁS TARDE (por hora) y RESULTADOS.
 */
@Composable
fun PhoneMatches(repo: TvRepo, live: LivePlayback, onFullscreen: () -> Unit) {
    val list by Matches.today
    val status by Matches.status
    var note by remember { mutableStateOf("") }
    var watching by remember { mutableStateOf(MatchMemory.matchId) }
    LaunchedEffect(Unit) { while (true) { runCatching { Matches.load() }; delay(Matches.refreshEvery()) } }

    fun watch(m: Matches.Match, f: Matches.Found, i: Int = 0) {
        if (m.over) { note = "${m.home.short} vs ${m.away.short} ya terminó (${m.scoreText})."; return }
        if (f.channels.isEmpty()) { note = "No encontré el canal de ${m.home.short} vs ${m.away.short} en tus listas."; return }
        note = ""; watching = m.id; MatchMemory.matchId = m.id
        live.play(f.channels[i], f.channels, "⚽ ${m.home.short} vs ${m.away.short}")
    }

    Column(Modifier.fillMaxSize()) {
        // ── Arriba: el partido que se está viendo + sus opciones de canal ──
        val cur = live.current
        if (cur != null) {
            LiveVideo(live, fullscreen = false, onFullscreen = onFullscreen, onBack = {},
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f), repo = repo)
            val wm = list.firstOrNull { it.id == watching }
            if (wm != null) {
                val f by produceState(Matches.peek(repo, wm), wm.id) { value = runCatching { Matches.channelsFor(repo, wm) }.getOrNull() }
                val chans = f?.channels.orEmpty()
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${wm.home.short} ${wm.scoreText} ${wm.away.short}", style = PType.H2, color = Jx.Text, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text(wm.whenText(), style = PType.Label, color = if (wm.live) Red else Jx.Muted)
                }
                if (chans.size > 1) LazyRow(contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(chans, key = { it.id }) { c ->
                        val on = c.id == cur.id
                        Text(c.name, style = PType.Label, color = if (on) Color(0xFF04121A) else Jx.Text, maxLines = 1,
                            modifier = Modifier.clip(RoundedCornerShape(18.dp)).background(if (on) Neon else Card)
                                .clickable { live.play(c, chans, "⚽ ${wm.home.short} vs ${wm.away.short}") }
                                .padding(horizontal = 14.dp, vertical = 8.dp))
                    }
                }
            }
        }

        if (list.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(status.ifBlank { "Buscando los partidos de hoy…" }, style = PType.Body, color = Jx.Muted, textAlign = TextAlign.Center)
            }
            return@Column
        }
        val inPlay = list.filter { it.live }.sortedBy { it.league.extra }
        val later = list.filter { it.state == "pre" }.sortedBy { it.start }
        val done = list.filter { it.over }.sortedByDescending { it.start }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (cur == null) item(key = "title") { Text("Partidos de hoy", style = PType.Hero, color = Jx.Text) }
            if (note.isNotBlank()) item(key = "note") { Text(note, style = PType.Small, color = Jx.Gold) }
            if (inPlay.isNotEmpty()) {
                item(key = "h_live") { Section("● EN JUEGO", Red) }
                item(key = "live_row") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(inPlay, key = { "l" + it.id }) { m -> LiveCard(repo, m, m.id == watching) { f -> watch(m, f) } }
                    }
                }
            }
            if (later.isNotEmpty()) {
                item(key = "h_later") { Section("MÁS TARDE", Neon) }
                items(later, key = { "p" + it.id }) { m -> RowCard(repo, m) { f -> watch(m, f) } }
            }
            if (done.isNotEmpty()) {
                item(key = "h_done") { Section("RESULTADOS", Jx.Muted) }
                items(done, key = { "d" + it.id }) { m -> DoneRow(m) }
            }
        }
    }
}

@Composable
private fun Section(t: String, c: Color) = Text(t, style = PType.Eyebrow, color = c, modifier = Modifier.padding(top = 8.dp))

@Composable
private fun found(repo: TvRepo, m: Matches.Match): Matches.Found? {
    val f by produceState(remember(m.id) { Matches.peek(repo, m) }, m.id, repo.api.account.key) {
        value = runCatching { Matches.channelsFor(repo, m) }.getOrDefault(Matches.Found.NONE)
    }
    return f
}

private fun channelLine(m: Matches.Match, f: Matches.Found?): String {
    val c = f?.channels
    return when {
        c == null -> "Buscando el canal…"
        c.isEmpty() && f!!.tvNames.isNotEmpty() -> "📺 " + f.tvNames.first() + " · no está en tus listas"
        c.isEmpty() -> m.broadcasts.firstOrNull()?.let { "Lo pasa $it" } ?: "Sin canal en tus listas"
        else -> "📺 " + (f!!.tvNames.firstOrNull() ?: c.first().name) + if (c.size > 1) " · ${c.size} opciones" else ""
    }
}

/** Tarjeta grande de un partido en juego, con su botón "Ver". */
@Composable
private fun LiveCard(repo: TvRepo, m: Matches.Match, watching: Boolean, onWatch: (Matches.Found) -> Unit) {
    val f = found(repo, m)
    Column(Modifier.width(210.dp).clip(RoundedCornerShape(16.dp)).background(Card)
        .border(if (watching) 2.dp else 1.dp, if (watching) Neon else Color(0x2200E5FF), RoundedCornerShape(16.dp))
        .clickable { onWatch(f ?: Matches.Found.NONE) }.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("${m.whenText()} · ${m.league.name}", style = PType.Tiny, color = Red, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Team(m.home, Modifier.weight(1f))
            Text(m.scoreText, style = PType.Hero, color = Jx.Text, modifier = Modifier.padding(horizontal = 6.dp))
            Team(m.away, Modifier.weight(1f))
        }
        Text(channelLine(m, f), style = PType.Small, color = if (f?.channels.isNullOrEmpty()) Jx.Faint else Color(0xFF9FE1CB),
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(if (watching) "Viendo" else "▶ Ver", style = PType.Label, color = Color(0xFF04121A), textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(if (f?.channels.isNullOrEmpty()) Jx.Muted else Neon)
                .padding(vertical = 7.dp))
    }
}

@Composable
private fun Team(t: Matches.Team, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        RemoteImage(t.logo, t.short, Modifier.size(34.dp), scale = ContentScale.Fit, showInitials = false)
        Text(t.abbr.ifBlank { t.short }, style = PType.Label, color = Jx.TextSoft, maxLines = 1)
    }
}

/** Partido por empezar: hora, equipos y canal. */
@Composable
private fun RowCard(repo: TvRepo, m: Matches.Match, onWatch: (Matches.Found) -> Unit) {
    val f = found(repo, m)
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Card).clickable { onWatch(f ?: Matches.Found.NONE) }
        .padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(m.whenText(), style = PType.Label, color = Neon, modifier = Modifier.widthIn(min = 64.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                RemoteImage(m.home.logo, m.home.short, Modifier.size(20.dp), scale = ContentScale.Fit, showInitials = false)
                Text("${m.home.short} vs ${m.away.short}", style = PType.Label, color = Jx.Text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false))
                RemoteImage(m.away.logo, m.away.short, Modifier.size(20.dp), scale = ContentScale.Fit, showInitials = false)
            }
            Text(m.league.name + " · " + channelLine(m, f), style = PType.Small, color = Jx.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun DoneRow(m: Matches.Match) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Final", style = PType.Small, color = Jx.Faint, modifier = Modifier.widthIn(min = 52.dp))
        Text("${m.home.short} ${m.scoreText} ${m.away.short}", style = PType.Label, color = Jx.TextSoft, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(6.dp))
        Text(m.league.name, style = PType.Tiny, color = Jx.Faint, maxLines = 1)
    }
}
