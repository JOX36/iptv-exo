package com.jox3.iptvexo.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Categorías y canales guardados en el equipo: lo que se guarda es lo que se lee. */
class DiskCatalogTest {
    @Test fun categorias() {
        val l = listOf(Category("1", "🇨🇴 COLOMBIA", "★-COLOMBIA-★"), Category("22", "Series 24/7", "SERIES | 24/7"))
        assertEquals(l, DiskCatalog.decodeCategories(DiskCatalog.encodeCategories(l)))
    }

    @Test fun canales() {
        val l = listOf(
            Channel("100", "WIN SPORTS+ FHD", "http://x/logo.png", "1", 7, "winsports.co", 3),
            Channel("101", "Caracol | HD, (Bogotá)", "", "1", 0),
        )
        assertEquals(l, DiskCatalog.decodeChannels(DiskCatalog.encodeChannels(l)))
    }

    @Test fun vacioOdanado() {
        assertTrue(DiskCatalog.decodeChannels("").isEmpty())
        assertTrue(DiskCatalog.decodeCategories("basura sin separadores").isEmpty())
    }
}
