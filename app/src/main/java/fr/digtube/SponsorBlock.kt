package fr.digtube

import org.json.JSONArray
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import kotlin.math.abs

/** Passage d’une vidéo signalé par la communauté SponsorBlock (en secondes). */
internal data class SkipSegment(val start: Double, val end: Double, val category: String, val videoDuration: Double = 0.0)

/**
 * SponsorBlock (sponsor.ajay.app) : base collaborative des passages sponsorisés des vidéos YouTube.
 * Données sous licence CC BY-NC-SA 4.0, citées dans Réglages → Lecture vidéo.
 *
 * Confidentialité : seuls les 4 premiers caractères de l’empreinte SHA-256 de l’identifiant sont envoyés ;
 * le serveur renvoie les passages de toutes les vidéos qui partagent ce préfixe et le tri se fait ici.
 */
internal object SponsorBlock {
    private const val HOST = "https://sponsor.ajay.app"
    val CATEGORIES = listOf("sponsor")

    fun hashPrefix(videoId: String): String = MessageDigest.getInstance("SHA-256")
        .digest(videoId.toByteArray()).joinToString("") { "%02x".format(it) }.take(4)

    fun url(videoId: String, categories: List<String> = CATEGORIES): String {
        fun encode(value: String) = URLEncoder.encode(value, "UTF-8")
        return "$HOST/api/skipSegments/${hashPrefix(videoId)}?categories=${encode(JSONArray(categories).toString())}" +
            "&actionTypes=${encode("[\"skip\"]")}"
    }

    /** Passages « à sauter » de [videoId] dans une réponse de l’API par préfixe, triés par début. */
    fun parse(body: String, videoId: String): List<SkipSegment> {
        val entries = JSONArray(body)
        val found = ArrayList<SkipSegment>()
        for (i in 0 until entries.length()) {
            val entry = entries.optJSONObject(i) ?: continue
            if (entry.optString("videoID") != videoId) continue
            val segments = entry.optJSONArray("segments") ?: continue
            for (j in 0 until segments.length()) {
                val item = segments.optJSONObject(j) ?: continue
                if (item.optString("actionType", "skip") != "skip") continue
                val bounds = item.optJSONArray("segment") ?: continue
                val start = bounds.optDouble(0, Double.NaN)
                val end = bounds.optDouble(1, Double.NaN)
                if (start.isNaN() || end.isNaN() || start < 0 || end - start < 1.0) continue
                found += SkipSegment(start, end, item.optString("category", "sponsor"), item.optDouble("videoDuration", 0.0))
            }
        }
        return found.sortedBy(SkipSegment::start)
    }

    /** Écarte les passages signalés sur une autre version de la vidéo (durée différente de plus de 5 s). */
    fun usable(segments: List<SkipSegment>, duration: Double): List<SkipSegment> = segments.filter {
        (it.videoDuration <= 0 || duration <= 0 || abs(it.videoDuration - duration) <= 5.0) &&
            (duration <= 0 || it.start < duration)
    }

    /**
     * Passage à sauter à [position], seulement si la lecture y est entrée en avançant normalement depuis [previous] :
     * un saut volontaire au milieu d’un passage (barre de lecture, « Revenir ») est respecté.
     */
    fun toSkip(segments: List<SkipSegment>, previous: Double, position: Double, ignored: Set<SkipSegment>): SkipSegment? =
        segments.firstOrNull { segment ->
            segment !in ignored && position >= segment.start && position < segment.end - 0.5 &&
                previous < segment.start + 1.5 && previous >= segment.start - 3.0
        }

    /** Appel réseau (hors fil principal) : liste vide si la vidéo n’a aucun passage signalé. */
    fun fetch(videoId: String): List<SkipSegment> {
        val connection = URL(url(videoId)).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 6_000
            connection.readTimeout = 6_000
            connection.setRequestProperty("User-Agent", "DigTube")
            val code = connection.responseCode
            if (code == 404) return emptyList()
            if (code !in 200..299) throw IOException("SponsorBlock : HTTP $code")
            return parse(connection.inputStream.bufferedReader().use { it.readText() }, videoId)
        } finally {
            connection.disconnect()
        }
    }
}
