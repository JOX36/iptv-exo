package com.jox3.iptvexo.watch

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.jox3.iptvexo.tv.data.Account
import com.jox3.iptvexo.tv.data.AccountStore
import com.jox3.iptvexo.tv.data.Category
import com.jox3.iptvexo.tv.data.Channel
import com.jox3.iptvexo.tv.data.CloudSync
import com.jox3.iptvexo.tv.data.M3uLists
import com.jox3.iptvexo.tv.data.Section
import com.jox3.iptvexo.tv.data.Vault
import com.jox3.iptvexo.tv.data.WatchBook
import com.jox3.iptvexo.tv.data.XtreamApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * El corazón del vigilante. Cada lista va por su lado (una prueba a la vez por lista, para no
 * gastar más de una conexión); varias listas se prueban al mismo tiempo (máx. 8 pruebas).
 *  - Elige el canal más "atrasado" según el ritmo de su categoría (🔥 20 min · 🔄 4 h · 🌙 1 día).
 *  - Si alguien de la familia está usando todas las conexiones de esa lista, la pausa.
 *  - Si muchos canales seguidos salen caídos, revisa si la que falló es la CUENTA (vencida, sin
 *    internet): en ese caso no sube nada, para no marcar caídos canales que sí funcionan.
 *  - Sube a la libreta solo lo que cambió (o lo que ya va a vencer), en paquetes cada 2 min.
 */
object WatchEngine {
    /** Lo que se ve de cada lista en la pantalla del vigilante. */
    class ListState(val acc: Account) {
        var status by mutableStateOf("Esperando…")
        var probing by mutableStateOf("")
        var ok by mutableIntStateOf(0)
        var slow by mutableIntStateOf(0)
        var dead by mutableIntStateOf(0)
        var selected by mutableIntStateOf(0)
        var paused by mutableStateOf(false)
        @Volatile var cats: List<Category> = emptyList()
        @Volatile var chans: List<Channel> = emptyList()
        @Volatile var loadedAt = 0L
    }

    /** Resultado guardado de un canal: [up] = lo último que se subió a la libreta. */
    private class Mark(var st: Int, var ms: Int, var kb: Int, var at: Long, var upSt: Int = -1, var upAt: Long = 0)

    var running by mutableStateOf(false); private set
    val lists = mutableStateMapOf<String, ListState>()
    var checkedToday by mutableIntStateOf(0); private set
    var lastUpload by mutableLongStateOf(0L); private set
    var lastNote by mutableStateOf("")

    private val marks = HashMap<String, HashMap<String, Mark>>()   // cuenta → id → resultado
    private val queue = LinkedHashMap<String, JSONObject>()         // "srv|id" → para subir
    private val parallel = Semaphore(8)
    private var day = ""

    // ── Guardado local ──

    private fun dir(ctx: Context) = File(ctx.applicationContext.filesDir, "watch").apply { mkdirs() }
    private fun fileOf(ctx: Context, acc: Account) = File(dir(ctx), Integer.toHexString(acc.key.hashCode()) + ".json")

    private fun load(ctx: Context, acc: Account): HashMap<String, Mark> = synchronized(marks) {
        marks.getOrPut(acc.key) {
            val m = HashMap<String, Mark>()
            runCatching {
                val o = JSONObject(fileOf(ctx, acc).readText())
                for (id in o.keys()) o.optJSONArray(id)?.let { a ->
                    m[id] = Mark(a.optInt(0), a.optInt(1), a.optInt(2), a.optLong(3), a.optInt(4, -1), a.optLong(5))
                }
            }
            m
        }
    }

    private fun save(ctx: Context, acc: Account) {
        val m = synchronized(marks) { marks[acc.key]?.toMap() } ?: return
        runCatching {
            val o = JSONObject()
            m.forEach { (id, k) -> o.put(id, JSONArray().put(k.st).put(k.ms).put(k.kb).put(k.at).put(k.upSt).put(k.upAt)) }
            fileOf(ctx, acc).writeText(o.toString())
        }
    }

    /** Cómo va una lista (solo las categorías marcadas). */
    private fun recount(ctx: Context, s: ListState) {
        val r = WatchConfig.rhythms(ctx, s.acc)
        val ids = s.chans.filter { (r[it.categoryId] ?: 0) != WatchConfig.OFF }.map { it.id }
        val m = load(ctx, s.acc)
        var ok = 0; var slow = 0; var dead = 0
        synchronized(marks) { ids.forEach { id -> when (m[id]?.st) { WatchBook.OK -> ok++; WatchBook.SLOW -> slow++; WatchBook.DEAD -> dead++ } } }
        s.ok = ok; s.slow = slow; s.dead = dead; s.selected = ids.size
    }

    fun recountAll(ctx: Context) = lists.values.forEach { recount(ctx, it) }

    /** Las listas que revisa: las de tu código JOX3 (sin las .m3u, que no tienen servidor reconocible). */
    fun accounts(ctx: Context): List<Account> = AccountStore(ctx).all().filter { !M3uLists.isList(it) }

    /** Categorías y canales de una lista (para la pantalla "Qué revisar"). */
    suspend fun catalog(ctx: Context, acc: Account, force: Boolean = false): ListState {
        val s = lists.getOrPut(acc.key) { ListState(acc) }
        if (!force && s.chans.isNotEmpty() && System.currentTimeMillis() - s.loadedAt < 6 * 3600_000L) return s
        val api = XtreamApi(acc)
        val cats = api.categories(Section.LIVE)
        val chans = api.channels()
        s.cats = cats; s.chans = chans; s.loadedAt = System.currentTimeMillis()
        WatchConfig.sync(ctx, acc, cats)
        recount(ctx, s)
        return s
    }

    // ── Trabajo ──

    /** Corre mientras el servicio esté prendido. */
    suspend fun run(ctx: Context) = coroutineScope {
        running = true
        val workers = HashMap<String, Job>()
        try {
            launch { uploader(ctx) }
            launch { vaultLoop(ctx) }
            while (isActive) {
                val accs = accounts(ctx)
                accs.forEach { a ->
                    lists.getOrPut(a.key) { ListState(a) }
                    if (workers[a.key]?.isActive != true) workers[a.key] = launch { worker(ctx, a) }
                }
                // Listas que ya no están
                (workers.keys - accs.map { it.key }.toSet()).forEach { k -> workers.remove(k)?.cancel(); lists.remove(k) }
                delay(60_000)
            }
        } finally {
            running = false
            lists.values.forEach { it.probing = ""; it.status = "Detenido" }
        }
    }

    /** Con el código JOX3: trae listas nuevas cada 6 h (si agregas una en la app, llega sola). */
    private suspend fun vaultLoop(ctx: Context) {
        while (true) {
            WatchConfig.code(ctx)?.let { code ->
                runCatching { Vault.fetch(code) }.getOrNull()?.let { c ->
                    val n = AccountStore(ctx).addAll(c.servers.filter { !M3uLists.isList(it) })
                    if (n > 0) lastNote = "Llegaron $n listas nuevas de tu código"
                }
            }
            delay(6 * 3600_000L)
        }
    }

    private suspend fun worker(ctx: Context, acc: Account) {
        val s = lists.getOrPut(acc.key) { ListState(acc) }
        val m = load(ctx, acc)
        val api = XtreamApi(acc)
        val srv = WatchBook.srvOf(acc)
        var consAt = 0L
        val suspects = ArrayList<Pair<String, Prober.Result>>()   // caídos seguidos aún sin subir
        var sinceSave = 0
        while (true) {
            try {
                // Canales de la lista (cada 6 h)
                if (s.chans.isEmpty() || System.currentTimeMillis() - s.loadedAt > 6 * 3600_000L) {
                    s.status = "Cargando la lista…"
                    runCatching { catalog(ctx, acc, force = true) }.onFailure {
                        s.status = "La lista no responde · se reintenta en 10 min"; delay(10 * 60_000L)
                    }
                    if (s.chans.isEmpty()) continue
                }
                val r = WatchConfig.rhythms(ctx, acc)
                val now = System.currentTimeMillis()
                // El más atrasado: los nunca probados primero (🔥 antes que 🔄 y 🌙)
                var best: Channel? = null; var bestScore = Long.MIN_VALUE
                for (c in s.chans) {
                    val rh = r[c.categoryId] ?: WatchConfig.OFF
                    if (rh == WatchConfig.OFF) continue
                    val mk = synchronized(marks) { m[c.id] }
                    val score = if (mk == null) Long.MAX_VALUE / 4 - rh * 1_000_000_000L
                        else now - mk.at - WatchConfig.interval(rh)
                    if (score > bestScore) { bestScore = score; best = c }
                }
                val ch = best
                if (ch == null) { s.status = "No hay categorías marcadas"; s.probing = ""; delay(30_000); continue }
                if (bestScore < 0) { s.status = "Al día ✓"; s.probing = ""; delay(minOf(60_000L, -bestScore)); continue }
                // ¿La familia está usando todas las conexiones de esta lista?
                if (now - consAt > 2 * 60_000L) {
                    consAt = now
                    val info = runCatching { api.serverInfo() }.getOrNull()
                    val active = info?.activeCons?.toIntOrNull() ?: 0
                    val max = info?.maxCons?.toIntOrNull() ?: 0
                    s.paused = max > 0 && active >= max
                    if (s.paused) { s.status = "En pausa: alguien está viendo ($active/$max conexiones)"; s.probing = ""; delay(2 * 60_000L); consAt = 0; continue }
                }
                s.probing = ch.name
                s.status = "Probando"
                val res = parallel.withPermit { Prober.probe(api.liveUrl(ch.id)) }
                val t = System.currentTimeMillis()
                countDay()
                if (res.st == WatchBook.DEAD) {
                    suspects += ch.id to res
                    if (suspects.size >= 8) {
                        // ¿Se cayeron 8 seguidos o falló la cuenta?
                        val alive = runCatching { api.serverInfo() }.isSuccess
                        if (!alive) {
                            suspects.clear()
                            s.status = "La cuenta no responde (¿vencida o sin internet?) · no se marca nada · 10 min"
                            s.probing = ""; delay(10 * 60_000L); continue
                        }
                        suspects.forEach { (id, x) -> record(m, srv, id, x, t) }
                        suspects.clear()
                    }
                } else {
                    // Funcionó uno: la cuenta está bien, los caídos de antes sí eran caídos
                    suspects.forEach { (id, x) -> record(m, srv, id, x, t) }
                    suspects.clear()
                    record(m, srv, ch.id, res, t)
                }
                // Los caídos aún sin confirmar igual cuentan como revisados (para no repetirlos ya)
                if (res.st == WatchBook.DEAD) synchronized(marks) {
                    val k = m[ch.id]
                    if (k == null) m[ch.id] = Mark(WatchBook.DEAD, 0, 0, t) else k.at = t
                }
                recount(ctx, s)
                if (++sinceSave >= 20) { sinceSave = 0; save(ctx, acc) }
                delay(800)   // respiro entre pruebas (que la conexión se libere en el servidor)
            } catch (e: CancellationException) {
                save(ctx, acc); throw e
            } catch (e: Exception) {
                s.status = "Error: ${e.message ?: e.javaClass.simpleName}"; delay(30_000)
            }
        }
    }

    private fun countDay() {
        val d = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date())
        if (d != day) { day = d; checkedToday = 0 }
        checkedToday++
    }

    /** Guarda el resultado y lo pone en la cola si cambió o ya va a vencer en la libreta. */
    private fun record(m: HashMap<String, Mark>, srv: String, id: String, r: Prober.Result, t: Long) {
        if (!Regex("[A-Za-z0-9_.-]{1,40}").matches(id)) return
        synchronized(marks) {
            val k = m.getOrPut(id) { Mark(r.st, r.ms, r.kb, t) }
            k.st = r.st; k.ms = r.ms; k.kb = r.kb; k.at = t
            val stale = t - k.upAt > when (r.st) { WatchBook.DEAD -> 3; WatchBook.SLOW -> 5; else -> 8 } * 3600_000L
            if (k.upSt != r.st || stale) synchronized(queue) {
                queue["$srv|$id"] = JSONObject().put("s", srv).put("id", id).put("st", r.st).put("ms", r.ms).put("kb", r.kb).put("t", t)
                k.upSt = r.st; k.upAt = t
            }
        }
    }

    /** Sube la cola cada 2 minutos (paquetes de 300). */
    private suspend fun uploader(ctx: Context) {
        while (true) {
            delay(2 * 60_000L)
            flush()
            lists.values.forEach { save(ctx, it.acc) }
        }
    }

    suspend fun flush() {
        while (true) {
            val batch = synchronized(queue) { queue.entries.take(300).map { it.key to it.value } }
            if (batch.isEmpty()) return
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val body = JSONObject().put("items", JSONArray(batch.map { it.second })).toString()
                    val req = okhttp3.Request.Builder().url("${CloudSync.SERVER}/v1/watch")
                        .post(body.toRequestBody("application/json".toMediaType())).build()
                    com.jox3.iptvexo.NetClient.api().newCall(req).execute().use { it.isSuccessful }
                }.getOrDefault(false)
            }
            if (!ok) return   // se reintenta en la próxima vuelta
            synchronized(queue) { batch.forEach { queue.remove(it.first) } }
            lastUpload = System.currentTimeMillis()
        }
    }

    /** Totales de todas las listas (para la notificación). */
    fun totals(): Triple<Int, Int, Int> =
        Triple(lists.values.sumOf { it.ok }, lists.values.sumOf { it.slow }, lists.values.sumOf { it.dead })
}
