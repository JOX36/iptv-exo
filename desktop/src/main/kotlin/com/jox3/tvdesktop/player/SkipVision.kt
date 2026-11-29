package com.jox3.tvdesktop.player

import com.jox3.tvdesktop.core.JsonPrefs
import com.jox3.tvdesktop.core.Log
import com.jox3.tvdesktop.core.Settings
import com.jox3.tvdesktop.data.CloudSync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.jetbrains.skia.Color
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Font
import org.jetbrains.skia.Image
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

/**
 * "Saltar intro" y "Siguiente episodio" aprendidos en el PC con la IA (igual que Android, #152–#157):
 * Gemini mira fotos chicas del capítulo.
 *
 * - Intro: mientras se ven los primeros minutos se guarda una foto chica cada 4 s. A los 4 min (y si
 *   no la encontró, al final de los primeros 8) se manda una "hoja de contacto" (fotos numeradas) y la
 *   IA dice de qué foto a qué foto va.
 * - Créditos: en el último tramo, fotos cada 4 s; si se ven como créditos (fondo oscuro con letras), o
 *   cada ~100 s, se pregunta en qué foto empiezan. "Siguiente episodio" sale en ese mismo momento.
 * - "La intro está mal": la IA vuelve a mirar el comienzo y la corrige.
 *
 * Lo aprendido se comparte (mismo servidor y formato que Android): un capítulo ya visto por alguien
 * no gasta más. Diferente a Android: sin audio, el PC no puede reconocer la intro de los capítulos
 * siguientes por la música, así que pregunta una vez por capítulo (máximo 40 al día).
 */
object SkipVision {
    const val STEP_MS = 4_000L
    private const val INTRO_WIN_MS = 480_000L
    private const val CREDITS_WIN_MS = 360_000L
    private const val MAX_CREDIT_CALLS = 4
    private const val EARLY_ASK_MS = 240_000L
    private const val DAILY_MAX = 40
    private const val MAX_INTRO_MS = 200_000L
    private const val W = 192
    private const val H = 108

    /** Que la IA aprenda la intro y los créditos (se cambia en el panel "Intro y créditos"). */
    var enabled: Boolean
        get() = Settings.bool("skip.ai", true)
        set(v) { Settings.put("skip.ai", v) }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val prefs = JsonPrefs("saltos-ia.json")

    private class Shot(val ms: Long, val img: Image)

    private var epId = ""
    private var name = ""
    private val introShots = ArrayList<Shot>()
    private val creditShots = ArrayList<Shot>()
    private var lastGrab = 0L
    private var grabbing = false
    private var asking = false
    private var introAsked = false
    private var creditsCalls = 0
    private var creditsAskedUpTo = 0
    private var darkRun = 0
    private var fixAt = -1L
    private var earlyDone = false
    private var lastPos = 0L

    init {
        Skips.onIntroWrong = { ep -> javax.swing.SwingUtilities.invokeLater { if (ep == epId) { fixAt = lastPos + 30_000; introAsked = false } } }
    }

    /** Cada medio segundo, desde el reproductor (hilo de la interfaz). [ep] null = no es un capítulo. */
    fun tick(player: VideoPlayer, ep: String?, seriesName: String, playing: Boolean) {
        if (ep != epId) reset(ep.orEmpty(), seriesName)
        val pos = player.timeMs; val dur = player.lengthMs
        if (ep == null || !playing || dur <= 0 || grabbing || asking || !enabled) return
        val st = Skips.state
        if (st.epId != ep) return
        val now = System.currentTimeMillis()
        if (now - lastGrab < STEP_MS) return
        val introWin = minOf(INTRO_WIN_MS, (dur * 0.4).toLong())
        val creditsFrom = dur - minOf(CREDITS_WIN_MS, (dur * 0.3).toLong())
        lastPos = pos
        val fixing = fixAt >= 0
        val needIntro = !introAsked && (fixing || (st.intro == null && !asked(ep, "intro")))
        val needCredits = st.creditsAt <= 0 && creditsCalls < MAX_CREDIT_CALLS && !asked(ep, "credits")
        val early = !earlyDone && pos >= minOf(EARLY_ASK_MS, introWin)
        val askIntroNow = needIntro && (pos >= introWin || early || (fixing && pos >= fixAt))
        when {
            askIntroNow -> {
                val first = !earlyDone && pos < introWin && !fixing
                earlyDone = true
                introAsked = true
                val shots = clean(introShots)
                if (shots.size >= 15 && shots.last().ms - shots.first().ms >= 60_000) askIntro(ep, dur, shots, force = fixing, retry = first)
                else if (first) introAsked = false
                fixAt = -1
            }
            // Las fotos del comienzo se toman siempre (aunque ya se conozca la intro): si se reporta mal, la IA la corrige
            !introAsked && pos < introWin -> { lastGrab = now; grab(player, pos) { introShots.add(it); trim(introShots, 160) } }
            needCredits && pos >= creditsFrom && pos < dur - 8_000 -> {
                lastGrab = now
                val credits = looksLikeCredits(player)
                grab(player, pos) { s ->
                    creditShots.add(s); trim(creditShots, 60)
                    darkRun = if (credits) darkRun + 1 else 0
                    val fresh = creditShots.size - creditsAskedUpTo
                    if ((darkRun >= 2 && fresh >= 3) || fresh >= 25) askCredits(ep, dur)
                }
            }
        }
    }

    /** Se cambió de capítulo o se cerró el reproductor. */
    fun reset(ep: String = "", seriesName: String = "") {
        epId = ep; name = seriesName
        introShots.forEach { it.img.close() }; introShots.clear()
        creditShots.forEach { it.img.close() }; creditShots.clear()
        introAsked = false; creditsCalls = 0; creditsAskedUpTo = 0; darkRun = 0; lastGrab = 0L; fixAt = -1; earlyDone = false
    }

    private fun grab(player: VideoPlayer, pos: Long, then: (Shot) -> Unit) {
        grabbing = true
        val ep = epId
        scope.launch {
            val img = withContext(Dispatchers.Default) { runCatching { player.snapshotSmall(W, H) }.getOrNull() }
            grabbing = false
            if (img == null) return@launch
            if (ep != epId) { img.close(); return@launch }
            then(Shot(pos, img))
        }
    }

    private fun trim(l: ArrayList<Shot>, max: Int) { while (l.size > max) l.removeAt(0).img.close() }

    /** En orden de tiempo y sin repetidas (tras retroceder). */
    private fun clean(l: List<Shot>): List<Shot> = l.sortedBy { it.ms }.distinctBy { it.ms / 2_000 }

    /** Fondo oscuro con algo de letra clara: así se ven casi todos los créditos. */
    private fun looksLikeCredits(player: VideoPlayer): Boolean {
        val l = player.lumaGrid(48, 27) ?: return false
        val dark = l.count { it < 45 }.toFloat() / l.size
        val bright = l.count { it > 170 }.toFloat() / l.size
        return dark >= 0.55f && bright in 0.003f..0.2f
    }

    private fun askIntro(ep: String, dur: Long, shots: List<Shot>, force: Boolean, retry: Boolean) {
        if (!takeQuota()) return
        asking = true
        val series = name
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                val sheets = shots.chunked(80).take(2).mapIndexed { i, c -> sheet(c, i * 80, 10) }
                ask("intro", series, sheets, shots.size)
            }
            asking = false
            if (ep != epId) return@launch
            val from = r?.optInt("from", -1) ?: -1
            val to = r?.optInt("to", -1) ?: -1
            // La intro llega hasta la última foto: puede seguir después (se pregunta otra vez más adelante)
            val cut = to == shots.size
            if (r?.optBoolean("sure") != true || from < 1 || to <= from || to > shots.size || cut) {
                if (retry) introAsked = false else markAsked(ep, "intro")
                return@launch
            }
            markAsked(ep, "intro")
            val start = (shots[from - 1].ms - 1_000).coerceAtLeast(0)
            val end = shots[to - 1].ms + 1_000
            if (end - start !in 12_000L..MAX_INTRO_MS) return@launch
            Log.i("Saltos IA: intro ${start / 1000}–${end / 1000} s")
            Skips.learnFromAi(ep, "intro", start, end, dur, force)
        }
    }

    private fun askCredits(ep: String, dur: Long) {
        val shots = clean(creditShots).takeLast(25)
        creditsAskedUpTo = creditShots.size
        darkRun = 0
        if (shots.size < 3 || !takeQuota()) return
        creditsCalls++
        asking = true
        val series = name
        scope.launch {
            val r = withContext(Dispatchers.IO) { ask("credits", series, listOf(sheet(shots, 0, 5)), shots.size) }
            asking = false
            if (ep != epId) return@launch
            val at = r?.optInt("at", -1) ?: -1
            if (r?.optBoolean("sure") != true || at < 1 || at > shots.size) return@launch
            val start = shots[at - 1].ms
            // Por seguridad: los créditos nunca están antes del 60 % del capítulo
            if (start < dur * 0.6) return@launch
            markAsked(ep, "credits")
            Log.i("Saltos IA: créditos desde ${start / 1000} s")
            Skips.learnFromAi(ep, "credits", start, dur, dur)
        }
    }

    /** Hoja de contacto: las fotos en filas, cada una con su número (desde [first] + 1). */
    private fun sheet(shots: List<Shot>, first: Int, cols: Int): String {
        val rows = (shots.size + cols - 1) / cols
        val surface = Surface.makeRasterN32Premul(W * cols, H * rows)
        val c = surface.canvas
        c.clear(Color.makeRGB(64, 64, 64))
        val font = Font(null, H * 0.2f).apply { isEmboldened = true }
        val txt = Paint().apply { color = Color.WHITE; isAntiAlias = true }
        val box = Paint().apply { color = Color.BLACK }
        shots.forEachIndexed { i, s ->
            val x = (i % cols) * W.toFloat(); val y = (i / cols) * H.toFloat()
            c.drawImageRect(s.img, Rect.makeXYWH(x, y, W.toFloat(), H.toFloat()))
            val label = (first + i + 1).toString()
            val tw = font.measureTextWidth(label)
            c.drawRect(Rect.makeXYWH(x, y, tw + H * 0.12f, H * 0.26f), box)
            c.drawString(label, x + H * 0.06f, y + H * 0.21f, font, txt)
        }
        val bytes = surface.makeImageSnapshot().encodeToData(EncodedImageFormat.JPEG, 72)?.bytes ?: ByteArray(0)
        surface.close()
        return Base64.getEncoder().encodeToString(bytes)
    }

    private fun ask(kind: String, series: String, sheets: List<String>, count: Int): JSONObject? = runCatching {
        val body = JSONObject().put("kind", kind).put("n", series.take(80)).put("count", count)
            .put("step", STEP_MS / 1000).put("imgs", JSONArray(sheets)).toString()
        val req = Request.Builder().url("${CloudSync.SERVER}/v1/ai/skip")
            .post(body.toRequestBody("application/json".toMediaType())).build()
        CloudSync.ai.newCall(req).execute().use { r ->
            if (!r.isSuccessful) null else JSONObject(r.body?.string().orEmpty()).takeIf { it.optBoolean("ok") }
        }
    }.onFailure { Log.w("Saltos IA: ${it.message}") }.getOrNull()

    // ── Cupo diario y capítulos ya preguntados ──

    private fun takeQuota(): Boolean {
        val d = FrameWatch.localDay()
        val n = if (prefs.int("day", -1) == d) prefs.int("n", 0) else 0
        if (n >= DAILY_MAX) return false
        prefs.put("day", d); prefs.put("n", n + 1)
        return true
    }

    private fun asked(ep: String, kind: String) = prefs.bool("a|$kind|$ep", false)

    private fun markAsked(ep: String, kind: String) {
        prefs.put("a|$kind|$ep", true)
        val old = prefs.keys().filter { it.startsWith("a|") }
        if (old.size > 400) prefs.removeAll(old.take(old.size - 400))
    }
}
