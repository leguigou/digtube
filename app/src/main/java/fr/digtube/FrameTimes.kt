package fr.digtube

/** Horodatages présentés par le décodeur, en microsecondes. */
internal class FrameTimes {
    private val recent = LinkedHashSet<Long>()
    @Volatile var latest: Long = -1
        private set

    @Synchronized
    fun observe(us: Long) {
        if (us < 0) return
        latest = us
        if (!recent.add(us)) {
            recent.remove(us)
            recent.add(us)
        }
        if (recent.size > 240) recent.remove(recent.first())
    }

    /** La milliseconde suivante vise une position strictement après l’image courante. */
    fun afterMs(us: Long): Long = us / 1_000 + 1

    @Synchronized
    fun previous(us: Long, frameIntervalUs: Long): Long? =
        recent.asSequence().filter { it < us && us - it <= frameIntervalUs * 5 / 2 }.maxOrNull()

    /** Un trou dans le cache de bitmaps ne doit pas faire sauter un horodatage connu. */
    @Synchronized
    fun next(us: Long, frameIntervalUs: Long): Long? =
        recent.asSequence().filter { it > us && it - us <= frameIntervalUs * 3 / 2 }.minOrNull()

    /** Pendant le préchargement, le cache affiché prime sur la position du décodeur. */
    fun visibleUs(overlayUs: Long?, settledUs: Long, seeking: Boolean): Long? =
        overlayUs ?: latest.takeIf { it >= 0 && !seeking && it == settledUs }

    /** Même image après recul : élargir progressivement, sans doubler la distance à chaque essai. */
    fun earlierMs(originUs: Long, targetMs: Long, intervalUs: Long, attempt: Int): Long? {
        if (targetMs <= 0 || attempt >= 3) return null
        val margin = maxOf(1L, intervalUs / 4_000)
        val floor = atMs(originUs - 2 * intervalUs)
        return maxOf(floor, targetMs - margin).takeIf { it < targetMs }
    }

    fun matchesTarget(us: Long, ms: Long, originUs: Long, direction: Int): Boolean =
        us >= 0 && atMs(us) == ms && when {
            direction < 0 -> us < originUs
            direction > 0 -> us > originUs
            else -> originUs >= 0 && kotlin.math.abs(originUs - us) <= 1_000
        }

    fun atMs(us: Long): Long = us.coerceAtLeast(0) / 1_000
}
