package com.jox3.iptvexo.tv.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import coil.compose.AsyncImage

// ──────────────────────────────────────────────────────────────────────────
// Piezas reutilizables de la interfaz TV. Regla común: el elemento enfocado
// SIEMPRE se distingue (anillo cian + un poco más grande) y nada depende del
// toque; todo se activa con OK y, cuando aplica, con OK mantenido.
// ──────────────────────────────────────────────────────────────────────────

@Composable
fun JxIcon(@DrawableRes res: Int, size: Dp = 20.dp, tint: Color = Color.Unspecified, description: String? = null) {
    Icon(
        painter = painterResource(res),
        contentDescription = description,
        modifier = Modifier.size(size),
        tint = if (tint == Color.Unspecified) androidx.tv.material3.LocalContentColor.current else tint,
    )
}

/**
 * Toque largo con OK: el menú que abre (p. ej. la lista de servidores) toma el foco y recibiría
 * el "soltar" de ese mismo OK, eligiendo la primera opción sola. TvActivity descarta ese soltar.
 */
object LongPressGuard {
    @Volatile var armed = false
}

/** Superficie enfocable con el estilo de la app. */
@Composable
fun FocusSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    shape: Shape = RoundedCornerShape(10.dp),
    focusedScale: Float = 1.06f,
    container: Color = Color.Transparent,
    focusedContainer: Color = Jx.SurfaceHi,
    content: Color = Jx.TextSoft,
    focusedContent: Color = Jx.Text,
    ring: Boolean = true,
    body: @Composable BoxScope.() -> Unit,
) {
    // El aro de foco lo dibuja la app (Modifier.border), no el borde de tv-material:
    // ese borde cierra la app si la tarjeta mide casi cero en algún cuadro
    // ("Width and height must be greater than or equal to zero").
    var focused by remember { mutableStateOf(false) }
    Surface(
        onClick = onClick,
        // Al soltar OK tras el toque largo, ese "soltar" no debe elegir lo que se acaba de abrir
        onLongClick = onLongClick?.let { f -> { LongPressGuard.armed = true; f() } },
        modifier = modifier.trackFocus().onFocusChanged { focused = it.isFocused },
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = container,
            contentColor = content,
            focusedContainerColor = focusedContainer,
            focusedContentColor = focusedContent,
            pressedContainerColor = focusedContainer,
            pressedContentColor = focusedContent,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = focusedScale, pressedScale = focusedScale * 0.97f),
        border = ClickableSurfaceDefaults.border(),
    ) {
        androidx.compose.runtime.CompositionLocalProvider(LocalSurfaceFocused provides focused) { body() }
        if (ring && focused) Box(Modifier.matchParentSize().border(2.dp, Jx.Accent, shape))
    }
}

/** Si la superficie que contiene al texto tiene el foco (para engrosar la letra y que se lea desde el sofá). */
val LocalSurfaceFocused = androidx.compose.runtime.compositionLocalOf { false }

/** Letra de un botón: más gruesa cuando tiene el foco (sobre fondo claro la fina se pierde en la TV). */
@Composable
fun focusWeight(): androidx.compose.ui.text.font.FontWeight =
    if (LocalSurfaceFocused.current) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Medium

/**
 * Categoría de la lista lateral. Se distinguen dos cosas:
 *  - la que está ABIERTA: texto cian y una barrita a la izquierda (sin relleno);
 *  - la que tiene el CURSOR: fondo claro y letra oscura gruesa.
 * Antes ambas tenían relleno y parecían dos marcadas a la vez.
 */
@Composable
fun CategoryItem(
    label: String, open: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier,
) {
    FocusSurface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().height(48.dp),
        focusedScale = 1f,
        container = Color.Transparent,
        // Cian con letra oscura (como el menú del reproductor): el blanco encandila en la TV y se come la letra
        focusedContainer = Jx.Accent,
        content = if (open) Jx.Accent else Jx.TextSoft,
        focusedContent = Jx.OnAccent,
        ring = false,
    ) {
        val f = LocalSurfaceFocused.current
        if (open) Box(Modifier.align(Alignment.CenterStart).padding(start = 3.dp).width(4.dp).height(22.dp)
            .background(if (f) Jx.OnAccent else Jx.Accent, RoundedCornerShape(2.dp)))
        // Bebas Neue: letra alta (todo en mayúsculas) que se lee desde el sofá. Tiene un solo grosor,
        // así que lo que distingue la abierta y la del cursor es el color, no la negrilla.
        Text(label, style = Type.Label.copy(fontFamily = Tall, fontSize = 23.sp, lineHeight = 24.sp, letterSpacing = 0.6.sp,
            fontWeight = androidx.compose.ui.text.font.FontWeight.Normal),
            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.CenterStart).padding(start = 15.dp, end = 10.dp))
    }
}

/**
 * Imagen remota con fondo de color y, mientras carga o si falla, las iniciales
 * del título. Usa AsyncImage (sin subcomposición): ligera en grillas grandes.
 */
@Composable
fun RemoteImage(
    url: String,
    title: String,
    modifier: Modifier = Modifier,
    scale: ContentScale = ContentScale.Crop,
    showInitials: Boolean = true,
    /** Carátula de película o serie: si falta o no carga, se busca en TMDB (si hay clave). */
    tmdbFallback: Boolean = false,
) {
    var loaded by remember(url) { mutableStateOf(false) }
    var failed by remember(url) { mutableStateOf(false) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val tmdbVersion by com.jox3.iptvexo.tv.data.Tmdb.version
    val alt by androidx.compose.runtime.produceState("", url, failed, tmdbVersion) {
        if (tmdbFallback && (url.isBlank() || failed) && com.jox3.iptvexo.tv.data.Tmdb.enabled(ctx)) {
            kotlinx.coroutines.delay(250)   // al desplazar rápido no se consultan las que solo pasan
            value = com.jox3.iptvexo.tv.data.Tmdb.posterFor(ctx, title)
        }
    }
    // Logo de canal roto: el que se encontró por el nombre (ChannelLogos)
    val chAlt = if (failed && !tmdbFallback) com.jox3.iptvexo.tv.data.ChannelLogos.altFor(url, title) else ""
    val shown = when {
        (url.isBlank() || failed) && alt.isNotBlank() -> alt
        failed && chAlt.isNotBlank() -> chAlt
        else -> url
    }
    Box(modifier.background(Jx.tone(title)), contentAlignment = Alignment.Center) {
        if (showInitials && !loaded) Initials(title)
        if (shown.isNotBlank()) {
            AsyncImage(
                model = shown,
                contentDescription = null,
                contentScale = scale,
                modifier = Modifier.fillMaxSize(),
                onSuccess = { loaded = true },
                onError = { if (shown == url) failed = true },
            )
        }
    }
}

@Composable
private fun Initials(title: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            initials(title),
            style = Type.Number,
            color = Jx.TextSoft,
        )
    }
}

fun initials(name: String): String =
    name.split(' ', '-', '|', '.').filter { it.isNotBlank() }.take(2)
        .joinToString("") { it.take(1).uppercase() }.ifEmpty { "?" }

/** Póster vertical (películas y series). */
@Composable
fun PosterCard(
    title: String,
    image: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 104.dp,
    subtitle: String = "",
    onLongClick: (() -> Unit)? = null,
    favorite: Boolean = false,
    badges: List<String> = emptyList(),
) {
    var focused by remember { mutableStateOf(false) }
    Column(modifier.width(width), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FocusSurface(
            onClick = onClick,
            onLongClick = onLongClick,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .onFocusChanged { focused = it.isFocused },
            focusedScale = 1.08f,
            container = Jx.Surface,
        ) {
            RemoteImage(image, title, Modifier.fillMaxSize(), tmdbFallback = true)
            if (favorite) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(6.dp).size(20.dp)
                        .background(Color(0xB3070A0F), CircleShape),
                    contentAlignment = Alignment.Center,
                ) { JxIcon(com.jox3.iptvexo.R.drawable.tv_ic_star_filled, 12.dp, Jx.Gold) }
            }
            ServerBadges(badges, Modifier.align(Alignment.BottomStart).padding(5.dp))
        }
        Text(
            title, style = Type.Small, color = if (focused) Jx.Text else Jx.Muted,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        if (subtitle.isNotEmpty()) Text(subtitle, style = Type.Small, color = Jx.Gold, maxLines = 1)
    }
}

/** Tarjeta horizontal 16:9 con barra de progreso opcional (continuar viendo). */
@Composable
fun LandscapeCard(
    title: String,
    subtitle: String,
    image: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 200.dp,
    progress: Float? = null,
    onLongClick: (() -> Unit)? = null,
) {
    var focused by remember { mutableStateOf(false) }
    Column(modifier.width(width), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FocusSurface(
            onClick = onClick,
            onLongClick = onLongClick,
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).onFocusChanged { focused = it.isFocused },
            focusedScale = 1.08f,
            container = Jx.Surface,
        ) {
            // Solo se usa en "Continuar viendo" (películas y series): si falta la carátula, se busca en TMDB
            RemoteImage(image, title, Modifier.fillMaxSize(), tmdbFallback = true)
            // El nombre va SOBRE la imagen: siempre se ve, aunque la fila quede al borde de la pantalla
            Column(
                Modifier.align(Alignment.BottomStart).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000))))
                    .padding(start = 10.dp, end = 10.dp, top = 18.dp, bottom = if (progress != null) 8.dp else 6.dp),
            ) {
                Text(title, style = Type.Label, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (subtitle.isNotEmpty()) Text(subtitle, style = Type.Small, color = Color(0xFFD0DCE6), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (progress != null) {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color(0x33FFFFFF))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(progress.coerceIn(0f, 1f)).background(if (focused) Jx.Accent else Jx.Muted))
                }
            }
        }
    }
}

/** Canal en filas del inicio: logo cuadrado + nombre. */
@Composable
fun ChannelTile(name: String, logo: String, onClick: () -> Unit, modifier: Modifier = Modifier, onLongClick: (() -> Unit)? = null,
                badges: List<String> = emptyList(), now: String = "", width: Dp = 112.dp) {
    var focused by remember { mutableStateOf(false) }
    Column(modifier.width(width), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FocusSurface(
            onClick = onClick,
            onLongClick = onLongClick,
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 10f).onFocusChanged { focused = it.isFocused },
            focusedScale = 1.08f,
            container = Jx.Surface,
        ) {
            RemoteImage(logo, name, Modifier.fillMaxSize().padding(12.dp), scale = ContentScale.Fit)
            ServerBadges(badges, Modifier.align(Alignment.BottomStart).padding(4.dp))
        }
        Text(name, style = Type.Small, color = if (focused) Jx.Text else Jx.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        // Lo que están dando ahora (en el buscador)
        if (now.isNotEmpty()) Text(now, style = Type.Small, color = Jx.Accent, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** Botón de acción (relleno = principal, con borde = secundario). */
@Composable
fun ActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    primary: Boolean = false,
    progress: Float? = null,
) {
    var focused by remember { mutableStateOf(false) }
    Surface(
        onClick = onClick,
        modifier = modifier.height(44.dp).onFocusChanged { focused = it.isFocused },
        shape = ClickableSurfaceDefaults.shape(shape = RoundedCornerShape(10.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (primary) Jx.Accent else Color(0x99101722),
            contentColor = if (primary) Jx.OnAccent else Jx.Text,
            focusedContainerColor = Jx.Accent,
            focusedContentColor = Jx.OnAccent,
        ),
        border = ClickableSurfaceDefaults.border(),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.06f),
    ) {
        // Borde propio (ver FocusSurface)
        when {
            focused -> Box(Modifier.matchParentSize().border(2.dp, Jx.Text, RoundedCornerShape(10.dp)))
            !primary -> Box(Modifier.matchParentSize().border(1.dp, Color(0xFF3A4B5E), RoundedCornerShape(10.dp)))
        }
        Column(
            Modifier.padding(horizontal = 20.dp).fillMaxHeight(),
            verticalArrangement = Arrangement.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (icon != null) JxIcon(icon, 16.dp)
                Text(text, style = Type.Label.copy(fontWeight = if (focused) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Medium))
            }
            if (progress != null) {
                Spacer(Modifier.height(4.dp))
                Box(Modifier.fillMaxWidth().height(2.dp).background(Color(0x40000000), RoundedCornerShape(1.dp))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(progress.coerceIn(0f, 1f)).background(androidx.tv.material3.LocalContentColor.current))
                }
            }
        }
    }
}

/** Fila horizontal con título; recuerda la tarjeta enfocada al volver a ella. */
@Composable
fun ShelfRow(title: String, modifier: Modifier = Modifier, content: LazyListScope.() -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, style = Type.H2, color = Jx.Text, modifier = Modifier.padding(start = Safe.H))
        LazyRow(
            modifier = Modifier.safeFocusRestorer(),
            contentPadding = PaddingValues(horizontal = Safe.H, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            content = content,
        )
    }
}

/** Etiqueta pequeña con borde (4K, FHD, 5.1...). */
@Composable
fun Tag(text: String, color: Color = Jx.TextSoft) {
    Box(
        Modifier
            .background(Color.Transparent, RoundedCornerShape(4.dp))
            .padding(horizontal = 0.dp),
    ) {
        Text(
            text, style = Type.Small, color = color,
            modifier = Modifier
                .background(Color(0x22FFFFFF), RoundedCornerShape(4.dp))
                .padding(horizontal = 6.dp, vertical = 1.dp),
        )
    }
}

/** Barra de progreso fina. */
@Composable
fun ThinProgress(fraction: Float, modifier: Modifier = Modifier, color: Color = Jx.Accent, height: Dp = 3.dp) {
    Box(modifier.height(height).background(Color(0xFF2A3747), RoundedCornerShape(height))) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0f, 1f)).background(color, RoundedCornerShape(height)))
    }
}

/** Mensaje centrado de carga / error con botón para reintentar. */
@Composable
fun StatusBox(text: String, modifier: Modifier = Modifier, onRetry: (() -> Unit)? = null) {
    Column(
        modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text, style = Type.Body, color = Jx.Muted)
        if (onRetry != null) {
            Spacer(Modifier.height(16.dp))
            ActionButton("Reintentar", onRetry, icon = com.jox3.iptvexo.R.drawable.tv_ic_restart)
        }
    }
}


/** Sellos con la letra de cada servidor donde está un título (buscador universal). */
@Composable
fun ServerBadges(letters: List<String>, modifier: Modifier = Modifier) {
    if (letters.isEmpty()) return
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        letters.forEach { l ->
            Box(Modifier.background(Color(0xE6070A0F), RoundedCornerShape(5.dp)).border(1.dp, Jx.Accent, RoundedCornerShape(5.dp))
                .padding(horizontal = 5.dp, vertical = 1.dp)) {
                Text(l, style = Type.Small, color = Jx.Text)
            }
        }
    }
}
