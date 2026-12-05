package com.jox3.iptvexo.tv.player

import com.jox3.iptvexo.tv.data.Channel
import com.jox3.iptvexo.tv.data.Section
import com.jox3.iptvexo.tv.data.TvRepo

/**
 * JOX3 En Vivo arranca reproduciendo algo, como un televisor:
 *  1. el último canal que se vio;
 *  2. si no hay, el primer favorito;
 *  3. si es la primera vez, el primer canal de la primera categoría.
 * Pero si hay un partido en juego de "Partidos de hoy" en tus listas, arranca con ese.
 */
object LiveAutoStart {
    @Volatile private var done = false

    suspend fun pick(repo: TvRepo): Pair<Channel, List<Channel>>? {
        val lib = repo.library
        val wanted = lib.recentChannels.firstOrNull() ?: lib.favorites.firstOrNull { it.kind == "live" }
        if (wanted != null && wanted.categoryId.isNotBlank()) {
            val list = runCatching { repo.channels(wanted.categoryId) }.getOrDefault(emptyList())
            list.firstOrNull { it.id == wanted.id }?.let { return it to list }
        }
        val cat = runCatching { repo.shownCategories(Section.LIVE) }.getOrDefault(emptyList()).firstOrNull() ?: return null
        val list = runCatching { repo.channels(cat.id) }.getOrDefault(emptyList())
        return list.firstOrNull()?.let { it to list }
    }

    /** Solo una vez por apertura de la app. */
    suspend fun startOnce(repo: TvRepo, live: LivePlayback, fullscreen: Boolean) {
        if (done || live.current != null) return
        done = true
        // ⚽ Partido en juego primero (máximo 6 s buscando; si no, lo de siempre)
        val ball = kotlinx.coroutines.withTimeoutOrNull(6_000) {
            runCatching { com.jox3.iptvexo.tv.data.Matches.liveNowChannels(repo) }.getOrNull()
        }
        if (!ball.isNullOrEmpty() && live.current == null) {
            live.play(ball.first(), ball, "⚽ Partido en vivo")
            if (fullscreen) live.enterFullscreen()
            return
        }
        val (ch, list) = pick(repo) ?: return
        live.play(ch, list, "")
        if (fullscreen) live.enterFullscreen()
    }
}
