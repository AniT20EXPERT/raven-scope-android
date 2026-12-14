package com.ravenscope.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.Calendar

data class SampleRow(val ts: Double, val energy: Double, val state: String, val z: Double)
data class EventRow(val ts: Double, val kind: String, val detail: String)

/** SQLite persistence matching ravenscope/store.py. */
class Store(context: Context) : SQLiteOpenHelper(context, "ravenscope.db", null, 1) {
    private val lock = Any()
    private var lastSampleWrite = 0.0

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS samples (
                ts REAL PRIMARY KEY,
                energy REAL NOT NULL,
                state TEXT NOT NULL,
                n_links INTEGER NOT NULL,
                z REAL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS events (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                ts REAL NOT NULL,
                kind TEXT NOT NULL,
                detail TEXT
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_samples_ts ON samples(ts)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_events_ts ON events(ts)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun logSample(
        ts: Double,
        energy: Double,
        state: String,
        nLinks: Int,
        z: Double = 0.0,
        minInterval: Double = 1.0
    ) {
        if (ts - lastSampleWrite < minInterval) return
        lastSampleWrite = ts
        synchronized(lock) {
            try {
                val cv = ContentValues().apply {
                    put("ts", ts)
                    put("energy", energy)
                    put("state", state)
                    put("n_links", nLinks)
                    put("z", z)
                }
                writableDatabase.insertWithOnConflict("samples", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            } catch (_: Exception) {
            }
        }
    }

    fun logEvent(ts: Double, kind: String, detail: String = "") {
        synchronized(lock) {
            try {
                val cv = ContentValues().apply {
                    put("ts", ts)
                    put("kind", kind)
                    put("detail", detail)
                }
                writableDatabase.insert("events", null, cv)
            } catch (_: Exception) {
            }
        }
    }

    fun recentSamples(seconds: Double = 900.0): List<SampleRow> {
        val cutoff = System.currentTimeMillis() / 1000.0 - seconds
        val out = ArrayList<SampleRow>()
        synchronized(lock) {
            readableDatabase.rawQuery(
                "SELECT ts, energy, state, z FROM samples WHERE ts >= ? ORDER BY ts ASC",
                arrayOf(cutoff.toString())
            ).use { cur ->
                while (cur.moveToNext()) {
                    out.add(SampleRow(cur.getDouble(0), cur.getDouble(1), cur.getString(2), cur.getDouble(3)))
                }
            }
        }
        return out
    }

    fun recentEvents(limit: Int = 40): List<EventRow> {
        val out = ArrayList<EventRow>()
        synchronized(lock) {
            readableDatabase.rawQuery(
                "SELECT ts, kind, detail FROM events ORDER BY ts DESC LIMIT ?",
                arrayOf(limit.toString())
            ).use { cur ->
                while (cur.moveToNext()) {
                    out.add(EventRow(cur.getDouble(0), cur.getString(1), cur.getString(2) ?: ""))
                }
            }
        }
        return out
    }

    fun occupancyByHour(days: Double = 7.0): List<Double> {
        val cutoff = System.currentTimeMillis() / 1000.0 - days * 86400.0
        val buckets = DoubleArray(24)
        val counts = IntArray(24)
        val cal = Calendar.getInstance()
        synchronized(lock) {
            readableDatabase.rawQuery(
                "SELECT ts, energy FROM samples WHERE ts >= ?",
                arrayOf(cutoff.toString())
            ).use { cur ->
                while (cur.moveToNext()) {
                    cal.timeInMillis = (cur.getDouble(0) * 1000.0).toLong()
                    val h = cal.get(Calendar.HOUR_OF_DAY)
                    buckets[h] += cur.getDouble(1)
                    counts[h] += 1
                }
            }
        }
        return (0 until 24).map { i -> if (counts[i] > 0) buckets[i] / counts[i] else 0.0 }
    }
}
