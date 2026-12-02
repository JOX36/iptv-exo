package com.jox3.iptvexo.tv.data

import androidx.compose.ui.graphics.asImageBitmap
import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Perfil dentro de una cuenta IPTV: cada persona de la casa tiene su propio
 * "Seguir viendo", favoritos, canales recientes y búsquedas.
 */
data class Profile(
    val id: String,
    val name: String,
    val emoji: String,
    val color: Long,
    val pinHash: String = "",
    val created: Long = 0L,
    val ts: Long = 0L,
    val deleted: Boolean = false,
    /** Casillero del código JOX3 de esta persona ("" = no guarda servidores en la nube). */
    val vaultId: String = "",
    /** Cuántos servidores tiene guardados (para avisar en otros equipos). */
    val vaultCount: Int = 0,
    /** Foto propia (JPEG pequeño en base64, "" = usa el emoji). Viaja con el perfil a otros equipos. */
    val photo: String = "",
    /** Perfil infantil: solo categorías para niños. */
    val kids: Boolean = false,
) {
    val hasPin get() = pinHash.isNotEmpty()
    val isMain get() = id == Profiles.MAIN
}

object Profiles {
    /** El primer perfil: conserva todo lo que la cuenta ya tenía guardado. */
    const val MAIN = "principal"
    const val MAX = 5

    /** Colores profundos para el fondo del avatar (se ven elegantes y el emoji resalta). */
    val COLORS = listOf(
        0xFF9F1239L, 0xFF9A3412L, 0xFF854D0EL, 0xFF166534L, 0xFF0E7490L,
        0xFF1E40AFL, 0xFF5B21B6L, 0xFF9D174DL, 0xFF115E59L, 0xFF334155L,
    )

    /** Los colores de antes (muy chillones): los perfiles que ya los tenían se ven con su versión profunda. */
    private val LEGACY = listOf(
        0xFFFF3B6BL, 0xFFFF7A00L, 0xFFFFC400L, 0xFF22C55EL,
        0xFF00C2FFL, 0xFF3B82F6L, 0xFF8B5CF6L, 0xFFEC4899L,
    )

    /** Color con el que se pinta un avatar. */
    fun tone(color: Long): Long = LEGACY.indexOf(color).takeIf { it >= 0 }?.let { COLORS[it] } ?: color

    /** Neón: colores vivos y llamativos. */
    val NEON = listOf(
        0xFFFF2D95L, 0xFFFF3131L, 0xFFFF6B00L, 0xFFFFE600L, 0xFF39FF14L,
        0xFF00FFA3L, 0xFF00F0FFL, 0xFF2979FFL, 0xFFB026FFL, 0xFFFF00E5L,
    )

    /**
     * Mezclas (degradados de dos colores). Se guardan en el mismo número del color:
     * los 32 bits altos son el primer color y los bajos el segundo. Un color normal tiene
     * los altos en cero, así que los perfiles de antes siguen igual (y una versión vieja
     * de la app que no conozca las mezclas simplemente muestra el segundo color).
     */
    fun mix(a: Long, b: Long): Long = ((a and 0xFFFFFFFFL) shl 32) or (b and 0xFFFFFFFFL)
    fun isMix(c: Long) = (c ushr 32) != 0L
    val MIXES = listOf(
        mix(0xFFFF512FL, 0xFFDD2476L),   // atardecer
        mix(0xFFF12711L, 0xFFF5AF19L),   // fuego
        mix(0xFFFC466BL, 0xFF3F5EFBL),   // miami
        mix(0xFF00C6FFL, 0xFF0072FFL),   // océano
        mix(0xFF00F5A0L, 0xFF00D9F5L),   // menta
        mix(0xFF7F00FFL, 0xFFE100FFL),   // galaxia
        mix(0xFFFF00CCL, 0xFF333399L),   // neón noche
        mix(0xFF11998EL, 0xFF38EF7DL),   // selva
        mix(0xFFFDC830L, 0xFFF37335L),   // mango
        mix(0xFF141E30L, 0xFF243B55L),   // medianoche
    )

    /** Pintura del fondo del avatar: un color o una mezcla. */
    fun brush(color: Long): androidx.compose.ui.graphics.Brush =
        if (isMix(color)) androidx.compose.ui.graphics.Brush.linearGradient(listOf(
            androidx.compose.ui.graphics.Color((color ushr 32).toInt()),
            androidx.compose.ui.graphics.Color((color and 0xFFFFFFFFL).toInt())))
        else androidx.compose.ui.graphics.SolidColor(androidx.compose.ui.graphics.Color(tone(color).toInt()))

    /** Foto del perfil lista para pintar (se decodifica una vez). */
    private val photoCache = android.util.LruCache<String, androidx.compose.ui.graphics.ImageBitmap>(8)
    fun photoBitmap(b64: String): androidx.compose.ui.graphics.ImageBitmap? {
        if (b64.isBlank()) return null
        photoCache.get(b64)?.let { return it }
        return runCatching {
            val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()?.asImageBitmap()?.also { photoCache.put(b64, it) }
    }

    /**
     * Foto elegida → cuadrada (centro), 192×192, JPEG liviano en base64 (~10 KB) para que
     * viaje con el perfil.
     */
    fun encodePhoto(ctx: android.content.Context, uri: android.net.Uri): String? = runCatching {
        val src: android.graphics.Bitmap = if (android.os.Build.VERSION.SDK_INT >= 28) {
            android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(ctx.contentResolver, uri)) { d, info, _ ->
                val s = info.size; val k = maxOf(1, minOf(s.width, s.height) / 384)
                d.setTargetSize(s.width / k, s.height / k)
                d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            ctx.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, o) }
            o.inSampleSize = maxOf(1, minOf(o.outWidth, o.outHeight) / 384); o.inJustDecodeBounds = false
            ctx.contentResolver.openInputStream(uri)!!.use { android.graphics.BitmapFactory.decodeStream(it, null, o)!! }
        }
        val side = minOf(src.width, src.height)
        val sq = android.graphics.Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
        val small = android.graphics.Bitmap.createScaledBitmap(sq, 192, 192, true)
        var q = 80
        var out: ByteArray
        do {
            val bos = java.io.ByteArrayOutputStream()
            small.compress(android.graphics.Bitmap.CompressFormat.JPEG, q, bos)
            out = bos.toByteArray(); q -= 10
        } while (out.size > 10_500 && q >= 40)
        android.util.Base64.encodeToString(out, android.util.Base64.NO_WRAP)
    }.getOrNull()

    /** Avatares por tema (emojis simples, que se ven bien hasta en TV Box viejos). */
    val AVATARS: List<Pair<String, List<String>>> = listOf(
        "Animales" to listOf("🦁", "🐯", "🐼", "🦊", "🐶", "🐱", "🐨", "🐸", "🦄", "🐺", "🦉", "🐧", "🐙", "🦖", "🐵", "🐰", "🐻", "🦈"),
        "Personajes" to listOf("😎", "🤠", "🥷", "🧙", "🦸", "🦹", "🧛", "🧜", "👸", "🤴", "👽", "🤖", "👻", "🎅", "😺", "🤡", "💀", "🎃"),
        "Deportes" to listOf("⚽", "🏀", "🏈", "⚾", "🎾", "🏐", "🏓", "🥊", "🏎️", "🚴", "🏆", "🥇", "⛳", "🏄", "🎳", "🥋", "🏒", "🎯"),
        "Diversión" to listOf("🎮", "🎸", "🎧", "🎬", "🍿", "🍕", "🍔", "🍩", "🚀", "👑", "🔥", "🌸", "🌈", "⭐", "💎", "🎈", "🌙", "⚡"),
    )
    val EMOJIS = AVATARS.flatMap { it.second }

    /**
     * Perfil en uso mientras la app está abierta. Es el mismo para TODOS los servidores:
     * al cambiar de servidor (o abrir un resultado de otro) se sigue con el mismo perfil.
     */
    @Volatile var current: Profile? = null
}

/** Perfiles de una cuenta, guardados en el equipo y compartidos por la nube. */
class ProfileStore(context: Context, val account: Account) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val ns = account.key.hashCode().toString()
    private val all = LinkedHashMap<String, Profile>()

    /** Perfiles visibles, en el orden en que se crearon. */
    val list = mutableStateListOf<Profile>()

    /** Lo pone CloudSync: hay un cambio de perfiles para subir. */
    @Volatile internal var onChange: () -> Unit = {}

    init {
        runCatching {
            val o = JSONObject(prefs.getString("$ns.list", "{}") ?: "{}")
            o.keys().forEach { k -> o.optJSONObject(k)?.let { all[k] = fromJson(it) } }
        }
        if (all.values.none { it.isMain }) {
            // ts = 1: si otro equipo ya le cambió el nombre, gana el de la nube
            put(Profile(Profiles.MAIN, "Principal", "😎", Profiles.COLORS[4], created = 1L, ts = 1L), dirty = true)
        }
        mergeFromDevice()
        refresh()
        // Una vez: volver a bajar los perfiles de la nube. Los equipos con una versión anterior
        // guardaron el perfil SIN la foto (con la misma fecha) y nunca la volvían a pedir.
        if (!prefs.getBoolean("$ns.resyncPhoto", false)) {
            prefs.edit().putLong("$ns.cursor", 0L).putBoolean("$ns.resyncPhoto", true).apply()
        }
    }

    /** [r] es más nuevo que [local] (o es el mismo cambio, pero trae la foto que aquí falta). */
    private fun newer(local: Profile?, r: Profile): Boolean =
        local == null || local.ts < r.ts || (local.ts == r.ts && local.photo.isEmpty() && r.photo.isNotEmpty())

    /**
     * Una sola lista de perfiles para todos los servidores del equipo: lo que se creó,
     * cambió o borró con otro servidor se copia aquí (gana el cambio más reciente), y
     * así también se sube a la nube de este servidor.
     */
    private fun mergeFromDevice() {
        val best = HashMap<String, Profile>()
        prefs.all.forEach { (k, v) ->
            if (!k.endsWith(".list") || k == "$ns.list" || v !is String) return@forEach
            runCatching {
                val o = JSONObject(v)
                o.keys().forEach { id ->
                    val p = o.optJSONObject(id)?.let(::fromJson) ?: return@forEach
                    if (p.id != id) return@forEach
                    if (newer(best[id], p)) best[id] = p
                }
            }
        }
        best.values.forEach { p ->
            val local = all[p.id]
            if (!newer(local, p)) return@forEach
            if (p.deleted) {
                if (local != null && !local.deleted) { put(p, dirty = true); wipeLibrary(app, account.key, p.id) }
            } else put(p, dirty = true)
        }
    }

    private fun refresh() {
        list.clear()
        list.addAll(all.values.filter { !it.deleted }.sortedWith(compareBy<Profile> { !it.isMain }.thenBy { it.created }))
    }

    private fun save() {
        val o = JSONObject()
        all.forEach { (k, p) -> o.put(k, toJson(p)) }
        prefs.edit().putString("$ns.list", o.toString()).apply()
    }

    private fun put(p: Profile, dirty: Boolean) {
        all[p.id] = p
        save()
        if (dirty) {
            val d = dirtyObj(); d.put(p.id, p.ts)
            prefs.edit().putString("$ns.dirty", d.toString()).apply()
            onChange()
        }
    }

    fun byId(id: String) = all[id]?.takeIf { !it.deleted }
    val canAdd get() = list.size < Profiles.MAX

    fun add(name: String, emoji: String, color: Long, pin: String?, photo: String = "", kids: Boolean = false): Profile {
        val now = System.currentTimeMillis()
        val id = "p" + java.lang.Long.toHexString(now) + (100..999).random()
        val p = Profile(id, name.trim().ifBlank { "Perfil" }, emoji, color,
            pinHash = pin?.let { hashPin(id, it) }.orEmpty(), created = now, ts = now, photo = photo, kids = kids)
        put(p, dirty = true); refresh()
        return p
    }

    fun update(p: Profile, name: String, emoji: String, color: Long, pinHash: String, photo: String = p.photo, kids: Boolean = p.kids) {
        val cur = all[p.id] ?: p
        put(cur.copy(name = name.trim().ifBlank { cur.name }, emoji = emoji, color = color, pinHash = pinHash, photo = photo, kids = kids,
            ts = System.currentTimeMillis()), dirty = true)
        refresh()
    }

    /** Marca que el perfil guarda (o deja de guardar) sus servidores con un código JOX3. */
    fun setVault(p: Profile, vaultId: String, count: Int) {
        val cur = all[p.id] ?: p
        put(cur.copy(vaultId = vaultId, vaultCount = count, ts = System.currentTimeMillis()), dirty = true)
        refresh()
    }

    /** Borra el perfil y su historial en este equipo (el principal no se puede borrar). */
    fun delete(p: Profile) {
        if (p.isMain) return
        put(p.copy(deleted = true, ts = System.currentTimeMillis()), dirty = true)
        wipeLibrary(app, account.key, p.id)
        if (remembered == p.id) remembered = null
        refresh()
    }

    /** El PIN sirve igual en todos los servidores (no depende de la cuenta). */
    fun hashPin(id: String, pin: String): String = "v2:" + sha256("jox3pin2|$id|$pin")

    private fun legacyHash(acc: Account, id: String, pin: String) = sha256("jox3pin|${CloudSync.accountId(acc)}|$id|$pin")

    fun checkPin(p: Profile, pin: String): Boolean {
        if (!p.hasPin) return true
        if (p.pinHash.startsWith("v2:")) return hashPin(p.id, pin) == p.pinHash
        // PIN puesto con la versión anterior (dependía del servidor): se prueba con cada servidor
        // del equipo y, si coincide, se pasa al formato nuevo
        val ok = (listOf(account) + AccountStore(app).all()).any { legacyHash(it, p.id, pin) == p.pinHash }
        if (ok) {
            val cur = all[p.id] ?: p
            put(cur.copy(pinHash = hashPin(p.id, pin), ts = System.currentTimeMillis()), dirty = true)
            refresh()
        }
        return ok
    }

    private fun sha256(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    /** Celular: perfil con el que entra directo ("Recordar en este celular"). */
    var remembered: String?
        get() = prefs.getString("$ns.remember", null)
        set(v) { prefs.edit().apply { if (v == null) remove("$ns.remember") else putString("$ns.remember", v) }.apply() }

    /** Perfil con el que se entra sin preguntar (o null para mostrar "¿Quién está viendo?"). */
    fun autoPick(tv: Boolean): Profile? {
        // Ya se eligió perfil en esta sesión (con este u otro servidor): se sigue con ese
        Profiles.current?.let { cur -> return adopt(cur) }
        // La TV siempre pregunta "¿Quién está viendo?" al abrir la app
        if (tv) return null
        val p = remembered?.let { byId(it) } ?: list.singleOrNull()?.takeIf { !it.hasPin } ?: return null
        Profiles.current = p
        return p
    }

    /** Usa en este servidor el perfil que se eligió con otro (lo crea aquí si aún no existe). */
    fun adopt(p: Profile): Profile {
        val local = all[p.id]
        if (local == null || local.deleted || newer(local, p)) { put(p.copy(deleted = false), dirty = true); refresh() }
        return byId(p.id) ?: p
    }

    // ── Sincronización (CloudSync) ──
    private fun dirtyObj() = runCatching { JSONObject(prefs.getString("$ns.dirty", "{}") ?: "{}") }.getOrDefault(JSONObject())

    internal var cursor: Long
        get() = prefs.getLong("$ns.cursor", 0L)
        set(v) { prefs.edit().putLong("$ns.cursor", v).apply() }

    internal fun pendingChanges(): List<JSONObject> {
        val d = dirtyObj()
        return d.keys().asSequence().mapNotNull { all[it] }.map { p ->
            JSONObject().put("list", "profile").put("item", "p:${p.id}").put("ts", p.ts).put("deleted", p.deleted)
                .apply { if (!p.deleted) put("data", toJson(p).toString()) }
        }.toList()
    }

    internal fun clearSent(sent: List<JSONObject>) {
        val d = dirtyObj()
        sent.forEach { c ->
            val id = c.optString("item").removePrefix("p:")
            if (d.optLong(id, -1) == c.optLong("ts")) d.remove(id)
        }
        prefs.edit().putString("$ns.dirty", d.toString()).apply()
    }

    internal fun applyRemote(items: List<JSONObject>) {
        var changed = false
        items.forEach { r ->
            if (r.optString("list") != "profile") return@forEach
            val id = r.optString("item").removePrefix("p:")
            val ts = r.optLong("ts")
            val local = all[id]
            if (local != null && local.ts == ts && !local.deleted && !r.optBoolean("deleted")) {
                val remote = runCatching { fromJson(JSONObject(r.optString("data"))) }.getOrNull()
                when {
                    // Mismo cambio, pero aquí faltaba la foto: se toma la de la nube
                    remote != null && remote.id == id && local.photo.isEmpty() && remote.photo.isNotEmpty() -> {
                        all[id] = local.copy(photo = remote.photo); changed = true
                    }
                    // En la nube quedó sin foto (lo subió un equipo con una versión vieja): se vuelve a subir
                    remote != null && local.photo.isNotEmpty() && remote.photo.isEmpty() -> {
                        put(local.copy(ts = System.currentTimeMillis()), dirty = true); changed = true
                    }
                }
                return@forEach
            }
            if (local != null && local.ts >= ts) return@forEach
            if (r.optBoolean("deleted")) {
                if (local != null && !local.deleted) {
                    all[id] = local.copy(deleted = true, ts = ts)
                    wipeLibrary(app, account.key, id); changed = true
                }
            } else {
                val p = runCatching { fromJson(JSONObject(r.optString("data"))) }.getOrNull() ?: return@forEach
                if (p.id != id) return@forEach
                all[id] = p.copy(ts = ts, deleted = false); changed = true
            }
        }
        if (changed) { save(); refresh() }
    }

    private fun toJson(p: Profile) = JSONObject().put("id", p.id).put("name", p.name).put("emoji", p.emoji)
        .put("color", p.color).put("pin", p.pinHash).put("created", p.created).put("ts", p.ts).put("deleted", p.deleted)
        .put("vault", p.vaultId).put("vaultN", p.vaultCount)
        .apply { if (p.photo.isNotEmpty()) put("photo", p.photo) }
        .apply { if (p.kids) put("kids", true) }

    private fun fromJson(o: JSONObject) = Profile(
        id = o.optString("id"), name = o.optString("name").take(20), emoji = o.optString("emoji").ifBlank { "😎" }.take(8),
        color = o.optLong("color", Profiles.COLORS[4]), pinHash = o.optString("pin"),
        created = o.optLong("created"), ts = o.optLong("ts"), deleted = o.optBoolean("deleted"),
        vaultId = o.optString("vault").filter { it in "0123456789abcdef" }.take(64), vaultCount = o.optInt("vaultN"),
        kids = o.optBoolean("kids"),
        photo = o.optString("photo").takeIf { it.length <= 15_000 && it.all { c -> c.isLetterOrDigit() || c == '+' || c == '/' || c == '=' } }.orEmpty(),
    )

    companion object {
        private const val PREFS = "tv_profiles"

        /** Espacio de nombres de la biblioteca de un perfil (el principal usa el de siempre). */
        fun libraryNs(accountKey: String, profileId: String): String =
            if (profileId == Profiles.MAIN) accountKey.hashCode().toString()
            else (accountKey + "#" + profileId).hashCode().toString()

        /** Archivo donde el reproductor guarda las posiciones de ese perfil. */
        fun progressFile(accountKey: String, profileId: String): String =
            if (profileId == Profiles.MAIN) "vod_progress" else "vod_progress_" + libraryNs(accountKey, profileId)

        /** Borra en este equipo el historial de un perfil. */
        fun wipeLibrary(ctx: Context, accountKey: String, profileId: String) {
            val ns = libraryNs(accountKey, profileId) + "."
            listOf("tv_library", "tv_sync").forEach { name ->
                val p = ctx.getSharedPreferences(name, Context.MODE_PRIVATE)
                val ed = p.edit(); p.all.keys.filter { it.startsWith(ns) }.forEach { ed.remove(it) }; ed.apply()
            }
            if (profileId != Profiles.MAIN) ctx.getSharedPreferences(progressFile(accountKey, profileId), Context.MODE_PRIVATE).edit().clear().apply()
        }

        /** Al eliminar una cuenta: sus perfiles y el historial de cada uno. */
        fun wipeAccount(ctx: Context, acc: Account) {
            val store = ProfileStore(ctx, acc)
            store.all.keys.filter { it != Profiles.MAIN }.forEach { wipeLibrary(ctx, acc.key, it) }
            val ns = acc.key.hashCode().toString() + "."
            val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val ed = p.edit(); p.all.keys.filter { it.startsWith(ns) }.forEach { ed.remove(it) }; ed.apply()
        }
    }
}
