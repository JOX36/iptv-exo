package com.jox3.tvdesktop.core

import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Valores guardados en un archivo JSON propio (como las "preferencias" de Android), para cosas
 * que pueden ser cientos de entradas y no conviene meter en los ajustes. Se guarda en disco
 * un momento después del último cambio.
 */
class JsonPrefs(private val name: String) {
    private val file get() = File(AppDirs.data, name)
    private var obj: JSONObject? = null
    private var pending: ScheduledFuture<*>? = null

    @Synchronized private fun o(): JSONObject = obj ?: (SafeFile.read(file) { JSONObject(it) } ?: JSONObject()).also { obj = it }

    @Synchronized fun string(key: String): String? = o().optString(key, "").ifEmpty { if (o().has(key)) "" else null }
    @Synchronized fun has(key: String) = o().has(key)
    @Synchronized fun bool(key: String, def: Boolean) = o().optBoolean(key, def)
    @Synchronized fun int(key: String, def: Int) = o().optInt(key, def)
    @Synchronized fun keys(): List<String> = o().keys().asSequence().toList()
    @Synchronized fun put(key: String, v: Any) { o().put(key, v); save() }
    @Synchronized fun remove(key: String) { if (o().remove(key) != null) save() }
    @Synchronized fun removeAll(keys: Collection<String>) { keys.forEach { o().remove(it) }; save() }

    private fun save() {
        pending?.cancel(false)
        pending = writer.schedule({
            val text = synchronized(this) { o().toString() }
            try { SafeFile.write(file, text) } catch (e: Exception) { Log.w("No se pudo guardar $name", e) }
        }, 1500, TimeUnit.MILLISECONDS)
    }

    companion object {
        private val writer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "jox3-prefs").apply { isDaemon = true } }
    }
}
