package com.jox3.tvdesktop

import com.jox3.tvdesktop.data.ChannelLogos
import kotlin.test.Test
import kotlin.test.assertEquals

/** La clave tiene que ser igual a la del servidor (server/sync/tools/logos.py) y a la de Android. */
class ChannelLogosTest {
    @Test fun clave() {
        assertEquals("tycsports2", ChannelLogos.key("ARGENTINA: TYC SPORTS #2 • HD"))
        assertEquals("espn", ChannelLogos.key("ESPN FHD"))
        assertEquals("caracol", ChannelLogos.key("CO | Caracol TV HD"))
        assertEquals("aande", ChannelLogos.key("A&E TV"))
    }
}
