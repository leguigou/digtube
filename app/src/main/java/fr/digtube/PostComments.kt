package fr.digtube

import org.json.JSONArray
import org.json.JSONObject

internal data class PostCursor(val version: String, val token: String) {
    fun request(): JSONObject {
        val client = JSONObject().put("clientName", "WEB").put("clientVersion", version)
            .put("hl", "fr").put("gl", "FR")
        return JSONObject().put("context", JSONObject().put("client", client)).put("continuation", token)
    }
}

internal object PostComments {
    private val versionPattern = Regex(""""INNERTUBE_CLIENT_VERSION"\s*:\s*"([^"]+)"""")

    private fun JSONObject.children(name: String): Sequence<JSONObject> {
        val array = optJSONArray(name) ?: return emptySequence()
        return (0 until array.length()).asSequence().mapNotNull { array.optJSONObject(it) }
    }

    private fun JSONObject.token() = optJSONObject("continuationItemRenderer")
        ?.optJSONObject("continuationEndpoint")?.optJSONObject("continuationCommand")
        ?.optString("token")?.takeIf { it.isNotBlank() }

    fun start(page: String): PostCursor {
        val data = checkNotNull(initialPageData(page))
        val contents = data.getJSONObject("contents")
        val browse = contents.optJSONObject("twoColumnBrowseResultsRenderer")
            ?: contents.getJSONObject("singleColumnBrowseResultsRenderer")
        val section = browse.children("tabs").mapNotNull {
            it.optJSONObject("tabRenderer")?.optJSONObject("content")?.optJSONObject("sectionListRenderer")
        }.flatMap { it.children("contents") }.mapNotNull { it.optJSONObject("itemSectionRenderer") }
            .first { it.optString("targetId") == "comments-section" || it.optString("sectionIdentifier") == "comment-item-section" }
        val token = section.children("contents").mapNotNull { it.token() }.firstOrNull()
        if (token == null && section.children("contents").any { it.has("messageRenderer") }) {
            throw Extraction.CommentsDisabled()
        }
        return PostCursor(checkNotNull(versionPattern.find(page)?.groupValues?.get(1)), checkNotNull(token))
    }

    fun parse(data: JSONObject, cursor: PostCursor): Pair<List<PublicComment>, PostCursor?> {
        // Les réponses et le tri ont leurs propres jetons. Ne suivre que la suite de la liste principale.
        val sections = data.children("onResponseReceivedEndpoints").mapNotNull {
            it.optJSONObject("reloadContinuationItemsCommand") ?: it.optJSONObject("appendContinuationItemsAction")
        }.filter { it.optString("targetId") == "comments-section" && it.has("continuationItems") }.toList()
        check(sections.isNotEmpty())
        val items = sections.flatMap { it.children("continuationItems") }
        val entities = data.optJSONObject("frameworkUpdates")?.optJSONObject("entityBatchUpdate")
            ?.children("mutations")?.mapNotNull { it.optJSONObject("payload")?.optJSONObject("commentEntityPayload") }
            ?.associateBy { it.getString("key") }.orEmpty()
        val threads = items.mapNotNull { it.optJSONObject("commentThreadRenderer") }
        val comments = threads.mapNotNull { thread ->
            val key = thread.optJSONObject("commentViewModel")?.optJSONObject("commentViewModel")
                ?.optString("commentKey") ?: return@mapNotNull null
            val entity = entities[key] ?: return@mapNotNull null
            val props = entity.optJSONObject("properties") ?: return@mapNotNull null
            val text = props.optJSONObject("content")?.optString("content")?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val toolbar = entity.optJSONObject("toolbar")
            PublicComment(
                author = entity.optJSONObject("author")?.optString("displayName").orEmpty(),
                text = text,
                date = props.optString("publishedTime"),
                likes = toolbar?.optString("likeCountNotliked")?.toLongOrNull(),
                replies = toolbar?.optInt("replyCount") ?: 0
            )
        }
        check(threads.isEmpty() || comments.isNotEmpty())
        val next = items.firstNotNullOfOrNull { it.token() }?.takeUnless { it == cursor.token }
        return comments to next?.let { cursor.copy(token = it) }
    }
}

/** Pages de posts d’une chaîne (page publique ou suite lue par « browse ») : posts et jeton de la suite. */
internal object PostPages {
    private val versionPattern = Regex(""""INNERTUBE_CLIENT_VERSION"\s*:\s*"([^"]+)"""")

    fun version(page: String): String? = versionPattern.find(page)?.groupValues?.get(1)

    /**
     * Posts trouvés dans [data] (sans doublon, dans l’ordre) et jeton de la page suivante. Les posts partagés
     * (« sharedPostRenderer ») contiennent le post d’origine : il est lu comme les autres.
     * La page contient plusieurs jetons de suite (d’autres onglets) : seul celui placé dans la même liste que les
     * posts donne les posts suivants. Les autres renvoient une réponse vide, prise à tort pour la fin.
     */
    fun read(data: JSONObject): Pair<List<JSONObject>, String?> {
        val posts = ArrayList<JSONObject>()
        var token: String? = null
        fun tokenOf(item: JSONObject?) = item?.optJSONObject("continuationItemRenderer")?.optJSONObject("continuationEndpoint")
            ?.optJSONObject("continuationCommand")?.optString("token")?.takeIf { it.isNotBlank() }
        fun walk(node: Any?) {
            when (node) {
                is JSONObject -> node.keys().forEach { key ->
                    val child = node.opt(key)
                    if (key == "backstagePostRenderer" && child is JSONObject) posts += child else walk(child)
                }
                is JSONArray -> {
                    val items = (0 until node.length()).mapNotNull { node.optJSONObject(it) }
                    if (token == null && items.any { it.has("backstagePostThreadRenderer") || it.has("backstagePostRenderer") }) {
                        token = items.firstNotNullOfOrNull(::tokenOf)
                    }
                    for (i in 0 until node.length()) walk(node.opt(i))
                }
            }
        }
        walk(data)
        return posts.distinctBy { it.optString("postId") } to token
    }
}
