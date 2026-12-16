package fr.digtube

/** Durées en millisecondes. Le Short en cours est prioritaire, même sur Wi-Fi. */
internal fun shortBufferTarget(buffered: Long, remaining: Long, metered: Boolean, saver: Boolean, rapid: Boolean = false): Int {
    if (remaining <= 0 || buffered <= 0 || metered && saver) return 0
    val safe = if (metered) 3_000L else if (rapid) 750L else 1_000L
    if (buffered < minOf(safe, remaining)) return 0
    return when {
        rapid -> 750
        metered -> 1_000
        buffered >= 5_000 || buffered >= remaining -> 3_500
        else -> 2_000
    }
}

internal fun canWarmSecond(metered: Boolean, rapid: Boolean, buffered: Long, remaining: Long) =
    !metered && !rapid && remaining > 1_000 && buffered >= minOf(remaining, 5_000L)

internal fun upcomingShorts(queue: List<Video>, index: Int, current: String, removed: Set<String>,
                            hidden: Set<String>, disliked: Set<String>): List<String> =
    queue.subList((index + 1).coerceIn(0, queue.size), queue.size).asSequence()
        .filter { it.id != current && it.id !in removed && it.id !in disliked && it.channelId !in hidden &&
            YouTubeLinks.isVideoId(it.id) }
        .map { it.id }.distinct().take(5).toList()

/** Aucun flux vidéo dans ce cache. Fiches consommées une seule fois. */
internal class WarmSlots<T>(private val capacity: Int = 2, private val clock: () -> Long) {
    private val slots = linkedMapOf<String, Pair<Long, T>>()
    @Synchronized fun put(id: String, data: T) {
        slots.remove(id)
        val now = clock()
        slots.entries.removeAll { now - it.value.first !in 0..45_000 }
        slots[id] = now to data
        if (slots.size > capacity) slots.remove(slots.keys.first())
    }
    @Synchronized fun take(id: String): T? =
        slots.remove(id)?.takeIf { clock() - it.first in 0..45_000 }?.second
    @Synchronized fun clear() = slots.clear()
}
