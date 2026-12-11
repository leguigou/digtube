package fr.digtube

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class SubscriptionGroup(val id: String, val name: String, val channelIds: Set<String> = emptySet()) {
    fun channels(followed: List<Channel>): List<Channel> = followed.filter { it.id in channelIds }
}

internal class SubscriptionGroups(private val read: () -> String?, private val write: (String) -> Unit) {
    fun all(): List<SubscriptionGroup> {
        val entries = runCatching { JSONArray(read() ?: "[]") }.getOrElse { JSONArray() }
        return (0 until entries.length()).mapNotNull { index ->
            val item = entries.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id")
            val name = item.optString("name")
            if (id.isBlank() || name.isBlank()) return@mapNotNull null
            val channels = item.optJSONArray("channels") ?: JSONArray()
            SubscriptionGroup(id, name, (0 until channels.length()).map(channels::optString)
                .filter(YouTubeLinks::isChannelId).toSet())
        }.distinctBy(SubscriptionGroup::id)
    }

    fun get(id: String): SubscriptionGroup? = all().firstOrNull { it.id == id }

    fun create(name: String): SubscriptionGroup? {
        val groups = all()
        val title = name.trim()
        if (title.isBlank() || groups.any { it.name.equals(title, ignoreCase = true) }) return null
        val group = SubscriptionGroup(UUID.randomUUID().toString(), title)
        save(groups + group)
        return group
    }

    fun rename(id: String, name: String): Boolean {
        val groups = all()
        val title = name.trim()
        if (title.isBlank() || groups.none { it.id == id } ||
            groups.any { it.id != id && it.name.equals(title, ignoreCase = true) }) return false
        save(groups.map { if (it.id == id) it.copy(name = title) else it })
        return true
    }

    fun setVisibleMembers(id: String, available: Set<String>, selected: Set<String>) {
        save(all().map { group ->
            if (group.id != id) group else group.copy(channelIds = (group.channelIds - available) + (selected intersect available))
        })
    }

    fun delete(id: String) = save(all().filterNot { it.id == id })

    private fun save(groups: List<SubscriptionGroup>) = write(JSONArray(groups.map { group ->
        JSONObject().put("id", group.id).put("name", group.name).put("channels", JSONArray(group.channelIds))
    }).toString())
}

internal fun newestGroupVideos(channelIds: Set<String>, indexed: List<Video>, feeds: List<Video>): List<Video> =
    (indexed + feeds).asSequence().filter { it.channelId in channelIds }.distinctBy(Video::id)
        .sortedByDescending(Video::publishedInstant).toList()
