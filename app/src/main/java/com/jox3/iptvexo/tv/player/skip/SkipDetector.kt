package com.jox3.iptvexo.tv.player.skip

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.jox3.iptvexo.NetClient
import com.jox3.iptvexo.tv.data.Account
import com.jox3.iptvexo.tv.data.CloudSync
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors

/** Tiempos de un capítulo (ms del video). -1 = no se sabe; -2 = no tiene (o se reportó mal). */
data class EpSkip(val introStart: Long = -1, val introEnd: Long = -1, val creditsStart: Long = -1, val dur: Long = 0) {
    val hasIntro get() = introStart >= 0 && introEnd > introStart
    val hasCredits get() = creditsStart > 0
}

/** Lo que la interfaz necesita saber del capítulo que se está viendo. */
data class SkipState(
    val epId: String = "",
    val intro: LongRange? = null,
    val creditsAt: Long = -1,
    /** Para el panel de información: qué está pasando ("Aprendiendo…", "Intro detectada"…). */
    val note: String = "",
    /** Se reportó que estaba mal (o no tiene): no buscarla más. */
    val introOff: Boolean = false,
    val creditsOff: Boolean = false,
)

/**
 * Saltar intro y créditos de series, de forma automática.
 *
 * 1. Mientras se ve un capítulo, se saca la huella del audio que va sonando ([SkipTap]).
 * 2. Si otro capítulo de la misma temporada ya se escuchó (en este equipo o en cualquier otro
 *    que vea la misma serie, aunque sea en otro servidor IPTV), se comparan: el tramo que suena igual es la intro (al
 *    principio) o los créditos (al final). Ese tramo queda como "plantilla".
 * 3. Con una plantilla, en cada capítulo nuevo la intro se reconoce a los ~4 s de empezar y
 *    aparece "Saltar intro" hasta el segundo exacto donde termina. Igual con los créditos:
 *    aparece "Siguiente episodio".
 * 4. Las plantillas y huellas se guardan en el servidor de Cloudflare de la app y sirven para
 *    TODOS los que ven esa serie (se agrupan por el nombre de la serie). Los tiempos exactos de
 *    cada capítulo van por servidor IPTV (cada uno numera distinto sus capítulos), que se
 *    identifica con una huella del dominio, nunca con el usuario ni la contraseña. Un capítulo
 *    que ya vio alguien en ese servidor tiene el botón desde el segundo 0.
 */
class SkipDetector(context: Context) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "jox3-skip").apply { priority = Thread.MIN_PRIORITY } }
    private val store = SkipStore(app)

    /** Servidor actual (lo pone la interfaz). */
    @Volatile var account: Account? = null

    var state by mutableStateOf(SkipState()); private set

    /** Escuchar el audio para aprender (Ajustes). Lo ya aprendido se usa igual. */
    var detectEnabled: Boolean
        get() = store.prefs.getBoolean("detect", true)
        set(v) { store.prefs.edit().putBoolean("detect", v).apply() }
    /** Saltar la intro sin preguntar (Ajustes). */
    var autoSkip: Boolean
        get() = store.prefs.getBoolean("auto", false)
        set(v) { store.prefs.edit().putBoolean("auto", v).apply() }

    @Volatile private var gen = 0
    @Volatile private var listening = false
    @Volatile private var armed = false
    @Volatile private var durMs = 0L
    private var cur: Ep? = null   // solo se toca en el hilo [worker]
    private val fetchedAt = HashMap<String, Long>()   // ídem

    private class Ep(
        val gen: Int, val srv: String, val series: String, val season: Int, val id: String,
        /** Nombre de la serie "normalizado" (para usar lo aprendido en cualquier servidor). */
        val name: String,
    ) {
        val phases = Array(4) { Prints() }
        var latest = IntArray(4) { -1 }
        /** latest = el último cuadro producido (tras retroceder, vuelve atrás: es "lo que acaba de sonar"). */
        val fps: Array<Fingerprinter> = Array(4) { p -> Fingerprinter(p) { f, v -> phases[p].put(f, v); latest[p] = f } }
        var res = EpSkip()
        var templates: List<Tpl> = emptyList()
        var badIntro = false
        var badCredits = false
        var triedIntro = false
        var triedCredits = false
        /** Ya se afinaron los bordes de la intro comparando con otros capítulos. */
        var triedRefine = false
        var lastCheckFrame = -1
        var heard = false
        /** La intro se reconoció en vivo con una plantilla: se sigue afinando dónde termina. */
        var introLive = false
        /** La intro / los créditos vienen de TheIntroDB (exactos): no se tocan con lo que se oiga. */
        var external = false
        var introDirty = false
        /** Cuánto duran los créditos en otros capítulos (ms desde que empiezan hasta el final). */
        var tails: List<Long> = emptyList()
        var predictedCredits = -1L
        /** Intro anticipada: en los otros capítulos empezó siempre en el mismo segundo (no se guarda). */
        var predIntro: LongRange? = null
        /** Volumen del audio en tramos de 100 ms (para ajustar los bordes a los silencios). */
        var eSum = FloatArray(0)
        var eCnt = IntArray(0)
        var audioMs = -1.0
        /** Los tiempos vienen de AniSkip: se ajustan al audio, pero no se aprende de ese ajuste. */
        var hint = false
        var hintCredits = false
    }

    // ── Lo llama el reproductor ──

    /** Empieza un capítulo (o algo que no es capítulo: entonces no hace nada). */
    fun begin(epId: String?, seriesId: String?, season: Int, seriesName: String, allowListen: Boolean) {
        val g = ++gen
        armed = false
        durMs = 0
        val acc = account
        val ok = epId != null && !seriesId.isNullOrBlank() && acc != null
        listening = ok && allowListen && detectEnabled
        state = SkipState(epId.orEmpty())
        if (!ok) { worker.execute { if (gen == g) cur = null }; return }
        val srv = srvKey(acc!!.host)
        val name = normName(seriesName)
        // Tus otros servidores (lo aprendido allá sirve aquí: la intro suena igual)
        val mine = runCatching { com.jox3.iptvexo.tv.data.AccountStore(app).all().map { srvKey(it.host) } }.getOrDefault(emptyList())
            .filter { it != srv }.distinct().take(9)
        worker.execute {
            if (gen != g) return@execute
            val ep = Ep(g, srv, seriesId!!, season, epId!!, name)
            cur = ep
            ep.badIntro = store.isBad(srv, epId, "intro"); ep.badCredits = store.isBad(srv, epId, "credits")
            ep.res = store.result(srv, epId)
            ep.templates = allTemplates(srv, seriesId, name)
            ep.tails = store.tails(srv, seriesId)
            publish(ep, if (ep.res.hasIntro || ep.res.hasCredits) "Tiempos de este capítulo ya conocidos" else "")
            // Lo que saben los demás equipos de este servidor y de tus otros servidores (una vez cada 10 min por serie)
            val key = "$srv|$seriesId"
            val now = System.currentTimeMillis()
            val cloud = if (now - (fetchedAt[key] ?: 0L) > 600_000L) SkipCloud.fetch(srv, seriesId, name, mine)?.also { fetchedAt[key] = now } else null
            if (gen != g) return@execute
            if (cloud != null) {
                cloud.eps.forEach { (id, r) -> store.saveResult(srv, id, r, merge = true) }
                if (cloud.tpl.isNotEmpty()) store.saveTemplates(srv, seriesId, name, cloud.tpl)
                if (cloud.byName.isNotEmpty()) store.saveByName(name, cloud.byName)
                store.saveTails(srv, seriesId, cloud.eps.values.filter { it.hasCredits && it.dur > it.creditsStart }.map { it.dur - it.creditsStart })
                store.saveHeads(srv, seriesId, cloud.eps.filterKeys { it != epId }.values.filter { it.hasIntro }.map { it.introStart to it.introEnd })
                ep.res = store.result(srv, epId)
                ep.templates = allTemplates(srv, seriesId, name)
                ep.tails = store.tails(srv, seriesId)
            }
            // Si en los otros capítulos la intro empezó siempre en el mismo segundo, el botón sale desde ahí
            if (!ep.res.hasIntro && !ep.badIntro && ep.res.introStart != -2L) predictIntro(ep)
            run {
                publish(ep, when {
                    ep.predIntro != null && !ep.res.hasIntro -> "Intro anticipada por los otros capítulos"
                    ep.res.hasIntro || ep.res.hasCredits -> "Tiempos de este capítulo ya conocidos"
                    ep.templates.isNotEmpty() -> "Esta serie ya se conoce: la intro se reconoce al sonar"
                    else -> "Aprendiendo esta serie: se necesitan 2 capítulos vistos"
                })
            }
        }
    }

    /** Las de esta serie en este servidor primero; luego las de tus otros servidores (mismo nombre). */
    private fun allTemplates(srv: String, series: String, name: String): List<Tpl> =
        (store.templates(srv, series) + store.templatesByName(name)).distinctBy { it.kind + it.season + it.id }
            // Temporada donde la intro se aprendió mal: solo vale la plantilla que armó la IA
            .filter { it.kind != "intro" || !store.aiOnly(srv, series, it.season) || store.aiTpl(srv, series, it.season) == it.id }

    /** Cada medio segundo: posición y duración. */
    fun tick(durationMs: Long) { if (durationMs > 0) durMs = durationMs }

    /** Se cambió de capítulo o se cerró: terminar de analizar lo escuchado. */
    fun end() {
        val g = gen
        val d = durMs     // la duración de ESTE capítulo (begin() la borra para el siguiente)
        listening = false
        worker.execute {
            val ep = cur ?: return@execute
            if (ep.gen != g) return@execute
            runCatching { finishAnalysis(ep, d) }.onFailure { Log.w("JOX3", "Saltos: ${it.message}") }
            if (cur === ep) cur = null
        }
    }

    /** "Esto no era la intro / no eran los créditos": no se vuelve a mostrar en este capítulo. */
    fun reportWrong(kind: String) {
        val g = gen
        worker.execute {
            val ep = cur ?: return@execute
            if (ep.gen != g) return@execute
            store.markBad(ep.srv, ep.id, kind)
            if (kind == "intro") {
                ep.badIntro = true; ep.res = ep.res.copy(introStart = -2, introEnd = -2)
                // Lo aprendido estaba mal: se olvida en este equipo (antes seguía usándose en los siguientes capítulos)
                store.dropTemplates(ep.srv, ep.series, ep.name, "intro", ep.season)
                store.setAiOnly(ep.srv, ep.series, ep.season)
                ep.templates = allTemplates(ep.srv, ep.series, ep.name).filterNot { it.kind == "intro" && it.season == ep.season }
                ep.introLive = false; ep.introDirty = false
            }
            else { ep.badCredits = true; ep.res = ep.res.copy(creditsStart = -2) }
            store.saveResult(ep.srv, ep.id, ep.res, merge = false)
            publish(ep, if (kind == "intro") "Gracias: la IA buscará la intro correcta" else "Gracias: no se volverá a mostrar en este capítulo")
            if (kind == "intro") main.post { onIntroWrong(ep.id) }
            SkipCloud.push(ep.srv, ep.series, ep.season, ep.name, bad = listOf(ep.id to kind))
        }
    }

    /**
     * La IA vio en las capturas dónde está la intro o dónde empiezan los créditos de ESTE capítulo.
     * Se guarda (y se comparte) igual que si se hubiera aprendido comparando audio, y con el audio
     * de ese tramo se arma una plantilla: desde el próximo capítulo se reconoce al sonar, sin la IA.
     */
    /**
     * Tiempos exactos de TheIntroDB para este capítulo. Mandan sobre lo aprendido con el audio
     * (salvo que el usuario haya dicho que estaba mal), y se comparten como cualquier resultado.
     */
    fun applyExternal(epId: String, introStart: Long, introEnd: Long, creditsStart: Long, exact: Boolean = true) {
        val g = gen
        worker.execute {
            val ep = cur ?: return@execute
            if (ep.gen != g || ep.id != epId) return@execute
            runCatching {
                var r = ep.res
                if (introStart >= 0 && introEnd > introStart && !ep.badIntro) r = r.copy(introStart = introStart, introEnd = introEnd)
                if (creditsStart > 0 && !ep.badCredits) r = r.copy(creditsStart = creditsStart)
                if (r == ep.res) return@runCatching
                ep.res = r.copy(dur = durMs)
                ep.predIntro = null; ep.introLive = false
                if (exact) { ep.external = true; ep.introDirty = false }
                else {
                    // AniSkip: la copia que se marcó puede durar unos segundos distinto. Se ajusta a los
                    // cortes del audio al escucharla y se afina comparando con otros capítulos
                    ep.hint = true; ep.introDirty = ep.res.hasIntro; ep.hintCredits = ep.res.hasCredits
                }
                store.saveResult(ep.srv, ep.id, ep.res, merge = false)
                saveAndShare(ep, listOf(ep.id to ep.res), emptyList())
                publish(ep, if (exact) "Intro y créditos exactos (TheIntroDB)" else "Intro y créditos del anime (AniSkip)")
            }.onFailure { Log.w("JOX3", "TheIntroDB: ${it.message}") }
        }
    }

    /** "La intro está mal": la interfaz pide a la IA que la busque con las fotos ya tomadas. */
    var onIntroWrong: (String) -> Unit = {}

    fun learnFromAi(epId: String, kind: String, startMs: Long, endMs: Long, force: Boolean = false) {
        val g = gen
        worker.execute {
            val ep = cur ?: return@execute
            if (ep.gen != g || ep.id != epId) return@execute
            runCatching {
                val tpls = ArrayList<Tpl>()
                if (kind == "intro") {
                    if (!force && (ep.res.hasIntro || ep.badIntro)) return@runCatching
                    if (force) { ep.badIntro = false; store.clearBad(ep.srv, ep.id, "intro"); store.saveResult(ep.srv, ep.id, EpSkip(dur = durMs), merge = false) }
                    // La IA ve fotos cada 4 s: los bordes se ajustan al silencio más cercano
                    ep.res = ep.res.copy(introStart = snapStart(ep, startMs, 3_000), introEnd = snapEnd(ep, endMs, 3_000), dur = durMs)
                    ep.predIntro = null
                    // La de la IA manda: se quitan las de esta temporada que hubiera
                    store.dropTemplates(ep.srv, ep.series, ep.name, "intro", ep.season)
                    // Plantilla con 1,5 s menos por cada lado (las fotos son cada pocos segundos: así no se pasa)
                    aiTemplate(ep, "intro", startMs + 1_500, endMs - 1_500, MIN_LEN_MS - 4_000)?.let {
                        tpls += it
                        if (store.aiOnly(ep.srv, ep.series, ep.season)) store.setAiTpl(ep.srv, ep.series, ep.season, it.id)
                    }
                } else {
                    if (ep.res.hasCredits || ep.badCredits) return@runCatching
                    // La IA ve fotos cada 4 s: el comienzo se ajusta al corte de audio más cercano
                    ep.res = ep.res.copy(creditsStart = snapCredits(ep, startMs, 4_000) ?: startMs, dur = durMs)
                    val heardUntil = AudioPrint.msOf(ep.latest[0])
                    aiTemplate(ep, "credits", startMs + 2_000, minOf(endMs, heardUntil, startMs + 90_000), 20_000)?.let { tpls += it }
                }
                if (tpls.isNotEmpty()) {
                    store.saveTemplates(ep.srv, ep.series, ep.name, tpls)
                    ep.templates = allTemplates(ep.srv, ep.series, ep.name)
                }
                saveAndShare(ep, listOf(ep.id to ep.res), tpls)
                publish(ep, if (kind == "intro") "La IA reconoció la intro: desde el próximo capítulo sale sola"
                    else "La IA reconoció los créditos")
            }.onFailure { Log.w("JOX3", "Saltos IA: ${it.message}") }
        }
    }

    /** La huella del audio de un tramo ya escuchado (null si no se oyó bien o es muy corto). */
    private fun aiTemplate(ep: Ep, kind: String, fromMs: Long, toMs: Long, minMs: Long): Tpl? {
        if (!ep.heard || toMs - fromMs < minMs) return null
        val a = AudioPrint.frameOf(fromMs); val b = AudioPrint.frameOf(toMs)
        if (ep.phases[0].coverage(a, b) < 0.85f) return null
        val fp = ep.phases[0].slice(a, b)
        return if (fp.size > SkipMatch.W) Tpl(kind, ep.season, fp) else null
    }

    // ── Audio (lo llama SkipTap desde el hilo de audio: tiene que ser rápido) ──

    fun onAudio(@Suppress("UNUSED_PARAMETER") rate: Int, startMs: Double, samples: FloatArray, n: Int) {
        if (!listening) return
        if (!armed) { if (startMs < 0) return; armed = true }
        val g = gen
        worker.execute { feed(g, startMs, samples, n, rate) }
    }

    fun onAudioReset() { /* el próximo pedazo trae su tiempo (salto) */ }

    private fun feed(g: Int, startMs: Double, s: FloatArray, n: Int, rate: Int = 0) {
        val ep = cur ?: return
        if (ep.gen != g) return
        ep.heard = true
        // Volumen por tramos de 100 ms (los silencios marcan dónde empieza y termina la intro)
        if (rate > 0) {
            if (startMs >= 0) ep.audioMs = startMs
            if (ep.audioMs >= 0) {
                // Las muestras llegan ya convertidas a AudioPrint.SR (el "rate" es el del video, no el de estas muestras)
                val step = 1000.0 / AudioPrint.SR
                var t = ep.audioMs
                for (i in 0 until n) {
                    val b = (t / 100).toInt()
                    if (b >= 0 && b < 200_000) {
                        if (b >= ep.eSum.size) { val nn = maxOf(b + 1, ep.eSum.size * 2, 4096); ep.eSum = ep.eSum.copyOf(nn); ep.eCnt = ep.eCnt.copyOf(nn) }
                        val v = s[i]; ep.eSum[b] += v * v; ep.eCnt[b]++
                    }
                    t += step
                }
                ep.audioMs = t
            }
        }
        if (startMs >= 0) ep.fps.forEach { it.start(startMs) }
        for (i in 0 until n) { val v = s[i]; for (f in ep.fps) f.feed(v) }
        // Revisar cada ~1 s de audio
        val lf = ep.latest[0]
        if (kotlin.math.abs(lf - ep.lastCheckFrame) >= 11) {
            ep.lastCheckFrame = lf
            runCatching { check(ep) }.onFailure { Log.w("JOX3", "Saltos: ${it.message}") }
        }
    }

    // ── Análisis (hilo worker) ──

    private fun introWindowMs(d: Long = durMs): Long = if (d > 0) minOf(INTRO_WIN_MS, (d * 0.4).toLong()) else INTRO_WIN_MS
    private fun creditsWindowMs(d: Long = durMs): Long = if (d > 0) minOf(CREDITS_WIN_MS, (d * 0.3).toLong()) else CREDITS_WIN_MS

    private fun check(ep: Ep) {
        val nowMs = AudioPrint.msOf(ep.latest[0])
        // 1) Ubicar una intro / créditos conocidos en lo que va sonando
        if (!ep.res.hasIntro && ep.res.introStart != -2L && !ep.badIntro && nowMs < introWindowMs() + 240_000) {
            locate(ep, "intro")?.let { (start, end) ->
                if (end > nowMs && end - start in MIN_LEN_MS..MAX_INTRO_MS) {
                    val (sa, ea) = store.edgeAdj(ep.srv, ep.series, ep.season)
                    ep.res = ep.res.copy(introStart = start + sa, introEnd = end + ea, dur = durMs)
                    ep.predIntro = null
                    ep.introLive = true; ep.introDirty = true
                    store.saveResult(ep.srv, ep.id, ep.res, merge = true)
                    publish(ep, "Intro reconocida")
                }
            }
        } else if (!ep.external && ep.introLive && ep.res.hasIntro && nowMs in ep.res.introStart..ep.res.introEnd + 25_000) {
            // Seguir escuchando durante la intro: si tiene una parte que cambia de largo (Los Simpson),
            // al reconocer el final se corrige dónde termina exactamente
            locate(ep, "intro")?.let { (_, end) ->
                val endA = end + store.edgeAdj(ep.srv, ep.series, ep.season).second
                if (endA > nowMs && kotlin.math.abs(endA - ep.res.introEnd) > 700 && endA - ep.res.introStart in MIN_LEN_MS..MAX_INTRO_MS) {
                    ep.res = ep.res.copy(introEnd = endA)
                    ep.introDirty = true
                    store.saveResult(ep.srv, ep.id, ep.res, merge = true)
                    publish(ep, "Intro reconocida")
                }
            }
        }
        if (ep.introDirty && ep.res.hasIntro && nowMs > ep.res.introEnd + 25_000) {
            ep.introDirty = false
            val s0 = ep.res.introStart; val e0 = ep.res.introEnd
            val ns = snapStart(ep, s0); val ne = snapEnd(ep, e0)
            if (ns != s0 || ne != e0) {
                ep.res = ep.res.copy(introStart = ns, introEnd = ne)
                store.saveResult(ep.srv, ep.id, ep.res, merge = false)
                // Lo que hubo que mover, para que en los próximos capítulos ya salga ajustado
                if (!ep.hint) store.addEdgeAdj(ep.srv, ep.series, ep.season, ns - s0, ne - e0)
                publish(ep, "Intro ajustada a los silencios del audio")
            }
            store.saveHeads(ep.srv, ep.series, listOf(ep.res.introStart to ep.res.introEnd))
            SkipCloud.push(ep.srv, ep.series, ep.season, ep.name, results = listOf(ep.id to ep.res))
        }
        // La anticipada no se confirmó con el audio (y la serie tiene plantilla): se quita
        ep.predIntro?.let { p ->
            if (!ep.res.hasIntro && ep.templates.any { it.kind == "intro" } && nowMs > p.first + 12_000) {
                ep.predIntro = null; publish(ep, "")
            }
        }
        val d = durMs
        // Créditos de AniSkip: ya sonaron unos segundos, se ajustan al corte de audio más cercano
        if (ep.hintCredits && ep.res.hasCredits && nowMs > ep.res.creditsStart + 4_000) {
            ep.hintCredits = false
            snapCredits(ep, ep.res.creditsStart, 3_000)?.takeIf { it != ep.res.creditsStart }?.let { c ->
                ep.res = ep.res.copy(creditsStart = c)
                store.saveResult(ep.srv, ep.id, ep.res, merge = false)
                SkipCloud.push(ep.srv, ep.series, ep.season, ep.name, results = listOf(ep.id to ep.res))
                publish(ep, "Créditos ajustados al corte del audio")
            }
        }
        // Créditos anticipados: si en otros capítulos duran lo mismo hasta el final (±2 s), se ofrece el
        // siguiente episodio a esa altura aunque su música no se reconozca
        if (d > 0 && ep.predictedCredits < 0 && !ep.res.hasCredits && ep.res.creditsStart != -2L && !ep.badCredits && ep.tails.size >= 2) {
            predictTail(ep.tails)?.let { tail ->
                ep.predictedCredits = d - tail
                publish(ep, "Créditos anticipados por los otros capítulos")
            }
        }
        if (d > 0 && !ep.res.hasCredits && ep.res.creditsStart != -2L && !ep.badCredits && nowMs >= d - creditsWindowMs()) {
            locate(ep, "credits")?.let { (start, _) ->
                if (start > d - creditsWindowMs() - 30_000 && start < d - 5_000) {
                    // Lo aprendido de esta temporada y luego el corte de audio más cercano
                    val adj = start + store.creditsAdj(ep.srv, ep.series, ep.season)
                    val snap = snapCredits(ep, adj, 3_000)
                    if (snap != null) store.addCreditsAdj(ep.srv, ep.series, ep.season, snap - start)
                    ep.res = ep.res.copy(creditsStart = snap ?: adj, dur = d)
                    saveAndShare(ep, listOf(ep.id to ep.res))
                    publish(ep, "Créditos reconocidos")
                }
            }
        }
        // 2) Ya se escuchó toda la ventana de la intro: comparar con otros capítulos
        if (!ep.triedIntro && !ep.res.hasIntro && !ep.badIntro && nowMs >= introWindowMs()) {
            ep.triedIntro = true
            analyzeIntro(ep)
        }
        // 3) La intro ya se conoce (por la IA o la plantilla): afinar sus bordes al segundo con el audio
        // (apenas pasa la intro: no hace falta esperar al final de la ventana de 10 min)
        if (!ep.triedRefine && !ep.external && ep.res.hasIntro && !ep.badIntro && nowMs >= minOf(introWindowMs(), ep.res.introEnd + 35_000)) {
            ep.triedRefine = true
            refineIntro(ep)
        }
    }

    /** Busca los últimos ~4 s en las plantillas; devuelve (inicio, fin) en ms del video. */
    private fun locate(ep: Ep, kind: String): Pair<Long, Long>? {
        val tpls = ep.templates.filter { it.kind == kind }.sortedBy { if (it.season == ep.season) 0 else 1 }
        if (tpls.isEmpty()) return null
        var best: Triple<Double, Long, Long>? = null
        for (t in tpls) for (p in 0 until 4) {
            val lf = ep.latest[p]
            if (lf < SkipMatch.K) continue
            val q = ep.phases[p].slice(lf - SkipMatch.K + 1, lf + 1)
            val r = SkipMatch.locate(t.fp, q) ?: continue
            if (best == null || r.second < best.first) {
                val startFrame = (lf - SkipMatch.K + 1 - r.first) + p / 4.0
                val startMs = (startFrame * AudioPrint.HOP_MS).toLong()
                best = Triple(r.second, startMs, startMs + (t.fp.size * AudioPrint.HOP_MS).toLong())
            }
        }
        return best?.let { it.second to it.third }
    }

    private fun analyzeIntro(ep: Ep, d: Long = durMs) {
        if (store.aiOnly(ep.srv, ep.series, ep.season)) return
        val win = AudioPrint.frames(introWindowMs(d))
        if (ep.phases[0].coverage(0, win) < 0.5f) return
        val mine = Array(4) { ep.phases[it].slice(0, win) }
        val others = candidates(ep, "intro")
        val found = bestPair(mine, others, AudioPrint.frames(MIN_LEN_MS), AudioPrint.frames(MAX_INTRO_MS))
        if (found == null) {
            sharePrint(ep, "intro", 0, mine[0], d)
            publish(ep, "Aprendiendo esta serie: falta otro capítulo para comparar")
            return
        }
        val (seg, p, other) = found
        val myStart = ((seg.aStart + p / 4.0) * AudioPrint.HOP_MS).toLong()
        val myEnd = ((seg.aEnd + p / 4.0) * AudioPrint.HOP_MS).toLong()
        val oStart = AudioPrint.msOf(other.first + seg.bStart); val oEnd = AudioPrint.msOf(other.first + seg.bEnd)
        ep.res = ep.res.copy(introStart = myStart, introEnd = myEnd, dur = d)
        val otherRes = if (other.foreign) null else store.result(ep.srv, other.ep).copy(introStart = oStart, introEnd = oEnd)
        // La plantilla sale del capítulo con la intro más corta: si tiene una parte que cambia de largo,
        // el final que se calcula al reconocerla nunca se pasa (y al oír el final se corrige)
        val tpl = Tpl("intro", ep.season, shorter(mine[p], seg.aStart, seg.aEnd, other.fp, seg.bStart, seg.bEnd))
        store.saveTemplates(ep.srv, ep.series, ep.name, listOf(tpl))
        ep.templates = allTemplates(ep.srv, ep.series, ep.name)
        saveAndShare(ep, listOfNotNull(ep.id to ep.res, otherRes?.let { other.ep to it }), listOf(tpl))
        // Su huella también queda para comparar (más variedad = se aprende mejor)
        sharePrint(ep, "intro", 0, mine[0], d)
        publish(ep, "Intro aprendida: desde el próximo capítulo aparece «Saltar intro»")
    }

    /**
     * La IA ve fotos cada 4 s y a veces marca el comienzo tarde (cuando aparece el título, no cuando
     * empieza la canción). El audio es exacto: si en otro capítulo la misma música empieza antes (o
     * termina después), la intro se estira hasta ahí, nunca más de 90 s hacia atrás ni 30 s hacia
     * adelante, y solo si contiene casi toda la intro que ya se conocía. Con la plantilla nueva, el
     * botón sale ~4 s después de que empieza la intro.
     */
    private fun refineIntro(ep: Ep, d: Long = durMs) {
        val win = AudioPrint.frames(minOf(introWindowMs(d), ep.res.introEnd + 35_000))
        if (ep.phases[0].coverage(0, win) < 0.5f) return
        val mine = Array(4) { ep.phases[it].slice(0, win) }
        val others = candidates(ep, "intro")
        // Esta huella queda para afinar los próximos capítulos
        sharePrint(ep, "intro", 0, mine[0], d)
        val s0 = ep.res.introStart; val e0 = ep.res.introEnd
        // Cada capítulo por separado (uno raro, como el primero de la serie, no tapa a los demás): el tramo válido más largo
        var best: Triple<SkipMatch.Segment, Int, PrintRec>? = null
        for (o in others.take(4)) for (p in intArrayOf(0, 2)) {
            val seg = SkipMatch.common(mine[p], o.fp, AudioPrint.frames(MIN_LEN_MS), AudioPrint.frames(MAX_INTRO_MS)) ?: continue
            val ns = ((seg.aStart + p / 4.0) * AudioPrint.HOP_MS).toLong()
            val ne = ((seg.aEnd + p / 4.0) * AudioPrint.HOP_MS).toLong()
            val len = ne - ns
            val overlap = minOf(e0, ne) - maxOf(s0, ns)
            // El tramo común llega hasta donde se dejó de comparar: sigue más allá (es el mismo capítulo en otro servidor)
            val open = ne >= AudioPrint.msOf(win) - 2_000
            // Lo que suena igual en dos capítulos es la intro: puede estirarse hacia atrás (la IA marcó tarde el
            // comienzo) o acortarse (la IA se pasó del final), pero debe estar casi todo dentro de lo que se
            // sabía, medir al menos la mitad y no pasarse más de 10 s del final conocido
            val ok = !open && len in MIN_LEN_MS..MAX_INTRO_MS && ns >= s0 - 90_000 && ne <= e0 + 10_000 &&
                overlap >= len * 0.6 && len >= (e0 - s0) * 0.5
            if (ok && (best == null || seg.length > best!!.first.length)) best = Triple(seg, p, o)
            break
        }
        val (seg, p, other) = best ?: return
        val ns = ((seg.aStart + p / 4.0) * AudioPrint.HOP_MS).toLong()
        val ne = ((seg.aEnd + p / 4.0) * AudioPrint.HOP_MS).toLong()
        if (kotlin.math.abs(ns - s0) < 1_500 && kotlin.math.abs(ne - e0) < 1_500) return
        Log.i("JOX3", "Saltos: intro afinada ${s0 / 1000}–${e0 / 1000} → ${ns / 1000}–${ne / 1000} s")
        ep.res = ep.res.copy(introStart = snapStart(ep, ns), introEnd = snapEnd(ep, ne), dur = d)
        val tpl = Tpl("intro", ep.season, shorter(mine[p], seg.aStart, seg.aEnd, other.fp, seg.bStart, seg.bEnd))
        store.dropTemplates(ep.srv, ep.series, ep.name, "intro", ep.season)
        store.saveTemplates(ep.srv, ep.series, ep.name, listOf(tpl))
        if (store.aiOnly(ep.srv, ep.series, ep.season)) store.setAiTpl(ep.srv, ep.series, ep.season, tpl.id)
        ep.templates = allTemplates(ep.srv, ep.series, ep.name)
        saveAndShare(ep, listOf(ep.id to ep.res), listOf(tpl))
        // dropTemplates borró las huellas locales: se vuelve a guardar la de este capítulo
        sharePrint(ep, "intro", 0, mine[0], d)
        publish(ep, "Intro afinada al segundo con el audio")
    }

    private fun finishAnalysis(ep: Ep, d: Long) {
        if (ep.introDirty && ep.res.hasIntro) { ep.introDirty = false; SkipCloud.push(ep.srv, ep.series, ep.season, ep.name, results = listOf(ep.id to ep.res.copy(dur = d))) }
        if (!ep.heard || d <= 0) return
        val nowMs = AudioPrint.msOf(ep.latest[0])
        if (!ep.triedIntro && !ep.res.hasIntro && !ep.badIntro && nowMs >= introWindowMs(d)) { ep.triedIntro = true; analyzeIntro(ep, d) }
        if (!ep.triedRefine && !ep.external && ep.res.hasIntro && !ep.badIntro && nowMs >= minOf(introWindowMs(d), ep.res.introEnd + 35_000)) { ep.triedRefine = true; refineIntro(ep, d) }
        if (ep.triedCredits || ep.res.hasCredits || ep.badCredits || nowMs < d - 20_000) return
        ep.triedCredits = true
        val from = AudioPrint.frameOf(d - creditsWindowMs(d))
        val to = AudioPrint.frameOf(d)
        if (ep.phases[0].coverage(from, to) < 0.5f) return
        val mine = Array(4) { ep.phases[it].slice(from, to) }
        val others = candidates(ep, "credits")
        val found = bestPair(mine, others, AudioPrint.frames(MIN_LEN_MS), AudioPrint.frames(MAX_CREDITS_MS), latest = true)
            ?.takeIf { (seg, _, _) -> AudioPrint.msOf(from + seg.aEnd) >= d - 150_000 }
        if (found == null) { sharePrint(ep, "credits", from, mine[0], d); return }
        val (seg, p, other) = found
        val myStart = ((from + seg.aStart + p / 4.0) * AudioPrint.HOP_MS).toLong()
        val oStart = AudioPrint.msOf(other.first + seg.bStart)
        ep.res = ep.res.copy(creditsStart = snapCredits(ep, myStart, 3_000) ?: myStart, dur = d)
        val otherRes = if (other.foreign) null else store.result(ep.srv, other.ep).copy(creditsStart = oStart, dur = other.dur)
        val tpl = Tpl("credits", ep.season, shorter(mine[p], seg.aStart, seg.aEnd, other.fp, seg.bStart, seg.bEnd))
        store.saveTemplates(ep.srv, ep.series, ep.name, listOf(tpl))
        saveAndShare(ep, listOfNotNull(ep.id to ep.res, otherRes?.let { other.ep to it }), listOf(tpl))
        sharePrint(ep, "credits", from, mine[0], d)
    }

    private fun shorter(a: IntArray, aS: Int, aE: Int, b: IntArray, bS: Int, bE: Int): IntArray =
        if (aE - aS < bE - bS) a.copyOfRange(aS, aE) else b.copyOfRange(bS, bE)

    /** Huellas de otros capítulos de la temporada (este equipo + el servidor de la app). */
    private fun candidates(ep: Ep, kind: String): List<PrintRec> {
        val local = store.prints(ep.srv, ep.series, ep.season, kind)
        // De este servidor primero; luego la misma serie en otros servidores (de cualquier usuario)
        val cloud = SkipCloud.prints(ep.srv, ep.series, ep.season, kind, ep.name).orEmpty()
        return (local + cloud).filter { (it.foreign || it.ep != ep.id) && it.fp.size > SkipMatch.W }
            .distinctBy { (if (it.foreign) "f|" else "") + it.ep }.take(6)
    }

    /** El mejor tramo común con alguno de los capítulos (se prueban los 4 desfases de la grilla). */
    private fun bestPair(mine: Array<IntArray>, others: List<PrintRec>, minL: Int, maxL: Int, latest: Boolean = false): Triple<SkipMatch.Segment, Int, PrintRec>? {
        // Comparar cuesta (~n×m): se prueba la grilla normal y la desfasada medio cuadro (cubre el peor
        // caso), y al primer capítulo que coincide con un tramo claro (≥ 20 s) se para.
        var best: Triple<SkipMatch.Segment, Int, PrintRec>? = null
        for (o in others.take(3)) {
            for (p in intArrayOf(0, 2)) {
                val s = SkipMatch.common(mine[p], o.fp, minL, maxL, latest) ?: continue
                val prev = best
                if (prev == null || s.length > prev.first.length) best = Triple(s, p, o)
                break
            }
            if ((best?.first?.length ?: 0) >= AudioPrint.frames(20_000)) break
        }
        return best
    }

    private fun sharePrint(ep: Ep, kind: String, first: Int, fp: IntArray, d: Long) {
        val rec = PrintRec(ep.id, kind, ep.season, first, fp, d)
        store.savePrint(ep.srv, ep.series, rec)
        SkipCloud.push(ep.srv, ep.series, ep.season, ep.name, prints = listOf(rec))
    }

    /** En los otros capítulos la intro empezó casi en el mismo segundo (±2 s): se anticipa aquí. */
    private fun predictIntro(ep: Ep) {
        val h = store.heads(ep.srv, ep.series).filter { it.first in 0..INTRO_WIN_MS && it.second - it.first in MIN_LEN_MS..MAX_INTRO_MS }
        if (h.size < 2) return
        // El grupo más grande de capítulos que coinciden (±2 s); los viejos aprendidos mal quedan fuera
        val near = h.map { c -> h.filter { kotlin.math.abs(it.first - c.first) <= 2_000 } }.maxByOrNull { it.size } ?: return
        val enough = if (h.size <= 3) near.size >= 2 && near.size == h.size else near.size >= 3 && near.size >= h.size * 0.4
        if (!enough) return
        val s = near.map { it.first }.sorted()[near.size / 2]
        val len = near.map { it.second - it.first }.sorted()[near.size / 2]
        ep.predIntro = s..(s + len)
    }

    /** Volumen (dB) del tramo de 100 ms, o null si no se oyó. */
    private fun db(ep: Ep, b: Int): Float? {
        if (b < 0 || b >= ep.eCnt.size || ep.eCnt[b] < 50) return null
        return (10 * kotlin.math.log10((ep.eSum[b] / ep.eCnt[b]).toDouble() + 1e-10)).toFloat()
    }

    /** Silencio más marcado cerca del borde: la lista de tramos con su volumen, si se oyó casi todo. */
    private fun quiet(ep: Ep, fromMs: Long, toMs: Long): List<Pair<Int, Float>>? {
        val a = (fromMs / 100).toInt(); val b = (toMs / 100).toInt()
        val v = (a..b).mapNotNull { i -> db(ep, i)?.let { i to it } }
        if (v.size < (b - a + 1) * 0.8) return null
        val med = v.map { it.second }.sorted()[v.size / 2]
        val min = v.minOf { it.second }
        // Un silencio de verdad: bastante más bajo que lo de alrededor
        if (!(min <= med - 12f || min <= -45f)) return null
        return v.filter { it.second <= min + 3f }
    }

    /** El final de la intro, movido al comienzo del silencio más cercano (como mucho [win] ms). */
    private fun snapEnd(ep: Ep, end: Long, win: Long = 2_000): Long {
        if (end <= 0) return end
        val q = quiet(ep, end - win, end + 1_000) ?: return end
        return q.minByOrNull { kotlin.math.abs(it.first * 100L - end) }!!.first * 100L
    }

    /** El comienzo de la intro, movido al final del silencio más cercano (como mucho [win] ms). */
    private fun snapStart(ep: Ep, start: Long, win: Long = 1_500): Long {
        if (start <= 0) return start
        val q = quiet(ep, (start - win).coerceAtLeast(0), start + 1_000) ?: return start
        return q.minByOrNull { kotlin.math.abs(it.first * 100L + 100 - start) }!!.first * 100L + 100
    }

    /**
     * Comienzo de los créditos en el corte de audio más cercano (null si no hay uno claro).
     * Se busca sobre todo antes: la plantilla puede empezar unos segundos tarde, pero no se
     * mira más de 1 s después para no cortar la última escena.
     */
    private fun snapCredits(ep: Ep, start: Long, win: Long): Long? {
        if (start <= 0) return null
        val q = quiet(ep, (start - win).coerceAtLeast(0), start + 1_000) ?: return null
        return q.minByOrNull { kotlin.math.abs(it.first * 100L + 100 - start) }!!.first * 100L + 100
    }

    /** Cuánto duran los créditos hasta el final en el grupo más grande de capítulos que coinciden (±2 s). */
    private fun predictTail(tails: List<Long>): Long? {
        if (tails.size < 2) return null
        val near = tails.map { c -> tails.filter { kotlin.math.abs(it - c) <= 2_000 } }.maxByOrNull { it.size } ?: return null
        val enough = if (tails.size <= 3) near.size >= 2 && near.size == tails.size else near.size >= 3 && near.size >= tails.size * 0.4
        return if (enough) near.sorted()[near.size / 2] else null
    }

    private fun saveAndShare(ep: Ep, results: List<Pair<String, EpSkip>>, tpls: List<Tpl> = emptyList()) {
        results.forEach { (id, r) -> store.saveResult(ep.srv, id, r, merge = true) }
        // Cuánto duran los créditos (para estimarlos en capítulos donde no se reconozcan)
        store.saveTails(ep.srv, ep.series, results.map { it.second }.filter { it.hasCredits && it.dur > it.creditsStart }.map { it.dur - it.creditsStart })
        store.saveHeads(ep.srv, ep.series, results.map { it.second }.filter { it.hasIntro }.map { it.introStart to it.introEnd })
        SkipCloud.push(ep.srv, ep.series, ep.season, ep.name, results = results, tpls = tpls)
    }

    private fun publish(ep: Ep, note: String) {
        val r = ep.res
        val s = SkipState(
            epId = ep.id,
            intro = when {
                ep.badIntro -> null
                r.hasIntro -> r.introStart..r.introEnd
                else -> ep.predIntro
            },
            creditsAt = when {
                ep.badCredits -> -1
                r.hasCredits -> r.creditsStart
                else -> ep.predictedCredits
            },
            note = note,
            introOff = ep.badIntro || r.introStart == -2L,
            creditsOff = ep.badCredits || r.creditsStart == -2L || ep.predictedCredits > 0,
        )
        val g = ep.gen
        main.post { if (gen == g) state = s }
    }

    companion object {
        const val INTRO_WIN_MS = 600_000L      // la intro se busca en los primeros 10 min
        const val CREDITS_WIN_MS = 360_000L    // los créditos, en los últimos 6 min
        const val MIN_LEN_MS = 15_000L         // menos de 15 s no es una intro (logos, cortinillas)
        const val MAX_INTRO_MS = 200_000L
        const val MAX_CREDITS_MS = 360_000L

        private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("jox3_skip", Context.MODE_PRIVATE)
        /** Ajustes (también se cambian desde el reproductor). */
        fun autoSkip(ctx: Context) = prefs(ctx).getBoolean("auto", false)
        fun setAutoSkip(ctx: Context, v: Boolean) { prefs(ctx).edit().putBoolean("auto", v).apply() }
        fun detect(ctx: Context) = prefs(ctx).getBoolean("detect", true)
        fun setDetect(ctx: Context, v: Boolean) { prefs(ctx).edit().putBoolean("detect", v).apply() }

        /**
         * Nombre de serie comparable entre servidores: "Los Simpson (1989) [LAT] 4K" y
         * "THE SIMPSONS" → "simpson". Sin tildes, años, etiquetas de idioma o calidad, artículos ni plurales.
         */
        fun normName(raw: String): String {
            var x = java.text.Normalizer.normalize(raw.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
            x = x.replace(Regex("\\[[^\\]]*\\]|\\([^)]*\\)|\\{[^}]*\\}"), " ")
            x = x.replace(Regex("^\\s*[a-z]{2,3}\\s*[:|]\\s*"), " ")     // "ES: ", "LAT | "
            x = x.replace(Regex("[^a-z0-9]+"), " ")
            val drop = setOf("the", "los", "las", "el", "la", "le", "les", "un", "una", "a", "4k", "uhd", "fhd", "hd", "sd", "hevc",
                "h264", "h265", "x264", "x265", "latino", "lat", "castellano", "cast", "espanol", "spanish", "sub", "subs",
                "subtitulado", "subtitulada", "dual", "vose", "multi", "temporada", "season", "serie", "series", "tv")
            return x.split(' ').filter { it.isNotBlank() && it !in drop && !Regex("(19|20)\\d\\d|s\\d{1,2}|t\\d{1,2}").matches(it) }
                .joinToString(" ") { if (it.length > 3 && it.endsWith("s")) it.dropLast(1) else it }.take(80)
        }

        /** Huella del servidor IPTV (lo que agrupa a quienes comparten tiempos). Nunca el usuario ni la clave. */
        fun srvKey(host: String): String {
            val h = host.trim().lowercase().removeSuffix("/").removePrefix("http://").removePrefix("https://")
            val d = MessageDigest.getInstance("SHA-256").digest("jox3skip|$h".toByteArray())
            return d.joinToString("") { "%02x".format(it) }.take(32)
        }
    }
}

/** Plantilla: la huella de la intro o de los créditos de una temporada. */
class Tpl(val kind: String, val season: Int, val fp: IntArray) {
    val id: String get() = MessageDigest.getInstance("SHA-1").digest(Prints.encode(fp).toByteArray()).take(6).joinToString("") { "%02x".format(it) }
}

/** Huella de la ventana de intro o de créditos de un capítulo (para compararla con otro). */
class PrintRec(
    val ep: String, val kind: String, val season: Int, val first: Int, val fp: IntArray, val dur: Long,
    /** De otro servidor (otro usuario): sirve para aprender, pero su capítulo no es de este servidor. */
    val foreign: Boolean = false,
)

/** Lo guardado en este equipo (para no depender de internet y responder al instante). */
internal class SkipStore(ctx: Context) {
    val prefs = ctx.getSharedPreferences("jox3_skip", Context.MODE_PRIVATE)
    private val dir = File(ctx.filesDir, "skip")

    fun result(srv: String, ep: String): EpSkip {
        val s = prefs.getString("r2|$srv|$ep", null) ?: return EpSkip()
        val p = s.split(",").map { it.toLongOrNull() ?: -1 }
        return EpSkip(p.getOrElse(0) { -1 }, p.getOrElse(1) { -1 }, p.getOrElse(2) { -1 }, p.getOrElse(3) { 0 })
    }

    fun saveResult(srv: String, ep: String, r: EpSkip, merge: Boolean) {
        val old = result(srv, ep)
        val n = if (merge) EpSkip(
            if (r.introStart != -1L) r.introStart else old.introStart,
            if (r.introEnd != -1L) r.introEnd else old.introEnd,
            if (r.creditsStart != -1L) r.creditsStart else old.creditsStart,
            if (r.dur > 0) r.dur else old.dur,
        ) else r
        // Lo que se reportó mal no lo pisa lo que llegue de otro lado
        val keep = n.copy(
            introStart = if (old.introStart == -2L && merge) -2 else n.introStart,
            introEnd = if (old.introEnd == -2L && merge) -2 else n.introEnd,
            creditsStart = if (old.creditsStart == -2L && merge) -2 else n.creditsStart,
        )
        prefs.edit().putString("r2|$srv|$ep", "${keep.introStart},${keep.introEnd},${keep.creditsStart},${keep.dur}").apply()
    }

    fun isBad(srv: String, ep: String, kind: String) = prefs.getBoolean("b|$srv|$ep|$kind", false)
    fun markBad(srv: String, ep: String, kind: String) { prefs.edit().putBoolean("b|$srv|$ep|$kind", true).apply() }

    // "2": versión del método (la 1 no unía las partes de intros como la de Los Simpson)
    private fun tplFile(srv: String, series: String) = File(printDir(srv, series), "plantillas2.json")
    private fun nameFile(name: String) = File(dir, "nombres2/" + sha1(name) + ".json")
    private fun sha1(x: String) = MessageDigest.getInstance("SHA-1").digest(x.toByteArray()).take(10).joinToString("") { "%02x".format(it) }

    private fun readTpls(f: File): List<Tpl> = runCatching {
        if (!f.exists()) return emptyList()
        val a = JSONArray(f.readText())
        (0 until a.length()).map { a.getJSONObject(it) }.map { Tpl(it.getString("k"), it.optInt("s"), Prints.decode(it.getString("fp"))) }
            .filter { it.fp.size >= SkipMatch.K }
    }.getOrDefault(emptyList())

    private fun writeTpls(f: File, list: List<Tpl>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("k", it.kind).put("s", it.season).put("fp", Prints.encode(it.fp))) }
        runCatching { f.apply { parentFile?.mkdirs() }.writeText(a.toString()) }
    }

    private fun merge(add: List<Tpl>, old: List<Tpl>) = (add + old).distinctBy { it.kind + it.season + it.id }
        .groupBy { it.kind + "|" + it.season }.values.flatMap { it.take(3) }

    /** Plantillas de tus otros servidores para una serie con el mismo nombre. */
    fun templatesByName(name: String): List<Tpl> = if (name.isBlank()) emptyList() else readTpls(nameFile(name))

    fun saveByName(name: String, add: List<Tpl>) { if (name.isNotBlank() && add.isNotEmpty()) writeTpls(nameFile(name), merge(add, templatesByName(name))) }

    /** Comienzo y fin de la intro en capítulos de la serie (los últimos 12), para anticiparla. */
    fun heads(srv: String, series: String): List<Pair<Long, Long>> =
        prefs.getString("hd|$srv|$series", "").orEmpty().split(",").mapNotNull { p ->
            val a = p.split(":"); a.getOrNull(0)?.toLongOrNull()?.let { s -> a.getOrNull(1)?.toLongOrNull()?.let { e -> s to e } }
        }

    fun saveHeads(srv: String, series: String, add: List<Pair<Long, Long>>) {
        val ok = add.filter { it.first >= 0 && it.second > it.first }
        if (ok.isEmpty()) return
        val all = (ok + heads(srv, series)).distinctBy { it.first / 500 to it.second / 500 }.take(20)
        prefs.edit().putString("hd|$srv|$series", all.joinToString(",") { "${it.first}:${it.second}" }).apply()
    }

    /** Cuánto se movieron comienzo y fin al ajustarlos a los silencios (mediana de los últimos 6). */
    fun edgeAdj(srv: String, series: String, season: Int): Pair<Long, Long> {
        val l = prefs.getString("ea|$srv|$series|$season", "").orEmpty().split(",").mapNotNull { p ->
            val a = p.split(":"); a.getOrNull(0)?.toLongOrNull()?.let { s -> a.getOrNull(1)?.toLongOrNull()?.let { e -> s to e } }
        }
        if (l.isEmpty()) return 0L to 0L
        val s = l.map { it.first }.sorted()[l.size / 2]; val e = l.map { it.second }.sorted()[l.size / 2]
        return s.coerceIn(-3_000, 3_000) to e.coerceIn(-3_000, 3_000)
    }

    fun addEdgeAdj(srv: String, series: String, season: Int, ds: Long, de: Long) {
        val cur = prefs.getString("ea|$srv|$series|$season", "").orEmpty().split(",").filter { it.isNotBlank() }
        prefs.edit().putString("ea|$srv|$series|$season", (listOf("$ds:$de") + cur).take(6).joinToString(",")).apply()
    }

    /** Cuánto se movió el comienzo de los créditos al ajustarlo al audio (mediana de los últimos 6, ±4 s). */
    fun creditsAdj(srv: String, series: String, season: Int): Long {
        val l = prefs.getString("ca|$srv|$series|$season", "").orEmpty().split(",").mapNotNull { it.toLongOrNull() }
        return if (l.isEmpty()) 0L else l.sorted()[l.size / 2].coerceIn(-4_000, 4_000)
    }

    fun addCreditsAdj(srv: String, series: String, season: Int, d: Long) {
        val cur = prefs.getString("ca|$srv|$series|$season", "").orEmpty().split(",").filter { it.isNotBlank() }
        prefs.edit().putString("ca|$srv|$series|$season", (listOf("$d") + cur).take(6).joinToString(",")).apply()
    }

    /** Duración de los créditos en capítulos de la serie (las últimas 12). */
    fun tails(srv: String, series: String): List<Long> =
        prefs.getString("tl|$srv|$series", "").orEmpty().split(",").mapNotNull { it.toLongOrNull() }

    fun saveTails(srv: String, series: String, add: List<Long>) {
        val ok = add.filter { it in 5_000L..400_000L }
        if (ok.isEmpty()) return
        prefs.edit().putString("tl|$srv|$series", (ok + tails(srv, series)).take(12).joinToString(",")).apply()
    }

    /** Se reportó mal: fuera las plantillas de ese tipo y temporada (de esta serie y por nombre). */
    fun dropTemplates(srv: String, series: String, name: String, kind: String, season: Int) {
        writeTpls(tplFile(srv, series), templates(srv, series).filterNot { it.kind == kind && it.season == season })
        if (name.isNotBlank()) writeTpls(nameFile(name), templatesByName(name).filterNot { it.kind == kind && it.season == season })
        // Y las huellas guardadas de esa temporada (de ahí salió lo que estaba mal)
        runCatching { printDir(srv, series).listFiles { f -> f.name.startsWith("${kind}_${season}_") }.orEmpty().forEach { it.delete() } }
    }

    /** En esta temporada la intro solo se aprende con la IA (comparar audio ya la aprendió mal). */
    fun aiOnly(srv: String, series: String, season: Int) = prefs.getBoolean("ai|$srv|$series|$season", false)
    fun setAiOnly(srv: String, series: String, season: Int) { prefs.edit().putBoolean("ai|$srv|$series|$season", true).apply() }
    fun aiTpl(srv: String, series: String, season: Int) = prefs.getString("at|$srv|$series|$season", "")
    fun setAiTpl(srv: String, series: String, season: Int, id: String) { prefs.edit().putString("at|$srv|$series|$season", id).apply() }
    fun clearBad(srv: String, ep: String, kind: String) { prefs.edit().remove("b|$srv|$ep|$kind").apply() }

    /** Plantillas de la serie (en un archivo: pueden pesar decenas de KB). */
    fun templates(srv: String, series: String): List<Tpl> = readTpls(tplFile(srv, series))

    /** Guarda las plantillas de la serie y también por nombre (para tus otros servidores). */
    fun saveTemplates(srv: String, series: String, name: String, add: List<Tpl>) {
        writeTpls(tplFile(srv, series), merge(add, templates(srv, series)))
        saveByName(name, add)
    }

    private fun printDir(srv: String, series: String) = File(dir, "$srv/${series.filter { it.isLetterOrDigit() }}")

    fun prints(srv: String, series: String, season: Int, kind: String): List<PrintRec> = runCatching {
        printDir(srv, series).listFiles { f -> f.name.startsWith("${kind}_${season}_") }.orEmpty()
            .sortedByDescending { it.lastModified() }.take(5).mapNotNull { f ->
                val o = JSONObject(f.readText())
                PrintRec(o.getString("ep"), kind, season, o.optInt("first"), Prints.decode(o.getString("fp")), o.optLong("dur"))
            }
    }.getOrDefault(emptyList())

    fun savePrint(srv: String, series: String, r: PrintRec) {
        runCatching {
            val d = printDir(srv, series).apply { mkdirs() }
            File(d, "${r.kind}_${r.season}_${r.ep.filter { it.isLetterOrDigit() }}.json").writeText(
                JSONObject().put("ep", r.ep).put("first", r.first).put("dur", r.dur).put("fp", Prints.encode(r.fp)).toString())
            // No guardar más de 6 por temporada y tipo
            d.listFiles { f -> f.name.startsWith("${r.kind}_${r.season}_") }.orEmpty()
                .sortedByDescending { it.lastModified() }.drop(6).forEach { it.delete() }
        }
    }
}

/** Servidor de la app (Cloudflare): tiempos y huellas compartidos por servidor IPTV. */
internal object SkipCloud {
    private val JSON = "application/json".toMediaType()
    private fun client() = NetClient.api()

    class Fetched(val eps: Map<String, EpSkip>, val tpl: List<Tpl>, val byName: List<Tpl>)

    private fun tplList(a: JSONArray?): List<Tpl> {
        if (a == null) return emptyList()
        return (0 until a.length()).map { a.getJSONObject(it) }.map { Tpl(it.getString("kind"), it.optInt("season"), Prints.decode(it.getString("fp"))) }
    }

    /** Tiempos y plantillas de esta serie; y por nombre, las de tus otros servidores ([also]). */
    fun fetch(srv: String, series: String, name: String, also: List<String>): Fetched? = runCatching {
        val q = "s=$srv&series=${enc(series)}" + (if (name.isNotBlank()) "&name=${enc(name)}&also=${also.joinToString(",")}" else "")
        val req = Request.Builder().url("${CloudSync.SERVER}/v2/skip?$q").build()
        client().newCall(req).execute().use { r ->
            if (!r.isSuccessful) return null
            val o = JSONObject(r.body?.string().orEmpty())
            val eps = HashMap<String, EpSkip>()
            o.optJSONArray("eps")?.let { a ->
                for (i in 0 until a.length()) {
                    val e = a.getJSONObject(i)
                    eps[e.getString("ep")] = EpSkip(e.optLong("is", -1), e.optLong("ie", -1), e.optLong("cs", -1), e.optLong("d", 0))
                }
            }
            Fetched(eps, tplList(o.optJSONArray("tpl")), tplList(o.optJSONArray("byName")))
        }
    }.getOrNull()

    fun prints(srv: String, series: String, season: Int, kind: String, name: String): List<PrintRec>? = runCatching {
        val req = Request.Builder().url("${CloudSync.SERVER}/v2/skip/prints?s=$srv&series=${enc(series)}&season=$season&kind=$kind&name=${enc(name)}").build()
        client().newCall(req).execute().use { r ->
            if (!r.isSuccessful) return null
            val a = JSONObject(r.body?.string().orEmpty()).optJSONArray("prints") ?: return emptyList()
            (0 until a.length()).map { a.getJSONObject(it) }.map {
                PrintRec(it.getString("ep"), kind, season, it.optInt("first"), Prints.decode(it.getString("fp")), it.optLong("d"), it.optBoolean("foreign"))
            }
        }
    }.getOrNull()

    fun push(
        srv: String, series: String, season: Int, name: String,
        results: List<Pair<String, EpSkip>> = emptyList(), tpls: List<Tpl> = emptyList(),
        prints: List<PrintRec> = emptyList(), bad: List<Pair<String, String>> = emptyList(),
    ) {
        runCatching {
            val body = JSONObject().put("s", srv).put("series", series).put("season", season).put("name", name)
            body.put("eps", JSONArray().apply {
                results.forEach { (id, r) ->
                    put(JSONObject().put("ep", id).put("is", r.introStart).put("ie", r.introEnd).put("cs", r.creditsStart).put("d", r.dur))
                }
            })
            body.put("tpl", JSONArray().apply { tpls.forEach { put(JSONObject().put("kind", it.kind).put("season", it.season).put("fp", Prints.encode(it.fp))) } })
            body.put("prints", JSONArray().apply {
                prints.forEach { put(JSONObject().put("ep", it.ep).put("kind", it.kind).put("first", it.first).put("d", it.dur).put("fp", Prints.encode(it.fp))) }
            })
            body.put("bad", JSONArray().apply { bad.forEach { (ep, k) -> put(JSONObject().put("ep", ep).put("kind", k)) } })
            val req = Request.Builder().url("${CloudSync.SERVER}/v2/skip").post(body.toString().toRequestBody(JSON)).build()
            client().newCall(req).execute().use { }
        }.onFailure { Log.w("JOX3", "Saltos: no se pudo compartir: ${it.message}") }
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
}
