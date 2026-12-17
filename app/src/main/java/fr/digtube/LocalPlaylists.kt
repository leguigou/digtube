package fr.digtube

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class LocalPlaylist(val id: String, val name: String, val videos: List<Video> = emptyList()) {
    val watchLater get() = id == LocalPlaylists.WATCH_LATER
}

/** Bibliothèque propre à ce téléphone. Chaque modification enregistre une liste complète et ordonnée. */
internal class LocalPlaylists(private val read: () -> String?, private val write: (String) -> Unit) {
    companion object {
        const val WATCH_LATER = "watch_later"
        private const val WATCH_LATER_NAME = "À regarder plus tard"
    }

    fun all(): List<LocalPlaylist> {
        val saved = runCatching { JSONArray(read() ?: "[]") }.getOrElse { JSONArray() }
        val lists = saved.objects().mapNotNull { item ->
            val id = item.optString("id")
            val name = if (id == WATCH_LATER) WATCH_LATER_NAME else item.optString("name")
            if (id.isBlank() || name.isBlank()) return@mapNotNull null
            val videos = item.optJSONArray("videos")?.objects().orEmpty().mapNotNull(::decode).distinctBy(Video::id)
            LocalPlaylist(id, name, videos)
        }.distinctBy(LocalPlaylist::id)
        val watchLater = lists.firstOrNull(LocalPlaylist::watchLater) ?: LocalPlaylist(WATCH_LATER, WATCH_LATER_NAME)
        return listOf(watchLater) + lists.filterNot(LocalPlaylist::watchLater)
    }

    fun get(id: String): LocalPlaylist? = all().firstOrNull { it.id == id }

    fun create(name: String, firstVideo: Video? = null): LocalPlaylist? = createWithVideos(name, listOfNotNull(firstVideo))

    fun createWithVideos(name: String, videos: List<Video>): LocalPlaylist? {
        val lists = all()
        val title = name.trim()
        if (title.isBlank() || lists.any { it.name.equals(title, ignoreCase = true) }) return null
        val playlist = LocalPlaylist(UUID.randomUUID().toString(), title,
            videos.filter { YouTubeLinks.isVideoId(it.id) }.distinctBy(Video::id))
        save(lists + playlist)
        return playlist
    }

    fun rename(id: String, name: String): Boolean {
        val title = name.trim()
        val lists = all()
        if (id == WATCH_LATER || title.isBlank() || lists.any { it.id != id && it.name.equals(title, ignoreCase = true) })
            return false
        val current = lists.firstOrNull { it.id == id } ?: return false
        if (current.name != title) save(lists.map { if (it.id == id) it.copy(name = title) else it })
        return true
    }

    fun delete(id: String) {
        if (id == WATCH_LATER) return
        val lists = all()
        if (lists.any { it.id == id }) save(lists.filterNot { it.id == id })
    }

    fun add(id: String, video: Video) {
        if (!YouTubeLinks.isVideoId(video.id)) return
        updateVideos(id) { videos ->
            when {
                videos.any { it.id == video.id } -> videos
                id == WATCH_LATER -> listOf(video) + videos
                else -> videos + video
            }
        }
    }

    fun remove(id: String, videoId: String) = updateVideos(id) { videos -> videos.filterNot { it.id == videoId } }

    fun enrich(video: Video) {
        val lists = all()
        val next = lists.map { playlist ->
            playlist.copy(videos = playlist.videos.map { saved ->
                if (saved.id != video.id) saved else saved.copy(
                    title = video.title.ifBlank { saved.title },
                    channel = video.channel.ifBlank { saved.channel },
                    channelId = video.channelId.ifBlank { saved.channelId },
                    thumbnail = video.thumbnail.ifBlank { saved.thumbnail },
                    seconds = video.seconds ?: saved.seconds,
                    explicitShort = saved.explicitShort || video.explicitShort
                )
            })
        }
        if (next != lists) save(next)
    }

    fun move(id: String, videoId: String, offset: Int) = updateVideos(id) { videos ->
        val index = videos.indexOfFirst { it.id == videoId }
        val target = index + offset
        if (index < 0 || target !in videos.indices || target == index) videos
        else videos.toMutableList().apply { add(target, removeAt(index)) }
    }

    private fun updateVideos(id: String, change: (List<Video>) -> List<Video>) {
        val lists = all()
        val current = lists.firstOrNull { it.id == id } ?: return
        val next = change(current.videos)
        if (next != current.videos) save(lists.map { if (it.id == id) it.copy(videos = next) else it })
    }

    private fun save(lists: List<LocalPlaylist>) = write(JSONArray(lists.map { playlist ->
        JSONObject().put("id", playlist.id).put("name", playlist.name)
            .put("videos", JSONArray(playlist.videos.map(::encode)))
    }).toString())

    private fun JSONArray.objects() = (0 until length()).mapNotNull(::optJSONObject)

    private fun encode(video: Video) = JSONObject().put("id", video.id).put("title", video.title)
        .put("channel", video.channel).put("channelId", video.channelId).put("thumbnail", video.thumbnail)
        .put("seconds", video.seconds).put("short", video.explicitShort)

    private fun decode(json: JSONObject): Video? {
        val id = json.optString("id").takeIf(YouTubeLinks::isVideoId) ?: return null
        return Video(id, json.optString("title"), json.optString("channel"), json.optString("channelId"),
            json.optString("thumbnail"), seconds = json.optLong("seconds").takeIf { it > 0 },
            explicitShort = json.optBoolean("short"))
    }
}
