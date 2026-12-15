package fr.digtube

import android.content.ContentUris
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore

internal data class CaptureSource(
    val created: Long, val video: Video? = null, val positionMs: Long? = null,
    val local: Uri? = null, val frameIndex: Int? = null
) {
    companion object {
        private val youtube = Regex("""DigTube-([A-Za-z0-9_-]{11})-(\d{13})\.png""")
        private val studio = Regex("""DigTube-image-(\d+)-(\d{13})\.png""")

        fun legacy(name: String): CaptureSource? {
            youtube.matchEntire(name)?.let { match ->
                return CaptureSource(match.groupValues[2].toLong(), Video(match.groupValues[1]))
            }
            studio.matchEntire(name)?.let { match ->
                val frame = match.groupValues[1].toIntOrNull()?.takeIf { it > 0 } ?: return null
                return CaptureSource(match.groupValues[2].toLong(), frameIndex = frame - 1)
            }
            return null
        }
    }
}

internal data class Capture(val uri: Uri, val source: CaptureSource)

/** Index local des liens, sans copie des PNG. La liste provient des fichiers réellement disponibles. */
internal class CaptureStore(private val app: Context) : SQLiteOpenHelper(app, "captures.db", null, 1) {
    private val resolver = app.contentResolver
    private val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE captures(uri TEXT PRIMARY KEY, created INTEGER, video TEXT, title TEXT,
            channel TEXT, channelId TEXT, short INTEGER, position INTEGER, local TEXT, frame INTEGER)""")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Migration inconnue")

    @Synchronized fun record(uri: Uri, source: CaptureSource) {
        val v = source.video
        writableDatabase.execSQL("INSERT OR REPLACE INTO captures VALUES(?,?,?,?,?,?,?,?,?,?)",
            arrayOf(uri.toString(), source.created, v?.id, v?.title, v?.channel, v?.channelId,
                if (v?.explicitShort == true) 1 else 0, source.positionMs, source.local?.toString(), source.frameIndex))
    }

    private fun metadata(): Map<Uri, CaptureSource> = readableDatabase.rawQuery("SELECT * FROM captures", null).use { rows ->
        buildMap {
            while (rows.moveToNext()) {
                val v = rows.getString(2)?.let { Video(it, rows.getString(3), rows.getString(4), rows.getString(5),
                    explicitShort = rows.getInt(6) == 1) }
                put(Uri.parse(rows.getString(0)), CaptureSource(rows.getLong(1), v,
                    if (rows.isNull(7)) null else rows.getLong(7), rows.getString(8)?.let(Uri::parse),
                    if (rows.isNull(9)) null else rows.getInt(9)))
            }
        }
    }

    private fun forget(uri: Uri) {
        writableDatabase.delete("captures", "uri=?", arrayOf(uri.toString()))
    }

    data class Gallery(val entries: List<Capture>, val partial: Boolean)

    @Synchronized fun list(folder: String): Gallery {
        val saved = metadata()
        val found = linkedMapOf<Uri, CaptureSource>()
        var partial = false
        fun collect(uri: Uri, name: String) {
            val source = saved[uri] ?: CaptureSource.legacy(name) ?: return
            found[uri] = source
        }
        runCatching {
            val cols = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME)
            val filter = "owner_package_name=? AND is_pending=0 AND is_trashed=0 AND mime_type=?"
            checkNotNull(resolver.query(collection, cols, filter, arrayOf(app.packageName, "image/png"), null)).use { rows ->
                while (rows.moveToNext()) collect(ContentUris.withAppendedId(collection, rows.getLong(0)), rows.getString(1))
            }
        }.onFailure { partial = true }
        val trees = saved.keys.filter { DocumentsContract.isTreeUri(it) }.map {
            DocumentsContract.buildTreeDocumentUri(it.authority!!, DocumentsContract.getTreeDocumentId(it))
        }.toMutableSet()
        if (folder.startsWith("tree:")) trees.add(Uri.parse(folder.removePrefix("tree:")))
        for (tree in trees) runCatching {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            checkNotNull(resolver.query(children, cols, null, null, null)).use { rows ->
                while (rows.moveToNext()) {
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, rows.getString(0))
                    collect(uri, rows.getString(1).orEmpty())
                }
                if (rows.extras.getBoolean(DocumentsContract.EXTRA_LOADING)) partial = true
            }
        }.onFailure { partial = true }
        // Un volume démonté, une corbeille ou une permission révoquée peuvent être temporaires.
        // On conserve les liens de ces images pour les retrouver si elles redeviennent disponibles.
        return Gallery(found.map { Capture(it.key, it.value) }.sortedByDescending { it.source.created }, partial)
    }

    @Synchronized fun delete(capture: Capture): Boolean {
        val uri = capture.uri
        val removed = if (DocumentsContract.isTreeUri(uri)) DocumentsContract.deleteDocument(resolver, uri)
            else resolver.delete(uri, "owner_package_name=?", arrayOf(app.packageName)) > 0
        if (removed) forget(uri)
        return removed
    }
}
