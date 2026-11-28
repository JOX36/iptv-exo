package com.jox3.tvdesktop.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jox3.tvdesktop.data.Today
import kotlinx.coroutines.delay

/**
 * "✨ Lo mejor de hoy" (igual que el Inicio de la app Android): lo más atractivo de la guía del
 * día, elegido por la IA entre los canales de TODOS tus servidores y a gusto del perfil.
 * "En vivo ahora" y "Más tarde hoy" (en estas, "🔔 Avísame" para que avise cuando empiece).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TodayScreen(live: LiveController, onPlay: (Today.Pick, List<Today.Pick>) -> Unit) {
    val repo = live.repo
    val epgV by repo.epgVersion
    val tick by Today.tick
    LaunchedEffect(epgV, repo, tick) { runCatching { Today.load(repo, live.accounts) } }
    val picks = Today.picks.value
    val nowList = picks.filter { it.liveNow }
    val later = picks.filter { !it.liveNow }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 32.dp, vertical = 22.dp)) {
        Text("✨ Lo mejor de hoy", color = Jx.Text, fontFamily = Exo2, fontWeight = FontWeight.SemiBold, fontSize = 22.sp)
        Text("Partidos, peleas, estrenos y finales de la guía de hoy, elegidos por la IA entre los canales de tus servidores.",
            color = Jx.Muted, fontFamily = Exo2, fontSize = 13.sp)
        Spacer(Modifier.height(16.dp))
        if (picks.isEmpty()) {
            Text(Today.status.value, color = Jx.Faint, fontFamily = Exo2, fontSize = 14.sp)
            Spacer(Modifier.height(10.dp))
            if (Today.enabled) GhostButton("Volver a preparar") { Today.refresh() }
            else PillButton("Encender «Lo mejor de hoy»") { Today.enabled = true; Today.refresh() }
            return@Column
        }
        if (nowList.isNotEmpty()) {
            Section("En vivo ahora")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                nowList.forEach { p -> TodayCard(p, onClick = { onPlay(p, nowList) }) }
            }
            Spacer(Modifier.height(22.dp))
        }
        if (later.isNotEmpty()) {
            Section("Más tarde hoy")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                later.forEach { p ->
                    TodayCard(p, onClick = { onPlay(p, later) }, onAlert = {
                        val on = p.title.lowercase(java.util.Locale.forLanguageTag("es")).take(40) in Today.alerts
                        if (on) Today.removeAlert(p.title.lowercase(java.util.Locale.forLanguageTag("es")).take(40))
                        else { Today.addAlert(p.title); live.notice("🔔 Te aviso cuando empiece «${p.title}»") }
                    })
                }
            }
        }
        Spacer(Modifier.height(18.dp))
        Text(Today.status.value, color = Jx.Faint, fontFamily = Exo2, fontSize = 12.sp)
    }
}

@Composable
private fun Section(title: String) {
    Text(title, color = Jx.Text, fontFamily = Exo2, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, modifier = Modifier.padding(bottom = 10.dp))
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TodayCard(p: Today.Pick, onClick: () -> Unit, onAlert: (() -> Unit)? = null) {
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    Column(
        Modifier.width(300.dp).clip(RoundedCornerShape(14.dp)).background(if (hovered) Jx.SurfaceHi else Jx.Surface)
            .border(1.dp, if (hovered) Jx.Accent else Jx.Line, RoundedCornerShape(14.dp))
            .hoverable(source).clickable(onClick = onClick).pointerHoverIcon(PointerIcon.Hand).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Pill(p.whenText(), if (p.liveNow) Jx.Live else Jx.Accent)
            Spacer(Modifier.width(8.dp))
            Text(p.guide, color = Jx.Muted, fontFamily = Exo2, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(p.title, color = Jx.Text, fontFamily = Exo2, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (p.why.isNotBlank()) Text(p.why, color = Jx.TextSoft, fontFamily = Exo2, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (p.serverLabel.isNotBlank()) Text(p.serverLabel, color = Jx.Gold, fontFamily = Exo2, fontSize = 11.sp, maxLines = 1)
        if (onAlert != null) {
            val on = p.title.lowercase(java.util.Locale.forLanguageTag("es")).take(40) in Today.alerts
            Spacer(Modifier.height(4.dp))
            GhostButton(if (on) "🔔 Te aviso · quitar" else "🔔 Avísame cuando empiece") { onAlert() }
        }
    }
}

/** Aviso "Avísame cuando juegue…": está por empezar. */
@Composable
fun TodayBanner(p: Today.Pick, modifier: Modifier, onWatch: () -> Unit, onClose: () -> Unit) {
    LaunchedEffect(p.title, p.start) { delay(90_000); onClose() }
    Row(
        modifier.widthIn(max = 640.dp).clip(RoundedCornerShape(16.dp)).background(Color(0xF0111923)).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RemoteImage(p.channel.logo, p.channel.name, Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)))
        Column(Modifier.weight(1f)) {
            Text("🔔 " + (if (p.liveNow) "YA EMPEZÓ" else "YA EMPIEZA") + " · " + p.whenText(), color = Jx.Accent, fontFamily = Exo2, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Text(p.title, color = Jx.Text, fontFamily = Exo2, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(p.guide, color = Jx.Muted, fontFamily = Exo2, fontSize = 12.sp, maxLines = 1)
        }
        PillButton("▶ Ver ahora") { onWatch() }
        GhostButton("Cerrar") { onClose() }
    }
}
