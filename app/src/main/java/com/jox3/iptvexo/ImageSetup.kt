package com.jox3.iptvexo

import android.app.ActivityManager
import android.content.Context
import coil.ImageLoader
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.size.Precision

/**
 * Cargador de imágenes (logos, carátulas, fondos) de toda la app.
 *
 * - Cada imagen se decodifica al tamaño en que se ve (no a su tamaño original):
 *   un fondo de 3840×2160 que se muestra a 1280×720 ocupa 9 veces menos memoria.
 * - En equipos de 2 GB o menos: las fotos sin transparencia (carátulas, fondos) se guardan
 *   en RGB 565 (mitad de memoria), máximo 2 imágenes decodificándose a la vez y un caché
 *   en memoria más pequeño. Los logos con transparencia no cambian.
 * - Caché en disco de 150 MB: lo ya visto no se vuelve a descargar.
 */
object ImageSetup {
    /** Equipo con poca memoria (TV box de 2 GB): ahorrar en imágenes. */
    fun lowRam(ctx: Context): Boolean = runCatching {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        am.isLowRamDevice || ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.totalMem < 2_600_000_000L
    }.getOrDefault(false)

    fun install(ctx: Context, memPercent: Double, crossfadeMs: Int) {
        val app = ctx.applicationContext
        val low = lowRam(app)
        coil.Coil.setImageLoader(
            ImageLoader.Builder(app)
                .okHttpClient(com.jox3.iptvexo.tv.data.ChannelLogos.imageClient(NetClient.api()))
                .crossfade(crossfadeMs)
                .respectCacheHeaders(false)
                // Al tamaño en que se ve (sin agrandar de más)
                .precision(Precision.INEXACT)
                .allowRgb565(low)
                .apply { if (low) bitmapFactoryMaxParallelism(2) }
                .memoryCache { MemoryCache.Builder(app).maxSizePercent(if (low) memPercent * 0.75 else memPercent).build() }
                .diskCache { DiskCache.Builder().directory(app.cacheDir.resolve("images")).maxSizeBytes(150L * 1024 * 1024).build() }
                .build()
        )
    }
}
