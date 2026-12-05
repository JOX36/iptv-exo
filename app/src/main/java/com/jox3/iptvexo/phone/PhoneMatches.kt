package com.jox3.iptvexo.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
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
import com.jox3.iptvexo.tv.ui.Jx
import com.jox3.iptvexo.tv.ui.RemoteImage
import kotlinx.coroutines.delay
import java.util.Locale

private val Neon = Color(0xFF00E5FF)
private val Red = Color(0xFFFF2D55)

/** ⚽ Partidos de hoy en el celular (JOX3 En Vivo). */
@Composable
fun PhoneMatches(repo: TvRepo, onPlay: (List<Channel>, Int) -> Unit) {
    val list by Matches.today
    val status by Matches.status
    var note by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { while (true) { runCatching { Matches.load() }; delay(Matches.refreshEvery()) } }
    if (list.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(status.ifBlank { "Buscando los partidos de hoy…" }, style = PType.Body, color = Jx.Muted, textAlign = TextAlign.Center)
        }
        return
    }
    val ordered = list.sortedWith(compareBy<Matches.Match> { if (it.live) 0 else if (it.over) 2 else 1 }.thenBy { it.start })
    val byLeague = ordered.groupBy { it.league }.toList()
        .sortedBy { (l, ms) -> (if (ms.any { it.live }) 0 else 1000) + Matches.LEAGUES.indexOf(l) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item(key = "title") {
            Text("Partidos de hoy", style = PType.Hero, color = Jx.Text)
            if (note.isNotBlank()) Text(note, style = PType.Small, color = Jx.Gold, modifier = Modifier.padding(top = 4.dp))
        }
        val (main, more) = byLeague.partition { !it.first.extra }
        val open: (Matches.Match, Matches.Found) -> Unit = { m, f ->
            if (m.over) note = "${m.home.short} vs ${m.away.short} ya terminó (${m.scoreText})."
            else if (f.channels.isEmpty()) note = "No encontré el canal de ${m.home.short} vs ${m.away.short} en tus listas."
            else { note = ""; onPlay(f.channels, 0) }
        }
        for ((league, ms) in main) {
            item(key = "h" + league.slug) {
                Text(league.name.uppercase(Locale("es")), style = PType.Eyebrow, color = Neon, modifier = Modifier.padding(top = 8.dp))
            }
            items(ms, key = { "m" + it.id }) { m -> MatchCard(m, repo, false) { f -> open(m, f) } }
        }
        if (more.isNotEmpty()) item(key = "more") {
            Text("Más resultados", style = PType.H1, color = Jx.Text, modifier = Modifier.padding(top = 18.dp))
        }
        for ((league, ms) in more) {
            item(key = "h" + league.slug) {
                Text(league.name.uppercase(Locale("es")), style = PType.Eyebrow, color = Jx.Muted, modifier = Modifier.padding(top = 6.dp))
            }
            items(ms, key = { "m" + it.id }) { m -> MatchCard(m, repo, true) { f -> open(m, f) } }
        }
    }
}

@Composable
private fun MatchCard(m: Matches.Match, repo: TvRepo, compact: Boolean, onOpen: (Matches.Found) -> Unit) {
    val found by produceState(remember(m.id) { Matches.peek(repo, m) }, m.id, repo.api.account.key) {
        value = runCatching { Matches.channelsFor(repo, m) }.getOrDefault(Matches.Found.NONE)
    }
    val chans = found?.channels
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (m.live) Color(0xFF0E1C26) else Jx.Surface)
            .clickable { onOpen(found ?: Matches.Found.NONE) }.padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (m.live) Text(m.whenText(), style = PType.Tiny, color = Color.White,
                modifier = Modifier.background(Red, RoundedCornerShape(5.dp)).padding(horizontal = 6.dp, vertical = 2.dp))
            else Text(m.whenText(), style = PType.Tiny, color = if (m.over) Jx.Faint else Neon)
        }
        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(m.home.short, style = PType.Label, color = if (m.over) Jx.Muted else Jx.Text, textAlign = TextAlign.End,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(6.dp))
            RemoteImage(m.home.logo, m.home.short, Modifier.size(24.dp), scale = ContentScale.Fit, showInitials = false)
            Text(m.scoreText, style = PType.H1, color = if (m.live) Jx.Text else Jx.Muted,
                textAlign = TextAlign.Center, modifier = Modifier.widthIn(min = 72.dp))
            RemoteImage(m.away.logo, m.away.short, Modifier.size(24.dp), scale = ContentScale.Fit, showInitials = false)
            Spacer(Modifier.width(6.dp))
            Text(m.away.short, style = PType.Label, color = if (m.over) Jx.Muted else Jx.Text,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
        val c = chans
        val line = when {
            m.over -> "Terminó"
            c == null -> "Buscando el canal en tus listas…"
            c.isEmpty() && found?.tvNames?.isNotEmpty() == true -> "📺 Lo pasa " + found!!.tvNames.joinToString(", ") + " · no está en tus listas"
            c.isEmpty() -> "No aparece en tus listas" + (m.broadcasts.firstOrNull()?.let { " · lo pasa $it" } ?: "")
            found?.sure == true && found!!.tvNames.isNotEmpty() -> "📺 " + found!!.tvNames.first() + " · en tus listas: " + c.first().name + (if (c.size > 1) " · ${c.size} opciones" else "")
            found?.sure == true -> "En tus listas: " + c.first().name + (if (c.size > 1) " · ${c.size} opciones" else "")
            else -> "No está en la guía · posibles: " + c.take(2).joinToString(", ") { it.name } + (if (c.size > 2) " y ${c.size - 2} más" else "")
        }
        val quiet = compact && c.isNullOrEmpty() && found?.tvNames.isNullOrEmpty()
        if (!quiet) Text(line, style = PType.Small, color = if (c.isNullOrEmpty()) Jx.Faint else if (found?.sure == true) Color(0xFF9FE1CB) else Jx.Gold,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
        if (m.live && m.lastGoal.isNotBlank())
            Text("⚽ " + m.lastGoal, style = PType.Small, color = Jx.Gold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
