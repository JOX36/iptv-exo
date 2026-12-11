package com.jox3.iptvexo

import com.jox3.iptvexo.tv.data.Section

/**
 * Qué app es esta compilación. El código es uno solo para las tres:
 *  - JOX3 TV (completa), JOX3 Cine (solo películas y series), JOX3 En Vivo (solo canales).
 * Al cargar una lista, cada app ignora lo que no le toca.
 */
object AppMode {
    val cine: Boolean = BuildConfig.APP_MODE == "cine"
    val live: Boolean = BuildConfig.APP_MODE == "envivo"
    /** JOX3 Vigilante: solo prueba canales en vivo (sin reproductor ni catálogo). */
    @JvmField val watch: Boolean = BuildConfig.APP_MODE == "vigilante"
    @JvmField val full: Boolean = !cine && !live && !watch

    /** Nombre corto que va después de "JOX3" (logo de las pantallas). */
    val brand: String = when { cine -> "CINE"; live -> "EN VIVO"; watch -> "VIGILANTE"; else -> "TV" }
    val appName: String = when { cine -> "JOX3 Cine"; live -> "JOX3 En Vivo"; watch -> "JOX3 Vigilante"; else -> "JOX3 TV" }

    /** Prefijo del APK de esta app en las versiones publicadas (para actualizarse sola). */
    @JvmField val apkPrefix: String = when { cine -> "JOX3-Cine-"; live -> "JOX3-EnVivo-"; watch -> "JOX3-Vigilante-"; else -> "JOX3-TV-" }

    fun allows(s: Section): Boolean = when (s) {
        Section.LIVE -> !cine
        Section.VOD, Section.SERIES -> !live && !watch
    }

    /** "live", "movie", "series" (como se guardan favoritos y recientes). */
    fun allowsKind(kind: String): Boolean = when (kind) {
        "live" -> !cine
        else -> !live && !watch
    }
}
