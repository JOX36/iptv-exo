package com.jox3.iptvexo.tv.screens

import androidx.compose.foundation.background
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.jox3.iptvexo.tv.data.Channel
import com.jox3.iptvexo.tv.data.Matches
import com.jox3.iptvexo.tv.data.TvRepo
import com.jox3.iptvexo.tv.player.LocalLive
import com.jox3.iptvexo.tv.ui.FocusSurface
import com.jox3.iptvexo.tv.ui.Jx
import com.jox3.iptvexo.tv.ui.RemoteImage
import com.jox3.iptvexo.tv.ui.Safe
import com.jox3.iptvexo.tv.ui.StatusBox
import com.jox3.iptvexo.tv.ui.Type
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Neon = Color(0xFF00E5FF)
private val Red = Color(0xFFFF2D55)

/** ⚽ Partidos de hoy (JOX3 En Vivo): OK sobre un partido lo pone en el canal de tus listas. */
@Composable
fun MatchesScreen(repo: TvRepo) {
    val player = LocalLive.current
    val list by Matches.today
    val status by Matches.status
    var note by remember { mutableStateOf("") }
    // Marcadores al día mientras se mira esta pantalla
    LaunchedEffect(Unit) {
        while (true) { runCatching { Matches.load() }; delay(Matches.refreshEvery()) }
    }
    if (list.isEmpty()) { StatusBox(status.ifBlank { "Buscando los partidos de hoy…" }); return }
    val ordered = list.sortedWith(compareBy<Matches.Match> { if (it.live) 0 else if (it.over) 2 else 1 }.thenBy { it.start })
    val byLeague = ordered.groupBy { it.league }.toList()
        .sortedBy { (l, ms) -> (if (ms.any { it.live }) 0 else 1000) + Matches.LEAGUES.indexOf(l) }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = Safe.H, end = Safe.H, top = Safe.V, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "title") {
            Row(verticalAlignment = Alignment.Bottom) {
                Text("Partidos de hoy", style = Type.H1, color = Jx.Text)
                Spacer(Modifier.width(14.dp))
                Text(SimpleDateFormat("EEEE d 'de' MMMM", Locale("es")).format(Date()).replaceFirstChar { it.uppercase() },
                    style = Type.Label, color = Jx.Muted, modifier = Modifier.padding(bottom = 4.dp))
            }
            if (note.isNotBlank()) Text(note, style = Type.Body, color = Jx.Gold, modifier = Modifier.padding(top = 6.dp))
        }
        val open: (Matches.Match, Matches.Found) -> Unit = { m, f ->
            if (m.over) note = "${m.home.short} vs ${m.away.short} ya terminó (${m.scoreText})."
            else if (f.channels.isEmpty()) note = "No encontré el canal de ${m.home.short} vs ${m.away.short} en tus listas. Búscalo en En vivo."
            else { note = ""; player.playFullscreen(f.channels, 0,
                (if (f.sure) "⚽ " else "⚽ Posibles · ") + "${m.home.short} vs ${m.away.short}") }
        }
        val (main, more) = byLeague.partition { !it.first.extra }
        for ((league, ms) in main) {
            item(key = "h" + league.slug) {
                Text(league.name.uppercase(Locale("es")), style = Type.Eyebrow, color = Neon, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp))
            }
            items(ms, key = { "m" + it.id }) { m -> MatchRow(repo, m, compact = false) { f -> open(m, f) } }
        }
        // Más resultados: otras ligas, aunque no estén en tus canales (filas más pequeñas)
        if (more.isNotEmpty()) item(key = "more") {
            Text("Más resultados", style = Type.H2, color = Jx.Text, modifier = Modifier.padding(top = 22.dp))
        }
        for ((league, ms) in more) {
            item(key = "h" + league.slug) {
                Text(league.name.uppercase(Locale("es")), style = Type.Eyebrow, color = Jx.Muted, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
            }
            items(ms, key = { "m" + it.id }) { m -> MatchRow(repo, m, compact = true) { f -> open(m, f) } }
        }
    }
}

@Composable
private fun MatchRow(repo: TvRepo, m: Matches.Match, compact: Boolean, onOpen: (Matches.Found) -> Unit) {
    // Lo que ya se sabía sale al instante; luego se confirma en segundo plano
    val found by produceState(remember(m.id) { Matches.peek(repo, m) }, m.id, repo.api.account.key) {
        value = runCatching { Matches.channelsFor(repo, m) }.getOrDefault(Matches.Found.NONE)
    }
    val chans = found?.channels
    FocusSurface(
        onClick = { onOpen(found ?: Matches.Found.NONE) },
        modifier = Modifier.fillMaxWidth(),
        container = if (m.live) Color(0xFF0E1C26) else Jx.Surface,
        focusedScale = 1.02f,
    ) {
        val teamStyle = if (compact) Type.Label else Type.H2
        val logo = if (compact) 22.dp else 28.dp
        Column(Modifier.padding(horizontal = 16.dp, vertical = if (compact) 6.dp else 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.widthIn(min = 74.dp)) {
                    if (m.live) Text(m.whenText(), style = Type.Label, color = Color.White,
                        modifier = Modifier.background(Red, RoundedCornerShape(5.dp)).padding(horizontal = 7.dp, vertical = 2.dp))
                    else Text(m.whenText(), style = Type.Label, color = if (m.over) Jx.Faint else Neon)
                }
                Text(m.home.short, style = teamStyle, color = if (m.over) Jx.Muted else Jx.Text, textAlign = TextAlign.End,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(10.dp))
                RemoteImage(m.home.logo, m.home.short, Modifier.size(logo), scale = ContentScale.Fit, showInitials = false)
                Text(m.scoreText, style = if (compact) Type.H2 else Type.H1, color = if (m.live) Jx.Text else Jx.Muted, textAlign = TextAlign.Center,
                    modifier = Modifier.widthIn(min = 92.dp))
                RemoteImage(m.away.logo, m.away.short, Modifier.size(logo), scale = ContentScale.Fit, showInitials = false)
                Spacer(Modifier.width(10.dp))
                Text(m.away.short, style = teamStyle, color = if (m.over) Jx.Muted else Jx.Text,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            }
            val sure = found?.sure == true
            val line = when {
                m.over -> "Terminó"
                chans == null -> "Buscando el canal en tus listas…"
                chans.isEmpty() && found?.tvNames?.isNotEmpty() == true -> "📺 Lo pasa " + found!!.tvNames.joinToString(", ") + " · no está en tus listas"
                chans.isEmpty() -> "No aparece en tus listas" + (m.broadcasts.firstOrNull()?.let { " · lo pasa $it" } ?: "")
                sure && found?.tvNames?.isNotEmpty() == true -> "📺 " + found!!.tvNames.first() + " · en tus listas: " + chans.first().name + (if (chans.size > 1) " · ${chans.size} opciones" else "")
                sure -> "En tus listas: " + chans.first().name + (if (chans.size > 1) " · ${chans.size} opciones" else "")
                else -> "No está en la guía · posibles: " + chans.take(2).joinToString(", ") { it.name } + (if (chans.size > 2) " y ${chans.size - 2} más" else "")
            }
            // En "Más resultados" solo se dice algo si lo pasan en Colombia o está en tus listas
            val quiet = compact && chans.isNullOrEmpty() && found?.tvNames.isNullOrEmpty()
            if (!quiet) Text(line, style = Type.Small, color = if (chans.isNullOrEmpty()) Jx.Faint else if (sure) Color(0xFF9FE1CB) else Jx.Gold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 74.dp, top = 3.dp))
            if (m.live && m.lastGoal.isNotBlank())
                Text("⚽ " + m.lastGoal, style = Type.Small, color = Jx.Gold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 74.dp, top = 2.dp))
        }
    }
}
