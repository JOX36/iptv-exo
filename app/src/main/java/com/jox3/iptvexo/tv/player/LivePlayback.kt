package com.jox3.iptvexo.tv.player

import android.content.Context
import com.jox3.iptvexo.PlayerSafety
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Rect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import com.jox3.iptvexo.NetClient
import com.jox3.iptvexo.tv.data.Channel
import com.jox3.iptvexo.tv.data.SavedItem
import com.jox3.iptvexo.tv.data.TvRepo
import kotlinx.coroutines.launch

/** Acceso al reproductor en vivo desde cualquier pantalla. */
val LocalLive = staticCompositionLocalOf<LivePlayback> { error("LivePlayback no disponible") }

/**
 * Reproductor de TV en vivo de la interfaz TV.
 *
 * Es UNO solo para la vista previa y la pantalla completa: el video que se ve
 * en pequeño simplemente se agranda, sin volver a conectar ni cargar el canal.
 * - OK sobre un canal → se reproduce en la vista previa.
 * - OK otra vez sobre el mismo canal → pantalla completa al instante.
 */
@OptIn(UnstableApi::class)
class LivePlayback(private val context: Context, private val repo: TvRepo) {

    private var exo: ExoPlayer? = null
    val player: ExoPlayer? get() = exo

    var current by mutableStateOf<Channel?>(null); private set
    var channels by mutableStateOf<List<Channel>>(emptyList()); private set
    var group by mutableStateOf(""); private set
    var fullscreen by mutableStateOf(false); private set
    /** Dónde está la ventanita de vista previa (la pone la pantalla En vivo). */
    var previewBounds by mutableStateOf<Rect?>(null)
    /** null = reproduciendo; texto = cargando / reconectando / error. */
    var status by mutableStateOf<String?>(null); private set
    var quality by mutableStateOf(""); private set
    // Formato de imagen: "Estirar" por defecto; lo que elija el usuario se recuerda
    // (es el mismo ajuste para en vivo, películas y series)
    private val resizePrefs = context.getSharedPreferences("jox3_player", Context.MODE_PRIVATE)
    private var resizeState by mutableIntStateOf(resizePrefs.getInt("resize_mode", AspectRatioFrameLayout.RESIZE_MODE_FILL))
    var resizeMode: Int
        get() = resizeState
        set(v) { resizeState = v; resizePrefs.edit().putInt("resize_mode", v).apply() }
    /** Sube cuando cambian las pistas de audio/subtítulos disponibles. */
    var tracksVersion by mutableIntStateOf(0); private set
    /** true mientras el video avanza: mantiene la pantalla encendida (sin protector de pantalla). */
    var playingNow by mutableStateOf(false); private set

    /** Lo pone la interfaz: guardar dónde estaba el foco antes de ir a pantalla completa. */
    var beforeFullscreen: () -> Unit = {}

    private val main = Handler(Looper.getMainLooper())
    private val retryRunnable = Runnable { load() }
    private var retries = 0
    // ── Formato del canal (traído de JOX3 Verifier) ──
    // Muchos servidores entregan HLS aunque la dirección diga .ts, o la cuenta solo
    // permite uno de los dos. Si un canal no abre por formato se prueban las otras
    // variantes y la que funcione se recuerda POR SERVIDOR: los demás canales de ese
    // servidor abren a la primera.
    private val formatPrefs = context.getSharedPreferences("jox3_player", Context.MODE_PRIVATE)
    /** 0 = formato preferido, 1 = la otra extensión, 2 = la dirección original leída a la fuerza con el otro tipo. */
    private var altStep = 0
    private var playingUrl = ""
    private var playingMime: String? = null
    private var startingMarked = false
    private var paused = false
    /** Ya se buscó otra señal en esta ronda de fallos (se rearma cuando una señal arranca). */
    private var exhausted = false

    // ── Respaldo automático (ver Failover) ──
    /** Señal de respaldo en uso (null = la del canal en este servidor). */
    var backup by mutableStateOf<Failover.Alt?>(null); private set
    /** Aviso corto arriba ("Ahora desde CNN FHD · servidor B"); se borra solo. */
    var notice by mutableStateOf<String?>(null); private set
    private val tried = HashSet<String>()
    private var switching = false
    private var switchedNow = false
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)
    private val clearNotice = Runnable { notice = null }
    // Se queda cargando más de 12 s (canal pegado): se busca otra señal
    private val stallRunnable = Runnable { if (status != null && current != null) failover("se quedó cargando") }

    /**
     * Canales 24/7: al pasar de un capítulo al siguiente, el servidor "reinicia el reloj" del
     * video (o cambia el formato). El reproductor se queda esperando un momento que no llega
     * y el canal se queda cargando hasta que la persona lo recarga. Si se pega después de haber
     * estado viéndose, a los 5 s se vuelve a abrir la MISMA señal sola (lo mismo que hacer
     * "Recargar"); si tampoco arranca, sigue el respaldo de siempre.
     */
    private var lastSoftReload = 0L
    private val reloadRunnable = Runnable {
        val now = android.os.SystemClock.elapsedRealtime()
        if (status != null && current != null && !paused && playingUrl.isNotEmpty() && now - lastSoftReload > 20_000) {
            lastSoftReload = now
            status = "Retomando el canal…"
            start(playingUrl, playingMime)
        }
    }

    /**
     * Pantalla encendida mientras se ve O mientras se intenta seguir viendo. Antes solo se
     * mantenía encendida reproduciendo: si el canal se quedaba cargando, el celular se
     * bloqueaba solo.
     */
    val keepAwake: Boolean get() = playingNow || (current != null && status != null && !gaveUp)
    private var gaveUp by mutableStateOf(false)

    // Medición para el puntaje de estabilidad (Stability)
    private var srcAcc: com.jox3.iptvexo.tv.data.Account? = null
    private var srcId = ""
    private var srcT0 = 0L
    private var srcReady = false
    // ── Vigilante de señal (FrameWatch): imagen negra o quieta con letrero de error ──
    private var watchJob: kotlinx.coroutines.Job? = null

    private fun startWatch() {
        watchJob?.cancel()
        val ch = current ?: return
        if (!Failover.enabled(context) || !FrameWatch.enabled(context)) return
        watchJob = scope.launch {
            var prev: IntArray? = null
            var blackFor = 0
            var stillFor = 0
            var asked = false
            while (true) {
                kotlinx.coroutines.delay(2000)
                if (current?.id != ch.id) return@launch
                val p = exo
                // Solo mientras se ve (no cargando, no en pausa)
                if (status != null || p == null || !p.isPlaying) { prev = null; blackFor = 0; stillFor = 0; continue }
                val bmp = FrameWatch.grab(32, 18) ?: continue
                val l = FrameWatch.luma(bmp)
                bmp.recycle()   // la miniatura no se guarda: se suelta ya (no espera al recolector)
                val avg = l.average()
                val diff = prev?.let { pv -> l.indices.sumOf { kotlin.math.abs(l[it] - pv[it]) }.toDouble() / l.size } ?: 99.0
                prev = l
                blackFor = if (avg < 14) blackFor + 2 else 0
                stillFor = if (diff < 1.2) stillFor + 2 else 0
                if (blackFor >= 16) { failover("se ve en negro"); return@launch }
                // Quieta 12 s: la IA mira una foto (una vez por canal)
                if (stillFor >= 12 && !asked) {
                    asked = true
                    val r = FrameWatch.isBroken(context, ch.name)
                    if (current?.id != ch.id) return@launch
                    if (r != null && r.first) { failover(r.second.ifBlank { "muestra un aviso de error" }.lowercase()); return@launch }
                }
            }
        }
    }

    /** El próximo [play] de este canal arranca en la señal [alt] (otro servidor u otra calidad). */
    fun preferSource(channelId: String, alt: Failover.Alt) { Failover.preset = channelId to alt }

    /** Dirección del canal: la de respaldo si se está usando una. */
    private fun sourceUrl(ch: Channel): String =
        backup?.let { XtreamApiCache.of(it.account).liveUrl(it.id) } ?: repo.api.liveUrl(ch.id)

    fun isPlaying(ch: Channel) = current?.id == ch.id && status == null

    /** Lo llama la interfaz antes de poner un canal (p. ej. cerrar la película que quedó en la ventanita). */
    var beforePlay: () -> Unit = {}

    /** Reproduce el canal (en la vista previa, o en pantalla completa si ya lo está). */
    fun play(ch: Channel, list: List<Channel>, groupName: String) {
        com.jox3.iptvexo.CrashReporter.crumb("En vivo: " + ch.name)
        main.removeCallbacks(zapRunnable); zapTarget = null
        gaveUp = false
        beforePlay()
        channels = list
        group = groupName
        if (current?.id == ch.id && exo?.playbackState != Player.STATE_IDLE) return
        current = ch
        retries = 0
        altStep = 0
        LiveAudio.clear()   // el audio guardado es de este canal
        tried.clear()
        switching = false
        // Siempre la mejor opción: si la última vez funcionó una señal de respaldo, se arranca en ella
        backup = Failover.preset?.takeIf { it.first == ch.id }?.second
            ?: Failover.external[ch.id]   // canal de otro servidor puesto desde aquí
            ?: if (Failover.enabled(context)) Failover.remembered(context, repo.api.account, ch) else null
        Failover.preset = null
        backup?.let { tried += it.key }
        if (!ch.id.startsWith("ext:")) repo.library.addRecentChannel(SavedItem("live", ch.id, ch.name, ch.logo, categoryId = ch.categoryId))
        // El vigilante lo probó hace poco y está caído: se pasa de una a otra copia (sin esperar el error)
        val src = backup?.let { it.account to it.id } ?: (repo.api.account to ch.id)
        if (Failover.enabled(context) && com.jox3.iptvexo.tv.data.WatchBook.isDead(src.first, src.second)) {
            srcAcc = null   // no se le baja puntaje al canal anterior
            tried += src.first.key + "|" + src.second
            failover("está caído (vigilante)")
            return
        }
        load()
    }

    /** Pasa a pantalla completa con el mismo video (sin recargar). */
    fun enterFullscreen() {
        if (current == null) return
        beforeFullscreen()
        fullscreen = true
    }

    /** Desde Inicio, Favoritos o Buscar: directo a pantalla completa. */
    fun playFullscreen(list: List<Channel>, index: Int, groupName: String) {
        val ch = list.getOrNull(index) ?: return
        play(ch, list, groupName)
        enterFullscreen()
    }

    fun exitFullscreen() { fullscreen = false }

    /**
     * Pasando canales con ▲▼ varias veces seguidas: se muestra cada canal (nombre, logo, guía)
     * pero solo se conecta al que se queda quieto. Así no se abre y cierra una conexión por
     * cada canal que se salta (el servidor no se satura y el canal final abre antes).
     */
    var zapTarget by mutableStateOf<Channel?>(null); private set
    private var lastZapAt = 0L
    private val zapRunnable = Runnable { zapTarget?.let { t -> zapTarget = null; play(t, channels, group) } }

    /** Canal siguiente (+1) o anterior (-1) de la lista actual. */
    fun zap(dir: Int) {
        val list = channels
        if (list.isEmpty()) return
        val now = android.os.SystemClock.elapsedRealtime()
        val rapid = now - lastZapAt < 700
        lastZapAt = now
        val i = list.indexOfFirst { it.id == (zapTarget ?: current)?.id }.coerceAtLeast(0)
        val target = list[(i + dir).mod(list.size)]
        main.removeCallbacks(zapRunnable)
        if (!rapid) { zapTarget = null; play(target, list, group); return }
        zapTarget = target
        main.postDelayed(zapRunnable, 400)
    }

    fun playIndex(i: Int) { channels.getOrNull(i)?.let { play(it, channels, group) } }

    fun reload() { gaveUp = false; retries = 0; altStep = 0; tried.clear(); backup?.let { tried += it.key }; load() }

    fun stop() {
        // Cerrar sin que la app se caiga no es un arranque fallido de FFmpeg
        if (startingMarked) { startingMarked = false; PlayerSafety.startedOk(context) }
        main.removeCallbacks(retryRunnable)
        main.removeCallbacks(stallRunnable)
        main.removeCallbacks(reloadRunnable)
        main.removeCallbacks(zapRunnable); zapTarget = null
        watchJob?.cancel()
        exo?.stop()
        exo?.clearMediaItems()
        current = null
        backup = null
        notice = null
        fullscreen = false
        status = null
        playingNow = false
        quality = ""
    }

    /** La app pasa a segundo plano (o se abre otra pantalla): se corta la conexión. */
    fun onPause() {
        paused = true
        main.removeCallbacks(retryRunnable)
        main.removeCallbacks(stallRunnable)
        main.removeCallbacks(reloadRunnable)
        watchJob?.cancel()
        exo?.stop()
    }

    fun onResume() {
        if (!paused) return
        paused = false
        if (current != null) load()
    }

    fun release() {
        stop()
        exo?.release()
        exo = null
    }

    // ── Interno ──

    private fun ensurePlayer(): ExoPlayer = exo ?: run {
        // Arranque seguro: si esto se cae, la próxima vez abre sin FFmpeg
        PlayerSafety.markStarting(context); startingMarked = true
        buildPlayer()
    }

    /** Colchón que crece cuando el canal se pega (ver [LiveCushion]). */
    // En TV Box de 2 GB el colchón máximo baja de 50 a 30 s: menos memoria y el canal igual aguanta cortes
    private val lowRam = runCatching {
        val am = context.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.totalMem < 3_000_000_000L
    }.getOrDefault(false)
    private val cushion = LiveCushion(DefaultLoadControl.Builder()
        .setBufferDurationsMs(if (lowRam) 12_000 else 15_000, if (lowRam) 30_000 else 50_000, 1_500, 3_000).build())

    private fun buildPlayer(): ExoPlayer = ExoPlayer.Builder(context)
        .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(NetClient.player())))
        .setRenderersFactory(
            // Con "oído" (LiveAudio): guarda los últimos segundos para "¿Qué estoy viendo?"
            LiveRenderersFactory(context)
                // FFmpeg (AC-3, DTS…) salvo que un arranque anterior se haya caído por su culpa
                .setExtensionRendererMode(
                    if (PlayerSafety.ffmpegAllowed(context)) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
                    else DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF
                )
                .setEnableDecoderFallback(true)
        )
        .setTrackSelector(androidx.media3.exoplayer.trackselection.DefaultTrackSelector(context).also { ts ->
            // Video por túnel (si está activado en Ajustes y el equipo lo permite; si no, Media3 lo ignora)
            ts.setParameters(ts.buildUponParameters().setTunnelingEnabled(com.jox3.iptvexo.tv.GoogleTv.tunnelEnabled(context)))
        })
        // Arranque rápido (1,5 s) y colchón amplio contra cortes; si el canal se pega, se agranda solo
        .setLoadControl(cushion)
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
            /* handleAudioFocus = */ true,
        )
        .setHandleAudioBecomingNoisy(true)
        .build()
        .also { p ->
            p.addListener(listener); exo = p
            // Para el reporte de memoria: qué decodificador y qué tamaño de video
            p.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
                override fun onVideoDecoderInitialized(e: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, name: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                    com.jox3.iptvexo.CrashReporter.video(name + " " + (p.videoFormat?.let { "${it.width}x${it.height} ${it.sampleMimeType.orEmpty().substringAfter('/')}" } ?: ""))
                }
            })
        }

    private fun fmtKey(url: String) = "fmt_" + (try { java.net.URI(url).host } catch (e: Exception) { null } ?: "")

    private fun swapFormat(url: String): String? = when {
        url.endsWith(".ts", true) -> url.dropLast(3) + ".m3u8"
        url.endsWith(".m3u8", true) -> url.dropLast(5) + ".ts"
        else -> null
    }

    private fun mimeFor(url: String): String? = when {
        url.endsWith(".m3u8", true) -> MimeTypes.APPLICATION_M3U8
        url.endsWith(".ts", true) -> MimeTypes.VIDEO_MP2T
        else -> null
    }

    /** Dirección y tipo según lo que ya funcionó en este servidor: "m3u8", "ts" o "ts-hls". */
    private fun preferred(url: String): Pair<String, String?> {
        val pref = formatPrefs.getString(fmtKey(url), null) ?: return url to mimeFor(url)
        val isTs = url.endsWith(".ts", true)
        return when {
            pref == "m3u8" && isTs -> (url.dropLast(3) + ".m3u8") to MimeTypes.APPLICATION_M3U8
            pref == "ts-hls" -> (if (isTs) url else url.dropLast(5) + ".ts") to MimeTypes.APPLICATION_M3U8
            pref == "ts" && url.endsWith(".m3u8", true) -> (url.dropLast(5) + ".ts") to MimeTypes.VIDEO_MP2T
            else -> url to mimeFor(url)
        }
    }

    private fun rememberFormat() {
        if (altStep == 0 || playingUrl.isEmpty()) return
        val fmt = when {
            playingUrl.endsWith(".m3u8", true) -> "m3u8"
            playingUrl.endsWith(".ts", true) && playingMime == MimeTypes.APPLICATION_M3U8 -> "ts-hls"
            playingUrl.endsWith(".ts", true) -> "ts"
            else -> return
        }
        formatPrefs.edit().putString(fmtKey(playingUrl), fmt).apply()
    }

    /**
     * true si se lanzó otro intento por un problema de formato. Orden: (1) la otra
     * extensión (.ts ↔ .m3u8); (2) la dirección original leída a la fuerza como HLS
     * (o TS): pasa cuando el servidor redirige el .ts a una lista .m3u8 de otra fuente.
     */
    private fun tryOtherFormat(error: PlaybackException): Boolean {
        val ch = current ?: return false
        if (altStep >= 2) return false
        val http = (error.cause as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode
        val formatProblem = error.errorCode in 3000..3999 || http == 403 || http == 404 || http == 406 || http == 415
        if (!formatProblem) return false
        val orig = sourceUrl(ch)
        val next: Pair<String, String?> = if (altStep == 0) {
            val alt = swapFormat(playingUrl) ?: return false
            alt to mimeFor(alt)
        } else {
            orig to (if (orig.endsWith(".ts", true)) MimeTypes.APPLICATION_M3U8 else MimeTypes.VIDEO_MP2T)
        }
        altStep++
        status = "Probando otro formato… ($altStep/2)"
        start(next.first, next.second)
        return true
    }

    private fun load() {
        val ch = current ?: return
        main.removeCallbacks(retryRunnable)
        status = if (retries == 0) "Cargando…" else "Reconectando ($retries/$MAX_RETRIES)…"
        altStep = 0
        val (u, mime) = preferred(sourceUrl(ch))
        start(u, mime)
    }

    /**
     * El canal falló: pasa a la siguiente señal del mismo canal (otra calidad u otro servidor).
     * Si no hay más, sigue con los reintentos normales.
     */
    private fun failover(why: String) {
        val ch = current ?: return
        if (switching) return
        if (!Failover.enabled(context)) { scheduleRetry(); return }
        switching = true
        watchJob?.cancel()
        main.removeCallbacks(retryRunnable)
        main.removeCallbacks(stallRunnable)
        // La señal que falló baja su puntaje
        srcAcc?.let { if (!srcReady) Stability.failed(context, it, srcId) else Stability.stalled(context, it, srcId) }
        srcAcc = null
        status = "${ch.name} $why · buscando otra señal…"
        scope.launch {
            val alts = runCatching { Failover.candidates(context, repo, ch, tried) }.getOrDefault(emptyList())
            switching = false
            if (current?.id != ch.id) return@launch   // ya cambió de canal
            val alt = alts.firstOrNull()
            if (alt == null) {
                // Sin más señales: los reintentos de siempre sobre la actual
                tried.clear(); backup?.let { tried += it.key }
                exhausted = true
                scheduleRetry(); return@launch
            }
            tried += alt.key
            // La señal original del canal también cuenta como probada
            tried += repo.api.account.key + "|" + ch.id
            backup = if (alt.account.key == repo.api.account.key && alt.id == ch.id) null else alt
            retries = 0
            switchedNow = true
            status = "Cambiando a ${Failover.label(context, repo.api.account, alt)}…"
            load()
        }
    }

    private fun start(url: String, mime: String?) {
        val ch = current ?: return
        val b = backup
        srcAcc = b?.account ?: repo.api.account
        srcId = b?.id ?: ch.id
        srcT0 = android.os.SystemClock.elapsedRealtime()
        srcReady = false
        cushion.reset(Stability.stallsPerStart(context, srcAcc!!, srcId), Stability.goodStarts(context, srcAcc!!, srcId) >= 3)
        playingUrl = url
        playingMime = mime
        quality = ""
        val item = MediaItem.Builder()
            .setUri(url)
            .setMediaId(ch.id)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(ch.name).setArtist(group).build())
            .apply { if (mime != null) setMimeType(mime) }
            .build()
        val p = ensurePlayer()
        p.setMediaItem(item)
        p.prepare()
        p.playWhenReady = !paused
    }

    private fun scheduleRetry() {
        // Al segundo fallo (y sin haber agotado las señales) se prueba otra señal del canal
        if (retries >= 1 && !switching && Failover.enabled(context) && current != null && tried.size < 12 && !exhausted) {
            exhausted = true   // una búsqueda por ronda de fallos; se rearma cuando una señal arranca
            failover("no responde"); return
        }
        if (retries >= MAX_RETRIES) {
            status = "No se pudo conectar con el canal. Pulsa Recargar para intentarlo de nuevo."
            gaveUp = true
            return
        }
        retries++
        status = "Reconectando ($retries/$MAX_RETRIES)…"
        main.removeCallbacks(retryRunnable)
        main.postDelayed(retryRunnable, minOf(1500L * retries, 8000L))
    }

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            when (state) {
                Player.STATE_READY -> {
                    status = null; retries = 0; gaveUp = false
                    exhausted = false
                    main.removeCallbacks(stallRunnable)
                    main.removeCallbacks(reloadRunnable)
                    startWatch()
                    srcAcc?.let { a ->
                        if (!srcReady) Stability.started(context, a, srcId, android.os.SystemClock.elapsedRealtime() - srcT0)
                        srcReady = true
                    }
                    if (switchedNow) {
                        switchedNow = false
                        val ch = current
                        val b = backup
                        if (ch != null) {
                            // Funcionó: se recuerda para arrancar ahí la próxima vez
                            if (b != null) Failover.remember(context, repo.api.account, ch, b) else Failover.forget(context, repo.api.account, ch)
                            notice = "Ahora desde " + (b?.let { Failover.label(context, repo.api.account, it) } ?: "la señal original")
                            main.removeCallbacks(clearNotice); main.postDelayed(clearNotice, 7000)
                        }
                    }
                    rememberFormat()
                    if (startingMarked) { startingMarked = false; PlayerSafety.startedOk(context) }
                }
                Player.STATE_BUFFERING -> {
                    // Se pegó después de haber arrancado: cuenta para el puntaje
                    if (srcReady && status == null) {
                        srcAcc?.let { Stability.stalled(context, it, srcId) }
                        cushion.stalled()
                    }
                    if (status == null) status = if (srcReady && cushion.cushionSec >= 6)
                        "Señal inestable: guardando ${cushion.cushionSec} s para que no se corte…" else "Cargando…"
                    main.removeCallbacks(stallRunnable)
                    if (Failover.enabled(context)) main.postDelayed(stallRunnable, 12_000)
                    // Se pegó estando en marcha (típico al cambiar de capítulo en un 24/7)
                    main.removeCallbacks(reloadRunnable)
                    if (srcReady) main.postDelayed(reloadRunnable, 5_000)
                }
                // Un canal en vivo no "termina": el servidor cortó la transmisión
                Player.STATE_ENDED -> scheduleRetry()
                else -> Unit
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            // Un error normal (red, formato) no es un cierre por FFmpeg
            if (startingMarked) { startingMarked = false; PlayerSafety.startedOk(context) }
            val p = exo ?: return
            if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                // Se quedó atrás del directo: volver al punto en vivo sin reconectar
                p.seekToDefaultPosition()
                p.prepare()
                return
            }
            // Primero otro formato (si el error es de formato); si no, reintentos con espera creciente
            if (tryOtherFormat(error)) return
            scheduleRetry()
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            val h = videoSize.height
            quality = when {
                h >= 2000 -> "4K"
                h >= 1000 -> "1080p"
                h >= 700 -> "720p"
                h > 0 -> "${h}p"
                else -> ""
            } + if (exo?.videoFormat.isHdr()) " · HDR" else ""
        }

        override fun onTracksChanged(tracks: Tracks) {
            tracksVersion++
            if (exo?.videoFormat.isHdr() && quality.isNotEmpty() && !quality.endsWith("HDR")) quality += " · HDR"
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) { playingNow = isPlaying }
    }

    companion object {
        private const val MAX_RETRIES = 5
    }
}

/** Un cliente Xtream por servidor (para armar las direcciones de las señales de respaldo). */
internal object XtreamApiCache {
    private val map = HashMap<String, com.jox3.iptvexo.tv.data.XtreamApi>()
    fun of(acc: com.jox3.iptvexo.tv.data.Account) = synchronized(map) {
        map.getOrPut(acc.key) { com.jox3.iptvexo.tv.data.XtreamApi(acc) }
    }
}
