package fr.digtube

import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.StreamExtractor
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** Le service YouTube de NewPipe 0.27.1 ramène la préférence globale à en-GB.
 * Seul cet extracteur vidéo doit demander les métadonnées localisées à YouTube. */
internal fun frenchVideoExtractor(url: String): StreamExtractor =
    ServiceList.YouTube.getStreamExtractor(url).apply { forceLocalization(Localization("fr")) }

// Les dates relatives des suggestions en français ne sont pas reconnues par NewPipe 0.27.1.
private val frenchAge = Regex("""il y a (\d+) *(s|sec|secondes?|min|minutes?|h|heures?|j|jours?|sem|semaines?|m|mois|ans?)\.?""")

internal fun frenchUploadDate(value: String?, now: OffsetDateTime = OffsetDateTime.now(ZoneOffset.UTC)): OffsetDateTime? {
    val text = value?.replace('\u00a0', ' ')?.replace('\u202f', ' ')?.trim()?.lowercase() ?: return null
    val match = frenchAge.matchEntire(text) ?: return null
    val n = match.groupValues[1].toLongOrNull() ?: return null
    val date = runCatching {
        when (match.groupValues[2]) {
            "s", "sec", "seconde", "secondes" -> now.minusSeconds(n)
            "min", "minute", "minutes" -> now.minusMinutes(n)
            "h", "heure", "heures" -> now.minusHours(n)
            "j", "jour", "jours" -> now.minusDays(n)
            "sem", "semaine", "semaines" -> now.minusWeeks(n)
            "m", "mois" -> now.minusMonths(n)
            "an", "ans" -> now.minusYears(n)
            else -> null
        }
    }.getOrNull()
    return date?.takeIf { it.year >= 2005 }
}
