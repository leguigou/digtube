package fr.digtube

import android.content.Context
import android.util.AtomicFile
import android.util.LruCache
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** Cache partagé par l’Accueil et l’onglet Posts. Les fichiers contiennent des métadonnées et des URL. */
internal class ChannelPostsCache(
    context: Context,
    private val fetch: (String) -> List<Post> = Catalog("")::posts,
    private val now: () -> Long = System::currentTimeMillis
) {
    data class Entry(val fetchedAt: Long, val posts: List<Post>) {
        /** [relaxed] : pour l’Accueil, les posts changent rarement, on garde la lecture 6 h. */
        fun fresh(at: Long, relaxed: Boolean = false): Boolean {
            val lifetime = when {
                posts.isEmpty() -> if (relaxed) 30 * 60_000L else 10 * 60_000L
                relaxed -> 6 * 60 * 60_000L
                else -> 30 * 60_000L
            }
            return at - fetchedAt in 0 until lifetime
        }
    }

    private val directory = File(context.cacheDir, "channel_posts")
    private val database = FeedDatabase(context, FeedDatabase.POSTS)
    private val memory = LruCache<String, Entry>(64)
    private val channelLocks = Array(16) { Any() }
    private var revision = 0
    private var rateLimitedUntil = 0L

    @Synchronized
    fun cached(id: String): Entry? {
        require(YouTubeLinks.isChannelId(id))
        memory.get(id)?.let { return it }
        return runCatching {
            database.readableDatabase.rawQuery("SELECT payload FROM posts WHERE owner=?", arrayOf(id)).use {
                if (it.moveToFirst()) decode(JSONObject(it.getString(0))) else null
            }
        }.getOrNull()?.also { memory.put(id, it) } ?: migrate(id)
    }

    private fun migrate(id: String): Entry? {
        val atomic = AtomicFile(File(directory, "$id.json"))
        if (atomic.baseFile.length() > MAX_ENTRY_BYTES) return null
        val entry = runCatching { decode(JSONObject(String(atomic.readFully(), Charsets.UTF_8))) }.getOrNull() ?: return null
        runCatching { if (persist(id, entry)) atomic.delete() }
        memory.put(id, entry)
        return entry
    }

    fun load(id: String, force: Boolean = false, relaxed: Boolean = false): Entry = synchronized(channelLocks[(id.hashCode() and Int.MAX_VALUE) % channelLocks.size]) {
        val (fresh, started) = synchronized(this) {
            val entry = cached(id)?.takeIf { !force && it.fresh(now(), relaxed) }
            if (entry == null && rateLimitedUntil > now()) throw GoogleHttpFailure(429, retryAt = rateLimitedUntil)
            entry to revision
        }
        if (fresh != null) return@synchronized fresh
        val result = try {
            val posts = fetch(id).distinctBy(Post::id).take(30)
            Entry(now(), posts)
        } catch (error: GoogleHttpFailure) {
            if (error.status == 429) synchronized(this) {
                rateLimitedUntil = maxOf(rateLimitedUntil, error.retryAt ?: now() + 60_000L)
            }
            throw error
        }
        synchronized(this) {
            if (started == revision) {
                memory.put(id, result)
                runCatching { persist(id, result) }
            }
        }
        result
    }

    @Synchronized
    fun clear() {
        revision++
        memory.evictAll()
        database.writableDatabase.delete("posts", null, null)
        database.compact()
        directory.listFiles().orEmpty().filter(File::isFile).forEach(File::delete)
    }

    fun size(): Long = Space.size(directory) + database.size()

    /** Supprime les posts gardés depuis plus de [maxAgeMs] (non relus depuis) : ils seraient de toute façon rechargés. */
    @Synchronized
    fun prune(maxAgeMs: Long): Long {
        val expired = CacheCleanup.expired(directory, now(), maxAgeMs)
        var freed = 0L
        expired.forEach { file ->
            val length = file.length()
            if (file.delete()) freed += length
            memory.remove(file.nameWithoutExtension)
        }
        directory.listFiles().orEmpty().filter { it.extension == "json" && YouTubeLinks.isChannelId(it.nameWithoutExtension) }
            .forEach { cached(it.nameWithoutExtension) }
        val cutoff = now() - maxAgeMs
        val before = database.size()
        val removed = database.writableDatabase.delete("posts", "fetched < ?", arrayOf(cutoff.toString()))
        memory.snapshot().filterValues { it.fetchedAt < cutoff }.keys.forEach(memory::remove)
        if (removed > 0) database.compact()
        return freed + (before - database.size()).coerceAtLeast(0)
    }

    private fun persist(id: String, entry: Entry): Boolean {
        val payload = encode(entry).toString()
        if (payload.toByteArray().size > MAX_ENTRY_BYTES) return false
        database.transaction { db ->
            db.execSQL("INSERT OR REPLACE INTO posts VALUES(?,?,?)", arrayOf(id, entry.fetchedAt, payload))
            db.execSQL("DELETE FROM posts WHERE owner NOT IN (SELECT owner FROM posts ORDER BY fetched DESC LIMIT 64)")
        }
        return true
    }

    private fun encode(entry: Entry): JSONObject = JSONObject().put("fetchedAt", entry.fetchedAt)
        .put("posts", JSONArray().apply {
            entry.posts.forEach { post ->
                put(JSONObject().put("id", post.id).put("author", post.author).put("avatar", post.authorAvatar)
                    .put("text", post.text).put("published", post.published).put("likes", post.likes)
                    .put("comments", post.comments).put("images", JSONArray(post.images))
                    .put("videoId", post.videoId ?: JSONObject.NULL))
            }
        })

    private fun decode(json: JSONObject): Entry {
        val records = json.getJSONArray("posts")
        val posts = List(records.length()) { index ->
            val post = records.getJSONObject(index)
            val images = post.getJSONArray("images")
            Post(post.getString("id"), post.optString("author"), post.optString("avatar"), post.optString("text"),
                post.optString("published"), post.optString("likes"), post.optString("comments"),
                List(images.length()) { images.getString(it) }, post.optString("videoId").takeIf { !post.isNull("videoId") })
        }
        return Entry(json.getLong("fetchedAt"), posts)
    }

    private companion object {
        const val MAX_ENTRY_BYTES = 512 * 1_024
    }
}

internal fun mixChannelPosts(owners: List<Channel>, entries: Map<String, ChannelPostsCache.Entry>): List<Pair<Channel, Post>> {
    val queues = owners.map { owner ->
        // Dans le fil, seulement les posts avec des images (les posts texte seuls restent dans l’onglet Posts de la chaîne).
        entries[owner.id]?.posts.orEmpty().filter { it.images.isNotEmpty() }
            .filter { it.id.isNotBlank() }.take(3).map { owner to it }
    }
    return (0 until (queues.maxOfOrNull { it.size } ?: 0))
        .flatMap { index -> queues.mapNotNull { it.getOrNull(index) } }
        .distinctBy { (_, post) -> post.id }
}
