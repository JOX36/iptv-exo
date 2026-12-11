package com.jox3.iptvexo.tv.data

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * La libreta del vigilante: un celular en casa (la app JOX3 Vigilante) prueba los canales en vivo
 * de tus listas y sube cómo le fue a cada uno. Las apps la descargan (solo lo que cambió) y con eso:
 *  - los canales caídos van al final de las listas (o se esconden, según Ajustes),
 *  - al abrir un canal caído se pasa de una a la copia que funciona,
 *  - la "Mejor opción" y la "Recomendada" de Partidos eligen la que de verdad sirve.
 *
 * En el servidor solo está la huella del servidor y el número del canal: nunca usuario ni contraseña.
 */
object WatchBook {
    const val OK = 0
    const val SLOW = 1
    const val DEAD = 2

    /** Cómo le fue a un canal: [at] = cuándo se probó (ms del reloj del aparato). */
    class Entry(val st: Int, val ms: Int, val kb: Int, val at: Long)

    private val book = HashMap<String, HashMap<String, Entry>>()   // huella del servidor → id → resultado
    private val since = HashMap<String, Long>()                     // huella → hora del servidor de la última consulta
    @Volatile private var loaded = false
    @Volatile private var lastRefresh = 0L
    /** Sube cuando llega libreta nueva (las listas se vuelven a ordenar). */
    val version = mutableIntStateOf(0)

    fun srvOf(acc: Account) = com.jox3.iptvexo.tv.player.skip.SkipDetector.srvKey(acc.host)

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "watchbook.json")

    // ── Qué hacer con los caídos (Ajustes) ──
    /** 0 = al final de la lista (normal) · 1 = esconderlos · 2 = mostrar igual. */
    fun deadMode(ctx: Context) = ctx.getSharedPreferences("jox3_watch", Context.MODE_PRIVATE).getInt("dead_mode", 0)
    fun setDeadMode(ctx: Context, m: Int) {
        mode = m
        ctx.getSharedPreferences("jox3_watch", Context.MODE_PRIVATE).edit().putInt("dead_mode", m).apply()
        version.intValue++
    }
    @Volatile private var mode = 0

    /** Lo que se sabe de este canal, si es reciente (caído: 6 h · lento: 8 h · bien: 12 h). */
    fun entry(acc: Account, id: String): Entry? {
        val e = synchronized(book) { book[srvOf(acc)]?.get(id) } ?: return null
        val age = System.currentTimeMillis() - e.at
        val max = when (e.st) { DEAD -> 6; SLOW -> 8; else -> 12 } * 3600_000L
        return e.takeIf { age in -60_000..max }
    }

    fun isDead(acc: Account, id: String) = entry(acc, id)?.st == DEAD

    /** Para el puntaje de estabilidad: caído resta mucho, lento resta, bien y rápido suma. */
    fun adjust(acc: Account, id: String): Int {
        val e = entry(acc, id) ?: return 0
        return when (e.st) {
            DEAD -> -60
            SLOW -> -20
            else -> if (e.ms in 1..2500) 12 else 6
        }
    }

    /** La cuenta y el número real de un canal (los de otras listas vienen como "ext:…"). */
    private fun source(c: Channel, acc: Account): Pair<Account, String> =
        com.jox3.iptvexo.tv.player.Failover.external[c.id]?.let { it.account to it.id } ?: (acc to c.id)

    fun statusOf(c: Channel, acc: Account): Int? = source(c, acc).let { (a, id) -> entry(a, id)?.st }

    /**
     * Ordena una lista de canales según la libreta: los caídos al final (o fuera). Si casi todos
     * salen caídos, no se toca (seguramente falló la cuenta del vigilante, no los canales).
     */
    fun arrange(acc: Account, list: List<Channel>): List<Channel> {
        if (mode == 2 || list.isEmpty() || synchronized(book) { book.isEmpty() }) return list
        val dead = list.filter { statusOf(it, acc) == DEAD }
        if (dead.isEmpty() || dead.size > list.size * 0.8) return list
        val ids = dead.mapTo(HashSet()) { it.id }
        val alive = list.filter { it.id !in ids }
        return if (mode == 1) alive else alive + dead
    }

    /** De varias copias del mismo canal, la mejor según la libreta (bien y rápida > lenta > sin dato > caída). */
    fun rank(c: Channel, acc: Account): Int = when (statusOf(c, acc)) {
        OK -> 0; null -> 1; SLOW -> 2; else -> 3
    }

    // ── Descargar ──

    private fun loadFile(ctx: Context) {
        if (loaded) return
        loaded = true
        mode = deadMode(ctx)
        runCatching {
            val f = file(ctx)
            if (!f.exists()) return
            val o = JSONObject(f.readText())
            val b = o.optJSONObject("b") ?: return
            val s = o.optJSONObject("s")
            synchronized(book) {
                for (srv in b.keys()) {
                    val m = HashMap<String, Entry>()
                    val x = b.getJSONObject(srv)
                    for (id in x.keys()) x.optJSONArray(id)?.let { a -> m[id] = Entry(a.optInt(0), a.optInt(1), a.optInt(2), a.optLong(3)) }
                    book[srv] = m
                    s?.optLong(srv)?.takeIf { it > 0 }?.let { since[srv] = it }
                }
            }
        }
    }

    private fun saveFile(ctx: Context) {
        runCatching {
            val b = JSONObject(); val s = JSONObject()
            synchronized(book) {
                book.forEach { (srv, m) ->
                    val x = JSONObject()
                    m.forEach { (id, e) -> x.put(id, JSONArray().put(e.st).put(e.ms).put(e.kb).put(e.at)) }
                    b.put(srv, x)
                    since[srv]?.let { s.put(srv, it) }
                }
            }
            file(ctx).writeText(JSONObject().put("b", b).put("s", s).toString())
        }
    }

    /**
     * Trae lo nuevo de la libreta para estas cuentas (como mucho cada 10 min; [force] para ya).
     * Las listas .m3u no entran: no tienen servidor propio que se pueda reconocer en otro aparato.
     */
    suspend fun refresh(ctx: Context, accounts: List<Account>, force: Boolean = false) {
        mode = deadMode(ctx)
        withContext(Dispatchers.IO) { loadFile(ctx) }
        val now = System.currentTimeMillis()
        if (!force && now - lastRefresh < 10 * 60_000) return
        lastRefresh = now
        val srvs = accounts.filter { !M3uLists.isList(it) }.map(::srvOf).distinct().take(12)
        if (srvs.isEmpty()) return
        // La consulta va desde lo más viejo que falte de esos servidores
        val from = synchronized(book) { srvs.minOf { since[it] ?: 0L } }
        val res = withContext(Dispatchers.IO) {
            runCatching {
                val body = JSONObject().put("s", JSONArray(srvs)).put("since", from).toString()
                val req = okhttp3.Request.Builder().url("${CloudSync.SERVER}/v1/watch/get")
                    .post(body.toRequestBody("application/json".toMediaType())).build()
                com.jox3.iptvexo.NetClient.api().newCall(req).execute().use { r ->
                    if (!r.isSuccessful) null else JSONObject(r.body?.string().orEmpty())
                }
            }.getOrNull()
        } ?: return
        val srvNow = res.optLong("now", now)
        val r = res.optJSONObject("r") ?: return
        var changed = false
        synchronized(book) {
            for (srv in srvs) {
                val x = r.optJSONObject(srv) ?: continue
                val m = book.getOrPut(srv) { HashMap() }
                for (id in x.keys()) x.optJSONArray(id)?.let { a ->
                    // edad en segundos → hora de este aparato
                    m[id] = Entry(a.optInt(0), a.optInt(1), a.optInt(2), now - a.optLong(3) * 1000); changed = true
                }
                since[srv] = srvNow - 60_000
                // Lo de más de 2 días ya no sirve
                m.entries.removeAll { now - it.value.at > 2 * 24 * 3600_000L }
            }
        }
        if (changed) { withContext(Dispatchers.IO) { saveFile(ctx) }; version.intValue++ }
    }

    /** Cuántos canales tiene la libreta para esta cuenta (para mostrarlo en Ajustes). */
    fun summary(acc: Account): Triple<Int, Int, Int> {
        val m = synchronized(book) { book[srvOf(acc)]?.toMap() } ?: return Triple(0, 0, 0)
        var ok = 0; var slow = 0; var dead = 0
        m.keys.forEach { id -> when (entry(acc, id)?.st) { OK -> ok++; SLOW -> slow++; DEAD -> dead++ } }
        return Triple(ok, slow, dead)
    }
}
