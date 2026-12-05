package fr.digtube

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Réglages de l’assistant IA, stockés uniquement sur le téléphone (la clé n’est jamais exportée). */
data class AiConfig(
    val enabled: Boolean = false,
    val provider: String = "deepseek",
    val url: String = "https://api.deepseek.com/v1",
    val model: String = "deepseek-chat",
    val key: String = "",
    val vision: Boolean = false,
    val history: Boolean = true
) {
    val ready get() = enabled && url.startsWith("http") && model.isNotBlank()
    val providerName get() = AI_PROVIDERS.firstOrNull { it.id == provider }?.name ?: "Personnalisé"

    fun encode(): JSONObject = JSONObject().put("enabled", enabled).put("provider", provider).put("url", url)
        .put("model", model).put("key", key).put("vision", vision).put("history", history)

    companion object {
        fun decode(text: String?): AiConfig = runCatching {
            val json = JSONObject(text ?: return AiConfig())
            AiConfig(json.optBoolean("enabled"), json.optString("provider", "deepseek"), json.optString("url"),
                json.optString("model"), json.optString("key"), json.optBoolean("vision"), json.optBoolean("history", true))
        }.getOrDefault(AiConfig())
    }
}

/** Fournisseur compatible avec l’API OpenAI (chat/completions). Les modèles proposés sont modifiables. */
data class AiProvider(val id: String, val name: String, val url: String, val model: String, val needsKey: Boolean = true)

val AI_PROVIDERS = listOf(
    AiProvider("deepseek", "DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat"),
    AiProvider("openai", "OpenAI", "https://api.openai.com/v1", "gpt-4o-mini"),
    AiProvider("mistral", "Mistral", "https://api.mistral.ai/v1", "mistral-small-latest"),
    AiProvider("gemini", "Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-2.0-flash"),
    AiProvider("claude", "Claude", "https://api.anthropic.com/v1", "claude-sonnet-5-5"),
    AiProvider("groq", "Groq", "https://api.groq.com/openai/v1", "llama-3.3-70b-versatile"),
    AiProvider("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", "openrouter/auto"),
    AiProvider("lmstudio", "LM Studio", "http://192.168.1.10:1234/v1", "", needsKey = false),
    AiProvider("ollama", "Ollama", "http://192.168.1.10:11434/v1", "llama3.2", needsKey = false),
    AiProvider("custom", "Personnalisé", "", "", needsKey = false)
)

internal open class AiFailure(message: String, val detail: String? = null) : IllegalStateException(message)

internal class AiOutputFailure(message: String) : AiFailure(message)

/** Client minimal pour toute API compatible OpenAI : DeepSeek, OpenAI, Mistral, LM Studio, Ollama… */
internal class AiClient(private val config: AiConfig) {
    private val base = config.url.trim().trimEnd('/')
    private val directDeepSeek = runCatching { java.net.URI(base) }.getOrNull()?.let { uri ->
        uri.scheme.equals("https", ignoreCase = true) && uri.host.equals("api.deepseek.com", ignoreCase = true)
    } == true

    fun models(): List<String> {
        val json = request("$base/models", null, 15_000)
        val data = json.optJSONArray("data") ?: return emptyList()
        return List(data.length()) { data.optJSONObject(it)?.optString("id").orEmpty() }.filter(String::isNotBlank).sorted()
    }

    /** Renvoie le texte final du modèle. L’image éventuelle accompagne la demande. */
    fun chat(system: String, user: String, image: String? = null, maxTokens: Int = 1800, jsonObject: Boolean = false): String {
        val content: Any = if (image == null) user else JSONArray()
            .put(JSONObject().put("type", "text").put("text", user))
            .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", image)))
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", system))
            .put(JSONObject().put("role", "user").put("content", content))
        val body = JSONObject()
            .put("model", config.model.trim())
            .put("temperature", 0.6)
            .put("max_tokens", maxTokens)
            .put("messages", messages)
        if (directDeepSeek) {
            body.put("thinking", JSONObject().put("type", "disabled"))
            if (jsonObject) body.put("response_format", JSONObject().put("type", "json_object"))
        }
        val json = request("$base/chat/completions", body, 180_000)
        val choice = json.optJSONArray("choices")?.optJSONObject(0) ?: throw AiFailure("Réponse inattendue du fournisseur.")
        if (choice.optString("finish_reason") == "length") {
            throw AiOutputFailure("La réponse du modèle a été interrompue avant la fin.")
        }
        val message = choice.optJSONObject("message") ?: throw AiFailure("Réponse inattendue du fournisseur.")
        return (message.opt("content") as? String)?.takeIf(String::isNotBlank)
            ?: throw AiOutputFailure("Le modèle n’a pas donné de réponse finale.")
    }

    private fun request(url: String, body: JSONObject?, readTimeout: Int): JSONObject {
        val connection = runCatching { URL(url).openConnection() as HttpURLConnection }
            .getOrElse { throw AiFailure("Adresse invalide : $url") }
        connection.connectTimeout = 10_000
        connection.readTimeout = readTimeout
        connection.setRequestProperty("Accept", "application/json")
        if (config.key.isNotBlank()) connection.setRequestProperty("Authorization", "Bearer ${config.key.trim()}")
        if (config.provider == "openrouter") connection.setRequestProperty("X-Title", "DigTube")
        try {
            if (body != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            val text = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            if (code !in 200..299) {
                val error = runCatching { JSONObject(text).opt("error") }.getOrNull()
                val reason = when (error) {
                    is JSONObject -> error.optString("message")
                    is String -> error
                    else -> null
                }?.ifBlank { null }
                throw AiFailure(when (code) {
                    401, 403 -> "Clé refusée par le fournisseur (code $code)."
                    402 -> "Crédit épuisé chez le fournisseur (code 402)."
                    404 -> "Adresse ou modèle introuvable (code 404). Vérifie l’URL et le nom du modèle."
                    429 -> "Trop de requêtes ou quota atteint (code 429). Réessaie plus tard."
                    else -> "Le fournisseur a répondu avec le code $code."
                }, reason ?: text.take(400).ifBlank { null })
            }
            return runCatching { JSONObject(text) }.getOrElse { throw AiFailure("Réponse illisible du fournisseur.") }
        } catch (failure: AiFailure) {
            throw failure
        } catch (failure: java.net.SocketTimeoutException) {
            throw AiFailure("Le serveur n’a pas répondu à temps.", "Un modèle local peut être lent : réessaie ou choisis un modèle plus petit.")
        } catch (failure: java.io.IOException) {
            throw AiFailure("Connexion impossible au serveur.", "${failure.javaClass.simpleName}: ${failure.message}. " +
                "Pour LM Studio, active « Serve on Local Network » et vérifie que le téléphone est sur le même Wi-Fi.")
        } finally {
            connection.disconnect()
        }
    }
}

data class AiChannelIdea(val name: String, val handle: String, val reason: String)
data class AiSearchIdea(val query: String, val reason: String)
data class AiAdvice(
    val profile: String,
    val themes: List<String>,
    val channels: List<AiChannelIdea>,
    val searches: List<AiSearchIdea>,
    val image: String
)

/** Prépare ce qui est envoyé à l’IA et interprète sa réponse. */
internal object AiRecommendations {
    val SYSTEM = """
        Tu es l’assistant de recommandation de DigTube, un client YouTube personnel.
        À partir des goûts de l’utilisateur, propose des chaînes et des recherches YouTube pour découvrir du contenu proche mais nouveau.
        Règles :
        - Si l’utilisateur fait une demande, elle prime TOUJOURS sur ses goûts : réponds à sa demande, même si elle s’éloigne
          de ses habitudes. Ses goûts servent seulement quand il n’y a pas de demande, ou pour éviter de reproposer ce qu’il suit.
          Dans ce cas, le profil décrit ce qu’il cherche maintenant, sans résumer son historique.
        - Propose uniquement des chaînes YouTube réelles que tu connais. Donne leur @pseudo exact seulement si tu en es sûr, sinon laisse "".
        - N’invente rien. Ne propose pas les chaînes déjà suivies ou aimées.
        - 6 chaînes au plus, 5 recherches au plus. Les recherches sont courtes (2 à 5 mots-clés), dans la langue des contenus aimés.
        - Chaque raison tient en une phrase courte, en français, et cite ce qui la justifie.
        - Si une image est jointe, décris-la en une phrase dans "image" et oriente les propositions vers son sujet.
        Réponds UNIQUEMENT avec un objet JSON valide, sans texte autour, de la forme :
        {"profil":"2 phrases sur ses goûts","themes":["thème"],"chaines":[{"nom":"","pseudo":"@...","raison":""}],
        "recherches":[{"requete":"","raison":""}],"image":""}
    """.trimIndent()

    fun context(library: Library, includeHistory: Boolean, request: String): String = buildString {
        val liked = library.liked()
        val followed = library.channels()
        val lovedChannels = library.likedChannels()
        if (request.isNotBlank()) appendLine("Demande de l’utilisateur (prioritaire) : ${request.trim()}").appendLine()
            .appendLine("Ses goûts, à titre secondaire :")
        val interests = library.recommender().topInterests(10)
        if (interests.isNotEmpty()) appendLine("Mots fréquents dans ses J’aime : ${interests.joinToString(", ")}")
        if (lovedChannels.isNotEmpty()) appendLine("Chaînes aimées : ${lovedChannels.take(40).joinToString(", ") { it.name }}")
        if (followed.isNotEmpty()) appendLine("Chaînes suivies : ${followed.take(60).joinToString(", ") { it.name }}")
        if (liked.isNotEmpty()) {
            appendLine("Vidéos aimées (titre — chaîne) :")
            liked.filter { it.title.isNotBlank() }.take(40).forEach { appendLine("- ${it.title.take(110)} — ${it.channel}") }
        }
        val disliked = library.disliked().filter { it.first.title.isNotBlank() }.take(20)
        if (disliked.isNotEmpty()) {
            appendLine("Titres marqués « pas pour moi ». Utilise-les uniquement pour repérer les sujets à éviter :")
            disliked.forEach { (video, _) -> appendLine("- ${video.title.take(110)}") }
        }
        if (includeHistory) {
            val watched = library.watched().filter { it.video.title.isNotBlank() }.take(40)
            if (watched.isNotEmpty()) {
                appendLine("Dernières vidéos regardées (titre — chaîne · nombre de lectures) :")
                watched.forEach { appendLine("- ${it.video.title.take(110)} — ${it.video.channel} · ${it.count}") }
            }
        }
        if (liked.isEmpty() && followed.isEmpty() && lovedChannels.isEmpty() && (!includeHistory || library.watched().isEmpty())) {
            appendLine("L’utilisateur n’a encore aucun J’aime ni abonnement : propose des chaînes variées et populaires en français.")
        }
    }.take(14_000)

    fun request(client: AiClient, context: String, image: String?): AiAdvice {
        fun complete(prompt: String, maxTokens: Int) =
            parse(client.chat(prompt, context, image, maxTokens = maxTokens, jsonObject = true))
        return try {
            complete(SYSTEM, 2_400)
        } catch (_: AiOutputFailure) {
            complete("$SYSTEM\nGarde les textes courts et renvoie uniquement l’objet JSON complet.", 4_800)
        }
    }

    fun parse(text: String): AiAdvice {
        val answer = text.trimStart().replaceFirst(Regex("""(?is)^<think\b[^>]*>.*?(?:</think\s*>|\z)"""), "")
        val start = answer.indexOf('{')
        val end = answer.lastIndexOf('}')
        if (start < 0 || end <= start) throw AiOutputFailure("Le modèle n’a pas répondu au format attendu.")
        val json = runCatching { JSONObject(answer.substring(start, end + 1)) }
            .getOrElse { throw AiOutputFailure("Le modèle a renvoyé une réponse structurée illisible.") }
        if (json.optJSONArray("chaines") == null || json.optJSONArray("recherches") == null) {
            throw AiOutputFailure("La réponse du modèle ne contient pas les listes attendues.")
        }
        fun strings(name: String) = json.optJSONArray(name)?.let { array -> List(array.length()) { array.optString(it) } }
            .orEmpty().map(String::trim).filter(String::isNotBlank)
        fun objects(name: String) = json.optJSONArray(name)?.let { array -> List(array.length()) { array.optJSONObject(it) } }
            .orEmpty().filterNotNull()
        return AiAdvice(
            profile = json.optString("profil").trim(),
            themes = strings("themes").take(8),
            channels = objects("chaines").mapNotNull { item ->
                val name = item.optString("nom").trim()
                val handle = item.optString("pseudo").trim().let { if (it.isNotBlank() && !it.startsWith("@")) "@$it" else it }
                if (name.isBlank() && handle.isBlank()) null else AiChannelIdea(name, handle.takeIf { it.length > 2 }.orEmpty(),
                    item.optString("raison").trim())
            }.take(6),
            searches = objects("recherches").mapNotNull { item ->
                item.optString("requete").trim().takeIf(String::isNotBlank)?.let { AiSearchIdea(it, item.optString("raison").trim()) }
            }.take(5),
            image = json.optString("image").trim()
        )
    }
}
