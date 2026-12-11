package com.jox3.iptvexo.watch

import com.jox3.iptvexo.tv.data.WatchBook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Prueba "a ciegas" de un canal en vivo: descarga unos segundos de video SIN mostrarlo y mide
 * si arranca, cuánto tarda y si llega parejo. Así gasta muy poca batería y memoria.
 *
 *  - HLS (.m3u8, lo que usan las apps): baja la lista y 2 pedazos; si un pedazo tarda en
 *    bajar casi lo mismo que dura, en la tele se va a pegar.
 *  - Flujo continuo (.ts): lee ~7 s y mira el ritmo y los huecos sin datos.
 */
object Prober {
    class Result(val st: Int, val ms: Int, val kb: Int, val why: String)

    private val client: OkHttpClient by lazy {
        com.jox3.iptvexo.NetClient.player().newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    private const val TS_SECONDS = 7_000L
    private const val MAX_BYTES = 12L * 1024 * 1024

    suspend fun probe(url: String): Result = withContext(Dispatchers.IO) {
        val first = runCatching { probeUrl(url) }.getOrElse { Result(WatchBook.DEAD, 0, 0, it.javaClass.simpleName) }
        // Si la versión .m3u8 no existe en ese servidor, la app usa .ts: se prueba igual
        if (first.st == WatchBook.DEAD && url.endsWith(".m3u8"))
            runCatching { probeUrl(url.removeSuffix(".m3u8") + ".ts") }.getOrNull()?.takeIf { it.st != WatchBook.DEAD }?.let { return@withContext it }
        first
    }

    private fun probeUrl(url: String): Result {
        val t0 = System.nanoTime()
        client.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) return Result(WatchBook.DEAD, 0, 0, "HTTP ${r.code}")
            val body = r.body ?: return Result(WatchBook.DEAD, 0, 0, "vacío")
            val src = body.source()
            // ¿Lista HLS o video?
            src.request(7)
            val head = runCatching { src.peek().readUtf8(minOf(7L, src.buffer.size)) }.getOrDefault("")
            if (head.startsWith("#EXTM3U")) {
                val text = src.readUtf8(256 * 1024L)
                return hls(r.request.url, text, ms(t0))
            }
            val ct = r.header("content-type").orEmpty().lowercase()
            if (ct.contains("html") || ct.contains("json") || head.startsWith("<") || head.startsWith("{"))
                return Result(WatchBook.DEAD, 0, 0, "no es video")
            return stream(src, t0)
        }
    }

    /** Flujo continuo: bytes por ~7 s, el hueco más largo sin datos y el ritmo. */
    private fun stream(src: okio.BufferedSource, t0: Long): Result {
        val buf = okio.Buffer()
        var total = 0L
        var firstAt = -1L
        var last = System.nanoTime()
        var maxGap = 0L
        try {
            while (true) {
                val n = src.read(buf, 64 * 1024L)
                if (n == -1L) break
                val now = System.nanoTime()
                if (firstAt < 0) firstAt = now
                else maxGap = maxOf(maxGap, (now - last) / 1_000_000)
                last = now
                total += n
                buf.clear()
                if (total >= MAX_BYTES || (now - firstAt) / 1_000_000 >= TS_SECONDS) break
            }
        } catch (e: java.io.IOException) {
            // Se quedó sin datos más de 8 s
            if (firstAt < 0) return Result(WatchBook.DEAD, 0, 0, "sin datos")
            maxGap = maxOf(maxGap, 8_000)
        }
        if (firstAt < 0 || total < 40 * 1024) return Result(WatchBook.DEAD, 0, 0, "sin video")
        val startMs = ((firstAt - t0) / 1_000_000).toInt()
        val secs = maxOf(1.0, (last - firstAt) / 1e9)
        val kb = (total * 8 / 1000 / secs).toInt()
        val slow = startMs > 5_000 || maxGap > 2_500 || kb < 600
        return Result(if (slow) WatchBook.SLOW else WatchBook.OK, startMs, kb,
            if (slow) "arranca ${startMs} ms · hueco ${maxGap} ms · $kb kbit/s" else "bien")
    }

    /** HLS: variante → lista de pedazos → bajar los 2 últimos y comparar con lo que duran. */
    private fun hls(base: okhttp3.HttpUrl, text0: String, startMs: Int): Result {
        var text = text0
        var url = base
        if (text.contains("#EXT-X-STREAM-INF")) {
            val v = text.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
                ?: return Result(WatchBook.DEAD, 0, 0, "lista sin variantes")
            url = url.resolve(v) ?: return Result(WatchBook.DEAD, 0, 0, "variante rota")
            text = client.newCall(Request.Builder().url(url).build()).execute().use { r ->
                if (!r.isSuccessful) return Result(WatchBook.DEAD, 0, 0, "HTTP ${r.code}")
                r.body?.string().orEmpty()
            }
        }
        val segs = ArrayList<Pair<Double, String>>()
        var dur = 0.0
        for (line in text.lines().map { it.trim() }) {
            if (line.startsWith("#EXTINF:")) dur = line.removePrefix("#EXTINF:").substringBefore(',').toDoubleOrNull() ?: 0.0
            else if (line.isNotEmpty() && !line.startsWith("#")) { segs += dur to line; dur = 0.0 }
        }
        if (segs.isEmpty()) return Result(WatchBook.DEAD, 0, 0, "lista vacía")
        var bytes = 0L; var took = 0.0; var length = 0.0
        for ((d, s) in segs.takeLast(2)) {
            val u = url.resolve(s) ?: continue
            val t = System.nanoTime()
            val n = runCatching {
                client.newCall(Request.Builder().url(u).build()).execute().use { r ->
                    if (!r.isSuccessful) -1L else r.body?.source()?.let { src -> var c = 0L; val b = okio.Buffer()
                        while (true) { val k = src.read(b, 64 * 1024L); if (k == -1L) break; c += k; b.clear(); if (c > MAX_BYTES) break }; c } ?: -1L
                }
            }.getOrDefault(-1L)
            if (n <= 0) return Result(WatchBook.DEAD, startMs, 0, "pedazo no baja")
            bytes += n; took += (System.nanoTime() - t) / 1e9; length += if (d > 0) d else 6.0
        }
        if (bytes < 40 * 1024) return Result(WatchBook.DEAD, startMs, 0, "sin video")
        val kb = (bytes * 8 / 1000 / maxOf(length, 1.0)).toInt()
        val ratio = took / maxOf(length, 1.0)   // 1.0 = baja justo a tiempo (se pega seguro)
        val slow = startMs > 5_000 || ratio > 0.7
        return Result(if (slow) WatchBook.SLOW else WatchBook.OK, startMs, kb,
            if (slow) "arranca ${startMs} ms · baja al ${(ratio * 100).toInt()}% del tiempo" else "bien")
    }

    private fun ms(t0: Long) = ((System.nanoTime() - t0) / 1_000_000).toInt()
}
