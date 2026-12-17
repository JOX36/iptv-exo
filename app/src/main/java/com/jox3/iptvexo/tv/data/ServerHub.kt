package com.jox3.iptvexo.tv.data

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

// Expresiones compiladas una sola vez (antes se compilaban en cada llamada: gastaban memoria en el TV box)
private val RX_SERVERHUB_1 = Regex("[^a-z0-9]+")
private val RX_SERVERHUB_2 = Regex("\\b(4k|uhd|2160)\\b")
private val RX_SERVERHUB_3 = Regex("\\b(fhd|1080p?)\\b")
private val RX_SERVERHUB_4 = Regex("\\bhd\\b")
private val RX_SERVERHUB_5 = Regex("\\bsd\\b")
private val RX_SERVERHUB_6 = Regex("\\blat\\b")
private val RX_SERVERHUB_7 = Regex("\\b(sub|subtitulad[ao]|vose)\\b")

/**
 * Varios servidores a la vez (cada cuenta guardada es un "servidor"):
 * - Estado de cada uno: si responde, en cuánto tiempo, cuándo vence y conexiones.
 * - Buscador universal: el catálogo de los otros servidores se descarga en segundo
 *   plano (una vez por sesión) y la búsqueda junta los resultados de todos. Cada
 *   título sale una sola vez, con los servidores donde está.
 * - Abrir algo de otro servidor: se cambia a ese servidor y, ya adentro, se abre
 *   ([pendingOpen]). Así favoritos, progreso e historial quedan en su servidor.
 *
 * Es un objeto del proceso: lo comparten la interfaz de TV y la del celular.
 */
object ServerHub {
    /** Desde aquí la respuesta cuenta como lenta (naranja). */
    const val SLOW_MS = 1500L

    // ── Qué están dando en un canal de cualquier servidor (buscador y "¿De qué servidor?") ──

    /**
     * Lo que dan en una señal. [next] = según la guía no hay nada al aire y es lo que sigue.
     * [fixed] = la guía de ese servidor venía corrida de hora y se tomó la de la mayoría.
     */
    data class NowInfo(val title: String, val next: Boolean = false, val fixed: Boolean = false) {
        /** Texto corto: el programa, "Sigue: X" (nada al aire según la guía) o "" sin guía. */
        fun label(): String = when {
            title.isEmpty() -> ""
            next -> "Sigue: $title"
            else -> title
        }
    }

    private val schedCache = HashMap<String, Pair<Long, List<EpgItem>>>()
    private val nowPermits = kotlinx.coroutines.sync.Semaphore(3)
    /** Cuánto está corrida la guía de cada servidor (ms que hay que sumarle). Se aprende comparando. */
    private val epgShift = HashMap<String, Long>()

    /** Corrimiento conocido de la guía de ese servidor (0 si está bien o no se sabe). */
    fun shiftOf(acc: Account): Long = synchronized(epgShift) { epgShift[acc.key] } ?: 0L

    /** Programas de esa señal según SU servidor (se guardan 3 minutos; sin guía, 1 minuto). */
    private suspend fun scheduleOf(c: Copy): List<EpgItem> {
        val key = c.account.key + "|" + c.id
        synchronized(schedCache) { schedCache[key] }?.let { (t, v) ->
            if (System.currentTimeMillis() - t < if (v.isEmpty()) 60_000 else 180_000) return v
        }
        val items = nowPermits.withPermit {
            runCatching { XtreamApi(c.account).shortEpg(c.id, 8) }.getOrDefault(emptyList())
        }.sortedBy { it.start }
        synchronized(schedCache) { schedCache[key] = System.currentTimeMillis() to items }
        return items
    }

    private suspend fun webSchedule(ctx: Context, name: String): List<EpgItem> =
        if (!ExternalEpg.isReady()) emptyList() else withContext(Dispatchers.Default) {
            runCatching { ExternalEpg.match(ctx, name, null, null)?.progs?.map { it.toItem() }.orEmpty() }.getOrDefault(emptyList())
        }

    private fun norm(t: String) = TvRepo.normalize(t).replace(RX_SERVERHUB_1, " ").trim()
    private fun onAir(items: List<EpgItem>, now: Long, shift: Long = 0L) =
        items.firstOrNull { now >= it.start + shift && now < it.end + shift }

    /**
     * Cuánto está corrida la lista [mine] frente a [ref] (ms que hay que sumarle a [mine]): se busca un
     * mismo programa en las dos, el más cercano a ahora. null = no tienen programas en común.
     */
    internal fun offsetAgainst(mine: List<EpgItem>, ref: List<EpgItem>, now: Long): Long? {
        var bestD: Long? = null
        var bestDist = Long.MAX_VALUE
        for (r in ref) {
            val n = norm(r.title)
            if (n.length < 3) continue
            for (m in mine) {
                if (norm(m.title) != n) continue
                val d = r.start - m.start
                if (kotlin.math.abs(d) > 14 * 3600_000L) continue
                val dist = kotlin.math.abs(r.start - now)
                if (dist < bestDist) { bestDist = dist; bestD = d }
            }
        }
        // Redondeado a 5 minutos
        return bestD?.let { Math.round(it / 300_000.0) * 300_000L }
    }

    /**
     * Qué dan ahora en cada señal de un mismo canal (clave: servidor|id). Si un servidor tiene la guía
     * corrida de hora, se usa la de la mayoría (los demás servidores y la guía de internet).
     */
    suspend fun nowForCopies(ctx: Context, copies: List<Copy>): Map<String, NowInfo> = kotlinx.coroutines.coroutineScope {
        val live = copies.filter { it.kind == "live" }.distinctBy { it.account.key + "|" + it.id }
        if (live.isEmpty()) return@coroutineScope emptyMap()
        val webD = async { webSchedule(ctx, live.first().name) }
        val lists = live.map { c -> async { c to scheduleOf(c) } }.map { it.await() }
        val web = webD.await()
        val now = System.currentTimeMillis()

        // Votos: lo que está al aire en cada guía (internet pesa un poco más para desempatar)
        val votes = HashMap<String, Double>()
        lists.forEach { (c, items) -> onAir(items, now, shiftOf(c.account))?.let { votes.merge(norm(it.title), 1.0, Double::plus) } }
        val webNow = onAir(web, now)
        webNow?.let { votes.merge(norm(it.title), 1.5, Double::plus) }
        val top = votes.maxByOrNull { it.value }
        // Mayoría: al menos dos guías de acuerdo (o internet + una), o una sola guía en total
        val consensus = top?.takeIf { it.value >= 2.0 || votes.size == 1 }?.key
        // Lista de referencia: la de internet si dice lo mismo; si no, la primera señal que coincide
        val ref: List<EpgItem>? = consensus?.let { k ->
            if (webNow != null && norm(webNow.title) == k) web
            else lists.firstOrNull { (c, its) -> onAir(its, now, shiftOf(c.account))?.let { p -> norm(p.title) == k } == true }
                ?.let { (c, its) ->
                    val sh = shiftOf(c.account)
                    if (sh == 0L) its else its.map { p -> p.copy(start = p.start + sh, end = p.end + sh) }
                }
        }

        val out = HashMap<String, NowInfo>()
        for ((c, items) in lists) {
            val key = c.account.key + "|" + c.id
            if (items.isEmpty()) {   // sin guía propia: la de internet
                out[key] = webNow?.let { NowInfo(it.title) } ?: web.firstOrNull { it.start > now }?.let { NowInfo(it.title, next = true) } ?: NowInfo("")
                continue
            }
            var shift = shiftOf(c.account)
            var own = onAir(items, now, shift)
            if (ref != null && consensus != null && (own == null || norm(own.title) != consensus)) {
                val d = offsetAgainst(items, ref, now)
                if (d != null && kotlin.math.abs(d) >= 10 * 60_000L) {
                    // Esta guía está corrida: se corrige y se recuerda para ese servidor
                    shift = d
                    synchronized(epgShift) { epgShift[c.account.key] = d }
                    own = onAir(items, now, shift)
                    out[key] = NowInfo(own?.title ?: onAir(ref, now)?.title.orEmpty(), fixed = true)
                    continue
                }
            }
            out[key] = when {
                own != null -> NowInfo(own.title, fixed = shift != 0L)
                else -> items.firstOrNull { it.start + shift > now }?.let { NowInfo(it.title, next = true) } ?: NowInfo("")
            }
        }
        out
    }

    /** Lo que dan ahora en un canal encontrado: del servidor actual si tiene guía; si no, del primero que la tenga. */
    suspend fun nowForHit(ctx: Context, h: Hit, current: Account): Pair<String, Account?> {
        val copies = h.copies.distinctBy { it.account.key }.sortedBy { if (it.account.key == current.key) 0 else 1 }
        val map = nowForCopies(ctx, copies)
        // Primero lo que está al aire; si nadie tiene nada al aire, lo que sigue
        val pick = copies.firstOrNull { map[it.account.key + "|" + it.id]?.let { n -> n.title.isNotEmpty() && !n.next } == true }
            ?: copies.firstOrNull { map[it.account.key + "|" + it.id]?.title?.isNotEmpty() == true }
            ?: return "" to null
        return map[pick.account.key + "|" + pick.id]!!.label() to pick.account
    }

    data class Status(
        val ok: Boolean,
        val pingMs: Long,
        val info: ServerInfo?,
        val error: String = "",
        val checkedAt: Long = System.currentTimeMillis(),
    ) {
        /** Días que faltan para vencer (null = sin fecha). */
        val daysLeft: Long? get() = info?.expires?.let { ((it - System.currentTimeMillis()) / 86_400_000L).coerceAtLeast(0) }
        val active: Boolean get() = ok && (info?.status?.equals("Active", true) != false)
        /** Verde: bien · Naranja: lento o por vencer · Rojo: no responde o vencido. */
        val level: Int get() = when {
            !active -> 2
            (daysLeft ?: 99) <= 5 || pingMs > SLOW_MS -> 1
            else -> 0
        }
    }

    /** Una copia de un título en un servidor. */
    data class Copy(
        val account: Account,
        val kind: String,          // live | movie | series
        val id: String,
        val name: String,
        val image: String,
        val ext: String = "",
        val categoryId: String = "",
        val rating: String = "",
        val tag: String = "",      // 4K, FHD, Latino… sacado del nombre
    )

    /** Un resultado del buscador universal: el título y dónde está. */
    data class Hit(val key: String, val kind: String, val name: String, val image: String, val rating: String, val copies: List<Copy>) {
        val servers: List<Account> get() = copies.map { it.account }.distinctBy { it.key }
    }

    data class Results(val channels: List<Hit>, val movies: List<Hit>, val series: List<Hit>) {
        val isEmpty get() = channels.isEmpty() && movies.isEmpty() && series.isEmpty()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val status = mutableStateMapOf<String, Status>()
    private val checking = HashSet<String>()

    /** Catálogos de los OTROS servidores (el actual usa el de su TvRepo). */
    private val indexes = HashMap<String, TvRepo.Index>()
    val loadingIndex = mutableStateMapOf<String, Boolean>()
    /** Sube cada vez que termina de cargar un catálogo: la búsqueda se repite. */
    var indexVersion = mutableIntStateOf(0)

    /** Lo que se abre al entrar al otro servidor. */
    var pendingOpen by mutableStateOf<Copy?>(null)

    // ── Preferencias ──
    private const val PREFS = "servers"
    fun searchAllEnabled(ctx: Context) = !Kids.on() && ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("search_all", true)
    fun setSearchAll(ctx: Context, on: Boolean) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("search_all", on).apply()

    /** Letra de cada servidor según su orden en la lista guardada (A, B, C…). */
    fun letter(all: List<Account>, acc: Account): String {
        val i = all.indexOfFirst { it.key == acc.key }.coerceAtLeast(0)
        return ('A' + (i % 26)).toString()
    }

    /** Nombre para mostrar: el dominio; si dos cuentas comparten servidor, también el usuario. */
    fun name(all: List<Account>, acc: Account): String =
        if (all.count { it.label == acc.label } > 1) "${acc.label} · ${acc.user}" else acc.label

    // ── Estado ──

    /** Consulta el estado de estos servidores (en paralelo). No repite si se consultó hace poco. */
    fun refresh(accounts: List<Account>, force: Boolean = false) {
        val now = System.currentTimeMillis()
        accounts.forEach { acc ->
            val prev = status[acc.key]
            if (!force && prev != null && now - prev.checkedAt < 5 * 60_000) return@forEach
            synchronized(checking) { if (!checking.add(acc.key)) return@forEach }
            scope.launch {
                suspend fun check(): Status {
                    val t0 = System.currentTimeMillis()
                    return try {
                        val info = XtreamApi(acc).serverInfo()
                        Status(true, System.currentTimeMillis() - t0, info)
                    } catch (e: Exception) {
                        Status(false, System.currentTimeMillis() - t0, null, e.message ?: "No responde")
                    }
                }
                var st = check()
                // Lento la primera vez: casi siempre es el equipo (recién encendido, wifi conectando,
                // la app descargando la guía), no el servidor. Se mide otra vez y vale la mejor.
                if (st.ok && st.pingMs > SLOW_MS) {
                    kotlinx.coroutines.delay(4000)
                    val again = check()
                    if (again.ok && again.pingMs < st.pingMs) st = again
                }
                withContext(Dispatchers.Main) { status[acc.key] = st }
                synchronized(checking) { checking.remove(acc.key) }
            }
        }
    }

    // ── Catálogos y búsqueda ──

    /** Cola: los catálogos se descargan de a UNO (antes iban todos a la vez y llenaban la memoria). */
    private val queueLock = kotlinx.coroutines.sync.Mutex()

    /**
     * Equipo con poca memoria para la app (la mayoría de TV Box: 256 MB o menos). Ahí los
     * catálogos de los otros servidores no se preparan solos al abrir: solo al buscar.
     */
    fun lowMemory(ctx: Context): Boolean = runCatching {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        am.isLowRamDevice || am.memoryClass <= 256
    }.getOrDefault(true)

    /**
     * Prepara el catálogo de los otros servidores para el buscador (de a uno).
     * Primero lo guardado en el equipo ([CatalogCache], al instante); si no hay o es viejo, se
     * descarga y se guarda. Con [keep] = false (equipos con poca memoria) solo se deja al día
     * el guardado, sin ocupar memoria: el buscador lo lee del disco cuando se abre.
     */
    fun ensureIndexes(ctx: Context, others: List<Account>, keep: Boolean = true) {
        val app = ctx.applicationContext
        others.forEach { acc ->
            if ((keep && hasIndex(acc)) || loadingIndex[acc.key] == true) return@forEach
            loadingIndex[acc.key] = true
            scope.launch {
                val built = queueLock.withLock {
                    if (keep && hasIndex(acc)) return@withLock null
                    val age = CatalogCache.age(app, acc)
                    val saved = if (keep && age != null && age < CatalogCache.MAX_AGE) withContext(Dispatchers.IO) { CatalogCache.load(app, acc) } else null
                    if (saved != null && (age ?: Long.MAX_VALUE) < CatalogCache.REFRESH_AGE) return@withLock saved
                    if (!keep && age != null && age < CatalogCache.REFRESH_AGE) return@withLock null   // ya está al día en el disco
                    // Publicar lo guardado ya (aunque sea viejo) mientras llega lo nuevo
                    if (saved != null) {
                        synchronized(indexes) { indexes[acc.key] = saved }
                        withContext(Dispatchers.Main) { indexVersion.intValue++ }
                    }
                    val api = XtreamApi(acc)
                    runCatching {
                        // Uno detrás de otro: así nunca hay dos listas grandes llegando a la vez
                        val ch = runCatching { api.channels() }.getOrDefault(emptyList())
                        val mv = runCatching { api.movies() }.getOrDefault(emptyList())
                        val sr = runCatching { api.series() }.getOrDefault(emptyList())
                        if (ch.isEmpty() && mv.isEmpty() && sr.isEmpty()) return@runCatching saved
                        withContext(Dispatchers.Default) { TvRepo.Index(ch, mv, sr) }.also { CatalogCache.save(app, acc, it) }
                    }.getOrNull()?.takeIf { keep }
                }
                synchronized(indexes) { if (built != null) indexes[acc.key] = built }
                withContext(Dispatchers.Main) {
                    loadingIndex[acc.key] = false
                    indexVersion.intValue++
                }
            }
        }
    }

    fun hasIndex(acc: Account) = synchronized(indexes) { indexes.containsKey(acc.key) }

    /** Olvida el catálogo de un servidor (al borrarlo). */
    fun forget(acc: Account) { synchronized(indexes) { indexes.remove(acc.key) }; status.remove(acc.key) }

    /**
     * Busca en el servidor actual (su índice) y en los otros ya cargados, y junta los
     * resultados por título. [only] limita a un servidor (null = todos).
     */
    suspend fun search(
        query: String, current: Account, currentIndex: TvRepo.Index, all: List<Account>, only: String? = null,
        includeOthers: Boolean = true,
    ): Results = withContext(Dispatchers.Default) {
        val q = TvRepo.normalize(query.trim())
        val sources = buildList {
            if (only == null || only == current.key) add(current to currentIndex)
            if (includeOthers) all.filter { it.key != current.key && (only == null || only == it.key) }.forEach { acc ->
                synchronized(indexes) { indexes[acc.key] }?.let { add(acc to it) }
            }
        }
        val ch = LinkedHashMap<String, MutableList<Copy>>()
        val mv = LinkedHashMap<String, MutableList<Copy>>()
        val sr = LinkedHashMap<String, MutableList<Copy>>()
        for ((acc, idx) in sources) {
            var n = 0
            for (i in idx.channelKeys.indices) {
                if (!idx.channelKeys[i].contains(q)) continue
                val c = idx.channels[i]
                ch.getOrPut(TvRepo.titleKey(c.name).ifBlank { c.name }) { ArrayList() }
                    .add(Copy(acc, "live", c.id, c.name, c.logo, categoryId = c.categoryId, tag = tagOf(c.name)))
                if (++n == 40) break
            }
            n = 0
            for (i in idx.movieKeys.indices) {
                if (!idx.movieKeys[i].contains(q)) continue
                val m = idx.movies[i]
                mv.getOrPut(TvRepo.titleKey(m.name).ifBlank { m.name }) { ArrayList() }
                    .add(Copy(acc, "movie", m.id, m.name, m.poster, m.ext, m.categoryId, m.rating, tagOf(m.name)))
                if (++n == 60) break
            }
            n = 0
            for (i in idx.seriesKeys.indices) {
                if (!idx.seriesKeys[i].contains(q)) continue
                val s = idx.series[i]
                sr.getOrPut(TvRepo.titleKey(s.name).ifBlank { s.name }) { ArrayList() }
                    .add(Copy(acc, "series", s.id, s.name, s.poster, "", s.categoryId, s.rating, tagOf(s.name)))
                if (++n == 60) break
            }
        }
        fun hits(map: Map<String, List<Copy>>, kind: String, limit: Int) = map.entries.take(limit).map { (k, copies) ->
            // Se muestra la copia del servidor actual si la hay, y la que trae imagen
            val main = copies.firstOrNull { it.account.key == current.key && it.image.startsWith("http") }
                ?: copies.firstOrNull { it.image.startsWith("http") } ?: copies.first()
            Hit(k, kind, main.name, main.image, copies.firstNotNullOfOrNull { it.rating.ifBlank { null } }.orEmpty(),
                // Orden: servidor actual primero, luego el orden de la lista
                copies.sortedBy { c -> if (c.account.key == current.key) -1 else all.indexOfFirst { it.key == c.account.key } })
        }
        Results(hits(ch, "live", 40), hits(mv, "movie", 50), hits(sr, "series", 50))
    }

    /**
     * Dónde más está este mismo título (mismo nombre limpio), sin contar [currentId] del
     * servidor actual. Para "Disponible en" de las fichas.
     */
    suspend fun copiesOf(kind: String, name: String, current: Account, currentIndex: TvRepo.Index?, all: List<Account>): List<Copy> =
        withContext(Dispatchers.Default) {
            val key = TvRepo.titleKey(name)
            if (key.isBlank()) return@withContext emptyList()
            val out = ArrayList<Copy>()
            val sources = buildList {
                if (currentIndex != null) add(current to currentIndex)
                all.filter { it.key != current.key }.forEach { a -> synchronized(indexes) { indexes[a.key] }?.let { add(a to it) } }
            }
            for ((acc, idx) in sources) {
                if (kind == "movie") idx.movies.forEach { m ->
                    if (TvRepo.titleKey(m.name) == key) out += Copy(acc, "movie", m.id, m.name, m.poster, m.ext, m.categoryId, m.rating, tagOf(m.name))
                } else idx.series.forEach { sr ->
                    if (TvRepo.titleKey(sr.name) == key) out += Copy(acc, "series", sr.id, sr.name, sr.poster, "", sr.categoryId, sr.rating, tagOf(sr.name))
                }
            }
            out
        }

    /** Etiqueta corta de calidad o idioma sacada del nombre ("[4K]", "Latino"…). */
    fun tagOf(name: String): String {
        val n = TvRepo.normalize(name)
        val parts = ArrayList<String>(2)
        when {
            RX_SERVERHUB_2.containsMatchIn(n) -> parts += "4K"
            RX_SERVERHUB_3.containsMatchIn(n) -> parts += "FHD"
            RX_SERVERHUB_4.containsMatchIn(n) -> parts += "HD"
            RX_SERVERHUB_5.containsMatchIn(n) -> parts += "SD"
        }
        when {
            "latino" in n || RX_SERVERHUB_6.containsMatchIn(n) -> parts += "Latino"
            "castellano" in n -> parts += "Castellano"
            RX_SERVERHUB_7.containsMatchIn(n) -> parts += "Subtitulada"
        }
        return parts.joinToString(" · ")
    }
}


/** El servidor en uso, todos los servidores y cómo cambiar a otro (lo ponen la TV y el celular). */
data class ServerCtx(val account: Account, val all: List<Account>, val switchTo: (ServerHub.Copy) -> Unit)

val LocalServers = androidx.compose.runtime.staticCompositionLocalOf<ServerCtx?> { null }
