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
import com.jox3.iptvexo.tv.player.Failover
import com.jox3.iptvexo.tv.player.Stability
import com.jox3.iptvexo.tv.data.AccountStore
import com.jox3.iptvexo.tv.data.ServerHub
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.fillMaxHeight
import com.jox3.iptvexo.tv.ui.Jx
import com.jox3.iptvexo.tv.ui.RemoteImage
import kotlinx.coroutines.delay

private val Neon = Color(0xFF00E5FF)
private val Red = Color(0xFFFF2D55)
private val Card = Color(0xFF0E1A26)

/**
 * ⚽ Partidos de hoy en el celular (JOX3 En Vivo):
 *  EN JUEGO (tarjetas grandes), MÁS TARDE (por hora) y RESULTADOS.
 *  Al tocar un partido se abren sus opciones de canal (servidor, calidad, si la guía lo confirma
 *  y cuál es la recomendada); al elegir una se ve en el reproductor de En vivo.
 */
@Composable
fun PhoneMatches(repo: TvRepo, onSearch: (String) -> Unit, onPlay: (List<Channel>, Int, String) -> Unit) {
    val list by Matches.today
    val status by Matches.status
    var note by remember { mutableStateOf("") }
    var open by remember { mutableStateOf<Matches.Match?>(null) }
    LaunchedEffect(Unit) { while (true) { runCatching { Matches.load() }; delay(Matches.refreshEvery()) } }

    fun pick(m: Matches.Match) {
        if (m.over) { note = "${m.home.short} vs ${m.away.short} ya terminó (${m.scoreText})."; return }
        note = ""; open = m
    }

    open?.let { m ->
        MatchOptionsSheet(repo, m, onDismiss = { open = null }, onSearch = { open = null; onSearch(it) }) { chans, i ->
            open = null
            onPlay(chans, i, "⚽ ${m.home.short} vs ${m.away.short}")
        }
    }

    Column(Modifier.fillMaxSize()) {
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
            item(key = "title") {
                Column {
                    Text("Partidos de hoy", style = PType.Hero, color = Jx.Text)
                    Text("Toca un partido para ver en qué canales lo puedes ver", style = PType.Small, color = Jx.Muted)
                }
            }
            if (note.isNotBlank()) item(key = "note") { Text(note, style = PType.Small, color = Jx.Gold) }
            if (inPlay.isNotEmpty()) {
                item(key = "h_live") { Section("● EN JUEGO", Red) }
                item(key = "live_row") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(inPlay, key = { "l" + it.id }) { m -> LiveCard(repo, m) { pick(m) } }
                    }
                }
            }
            if (later.isNotEmpty()) {
                item(key = "h_later") { Section("MÁS TARDE", Neon) }
                items(later, key = { "p" + it.id }) { m -> RowCard(repo, m) { pick(m) } }
            }
            if (done.isNotEmpty()) {
                item(key = "h_done") { Section("RESULTADOS", Jx.Muted) }
                items(done, key = { "d" + it.id }) { m -> DoneRow(m) }
            }
        }
    }
}

/** Una opción de canal para el partido. */
private class Option(
    val channel: Channel,
    val server: String,
    val letter: String,
    val quality: String,
    val why: String,
    val confirmed: Boolean,
    val mine: Boolean,
)

private fun whyRank(w: String) = when {
    w.startsWith("La guía") -> 0
    w.endsWith("Colombia") -> 1
    w.startsWith("Programación") -> 2
    else -> 3
}

/** Hoja con todas las opciones de canal de un partido; la mejor sale marcada como Recomendada. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun MatchOptionsSheet(repo: TvRepo, m: Matches.Match, onDismiss: () -> Unit, onSearch: (String) -> Unit, onPick: (List<Channel>, Int) -> Unit) {
    val ctx = LocalContext.current
    val f = found(repo, m)
    val me = repo.api.account
    val accounts = remember { runCatching { AccountStore(ctx).shown() }.getOrDefault(emptyList()) }
    val all = remember(accounts) { if (accounts.none { it.key == me.key }) listOf(me) + accounts else accounts }
    // Opciones de tu servidor, ordenadas: la guía lo confirma → programación de Colombia → otros países; luego la más estable
    val mine = remember(f) {
        val chans = f?.channels.orEmpty()
        chans.map { c ->
            Option(c, ServerHub.name(all, me), ServerHub.letter(all, me), ServerHub.tagOf(c.name),
                f!!.why[c.id] ?: if (f.sure) "Programación de TV" else "Suele pasar esta liga", c.id in f.confirmed, true)
        }.sortedWith(compareBy<Option>({ if (it.confirmed) 0 else 1 }, { whyRank(it.why) })
            .thenByDescending { runCatching { Stability.score(ctx, me, it.channel.id, it.channel.name) }.getOrDefault(60) })
    }
    // El mismo canal en tus otros servidores (por si el tuyo falla)
    val others by produceState<List<Option>?>(null, mine) {
        if (mine.isEmpty() || all.size < 2) { value = emptyList(); return@produceState }
        val skip = mine.map { me.key + "|" + it.channel.id }.toMutableSet()
        val out = ArrayList<Option>()
        for (o in mine.take(3)) {
            val alts = runCatching { Failover.candidates(ctx, repo, o.channel, skip) }.getOrDefault(emptyList())
                .filter { it.account.key != me.key }.take(3)
            for (a in alts) {
                skip += a.key
                out += Option(Failover.externalChannel(a, o.channel.logo, o.channel.categoryId), ServerHub.name(all, a.account),
                    ServerHub.letter(all, a.account), a.tag, "Mismo canal (${o.channel.name})", o.confirmed, false)
            }
            value = out.toList()
            if (out.size >= 8) break
        }
        value = out.toList()
    }
    val options = mine + others.orEmpty()
    // Qué canales lo pasan en cada país (Colombia, México, Estados Unidos…)
    val tv = remember(f, m.id) { if (f == null) emptyList() else runCatching { Matches.tvByCountry(m) }.getOrDefault(emptyList()) }
    val play = { i: Int -> onPick(options.map { it.channel }, i) }

    androidx.compose.material3.ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Jx.Surface,
        sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(0.9f), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item(key = "head") {
                Column(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("${m.whenText()} · ${m.league.name}", style = PType.Small, color = if (m.live) Red else Neon,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                        Team(m.home, Modifier.weight(1f))
                        Text(if (m.live) m.scoreText else "vs", style = PType.Hero, color = Jx.Text, modifier = Modifier.padding(horizontal = 10.dp))
                        Team(m.away, Modifier.weight(1f))
                    }
                }
            }
            if (tv.isNotEmpty() && mine.isNotEmpty()) item(key = "tv_hint") {
                Text("Tus opciones salen de esta programación. ¿No está? Toca un canal para buscarlo.", style = PType.Small, color = Jx.Faint)
            }
            when {
                f == null -> item(key = "wait") { Text("Buscando en tus listas…", style = PType.Body, color = Jx.Muted) }
                mine.isEmpty() -> item(key = "none") {
                    Text(if (tv.isEmpty()) "No encontré qué canal lo pasa ni este partido en tus listas."
                        else "No reconocí esos canales en tus listas. Toca uno para buscarlo tú:",
                        style = PType.Body, color = Jx.Muted)
                }
                else -> {
                    item(key = "h_mine") { Section("EN TU SERVIDOR · ${mine.first().server}", Neon) }
                    items(mine.size, key = { "m" + mine[it].channel.id }) { i ->
                        OptionRow(mine[i], recommended = i == 0) { play(i) }
                    }
                    val o = others
                    if (o == null) item(key = "o_wait") {
                        Text("Buscando en tus otros servidores…", style = PType.Small, color = Jx.Faint, modifier = Modifier.padding(top = 6.dp))
                    } else if (o.isNotEmpty()) {
                        item(key = "h_others") { Section("EN TUS OTROS SERVIDORES", Jx.Gold) }
                        items(o.size, key = { "o" + o[it].channel.id }) { i -> OptionRow(o[i], recommended = false) { play(mine.size + i) } }
                    }
                    if (!f.sure) item(key = "maybe") {
                        Text("Ninguna guía confirma el partido: estos canales suelen pasar esta liga. Si no es, usa ▲▼ en el reproductor para cambiar.",
                            style = PType.Small, color = Jx.Faint, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
            if (tv.isNotEmpty()) {
                item(key = "h_tv") { Section("📺 LO PASAN (toca para buscar)", Jx.TextSoft) }
                items(tv.size, key = { "tv" + it }) { i ->
                    val (country, names) = tv[i]
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(country, style = PType.Tiny, color = Jx.Muted)
                        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            names.forEach { n ->
                                val q = n.replace(Regex("\\s*\\(.*\\)"), "").trim()
                                Text("🔍 $q", style = PType.Label, color = Jx.Text, maxLines = 1,
                                    modifier = Modifier.clip(RoundedCornerShape(18.dp)).background(Card)
                                        .border(1.dp, Color(0x3300E5FF), RoundedCornerShape(18.dp))
                                        .clickable { onSearch(q) }.padding(horizontal = 12.dp, vertical = 7.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OptionRow(o: Option, recommended: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Card)
        .border(if (recommended) 2.dp else 1.dp, if (recommended) Jx.Gold else Color(0x2200E5FF), RoundedCornerShape(14.dp))
        .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(if (o.mine) Neon else Jx.Gold), contentAlignment = Alignment.Center) {
            Text(o.letter, style = PType.H2, color = Color(0xFF04121A))
        }
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            if (recommended) Text("★ RECOMENDADA", style = PType.Tiny, color = Jx.Gold)
            Text(o.channel.name, style = PType.Label, color = Jx.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("Servidor ${o.letter} · ${o.server}", style = PType.Tiny, color = Jx.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text((if (o.confirmed) "✓ " else "") + o.why, style = PType.Tiny, color = if (o.confirmed) Color(0xFF7CE0A3) else Jx.Faint,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (o.quality.isNotBlank()) Text(o.quality.substringBefore(" · "), style = PType.Tiny, color = Jx.Text,
            modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(Jx.Line).padding(horizontal = 7.dp, vertical = 3.dp))
        Text("  ▶", style = PType.H2, color = if (recommended) Jx.Gold else Neon)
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
private fun LiveCard(repo: TvRepo, m: Matches.Match, onWatch: () -> Unit) {
    val watching = false
    val f = found(repo, m)
    Column(Modifier.width(210.dp).clip(RoundedCornerShape(16.dp)).background(Card)
        .border(if (watching) 2.dp else 1.dp, if (watching) Neon else Color(0x2200E5FF), RoundedCornerShape(16.dp))
        .clickable { onWatch() }.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("${m.whenText()} · ${m.league.name}", style = PType.Tiny, color = Red, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Team(m.home, Modifier.weight(1f))
            Text(m.scoreText, style = PType.Hero, color = Jx.Text, modifier = Modifier.padding(horizontal = 6.dp))
            Team(m.away, Modifier.weight(1f))
        }
        Text(channelLine(m, f), style = PType.Small, color = if (f?.channels.isNullOrEmpty()) Jx.Faint else Color(0xFF9FE1CB),
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(if (f?.channels.isNullOrEmpty()) "Ver detalles" else "▶ Ver opciones", style = PType.Label, color = Color(0xFF04121A), textAlign = TextAlign.Center,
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
private fun RowCard(repo: TvRepo, m: Matches.Match, onWatch: () -> Unit) {
    val f = found(repo, m)
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Card).clickable { onWatch() }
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
