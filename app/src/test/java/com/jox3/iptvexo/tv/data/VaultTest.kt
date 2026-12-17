package com.jox3.iptvexo.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Código JOX3: se acepta como la persona lo escriba (minúsculas, espacios, guiones, con o sin "JX"). */
class VaultTest {
    @Test fun idaYVuelta() {
        repeat(20) {
            val c = Vault.newCode()
            assertEquals(c, Vault.normalize(Vault.pretty(c)))
            assertEquals(c, Vault.normalize(Vault.pretty(c).lowercase()))
            assertEquals(c, Vault.normalize(c.take(5) + " " + c.drop(5)))
            assertEquals(c, Vault.normalize(c))
        }
    }

    @Test fun formaBonita() {
        assertEquals("JX-ABCDE-12345", Vault.pretty("ABCDE12345"))
    }

    @Test fun rechazaLoQueNoEsCodigo() {
        assertNull(Vault.normalize(""))
        assertNull(Vault.normalize("JX-123"))
        assertNull(Vault.normalize("hola mundo cómo estás"))
    }
}
