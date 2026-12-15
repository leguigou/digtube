package fr.digtube

/**
 * Chapitre d’une vidéo : début (secondes), titre, miniature éventuelle et, à défaut d’une vraie miniature,
 * l’image du début du chapitre prise dans les planches d’aperçu ([frame]).
 */
internal data class Chapter(val start: Double, val title: String, val thumbnail: String? = null,
                            val frame: ChapterFrame? = null)

/** Image prise dans une planche d’aperçu : adresse de la planche et rectangle de l’image (en pixels). */
internal data class ChapterFrame(val url: String, val left: Int, val top: Int, val width: Int, val height: Int)

/**
 * Planches d’aperçu de YouTube (« storyboards ») : les petites images qui défilent quand on fait glisser la barre
 * de lecture. Chaque planche est une grille de [columns] × [rows] images, une toutes les [durationPerFrame] ms.
 */
internal data class Storyboard(val urls: List<String>, val frameWidth: Int, val frameHeight: Int, val totalCount: Int,
                               val durationPerFrame: Int, val columns: Int, val rows: Int) {
    val usable get() = urls.isNotEmpty() && frameWidth > 0 && frameHeight > 0 && totalCount > 0 &&
        durationPerFrame > 0 && columns > 0 && rows > 0

    /** Image montrée à [seconds] (la dernière si on dépasse la fin), ou null si la planche manque. */
    fun frameAt(seconds: Double): ChapterFrame? {
        if (!usable) return null
        val index = (seconds.coerceAtLeast(0.0) * 1000 / durationPerFrame).toLong().coerceIn(0L, totalCount - 1L).toInt()
        val perPage = columns * rows
        val url = urls.getOrNull(index / perPage) ?: return null
        val cell = index % perPage
        return ChapterFrame(url, cell % columns * frameWidth, cell / columns * frameHeight, frameWidth, frameHeight)
    }
}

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

    /**
     * Image de chaque chapitre tirée des planches d’aperçu quand YouTube ne donne pas de vraies miniatures (souvent,
     * toutes les « miniatures » de chapitres sont celle de la vidéo). L’image est prise un peu après le début du
     * chapitre (2 s au plus, la moitié du chapitre s’il est très court) pour éviter un fondu ou un écran noir.
     * Les planches les plus grandes sont choisies (images les plus nettes).
     */
    fun withFrames(chapters: List<Chapter>, storyboards: List<Storyboard>, duration: Double?): List<Chapter> {
        if (chapters.size < 2) return chapters
        val real = chapters.mapNotNull { it.thumbnail?.takeIf(String::isNotBlank) }.toSet().size > 1
        if (real) return chapters
        val board = storyboards.filter { it.usable }.maxByOrNull { it.frameWidth } ?: return chapters
        return chapters.mapIndexed { index, chapter ->
            val end = chapters.getOrNull(index + 1)?.start ?: duration?.takeIf { it > chapter.start }
            val offset = if (end == null) 2.0 else minOf(2.0, (end - chapter.start) / 2)
            chapter.copy(frame = board.frameAt(chapter.start + offset))
        }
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
