package com.jox3.iptvexo.tv.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** "📺 Lo pasan": el nombre que se busca va sin lo que está entre paréntesis. */
class MatchOptionsTest {
    @Test fun nombreParaBuscar() {
        assertEquals("Win Sports+", MatchOptions.searchName("Win Sports+ (Colombia)"))
        assertEquals("ESPN", MatchOptions.searchName("ESPN"))
        assertEquals("Caracol TV", MatchOptions.searchName("Caracol TV (señal internacional)"))
    }
}
