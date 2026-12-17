package com.jox3.iptvexo.tv.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.database.sqlite.SQLiteStatement

/**
 * La guía de internet (XMLTV) guardada en una base de datos del equipo, no en la memoria.
 *
 * Antes cada programa de todos los canales (miles de canales × día y medio) vivía en la memoria
 * de la app: en un TV box de 2 GB eso era lo que más se comía y hacía que la app se cerrara.
 * Ahora en memoria solo queda la lista de canales (nombres, para emparejar) y los programas se
 * leen del disco cuando hacen falta, con un caché pequeño de los últimos canales consultados.
 *
 * Cada carga completa es una "generación" ([gen]): se escribe aparte y, al terminar, pasa a ser
 * la actual de un golpe. Mientras tanto la pantalla sigue leyendo la anterior, sin huecos.
 * Al abrir la app, si la guía guardada sigue fresca, se usa directo sin volver a leer los XML.
 */
internal object EpgDb {
    private const val NAME = "guia.db"
    private const val VERSION = 1
    private const val SEP = "\u001F"

    @Volatile private var helper: Helper? = null
    /** Generación que se está mostrando (0 = ninguna todavía). */
    @Volatile var gen = 0L

    private class Helper(ctx: Context) : SQLiteOpenHelper(ctx, NAME, null, VERSION) {
        override fun onConfigure(db: SQLiteDatabase) { db.enableWriteAheadLogging() }
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE prog (gen INTEGER NOT NULL, chan TEXT NOT NULL, start INTEGER NOT NULL, stop INTEGER NOT NULL, " +
                "title TEXT NOT NULL, descr TEXT NOT NULL, icon TEXT NOT NULL, cat TEXT NOT NULL, live INTEGER NOT NULL, " +
                "isnew INTEGER NOT NULL, ep TEXT NOT NULL)")
            db.execSQL("CREATE INDEX prog_chan ON prog (gen, chan, start)")
            db.execSQL("CREATE INDEX prog_time ON prog (gen, start)")
            db.execSQL("CREATE TABLE chan (gen INTEGER NOT NULL, k TEXT NOT NULL, id TEXT NOT NULL, code TEXT NOT NULL, " +
                "names TEXT NOT NULL, cnt INTEGER NOT NULL, PRIMARY KEY (gen, k))")
            db.execSQL("CREATE TABLE meta (k TEXT PRIMARY KEY, v TEXT NOT NULL)")
        }
        override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
            db.execSQL("DROP TABLE IF EXISTS prog"); db.execSQL("DROP TABLE IF EXISTS chan"); db.execSQL("DROP TABLE IF EXISTS meta")
            onCreate(db)
        }
    }

    fun init(ctx: Context) {
        if (helper != null) return
        synchronized(this) { if (helper == null) helper = Helper(ctx.applicationContext) }
    }

    private fun db(): SQLiteDatabase = helper!!.writableDatabase

    // ── Últimos canales consultados (pocos: lo demás se lee del disco) ──
    private val cache = object : android.util.LruCache<String, List<ExternalEpg.Prog>>(48) {}

    private fun prog(c: android.database.Cursor) = ExternalEpg.Prog(
        c.getLong(0), c.getLong(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5),
        c.getInt(6) == 1, c.getInt(7) == 1, c.getString(8))
    private const val COLS = "start, stop, title, descr, icon, cat, live, isnew, ep"

    /** Programas de un canal, por hora. */
    fun progs(key: String): List<ExternalEpg.Prog> {
        val g = gen
        if (g == 0L || helper == null) return emptyList()
        val ck = "$g|$key"
        cache.get(ck)?.let { return it }
        val out = ArrayList<ExternalEpg.Prog>()
        runCatching {
            db().rawQuery("SELECT $COLS FROM prog WHERE gen = ? AND chan = ? ORDER BY start", arrayOf(g.toString(), key)).use { c ->
                while (c.moveToNext()) out += prog(c)
            }
        }
        cache.put(ck, out)
        return out
    }

    /**
     * Recorre los programas entre dos horas sin cargarlos todos en memoria.
     * [keys]: solo esos canales (null = todos). Devolver false desde [each] corta el recorrido.
     */
    fun scan(fromSec: Long, toSec: Long, keys: Set<String>? = null, each: (String, ExternalEpg.Prog) -> Boolean) {
        val g = gen
        if (g == 0L || helper == null) return
        runCatching {
            db().rawQuery("SELECT chan, $COLS FROM prog WHERE gen = ? AND start < ? AND stop > ? ORDER BY chan, start",
                arrayOf(g.toString(), toSec.toString(), fromSec.toString())).use { c ->
                while (c.moveToNext()) {
                    val k = c.getString(0)
                    if (keys != null && k !in keys) continue
                    val p = ExternalEpg.Prog(c.getLong(1), c.getLong(2), c.getString(3), c.getString(4), c.getString(5),
                        c.getString(6), c.getInt(7) == 1, c.getInt(8) == 1, c.getString(9))
                    if (!each(k, p)) break
                }
            }
        }
    }

    // ── Escribir una carga ──

    /** Escritor de una generación: programas y canales en lotes (sin llenar la memoria). */
    class Writer(val gen: Long) {
        private val db = db()
        private val ins: SQLiteStatement = db.compileStatement(
            "INSERT INTO prog (gen, chan, start, stop, title, descr, icon, cat, live, isnew, ep) VALUES (?,?,?,?,?,?,?,?,?,?,?)")
        private var n = 0
        init { db.beginTransaction() }

        fun prog(chan: String, p: ExternalEpg.Prog) {
            ins.clearBindings()
            ins.bindLong(1, gen); ins.bindString(2, chan); ins.bindLong(3, p.start); ins.bindLong(4, p.stop)
            ins.bindString(5, p.title); ins.bindString(6, p.desc); ins.bindString(7, p.icon); ins.bindString(8, p.category)
            ins.bindLong(9, if (p.live) 1 else 0); ins.bindLong(10, if (p.isNew) 1 else 0); ins.bindString(11, p.episode)
            ins.executeInsert()
            // Lotes de 4000: el diario de la base no crece sin fin
            if (++n % 4000 == 0) { db.setTransactionSuccessful(); db.endTransaction(); db.beginTransaction() }
        }

        /** Cuántos programas quedaron por canal en esta generación. */
        fun counts(): Map<String, Int> {
            db.setTransactionSuccessful(); db.endTransaction(); db.beginTransaction()
            val out = HashMap<String, Int>()
            db.rawQuery("SELECT chan, COUNT(*) FROM prog WHERE gen = ? GROUP BY chan", arrayOf(gen.toString())).use { c ->
                while (c.moveToNext()) out[c.getString(0)] = c.getInt(1)
            }
            return out
        }

        fun chans(list: Collection<ExternalEpg.Chan>) {
            val v = ContentValues()
            for (c in list) {
                v.clear()
                v.put("gen", gen); v.put("k", c.key); v.put("id", c.id); v.put("code", c.code)
                v.put("names", c.names.joinToString(SEP)); v.put("cnt", c.progCount)
                db.insertWithOnConflict("chan", null, v, SQLiteDatabase.CONFLICT_REPLACE)
            }
        }

        fun finish(meta: Map<String, String> = emptyMap()) {
            val v = ContentValues()
            for ((k, value) in meta) { v.clear(); v.put("k", k); v.put("v", value); db.insertWithOnConflict("meta", null, v, SQLiteDatabase.CONFLICT_REPLACE) }
            db.setTransactionSuccessful(); db.endTransaction()
            ins.close()
        }

        /** Algo falló: se descarta lo escrito de esta generación. */
        fun abort() {
            runCatching { db.endTransaction() }
            runCatching { ins.close() }
            runCatching { db.delete("prog", "gen = ?", arrayOf(gen.toString())); db.delete("chan", "gen = ?", arrayOf(gen.toString())) }
        }
    }

    fun writer(gen: Long): Writer? = if (helper == null) null else runCatching { Writer(gen) }.getOrNull()

    /** Pasa a mostrar [g] y borra las anteriores (en segundo plano: no frena la pantalla). */
    fun switchTo(g: Long) {
        gen = g
        cache.evictAll()
        Thread {
            runCatching {
                val d = db()
                d.delete("prog", "gen <> ?", arrayOf(g.toString()))
                d.delete("chan", "gen <> ?", arrayOf(g.toString()))
            }
        }.apply { priority = Thread.MIN_PRIORITY; isDaemon = true }.start()
    }

    /** Se agregaron programas a la generación actual (búsqueda de más guías): el caché se renueva. */
    fun touched() = cache.evictAll()

    fun meta(k: String): String? = runCatching {
        db().rawQuery("SELECT v FROM meta WHERE k = ?", arrayOf(k)).use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()

    /** Canales guardados de la generación [g] (para abrir sin volver a leer los XML). */
    fun loadChans(g: Long): List<ExternalEpg.Chan> {
        val out = ArrayList<ExternalEpg.Chan>()
        runCatching {
            db().rawQuery("SELECT k, id, code, names, cnt FROM chan WHERE gen = ?", arrayOf(g.toString())).use { c ->
                while (c.moveToNext()) {
                    val names = c.getString(3).let { if (it.isEmpty()) emptyList() else it.split(SEP) }
                    out += ExternalEpg.Chan(c.getString(0), c.getString(1), c.getString(2), names).also { it.progCount = c.getInt(4) }
                }
            }
        }
        return out
    }
}
