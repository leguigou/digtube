package fr.digtube

import org.json.JSONArray
import org.json.JSONObject

/** Une source conserve son propre curseur. Les pages suivantes attendent derrière les autres sources. */
internal class ShortsFeed(private val key: String, channels: List<Channel>, topics: List<String>, discovery: List<String>) {
    private data class Source(val channel: Channel? = null, val topic: String = "", val exploration: Boolean = false,
                              val cursor: String? = null, val buffered: List<Video> = emptyList())
    data class Batch(val videos: List<Video>, val exploration: Set<String>, val hasMore: Boolean, val failure: Throwable?)

    private val pending = ArrayDeque<Source>().apply {
        repeat(maxOf(channels.size, topics.size, discovery.size)) { index ->
            channels.getOrNull(index)?.let { add(Source(channel = it)) }
            topics.getOrNull(index)?.let { add(Source(topic = it)) }
            discovery.getOrNull(index)?.let { add(Source(topic = it, exploration = true)) }
        }
    }

    fun load(preferBuffered: Boolean, sourceBudget: Int): Batch {
        val catalog = Catalog(key)
        val videos = ArrayList<Video>()
        val exploration = HashSet<String>()
        var failure: Throwable? = null
        var sourcesRead = 0
        val readCount = minOf(sourceBudget, pending.size)
        val nextRound = ArrayList<Source>(readCount)

        repeat(readCount) {
            val bufferedIndex = if (preferBuffered) pending.indexOfFirst { it.buffered.isNotEmpty() } else -1
            val source = if (bufferedIndex >= 0) pending.removeAt(bufferedIndex) else pending.removeFirst()
            val page = try {
                if (source.buffered.isNotEmpty()) Page(source.buffered, source.cursor)
                else page(catalog, source).let { it.copy(next = it.next?.takeIf { next -> next != source.cursor }) }
            } catch (error: Exception) {
                if ((error as? GoogleHttpFailure)?.status == 429) {
                    pending.addFirst(source)
                    pending.addAll(nextRound)
                    return Batch(videos, exploration, true, error)
                }
                nextRound.add(source)
                failure = error
                return@repeat
            }
            sourcesRead++
            val held = page.items.drop(12)
            if (held.isNotEmpty() || page.next != null) {
                nextRound.add(source.copy(cursor = page.next, buffered = held))
            }
            val items = page.items.take(12)
            if (source.exploration) items.mapTo(exploration, Video::id)
            videos.addAll(items)
        }
        pending.addAll(nextRound)

        // Des sources distinctes peuvent encore répondre si l’une d’elles est temporairement indisponible.
        return Batch(videos, exploration, pending.isNotEmpty(), failure.takeIf { sourcesRead == 0 })
    }

    private fun page(catalog: Catalog, source: Source): Page<Video> {
        val channel = source.channel ?: return Page(catalog.discoverShorts(source.topic))
        if (key.isBlank()) return Page(publicOrRss(catalog, channel))
        val id = "UUSH" + channel.id.substring(2)
        return try {
            val page = catalog.playlistVideos(id, source.cursor)
            page.copy(items = page.items.map { it.copy(explicitShort = true) })
        } catch (error: GoogleHttpFailure) {
            if (source.cursor != null || error.status !in listOf(400, 403, 404)) throw error
            Page(publicOrRss(catalog, channel))
        }
    }

    private fun publicOrRss(catalog: Catalog, channel: Channel): List<Video> =
        try {
            catalog.publicChannelShorts(channel).ifEmpty { catalog.feed(channel.id).second.filter(Video::explicitShort) }
        } catch (error: GoogleHttpFailure) {
            if (error.status != 404) throw error
            emptyList()
        }
}

/** Lit uniquement les cartes que la page publique présente comme des Shorts. */
internal fun parseShortCards(data: JSONObject, channel: Channel?): List<Video> {
    val found = LinkedHashMap<String, Video>()
    fun text(node: JSONObject?): String = node?.optString("content").orEmpty().ifBlank {
        node?.optString("simpleText").orEmpty().ifBlank {
            node?.optJSONArray("runs")?.let { runs ->
                (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text").orEmpty() }
            }.orEmpty()
        }
    }
    fun read(card: JSONObject, modern: Boolean) {
        val endpoint = card.optJSONObject("onTap")?.optJSONObject("innertubeCommand")?.optJSONObject("reelWatchEndpoint")
        val id = if (modern) endpoint?.optString("videoId").orEmpty() else card.optString("videoId")
        if (!YouTubeLinks.isVideoId(id)) return
        val title = if (modern) text(card.optJSONObject("overlayMetadata")?.optJSONObject("primaryText"))
            else text(card.optJSONObject("headline"))
        val thumbnail = card.optJSONObject("thumbnail")
            ?: card.optJSONObject("thumbnailViewModel")?.optJSONObject("thumbnailViewModel")?.optJSONObject("image")
        val sources = thumbnail?.optJSONArray("sources") ?: thumbnail?.optJSONArray("thumbnails")
        val url = sources?.optJSONObject(sources.length() - 1)?.optString("url").orEmpty()
        found.putIfAbsent(id, Video(id, title, channel?.name.orEmpty(), channel?.id.orEmpty(),
            thumbnail = if (url.startsWith("//")) "https:$url" else url, explicitShort = true))
    }
    fun walk(node: Any?) {
        when (node) {
            is JSONObject -> node.keys().forEach { key ->
                val child = node.opt(key)
                when (key) {
                    "shortsLockupViewModel" -> if (child is JSONObject) read(child, true)
                    "reelItemRenderer" -> if (child is JSONObject) read(child, false)
                    else -> walk(child)
                }
            }
            is JSONArray -> (0 until node.length()).forEach { walk(node.opt(it)) }
        }
    }
    walk(data)
    return found.values.toList()
}
