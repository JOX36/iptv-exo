package com.jox3.iptvexo.tv.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.runtime.key
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import com.jox3.iptvexo.tv.data.MatchOptions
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

/**
 * ⚽ Partidos de hoy. OK sobre un partido abre a la derecha sus opciones de canal (como en el
 * celular): la Recomendada, las demás de tu servidor, tus otros servidores y "📺 Lo pasan".
 * La lista sigue a la vista; Atrás cierra el panel y vuelve al partido.
 * [onSearch]: buscar un canal de "Lo pasan". [onSheet]: avisa si el panel está abierto (En Vivo ensancha).
 */
@Composable
fun MatchesScreen(repo: TvRepo, onSearch: ((String) -> Unit)? = null, onSheet: (Boolean) -> Unit = {}) {
    val player = LocalLive.current
    val list by Matches.today
    val status by Matches.status
    var note by remember { mutableStateOf("") }
    var sheet by remember { mutableStateOf<Matches.Match?>(null) }
    val rowReqs = remember { HashMap<String, FocusRequester>() }
    var backTo by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(sheet) { onSheet(sheet != null) }
    androidx.activity.compose.BackHandler(enabled = sheet != null) { backTo = sheet?.id; sheet = null }
    LaunchedEffect(backTo) {
        val id = backTo ?: return@LaunchedEffect
        delay(60); runCatching { rowReqs[id]?.requestFocus() }; backTo = null
    }
    // Marcadores al día mientras se mira esta pantalla
    LaunchedEffect(Unit) {
        while (true) { runCatching { Matches.load() }; delay(Matches.refreshEvery()) }
    }
    if (list.isEmpty()) { StatusBox(status.ifBlank { "Buscando los partidos de hoy…" }); return }
    val ordered = list.sortedWith(compareBy<Matches.Match> { if (it.live) 0 else if (it.over) 2 else 1 }.thenBy { it.start })
    val byLeague = ordered.groupBy { it.league }.toList()
        .sortedBy { (l, ms) -> (if (ms.any { it.live }) 0 else 1000) + Matches.LEAGUES.indexOf(l) }
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
    val panelW = (maxWidth * 0.42f).coerceIn(320.dp, 400.dp)
    Row(Modifier.fillMaxSize()) {
    LazyColumn(
        Modifier.weight(1f).fillMaxHeight(),
        contentPadding = PaddingValues(start = Safe.H, end = if (sheet != null) 16.dp else Safe.H, top = Safe.V, bottom = 32.dp),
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
        val open: (Matches.Match, Matches.Found) -> Unit = { m, _ ->
            if (m.over) note = "${m.home.short} vs ${m.away.short} ya terminó (${m.scoreText})."
            else { note = ""; sheet = m }
        }
        val (main, more) = byLeague.partition { !it.first.extra }
        for ((league, ms) in main) {
            item(key = "h" + league.slug) {
                Text(league.name.uppercase(Locale("es")), style = Type.Eyebrow, color = Neon, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp))
            }
            items(ms, key = { "m" + it.id }) { m ->
                MatchRow(repo, m, compact = false, selected = sheet?.id == m.id,
                    modifier = Modifier.focusRequester(rowReqs.getOrPut(m.id) { FocusRequester() })) { f -> open(m, f) }
            }
        }
        // Más resultados: otras ligas, aunque no estén en tus canales (filas más pequeñas)
        if (more.isNotEmpty()) item(key = "more") {
            Text("Más resultados", style = Type.H2, color = Jx.Text, modifier = Modifier.padding(top = 22.dp))
        }
        for ((league, ms) in more) {
            item(key = "h" + league.slug) {
                Text(league.name.uppercase(Locale("es")), style = Type.Eyebrow, color = Jx.Muted, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
            }
            items(ms, key = { "m" + it.id }) { m ->
                MatchRow(repo, m, compact = true, selected = sheet?.id == m.id,
                    modifier = Modifier.focusRequester(rowReqs.getOrPut(m.id) { FocusRequester() })) { f -> open(m, f) }
            }
        }
    }
    sheet?.let { m ->
        key(m.id) {
            MatchPanel(repo, m, Modifier.width(panelW).fillMaxHeight(),
                onSearch = onSearch?.let { s -> { q: String -> sheet = null; s(q) } }) { chans, i ->
                sheet = null
                player.playFullscreen(chans, i, "⚽ ${m.home.short} vs ${m.away.short}")
            }
        }
    }
    }
    }
}

@Composable
private fun MatchRow(repo: TvRepo, m: Matches.Match, compact: Boolean, selected: Boolean = false,
                     modifier: Modifier = Modifier, onOpen: (Matches.Found) -> Unit) {
    // Lo que ya se sabía sale al instante; luego se confirma en segundo plano
    val found by produceState(remember(m.id) { Matches.peek(repo, m) }, m.id, repo.api.account.key) {
        value = runCatching { Matches.channelsFor(repo, m) }.getOrDefault(Matches.Found.NONE)
    }
    val chans = found?.channels
    FocusSurface(
        onClick = { onOpen(found ?: Matches.Found.NONE) },
        modifier = modifier.fillMaxWidth()
            .then(if (selected) Modifier.border(2.dp, Neon, RoundedCornerShape(10.dp)) else Modifier),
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

// ───────────────────────── Panel de opciones del partido ─────────────────────────

/** Panel a la derecha con las opciones de canal del partido (las mismas que la hoja del celular). */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun MatchPanel(
    repo: TvRepo, m: Matches.Match, modifier: Modifier,
    onSearch: ((String) -> Unit)?, onPick: (List<Channel>, Int) -> Unit,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val found by produceState(remember(m.id) { Matches.peek(repo, m) }, m.id, repo.api.account.key) {
        value = runCatching { Matches.channelsFor(repo, m) }.getOrDefault(Matches.Found.NONE)
    }
    val f = found
    val me = repo.api.account
    val all = remember(me.key) { MatchOptions.accounts(ctx, me) }
    val mine = remember(f) { MatchOptions.mine(ctx, f, all, me) }
    val others by produceState<List<MatchOptions.Option>?>(null, mine) {
        value = MatchOptions.others(ctx, repo, mine, all, me) { value = it }
    }
    val options = mine + others.orEmpty()
    val tv = remember(f, m.id) { if (f == null) emptyList() else runCatching { Matches.tvByCountry(m) }.getOrDefault(emptyList()) }
    val play = { i: Int -> onPick(options.map { it.channel }, i) }

    // El foco entra al panel apenas se abre (en la Recomendada o, si no hay, en el primer canal de "Lo pasan")
    val first = remember { FocusRequester() }
    var focused by remember(m.id) { mutableStateOf(false) }
    LaunchedEffect(m.id, f != null, mine.isNotEmpty(), tv.isNotEmpty()) {
        if (focused || f == null) return@LaunchedEffect
        delay(80)
        if (runCatching { first.requestFocus() }.isSuccess) focused = true
    }

    LazyColumn(
        modifier.background(Color(0xF20B1520)).border(1.dp, Color(0x331B3A47)),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = Safe.V, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item(key = "head") {
            Column(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                Text("${m.whenText()} · ${m.league.name}".uppercase(Locale("es")), style = Type.Eyebrow,
                    color = if (m.live) Red else Neon, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                    RemoteImage(m.home.logo, m.home.short, Modifier.size(26.dp), scale = ContentScale.Fit, showInitials = false)
                    Text(m.home.short, style = Type.H2, color = Jx.Text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(start = 8.dp))
                    Text(if (m.live) m.scoreText else "vs", style = Type.H1, color = Jx.Text, modifier = Modifier.padding(horizontal = 8.dp))
                    Text(m.away.short, style = Type.H2, color = Jx.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End,
                        modifier = Modifier.weight(1f).padding(end = 8.dp))
                    RemoteImage(m.away.logo, m.away.short, Modifier.size(26.dp), scale = ContentScale.Fit, showInitials = false)
                }
            }
        }
        when {
            f == null -> item(key = "wait") { Text("Buscando en tus listas…", style = Type.Body, color = Jx.Muted) }
            mine.isEmpty() -> item(key = "none") {
                Text(if (tv.isEmpty()) "No encontré qué canal lo pasa ni este partido en tus listas."
                    else "No reconocí esos canales en tus listas. Elige uno abajo para buscarlo:",
                    style = Type.Body, color = Jx.Muted)
            }
            else -> {
                item(key = "h_mine") { PanelSection("EN TU SERVIDOR · ${mine.first().letter}", Neon) }
                items(mine.size, key = { "m" + mine[it].channel.id }) { i ->
                    OptionRow(mine[i], recommended = i == 0, modifier = if (i == 0) Modifier.focusRequester(first) else Modifier) { play(i) }
                }
                val o = others
                if (o == null) item(key = "o_wait") {
                    Text("Buscando en tus otros servidores…", style = Type.Small, color = Jx.Faint, modifier = Modifier.padding(top = 4.dp))
                } else if (o.isNotEmpty()) {
                    item(key = "h_others") { PanelSection("EN TUS OTROS SERVIDORES", Jx.Gold) }
                    items(o.size, key = { "o" + o[it].channel.id }) { i -> OptionRow(o[i], recommended = false) { play(mine.size + i) } }
                }
                if (!f.sure) item(key = "maybe") {
                    Text("Ninguna guía confirma el partido: estos canales suelen pasar esta liga. Si no es, usa ▲▼ en el reproductor para cambiar.",
                        style = Type.Small, color = Jx.Faint, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
        if (tv.isNotEmpty()) {
            item(key = "h_tv") { PanelSection(if (onSearch != null) "📺 LO PASAN (OK para buscar)" else "📺 LO PASAN", Jx.TextSoft) }
            items(tv.size, key = { "tv$it" }) { i ->
                val (country, names) = tv[i]
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(country, style = Type.Small, color = Jx.Muted)
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        names.forEachIndexed { j, n ->
                            val q = MatchOptions.searchName(n)
                            FocusSurface(
                                onClick = { onSearch?.invoke(q) },
                                modifier = if (mine.isEmpty() && i == 0 && j == 0) Modifier.focusRequester(first) else Modifier,
                                shape = RoundedCornerShape(16.dp),
                                container = Color(0xFF0E1A26),
                                focusedContainer = Neon,
                                content = Jx.Text,
                                focusedContent = Color(0xFF04121A),
                                ring = false,
                            ) {
                                Text((if (onSearch != null) "🔍 " else "") + q, style = Type.Label, maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PanelSection(t: String, c: Color) = Text(t, style = Type.Eyebrow, color = c, modifier = Modifier.padding(top = 8.dp))

/** Una opción de canal: la Recomendada lleva borde dorado; con el foco se pinta de celeste. */
@Composable
private fun OptionRow(o: MatchOptions.Option, recommended: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    FocusSurface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth()
            .then(if (recommended) Modifier.border(2.dp, Jx.Gold, RoundedCornerShape(12.dp)) else Modifier),
        shape = RoundedCornerShape(12.dp),
        focusedScale = 1.03f,
        container = if (recommended) Color(0xFF1A2230) else Color(0xFF101C29),
        focusedContainer = Neon,
        content = Jx.Text,
        focusedContent = Color(0xFF04121A),
        ring = false,
    ) {
        val fo = com.jox3.iptvexo.tv.ui.LocalSurfaceFocused.current
        Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(30.dp).background(if (fo) Color(0xFF04121A) else if (o.mine) Neon else Jx.Gold, RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center) {
                Text(o.letter, style = Type.H2, color = if (fo) Neon else Color(0xFF04121A))
            }
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                if (recommended) Text("★ RECOMENDADA", style = Type.Eyebrow, color = if (fo) Color(0xFF04121A) else Jx.Gold)
                Text(o.channel.name, style = Type.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text((if (o.confirmed) "✓ " else "") + o.why + " · " + o.server, style = Type.Small,
                    color = if (fo) Color(0xCC04121A) else if (o.confirmed) Color(0xFF7CE0A3) else Jx.Faint,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (o.quality.isNotBlank()) Text(o.quality.substringBefore(" · "), style = Type.Small,
                modifier = Modifier.background(if (fo) Color(0x2604121A) else Jx.Line, RoundedCornerShape(5.dp)).padding(horizontal = 6.dp, vertical = 2.dp))
        }
    }
}
