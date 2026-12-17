package com.jox3.iptvexo.tv.data

import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

// Expresiones compiladas una sola vez (antes se compilaban en cada llamada: gastaban memoria en el TV box)
private val RX_MATCHES_1 = Regex("\\p{M}+")
private val RX_MATCHES_2 = Regex("[^a-z0-9+ ]")
private val RX_MATCHES_3 = Regex("\\s+")
private val RX_MATCHES_4 = Regex("colombia|(?<![a-z])(co|col)(?![a-z])")
private val RX_MATCHES_5 = Regex("argentin|(?<![a-z])(ar|arg)(?![a-z])")
private val RX_MATCHES_6 = Regex("mexic|(?<![a-z])(mx|mex)(?![a-z])")
private val RX_MATCHES_7 = Regex("chile|(?<![a-z])(cl|chi)(?![a-z])")
private val RX_MATCHES_8 = Regex("peru|(?<![a-z])(pe|per)(?![a-z])")
private val RX_MATCHES_9 = Regex("ecuador|(?<![a-z])(ec|ecu)(?![a-z])")
private val RX_MATCHES_10 = Regex("(?<![a-z])(usa|us|eeuu)(?![a-z])|estados unidos")
private val RX_MATCHES_11 = Regex("espana|spain|(?<![a-z])(es|esp)(?![a-z])")
private val RX_MATCHES_12 = Regex("\\.com|youtube|(?<![a-z])app(?![a-z])|network|por confirmar")
private val RX_MATCHES_13 = Regex("\\(.*\\)")
private val RX_MATCHES_14 = Regex("\\(.*?\\)")
private val RX_MATCHES_15 = Regex("youtube|ppv|play$|app$|premium|prime|paramount|apple|fanatiz|vix|zapping|dgo|disney|select|unlimited|online|connect|dispositivos|onefootball|hub|fanplay|peacock|por confirmar|tv bar|max$|\\(us\\)")

/**
 * "Partidos de hoy" (JOX3 En Vivo): marcadores del día desde el marcador público de ESPN
 * (sin clave y sin pasar por el servidor de JOX3) y el canal de tus listas que los pasa.
 *
 * El canal se busca así, de más seguro a menos:
 *  1. la guía de programación: un programa a esa hora con los nombres de los equipos;
 *  2. el nombre del canal que transmite según ESPN o el habitual de la liga en Colombia.
 */
object Matches {
    /** [extra]: liga de "Más resultados" (se muestra aunque no se encuentre canal). */
    class League(val slug: String, val name: String, val channels: List<String>, val onlyTeam: String? = null, val extra: Boolean = false)

    val LEAGUES = listOf(
        League("col.1", "Liga BetPlay", listOf("Win Sports+", "Win Sports", "Win+")),
        League("conmebol.libertadores", "Copa Libertadores", listOf("ESPN", "Fox Sports", "DSports")),
        League("conmebol.sudamericana", "Copa Sudamericana", listOf("ESPN", "DSports", "DirecTV Sports")),
        League("uefa.champions", "Champions League", listOf("ESPN", "TNT Sports")),
        League("eng.1", "Premier League", listOf("ESPN")),
        League("esp.1", "LaLiga", listOf("DSports", "DirecTV Sports", "ESPN", "Sky Sports")),
        League("ita.1", "Serie A", listOf("ESPN")),
        League("fifa.worldq.conmebol", "Eliminatorias", listOf("Caracol", "RCN"), onlyTeam = "colombia"),
        League("fifa.friendly", "Selección Colombia", listOf("Caracol", "RCN"), onlyTeam = "colombia"),
        // Más resultados (el canal sale de la programación de Colombia, si lo pasan)
        League("col.2", "Torneo BetPlay", emptyList(), extra = true),
        League("uefa.europa", "Europa League", emptyList(), extra = true),
        League("uefa.europa.conf", "Conference League", emptyList(), extra = true),
        League("ger.1", "Bundesliga", emptyList(), extra = true),
        League("fra.1", "Ligue 1", emptyList(), extra = true),
        League("por.1", "Liga de Portugal", emptyList(), extra = true),
        League("ned.1", "Eredivisie", emptyList(), extra = true),
        League("eng.2", "Championship", emptyList(), extra = true),
        League("esp.copa_del_rey", "Copa del Rey", emptyList(), extra = true),
        League("eng.fa", "FA Cup", emptyList(), extra = true),
        League("arg.1", "Liga Argentina", emptyList(), extra = true),
        League("bra.1", "Brasileirão", emptyList(), extra = true),
        League("mex.1", "Liga MX", emptyList(), extra = true),
        League("usa.1", "MLS", emptyList(), extra = true),
        League("tur.1", "Süper Lig", emptyList(), extra = true),
        League("ksa.1", "Liga Saudí", emptyList(), extra = true),
    )
    private val bySlug get() = LEAGUES.associateBy { it.slug }

    // ── Guardado en el aparato: al salir y volver (o si Android cierra la app) no se empieza de cero ──

    private var file: java.io.File? = null
    private class Saved(val at: Long, val sure: Boolean, val tv: List<String>, val ids: List<String>)
    private val saved = HashMap<String, Saved>()
    private val io = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
    @Volatile private var saveJob: kotlinx.coroutines.Job? = null

    private fun dayKey() = SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(Date())

    fun init(ctx: android.content.Context) {
        val f = java.io.File(ctx.filesDir, "partidos.json"); file = f
        runCatching {
            if (!f.exists()) return
            val o = JSONObject(f.readText())
            if (o.optString("day") != dayKey()) return
            val ms = o.optJSONArray("today") ?: org.json.JSONArray()
            val list = (0 until ms.length()).mapNotNull { i -> ms.optJSONObject(i)?.let(::matchFrom) }
            if (list.isNotEmpty() && today.value.isEmpty()) today.value = list
            val fo = o.optJSONObject("found") ?: JSONObject()
            synchronized(saved) {
                for (k in fo.keys()) {
                    val x = fo.optJSONObject(k) ?: continue
                    val tv = x.optJSONArray("tv"); val ids = x.optJSONArray("ids")
                    saved[k] = Saved(x.optLong("at"), x.optBoolean("sure"),
                        (0 until (tv?.length() ?: 0)).map { tv!!.optString(it) },
                        (0 until (ids?.length() ?: 0)).map { ids!!.optString(it) })
                }
            }
        }
    }

    private fun teamJson(t: Team) = JSONObject().put("n", t.name).put("s", t.short).put("ab", t.abbr).put("lg", t.logo).put("sc", t.score)
    private fun teamFrom(o: JSONObject) = Team(o.optString("n"), o.optString("s"), o.optString("ab"), o.optString("lg"), o.optString("sc"))
    private fun matchJson(m: Match) = JSONObject().put("id", m.id).put("lg", m.league.slug).put("st", m.start).put("state", m.state)
        .put("clock", m.clock).put("detail", m.detail).put("h", teamJson(m.home)).put("a", teamJson(m.away))
        .put("tv", org.json.JSONArray(m.broadcasts)).put("goal", m.lastGoal)
    private fun matchFrom(o: JSONObject): Match? {
        val l = bySlug[o.optString("lg")] ?: return null
        val tv = o.optJSONArray("tv")
        return Match(o.optString("id"), l, o.optLong("st"), o.optString("state"), o.optString("clock"), o.optString("detail"),
            teamFrom(o.optJSONObject("h") ?: return null), teamFrom(o.optJSONObject("a") ?: return null),
            (0 until (tv?.length() ?: 0)).map { tv!!.optString(it) }, o.optString("goal"))
    }

    /** Guarda (agrupado: una escritura cada pocos segundos como mucho). */
    private fun persist() {
        val f = file ?: return
        if (saveJob?.isActive == true) return
        saveJob = io.launch {
            kotlinx.coroutines.delay(3_000)
            runCatching {
                val fo = JSONObject()
                synchronized(found) {
                    for ((k, v) in found) saved[k] = Saved(v.first, v.second.sure, v.second.tvNames, v.second.channels.map { it.id })
                }
                synchronized(saved) {
                    val cut = System.currentTimeMillis() - 3 * 3600_000
                    for ((k, v) in saved) if (v.at > cut) fo.put(k, JSONObject().put("at", v.at).put("sure", v.sure)
                        .put("tv", org.json.JSONArray(v.tv)).put("ids", org.json.JSONArray(v.ids)))
                }
                val o = JSONObject().put("day", dayKey()).put("today", org.json.JSONArray(today.value.map(::matchJson))).put("found", fo)
                val tmp = java.io.File(f.path + ".tmp"); tmp.writeText(o.toString()); tmp.renameTo(f)
            }
        }
    }

    /** Lo último que se sabe del canal de un partido (al instante, aunque esté viejo), para no mostrar "Buscando…". */
    fun peek(repo: TvRepo, m: Match): Found? {
        val key = repo.api.account.key + "|" + m.id
        synchronized(found) { found[key] }?.let { return it.second }
        val s = synchronized(saved) { saved[key] } ?: return null
        val idx = repo.peekIndex() ?: return null
        val byId = s.ids.toSet()
        val chans = idx.channels.filter { it.id in byId }.sortedBy { s.ids.indexOf(it.id) }
        return Found(chans, s.sure, s.tv)
    }

    class Team(val name: String, val short: String, val abbr: String, val logo: String, val score: String)

    class Match(
        val id: String, val league: League, val start: Long,
        /** "pre" (no ha empezado), "in" (en juego), "post" (terminó). */
        val state: String, val clock: String, val detail: String,
        val home: Team, val away: Team, val broadcasts: List<String>,
        /** Último gol: "Gol de Nacional · 64' · Dorlan Pabón" ("" si no hay). */
        val lastGoal: String,
    ) {
        val live get() = state == "in"
        val over get() = state == "post"
        val scoreText get() = if (state == "pre") "vs" else "${home.score} - ${away.score}"
        fun whenText(): String = when (state) {
            "in" -> clock.ifBlank { "EN VIVO" }
            "post" -> "Final"
            else -> SimpleDateFormat("h:mm a", Locale("es")).format(Date(start * 1000))
        }
    }

    /** Partidos de hoy, por liga en el orden de [LEAGUES]. */
    val today = mutableStateOf<List<Match>>(emptyList())
    val status = mutableStateOf("")
    @Volatile private var loadedAt = 0L
    @Volatile private var fullAt = 0L

    // ── Marcadores ──

    // Con ?dates= ESPN trae los de ese día; sin él, en ligas sin partido hoy trae la última fecha jugada (días atrás)
    // "_" cambia cada 15 s: así la red de ESPN (CDN) no entrega un marcador guardado de hace minutos.
    // Con [fresh] (el marcador del partido que se está viendo) cambia en cada pedido: siempre lo último.
    private fun url(slug: String, fresh: Boolean = false) = "https://site.api.espn.com/apis/site/v2/sports/soccer/$slug/scoreboard?lang=es&region=co&dates=" +
        SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(Date()) + "&_=" + (if (fresh) System.currentTimeMillis() else System.currentTimeMillis() / 15_000)

    /** Cada cuánto se refresca el marcador: rápido si hay partidos en juego. */
    fun refreshEvery(): Long = if (today.value.any { it.live }) 25_000 else 60_000

    private fun fetch(l: League, fresh: Boolean = false): List<Match> {
        val req = okhttp3.Request.Builder().url(url(l.slug, fresh)).header("User-Agent", "Mozilla/5.0 (Linux; Android) JOX3TV")
            .header("Cache-Control", "no-cache").header("Pragma", "no-cache").build()
        val body = com.jox3.iptvexo.NetClient.api().newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
            r.body?.string().orEmpty()
        }
        val events = JSONObject(body).optJSONArray("events") ?: return emptyList()
        val out = ArrayList<Match>()
        for (i in 0 until events.length()) {
            val e = events.optJSONObject(i) ?: continue
            parse(l, e)?.let { m ->
                if (l.onlyTeam == null || fold(m.home.name + " " + m.away.name).contains(l.onlyTeam)) out += m
            }
        }
        return out
    }

    private fun parse(l: League, e: JSONObject): Match? {
        val comp = e.optJSONArray("competitions")?.optJSONObject(0) ?: return null
        val cs = comp.optJSONArray("competitors") ?: return null
        var home: Team? = null; var away: Team? = null
        val teamNames = HashMap<String, String>()
        for (i in 0 until cs.length()) {
            val c = cs.optJSONObject(i) ?: continue
            val t = c.optJSONObject("team") ?: continue
            val team = Team(
                t.optString("displayName"), t.optString("shortDisplayName").ifBlank { t.optString("displayName") },
                t.optString("abbreviation"), t.optString("logo"), c.optString("score", "0").ifBlank { "0" },
            )
            teamNames[t.optString("id")] = team.short
            if (c.optString("homeAway") == "away") away = team else home = team
        }
        if (home == null || away == null) return null
        val st = (comp.optJSONObject("status") ?: e.optJSONObject("status"))
        val type = st?.optJSONObject("type")
        val state = type?.optString("state").orEmpty().ifBlank { "pre" }
        val clock = st?.optString("displayClock").orEmpty().takeIf { state == "in" && it.isNotBlank() && it != "0'" }
            ?: type?.optString("shortDetail").orEmpty()
        val tv = LinkedHashSet<String>()
        comp.optJSONArray("broadcasts")?.let { b ->
            for (i in 0 until b.length()) b.optJSONObject(i)?.optJSONArray("names")?.let { n ->
                for (j in 0 until n.length()) n.optString(j).takeIf { it.isNotBlank() }?.let { tv += it }
            }
        }
        comp.optJSONArray("geoBroadcasts")?.let { b ->
            for (i in 0 until b.length()) b.optJSONObject(i)?.optJSONObject("media")?.optString("shortName")
                ?.takeIf { it.isNotBlank() }?.let { tv += it }
        }
        var goal = ""
        comp.optJSONArray("details")?.let { d ->
            for (i in d.length() - 1 downTo 0) {
                val g = d.optJSONObject(i) ?: continue
                if (!g.optBoolean("scoringPlay")) continue
                val who = g.optJSONArray("athletesInvolved")?.optJSONObject(0)?.optString("displayName").orEmpty()
                val min = g.optJSONObject("clock")?.optString("displayValue").orEmpty()
                val team = teamNames[g.optJSONObject("team")?.optString("id").orEmpty()].orEmpty()
                goal = listOf("Gol de $team".takeIf { team.isNotBlank() } ?: "Gol", min, who).filter { it.isNotBlank() }.joinToString(" · ")
                break
            }
        }
        return Match(e.optString("id"), l, parseDate(e.optString("date")), state, clock, type?.optString("detail").orEmpty(),
            home, away, tv.toList(), goal)
    }

    private fun parseDate(s: String): Long {
        for (f in listOf("yyyy-MM-dd'T'HH:mm'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'")) {
            val p = SimpleDateFormat(f, Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }
            runCatching { return p.parse(s)!!.time / 1000 }
        }
        return 0L
    }

    /** Carga todas las ligas a la vez (como mucho una vez por minuto). */
    suspend fun load(force: Boolean = false) {
        if (!force && System.currentTimeMillis() - loadedAt < 20_000 && today.value.isNotEmpty()) return
        if (today.value.isEmpty()) status.value = "Buscando los partidos de hoy…"
        // Con partidos en juego: entre cargas completas (cada 2 min) solo se piden las ligas que
        // tienen algo en juego o por empezar, para que el marcador vaya al día sin gastar datos.
        val now = System.currentTimeMillis()
        val hot = today.value.filter { it.live || (it.state == "pre" && it.start * 1000 - now < 10 * 60_000) }.map { it.league }.toSet()
        val partial = !force && hot.isNotEmpty() && now - fullAt < 120_000
        val leagues = if (partial) LEAGUES.filter { it in hot } else LEAGUES
        val got = withContext(Dispatchers.IO) {
            coroutineScope {
                leagues.map { l -> async { l to runCatching { fetch(l) }.getOrNull() } }.awaitAll()
            }
        }
        val ok = got.filter { it.second != null }.map { it.first }.toSet()
        val all = got.flatMap { it.second.orEmpty() } +
            (if (partial) today.value.filter { it.league !in ok } else emptyList())
        loadedAt = System.currentTimeMillis()
        if (!partial) fullAt = loadedAt
        // Solo lo de hoy (ESPN a veces trae el siguiente partido de la liga, días después)
        val cal = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0)
        }
        val startOfDay = cal.timeInMillis / 1000
        val endOfDay = startOfDay + 24 * 3600
        val shown = all.filter { it.live || it.start in startOfDay until endOfDay }.distinctBy { it.id }
        if (all.isEmpty() && today.value.isNotEmpty()) return   // sin internet: se deja lo último
        today.value = shown
        status.value = if (shown.isEmpty()) "Hoy no hay partidos de las ligas que sigue la app." else ""
        persist()
    }

    /**
     * Guía hecha con la programación de TV: si la programación dice que "ESPN 2" pasa
     * Liverpool vs Porto a las 3:00, el canal ESPN 2 de tu lista muestra ese partido aunque su
     * guía no lo traiga (o no tenga guía). Primero Colombia, luego los demás países.
     */
    fun programsFor(channelName: String): List<EpgItem> {
        val list = tvList
        if (list.isEmpty()) return emptyList()
        val f = fold(channelName).replace(" +", "+")
        val now = System.currentTimeMillis() / 1000
        val out = ArrayList<EpgItem>()
        for (cc in COUNTRIES) {
            for (tv in list) {
                if (tv.cc != cc || tv.t < now - 3 * 3600 || tv.t > now + 18 * 3600) continue
                if (out.any { kotlin.math.abs(it.start / 1000 - tv.t) < 30 * 60 }) continue
                val hit = tv.channels.any { n -> aliases(n).any { a -> channelWord(a).containsMatchIn(f) } }
                if (!hit) continue
                val title = tv.home.split(' ').joinToString(" ") { it.replaceFirstChar(Char::uppercase) } + " vs " +
                    tv.away.split(' ').joinToString(" ") { it.replaceFirstChar(Char::uppercase) }
                out += EpgItem("⚽ $title", "Partido en vivo (programación de TV)", tv.t * 1000, (tv.t + 2 * 3600) * 1000, category = "Fútbol")
            }
            if (out.isNotEmpty()) break   // con lo de un país basta (el de Colombia manda)
        }
        return out.sortedBy { it.start }
    }

    /** Al abrir la app: marcadores y programación de TV listos antes de entrar a Partidos. */
    suspend fun warm() { runCatching { load() }; runCatching { loadTv() } }

    /** Vuelve a pedir solo la liga de un partido (para el marcador de la Cabina). */
    suspend fun refresh(m: Match): Match? = withContext(Dispatchers.IO) {
        runCatching { fetch(m.league, fresh = true) }.getOrNull()?.firstOrNull { it.id == m.id }
    }?.also { fresh -> today.value = today.value.map { if (it.id == fresh.id) fresh else it } }

    // ── Encontrar el canal ──

    private val letterDigit = Regex("(?<=[a-z])(?=[0-9])")
    private fun fold(x: String) = Normalizer.normalize(x.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(RX_MATCHES_1, "").replace(RX_MATCHES_2, " ").replace(letterDigit, " ")   // "ESPN2" = "ESPN 2"
        .replace(RX_MATCHES_3, " ").trim()

    private val weak = setOf("fc", "cf", "cd", "sc", "ac", "club", "de", "del", "la", "el", "real", "atletico", "deportivo",
        "independiente", "united", "city", "sporting", "athletic", "sd", "ud", "afc", "the")

    /** Palabras que identifican a un equipo ("Atlético Nacional" → "nacional"; "Millonarios FC" → "millonarios"). */
    private fun teamTerms(t: Team): List<String> {
        val out = LinkedHashSet<String>()
        for (n in listOf(t.short, t.name)) {
            val f = fold(n)
            if (f.length >= 4 || (f.length >= 2 && ' ' !in f)) out += f   // "PSV", "AZ" también valen
            f.split(' ').filter { it.length >= 4 && it !in weak }.forEach { out += it }
        }
        // Apodos: ESPN dice "Guadalajara" y la programación "Chivas", etc.
        for ((k, v) in nicknames) if (out.any { it == k || it.endsWith(" $k") || it.startsWith("$k ") }) out += v
        return out.toList()
    }

    private val nicknames = mapOf(
        "guadalajara" to listOf("chivas"), "chivas" to listOf("guadalajara"),
        "unam" to listOf("pumas"), "pumas" to listOf("unam"),
        "internazionale" to listOf("inter"), "inter milan" to listOf("inter"),
        "manchester united" to listOf("man utd", "man united"), "manchester city" to listOf("man city"),
        "paris saint germain" to listOf("psg", "paris sg"), "psg" to listOf("paris saint germain"),
        "atletico nacional" to listOf("nacional"), "independiente medellin" to listOf("dim", "medellin"),
        "america de cali" to listOf("america"), "bayern munich" to listOf("bayern"), "bayern munchen" to listOf("bayern"),
        "tigres uanl" to listOf("tigres"), "monterrey" to listOf("rayados"), "santos laguna" to listOf("santos"),
        "atletico madrid" to listOf("atletico de madrid", "atleti"), "atletico de madrid" to listOf("atletico madrid"),
    )

    private fun word(term: String) = Regex("(?<![a-z0-9])" + Regex.escape(term) + "(?![a-z0-9+])")

    /**
     * Canales encontrados para un partido. [sure] = la guía de programación dice que lo pasan;
     * si no, son solo "posibles" (canales que suelen pasar esa liga).
     */
    class Found(val channels: List<Channel>, val sure: Boolean, val tvNames: List<String> = emptyList(),
                /** De dónde salió cada opción (id del canal → "La guía confirma", "Programación de Argentina"…). */
                val why: Map<String, String> = emptyMap(),
                /** Ids de las opciones que la guía de tus canales confirma (lo nombra a esa hora). */
                val confirmed: Set<String> = emptySet()) {
        companion object { val NONE = Found(emptyList(), false) }
    }

    private val found = HashMap<String, Pair<Long, Found>>()

    /** Programas de la guía, ahora o a la hora del partido, que nombran a LOS DOS equipos. */
    private fun guideHits(m: Match, keys: Set<String>?): List<String> {
        val h = teamTerms(m.home).map(::word); val a = teamTerms(m.away).map(::word)
        if (h.isEmpty() || a.isEmpty()) return emptyList()
        val from = m.start - 20 * 60; val to = m.start + 110 * 60
        val res = LinkedHashSet<String>()
        for (c in ExternalEpg.channels()) {
            if (keys != null && c.key !in keys) continue
            for (p in c.progs) {
                if (p.stop <= from || p.start >= to) continue
                val t = fold(p.title + " " + p.episode)
                if (h.any { it.containsMatchIn(t) } && a.any { it.containsMatchIn(t) }) { res += c.key; break }
            }
        }
        return res.toList()
    }

    // ── Programación de TV de Colombia: qué canal pasa cada partido (servidor JOX3 → FotMob) ──

    private class Tv(val cc: String, val t: Long, val home: String, val away: String, val channels: List<String>)
    @Volatile private var tvList: List<Tv> = emptyList()
    @Volatile private var tvAt = 0L

    /** Países cuya programación se consulta: Colombia primero y luego los vecinos (otras opciones del mismo partido). */
    private val countryNames = mapOf("co" to "Colombia", "ar" to "Argentina", "mx" to "México", "cl" to "Chile",
        "pe" to "Perú", "ec" to "Ecuador", "us" to "Estados Unidos", "es" to "España")
    private val COUNTRIES = listOf("co", "ar", "mx", "cl", "pe", "ec", "us", "es")

    /** Cómo suelen marcar ese país los nombres de canales de las listas ("AR | DSPORTS", "ESPN ARGENTINA"…). */
    private val countryTag = mapOf(
        "co" to RX_MATCHES_4, "ar" to RX_MATCHES_5,
        "mx" to RX_MATCHES_6, "cl" to RX_MATCHES_7,
        "pe" to RX_MATCHES_8, "ec" to RX_MATCHES_9,
        "us" to RX_MATCHES_10, "es" to RX_MATCHES_11,
    )

    private suspend fun loadTv() {
        if (System.currentTimeMillis() - tvAt < 10 * 60_000 && tvList.isNotEmpty()) return
        val all = withContext(Dispatchers.IO) {
            coroutineScope {
                COUNTRIES.map { cc -> async {
                    runCatching {
                        val req = okhttp3.Request.Builder().url(CloudSync.SERVER + "/v1/tvco?cc=" + cc).build()
                        val body = com.jox3.iptvexo.NetClient.api().newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
                            ?: return@runCatching emptyList<Tv>()
                        val arr = JSONObject(body).optJSONArray("matches") ?: return@runCatching emptyList<Tv>()
                        (0 until arr.length()).mapNotNull { i ->
                            val o = arr.optJSONObject(i) ?: return@mapNotNull null
                            val ch = o.optJSONArray("ch")
                            val names = (0 until (ch?.length() ?: 0)).map { ch!!.optString(it) }.filter { it.isNotBlank() }
                            Tv(cc, parseDate(o.optString("t")), fold(o.optString("h")), fold(o.optString("a")), names)
                        }
                    }.getOrDefault(emptyList())
                } }.awaitAll().flatten()
            }
        }
        if (all.isNotEmpty()) { tvList = all; tvAt = System.currentTimeMillis() }
    }

    /** Canales de este partido en un país ("ESPN 2", "Win Sports+"…), según su programación de TV. */
    private fun tvFor(m: Match, cc: String = "co"): List<String> {
        val h = teamTerms(m.home).map(::word); val a = teamTerms(m.away).map(::word)
        if (h.isEmpty() || a.isEmpty()) return emptyList()
        val hit = tvList.firstOrNull { tv ->
            tv.cc == cc && kotlin.math.abs(tv.t - m.start) <= 45 * 60 &&
                ((h.any { it.containsMatchIn(tv.home) } && a.any { it.containsMatchIn(tv.away) }) ||
                 (h.any { it.containsMatchIn(tv.away) } && a.any { it.containsMatchIn(tv.home) }))
        }
            // Si un equipo tiene otro nombre: basta con que coincida uno y la hora exacta (±10 min)
            ?: tvList.firstOrNull { tv ->
                tv.cc == cc && kotlin.math.abs(tv.t - m.start) <= 10 * 60 &&
                    ((h.any { it.containsMatchIn(tv.home) } || a.any { it.containsMatchIn(tv.away) }) ||
                     (h.any { it.containsMatchIn(tv.away) } || a.any { it.containsMatchIn(tv.home) }))
            }
        return hit?.channels.orEmpty()
    }

    /**
     * Qué canales pasan el partido en cada país (para mostrarlos y buscarlos a mano):
     * ("Colombia", ["Win Sports+"]), ("México", ["TUDN", "Canal 5"])…  Sin apps ni páginas web.
     */
    fun tvByCountry(m: Match): List<Pair<String, List<String>>> {
        val seen = HashSet<String>()
        val out = ArrayList<Pair<String, List<String>>>()
        for (cc in COUNTRIES) {
            val ns = tvFor(m, cc).filter { n ->
                val low = n.lowercase(Locale.ROOT)
                !RX_MATCHES_12.containsMatchIn(low) &&
                    seen.add(fold(low.replace(RX_MATCHES_13, "")))
            }
            if (ns.isNotEmpty()) out += (countryNames[cc] ?: cc.uppercase()) to ns
        }
        if (out.isEmpty()) m.broadcasts.filter { seen.add(fold(it)) }.takeIf { it.isNotEmpty() }?.let { out += "Según ESPN" to it }
        return out
    }

    /** Cómo puede llamarse ese canal en una lista ("Win Fútbol +" → "win+ futbol", "win sports+"…). */
    private fun aliases(tvName: String): List<String> {
        val f = fold(tvName.replace(RX_MATCHES_14, "")).replace(" +", "+")   // "TUDN (US)" → "tudn"
        val out = LinkedHashSet<String>()
        out += f
        when {
            f.startsWith("win futbol") || f == "win+ futbol" || f == "win futbol+" -> { out += "win+ futbol"; out += "win futbol"; out += "win sports+"; out += "win+" }
            f == "win sports" -> { out += "win sports"; out += "win tv" }
            f.startsWith("dsports") -> { val n = f.removePrefix("dsports").trim(); out += "directv sports" + (if (n.isNotEmpty()) " $n" else ""); out += "dsports" + (if (n.isNotEmpty()) " $n" else "") }
            f.startsWith("m+ ") || f.startsWith("movistar+ ") -> { val r = f.substringAfter(' '); out += "m+ $r"; out += "movistar $r"; out += "movistar+ $r" }
            f.startsWith("espn") -> {}
        }
        // Plataformas que no son canales de TV: no se buscan
        return out.filter { it.length >= 3 && !RX_MATCHES_15.containsMatchIn(it) }
    }

    /** Palabra exacta que además no siga con un número ("ESPN" no es "ESPN 2"). */
    private fun channelWord(term: String) = Regex("(?<![a-z0-9])" + Regex.escape(term) + "(?![a-z0-9+])(?!\\s+\\d)")

    // ── La guía que TÚ ves en cada canal deportivo (la misma de la Cabina) ──

    private val sportsRe = Regex("(?<![a-z0-9])(espn|win|directv|dsports|dgo|fox|tnt|caracol|rcn|sky|bein|dazn|tyc|star|disney|paramount|gol|golazo|telemundo|univision|tudn|movistar|eleven|claro|tigo|futbol|deportes|deportiva|sport|sports|sportv|premiere|liga|laliga|champions|nba|nfl)(?![a-z])")
    private val vsRe = Regex("[a-z0-9] (vs|x|v) [a-z0-9]")

    private class Table(val at: Long, val rows: List<Pair<Channel, List<EpgItem>>>)
    private val tables = HashMap<String, Table>()
    private val tableLock = kotlinx.coroutines.sync.Mutex()   // todos los partidos esperan una sola búsqueda

    /** Canales deportivos de la lista con su guía (la que muestra la app). Se guarda 5 minutos. */
    private suspend fun sportsGuide(repo: TvRepo, idx: TvRepo.Index): List<Pair<Channel, List<EpgItem>>> = tableLock.withLock {
        val acc = repo.api.account.key
        synchronized(tables) { tables[acc] }?.let { if (System.currentTimeMillis() - it.at < 5 * 60_000) return@withLock it.rows }
        val chans = withContext(Dispatchers.Default) {
            idx.channels.filter { sportsRe.containsMatchIn(fold(it.name)) }.distinctBy { it.id }.take(220)
        }
        val rows = coroutineScope {
            val now = System.currentTimeMillis()
            chans.map { c -> async { c to runCatching { repo.epg(c) }.getOrDefault(emptyList())
                .filter { it.end > now - 3 * 3600_000L && it.start < now + 12 * 3600_000L } } }.awaitAll()
        }.filter { it.second.isNotEmpty() }
        synchronized(tables) { tables[acc] = Table(System.currentTimeMillis(), rows) }
        rows
    }

    /** Programas de la guía de un canal en la hora del partido. */
    private fun around(m: Match, l: List<EpgItem>): List<EpgItem> {
        val from = (m.start - 20 * 60) * 1000; val to = (m.start + 110 * 60) * 1000
        return l.filter { it.end > from && it.start < to }
    }

    /** Canales de tus listas que pasan el partido. */
    /** [deep] = también revisa la guía de todos los canales deportivos (solo desde la pantalla de Partidos). */
    suspend fun channelsFor(repo: TvRepo, m: Match, deep: Boolean = true): Found {
        val acc = repo.api.account.key
        val key = acc + "|" + m.id
        if (m.over) return Found.NONE   // ya terminó: no tiene sentido mandar a un canal
        synchronized(found) { found[key] }?.let { (t, f) -> if (System.currentTimeMillis() - t < 10 * 60_000) return f }
        // Lo guardado en el aparato (de hace menos de 20 min) sirve igual: no se busca otra vez
        synchronized(saved) { saved[key] }?.takeIf { System.currentTimeMillis() - it.at < 20 * 60_000 && synchronized(found) { key !in found } }?.let { sv ->
            peek(repo, m)?.takeIf { it.channels.size == sv.ids.size }?.let { f ->
                synchronized(found) { found[key] = sv.at to f }
                return f
            }
        }
        val idx = repo.peekIndex() ?: runCatching { repo.searchIndex() }.getOrNull() ?: return Found.NONE
        // Primero la programación de TV (rápido). La guía de 200 canales solo se espera si la
        // programación no trae el partido; si ya estaba lista, se usa para ordenar las opciones.
        runCatching { loadTv() }
        val listed = COUNTRIES.any { tvFor(m, it).isNotEmpty() }
        val table = when {
            listed -> synchronized(tables) { tables[acc] }?.rows.orEmpty()
            deep -> kotlinx.coroutines.withTimeoutOrNull(12_000) { runCatching { sportsGuide(repo, idx) }.getOrDefault(emptyList()) }.orEmpty()
            else -> emptyList()
        }
        val h = teamTerms(m.home).map(::word); val a = teamTerms(m.away).map(::word)
        fun names(p: EpgItem): Boolean { val t = fold(p.title + " " + p.episode); return h.any { it.containsMatchIn(t) } && a.any { it.containsMatchIn(t) } }
        fun other(p: EpgItem): Boolean { val t = fold(p.title); return vsRe.containsMatchIn(t) && !names(p) }
        val guideOf0 = table.associate { it.first.id to it.second }
        // Se juntan TODAS las opciones (si una se equivoca, ▲▼ pasa a la siguiente):
        //  1) lo que dice la programación de Colombia; 2) lo que confirma la guía de tus canales;
        //  3) lo que dice la programación de otros países (Argentina, México, Chile…), primero los canales marcados con ese país.
        val tvNames = tvFor(m)
        val folded = withContext(Dispatchers.Default) { idx.channels.map { it to fold(it.name).replace(" +", "+") } }
        suspend fun find(tvn: List<String>, cc: String, max: Int): List<Channel> = withContext(Dispatchers.Default) {
            val terms = tvn.flatMap(::aliases).distinct().map(::channelWord)
            val r = ArrayList<Channel>()
            for (term in terms) for ((c, f) in folded) {
                if (r.size >= max * 3) break
                if (term.containsMatchIn(f) && r.none { it.id == c.id }) r += c
            }
            val tag = countryTag[cc]
            r.sortedBy { c ->
                val progs = guideOf0[c.id]?.let { around(m, it) }.orEmpty()
                val g = when { progs.any(::names) -> 0; progs.any(::other) -> 4; else -> 2 }
                val f = fold(c.name)
                g + (if (tag != null && tag.containsMatchIn(f)) 0 else 1)
            }.filter { c -> guideOf0[c.id]?.let { around(m, it) }.orEmpty().none(::other) || cc == "co" }.take(max)
        }
        val all = LinkedHashMap<String, Channel>()
        val why = HashMap<String, String>()
        val coHits = if (tvNames.isNotEmpty()) find(tvNames, "co", 8) else emptyList()
        coHits.forEach { if (all.putIfAbsent(it.id, it) == null) why[it.id] = "Programación de Colombia" }
        val guideSure = withContext(Dispatchers.Default) { table.filter { (_, l) -> around(m, l).any(::names) }.map { it.first }.take(8) }
        guideSure.forEach { if (all.putIfAbsent(it.id, it) == null) why[it.id] = "La guía lo confirma" }
        for (cc in COUNTRIES.drop(1)) {
            if (all.size >= 16) break
            val ns = tvFor(m, cc)
            if (ns.isNotEmpty()) find(ns, cc, 4).forEach { if (all.putIfAbsent(it.id, it) == null) why[it.id] = "Programación de " + (countryNames[cc] ?: cc.uppercase()) }
        }
        if (all.isNotEmpty()) {
            val conf = guideSure.map { it.id }.toSet() + all.values.filter { c -> guideOf0[c.id]?.let { around(m, it) }.orEmpty().any(::names) }.map { it.id }
            val f = Found(all.values.take(16), true, tvNames, why, conf)   // todas salen de una programación o de la guía
            if (deep || f.channels.isNotEmpty()) { synchronized(found) { found[key] = System.currentTimeMillis() to f }; persist() }
            return f
        }
        // 2) Posibles: los que suelen pasar la liga, MENOS los que a esa hora dan otro partido o una repetición
        val guideOf = table.associate { it.first.id to it.second }
        val busy = synchronized(found) {
            found.filter { (k, v) -> k.startsWith("$acc|") && k != key && v.second.sure }.values
                .flatMap { it.second.channels }.map { it.id }.toSet()
        }
        val out = LinkedHashMap<String, Channel>()
        val leagueNames = (m.broadcasts + m.league.channels).map { fold(it) }.filter { it.length >= 3 }.distinct()
        if (leagueNames.isNotEmpty()) withContext(Dispatchers.Default) {
            val folded = idx.channels.map { it to fold(it.name) }
            for (n in leagueNames.map(::word)) {
                for ((c, f) in folded) {
                    if (out.size >= 8) break
                    if (c.id in busy || !n.containsMatchIn(f)) continue
                    val progs = guideOf[c.id]?.let { around(m, it) }.orEmpty()
                    if (progs.any(::other)) continue   // a esa hora da otro partido
                    out.putIfAbsent(c.id, c)
                }
            }
        }
        val f = Found(out.values.take(8), false, tvNames, out.keys.associateWith { "Suele pasar esta liga" })
        if (!deep) return f   // resultado a medias: no se guarda (la pantalla de Partidos hará la búsqueda completa)
        // Sin canales: se vuelve a intentar pronto (quizás la programación aún no había llegado)
        if (f.channels.isEmpty()) { if (tvList.isNotEmpty()) synchronized(found) { found[key] = (System.currentTimeMillis() - 8 * 60_000) to f }; return f }
        synchronized(found) { found[key] = System.currentTimeMillis() to f }; persist()
        return f
    }

    /** Para "Elegir guía": guías cuyo programa de ahora es un partido en juego ("⚽ Nacional vs Millonarios"). */
    fun guidesNow(): List<Pair<String, String>> {
        if (!ExternalEpg.isReady()) return emptyList()
        val out = ArrayList<Pair<String, String>>()
        for (m in today.value.filter { it.live }) {
            guideHits(m, null).forEach { out += it to "${m.home.short} vs ${m.away.short}" }
        }
        return out.distinctBy { it.first }.take(12)
    }

    /** El partido en juego que se está viendo en este canal (para el marcador de la Cabina). */
    fun onChannel(repo: TvRepo, ch: Channel): Match? {
        val acc = repo.api.account.key
        val live = today.value.filter { it.live }
        if (live.isEmpty()) return null
        synchronized(found) {
            return live.firstOrNull { m -> found[acc + "|" + m.id]?.second?.let { f -> f.sure && f.channels.any { it.id == ch.id } } == true }
        }
    }

    /** El partido en juego que pasa este canal (null si ninguno). */
    suspend fun forChannel(repo: TvRepo, ch: Channel): Match? {
        onChannel(repo, ch)?.let { return it }
        runCatching { load() }
        for (m in today.value.filter { it.live }) {
            val f = runCatching { channelsFor(repo, m, deep = false) }.getOrDefault(Found.NONE)
            if (f.sure && f.channels.any { it.id == ch.id }) return m
        }
        return null
    }

    /** Un partido en juego que esté en tus listas (para arrancar JOX3 En Vivo con él). */
    suspend fun liveNowChannels(repo: TvRepo): List<Channel>? {
        runCatching { load() }
        for (m in today.value.filter { it.live }) {
            val f = runCatching { channelsFor(repo, m) }.getOrDefault(Found.NONE)
            if (f.sure && f.channels.isNotEmpty()) return f.channels
        }
        return null
    }
}
