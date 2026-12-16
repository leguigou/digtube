package fr.digtube

/** Entrées figées avant le calcul. Aucune vue Android ne participe au classement. */
internal data class HomeRanking(
    val recommender: Recommender, val watchedIds: Set<String>, val seen: Map<String, Int>,
    val shortLimit: Long, val vertical: Set<String>, val saved: List<Video>, val unavailable: Set<String>,
    val source: List<Video>, val discovery: List<Video>, val feedExtra: List<Video>, val related: List<RelatedPick>,
    val feedHead: List<String>, val followed: Set<String>, val recentShortExposures: Set<String>
) {
    fun compute(): RankedHome {
        // Vidéos très courtes (≤ 60 s) ou marquées #shorts : ce sont des Shorts, rangés avec les Shorts et pas en grande carte.
        // Vidéo verticale déjà repérée et de 3 min au plus : c’est un Short même si YouTube ne le signale pas.
        fun likelyShort(video: Video) = (video.seconds?.let { it in 1L..shortLimit } ?: false) ||
            (video.id in vertical && (video.seconds ?: 0L) <= 180) ||
            video.title.contains("#short", ignoreCase = true)
        fun classify(list: List<Video>) = list.map { if (!it.explicitShort && likelyShort(it)) it.copy(explicitShort = true) else it }
        val videos = classify(source)
        val all = videos + classify(discovery) + classify(feedExtra)
        val shortIds = all.filter(Video::explicitShort).mapTo(HashSet(), Video::id)
        saved.mapTo(shortIds, Video::id)
        val topRelated = related.maxOfOrNull { it.score } ?: 1.0
        val relatedBoost = related.associate { it.video.id to it.score / topRelated }
        val relatedReasons = related.associate { it.video.id to it.reason }
        val pool = (videos + discovery + related.map { it.video }).filterNot { it.id in shortIds }
        val ranked = recommender.rank(pool.sortedByDescending(Video::published), boost = relatedBoost).withIndex()
            .sortedBy { (index, video) -> index + 3 * (seen[video.id] ?: 0).coerceIn(0, 3) }
            .map { it.value }
        fun isFresh(video: Video) = video.id !in watchedIds && (seen[video.id] ?: 0) < 3
        val (fresh, stale) = ranked.partition(::isFresh)
        // Pas assez de nouveautés : on garde les vidéos déjà proposées (pas celles déjà vues) dans le fil principal.
        val (keep, later) = if (fresh.size >= 8) fresh to stale else
            (fresh + stale.filterNot { it.id in watchedIds }) to stale.filter { it.id in watchedIds }
        val known = keep.map(Video::id).toHashSet()
        val stream = ArrayList(keep)
        recommender.rank(feedExtra.filterNot { it.id in shortIds }).forEach { if (known.add(it.id)) stream += it }
        // Le tri par affichages déjà vus peut regrouper une chaîne : on les espace une dernière fois.
        spreadChannels(stream.toList()).let { stream.clear(); stream.addAll(it) }
        var newHead = feedHead
        val pinned = feedHead.mapNotNull { id -> stream.firstOrNull { it.id == id } }
        if (pinned.isNotEmpty()) {
            stream.removeAll(pinned.toSet())
            stream.addAll(0, pinned)
        } else {
            // Tête du fil : uniquement des chaînes que tu suis (pas de découverte ni de vidéo liée en premier).
            // Ces cartes restent ensuite en place pendant que le reste du fil finit de charger.
            val head = stream.filter { it.channelId in followed }.take(6).ifEmpty { stream.take(6) }
            stream.removeAll(head.toSet())
            stream.addAll(0, head)
            newHead = head.map(Video::id)
        }
        val clips = rotateShorts(rankSavedShorts(recommender, all, saved, unavailable), watchedIds, seen, recentShortExposures).toMutableList()
        val rediscovery = if (stream.size > 7) recommender.rediscover(known + shortIds + vertical)?.takeUnless(::likelyShort)
            else null
        rediscovery?.let { known.add(it.id) }
        return RankedHome(recommender, watchedIds, seen, shortIds, known, stream, later, clips, rediscovery, relatedReasons, newHead)
    }
}

internal data class RankedHome(
    val recommender: Recommender, val watchedIds: Set<String>, val seen: Map<String, Int>,
    val shortIds: MutableSet<String>, val known: MutableSet<String>, val stream: MutableList<Video>,
    val later: List<Video>, val clips: MutableList<Video>, val rediscovery: Video?,
    val relatedReasons: Map<String, String>, val headIds: List<String>
)

internal fun rankSavedShorts(rec: Recommender, videos: List<Video>, saved: List<Video>, unavailable: Set<String>): List<Video> {
    val savedIds = saved.mapTo(HashSet(), Video::id)
    return rec.rank((videos.filter(Video::explicitShort) + saved).filterNot { it.id in unavailable }) { it.id !in savedIds }
}
