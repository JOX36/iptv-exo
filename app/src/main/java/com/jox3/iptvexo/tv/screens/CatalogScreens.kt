package com.jox3.iptvexo.tv.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import com.jox3.iptvexo.tv.ui.rememberFocusMemory
import com.jox3.iptvexo.tv.ui.focusMemoryItem
import com.jox3.iptvexo.tv.ui.focusMemoryGroup
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.jox3.iptvexo.tv.Nav
import com.jox3.iptvexo.tv.Route
import com.jox3.iptvexo.tv.data.Category
import com.jox3.iptvexo.tv.data.SavedItem
import com.jox3.iptvexo.tv.data.Section
import com.jox3.iptvexo.tv.data.TvRepo
import com.jox3.iptvexo.tv.ui.FocusSurface
import com.jox3.iptvexo.tv.ui.Jx
import com.jox3.iptvexo.tv.ui.PosterCard
import com.jox3.iptvexo.tv.ui.StatusBox
import com.jox3.iptvexo.tv.ui.Type
import kotlinx.coroutines.delay

/** Elemento de la grilla, común a películas y series. */
private data class GridItem(val id: String, val name: String, val poster: String, val rating: String, val open: () -> Unit, val fav: SavedItem)

@Composable
fun MoviesScreen(repo: TvRepo, nav: Nav) = CatalogScreen(repo, Section.VOD, "Películas") { catId ->
    repo.movies(catId).map { m ->
        GridItem(m.id, m.name, m.poster, m.rating, { nav.open(Route.MovieDetail(m)) },
            SavedItem("movie", m.id, m.name, m.poster, ext = m.ext, categoryId = m.categoryId))
    }
}

@Composable
fun SeriesScreen(repo: TvRepo, nav: Nav) = CatalogScreen(repo, Section.SERIES, "Series") { catId ->
    repo.series(catId).map { s ->
        GridItem(s.id, s.name, s.poster, s.rating, { nav.open(Route.SeriesDetail(s.id, s.name, s.poster)) },
            SavedItem("series", s.id, s.name, s.poster, categoryId = s.categoryId))
    }
}

/** Categorías a la izquierda + grilla de pósters. */
@Composable
private fun CatalogScreen(repo: TvRepo, section: Section, title: String, load: suspend (String) -> List<GridItem>) {
    val lib = repo.library
    var reload by remember { mutableIntStateOf(0) }
    val catV = lib.catVersion.intValue
    val cats by produceState<Result<List<Category>>?>(null, reload, catV) { value = runCatching { repo.shownCategories(section) } }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val gridReq = remember { FocusRequester() }
    var firstFocusDone by remember { mutableStateOf(false) }
    val catMem = rememberFocusMemory()
    val gridMem = rememberFocusMemory()

    val catList = cats?.getOrNull()
    LaunchedEffect(catList) { if (selectedId == null) selectedId = catList?.firstOrNull()?.id }
    // Al volver a las categorías, el foco cae en la que está abierta
    LaunchedEffect(selectedId) { catMem.remember(selectedId) }
    val selected = catList?.firstOrNull { it.id == selectedId }

    val items by produceState<Result<List<GridItem>>?>(null, selectedId, reload) {
        val id = selectedId ?: return@produceState
        value = null
        // Si el servidor falla una vez (pasa seguido al moverse rápido), se reintenta solo
        value = runCatching { load(id) }.recoverCatching { kotlinx.coroutines.delay(1_200); load(id) }
    }
    // Las categorías vecinas se van cargando por detrás: al bajar ya están listas (sin "Cargando…")
    LaunchedEffect(selectedId, items?.isSuccess) {
        if (items?.isSuccess != true) return@LaunchedEffect
        val l = catList ?: return@LaunchedEffect
        val i = l.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 } ?: return@LaunchedEffect
        kotlinx.coroutines.delay(400)
        for (n in listOf(i + 1, i + 2, i - 1, i + 3)) l.getOrNull(n)?.let { c -> runCatching { load(c.id) } }
    }

    if (cats == null) { StatusBox("Cargando $title…"); return }
    if (catList == null) { StatusBox("No se pudieron cargar las categorías", onRetry = { reload++ }); return }
    if (catList.isEmpty()) { StatusBox("Esta cuenta no tiene $title"); return }

    Row(Modifier.fillMaxSize()) {
        Column(Modifier.width(240.dp).fillMaxHeight().background(Jx.Rail).padding(top = 27.dp)) {
            Text(title.uppercase(), style = Type.Eyebrow, color = Jx.Muted, modifier = Modifier.padding(start = 20.dp, bottom = 10.dp))
            LazyColumn(
                Modifier.fillMaxSize().focusMemoryGroup(catMem),
                contentPadding = PaddingValues(start = 10.dp, end = 10.dp, bottom = 27.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(catList, key = { it.id }) { c ->
                    val isSel = c.id == selectedId
                    var focused by remember { mutableStateOf(false) }
                    LaunchedEffect(focused) { if (focused && !isSel) { delay(350); selectedId = c.id } }
                    com.jox3.iptvexo.tv.ui.CategoryItem(
                        com.jox3.iptvexo.tv.data.Names.categoryLabel(c.name, title), isSel,
                        onClick = { selectedId = c.id; runCatching { gridReq.requestFocus() } },
                        modifier = Modifier.focusMemoryItem(catMem, c.id).onFocusChanged { focused = it.isFocused },
                    )
                }
            }
        }

        Column(Modifier.weight(1f).fillMaxHeight().padding(top = 27.dp)) {
            val all = items?.getOrNull()
            // Buscar solo en esta categoría de este servidor, con el teclado de la app (sin el del sistema)
            var query by remember(selectedId) { mutableStateOf("") }
            var keyboard by remember(selectedId) { mutableStateOf(false) }
            val searchReq = remember { FocusRequester() }
            val firstKeyReq = remember { FocusRequester() }
            val list = all?.let { l -> if (query.isBlank()) l else l.filter { com.jox3.iptvexo.tv.data.TitleFilter.matches(it.name, query) } }
            LaunchedEffect(keyboard) { if (keyboard) { delay(60); runCatching { firstKeyReq.requestFocus() } } }
            androidx.activity.compose.BackHandler(enabled = keyboard) { keyboard = false; runCatching { searchReq.requestFocus() } }
            Row(Modifier.fillMaxWidth().padding(start = 28.dp, end = 40.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(com.jox3.iptvexo.tv.data.Names.categoryLabel(selected?.name.orEmpty(), title), style = Type.H1, color = Jx.Text, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (all != null) Text(if (query.isBlank()) "${all.size} títulos" else "${list?.size ?: 0} de ${all.size}", style = Type.Label, color = Jx.Faint)
                if (!all.isNullOrEmpty()) FocusSurface(
                    onClick = { keyboard = !keyboard },
                    modifier = Modifier.height(38.dp).focusRequester(searchReq),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(19.dp),
                    container = if (query.isNotBlank()) Color(0x3322C3EE) else Jx.Surface,
                    content = if (query.isNotBlank()) Jx.Accent else Jx.TextSoft,
                ) {
                    Row(Modifier.fillMaxHeight().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        com.jox3.iptvexo.tv.ui.JxIcon(com.jox3.iptvexo.R.drawable.tv_ic_search, 16.dp)
                        Text(if (query.isBlank()) "Buscar aquí" else "\u201c$query\u201d", style = Type.Label, maxLines = 1)
                    }
                }
            }
            if (keyboard) Column(Modifier.padding(start = 28.dp, end = 40.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                "ABCDEFGHIJKLMNÑOPQRSTUVWXYZ0123456789".map { it.toString() }.chunked(13).forEachIndexed { r, row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        row.forEachIndexed { c, k ->
                            Key(k, Modifier.weight(1f).let { if (r == 0 && c == 0) it.focusRequester(firstKeyReq) else it }) { query = (query + k.lowercase()).take(40) }
                        }
                        repeat(13 - row.size) { androidx.compose.foundation.layout.Box(Modifier.weight(1f)) }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Key("Espacio", Modifier.weight(1f)) { if (query.isNotEmpty() && !query.endsWith(" ")) query += " " }
                    Key("Borrar", Modifier.weight(1f)) { query = query.dropLast(1) }
                    Key("Limpiar", Modifier.weight(1f)) { query = "" }
                    Key("Listo ▼", Modifier.weight(1f)) { keyboard = false; if (!list.isNullOrEmpty()) runCatching { gridReq.requestFocus() } else runCatching { searchReq.requestFocus() } }
                }
            }
            when {
                items == null -> StatusBox("Cargando…")
                all == null || list == null -> StatusBox("No se pudo cargar la categoría", onRetry = { reload++ })
                all.isEmpty() -> StatusBox("Categoría vacía")
                list.isEmpty() -> StatusBox("No hay \u201c${query.trim()}\u201d en esta categoría")
                else -> LazyVerticalGrid(
                    columns = GridCells.Adaptive(112.dp),
                    modifier = Modifier.fillMaxSize().focusRequester(gridReq).focusMemoryGroup(gridMem),
                    contentPadding = PaddingValues(start = 28.dp, end = 40.dp, top = 12.dp, bottom = 32.dp),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    items(list, key = { it.id }) { g ->
                        PosterCard(
                            g.name, g.poster, onClick = g.open,
                            modifier = Modifier.fillMaxWidth().focusMemoryItem(gridMem, g.id),
                            width = 112.dp,
                            subtitle = g.rating.takeIf { it.isNotBlank() }?.let { "★ $it" } ?: "",
                            favorite = lib.isFavorite(g.fav.kind, g.id),
                            onLongClick = { lib.toggleFavorite(g.fav) },
                        )
                    }
                }
            }
            LaunchedEffect(list) {
                if (!firstFocusDone && !list.isNullOrEmpty()) {
                    firstFocusDone = true
                    delay(50); runCatching { gridReq.requestFocus() }
                }
            }
        }
    }
}
