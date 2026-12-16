package fr.digtube

/** Durées en millisecondes. Le Short en cours est prioritaire, même sur Wi-Fi. */
internal fun shortBufferTarget(buffered: Long, remaining: Long, metered: Boolean, saver: Boolean, rapid: Boolean = false): Int {
    if (remaining <= 0 || buffered <= 0 || metered && saver) return 0
    val safe = if (metered) 3_000L else 1_500L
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

/** Aucun flux vidéo dans ce cache. Deux fiches au plus, consommées une seule fois. */
internal class WarmSlots<T>(private val clock: () -> Long) {
    private val slots = linkedMapOf<String, Pair<Long, T>>()
    @Synchronized fun put(id: String, data: T) {
        slots.remove(id)
        slots[id] = clock() to data
        if (slots.size > 2) slots.remove(slots.keys.first())
    }
    @Synchronized fun take(id: String): T? =
        slots.remove(id)?.takeIf { clock() - it.first in 0..45_000 }?.second
    @Synchronized fun clear() = slots.clear()
}
