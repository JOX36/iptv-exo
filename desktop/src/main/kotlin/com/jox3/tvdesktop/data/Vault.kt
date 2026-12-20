package com.jox3.tvdesktop.data

import com.jox3.tvdesktop.core.AppDirs
import com.jox3.tvdesktop.core.Log
import com.jox3.tvdesktop.core.SafeFile
import com.jox3.tvdesktop.core.Secrets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Código JOX3: los servidores de una persona viajan con su perfil a cualquier equipo.
 * EXACTAMENTE igual que la app Android (tv/data/Vault.kt), así un código creado en el TV Box
 * funciona en el PC y al revés.
 *
 * Todo se cifra EN EL EQUIPO con una llave que sale del código (PBKDF2 + AES-256-GCM).
 * A la nube solo sube el texto cifrado: nadie puede leer usuarios ni contraseñas sin el código.
 */
object Vault {
    private const val SCOPE = "_vault"
    private const val ALPHA = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"   // sin 0/O ni 1/I para no confundir
    private const val LEN = 10
    private const val ITERATIONS = 60_000
    private val SALT = "jox3-vault-v1".toByteArray()
    private const val KEEP_MS = 180L * 86_400_000L   // las marcas de "eliminado" duran 6 meses

    class Keys(val id: String, val key: ByteArray)
    /** [removed]: servidores que la persona eliminó (clave → cuándo), para que no vuelvan a aparecer. */
    class Content(val servers: List<Account>, val updated: Long, val profileId: String = "", val removed: Map<String, Long> = emptyMap())
    class NotFound : Exception("No hay servidores guardados con ese código")

    fun newCode(): String {
        val r = SecureRandom()
        return (1..LEN).map { ALPHA[r.nextInt(ALPHA.length)] }.joinToString("")
    }

    /** "7K4P99QM2A" → "JX-7K4P9-9QM2A" */
    fun pretty(code: String) = "JX-" + code.take(5) + "-" + code.drop(5)

    /** Lo que escribió la persona → el código limpio, o null si no tiene la forma correcta. */
    fun normalize(input: String): String? {
        var s = input.uppercase().filter { it.isLetterOrDigit() }
        if (s.length == LEN + 2 && s.startsWith("JX")) s = s.drop(2)
        return s.takeIf { it.length == LEN && it.all { c -> c in ALPHA } }
    }

    private val cache = HashMap<String, Keys>()

    /** Llave y número de casillero a partir del código (tarda un momento a propósito). */
    suspend fun derive(code: String): Keys = withContext(Dispatchers.Default) { deriveNow(code) }

    internal fun deriveNow(code: String): Keys {
        synchronized(cache) { cache[code] }?.let { return it }
        val out = pbkdf2(code.toByteArray(), SALT, ITERATIONS, 64)
        val keys = Keys(out.copyOfRange(32, 64).joinToString("") { "%02x".format(it) }, out.copyOfRange(0, 32))
        synchronized(cache) { cache[code] = keys }
        return keys
    }

    /** PBKDF2-HMAC-SHA256 (escrito igual que en Android para dar exactamente los mismos bytes). */
    private fun pbkdf2(pass: ByteArray, salt: ByteArray, iters: Int, len: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(pass, "HmacSHA256"))
        val out = ByteArray(len)
        var off = 0
        var block = 1
        while (off < len) {
            mac.update(salt)
            mac.update(byteArrayOf((block ushr 24).toByte(), (block ushr 16).toByte(), (block ushr 8).toByte(), block.toByte()))
            var u = mac.doFinal()
            val t = u.copyOf()
            for (n in 1 until iters) {
                u = mac.doFinal(u)
                for (i in t.indices) t[i] = (t[i].toInt() xor u[i].toInt()).toByte()
            }
            val n = minOf(t.size, len - off)
            System.arraycopy(t, 0, out, off, n)
            off += n; block++
        }
        return out
    }

    /** AES-256-GCM: IV aleatorio de 12 bytes + texto cifrado (tag de 128 bits), en Base64 sin saltos. */
    internal fun encrypt(keys: Keys, plain: String): String {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keys.key, "AES"), GCMParameterSpec(128, iv))
        return Base64.getEncoder().encodeToString(iv + c.doFinal(plain.toByteArray()))
    }

    internal fun decrypt(keys: Keys, data: String): String? = runCatching {
        val raw = Base64.getDecoder().decode(data.trim())
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(keys.key, "AES"), GCMParameterSpec(128, raw, 0, 12))
        String(c.doFinal(raw, 12, raw.size - 12))
    }.getOrNull()

    /** Baja y descifra los servidores del código. Lanza [NotFound] si no hay nada guardado. */
    suspend fun fetch(code: String): Content {
        val keys = derive(code)
        val res = CloudSync.post(keys.id, SCOPE, 0L, emptyList()) ?: throw Exception("No se pudo conectar. Revisa el internet")
        val item = res.items.firstOrNull { it.optString("list") == "vault" && !it.optBoolean("deleted") } ?: throw NotFound()
        val json = decrypt(keys, item.optString("data")) ?: throw NotFound()
        val o = JSONObject(json)
        val arr = o.optJSONArray("servers") ?: JSONArray()
        val servers = (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { s -> Account(s.optString("host"), s.optString("user"), s.optString("pass")) }
                ?.takeIf { it.host.isNotBlank() && it.user.isNotBlank() }
        }
        return Content(servers, o.optLong("updated"), o.optString("profile"), readMap(o.optJSONObject("removed")))
    }

    /** Contenido cifrado: {v:1, servers:[{host,user,pass}], updated, profile, removed}. */
    internal fun contentJson(servers: List<Account>, profileId: String, now: Long, removed: Map<String, Long> = emptyMap()): String {
        val arr = JSONArray()
        servers.forEach { arr.put(JSONObject().put("host", it.host).put("user", it.user).put("pass", it.pass)) }
        val rm = JSONObject()
        prune(removed).forEach { (k, t) -> rm.put(k, t) }
        return JSONObject().put("v", 1).put("servers", arr).put("updated", now).put("profile", profileId)
            .put("removed", rm).toString()
    }

    suspend fun upload(code: String, servers: List<Account>, profileId: String = "", removed: Map<String, Long> = emptyMap()): Boolean {
        val keys = derive(code)
        val now = System.currentTimeMillis()
        val data = encrypt(keys, contentJson(servers, profileId, now, removed))
        val change = JSONObject().put("list", "vault").put("item", "v").put("ts", now).put("data", data)
        return CloudSync.post(keys.id, SCOPE, now, listOf(change)) != null
    }

    suspend fun delete(code: String): Boolean {
        val keys = derive(code)
        val now = System.currentTimeMillis()
        val change = JSONObject().put("list", "vault").put("item", "v").put("ts", now).put("deleted", true)
        return CloudSync.post(keys.id, SCOPE, now, listOf(change)) != null
    }

    // ── En este equipo (vault.json; los códigos se guardan cifrados con Windows) ──

    private val file get() = File(AppDirs.data, "vault.json")
    private fun readLocal(): JSONObject = SafeFile.read(file) { JSONObject(it) } ?: JSONObject()
    private fun writeLocal(o: JSONObject) {
        try { SafeFile.write(file, o.toString()) } catch (e: Exception) { Log.w("No se pudo guardar el código JOX3", e) }
    }

    /** Código guardado en este equipo para ese casillero (para mostrarlo y mantenerlo al día). */
    @Synchronized
    fun localCode(vaultId: String): String? {
        if (vaultId.isEmpty()) return null
        val stored = readLocal().optJSONObject("codes")?.optString(vaultId).orEmpty()
        return stored.takeIf { it.isNotEmpty() }?.let { Secrets.unprotect(it) }?.takeIf { normalize(it) != null }
    }

    @Synchronized
    fun saveLocal(vaultId: String, code: String) {
        val o = readLocal()
        o.put("codes", (o.optJSONObject("codes") ?: JSONObject()).put(vaultId, Secrets.protect(code)))
        writeLocal(o)
    }

    @Synchronized
    fun forgetLocal(vaultId: String) {
        val o = readLocal()
        o.optJSONObject("codes")?.remove(vaultId)
        writeLocal(o)
    }

    /** El perfil guarda servidores con código y este equipo aún no los tiene (ni dijo "no preguntar"). */
    fun needsUnlock(p: Profile): Boolean {
        val v = p.vaultId
        return v.isNotEmpty() && localCode(v) == null && !dismissed(v) && v !in skippedThisLaunch
    }

    /** "No volver a preguntar en este equipo". */
    @Synchronized
    fun dismissed(vaultId: String) = readLocal().optJSONObject("skip")?.optBoolean(vaultId) == true

    @Synchronized
    fun dismiss(vaultId: String) {
        val o = readLocal()
        o.put("skip", (o.optJSONObject("skip") ?: JSONObject()).put(vaultId, true))
        writeLocal(o)
    }

    /** "Ahora no": no se vuelve a preguntar hasta que se abra el programa otra vez. */
    val skippedThisLaunch = HashSet<String>()

    // ── Servidores eliminados (no deben volver desde el respaldo) ──

    private fun readMap(o: JSONObject?): Map<String, Long> {
        if (o == null) return emptyMap()
        return o.keys().asSequence().associateWith { o.optLong(it) }
    }

    /** Quita las marcas más viejas que [KEEP_MS]. */
    private fun prune(m: Map<String, Long>): Map<String, Long> {
        val min = System.currentTimeMillis() - KEEP_MS
        return m.filterValues { it >= min }
    }

    @Synchronized
    private fun localMap(name: String): Map<String, Long> = readLocal().optJSONObject(name)?.let { readMap(it) } ?: emptyMap()

    /** Guarda [t] para [key] en la sección [name] de este equipo; con null, la quita. */
    @Synchronized
    private fun putLocal(name: String, key: String, t: Long?) {
        val o = readLocal()
        val sub = o.optJSONObject(name) ?: JSONObject()
        if (t == null) sub.remove(key) else sub.put(key, t)
        o.put(name, sub)
        writeLocal(o)
    }

    private val bg = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * La persona eliminó este servidor del equipo: queda anotado para que el respaldo con
     * código JOX3 no lo vuelva a traer (antes reaparecía a los pocos segundos) y se quita
     * también del respaldo la próxima vez que se sincronice.
     */
    fun markRemoved(key: String) {
        val now = System.currentTimeMillis()
        putLocal("gone", key, now)
        putLocal("added", key, null)
        // Se quita ya mismo de los respaldos guardados en este equipo (si no hay internet,
        // queda anotado y se hace en la próxima sincronización)
        val codes = readLocal().optJSONObject("codes")?.let { c ->
            c.keys().asSequence().mapNotNull { id -> c.optString(id).takeIf { it.isNotEmpty() }?.let { Secrets.unprotect(it) } }.toList()
        }.orEmpty()
        if (codes.isEmpty()) return
        bg.launch {
            codes.forEach { code ->
                runCatching {
                    val content = fetch(code)
                    upload(code, content.servers.filter { it.key != key }, content.profileId, content.removed + (key to now))
                }
            }
        }
    }

    /** La persona volvió a agregar a mano un servidor que había eliminado: vale más lo último. */
    fun markAdded(key: String) {
        if (key !in localMap("gone")) return
        putLocal("gone", key, null)
        putLocal("added", key, System.currentTimeMillis())
    }

    /**
     * Si este equipo tiene el código del perfil: trae los servidores agregados en otros equipos
     * y vuelve a subir la lista si cambió algo aquí (por ejemplo la contraseña de uno).
     */
    suspend fun refresh(profile: Profile, accounts: AccountStore) {
        val code = localCode(profile.vaultId) ?: return
        runCatching {
            val content = fetch(code)
            // Eliminados: los del respaldo (de cualquier equipo) y los de este equipo; si aquí se
            // volvió a agregar uno después de eliminarlo, vale lo último
            val gone = localMap("gone")
            val removed = (content.removed.keys + gone.keys).associateWith { k ->
                maxOf(content.removed[k] ?: 0L, gone[k] ?: 0L)
            }.toMutableMap()
            localMap("added").forEach { (k, t) -> if ((removed[k] ?: 0L) < t) removed.remove(k) }
            val remote = content.servers.filter { it.key !in removed }
            // Lo guardado desde otro equipo también queda en este (como servidor de esta persona)
            val before = accounts.all().map { it.key }.toSet()
            accounts.addAll(remote)
            ServerAccess.claimFromVault(profile, remote, remote.map { it.key }.toSet() - before, accounts)
            // Contraseñas cambiadas aquí y servidores nuevos que agregó en este equipo
            val local = accounts.all()
            val extra = local.filter { ServerAccess.owner(it.key) == profile.id && it.key !in removed && remote.none { r -> r.key == it.key } }
            val updated = remote.map { r -> local.firstOrNull { it.key == r.key } ?: r } + extra
            if (updated != content.servers || content.profileId != profile.id || prune(removed) != prune(content.removed)) {
                if (upload(code, updated, profile.id, removed)) ServerAccess.setVaultKeys(profile.id, updated.map { it.key }.toSet())
            }
        }.onFailure { Log.w("Código JOX3: no se pudo actualizar (${it.message})") }
    }
}
