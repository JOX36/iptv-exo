package com.jox3.iptvexo.tv.player

import kotlinx.coroutines.launch

import com.jox3.iptvexo.tv.data.Channel
import com.jox3.iptvexo.tv.data.Section
import com.jox3.iptvexo.tv.data.TvRepo

/**
 * JOX3 En Vivo arranca reproduciendo algo, como un televisor, a pantalla completa:
 *  1. el último FAVORITO que se vio;
 *  2. si no hay, el primer favorito;
 *  3. si no hay favoritos, el último canal visto;
 *  4. si es la primera vez, el primer canal de la primera categoría.
 */
object LiveAutoStart {
    @Volatile private var done = false

    suspend fun pick(repo: TvRepo): Pair<Channel, List<Channel>>? {
        val lib = repo.library
        val favs = lib.favorites.filter { it.kind == "live" }
        val favIds = favs.map { it.id }.toSet()
        val wanted = lib.recentChannels.firstOrNull { it.id in favIds } ?: favs.firstOrNull() ?: lib.recentChannels.firstOrNull()
        if (wanted != null) {
            // Si es favorito, la lista para cambiar de canal son los favoritos
            if (wanted.id in favIds) {
                val list = favs.mapIndexed { i, s -> Channel(s.id, s.name, com.jox3.iptvexo.tv.data.ChannelLogos.logoFor(s.image, s.name), s.categoryId, i + 1) }
                list.firstOrNull { it.id == wanted.id }?.let { return it to list }
            }
            if (wanted.categoryId.isNotBlank()) {
                val list = runCatching { repo.channels(wanted.categoryId) }.getOrDefault(emptyList())
                list.firstOrNull { it.id == wanted.id }?.let { return it to list }
            }
        }
        val cat = runCatching { repo.shownCategories(Section.LIVE) }.getOrDefault(emptyList()).firstOrNull() ?: return null
        val list = runCatching { repo.channels(cat.id) }.getOrDefault(emptyList())
        return list.firstOrNull()?.let { it to list }
    }

    /** Solo una vez por apertura de la app. */
    suspend fun startOnce(repo: TvRepo, live: LivePlayback, fullscreen: Boolean) {
        if (done || live.current != null) return
        done = true
        val (ch, list) = pick(repo) ?: return
        val favs = repo.library.favorites.any { it.kind == "live" && it.id == ch.id }
        live.play(ch, list, if (favs) "Favoritos" else "")
        if (fullscreen) live.enterFullscreen()
        // Mientras se ve el primer canal, se deja listo lo demás (para no esperar al abrir el menú)
        kotlinx.coroutines.coroutineScope {
            launch { runCatching { repo.shownCategories(Section.LIVE) } }
            launch { runCatching { repo.searchIndex(); com.jox3.iptvexo.tv.data.Today.serverChannels(repo) } }
            launch { runCatching { com.jox3.iptvexo.tv.data.Matches.load() } }
            launch {
                for (f in repo.library.favorites.filter { it.kind == "live" }.take(30)) {
                    runCatching { repo.epg(Channel(f.id, f.name, f.image, f.categoryId, 0)) }
                }
            }
        }
    }
}
