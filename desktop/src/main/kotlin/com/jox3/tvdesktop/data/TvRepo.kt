package com.jox3.tvdesktop.data

import androidx.compose.runtime.mutableIntStateOf
import com.jox3.tvdesktop.core.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.text.Normalizer
import javax.swing.SwingUtilities

/**
 * Datos de la cuenta activa con caché en memoria (igual que Android): cada categoría
 * se pide al servidor una sola vez por sesión y la guía de cada canal se guarda 5 minutos.
 */
class TvRepo(val api: XtreamApi, val library: LibraryStore) {

    private val lock = Mutex()
    private val categories = HashMap<Section, List<Category>>()
    private val channels = HashMap<String, List<Channel>>()
    private val movies = HashMap<String, List<Movie>>()
    private val series = HashMap<String, List<Series>>()
    private val movieInfos = HashMap<String, MovieInfo>()
    private val seriesInfos = HashMap<String, SeriesInfo>()
    private val epg = HashMap<String, Pair<Long, List<EpgItem>>>()
    /** Como mucho 3 peticiones de guía a la vez, para no saturar el servidor. */
    private val epgPermits = Semaphore(3)

    suspend fun categories(s: Section): List<Category> =
        lock.withLock { categories[s] } ?: api.categories(s).also { list ->
            lock.withLock { categories[s] = list }
            if (s == Section.LIVE) {
                startExternalEpg(list)
                // Categorías de adultos: sus canales salen de "Canales recientes" (igual que Android)
                Adult.learn(library.accountKey, list)
                SwingUtilities.invokeLater { library.purgeAdultRecents() }
            }
        }

    /**
     * Carátula actual en el catálogo (películas por id; series por id de serie). Igual que Android:
     * no descarga el catálogo completo para esto; usa el del buscador si ya está y, si no, solo las
     * categorías de lo guardado ([items] = id con su categoría).
     */
    suspend fun freshImages(isMovies: Boolean, items: List<Pair<String, String>>): Map<String, String> {
        if (items.isEmpty()) return emptyMap()
        val idx = index
        val cats = items.map { it.second }.filter { it.isNotBlank() }.distinct().take(6)
        val list: List<Pair<String, String>> =
            if (isMovies) (idx?.movies ?: cats.flatMap { runCatching { movies(it) }.getOrDefault(emptyList()) }).map { it.id to it.poster }
            else (idx?.series ?: cats.flatMap { runCatching { series(it) }.getOrDefault(emptyList()) }).map { it.id to it.poster }
        val want = items.map { it.first }.toHashSet()
        return withContext(Dispatchers.Default) {
            list.filter { it.first in want && it.second.startsWith("http") }.toMap()
        }
    }

    /**
     * Categorías como las organizó el perfil: sin las ocultas, en su orden y con sus nombres.
     * (Si se ocultaron todas, se muestran todas.) Igual que Android.
     */
    suspend fun shownCategories(s: Section): List<Category> {
        val all = categories(s)
        val p = library.catPrefs(s)
        if (p.hidden.isEmpty() && p.order.isEmpty() && p.names.isEmpty()) return all
        val pos = p.order.withIndex().associate { it.value to it.index }
        val out = all.filter { it.id !in p.hidden }
            .sortedBy { pos[it.id] ?: (100_000 + all.indexOf(it)) }
            .map { c -> p.names[c.id]?.takeIf { it.isNotBlank() }?.let { c.copy(name = it) } ?: c }
        return out.ifEmpty { all }
    }

    suspend fun channels(catId: String): List<Channel> =
        lock.withLock { channels[catId] } ?: api.channels(catId).also { lock.withLock { channels[catId] = it } }

    suspend fun movies(catId: String): List<Movie> =
        lock.withLock { movies[catId] } ?: api.movies(catId).also { lock.withLock { movies[catId] = it } }

    suspend fun series(catId: String): List<Series> =
        lock.withLock { series[catId] } ?: api.series(catId).also { lock.withLock { series[catId] = it } }

    suspend fun movieInfo(id: String): MovieInfo =
        lock.withLock { movieInfos[id] } ?: api.movieInfo(id).also { lock.withLock { movieInfos[id] = it } }

    /** La ficha de serie se vuelve a pedir si pasaron más de 30 min (por si salieron episodios nuevos). */
    private val seriesInfoAt = HashMap<String, Long>()
    suspend fun seriesInfo(id: String): SeriesInfo {
        lock.withLock {
            val at = seriesInfoAt[id] ?: 0
            if (System.currentTimeMillis() - at < 30 * 60_000) seriesInfos[id]?.let { return it }
        }
        return api.seriesInfo(id).also { lock.withLock { seriesInfos[id] = it; seriesInfoAt[id] = System.currentTimeMillis() } }
    }

    /** Vuelve a pedir todo al servidor (botón "Actualizar"). */
    suspend fun clear() {
        index = null
        lock.withLock {
            categories.clear(); channels.clear(); movies.clear(); series.clear()
            movieInfos.clear(); seriesInfos.clear(); seriesInfoAt.clear()
        }
        synchronized(epg) { epg.clear() }
    }

    // ── Guía (EPG) ──
    // Primero la del servidor; si no trae nada, la guía de internet por país.

    /** Sube cuando termina de descargarse la guía de internet: la interfaz vuelve a pedirla. */
    val epgVersion = mutableIntStateOf(0)
    private val catCountry = HashMap<String, String>()

    @Volatile private var epgCodes: List<String> = emptyList()

    /** Países de la guía de internet de este servidor ("co,us"…), para compartir "Lo mejor de hoy". */
    fun epgCountries(): String = epgCodes.sorted().joinToString(",")

    /** Un solo aviso por pantalla (aunque se pida muchas veces mientras descarga). */
    private val onExternalReady: () -> Unit = {
        // Los canales que quedaron sin guía se vuelven a consultar
        synchronized(epg) { epg.entries.removeAll { it.value.second.isEmpty() } }
        SwingUtilities.invokeLater { epgVersion.intValue++ }
    }

    private fun startExternalEpg(liveCats: List<Category>) {
        synchronized(catCountry) { liveCats.forEach { catCountry[it.id] = EpgCountries.ofCategory(it.raw) } }
        if (!com.jox3.tvdesktop.core.Settings.bool("epg.internet", true)) return // apagada en Ajustes
        epgCodes = EpgCountries.filesFor(liveCats)
        // Canales que la IA empareja después: se vuelve a pedir su guía
        ExternalEpg.onAiPicked = onExternalReady
        requestExternal()
        // Guía completa del servidor (si la tiene): solo los canales que existen en él
        ServerEpg.ensure(api, ids = {
            kotlinx.coroutines.runBlocking { runCatching { api.channels().map { it.epgId } }.getOrDefault(emptyList()).toSet() }
        }, onReady = onExternalReady)
    }

    // ── Ver desde el inicio (catch-up) ──
    @Volatile private var serverTz: java.util.TimeZone? = null

    /** Zona horaria del servidor (la del equipo si no la informa). */
    suspend fun serverTimeZone(): java.util.TimeZone = serverTz ?: run {
        val id = runCatching { api.serverInfo().timezone }.getOrDefault("")
        val tz = id.takeIf { it.isNotBlank() }?.let { java.util.TimeZone.getTimeZone(it) }
            ?.takeIf { it.id == id } ?: java.util.TimeZone.getDefault()
        serverTz = tz
        tz
    }

    // ── Elegir la guía de un canal a mano (igual que Android) ──
    class GuideChoice(val key: String, val label: String, val selected: Boolean)

    /** "Automática", las guías más parecidas (con lo que dan ahora) y "Sin guía". */
    suspend fun guideChoices(ch: Channel): List<GuideChoice> = withContext(Dispatchers.Default) {
        val manual = ExternalEpg.manualFor(ch.name)
        val now = System.currentTimeMillis() / 1000
        buildList {
            add(GuideChoice("", "Automática (la que elige el programa)", manual.isEmpty()))
            ExternalEpg.candidates(ch.name).forEach { c ->
                val cur = c.progs.firstOrNull { now in it.start until it.stop }
                add(GuideChoice(c.key, ExternalEpg.displayName(c) + " · " + ExternalEpg.sourceName(c) +
                    (cur?.let { " — Ahora: ${it.title}" } ?: ""), manual == c.key))
            }
            add(GuideChoice("none", "Este canal no tiene guía", manual == "none"))
        }
    }

    /** Guarda la elección y vuelve a cargar la guía del canal. */
    fun chooseGuide(ch: Channel, key: String) {
        ExternalEpg.setManual(ch.name, key)
        synchronized(epg) { epg.remove(ch.id) }
        SwingUtilities.invokeLater { epgVersion.intValue++ }
    }

    /** Pide (o vuelve a pedir) la guía de internet; al estar lista, la interfaz la consulta otra vez. */
    private fun requestExternal() {
        val codes = epgCodes.ifEmpty { return }
        ExternalEpg.ensure(codes, onExternalReady)
    }

    fun cachedEpg(ch: Channel): List<EpgItem>? {
        val hit = synchronized(epg) { epg[ch.id] } ?: return null
        // Con guía: 5 minutos. Sin guía: solo 1 minuto (puede que aún se esté descargando)
        val ttl = if (hit.second.isEmpty()) 60_000 else 5 * 60_000
        return if (System.currentTimeMillis() - hit.first < ttl) hit.second else null
    }

    suspend fun epg(ch: Channel): List<EpgItem> {
        cachedEpg(ch)?.let { return it }
        val nowSec = System.currentTimeMillis() / 1000
        // 0. Elegida a mano: esa manda (aunque el servidor traiga otra)
        val manual = ExternalEpg.manualFor(ch.name)
        if (manual == "none") { synchronized(epg) { epg[ch.id] = System.currentTimeMillis() to emptyList() }; return emptyList() }
        if (manual.isNotEmpty() && ExternalEpg.isReady()) {
            val picked = ExternalEpg.match(ch.name, null)?.progs?.filter { it.stop > nowSec - 4 * 3600 && it.start < nowSec + 12 * 3600 }
                ?.map { it.toItem() }.orEmpty()
            if (picked.isNotEmpty()) { synchronized(epg) { epg[ch.id] = System.currentTimeMillis() to picked }; return picked }
        }
        // 1. Guía completa del servidor (xmltv.php), si la tiene para este canal
        val full = ServerEpg.lookup(api.account, ch.epgId)?.filter { it.stop > nowSec - 4 * 3600 }?.map { it.toItem() }.orEmpty()
        // 2. Si no, la guía corta del servidor (14 programas: alcanza para la guía por horas)
        val server = full.ifEmpty {
            epgPermits.withPermit {
                try { api.shortEpg(ch.id, 14) } catch (e: Exception) { emptyList() }
            }
        }
        // 3. Guía de internet (siempre que esté): sirve para completar la del servidor o reemplazarla
        if (!ExternalEpg.isReady() && !ExternalEpg.loading) requestExternal()
        val internet = if (!ExternalEpg.isReady()) emptyList() else {
            val hint = synchronized(catCountry) { catCountry[ch.categoryId] }
            withContext(Dispatchers.Default) {
                try {
                    ExternalEpg.match(ch.name, ch.epgId.ifBlank { null }, hint?.ifBlank { null })
                        ?.progs?.filter { it.stop > nowSec - 4 * 3600 && it.start < nowSec + 24 * 3600 }
                        ?.map { it.toItem() }
                        .orEmpty()
                } catch (e: Exception) {
                    Log.w("Falló el emparejamiento de guía para ${ch.name}", e); emptyList()
                }
            }
        }
        // 4. Juntas: base + datos que falten + huecos rellenados
        val list = withContext(Dispatchers.Default) { EpgMerge.merge(server, internet) }
        synchronized(epg) { epg[ch.id] = System.currentTimeMillis() to list }
        return list
    }

    // ── Búsqueda en todo el catálogo ──
    /** Catálogo completo con los nombres ya normalizados (sin tildes): buscar es solo comparar texto. */
    class Index(val channels: List<Channel>, val movies: List<Movie>, val series: List<Series>) {
        val channelKeys: List<String> = channels.map { normalize(it.name) }
        val movieKeys: List<String> = movies.map { normalize(it.name) }
        val seriesKeys: List<String> = series.map { normalize(it.name) }
    }

    @Volatile private var index: Index? = null

    /** El catálogo para buscar, si ya está listo (no lo descarga). */
    fun peekIndex(): Index? = index

    /**
     * El catálogo completo se arma UNA vez, en segundo plano y aparte de quien lo pidió (igual que
     * Android): si esa pantalla se cierra (p. ej. se pasa del Buscador a Películas), la descarga sigue
     * y el Buscador la aprovecha al volver, en vez de empezar de cero.
     */
    private val indexScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
    @Volatile private var building: kotlinx.coroutines.Deferred<Index>? = null

    /** Catálogo completo para buscar. Se arma una sola vez por sesión, de a una lista (menos memoria). */
    suspend fun searchIndex(): Index {
        index?.let { return it }
        val job = synchronized(this) {
            building ?: indexScope.async {
                // Primero lo guardado en el equipo (al instante); si es de hace más de 6 h, se renueva aparte
                CatalogCache.load(api.account)?.let { saved ->
                    index = saved
                    // Logos de reemplazo para los canales del catálogo guardado (por si sus enlaces están rotos)
                    ChannelLogos.warm(saved.channels.map { it.name })
                    if ((CatalogCache.age(api.account) ?: Long.MAX_VALUE) > CatalogCache.REFRESH_AGE) indexScope.launch { runCatching { download() } }
                    return@async saved
                }
                download()
            }.also { building = it }
        }
        return try { job.await() } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException && job.isActive) throw e   // se cerró la pantalla: la descarga sigue
            synchronized(this) { if (building === job) building = null }                 // falló: el próximo intento empieza de nuevo
            throw e
        }
    }

    /** Descarga el catálogo completo (de a una lista: menos memoria) y lo guarda en el equipo. */
    private suspend fun download(): Index {
        val ch = safeList { api.channels() }
        val mv = safeList { api.movies() }
        val sr = safeList { api.series() }
        // Si todo vino vacío (sin internet), no se pisa lo que ya había
        if (ch.isEmpty() && mv.isEmpty() && sr.isEmpty()) index?.let { return it }
        val idx = withContext(Dispatchers.Default) { Index(ch, mv, sr) }
        index = idx
        withContext(Dispatchers.IO) { CatalogCache.save(api.account, idx) }
        return idx
    }

    /** Como runCatching, pero sin tragarse la cancelación (para no dejar listas vacías a medias). */
    private suspend fun <T> safeList(block: suspend () -> List<T>): List<T> = try { block() } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Throwable) { emptyList() }

    fun cachedIndex(): Index? = index

    // ── "Porque viste…" (igual que Android) ──

    /**
     * Películas parecidas: primero la misma saga (mismo comienzo del título) y luego del mismo
     * género (por el nombre de la categoría); si el servidor no tiene categorías por género,
     * de la misma carpeta.
     */
    suspend fun similarMovies(movie: Movie, genre: String, limit: Int = 21): List<Movie> {
        val out = LinkedHashMap<String, Movie>()
        // 1. Saga
        val base = sagaKey(movie.name)
        if (base.length >= 5) {
            val idx = runCatching { searchIndex() }.getOrNull()
            if (idx != null) {
                val saga = withContext(Dispatchers.Default) {
                    idx.movies.indices.filter { idx.movieKeys[it].startsWith(base) }.map { idx.movies[it] }
                }
                bestCopies(saga).filter { it.id != movie.id && titleKey(it.name) != titleKey(movie.name) }
                    .sortedBy { normalize(it.name) }.take(12).forEach { out.putIfAbsent(it.id, it) }
            }
        }
        // 2. Género
        val words = genreWords(genre)
        val cats = runCatching { categories(Section.VOD) }.getOrDefault(emptyList())
        val matching = if (words.isEmpty()) emptyList() else cats.filter { c ->
            words.any { w -> normalize(c.name).contains(w.take(6)) }
        }.take(4)
        val pool = LinkedHashMap<String, Movie>()
        for (c in matching) {
            runCatching { movies(c.id) }.getOrNull()?.sortedByDescending { it.added }?.take(40)?.forEach { pool.putIfAbsent(it.id, it) }
        }
        if (matching.isEmpty() && movie.categoryId.isNotBlank()) runCatching { movies(movie.categoryId) }.getOrNull()?.forEach { pool.putIfAbsent(it.id, it) }
        val seen = out.values.map { titleKey(it.name) }.toMutableSet().apply { add(titleKey(movie.name)) }
        bestCopies(pool.values.toList()).shuffled(java.util.Random(movie.id.hashCode().toLong()))
            .forEach { if (seen.add(titleKey(it.name))) out.putIfAbsent(it.id, it) }
        out.remove(movie.id)
        return out.values.take(limit)
    }

    /**
     * "Porque viste…": títulos para quien terminó [source] (película o serie).
     * 1. Lo que TMDB recomienda a quien vio ese título, SOLO si existe en este servidor.
     * 2. Se completa con la misma saga y el mismo género.
     */
    suspend fun becauseYouWatched(source: SavedItem, limit: Int = 14): List<SavedItem> {
        val isSeries = source.kind == "series"
        val out = LinkedHashMap<String, SavedItem>()
        val srcKey = titleKey(source.name)
        // 1. TMDB
        val titles = runCatching { Tmdb.related(if (isSeries) "tv" else "movie", source.name) }.getOrDefault(emptyList())
        if (titles.isNotEmpty()) {
            val idx = runCatching { searchIndex() }.getOrNull()
            if (idx != null) withContext(Dispatchers.Default) {
                if (isSeries) {
                    val byKey = HashMap<String, Series>()
                    idx.series.forEach { sr ->
                        byKey.putIfAbsent(titleKey(sr.name), sr)?.let { old ->
                            if (!old.poster.startsWith("http") && sr.poster.startsWith("http")) byKey[titleKey(sr.name)] = sr
                        }
                    }
                    titles.forEach { t ->
                        val k = titleKey(t); if (k.isEmpty() || k == srcKey) return@forEach
                        byKey[k]?.let { sr -> out.putIfAbsent(k, SavedItem("series", sr.id, sr.name, sr.poster, categoryId = sr.categoryId)) }
                    }
                } else {
                    val byKey = bestCopies(idx.movies).associateBy { titleKey(it.name) }
                    titles.forEach { t ->
                        val k = titleKey(t); if (k.isEmpty() || k == srcKey) return@forEach
                        byKey[k]?.let { m -> out.putIfAbsent(k, SavedItem("movie", m.id, m.name, m.poster, ext = m.ext, categoryId = m.categoryId)) }
                    }
                }
            }
        }
        // 2. Misma saga / mismo género
        if (out.size < limit) {
            if (isSeries) {
                val genre = runCatching { seriesInfo(source.id).genre }.getOrDefault("")
                similarSeries(source, genre, limit * 2).forEach { sr ->
                    val k = titleKey(sr.name)
                    if (k != srcKey) out.putIfAbsent(k, SavedItem("series", sr.id, sr.name, sr.poster, categoryId = sr.categoryId))
                }
            } else {
                val genre = runCatching { movieInfo(source.id).genre }.getOrDefault("")
                val movie = Movie(source.id, source.name, source.image, "", source.ext, source.categoryId, 0L)
                similarMovies(movie, genre, limit * 2).forEach { m ->
                    val k = titleKey(m.name)
                    if (k != srcKey) out.putIfAbsent(k, SavedItem("movie", m.id, m.name, m.poster, ext = m.ext, categoryId = m.categoryId))
                }
            }
        }
        return out.values.filter { it.id != source.id }.take(limit)
    }

    /** Series del mismo género (por el nombre de la categoría); si no hay, de la misma carpeta. */
    private suspend fun similarSeries(source: SavedItem, genre: String, limit: Int): List<Series> {
        val words = genreWords(genre)
        val cats = runCatching { categories(Section.SERIES) }.getOrDefault(emptyList())
        val matching = if (words.isEmpty()) emptyList() else cats.filter { c -> words.any { w -> normalize(c.name).contains(w.take(6)) } }.take(4)
        val pool = LinkedHashMap<String, Series>()
        for (c in matching) runCatching { series(c.id) }.getOrNull()?.sortedByDescending { it.updated }?.take(40)?.forEach { pool.putIfAbsent(it.id, it) }
        if (pool.isEmpty() && source.categoryId.isNotBlank()) runCatching { series(source.categoryId) }.getOrNull()?.forEach { pool.putIfAbsent(it.id, it) }
        return pool.values.filter { it.id != source.id }.shuffled(java.util.Random(source.id.hashCode().toLong())).take(limit)
    }

    companion object {
        /** Palabras de género ("Action, Comedy" → "accion", "comedia") para buscar categorías parecidas. */
        internal fun genreWords(genre: String): List<String> =
            genre.split(',', '/', '|', '&').map { normalize(it.trim()) }.filter { it.length >= 3 }
                .map { GENRES[it] ?: it }.distinct()

        /**
         * Muchos servidores repiten la misma película en varias carpetas y algunas copias
         * vienen sin carátula. De cada título se queda la copia que sí trae imagen.
         */
        internal fun bestCopies(list: List<Movie>): List<Movie> =
            list.groupBy { titleKey(it.name) }.values.map { copies ->
                copies.firstOrNull { it.poster.startsWith("http") } ?: copies.first()
            }

        /** Comienzo del título que identifica la saga: "harry potter", "rapidos y furiosos". */
        internal fun sagaKey(name: String): String {
            var n = normalize(name).replace(Regex("\\(\\d{4}\\)|\\[[^\\]]*\\]"), " ").replace(Regex("\\s+"), " ").trim()
            val colon = n.indexOf(':')
            n = if (colon >= 4) n.substring(0, colon) else {
                val words = n.split(' ')
                val keep = ArrayList<String>()
                var significant = 0
                for (w in words) {
                    keep += w
                    if (w !in STOP) significant++
                    if (significant == 2) break
                }
                keep.joinToString(" ")
            }
            // Sin números ni romanos al final ("2", "III", "parte 1")
            return n.replace(Regex("(\\s+(parte|part|capitulo|chapter))?\\s+(\\d+|i{1,3}|iv|v|vi{1,3})$"), "").trim()
        }

        private val STOP = setOf("el", "la", "los", "las", "the", "a", "an", "y", "e", "de", "del", "and", "of", "un", "una")
        /** Géneros en inglés → como suelen llamarse las categorías en español. */
        private val GENRES = mapOf(
            "action" to "accion", "comedy" to "comedia", "adventure" to "aventura", "horror" to "terror",
            "thriller" to "suspenso", "animation" to "animacion", "family" to "familia", "romance" to "romant",
            "science fiction" to "ciencia", "sci-fi" to "ciencia", "ciencia ficcion" to "ciencia", "fantasy" to "fantasia",
            "crime" to "crimen", "documentary" to "documental", "war" to "guerra", "mystery" to "misterio",
            "history" to "historia", "music" to "musica", "kids" to "infantil", "romantica" to "romant",
        )

        /** Título sin año ni etiquetas ([4K], (2023)…): para reconocer copias del mismo título. */
        fun titleKey(name: String): String =
            normalize(name).replace(Regex("\\[[^\\]]*\\]"), " ").replace(Regex("[^a-z0-9]+"), " ")
                .replace(Regex("\\b(4k|uhd|fhd|hd|sd|latino|castellano|subtitulado|dual|19\\d\\d|20\\d\\d)\\b"), " ")
                .replace(Regex("\\s+"), " ").trim()

        /** ¿Se puede ver este programa desde el inicio? (el canal guarda archivo y ya empezó). */
        fun canCatchup(ch: Channel, p: EpgItem, now: Long = System.currentTimeMillis()): Boolean =
            ch.archiveDays > 0 && p.start < now - 60_000 && p.start > now - ch.archiveDays * 86_400_000L

        /** Programa que se emite ahora (si la guía lo trae). */
        fun nowPlaying(list: List<EpgItem>, now: Long = System.currentTimeMillis()): EpgItem? =
            list.firstOrNull { now in it.start until it.end } ?: list.firstOrNull { it.end > now }

        fun nextAfter(list: List<EpgItem>, cur: EpgItem?): EpgItem? =
            cur?.let { c -> list.firstOrNull { it.start >= c.end } }

        private val MARKS = Regex("\\p{Mn}+")

        /** Texto sin tildes y en minúsculas, para buscar "accion" y encontrar "Acción". */
        fun normalize(s: String): String =
            Normalizer.normalize(s, Normalizer.Form.NFD).replace(MARKS, "").lowercase()
    }
}
