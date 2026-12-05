package fr.digtube

import org.json.JSONObject
import java.text.Normalizer
import java.time.OffsetDateTime
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Réglages de l’algorithme de recommandation, modifiables dans Réglages.
 * Les poids vont de 0 (ignoré) à 100 (très important).
 */
data class Tuning(
    val channelLikes: Int = 70,
    val videoLikes: Int = 60,
    val follows: Int = 40,
    val keywords: Int = 50,
    val freshness: Int = 45,
    val discovery: Int = 20,
    /** Demi-vie d’un J’aime en jours. 0 = un J’aime garde toujours le même poids. */
    val memoryDays: Int = 90,
    val hideLiked: Boolean = false,
    val shortsInHome: Boolean = true
) {
    fun encode(): JSONObject = JSONObject()
        .put("channelLikes", channelLikes).put("videoLikes", videoLikes).put("follows", follows)
        .put("keywords", keywords).put("freshness", freshness).put("discovery", discovery)
        .put("memoryDays", memoryDays).put("hideLiked", hideLiked).put("shortsInHome", shortsInHome)

    companion object {
        val MEMORY_CHOICES = listOf(7, 30, 90, 365, 0)

        fun decode(text: String?): Tuning {
            val json = runCatching { JSONObject(text ?: return Tuning()) }.getOrNull() ?: return Tuning()
            val base = Tuning()
            fun weight(name: String, default: Int) = json.optInt(name, default).coerceIn(0, 100)
            return Tuning(
                weight("channelLikes", base.channelLikes), weight("videoLikes", base.videoLikes),
                weight("follows", base.follows), weight("keywords", base.keywords),
                weight("freshness", base.freshness), weight("discovery", base.discovery),
                json.optInt("memoryDays", base.memoryDays).takeIf { it in MEMORY_CHOICES } ?: base.memoryDays,
                json.optBoolean("hideLiked", base.hideLiked), json.optBoolean("shortsInHome", base.shortsInHome)
            )
        }
    }
}

/**
 * Algorithme maison, entièrement local : aucune donnée ne quitte le téléphone.
 *
 * Score d’une vidéo = affinité avec sa chaîne (chaîne aimée, vidéos aimées de la chaîne, chaîne suivie)
 * + proximité des mots du titre avec les titres aimés + bonus de fraîcheur.
 * Les J’aime anciens pèsent moins selon la demi-vie choisie. Une part « découverte » réserve
 * des places aux chaînes que tu ne connais pas encore.
 */
class Recommender(
    private val likedVideos: List<Video>,
    private val likedAt: Map<String, Long>,
    private val likedChannels: List<LikedChannel>,
    private val followed: Set<String>,
    val tuning: Tuning,
    private val now: Long = System.currentTimeMillis()
) {
    private val channelLove: Map<String, Double> = likedChannels.associate { it.id to decay(it.at) }
    private val videoLove: Map<String, Double> = likedVideos.filter { it.channelId.isNotBlank() }
        .groupBy(Video::channelId).mapValues { (_, videos) -> videos.sumOf { decay(likedAt[it.id] ?: 0) } }
    private val likedIds = likedVideos.map(Video::id).toSet()

    /** Mots qui reviennent dans ce que tu aimes, pondérés par l’ancienneté du J’aime (max = 1). */
    val interests: Map<String, Double> = run {
        val weights = mutableMapOf<String, Double>()
        likedVideos.forEach { video ->
            val weight = decay(likedAt[video.id] ?: 0)
            words(video.title).forEach { weights[it] = (weights[it] ?: 0.0) + weight }
        }
        likedChannels.forEach { channel ->
            words(channel.name).forEach { weights[it] = (weights[it] ?: 0.0) + .5 * decay(channel.at) }
        }
        val top = weights.values.maxOrNull() ?: return@run emptyMap()
        weights.filterValues { it > 0 }.mapValues { it.value / top }
    }

    fun topInterests(count: Int = 3): List<String> =
        interests.entries.sortedByDescending { it.value }.take(count).map { it.key }

    fun knows(channelId: String) = channelId in channelLove || channelId in videoLove || channelId in followed

    fun channelScore(channelId: String): Double {
        val liked = channelLove[channelId] ?: 0.0
        val videos = ((videoLove[channelId] ?: 0.0) / 3.0).coerceAtMost(1.0)
        val follow = if (channelId in followed) 1.0 else 0.0
        return (tuning.channelLikes * liked + tuning.videoLikes * videos + tuning.follows * follow) / 100.0
    }

    fun keywordScore(title: String): Double {
        if (interests.isEmpty()) return 0.0
        val tokens = words(title)
        if (tokens.isEmpty()) return 0.0
        return (tokens.sumOf { interests[it] ?: 0.0 } / sqrt(tokens.size.toDouble())).coerceAtMost(1.0)
    }

    fun score(video: Video): Double {
        val fresh = age(video.published)?.let { exp(-it / 10.0) } ?: 0.0
        return channelScore(video.channelId) +
            tuning.keywords / 100.0 * keywordScore(video.title) +
            tuning.freshness / 100.0 * fresh
    }

    /** Explication courte affichée sous une vidéo recommandée. */
    fun reason(video: Video): String? {
        val parts = listOf(
            "Chaîne que tu aimes" to tuning.channelLikes * (channelLove[video.channelId] ?: 0.0),
            "Tu as aimé ses vidéos" to tuning.videoLikes * ((videoLove[video.channelId] ?: 0.0) / 3.0).coerceAtMost(1.0),
            "Sujet qui te plaît" to tuning.keywords * keywordScore(video.title)
        ).filter { it.second > 5 }
        return parts.maxByOrNull { it.second }?.first
            ?: if (tuning.discovery > 0 && !knows(video.channelId)) "Découverte" else null
    }

    private fun mixed(video: Video): Double {
        val base = score(video)
        if (shuffleSeed == 0L) return base
        val noise = java.util.Random(video.id.hashCode().toLong() xor shuffleSeed).nextDouble()
        return base * (0.75 + 0.5 * noise)
    }

    fun rank(videos: List<Video>): List<Video> {
        val pool = videos.distinctBy(Video::id).filterNot { tuning.hideLiked && it.id in likedIds }
        val ranked = pool.sortedWith(compareByDescending<Video> { mixed(it) }.thenByDescending { it.published })
        if (tuning.discovery == 0) return ranked
        val (known, unknown) = ranked.partition { knows(it.channelId) }
        if (known.isEmpty() || unknown.isEmpty()) return ranked
        // Une place sur « every » revient à une chaîne inconnue (20 % → 1 sur 5).
        val every = (100.0 / tuning.discovery).toInt().coerceAtLeast(1)
        val result = ArrayList<Video>(ranked.size)
        val a = known.iterator()
        val b = unknown.iterator()
        var slot = 1
        while (a.hasNext() || b.hasNext()) {
            val discover = (slot % every == 0 && b.hasNext()) || !a.hasNext()
            result += if (discover) b.next() else a.next()
            slot++
        }
        return result
    }

    /** Classe des chaînes candidates (vues dans le fil, la recherche ou tes J’aime) que tu ne suis pas encore. */
    fun suggestChannels(candidates: List<Video>, extra: List<ChannelProfile> = emptyList()): List<Channel> {
        val excluded = followed + channelLove.keys
        val names = mutableMapOf<String, String>()
        val scores = mutableMapOf<String, Double>()
        fun add(id: String, name: String, value: Double) {
            if (!YouTubeLinks.isChannelId(id) || id in excluded) return
            if (name.isNotBlank()) names[id] = name
            scores[id] = (scores[id] ?: 0.0) + value
        }
        likedVideos.forEach { add(it.channelId, it.channel, 1.0 + tuning.videoLikes / 100.0) }
        candidates.forEach { add(it.channelId, it.channel, .1 + tuning.keywords / 100.0 * keywordScore(it.title)) }
        extra.forEach { add(it.id, it.name, .6 + tuning.keywords / 100.0 * keywordScore(it.name + " " + it.description)) }
        return scores.entries.sortedByDescending { it.value }.map { Channel(it.key, names[it.key] ?: it.key) }
    }

    private fun decay(at: Long): Double {
        val half = tuning.memoryDays
        if (half <= 0 || at <= 0) return 1.0
        val days = (now - at).coerceAtLeast(0) / 86_400_000.0
        return 0.5.pow(days / half)
    }

    private fun age(published: String): Double? = runCatching {
        (now - OffsetDateTime.parse(published).toInstant().toEpochMilli()).coerceAtLeast(0) / 86_400_000.0
    }.getOrNull()

    companion object {
        /** Change à chaque « tirer pour actualiser » : brasse légèrement le classement (stable entre deux affichages). */
        @Volatile var shuffleSeed = 0L

        private val STOP = setOf(
            "avec", "pour", "dans", "sans", "sur", "sous", "chez", "plus", "moins", "tout", "tous", "toute", "toutes",
            "cette", "votre", "notre", "leurs", "elle", "elles", "nous", "vous", "mais", "donc", "comme", "quand",
            "comment", "pourquoi", "fait", "faire", "suis", "sont", "etre", "avoir", "ceci", "cela", "voici", "enfin",
            "mon", "mes", "ton", "tes", "son", "ses", "une", "des", "les", "est", "pas", "qui", "que", "quoi", "tres",
            "this", "that", "with", "from", "your", "what", "have", "will", "just", "they", "them", "when", "best",
            "video", "videos", "shorts", "short", "episode", "partie", "part", "official", "officiel", "live",
            "nouvelle", "nouveau", "premiere", "first", "full", "vlog"
        )

        fun words(text: String): Set<String> {
            if (text.isBlank()) return emptySet()
            val plain = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
            return plain.split(Regex("[^a-z0-9]+")).filter { it.length >= 4 && it !in STOP && !it.all(Char::isDigit) }.toSet()
        }
    }
}
