package fr.digtube

import org.json.JSONArray
import org.json.JSONObject

/** Une source conserve son propre curseur. Les pages suivantes attendent derrière les autres sources. */
internal class ShortsFeed(private val key: String, channels: List<Channel>, topics: List<String>, discovery: List<String>,
                          private val discoveryOnly: Boolean = false) {
    private data class Source(val channel: Channel? = null, val topic: String = "", val exploration: Boolean = false,
                              val cursor: String? = null, val buffered: List<Video> = emptyList())
    data class Batch(val videos: List<Video>, val exploration: Set<String>, val hasMore: Boolean, val failure: Throwable?)

    private var firstDiscoveryBatch = true
    private val pending = ArrayDeque<Source>().apply {
        repeat(maxOf(channels.size, topics.size, discovery.size)) { index ->
            channels.getOrNull(index)?.let { add(Source(channel = it)) }
            topics.getOrNull(index)?.let { add(Source(topic = it)) }
            discovery.getOrNull(index)?.let { add(Source(topic = it, exploration = true)) }
        }
    }

    fun load(preferBuffered: Boolean): Batch {
        val bufferedIndex = if (preferBuffered) pending.indexOfFirst { it.buffered.isNotEmpty() } else -1
        val source = if (bufferedIndex >= 0) pending.removeAt(bufferedIndex) else pending.removeFirstOrNull()
        if (source == null) return Batch(emptyList(), emptySet(), false, null)
        val catalog = Catalog(key)
        val result = runCatching {
            if (source.buffered.isNotEmpty()) Page(source.buffered, source.cursor)
            else page(catalog, source).let { it.copy(next = it.next?.takeIf { next -> next != source.cursor }) }
        }
        return result.fold(onSuccess = { page ->
            // Le premier sujet ne remplit pas à lui seul les deux premières rangées de Découverte.
            val batchSize = if (discoveryOnly) (if (firstDiscoveryBatch) 2 else 4) else 12
            if (page.items.isNotEmpty()) firstDiscoveryBatch = false
            val held = page.items.drop(batchSize)
            if (held.isNotEmpty() || page.next != null) pending.addLast(source.copy(cursor = page.next, buffered = held))
            val items = page.items.take(batchSize)
            val exploration = if (source.exploration) items.mapTo(HashSet(), Video::id) else emptySet()
            Batch(items, exploration, pending.isNotEmpty(), null)
        }, onFailure = { error ->
            if ((error as? GoogleHttpFailure)?.status == 429) pending.addFirst(source) else pending.addLast(source)
            Batch(emptyList(), emptySet(), true, error)
        })
    }

    private fun page(catalog: Catalog, source: Source): Page<Video> {
        val channel = source.channel ?: return Page(catalog.discoverShorts(source.topic))
        val page = catalog.channelShorts(channel.id, false, source.cursor)
        return page.copy(items = page.items.map { video ->
            video.copy(channel = video.channel.ifBlank { channel.name },
                channelId = video.channelId.ifBlank { channel.id })
        })
    }
}

/** Une source YouTube peut signaler un Short dont le flux RSS ne donne qu’un lien de lecture générique. */
internal fun markShorts(videos: List<Video>, shortIds: Set<String>): List<Video> =
    videos.map { if (!it.explicitShort && it.id in shortIds) it.copy(explicitShort = true) else it }

// Les cartes publiques mélangent parfois le compteur et la date sur la même ligne.
private val shortViews = Regex(
    """(?:^|[·•])\s*(\d+(?: \d{3})*(?:[.,]\d+)?)\s*(k|m|md|b|mille|millions?|milliards?)?\s*(?:vues?|views?)\b""",
    RegexOption.IGNORE_CASE
)

private fun shortViewCount(value: String): Long? {
    val match = shortViews.find(value.replace('\u00a0', ' ').replace('\u202f', ' ')) ?: return null
    val scale = when (match.groupValues[2].lowercase()) {
        "k", "mille" -> 3
        "m", "million", "millions" -> 6
        "md", "b", "milliard", "milliards" -> 9
        else -> 0
    }
    val raw = match.groupValues[1].replace(" ", "")
    val number = if (scale == 0) raw.replace(",", "") else raw.replace(',', '.')
    return number.toBigDecimalOrNull()?.movePointRight(scale)?.stripTrailingZeros()?.toPlainString()?.toLongOrNull()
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
        val metadata = card.optJSONObject("belowThumbnailMetadata")
        val overlay = card.optJSONObject("overlayMetadata")
        val title = if (modern) text(overlay?.optJSONObject("primaryText"))
            .ifBlank { text(metadata?.optJSONObject("primaryText")) }
            else text(card.optJSONObject("headline"))
        val authorId = metadata?.optJSONObject("avatar")?.optJSONObject("avatarViewModel")?.optJSONObject("endpoint")
            ?.optJSONObject("innertubeCommand")?.optJSONObject("browseEndpoint")?.optString("browseId")
            ?.takeIf(YouTubeLinks::isChannelId)
        val thumbnail = card.optJSONObject("thumbnail")
            ?: card.optJSONObject("thumbnailViewModel")?.optJSONObject("thumbnailViewModel")?.optJSONObject("image")
        val sources = thumbnail?.optJSONArray("sources") ?: thumbnail?.optJSONArray("thumbnails")
        val url = sources?.optJSONObject(sources.length() - 1)?.optString("url").orEmpty()
        val views = sequence {
            yield(text(card.optJSONObject("viewCountText")))
            for (section in listOf(overlay, metadata)) {
                yield(text(section?.optJSONObject("secondaryText")))
                val parts = section?.optJSONObject("secondRow")?.optJSONArray("metadataParts") ?: continue
                for (i in 0 until parts.length()) yield(text(parts.optJSONObject(i)?.optJSONObject("text")))
            }
        }.firstNotNullOfOrNull(::shortViewCount)
        val previous = found[id]
        found[id] = previous?.copy(views = previous.views ?: views)
            ?: Video(id, title, channel?.name.orEmpty(), channel?.id ?: authorId.orEmpty(),
            thumbnail = if (url.startsWith("//")) "https:$url" else url, explicitShort = true, views = views)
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
