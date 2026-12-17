package com.jox3.iptvexo.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.Normalizer
import java.util.Locale

/**
 * "Qué dan ahora" (botón Home de JOX3 En Vivo): lo que se está emitiendo en este momento en
 * los canales de tu lista, agrupado por tema. Sale de la guía de internet ya cargada.
 */
object NowOn {
    class Item(val ch: Channel, val title: String, val start: Long, val stop: Long, val next: String = "", val nextStart: Long = 0)

    private val themes = listOf(
        "Deportes" to Regex("deport|sport|futbol|soccer|liga|partido| vs |tenis|nba|nfl|f1|formula|boxeo|ufc|beisbol|golf|ciclismo"),
        "Películas" to Regex("pelicula|movie|film|cine"),
        "Series" to Regex("serie|series|episod|temporada|novela|telenovela|drama"),
        "Noticias" to Regex("noticia|news|noticiero|informativ|periodis|politic|economia|clima"),
        "Infantil" to Regex("infantil|kids|nino|animad|animation|cartoon|dibujo|children"),
        "Música" to Regex("music|musica|concierto|videoclip|hits"),
        "Documentales" to Regex("documental|documentary|naturaleza|historia|ciencia|viaje|cocina"),
    )

    private val MARKS = Regex("\\p{M}+")
    private fun fold(s: String) = Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(MARKS, "")

    suspend fun groups(repo: TvRepo): List<Pair<String, List<Item>>> {
        if (!ExternalEpg.isReady()) return emptyList()
        val map = runCatching { Today.serverChannels(repo) }.getOrDefault(emptyMap())
        if (map.isEmpty()) return emptyList()
        return withContext(Dispatchers.Default) {
            val now = System.currentTimeMillis() / 1000
            val byTheme = LinkedHashMap<String, MutableList<Item>>()
            val seen = HashSet<String>()
            // Lo de ahora y lo siguiente de cada canal, en una sola pasada por la guía guardada
            val curNext = HashMap<String, Array<ExternalEpg.Prog?>>()
            ExternalEpg.scanPrograms(now, now + 8 * 3600, map.keys) { k, p ->
                val a = curNext.getOrPut(k) { arrayOfNulls(2) }
                if (a[0] == null) { if (now >= p.start && now < p.stop) a[0] = p }
                else if (a[1] == null && p.start >= a[0]!!.stop) a[1] = p
                true
            }
            for (c in ExternalEpg.channels()) {
                val ch = map[c.key] ?: continue
                if (!seen.add(ch.id)) continue
                val cn = curNext[c.key] ?: continue
                val p = cn[0] ?: continue
                val nx = cn[1]
                val text = " " + fold(p.category + " " + p.title + " " + ch.name) + " "
                val theme = themes.firstOrNull { it.second.containsMatchIn(text) }?.first ?: "Entretenimiento"
                byTheme.getOrPut(theme) { ArrayList() } += Item(ch, p.title, p.start * 1000, p.stop * 1000, nx?.title.orEmpty(), (nx?.start ?: 0) * 1000)
            }
            (themes.map { it.first } + "Entretenimiento").mapNotNull { t -> byTheme[t]?.take(40)?.let { t to it } }
        }
    }
}
