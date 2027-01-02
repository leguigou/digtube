package fr.digtube

import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject

/** Réglages de l’assistant IA, stockés uniquement sur le téléphone (la clé n’est jamais exportée). */
data class AiConfig(
    val enabled: Boolean = false,
    val provider: String = "deepseek",
    val url: String = "https://api.deepseek.com/v1",
    val model: String = "deepseek-chat",
    val key: String = "",
    val vision: Boolean = false,
    val history: Boolean = false,
    val sharePreferences: Boolean = false
) {
    val ready get() = enabled && url.startsWith("http") && model.isNotBlank()
    val providerName get() = AI_PROVIDERS.firstOrNull { it.id == provider }?.name ?: "Personnalisé"

    fun encode(): JSONObject = JSONObject().put("enabled", enabled).put("provider", provider).put("url", url)
        .put("model", model).put("key", key).put("vision", vision).put("history", history)
        .put("sharePreferences", sharePreferences)

    companion object {
        fun decode(text: String?): AiConfig = runCatching {
            val json = JSONObject(text ?: return AiConfig())
            val history = json.optBoolean("history", false)
            AiConfig(json.optBoolean("enabled"), json.optString("provider", "deepseek"), json.optString("url"),
                json.optString("model"), json.optString("key"), json.optBoolean("vision"), history,
                json.optBoolean("sharePreferences", history))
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
    private val directDeepSeek = runCatching { URI(base) }.getOrNull()?.let { uri ->
        uri.scheme.equals("https", ignoreCase = true) && uri.host.equals("api.deepseek.com", ignoreCase = true)
    } == true

    @Volatile private var active: HttpURLConnection? = null
    @Volatile private var cancelled = false

    fun cancel() {
        cancelled = true
        active?.let { connection -> Thread { connection.disconnect() }.start() }
    }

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
        return complete(messages, maxTokens, jsonObject)
    }

    /**
     * Discussion : [turns] alterne les messages de l’utilisateur (« user ») et du modèle (« assistant »), le dernier
     * étant la nouvelle question. Renvoie le texte de la réponse.
     */
    fun converse(system: String, turns: List<Pair<String, String>>, maxTokens: Int = 1400): String {
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", system))
        turns.forEach { (role, text) -> messages.put(JSONObject().put("role", role).put("content", text)) }
        return complete(messages, maxTokens, jsonObject = false)
    }

    /**
     * Un tour de l’assistant à outils : envoie [messages] avec les [tools] proposés et rend le message du modèle
     * (texte et/ou « tool_calls »), sans l’interpréter.
     */
    fun step(messages: JSONArray, tools: JSONArray, maxTokens: Int = 1500): JSONObject {
        val body = JSONObject()
            .put("model", config.model.trim())
            .put("temperature", 0.4)
            .put("max_tokens", maxTokens)
            .put("messages", messages)
        if (tools.length() > 0) body.put("tools", tools)
        if (directDeepSeek) body.put("thinking", JSONObject().put("type", "disabled"))
        val json = request("$base/chat/completions", body, 180_000)
        val choice = json.optJSONArray("choices")?.optJSONObject(0) ?: throw AiFailure("Réponse inattendue du fournisseur.")
        if (choice.optString("finish_reason") == "length") {
            throw AiOutputFailure("La réponse du modèle a été interrompue avant la fin.")
        }
        return choice.optJSONObject("message") ?: throw AiFailure("Réponse inattendue du fournisseur.")
    }

    private fun complete(messages: JSONArray, maxTokens: Int, jsonObject: Boolean): String {
        val body = JSONObject()
            .put("model", config.model.trim())
            .put("temperature", if (jsonObject) 0.25 else 0.6)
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
        active = connection
        if (cancelled) throw InterruptedException()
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
        } catch (failure: SocketTimeoutException) {
            throw AiFailure("Le serveur n’a pas répondu à temps.", "Un modèle local peut être lent : réessaie ou choisis un modèle plus petit.")
        } catch (failure: IOException) {
            throw AiFailure("Connexion impossible au serveur.", "${failure.javaClass.simpleName}: ${failure.message}. " +
                "Pour LM Studio, active « Serve on Local Network » et vérifie que le téléphone est sur le même Wi-Fi.")
        } finally {
            active = null
            connection.disconnect()
        }
    }
}

internal object AiRecommendations {
    fun context(library: Library, config: AiConfig, request: String, previous: List<String> = emptyList()): String = buildString {
        if (previous.isNotEmpty()) {
            appendLine("Demandes précédentes, dans l’ordre :")
            previous.takeLast(5).forEach { appendLine("- " + it.take(500)) }
        }
        if (request.isNotBlank()) appendLine("Demande de l’utilisateur (prioritaire) : ${request.trim().take(3500)}").appendLine()
        if (config.sharePreferences) {
            val liked = library.liked().filter { it.title.isNotBlank() }.distinctBy { it.title.trim().lowercase() }.take(18)
            val followed = library.channels().take(24)
            val lovedChannels = library.likedChannels().take(16)
            val disliked = library.disliked().filter { it.first.title.isNotBlank() }.take(12)
            if (lovedChannels.isNotEmpty()) appendLine("Chaînes aimées : ${lovedChannels.joinToString(", ") { it.name }}")
            if (followed.isNotEmpty()) appendLine("Chaînes suivies : ${followed.joinToString(", ") { it.name }}")
            if (liked.isNotEmpty()) {
                appendLine("Vidéos aimées (titre — chaîne) :")
                liked.forEach { appendLine("- ${it.title.take(110)} — ${it.channel}") }
            }
            if (disliked.isNotEmpty()) {
                appendLine("Titres marqués « pas pour moi ». Utilise-les uniquement pour repérer les sujets à éviter :")
                disliked.forEach { (video, _) -> appendLine("- ${video.title.take(110)}") }
            }
        }
        if (config.history) {
            val watched = library.watched().filter { it.video.title.isNotBlank() }.take(24)
            if (watched.isNotEmpty()) {
                appendLine("Dernières vidéos regardées (titre — chaîne · lectures, intérêt estimé, passages rapides) :")
                watched.forEach { appendLine("- ${it.video.title.take(110)} — ${it.video.channel} · ${it.count}, ${"%.2f".format(java.util.Locale.ROOT, it.engagement)}, ${it.quickSkips.toInt()}") }
            }
        }
        if (isEmpty()) {
            appendLine("Suggère des chaînes YouTube variées et des recherches en français.")
        }
    }.take(12_000).trimEnd()
}
