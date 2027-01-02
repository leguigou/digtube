package fr.digtube

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import java.io.File
import java.time.OffsetDateTime
import org.json.JSONObject

/**
 * Index des dernières vidéos de chaque chaîne suivie ou aimée, gardé sur le téléphone.
 *
 * - Quand une vérification est due, le flux public de la chaîne est relu : les vidéos
 *   nouvelles sont ajoutées, celles déjà connues mises à jour (titre, miniature, vues).
 * - Une chaîne qui a publié du nouveau est ensuite chargée en entier (durées, vues, repérage des Shorts) ; tant
 *   que ce n’est pas fait, ses nouveautés restent « en attente » et ne s’affichent pas (un Short non repéré
 *   apparaîtrait sinon en grande carte puis disparaîtrait).
 * - Une chaîne dont tu te désabonnes (ou que tu n’aimes plus) est retirée de l’index avec ses vidéos.
 *
 * Toutes les méthodes sont synchronisées : l’index est lu et modifié depuis plusieurs fils de chargement.
 */
internal class ChannelIndex(context: Context) {
    private class Entry(val id: String, var name: String, var complete: Boolean, var checkedAt: Long,
                        val videos: LinkedHashMap<String, Video>, val pending: HashSet<String>)

    private val file = File(context.filesDir, "channel_index.json")
    private val entries = LinkedHashMap<String, Entry>()
    private var loaded = false
    private val database = FeedDatabase(context, FeedDatabase.CATALOG)
    private val dirty = mutableSetOf<String>()

    fun size() = database.size() + file.length()

    private fun migrate() {
        if (!file.isFile) return
        val channels = JSONObject(file.readText()).getJSONArray("channels")
        database.transaction { db ->
            repeat(channels.length()) { index ->
                val item = channels.getJSONObject(index)
                val id = item.getString("id")
                val videos = LinkedHashMap<String, Video>()
                val list = item.getJSONArray("videos")
                repeat(list.length()) { v -> decode(list.getJSONObject(v)).let { videos[it.id] = it } }
                val pending = HashSet<String>()
                item.optJSONArray("pending")?.let { array -> repeat(array.length()) { pending += array.getString(it) } }
                // Une interruption après validation peut laisser le fichier en place.
                val alreadyCopied = db.rawQuery("SELECT 1 FROM channels WHERE id=?", arrayOf(id)).use { it.moveToFirst() }
                if (!alreadyCopied) write(db, Entry(id, item.optString("name"), item.optBoolean("complete"),
                    item.optLong("checkedAt"), videos, pending))
            }
        }
        file.delete()
    }

    /** Petit lot pour le premier rendu, puis restauration du catalogue sur le fil de travail. */
    @Synchronized fun preview(): List<Video> = runCatching {
        migrate()
        val db = database.readableDatabase
        val now = System.currentTimeMillis()
        val cached = db.rawQuery("""SELECT payload FROM feed_items WHERE payload IS NOT NULL
            AND saved BETWEEN ? AND ? ORDER BY position LIMIT 20""",
            arrayOf((now - 86_400_000L).toString(), now.toString())).use { cursor ->
            buildList {
                while (cursor.moveToNext()) runCatching { decode(JSONObject(cursor.getString(0))) }.getOrNull()?.let { add(it) }
            }
        }
        if (cached.isNotEmpty()) return@runCatching cached
        db.rawQuery("""SELECT v.payload FROM videos v
            JOIN channels c ON c.id=v.owner LEFT JOIN feed_items f ON v.id=f.id AND f.saved IS NULL
            WHERE v.pending=0 AND c.complete=1
            ORDER BY f.position IS NULL, f.position, v.published DESC LIMIT 20""", null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(decode(JSONObject(cursor.getString(0)))) }
        }
    }.getOrElse { emptyList() }

    private fun ensure() {
        if (loaded) return
        runCatching { migrate() }
        runCatching {
            val db = database.readableDatabase
            db.rawQuery("SELECT id,name,complete,checked FROM channels", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0)
                    entries[id] = Entry(id, cursor.getString(1), cursor.getInt(2) != 0, cursor.getLong(3),
                        LinkedHashMap(), HashSet())
                }
            }
            db.rawQuery("SELECT owner,pending,payload FROM videos", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val entry = entries[cursor.getString(0)] ?: continue
                    val video = decode(JSONObject(cursor.getString(2)))
                    entry.videos[video.id] = video
                    if (cursor.getInt(1) != 0) entry.pending.add(video.id)
                }
            }
        }.onFailure { Log.w("DigTubeFeed", "Lecture du catalogue", it) }
        loaded = true
    }

    /** Garde seulement les chaînes encore suivies ou aimées : les autres sont retirées avec leurs vidéos. */
    @Synchronized fun retain(channels: Collection<String>) {
        ensure()
        val keep = channels.toHashSet()
        dirty.addAll(entries.keys.filterNot { it in keep })
        entries.keys.retainAll(keep)
    }

    /**
     * Résultat du flux public d’une chaîne : ajoute les nouvelles vidéos (en attente), met à jour les autres.
     * Renvoie vrai si la chaîne doit être chargée en entier (jamais chargée, ou nouveautés en attente).
     */
    @Synchronized fun mergeLight(channel: String, name: String, videos: List<Video>): Boolean {
        ensure()
        val entry = entries.getOrPut(channel) { Entry(channel, name, false, 0L, LinkedHashMap(), HashSet()) }
        if (name.isNotBlank()) entry.name = name
        entry.checkedAt = System.currentTimeMillis()
        videos.forEach { video ->
            val known = entry.videos[video.id]
            if (known == null) {
                entry.videos[video.id] = video
                entry.pending += video.id
            } else {
                // Mise à jour légère : on garde durée et repérage Short de la version complète.
                entry.videos[video.id] = known.copy(title = video.title.ifBlank { known.title },
                    thumbnail = video.thumbnail.ifBlank { known.thumbnail }, views = video.views ?: known.views,
                    published = video.published.ifBlank { known.published },
                    explicitShort = known.explicitShort || video.explicitShort)
            }
        }
        trim(entry)
        dirty.add(channel)
        return !entry.complete || entry.pending.isNotEmpty()
    }

    /** Résultat complet d’une chaîne (durées, vues, Shorts repérés) : ses vidéos ne sont plus en attente. */
    @Synchronized fun mergeFull(channel: String, videos: List<Video>) {
        ensure()
        val entry = entries.getOrPut(channel) { Entry(channel, "", false, 0L, LinkedHashMap(), HashSet()) }
        videos.forEach { entry.videos[it.id] = it }
        entry.pending.clear()
        entry.complete = true
        entry.checkedAt = System.currentTimeMillis()
        trim(entry)
        dirty.add(channel)
    }

    /** Date de la publication la plus récente connue d’une chaîne (nouveautés en attente comprises). */
    @Synchronized fun latest(channel: String): String = entries[channel]?.videos?.values?.maxOfOrNull { it.published }.orEmpty()

    @Synchronized fun isComplete(channel: String) = entries[channel]?.complete == true

    /** Chaîne complète, sans nouveauté en attente, vérifiée il y a moins de [millis] : inutile de la redemander. */
    @Synchronized fun checkedWithin(channel: String, millis: Long): Boolean {
        ensure()
        val entry = entries[channel] ?: return false
        return entry.complete && entry.pending.isEmpty() && System.currentTimeMillis() - entry.checkedAt in 0 until millis
    }

    /** Vidéos prêtes à afficher : celles des chaînes chargées en entier, sans les nouveautés encore en attente. */
    @Synchronized fun ready(): List<Video> {
        ensure()
        return entries.values.filter { it.complete }.flatMap { entry -> entry.videos.values.filter { it.id !in entry.pending } }
    }

    @Synchronized fun isEmpty(): Boolean { ensure(); return entries.values.none { it.complete } }

    private val saving = Any()

    /** Seules les chaînes modifiées sont remplacées, dans la même transaction que leurs vidéos. */
    fun save() = synchronized(saving) {
        val changes = synchronized(this) {
            dirty.associateWith { id ->
                entries[id]?.let { Entry(id, it.name, it.complete, it.checkedAt, LinkedHashMap(it.videos), HashSet(it.pending)) }
            }.also { dirty.clear() }
        }
        if (changes.isEmpty()) return@synchronized
        runCatching {
            database.transaction { db ->
                changes.forEach { (id, entry) ->
                    db.delete("channels", "id=?", arrayOf(id))
                    if (entry != null) write(db, entry)
                }
            }
        }.onFailure {
            synchronized(this) { dirty.addAll(changes.keys) }
            Log.w("DigTubeFeed", "Écriture du catalogue", it)
        }
    }

    private fun write(db: SQLiteDatabase, entry: Entry) {
        db.execSQL("INSERT INTO channels VALUES(?,?,?,?)",
            arrayOf(entry.id, entry.name, if (entry.complete) 1 else 0, entry.checkedAt))
        entry.videos.values.forEach { video ->
            db.execSQL("INSERT INTO videos VALUES(?,?,?,?,?)", arrayOf(entry.id, video.id, video.published,
                if (video.id in entry.pending) 1 else 0, encode(video).toString()))
        }
    }

    /** Les suggestions et les Shorts peuvent provenir de chaînes hors catalogue. */
    fun rememberHead(videos: List<Video>) = synchronized(saving) {
        runCatching {
            val now = System.currentTimeMillis()
            val rows = videos.distinctBy(Video::id).take(20).map { it.id to encode(it).toString() }
            database.transaction { db ->
                db.delete("feed_items", null, null)
                rows.forEachIndexed { index, (id, payload) ->
                    db.execSQL("INSERT INTO feed_items(id,position,payload,saved) VALUES(?,?,?,?)",
                        arrayOf(id, index, payload, now))
                }
            }
        }
        Unit
    }

    fun clear() = synchronized(saving) {
        synchronized(this) {
            entries.clear()
            loaded = true
            dirty.clear()
            file.delete()
            database.transaction { db ->
                db.delete("channels", null, null)
                db.delete("feed_items", null, null)
            }
            database.compact()
        }
    }

    /** 30 vidéos au plus par chaîne, les plus récentes. */
    private fun trim(entry: Entry) {
        if (entry.videos.size <= 30) return
        val keep = entry.videos.values.sortedByDescending { it.published }.take(30).mapTo(HashSet(), Video::id)
        entry.videos.keys.retainAll(keep)
        entry.pending.retainAll(keep)
    }

    private fun encode(video: Video) = JSONObject().put("id", video.id).put("title", video.title).put("channel", video.channel)
        .put("channelId", video.channelId).put("thumbnail", video.thumbnail).put("published", video.published)
        .put("short", video.explicitShort).apply {
            video.seconds?.let { put("seconds", it) }
            video.views?.let { put("views", it) }
        }

    private fun decode(item: JSONObject) = Video(item.getString("id"), item.optString("title"), item.optString("channel"),
        item.optString("channelId"), item.optString("thumbnail"), item.optString("published"),
        if (item.has("seconds")) item.getLong("seconds") else null, item.optBoolean("short"),
        if (item.has("views")) item.getLong("views") else null)
}


/** Intervalle en fonction des goûts locaux et de la dernière publication connue. */
internal fun checkInterval(manual: Boolean, favourite: Boolean, followed: Boolean, recentViews: Int,
                           lastUpload: String, now: Long): Long {
    if (manual) return 5 * 60_000L
    val published = runCatching { OffsetDateTime.parse(lastUpload).toInstant().toEpochMilli() }.getOrNull()
    val minutes = when {
        favourite && recentViews >= 3 -> 15
        favourite || recentViews >= 2 -> 30
        published != null && now - published > 90L * 86_400_000 -> 1440
        followed -> 120
        else -> 360
    }
    return minutes * 60_000L
}
