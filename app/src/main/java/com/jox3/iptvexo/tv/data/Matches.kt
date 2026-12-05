package com.jox3.iptvexo.tv.data

import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * "Partidos de hoy" (JOX3 En Vivo): marcadores del día desde el marcador público de ESPN
 * (sin clave y sin pasar por el servidor de JOX3) y el canal de tus listas que los pasa.
 *
 * El canal se busca así, de más seguro a menos:
 *  1. la guía de programación: un programa a esa hora con los nombres de los equipos;
 *  2. el nombre del canal que transmite según ESPN o el habitual de la liga en Colombia.
 */
object Matches {
    class League(val slug: String, val name: String, val channels: List<String>, val onlyTeam: String? = null)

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
    )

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

    // ── Marcadores ──

    private fun url(slug: String) = "https://site.api.espn.com/apis/site/v2/sports/soccer/$slug/scoreboard?lang=es&region=co"

    private fun fetch(l: League): List<Match> {
        val req = okhttp3.Request.Builder().url(url(l.slug)).header("User-Agent", "Mozilla/5.0 (Linux; Android) JOX3TV").build()
        val body = com.jox3.iptvexo.NetClient.api().newCall(req).execute().use { r ->
            if (!r.isSuccessful) return emptyList()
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
        if (!force && System.currentTimeMillis() - loadedAt < 55_000 && today.value.isNotEmpty()) return
        if (today.value.isEmpty()) status.value = "Buscando los partidos de hoy…"
        val all = withContext(Dispatchers.IO) {
            coroutineScope {
                LEAGUES.map { l -> async { runCatching { fetch(l) }.getOrDefault(emptyList()) } }.awaitAll().flatten()
            }
        }
        loadedAt = System.currentTimeMillis()
        // Solo lo de hoy (ESPN a veces trae el siguiente partido de la liga, días después)
        val endOfDay = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 23); set(java.util.Calendar.MINUTE, 59)
        }.timeInMillis / 1000
        val shown = all.filter { it.live || it.start <= endOfDay }
        if (all.isEmpty() && today.value.isNotEmpty()) return   // sin internet: se deja lo último
        today.value = shown
        status.value = if (shown.isEmpty()) "Hoy no hay partidos de las ligas que sigue la app." else ""
    }

    /** Vuelve a pedir solo la liga de un partido (para el marcador de la Cabina). */
    suspend fun refresh(m: Match): Match? = withContext(Dispatchers.IO) {
        runCatching { fetch(m.league) }.getOrNull()?.firstOrNull { it.id == m.id }
    }?.also { fresh -> today.value = today.value.map { if (it.id == fresh.id) fresh else it } }

    // ── Encontrar el canal ──

    private fun fold(x: String) = Normalizer.normalize(x.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").replace(Regex("[^a-z0-9+ ]"), " ").replace(Regex("\\s+"), " ").trim()

    private val weak = setOf("fc", "cf", "cd", "sc", "ac", "club", "de", "del", "la", "el", "real", "atletico", "deportivo",
        "independiente", "united", "city", "sporting", "athletic", "sd", "ud", "afc", "the")

    /** Palabras que identifican a un equipo ("Atlético Nacional" → "nacional"; "Millonarios FC" → "millonarios"). */
    private fun teamTerms(t: Team): List<String> {
        val out = LinkedHashSet<String>()
        for (n in listOf(t.short, t.name)) {
            val f = fold(n)
            if (f.length >= 4) out += f
            f.split(' ').filter { it.length >= 4 && it !in weak }.forEach { out += it }
        }
        return out.toList()
    }

    private fun word(term: String) = Regex("(?<![a-z0-9])" + Regex.escape(term) + "(?![a-z0-9+])")

    private val found = HashMap<String, Pair<Long, List<Channel>>>()

    /** Canales de tus listas que pasan el partido (los más seguros primero; vacía si no aparece). */
    suspend fun channelsFor(repo: TvRepo, m: Match): List<Channel> {
        val key = repo.api.account.key + "|" + m.id
        synchronized(found) { found[key] }?.let { (t, l) -> if (System.currentTimeMillis() - t < 10 * 60_000) return l }
        val idx = repo.peekIndex() ?: runCatching { repo.searchIndex() }.getOrNull() ?: return emptyList()
        val out = LinkedHashMap<String, Channel>()
        // 1) La guía: programa a esa hora que nombra a los equipos
        if (ExternalEpg.isReady()) {
            val byGuide = runCatching { Today.serverChannels(repo) }.getOrDefault(emptyMap())
            val hits = withContext(Dispatchers.Default) {
                val h = teamTerms(m.home).map(::word); val a = teamTerms(m.away).map(::word)
                val from = m.start - 20 * 60; val to = m.start + 110 * 60
                val res = ArrayList<Pair<Int, String>>()
                for (c in ExternalEpg.channels()) {
                    if (c.key !in byGuide) continue
                    for (p in c.progs) {
                        if (p.stop <= from || p.start >= to) continue
                        val t = fold(p.title + " " + p.episode)
                        val n = (if (h.any { it.containsMatchIn(t) }) 1 else 0) + (if (a.any { it.containsMatchIn(t) }) 1 else 0)
                        if (n > 0) res += n to c.key
                    }
                }
                val both = res.filter { it.first == 2 }
                (both.ifEmpty { res }).sortedByDescending { it.first }.map { it.second }.distinct()
            }
            hits.forEach { k -> byGuide[k]?.let { ch -> out.putIfAbsent(ch.id, ch) } }
        }
        // 2) Por el nombre del canal que lo transmite
        val names = (m.broadcasts + m.league.channels).map { fold(it) }.filter { it.length >= 3 }.distinct()
        if (names.isNotEmpty()) withContext(Dispatchers.Default) {
            val folded = idx.channels.map { it to fold(it.name) }
            for (n in names.map(::word)) {
                for ((c, f) in folded) {
                    if (out.size >= 8) break
                    if (n.containsMatchIn(f)) out.putIfAbsent(c.id, c)
                }
            }
        }
        val list = out.values.take(8)
        synchronized(found) { found[key] = System.currentTimeMillis() to list }
        return list
    }

    /** El partido en juego que se está viendo en este canal (para el marcador de la Cabina). */
    fun onChannel(repo: TvRepo, ch: Channel): Match? {
        val acc = repo.api.account.key
        val live = today.value.filter { it.live }
        if (live.isEmpty()) return null
        synchronized(found) {
            return live.firstOrNull { m -> found[acc + "|" + m.id]?.second?.any { it.id == ch.id } == true }
        }
    }

    /** El partido en juego que pasa este canal (null si ninguno). */
    suspend fun forChannel(repo: TvRepo, ch: Channel): Match? {
        onChannel(repo, ch)?.let { return it }
        runCatching { load() }
        for (m in today.value.filter { it.live }) {
            if (runCatching { channelsFor(repo, m) }.getOrDefault(emptyList()).any { it.id == ch.id }) return m
        }
        return null
    }

    /** Un partido en juego que esté en tus listas (para arrancar JOX3 En Vivo con él). */
    suspend fun liveNowChannels(repo: TvRepo): List<Channel>? {
        runCatching { load() }
        for (m in today.value.filter { it.live }) {
            val chans = runCatching { channelsFor(repo, m) }.getOrDefault(emptyList())
            if (chans.isNotEmpty()) return chans
        }
        return null
    }
}
