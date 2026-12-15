package fr.digtube

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Base SQLite de l’historique de visionnage et des positions de reprise (`history.db`). Toutes les opérations
 * passent par un seul fil d’arrière-plan ([writer]), dans l’ordre d’arrivée : chaque modification ne touche que sa
 * ligne, et rien ne bloque l’affichage. [measure] chronomètre chaque écriture (réglage « Mesurer… »).
 */
internal class HistoryDatabase(context: Context, private val measure: (String, () -> Unit) -> Unit = { _, block -> block() }) :
    SQLiteOpenHelper(context.applicationContext, NAME, null, 2), HistorySink {

    companion object {
        const val NAME = "history.db"
    }

    val writer: ExecutorService = Executors.newSingleThreadExecutor { task -> Thread(task, "digtube-history").apply { priority = Thread.NORM_PRIORITY - 1 } }

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE watched (
            id TEXT PRIMARY KEY NOT NULL,
            channel_id TEXT NOT NULL DEFAULT '',
            title TEXT NOT NULL DEFAULT '',
            channel TEXT NOT NULL DEFAULT '',
            thumbnail TEXT NOT NULL DEFAULT '',
            short INTEGER NOT NULL DEFAULT 0,
            at INTEGER NOT NULL,
            first INTEGER NOT NULL,
            count INTEGER NOT NULL DEFAULT 1,
            playback TEXT,
            captures INTEGER NOT NULL DEFAULT 0,
            captured_at INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("CREATE INDEX watched_at ON watched(at DESC)")
        db.execSQL("CREATE TABLE resume (id TEXT PRIMARY KEY NOT NULL, seconds INTEGER NOT NULL, at INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Version 2 : captures d’écran par vidéo (les lignes existantes en ont 0).
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE watched ADD COLUMN captures INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE watched ADD COLUMN captured_at INTEGER NOT NULL DEFAULT 0")
        }
    }

    // ---------- Lectures (au chargement, sur [writer])

    fun readWatched(): List<HistoryEntry> = readableDatabase.query("watched",
        arrayOf("id", "channel_id", "title", "channel", "thumbnail", "short", "at", "first", "count", "playback",
            "captures", "captured_at"),
        null, null, null, null, "at DESC").use { cursor ->
        val entries = ArrayList<HistoryEntry>(cursor.count)
        while (cursor.moveToNext()) {
            entries += HistoryEntry(cursor.getString(0), cursor.getString(1), cursor.getString(2), cursor.getString(3),
                cursor.getString(4), cursor.getInt(5) != 0, cursor.getLong(6), cursor.getLong(7), cursor.getInt(8),
                if (cursor.isNull(9)) null else cursor.getString(9), cursor.getInt(10), cursor.getLong(11))
        }
        entries
    }

    fun readResume(): Map<String, Pair<Int, Long>> = readableDatabase.query("resume", arrayOf("id", "seconds", "at"),
        null, null, null, null, null).use { cursor ->
        val positions = HashMap<String, Pair<Int, Long>>()
        while (cursor.moveToNext()) positions[cursor.getString(0)] = cursor.getInt(1) to cursor.getLong(2)
        positions
    }

    /** Remplace tout le contenu en une transaction (reprise des anciennes données). */
    fun replaceAll(entries: List<HistoryEntry>, positions: Map<String, Pair<Int, Long>>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("watched", null, null)
            db.delete("resume", null, null)
            entries.forEach { db.insertWithOnConflict("watched", null, values(it), SQLiteDatabase.CONFLICT_REPLACE) }
            positions.forEach { (id, position) ->
                db.insertWithOnConflict("resume", null, resumeValues(id, position.first, position.second), SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    // ---------- Écritures (HistorySink) : mises en file, une ligne à la fois

    override fun putWatch(entry: HistoryEntry) = write {
        writableDatabase.insertWithOnConflict("watched", null, values(entry), SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun deleteWatch(id: String) = write { writableDatabase.delete("watched", "id = ?", arrayOf(id)) }

    override fun putResume(id: String, seconds: Int, at: Long) = write {
        writableDatabase.insertWithOnConflict("resume", null, resumeValues(id, seconds, at), SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun deleteResume(id: String) = write { writableDatabase.delete("resume", "id = ?", arrayOf(id)) }

    override fun clear() = write {
        writableDatabase.delete("watched", null, null)
        writableDatabase.delete("resume", null, null)
    }

    /** Taille de la base sur le téléphone (fichier principal et journal). */
    fun sizeOnDisk(context: Context): Long {
        val file = context.getDatabasePath(NAME)
        return listOf(file, java.io.File(file.path + "-wal"), java.io.File(file.path + "-shm")).sumOf { it.length() }
    }

    private fun write(block: () -> Unit) {
        writer.execute {
            runCatching { measure("history_db") { block() } }
                .onFailure { android.util.Log.w("DigTubeHistory", "Écriture de l’historique impossible", it) }
        }
    }

    private fun values(entry: HistoryEntry) = ContentValues().apply {
        put("id", entry.id)
        put("channel_id", entry.channelId)
        put("title", entry.title)
        put("channel", entry.channel)
        put("thumbnail", entry.thumbnail)
        put("short", if (entry.short) 1 else 0)
        put("at", entry.at)
        put("first", entry.first)
        put("count", entry.count)
        put("playback", entry.playback)
        put("captures", entry.captures)
        put("captured_at", entry.capturedAt)
    }

    private fun resumeValues(id: String, seconds: Int, at: Long) = ContentValues().apply {
        put("id", id)
        put("seconds", seconds)
        put("at", at)
    }
}
