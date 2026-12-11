package com.jox3.iptvexo.watch

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jox3.iptvexo.phone.PButton
import com.jox3.iptvexo.phone.PType
import com.jox3.iptvexo.phone.PhoneTheme
import com.jox3.iptvexo.tv.data.AccountStore
import com.jox3.iptvexo.tv.data.M3uLists
import com.jox3.iptvexo.tv.data.ServerHub
import com.jox3.iptvexo.tv.data.Vault
import com.jox3.iptvexo.tv.ui.Jx
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** JOX3 Vigilante: código JOX3 → estado → qué revisar. Sin reproductor. */
class WatchActivity : ComponentActivity() {
    private lateinit var updater: com.jox3.iptvexo.Updater

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        setContent { PhoneTheme { WatchApp(this) } }
        updater = com.jox3.iptvexo.Updater(this)
        updater.checkOnStartup()
        // Si estaba encendido (p. ej. se actualizó la app), sigue solo
        if (WatchConfig.enabled(this) && !WatchEngine.running) WatchService.start(this)
    }

    override fun onResume() { super.onResume(); updater.onResume() }

    fun batteryFree(): Boolean = Build.VERSION.SDK_INT < 23 ||
        (getSystemService(POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)

    @android.annotation.SuppressLint("BatteryLife")
    fun askBattery() {
        if (Build.VERSION.SDK_INT >= 23) runCatching {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
    }
}

private val Good = Color(0xFF39D98A)
private val Warn = Color(0xFFFFC861)
private val Bad = Color(0xFFFF5470)
private val CardBg = Color(0xFF0E1A26)

@Composable
private fun WatchApp(act: WatchActivity) {
    val ctx = LocalContext.current
    var hasLists by remember { mutableStateOf(WatchEngine.accounts(ctx).isNotEmpty()) }
    var screen by remember { mutableStateOf("status") }
    Box(Modifier.fillMaxSize().background(Jx.Bg).statusBarsPadding().navigationBarsPadding()) {
        when {
            !hasLists -> SetupScreen { hasLists = true }
            screen == "cats" -> { BackHandler { screen = "status" }; CategoriesScreen { screen = "status" } }
            else -> StatusScreen(act, onCategories = { screen = "cats" }, onCode = { hasLists = false })
        }
    }
}

/** Primera vez: el código JOX3 trae tus listas (cifradas; la clave nunca sale del celular). */
@Composable
private fun SetupScreen(onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(22.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("🛰 JOX3 Vigilante", style = PType.Hero, color = Jx.Text)
        Text("Este celular va a probar los canales de tus listas y avisarles a las demás apps cuáles funcionan. " +
            "No reproduce nada: solo revisa.", style = PType.Body, color = Jx.TextSoft)
        Text("Escribe tu código JOX3 (el mismo de tus apps, tipo JX-XXXXX-XXXXX) para traer tus listas.", style = PType.Body, color = Jx.Muted)
        OutlinedTextField(code, { code = it.uppercase() }, singleLine = true, placeholder = { Text("JX-XXXXX-XXXXX") },
            textStyle = PType.H2, shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Jx.Accent, unfocusedBorderColor = Jx.Line,
                focusedTextColor = Jx.Text, unfocusedTextColor = Jx.Text, cursorColor = Jx.Accent),
            modifier = Modifier.fillMaxWidth())
        PButton(if (busy) "Buscando tus listas…" else "Traer mis listas", Modifier.fillMaxWidth()) {
            if (busy) return@PButton
            val c = Vault.normalize(code) ?: run { msg = "Ese código no se ve bien. Revísalo (son 10 letras y números)."; return@PButton }
            busy = true; msg = ""
            scope.launch {
                runCatching { Vault.fetch(c) }.onSuccess { content ->
                    val xs = content.servers.filter { !M3uLists.isList(it) }
                    AccountStore(ctx).addAll(xs)
                    WatchConfig.setCode(ctx, c)
                    if (xs.isEmpty()) msg = "Ese código no tiene listas de servidor." else onDone()
                }.onFailure { msg = it.message ?: "No se pudo traer las listas" }
                busy = false
            }
        }
        if (msg.isNotBlank()) Text(msg, style = PType.Body, color = Warn)
        Text("Las listas .m3u subidas a mano no se revisan (no tienen un servidor que las otras apps reconozcan).",
            style = PType.Small, color = Jx.Faint)
    }
}

@Composable
private fun StatusScreen(act: WatchActivity, onCategories: () -> Unit, onCode: () -> Unit) {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    var batteryOk by remember { mutableStateOf(act.batteryFree()) }
    LaunchedEffect(Unit) { while (true) { delay(5_000); tick++; batteryOk = act.batteryFree() } }
    // Carga las listas para mostrar cómo van aunque esté apagado
    LaunchedEffect(Unit) {
        WatchEngine.accounts(ctx).forEach { a -> runCatching { WatchEngine.catalog(ctx, a) } }
    }
    val on = WatchEngine.running
    val accounts = remember(tick) { WatchEngine.accounts(ctx) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text(if (on) "🟢 Vigilante activo" else "⏸ Vigilante detenido", style = PType.Hero, color = Jx.Text)
        }
        item {
            val (ok, slow, dead) = WatchEngine.totals()
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(CardBg).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Revisados hoy: ${WatchEngine.checkedToday}", style = PType.H2, color = Jx.Text)
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text("✅ Bien $ok", style = PType.Label, color = Good)
                    Text("🟡 Lentos $slow", style = PType.Label, color = Warn)
                    Text("🔴 Caídos $dead", style = PType.Label, color = Bad)
                }
                val up = WatchEngine.lastUpload
                Text(if (up == 0L) "Aún no se ha subido la libreta" else "Libreta subida hace " + ago(up), style = PType.Small, color = Jx.Muted)
                if (WatchEngine.lastNote.isNotBlank()) Text(WatchEngine.lastNote, style = PType.Small, color = Warn)
            }
        }
        item {
            PButton(if (on) "Detener" else "▶ Empezar a vigilar", Modifier.fillMaxWidth(), primary = !on) {
                if (on) WatchService.stop(ctx) else WatchService.start(ctx)
                tick++
            }
        }
        if (!batteryOk) item {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).border(1.dp, Warn, RoundedCornerShape(14.dp)).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("⚠ Para que siga con la pantalla apagada, permite que funcione sin ahorro de batería.", style = PType.Body, color = Jx.Text)
                PButton("Permitir", Modifier.fillMaxWidth(), primary = false) { act.askBattery() }
            }
        }
        item { PButton("☑ Qué revisar (categorías)", Modifier.fillMaxWidth(), primary = false) { onCategories() } }
        item { Text("TUS LISTAS", style = PType.Eyebrow, color = Jx.Accent, modifier = Modifier.padding(top = 6.dp)) }
        items(accounts, key = { it.key }) { a ->
            val s = WatchEngine.lists[a.key]
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(CardBg).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Lista ${ServerHub.letter(accounts, a)} · ${ServerHub.name(accounts, a)}", style = PType.Label, color = Jx.Text,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (s == null) Text("Cargando…", style = PType.Small, color = Jx.Muted)
                else {
                    Text("${s.selected} canales marcados · ✅ ${s.ok}  🟡 ${s.slow}  🔴 ${s.dead}", style = PType.Small, color = Jx.TextSoft)
                    val line = if (!on) "Detenido" else if (s.probing.isNotBlank()) "Probando: ${s.probing}" else s.status
                    Text(line, style = PType.Small, color = if (s.paused) Warn else Jx.Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        item {
            Spacer(Modifier.height(6.dp))
            PButton("Cambiar código JOX3", Modifier.fillMaxWidth(), primary = false) { onCode() }
            Text("Deja este celular conectado al cargador y al wifi de la casa. Si alguien está viendo con la misma lista, " +
                "el vigilante se pausa solo para no quitarle la conexión.", style = PType.Small, color = Jx.Faint, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

/** Una sección por lista, con todas sus categorías y su check (y el ritmo de cada una). */
@Composable
private fun CategoriesScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val accounts = remember { WatchEngine.accounts(ctx) }
    val open = remember { mutableStateMapOf<String, Boolean>() }
    var version by remember { mutableIntStateOf(0) }
    val loaded = remember { mutableStateMapOf<String, Boolean>() }
    LaunchedEffect(Unit) {
        accounts.forEach { a ->
            scope.launch {
                runCatching { WatchEngine.catalog(ctx, a) }
                loaded[a.key] = true
            }
        }
    }
    // Total y tiempo de la vuelta (cada lista va en paralelo: manda la más larga; ~7 s por canal)
    val totals = remember(version, loaded.size) {
        accounts.map { a ->
            val s = WatchEngine.lists[a.key]
            val r = WatchConfig.rhythms(ctx, a)
            s?.chans?.count { (r[it.categoryId] ?: 0) != WatchConfig.OFF } ?: 0
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("‹ Listo", style = PType.H2, color = Jx.Accent, modifier = Modifier.clickable {
                WatchEngine.recountAll(ctx); onBack()
            }.padding(end = 14.dp))
            Text("Qué revisar", style = PType.Hero, color = Jx.Text)
        }
        Text("Toca el ritmo de una categoría para cambiarlo: 🔥 seguido · 🔄 normal · 🌙 1 vez al día",
            style = PType.Small, color = Jx.Muted, modifier = Modifier.padding(horizontal = 16.dp))
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            accounts.forEachIndexed { ai, a ->
                val s = WatchEngine.lists[a.key]
                val isOpen = open[a.key] ?: (ai == 0)
                item(key = "h" + a.key) {
                    val fresh = WatchConfig.seenNew(ctx, a).size
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Jx.SurfaceHi)
                        .clickable { open[a.key] = !isOpen }.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text((if (isOpen) "▾ " else "▸ ") + "LISTA ${ServerHub.letter(accounts, a)} · ${ServerHub.name(accounts, a)}",
                                style = PType.Label, color = Jx.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            if (s != null && s.cats.isNotEmpty()) {
                                Text("Todo", style = PType.Label, color = Jx.Accent, modifier = Modifier.clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        val r = WatchConfig.rhythms(ctx, a)
                                        WatchConfig.setRhythms(ctx, a, s.cats.associate { it.id to ((r[it.id] ?: 0).takeIf { x -> x != 0 } ?: WatchConfig.NORMAL) })
                                        version++
                                    }.padding(horizontal = 10.dp, vertical = 4.dp))
                                Text("Nada", style = PType.Label, color = Jx.Muted, modifier = Modifier.clip(RoundedCornerShape(8.dp))
                                    .clickable { WatchConfig.setRhythms(ctx, a, s.cats.associate { it.id to WatchConfig.OFF }); version++ }
                                    .padding(horizontal = 10.dp, vertical = 4.dp))
                            }
                        }
                        Text(when {
                            s == null || (s.cats.isEmpty() && loaded[a.key] != true) -> "Cargando categorías…"
                            s.cats.isEmpty() -> "No se pudieron cargar las categorías de esta lista"
                            else -> "${s.cats.size} categorías · ${totals.getOrElse(ai) { 0 }} canales marcados" + if (fresh > 0) " · 🆕 $fresh nuevas sin decidir" else ""
                        }, style = PType.Small, color = if (fresh > 0) Warn else Jx.Muted)
                    }
                }
                if (isOpen && s != null) {
                    val counts = s.chans.groupingBy { it.categoryId }.eachCount()
                    val fresh = WatchConfig.seenNew(ctx, a)
                    items(s.cats, key = { a.key + "|" + it.id }) { c ->
                        val r = remember(version) { WatchConfig.rhythms(ctx, a)[c.id] ?: 0 }
                        val on = r != WatchConfig.OFF
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(CardBg)
                            .clickable { WatchConfig.setRhythm(ctx, a, c.id, if (on) WatchConfig.OFF else WatchConfig.NORMAL); version++ }
                            .padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(on, { WatchConfig.setRhythm(ctx, a, c.id, if (on) WatchConfig.OFF else WatchConfig.NORMAL); version++ },
                                colors = CheckboxDefaults.colors(checkedColor = Jx.Accent, uncheckedColor = Jx.Muted))
                            Column(Modifier.weight(1f)) {
                                Text((if (c.id in fresh) "🆕 " else "") + c.name, style = PType.Label, color = if (on) Jx.Text else Jx.Muted,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${counts[c.id] ?: 0} canales", style = PType.Tiny, color = Jx.Faint)
                            }
                            if (on) Text(WatchConfig.label(r), style = PType.Tiny, color = Jx.Text,
                                modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Jx.Line)
                                    .clickable { WatchConfig.setRhythm(ctx, a, c.id, if (r >= WatchConfig.LOW) WatchConfig.HOT else r + 1); version++ }
                                    .padding(horizontal = 8.dp, vertical = 5.dp))
                            Spacer(Modifier.width(4.dp))
                        }
                    }
                }
            }
        }
        // Total abajo
        val total = totals.sum()
        val longest = totals.maxOrNull() ?: 0
        val mins = longest * 7 / 60
        Column(Modifier.fillMaxWidth().background(Jx.SurfaceHi).padding(14.dp)) {
            Text("Total a revisar: $total canales", style = PType.H2, color = Jx.Text)
            Text("Vuelta completa ≈ " + (if (mins >= 60) "${mins / 60} h ${mins % 60} min" else "$mins min") +
                " (las listas se revisan al mismo tiempo)", style = PType.Small, color = Jx.Muted)
        }
    }
}

private fun ago(t: Long): String {
    val s = (System.currentTimeMillis() - t) / 1000
    return when { s < 60 -> "unos segundos"; s < 3600 -> "${s / 60} min"; else -> "${s / 3600} h" }
}
