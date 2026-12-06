package com.jox3.iptvexo.tv.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.Normalizer
import java.util.Locale

/**
 * Datos del Inicio de JOX3 Cine (estilo Netflix): el Top 10 de hoy (lo más visto en el
 * mundo según TMDB, solo lo que tiene tu servidor) y filas por género.
 */
object CineHome {
    /** Un título del Top 10: la película o serie de tu servidor + la información de TMDB. */
    class Top(val rank: Int, val movie: Movie?, val series: Series?, val trend: Tmdb.Trend) {
        val name get() = movie?.name ?: series?.name.orEmpty()
        val poster get() = trend.poster.ifBlank { movie?.poster ?: series?.poster.orEmpty() }
    }

    class Shelf(val title: String, val movies: List<Movie>)

    private val junk = Regex("\\b(4k|uhd|fhd|hd|sd|1080p?|720p?|hdr|latino|lat|castellano|espanol|subtitulad[oa]|sub|dual|vose|cam|ts|extended|remastered)\\b")

    /** "Avatar: El camino del agua (2022) [4K] LAT" → "avatar el camino del agua". */
    fun clean(name: String): String {
        var s = Normalizer.normalize(name.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
        s = s.replace(Regex("^[a-z]{2,3}\\s*[|:-]\\s*"), "")          // "LAT | ", "ES - "
        s = s.replace(Regex("[\\[(][^\\])]*[\\])]"), " ")              // (2022) [4K]
        s = s.replace(Regex("\\b(19|20)\\d{2}\\b"), " ")
        s = s.replace(Regex("[^a-z0-9 ]"), " ").replace(junk, " ")
        return s.replace(Regex("\\s+"), " ").trim()
    }

    @Volatile private var topCache: Triple<String, Long, List<Top>>? = null

    suspend fun top10(ctx: Context, repo: TvRepo): List<Top> {
        val acc = repo.api.account.key
        topCache?.let { (a, t, l) -> if (a == acc && System.currentTimeMillis() - t < 3600_000L) return l }
        val trends = Tmdb.trending(ctx)
        if (trends.isEmpty()) return emptyList()
        val idx = runCatching { repo.searchIndex() }.getOrNull() ?: return emptyList()
        val out = withContext(Dispatchers.Default) {
            val movies = HashMap<String, Movie>()
            for (m in idx.movies) { val k = clean(m.name); if (k.isNotEmpty()) movies.putIfAbsentCompat(k, m) }
            val series = HashMap<String, Series>()
            for (s in idx.series) { val k = clean(s.name); if (k.isNotEmpty()) series.putIfAbsentCompat(k, s) }
            val res = ArrayList<Top>()
            for (t in trends) {
                if (res.size >= 10) break
                val keys = listOf(clean(t.title), clean(t.original)).filter { it.length >= 2 }.distinct()
                if (t.type == "movie") keys.firstNotNullOfOrNull { movies[it] }?.let { res += Top(res.size + 1, it, null, t) }
                else keys.firstNotNullOfOrNull { series[it] }?.let { res += Top(res.size + 1, null, it, t) }
            }
            res
        }
        topCache = Triple(acc, System.currentTimeMillis(), out)
        return out
    }

    private val genres = listOf(
        "Acción" to Regex("accion|action"),
        "Terror" to Regex("terror|horror|miedo"),
        "Comedia" to Regex("comedia|comedy"),
        "Familia y animación" to Regex("familia|infantil|animad|animation|kids|ninos"),
        "Navidad" to Regex("navidad|navide|christmas"),
        "Drama" to Regex("drama"),
        "Suspenso" to Regex("suspenso|thriller"),
        "Ciencia ficción" to Regex("ficcion|sci.?fi"),
    )

    /** Filas por género, con las categorías de películas de tu servidor que se llamen así. */
    suspend fun genreShelves(repo: TvRepo, max: Int = 5): List<Shelf> {
        val cats = runCatching { repo.categories(Section.VOD) }.getOrDefault(emptyList())
        val out = ArrayList<Shelf>()
        for ((title, re) in genres) {
            if (out.size >= max) break
            val c = cats.firstOrNull { re.containsMatchIn(clean(it.name)) } ?: continue
            val ms = runCatching { repo.movies(c.id) }.getOrDefault(emptyList())
                .sortedByDescending { it.added }.take(24)
            if (ms.size >= 4) out += Shelf(title, ms)
        }
        return out
    }
}

private fun <K, V> HashMap<K, V>.putIfAbsentCompat(k: K, v: V) { if (!containsKey(k)) put(k, v) }
