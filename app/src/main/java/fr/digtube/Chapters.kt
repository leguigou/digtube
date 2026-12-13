package fr.digtube

/** Chapitre d’une vidéo : début (secondes), titre et miniature éventuelle. */
internal data class Chapter(val start: Double, val title: String, val thumbnail: String? = null)

/**
 * Chapitres écrits dans une description (« 00:00 Intro », « 1:02:03 - Fin »…), avec les règles de YouTube :
 * au moins 3 horodatages, le premier à 0:00, dans l’ordre croissant. Sinon, aucune liste.
 */
internal object Chapters {
    private val stamp = Regex("(?<![\\d:])(?:(\\d{1,2}):)?(\\d{1,2}):(\\d{2})(?![\\d:])")
    private val leading = "-–—:|·•.)]>".toSet()
    private val trailing = "-–—:|·•(".toSet()

    fun fromDescription(raw: String): List<Chapter> {
        if (raw.isBlank()) return emptyList()
        val chapters = plain(raw).lines().mapNotNull { line ->
            val match = stamp.find(line) ?: return@mapNotNull null
            val (hours, minutes, seconds) = match.destructured
            if (seconds.toInt() > 59 || (hours.isNotEmpty() && minutes.toInt() > 59)) return@mapNotNull null
            val start = (hours.toIntOrNull() ?: 0) * 3600.0 + minutes.toInt() * 60 + seconds.toInt()
            val title = (line.substring(0, match.range.first) + " " + line.substring(match.range.last + 1))
                .trimStart { it.isWhitespace() || it in leading }.trimEnd { it.isWhitespace() || it in trailing }
            Chapter(start, title.ifBlank { clock(start) })
        }
        if (chapters.size < 3 || chapters.first().start != 0.0) return emptyList()
        if (chapters.zipWithNext().any { (a, b) -> b.start <= a.start }) return emptyList()
        return chapters
    }

    /** Index du chapitre en cours à [position] (secondes). */
    fun indexAt(chapters: List<Chapter>, position: Double): Int =
        chapters.indexOfLast { it.start <= position + 0.25 }.coerceAtLeast(0)

    fun clock(seconds: Double): String {
        val total = seconds.toLong()
        val h = total / 3600
        val m = total % 3600 / 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    /** Description HTML de YouTube ramenée à du texte, une ligne par paragraphe. */
    private fun plain(raw: String): String = raw
        .replace(Regex("(?i)<br\\s*/?>|</p>|</div>"), "\n")
        .replace(Regex("<[^>]+>"), "")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&#39;", "'")
}
