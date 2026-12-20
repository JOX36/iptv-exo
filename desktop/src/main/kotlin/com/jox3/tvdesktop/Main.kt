package com.jox3.tvdesktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.LocalWindowExceptionHandlerFactory
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowExceptionHandler
import androidx.compose.ui.window.WindowExceptionHandlerFactory
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.jox3.tvdesktop.core.Crash
import com.jox3.tvdesktop.core.CrashReport
import com.jox3.tvdesktop.core.KeepAwake
import com.jox3.tvdesktop.core.Shutdown
import com.jox3.tvdesktop.core.Updater
import com.jox3.tvdesktop.core.Log
import com.jox3.tvdesktop.core.SelfTest
import com.jox3.tvdesktop.core.SingleInstance
import com.jox3.tvdesktop.core.WindowPrefs
import com.jox3.tvdesktop.data.Account
import com.jox3.tvdesktop.data.AccountStore
import com.jox3.tvdesktop.data.ServerInfo
import com.jox3.tvdesktop.data.XtreamApi
import com.jox3.tvdesktop.ui.Brand
import com.jox3.tvdesktop.ui.KeyRouter
import com.jox3.tvdesktop.ui.LocalWindowControl
import com.jox3.tvdesktop.ui.WindowControl
import com.jox3.tvdesktop.player.VideoPlayer
import com.jox3.tvdesktop.player.VlcRuntime
import com.jox3.tvdesktop.ui.HomeScreen
import com.jox3.tvdesktop.ui.Jx
import com.jox3.tvdesktop.ui.JxTheme
import com.jox3.tvdesktop.ui.LoginScreen
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import java.awt.Dimension
import java.awt.Frame
import javax.swing.JOptionPane
import kotlin.system.exitProcess

/** Versión del programa (la pone el instalador; "dev" al compilar a mano). */
val APP_VERSION: String = System.getProperty("jox3.version") ?: "dev"

/** Avisos de "muéstrate" que manda una segunda copia del programa. */
private val showRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

@OptIn(ExperimentalComposeUiApi::class)
fun main(args: Array<String>) {
    // Autoprueba del programa empaquetado (la usa CI antes de publicar): sin ventana.
    val st = args.indexOf("--self-test")
    if (st >= 0) exitProcess(SelfTest.run(java.io.File(args.getOrNull(st + 1) ?: "selftest.txt")))

    Crash.install()
    com.jox3.tvdesktop.core.AppTime.init()
    Log.i("=== JOX3 TV $APP_VERSION | Java ${System.getProperty("java.version")} | " +
        "${System.getProperty("os.name")} ${System.getProperty("os.version")} ${System.getProperty("os.arch")} ===")

    when (SingleInstance.acquire { showRequests.tryEmit(Unit) }) {
        SingleInstance.Result.PRIMARY -> Unit
        SingleInstance.Result.SHOWN_EXISTING -> exitProcess(0)
        SingleInstance.Result.ALREADY_RUNNING -> {
            JOptionPane.showMessageDialog(null, "JOX3 TV ya está abierto.", "JOX3 TV", JOptionPane.INFORMATION_MESSAGE)
            exitProcess(0)
        }
    }
    // ¿La vez anterior se cerró de golpe? (se ofrece el informe al abrir)
    val crashedLastTime = CrashReport.startSession()
    Runtime.getRuntime().addShutdownHook(Thread {
        // Apagar el PC con el programa abierto también es un cierre normal
        if (!Crash.handledCrash) CrashReport.endSession()
        SingleInstance.release()
    })
    // VLC arranca en segundo plano mientras se abre la ventana (así el primer canal sale rápido)
    kotlin.concurrent.thread(isDaemon = true, name = "vlc-init") { VlcRuntime.factory() }

    val prefs = WindowPrefs.load()
    // ¿Venimos de una actualización? Se revisa si se instaló de verdad
    com.jox3.tvdesktop.core.Updater.checkLastInstall(APP_VERSION)

    application {
        val pos = prefs.visiblePosition()
        val state = rememberWindowState(
            placement = if (prefs.maximized) WindowPlacement.Maximized else WindowPlacement.Floating,
            position = pos?.let { WindowPosition(it.first.dp, it.second.dp) } ?: WindowPosition(Alignment.Center),
            size = DpSize(prefs.width.dp, prefs.height.dp),
        )
        // Último tamaño/posición "normal" (no maximizada ni mini), para restaurarlo bien al volver a abrir.
        var floating by remember { mutableStateOf(prefs) }
        var maximized by remember { mutableStateOf(prefs.maximized) }
        var control by remember { mutableStateOf<WindowControl?>(null) }
        LaunchedEffect(state) {
            snapshotFlow { Triple(state.placement, state.size, state.position) }.collect { (pl, size, p) ->
                if (control?.mini == true) return@collect
                if (pl != WindowPlacement.Fullscreen) maximized = pl == WindowPlacement.Maximized
                if (pl == WindowPlacement.Floating && p.isSpecified) {
                    floating = WindowPrefs(p.x.value.toInt(), p.y.value.toInt(), size.width.value.toInt(), size.height.value.toInt())
                }
            }
        }
        // Un solo reproductor para todo el programa
        val player = remember {
            VideoPlayer().also { p -> KeepAwake.start { p.state == com.jox3.tvdesktop.player.PlayState.Playing || com.jox3.tvdesktop.player.MultiView.anyPlaying() } }
        }

        fun close() {
            // Grabando: en el PC la grabación se detiene al cerrar, así que se pregunta antes
            if (com.jox3.tvdesktop.data.Recorder.busy()) {
                val ok = javax.swing.JOptionPane.showConfirmDialog(null,
                    "Hay una grabación en curso. Si cierras el programa, se detiene.\n¿Cerrar de todas formas?",
                    "JOX3 TV", javax.swing.JOptionPane.YES_NO_OPTION, javax.swing.JOptionPane.WARNING_MESSAGE)
                if (ok != javax.swing.JOptionPane.YES_OPTION) return
            }
            Shutdown.runAll()
            // La multipantalla tiene sus propios reproductores: se cierran ANTES de apagar VLC
            runCatching { com.jox3.tvdesktop.player.MultiView.closeNow() }
            com.jox3.tvdesktop.core.Notify.dispose()
            WindowPrefs.save(floating.copy(maximized = maximized))
            Log.i("Programa cerrado por el usuario")
            runCatching { player.release() }
            runCatching { VlcRuntime.release() }
            CrashReport.endSession()
            exitApplication()
        }

        // Si algo falla dentro de la ventana: se registra, se avisa y se cierra ordenadamente.
        CompositionLocalProvider(
            LocalWindowExceptionHandlerFactory provides WindowExceptionHandlerFactory { _ ->
                WindowExceptionHandler { e ->
                    Crash.handledCrash = true
                    Log.e("Fallo en la ventana", e)
                    Crash.showDialog(e, fatal = true)
                    SingleInstance.release()
                    exitProcess(1)
                }
            }
        ) {
            LaunchedEffect(Unit) {
                Shutdown.exit = { close() }
                // Actualizaciones: al abrir (después de 10 s) y cada 6 horas
                kotlinx.coroutines.delay(10_000)
                while (true) {
                    if (Updater.autoEnabled()) Updater.check(APP_VERSION)
                    kotlinx.coroutines.delay(6 * 3600_000L)
                }
            }
            Window(
                onCloseRequest = { close() },
                state = state,
                title = "JOX3 TV",
                icon = painterResource("icon.png"),
                onPreviewKeyEvent = { KeyRouter.handler?.invoke(it) ?: false },
            ) {
                val wc = remember { WindowControl(state, window) }
                LaunchedEffect(wc) { control = wc }
                LaunchedEffect(Unit) {
                    window.minimumSize = Dimension(960, 600)
                    // Otra copia pidió mostrarse: traer esta ventana al frente.
                    showRequests.collect {
                        state.isMinimized = false
                        window.extendedState = window.extendedState and Frame.ICONIFIED.inv()
                        window.isAlwaysOnTop = true; window.toFront(); window.requestFocus(); window.isAlwaysOnTop = false
                    }
                }
                CompositionLocalProvider(LocalWindowControl provides wc) {
                    JxTheme { App(player, crashedLastTime) }
                }
            }
        }
    }
    // La ventana ya cerró: se termina el programa aunque quede algún hilo vivo (si no, Windows
    // no puede reemplazar los archivos al actualizar). Si algo se traba al terminar, se fuerza.
    Thread { Thread.sleep(6_000); Runtime.getRuntime().halt(0) }.apply { isDaemon = true }.start()
    com.jox3.tvdesktop.core.Settings.flush()
    exitProcess(0)
}

/** Qué se muestra: conectando al abrir, inicio de sesión o el inicio de la cuenta. */
private sealed interface Screen {
    data object Starting : Screen
    data object Login : Screen
    data class Home(val account: Account, val api: XtreamApi, val info: ServerInfo) : Screen
}

@Composable
private fun App(player: VideoPlayer, crashedLastTime: Boolean) {
    val store = remember { AccountStore() }
    val scope = rememberCoroutineScope()
    var screen by remember { mutableStateOf<Screen>(Screen.Starting) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var prefill by remember { mutableStateOf<Account?>(null) }

    var banner by remember { mutableStateOf<String?>(null) }

    var withCode by remember { mutableStateOf(false) }

    /**
     * Comprueba la cuenta con el servidor; si responde bien, la guarda y entra.
     * Al cambiar de servidor desde el inicio, si el otro no responde se queda en el actual.
     */
    suspend fun connect(acc: Account) {
        if (busy) return
        val previous = screen as? Screen.Home
        busy = true; error = null
        try {
            val api = XtreamApi(acc)
            val info = api.serverInfo()
            val isNew = store.accounts.none { it.key == acc.key }
            store.use(acc)
            // Servidor nuevo agregado estando en un perfil con servidores propios: queda como suyo
            if (isNew) com.jox3.tvdesktop.data.ServerAccess.claimNew(store, acc)
            Log.i("Sesión iniciada en ${acc.label} (${info.status}, en vivo .${api.liveExt})")
            screen = Screen.Home(acc, api, info)
        } catch (e: Exception) {
            Log.w("No se pudo iniciar sesión en ${acc.label}: ${e.message}")
            if (previous != null) {
                com.jox3.tvdesktop.data.ServerHub.pendingOpen = null
                banner = "No se pudo entrar a ${acc.label}: ${e.message ?: "no responde"}. Sigues en ${previous.account.label}."
            } else {
                error = e.message ?: "No se pudo conectar"
                prefill = acc
                screen = Screen.Login
            }
        } finally {
            busy = false
        }
    }

    // Al abrir: si había una cuenta activa, entra sola (como en Android).
    LaunchedEffect(Unit) {
        val last = store.current()
        if (last != null && last.pass.isNotEmpty()) connect(last) else { prefill = last; screen = Screen.Login }
    }

    Box(Modifier.fillMaxSize()) {
    when (val s = screen) {
        Screen.Starting -> Splash()
        Screen.Login -> if (withCode) com.jox3.tvdesktop.ui.VaultCodeLogin(
            store,
            onLogin = { acc -> withCode = false; scope.launch { connect(acc) } },
            onCancel = { withCode = false },
        ) else LoginScreen(
            // Solo los servidores que ve el perfil (los de otra persona no aparecen)
            saved = com.jox3.tvdesktop.data.ServerAccess.visible(store.accounts.toList(), com.jox3.tvdesktop.data.Profiles.current),
            onCode = { withCode = true },
            busy = busy,
            error = error,
            prefill = prefill,
            onLogin = { h, u, p ->
                val acc = XtreamApi.parseLogin(h, u, p)
                if (acc == null) error = "Completa servidor, usuario y contraseña"
                else scope.launch { connect(acc) }
            },
            onPickSaved = { acc ->
                if (acc.pass.isEmpty()) {
                    // Contraseña que no se pudo descifrar (por ejemplo, datos copiados de otro PC).
                    prefill = acc; error = "Escribe de nuevo la contraseña de esta cuenta"
                } else scope.launch { connect(acc) }
            },
            onDeleteSaved = { acc ->
                store.remove(acc)
                com.jox3.tvdesktop.data.Vault.markRemoved(acc.key)   // que el respaldo con código JOX3 no lo vuelva a traer
                com.jox3.tvdesktop.data.ServerAccess.forget(acc.key)
                if (prefill?.key == acc.key) prefill = null
            },
        )
        is Screen.Home -> {
            // ¿Quién está viendo? — se pregunta siempre al abrir (como en el TV Box). El perfil elegido
            // se mantiene al cambiar de servidor, sin volver a preguntar.
            val profiles = remember(s.account.key) { com.jox3.tvdesktop.data.ProfileStore(s.account) }
            var backTo by remember { mutableStateOf<com.jox3.tvdesktop.data.Profile?>(null) }
            // Animación al elegir perfil (el avatar crece con su color y se desvanece)
            var reveal by remember { mutableStateOf<com.jox3.tvdesktop.data.Profile?>(null) }
            val cur = com.jox3.tvdesktop.data.Profiles.current
            if (cur == null) {
                com.jox3.tvdesktop.ui.ProfileGate(
                    profiles, store,
                    onPick = { backTo = null; reveal = com.jox3.tvdesktop.data.Profiles.current },
                    onCancel = backTo?.let { p -> { com.jox3.tvdesktop.data.Profiles.current = p; backTo = null } },
                )
            } else {
                // Perfil elegido con otro servidor: se agrega a la lista de este si aún no estaba
                LaunchedEffect(s.account.key, cur.id) { profiles.adopt(cur) }
              androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize()) {
                key(s.account.key, cur.id) {
                  // Código JOX3 y servidores de cada perfil: si este servidor no es suyo, pasa a uno de los suyos
                  com.jox3.tvdesktop.ui.VaultUnlockGate(profiles, store, cur.id, onSwitch = { acc -> scope.launch { connect(acc) } }) {
                    HomeScreen(
                        account = s.account,
                        api = s.api,
                        info = s.info,
                        player = player,
                        // Cada perfil ve solo sus servidores (o los de la casa)
                        accounts = com.jox3.tvdesktop.data.ServerAccess.visible(store.accounts.toList(), profiles.byId(cur.id) ?: cur),
                        profiles = profiles,
                        profile = profiles.byId(cur.id) ?: cur,
                        onSwitchServer = { acc -> scope.launch { connect(acc) } },
                        onSwitchProfile = { backTo = cur; com.jox3.tvdesktop.data.Profiles.current = null },
                        version = APP_VERSION,
                        onLogout = {
                            store.logout()
                            prefill = null; error = null
                            screen = Screen.Login
                        },
                        onOpenLogs = { Crash.openLogs() },
                    )
                  }
                }
                reveal?.let { p -> com.jox3.tvdesktop.ui.ProfileReveal(p) { reveal = null } }
              }
            }
        }
    }
    // Aviso arriba (por ejemplo, si no se pudo cambiar de servidor)
    banner?.let { text ->
        LaunchedEffect(text) { kotlinx.coroutines.delay(6000); banner = null }
        Box(Modifier.fillMaxSize().padding(top = 70.dp), contentAlignment = Alignment.TopCenter) {
            Text(text, color = Jx.Text, fontFamily = com.jox3.tvdesktop.ui.Exo2,
                modifier = Modifier.background(Jx.SurfaceHi, androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp))
        }
    }
    // Aviso de versión nueva (abajo a la izquierda)
    com.jox3.tvdesktop.ui.UpdateBanner(Modifier.align(Alignment.BottomStart))

    // Informe de cierre inesperado (si la vez anterior se cerró de golpe)
    var showCrash by remember { mutableStateOf(crashedLastTime) }
    if (showCrash) CrashNotice(onClose = { showCrash = false })
    if (busy && screen is Screen.Home) {
        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0x88000000)), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = Jx.Accent)
                Spacer(Modifier.height(12.dp))
                Text("Cambiando de servidor…", color = Jx.Text)
            }
        }
    }
    }
}

@Composable
private fun Splash() {
    Box(Modifier.fillMaxSize().background(Jx.Bg), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Brand(iconSize = 64.dp, textSize = 38)
            Spacer(Modifier.height(24.dp))
            CircularProgressIndicator(color = Jx.Accent)
            Spacer(Modifier.height(14.dp))
            Text("Conectando…", color = Jx.Muted)
        }
    }
}

@Composable
private fun CrashNotice(onClose: () -> Unit) {
    var copied by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0x99000000)), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 520.dp).background(Jx.Surface, androidx.compose.foundation.shape.RoundedCornerShape(16.dp)).padding(24.dp)
        ) {
            Text("JOX3 TV se cerró de forma inesperada", color = Jx.Text, fontFamily = com.jox3.tvdesktop.ui.Exo2,
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, fontSize = 18.sp)
            Spacer(Modifier.height(8.dp))
            Text("La última vez el programa se cerró sin avisar. El informe ayuda a encontrar la causa: " +
                "cópialo y pégalo en un mensaje para el desarrollador. No incluye contraseñas.",
                color = Jx.TextSoft, fontFamily = com.jox3.tvdesktop.ui.Exo2)
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                com.jox3.tvdesktop.ui.PillButton(if (copied) "¡Copiado!" else "Copiar informe") {
                    copied = CrashReport.copyToClipboard(APP_VERSION)
                }
                com.jox3.tvdesktop.ui.GhostButton("Abrir carpeta") { Crash.openLogs() }
                com.jox3.tvdesktop.ui.GhostButton("Cerrar") { onClose() }
            }
        }
    }
}
