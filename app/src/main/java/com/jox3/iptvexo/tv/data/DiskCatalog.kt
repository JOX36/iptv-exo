package com.jox3.iptvexo.tv.data

import android.content.Context
import java.io.File

/**
 * Categorías y canales guardados en el equipo, por servidor.
 *
 * Al abrir la app (o una categoría) se muestra enseguida lo último guardado y, por detrás,
 * se pide al servidor lo nuevo: no hay que esperar al servidor para empezar a navegar.
 * Si el servidor no responde, también sirve de respaldo (aunque sea viejo).
 *
 * Formato propio y simple (sin JSON): un registro por línea y campos separados por
 * caracteres de control que nunca aparecen en un nombre.
 */
internal object DiskCatalog {
    private const val REC = '\u001E'
    private const val FLD = '\u001F'

    class Hit<T>(val list: List<T>, val ageMs: Long)

    private fun dir(ctx: Context, acc: Account) =
        File(ctx.cacheDir, "catalogo/" + Integer.toHexString(acc.key.hashCode())).apply { mkdirs() }
    private val UNSAFE = Regex("[^A-Za-z0-9_-]")
    private fun safe(s: String) = s.replace(UNSAFE, "_").take(60)

    private fun write(f: File, text: String) = runCatching {
        val tmp = File(f.parentFile, f.name + ".part")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    private fun read(f: File): Pair<String, Long>? = runCatching {
        if (!f.exists() || f.length() == 0L) null else f.readText() to (System.currentTimeMillis() - f.lastModified())
    }.getOrNull()

    // ── Formato (sin Android: se prueba en las pruebas automáticas) ──

    internal fun encodeCategories(list: List<Category>) =
        list.joinToString(REC.toString()) { listOf(it.id, it.name, it.raw).joinToString(FLD.toString()) }

    internal fun decodeCategories(s: String): List<Category> = s.split(REC).mapNotNull { r ->
        val f = r.split(FLD)
        if (f.size < 3 || f[0].isEmpty()) null else Category(f[0], f[1], f[2])
    }

    internal fun encodeChannels(list: List<Channel>) = list.joinToString(REC.toString()) {
        listOf(it.id, it.name, it.logo, it.categoryId, it.num.toString(), it.epgId, it.archiveDays.toString()).joinToString(FLD.toString())
    }

    internal fun decodeChannels(s: String): List<Channel> = s.split(REC).mapNotNull { r ->
        val f = r.split(FLD)
        if (f.size < 7 || f[0].isEmpty()) null
        else Channel(f[0], f[1], f[2], f[3], f[4].toIntOrNull() ?: 0, f[5], f[6].toIntOrNull() ?: 0)
    }

    // ── Guardar / leer ──

    fun saveCategories(ctx: Context, acc: Account, s: Section, list: List<Category>) {
        if (list.isNotEmpty()) write(File(dir(ctx, acc), "cats_${s.name}"), encodeCategories(list))
    }

    fun categories(ctx: Context, acc: Account, s: Section): Hit<Category>? =
        read(File(dir(ctx, acc), "cats_${s.name}"))?.let { (t, age) -> decodeCategories(t).takeIf { it.isNotEmpty() }?.let { Hit(it, age) } }

    fun saveChannels(ctx: Context, acc: Account, catId: String, list: List<Channel>) {
        if (list.isNotEmpty()) write(File(dir(ctx, acc), "ch_" + safe(catId)), encodeChannels(list))
    }

    fun channels(ctx: Context, acc: Account, catId: String): Hit<Channel>? =
        read(File(dir(ctx, acc), "ch_" + safe(catId)))?.let { (t, age) -> decodeChannels(t).takeIf { it.isNotEmpty() }?.let { Hit(it, age) } }
}
