package fr.digtube

import org.json.JSONObject
import org.schabi.newpipe.extractor.exceptions.AccountTerminatedException
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.PrivateContentException

/** NewPipe ne conserve pas toujours le sous-motif du refus dans son exception.
 * Ne le rattacher qu'à la requête du même identifiant et du même fil d'exécution. */
internal class RemovalCheck(private val id: String) {
    private var removed = false

    fun inspect(request: ByteArray?, body: String?) {
        if (request == null || body == null || !body.contains("playerErrorMessageRenderer")) return
        runCatching {
            if (JSONObject(request.toString(Charsets.UTF_8)).optString("videoId") != id) return
            val response = JSONObject(body)
            val actual = response.optJSONObject("videoDetails")?.optString("videoId")
            if (!actual.isNullOrEmpty() && actual != id) return
            val status = response.getJSONObject("playabilityStatus")
            if (status.optString("status") !in setOf("ERROR", "UNPLAYABLE")) return
            val renderer = status.getJSONObject("errorScreen").getJSONObject("playerErrorMessageRenderer")
            for (key in listOf("reason", "subreason")) {
                val field = renderer.optJSONObject(key) ?: continue
                val runs = field.optJSONArray("runs")
                val text = if (runs == null) field.optString("simpleText")
                    else (0 until runs.length()).joinToString("") { runs.getJSONObject(it).optString("text") }
                if (explicitRemoval(text)) removed = true
            }
        }
    }

    fun confirmed(error: Throwable): Boolean {
        if (error is PrivateContentException || error is AccountTerminatedException) return true
        if (error.javaClass != ContentNotAvailableException::class.java || error.cause != null) return false
        val reason = error.message.orEmpty().substringAfter(": \"").removeSuffix("\"")
        return removed || explicitRemoval(reason)
    }

    private fun explicitRemoval(reason: String): Boolean {
        val text = reason.trim().lowercase().replace('’', '\'')
        return listOf("this video has been removed", "this video was removed", "this video has been deleted",
            "cette vidéo a été supprimée", "cette vidéo a été retirée", "l'utilisateur a supprimé cette vidéo")
            .any { text == it || text.startsWith("$it ") || text == "$it." }
    }
}

internal class RemovedVideo(cause: Throwable) : Exception("Vidéo supprimée ou privée.", cause)

internal fun adjacentShort(queue: List<Video>, index: Int, delta: Int, unavailable: Set<String>,
                           eligible: (Video) -> Boolean = { true }): Int {
    require(delta == 1 || delta == -1)
    var next = index + delta
    while (next in queue.indices) {
        val video = queue[next]
        if (video.id !in unavailable && eligible(video)) break
        next += delta
    }
    return next
}
