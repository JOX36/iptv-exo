package com.jox3.tvdesktop.player

import com.jox3.tvdesktop.core.JsonPrefs
import com.jox3.tvdesktop.core.Settings
import com.jox3.tvdesktop.data.Account
import com.jox3.tvdesktop.data.Channel
import com.jox3.tvdesktop.data.CloudSync
import com.jox3.tvdesktop.data.Names
import com.jox3.tvdesktop.data.ServerHub
import com.jox3.tvdesktop.data.TvRepo
import com.jox3.tvdesktop.data.XtreamApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Respaldo automático de canales en vivo (igual que Android): si un canal se cae o se queda
 * cargando, el programa pasa solo a otra señal del MISMO canal (otra calidad del mismo servidor
 * o el mismo canal en otro de tus servidores), sin salir del reproductor. La señal que funcionó
 * se recuerda 12 horas: al volver a abrir el canal arranca directo en ella.
 */
object Failover {
    private const val REMEMBER_MS = 12 * 3600_000L
    private const val LIST_TTL = 15 * 60_000L
    private val prefs = JsonPrefs("respaldo.json")

    /** Otra señal del canal. */
    data class Alt(val account: Account, val id: String, val name: String, val tag: String) {
        val key get() = account.key + "|" + id
    }

    var enabled: Boolean
        get() = Settings.bool("live.failover", true)
        set(v) { Settings.put("live.failover", v) }

    // ── Mismo canal ──

    private val QUALITY = Regex(
        "\\b(4k|uhd|2160p?|fhd|1080[pi]?|hd|720p?|sd|480p?|hq|lq|hevc|h ?26[45]|x26[45]|50 ?fps|60 ?fps|fps|" +
            "backup|bkp|alt|alterno|op(cion)? ?\\d|server ?\\d|s\\d|vip|ott|direct[oa]?|multi ?audio)\\b"
    )
    private val COUNTRY = setOf("co", "col", "mx", "mex", "ar", "arg", "cl", "pe", "ec", "us", "usa", "es", "lat", "latam", "ve", "uy", "py", "bo", "cr", "pa", "do", "pr", "gt", "hn", "sv", "ni", "int")

    /**
     * Identidad de un canal para reconocer otras señales del mismo (igual que Android): sin
     * calidad, sin marcas de respaldo ni país al principio. "CNN EN ESPAÑOL FHD" y
     * "CO | CNN en Español HD" dan lo mismo; "CNN International" y "ESPN 2" / "ESPN 3" no.
     */
    fun identity(name: String): String {
        var s = TvRepo.normalize(Names.channel(name))
        s = s.replace(Regex("\\[[^\\]]*]|\\([^)]*\\)"), " ").replace("+", " plus ").replace("&", " and ")
        s = s.replace(Regex("[^a-z0-9 ]+"), " ")
        s = QUALITY.replace(s, " ")
        val t = s.split(' ').filter { it.isNotBlank() }.toMutableList()
        while (t.size > 1 && t[0] in COUNTRY) t.removeAt(0)
        return t.joinToString("")
    }

    /** Preferencia de calidad: FHD → HD → 4K → sin etiqueta → SD. */
    private fun rank(tag: String) = when {
        tag.startsWith("FHD") -> 0
        tag.startsWith("HD") -> 1
        tag.startsWith("4K") -> 2
        tag.isEmpty() -> 3
        else -> 4
    }

    // ── Listas de canales de cada servidor ──

    private val lists = HashMap<String, Pair<Long, List<Channel>>>()

    /**
     * Canales de OTRO servidor que se ponen desde este (sin cambiar de servidor): id "ext:…" →
     * su señal real. Así el reproductor sabe de dónde sacarlo.
     */
    val external = java.util.concurrent.ConcurrentHashMap<String, Alt>()

    fun externalChannel(alt: Alt, logo: String, categoryId: String = ""): Channel {
        val id = "ext:" + alt.account.key.hashCode().toUInt().toString(36) + "_" + alt.id
        external[id] = alt
        return Channel(id, alt.name, logo, categoryId, 1)
    }

    /** Canales en vivo de un servidor (caché de 15 min; el actual usa su catálogo si ya está). */
    suspend fun channelsOf(acc: Account, repo: TvRepo): List<Channel> {
        if (acc.key == repo.api.account.key) repo.peekIndex()?.channels?.let { return it }
        synchronized(lists) { lists[acc.key] }?.let { (t, l) -> if (System.currentTimeMillis() - t < LIST_TTL) return l }
        val l = withTimeoutOrNull(12_000) { runCatching { XtreamApi(acc).channels() }.getOrNull() } ?: return emptyList()
        synchronized(lists) { lists[acc.key] = System.currentTimeMillis() to l }
        return l
    }

    /**
     * Otras señales del canal [ch] (de [repo]) en [accounts], sin las de [skip], de la más estable
     * a la menos (el mismo servidor tiene una pequeña ventaja: no gasta otra conexión). Los
     * servidores caídos (rojo) van al final.
     */
    suspend fun candidates(repo: TvRepo, ch: Channel, accounts: List<Account>, skip: Set<String>): List<Alt> = withContext(Dispatchers.IO) {
        val id = identity(ch.name)
        if (id.length < 2) return@withContext emptyList()
        val me = repo.api.account
        val all = listOf(me) + accounts.filter { it.key != me.key }
        val out = ArrayList<Alt>()
        val lists = all.sortedBy { a ->
            val st = ServerHub.status[a.key]
            when { a.key == me.key -> 0; st == null || st.ok -> 1; else -> 2 }
        }.map { acc -> acc to channelsOf(acc, repo) }
        // Nombres que la IA ya confirmó como el mismo canal ("CNN ES" = "CNN en Español")
        val alsoSame = sameByAi(ch.name)
        fun collect(match: (String) -> Boolean) = lists.forEach { (acc, chans) ->
            out += chans.filter { c -> match(identity(c.name)) }
                .map { c -> Alt(acc, c.id, c.name, ServerHub.tagOf(c.name)) }
                .filter { it.key !in skip && !(acc.key == me.key && it.id == ch.id) }
        }
        collect { it == id || it in alsoSame }
        // Ninguna con el mismo nombre: la IA revisa nombres parecidos de tus servidores
        if (out.isEmpty() && alsoSame.isEmpty()) {
            val learned = askSame(ch, lists.flatMap { it.second })
            if (learned.isNotEmpty()) collect { it in learned }
        }
        runCatching { Stability.prefetch(out.map { it.account to it.id }) }
        out.sortedWith(compareByDescending<Alt> {
            Stability.score(it.account, it.id, it.name) + (if (it.account.key == me.key) 5 else 0)
        }.thenBy { rank(it.tag) })
    }

    /** Señal elegida desde el buscador ("Mejor opción") para el próximo canal que se abra: id del canal → señal. */
    @Volatile var preset: Pair<String, Alt>? = null

    // ── IA: mismo canal con nombres muy distintos (mismo servicio que Android) ──

    private fun sameKey(name: String) = "same_" + identity(name)

    private fun sameByAi(name: String): Set<String> =
        prefs.string(sameKey(name))?.split('|')?.filter { it.isNotBlank() }?.toSet().orEmpty()

    private fun askSame(ch: Channel, all: List<Channel>): Set<String> {
        if (prefs.has(sameKey(ch.name))) return emptySet()   // ya se preguntó (y dijo que ninguno)
        val words = TvRepo.normalize(Names.channel(ch.name)).split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 3 && it !in setOf("hd", "fhd", "sd", "uhd", "tv", "canal", "channel") }
        if (words.isEmpty()) return emptySet()
        val me = identity(ch.name)
        val near = all.asSequence().filter { c ->
            val n = TvRepo.normalize(c.name)
            identity(c.name) != me && words.any { w -> n.contains(w) }
        }.distinctBy { identity(it.name) }.take(15).toList()
        if (near.isEmpty()) { prefs.put(sameKey(ch.name), ""); return emptySet() }
        val res = runCatching {
            val body = JSONObject().put("n", ch.name).put("c", JSONArray(near.map { it.name })).toString()
            val req = Request.Builder().url("${CloudSync.SERVER}/v1/ai/same").post(body.toRequestBody("application/json".toMediaType())).build()
            CloudSync.http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) null else JSONObject(r.body?.string().orEmpty()).optJSONArray("same")
            }
        }.getOrNull() ?: return emptySet()
        val same = (0 until res.length()).mapNotNull { near.getOrNull(res.optInt(it, -1))?.let { c -> identity(c.name) } }.toSet()
        prefs.put(sameKey(ch.name), same.joinToString("|"))
        return same
    }

    // ── La señal que funcionó, por canal ──

    private fun memKey(acc: Account, ch: Channel) = "alt_" + acc.key.hashCode() + "_" + ch.id

    fun remember(acc: Account, ch: Channel, alt: Alt) =
        prefs.put(memKey(acc, ch), "${System.currentTimeMillis()}\u0001${alt.account.key}\u0001${alt.id}\u0001${alt.name}\u0001${alt.tag}")

    fun forget(acc: Account, ch: Channel) = prefs.remove(memKey(acc, ch))

    /** La señal de respaldo que funcionó la última vez (hace menos de 12 h y el servidor sigue). */
    fun remembered(acc: Account, ch: Channel, accounts: List<Account>): Alt? {
        val p = prefs.string(memKey(acc, ch))?.split('\u0001') ?: return null
        if (p.size < 5 || System.currentTimeMillis() - (p[0].toLongOrNull() ?: 0) > REMEMBER_MS) return null
        val other = (accounts + acc).firstOrNull { it.key == p[1] } ?: return null
        return Alt(other, p[2], p[3], p[4])
    }

    /** "FHD · servidor B (nombre)" para los avisos. */
    fun label(current: Account, alt: Alt, all: List<Account>): String {
        val tag = alt.tag.ifBlank { "otra señal" }
        if (alt.account.key == current.key) return tag
        return "$tag · servidor ${ServerHub.letter(all, alt.account)} (${ServerHub.name(all, alt.account)})"
    }
}
