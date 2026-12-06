package com.jox3.iptvexo.tv.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.jox3.iptvexo.R
import com.jox3.iptvexo.tv.Nav
import com.jox3.iptvexo.tv.Route
import com.jox3.iptvexo.tv.TvHost
import com.jox3.iptvexo.tv.data.CineHome
import com.jox3.iptvexo.tv.data.Movie
import com.jox3.iptvexo.tv.data.SavedItem
import com.jox3.iptvexo.tv.data.Series
import com.jox3.iptvexo.tv.data.TvRepo
import com.jox3.iptvexo.tv.ui.ActionButton
import com.jox3.iptvexo.tv.ui.Jx
import com.jox3.iptvexo.tv.ui.LandscapeCard
import com.jox3.iptvexo.tv.ui.PosterCard
import com.jox3.iptvexo.tv.ui.RemoteImage
import com.jox3.iptvexo.tv.ui.Safe
import com.jox3.iptvexo.tv.ui.ShelfRow
import com.jox3.iptvexo.tv.ui.StatusBox
import com.jox3.iptvexo.tv.ui.Type
import com.jox3.iptvexo.tv.ui.imageOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private class CineData(val movies: List<Movie>, val series: List<Series>)

/**
 * Inicio de JOX3 Cine, estilo Netflix: arriba el Top 1 de hoy a pantalla grande y debajo
 * filas — Continuar viendo, Top 10 de hoy (con el número grande), Mi lista, Porque viste…,
 * lo nuevo y los géneros.
 */
@Composable
fun CineHomeScreen(repo: TvRepo, nav: Nav, host: TvHost) {
    val ctx = LocalContext.current
    var reload by remember { mutableIntStateOf(0) }
    val state by produceState<Result<CineData>?>(null, reload) {
        value = runCatching { CineData(repo.latestMovies(), repo.latestSeries()) }
    }
    val top by produceState<List<CineHome.Top>?>(null, repo.api.account.key) {
        value = runCatching { CineHome.top10(ctx, repo) }.getOrDefault(emptyList())
    }
    val shelves by produceState<List<CineHome.Shelf>>(emptyList(), repo.api.account.key) {
        value = runCatching { CineHome.genreShelves(repo) }.getOrDefault(emptyList())
    }
    val lib = repo.library
    val progressVersion by lib.progressVersion
    val resume = remember(progressVersion) { lib.continueWatching() }
    val becauseList = lib.because.value?.second.orEmpty()
    val myList = lib.favorites.filter { it.kind == "movie" || it.kind == "series" }.sortedByDescending { it.ts }
    val fresh = com.jox3.iptvexo.tv.ui.rememberFreshImages(repo, remember(resume, becauseList) { resume.map { it.item } + becauseList })
    val heroReq = remember { FocusRequester() }

    val result = state
    if (result == null) { StatusBox("Cargando…"); return }
    val data = result.getOrElse { StatusBox("No se pudo cargar el inicio: ${it.message}", onRetry = { reload++ }); return }

    fun openMovie(m: Movie) = nav.open(Route.MovieDetail(m))
    fun openSeries(s: Series) = nav.open(Route.SeriesDetail(s.id, s.name, s.poster))
    fun openTop(t: CineHome.Top) { t.movie?.let(::openMovie) ?: t.series?.let(::openSeries) }

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 40.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp)) {

        // ── Destacado: el Top 1 de hoy (o la película más nueva si aún no hay Top) ──
        item(key = "hero") {
            val t = top?.firstOrNull()
            val m = t?.movie ?: if (t == null) data.movies.firstOrNull { it.poster.isNotBlank() } else null
            val s = t?.series
            val fav = when { m != null -> lib.isFavorite("movie", m.id); s != null -> lib.isFavorite("series", s.id); else -> false }
            CineHero(
                eyebrow = when { t != null -> "TOP 1 HOY · " + (if (s != null) "SERIE" else "PELÍCULA"); else -> "NUEVO EN JOX3 CINE" },
                title = t?.trend?.title?.ifBlank { null } ?: m?.name ?: s?.name.orEmpty(),
                meta = listOfNotNull(t?.trend?.year?.ifBlank { null },
                    t?.trend?.rating?.takeIf { it > 0f }?.let { "★ " + String.format(java.util.Locale("es"), "%.1f", it) },
                    if (s != null) "Serie" else "Película").joinToString("  ·  "),
                overview = t?.trend?.overview.orEmpty(),
                image = t?.trend?.backdrop?.ifBlank { null } ?: m?.poster ?: s?.poster.orEmpty(),
                inList = fav,
                playReq = heroReq,
                modifier = Modifier.onFocusChanged { f ->
                    if (f.hasFocus && listState.firstVisibleItemIndex != 0) scope.launch { delay(30); listState.animateScrollToItem(0) }
                },
                onPlay = {
                    if (m != null) host.player.playMovie(m.id, m.name, m.poster, m.ext, m.categoryId)
                    else if (s != null) openSeries(s)
                },
                onList = {
                    if (m != null) lib.toggleFavorite(SavedItem("movie", m.id, m.name, m.poster, ext = m.ext, categoryId = m.categoryId))
                    else if (s != null) lib.toggleFavorite(SavedItem("series", s.id, s.name, s.poster, categoryId = s.categoryId))
                },
                onInfo = { if (m != null) openMovie(m) else if (s != null) openSeries(s) },
            )
        }

        // ── Continuar viendo ──
        if (resume.isNotEmpty()) item(key = "resume") {
            ShelfRow("Continuar viendo") {
                items(resume, key = { "r" + it.item.id }) { r ->
                    LandscapeCard(
                        title = r.item.name.substringBefore(" · ").ifBlank { r.item.name },
                        subtitle = (if (r.item.kind == "episode") r.item.name.substringAfter(" · ", "") + " — " else "") + "quedan ${r.remainingMin} min",
                        image = fresh.imageOf(r.item), progress = r.fraction,
                        onClick = {
                            if (r.item.kind == "episode") nav.open(Route.SeriesDetail(r.item.seriesId, r.item.name.substringBefore(" · "), r.item.image))
                            else host.player.playMovie(r.item.id, r.item.name, fresh.imageOf(r.item), r.item.ext, r.item.categoryId)
                        },
                    )
                }
            }
        }

        // ── Top 10 de hoy ──
        val tops = top.orEmpty()
        if (tops.size >= 3) item(key = "top10") {
            ShelfRow("Top 10 de hoy") {
                items(tops, key = { "t" + it.rank }) { t -> RankCard(t) { openTop(t) } }
            }
        }

        // ── Mi lista ──
        if (myList.isNotEmpty()) item(key = "mylist") {
            ShelfRow("Mi lista") {
                items(myList, key = { "f" + it.kind + it.id }) { f ->
                    PosterCard(f.name, f.image, onClick = {
                        if (f.kind == "series") nav.open(Route.SeriesDetail(f.id, f.name, f.image))
                        else openMovie(Movie(f.id, f.name, f.image, "", f.ext, f.categoryId, 0L))
                    }, subtitle = if (f.kind == "series") "Serie" else "Película",
                        onLongClick = { lib.toggleFavorite(f) })
                }
            }
        }

        // ── Porque viste… ──
        lib.because.value?.let { (title, recs) ->
            item(key = "because") {
                ShelfRow("Porque viste $title") {
                    items(recs, key = { "b" + it.kind + it.id }) { r ->
                        PosterCard(r.name, fresh.imageOf(r), onClick = {
                            if (r.kind == "series") nav.open(Route.SeriesDetail(r.id, r.name, r.image))
                            else openMovie(Movie(r.id, r.name, r.image, "", r.ext, r.categoryId, 0L))
                        }, subtitle = if (r.kind == "series") "Serie" else "Película", favorite = lib.isFavorite(r.kind, r.id))
                    }
                }
            }
        }

        // ── Lo nuevo ──
        if (data.movies.isNotEmpty()) item(key = "movies") {
            ShelfRow("Películas recién agregadas") {
                items(data.movies, key = { "m" + it.id }) { m -> MoviePoster(m, lib.isFavorite("movie", m.id), { openMovie(m) }) {
                    lib.toggleFavorite(SavedItem("movie", m.id, m.name, m.poster, ext = m.ext, categoryId = m.categoryId)) } }
            }
        }
        if (data.series.isNotEmpty()) item(key = "series") {
            ShelfRow("Series con episodios nuevos") {
                items(data.series, key = { "s" + it.id }) { s ->
                    PosterCard(s.name, s.poster, onClick = { openSeries(s) },
                        subtitle = s.rating.takeIf { it.isNotBlank() }?.let { "★ $it" } ?: "",
                        favorite = lib.isFavorite("series", s.id),
                        onLongClick = { lib.toggleFavorite(SavedItem("series", s.id, s.name, s.poster, categoryId = s.categoryId)) })
                }
            }
        }

        // ── Géneros (categorías de tu servidor) ──
        for (sh in shelves) item(key = "g" + sh.title) {
            ShelfRow(sh.title) {
                items(sh.movies, key = { "g" + sh.title + it.id }) { m -> MoviePoster(m, lib.isFavorite("movie", m.id), { openMovie(m) }) {
                    lib.toggleFavorite(SavedItem("movie", m.id, m.name, m.poster, ext = m.ext, categoryId = m.categoryId)) } }
            }
        }
    }

    LaunchedEffect(Unit) { delay(60); runCatching { heroReq.requestFocus() } }
}

@Composable
private fun MoviePoster(m: Movie, fav: Boolean, onClick: () -> Unit, onLong: () -> Unit) {
    PosterCard(m.name, m.poster, onClick = onClick,
        subtitle = m.rating.takeIf { it.isNotBlank() }?.let { "★ $it" } ?: "",
        favorite = fav, onLongClick = onLong)
}

/** Tarjeta del Top 10: el número grande con borde, y la carátula montada encima (como Netflix). */
@Composable
private fun RankCard(t: CineHome.Top, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.Bottom) {
        Text("${t.rank}", style = TextStyle(fontSize = 118.sp, fontWeight = FontWeight.Black, lineHeight = 118.sp,
            drawStyle = Stroke(width = 4f)), color = Color(0xFF8A8F98), modifier = Modifier.offset(y = 14.dp))
        PosterCard(t.name, t.poster, onClick = onClick, modifier = Modifier.offset(x = (-18).dp), width = 112.dp,
            subtitle = if (t.series != null) "Serie" else "Película")
    }
}

/** Destacado a lo ancho: imagen de fondo, degradados y los botones Ver · Mi lista · Más información. */
@Composable
private fun CineHero(
    eyebrow: String, title: String, meta: String, overview: String, image: String, inList: Boolean,
    playReq: FocusRequester, modifier: Modifier, onPlay: () -> Unit, onList: () -> Unit, onInfo: () -> Unit,
) {
    Box(modifier.fillMaxWidth().height(400.dp)) {
        RemoteImage(image, title, Modifier.fillMaxSize(), showInitials = false)
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Jx.Bg, 0.38f to Jx.Bg.copy(alpha = 0.85f), 0.75f to Color.Transparent)))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.55f to Color.Transparent, 1f to Jx.Bg)))
        Column(Modifier.align(Alignment.BottomStart).padding(start = Safe.H, bottom = 10.dp).width(500.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(eyebrow, style = Type.Eyebrow, color = Jx.Accent)
            Text(title, style = Type.Hero, color = Jx.Text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (meta.isNotBlank()) Text(meta, style = Type.Label, color = Jx.TextSoft)
            if (overview.isNotBlank()) Text(overview, style = Type.Body, color = Jx.TextSoft, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 6.dp)) {
                ActionButton("Ver", onPlay, Modifier.focusRequester(playReq), icon = R.drawable.tv_ic_play, primary = true)
                ActionButton(if (inList) "En mi lista" else "Mi lista", onList, icon = if (inList) R.drawable.tv_ic_check else R.drawable.tv_ic_star)
                ActionButton("Más información", onInfo, icon = R.drawable.tv_ic_info)
            }
        }
    }
}
