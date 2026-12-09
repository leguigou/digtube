package fr.digtube

import android.util.LruCache
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.pow

/** Vidéo trouvée parmi les vidéos liées de ce que tu as aimé ou regardé, avec son score et sa raison. */
internal data class RelatedPick(val video: Video, val score: Double, val reason: String)

/**
 * Source « vidéos liées » : comme la colonne « À suivre » de YouTube, mais à partir de tes vidéos aimées et regardées.
 * 1. Graines : J’aime (poids 3), et les 12 dernières vidéos regardées (récence, part regardée, relectures).
 * 2. Tirage au sort pondéré de 8 graines parmi les 24 meilleures : chaque actualisation explore d’autres pistes.
 * 3. Pour chaque graine, ses vidéos liées rapportent poids / (1 + rang × 0,15) ; une vidéo liée à plusieurs
 *    graines cumule. La raison affichée vient de la graine qui a le plus contribué.
 */
internal object RelatedFeed {
    private val cache = LruCache<String, List<Video>>(120)

    fun remember(id: String, related: List<Video>) { if (related.isNotEmpty()) cache.put(id, related) }
    fun cached(id: String): List<Video>? = cache.get(id)

    private data class Seed(val video: Video, val weight: Double, val liked: Boolean)

    private fun seeds(library: Library, random: java.util.Random): List<Seed> {
        val all = HashMap<String, Seed>()
        fun add(seed: Seed) {
            val old = all[seed.video.id]
            if (old == null || seed.weight > old.weight) all[seed.video.id] = seed.copy(liked = seed.liked || old?.liked == true)
        }
        library.liked().filterNot(Video::explicitShort).take(40).forEachIndexed { index, video ->
            add(Seed(video, 3.0 * .97.pow(index), liked = true))
        }
        library.watched().filterNot { it.short || it.video.explicitShort }.sortedByDescending { it.at }.take(12)
            .forEachIndexed { rank, entry ->
                if (entry.engagement <= 0.0 && entry.count <= 1) return@forEachIndexed
                val weight = .9.pow(rank) * (.6 + entry.engagement) * (1 + .2 * (entry.count - 1).coerceIn(0, 3))
                add(Seed(entry.video, weight, liked = false))
            }
        // Tirage pondéré (Efraimidis-Spirakis) : clé = hasard^(1/poids), on garde les 8 plus grandes.
        return all.values.sortedByDescending { it.weight }.take(24)
            .sortedByDescending { random.nextDouble().pow(1.0 / it.weight.coerceAtLeast(.01)) }.take(8)
    }

    /**
     * Appel réseau : à lancer hors du fil principal. Les graines déjà lues viennent du cache ; au plus 3 pages
     * nouvelles par actualisation (2 à la fois), aucune si YouTube vient de demander une vérification anti-robot.
     */
    fun build(library: Library, round: Long, hidden: Set<String>): List<RelatedPick> {
        val random = java.util.Random(round)
        val drawn = seeds(library, random)
        val budget = if (YouTubeGuard.blocked) 0 else 3
        val (known, unknown) = drawn.partition { cached(it.video.id) != null }
        val picked = known + unknown.take(budget)
        if (picked.isEmpty()) return emptyList()
        val pool = Executors.newFixedThreadPool(2)
        val lists = try {
            pool.invokeAll(picked.map { seed ->
                Callable { seed to (cached(seed.video.id) ?: runCatching { Extraction.related(seed.video.id) }.getOrDefault(emptyList())
                    .also { remember(seed.video.id, it) }) }
            }, 60, TimeUnit.SECONDS).mapNotNull { runCatching { it.get() }.getOrNull() }
        } finally {
            pool.shutdownNow()
        }
        val watched = library.watched().mapTo(HashSet()) { it.video.id }
        val excluded = watched + library.dislikedIds() + library.liked().map(Video::id) + picked.map { it.video.id }
        val profile = library.recommender()
        val scores = HashMap<String, Double>()
        val hits = HashMap<String, Int>()
        val best = HashMap<String, Pair<Double, Seed>>()
        val videos = HashMap<String, Video>()
        lists.forEach { (seed, related) ->
            related.forEachIndexed { rank, video ->
                val short = video.explicitShort || (video.seconds ?: 0) in 1..60
                if (video.id in excluded || short || video.channelId in hidden) return@forEachIndexed
                val points = seed.weight / (1 + rank * .15)
                scores[video.id] = (scores[video.id] ?: 0.0) + points
                hits[video.id] = (hits[video.id] ?: 0) + 1
                videos.putIfAbsent(video.id, video)
                if (points > (best[video.id]?.first ?: 0.0)) best[video.id] = points to seed
            }
        }
        // Filtre selon ton profil : une vidéo liée à 3 de tes vidéos ou plus passe quand même (signal fort).
        return scores.entries.filter { (id, _) -> (hits[id] ?: 0) >= 3 || profile.relevant(videos.getValue(id)) }
            .sortedByDescending { it.value }.take(60).map { (id, score) ->
            val seed = best.getValue(id).second
            val title = seed.video.title.ifBlank { "une vidéo" }.let { if (it.length > 50) it.take(49) + "…" else it }
            RelatedPick(videos.getValue(id), score, if (seed.liked) "Parce que tu as aimé « $title »" else "Parce que tu as regardé « $title »")
        }
    }
}
