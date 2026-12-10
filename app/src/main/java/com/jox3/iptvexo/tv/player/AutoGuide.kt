package com.jox3.iptvexo.tv.player

import android.content.Context
import android.graphics.Bitmap
import com.jox3.iptvexo.tv.data.CloudSync
import com.jox3.iptvexo.tv.data.Channel
import com.jox3.iptvexo.tv.data.ExternalEpg
import com.jox3.iptvexo.tv.data.Matches
import com.jox3.iptvexo.tv.data.TvRepo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * Guía automática: mientras ves un canal, la app revisa si su guía corresponde a lo que se ve y,
 * si no, busca la correcta y la aplica sola (como si la eligieras en "Elegir guía").
 *
 *  1. Sin IA: si el canal pasa un partido de "Partidos de hoy" y su guía no lo nombra, se busca
 *     la guía que esté dando ese partido.
 *  2. Con IA: una foto del canal + las guías parecidas con lo que dan ahora → la IA dice cuál es.
 *
 * Nunca toca un canal al que tú ya le elegiste la guía. Una revisión por canal cada 6 h y como
 * mucho 12 consultas de IA al día en el equipo.
 */
object AutoGuide {
    private const val PREFS = "auto_guide"
    private const val MAX_DAY = 12

    fun enabled(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("on", true)
    fun setEnabled(ctx: Context, on: Boolean) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("on", on).apply()

    private fun day() = java.util.Calendar.getInstance().let { it.get(java.util.Calendar.YEAR) * 1000 + it.get(java.util.Calendar.DAY_OF_YEAR) }

    /** Devuelve el aviso para mostrar ("Guía ajustada: …") o null si no cambió nada. */
    /**
     * Revisa la guía del canal. [force] = la pidió el usuario ("Pedir a la IA"): no mira límites
     * ni si ya hay guía elegida, y SIEMPRE devuelve un mensaje explicando qué pasó.
     */
    suspend fun check(ctx: Context, repo: TvRepo, ch: Channel, force: Boolean = false): String? {
        fun quiet(msg: String): String? = if (force) msg else null
        if (!force && !enabled(ctx)) return null
        if (!force && ExternalEpg.manualFor(ctx, ch.name).isNotEmpty()) return null   // ya la elegiste tú
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val k = "c_" + ch.name.lowercase().take(60)
        if (!force && System.currentTimeMillis() - p.getLong(k, 0) < 6 * 3600_000L) return null
        p.edit().putLong(k, System.currentTimeMillis()).apply()

        val nowMs = System.currentTimeMillis()
        val cur = runCatching { repo.epg(ch) }.getOrDefault(emptyList()).firstOrNull { nowMs in it.start until it.end }
        var choices = runCatching { repo.guideChoices(ch) }.getOrDefault(emptyList())
            .filter { it.key.isNotEmpty() && it.key != "none" && it.key != TvRepo.MORE_GUIDES && it.key != TvRepo.AI_GUIDE }
        // Pocas guías parecidas (ESPN en un TV box de 2 GB…): se busca también en las de otros países
        if ((choices.size < 2 || force) && !ExternalEpg.searchedMore(ch.name)) {
            kotlinx.coroutines.withTimeoutOrNull(150_000) {
                kotlinx.coroutines.suspendCancellableCoroutine<Int> { cont -> ExternalEpg.searchMore(ctx, ch.name) { n -> if (cont.isActive) cont.resumeWith(Result.success(n)) } }
            }
            choices = runCatching { repo.guideChoices(ch) }.getOrDefault(emptyList())
                .filter { it.key.isNotEmpty() && it.key != "none" && it.key != TvRepo.MORE_GUIDES && it.key != TvRepo.AI_GUIDE }
        }
        if (choices.isEmpty()) return quiet("No encontré guías con un nombre parecido a \"${ch.name}\" en ningún país.")

        // 1) Sin IA: el partido que pasa este canal
        Matches.onChannel(repo, ch)?.let { m ->
            val t = (cur?.title.orEmpty() + " " + cur?.episode.orEmpty()).lowercase()
            val names = t.contains(m.home.short.lowercase()) || t.contains(m.away.short.lowercase())
            if (!names) {
                val label = "${m.home.short} vs ${m.away.short}"
                choices.firstOrNull { it.match == label }?.let { c ->
                    repo.chooseGuide(ch, c.key)
                    return "Guía ajustada a lo que se ve: ${c.name}"
                }
            }
        }

        // 2) Con IA (con tope diario, salvo que la pidas tú)
        val d = day()
        val n = if (p.getInt("day", -1) == d) p.getInt("n", 0) else 0
        if (!force && n >= MAX_DAY) return null
        val cands = choices.filter { it.now.isNotBlank() }.take(20)
        if (cands.isEmpty()) return quiet("Hay ${choices.size} guías parecidas, pero ninguna tiene programa para esta hora.")
        val bmp = FrameWatch.grab(512, 288) ?: return quiet("No pude tomar una foto del canal (¿está cargando?). Prueba en unos segundos.")
        val b64 = withContext(Dispatchers.Default) {
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 65, out)
            bmp.recycle()
            android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
        }
        p.edit().putInt("day", d).putInt("n", n + 1).apply()
        val o = withContext(Dispatchers.IO) {
            runCatching {
                val g = JSONArray().apply { cands.forEach { put(JSONObject().put("name", it.name).put("now", it.now)) } }
                val body = JSONObject().put("n", ch.name.take(80)).put("cur", cur?.label.orEmpty().take(120)).put("g", g).put("img", b64).toString()
                val req = okhttp3.Request.Builder().url("${CloudSync.SERVER}/v1/ai/guide")
                    .post(body.toRequestBody("application/json".toMediaType())).build()
                com.jox3.iptvexo.NetClient.api().newCall(req).execute().use { r -> JSONObject(r.body?.string().orEmpty().ifBlank { "{}" }) }
            }.getOrNull()
        } ?: return quiet("No pude hablar con la IA (sin internet o el servidor no respondió).")
        if (!o.optBoolean("ok")) return quiet("La IA no está disponible ahora. Prueba más tarde.")
        val seen = o.optString("seen").takeIf { it.isNotBlank() }?.let { "La IA ve: $it. " }.orEmpty()
        val pick = o.optInt("pick", -1)
        if (pick !in cands.indices) return quiet(seen + "Ninguna de las ${cands.size} guías parecidas coincide con lo que se ve.")
        val c = cands[pick]
        if (!o.optBoolean("sure") && !force) return null
        if (c.now.equals(cur?.title, ignoreCase = true)) return quiet(seen + "La guía actual ya es la correcta.")
        repo.chooseGuide(ch, c.key)
        return seen + "Guía ajustada con IA: ${c.name}"
    }
}
