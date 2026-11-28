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
                CloudSync.http.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) return@runCatching null
                    val o = JSONObject(r.body?.string().orEmpty())
                    if (!o.optBoolean("ok")) null else o.optBoolean("bad") to o.optString("why")
                }
            }.getOrNull()
        }
    }
}
