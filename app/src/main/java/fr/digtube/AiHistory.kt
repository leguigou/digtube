package fr.digtube

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** Aucun prompt enrichi, pièce jointe, secret ou réponse brute du fournisseur dans l’historique. */
internal object ConversationCodec {
    fun encode(turns: List<AiTurn>): String = JSONArray(turns.takeLast(8).map { turn ->
        JSONObject().put("q", turn.question.take(3500)).put("mode", turn.plan.mode.name)
            .put("summary", turn.plan.summary).put("queries", JSONArray(turn.plan.queries))
            .put("secondsMax", turn.plan.maxSeconds).put("subsMax", turn.plan.maxSubscribers)
            .put("note", turn.note).put("hits", JSONArray(turn.hits.take(12).map { hit ->
                val v = hit.video
                JSONObject().put("id", v.id).put("title", v.title.take(220)).put("creator", v.channel.take(100))
                    .put("channelId", v.channelId).put("short", v.explicitShort).put("seconds", v.seconds)
                    .put("published", v.published).put("reason", hit.reason).put("subs", hit.subscribers)
            }))
    }).toString()

    fun decode(raw: String): List<AiTurn> {
        val data = JSONArray(raw)
        return (0 until data.length()).map { position ->
            val t = data.getJSONObject(position)
            val queries = t.getJSONArray("queries")
            val plan = SearchPlan(AiMode.valueOf(t.getString("mode")), t.getString("summary"),
                (0 until queries.length()).map(queries::getString), t.optLong("secondsMax").takeIf { it > 0 },
                t.optLong("subsMax").takeIf { it > 0 })
            val items = t.getJSONArray("hits")
            AiTurn(t.getString("q"), plan, (0 until items.length()).mapNotNull { i ->
                val item = items.getJSONObject(i)
                val id = item.getString("id").takeIf(YouTubeLinks::isVideoId) ?: return@mapNotNull null
                AiHit(Video(id, item.getString("title"), item.optString("creator"), item.optString("channelId"),
                    published = item.optString("published"), seconds = item.optLong("seconds").takeIf { it > 0 },
                    explicitShort = item.optBoolean("short")), item.optString("reason"), item.optLong("subs", -1).takeIf { it >= 0 })
            }, t.optString("note"))
        }
    }
}

/** Une seule file d’écriture, y compris si l’activité est recréée. */
internal class AiHistory(context: Context) {
    private val file = File(context.noBackupFilesDir, "assistant.db")
    private companion object { val io = Executors.newSingleThreadExecutor() }

    private fun <T> access(block: (SQLiteDatabase) -> T, done: (Result<T>) -> Unit) = io.execute {
        done(runCatching {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                db.execSQL("CREATE TABLE IF NOT EXISTS chats(id TEXT PRIMARY KEY, title TEXT, turns TEXT)")
                block(db)
            }
        })
    }

    fun save(id: String, turns: List<AiTurn>, done: (Result<Unit>) -> Unit) = access({ db ->
        val title = turns.first().question.ifBlank { turns.first().plan.summary }.take(80)
        db.beginTransaction()
        try {
            db.execSQL("INSERT OR REPLACE INTO chats VALUES(?,?,?)", arrayOf(id, title, ConversationCodec.encode(turns)))
            db.execSQL("DELETE FROM chats WHERE rowid NOT IN (SELECT rowid FROM chats ORDER BY rowid DESC LIMIT 15)")
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }, done)

    fun list(done: (Result<List<Pair<String,String>>>) -> Unit) = access({ db ->
        db.rawQuery("SELECT id,title FROM chats ORDER BY rowid DESC", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) }
        }
    }, done)

    fun read(id: String, done: (Result<List<AiTurn>>) -> Unit) = access({ db ->
        db.rawQuery("SELECT turns FROM chats WHERE id=?", arrayOf(id)).use { c ->
            check(c.moveToFirst())
            ConversationCodec.decode(c.getString(0))
        }
    }, done)

    fun clear(done: (Result<Unit>) -> Unit) = access({ it.execSQL("DELETE FROM chats") }, done)
}
