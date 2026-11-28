package com.jox3.tvdesktop.player

import com.jox3.tvdesktop.core.Settings
import com.jox3.tvdesktop.data.CloudSync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.Base64

/**
 * Vigilante de señal (igual que Android): mira la imagen del canal en vivo.
 * - Todo el tiempo (gratis, sin internet): unos pocos puntos de la imagen cada 2 s para saber si
 *   está negra o quieta.
 * - Solo si lleva rato quieta: una foto a la IA (Gemini) para saber si es un letrero de error,
 *   barras de colores, etc. o contenido normal (p. ej. una emisora de radio con imagen fija).
 */
object FrameWatch {
    private const val DAILY_MAX = 60

    var enabled: Boolean
        get() = Settings.bool("live.frameWatch", true)
        set(v) { Settings.put("live.frameWatch", v) }

    /** Día según la hora del equipo: el cupo se renueva a la medianoche local. */
    fun localDay(): Int {
        val now = System.currentTimeMillis()
        return ((now + java.util.TimeZone.getDefault().getOffset(now)) / 86_400_000L).toInt()
    }

    /** ¿Queda cupo hoy para preguntarle a la IA? (máximo [DAILY_MAX] por equipo al día) */
    private fun takeQuota(): Boolean {
        val day = localDay()
        val n = if (Settings.int("fw.day", -1) == day) Settings.int("fw.n", 0) else 0
        if (n >= DAILY_MAX) return false
        Settings.put("fw.day", day); Settings.put("fw.n", n + 1)
        return true
    }

    /** Resultado de la IA: true = la imagen es un error; false = normal; null = no se pudo saber. */
    suspend fun isBroken(player: VideoPlayer, channelName: String): Pair<Boolean, String>? {
        if (!takeQuota()) return null
        val jpg = withContext(Dispatchers.Default) { player.snapshotJpeg(384, 60) } ?: return null
        return withContext(Dispatchers.IO) {
            runCatching {
                val body = JSONObject().put("n", channelName.take(80)).put("img", Base64.getEncoder().encodeToString(jpg)).toString()
                val req = Request.Builder().url("${CloudSync.SERVER}/v1/ai/frame").post(body.toRequestBody("application/json".toMediaType())).build()
                CloudSync.ai.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) return@runCatching null
                    val o = JSONObject(r.body?.string().orEmpty())
                    if (!o.optBoolean("ok")) null else o.optBoolean("bad") to o.optString("why")
                }
            }.getOrNull()
        }
    }

    // ── ¿Qué estoy viendo? (igual que Android; en PC solo con fotos: VLC no deja escuchar el audio) ──

    /** Consultas de "¿Qué estoy viendo?" por equipo al día (solo cuentan las que responden). */
    private const val WHAT_MAX = 40

    private fun whatUsed(): Int = if (Settings.int("what.day", -1) == localDay()) Settings.int("what.n", 0) else 0
    private fun countWhat() { val n = whatUsed(); Settings.put("what.day", localDay()); Settings.put("what.n", n + 1) }

    /** Lo que respondió la IA sobre la imagen. */
    data class What(
        val title: String, val text: String, val facts: List<String>,
        /** Serie y capítulo (si se pudo saber); [sure] = sale de la guía o de la pantalla, no deducido. */
        val series: String = "", val season: Int = 0, val episode: Int = 0, val episodeTitle: String = "", val sure: Boolean = false,
        /** Si no se pudo confirmar: los capítulos posibles ("T5 C20 «Nombre»"). */
        val alternatives: List<String> = emptyList(),
        /** Por qué se eligió ese capítulo (comparando con el resumen real). */
        val why: String = "",
    ) {
        /** "Malcolm · Temporada 4 · Capítulo 3 · «Nombre»" (vacío si no es una serie identificada). */
        val episodeLine: String get() {
            if (series.isBlank() || (season == 0 && episode == 0 && episodeTitle.isBlank())) return ""
            return buildString {
                append(series)
                if (season > 0) append(" · Temporada ").append(season)
                if (episode > 0) append(" · Capítulo ").append(episode)
                if (episodeTitle.isNotBlank()) append(" · «").append(episodeTitle).append("»")
                if (!sure) append("  (probable)")
            }
        }
    }

    /**
     * 3 fotos seguidas + lo que dice la guía → la IA dice qué es y hasta 5 capítulos posibles;
     * de TMDB se trae el nombre y el resumen REAL de esos capítulos y la IA elige cuál coincide.
     * Si no está segura, no inventa: muestra las opciones.
     */
    suspend fun identify(player: VideoPlayer, channelName: String, prog: String, desc: String, episode: String = ""): Result<What> {
        if (whatUsed() >= WHAT_MAX) return Result.failure(Exception("Ya se usaron las $WHAT_MAX consultas de hoy en este equipo. Se renuevan a la medianoche."))
        // Fotos: ahora, a los 1,5 s y a los 3 s (la escena cambia y da más pistas)
        val shots = ArrayList<String>()
        repeat(3) { k ->
            if (k > 0) kotlinx.coroutines.delay(1500)
            withContext(Dispatchers.Default) { player.snapshotJpeg(512, 65) }?.let { shots += Base64.getEncoder().encodeToString(it) }
        }
        if (shots.isEmpty()) return Result.failure(Exception("No pude tomar la imagen del canal. Prueba cuando se esté viendo."))
        fun post(path: String, body: JSONObject): JSONObject {
            val req = Request.Builder().url("${CloudSync.SERVER}$path").post(body.toString().toRequestBody("application/json".toMediaType())).build()
            return CloudSync.ai.newCall(req).execute().use { r ->
                val o = JSONObject(r.body?.string().orEmpty().ifBlank { "{}" })
                if (!r.isSuccessful || !o.optBoolean("ok")) throw Exception("La IA no está disponible en este momento. Prueba en un rato.")
                o
            }
        }
        return withContext(Dispatchers.IO) {
            runCatching {
                val o = post("/v1/ai/what2", JSONObject().put("n", channelName.take(80)).put("prog", prog.take(120))
                    .put("desc", desc.take(400)).put("ep", episode.take(60)).put("imgs", org.json.JSONArray(shots)).put("audio", ""))
                val f = o.optJSONArray("facts")
                val facts = (0 until (f?.length() ?: 0)).map { f!!.optString(it) }.filter { it.isNotBlank() }
                val base = What(o.optString("title"), o.optString("text"), facts, o.optString("series"))
                // Otro equipo ya lo identificó en este canal hace un momento
                o.optJSONObject("picked")?.let { pk ->
                    return@runCatching base.copy(season = pk.optInt("season"), episode = pk.optInt("episode"),
                        episodeTitle = pk.optString("name"), sure = pk.optString("confidence") == "alta")
                }
                val ca = o.optJSONArray("candidates")
                val cands = (0 until (ca?.length() ?: 0)).mapNotNull { ca!!.optJSONObject(it) }
                    .map { it.optInt("season") to it.optInt("episode") }.filter { it.first > 0 && it.second > 0 }.distinct()
                if (base.series.isBlank() || cands.isEmpty()) return@runCatching base
                // Nombre y resumen reales de cada candidato (TMDB)
                val info = cands.map { (s, e) -> Triple(s, e, com.jox3.tvdesktop.data.Tmdb.episodeInfo(base.series, s, e)) }.filter { it.third != null }
                fun label(t: Triple<Int, Int, Pair<String, String>?>) = "T${t.first} C${t.second}" + (t.third?.first?.takeIf { it.isNotBlank() }?.let { " «$it»" } ?: "")
                if (info.isEmpty()) {
                    val (s, e) = cands.first()
                    return@runCatching base.copy(season = s, episode = e, sure = o.optBoolean("fromGuide"))
                }
                if (o.optBoolean("fromGuide")) {
                    val t = info.first()
                    return@runCatching base.copy(season = t.first, episode = t.second, episodeTitle = t.third!!.first, sure = true)
                }
                val pick = runCatching {
                    post("/v1/ai/pick", JSONObject().put("series", base.series).put("transcript", o.optString("transcript"))
                        .put("scene", base.text).put("n", channelName.take(80)).put("prog", prog.take(120))
                        .put("result", JSONObject().put("title", base.title).put("text", base.text).put("facts", org.json.JSONArray(facts)))
                        .put("cands", org.json.JSONArray(info.map { t ->
                            JSONObject().put("s", t.first).put("e", t.second).put("name", t.third!!.first).put("overview", t.third!!.second.take(600))
                        })))
                }.getOrNull()
                val i = pick?.optInt("i", -1) ?: -1
                val conf = pick?.optString("confidence").orEmpty()
                if (i in info.indices && conf != "baja") {
                    val t = info[i]
                    base.copy(season = t.first, episode = t.second, episodeTitle = t.third!!.first, sure = conf == "alta",
                        why = pick?.optString("why").orEmpty())
                } else base.copy(alternatives = info.take(3).map { label(it) })
            }.recoverCatching { e ->
                com.jox3.tvdesktop.core.Log.w("¿Qué estoy viendo?: ${e.javaClass.simpleName}: ${e.message}")
                throw when {
                    e.message?.startsWith("La IA") == true -> e
                    e is java.net.SocketTimeoutException || e is java.io.InterruptedIOException ->
                        Exception("La IA tardó demasiado en responder. Prueba de nuevo en un momento.")
                    e is java.net.UnknownHostException || e is java.net.ConnectException -> Exception("Sin conexión con la IA. Revisa el internet.")
                    else -> Exception("La IA respondió algo que no se entendió. Prueba de nuevo.")
                }
            }
                .onSuccess { countWhat() }
        }
    }
}
