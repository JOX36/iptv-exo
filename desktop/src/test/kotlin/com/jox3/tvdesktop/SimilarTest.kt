package com.jox3.tvdesktop

import com.jox3.tvdesktop.data.CatalogCache
import com.jox3.tvdesktop.data.Account
import com.jox3.tvdesktop.data.Channel
import com.jox3.tvdesktop.data.Movie
import com.jox3.tvdesktop.data.Series
import com.jox3.tvdesktop.data.SmartSearch
import com.jox3.tvdesktop.data.TvRepo
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Mismos casos que Android: errores de letras al buscar, y el catálogo guardado en el equipo. */
class SimilarTest {
    init { TestDirs.root }

    private val idx = TvRepo.Index(
        listOf(Channel("1", "CARACOL TV", "", "", 1)),
        listOf(Movie("10", "Rápidos y furiosos 7", "", "", "mp4", "", 0), Movie("11", "El padrino", "", "", "mp4", "", 0)),
        listOf(Series("20", "Los Simpson", "", "", "", 0), Series("21", "Malcolm el de en medio", "", "", "", 0)),
    )

    @Test fun erroresDeLetras() = runBlocking {
        assertEquals("Los Simpson", SmartSearch.similar("simsons", idx).firstOrNull())
        assertEquals("Rápidos y furiosos 7", SmartSearch.similar("rapidos furiozos", idx).firstOrNull())
        assertEquals("CARACOL TV", SmartSearch.similar("caracool", idx).firstOrNull())
        assertEquals("Malcolm el de en medio", SmartSearch.similar("malcom", idx).firstOrNull())
    }

    @Test fun nadaParecido() = runBlocking {
        assertTrue(SmartSearch.similar("zzzzqqq", idx).isEmpty())
    }

    @Test fun catalogoGuardado() {
        val a = Account("http://cat.tv", "u", "p")
        CatalogCache.save(a, idx)
        val back = assertNotNull(CatalogCache.load(a))
        assertEquals(idx.channels, back.channels)
        assertEquals(idx.movies, back.movies)
        assertEquals(idx.series, back.series)
        CatalogCache.forget(a)
    }
}
