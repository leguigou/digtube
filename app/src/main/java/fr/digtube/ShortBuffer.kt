package fr.digtube

/** Durées en millisecondes. Le Short en cours est prioritaire, même sur Wi-Fi. */
internal fun shortBufferTarget(buffered: Long, remaining: Long, metered: Boolean, saver: Boolean): Int {
    if (remaining <= 0 || buffered <= 0 || metered && saver) return 0
    val safe = if (metered) 3_000L else 1_500L
    if (buffered < minOf(safe, remaining)) return 0
    return when {
        metered -> 1_000
        buffered >= 5_000 || buffered >= remaining -> 3_500
        else -> 2_000
    }
}
