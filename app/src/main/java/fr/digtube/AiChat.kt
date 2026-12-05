package fr.digtube

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Chaîne proposée par l’IA et retrouvée sur YouTube. */
internal data class ChatChannel(val id: String, val name: String, val handle: String, val avatar: String,
                                val subscribers: Long?, val reason: String) {
    val channel get() = Channel(id, name.ifBlank { id })
}

/** Recherche proposée par l’IA, avec les vidéos (ou Shorts) trouvées si une clé YouTube est configurée. */
internal data class ChatSearch(val query: String, val reason: String, val short: Boolean, val videos: List<Video>)

/** Un message de la discussion : demande de l’utilisateur (à droite) ou réponse de l’IA (à gauche) avec ses propositions. */
internal data class ChatMessage(
    val user: Boolean,
    val text: String,
    val at: Long = System.currentTimeMillis(),
    val image: Boolean = false,
    val themes: List<String> = emptyList(),
    val channels: List<ChatChannel> = emptyList(),
    val searches: List<ChatSearch> = emptyList(),
    val missing: List<String> = emptyList(),
    val error: String? = null,
    val detail: String? = null
) {
    /** Ce que l’IA « se rappelle » de ce message dans la suite de la discussion. */
    fun memory(): String = if (user) text else buildString {
        append(text)
        if (channels.isNotEmpty()) append("\n[Chaînes proposées : ${channels.joinToString(", ") { it.name }}]")
        if (searches.isNotEmpty()) append("\n[Recherches proposées : ${searches.joinToString(", ") { it.query }}]")
    }
}

/** Réponse brute de l’IA avant vérification sur YouTube. */
internal data class ChatReply(
    val text: String,
    val themes: List<String>,
    val channels: List<AiChannelIdea>,
    val videos: List<AiSearchIdea>,
    val shorts: List<AiSearchIdea>
)

/** Discussion gardée sur le téléphone : on la retrouve en rouvrant l’assistant. */
internal class ChatStore(context: Context) {
    private val prefs = context.getSharedPreferences("ai_chat", Context.MODE_PRIVATE)

    fun load(): List<ChatMessage> = runCatching {
        val array = JSONArray(prefs.getString("messages", "[]"))
        List(array.length()) { decode(array.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun save(messages: List<ChatMessage>) {
        prefs.edit().putString("messages", JSONArray(messages.takeLast(80).map(::encode)).toString()).apply()
    }

    fun clear() { prefs.edit().remove("messages").apply() }

    private fun encodeVideo(video: Video) = JSONObject().put("id", video.id).put("title", video.title)
        .put("channel", video.channel).put("channelId", video.channelId).put("thumbnail", video.thumbnail)
        .put("published", video.published).put("short", video.explicitShort)
        .apply { video.seconds?.let { put("seconds", it) }; video.views?.let { put("views", it) } }

    private fun decodeVideo(json: JSONObject) = Video(json.getString("id"), json.optString("title"), json.optString("channel"),
        json.optString("channelId"), json.optString("thumbnail"), json.optString("published"),
        json.optLong("seconds").takeIf { json.has("seconds") }, json.optBoolean("short"),
        json.optLong("views").takeIf { json.has("views") })

    private fun strings(list: List<String>) = JSONArray(list)
    private fun JSONObject.strings(name: String) = optJSONArray(name)?.let { array -> List(array.length()) { array.optString(it) } }.orEmpty()
    private fun JSONObject.objects(name: String) = optJSONArray(name)?.let { array -> List(array.length()) { array.optJSONObject(it) } }
        .orEmpty().filterNotNull()

    private fun encode(message: ChatMessage) = JSONObject().put("user", message.user).put("text", message.text)
        .put("at", message.at).put("image", message.image).put("themes", strings(message.themes))
        .put("missing", strings(message.missing)).put("error", message.error).put("detail", message.detail)
        .put("channels", JSONArray(message.channels.map {
            JSONObject().put("id", it.id).put("name", it.name).put("handle", it.handle).put("avatar", it.avatar)
                .put("subscribers", it.subscribers ?: -1).put("reason", it.reason)
        }))
        .put("searches", JSONArray(message.searches.map {
            JSONObject().put("query", it.query).put("reason", it.reason).put("short", it.short)
                .put("videos", JSONArray(it.videos.map(::encodeVideo)))
        }))

    private fun decode(json: JSONObject) = ChatMessage(
        user = json.optBoolean("user"),
        text = json.optString("text"),
        at = json.optLong("at"),
        image = json.optBoolean("image"),
        themes = json.strings("themes"),
        channels = json.objects("channels").map {
            ChatChannel(it.optString("id"), it.optString("name"), it.optString("handle"), it.optString("avatar"),
                it.optLong("subscribers", -1).takeIf { count -> count >= 0 }, it.optString("reason"))
        },
        searches = json.objects("searches").map {
            ChatSearch(it.optString("query"), it.optString("reason"), it.optBoolean("short"), it.objects("videos").map(::decodeVideo))
        },
        missing = json.strings("missing"),
        error = json.optString("error").takeIf { json.has("error") && !json.isNull("error") && it.isNotBlank() },
        detail = json.optString("detail").takeIf { json.has("detail") && !json.isNull("detail") && it.isNotBlank() }
    )
}

/** Consignes de la discussion et lecture tolérante des réponses. */
internal object AiConversation {
    val SYSTEM = """
        Tu es l’assistant de DigTube, un client YouTube personnel. Tu discutes en français avec l’utilisateur (tutoiement),
        de façon chaleureuse et concise, pour l’aider à découvrir des chaînes, des vidéos et des Shorts qui lui plairont.
        Tiens compte de toute la discussion.
        Règles :
        - Sa demande prime TOUJOURS sur son profil. Le profil sert seulement si la demande est vague (« surprends-moi »,
          « selon mes goûts ») ou pour éviter de reproposer ce qu’il suit déjà. Ne ramène jamais la réponse vers ses goûts
          habituels quand il demande autre chose, et ne commente pas son profil sauf s’il le demande.
        - Propose uniquement des chaînes YouTube réelles que tu connais. Donne leur @pseudo exact seulement si tu en es sûr, sinon "".
        - N’invente rien. Ne repropose pas les chaînes déjà suivies ou aimées, ni celles déjà proposées plus haut, sauf si on te le demande.
        - 5 chaînes au plus, 3 recherches de vidéos au plus, 2 recherches de Shorts au plus. Listes vides si la question n’appelle pas de propositions.
        - Les recherches sont courtes (2 à 5 mots-clés), dans la langue des contenus visés. Chaque raison tient en une phrase courte.
        - Si une image est jointe, parle de ce qu’elle montre et oriente tes propositions vers son sujet.
        Réponds UNIQUEMENT avec un objet JSON valide, sans texte autour :
        {"reponse":"ton message, 1 à 4 phrases","themes":["thème"],"chaines":[{"nom":"","pseudo":"@...","raison":""}],
        "videos":[{"requete":"","raison":""}],"shorts":[{"requete":"","raison":""}]}
    """.trimIndent()

    fun parse(text: String): ChatReply {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        val json = if (start >= 0 && end > start) runCatching { JSONObject(text.substring(start, end + 1)) }.getOrNull() else null
        // Un modèle qui oublie le format répond quand même : on affiche son texte tel quel.
        json ?: return ChatReply(text.trim(), emptyList(), emptyList(), emptyList(), emptyList())
        fun strings(name: String) = json.optJSONArray(name)?.let { array -> List(array.length()) { array.optString(it) } }
            .orEmpty().map(String::trim).filter(String::isNotBlank)
        fun objects(name: String) = json.optJSONArray(name)?.let { array -> List(array.length()) { array.optJSONObject(it) } }
            .orEmpty().filterNotNull()
        fun searches(name: String) = objects(name).mapNotNull { item ->
            item.optString("requete").trim().takeIf(String::isNotBlank)?.let { AiSearchIdea(it, item.optString("raison").trim()) }
        }
        return ChatReply(
            text = json.optString("reponse").ifBlank { json.optString("profil") }.trim(),
            themes = strings("themes").take(6),
            channels = objects("chaines").mapNotNull { item ->
                val name = item.optString("nom").trim()
                val handle = item.optString("pseudo").trim().let { if (it.isNotBlank() && !it.startsWith("@")) "@$it" else it }
                if (name.isBlank() && handle.isBlank()) null
                else AiChannelIdea(name, handle.takeIf { it.length > 2 }.orEmpty(), item.optString("raison").trim())
            }.take(5),
            videos = (searches("videos") + searches("recherches")).distinctBy { it.query.lowercase() }.take(3),
            shorts = searches("shorts").take(2)
        )
    }
}
