package com.jox3.iptvexo.tv.data

import android.content.Context
import android.content.SharedPreferences
import com.jox3.iptvexo.NetClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer

/**
 * Logos automáticos: si el servidor IPTV no trae el logo de un canal, se busca por el nombre en
 * la base pública de iptv-org (la carga el servidor de la app). Lo encontrado (y lo que no) se
 * guarda en el equipo: un canal no se busca dos veces seguidas.
 */
object ChannelLogos {
    private var prefs: SharedPreferences? = null
    private val mem = HashMap<String, String>()   // clave → enlace ("" = no hay)

    private const val OK_TTL = 30L * 86_400_000L
    private const val MISS_TTL = 3L * 86_400_000L

    fun init(ctx: Context) { prefs = ctx.applicationContext.getSharedPreferences("jox3_logos", Context.MODE_PRIVATE) }

    private val DROP = setOf("hd", "fhd", "uhd", "sd", "4k", "8k", "hevc", "h264", "h265", "hq", "lq", "fullhd", "1080p", "720p",
        "1080", "720", "480p", "60fps", "50fps", "fps", "backup", "alt", "lat", "latino", "tv")

    /** Igual que key() en server/sync/tools/logos.py: "ARGENTINA: TYC SPORTS #2 • HD" → "tycsports2". */
    fun key(name: String): String {
        var s = Normalizer.normalize(name.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
        s = s.replace(Regex("\\[[^\\]]*\\]|\\([^)]*\\)"), " ")
        val parts = s.split(Regex("[:|]")).filter { Regex("[a-z0-9]").containsMatchIn(it) }
        if (parts.isNotEmpty()) s = parts.last()
        s = s.replace("&", " and ").replace("+", " plus ")
        val toks = Regex("[a-z0-9]+").findAll(s).map { it.value }.toList()
        val kept = toks.filter { it !in DROP }
        return (kept.ifEmpty { toks }).joinToString("").take(60)
    }

    /** "tycsports2" → "tycsports" (si no hay logo del 2, sirve el del canal principal). */
    private fun base(k: String) = k.trimEnd { it.isDigit() }.takeIf { it.length >= 3 && it != k }

    private fun cached(k: String): String? {
        mem[k]?.let { return it }
        val raw = prefs?.getString(k, null) ?: return null
        val url = raw.substringBefore('|'); val ts = raw.substringAfter('|').toLongOrNull() ?: 0
        val ttl = if (url.isEmpty()) MISS_TTL else OK_TTL
        if (System.currentTimeMillis() - ts > ttl) return null
        mem[k] = url
        return url
    }

    /** Logo ya conocido para este nombre (sin consultar a internet); "" si no hay. */
    fun known(name: String): String {
        val k = key(name)
        return cached(k)?.ifEmpty { null } ?: base(k)?.let { cached(it) }.orEmpty()
    }

    /** Los canales sin logo reciben el que se encuentre (consulta al servidor de la app lo que falte, máx. 2,5 s). */
    suspend fun fill(list: List<Channel>): List<Channel> {
        if (prefs == null || list.none { it.logo.isBlank() }) return list
        val need = list.filter { it.logo.isBlank() }.map { key(it.name) }.filter { it.length >= 2 }
        val ask = need.flatMap { listOfNotNull(it, base(it)) }.distinct().filter { cached(it) == null }
        if (ask.isNotEmpty()) withTimeoutOrNull(2_500) { fetch(ask) }
        return list.map { c -> if (c.logo.isBlank()) known(c.name).takeIf { it.isNotEmpty() }?.let { c.copy(logo = it) } ?: c else c }
    }

    private suspend fun fetch(keys: List<String>) = withContext(Dispatchers.IO) {
        keys.chunked(300).forEach { part ->
            runCatching {
                val body = JSONObject().put("k", JSONArray(part)).toString()
                val req = Request.Builder().url("${CloudSync.SERVER}/v1/logos").post(body.toRequestBody("application/json".toMediaType())).build()
                NetClient.api().newCall(req).execute().use { r ->
                    if (!r.isSuccessful) return@runCatching
                    val o = JSONObject(r.body?.string().orEmpty()).optJSONObject("logos") ?: JSONObject()
                    val now = System.currentTimeMillis()
                    val ed = prefs?.edit()
                    part.forEach { k ->
                        val url = o.optString(k, "")
                        mem[k] = url
                        ed?.putString(k, "$url|$now")
                    }
                    ed?.apply()
                }
            }
        }
    }
}
