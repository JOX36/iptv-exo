package com.jox3.iptvexo.tv.data

import android.content.Context
import java.io.File

/**
 * Listas .m3u importadas (por ejemplo, la "súper lista" que arma JOX3 Verifier).
 *
 * Una lista se usa como un servidor más: [Account] con host "m3u://<id>" y su nombre en
 * user. [XtreamApi] la atiende desde el archivo (no hay servidor al que preguntar):
 * categorías = group-title, canales en vivo con su logo y su tvg-id para la guía.
 * Las opciones repetidas de un mismo canal ("ESPN", "ESPN (2)", "ESPN (3)") quedan como
 * UN canal, y las demás opciones se usan solas de respaldo si la primera no funciona.
 * El archivo se guarda en el equipo: no viaja a la nube (lleva usuarios y claves).
 */
object M3uLists {
    private const val SCHEME = "m3u://"
    private lateinit var dir: File

    fun init(ctx: Context) { dir = File(ctx.applicationContext.filesDir, "m3u").apply { mkdirs() } }

    fun isList(acc: Account) = acc.host.startsWith(SCHEME)
    fun isList(host: String) = host.startsWith(SCHEME)
    private fun idOf(acc: Account) = acc.host.removePrefix(SCHEME).filter { it.isLetterOrDigit() }

    class Entry(val name: String, val group: String, val logo: String, val epg: String, val urls: MutableList<String>)
    class Parsed(val groups: List<String>, val entries: List<Pair<String, Entry>>) {   // id del canal → canal
        val byId: Map<String, Entry> = entries.toMap()
    }

    private val cache = HashMap<String, Parsed>()

    /** Cuántos canales y categorías tiene un texto .m3u (null si no es una lista válida). */
    fun preview(text: String): Pair<Int, Int>? {
        val p = parse(text)
        return if (p.entries.isEmpty()) null else p.entries.size to p.groups.size
    }

    /**
     * Guarda una lista y devuelve su cuenta. Si ya hay una con el mismo nombre, se reemplaza
     * (así, volver a importar la súper lista actualizada no la duplica).
     */
    fun save(name: String, text: String): Account? {
        if (preview(text) == null) return null
        val clean = name.trim().ifBlank { "Mi lista" }.take(40)
        val id = "l" + Integer.toHexString(clean.lowercase().hashCode())
        File(dir, "$id.m3u").writeText(text)
        synchronized(cache) { cache.remove(id) }
        return Account(SCHEME + id, clean, "")
    }

    /**
     * Importa el archivo que eligió la persona. Devuelve la cuenta, o el motivo si no sirve.
     * El nombre de la lista es el del archivo (sin ".m3u" ni la fecha que le pone Verifier).
     */
    fun importUri(ctx: Context, uri: android.net.Uri): Result<Account> = runCatching {
        var name = ""
        ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) name = c.getString(0).orEmpty()
        }
        val bytes = ctx.contentResolver.openInputStream(uri)!!.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf); if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > 40 * 1024 * 1024) throw IllegalArgumentException("El archivo es demasiado grande (más de 40 MB)")
            }
            out.toByteArray()
        }
        if (bytes.isEmpty()) throw IllegalArgumentException("Ese archivo está vacío (0 bytes). Vuelve a guardar la súper lista desde JOX3 Verifier.")
        val text = String(bytes, Charsets.UTF_8).removePrefix("\uFEFF")
        val nice = name.substringBeforeLast('.').replace(Regex("_\\d{4}-\\d{2}-\\d{2}$"), "").replace('_', ' ').trim()
        save(nice.ifBlank { "Mi lista" }, text) ?: throw IllegalArgumentException("Ese archivo no tiene canales de una lista .m3u")
    }

    fun delete(acc: Account) {
        if (!isList(acc)) return
        val id = idOf(acc)
        File(dir, "$id.m3u").delete()
        synchronized(cache) { cache.remove(id) }
    }

    fun parsed(acc: Account): Parsed {
        val id = idOf(acc)
        synchronized(cache) { cache[id] }?.let { return it }
        val f = File(dir, "$id.m3u")
        val p = if (f.exists()) parse(f.readText()) else Parsed(emptyList(), emptyList())
        synchronized(cache) { cache[id] = p }
        return p
    }

    private val ATTR = Regex("([A-Za-z][\\w-]*)=\"([^\"]*)\"")
    private val OPTION = Regex("\\s*\\((\\d{1,2})\\)\\s*$")

    fun parse(text: String): Parsed {
        val groups = LinkedHashSet<String>()
        val map = LinkedHashMap<String, Entry>()
        var info: String? = null
        var extGroup = ""
        text.lineSequence().forEach { raw ->
            val line = raw.trim()
            when {
                line.isEmpty() -> {}
                line.startsWith("#EXTINF", true) -> { info = line; extGroup = "" }
                line.startsWith("#EXTGRP:", true) -> extGroup = line.substringAfter(':').trim()
                line.startsWith("#") -> {}
                info != null && (line.startsWith("http://", true) || line.startsWith("https://", true) ||
                    line.startsWith("rtmp", true) || line.startsWith("rtsp://", true)) -> {
                    val inf = info!!
                    val attrs = ATTR.findAll(inf.substringBefore(',', inf)).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                    // El nombre va después de la última coma que no está dentro de comillas
                    var q = false; var cut = -1
                    inf.forEachIndexed { i, c -> if (c == '"') q = !q else if (c == ',' && !q) cut = i }
                    val shown = (if (cut >= 0) inf.substring(cut + 1) else attrs["tvg-name"].orEmpty()).trim()
                        .ifBlank { attrs["tvg-name"].orEmpty() }.ifBlank { "Canal" }
                    val base = shown.replace(OPTION, "").trim().ifBlank { shown }
                    val group = (attrs["group-title"] ?: extGroup).trim().ifBlank { "Sin categoría" }
                    groups += group
                    val key = group.lowercase() + "|" + base.lowercase()
                    val e = map.getOrPut(key) {
                        Entry(base, group, attrs["tvg-logo"].orEmpty(), attrs["tvg-id"].orEmpty(), ArrayList())
                    }
                    if (line !in e.urls) e.urls += line
                    info = null
                }
                else -> {}
            }
        }
        // Ids estables (para favoritos y recientes): mismo canal y categoría → mismo id
        val entries = map.map { (k, e) -> ("m" + Integer.toHexString(k.hashCode())) to e }
        return Parsed(groups.toList(), entries)
    }

    fun groupId(group: String) = "g" + Integer.toHexString(group.lowercase().hashCode())

    /** Dirección de un canal: "id" = la primera opción; "id~2" = la segunda, etc. */
    fun url(acc: Account, id: String): String {
        val base = id.substringBefore('~')
        val n = id.substringAfter('~', "1").toIntOrNull() ?: 1
        val e = parsed(acc).byId[base] ?: return ""
        return e.urls.getOrNull(n - 1) ?: e.urls.first()
    }

    /** Las demás opciones del mismo canal (para el respaldo automático). */
    fun options(acc: Account, id: String): Int = parsed(acc).byId[id.substringBefore('~')]?.urls?.size ?: 0
}
