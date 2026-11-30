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
 * Intro y créditos marcados por personas:
 *  - TheIntroDB (cualquier serie): exactos, por id de TMDB, temporada, capítulo y duración.
 *  - AniSkip (anime): por id de MyAnimeList y número de capítulo. Cada tiempo viene de una copia
 *    que puede durar unos segundos distinto, así que se toma como guía y luego se ajusta con el audio.
 * Si la copia del servidor IPTV dura muy distinto (otro corte), no se usa: sigue el audio y la IA.
 */
object SkipCommunity {
    /** [exact] = de TheIntroDB (no se toca); si no, de AniSkip (se ajusta a los cortes del audio). */
    data class Times(val introStart: Long, val introEnd: Long, val creditsStart: Long, val exact: Boolean = true)

    /** Diferencia máxima de duración con la copia que marcó la comunidad. */
    private const val MAX_DRIFT_MS = 45_000L

    /**
     * Pregunta a api.theintrodb.org/v4/media y lo deja con la misma forma que /v1/segments:
     * { found, intro: [inicio, fin], credits, group }. null si no respondió (para probar por el servidor).
     */
    private fun direct(tmdb: Int, season: Int, episode: Int, durMs: Long): JSONObject? = runCatching {
        val url = "https://api.theintrodb.org/v4/media?tmdb_id=$tmdb&season=$season&episode=$episode&duration_ms=$durMs"
        val req = Request.Builder().url(url).header("Accept", "application/json")
            .header("User-Agent", "JOX3TV/1.0 (https://github.com/JOX36/iptv-exo)").build()
        NetClient.api().newCall(req).execute().use { r ->
            val out = JSONObject().put("found", false)
            if (r.code == 404) return@use out            // no está en la base
            if (!r.isSuccessful) return@use null         // límite u otro error: probar por el servidor
            val j = JSONObject(r.body?.string().orEmpty())
            fun first(k: String) = j.optJSONArray(k)?.optJSONObject(0)
            val it = first("intro"); val cr = first("credits")
            if (!j.isNull("group_duration_ms")) out.put("group", j.optLong("group_duration_ms"))
            if (it != null && !it.isNull("end_ms")) {
                val st = if (it.isNull("start_ms")) 0L else it.optLong("start_ms")
                val en = it.optLong("end_ms")
                if (en - st in 5_000L..300_000L) out.put("intro", org.json.JSONArray().put(st).put(en))
            }
            if (cr != null && !cr.isNull("start_ms") && cr.optLong("start_ms") > 0) out.put("credits", cr.optLong("start_ms"))
            out.put("found", out.has("intro") || out.has("credits"))
        }
    }.getOrNull()

    /** Diferencia máxima con la copia que marcó AniSkip (los capítulos de anime casi no cambian de largo). */
    private const val ANI_DRIFT_MS = 40_000L

    private fun getJson(url: String): String? = runCatching {
        val req = Request.Builder().url(url).header("Accept", "application/json")
            .header("User-Agent", "JOX3TV/1.0 (https://github.com/JOX36/iptv-exo)").build()
        NetClient.api().newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
    }.getOrNull()

    /** Anime de MyAnimeList que corresponde a una serie de TMDB: (id MAL, temporada de TMDB o null si es la serie entera). */
    private fun malEntries(ctx: Context, tmdb: Int): List<Pair<Int, Int?>>? {
        val prefs = ctx.getSharedPreferences("jox3_tidb", Context.MODE_PRIVATE)
        val ck = "arm|$tmdb"
        prefs.getString(ck, null)?.let { raw ->
            val ts = raw.substringBefore('#').toLongOrNull() ?: 0
            if (System.currentTimeMillis() - ts < 7 * 86_400_000L) return raw.substringAfter('#').split(',').filter { it.isNotBlank() }
                .mapNotNull { p -> p.split(':').let { a -> a[0].toIntOrNull()?.let { m -> m to a.getOrNull(1)?.toIntOrNull() } } }
        }
        val body = getJson("https://arm.haglund.dev/api/v2/themoviedb?id=$tmdb") ?: return null
        val out = ArrayList<Pair<Int, Int?>>()
        runCatching {
            val arr = org.json.JSONArray(body)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.optString("media") != "TV" || o.isNull("myanimelist")) continue
                val mal = o.optInt("myanimelist"); if (mal <= 0) continue
                out += mal to (if (o.isNull("themoviedb-season")) null else o.optInt("themoviedb-season"))
            }
        }   // "null" = no es anime conocido: lista vacía
        // Si TheIntroDB no respondió y no hubo nada, no se guarda: se vuelve a probar la próxima vez
        if (t == null && tidb == null) return@withContext null
        prefs.edit().putString(ck, "${System.currentTimeMillis()}#" + out.joinToString(",") { "${it.first}:${it.second ?: ""}" }).apply()
        return out
    }

    /** Intro y créditos de AniSkip para un anime (null si no es anime o no está marcado). */
    private suspend fun aniSkip(ctx: Context, tmdb: Int, season: Int, episode: Int, durMs: Long): Times? {
        val show = Tmdb.showInfo(ctx, tmdb) ?: return null
        if (!show.anime || season <= 0) return null
        val tv = malEntries(ctx, tmdb).orEmpty()
        // 1) Un anime por temporada (Attack on Titan); 2) uno para toda la serie (Naruto, One Piece):
        //    el capítulo se cuenta seguido sumando las temporadas anteriores de TMDB
        val (mal, num) = tv.filter { it.second == season }.minByOrNull { it.first }?.let { it.first to episode }
            ?: tv.filter { it.second == null }.minByOrNull { it.first }?.let { e ->
                val inSeason = show.seasons[season] ?: 0
                // Si la lista ya numera seguido (T1E150), se usa tal cual
                val abs = if (inSeason in 1 until episode) episode else (1 until season).sumOf { show.seasons[it] ?: 0 } + episode
                e.first to abs
            } ?: return null
        val body = getJson("https://api.aniskip.com/v2/skip-times/$mal/$num?types=op&types=ed&types=mixed-op&types=mixed-ed&episodeLength=0") ?: return null
        val j = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val res = j.optJSONArray("results") ?: return null
        var op: Pair<Long, Long>? = null; var ed = -1L
        for (i in 0 until res.length()) {
            val o = res.optJSONObject(i) ?: continue
            val iv = o.optJSONObject("interval") ?: continue
            val len = (o.optDouble("episodeLength", 0.0) * 1000).toLong()
            if (len <= 0 || kotlin.math.abs(len - durMs) > ANI_DRIFT_MS) continue
            val st = (iv.optDouble("startTime", -1.0) * 1000).toLong(); val en = (iv.optDouble("endTime", -1.0) * 1000).toLong()
            when (o.optString("skipType")) {
                "op", "mixed-op" -> if (op == null || o.optString("skipType") == "op") {
                    // La intro se cuenta desde el comienzo del capítulo
                    if (st >= 0 && en - st in 5_000L..300_000L && en < durMs * 0.5) op = st to en
                }
                "ed", "mixed-ed" -> if (ed < 0 || o.optString("skipType") == "ed") {
                    // Los créditos se cuentan desde el final (lo que dura distinto suele estar al comienzo)
                    val c = durMs - (len - st)
                    if (c > durMs * 0.6 && c < durMs - 5_000) ed = c
                }
            }
        }
        Log.i("JOX3", "AniSkip mal=$mal ep=$num: intro=$op créditos=$ed")
        if (op == null && ed < 0) return null
        return Times(op?.first ?: -1, op?.second ?: -1, ed, exact = false)
    }

    suspend fun lookup(ctx: Context, series: String, season: Int, episode: Int, durMs: Long): Times? = withContext(Dispatchers.IO) {
        if (series.isBlank() || season < 0 || episode <= 0 || durMs <= 0) return@withContext null
        val prefs = ctx.getSharedPreferences("jox3_tidb", Context.MODE_PRIVATE)
        val ck = "v2|${series.lowercase()}|$season|$episode|${durMs / 30_000}"
        prefs.getString(ck, null)?.let { raw ->
            val p = raw.split('|')
            val ts = p.getOrNull(3)?.toLongOrNull() ?: 0
            val ttl = if (p[0] == "-") 86_400_000L else 7 * 86_400_000L
            if (System.currentTimeMillis() - ts < ttl) return@withContext if (p[0] == "-") null
                else Times(p[0].toLong(), p[1].toLong(), p[2].toLong(), p.getOrNull(4) != "a")
        }
        val id = Tmdb.showId(ctx, series) ?: return@withContext null
        // Directo desde el equipo (cada equipo tiene su propio cupo gratis); si no responde, por el servidor de la app
        val tidb = direct(id, season, episode, durMs) ?: runCatching {
            val req = Request.Builder().url("${CloudSync.SERVER}/v1/segments?tmdb=$id&s=$season&e=$episode&dur=$durMs").build()
            NetClient.api().newCall(req).execute().use { r -> if (r.isSuccessful) JSONObject(r.body?.string().orEmpty()) else null }
        }.getOrNull()?.takeIf { (it.optInt("st", 200)) in 200..299 || it.optBoolean("found") }
        val res = tidb ?: JSONObject().put("found", false)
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
        // Anime sin tiempos exactos en TheIntroDB: AniSkip
        if (t == null) t = runCatching { aniSkip(ctx, id, season, episode, durMs) }.getOrNull()
        // Si TheIntroDB no respondió y no hubo nada, no se guarda: se vuelve a probar la próxima vez
        if (t == null && tidb == null) return@withContext null
        prefs.edit().putString(ck, (t?.let { "${it.introStart}|${it.introEnd}|${it.creditsStart}" } ?: "-|-|-") + "|" + System.currentTimeMillis() +
            (if (t != null && !t.exact) "|a" else "")).apply()
        t
    }
}
