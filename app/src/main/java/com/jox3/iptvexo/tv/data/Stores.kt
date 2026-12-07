package com.jox3.iptvexo.tv.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import org.json.JSONArray
import org.json.JSONObject

/** Cuentas guardadas y la cuenta activa. */
/** Servidores guardados en el equipo como máximo. */
private const val MAX_ACCOUNTS = 60

class AccountStore(context: Context) {
    private val app = context.applicationContext
    private val prefs: SharedPreferences = context.getSharedPreferences("tv_accounts", Context.MODE_PRIVATE)

    fun all(): List<Account> {
        val arr = JSONArray(prefs.getString("list", "[]"))
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            Account(o.optString("host"), o.optString("user"), o.optString("pass"))
        }
    }

    /** Servidores que ve el perfil en uso (los de otra persona no aparecen). */
    fun shown(): List<Account> = ServerAccess.visible(app, all(), Profiles.current)

    fun current(): Account? {
        val key = prefs.getString("current", null) ?: return null
        return all().firstOrNull { it.key == key }
    }

    /** Guarda la cuenta (la más reciente primero) y la marca como activa. */
    fun use(acc: Account) {
        if (all().none { it.key == acc.key }) Vault.markAdded(app, acc.key)   // la volvió a agregar a mano
        val list = listOf(acc) + all().filter { it.key != acc.key }
        val arr = JSONArray()
        list.take(MAX_ACCOUNTS).forEach { a -> arr.put(JSONObject().put("host", a.host).put("user", a.user).put("pass", a.pass)) }
        prefs.edit().putString("list", arr.toString()).putString("current", acc.key).apply()
    }

    /** Agrega cuentas sin cambiar la que está en uso (las repetidas se ignoran). Devuelve cuántas eran nuevas. */
    fun addAll(accs: List<Account>): Int {
        val current = all()
        val fresh = accs.filter { a -> current.none { it.key == a.key } }.distinctBy { it.key }
        if (fresh.isEmpty()) return 0
        val arr = JSONArray()
        (current + fresh).take(MAX_ACCOUNTS).forEach { a -> arr.put(JSONObject().put("host", a.host).put("user", a.user).put("pass", a.pass)) }
        prefs.edit().putString("list", arr.toString()).apply()
        return fresh.size
    }

    fun remove(acc: Account) {
        val arr = JSONArray()
        all().filter { it.key != acc.key }
            .forEach { a -> arr.put(JSONObject().put("host", a.host).put("user", a.user).put("pass", a.pass)) }
        val ed = prefs.edit().putString("list", arr.toString())
        if (prefs.getString("current", null) == acc.key) ed.remove("current")
        ed.apply()
    }

    /** Elimina la cuenta del equipo junto con sus favoritos, recientes e historial. */
    fun delete(acc: Account) {
        remove(acc)
        Vault.markRemoved(app, acc.key)   // que el respaldo con código JOX3 no la vuelva a traer
        M3uLists.delete(acc)              // si era una lista .m3u importada, se borra el archivo
        ServerHub.forget(acc)
        ProfileStore.wipeAccount(app, acc)
        ServerAccess.forget(app, acc.key)
        val lib = app.getSharedPreferences("tv_library", Context.MODE_PRIVATE)
        val ns = acc.key.hashCode().toString() + "."
        val ed = lib.edit()
        lib.all.keys.filter { it.startsWith(ns) }.forEach { ed.remove(it) }
        ed.apply()
        val sync = app.getSharedPreferences("tv_sync", Context.MODE_PRIVATE)
        val es = sync.edit()
        sync.all.keys.filter { it.startsWith(ns) }.forEach { es.remove(it) }
        es.apply()
    }

    fun logout() { prefs.edit().remove("current").apply() }
}

/**
 * Biblioteca local de la cuenta activa: favoritos, canales recientes y
 * "continuar viendo". Los cambios se reflejan al instante en la interfaz
 * (listas observables de Compose).
 */
class LibraryStore(context: Context, val accountKey: String, val profileId: String = Profiles.MAIN) {
    private val prefs = context.getSharedPreferences("tv_library", Context.MODE_PRIVATE)
    /** Archivo de posiciones de este perfil (lo usa también el reproductor). */
    val progressFile = ProfileStore.progressFile(accountKey, profileId)
    private val progress = context.getSharedPreferences(progressFile, Context.MODE_PRIVATE)
    private val ns = ProfileStore.libraryNs(accountKey, profileId)

    val favorites = mutableStateListOf<SavedItem>().apply { addAll(load("fav")) }
    val recentChannels = mutableStateListOf<SavedItem>().apply { addAll(load("recent")) }
    /** Sube cada vez que cambia el progreso: obliga a recalcular "continuar viendo". */
    val progressVersion = mutableStateOf(0)

    /**
     * Búsquedas recientes (como en TiviMate), la más nueva primero. Son de la PERSONA (perfil),
     * no del servidor: antes cada servidor tenía su propia lista y al cambiar de servidor
     * "desaparecían".
     */
    private val searchKey = "search.p." + profileId
    val searchHistory = mutableStateListOf<String>().apply {
        fun read(k: String) = try { JSONArray(prefs.getString(k, "[]")) } catch (e: Exception) { JSONArray() }
        val arr = read(searchKey)
        for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
        // Lo que había guardado por servidor se suma (una sola vez)
        val old = read("$ns.search")
        if (old.length() > 0) {
            for (i in 0 until old.length()) old.optString(i).takeIf { it.isNotBlank() && none { x -> x.equals(it, true) } }?.let { add(it) }
            while (size > 15) removeAt(size - 1)
            prefs.edit().remove("$ns.search").putString(searchKey, JSONArray(toList()).toString()).apply()
        }
    }

    fun addSearch(query: String) {
        val q = query.trim().replace(Regex("\\s+"), " ")
        if (q.length < 2) return
        val now = android.os.SystemClock.elapsedRealtime()
        fun recent(s: String) = now - (searchAddedAt[s.lowercase()] ?: Long.MIN_VALUE / 2) < 120_000
        // Mientras se escribe no se guardan los pedazos ("los" → "los simps" → "los simpson"):
        // solo se reemplazan los que se guardaron hace menos de 2 minutos. Una búsqueda vieja
        // que empieza igual ("caracol tv") no impide guardar la nueva ("caracol").
        if (searchHistory.any { it.length > q.length && it.startsWith(q, true) && recent(it) }) return
        searchHistory.removeAll { it.equals(q, true) || (q.startsWith(it, true) && recent(it)) }
        searchHistory.add(0, q)
        searchAddedAt[q.lowercase()] = now
        while (searchHistory.size > 15) searchHistory.removeAt(searchHistory.size - 1)
        saveSearches()
    }

    fun removeSearch(query: String) { searchHistory.remove(query); saveSearches() }
    fun clearSearches() { searchHistory.clear(); saveSearches() }
    private fun saveSearches() {
        prefs.edit().putString(searchKey, JSONArray(searchHistory.toList()).toString()).apply()
    }

    fun isFavorite(kind: String, id: String) = favorites.any { it.kind == kind && it.id == id }

    fun toggleFavorite(item: SavedItem): Boolean {
        val i = favorites.indexOfFirst { it.kind == item.kind && it.id == item.id }
        val added = i < 0
        val now = System.currentTimeMillis()
        if (added) favorites.add(0, item.copy(ts = now)) else favorites.removeAt(i)
        save("fav", favorites)
        markChange("fav", item.kind, item.id, if (added) toJson(item.copy(ts = now)) else null, now)
        return added
    }

    fun setFavorite(item: SavedItem, fav: Boolean) {
        if (isFavorite(item.kind, item.id) != fav) toggleFavorite(item)
    }

    fun addRecentChannel(item: SavedItem) {
        if (Adult.isAdult(accountKey, item)) return   // los de adultos no se recuerdan
        val now = System.currentTimeMillis()
        val it2 = item.copy(ts = now)
        recentChannels.removeAll { it.id == item.id }
        recentChannels.add(0, it2)
        while (recentChannels.size > 20) recentChannels.removeAt(recentChannels.size - 1)
        save("recent", recentChannels)
        markChange("recent", item.kind, item.id, toJson(it2), now)
    }

    /** Quita de "Canales recientes" los de adultos que ya estaban guardados. */
    fun purgeAdultRecents() {
        if (recentChannels.removeAll { Adult.isAdult(accountKey, it) }) save("recent", recentChannels)
    }

    /** Recuerda título e imagen de lo que se va a ver, para "continuar viendo". */
    fun rememberPlayback(item: SavedItem) {
        val meta = loadMeta()
        meta.put(item.id, toJson(item.copy(ts = System.currentTimeMillis())))
        // Conservar solo los 200 más recientes
        if (meta.length() > 200) {
            val oldest = meta.keys().asSequence().minByOrNull { meta.optJSONObject(it)?.optLong("ts") ?: 0L }
            if (oldest != null) meta.remove(oldest)
        }
        prefs.edit().putString("$ns.meta", meta.toString()).apply()
    }

    data class Resume(val item: SavedItem, val position: Long, val duration: Long) {
        val fraction get() = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
        val remainingMin get() = ((duration - position) / 60000).coerceAtLeast(1)
    }

    /** Películas y episodios empezados y no terminados, el más reciente primero. */
    fun continueWatching(): List<Resume> {
        val meta = loadMeta()
        return meta.keys().asSequence().mapNotNull { id ->
            val pos = progress.getLong("pos_$id", 0)
            val dur = progress.getLong("dur_$id", 0)
            if (pos <= 0 || dur <= 0 || pos.toFloat() / dur > 0.95f) return@mapNotNull null
            val o = meta.optJSONObject(id) ?: return@mapNotNull null
            Resume(fromJson(o), pos, dur)
        }.sortedByDescending { it.item.ts }.take(20).toList()
    }

    fun positionOf(id: String): Pair<Long, Long> =
        progress.getLong("pos_$id", 0) to progress.getLong("dur_$id", 0)

    fun refreshProgress() { progressVersion.value++; onLocalChange() }

    /** Lo pone CloudSync: avisa que hay algo nuevo para subir pronto. */
    @Volatile internal var onLocalChange: () -> Unit = {}

    fun clearProgress(id: String) {
        progress.edit().remove("pos_$id").remove("dur_$id").apply()
        refreshProgress()
    }

    // ── Organizar categorías (por perfil): ocultar, ordenar y renombrar ──
    class CatPrefs(val hidden: Set<String>, val order: List<String>, val names: Map<String, String>)

    /** Sube cuando cambia la organización: las pantallas vuelven a pedir las categorías. */
    val catVersion = androidx.compose.runtime.mutableIntStateOf(0)

    fun catPrefs(section: Section): CatPrefs = runCatching {
        val o = JSONObject(prefs.getString("$ns.cats.${section.name}", "{}") ?: "{}")
        val h = o.optJSONArray("hidden") ?: JSONArray()
        val ord = o.optJSONArray("order") ?: JSONArray()
        val nm = o.optJSONObject("names") ?: JSONObject()
        CatPrefs((0 until h.length()).map { h.optString(it) }.toSet(), (0 until ord.length()).map { ord.optString(it) },
            nm.keys().asSequence().associateWith { nm.optString(it) })
    }.getOrDefault(CatPrefs(emptySet(), emptyList(), emptyMap()))

    fun saveCatPrefs(section: Section, p: CatPrefs) {
        val o = JSONObject().put("hidden", JSONArray(p.hidden.toList())).put("order", JSONArray(p.order))
            .put("names", JSONObject().apply { p.names.forEach { (k, v) -> put(k, v) } })
        prefs.edit().putString("$ns.cats.${section.name}", o.toString()).apply()
        catVersion.intValue++
    }

    fun resetCatPrefs(section: Section) { prefs.edit().remove("$ns.cats.${section.name}").apply(); catVersion.intValue++ }

    // ── Ocultos (JOX3 En Vivo): categorías y canales que el perfil escondió ──
    // Clave "cat:<categoría>" o "ch:<categoría>|<canal>" (por nombre: sirve para todas las listas).
    // Se sincronizan como los favoritos. Orden y nombres propios quedan solo en el equipo.
    val hidden = androidx.compose.runtime.mutableStateMapOf<String, String>().apply {
        runCatching { val o = JSONObject(prefs.getString("$ns.hide", "{}") ?: "{}"); o.keys().forEach { put(it, o.optString(it)) } }
    }
    private fun saveHidden() { prefs.edit().putString("$ns.hide", JSONObject(hidden.toMap()).toString()).apply() }

    fun isHidden(key: String) = hidden.containsKey(key)

    fun hide(key: String, label: String) {
        hidden[key] = label; saveHidden()
        markChange("hide", "h", key, JSONObject().put("label", label), System.currentTimeMillis())
    }

    fun unhide(key: String) {
        if (hidden.remove(key) == null) return
        saveHidden()
        markChange("hide", "h", key, null, System.currentTimeMillis())
    }

    /** Orden y nombres propios de las categorías de En Vivo (clave → posición / nombre). */
    fun liveCatOrder(): List<String> = runCatching {
        val a = JSONArray(prefs.getString("$ns.lorder", "[]") ?: "[]"); (0 until a.length()).map { a.optString(it) }
    }.getOrDefault(emptyList())
    fun setLiveCatOrder(keys: List<String>) { prefs.edit().putString("$ns.lorder", JSONArray(keys).toString()).apply(); catVersion.intValue++ }
    fun liveCatNames(): Map<String, String> = runCatching {
        val o = JSONObject(prefs.getString("$ns.lnames", "{}") ?: "{}"); o.keys().asSequence().associateWith { o.optString(it) }
    }.getOrDefault(emptyMap())
    fun renameLiveCat(key: String, name: String?) {
        val m = liveCatNames().toMutableMap(); if (name.isNullOrBlank()) m.remove(key) else m[key] = name.trim()
        prefs.edit().putString("$ns.lnames", JSONObject(m.toMap()).toString()).apply(); catVersion.intValue++
    }

    // ── "Porque viste…" (última recomendación, para la fila del Inicio) ──
    val because = mutableStateOf(loadBecause())

    private fun loadBecause(): Pair<String, List<SavedItem>>? = runCatching {
        val o = JSONObject(prefs.getString("$ns.because", null) ?: return null)
        val arr = o.optJSONArray("items") ?: return null
        val items = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::fromJson) }
        if (items.isEmpty()) null else o.optString("title") to items
    }.getOrNull()

    fun setBecause(title: String, items: List<SavedItem>) {
        if (items.isEmpty()) return
        val arr = JSONArray(); items.forEach { arr.put(toJson(it)) }
        prefs.edit().putString("$ns.because", JSONObject().put("title", title).put("items", arr).toString()).apply()
        because.value = title to items
    }

    // ── Sincronización en la nube (ver CloudSync) ──
    // Los cambios que aún no llegan al servidor se guardan en "pendientes"; lo que llega del
    // servidor se aplica solo si es más nuevo que lo del equipo. Todo se llama en el hilo principal.
    private val sync = context.getSharedPreferences("tv_sync", Context.MODE_PRIVATE)

    private fun obj(key: String): JSONObject =
        try { JSONObject(sync.getString("$ns.$key", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }
    private fun putObj(key: String, o: JSONObject) { sync.edit().putString("$ns.$key", o.toString()).apply() }

    private fun markChange(list: String, kind: String, id: String, data: JSONObject?, ts: Long) {
        val p = obj("pending")
        p.put("$list|$kind:$id", JSONObject().put("list", list).put("item", "$kind:$id")
            .put("ts", ts).put("deleted", data == null).apply { if (data != null) put("data", data.toString()) })
        putObj("pending", p)
        onLocalChange()
    }

    internal var syncCursor: Long
        get() = sync.getLong("$ns.cursor", 0L)
        set(v) { sync.edit().putLong("$ns.cursor", v).apply() }
    internal val syncStarted: Boolean get() = sync.getBoolean("$ns.started", false)

    /** Primera vez: sube lo que el equipo ya tenía (después de haber bajado lo de la nube). */
    internal fun markInitialUpload() {
        val base = 1L
        favorites.forEach { markChange("fav", it.kind, it.id, toJson(it), it.ts.takeIf { t -> t > 0 } ?: base) }
        recentChannels.forEach { markChange("recent", it.kind, it.id, toJson(it), it.ts.takeIf { t -> t > 0 } ?: base) }
        hidden.forEach { (k, v) -> markChange("hide", "h", k, JSONObject().put("label", v), base) }
        val meta = loadMeta(); val sent = obj("sent")
        meta.keys().forEach { id ->
            val pos = progress.getLong("pos_$id", 0); val dur = progress.getLong("dur_$id", 0)
            if (pos <= 0 || dur <= 0 || sent.optLong(id, -1) == pos) return@forEach
            val o = meta.optJSONObject(id) ?: return@forEach
            markChange("resume", o.optString("kind"), id, JSONObject(o.toString()).put("pos", pos).put("dur", dur),
                o.optLong("ts").takeIf { it > 0 } ?: base)
            sent.put(id, pos)
        }
        putObj("sent", sent)
        sync.edit().putBoolean("$ns.started", true).apply()
    }

    /** Revisa las posiciones guardadas por el reproductor y marca las que cambiaron. */
    internal fun collectProgress() {
        val meta = loadMeta(); val sent = obj("sent"); val now = System.currentTimeMillis()
        var changed = false
        meta.keys().forEach { id ->
            val o = meta.optJSONObject(id) ?: return@forEach
            val pos = progress.getLong("pos_$id", 0); val dur = progress.getLong("dur_$id", 0)
            val last = sent.optLong(id, -1)
            if (pos > 0 && dur > 0) {
                if (last < 0 || kotlin.math.abs(pos - last) >= 5_000) {
                    markChange("resume", o.optString("kind"), id, JSONObject(o.toString()).put("pos", pos).put("dur", dur), now)
                    sent.put(id, pos); changed = true
                }
            } else if (last >= 0) {
                // Terminada o reiniciada: sale de "Seguir viendo" en todos los equipos
                markChange("resume", o.optString("kind"), id, null, now)
                sent.remove(id); changed = true
            }
        }
        if (changed) putObj("sent", sent)
    }

    internal fun pendingChanges(): List<JSONObject> {
        val p = obj("pending")
        return p.keys().asSequence().mapNotNull { p.optJSONObject(it) }.toList()
    }

    /** Quita de pendientes lo que ya se envió (si no volvió a cambiar mientras tanto). */
    internal fun clearSent(sentList: List<JSONObject>) {
        val p = obj("pending")
        sentList.forEach { c ->
            val k = c.optString("list") + "|" + c.optString("item")
            if (p.optJSONObject(k)?.optLong("ts") == c.optLong("ts")) p.remove(k)
        }
        putObj("pending", p)
    }

    /** Aplica lo que llegó de otros equipos. */
    internal fun applyRemote(items: List<JSONObject>) {
        if (items.isEmpty()) return
        val pending = obj("pending")
        val meta = loadMeta(); val sent = obj("sent")
        var fav = false; var rec = false; var res = false
        items.forEach { r ->
            val list = r.optString("list"); val key = r.optString("item"); val ts = r.optLong("ts")
            val mine = pending.optJSONObject("$list|$key")
            if (mine != null && mine.optLong("ts") >= ts) return@forEach   // lo del equipo es más nuevo
            val kind = key.substringBefore(':'); val id = key.substringAfter(':')
            val deleted = r.optBoolean("deleted")
            val data = if (deleted) null else runCatching { JSONObject(r.optString("data")) }.getOrNull()
            if (!deleted && data == null) return@forEach
            when (list) {
                "hide" -> {
                    if (deleted) { if (hidden.remove(id) != null) saveHidden() }
                    else { hidden[id] = data!!.optString("label"); saveHidden() }
                }
                "fav" -> {
                    val i = favorites.indexOfFirst { it.kind == kind && it.id == id }
                    if (deleted) { if (i >= 0) { favorites.removeAt(i); fav = true } }
                    else if (i < 0) { favorites.add(0, fromJson(data!!)); fav = true }
                }
                "recent" -> if (!deleted) {
                    val item = fromJson(data!!)
                    if (Adult.isAdult(accountKey, item)) return@forEach
                    val old = recentChannels.firstOrNull { it.id == id }
                    if (old == null || old.ts < item.ts) {
                        recentChannels.removeAll { it.id == id }; recentChannels.add(item); rec = true
                    }
                }
                "resume" -> {
                    val localTs = meta.optJSONObject(id)?.optLong("ts") ?: 0L
                    if (deleted) {
                        if (progress.contains("pos_$id")) {
                            progress.edit().remove("pos_$id").remove("dur_$id").apply(); res = true
                        }
                        sent.remove(id)
                    } else if (ts >= localTs || progress.getLong("pos_$id", 0) <= 0) {
                        val pos = data!!.optLong("pos"); val dur = data.optLong("dur")
                        if (pos > 0 && dur > 0) {
                            data.remove("pos"); data.remove("dur"); data.put("ts", ts)
                            meta.put(id, data)
                            progress.edit().putLong("pos_$id", pos).putLong("dur_$id", dur).apply()
                            sent.put(id, pos); res = true
                        }
                    }
                }
            }
        }
        if (fav) save("fav", favorites)
        if (rec) {
            val sorted = recentChannels.sortedByDescending { it.ts }.take(20)
            recentChannels.clear(); recentChannels.addAll(sorted)
            save("recent", recentChannels)
        }
        if (res) {
            prefs.edit().putString("$ns.meta", meta.toString()).apply()
            progressVersion.value++
        }
        putObj("sent", sent)
    }

    // ── Persistencia ──
    private fun loadMeta(): JSONObject = try {
        JSONObject(prefs.getString("$ns.meta", "{}") ?: "{}")
    } catch (e: Exception) { JSONObject() }

    private fun load(name: String): List<SavedItem> = try {
        val arr = JSONArray(prefs.getString("$ns.$name", "[]"))
        (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::fromJson) }
    } catch (e: Exception) { emptyList() }

    private fun save(name: String, list: List<SavedItem>) {
        val arr = JSONArray()
        list.forEach { arr.put(toJson(it)) }
        prefs.edit().putString("$ns.$name", arr.toString()).apply()
    }

    private fun toJson(i: SavedItem) = JSONObject()
        .put("kind", i.kind).put("id", i.id).put("name", i.name).put("image", i.image)
        .put("ext", i.ext).put("seriesId", i.seriesId).put("categoryId", i.categoryId).put("ts", i.ts)

    private fun fromJson(o: JSONObject) = SavedItem(
        kind = o.optString("kind"), id = o.optString("id"),
        name = o.optString("name").let { n -> if (o.optString("kind") == "live") Names.channel(n) else Names.clean(n, titles = true) },
        image = o.optString("image"), ext = o.optString("ext"), seriesId = o.optString("seriesId"),
        categoryId = o.optString("categoryId"), ts = o.optLong("ts"),
    )
}

/** Cuándo se guardó cada búsqueda en esta sesión (para no guardar los pedazos al escribir). */
private val searchAddedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
