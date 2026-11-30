package com.jox3.tvdesktop

import com.jox3.tvdesktop.data.TitleFilter
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Igual que Android: buscar dentro de la categoría. */
class TitleFilterTest {
    @Test fun palabrasEnCualquierOrden() {
        assertTrue(TitleFilter.matches("Naruto Shippuden", "naruto ship"))
        assertTrue(TitleFilter.matches("Naruto Shippuden", "SHIP naruto"))
        assertTrue(TitleFilter.matches("Los Simpson", "simpson"))
        assertTrue(TitleFilter.matches("Pokémon", "pokemon"))
        assertTrue(TitleFilter.matches("El Niño", "niño"))
        assertFalse(TitleFilter.matches("Naruto", "one piece"))
    }
}
