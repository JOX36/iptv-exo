package com.jox3.tvdesktop.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.jox3.tvdesktop.data.Channel
import com.jox3.tvdesktop.data.SavedItem
import com.jox3.tvdesktop.data.TvRepo
import com.jox3.tvdesktop.player.Aspect
import com.jox3.tvdesktop.player.Failover
import com.jox3.tvdesktop.player.FrameWatch
import com.jox3.tvdesktop.player.PlayState
import com.jox3.tvdesktop.player.Stability
import com.jox3.tvdesktop.player.VideoPlayer
import kotlinx.coroutines.launch

/**
 * Cómo se ve el reproductor: en la vista previa, ocupando la ventana, en mini (ventana
 * pequeña siempre encima) o en PIP (ventanita en la esquina mientras navegas por el programa).
 */
enum class ViewMode { EMBEDDED, FULL, MINI, PIP }

/** Panel de opciones abierto sobre el video. */
enum class Panel { NONE, CHANNELS, AUDIO, SUBTITLES, PICTURE, SPEED, SLEEP, INFO, TOGETHER, PROGRAMS, GUIDE_PICK, RECORD, SKIP, WHAT, MINIGUIDE }

/**
 * Película o episodio en reproducción. [next] = siguiente episodio (para "Siguiente" y
 * para seguir solo al terminar), [image] = carátula para la información.
 */
data class VodSession(
    val item: SavedItem,
    val title: String,
    val subtitle: String,
    val image: String,
    val url: String,
    val nextLabel: String? = null,
    val next: (() -> Unit)? = null,
    /** Repeticiones y grabaciones: no entran a "Seguir viendo" ni a "Porque viste…". */
    val noHistory: Boolean = false,
    /** Temporada del episodio (para "Saltar intro"; 0 = no se sabe). */
    val season: Int = 0,
)

/** Pedido de abrir algo desde el buscador: un canal, la ficha de una película o de una serie. */
data class OpenRequest(val kind: String, val id: String, val name: String, val image: String,
                       val ext: String = "", val categoryId: String = "")

/** El servidor en uso, todos los guardados y cómo cambiar a otro (abriendo algo al llegar). */
data class ServerCtx(
    val account: com.jox3.tvdesktop.data.Account,
    val all: List<com.jox3.tvdesktop.data.Account>,
    val switchTo: (com.jox3.tvdesktop.data.Account, com.jox3.tvdesktop.data.ServerHub.Copy?) -> Unit,
)

val LocalServers = androidx.compose.runtime.staticCompositionLocalOf<ServerCtx?> { null }

/**
 * Lo que se está viendo y cómo: canal en vivo (con la lista para pasar de canal) o
 * película/episodio, modo de vista, panel abierto, apagado automático, número tecleado
 * y cuándo mostrar los controles.
 */
class LiveController(val repo: TvRepo, val player: VideoPlayer) {
    var current by mutableStateOf<Channel?>(null); private set
    var list by mutableStateOf<List<Channel>>(emptyList()); private set
    var listName by mutableStateOf(""); private set
    var mode by mutableStateOf(ViewMode.EMBEDDED)
    var panel by mutableStateOf(Panel.NONE)
    /** "Elegir guía" de un canal de la lista (null = el que se está viendo). */
    var guideFor by mutableStateOf<Channel?>(null)
    /** Hora (ms) del apagado automático, o null. */
    var sleepAt by mutableStateOf<Long?>(null)
    /** Número de canal que se está escribiendo con el teclado. */
    var typedNumber by mutableStateOf("")
    /** Mensaje corto que aparece un momento sobre el video ("Volumen 80 %", "Estirar"…). */
    var toast by mutableStateOf<Pair<String, Long>?>(null); private set
    /** Película o episodio en reproducción (null = en vivo o nada). */
    var vod by mutableStateOf<VodSession?>(null); private set
    /** Momento en que se pidieron los controles (clic, cambio de canal…): se ven 6 s. */
    var overlayAt by mutableLongStateOf(System.currentTimeMillis())

    val hasMedia: Boolean get() = current != null || vod != null
    /** La sección visible registra aquí cómo pasar de categoría (← →) y desplazar su lista (↑ ↓). */
    var categoryStep: ((Int) -> Unit)? = null
    var listScroll: ((Int) -> Unit)? = null

    /** Algo que hay que abrir (lo pide el buscador; lo atiende la sección que corresponde). */
    var openRequest by mutableStateOf<OpenRequest?>(null)

    /** Vuelve a la pestaña del buscador (al cerrar una película o serie que se abrió desde ahí). */
    var backToSearch: (() -> Unit)? = null

    /** Muestra la información y los controles durante unos segundos. */
    fun poke() { overlayAt = System.currentTimeMillis() }

    fun play(ch: Channel, list: List<Channel>, listName: String) {
        leaveTogether()
        saveVodProgress()
        if (mode == ViewMode.PIP) mode = ViewMode.EMBEDDED // el canal se ve en la vista previa
        vod = null
        com.jox3.tvdesktop.player.Skips.end()
        com.jox3.tvdesktop.player.SkipVision.reset()
        this.list = list
        this.listName = listName
        current = ch
        // Siempre la mejor opción: la señal elegida en el buscador, la de otro servidor puesta desde
        // aquí, o la de respaldo que funcionó la última vez
        tried.clear(); switching = false; switchedNow = false; exhausted = false; liveStatus = null
        backup = Failover.preset?.takeIf { it.first == ch.id }?.second
            ?: Failover.external[ch.id]
            ?: if (Failover.enabled) Failover.remembered(repo.api.account, ch, accounts) else null
        Failover.preset = null
        backup?.let { tried += it.key }
        startSource()
        if (!ch.id.startsWith("ext:")) repo.library.addRecentChannel(SavedItem("live", ch.id, ch.name, ch.logo, categoryId = ch.categoryId))
        poke()
    }

    // ── Respaldo automático y vigilante de señal (igual que Android) ──

    /** Tus servidores (para buscar otra señal del canal). Lo pone la pantalla principal. */
    var accounts: List<com.jox3.tvdesktop.data.Account> = emptyList()
    /** Señal de respaldo en uso (null = la del canal en este servidor). */
    var backup by mutableStateOf<Failover.Alt?>(null); private set
    /** "… se quedó cargando · buscando otra señal…" mientras se cambia. */
    var liveStatus by mutableStateOf<String?>(null); private set
    private val tried = HashSet<String>()
    private var switching = false
    private var switchedNow = false
    private var exhausted = false
    private var watchJob: kotlinx.coroutines.Job? = null
    // Medición para el puntaje de estabilidad
    private var srcAcc: com.jox3.tvdesktop.data.Account? = null
    private var srcId = ""
    private var srcT0 = 0L
    private var srcReady = false

    private fun sourceUrl(ch: Channel): String =
        backup?.let { com.jox3.tvdesktop.data.XtreamApi(it.account).liveUrl(it.id) } ?: repo.api.liveUrl(ch.id)

    private fun startSource() {
        val ch = current ?: return
        srcAcc = backup?.account ?: repo.api.account
        srcId = backup?.id ?: ch.id
        srcT0 = System.currentTimeMillis()
        srcReady = false
        player.play(sourceUrl(ch), ch.name, live = true)
        startWatch(ch)
    }

    /**
     * Mira el canal cada segundo: si arranca (puntaje), si se pega, si se queda cargando más de
     * 12 s o el reproductor no logra reconectar (→ otra señal), y si la imagen está negra o quieta.
     */
    private fun startWatch(ch: Channel) {
        watchJob?.cancel()
        watchJob = scope.launch {
            var loadingFor = 0
            var wasPlaying = false
            var prev: IntArray? = null
            var blackFor = 0
            var stillFor = 0
            var asked = false
            var tick = 0
            while (current?.id == ch.id && vod == null) {
                kotlinx.coroutines.delay(1000)
                if (current?.id != ch.id || vod != null) return@launch
                tick++
                when (val s = player.state) {
                    PlayState.Playing -> {
                        loadingFor = 0
                        if (!srcReady) {
                            srcReady = true; exhausted = false; liveStatus = null
                            srcAcc?.let { Stability.started(it, srcId, System.currentTimeMillis() - srcT0) }
                            if (switchedNow) {
                                switchedNow = false
                                val b = backup
                                // Funcionó: se recuerda para arrancar ahí la próxima vez
                                if (b != null) Failover.remember(repo.api.account, ch, b) else Failover.forget(repo.api.account, ch)
                                notice("⇄ Ahora desde " + (b?.let { Failover.label(repo.api.account, it, accounts) } ?: "la señal original"))
                            }
                        }
                        wasPlaying = true
                        // Vigilante de imagen (cada 2 s)
                        if (Failover.enabled && FrameWatch.enabled && tick % 2 == 0) {
                            val l = player.lumaGrid()
                            if (l != null) {
                                val avg = l.average()
                                val diff = prev?.let { pv -> l.indices.sumOf { kotlin.math.abs(l[it] - pv[it]) }.toDouble() / l.size } ?: 99.0
                                prev = l
                                blackFor = if (avg < 14) blackFor + 2 else 0
                                stillFor = if (diff < 1.2) stillFor + 2 else 0
                                if (blackFor >= 16) { failover(ch, "se ve en negro"); return@launch }
                                // Quieta 12 s: la IA mira una foto (una vez por canal)
                                if (stillFor >= 12 && !asked) {
                                    asked = true
                                    val r = FrameWatch.isBroken(player, ch.name)
                                    if (current?.id != ch.id) return@launch
                                    if (r != null && r.first) { failover(ch, r.second.ifBlank { "muestra un aviso de error" }.lowercase()); return@launch }
                                }
                            }
                        }
                    }
                    PlayState.Opening, is PlayState.Buffering -> {
                        // Se pegó después de haber arrancado: cuenta para el puntaje
                        if (wasPlaying && srcReady) { srcAcc?.let { Stability.stalled(it, srcId) }; wasPlaying = false }
                        prev = null; blackFor = 0; stillFor = 0
                        if (++loadingFor >= 12 && Failover.enabled) { failover(ch, "se quedó cargando"); return@launch }
                    }
                    is PlayState.Reconnecting -> {
                        wasPlaying = false; prev = null
                        // Al segundo intento (una búsqueda por ronda de fallos)
                        if (s.attempt >= 2 && Failover.enabled && !exhausted && tried.size < 12) { failover(ch, "no responde"); return@launch }
                    }
                    is PlayState.Failed -> {
                        if (Failover.enabled && !exhausted && tried.size < 12) { failover(ch, "no responde"); return@launch }
                    }
                    else -> { prev = null }
                }
            }
        }
    }

    /** El canal falló: pasa a la siguiente señal del mismo canal. Si no hay más, siguen los reintentos. */
    private fun failover(ch: Channel, why: String) {
        if (switching || current?.id != ch.id) return
        switching = true
        // La señal que falló baja su puntaje
        srcAcc?.let { if (!srcReady) Stability.failed(it, srcId) else Stability.stalled(it, srcId) }
        srcAcc = null
        liveStatus = "${ch.name} $why · buscando otra señal…"
        scope.launch {
            val alts = runCatching { Failover.candidates(repo, ch, accounts, tried) }.getOrDefault(emptyList())
            switching = false
            if (current?.id != ch.id || vod != null) return@launch
            val alt = alts.firstOrNull()
            if (alt == null) {
                // Sin más señales: los reintentos de siempre sobre la actual
                exhausted = true
                liveStatus = null
                tried.clear(); backup?.let { tried += it.key }
                startSource()
                return@launch
            }
            exhausted = true   // se rearma cuando una señal arranca
            tried += alt.key
            tried += repo.api.account.key + "|" + ch.id
            backup = if (alt.account.key == repo.api.account.key && alt.id == ch.id) null else alt
            switchedNow = true
            liveStatus = "Cambiando a ${Failover.label(repo.api.account, alt, accounts)}…"
            startSource()
        }
    }

    /** Volver a cargar el canal (botón Reintentar): otra ronda de señales. */
    fun reloadLive() {
        if (current == null) return
        tried.clear(); backup?.let { tried += it.key }; exhausted = false; liveStatus = null
        startSource()
        poke()
    }

    /** Reproduce una película o episodio en pantalla completa, desde [startMs]. */
    fun playVod(session: VodSession, startMs: Long) {
        saveVodProgress()
        current?.let { lastLive = Triple(it, list, listName) }
        current = null
        vod = session
        panel = Panel.NONE
        // Saltar intro / siguiente episodio: solo episodios en línea (no descargas ni grabaciones)
        creditsDismissed = false; skipNotice = ""; undoVisible = false; undoTo = -1
        val ep = session.item.kind == "episode" && !session.noHistory && session.url.startsWith("http")
        com.jox3.tvdesktop.player.Skips.begin(repo.api.account.host.takeIf { ep }, session.item.id, session.item.seriesId,
            session.season, session.title)
        player.play(session.url, session.title, live = false, startMs = startMs)
        poke()
    }

    /** Cerrar la película = salir de Ver juntos (los demás siguen viendo). Igual que Android. */
    private fun leaveTogether() {
        if (vod != null && com.jox3.tvdesktop.player.WatchTogether.phase != com.jox3.tvdesktop.player.WatchTogether.Phase.Off)
            com.jox3.tvdesktop.player.WatchTogether.leave()
    }

    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)

    /**
     * Ver un programa de la guía desde el inicio (o uno que ya pasó), si el canal guarda archivo.
     * Se ve como una película: se puede pausar, adelantar y retroceder. Igual que Android.
     */
    fun playCatchup(ch: Channel, p: com.jox3.tvdesktop.data.EpgItem) {
        scope.launch {
            val tz = repo.serverTimeZone()
            val minutes = (((p.end - p.start) / 60_000L).toInt() + 5).coerceIn(5, 600)
            val url = repo.api.timeshiftUrl(ch.id, p.start, minutes, tz)
            val item = SavedItem("live", ch.id, ch.name, ch.logo, categoryId = ch.categoryId)
            playVod(VodSession(item, p.cleanTitle, "${ch.name} · ⏪ desde el inicio", p.icon.ifBlank { ch.logo }, url, noHistory = true), 0)
            mode = ViewMode.FULL
        }
    }

    /** Lo de "Desde el inicio" del reproductor: el programa de ahora, o por qué no se puede. */
    fun restartCurrent() {
        val ch = current ?: return
        val now = System.currentTimeMillis()
        val cur = repo.cachedEpg(ch)?.firstOrNull { now in it.start until it.end }
        val msg = when {
            ch.archiveDays <= 0 -> "Este canal no guarda programas pasados en tu servidor. Busca los canales con ⏪."
            cur == null -> "No encuentro qué programa dan ahora en la guía de este canal."
            !TvRepo.canCatchup(ch, cur) -> "El programa acaba de empezar. Prueba en un minuto."
            else -> null
        }
        if (msg != null) notice(msg) else playCatchup(ch, cur!!)
    }

    /** Ver una grabación (también mientras se sigue grabando). */
    fun playRecording(r: com.jox3.tvdesktop.data.Recorder.Rec) {
        val f = java.io.File(r.file)
        if (!f.exists() || f.length() == 0L) { notice("La grabación todavía no tiene video"); return }
        val fmt = java.text.SimpleDateFormat("d MMM · h:mm a", java.util.Locale.forLanguageTag("es"))
        val item = SavedItem("live", r.chId, r.chName, r.logo)
        playVod(VodSession(item, r.title, "${r.chName} · grabado ${fmt.format(java.util.Date(r.start))}", r.logo, f.absolutePath, noHistory = true), 0)
        mode = ViewMode.FULL
    }

    /**
     * Ver una descarga (sin internet). El minuto se comparte con la versión en línea, y en series
     * sigue con el siguiente episodio descargado. Igual que Android.
     */
    fun playDownload(d: com.jox3.tvdesktop.data.Downloads.Dl, start: Long = -1L) {
        val f = java.io.File(d.location)
        if (!f.exists() || f.length() == 0L) { notice("No encuentro el archivo descargado. ¿Lo moviste o borraste?"); return }
        val pos = if (start >= 0) start else repo.library.positionOf(d.streamId)?.takeUnless { it.finished || it.position < 5_000 }?.position ?: 0L
        playVod(downloadSession(d), pos)
        mode = ViewMode.FULL
    }

    private fun downloadSession(d: com.jox3.tvdesktop.data.Downloads.Dl): VodSession {
        val done = com.jox3.tvdesktop.data.Downloads.Status.DONE
        return if (d.kind == "episode") {
            val eps = com.jox3.tvdesktop.data.Downloads.all()
                .filter { it.kind == "episode" && it.seriesId == d.seriesId && it.acc == d.acc && it.status == done }
                .sortedWith(compareBy({ it.season }, { it.num }))
            val next = eps.getOrNull(eps.indexOfFirst { it.id == d.id } + 1)
            val name = d.label
            VodSession(
                item = SavedItem("episode", d.streamId, name, d.image, ext = d.ext, seriesId = d.seriesId),
                title = d.series, subtitle = "T${d.season} E${d.num} · descargado", image = d.image, url = d.location,
                nextLabel = next?.let { "T${it.season} E${it.num}" + if (it.title.isNotBlank()) " · ${it.title}" else "" },
                next = next?.let { n -> { playVod(downloadSession(n), 0) } },
            )
        } else VodSession(
            item = SavedItem("movie", d.streamId, d.title, d.image, ext = d.ext),
            title = d.title, subtitle = "Película · descargada", image = d.image, url = d.location,
        )
    }

    /** Guarda dónde va la película o episodio (cada pocos segundos y al salir). */
    fun saveVodProgress() {
        val v = vod ?: return
        if (v.item.kind == "trailer" || v.noHistory) return // tráileres, repeticiones y grabaciones no van a "continuar viendo"
        val len = player.lengthMs
        if (len <= 0) return
        val pos = if (player.state == com.jox3.tvdesktop.player.PlayState.Ended) len else player.timeMs
        repo.library.saveProgress(v.item, pos, len)
    }

    /**
     * ¿La terminó (o vio más del 90 %) y no hay otro episodio? → el título para "Porque viste…"
     * (la película, o la serie si era su último episodio). Igual que Android.
     */
    fun finishedItem(): SavedItem? {
        val v = vod ?: return null
        if (v.item.kind == "trailer" || v.noHistory || v.next != null) return null
        val len = player.lengthMs
        val ended = player.state == com.jox3.tvdesktop.player.PlayState.Ended
        val done = ended || (len > 0 && player.timeMs.toFloat() / len >= 0.9f)
        if (!done) return null
        return if (v.item.kind == "episode") {
            if (v.item.seriesId.isBlank()) null
            else SavedItem("series", v.item.seriesId, v.title, v.image, categoryId = v.item.categoryId)
        } else v.item
    }

    /** Canal siguiente (+1) o anterior (-1) de la lista actual, dando la vuelta. */
    fun step(delta: Int) {
        val l = list
        val cur = current ?: return
        if (l.isEmpty()) return
        val i = l.indexOfFirst { it.id == cur.id }.coerceAtLeast(0)
        val next = l[((i + delta) % l.size + l.size) % l.size]
        play(next, l, listName)
        flash("${next.num}  ${next.name}")
    }

    /** Adelanta o atrasa la película (en vivo no hace nada). */
    fun seekBy(deltaMs: Long) {
        if (player.isLive) return
        player.seekBy(deltaMs)
        flash(if (deltaMs > 0) "+${deltaMs / 1000} s" else "${deltaMs / 1000} s")
        poke()
    }

    fun cycleSpeed() {
        val speeds = SPEEDS
        val i = speeds.indexOfFirst { kotlin.math.abs(it - player.rate) < 0.01f }
        val n = speeds[(i + 1).mod(speeds.size)]
        player.setSpeed(n)
        flash("Velocidad ${speedLabel(n)}")
    }

    /** Ir al canal con ese número (de la lista actual). */
    fun jumpTo(number: Int): Boolean {
        val ch = list.firstOrNull { it.num == number } ?: return false
        play(ch, list, listName)
        flash("${ch.num}  ${ch.name}")
        return true
    }

    /** Último canal en vivo (para seguir viéndolo al volver a En vivo). */
    private var lastLive: Triple<Channel, List<Channel>, String>? = null

    /** Detiene el canal en vivo pero lo recuerda para retomarlo con [resumeLive]. */
    fun pauseLive() {
        val ch = current ?: return
        lastLive = Triple(ch, list, listName)
        stop()
    }

    /** Vuelve a poner el último canal en vivo, si se detuvo al cambiar de sección. */
    fun resumeLive() {
        if (hasMedia) return
        val (ch, l, n) = lastLive ?: return
        lastLive = null
        play(ch, l, n)
    }

    fun stop() {
        leaveTogether()
        saveVodProgress()
        player.stop()
        watchJob?.cancel()
        current = null
        backup = null
        liveStatus = null
        vod = null
        com.jox3.tvdesktop.player.Skips.end()
        com.jox3.tvdesktop.player.SkipVision.reset()
        mode = ViewMode.EMBEDDED
        panel = Panel.NONE
    }

    // ── Saltar intro / créditos (series), con lo que aprende la app Android ──
    /** Se eligió "Ver créditos" en este capítulo: no volver a ofrecer el siguiente. */
    var creditsDismissed by mutableStateOf(false); private set
    /** "Intro saltada" unos segundos tras saltarla sola. */
    var skipNotice by mutableStateOf(""); private set
    private var autoSkippedFor = ""

    private val skipNow get() = com.jox3.tvdesktop.player.Skips.state.takeIf { vod != null && it.epId == vod?.item?.id }
    /** El tramo de la intro de este capítulo, si se conoce. */
    val intro: LongRange? get() = skipNow?.intro
    /** Se ve "Saltar intro": estamos dentro de la intro (hasta 1,5 s antes de que termine). */
    val introVisible: Boolean get() = intro?.let { player.timeMs >= it.first - 300 && player.timeMs < it.last - 1500 } == true
    /** Dónde empiezan los créditos (-1 = no se sabe). */
    val creditsAt: Long get() = skipNow?.creditsAt ?: -1
    /** Se ofrece pasar al siguiente episodio: empezaron los créditos y hay otro en cola (nunca antes del 60 %). */
    val creditsVisible: Boolean get() {
        val len = player.lengthMs; val t = player.timeMs; val c = creditsAt
        return vod?.next != null && !creditsDismissed && player.state != com.jox3.tvdesktop.player.PlayState.Ended &&
            c > 0 && len > 0 && c > len * 0.6 && t >= c && t < len - 1500
    }

    /** Tras saltar la intro, 6 s para volver atrás (por si se comió algo). */
    var undoVisible by mutableStateOf(false); private set
    private var undoTo = -1L
    private var undoJob: kotlinx.coroutines.Job? = null

    fun skipIntro() {
        val r = intro ?: return
        // Medio segundo antes del final: mejor ver un poco de intro que perder parte del capítulo
        val to = (r.last - 400).coerceAtLeast(player.timeMs)
        undoTo = player.timeMs
        player.seekTo(to)
        undoVisible = true
        undoJob?.cancel(); undoJob = scope.launch { kotlinx.coroutines.delay(6_000); undoVisible = false }
    }

    /** "↩ Volver": regresa a donde estaba antes de saltar. */
    fun undoSkip() {
        if (undoTo < 0) return
        player.seekTo(undoTo); undoTo = -1; undoVisible = false
    }

    private var lookedUpFor = ""

    /** Pide a TheIntroDB (o AniSkip si es anime) los tiempos exactos del capítulo, una vez, al conocer la duración. */
    private fun lookupCommunity(v: VodSession) {
        val dur = player.lengthMs
        if (lookedUpFor == v.item.id || dur <= 0) return
        lookedUpFor = v.item.id
        val m = Regex("^T(\\d+)\\s*E(\\d+)").find(v.subtitle.trim()) ?: return
        val season = m.groupValues[1].toInt(); val episode = m.groupValues[2].toInt()
        val id = v.item.id
        scope.launch {
            val t = runCatching { com.jox3.tvdesktop.player.SkipCommunity.lookup(v.title, season, episode, dur) }.getOrNull() ?: return@launch
            if (vod?.item?.id == id) com.jox3.tvdesktop.player.Skips.applyExternal(id, t.introStart, t.introEnd, t.creditsStart, t.exact)
        }
    }
    fun watchCredits() { creditsDismissed = true }

    /** Cada medio segundo mientras se ve: duración para estimar créditos y saltar la intro sola si se eligió. */
    fun skipTick() {
        val v = vod ?: return
        com.jox3.tvdesktop.player.Skips.tick(player.lengthMs)
        // La IA aprende la intro y los créditos mirando fotos chicas (solo episodios en línea)
        val isEp = v.item.kind == "episode" && !v.noHistory && v.url.startsWith("http")
        if (isEp) lookupCommunity(v)
        com.jox3.tvdesktop.player.SkipVision.tick(player, if (isEp) v.item.id else null, v.title,
            player.state == com.jox3.tvdesktop.player.PlayState.Playing)
        if (com.jox3.tvdesktop.player.Skips.autoSkip && introVisible && autoSkippedFor != v.item.id &&
            player.state == com.jox3.tvdesktop.player.PlayState.Playing) {
            autoSkippedFor = v.item.id
            skipIntro()
            skipNotice = "Intro saltada"
            scope.launch { kotlinx.coroutines.delay(3500); if (skipNotice == "Intro saltada") skipNotice = "" }
        }
    }

    fun cycleAspect() {
        val all = Aspect.entries
        val next = all[(all.indexOf(player.aspect) + 1) % all.size]
        player.setAspectMode(next)
        flash("Imagen: ${next.label}")
    }

    fun cycleAudio() {
        val t = player.audioTracks
        if (t.size < 2) { flash(if (t.isEmpty()) "Sin pistas de audio" else "Solo hay un audio"); return }
        val next = t[(t.indexOfFirst { it.id == player.audioTrack } + 1).mod(t.size)]
        player.selectAudio(next.id)
        flash("Audio: ${next.name}")
    }

    fun cycleSubtitles() {
        val t = player.subTracks
        if (t.isEmpty()) { flash("No hay subtítulos disponibles"); return }
        val i = t.indexOfFirst { it.id == player.subTrack }
        if (i == t.size - 1) { player.selectSubtitle(-1); flash("Subtítulos: no") }
        else { val n = t[i + 1]; player.selectSubtitle(n.id); flash("Subtítulos: ${n.name}") }
    }

    fun changeVolume(delta: Int) {
        player.changeVolume(delta)
        flash("Volumen ${player.volume} %")
    }

    fun toggleMute() {
        player.applyMute(!player.muted)
        flash(if (player.muted) "Sin sonido" else "Sonido activado")
    }

    fun setSleep(minutes: Int?) {
        sleepAt = minutes?.let { System.currentTimeMillis() + it * 60_000L }
        flash(if (minutes == null) "Apagado automático: no" else "Se apagará en $minutes min")
    }

    fun flash(text: String) { toast = text to System.currentTimeMillis() }

    /** Abre la multipantalla (solo PC) con ese canal; lo pone la pantalla principal. */
    var openMulti: ((Channel?) -> Unit)? = null

    /** Aviso más largo abajo al centro, encima de todo (recordatorios, grabaciones, desde el inicio). */
    var notice by mutableStateOf<Pair<String, Long>?>(null); private set
    fun notice(text: String) { notice = text to System.currentTimeMillis() }

    companion object {
        val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
        fun speedLabel(r: Float) = if (r == 1f) "normal" else "${"%.2f".format(r).trimEnd('0').trimEnd(',', '.')}×"
    }
}
