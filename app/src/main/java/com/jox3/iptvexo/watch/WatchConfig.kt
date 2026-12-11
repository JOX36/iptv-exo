package com.jox3.iptvexo.watch

import android.content.Context
import com.jox3.iptvexo.tv.data.Account
import com.jox3.iptvexo.tv.data.Category
import org.json.JSONArray
import org.json.JSONObject

/**
 * Qué revisa el vigilante: por cada lista, las categorías marcadas y su ritmo.
 *  0 = no se revisa · 1 = 🔥 seguido (cada 20 min) · 2 = 🔄 normal (cada 4 h) · 3 = 🌙 de vez en cuando (1 vez al día)
 */
object WatchConfig {
    const val OFF = 0
    const val HOT = 1
    const val NORMAL = 2
    const val LOW = 3

    fun interval(r: Int): Long = when (r) {
        HOT -> 20 * 60_000L
        NORMAL -> 4 * 3600_000L
        else -> 24 * 3600_000L
    }

    fun label(r: Int) = when (r) { HOT -> "🔥 Seguido"; NORMAL -> "🔄 Normal"; LOW -> "🌙 1 vez al día"; else -> "—" }

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("jox3_watch_cfg", Context.MODE_PRIVATE)
    private fun k(acc: Account) = Integer.toHexString(acc.key.hashCode())

    // ── Encendido y código ──
    fun enabled(ctx: Context) = prefs(ctx).getBoolean("on", false)
    fun setEnabled(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("on", on).apply()
    fun code(ctx: Context): String? = prefs(ctx).getString("code", null)
    fun setCode(ctx: Context, code: String) = prefs(ctx).edit().putString("code", code).apply()

    /** Categorías de deportes (y Colombia): las que se marcan solas la primera vez. */
    private val suggest = Regex("(?i)deport|sport|futbol|fútbol|soccer|liga|win|espn|dsports|directv|fox|tnt|bein|dazn|colombia")

    /** Ritmo de cada categoría de esta lista (id → ritmo). */
    fun rhythms(ctx: Context, acc: Account): Map<String, Int> {
        val o = runCatching { JSONObject(prefs(ctx).getString("cats." + k(acc), "{}")!!) }.getOrDefault(JSONObject())
        return o.keys().asSequence().associateWith { o.optInt(it) }
    }

    fun setRhythm(ctx: Context, acc: Account, catId: String, r: Int) = setRhythms(ctx, acc, mapOf(catId to r))

    fun setRhythms(ctx: Context, acc: Account, changes: Map<String, Int>) {
        val o = runCatching { JSONObject(prefs(ctx).getString("cats." + k(acc), "{}")!!) }.getOrDefault(JSONObject())
        changes.forEach { (id, r) -> o.put(id, r) }
        val seen = seenNew(ctx, acc) - changes.keys
        prefs(ctx).edit().putString("cats." + k(acc), o.toString()).putString("new." + k(acc), JSONArray(seen.toList()).toString()).apply()
    }

    /** Categorías que aparecieron después y nadie ha decidido (🆕). */
    fun seenNew(ctx: Context, acc: Account): Set<String> =
        runCatching { JSONArray(prefs(ctx).getString("new." + k(acc), "[]")!!) }.getOrDefault(JSONArray())
            .let { a -> (0 until a.length()).map { a.optString(it) }.toSet() }

    /**
     * Al cargar las categorías de una lista: la primera vez se marcan solas las de deportes;
     * después, las nuevas quedan sin marcar y con 🆕 para que tú decidas.
     */
    fun sync(ctx: Context, acc: Account, cats: List<Category>) {
        val p = prefs(ctx)
        val known = rhythms(ctx, acc)
        val first = !p.contains("cats." + k(acc))
        val add = cats.filter { it.id !in known }
        if (add.isEmpty()) return
        val o = runCatching { JSONObject(p.getString("cats." + k(acc), "{}")!!) }.getOrDefault(JSONObject())
        add.forEach { c -> o.put(c.id, if (first && suggest.containsMatchIn(c.raw.ifBlank { c.name })) HOT else OFF) }
        val fresh = if (first) emptySet() else seenNew(ctx, acc) + add.map { it.id }
        p.edit().putString("cats." + k(acc), o.toString()).putString("new." + k(acc), JSONArray(fresh.toList()).toString()).apply()
    }
}
