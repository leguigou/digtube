package fr.digtube

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File

/** Données reconstructibles, séparées de history.db et des sauvegardes personnelles. */
internal class FeedDatabase(context: Context, private val name: String) :
    SQLiteOpenHelper(context.applicationContext, name, null, if (name == CATALOG) 2 else 1) {
    private val file = context.getDatabasePath(name)

    override fun onCreate(db: SQLiteDatabase) {
        if (name == POSTS) {
            db.execSQL("CREATE TABLE posts(owner TEXT PRIMARY KEY, fetched INTEGER, payload TEXT)")
            return
        }
        db.execSQL("CREATE TABLE channels(id TEXT PRIMARY KEY, name TEXT, complete INTEGER, checked INTEGER)")
        db.execSQL("""CREATE TABLE videos(owner TEXT, id TEXT, published TEXT, pending INTEGER,
            payload TEXT, PRIMARY KEY(owner,id), FOREIGN KEY(owner) REFERENCES channels(id) ON DELETE CASCADE)""")
        db.execSQL("CREATE INDEX latest ON videos(pending,published DESC)")
        db.execSQL("CREATE TABLE feed_items(id TEXT PRIMARY KEY, position INTEGER, payload TEXT, saved INTEGER)")
    }

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(name == CATALOG && oldVersion == 1 && newVersion == 2)
        db.execSQL("ALTER TABLE feed_items ADD COLUMN payload TEXT")
        db.execSQL("ALTER TABLE feed_items ADD COLUMN saved INTEGER")
    }

    fun transaction(action: (SQLiteDatabase) -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            action(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun size() = listOf("", "-wal", "-shm", "-journal").sumOf { File(file.path + it).length() }

    fun compact() = writableDatabase.execSQL("VACUUM")

    companion object {
        const val POSTS = "posts.db"
        const val CATALOG = "catalog.db"
    }
}
