package fr.digtube

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Dernier fil reçu, gardé sur le téléphone : au lancement suivant, l’accueil s’affiche aussitôt avec lui pendant que
 * l’actualisation se fait en arrière-plan. Au-delà de 3 jours, il est jugé trop ancien et ignoré.
 */
internal object FeedSnapshot {
    private const val MAX_AGE_MS = 3L * 24 * 3600 * 1000
    private fun file(context: Context) = File(context.filesDir, "feed_snapshot.json")

    fun save(context: Context, videos: List<Video>) {
        runCatching {
            val items = JSONArray()
            videos.take(400).forEach { video ->
                items.put(JSONObject().put("id", video.id).put("title", video.title).put("channel", video.channel)
                    .put("channelId", video.channelId).put("thumbnail", video.thumbnail).put("published", video.published)
                    .put("short", video.explicitShort).apply {
                        video.seconds?.let { put("seconds", it) }
                        video.views?.let { put("views", it) }
                    })
            }
            val target = file(context)
            val temporary = File(target.path + ".tmp")
            temporary.writeText(JSONObject().put("at", System.currentTimeMillis()).put("videos", items).toString())
            temporary.renameTo(target)
        }
    }

    fun load(context: Context): List<Video>? = runCatching {
        val target = file(context)
        if (!target.isFile) return null
        val json = JSONObject(target.readText())
        if (System.currentTimeMillis() - json.optLong("at") > MAX_AGE_MS) return null
        val items = json.getJSONArray("videos")
        List(items.length()) { index ->
            val item = items.getJSONObject(index)
            Video(item.getString("id"), item.optString("title"), item.optString("channel"), item.optString("channelId"),
                item.optString("thumbnail"), item.optString("published"),
                if (item.has("seconds")) item.getLong("seconds") else null, item.optBoolean("short"),
                if (item.has("views")) item.getLong("views") else null)
        }.takeIf { it.isNotEmpty() }
    }.getOrNull()

    fun clear(context: Context) { file(context).delete() }
}
