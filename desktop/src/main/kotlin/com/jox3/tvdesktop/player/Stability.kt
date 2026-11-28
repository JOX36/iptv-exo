package com.jox3.tvdesktop.player

import androidx.compose.runtime.mutableIntStateOf
import com.jox3.tvdesktop.core.JsonPrefs
import com.jox3.tvdesktop.data.Account
import com.jox3.tvdesktop.data.CloudSync
import com.jox3.tvdesktop.data.ServerHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import javax.swing.SwingUtilities

/**
 * Puntaje de estabilidad de cada señal en vivo (servidor + canal), de 0 a 100. Igual que Android:
 * se arma con lo que pasa al verla (si arranca, cuánto tarda, si se pega o se cae) y se comparte
 * con todos los equipos (solo la huella del servidor y el número del canal, nunca usuario ni clave).
 * Con eso se elige la "Mejor opción" del buscador y el orden del respaldo automático.
 */
object Stability {
    private const val MAX_ENTRIES = 600
    private val prefs = JsonPrefs("estabilidad.json")

    data class Stats(val starts: Int, val ok: Int, val stalls: Int, val fails: Int, val msTotal: Long, val ts: Long)

    private fun key(acc: Account, id: String) = "s" + acc.key.hashCode() + "_" + id

    private fun read(acc: Account, id: String): Stats? {
        val p = prefs.string(key(acc, id))?.split(',') ?: return null
        if (p.size < 6) return null
        return runCatching { Stats(p[0].toInt(), p[1].toInt(), p[2].toInt(), p[3].toInt(), p[4].toLong(), p[5].toLong()) }.getOrNull()
    }

    private fun write(acc: Account, id: String, s: Stats) {
        val keys = prefs.keys()
        if (keys.size > MAX_ENTRIES) {
            prefs.removeAll(keys.sortedBy { prefs.string(it)?.substringAfterLast(',')?.toLongOrNull() ?: 0L }.take(keys.size - MAX_ENTRIES + 50))
        }
        // Lo reciente pesa más: los contadores se reducen a la mitad al pasar de 40 arranques
        val t = if (s.starts > 40) Stats(s.starts / 2, s.ok / 2, s.stalls / 2, s.fails / 2, s.msTotal / 2, s.ts) else s
        prefs.put(key(acc, id), "${t.starts},${t.ok},${t.stalls},${t.fails},${t.msTotal},${t.ts}")
    }

    @Synchronized
    private fun update(acc: Account, id: String, f: (Stats) -> Stats) {
        val s = read(acc, id) ?: Stats(0, 0, 0, 0, 0, 0)
        val n = f(s).copy(ts = System.currentTimeMillis())
        write(acc, id, n)
        share(acc, id, Stats(n.starts - s.starts, n.ok - s.ok, n.stalls - s.stalls, n.fails - s.fails, n.msTotal - s.msTotal, 0))
    }

    // ── Compartido entre todos los equipos (/v1/stab, igual que Android) ──

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pending = HashMap<String, Stats>()
    private val global = HashMap<String, Pair<Long, Stats?>>()
    @Volatile private var flushing = false
    /** Sube cuando llegan puntajes de otros equipos (la "Mejor opción" se vuelve a calcular). */
    val version = mutableIntStateOf(0)

    private fun srvOf(acc: Account) = Skips.srvKey(acc.host)

    private fun share(acc: Account, id: String, d: Stats) {
        if (!Regex("[A-Za-z0-9_.-]{1,40}").matches(id)) return
        val k = srvOf(acc) + "|" + id
        synchronized(pending) {
            val p = pending[k] ?: Stats(0, 0, 0, 0, 0, 0)
            pending[k] = Stats(p.starts + d.starts, p.ok + d.ok, p.stalls + d.stalls, p.fails + d.fails, p.msTotal + d.msTotal, 0)
        }
        if (flushing) return
        flushing = true
        scope.launch {
            delay(90_000)   // varias mediciones en un solo envío
            val batch = synchronized(pending) { HashMap(pending).also { pending.clear() } }
            flushing = false
            if (batch.isEmpty()) return@launch
            runCatching {
                val items = JSONArray()
                batch.forEach { (k, s) ->
                    items.put(JSONObject().put("s", k.substringBefore('|')).put("id", k.substringAfter('|'))
                        .put("st", s.starts).put("ok", s.ok).put("f", s.fails).put("sl", s.stalls).put("ms", s.msTotal))
                }
                val req = Request.Builder().url("${CloudSync.SERVER}/v1/stab")
                    .post(JSONObject().put("items", items).toString().toRequestBody("application/json".toMediaType())).build()
                CloudSync.http.newCall(req).execute().close()
            }
        }
    }

    /** Trae lo que midieron los demás para estas señales (las no consultadas en 30 min). */
    suspend fun prefetch(signals: List<Pair<Account, String>>) {
        val now = System.currentTimeMillis()
        val want = signals.map { (a, id) -> srvOf(a) to id }.distinct().filter { (s, id) ->
            synchronized(global) { global["$s|$id"] }?.let { now - it.first > 30 * 60_000 } ?: true
        }.take(300)
        if (want.isEmpty()) return
        val res = withContext(Dispatchers.IO) {
            runCatching {
                val q = JSONArray()
                want.groupBy({ it.first }, { it.second }).forEach { (s, ids) -> q.put(JSONObject().put("s", s).put("ids", JSONArray(ids))) }
                val req = Request.Builder().url("${CloudSync.SERVER}/v1/stab/get")
                    .post(JSONObject().put("q", q).toString().toRequestBody("application/json".toMediaType())).build()
                CloudSync.http.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) null else JSONObject(r.body?.string().orEmpty()).optJSONObject("r")
                }
            }.getOrNull()
        } ?: return
        synchronized(global) {
            want.forEach { (s, id) ->
                val k = "$s|$id"
                val a = res.optJSONArray(k)
                global[k] = now to a?.let { Stats(it.optInt(0), it.optInt(1), it.optInt(3), it.optInt(2), it.optLong(4), 0) }
            }
        }
        SwingUtilities.invokeLater { version.intValue++ }
    }

    /** Lo de los demás, con tope de 20 arranques para que no tape lo medido aquí. */
    private fun others(acc: Account, id: String): Stats? {
        val g = synchronized(global) { global[srvOf(acc) + "|" + id] }?.second ?: return null
        if (g.starts <= 0) return null
        val f = minOf(1.0, 20.0 / g.starts)
        return Stats((g.starts * f).toInt(), (g.ok * f).toInt(), (g.stalls * f).toInt(), (g.fails * f).toInt(), (g.msTotal * f).toLong(), 0)
    }

    /** Arrancó y tardó [ms]. */
    fun started(acc: Account, id: String, ms: Long) =
        update(acc, id) { it.copy(starts = it.starts + 1, ok = it.ok + 1, msTotal = it.msTotal + ms.coerceIn(0, 30_000)) }

    /** No arrancó o se cayó (y hubo que cambiar de señal). */
    fun failed(acc: Account, id: String) = update(acc, id) { it.copy(starts = it.starts + 1, fails = it.fails + 1) }

    /** Se pegó (volvió a cargar) mientras se veía. */
    fun stalled(acc: Account, id: String) = update(acc, id) { it.copy(stalls = it.stalls + 1) }

    /** Puntaje 0–100 (mismas reglas que Android). */
    fun score(acc: Account, id: String, name: String): Int = scoreOf(read(acc, id), others(acc, id), ServerHub.tagOf(name), ServerHub.status[acc.key])

    internal fun scoreOf(mine: Stats?, g: Stats?, tag: String, st: ServerHub.Status?): Int {
        val s = if (g == null) mine else (mine ?: Stats(0, 0, 0, 0, 0, 0)).let {
            Stats(it.starts + g.starts, it.ok + g.ok, it.stalls + g.stalls, it.fails + g.fails, it.msTotal + g.msTotal, it.ts)
        }
        var base = 60.0
        if (s != null && s.starts > 0) {
            val success = (s.ok + 1.0) / (s.starts + 2.0)
            val stallRate = s.stalls.toDouble() / maxOf(s.ok, 1)
            val avgSec = s.msTotal / 1000.0 / maxOf(s.ok, 1)
            val measured = 100 * success - minOf(stallRate, 3.0) * 12 - minOf(avgSec, 8.0) * 2.5
            val w = s.starts / (s.starts + 3.0)
            base = w * measured + (1 - w) * 60
        }
        base += when {
            tag.startsWith("FHD") -> 6.0
            tag.startsWith("HD") -> 4.0
            tag.startsWith("4K") -> 1.0
            tag.startsWith("SD") -> -4.0
            else -> 0.0
        }
        base += when {
            st == null -> 0.0
            !st.ok -> -40.0
            st.level >= 1 -> -6.0
            else -> 4.0
        }
        // Tiempo de respuesta: desempata cuando aún no hay mediciones (394 ms gana a 800 ms)
        if (st != null && st.ok) base -= minOf(st.pingMs / 150.0, 8.0) * (if (s == null || s.starts == 0) 1.0 else 0.4)
        return base.toInt().coerceIn(0, 100)
    }

    /** Las señales del MISMO canal que [copies], de la más estable a la menos. */
    fun ranked(copies: List<ServerHub.Copy>, current: Account?): List<ServerHub.Copy> {
        val live = copies.filter { it.kind == "live" }
        val ref = live.firstOrNull { it.account.key == current?.key } ?: live.firstOrNull() ?: return emptyList()
        val id = Failover.identity(ref.name)
        return live.filter { Failover.identity(it.name) == id }
            .sortedWith(compareByDescending<ServerHub.Copy> { score(it.account, it.id, it.name) }
                .thenByDescending { if (it.account.key == current?.key) 1 else 0 })
    }

    /** La copia más estable de un canal (para "Mejor opción"). */
    fun best(copies: List<ServerHub.Copy>, current: Account?): ServerHub.Copy? = ranked(copies, current).firstOrNull()
}
