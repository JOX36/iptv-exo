package com.jox3.iptvexo.tv.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jox3.iptvexo.tv.data.Account
import com.jox3.iptvexo.tv.data.CloudSync
import com.jox3.iptvexo.tv.data.Vault
import kotlinx.coroutines.launch
import com.jox3.iptvexo.tv.data.Profile
import com.jox3.iptvexo.tv.data.ProfileStore
import com.jox3.iptvexo.tv.data.Profiles
import com.jox3.iptvexo.tv.ui.FocusSurface
import com.jox3.iptvexo.tv.ui.Jx
import com.jox3.iptvexo.tv.ui.TvTextField
import kotlinx.coroutines.delay

private sealed interface Mode {
    data object Pick : Mode
    data object Manage : Mode
    data class Edit(val profile: Profile?) : Mode
    data class Pin(val profile: Profile, val thenEdit: Boolean) : Mode
    data class Forgot(val profile: Profile) : Mode
    data class VaultSetup(val profile: Profile) : Mode
    data class Unlock(val profile: Profile) : Mode
}

private val PgDisplay = com.jox3.iptvexo.tv.ui.Display
private val PgBody = com.jox3.iptvexo.tv.ui.Body

/**
 * "¿Quién está viendo?": elegir, crear y editar perfiles (nombre, emoji, color y PIN opcional).
 * La misma pantalla sirve para la TV ([tv] = true, con el control) y para el celular (táctil).
 * [onCancel]: si se abrió desde el menú, Atrás vuelve al perfil que estaba.
 */
@Composable
fun ProfileGate(store: ProfileStore, tv: Boolean, onPick: (Profile) -> Unit, onCancel: (() -> Unit)? = null) {
    val ctx = LocalContext.current
    var mode by remember { mutableStateOf<Mode>(Mode.Pick) }
    var rememberHere by remember { mutableStateOf(store.remembered != null) }

    // Perfiles creados en otro equipo: se bajan al mostrar esta pantalla
    LaunchedEffect(Unit) { CloudSync.syncProfiles(ctx, store) }

    // Animación al entrar: el avatar elegido crece hasta llenar la pantalla
    var entering by remember { mutableStateOf<Profile?>(null) }
    val avatarBounds = remember { HashMap<String, androidx.compose.ui.geometry.Rect>() }
    var gateOrigin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    var gateSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }

    fun finish(p: Profile) {
        Profiles.current = store.byId(p.id) ?: p
        if (!tv) store.remembered = if (rememberHere) p.id else null
        onPick(store.byId(p.id) ?: p)
    }

    // El aviso del código JOX3 lo hace la app al entrar al perfil (VaultUnlockGate), siempre
    fun choose(p: Profile) { if (entering == null) entering = p }

    BackHandler(enabled = mode != Mode.Pick || onCancel != null) {
        if (mode == Mode.Pick) onCancel?.invoke() else mode = Mode.Pick
    }

    val zoom = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(entering) {
        val p = entering ?: return@LaunchedEffect
        zoom.snapTo(0f)
        zoom.animateTo(1f, androidx.compose.animation.core.tween(620, easing = androidx.compose.animation.core.FastOutSlowInEasing))
        ProfileEnter.reveal.value = store.byId(p.id) ?: p
        finish(p)
    }

    Box(Modifier.fillMaxSize().background(Jx.Bg).onGloballyPositioned {
        gateOrigin = it.localToWindow(androidx.compose.ui.geometry.Offset.Zero); gateSize = it.size
    }) {
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - zoom.value * 0.9f }) {
        when (val m = mode) {
            Mode.Pick, Mode.Manage -> PickScreen(
                store, tv, manage = m == Mode.Manage, rememberHere = rememberHere,
                onAvatarBounds = { id, r -> avatarBounds[id] = r },
                onRemember = { rememberHere = it },
                onProfile = { p ->
                    when {
                        m == Mode.Manage -> mode = if (p.hasPin) Mode.Pin(p, thenEdit = true) else Mode.Edit(p)
                        p.hasPin -> mode = Mode.Pin(p, thenEdit = false)
                        else -> choose(p)
                    }
                },
                onAdd = { mode = Mode.Edit(null) },
                onManage = { mode = if (m == Mode.Manage) Mode.Pick else Mode.Manage },
            )
            is Mode.Edit -> EditScreen(store, tv, m.profile, onDone = { mode = Mode.Manage },
                onVault = { p -> mode = Mode.VaultSetup(p) })
            is Mode.VaultSetup -> VaultScreen(store, tv, m.profile, onDone = { mode = Mode.Manage })
            is Mode.Unlock -> UnlockPrompt(store, tv, m.profile, onFinish = { finish(m.profile) })
            is Mode.Pin -> {
                var error by remember(m) { mutableStateOf("") }
                PinPad(tv, title = "PIN de ${m.profile.name}", subtitle = "Escribe los 4 números", error = error,
                    onComplete = { pin ->
                        if (store.checkPin(m.profile, pin)) {
                            if (m.thenEdit) mode = Mode.Edit(m.profile) else choose(m.profile)
                        } else error = "PIN incorrecto, intenta de nuevo"
                    },
                    onCancel = { mode = Mode.Pick },
                    extraLabel = "¿Olvidaste el PIN?", onExtra = { mode = Mode.Forgot(m.profile) })
            }
            is Mode.Forgot -> ForgotScreen(store, tv, m.profile, onDone = { mode = Mode.Pick })
        }
        }
        entering?.let { p ->
            // Si se escribió un PIN, el avatar ya no está en pantalla: crece desde el centro
            val r = avatarBounds[p.id]?.translate(-gateOrigin.x, -gateOrigin.y)?.takeIf { mode == Mode.Pick || mode == Mode.Manage }
            ProfileZoom(p, r, gateSize, zoom.value)
        }
    }
}

/** Para que la app, al abrir el perfil, se descubra desde su color (continuación de la animación). */
internal object ProfileEnter { val reveal = mutableStateOf<Profile?>(null) }

/** El avatar crece desde su lugar hasta tapar toda la pantalla con su color. */
@Composable
private fun ProfileZoom(p: Profile, from: androidx.compose.ui.geometry.Rect?, screen: androidx.compose.ui.unit.IntSize, t: Float) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val side = from?.width ?: with(density) { 112.dp.toPx() }
    val cx = from?.center?.x ?: (screen.width / 2f)
    val cy = from?.center?.y ?: (screen.height / 2f)
    val target = 2f * kotlin.math.hypot(screen.width.toFloat(), screen.height.toFloat()) / side + 1f
    val scale = 1f + (target - 1f) * t
    val sideDp = with(density) { side.toDp() }
    Box(
        Modifier
            .offset { androidx.compose.ui.unit.IntOffset((cx - side / 2).toInt(), (cy - side / 2).toInt()) }
            .size(sideDp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(CircleShape).background(Profiles.brush(p.color)),
        contentAlignment = Alignment.Center,
    ) {
        val img = Profiles.photoBitmap(p.photo)
        if (img != null) androidx.compose.foundation.Image(img, null, Modifier.fillMaxSize().graphicsLayer { alpha = (1f - t * 2.2f).coerceIn(0f, 1f) },
            contentScale = androidx.compose.ui.layout.ContentScale.Crop)
        else BasicText(p.emoji, modifier = Modifier.graphicsLayer { alpha = (1f - t * 2.2f).coerceIn(0f, 1f) },
            style = TextStyle(fontSize = (sideDp.value * 0.46f).sp, textAlign = TextAlign.Center))
    }
}

/** Al entrar al perfil: su color tapa la pantalla y se desvanece mostrando el contenido. */
@Composable
private fun ProfileReveal() {
    val p = ProfileEnter.reveal.value ?: return
    val a = remember(p) { androidx.compose.animation.core.Animatable(1f) }
    LaunchedEffect(p) {
        delay(120)
        a.animateTo(0f, androidx.compose.animation.core.tween(520, easing = androidx.compose.animation.core.LinearOutSlowInEasing))
        ProfileEnter.reveal.value = null
    }
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = a.value }.background(Profiles.brush(p.color)), contentAlignment = Alignment.Center) {
        BasicText(p.emoji, modifier = Modifier.graphicsLayer { val k = 1f + (1f - a.value) * 0.6f; scaleX = k; scaleY = k; alpha = a.value },
            style = TextStyle(fontSize = 64.sp, textAlign = TextAlign.Center))
    }
}

// ───────────────────────── Elegir ─────────────────────────

@Composable
private fun PickScreen(
    store: ProfileStore, tv: Boolean, manage: Boolean, rememberHere: Boolean,
    onRemember: (Boolean) -> Unit, onProfile: (Profile) -> Unit, onAdd: () -> Unit, onManage: () -> Unit,
    onAvatarBounds: (String, androidx.compose.ui.geometry.Rect) -> Unit = { _, _ -> },
) {
    val first = remember { FocusRequester() }
    LaunchedEffect(manage) { if (tv) { delay(120); runCatching { first.requestFocus() } } }
    val size = if (tv) 118.dp else 92.dp
    val tiles: List<@Composable () -> Unit> = buildList {
        store.list.forEachIndexed { i, p ->
            add {
                ProfileTile(tv, p, size, manage, if (i == 0) Modifier.focusRequester(first) else Modifier,
                    onBounds = { r -> onAvatarBounds(p.id, r) }) { onProfile(p) }
            }
        }
        if (store.canAdd) add { AddTile(tv, size, onAdd) }
    }

    Column(
        Modifier.fillMaxSize().then(if (tv) Modifier else Modifier.verticalScroll(rememberScrollState()))
            .padding(horizontal = if (tv) 48.dp else 20.dp, vertical = if (tv) 36.dp else 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = if (tv) Arrangement.Center else Arrangement.Top,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt("JOX3", 22, Jx.Accent, display = true)
            Spacer(Modifier.width(6.dp))
            Txt(com.jox3.iptvexo.AppMode.brand, 22, Jx.Text, display = true)
        }
        Spacer(Modifier.height(if (tv) 24.dp else 36.dp))
        Txt(if (manage) "Administrar perfiles" else "¿Quién está viendo?", if (tv) 34 else 30, Jx.Text, display = true)
        Spacer(Modifier.height(6.dp))
        Txt(if (manage) "Elige un perfil para cambiar su nombre, avatar, color o PIN"
            else "Toca tu perfil", if (tv) 15 else 15, Jx.Muted, center = true)
        Spacer(Modifier.height(if (tv) 32.dp else 32.dp))

        if (tv) {
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) { tiles.forEach { it() } }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                tiles.chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) { row.forEach { it() } }
                }
            }
        }

        Spacer(Modifier.height(if (tv) 32.dp else 36.dp))
        if (!tv && !manage) {
            Toggle(tv, "Recordar en este celular", "Entra directo a tu perfil", rememberHere) { onRemember(!rememberHere) }
            Spacer(Modifier.height(12.dp))
        }
        Btn(tv, if (manage) "Listo" else "Administrar perfiles", primary = manage, onClick = onManage)
    }
}

@Composable
private fun ProfileTile(tv: Boolean, p: Profile, size: Dp, manage: Boolean, modifier: Modifier,
                        onBounds: (androidx.compose.ui.geometry.Rect) -> Unit = {}, onClick: () -> Unit) {
    Press(tv, onClick, modifier, scale = 1.08f) { f ->
        Column(Modifier.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Avatar(p.emoji, p.color, size, ring = f, lock = p.hasPin, edit = manage, photo = p.photo,
                modifier = Modifier.onGloballyPositioned { onBounds(it.boundsInWindow()) })
            Spacer(Modifier.height(10.dp))
            Box(Modifier.widthIn(max = size + 8.dp)) {
                Txt(p.name, if (tv) 16 else 15, if (f || !tv) Jx.Text else Jx.Muted, bold = true, maxLines = 1, center = true)
            }
        }
    }
}

@Composable
private fun AddTile(tv: Boolean, size: Dp, onClick: () -> Unit) {
    Press(tv, onClick, scale = 1.08f) { f ->
        Column(Modifier.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier.size(size).border(if (f) 3.dp else 2.dp, if (f) Jx.Accent else Jx.Line, CircleShape),
                contentAlignment = Alignment.Center,
            ) { Txt("+", (size.value * 0.42f).toInt(), if (f) Jx.Accent else Jx.Muted) }
            Spacer(Modifier.height(10.dp))
            Txt("Agregar", if (tv) 16 else 15, if (f) Jx.Text else Jx.Muted, maxLines = 1)
        }
    }
}

@Composable
private fun Avatar(emoji: String, color: Long, size: Dp, ring: Boolean = false, lock: Boolean = false, edit: Boolean = false,
                   modifier: Modifier = Modifier, photo: String = "") {
    // Redondo, con color profundo y aro cian al elegirlo (estilo de las apps de streaming)
    Box(modifier.size(size)) {
        Box(
            Modifier.fillMaxSize()
                .then(if (ring) Modifier.border(3.dp, Jx.Accent, CircleShape) else Modifier)
                .padding(if (ring) 5.dp else 0.dp)
                .clip(CircleShape).background(Profiles.brush(color)),
            contentAlignment = Alignment.Center,
        ) {
            val img = Profiles.photoBitmap(photo)
            if (img != null) androidx.compose.foundation.Image(img, null, Modifier.fillMaxSize(),
                contentScale = androidx.compose.ui.layout.ContentScale.Crop)
            else BasicText(emoji, style = TextStyle(fontSize = (size.value * 0.46f).sp, textAlign = TextAlign.Center))
            if (edit) Box(Modifier.fillMaxSize().background(Color(0x88070A0F)), contentAlignment = Alignment.Center) {
                BasicText("✏️", style = TextStyle(fontSize = (size.value * 0.26f).sp))
            }
        }
        if (lock) Box(
            Modifier.align(Alignment.BottomEnd).size(size * 0.28f).background(Color(0xFF0B1018), CircleShape)
                .border(2.dp, Jx.Bg, CircleShape),
            contentAlignment = Alignment.Center,
        ) { BasicText("🔒", style = TextStyle(fontSize = (size.value * 0.12f).sp)) }
    }
}

// ───────────────────────── Crear / editar ─────────────────────────

@Composable
private fun EditScreen(store: ProfileStore, tv: Boolean, profile: Profile?, onDone: () -> Unit, onVault: (Profile) -> Unit) {
    var name by remember { mutableStateOf(profile?.name.orEmpty()) }
    var emoji by remember { mutableStateOf(profile?.emoji ?: Profiles.EMOJIS.shuffled().first()) }
    var color by remember { mutableStateOf(profile?.color ?: Profiles.COLORS.shuffled().first()) }
    var photo by remember { mutableStateOf(profile?.photo.orEmpty()) }
    var kids by remember { mutableStateOf(profile?.kids == true) }
    var photoError by remember { mutableStateOf("") }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // Galería del celular (selector de fotos del sistema: no pide permisos)
    val pickPhoto = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            val enc = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { Profiles.encodePhoto(ctx, uri) }
            if (enc != null) { photo = enc; photoError = "" } else photoError = "No se pudo usar esa foto"
        }
    }
    var newPin by remember { mutableStateOf<String?>(null) }
    var removePin by remember { mutableStateOf(false) }
    var pinStep by remember { mutableStateOf(0) }       // 0 nada · 1 escribir · 2 repetir
    var firstPin by remember { mutableStateOf("") }
    var pinError by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf(false) }
    val hasPin = newPin != null || (profile?.hasPin == true && !removePin)

    if (pinStep > 0) {
        BackHandler { pinStep = 0 }
        PinPad(tv, title = if (pinStep == 1) "Nuevo PIN" else "Repite el PIN",
            subtitle = if (pinStep == 1) "4 números que solo sepa esta persona" else "Para confirmar", error = pinError,
            onComplete = { pin ->
                if (pinStep == 1) { firstPin = pin; pinStep = 2; pinError = "" }
                else if (pin == firstPin) { newPin = pin; removePin = false; pinStep = 0; pinError = "" }
                else { pinStep = 1; pinError = "No coinciden, escríbelo otra vez" }
            },
            onCancel = { pinStep = 0; pinError = "" })
        return
    }

    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (tv) { delay(120); runCatching { first.requestFocus() } } }

    fun save() {
        if (profile == null) store.add(name, emoji, color, newPin, photo, kids)
        else store.update(profile, name, emoji, color, when {
            newPin != null -> store.hashPin(profile.id, newPin!!)
            removePin -> ""
            else -> profile.pinHash
        }, photo, kids)
        onDone()
    }

    val form: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(if (tv) 14.dp else 16.dp)) {
            if (tv) TvTextField("Nombre", name, { name = it.take(20) }, Modifier.widthIn(max = 420.dp).focusRequester(first),
                placeholder = "Ej.: María")
            else PhoneField("Nombre", name, { name = it.take(20) }, placeholder = "Ej.: María")

            Txt("Avatar", 13, Jx.TextSoft)
            if (!tv) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Btn(tv, if (photo.isEmpty()) "📷 Usar una foto" else "📷 Cambiar foto") {
                    pickPhoto.launch(androidx.activity.result.PickVisualMediaRequest(
                        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
                }
                if (photo.isNotEmpty()) Btn(tv, "Quitar foto") { photo = "" }
            }
            if (photoError.isNotEmpty()) Txt(photoError, 13, Jx.Live)
            if (photo.isNotEmpty()) Txt("Con foto, el emoji no se muestra. Toca un emoji para volver a él.", 12, Jx.Faint)
            // Temas de avatares: se abre en el del avatar actual
            var theme by remember { mutableStateOf(Profiles.AVATARS.indexOfFirst { emoji in it.second }.coerceAtLeast(0)) }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Profiles.AVATARS.forEachIndexed { i, (label, _) ->
                    Press(tv, { theme = i }, shape = RoundedCornerShape(16.dp)) { f ->
                        Box(Modifier.clip(RoundedCornerShape(16.dp))
                            .background(if (i == theme) Jx.Accent else Jx.Surface)
                            .then(if (f) Modifier.border(2.dp, Jx.Text, RoundedCornerShape(16.dp)) else Modifier)
                            .padding(horizontal = 12.dp, vertical = 6.dp)) {
                            Txt(label, 13, if (i == theme) Jx.OnAccent else Jx.TextSoft, bold = i == theme, maxLines = 1)
                        }
                    }
                }
            }
            val perRow = if (tv) 9 else 6
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Profiles.AVATARS[theme].second.chunked(perRow).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { e ->
                            Press(tv, { emoji = e; photo = "" }, shape = CircleShape) { f ->
                                Box(
                                    Modifier.size(if (tv) 42.dp else 44.dp).clip(CircleShape)
                                        .background(if (e == emoji && photo.isEmpty()) Profiles.brush(color) else androidx.compose.ui.graphics.SolidColor(Jx.Surface))
                                        .then(if (f || (e == emoji && photo.isEmpty())) Modifier.border(2.dp, if (f) Jx.Accent else Jx.Text, CircleShape) else Modifier),
                                    contentAlignment = Alignment.Center,
                                ) { BasicText(e, style = TextStyle(fontSize = if (tv) 21.sp else 22.sp)) }
                            }
                        }
                    }
                }
            }

            Txt("Color del fondo", 13, Jx.TextSoft)
            listOf("Profundos" to Profiles.COLORS, "Neón" to Profiles.NEON, "Mezclas" to Profiles.MIXES).forEach { (label, set) ->
                Txt(label, 12, Jx.Faint)
                Row(horizontalArrangement = Arrangement.spacedBy(if (tv) 10.dp else 5.dp)) {
                    set.forEach { c ->
                        val sel = if (Profiles.isMix(c)) color == c else Profiles.tone(color) == c && !Profiles.isMix(color)
                        Press(tv, { color = c }, shape = CircleShape) { f ->
                            Box(
                                Modifier.size(if (tv) 34.dp else 28.dp)
                                    .then(if (sel || f) Modifier.border(3.dp, if (f) Jx.Accent else Jx.Text, CircleShape) else Modifier)
                                    .padding(4.dp).clip(CircleShape).background(Profiles.brush(c))
                            )
                        }
                    }
                }
            }

            // Seguridad
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Jx.Surface)
                .border(1.dp, Jx.Line, RoundedCornerShape(14.dp)).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Txt("🔒 PIN", 15, Jx.Text, bold = true)
                Txt(if (hasPin) "Este perfil pide PIN para entrar" else "Sin PIN: cualquiera puede entrar", 13, Jx.Muted)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Btn(tv, if (hasPin) "Cambiar PIN" else "Poner PIN") { pinStep = 1; pinError = "" }
                    if (hasPin) Btn(tv, "Quitar PIN") { newPin = null; removePin = true }
                }
            }

            // Perfil infantil
            if (profile?.isMain != true) Toggle(tv, "🧸 Perfil infantil",
                if (kids) "Solo categorías para niños, sin contenido de adultos" else "Muestra todas las categorías", kids) { kids = !kids }

            if (profile != null) {
                val withVault = (store.byId(profile.id) ?: profile).vaultId.isNotEmpty()
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Jx.Surface)
                    .border(1.dp, Jx.Line, RoundedCornerShape(14.dp)).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Txt("☁️ Servidores en la nube", 15, Jx.Text, bold = true)
                    Txt(if (withVault) "Se guardan con tu código JOX3" else "Llévalos a cualquier equipo con un código", 13, Jx.Muted)
                    Btn(tv, if (withVault) "Mis servidores en la nube" else "Guardar mis servidores") { onVault(profile) }
                }
            }

            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Btn(tv, "Guardar", primary = true) { save() }
                Btn(tv, "Cancelar", onClick = onDone)
                if (profile != null && !profile.isMain) {
                    Btn(tv, if (confirmDelete) "¿Seguro? Oprime otra vez" else "Eliminar perfil", danger = true) {
                        if (confirmDelete) { store.delete(profile); onDone() } else confirmDelete = true
                    }
                }
            }
            if (profile?.isMain == true) Txt("El perfil principal no se puede eliminar", 12, Jx.Faint)
        }
    }

    if (tv) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 56.dp, vertical = 28.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(48.dp),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Avatar(emoji, color, 150.dp, lock = hasPin, photo = photo)
                Spacer(Modifier.height(12.dp))
                Txt(name.ifBlank { "Nuevo perfil" }, 18, Jx.Text, bold = true, maxLines = 1)
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Txt(if (profile == null) "Agregar perfil" else "Editar perfil", 30, Jx.Text, display = true)
                Spacer(Modifier.height(14.dp))
                form()
            }
        }
    } else {
        Column(
            Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Txt(if (profile == null) "Agregar perfil" else "Editar perfil", 26, Jx.Text, display = true)
            Spacer(Modifier.height(18.dp))
            Avatar(emoji, color, 112.dp, lock = hasPin, photo = photo)
            Spacer(Modifier.height(20.dp))
            Box(Modifier.fillMaxWidth()) { form() }
        }
    }
}

// ───────────────────────── PIN ─────────────────────────

@Composable
private fun PinPad(
    tv: Boolean, title: String, subtitle: String, error: String,
    onComplete: (String) -> Unit, onCancel: () -> Unit,
    extraLabel: String? = null, onExtra: () -> Unit = {},
) {
    var entered by remember(title) { mutableStateOf("") }
    fun add(d: Char) {
        if (entered.length >= 4) return
        entered += d
        if (entered.length == 4) { val pin = entered; entered = ""; onComplete(pin) }
    }
    val first = remember { FocusRequester() }
    LaunchedEffect(title) { if (tv) { delay(120); runCatching { first.requestFocus() } } }

    Column(
        Modifier.fillMaxSize()
            .onPreviewKeyEvent { ev ->
                // Los números del control remoto también sirven
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val kc = ev.nativeKeyEvent.keyCode
                when (kc) {
                    in android.view.KeyEvent.KEYCODE_0..android.view.KeyEvent.KEYCODE_9 -> { add('0' + (kc - android.view.KeyEvent.KEYCODE_0)); true }
                    android.view.KeyEvent.KEYCODE_DEL -> { entered = entered.dropLast(1); true }
                    else -> false
                }
            }
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Txt(title, if (tv) 28 else 26, Jx.Text, display = true, center = true)
        Spacer(Modifier.height(6.dp))
        Txt(subtitle, 14, Jx.Muted, center = true)
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            repeat(4) { i ->
                Box(Modifier.size(18.dp).clip(CircleShape)
                    .background(if (i < entered.length) Jx.Accent else Jx.Line))
            }
        }
        Spacer(Modifier.height(10.dp))
        Txt(error, 13, Jx.Live, center = true)
        Spacer(Modifier.height(10.dp))
        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "⌫", "0", "✕")
        Column(verticalArrangement = Arrangement.spacedBy(if (tv) 8.dp else 10.dp)) {
            keys.chunked(3).forEachIndexed { r, row ->
                Row(horizontalArrangement = Arrangement.spacedBy(if (tv) 10.dp else 14.dp)) {
                    row.forEachIndexed { c, k ->
                        val mod = if (r == 0 && c == 0) Modifier.focusRequester(first) else Modifier
                        Press(tv, {
                            when (k) {
                                "⌫" -> entered = entered.dropLast(1)
                                "✕" -> onCancel()
                                else -> add(k[0])
                            }
                        }, mod, shape = CircleShape, scale = 1.1f) { f ->
                            Box(
                                Modifier.size(if (tv) 52.dp else 68.dp).clip(CircleShape)
                                    .background(if (f) Jx.Text else Jx.Surface),
                                contentAlignment = Alignment.Center,
                            ) { Txt(k, if (tv) 20 else 24, if (f) Jx.Bg else Jx.Text, display = true) }
                        }
                    }
                }
            }
        }
        if (extraLabel != null) {
            Spacer(Modifier.height(14.dp))
            Btn(tv, extraLabel, onClick = onExtra)
        }
    }
}

/** Sin el PIN: con la contraseña de la cuenta IPTV se quita el PIN del perfil. */
@Composable
private fun ForgotScreen(store: ProfileStore, tv: Boolean, p: Profile, onDone: () -> Unit) {
    var pass by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (tv) { delay(120); runCatching { first.requestFocus() } } }
    fun check() {
        if (pass == store.account.pass) { store.update(p, p.name, p.emoji, p.color, ""); onDone() }
        else error = "La contraseña no coincide"
    }
    Column(
        Modifier.fillMaxSize().padding(horizontal = if (tv) 120.dp else 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Txt("¿Olvidaste el PIN de ${p.name}?", if (tv) 28 else 24, Jx.Text, display = true, center = true)
        Spacer(Modifier.height(8.dp))
        Txt("Escribe la contraseña de la cuenta IPTV y el PIN se quitará.", 14, Jx.Muted, center = true)
        Spacer(Modifier.height(20.dp))
        Box(Modifier.widthIn(max = 420.dp)) {
            if (tv) TvTextField("Contraseña de la cuenta", pass, { pass = it }, Modifier.focusRequester(first),
                password = true, onDone = { check() })
            else PhoneField("Contraseña de la cuenta", pass, { pass = it }, password = true)
        }
        Spacer(Modifier.height(8.dp))
        Txt(error, 13, Jx.Live, center = true)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Btn(tv, "Quitar PIN", primary = true) { check() }
            Btn(tv, "Cancelar", onClick = onDone)
        }
    }
}

// ───────────────────────── Código JOX3 ─────────────────────────

/** Activar, ver y cambiar los servidores que viajan con el perfil. */
@Composable
private fun VaultScreen(store: ProfileStore, tv: Boolean, profile: Profile, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val accounts = remember { com.jox3.iptvexo.tv.data.AccountStore(ctx) }
    val p = store.byId(profile.id) ?: profile
    var code by remember { mutableStateOf(Vault.localCode(ctx, p.vaultId)) }
    var device by remember { mutableStateOf(com.jox3.iptvexo.tv.data.ServerAccess.candidates(ctx, accounts.all(), p)) }
    var inVault by remember { mutableStateOf<List<Account>>(emptyList()) }
    var checked by remember { mutableStateOf(device.map { it.key }.toSet()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var info by remember { mutableStateOf("") }
    var typed by remember { mutableStateOf("") }
    var confirmOff by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (tv) { delay(150); runCatching { first.requestFocus() } } }

    // Con el código en este equipo: traer lo que hay en la nube
    LaunchedEffect(code) {
        val c = code ?: return@LaunchedEffect
        busy = true; error = ""
        runCatching { Vault.fetch(c) }
            .onSuccess { r ->
                val before = accounts.all().map { it.key }.toSet()
                accounts.addAll(r.servers)
                com.jox3.iptvexo.tv.data.ServerAccess.claimFromVault(ctx, p, r.servers, r.servers.map { it.key }.toSet() - before, accounts)
                device = com.jox3.iptvexo.tv.data.ServerAccess.candidates(ctx, accounts.all(), p)
                inVault = r.servers; checked = r.servers.map { it.key }.toSet()
            }
            .onFailure { e -> if (e !is Vault.NotFound) error = e.message ?: "No se pudo conectar" }
        busy = false
    }
    val all = (inVault + device).distinctBy { it.key }

    fun upload(c: String, isNew: Boolean) {
        val chosen = all.filter { it.key in checked }
        if (chosen.isEmpty()) { error = "Elige al menos un servidor"; return }
        busy = true; error = ""; info = ""
        scope.launch {
            val ok = Vault.upload(c, chosen, p.id)
            if (ok) {
                val id = Vault.derive(c).id
                Vault.saveLocal(ctx, id, c)
                store.setVault(p, id, chosen.size)
                com.jox3.iptvexo.tv.data.ServerAccess.setVaultKeys(ctx, p.id, chosen.map { it.key }.toSet())
                inVault = chosen
                if (isNew) code = c
                info = "Guardado ✓ (${chosen.size} servidor${if (chosen.size == 1) "" else "es"})"
                // Que el aviso del código llegue a la nube de todos los servidores de este equipo
                CloudSync.syncAllProfiles(ctx, except = store.account)
            } else error = "No se pudo guardar. Revisa el internet"
            busy = false
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = if (tv) 80.dp else 20.dp, vertical = if (tv) 32.dp else 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Txt("☁️ Mis servidores en la nube", if (tv) 28 else 24, Jx.Text, display = true)
        val c = code
        when {
            // 1. Aún no tiene código
            p.vaultId.isEmpty() && c == null -> {
                Txt("Tus servidores se guardan cifrados con un código que solo tú conoces. En otro equipo " +
                    "escribes el código y se cargan solos. Nadie más puede verlos, ni siquiera desde la nube.", 14, Jx.Muted)
                Txt("Elige qué servidores guardar:", 14, Jx.TextSoft, bold = true)
                ServerChecklist(tv, all, checked, first) { k -> checked = if (k in checked) checked - k else checked + k }
                Btn(tv, if (busy) "Guardando…" else "Crear mi código y guardar", primary = true) { if (!busy) upload(Vault.newCode(), isNew = true) }
            }
            // 2. Ya tiene código, creado en otro equipo
            c == null -> {
                Txt("Este perfil ya guarda ${p.vaultCount} servidor${if (p.vaultCount == 1) "" else "es"} con un código JOX3. " +
                    "Escríbelo para verlos y cambiarlos desde aquí.", 14, Jx.Muted)
                CodeField(tv, typed, { typed = it }, Modifier.focusRequester(first)) {}
                Btn(tv, if (busy) "Revisando…" else "Continuar", primary = true) {
                    val n = Vault.normalize(typed)
                    if (n == null) { error = "El código tiene 10 letras y números (JX-XXXXX-XXXXX)"; return@Btn }
                    busy = true; error = ""
                    scope.launch {
                        if (Vault.derive(n).id != p.vaultId) error = "Ese no es el código de este perfil"
                        else { Vault.saveLocal(ctx, p.vaultId, n); code = n }
                        busy = false
                    }
                }
            }
            // 3. Código en este equipo: verlo y elegir servidores
            else -> {
                Txt("Tu código JOX3", 14, Jx.TextSoft)
                Box(Modifier.clip(RoundedCornerShape(14.dp)).background(Jx.Surface).border(2.dp, Jx.Accent, RoundedCornerShape(14.dp))
                    .padding(horizontal = 22.dp, vertical = 14.dp)) {
                    Txt(Vault.pretty(c), if (tv) 30 else 26, Jx.Accent, display = true)
                }
                Txt("Anótalo o tómale una foto. Si se pierde no se puede recuperar; desde un equipo donde ya " +
                    "estés adentro lo puedes volver a ver aquí.", 13, Jx.Muted)
                Txt("Servidores guardados:", 14, Jx.TextSoft, bold = true)
                ServerChecklist(tv, all, checked, first) { k -> checked = if (k in checked) checked - k else checked + k }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Btn(tv, if (busy) "Guardando…" else "Guardar cambios", primary = true) { if (!busy) upload(c, isNew = false) }
                    Btn(tv, if (confirmOff) "¿Seguro? Oprime otra vez" else "Dejar de guardar en la nube", danger = true) {
                        if (!confirmOff) { confirmOff = true; return@Btn }
                        busy = true
                        scope.launch {
                            if (Vault.delete(c)) {
                                Vault.forgetLocal(ctx, p.vaultId); store.setVault(p, "", 0)
                                com.jox3.iptvexo.tv.data.ServerAccess.release(ctx, p); onDone()
                            } else error = "No se pudo. Revisa el internet"
                            busy = false
                        }
                    }
                }
            }
        }
        if (error.isNotEmpty()) Txt(error, 13, Jx.Live)
        if (info.isNotEmpty()) Txt(info, 13, Jx.Ok)
        Btn(tv, "Volver", onClick = onDone)
    }
}

@Composable
private fun ServerChecklist(tv: Boolean, servers: List<Account>, checked: Set<String>, first: FocusRequester, onToggle: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (servers.isEmpty()) Txt("No hay servidores en este equipo", 13, Jx.Faint)
        servers.forEachIndexed { i, a ->
            val on = a.key in checked
            Press(tv, { onToggle(a.key) }, if (i == 0) Modifier.focusRequester(first) else Modifier, shape = RoundedCornerShape(12.dp)) { f ->
                Row(
                    Modifier.widthIn(min = 320.dp).clip(RoundedCornerShape(12.dp)).background(if (f) Jx.SurfaceHi else Jx.Surface)
                        .then(if (f) Modifier.border(2.dp, Jx.Accent, RoundedCornerShape(12.dp)) else Modifier)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(22.dp).clip(RoundedCornerShape(6.dp)).background(if (on) Jx.Accent else Jx.Line),
                        contentAlignment = Alignment.Center) { if (on) Txt("✓", 15, Jx.OnAccent, bold = true) }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Txt(a.label, 15, Jx.Text, bold = true, maxLines = 1)
                        Txt(a.user, 12, Jx.Muted, maxLines = 1)
                    }
                }
            }
        }
    }
}

/**
 * Al entrar a un perfil: si guarda servidores con un código JOX3 y este equipo aún no los
 * tiene, primero se trae lo último de la nube y se pide el código. Muestra [content] mientras tanto
 * (o cuando no hace falta).
 */
@Composable
fun VaultUnlockGate(store: ProfileStore, tv: Boolean, profileId: String, onSwitch: (Account) -> Unit = {}, content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    var ask by remember(profileId) { mutableStateOf<Profile?>(null) }
    // Servidor recién agregado sin dueño: queda de este perfil en vez de esconderse (antes de mostrar nada)
    remember(profileId) {
        store.byId(profileId)?.let { p ->
            com.jox3.iptvexo.tv.data.ServerAccess.claimFresh(ctx, com.jox3.iptvexo.tv.data.AccountStore(ctx), p, store.account.key)
        }
    }
    /** Si este servidor no es de los que ve el perfil, se pasa al primero de los suyos. */
    fun checkVisible() {
        val p = store.byId(profileId) ?: return
        val accounts = com.jox3.iptvexo.tv.data.AccountStore(ctx)
        val vis = com.jox3.iptvexo.tv.data.ServerAccess.visible(ctx, accounts.all(), p)
        if (vis.isNotEmpty() && vis.none { it.key == store.account.key }) onSwitch(vis.first())
    }
    LaunchedEffect(profileId) {
        fun needs(p: Profile?) = p != null && Vault.needsUnlock(ctx, p)
        checkVisible()
        if (needs(store.byId(profileId))) { ask = store.byId(profileId); return@LaunchedEffect }
        // Puede que el código se haya creado en otro equipo hace poco: traer los perfiles y revisar otra vez
        CloudSync.syncProfiles(ctx, store)
        if (needs(store.byId(profileId))) ask = store.byId(profileId)
        // Que el resto de servidores de este equipo también se enteren (perfiles, códigos…)
        delay(3000)
        CloudSync.syncAllProfiles(ctx, except = store.account)
    }
    val a = ask
    Box(Modifier.fillMaxSize()) {
        if (a != null) Box(Modifier.fillMaxSize().background(Jx.Bg)) { UnlockPrompt(store, tv, a, onFinish = { ask = null; checkVisible() }) }
        else content()
        ProfileReveal()
    }
}

/** Al elegir un perfil con código JOX3 en un equipo que aún no tiene sus servidores. */
@Composable
private fun UnlockPrompt(store: ProfileStore, tv: Boolean, p: Profile, onFinish: () -> Unit) {
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var typed by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (tv) { delay(150); runCatching { first.requestFocus() } } }
    fun go() {
        val n = Vault.normalize(typed) ?: run { error = "El código tiene 10 letras y números (JX-XXXXX-XXXXX)"; return }
        busy = true; error = ""
        scope.launch {
            try {
                if (Vault.derive(n).id != p.vaultId) error = "Ese no es el código de ${p.name}"
                else {
                    val r = Vault.fetch(n)
                    val accounts = com.jox3.iptvexo.tv.data.AccountStore(ctx)
                    val before = accounts.all().map { it.key }.toSet()
                    accounts.addAll(r.servers)
                    // Los que llegaron con el código son de esta persona: no se mezclan con los de la casa
                    com.jox3.iptvexo.tv.data.ServerAccess.claimFromVault(ctx, p, r.servers, r.servers.map { it.key }.toSet() - before, accounts)
                    Vault.saveLocal(ctx, p.vaultId, n)
                    onFinish()
                }
            } catch (e: Exception) { error = e.message ?: "No se pudo conectar" }
            busy = false
        }
    }
    Column(
        Modifier.fillMaxSize().padding(horizontal = if (tv) 120.dp else 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Avatar(p.emoji, p.color, if (tv) 96.dp else 88.dp)
        Spacer(Modifier.height(14.dp))
        Txt("Hola, ${p.name}", if (tv) 28 else 26, Jx.Text, display = true, center = true)
        Spacer(Modifier.height(6.dp))
        Txt("Tu perfil tiene ${p.vaultCount} servidor${if (p.vaultCount == 1) "" else "es"} guardado${if (p.vaultCount == 1) "" else "s"}. " +
            "Escribe tu código JOX3 para agregarlos a este equipo.", 14, Jx.Muted, center = true)
        Spacer(Modifier.height(18.dp))
        Box(Modifier.widthIn(max = 420.dp)) { CodeField(tv, typed, { typed = it }, Modifier.focusRequester(first)) { go() } }
        Spacer(Modifier.height(8.dp))
        Txt(error, 13, Jx.Live, center = true)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Btn(tv, if (busy) "Revisando…" else "Agregar servidores", primary = true) { if (!busy) go() }
            Btn(tv, "Ahora no") { Vault.skippedThisLaunch.add(p.vaultId); onFinish() }
        }
        Spacer(Modifier.height(10.dp))
        Btn(tv, "No volver a preguntar en este equipo") { Vault.dismiss(ctx, p.vaultId); onFinish() }
    }
}

/**
 * Entrar en un equipo nuevo con el código JOX3: se cargan todos los servidores guardados.
 * Se usa desde la pantalla de inicio de sesión (TV y celular).
 */
@Composable
fun VaultCodeLogin(tv: Boolean, onLogin: (Account) -> Unit, onCancel: () -> Unit) {
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var typed by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (tv) { delay(150); runCatching { first.requestFocus() } } }
    BackHandler(onBack = onCancel)
    fun go() {
        val n = Vault.normalize(typed) ?: run { error = "El código tiene 10 letras y números (JX-XXXXX-XXXXX)"; return }
        busy = true; error = ""
        scope.launch {
            try {
                val r = Vault.fetch(n)
                if (r.servers.isEmpty()) error = "Ese código no tiene servidores guardados"
                else {
                    val accounts = com.jox3.iptvexo.tv.data.AccountStore(ctx)
                    val before = accounts.all().map { it.key }.toSet()
                    accounts.addAll(r.servers)
                    if (r.profileId.isNotEmpty()) {
                        com.jox3.iptvexo.tv.data.ServerAccess.setVaultKeys(ctx, r.profileId, r.servers.map { it.key }.toSet())
                        r.servers.filter { it.key !in before }.forEach { com.jox3.iptvexo.tv.data.ServerAccess.setOwner(ctx, it.key, r.profileId) }
                    }
                    Vault.saveLocal(ctx, Vault.derive(n).id, n)
                    onLogin(r.servers.first())
                }
            } catch (e: Exception) { error = e.message ?: "No se pudo conectar" }
            busy = false
        }
    }
    Column(
        Modifier.fillMaxSize().background(Jx.Bg).padding(horizontal = if (tv) 120.dp else 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Txt("Entrar con tu código JOX3", if (tv) 30 else 26, Jx.Text, display = true, center = true)
        Spacer(Modifier.height(6.dp))
        Txt("Se cargan los servidores que guardaste desde tu perfil en otro equipo.", 14, Jx.Muted, center = true)
        Spacer(Modifier.height(20.dp))
        Box(Modifier.widthIn(max = 420.dp)) { CodeField(tv, typed, { typed = it }, Modifier.focusRequester(first)) { go() } }
        Spacer(Modifier.height(8.dp))
        Txt(error, 13, Jx.Live, center = true)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Btn(tv, if (busy) "Buscando…" else "Entrar", primary = true) { if (!busy) go() }
            Btn(tv, "Volver", onClick = onCancel)
        }
    }
}

@Composable
private fun CodeField(tv: Boolean, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, onDone: () -> Unit) {
    val clean: (String) -> Unit = { onChange(it.uppercase().take(16)) }
    if (tv) TvTextField("Código JOX3", value, clean, modifier.fillMaxWidth(), placeholder = "JX-XXXXX-XXXXX",
        keyboardType = KeyboardType.Ascii, onDone = onDone)
    else PhoneField("Código JOX3", value, clean, placeholder = "JX-XXXXX-XXXXX")
}

// ───────────────────────── Piezas ─────────────────────────

/** Elemento que se elige con el control (TV) o con el dedo (celular). */
@Composable
private fun Press(
    tv: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(16.dp), scale: Float = 1.04f,
    content: @Composable (focused: Boolean) -> Unit,
) {
    if (tv) {
        var focused by remember { mutableStateOf(false) }
        FocusSurface(
            onClick = onClick, modifier = modifier.onFocusChanged { focused = it.isFocused }, shape = shape,
            focusedScale = scale, container = Color.Transparent, focusedContainer = Color.Transparent, ring = false,
        ) { content(focused) }
    } else {
        Box(modifier.clip(shape).clickable(onClick = onClick)) { content(false) }
    }
}

@Composable
private fun Btn(tv: Boolean, label: String, primary: Boolean = false, danger: Boolean = false, onClick: () -> Unit) {
    Press(tv, onClick, shape = RoundedCornerShape(12.dp)) { f ->
        val bg = when {
            f -> Jx.Text
            primary -> Jx.Accent
            else -> Jx.Surface
        }
        val fg = when {
            f || primary -> Jx.Bg
            danger -> Jx.Live
            else -> Jx.TextSoft
        }
        Box(Modifier.clip(RoundedCornerShape(12.dp)).background(bg)
            .padding(horizontal = if (tv) 18.dp else 18.dp, vertical = if (tv) 10.dp else 12.dp)) {
            Txt(label, if (tv) 14 else 15, fg, bold = true, maxLines = 1)
        }
    }
}

@Composable
private fun Toggle(tv: Boolean, title: String, sub: String, on: Boolean, onClick: () -> Unit) {
    Press(tv, onClick, Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) { f ->
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (f) Jx.SurfaceHi else Jx.Surface)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Txt(title, 15, Jx.Text, bold = true)
                Txt(sub, 12, Jx.Muted)
            }
            Box(Modifier.size(width = 46.dp, height = 26.dp).clip(RoundedCornerShape(13.dp))
                .background(if (on) Jx.Accent else Jx.Line).padding(3.dp)) {
                Box(Modifier.align(if (on) Alignment.CenterEnd else Alignment.CenterStart).size(20.dp)
                    .background(if (on) Jx.OnAccent else Jx.Faint, CircleShape))
            }
        }
    }
}

@Composable
private fun PhoneField(label: String, value: String, onChange: (String) -> Unit, placeholder: String = "", password: Boolean = false) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        Txt(label, 13, Jx.TextSoft)
        BasicTextField(
            value = value, onValueChange = onChange, singleLine = true,
            textStyle = TextStyle(color = Jx.Text, fontSize = 16.sp, fontFamily = PgBody),
            cursorBrush = SolidColor(Jx.Accent),
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else KeyboardType.Text),
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Jx.Surface)
                .border(1.dp, Jx.Line, RoundedCornerShape(12.dp)).padding(horizontal = 14.dp, vertical = 14.dp),
            decorationBox = { inner ->
                Box { if (value.isEmpty()) Txt(placeholder, 16, Jx.Faint); inner() }
            },
        )
    }
}

@Composable
private fun Txt(
    text: String, size: Int, color: Color, display: Boolean = false, bold: Boolean = false,
    center: Boolean = false, maxLines: Int = Int.MAX_VALUE,
) {
    BasicText(
        text, maxLines = maxLines,
        style = TextStyle(
            color = color, fontSize = size.sp, fontFamily = if (display) PgDisplay else PgBody,
            fontWeight = if (display) FontWeight.Bold else if (bold) FontWeight.SemiBold else FontWeight.Normal,
            textAlign = if (center) TextAlign.Center else TextAlign.Start,
        ),
    )
}


/** Avatar pequeño del perfil (menú de la TV y barra del celular): foto, o emoji sobre su color. */
@Composable
fun ProfileBadge(p: Profile, size: Dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).clip(CircleShape).background(Profiles.brush(p.color)), contentAlignment = Alignment.Center) {
        val img = Profiles.photoBitmap(p.photo)
        if (img != null) androidx.compose.foundation.Image(img, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
        else BasicText(p.emoji, style = TextStyle(fontSize = (size.value * 0.5f).sp, textAlign = TextAlign.Center))
    }
}
