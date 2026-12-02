package com.jox3.iptvexo.tv.player

import android.content.Context
import com.jox3.iptvexo.tv.data.Account
import com.jox3.iptvexo.tv.data.AccountStore
import com.jox3.iptvexo.tv.data.M3uLists
import com.jox3.iptvexo.tv.data.Channel
import com.jox3.iptvexo.tv.data.ServerHub
import com.jox3.iptvexo.tv.data.TvRepo
import com.jox3.iptvexo.tv.data.XtreamApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Respaldo automático de canales en vivo: si un canal se cae o se queda cargando, la app pasa
 * sola a otra señal del MISMO canal (otra calidad del mismo servidor o el mismo canal en otro de
 * tus servidores), sin salir del reproductor. La señal que funcionó se recuerda: al volver a
 * abrir el canal arranca directo en ella ("siempre la mejor opción").
 */
object Failover {
    private const val PREFS = "jox3_player"
    private const val REMEMBER_MS = 12 * 3600_000L
    private const val LIST_TTL = 15 * 60_000L

    /** Otra señal del canal. */
    data class Alt(val account: Account, val id: String, val name: String, val tag: String) {
        val key get() = account.key + "|" + id
    }

    fun enabled(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("auto_failover", true)
    fun setEnabled(ctx: Context, on: Boolean) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("auto_failover", on).apply()

    // ── Mismo canal ──

    private val QUALITY = Regex(
        "\\b(4k|uhd|2160p?|fhd|1080[pi]?|hd|720p?|sd|480p?|hq|lq|hevc|h ?26[45]|x26[45]|50 ?fps|60 ?fps|fps|" +
            "backup|bkp|alt|alterno|op(cion)? ?\\d|server ?\\d|s\\d|vip|ott|direct[oa]?|multi ?audio)\\b"
    )
    private val COUNTRY = setOf("co", "col", "mx", "mex", "ar", "arg", "cl", "pe", "ec", "us", "usa", "es", "lat", "latam", "ve", "uy", "py", "bo", "cr", "pa", "do", "pr", "gt", "hn", "sv", "ni", "int")

    /**
     * Identidad de un canal para reconocer otras señales del mismo: sin calidad ("HD", "FHD"…),
     * sin marcas de respaldo ni país al principio. "CNN EN ESPAÑOL FHD" y "CO | CNN en Español HD"
     * dan lo mismo; "CNN International" y "ESPN 2" / "ESPN 3" no.
     */
    fun identity(name: String): String {
        var s = TvRepo.normalize(com.jox3.iptvexo.tv.data.Names.channel(name))
        s = s.replace(Regex("\\[[^\\]]*]|\\([^)]*\\)"), " ").replace("+", " plus ").replace("&", " and ")
        s = s.replace(Regex("[^a-z0-9 ]+"), " ")
        s = QUALITY.replace(s, " ")
        val t = s.split(' ').filter { it.isNotBlank() }.toMutableList()
        while (t.size > 1 && t[0] in COUNTRY) t.removeAt(0)
        return t.joinToString("")
    }

    /** Preferencia de calidad (la de más arriba primero): FHD → HD → 4K → SD → sin etiqueta. */
    private fun rank(tag: String) = when {
        tag.startsWith("FHD") -> 0
        tag.startsWith("HD") -> 1
        tag.startsWith("4K") -> 2
        tag.isEmpty() -> 3
        else -> 4
    }

    // ── Listas de canales de cada servidor ──

    private val lists = HashMap<String, Pair<Long, List<Channel>>>()

    /** Canales en vivo de un servidor (caché de 15 min). */
    suspend fun liveChannels(acc: Account, repo: TvRepo): List<Channel> = channelsOf(acc, repo)

    /**
     * Canales de OTRO servidor que se ponen desde este (sin cambiar de servidor): id inventado
     * "ext:…" → su señal real. Así el reproductor sabe de dónde sacarlo aunque se vuelva a él.
     */
    val external = java.util.concurrent.ConcurrentHashMap<String, Alt>()

    fun externalChannel(alt: Alt, logo: String, categoryId: String = ""): Channel {
        val id = "ext:" + (alt.account.key.hashCode().toUInt().toString(36)) + "_" + alt.id
        external[id] = alt
        return Channel(id, alt.name, logo, categoryId, 1)
    }

    private suspend fun channelsOf(acc: Account, repo: TvRepo): List<Channel> {
        if (acc.key == repo.api.account.key) repo.peekIndex()?.channels?.let { return it }
        synchronized(lists) { lists[acc.key] }?.let { (t, l) -> if (System.currentTimeMillis() - t < LIST_TTL) return l }
        val l = withTimeoutOrNull(12_000) { runCatching { XtreamApi(acc).channels() }.getOrNull() } ?: return emptyList()
        synchronized(lists) { lists[acc.key] = System.currentTimeMillis() to l }
        return l
    }

    /**
     * Otras señales del canal [ch] (de [repo]), sin las de [skip]. Primero las del mismo servidor
     * (no gastan otra conexión), luego tus otros servidores en orden; dentro de cada uno, FHD → HD → 4K → SD.
     * Los servidores que están caídos (rojo) van al final.
     */
    suspend fun candidates(ctx: Context, repo: TvRepo, ch: Channel, skip: Set<String>): List<Alt> = withContext(Dispatchers.IO) {
        val id = identity(ch.name)
        if (id.length < 2) return@withContext emptyList()
        val me = repo.api.account
        // Lista .m3u (súper lista): primero las otras opciones de ese mismo canal, en el
        // orden en que las dejó JOX3 Verifier (la mejor primero)
        val opts = if (!M3uLists.isList(me)) emptyList() else {
            val base = ch.id.substringBefore('~')
            (1..M3uLists.options(me, base)).map { n -> Alt(me, if (n == 1) base else "$base~$n", ch.name, "Opción $n") }
                .filter { it.key !in skip && it.id != ch.id }
        }
        if (opts.isNotEmpty()) return@withContext opts
        val accounts = listOf(me) + AccountStore(ctx).shown().filter { it.key != me.key }
        val out = ArrayList<Alt>()
        val lists = accounts.sortedBy { a ->
            val st = ServerHub.status[a.key]
            when { a.key == me.key -> 0; st == null || st.ok -> 1; else -> 2 }
        }.map { acc -> acc to channelsOf(acc, repo) }
        // Nombres que la IA ya confirmó como el mismo canal (p. ej. "CNN ES" = "CNN en Español")
        val alsoSame = sameByAi(ctx, ch.name)
        lists.forEach { (acc, chans) ->
            out += chans.filter { c -> identity(c.name).let { it == id || it in alsoSame } }
                .map { c -> Alt(acc, c.id, c.name, ServerHub.tagOf(c.name)) }
                .filter { it.key !in skip && !(acc.key == me.key && it.id == ch.id) }
        }
        // Ninguna señal con el mismo nombre: la IA revisa nombres parecidos de tus servidores
        if (out.isEmpty() && alsoSame.isEmpty()) {
            val learned = askSame(ctx, ch, lists.flatMap { it.second })
            if (learned.isNotEmpty()) lists.forEach { (acc, chans) ->
                out += chans.filter { c -> identity(c.name) in learned }
                    .map { c -> Alt(acc, c.id, c.name, ServerHub.tagOf(c.name)) }
                    .filter { it.key !in skip && !(acc.key == me.key && it.id == ch.id) }
            }
        }
        // Lo que midieron los demás equipos con estas señales (para ordenarlas mejor)
        runCatching { Stability.prefetch(out.map { it.account to it.id }) }
        // La más estable primero (puntaje medido en este equipo); el mismo servidor tiene una
        // pequeña ventaja porque no gasta otra conexión. A igual puntaje, por calidad.
        out.sortedWith(compareByDescending<Alt> {
            Stability.score(ctx, it.account, it.id, it.name) + (if (it.account.key == me.key) 5 else 0)
        }.thenBy { rank(it.tag) })
    }

    /** Señal elegida desde el buscador ("Mejor opción") para el próximo canal que se abra: id del canal → señal. */
    @Volatile var preset: Pair<String, Alt>? = null

    // ── IA: mismo canal con nombres muy distintos ──

    private fun sameKey(name: String) = "same_" + identity(name)

    /** Identidades que la IA ya dijo que son este mismo canal. */
    private fun sameByAi(ctx: Context, name: String): Set<String> =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(sameKey(name), null)
            ?.split('|')?.filter { it.isNotBlank() }?.toSet().orEmpty()

    /**
     * Pregunta a la IA cuáles de los canales con nombre parecido (que comparten una palabra
     * importante) son el mismo. Lo que responde se guarda para la próxima vez.
     */
    private suspend fun askSame(ctx: Context, ch: Channel, all: List<Channel>): Set<String> {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.contains(sameKey(ch.name))) return emptySet()   // ya se preguntó (y dijo que ninguno)
        val words = TvRepo.normalize(com.jox3.iptvexo.tv.data.Names.channel(ch.name)).split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 3 && it !in setOf("hd", "fhd", "sd", "uhd", "tv", "canal", "channel") }
        if (words.isEmpty()) return emptySet()
        val me = identity(ch.name)
        val near = all.asSequence().filter { c ->
            val n = TvRepo.normalize(c.name)
            identity(c.name) != me && words.any { w -> n.contains(w) }
        }.distinctBy { identity(it.name) }.take(15).toList()
        if (near.isEmpty()) { prefs.edit().putString(sameKey(ch.name), "").apply(); return emptySet() }
        val res = withContext(Dispatchers.IO) {
            runCatching {
                val body = org.json.JSONObject().put("n", ch.name).put("c", org.json.JSONArray(near.map { it.name })).toString()
                val req = okhttp3.Request.Builder().url("${com.jox3.iptvexo.tv.data.CloudSync.SERVER}/v1/ai/same")
                    .post(body.toRequestBody("application/json".toMediaType())).build()
                com.jox3.iptvexo.NetClient.api().newCall(req).execute().use { r ->
                    if (!r.isSuccessful) null else org.json.JSONObject(r.body?.string().orEmpty()).optJSONArray("same")
                }
            }.getOrNull()
        } ?: return emptySet()
        val same = (0 until res.length()).mapNotNull { near.getOrNull(res.optInt(it, -1))?.let { c -> identity(c.name) } }.toSet()
        prefs.edit().putString(sameKey(ch.name), same.joinToString("|")).apply()
        return same
    }

    // ── La señal que funcionó, por canal ──

    private fun memKey(acc: Account, ch: Channel) = "alt_" + acc.key.hashCode() + "_" + ch.id

    fun remember(ctx: Context, acc: Account, ch: Channel, alt: Alt) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(memKey(acc, ch), "${System.currentTimeMillis()}\u0001${alt.account.key}\u0001${alt.id}\u0001${alt.name}\u0001${alt.tag}")
            .apply()
    }

    fun forget(ctx: Context, acc: Account, ch: Channel) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(memKey(acc, ch)).apply()

    /** La señal de respaldo que funcionó la última vez (si fue hace menos de 12 horas y el servidor sigue). */
    fun remembered(ctx: Context, acc: Account, ch: Channel): Alt? {
        val v = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(memKey(acc, ch), null) ?: return null
        val p = v.split('\u0001')
        if (p.size < 5 || System.currentTimeMillis() - (p[0].toLongOrNull() ?: 0) > REMEMBER_MS) return null
        val other = (AccountStore(ctx).shown() + acc).firstOrNull { it.key == p[1] } ?: return null
        return Alt(other, p[2], p[3], p[4])
    }

    /** "CNN EN ESPAÑOL FHD · servidor B" para los avisos. */
    fun label(ctx: Context, current: Account, alt: Alt): String {
        val tag = alt.tag.ifBlank { "otra señal" }
        if (alt.account.key == current.key) return tag
        val all = AccountStore(ctx).all()
        return "$tag · servidor ${ServerHub.letter(all, alt.account)} (${ServerHub.name(all, alt.account)})"
    }
}
