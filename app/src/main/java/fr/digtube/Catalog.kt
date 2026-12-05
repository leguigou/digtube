package fr.digtube

import android.content.Context
import android.net.Uri
import android.util.Xml
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.net.HttpURLConnection
import java.net.URL
import java.time.Duration

data class Video(
    val id: String,
    val title: String = "",
    val channel: String = "",
    val channelId: String = "",
    val thumbnail: String = "",
    val published: String = "",
    val seconds: Long? = null,
    val explicitShort: Boolean = false,
    val views: Long? = null
) {
    val label get() = title.ifBlank { "Vidéo YouTube · $id" }
}

data class Channel(val id: String, val name: String)
data class PublicComment(val author: String, val text: String)
data class Page<T>(val items: List<T>, val next: String? = null)

object YouTubeLinks {
    private val videoId = Regex("[A-Za-z0-9_-]{11}")
    private val channelId = Regex("UC[A-Za-z0-9_-]{22}")

    fun isVideoId(value: String) = videoId.matches(value)
    fun isChannelId(value: String) = channelId.matches(value)

    private fun url(input: String): Uri {
        val text = input.trim()
        return Uri.parse(if (text.contains("://")) text else "https://$text")
    }

    private fun youtube(uri: Uri) =
        uri.scheme == "https" && uri.host in listOf("youtube.com", "www.youtube.com", "m.youtube.com")

    fun video(input: String): Video? {
        val uri = url(input)
        val segments = uri.pathSegments
        val short = youtube(uri) && segments.firstOrNull() == "shorts"
        val id = when {
            isVideoId(input.trim()) -> input.trim()
            uri.scheme == "https" && uri.host == "youtu.be" -> segments.firstOrNull()
            youtube(uri) && segments.firstOrNull() == "watch" -> uri.getQueryParameter("v")
            youtube(uri) && segments.firstOrNull() in listOf("shorts", "embed", "live") -> segments.getOrNull(1)
            else -> null
        }
        return id?.takeIf(::isVideoId)?.let { Video(it, explicitShort = short) }
    }

    fun channel(input: String): Pair<String, String>? {
        val value = input.trim()
        if (isChannelId(value)) return "id" to value
        if (value.startsWith("@")) return "forHandle" to value
        val uri = url(value)
        if (!youtube(uri)) return null
        val path = uri.pathSegments
        return when {
            path.firstOrNull()?.startsWith("@") == true -> "forHandle" to path.first()
            path.firstOrNull() == "channel" && isChannelId(path.getOrNull(1).orEmpty()) -> "id" to path[1]
            else -> null
        }
    }
}

class Library(context: Context) {
    private val prefs = context.getSharedPreferences("library", Context.MODE_PRIVATE)

    var apiKey: String
        get() = prefs.getString("youtube_key", "").orEmpty()
        set(value) { prefs.edit().putString("youtube_key", value.trim()).apply() }

    fun channels(): List<Channel> = objects("channels").map { Channel(it.getString("id"), it.getString("name")) }
    fun liked(): List<Video> = objects("liked").map(::decode)
    fun shorts(): List<Video> = objects("shorts").map(::decode)
    fun isLiked(id: String) = liked().any { it.id == id }

    fun follow(channel: Channel) {
        saveChannels((channels() + channel).distinctBy(Channel::id))
    }

    fun unfollow(id: String) = saveChannels(channels().filterNot { it.id == id })

    private fun saveChannels(channels: List<Channel>) {
        save("channels", channels.map { JSONObject().put("id", it.id).put("name", it.name) })
    }

    fun toggleLike(video: Video): Boolean {
        val old = liked()
        val add = old.none { it.id == video.id }
        save("liked", (if (add) listOf(video) + old else old.filterNot { it.id == video.id }).map(::encode))
        return add
    }

    fun enrichLike(video: Video) {
        if (video.channelId.isBlank()) return
        val old = liked()
        if (old.any { it.id == video.id && it.channelId.isBlank() }) {
            save("liked", old.map { encode(if (it.id == video.id) video else it) })
        }
    }

    fun saveShort(video: Video) {
        save("shorts", (listOf(video) + shorts()).distinctBy(Video::id).map(::encode))
    }

    fun rank(videos: List<Video>): List<Video> {
        val affinity = liked().filter { it.channelId.isNotBlank() }.groupingBy(Video::channelId).eachCount()
        return videos.distinctBy(Video::id).sortedWith(
            compareByDescending<Video> { affinity[it.channelId] ?: 0 }
        )
    }

    private fun objects(key: String): List<JSONObject> {
        val array = JSONArray(prefs.getString(key, "[]"))
        return List(array.length()) { array.getJSONObject(it) }
    }

    private fun save(key: String, entries: List<JSONObject>) {
        prefs.edit().putString(key, JSONArray(entries).toString()).apply()
    }

    // Keep user selections and stable identifiers. Catalog metadata is fetched per session.
    private fun encode(video: Video) = JSONObject().put("id", video.id)
        .put("channelId", video.channelId).put("short", video.explicitShort)

    private fun decode(json: JSONObject) = Video(json.getString("id"),
        channelId = json.optString("channelId"), explicitShort = json.optBoolean("short"))
}

class Catalog(private val key: String) {
    fun channel(input: String): Channel {
        val (filter, value) = YouTubeLinks.channel(input)
            ?: error("Entre un identifiant UC… ou un lien de chaîne YouTube.")
        if (filter == "id" && key.isBlank()) {
            val (name, _) = feed(value)
            return Channel(value, name.ifBlank { value })
        }
        val channel = items(api("channels", "part" to "snippet", filter to value)).firstOrNull()
            ?: error("Chaîne publique introuvable.")
        return Channel(channel.getString("id"), decodeEntities(channel.getJSONObject("snippet").getString("title")))
    }

    fun feed(id: String): Pair<String, List<Video>> {
        require(YouTubeLinks.isChannelId(id))
        return connect("https://www.youtube.com/feeds/videos.xml?channel_id=$id") { stream ->
            val parser = Xml.newPullParser()
            parser.setInput(stream, "UTF-8")
            var feedName = ""
            var entry = false
            var video = Video("")
            val videos = mutableListOf<Video>()
            while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                val name = parser.name?.substringAfter(':')
                if (parser.eventType == XmlPullParser.START_TAG) {
                    when (name) {
                        "entry" -> { entry = true; video = Video("") }
                        "videoId" -> if (entry) video = video.copy(id = parser.nextText())
                        "title" -> if (entry && video.title.isBlank()) video = video.copy(title = parser.nextText())
                        "name" -> if (entry) video = video.copy(channel = parser.nextText()) else feedName = parser.nextText()
                        "published" -> if (entry) video = video.copy(published = parser.nextText())
                        "link" -> if (entry && parser.getAttributeValue(null, "rel") == "alternate") {
                            val link = parser.getAttributeValue(null, "href").orEmpty()
                            if (YouTubeLinks.video(link)?.explicitShort == true) video = video.copy(explicitShort = true)
                        }
                        "statistics" -> if (entry) {
                            video = video.copy(views = parser.getAttributeValue(null, "views")?.toLongOrNull())
                        }
                        "thumbnail" -> if (entry && video.thumbnail.isBlank()) {
                            video = video.copy(thumbnail = parser.getAttributeValue(null, "url").orEmpty())
                        }
                    }
                } else if (parser.eventType == XmlPullParser.END_TAG && name == "entry") {
                    entry = false
                    if (YouTubeLinks.isVideoId(video.id)) videos.add(video.copy(channelId = id))
                }
                parser.next()
            }
            feedName to videos
        }
    }

    fun uploads(id: String): List<Video> {
        val publicFeed = runCatching { feed(id).second }
        if (key.isBlank()) return publicFeed.getOrThrow()
        publicFeed.getOrNull()?.let { published ->
            val extras = runCatching { videos(published.map(Video::id)) }.getOrDefault(emptyList()).associateBy(Video::id)
            return published.map { entry -> extras[entry.id]?.copy(explicitShort = entry.explicitShort) ?: entry }
        }
        val channel = items(api("channels", "part" to "contentDetails", "id" to id)).firstOrNull()
            ?: error("Chaîne publique introuvable.")
        val playlist = channel.getJSONObject("contentDetails").getJSONObject("relatedPlaylists").getString("uploads")
        val response = api("playlistItems", "part" to "contentDetails", "playlistId" to playlist, "maxResults" to "20")
        return videos(items(response).map { it.getJSONObject("contentDetails").getString("videoId") })
    }

    fun search(query: String, short: Boolean, cursor: String?): Page<Video> {
        val args = mutableListOf("part" to "snippet", "type" to "video", "q" to query,
            "videoEmbeddable" to "true", "maxResults" to "20")
        if (short) args += "videoDuration" to "short"
        if (cursor != null) args += "pageToken" to cursor
        val found = api("search", *args.toTypedArray())
        val ids = items(found).map { it.getJSONObject("id").getString("videoId") }
        val candidates = videos(ids)
        return Page(if (short) candidates.filter { it.seconds in 1L..180L } else candidates,
            found.optString("nextPageToken").ifBlank { null })
    }

    fun details(video: Video): Video? {
        if (key.isNotBlank()) {
            runCatching { videos(listOf(video.id)).firstOrNull() }.getOrNull()?.let {
                return it.copy(explicitShort = video.explicitShort || it.explicitShort)
            }
        }
        val url = Uri.parse("https://www.youtube.com/oembed").buildUpon()
            .appendQueryParameter("format", "json")
            .appendQueryParameter("url", "https://www.youtube.com/watch?v=${video.id}")
            .build().toString()
        return connect(url) { stream ->
            val data = JSONObject(stream.bufferedReader().readText())
            val channel = YouTubeLinks.channel(data.optString("author_url"))
            video.copy(title = data.optString("title"), channel = data.optString("author_name"),
                channelId = channel?.takeIf { it.first == "id" }?.second ?: video.channelId,
                thumbnail = data.optString("thumbnail_url").ifBlank { video.thumbnail })
        }
    }

    fun commentPreview(id: String): PublicComment? {
        require(YouTubeLinks.isVideoId(id))
        val response = api("commentThreads", "part" to "snippet", "videoId" to id,
            "maxResults" to "1", "order" to "relevance", "textFormat" to "plainText")
        val snippet = items(response).firstOrNull()?.getJSONObject("snippet")
            ?.getJSONObject("topLevelComment")?.getJSONObject("snippet") ?: return null
        return PublicComment(snippet.optString("authorDisplayName"), snippet.getString("textDisplay"))
    }

    fun videos(ids: List<String>): List<Video> {
        val valid = ids.filter(YouTubeLinks::isVideoId).distinct()
        val details = valid.chunked(50).flatMap { batch ->
            items(api("videos", "part" to "snippet,contentDetails,status,statistics", "id" to batch.joinToString(",")))
                .filter { it.optJSONObject("status")?.optBoolean("embeddable") == true }
                .map(::video)
        }.associateBy(Video::id)
        return valid.mapNotNull(details::get)
    }

    private fun video(item: JSONObject): Video {
        val snippet = item.getJSONObject("snippet")
        val thumbs = snippet.optJSONObject("thumbnails")
        val image = (thumbs?.optJSONObject("high") ?: thumbs?.optJSONObject("medium"))?.optString("url").orEmpty()
        val duration = item.optJSONObject("contentDetails")?.optString("duration").orEmpty()
        return Video(item.getString("id"), decodeEntities(snippet.getString("title")),
            decodeEntities(snippet.optString("channelTitle")), snippet.optString("channelId"), image,
            snippet.optString("publishedAt"), runCatching { Duration.parse(duration).seconds }.getOrNull(),
            views = item.optJSONObject("statistics")?.optString("viewCount")?.toLongOrNull())
    }

    private fun api(endpoint: String, vararg args: Pair<String, String>): JSONObject {
        check(key.isNotBlank()) { "Ajoute une clé YouTube Data API dans Réglages pour utiliser cette fonction." }
        val uri = Uri.parse("https://www.googleapis.com/youtube/v3/$endpoint").buildUpon()
        args.forEach { (name, value) -> uri.appendQueryParameter(name, value) }
        return connect(uri.build().toString(), key) { stream -> JSONObject(stream.bufferedReader().readText()) }
    }

    private fun items(json: JSONObject): List<JSONObject> = json.optJSONArray("items")?.let { array ->
        List(array.length()) { array.getJSONObject(it) }
    }.orEmpty()

    private fun decodeEntities(text: String): String =
        android.text.Html.fromHtml(text, android.text.Html.FROM_HTML_MODE_LEGACY).toString()
}

internal class GoogleHttpFailure(val status: Int, val reason: String? = null, val detail: String? = null) :
    IllegalStateException("YouTube a répondu avec le code $status.")

private fun googleFailure(status: Int, connection: HttpURLConnection): GoogleHttpFailure {
    val body = runCatching {
        connection.errorStream?.use { stream ->
            val buffer = ByteArray(8_192)
            var total = 0
            while (total < buffer.size) {
                val count = stream.read(buffer, total, buffer.size - total)
                if (count < 0) break
                total += count
            }
            String(buffer, 0, total, Charsets.UTF_8)
        }
    }.getOrNull()
    val error = runCatching { org.json.JSONObject(body.orEmpty()).optJSONObject("error") }.getOrNull()
    val reason = error?.optJSONArray("errors")?.optJSONObject(0)?.optString("reason")?.ifBlank { null }
        ?: error?.optString("status")?.ifBlank { null }
    val message = error?.optString("message")?.ifBlank { null }
    return GoogleHttpFailure(status, reason, message)
}

fun <T> connect(url: String, key: String? = null, accessToken: String? = null,
                read: (java.io.InputStream) -> T): T {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.connectTimeout = 8_000
    connection.readTimeout = 10_000
    connection.instanceFollowRedirects = key == null && accessToken == null
    if (key != null) connection.setRequestProperty("X-Goog-Api-Key", key)
    if (accessToken != null) connection.setRequestProperty("Authorization", "Bearer $accessToken")
    try {
        val status = connection.responseCode
        if (status !in 200..299) throw googleFailure(status, connection)
        return connection.inputStream.use(read)
    } finally {
        connection.disconnect()
    }
}