package com.jox3.iptvexo.tv.data

import android.content.Context
import android.content.SharedPreferences
import com.jox3.iptvexo.NetClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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
    private val mem = java.util.concurrent.ConcurrentHashMap<String, String>()   // clave → enlace ("" = no hay); se usa desde varios hilos

    private const val OK_TTL = 30L * 86_400_000L
    private const val MISS_TTL = 3L * 86_400_000L

    fun init(ctx: Context) { prefs = ctx.applicationContext.getSharedPreferences("jox3_logos", Context.MODE_PRIVATE) }

    private val DROP = setOf("hd", "fhd", "uhd", "sd", "4k", "8k", "hevc", "h264", "h265", "hq", "lq", "fullhd", "1080p", "720p",
        "1080", "720", "480p", "60fps", "50fps", "fps", "backup", "alt", "lat", "latino", "tv")

    /** Igual que key() en server/sync/tools/logos.py: "ARGENTINA: TYC SPORTS #2 • HD" → "tycsports2". */
    // Compiladas una sola vez (antes se armaban por cada canal, miles de veces)
    private val RX_MARKS = Regex("\\p{Mn}+")
    private val RX_BRACKETS = Regex("\\[[^\\]]*\\]|\\([^)]*\\)")
    private val RX_SPLIT = Regex("[:|]")
    private val RX_ALNUM = Regex("[a-z0-9]")
    private val RX_TOKENS = Regex("[a-z0-9]+")

    fun key(name: String): String {
        var s = RX_MARKS.replace(Normalizer.normalize(name.lowercase(), Normalizer.Form.NFD), "")
        s = RX_BRACKETS.replace(s, " ")
        val parts = s.split(RX_SPLIT).filter { RX_ALNUM.containsMatchIn(it) }
        if (parts.isNotEmpty()) s = parts.last()
        s = s.replace("&", " and ").replace("+", " plus ")
        val toks = RX_TOKENS.findAll(s).map { it.value }.toList()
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

    /** Enlace del servidor → logo de reemplazo (si el del servidor no carga, la imagen usa este). */
    private val alt = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** El logo de reemplazo para un enlace que no cargó ("" si no hay). */
    fun altFor(url: String): String = if (url.isBlank()) "" else alt[url].orEmpty()

    /** Para una imagen que no cargó: el reemplazo de su enlace o, si no hay, el logo encontrado por el nombre. */
    fun altFor(url: String, title: String): String = altFor(url).ifEmpty { known(title) }

    /** Para favoritos y recientes guardados: su imagen (con reemplazo si se rompe) o el logo encontrado por nombre. */
    fun logoFor(image: String, name: String): String {
        if (image.isBlank()) return known(name)
        known(name).takeIf { it.isNotEmpty() && it != image }?.let { alt[image] = it }
        return image
    }

    /**
     * Los canales sin logo reciben el que se encuentre; los que traen uno quedan con un reemplazo
     * por si su enlace está roto (muchos servidores tienen logos que ya no cargan). Consulta al
     * servidor de la app lo que falte, máx. 2,5 s.
     */
    suspend fun fill(list: List<Channel>): List<Channel> = withContext(Dispatchers.Default) { fillNow(list) }

    private suspend fun fillNow(list: List<Channel>): List<Channel> {
        if (prefs == null || list.isEmpty()) return list
        val ask = missing(list.map { it.name })
        // Lo que no alcance en 2,5 s (listas enormes, como el catálogo completo) sigue en segundo plano
        if (ask.isNotEmpty() && withTimeoutOrNull(2_500) { fetch(ask) } == null) warm(list.map { it.name })
        return list.map { c ->
            val found = known(c.name)
            when {
                found.isEmpty() -> c
                c.logo.isBlank() -> c.copy(logo = found)
                else -> { if (found != c.logo) alt[c.logo] = found; c }
            }
        }
    }

    /**
     * Cliente para las imágenes: igual al de la app, pero se identifica ante Wikipedia/Wikimedia
     * (de ahí salen muchos logos y rechazan clientes sin nombre).
     */
    fun imageClient(base: okhttp3.OkHttpClient): okhttp3.OkHttpClient = base.newBuilder()
        .addInterceptor { chain ->
            val r = chain.request()
            if (r.url.host.endsWith("wikimedia.org") || r.url.host.endsWith("wikipedia.org"))
                chain.proceed(r.newBuilder().header("User-Agent", "JOX3TV/1.0 (https://github.com/JOX36/iptv-exo) okhttp").build())
            else chain.proceed(r)
        }
        .build()

    private fun missing(names: List<String>): List<String> =
        names.map { key(it) }.filter { it.length >= 2 }.flatMap { listOfNotNull(it, base(it)) }.distinct().filter { cached(it) == null }

    private val bg = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    /** Busca en segundo plano los logos de estos canales (p. ej. el catálogo guardado de la búsqueda). */
    fun warm(names: List<String>) {
        if (prefs == null) return
        bg.launch { val ask = missing(names); if (ask.isNotEmpty()) fetch(ask) }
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
