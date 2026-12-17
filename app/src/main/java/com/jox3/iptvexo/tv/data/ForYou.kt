package com.jox3.iptvexo.tv.data

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * ✨ Para ti: películas y series que la IA (Gemini, en el servidor de JOX3) le recomienda a
 * cada perfil según lo que ha visto y guardado, elegidas entre lo nuevo de su servidor.
 *
 * - Solo con algo de historial (al menos 2 títulos vistos o en favoritos).
 * - Se pide como mucho cada 12 horas por perfil y servidor; lo último queda guardado en el
 *   equipo para mostrarlo apenas se abre el Inicio.
 * - Perfil infantil: solo contenido para niños.
 */
object ForYou {
    class Pick(val item: SavedItem, val why: String)

    /** Lo que se muestra en el Inicio (del perfil y servidor actuales). */
    val picks = mutableStateOf<List<Pick>>(emptyList())
    @Volatile private var shownFor = ""
    @Volatile private var running = false
    private const val PREFS = "para_ti"
    private const val TTL = 12 * 3600_000L

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    suspend fun load(ctx: Context, repo: TvRepo) {
        if (!com.jox3.iptvexo.AppMode.allows(Section.VOD) && !com.jox3.iptvexo.AppMode.allows(Section.SERIES)) return
        val lib = repo.library
        val key = lib.accountKey + "|" + lib.profileId
        // 1) Lo guardado en el equipo: se muestra de una
        val saved = withContext(Dispatchers.IO) { runCatching { prefs(ctx).getString(key, null)?.let { JSONObject(it) } }.getOrNull() }
        if (shownFor != key) { picks.value = saved?.let { decode(it.optJSONArray("p")) }.orEmpty(); shownFor = key }
        if (saved != null && System.currentTimeMillis() - saved.optLong("ts") < TTL) return
        if (running) return
        running = true
        try { ask(ctx, repo, key) } finally { running = false }
    }

    private suspend fun ask(ctx: Context, repo: TvRepo, key: String) {
        val lib = repo.library
        // 2) Gustos: lo que está viendo, lo que terminó y sus favoritos (películas y series)
        val seen = (lib.continueWatching().map { it.item.name.substringBefore(" · ") } +
            listOfNotNull(lib.because.value?.first) +
            lib.favorites.filter { it.kind == "movie" || it.kind == "series" }.map { it.name })
            .map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { TvRepo.normalize(it) }.take(30)
        if (seen.size < 2) return
        val seenKeys = seen.map { TvRepo.normalize(it) }.toSet()
        // 3) Candidatos: lo más nuevo del servidor (sin lo que ya vio)
        val idx = repo.peekIndex() ?: runCatching { repo.searchIndex() }.getOrNull() ?: return
        // Categorías: perfil infantil → solo las de niños; nunca las de adultos
        val cats = runCatching { repo.categories(Section.VOD) }.getOrDefault(emptyList()) +
            runCatching { repo.categories(Section.SERIES) }.getOrDefault(emptyList())
        val kids = Kids.on()
        val okCats = cats.filter { c -> if (kids) Kids.allowed(c) else !(Adult.isAdultName(c.raw) || Adult.isAdultName(c.name)) }
            .map { it.id }.toSet()
        val cands = withContext(Dispatchers.Default) {
            val m = idx.movies.sortedByDescending { it.added }.asSequence()
                .filter { TvRepo.normalize(it.name) !in seenKeys }.distinctBy { TvRepo.normalize(it.name) }.take(260)
                .map { SavedItem("movie", it.id, it.name, it.poster, it.ext, categoryId = it.categoryId) }.toList()
            val s = idx.series.sortedByDescending { it.updated }.asSequence()
                .filter { TvRepo.normalize(it.name) !in seenKeys }.distinctBy { TvRepo.normalize(it.name) }.take(160)
                .map { SavedItem("series", it.id, it.name, it.poster, categoryId = it.categoryId) }.toList()
            (m + s).filter { it.categoryId in okCats }
        }
        if (cands.size < 8) return
        val lines = cands.map { (if (it.kind == "series") "Serie: " else "Película: ") + it.name.take(90) }
        val body = JSONObject()
            .put("k", (key + "|" + seen.joinToString("|") + "|" + cands.size).hashCode().toUInt().toString(36) + "-" + key.hashCode().toUInt().toString(36))
            .put("taste", seen.joinToString(", ").take(600))
            .put("kids", kids)
            .put("items", JSONArray(lines))
        val res = withContext(Dispatchers.IO) {
            runCatching {
                val req = okhttp3.Request.Builder().url("${CloudSync.SERVER}/v1/ai/foryou")
                    .post(body.toString().toRequestBody("application/json".toMediaType())).build()
                com.jox3.iptvexo.NetClient.api().newCall(req).execute().use { r ->
                    if (!r.isSuccessful) null else JSONObject(r.body?.string().orEmpty()).optJSONArray("picks")
                }
            }.getOrNull()
        } ?: return
        val out = ArrayList<Pick>()
        for (i in 0 until res.length()) {
            val o = res.optJSONObject(i) ?: continue
            val c = cands.getOrNull(o.optInt("i", -1)) ?: continue
            if (out.none { it.item.id == c.id && it.item.kind == c.kind }) out += Pick(c, o.optString("why").take(90))
        }
        if (out.isEmpty()) return
        picks.value = out
        shownFor = key
        val arr = JSONArray()
        out.forEach { p ->
            arr.put(JSONObject().put("k", p.item.kind).put("id", p.item.id).put("n", p.item.name).put("img", p.item.image)
                .put("ext", p.item.ext).put("cat", p.item.categoryId).put("why", p.why))
        }
        withContext(Dispatchers.IO) {
            prefs(ctx).edit().putString(key, JSONObject().put("ts", System.currentTimeMillis()).put("p", arr).toString()).apply()
        }
    }

    private fun decode(a: JSONArray?): List<Pick> {
        if (a == null) return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            Pick(SavedItem(o.optString("k"), o.optString("id"), o.optString("n"), o.optString("img"), o.optString("ext"),
                categoryId = o.optString("cat")), o.optString("why"))
        }
    }
}
