package fr.digtube

import android.util.AtomicFile
import android.util.LruCache
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Cache partagé par l’Accueil et l’onglet Posts. Les fichiers contiennent des métadonnées et des URL. */
internal class ChannelPostsCache(
    private val directory: File,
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

    private val memory = LruCache<String, Entry>(64)
    private val channelLocks = Array(16) { Any() }
    private var revision = 0
    private var rateLimitedUntil = 0L

    @Synchronized
    fun cached(id: String): Entry? {
        require(YouTubeLinks.isChannelId(id))
        memory.get(id)?.let { return it }
        val atomic = file(id)
        if (atomic.baseFile.length() > MAX_ENTRY_BYTES) return null
        return runCatching { decode(JSONObject(String(atomic.readFully(), Charsets.UTF_8))) }.getOrNull()
            ?.also { memory.put(id, it) }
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
        directory.listFiles().orEmpty().filter(File::isFile).forEach(File::delete)
    }

    fun size(): Long = Space.size(directory)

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
        return freed
    }

    private fun file(id: String) = AtomicFile(File(directory, "$id.json"))

    private fun persist(id: String, entry: Entry) {
        val bytes = encode(entry).toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_ENTRY_BYTES) return
        val atomic = file(id)
        val stream = atomic.startWrite()
        try {
            stream.write(bytes)
            atomic.finishWrite(stream)
        } catch (error: java.io.IOException) {
            atomic.failWrite(stream)
            throw error
        }
        directory.listFiles().orEmpty().filter { it.extension == "json" }
            // Dates lues une fois avant le tri (elles peuvent changer pendant le tri si un autre fil écrit).
            .map { it to it.lastModified() }.sortedByDescending { it.second }.drop(64).forEach { it.first.delete() }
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
