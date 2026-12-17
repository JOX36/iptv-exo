package com.jox3.iptvexo.tv.data

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withPermit
import java.text.Normalizer

// Expresiones compiladas una sola vez (antes se compilaban en cada llamada: gastaban memoria en el TV box)
private val RX_TVREPO_1 = Regex("\\(\\d{4}\\)|\\[[^\\]]*\\]")
private val RX_TVREPO_2 = Regex("\\s+")
private val RX_TVREPO_3 = Regex("(\\s+(parte|part|capitulo|chapter))?\\s+(\\d+|i{1,3}|iv|v|vi{1,3})$")
private val RX_TVREPO_4 = Regex("\\[[^\\]]*\\]")
private val RX_TVREPO_5 = Regex("[^a-z0-9]+")
private val RX_TVREPO_6 = Regex("\\b(4k|uhd|fhd|hd|sd|latino|castellano|subtitulado|dual|19\\d\\d|20\\d\\d)\\b")

/**
 * Datos de la cuenta activa con caché en memoria: cada categoría se pide al
 * servidor una sola vez por sesión, y la guía (EPG) se guarda 5 minutos.
 */
class TvRepo(private val context: android.content.Context, val api: XtreamApi, val library: LibraryStore) {

    private val lock = Mutex()
    private val categories = HashMap<Section, List<Category>>()
    private val channels = HashMap<String, List<Channel>>()
    private val movies = HashMap<String, List<Movie>>()
    private val series = HashMap<String, List<Series>>()
    private val epg = HashMap<String, Pair<Long, List<EpgItem>>>()
    /** Como mucho 3 peticiones de guía a la vez, para no saturar el servidor. */
    private val epgPermits = Semaphore(3)

    /** Para renovar por detrás lo que se mostró guardado del equipo. */
    private val bg = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    /**
     * Categorías: lo guardado en el equipo (si tiene menos de 12 h) se muestra enseguida y se
     * renueva por detrás; si no hay, se pide al servidor. Si el servidor falla, lo guardado aunque sea viejo.
     */
    suspend fun categories(s: Section): List<Category> =
        lock.withLock { categories[s] } ?: loadCategories(s).also { list ->
            lock.withLock { categories[s] = list }
            if (s == Section.LIVE) {
                startExternalEpg(list)
                // Categorías de adultos: sus canales salen de "Canales recientes"
                Adult.learn(library.accountKey, list)
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { library.purgeAdultRecents() }
            }
        }

    /**
     * Categorías como las organizó el perfil: sin las ocultas, en su orden y con sus nombres.
     * (Si se ocultaron todas, se muestran todas.)
     */
    suspend fun shownCategories(s: Section): List<Category> {
        // Perfil infantil: solo las categorías para niños (aunque queden pocas o ninguna)
        if (Kids.on()) return organized(s).filter { Kids.allowed(it) }
        return organized(s)
    }

    private suspend fun organized(s: Section): List<Category> {
        val all = categories(s)
        val p = library.catPrefs(s)
        if (p.hidden.isEmpty() && p.order.isEmpty() && p.names.isEmpty()) return all
        val pos = p.order.withIndex().associate { it.value to it.index }
        val out = all.filter { it.id !in p.hidden }
            .sortedBy { pos[it.id] ?: (100_000 + all.indexOf(it)) }
            .map { c -> p.names[c.id]?.takeIf { it.isNotBlank() }?.let { c.copy(name = it) } ?: c }
        return out.ifEmpty { all }
    }

    private suspend fun loadCategories(s: Section): List<Category> {
        val acc = api.account
        val disk = kotlinx.coroutines.withContext(Dispatchers.IO) { DiskCatalog.categories(context, acc, s) }
        if (disk != null && disk.ageMs < 12 * 3600_000L) {
            api.rememberCategories(s, disk.list)
            bg.launch {
                val fresh = runCatching { api.categories(s) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return@launch
                DiskCatalog.saveCategories(context, acc, s, fresh)
                if (fresh != disk.list) {
                    lock.withLock { categories[s] = fresh }
                    kotlinx.coroutines.withContext(Dispatchers.Main) { library.catVersion.intValue++ }   // la pantalla se actualiza
                }
            }
            return disk.list
        }
        return try {
            api.categories(s).also { kotlinx.coroutines.withContext(Dispatchers.IO) { DiskCatalog.saveCategories(context, acc, s, it) } }
        } catch (e: Exception) {
            disk?.list?.also { api.rememberCategories(s, it) } ?: throw e
        }
    }

    /**
     * Canales de una categoría: igual que las categorías (lo guardado de menos de 6 h se muestra
     * enseguida y se renueva por detrás; si el servidor falla, lo guardado aunque sea viejo).
     */
    suspend fun channels(catId: String): List<Channel> =
        (lock.withLock { channels[catId] } ?: loadChannels(catId).also { lock.withLock { channels[catId] = it } })
            .let { WatchBook.arrange(api.account, it) }   // los caídos (según el vigilante) al final

    private suspend fun loadChannels(catId: String): List<Channel> {
        val acc = api.account
        val disk = kotlinx.coroutines.withContext(Dispatchers.IO) { DiskCatalog.channels(context, acc, catId) }
        if (disk != null && disk.ageMs < 6 * 3600_000L) {
            bg.launch {
                val fresh = runCatching { api.channels(catId) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return@launch
                DiskCatalog.saveChannels(context, acc, catId, fresh)
                lock.withLock { channels[catId] = fresh }
            }
            return disk.list
        }
        return try {
            api.channels(catId).also { kotlinx.coroutines.withContext(Dispatchers.IO) { DiskCatalog.saveChannels(context, acc, catId, it) } }
        } catch (e: Exception) {
            disk?.list ?: throw e
        }
    }

    suspend fun movies(catId: String): List<Movie> =
        lock.withLock { movies[catId] } ?: api.movies(catId).also { lock.withLock { movies[catId] = it } }

    suspend fun series(catId: String): List<Series> =
        lock.withLock { series[catId] } ?: api.series(catId).also { lock.withLock { series[catId] = it } }

    // ── Guía (EPG) ──
    // Primero la del servidor; si no trae nada, la guía de internet por país
    // (ExternalEpg, la misma de JOX3 Verifier).

    /** Sube cuando termina de descargarse la guía de internet: la interfaz vuelve a pedirla. */
    val epgVersion = androidx.compose.runtime.mutableIntStateOf(0)
    private val catCountry = HashMap<String, String>()

    @Volatile private var epgCodes: List<String> = emptyList()

    /** Países de la guía de internet de este servidor ("co,us"…), para compartir "Lo mejor de hoy". */
    fun epgCountries(): String = epgCodes.sorted().joinToString(",")

    /** Un solo aviso por pantalla (aunque se pida muchas veces mientras descarga). */
    private val onExternalReady: () -> Unit = {
        // Los canales que quedaron sin guía se vuelven a consultar
        synchronized(epg) { epg.entries.removeAll { it.value.second.isEmpty() } }
        android.os.Handler(android.os.Looper.getMainLooper()).post { epgVersion.intValue++ }
    }

    private fun startExternalEpg(liveCats: List<Category>) {
        synchronized(catCountry) { liveCats.forEach { catCountry[it.id] = EpgCountries.ofCategory(it.raw) } }
        epgCodes = EpgCountries.filesFor(liveCats)
        ExternalEpg.lowMemory = ServerHub.lowMemory(context)
        // Canales que la IA empareja después: se vuelve a pedir su guía
        ExternalEpg.onAiPicked = onExternalReady
        requestExternal()
        // Guía completa del servidor (si la tiene): solo los canales que existen en él
        ServerEpg.ensure(context, api, ids = {
            kotlinx.coroutines.runBlocking { runCatching { api.channels().map { it.epgId } }.getOrDefault(emptyList()).toSet() }
        }, onReady = onExternalReady)
    }

    /** Pide (o vuelve a pedir) la guía de internet; al estar lista, la interfaz la consulta otra vez. */
    private fun requestExternal() {
        val codes = epgCodes.ifEmpty { return }
        ExternalEpg.ensure(context, codes, onExternalReady)
    }

    // ── Ver desde el inicio (catch-up) ──
    @Volatile private var serverTz: java.util.TimeZone? = null

    /** Zona horaria del servidor (la del equipo si no la informa). */
    suspend fun serverTimeZone(): java.util.TimeZone = serverTz ?: run {
        val id = runCatching { api.serverInfo().timezone }.getOrDefault("")
        val tz = id.takeIf { it.isNotBlank() }?.let { java.util.TimeZone.getTimeZone(it) }
            ?.takeIf { it.id == id || id.isEmpty() } ?: java.util.TimeZone.getDefault()
        serverTz = tz
        tz
    }

    /** ¿Se puede ver este programa desde el inicio? (el canal guarda archivo y ya empezó). */
    fun canCatchup(ch: Channel, p: EpgItem, now: Long = System.currentTimeMillis()): Boolean =
        ch.archiveDays > 0 && p.start < now - 60_000 && p.start > now - ch.archiveDays * 86_400_000L

    // ── Elegir la guía de un canal a mano ──
    class GuideChoice(val key: String, val label: String, val selected: Boolean,
                      val name: String = label, val now: String = "", val next: String = "", val match: String = "",
                      /** Avance del programa de ahora (0..1, -1 si no hay) y su horario ("2:00 – 4:00 p. m."). */
                      val progress: Float = -1f, val nowTime: String = "")

    suspend fun guideChoices(ch: Channel): List<GuideChoice> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        val manual = ExternalEpg.manualFor(context, ch.name)
        val now = System.currentTimeMillis() / 1000
        val byKey = ExternalEpg.channels().associateBy { it.key }
        fun choice(c: ExternalEpg.Chan, match: String = ""): GuideChoice {
            val cur = c.progs.firstOrNull { now in it.start until it.stop }
            val nxt = c.progs.firstOrNull { it.start >= (cur?.stop ?: now) }
            val name = ExternalEpg.displayName(c) + " · " + ExternalEpg.sourceName(c)
            val nowT = cur?.let { (it.title + (it.episode.takeIf { e -> e.isNotBlank() }?.let { e -> " — $e" } ?: "")) }.orEmpty()
            val nextT = nxt?.let { java.text.SimpleDateFormat("h:mm a", java.util.Locale("es")).format(java.util.Date(it.start * 1000)) + " " + it.title }.orEmpty()
            val label = (if (match.isNotBlank()) "⚽ " else "") + name +
                (if (nowT.isNotBlank()) "\nAhora: $nowT" else "") + (if (nextT.isNotBlank()) "\nLuego: $nextT" else "")
            val hm = java.text.SimpleDateFormat("h:mm a", java.util.Locale("es"))
            val prog = cur?.let { ((now - it.start).toFloat() / (it.stop - it.start).coerceAtLeast(1)).coerceIn(0f, 1f) } ?: -1f
            val time = cur?.let { hm.format(java.util.Date(it.start * 1000)) + " – " + hm.format(java.util.Date(it.stop * 1000)) }.orEmpty()
            return GuideChoice(c.key, label, manual == c.key, name, nowT, nextT, match, prog, time)
        }
        buildList {
            add(GuideChoice("", "Automática (la que elige la app)", manual.isEmpty()))
            // ⚽ Guías que ahora mismo dan un partido en juego (para arreglar el canal del partido)
            val seen = HashSet<String>()
            Matches.guidesNow().forEach { (k, label) -> byKey[k]?.let { c -> if (seen.add(k)) add(choice(c, label)) } }
            ExternalEpg.candidates(ch.name, limit = 30).forEach { c -> if (seen.add(c.key)) add(choice(c)) }
            // Que la IA mire el canal ahora mismo y elija la guía
            add(GuideChoice(AI_GUIDE, "🤖 Pedir a la IA que busque la guía de lo que se ve", false))
            // Buscar en las guías de otros países (lo que no se cargó por memoria)
            if (!ExternalEpg.searchedMore(ch.name))
                add(GuideChoice(MORE_GUIDES, if (ExternalEpg.searchingMore) "Buscando en más guías…" else "🔎 Buscar en más guías (Argentina, México, EE. UU., España…)", false))
            add(GuideChoice("none", "Este canal no tiene guía", manual == "none"))
        }
    }

    /** Guarda la elección y vuelve a cargar la guía del canal. */
    fun chooseGuide(ch: Channel, key: String) {
        if (key == AI_GUIDE) {
            val app = context
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
                android.widget.Toast.makeText(app, "La IA está mirando el canal…", android.widget.Toast.LENGTH_SHORT).show()
                val msg = com.jox3.iptvexo.tv.player.AutoGuide.check(app, this@TvRepo, ch, force = true)
                android.widget.Toast.makeText(app, msg, android.widget.Toast.LENGTH_LONG).show()
                epg.remove(ch.id); epgVersion.intValue++
            }
            return
        }
        if (key == MORE_GUIDES) {
            ExternalEpg.searchMore(context, ch.name) { epgVersion.intValue++ }
            epgVersion.intValue++
            return
        }
        ExternalEpg.setManual(context, ch.name, key)
        synchronized(epg) { epg.remove(ch.id) }
        android.os.Handler(android.os.Looper.getMainLooper()).post { epgVersion.intValue++ }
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
        val manual = ExternalEpg.manualFor(context, ch.name)
        if (manual == "none") { synchronized(epg) { epg[ch.id] = System.currentTimeMillis() to emptyList() }; return emptyList() }
        if (manual.isNotEmpty() && ExternalEpg.isReady()) {
            val picked = ExternalEpg.match(context, ch.name, null)?.progs?.filter { it.stop > nowSec - 4 * 3600 && it.start < nowSec + 12 * 3600 }
                ?.map { it.toItem() }.orEmpty()
            if (picked.isNotEmpty()) { synchronized(epg) { epg[ch.id] = System.currentTimeMillis() to picked }; return picked }
        }
        // 1. Guía completa del servidor (xmltv.php), si la tiene para este canal
        val full = ServerEpg.lookup(api.account, ch.epgId)?.filter { it.stop > nowSec - 4 * 3600 }?.map { it.toItem() }.orEmpty()
        // 2. Si no, la guía corta del servidor (14 programas)
        val server = full.ifEmpty {
            epgPermits.withPermit {
                try { api.shortEpg(ch.id, 14) } catch (e: Exception) { emptyList() }
            }
        }
        // 3. Guía de internet (siempre que esté): sirve para completar la del servidor o reemplazarla
        if (!ExternalEpg.isReady() && !ExternalEpg.loading) requestExternal()
        val internet = if (!ExternalEpg.isReady()) emptyList() else {
            val hint = synchronized(catCountry) { catCountry[ch.categoryId] }
            // El emparejamiento por nombre recorre muchas claves: fuera del hilo principal
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                try {
                    ExternalEpg.match(context, ch.name, ch.epgId.ifBlank { null }, hint?.ifBlank { null })
                        ?.progs?.filter { it.stop > nowSec - 4 * 3600 && it.start < nowSec + 24 * 3600 }
                        ?.map { it.toItem() }
                        .orEmpty()
                } catch (e: Exception) { emptyList() }
            }
        }
        // 4. Juntas: base + datos que falten + huecos rellenados
        val merged = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { EpgMerge.merge(server, internet) }
        // 5. Partidos de la programación de TV: se ponen encima de lo que diga la guía a esa hora,
        //    salvo que la guía ya nombre el partido (la guía de muchos canales deportivos está mal o vacía)
        val games = runCatching { Matches.programsFor(ch.name) }.getOrDefault(emptyList())
        val list = if (games.isEmpty()) merged else {
            val keep = merged.filter { p -> games.none { g -> p.start < g.end && p.end > g.start } }
            (keep + games).sortedBy { it.start }
        }
        synchronized(epg) {
            epg[ch.id] = System.currentTimeMillis() to list
            // Tope: la guía de los 300 canales más recientes (antes crecía sin límite)
            if (epg.size > 300) epg.entries.sortedBy { it.value.first }.take(epg.size - 300).map { it.key }.forEach { epg.remove(it) }
        }
        return list
    }

    /** Programa que se emite ahora (si la guía lo trae). */
    fun nowPlaying(list: List<EpgItem>): EpgItem? {
        val now = System.currentTimeMillis()
        return list.firstOrNull { now in it.start until it.end } ?: list.firstOrNull { it.end > now }
    }

    fun nextAfter(list: List<EpgItem>, cur: EpgItem?): EpgItem? =
        cur?.let { c -> list.firstOrNull { it.start >= c.end } }

    // ── Búsqueda en todo el catálogo ──
    /** Catálogo completo con los nombres ya normalizados (sin tildes): buscar es solo comparar texto. */
    class Index(val channels: List<Channel>, val movies: List<Movie>, val series: List<Series>) {
        val channelKeys: List<String> = channels.map { normalize(it.name) }
        val movieKeys: List<String> = movies.map { normalize(it.name) }
        val seriesKeys: List<String> = series.map { normalize(it.name) }
    }

    @Volatile private var index: Index? = null

    /**
     * El catálogo completo se arma UNA vez, en segundo plano y aparte de quien lo pidió:
     * si esa pantalla se cierra (p. ej. se pasa del Inicio al Buscador), la descarga sigue y
     * el Buscador la aprovecha. Antes se cancelaba a medias y el Buscador empezaba de cero:
     * con catálogos grandes o datos móviles se quedaba en "Preparando la búsqueda…".
     */
    private val indexScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    @Volatile private var building: kotlinx.coroutines.Deferred<Index>? = null

    /** El catálogo completo solo si ya está listo (no lo descarga). */
    fun peekIndex(): Index? = index

    /** Catálogo completo para buscar. Se arma una sola vez y de a una lista (menos memoria). */
    /**
     * Carátula actual de lo guardado (Continuar viendo, Porque viste…). Lo guardado puede quedar
     * sin imagen (si se abrió desde un sitio sin carátula) o con un enlace viejo del servidor:
     * aquí se busca la que tiene hoy el catálogo. Devuelve "tipo:id" → imagen, solo las que cambian.
     */
    suspend fun freshImages(items: List<SavedItem>): Map<String, String> {
        if (items.isEmpty()) return emptyMap()
        // No descarga el catálogo completo para esto (pesa mucho con datos móviles): usa el índice si
        // ya está, y si no, solo las categorías de lo guardado (ya suelen estar en memoria)
        val idx = peekIndex()
        val movieList: List<Movie>; val seriesList: List<Series>
        if (idx != null) { movieList = idx.movies; seriesList = idx.series }
        else {
            val mCats = items.filter { it.kind == "movie" && it.categoryId.isNotBlank() }.map { it.categoryId }.distinct().take(6)
            val sCats = items.filter { it.kind == "series" && it.categoryId.isNotBlank() }.map { it.categoryId }.distinct().take(6)
            movieList = mCats.flatMap { runCatching { movies(it) }.getOrDefault(emptyList()) }
            seriesList = sCats.flatMap { runCatching { series(it) }.getOrDefault(emptyList()) }
        }
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val ids = items.flatMap { listOf(it.id, it.seriesId) }.toSet()
            val mv = movieList.filter { it.id in ids }.associateBy { it.id }
            val sr = seriesList.filter { it.id in ids }.associateBy { it.id }
            items.mapNotNull { s ->
                val p = when (s.kind) {
                    "movie" -> mv[s.id]?.poster
                    "series" -> sr[s.id]?.poster
                    "episode" -> sr[s.seriesId]?.poster
                    else -> null
                }
                p?.takeIf { it.isNotBlank() && it != s.image }?.let { s.kind + ":" + s.id to it }
            }.toMap()
        }
    }

    suspend fun searchIndex(): Index {
        index?.let { return it }
        val job = synchronized(this) {
            building ?: indexScope.async {
                // Primero lo guardado en el equipo (al instante); si es de hace más de 6 h, se renueva aparte
                CatalogCache.load(context, api.account)?.let { saved ->
                    index = saved
                    // Logos de reemplazo para los canales del catálogo guardado (por si sus enlaces están rotos)
                    ChannelLogos.warm(saved.channels.map { it.name })
                    if ((CatalogCache.age(context, api.account) ?: Long.MAX_VALUE) > CatalogCache.REFRESH_AGE) indexScope.launch { download(save = true) }
                    return@async saved
                }
                download(save = true)
            }.also { building = it }
        }
        return try { job.await() } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException && job.isActive) throw e   // se cerró la pantalla: la descarga sigue
            synchronized(this) { if (building === job) building = null }                 // falló: el próximo intento empieza de nuevo
            throw e
        }
    }

    /** Descarga el catálogo completo (de a una lista: menos memoria) y lo guarda en el equipo. */
    private suspend fun download(save: Boolean): Index {
        val ch = safeList { api.channels() }
        val mv = safeList { api.movies() }
        val sr = safeList { api.series() }
        val idx = Index(ch, mv, sr)
        // Si todo vino vacío (sin internet), no se pisa lo que ya había
        if (ch.isEmpty() && mv.isEmpty() && sr.isEmpty()) index?.let { return it }
        index = idx
        if (save) kotlinx.coroutines.withContext(Dispatchers.IO) { CatalogCache.save(context, api.account, idx) }
        return idx
    }

    /** Como runCatching, pero sin tragarse la cancelación (para no dejar listas vacías a medias). */
    private suspend fun <T> safeList(block: suspend () -> List<T>): List<T> = try { block() } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Throwable) { emptyList() }

    /**
     * Recomendaciones para una película:
     * 1. Primero, las de la MISMA SAGA (p. ej. todas las de Harry Potter), buscadas
     *    en todo el catálogo por el comienzo del título.
     * 2. Luego, parecidas por GÉNERO: solo de las categorías cuyo nombre coincide con
     *    los géneros de la película ("Acción", "Comedia"…; también en inglés). Si el
     *    servidor no tiene categorías por género, de la misma carpeta.
     */
    suspend fun similarMovies(movie: Movie, genre: String, limit: Int = 21): List<Movie> {
        val out = LinkedHashMap<String, Movie>()
        // 1. Saga
        val base = sagaKey(movie.name)
        if (base.length >= 5) {
            val idx = runCatching { searchIndex() }.getOrNull()
            if (idx != null) {
                val saga = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    idx.movies.indices.filter { idx.movieKeys[it].startsWith(base) }.map { idx.movies[it] }
                }
                bestCopies(saga).filter { it.id != movie.id && titleKey(it.name) != titleKey(movie.name) }
                    .sortedBy { normalize(it.name) }.take(12).forEach { out.addIfAbsent(it.id, it) }
            }
        }
        // 2. Género
        val words = genre.split(',', '/', '|', '&').map { normalize(it.trim()) }.filter { it.length >= 3 }
            .map { GENRES[it] ?: it }.distinct()
        val cats = runCatching { categories(Section.VOD) }.getOrDefault(emptyList())
        val matching = if (words.isEmpty()) emptyList() else cats.filter { c ->
            words.any { w -> normalize(c.name).contains(w.take(6)) }
        }.take(4)
        val pool = LinkedHashMap<String, Movie>()
        for (c in matching) {
            runCatching { movies(c.id) }.getOrNull()?.sortedByDescending { it.added }?.take(40)?.forEach { pool.addIfAbsent(it.id, it) }
        }
        if (matching.isEmpty()) runCatching { movies(movie.categoryId) }.getOrNull()?.forEach { pool.addIfAbsent(it.id, it) }
        val seen = out.values.map { titleKey(it.name) }.toMutableSet().apply { add(titleKey(movie.name)) }
        bestCopies(pool.values.toList()).shuffled(java.util.Random(movie.id.hashCode().toLong()))
            .forEach { if (seen.add(titleKey(it.name))) out.addIfAbsent(it.id, it) }
        out.remove(movie.id)
        return out.values.take(limit)
    }

    /**
     * "Porque viste…": títulos para quien terminó [source] (película o serie).
     * 1. Lo que TMDB recomienda a quien vio ese título, SOLO si existe en este servidor.
     * 2. Se completa con la misma saga y el mismo género (como "Películas similares").
     */
    suspend fun becauseYouWatched(ctx: android.content.Context, source: SavedItem, limit: Int = 14): List<SavedItem> {
        val isSeries = source.kind == "series"
        val out = LinkedHashMap<String, SavedItem>()
        val srcKey = titleKey(source.name)
        // 1. TMDB
        val titles = runCatching { Tmdb.related(ctx, if (isSeries) "tv" else "movie", source.name) }.getOrDefault(emptyList())
        if (titles.isNotEmpty() && !ServerHub.lowMemory(ctx)) {
            val idx = runCatching { searchIndex() }.getOrNull()
            if (idx != null) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                if (isSeries) {
                    val byKey = HashMap<String, Series>()
                    idx.series.forEach { sr -> byKey.addIfAbsent(titleKey(sr.name), sr)?.let { old -> if (!old.poster.startsWith("http") && sr.poster.startsWith("http")) byKey[titleKey(sr.name)] = sr } }
                    titles.forEach { t ->
                        val k = titleKey(t); if (k.isEmpty() || k == srcKey) return@forEach
                        byKey[k]?.let { sr -> out.addIfAbsent(k, SavedItem("series", sr.id, sr.name, sr.poster, categoryId = sr.categoryId)) }
                    }
                } else {
                    val byKey = bestCopies(idx.movies).associateBy { titleKey(it.name) }
                    titles.forEach { t ->
                        val k = titleKey(t); if (k.isEmpty() || k == srcKey) return@forEach
                        byKey[k]?.let { m -> out.addIfAbsent(k, SavedItem("movie", m.id, m.name, m.poster, ext = m.ext, categoryId = m.categoryId)) }
                    }
                }
            }
        }
        // 2. Misma saga / mismo género
        if (out.size < limit) {
            if (isSeries) {
                val genre = runCatching { api.seriesInfo(source.id).genre }.getOrDefault("")
                similarSeries(source, genre, limit * 2).forEach { sr ->
                    val k = titleKey(sr.name)
                    if (k != srcKey) out.addIfAbsent(k, SavedItem("series", sr.id, sr.name, sr.poster, categoryId = sr.categoryId))
                }
            } else {
                val genre = runCatching { api.movieInfo(source.id).genre }.getOrDefault("")
                val movie = Movie(source.id, source.name, source.image, "", source.ext, source.categoryId, 0L)
                similarMovies(movie, genre, limit * 2).forEach { m ->
                    val k = titleKey(m.name)
                    if (k != srcKey) out.addIfAbsent(k, SavedItem("movie", m.id, m.name, m.poster, ext = m.ext, categoryId = m.categoryId))
                }
            }
        }
        return out.values.filter { it.id != source.id }.take(limit)
    }

    /** Series del mismo género (por el nombre de la categoría); si no hay, de la misma carpeta. */
    private suspend fun similarSeries(source: SavedItem, genre: String, limit: Int): List<Series> {
        val words = genre.split(',', '/', '|', '&').map { normalize(it.trim()) }.filter { it.length >= 3 }
            .map { GENRES[it] ?: it }.distinct()
        val cats = runCatching { categories(Section.SERIES) }.getOrDefault(emptyList())
        val matching = if (words.isEmpty()) emptyList() else cats.filter { c -> words.any { w -> normalize(c.name).contains(w.take(6)) } }.take(4)
        val pool = LinkedHashMap<String, Series>()
        for (c in matching) runCatching { series(c.id) }.getOrNull()?.sortedByDescending { it.updated }?.take(40)?.forEach { pool.addIfAbsent(it.id, it) }
        if (pool.isEmpty() && source.categoryId.isNotBlank()) runCatching { series(source.categoryId) }.getOrNull()?.forEach { pool.addIfAbsent(it.id, it) }
        return pool.values.filter { it.id != source.id }.shuffled(java.util.Random(source.id.hashCode().toLong())).take(limit)
    }

    /**
     * Muchos servidores repiten la misma película en varias carpetas y algunas copias
     * vienen sin carátula. De cada título se queda la copia que sí trae imagen.
     */
    private fun bestCopies(list: List<Movie>): List<Movie> =
        list.groupBy { titleKey(it.name) }.values.map { copies ->
            copies.firstOrNull { it.poster.startsWith("http") } ?: copies.first()
        }

    /** Comienzo del título que identifica la saga: "harry potter", "rapidos y furiosos", "matchbox". */
    private fun sagaKey(name: String): String {
        var n = normalize(name).replace(RX_TVREPO_1, " ").replace(RX_TVREPO_2, " ").trim()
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
        return n.replace(RX_TVREPO_3, "").trim()
    }

    /** Películas recientes de la cuenta (para el inicio). */
    /**
     * Catálogo para buscar según el perfil: el infantil solo ve lo de sus categorías.
     */
    suspend fun profileIndex(): Index {
        val idx = searchIndex()
        if (!Kids.on()) return idx
        val live = categories(Section.LIVE).filter { Kids.allowed(it) }.map { it.id }.toSet()
        val vod = categories(Section.VOD).filter { Kids.allowed(it) }.map { it.id }.toSet()
        val ser = categories(Section.SERIES).filter { Kids.allowed(it) }.map { it.id }.toSet()
        return Index(idx.channels.filter { it.categoryId in live }, idx.movies.filter { it.categoryId in vod },
            idx.series.filter { it.categoryId in ser })
    }

    suspend fun latestMovies(limit: Int = 24): List<Movie> {
        val cats = if (Kids.on()) shownCategories(Section.VOD) else categories(Section.VOD)
        val first = cats.firstOrNull() ?: return emptyList()
        return movies(first.id).sortedByDescending { it.added }.take(limit)
    }

    suspend fun latestSeries(limit: Int = 24): List<Series> {
        val cats = if (Kids.on()) shownCategories(Section.SERIES) else categories(Section.SERIES)
        val first = cats.firstOrNull() ?: return emptyList()
        return series(first.id).sortedByDescending { it.updated }.take(limit)
    }

    companion object {
        const val MORE_GUIDES = "__more"
        const val AI_GUIDE = "__ai"
        /** Título sin año ni etiquetas ([4K], (2023)…): para reconocer copias de la misma película. */
        fun titleKey(name: String): String =
            normalize(name).replace(RX_TVREPO_4, " ").replace(RX_TVREPO_5, " ")
                .replace(RX_TVREPO_6, " ")
                .replace(RX_TVREPO_2, " ").trim()

        /** Texto sin tildes y en minúsculas, para buscar "accion" y encontrar "Acción". */
        private val MARKS = Regex("\\p{Mn}+")
        private val STOP = setOf("el", "la", "los", "las", "the", "a", "an", "y", "e", "de", "del", "and", "of", "un", "una")
        /** Géneros en inglés → como suelen llamarse las categorías en español. */
        private val GENRES = mapOf(
            "action" to "accion", "comedy" to "comedia", "adventure" to "aventura", "horror" to "terror",
            "thriller" to "suspenso", "animation" to "animacion", "family" to "familia", "romance" to "romant",
            "science fiction" to "ciencia", "sci-fi" to "ciencia", "ciencia ficcion" to "ciencia", "fantasy" to "fantasia",
            "crime" to "crimen", "documentary" to "documental", "war" to "guerra", "mystery" to "misterio",
            "history" to "historia", "music" to "musica", "kids" to "infantil", "romantica" to "romant",
        )
        fun normalize(s: String): String =
            Normalizer.normalize(s, Normalizer.Form.NFD).replace(MARKS, "").lowercase()
    }
}

/** Como `putIfAbsent`, pero funciona también en Android 5 y 6 (allí `putIfAbsent` no existe y cerraba la app). */
private fun <K, V> MutableMap<K, V>.addIfAbsent(key: K, value: V): V? {
    val old = this[key]
    if (old == null) this[key] = value
    return old
}
