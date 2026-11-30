package com.jox3.iptvexo.tv.player.skip

import android.content.Context
import android.util.Log
import com.jox3.iptvexo.NetClient
import com.jox3.iptvexo.tv.data.CloudSync
import com.jox3.iptvexo.tv.data.Tmdb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject

/**
 * Intro y créditos exactos de TheIntroDB (base comunitaria: personas marcan el segundo exacto).
 * Se pide por el servidor de la app con el id de TMDB, temporada, capítulo y la duración del video.
 * Si la copia del servidor IPTV dura distinto (otro corte), no se usa: sigue el audio y la IA.
 */
object SkipCommunity {
    data class Times(val introStart: Long, val introEnd: Long, val creditsStart: Long)

    /** Diferencia máxima de duración con la copia que marcó la comunidad. */
    private const val MAX_DRIFT_MS = 45_000L

    suspend fun lookup(ctx: Context, series: String, season: Int, episode: Int, durMs: Long): Times? = withContext(Dispatchers.IO) {
        if (series.isBlank() || season < 0 || episode <= 0 || durMs <= 0) return@withContext null
        val prefs = ctx.getSharedPreferences("jox3_tidb", Context.MODE_PRIVATE)
        val ck = "${series.lowercase()}|$season|$episode|${durMs / 30_000}"
        prefs.getString(ck, null)?.let { raw ->
            val p = raw.split('|')
            val ts = p.getOrNull(3)?.toLongOrNull() ?: 0
            val ttl = if (p[0] == "-") 86_400_000L else 7 * 86_400_000L
            if (System.currentTimeMillis() - ts < ttl) return@withContext if (p[0] == "-") null
                else Times(p[0].toLong(), p[1].toLong(), p[2].toLong())
        }
        val id = Tmdb.showId(ctx, series) ?: return@withContext null
        val res = runCatching {
            val req = Request.Builder().url("${CloudSync.SERVER}/v1/segments?tmdb=$id&s=$season&e=$episode&dur=$durMs").build()
            NetClient.api().newCall(req).execute().use { r -> if (r.isSuccessful) JSONObject(r.body?.string().orEmpty()) else null }
        }.getOrNull() ?: return@withContext null
        val group = if (res.isNull("group")) 0L else res.optLong("group")
        val intro = res.optJSONArray("intro")
        var t: Times? = null
        // Solo si la copia dura casi lo mismo que la que se marcó (si no, los tiempos estarían corridos)
        if (res.optBoolean("found") && (group <= 0 || kotlin.math.abs(group - durMs) <= MAX_DRIFT_MS)) {
            val s = intro?.optLong(0, -1) ?: -1
            val e = intro?.optLong(1, -1) ?: -1
            val c = if (res.isNull("credits")) -1L else res.optLong("credits", -1)
            val okIntro = s >= 0 && e > s && e < durMs * 0.5
            val okCredits = c > durMs * 0.6 && c < durMs
            if (okIntro || okCredits) t = Times(if (okIntro) s else -1, if (okIntro) e else -1, if (okCredits) c else -1)
        }
        Log.i("JOX3", "TheIntroDB $series T${season}E$episode: ${t ?: "no hay (grupo ${group / 1000}s, video ${durMs / 1000}s)"}")
        prefs.edit().putString(ck, (t?.let { "${it.introStart}|${it.introEnd}|${it.creditsStart}" } ?: "-|-|-") + "|" + System.currentTimeMillis()).apply()
        t
    }
}
