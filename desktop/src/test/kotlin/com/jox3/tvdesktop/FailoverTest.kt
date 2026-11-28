package com.jox3.tvdesktop

import com.jox3.tvdesktop.data.ServerHub
import com.jox3.tvdesktop.player.Failover
import com.jox3.tvdesktop.player.Stability
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Mismos casos que la app Android: respaldo solo con el MISMO canal y puntaje de estabilidad. */
class FailoverTest {
    private fun same(a: String, b: String) = assertEquals(Failover.identity(a), Failover.identity(b), "$a ≡ $b")
    private fun diff(a: String, b: String) = assertNotEquals(Failover.identity(a), Failover.identity(b), "$a ≠ $b")

    @Test fun mismoCanal() {
        same("CNN EN ESPAÑOL FHD", "CNN en Español HD")
        same("CO | CNN EN ESPAÑOL", "CNN EN ESPAÑOL [1080p]")
        same("ESPN 2 HD", "ESPN 2 FHD")
        same("Caracol TV HD", "CARACOL TV")
        same("WIN SPORTS+ FHD", "Win Sports + HD")
    }

    @Test fun canalesDistintos() {
        diff("CNN International", "CNN en Español")
        diff("ESPN 2", "ESPN 3")
        diff("ESPN", "ESPN 2")
        diff("Win Sports", "Win Sports+")
        diff("FOX Sports", "FOX Sports 2")
    }

    @Test fun puntaje() {
        val ok = Stability.Stats(10, 10, 0, 0, 10_000, 0)
        val bad = Stability.Stats(10, 4, 6, 6, 40_000, 0)
        assertTrue(Stability.scoreOf(ok, null, "FHD", null) > Stability.scoreOf(bad, null, "FHD", null))
        // Sin datos: el servidor que responde más rápido gana
        val fast = ServerHub.Status(true, 394, null); val slow = ServerHub.Status(true, 800, null)
        assertTrue(Stability.scoreOf(null, null, "", fast) > Stability.scoreOf(null, null, "", slow))
        // Servidor caído: al final
        assertTrue(Stability.scoreOf(ok, null, "", ServerHub.Status(false, 0, null)) < Stability.scoreOf(null, null, "", fast))
    }
}
