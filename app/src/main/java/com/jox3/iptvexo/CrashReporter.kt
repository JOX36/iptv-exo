package com.jox3.iptvexo

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Registro de errores de la app (cierres y errores que la app esquivó).
 *
 * Guarda los últimos 30 en el equipo, ya LIMPIOS de datos privados: se quitan usuarios,
 * contraseñas y direcciones de servidores antes de guardar. Más adelante se pueden enviar
 * solos para revisarlos y arreglarlos sin que nadie tenga que tomar fotos de la pantalla.
 */
object CrashReporter {
    private const val FILE = "error_log.json"
    private const val MAX = 30
    private const val PREFS = "jox3_crash"

    @Volatile private var app: Context? = null

    fun init(ctx: Context) { app = ctx.applicationContext }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Qué estaba haciendo la app (pantalla, canal o video): se adjunta si se cierra. */
    @JvmStatic
    fun crumb(text: String) {
        val c = app ?: return
        runCatching { prefs(c).edit().putString("crumb", sanitize(text).take(120)).apply() }
    }

    /** La app está (o deja de estar) en pantalla: si muere estando a la vista, fue un cierre. */
    fun visible(ctx: Context, on: Boolean) {
        runCatching { prefs(ctx).edit().putBoolean("visible", on).commit() }
    }

    // ── Vigilancia de memoria ──
    // Cada minuto se anota cuánto usa la app y en qué (Java, nativa = video/decodificadores,
    // gráficos = imágenes y pantalla). Si un cierre por memoria ocurre, el reporte lleva la
    // última medida y la más alta, para saber qué la llenó. Si pasa de lo prudente para el
    // equipo, se vacía la memoria de imágenes antes de que el sistema cierre la app.
    @Volatile private var memStarted = false

    private fun mb(mi: android.os.Debug.MemoryInfo, k: String) = (mi.getMemoryStat(k)?.toLongOrNull() ?: 0L) / 1024

    fun startMemWatch(ctx: Context) {
        if (memStarted) return
        memStarted = true
        val c = ctx.applicationContext
        val h = android.os.Handler(android.os.HandlerThread("jox3-memoria").apply { start() }.looper)
        val am = c.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val total = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.totalMem / 1_048_576
        // Límite prudente: ~40 % de la RAM del equipo (en un TV Box de 2 GB, unos 780 MB)
        val limit = (total * 0.40).toLong().coerceAtLeast(350)
        val tick = object : Runnable {
            override fun run() {
                runCatching {
                    val mi = android.os.Debug.MemoryInfo().also { android.os.Debug.getMemoryInfo(it) }
                    val tot = mi.totalPss / 1024L
                    val txt = "total $tot MB (Java ${mb(mi, "summary.java-heap")}, nativa ${mb(mi, "summary.native-heap")}, " +
                        "gráficos ${mb(mi, "summary.graphics")}, código ${mb(mi, "summary.code")}, otros ${mb(mi, "summary.private-other")}" +
                        ", hilos ${threads()}, imágenes ${(runCatching { coil.Coil.imageLoader(c).memoryCache?.size }.getOrNull() ?: 0) / 1_048_576} MB" +
                        (prefs(c).getString("video", "")?.takeIf { it.isNotBlank() }?.let { ", video $it" } ?: "") + ")"
                    val p = prefs(c)
                    val ed = p.edit().putString("mem", txt)
                    if (tot > p.getLong("memMaxV", 0L)) ed.putLong("memMaxV", tot).putString("memMax", txt + " · " + (p.getString("crumb", "") ?: ""))
                    ed.apply()
                    // También si la memoria nativa (video, imágenes) se dispara aunque el total aún no
                    if (tot > limit || mb(mi, "summary.native-heap") > total * 0.20) {
                        android.util.Log.w("JOX3", "Memoria alta ($txt): se vacían las imágenes")
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            runCatching { coil.Coil.imageLoader(c).memoryCache?.clear() }
                            System.gc()
                        }
                        p.edit().putInt("memPress", p.getInt("memPress", 0) + 1).apply()
                    }
                }
                h.postDelayed(this, 60_000L)
            }
        }
        h.postDelayed(tick, 20_000L)
    }

    /** Lo último y lo más alto que se midió (se borra el máximo al arrancar de nuevo). */
    private fun memNote(ctx: Context): String {
        val p = prefs(ctx)
        val last = p.getString("mem", "").orEmpty()
        val max = p.getString("memMax", "").orEmpty()
        val press = p.getInt("memPress", 0)
        return buildString {
            if (last.isNotBlank()) append(" · última medida: ").append(last)
            if (max.isNotBlank() && max != last) append(" · la más alta: ").append(max)
            if (press > 0) append(" · se vació la memoria de imágenes ").append(press).append(" veces")
        }
    }

    private fun resetMem(ctx: Context) {
        prefs(ctx).edit().remove("mem").remove("memMax").remove("memMaxV").remove("memPress").apply()
    }

    /** Versión + cuál de las 3 apps ("1.1.999 envivo"), para saber dónde fue el cierre. */
    private fun verTag(ctx: Context): String =
        (runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "") +
            " " + com.jox3.iptvexo.BuildConfig.APP_MODE

    /** Dato del video que se está viendo (decodificador y tamaño), se adjunta a la medida de memoria. */
    @JvmStatic
    fun video(text: String) {
        val c = app ?: return
        runCatching { prefs(c).edit().putString("video", sanitize(text).take(100)).apply() }
    }

    private fun threads(): String = runCatching {
        java.io.File("/proc/self/status").readLines().firstOrNull { it.startsWith("Threads:") }?.substringAfter(":")?.trim().orEmpty()
    }.getOrDefault("")

    /** Memoria del equipo, para saber si los cierres son de TV Box con poca RAM. */
    private fun ram(ctx: Context): String = runCatching {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        "${mi.totalMem / 1_048_576} MB, libre ${mi.availMem / 1_048_576} MB, app máx ${am.largeMemoryClass} MB" +
            (if (am.isLowRamDevice) ", equipo de poca RAM" else "")
    }.getOrDefault("")

    @JvmStatic
    fun report(ctx: Context, e: Throwable, fatal: Boolean, thread: String = Thread.currentThread().name) {
        runCatching {
            val sw = StringWriter(); e.printStackTrace(PrintWriter(sw))
            val trace = sanitize(sw.toString()).take(6000)
            val entry = JSONObject()
                .put("time", System.currentTimeMillis())
                .put("fatal", fatal)
                .put("version", verTag(ctx))
                .put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
                .put("android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                .put("tv", ctx.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK))
                .put("thread", thread)
                .put("ram", ram(ctx) + memNote(ctx))
                .put("doing", prefs(ctx).getString("crumb", "") ?: "")
                .put("type", e.javaClass.name)
                .put("message", sanitize(e.message ?: "").take(300))
                .put("signature", signature(e))
                .put("trace", trace)
            val f = File(ctx.filesDir, FILE)
            val arr = runCatching { JSONArray(f.readText()) }.getOrDefault(JSONArray())
            arr.put(entry)
            val keep = JSONArray()
            for (i in maxOf(0, arr.length() - MAX) until arr.length()) keep.put(arr.get(i))
            f.writeText(keep.toString())
        }
    }

    private fun add(ctx: Context, entry: JSONObject) = runCatching {
        val f = File(ctx.filesDir, FILE)
        val arr = runCatching { JSONArray(f.readText()) }.getOrDefault(JSONArray())
        arr.put(entry)
        val keep = JSONArray()
        for (i in maxOf(0, arr.length() - MAX) until arr.length()) keep.put(arr.get(i))
        f.writeText(keep.toString())
    }

    private fun exitEntry(ctx: Context, type: String, msg: String, doing: String, trace: String, extra: String = "") = JSONObject()
        .put("time", System.currentTimeMillis())
        .put("fatal", true)
        .put("version", verTag(ctx))
        .put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
        .put("android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        .put("tv", ctx.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK))
        .put("thread", "")
        .put("ram", ram(ctx) + extra)
        .put("doing", doing)
        .put("type", type)
        .put("message", sanitize(msg).take(300))
        .put("signature", "$type @ ${doing.substringBefore(':')}")
        .put("trace", sanitize(trace).take(6000))

    /**
     * Cierres que no son errores de Java (no pasan por el aviso de siempre): falta de memoria,
     * fallos del decodificador (nativos) o la app congelada (ANR). En Android 11+ el sistema dice
     * la causa; en equipos más viejos se sabe porque la app murió estando en pantalla.
     * Devuelve un texto para avisar al usuario, o null si no hubo nada.
     */
    fun checkLastExit(ctx: Context, javaCrash: Boolean): String? = runCatching {
        val p = prefs(ctx)
        val wasVisible = p.getBoolean("visible", false)
        val doing = p.getString("crumb", "") ?: ""
        p.edit().putBoolean("visible", false).commit()
        var msg: String? = null
        if (Build.VERSION.SDK_INT >= 30) {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val last = p.getLong("exitTs", 0L)
            val list = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 5).filter { it.timestamp > last }
            if (list.isNotEmpty()) p.edit().putLong("exitTs", list.maxOf { it.timestamp }).apply()
            for (x in list.sortedBy { it.timestamp }) {
                val fg = x.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
                val (name, human) = when (x.reason) {
                    android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "SinMemoria" to "el equipo se quedó sin memoria"
                    android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "FalloNativo" to "falló el decodificador de video o audio"
                    android.app.ApplicationExitInfo.REASON_ANR -> "Congelada" to "la app se quedó congelada y el sistema la cerró"
                    android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "ExcesoRecursos" to "usó demasiados recursos del equipo"
                    android.app.ApplicationExitInfo.REASON_SIGNALED -> "CerradaPorSistema" to "el sistema la cerró (normalmente por memoria)"
                    android.app.ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "FalloAlAbrir" to "no pudo arrancar"
                    else -> continue
                }
                // Cerrada a la vista del usuario, o congelada (eso siempre molesta)
                if (!fg && x.reason != android.app.ApplicationExitInfo.REASON_ANR) continue
                val trace = if (x.reason == android.app.ApplicationExitInfo.REASON_ANR)
                    runCatching { x.traceInputStream?.bufferedReader()?.use { r -> CharArray(6000).let { b -> String(b, 0, maxOf(0, r.read(b))) } } }.getOrNull().orEmpty()
                else ""
                add(ctx, exitEntry(ctx, name, x.description ?: human, doing, trace,
                    ", al cerrarse usaba ${x.pss / 1024} MB (pss) / ${x.rss / 1024} MB (rss)" + memNote(ctx)))
                msg = human
            }
        } else if (wasVisible && !javaCrash) {
            add(ctx, exitEntry(ctx, "CierreSinAviso", "La app murió estando en pantalla (memoria o decodificador)", doing, "", memNote(ctx)))
            msg = "se cerró sin dejar error (suele ser falta de memoria del equipo o el decodificador)"
        }
        resetMem(ctx)
        msg?.let { it + if (doing.isNotBlank()) ".\nEstaba en: $doing" else "." }
    }.getOrNull()

    /** Envía al servidor (ya limpios de datos privados) los errores que aún no se enviaron. */
    fun upload(ctx: Context) {
        Thread {
            runCatching {
                val f = File(ctx.filesDir, FILE)
                val arr = runCatching { JSONArray(f.readText()) }.getOrDefault(JSONArray())
                val pending = (0 until arr.length()).map { arr.getJSONObject(it) }.filter { !it.optBoolean("sent") }.takeLast(10)
                if (pending.isEmpty()) return@runCatching
                val items = JSONArray()
                pending.forEach { e ->
                    items.put(JSONObject()
                        .put("sig", e.optString("signature").take(200)).put("ver", e.optString("version"))
                        .put("device", e.optString("device")).put("android", e.optString("android"))
                        .put("tv", e.optBoolean("tv")).put("fatal", e.optBoolean("fatal"))
                        .put("type", e.optString("type").take(120)).put("msg", e.optString("message"))
                        .put("ram", e.optString("ram")).put("doing", e.optString("doing"))
                        .put("trace", e.optString("trace").take(4000)).put("time", e.optLong("time")))
                }
                val body = JSONObject().put("items", items).toString()
                    .toRequestBody("application/json".toMediaType())
                val req = okhttp3.Request.Builder().url("${com.jox3.iptvexo.tv.data.CloudSync.SERVER}/v1/errors").post(body).build()
                val ok = com.jox3.iptvexo.NetClient.api().newCall(req).execute().use { it.isSuccessful }
                if (!ok) return@runCatching
                // Marcar como enviados (releer por si llegó otro mientras tanto)
                synchronized(this) {
                    val cur = runCatching { JSONArray(f.readText()) }.getOrDefault(JSONArray())
                    val sentTimes = pending.map { it.optLong("time") }.toSet()
                    for (i in 0 until cur.length()) cur.getJSONObject(i).let { if (it.optLong("time") in sentTimes) it.put("sent", true) }
                    f.writeText(cur.toString())
                }
            }
        }.apply { isDaemon = true; name = "jox3-errores" }.start()
    }

    /** Errores guardados (los más nuevos al final). */
    fun entries(ctx: Context): List<JSONObject> = runCatching {
        val arr = JSONArray(File(ctx.filesDir, FILE).readText())
        (0 until arr.length()).map { arr.getJSONObject(it) }
    }.getOrDefault(emptyList())

    fun clear(ctx: Context) { runCatching { File(ctx.filesDir, FILE).delete() } }

    /** Huella del error: tipo + primeras líneas propias de la app (para agrupar los repetidos). */
    fun signature(e: Throwable): String {
        val frames = e.stackTrace.filter { it.className.startsWith("com.jox3") }.take(3)
            .ifEmpty { e.stackTrace.take(3).toList() }
        return e.javaClass.simpleName + " @ " + frames.joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
    }

    /** Quita usuario, contraseña y servidor de cualquier texto (URLs de Xtream, parámetros…). */
    fun sanitize(s: String): String = s
        .replace(Regex("(?i)(username|password|user|pass)=[^&\\s\"']+"), "$1=***")
        .replace(Regex("(?i)/(live|movie|series|timeshift)/[^/\\s]+/[^/\\s]+/"), "/$1/***/***/")
        .replace(Regex("(?i)\\b(https?)://[^/\\s\"':]+(:\\d+)?"), "$1://<servidor>")
}
