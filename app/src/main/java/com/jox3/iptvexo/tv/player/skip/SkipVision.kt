package com.jox3.iptvexo.tv.player.skip

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.util.Log
import com.jox3.iptvexo.tv.data.CloudSync
import com.jox3.iptvexo.tv.player.FrameWatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * Los "ojos" del saltar intro: cuando el audio no alcanza (primer capítulo de una serie, intros que
 * cambian, créditos con música distinta), la IA mira capturas del capítulo.
 *
 * - Intro: mientras se ven los primeros minutos se guarda una foto chica cada 4 s. Si al terminar ese
 *   tramo el audio no reconoció la intro, se manda una "hoja de contacto" (fotos numeradas) y la IA dice
 *   de qué foto a qué foto va. Con eso se crea la plantilla de audio: desde el siguiente capítulo la
 *   intro se reconoce al sonar, sin gastar IA.
 * - Créditos: en el último tramo, fotos cada 4 s; si se ven como créditos (fondo oscuro con letras), o
 *   cada ~100 s, se pregunta en qué foto empiezan. Se ofrece "Siguiente episodio" en ese mismo momento.
 *
 * Todo lo que se aprende se comparte (servidor de la app): un capítulo ya visto por alguien no gasta más.
 */
class SkipVision(context: Context, private val skip: SkipDetector) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val prefs = app.getSharedPreferences("jox3_skipai", Context.MODE_PRIVATE)

    private class Shot(val ms: Long, val bmp: Bitmap)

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
    /** Se reportó "la intro está mal": preguntar a la IA cuando haya fotos hasta un poco después (ms del video). */
    private var fixAt = -1L
    /** Ya se preguntó a los 4 min (si no la encontró, se vuelve a preguntar al final de la ventana). */
    private var earlyDone = false
    private var lastPos = 0L

    init {
        skip.onIntroWrong = { ep -> if (ep == epId) { fixAt = lastPos + 30_000; introAsked = false } }
    }

    /** Cada medio segundo, desde el reproductor (hilo principal). */
    fun tick(ep: String?, seriesName: String, pos: Long, dur: Long, playing: Boolean) {
        if (ep != epId) reset(ep.orEmpty(), seriesName)
        if (ep == null || !playing || dur <= 0 || grabbing || asking || !skip.detectEnabled) return
        val st = skip.state
        if (st.epId != ep) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastGrab < STEP_MS) return
        val introWin = minOf(INTRO_WIN_MS, (dur * 0.4).toLong())
        val creditsFrom = dur - minOf(CREDITS_WIN_MS, (dur * 0.3).toLong())
        lastPos = pos
        val fixing = fixAt >= 0
        val needIntro = !introAsked && (fixing || (st.intro == null && !st.introOff && !asked(ep, "intro")))
        val needCredits = st.creditsAt <= 0 && !st.creditsOff && creditsCalls < MAX_CREDIT_CALLS && !asked(ep, "credits")
        val early = !earlyDone && pos >= minOf(EARLY_ASK_MS, introWin)
        val askIntroNow = needIntro && (pos >= introWin || early || (fixing && pos >= fixAt))
        when {
            askIntroNow -> {
                val first = !earlyDone && pos < introWin && !fixing
                earlyDone = true
                introAsked = true
                val shots = clean(introShots)
                if (shots.size >= 15 && shots.last().ms - shots.first().ms >= 60_000) askIntro(ep, shots, force = fixing, retry = first)
                else if (first) introAsked = false
                fixAt = -1
            }
            // Las fotos del comienzo se toman siempre (aunque ya se conozca la intro): si se reporta mal, la IA la corrige
            !introAsked && pos < introWin -> { lastGrab = now; grab(SMALL_W, SMALL_H) { introShots.add(Shot(pos, it)); trim(introShots, 160) } }
            needCredits && pos >= creditsFrom && pos < dur - 8_000 -> {
                lastGrab = now
                grab(CREDIT_W, CREDIT_H) { b ->
                    creditShots.add(Shot(pos, b)); trim(creditShots, 60)
                    darkRun = if (looksLikeCredits(b)) darkRun + 1 else 0
                    val fresh = creditShots.size - creditsAskedUpTo
                    if ((darkRun >= 2 && fresh >= 3) || fresh >= 25) askCredits(ep, dur)
                }
            }
        }
    }

    /** Se cambió de capítulo o se cerró el reproductor. */
    fun reset(ep: String = "", seriesName: String = "") {
        epId = ep; name = seriesName
        introShots.forEach { it.bmp.recycle() }; introShots.clear()
        creditShots.forEach { it.bmp.recycle() }; creditShots.clear()
        introAsked = false; creditsCalls = 0; creditsAskedUpTo = 0; darkRun = 0; lastGrab = 0L; fixAt = -1; earlyDone = false
    }

    private fun grab(w: Int, h: Int, then: (Bitmap) -> Unit) {
        grabbing = true
        val ep = epId
        scope.launch {
            val b = runCatching { FrameWatch.grabVod(w, h) }.getOrNull()
            grabbing = false
            if (b == null || ep != epId) { b?.recycle(); return@launch }
            // Media memoria: las fotos chicas no necesitan transparencia
            val small = b.copy(Bitmap.Config.RGB_565, false); b.recycle()
            if (small != null) then(small)
        }
    }

    private fun trim(l: ArrayList<Shot>, max: Int) { while (l.size > max) l.removeAt(0).bmp.recycle() }

    /** En orden de tiempo y sin repetidas (tras retroceder). */
    private fun clean(l: List<Shot>): List<Shot> = l.sortedBy { it.ms }.distinctBy { it.ms / 2_000 }

    /** Fondo oscuro con algo de letra clara: así se ven casi todos los créditos. */
    private fun looksLikeCredits(b: Bitmap): Boolean {
        val l = FrameWatch.luma(b)
        val dark = l.count { it < 45 }.toFloat() / l.size
        val bright = l.count { it > 170 }.toFloat() / l.size
        return dark >= 0.55f && bright in 0.003f..0.2f
    }

    private fun askIntro(ep: String, shots: List<Shot>, force: Boolean = false, retry: Boolean = false) {
        if (!takeQuota()) return
        asking = true
        val series = name
        scope.launch {
            val r = withContext(Dispatchers.Default) {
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
            if (end - start !in 12_000L..SkipDetector.MAX_INTRO_MS) return@launch
            Log.i("JOX3", "Saltos IA: intro ${start / 1000}–${end / 1000} s")
            skip.learnFromAi(ep, "intro", start, end, force)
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
            val r = withContext(Dispatchers.Default) { ask("credits", series, listOf(sheet(shots, 0, 5)), shots.size) }
            asking = false
            if (ep != epId) return@launch
            val at = r?.optInt("at", -1) ?: -1
            if (r?.optBoolean("sure") != true || at < 1 || at > shots.size) return@launch
            val start = shots[at - 1].ms
            // Por seguridad: los créditos nunca están antes del 60 % del capítulo
            if (start < dur * 0.6) return@launch
            markAsked(ep, "credits")
            Log.i("JOX3", "Saltos IA: créditos desde ${start / 1000} s")
            skip.learnFromAi(ep, "credits", start, dur)
        }
    }

    /** Hoja de contacto: las fotos en filas, cada una con su número (desde [first] + 1). */
    private fun sheet(shots: List<Shot>, first: Int, cols: Int): String {
        val w = shots[0].bmp.width; val h = shots[0].bmp.height
        val rows = (shots.size + cols - 1) / cols
        val out = Bitmap.createBitmap(w * cols, h * rows, Bitmap.Config.RGB_565)
        val c = Canvas(out)
        c.drawColor(Color.DKGRAY)
        val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = h * 0.2f; isFakeBoldText = true }
        val box = Paint().apply { color = Color.BLACK }
        shots.forEachIndexed { i, s ->
            val x = (i % cols) * w.toFloat(); val y = (i / cols) * h.toFloat()
            c.drawBitmap(s.bmp, x, y, null)
            val label = (first + i + 1).toString()
            c.drawRect(x, y, x + txt.measureText(label) + h * 0.12f, y + h * 0.26f, box)
            c.drawText(label, x + h * 0.06f, y + h * 0.21f, txt)
        }
        val bytes = ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.JPEG, 72, it) }.toByteArray()
        out.recycle()
        return android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
    }

    private fun ask(kind: String, series: String, sheets: List<String>, count: Int): JSONObject? = runCatching {
        val body = JSONObject().put("kind", kind).put("n", series.take(80)).put("count", count)
            .put("step", STEP_MS / 1000).put("imgs", JSONArray(sheets)).toString()
        val req = Request.Builder().url("${CloudSync.SERVER}/v1/ai/skip")
            .post(body.toRequestBody("application/json".toMediaType())).build()
        com.jox3.iptvexo.NetClient.api().newCall(req).execute().use { r ->
            if (!r.isSuccessful) null else JSONObject(r.body?.string().orEmpty()).takeIf { it.optBoolean("ok") }
        }
    }.onFailure { Log.w("JOX3", "Saltos IA: ${it.message}") }.getOrNull()

    // ── Cupo diario y capítulos ya preguntados ──

    private fun day(): Int {
        val now = System.currentTimeMillis()
        return ((now + java.util.TimeZone.getDefault().getOffset(now)) / 86_400_000L).toInt()
    }

    private fun takeQuota(): Boolean {
        val d = day()
        val n = if (prefs.getInt("day", -1) == d) prefs.getInt("n", 0) else 0
        if (n >= DAILY_MAX) return false
        prefs.edit().putInt("day", d).putInt("n", n + 1).apply()
        return true
    }

    private fun asked(ep: String, kind: String) = prefs.getStringSet("asked", emptySet())!!.contains("$kind|$ep")

    private fun markAsked(ep: String, kind: String) {
        val set = LinkedHashSet(prefs.getStringSet("asked", emptySet())!!)
        set.add("$kind|$ep")
        prefs.edit().putStringSet("asked", set.toList().takeLast(400).toSet()).apply()
    }

    companion object {
        const val STEP_MS = 4_000L
        const val INTRO_WIN_MS = 480_000L    // la IA busca la intro en los primeros 8 min
        const val CREDITS_WIN_MS = 360_000L  // y los créditos en los últimos 6 min
        const val MAX_CREDIT_CALLS = 4
        const val EARLY_ASK_MS = 240_000L    // primera pregunta por la intro a los 4 min
        const val DAILY_MAX = 40             // preguntas a la IA por equipo al día (intro + créditos)
        const val SMALL_W = 192; const val SMALL_H = 108
        const val CREDIT_W = 192; const val CREDIT_H = 108
    }
}
