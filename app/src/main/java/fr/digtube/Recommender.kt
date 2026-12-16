package fr.digtube

import org.json.JSONObject
import java.text.Normalizer
import java.time.OffsetDateTime
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sqrt

internal data class ChannelSuggestion(val channel: Channel, val reason: ChannelSuggestionReason)

internal enum class ChannelSuggestionReason(val label: String) {
    WATCHED("D’après ton historique"),
    LIKED("Tu as aimé ses vidéos"),
    RELATED("Proche de tes sujets"),
    DISCOVERY("Découverte DigTube"),
    YOUTUBE("Trouvée sur YouTube")
}

private fun channelKey(video: Video) = video.channelId.ifBlank { video.channel.ifBlank { video.id } }

/**
 * Espace les chaînes : entre deux vidéos d’une même chaîne, au moins [gap] vidéos d’autres chaînes quand c’est possible.
 * On garde l’ordre des goûts, en allant chercher au plus [window] places plus loin la première vidéo d’une autre chaîne.
 * [before] donne la fin de la liste déjà affichée, pour enchaîner sans répétition lors du défilement infini.
 */
internal fun spreadChannels(videos: List<Video>, gap: Int = 3, before: List<Video> = emptyList(), window: Int = 40): List<Video> {
    if (videos.size < 2) return videos
    val pending = videos.toMutableList()
    val recent = ArrayDeque(before.takeLast(gap).map(::channelKey))
    val result = ArrayList<Video>(videos.size)
    while (pending.isNotEmpty()) {
        val limit = minOf(window, pending.size)
        val pick = (0 until limit).firstOrNull { channelKey(pending[it]) !in recent } ?: 0
        val video = pending.removeAt(pick)
        result += video
        recent.addLast(channelKey(video))
        while (recent.size > gap) recent.removeFirst()
    }
    return result
}

/** Garde le classement des goûts à égalité et fait passer chaque créateur avant ses répétitions. */
internal fun rotateShorts(ranked: List<Video>, watched: Set<String>, impressions: Map<String, Int>,
                          recent: Set<String> = emptySet()): List<Video> {
    val appearances = HashMap<Pair<Boolean, String>, Int>()
    return ranked.sortedWith(compareBy<Video> { it.id in recent }.thenBy { impressions[it.id] ?: 0 }).map { video ->
        val seen = video.id in watched
        val channel = video.channelId.ifBlank { video.channel.ifBlank { video.id } }
        val round = appearances.merge(seen to channel, 1, Int::plus) ?: 1
        Triple(video, seen, round)
    }.sortedWith(compareBy<Triple<Video, Boolean, Int>> { it.second }.thenBy { it.third })
        .map { it.first }
}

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
    val shortsInHome: Boolean = true,
    /** Force du signal négatif des sujets marqués « Pas pour moi ». */
    val dislikes: Int = 60,
    /** Poids de l’historique de visionnage (chaînes souvent regardées, sujets des vidéos vues). */
    val history: Int = 30,
    val inlinePreviews: Boolean = true,
    /** Poids des vidéos liées à ce que tu as aimé ou regardé (0 = ne pas les chercher). */
    val related: Int = 60,
    /** Sévérité du filtre des chaînes inconnues proposées par YouTube (0 = aucun filtre). */
    val relevance: Int = 40
) {
    fun encode(): JSONObject = JSONObject()
        .put("channelLikes", channelLikes).put("videoLikes", videoLikes).put("follows", follows)
        .put("keywords", keywords).put("freshness", freshness).put("discovery", discovery)
        .put("memoryDays", memoryDays).put("hideLiked", hideLiked).put("shortsInHome", shortsInHome)
        .put("dislikes", dislikes).put("history", history).put("inlinePreviews", inlinePreviews).put("related", related)
        .put("relevance", relevance)

    companion object {
        val MEMORY_CHOICES = listOf(7, 30, 90, 365, 0)

        fun decode(text: String?): Tuning {
            val json = runCatching { JSONObject(text ?: return Tuning()) }.getOrNull() ?: return Tuning()
            val base = Tuning()
            fun weight(name: String, default: Int) = json.optInt(name, default).coerceIn(0, 100)
            return Tuning(
                channelLikes = weight("channelLikes", base.channelLikes), videoLikes = weight("videoLikes", base.videoLikes),
                follows = weight("follows", base.follows), keywords = weight("keywords", base.keywords),
                freshness = weight("freshness", base.freshness), discovery = weight("discovery", base.discovery),
                memoryDays = json.optInt("memoryDays", base.memoryDays).takeIf { it in MEMORY_CHOICES } ?: base.memoryDays,
                hideLiked = json.optBoolean("hideLiked", base.hideLiked), shortsInHome = json.optBoolean("shortsInHome", base.shortsInHome),
                dislikes = weight("dislikes", base.dislikes), history = weight("history", base.history),
                inlinePreviews = json.optBoolean("inlinePreviews", base.inlinePreviews),
                related = weight("related", base.related),
                relevance = weight("relevance", base.relevance)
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
    private val disliked: List<Pair<Video, Long>> = emptyList(),
    private val watched: List<Watched> = emptyList(),
    private val now: Long = System.currentTimeMillis(),
    /** Chaînes masquées par l’utilisateur : jamais proposées. */
    private val hidden: Set<String> = emptySet()
) {
    private val dislikedIds = disliked.map { it.first.id }.toSet()
    private val watchedIds = watched.map { it.video.id }.toSet()

    /**
     * Attachement à une chaîne : nombre de JOURS différents où tu l’as regardée (pas le nombre de lectures).
     * Une chaîne enchaînée un seul soir pèse moins qu’une chaîne qui revient au fil des semaines.
     * Les passages rapides ne comptent pas ; l’ancienneté du dernier visionnage atténue le tout.
     */
    private val watchLove: Map<String, Double> = watched
        .filter { it.video.channelId.isNotBlank() && it.video.id !in dislikedIds && interest(it) > 0 }
        .groupBy { it.video.channelId }
        .mapValues { (_, list) ->
            val days = list.flatMap { listOf(it.first, it.at, it.capturedAt) }.filter { it > 0 }.mapTo(HashSet()) { it / 86_400_000 }.size
            val depth = list.maxOf { interest(it) }.coerceIn(.3, 1.0)
            (.35 * kotlin.math.log2(1.0 + days) * depth * decay(list.maxOf { it.at })).coerceIn(0.0, 1.0)
        }

    /**
     * Captures d’écran : elles disent surtout que la VIDÉO t’intéresse (voir [interest]) et, plus légèrement, sa
     * chaîne. Une capture seule ne suffit pas à faire « connaître » une chaîne (0,2) ; 3 captures donnent 0,4,
     * 7 captures 0,6. L’ancienneté de la dernière capture atténue le tout.
     */
    private val captureLove: Map<String, Double> = watched
        .filter { it.captures > 0 && it.video.channelId.isNotBlank() && it.video.id !in dislikedIds }
        .groupBy { it.video.channelId }
        .mapValues { (_, list) ->
            val last = list.maxOf { it.capturedAt.takeIf { at -> at > 0 } ?: it.at }
            (.2 * kotlin.math.log2(1.0 + list.sumOf { it.captures }) * decay(last)).coerceIn(0.0, 1.0)
        }

    /** Attachement à une chaîne venu de l’historique : visionnages et captures, au plus 1. */
    private fun seenLove(channelId: String) =
        ((watchLove[channelId] ?: 0.0) + (captureLove[channelId] ?: 0.0)).coerceAtMost(1.0)

    private val skimmedTopics: Map<String, Double> by lazy {
        val evidence = mutableMapOf<String, Pair<Int, Double>>()
        watched.asSequence().filter { it.short && it.quickSkips >= .6 && it.captures == 0 && it.video.id !in likedIds }.forEach { entry ->
            words(entry.video.title).forEach { word ->
                val (examples, weight) = evidence[word] ?: (0 to 0.0)
                evidence[word] = (examples + 1) to (weight + decay(entry.at) * entry.quickSkips)
            }
        }
        evidence.filterValues { it.first >= 2 }.mapValues { (_, value) -> (value.second / 3).coerceAtMost(1.0) }
    }

    private fun skimPenalty(video: Video, tokens: Set<String>): Double {
        if (!video.explicitShort || tuning.history == 0) return 0.0
        if (tokens.isEmpty()) return 0.0
        val skipped = tokens.sumOf { skimmedTopics[it] ?: 0.0 }
        val liked = tokens.sumOf { interests[it] ?: 0.0 }
        return .35 * tuning.history / 100.0 * ((skipped - liked) / sqrt(tokens.size.toDouble())).coerceIn(0.0, 1.0)
    }

    private data class DislikedTitle(val words: Set<String>, val strength: Double)

    private val dislikedTitles by lazy { disliked.map { (video, at) -> DislikedTitle(words(video.title), decay(at)) } }

    private val dislikedTitlesByWord: Map<String, List<Int>> by lazy {
        buildMap<String, MutableList<Int>> {
            dislikedTitles.forEachIndexed { index, title ->
                title.words.forEach { word -> getOrPut(word) { mutableListOf() }.add(index) }
            }
        }
    }
    private val channelLove: Map<String, Double> = likedChannels.associate { it.id to decay(it.at) }
    private val videoLove: Map<String, Double> = likedVideos.filter { it.channelId.isNotBlank() }
        .groupBy(Video::channelId).mapValues { (_, videos) -> videos.sumOf { decay(likedAt[it.id] ?: 0) } }
    private val likedIds = likedVideos.map(Video::id).toSet()

    // Deux jours de contexte local, avec une demi-vie de 12 h. Une relecture
    // compte seulement si le visionnage était engagé.
    private val currentTopics = buildMap<String, Double> {
        if (tuning.history == 0) return@buildMap
        watched.asSequence().filter { now - it.at in 0L..172_800_000L && interest(it) >= .5 &&
            it.quickSkips < .5 && it.video.id !in dislikedIds && it.video.channelId !in hidden }
            .sortedByDescending { it.at }.take(30).forEach { entry ->
                val weight = interest(entry) * exp(-.693147 * (now - entry.at) / 43_200_000.0) *
                    (1 + .15 * (entry.count - 1).coerceIn(0, 3))
                words(entry.video.title).forEach { put(it, ((get(it) ?: 0.0) + weight).coerceAtMost(2.0)) }
            }
    }

    private fun currentInterest(tokens: Set<String>): Double {
        if (currentTopics.isEmpty()) return 0.0
        return (tokens.sumOf { currentTopics[it] ?: 0.0 } / sqrt(tokens.size.coerceAtLeast(1).toDouble()))
            .coerceAtMost(1.5) * tuning.history / 100.0 * .55
    }

    /** Un seul ancien favori par session, hors contenus masqués ou revus récemment. */
    fun rediscover(exclude: Set<String>): Video? {
        if (tuning.hideLiked || tuning.history == 0) return null
        val recent = watched.filter { now - it.at < 60L * 86_400_000 }.mapTo(HashSet()) { it.video.id }
        return likedVideos.asSequence().filter {
            !it.explicitShort && it.id !in recent && it.id !in exclude && it.id !in dislikedIds &&
                it.channelId !in hidden && (likedAt[it.id] ?: 0L) in 1..(now - 90L * 86_400_000)
        }.maxByOrNull { java.util.Random(shuffleSeed xor it.id.hashCode().toLong()).nextDouble() }
    }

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
        // Les vidéos regardées comptent aussi, plus légèrement, selon le poids « Historique ».
        val seen = tuning.history / 100.0 * .4
        if (seen > 0) watched.filterNot { it.video.id in dislikedIds }.forEach { entry ->
            val weight = seen * decay(maxOf(entry.at, entry.capturedAt)) * interest(entry)
            words(entry.video.title).forEach { weights[it] = (weights[it] ?: 0.0) + weight }
        }
        currentTopics.forEach { (word, score) ->
            weights[word] = (weights[word] ?: 0.0) + score * seen
        }
        val top = (weights.values.maxOrNull() ?: 0.0).coerceAtLeast(1.0)
        weights.filterValues { it > 0 }.mapValues { it.value / top }
    }

    fun topInterests(count: Int = 3): List<String> =
        interests.entries.sortedByDescending { it.value }.take(count).map { it.key }

    /**
     * Mots-clés « J’ai de la chance » : 2 mots tirés au sort parmi tes 30 centres d’intérêt les plus forts, chacun
     * avec une chance proportionnelle à son poids (un sujet fort sort plus souvent, un sujet plus rare a sa chance).
     */
    fun luckyKeywords(random: java.util.Random, count: Int = 2): List<String> {
        val pool = interests.entries.sortedByDescending { it.value }.take(30).map { it.key to it.value.coerceAtLeast(.05) }
            .toMutableList()
        val picked = ArrayList<String>()
        while (picked.size < count && pool.isNotEmpty()) {
            var roll = random.nextDouble() * pool.sumOf { it.second }
            val index = pool.indexOfFirst { roll -= it.second; roll <= 0 }.takeIf { it >= 0 } ?: pool.lastIndex
            picked += pool.removeAt(index).first
        }
        return picked
    }

    fun knows(channelId: String) = channelId in channelLove || channelId in videoLove || channelId in followed ||
        seenLove(channelId) > .2

    /**
     * Filtre en amont des vidéos de chaînes que tu ne connais pas (vidéos liées, découverte) : le titre ou le nom de la
     * chaîne doit partager assez de mots avec tes centres d’intérêt (J’aime, chaînes aimées, historique), et ne pas
     * ressembler à ce que tu as écarté. Une chaîne connue passe toujours. Sans profil encore, rien n’est filtré.
     */
    fun relevant(video: Video): Boolean {
        if (knows(video.channelId)) return true
        if (dislikeScore(words(video.title)) >= .5) return false
        if (tuning.relevance == 0 || interests.size < 5) return true
        val topic = keywordScore("${video.title} ${video.channel}")
        return topic >= .15 * tuning.relevance / 100.0
    }

    /**
     * Chaînes de Shorts passées rapidement au moins deux fois, sans aucun Short regardé jusqu’au bout ni J’aime :
     * elles ne sont plus proposées dans le fil Shorts.
     */
    private val skippedShortChannels: Set<String> by lazy {
        if (tuning.history == 0) return@lazy emptySet()
        watched.asSequence().filter { it.short && it.video.channelId.isNotBlank() }.groupBy { it.video.channelId }
            .filter { (id, list) ->
                id !in channelLove && id !in videoLove && id !in followed &&
                    list.count { it.quickSkips >= .6 } >= 2 && list.none { it.engagement >= .5 && it.quickSkips < .5 } &&
                    list.none { it.captures > 0 }
            }.keys
    }

    /**
     * Filtre du fil Shorts, aussi strict que celui de l’accueil : une chaîne connue passe (sauf si tu zappes
     * systématiquement ses Shorts) ; sinon le titre ne doit ressembler ni à « Pas pour moi » ni aux sujets que tu
     * zappes, et doit correspondre à tes centres d’intérêt. [exploration] : Short de découverte, admis sans ce
     * dernier critère (leur nombre est plafonné ailleurs).
     */
    fun shortFits(video: Video, exploration: Boolean): Boolean {
        if (video.id in likedIds) return true
        if (video.channelId in skippedShortChannels) return false
        if (knows(video.channelId)) return true
        if (dislikeScore(words(video.title)) >= .35) return false
        if (tuning.history > 0) {
            val tokens = words(video.title)
            val skipped = tokens.sumOf { skimmedTopics[it] ?: 0.0 }
            if (skipped >= .5 && skipped > tokens.sumOf { interests[it] ?: 0.0 }) return false
        }
        return exploration || relevant(video)
    }

    fun channelScore(channelId: String): Double {
        val liked = channelLove[channelId] ?: 0.0
        val videos = ((videoLove[channelId] ?: 0.0) / 3.0).coerceAtMost(1.0)
        val follow = if (channelId in followed) 1.0 else 0.0
        val seen = seenLove(channelId)
        return (tuning.channelLikes * liked + tuning.videoLikes * videos + tuning.follows * follow +
            tuning.history * seen) / 100.0
    }

    /** Proximité du titre avec les vidéos marquées « Pas pour moi » (0 à 1). */
    private fun dislikeScore(tokens: Set<String>): Double {
        if (tuning.dislikes == 0 || disliked.isEmpty()) return 0.0
        if (tokens.isEmpty()) return 0.0
        val overlap = mutableMapOf<Int, Int>()
        tokens.forEach { word ->
            dislikedTitlesByWord[word]?.forEach { index -> overlap[index] = (overlap[index] ?: 0) + 1 }
        }
        return overlap.maxOfOrNull { (index, common) ->
            val example = dislikedTitles[index]
            // Un mot isolé est un indice faible. Un rapprochement fort doit venir d’un même titre.
            val confidence = if (common >= 2) 1.0 else .25
            val similarity = 2.0 * common / (tokens.size + example.words.size)
            confidence * similarity * example.strength
        } ?: 0.0
    }

    fun keywordScore(title: String): Double = keywordScore(words(title))

    private fun keywordScore(tokens: Set<String>): Double {
        if (interests.isEmpty()) return 0.0
        if (tokens.isEmpty()) return 0.0
        return (tokens.sumOf { interests[it] ?: 0.0 } / sqrt(tokens.size.toDouble())).coerceAtMost(1.0)
    }

    private fun score(video: Video, topicPenalty: Double, tokens: Set<String>): Double {
        val fresh = age(video.published)?.let { exp(-it / 10.0) } ?: 0.0
        // Une vidéo déjà vue laisse la place aux nouveautés (légèrement, selon le poids « Historique »).
        val already = if (video.id in watchedIds) .35 * tuning.history / 100.0 else 0.0
        return channelScore(video.channelId) +
            tuning.keywords / 100.0 * keywordScore(tokens) + currentInterest(tokens) +
            tuning.freshness / 100.0 * fresh -
            topicPenalty - already
    }

    /** Explication courte affichée sous une vidéo recommandée. */
    fun reason(video: Video): String? {
        val tokens = words(video.title)
        val parts = listOf(
            "Chaîne que tu aimes" to tuning.channelLikes * (channelLove[video.channelId] ?: 0.0),
            "Tu as aimé ses vidéos" to tuning.videoLikes * ((videoLove[video.channelId] ?: 0.0) / 3.0).coerceAtMost(1.0),
            "Sujet regardé récemment" to 100.0 * currentInterest(tokens),
            "Sujet qui te plaît" to tuning.keywords * keywordScore(tokens),
            "Chaîne que tu regardes souvent" to tuning.history * (watchLove[video.channelId] ?: 0.0),
            "Tu fais des captures de ses vidéos" to tuning.history * (captureLove[video.channelId] ?: 0.0)
        ).filter { it.second > 5 }
        return parts.maxByOrNull { it.second }?.first
            ?: if (tuning.discovery > 0 && !knows(video.channelId)) "Découverte" else null
    }

    private fun mixed(video: Video, topicPenalty: Double, tokens: Set<String>): Double {
        val base = score(video, topicPenalty, tokens)
        if (shuffleSeed == 0L) return base
        val noise = java.util.Random(video.id.hashCode().toLong() xor shuffleSeed).nextDouble()
        return base * (0.75 + 0.5 * noise)
    }

    /** [boost] : bonus de 0 à 1 par vidéo (vidéos liées), pondéré par le réglage « Vidéos liées ». */
    fun rank(videos: List<Video>, boost: Map<String, Double> = emptyMap(), filterSimilar: (Video) -> Boolean = { true }): List<Video> {
        if (!Diagnostics.enabled) return rankVideos(videos, boost, filterSimilar)
        val start = System.nanoTime()
        return rankVideos(videos, boost, filterSimilar).also {
            Diagnostics.duration("ranking", (System.nanoTime() - start) / 1e6)
        }
    }

    private fun rankVideos(videos: List<Video>, boost: Map<String, Double>, filterSimilar: (Video) -> Boolean): List<Video> {
        val ranked = videos.distinctBy(Video::id).mapNotNull { video ->
            val liked = video.id in likedIds
            if (video.id in dislikedIds || (tuning.hideLiked && liked) || video.channelId in hidden) return@mapNotNull null
            val tokens = words(video.title)
            val penalty = if (liked) 0.0 else tuning.dislikes / 100.0 * dislikeScore(tokens)
            if (penalty >= .45 && filterSimilar(video)) return@mapNotNull null
            video to mixed(video, penalty + if (liked) 0.0 else skimPenalty(video, tokens), tokens) + tuning.related / 100.0 * (boost[video.id] ?: 0.0)
        }.sortedWith(compareByDescending<Pair<Video, Double>> { it.second }.thenByDescending { it.first.published })
            .map { it.first }
        if (tuning.discovery == 0) return spreadChannels(ranked)
        val (known, unknown) = ranked.partition { knows(it.channelId) }
        if (known.isEmpty() || unknown.isEmpty()) return spreadChannels(ranked)
        // Accumulation de la part demandée, y compris les valeurs intermédiaires comme 35 ou 65 %.
        var balance = 0
        val result = ArrayList<Video>(ranked.size)
        val a = known.iterator()
        val b = unknown.iterator()
        while (a.hasNext() || b.hasNext()) {
            balance += tuning.discovery
            val discover = (balance >= 100 && b.hasNext()) || !a.hasNext()
            if (balance >= 100) balance -= 100
            result += if (discover) b.next() else a.next()
        }
        return spreadChannels(result)
    }

    internal fun suggestChannels(candidates: List<Video>, extra: List<ChannelProfile> = emptyList(),
                                 excludedChannels: Set<String> = emptySet()): List<ChannelSuggestion> {
        val excluded = followed + channelLove.keys + excludedChannels + hidden
        val names = mutableMapOf<String, String>()
        val scores = mutableMapOf<String, Double>()
        val reasons = mutableMapOf<String, Pair<ChannelSuggestionReason, Double>>()
        fun add(id: String, name: String, reason: ChannelSuggestionReason, value: Double) {
            if (!YouTubeLinks.isChannelId(id) || id in excluded) return
            if (name.isNotBlank()) names.putIfAbsent(id, name)
            scores[id] = (scores[id] ?: 0.0) + value
            if (value > (reasons[id]?.second ?: 0.0)) reasons[id] = reason to value
        }
        if (tuning.history > 0) watched.asSequence().filterNot { it.video.id in dislikedIds }
            .groupBy { it.video.channelId }.forEach { (id, entries) ->
                val affinity = watchLove[id] ?: return@forEach
                val name = entries.firstNotNullOfOrNull { it.video.channel.ifBlank { null } }.orEmpty()
                add(id, name, ChannelSuggestionReason.WATCHED, tuning.history / 100.0 * (1.0 + affinity))
            }
        likedVideos.groupBy(Video::channelId).forEach { (id, videos) ->
            val name = videos.firstNotNullOfOrNull { it.channel.ifBlank { null } }.orEmpty()
            add(id, name, ChannelSuggestionReason.LIKED, 1.0 + tuning.videoLikes / 100.0)
        }
        candidates.asSequence().filterNot { it.id in dislikedIds }.distinctBy(Video::id).groupBy(Video::channelId)
            .forEach { (id, videos) ->
                val best = videos.maxOf { tuning.keywords / 100.0 * keywordScore(it.title) }
                val name = videos.firstNotNullOfOrNull { it.channel.ifBlank { null } }.orEmpty()
                val reason = if (best > 0.0) ChannelSuggestionReason.RELATED else ChannelSuggestionReason.DISCOVERY
                add(id, name, reason, .1 + best)
            }
        extra.distinctBy(ChannelProfile::id).forEach {
            add(it.id, it.name, ChannelSuggestionReason.YOUTUBE, .6 + tuning.keywords / 100.0 * keywordScore(it.name + " " + it.description))
        }
        return scores.entries.sortedByDescending { it.value }.map { (id, _) ->
            ChannelSuggestion(Channel(id, names[id] ?: id), reasons.getValue(id).first)
        }
    }

    /** Intérêt montré pour une vidéo : suivi de lecture, relevé à 0,8 au moins si tu en as fait une capture. */
    private fun interest(entry: Watched) = if (entry.captures > 0) maxOf(entry.engagement, .8) else entry.engagement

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

        private val accents = Regex("\\p{M}+")
        private val separators = Regex("[^a-z0-9]+")
        fun words(text: String): Set<String> {
            if (text.isBlank()) return emptySet()
            val plain = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(accents, "")
            return plain.split(separators).filter { it.length >= 4 && it !in STOP && !it.all(Char::isDigit) }.toSet()
        }
    }
}
