package com.jox3.iptvexo.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** "Ahora" al elegir servidor: detectar una guía corrida de hora comparándola con otra. */
class GuideShiftTest {
    private val h = 3_600_000L
    private val t0 = 1_800_000_000_000L   // una hora cualquiera
    private fun p(title: String, startH: Double, lenH: Double = 1.0) =
        EpgItem(title, "", t0 + (startH * h).toLong(), t0 + ((startH + lenH) * h).toLong())

    private val ref = listOf(p("Noticias", 0.0), p("Fútbol en vivo", 1.0, 2.0), p("Película", 3.0))

    @Test fun guiaUnaHoraAtrasada() {
        // El servidor dice que todo empezó una hora antes: hay que sumarle +1 h
        val mine = ref.map { it.copy(start = it.start - h, end = it.end - h) }
        assertEquals(h, ServerHub.offsetAgainst(mine, ref, t0 + h + 600_000))
    }

    @Test fun guiaCincoHorasAdelantada() {
        val mine = ref.map { it.copy(start = it.start + 5 * h, end = it.end + 5 * h) }
        assertEquals(-5 * h, ServerHub.offsetAgainst(mine, ref, t0 + h))
    }

    @Test fun guiaBien() {
        assertEquals(0L, ServerHub.offsetAgainst(ref, ref, t0 + h))
    }

    @Test fun sinProgramasEnComun() {
        val other = listOf(p("Otra cosa", 0.0), p("Más cosas", 1.0))
        assertNull(ServerHub.offsetAgainst(other, ref, t0 + h))
    }

    @Test fun textoCorto() {
        assertEquals("", ServerHub.NowInfo("").label())
        assertEquals("Noticias", ServerHub.NowInfo("Noticias").label())
        assertEquals("Sigue: Película", ServerHub.NowInfo("Película", next = true).label())
    }
}
