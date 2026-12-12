package fr.digtube

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** Mention « Inclut une promotion rémunérée » déclarée par le créateur, et sa durée d’affichage. */
internal data class PaidOverlay(val text: String, val durationMs: Long)

/**
 * Promotions rémunérées déclarées sur YouTube (champ `paidContentOverlay` de la réponse du lecteur).
 * Aucune requête en plus : la réponse est lue au passage quand le lecteur ou l’aperçu charge déjà la vidéo.
 * C’est la déclaration du créateur : elle ne dit ni le montant, ni où se trouve la promotion dans la vidéo.
 */
internal object PaidPromotions {
    private const val DEFAULT_TEXT = "Inclut une promotion rémunérée"
    private val known = ConcurrentHashMap<String, PaidOverlay>()
    private val videoDetails = Regex("\"videoDetails\"\\s*:\\s*\\{\\s*\"videoId\"\\s*:\\s*\"([A-Za-z0-9_-]{11})\"")

    fun get(videoId: String): PaidOverlay? = known[videoId]

    /** Appelé pour chaque réponse reçue de YouTube (lecteur InnerTube ou page de lecture). */
    fun inspect(url: String, body: String?) {
        if (body == null || !body.contains("\"paidContentOverlay\"")) return
        if (!url.contains("/youtubei/v1/player") && !url.contains("/watch")) return
        val (id, overlay) = parse(body) ?: return
        if (known.size > 500) known.clear()
        known[id] = overlay
    }

    fun parse(body: String): Pair<String, PaidOverlay>? {
        val id = videoDetails.find(body)?.groupValues?.get(1) ?: return null
        val key = body.indexOf("\"paidContentOverlay\"")
        if (key < 0) return null
        val start = body.indexOf('{', key)
        if (start < 0) return null
        val json = balanced(body, start) ?: return null
        val overlay = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val text = text(overlay)?.trim().orEmpty().ifBlank { DEFAULT_TEXT }
        val duration = long(overlay, "durationMs") ?: 10_000L
        return id to PaidOverlay(text, duration.coerceIn(3_000L, 30_000L))
    }

    /** Objet JSON complet qui commence à [start] (accolades équilibrées, chaînes et échappements respectés). */
    private fun balanced(body: String, start: Int): String? {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until body.length) {
            val c = body[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> if (--depth == 0) return body.substring(start, i + 1)
            }
        }
        return null
    }

    /** Premier texte affichable : `text` sous forme `runs`, `simpleText` ou `content`. */
    private fun text(node: Any?): String? = when (node) {
        is JSONObject -> {
            node.opt("text")?.let(::readable)?.takeIf { it.isNotBlank() }
                ?: node.keys().asSequence().filter { it != "text" }.firstNotNullOfOrNull { text(node.opt(it)) }
        }
        is JSONArray -> (0 until node.length()).firstNotNullOfOrNull { text(node.opt(it)) }
        else -> null
    }

    private fun readable(value: Any): String? = when (value) {
        is String -> value
        is JSONObject -> value.optString("simpleText").ifBlank { value.optString("content") }.ifBlank {
            value.optJSONArray("runs")?.let { runs -> (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text").orEmpty() } }.orEmpty()
        }
        else -> null
    }

    private fun long(node: Any?, name: String): Long? = when (node) {
        is JSONObject -> node.opt(name)?.toString()?.toLongOrNull()
            ?: node.keys().asSequence().firstNotNullOfOrNull { long(node.opt(it), name) }
        is JSONArray -> (0 until node.length()).firstNotNullOfOrNull { long(node.opt(it), name) }
        else -> null
    }
}
