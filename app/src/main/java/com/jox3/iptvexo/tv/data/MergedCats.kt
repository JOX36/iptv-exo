package com.jox3.iptvexo.tv.data

import com.jox3.iptvexo.tv.player.Failover
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.Normalizer
import java.util.Locale

/**
 * Categorías de TODAS tus listas juntas (JOX3 En Vivo): las que se llaman igual en varias listas
 * se unen en una sola ("⚽ Deportes" con los canales de las 3), sin canales repetidos, en orden
 * alfabético. Si un canal está en varias listas sale una vez; las otras quedan de respaldo.
 */
object MergedCats {
    class Merged(val key: String, val name: String, val parts: List<Pair<Account, Category>>) {
        val lists get() = parts.map { it.first.key }.distinct().size
        /** Categoría equivalente para la app (la de esta lista si la tiene). */
        fun asCategory() = Category("merged:$key", name)
    }

    private fun fold(s: String) = Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")

    /** "CO | ⚽ DEPORTES HD" → "deportes" (para saber que dos categorías son la misma). */
    fun keyOf(name: String): String {
        var s = fold(Names.categoryLabel(name))
        s = s.replace(Regex("^\\s*[a-z]{2,3}\\s*[|:\\-]\\s*"), "")
        s = s.replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\b(hd|fhd|sd|uhd|4k|vip)\\b"), " ")
        return s.replace(Regex("\\s+"), " ").trim()
    }

    private fun sortKey(name: String) = fold(Names.categoryLabel(name)).replace(Regex("[^a-z0-9 ]"), "").trim()

    @Volatile private var cache: Triple<String, Long, List<Merged>>? = null
    private val byKey = HashMap<String, Merged>()

    suspend fun build(repo: TvRepo, accounts: List<Account>): List<Merged> {
        val sig = accounts.joinToString(",") { it.key } + "|" + repo.api.account.key
        cache?.let { (s, t, l) -> if (s == sig && System.currentTimeMillis() - t < 60 * 60_000) return l }
        val current = repo.api.account
        val parts: List<Pair<Account, Category>> = coroutineScope {
            accounts.map { acc ->
                async {
                    if (acc.key == current.key) runCatching { repo.shownCategories(Section.LIVE) }.getOrDefault(emptyList()).map { acc to it }
                    else withTimeoutOrNull(15_000) { runCatching { XtreamApi(acc).categories(Section.LIVE) }.getOrNull() }.orEmpty()
                        .filter { !Kids.on() || Kids.allowed(it) }.map { acc to it }
                }
            }.awaitAll().flatten()
        }
        val out = withContext(Dispatchers.Default) {
            val groups = LinkedHashMap<String, MutableList<Pair<Account, Category>>>()
            for (p in parts) {
                val k = keyOf(p.second.name).ifBlank { p.second.id }
                groups.getOrPut(k) { ArrayList() } += p
            }
            groups.map { (k, ps) ->
                // Primero la de esta lista (su nombre y su orden de canales mandan)
                val sorted = ps.sortedBy { if (it.first.key == current.key) 0 else 1 }
                Merged(k, sorted.first().second.name, sorted)
            }.sortedBy { sortKey(it.name) }
        }
        synchronized(byKey) { byKey.clear(); out.forEach { byKey[it.key] = it } }
        cache = Triple(sig, System.currentTimeMillis(), out)
        return out
    }

    fun find(categoryId: String): Merged? = synchronized(byKey) { byKey[categoryId.removePrefix("merged:")] }

    fun chKey(name: String): String {
        var s = fold(name).replace(Regex("^\\s*[a-z]{2,3}\\s*[|:\\-]\\s*"), "")
        s = s.replace(Regex("[\\[(][^\\])]*[\\])]"), " ").replace(Regex("[^a-z0-9+ ]"), " ")
            .replace(Regex("\\b(hd|fhd|sd|uhd|4k|hevc|h265|1080p?|720p?|lat|latam|backup|alt)\\b"), " ")
        return s.replace(Regex("\\s+"), " ").trim()
    }

    /** Canales de la categoría unida: los de cada lista, sin repetir el mismo canal. */
    suspend fun channels(repo: TvRepo, m: Merged): List<Channel> {
        val current = repo.api.account
        val lists = coroutineScope {
            m.parts.map { (acc, cat) ->
                async {
                    if (acc.key == current.key) runCatching { repo.channels(cat.id) }.getOrDefault(emptyList())
                    else withTimeoutOrNull(15_000) { runCatching { XtreamApi(acc).channels(cat.id) }.getOrNull() }.orEmpty()
                        .map { c -> Failover.externalChannel(Failover.Alt(acc, c.id, c.name, ""), c.logo, cat.id) }
                }
            }.awaitAll()
        }
        return withContext(Dispatchers.Default) {
            // El mismo canal en varias listas: queda la copia que el vigilante dice que funciona
            val best = LinkedHashMap<String, Channel>()
            for (l in lists) for (c in l) {
                val k = chKey(c.name).ifBlank { c.id }
                val old = best[k]
                if (old == null || WatchBook.rank(c, current) < WatchBook.rank(old, current)) best[k] = c
            }
            WatchBook.arrange(current, best.values.toList()).mapIndexed { i, c -> c.copy(num = i + 1) }
        }
    }
}
