package com.jox3.iptvexo.tv.data

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Código JOX3: los servidores de una persona viajan con su perfil a cualquier equipo.
 *
 * Todo se cifra EN EL EQUIPO con una llave que sale del código (PBKDF2 + AES-256-GCM).
 * A la nube solo sube el texto cifrado: ni el servidor ni quien vea la base de datos
 * puede leer usuarios ni contraseñas. Sin el código no hay forma de recuperarlo.
 */
object Vault {
    private const val SCOPE = "_vault"
    private const val ALPHA = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"   // sin 0/O ni 1/I para no confundir
    private const val LEN = 10
    private const val ITERATIONS = 60_000
    private val SALT = "jox3-vault-v1".toByteArray()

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
    suspend fun derive(code: String): Keys = withContext(Dispatchers.Default) {
        synchronized(cache) { cache[code] }?.let { return@withContext it }
        val out = pbkdf2(code.toByteArray(), SALT, ITERATIONS, 64)
        val keys = Keys(out.copyOfRange(32, 64).joinToString("") { "%02x".format(it) }, out.copyOfRange(0, 32))
        synchronized(cache) { cache[code] = keys }
        keys
    }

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

    private fun encrypt(keys: Keys, plain: String): String {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keys.key, "AES"), GCMParameterSpec(128, iv))
        return Base64.encodeToString(iv + c.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    }

    private fun decrypt(keys: Keys, data: String): String? = runCatching {
        val raw = Base64.decode(data, Base64.NO_WRAP)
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

    suspend fun upload(code: String, servers: List<Account>, profileId: String = "", removed: Map<String, Long> = emptyMap()): Boolean {
        val keys = derive(code)
        val now = System.currentTimeMillis()
        val arr = JSONArray()
        // Las listas .m3u se quedan en el equipo (el archivo no viaja)
        servers.filter { !M3uLists.isList(it) }.forEach { arr.put(JSONObject().put("host", it.host).put("user", it.user).put("pass", it.pass)) }
        val rm = JSONObject()
        prune(removed).forEach { (k, t) -> rm.put(k, t) }
        val data = encrypt(keys, JSONObject().put("v", 1).put("servers", arr).put("updated", now).put("profile", profileId)
            .put("removed", rm).toString())
        val change = JSONObject().put("list", "vault").put("item", "v").put("ts", now).put("data", data)
        return CloudSync.post(keys.id, SCOPE, now, listOf(change)) != null
    }

    suspend fun delete(code: String): Boolean {
        val keys = derive(code)
        val change = JSONObject().put("list", "vault").put("item", "v").put("ts", System.currentTimeMillis()).put("deleted", true)
        return CloudSync.post(keys.id, SCOPE, System.currentTimeMillis(), listOf(change)) != null
    }

    // ── En este equipo ──
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("tv_vault", Context.MODE_PRIVATE)

    private const val KEEP_MS = 180L * 86_400_000L   // las marcas de "eliminado" duran 6 meses

    private fun readMap(o: JSONObject?): Map<String, Long> {
        if (o == null) return emptyMap()
        val m = HashMap<String, Long>()
        o.keys().forEach { k -> o.optLong(k).takeIf { it > 0 }?.let { m[k] = it } }
        return m
    }

    private fun prune(m: Map<String, Long>): Map<String, Long> {
        val min = System.currentTimeMillis() - KEEP_MS
        return m.filterValues { it > min }
    }

    private fun localMap(ctx: Context, name: String) = readMap(runCatching { JSONObject(prefs(ctx).getString(name, "{}")!!) }.getOrNull())

    private fun putLocal(ctx: Context, name: String, key: String, ts: Long?) {
        val m = localMap(ctx, name).toMutableMap()
        if (ts == null) m.remove(key) else m[key] = ts
        val o = JSONObject(); prune(m).forEach { (k, t) -> o.put(k, t) }
        prefs(ctx).edit().putString(name, o.toString()).apply()
    }

    /**
     * La persona eliminó este servidor del equipo: queda anotado para que el respaldo con
     * código JOX3 no lo vuelva a traer (antes reaparecía a los pocos segundos) y se quita
     * también del respaldo la próxima vez que se sincronice.
     */
    fun markRemoved(ctx: Context, key: String) {
        val now = System.currentTimeMillis()
        putLocal(ctx, "gone", key, now)
        putLocal(ctx, "added", key, null)
        // Se quita ya mismo de los respaldos guardados en este equipo (si no hay internet,
        // queda anotado y se hace en la próxima sincronización)
        val c = ctx.applicationContext
        val codes = prefs(c).all.filterKeys { it.startsWith("code.") }.values.filterIsInstance<String>()
        if (codes.isEmpty()) return
        bg.launch {
            codes.forEach { code ->
                runCatching {
                    val content = fetch(code)
                    val rm = content.removed + (key to now)
                    upload(code, content.servers.filter { it.key != key }, content.profileId, rm)
                }
            }
        }
    }

    private val bg = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    /** La persona volvió a agregar a mano un servidor que había eliminado: vale más lo último. */
    fun markAdded(ctx: Context, key: String) {
        if (key !in localMap(ctx, "gone")) return
        putLocal(ctx, "gone", key, null)
        putLocal(ctx, "added", key, System.currentTimeMillis())
    }

    /** Código guardado en este equipo para ese casillero (para mostrarlo y mantenerlo al día). */
    fun localCode(ctx: Context, vaultId: String): String? =
        vaultId.takeIf { it.isNotEmpty() }?.let { prefs(ctx).getString("code.$it", null) }

    fun saveLocal(ctx: Context, vaultId: String, code: String) {
        prefs(ctx).edit().putString("code.$vaultId", code).apply()
    }

    fun forgetLocal(ctx: Context, vaultId: String) {
        prefs(ctx).edit().remove("code.$vaultId").apply()
    }

    /** El perfil guarda servidores con código y este equipo aún no los tiene (ni dijo "no preguntar"). */
    fun needsUnlock(ctx: Context, p: Profile): Boolean {
        val v = p.vaultId
        return v.isNotEmpty() && localCode(ctx, v) == null && !dismissed(ctx, v) && v !in skippedThisLaunch
    }

    /** "No volver a preguntar en este equipo". */
    fun dismissed(ctx: Context, vaultId: String) = prefs(ctx).getBoolean("skip.$vaultId", false)
    fun dismiss(ctx: Context, vaultId: String) { prefs(ctx).edit().putBoolean("skip.$vaultId", true).apply() }
    internal val skippedThisLaunch = HashSet<String>()

    /**
     * Si este equipo tiene el código del perfil: vuelve a subir los servidores elegidos
     * cuando cambió algo (por ejemplo la contraseña de uno). Lo de otros equipos se conserva.
     */
    suspend fun refresh(ctx: Context, profile: Profile, accounts: AccountStore) {
        val code = localCode(ctx, profile.vaultId) ?: return
        runCatching {
            val content = fetch(code)
            // Eliminados: los del respaldo (de cualquier equipo) y los de este equipo; si aquí se
            // volvió a agregar uno después de eliminarlo, vale lo último
            val removed = (content.removed.keys + localMap(ctx, "gone").keys).associateWith { k ->
                maxOf(content.removed[k] ?: 0L, localMap(ctx, "gone")[k] ?: 0L)
            }.toMutableMap()
            localMap(ctx, "added").forEach { (k, t) -> if ((removed[k] ?: 0L) < t) removed.remove(k) }
            val remote = content.servers.filter { it.key !in removed }
            // Lo guardado desde otro equipo también queda en este (como servidor de esta persona)
            val before = accounts.all().map { it.key }.toSet()
            accounts.addAll(remote)
            ServerAccess.claimFromVault(ctx, profile, remote, remote.map { it.key }.toSet() - before, accounts)
            // Contraseñas cambiadas aquí y servidores nuevos que agregó en este equipo
            val local = accounts.all()
            val extra = local.filter { ServerAccess.owner(ctx, it.key) == profile.id && it.key !in removed && remote.none { r -> r.key == it.key } }
            val updated = remote.map { r -> local.firstOrNull { it.key == r.key } ?: r } + extra
            if (updated != content.servers || content.profileId != profile.id || prune(removed) != prune(content.removed)) {
                if (upload(code, updated, profile.id, removed)) ServerAccess.setVaultKeys(ctx, profile.id, updated.map { it.key }.toSet())
            }
        }
    }
}
