package fr.digtube

internal enum class ShortFeedMode(val title: String) {
    FOR_YOU("Pour toi"), DISCOVERY("Découverte"), SUBSCRIPTIONS("Abonnements");

    companion object {
        fun restore(saved: String?, legacyDiscovery: Boolean): ShortFeedMode =
            entries.firstOrNull { it.name == saved } ?: if (legacyDiscovery) DISCOVERY else FOR_YOU
    }
}

internal fun subscriptionShorts(
    videos: List<Video>, followed: Set<String>, hidden: Set<String>, disliked: Set<String>
): List<Video> = videos.filter {
    it.explicitShort && it.channelId in followed && it.channelId !in hidden && it.id !in disliked
}.distinctBy(Video::id).sortedByDescending(Video::publishedInstant)

/** Des requêtes publiques prédéfinies. L’historique sert uniquement à les choisir sur le téléphone. */
internal fun shortTopics(interests: Map<String, Double>, seed: Long, discoveryOnly: Boolean = false): Pair<List<String>, List<String>> {
    val topics = linkedMapOf(
        "poterie et céramique" to "ceramique poterie argile cuisson pottery clay sculpture",
        "voyage et vanlife" to "voyage vanlife van voyages travel camping roadtrip randonnee",
        "moto et auto" to "moto motos voiture cars rallye garage circuit automobile eicma",
        "cuisine et pâtisserie" to "cuisine recette gateau food baking patisserie",
        "sciences et expériences" to "science sciences experience physique chimie astronomie",
        "création et bricolage" to "creation bricolage construction peinture dessin diy art",
        "technologie et électronique" to "tech technologie electronique robot arduino code informatique",
        "animaux et nature" to "nature animaux chat chien wild wildlife plantes",
        "musique et instruments" to "musique music guitare piano chant concert drummer chanson",
        "jeux vidéo" to "gaming gameplay jeux gta minecraft playstation jeuxvideo",
        "sport et entraînement" to "sport fitness training yoga course gym entrainement",
        "cinéma et séries" to "cinema film films acteur serie series movies theatre",
        "photo et vidéo" to "photo portrait sony canon video camera photographie montage",
        "humour et sketches" to "humour sketch sketches funny comedy blague parodie",
        "culture et histoire" to "culture histoire historique musee patrimoine geopolitique"
    )
    val matches = topics.entries.shuffled(kotlin.random.Random(seed)).map { (topic, words) ->
        topic to words.split(' ').sumOf { interests[it] ?: 0.0 }
    }
    val related = matches.filter { it.second > 0 }.sortedByDescending { it.second }.take(5).map { it.first }
    if (discoveryOnly) return emptyList<String>() to matches.sortedBy { it.second }.map { it.first }
    // Deux thèmes de découverte par session seulement (tirés au sort) : avant, tous les autres thèmes étaient
    // cherchés en alternance avec tes chaînes et noyaient le fil sous des sujets sans rapport.
    val exploration = matches.filter { it.first !in related }.take(2).map { it.first }
    return related to exploration
}

/** Découverte : jamais deux Shorts du même créateur à la suite lorsqu’un autre est prêt. */
internal fun arrangeDiscoveredShorts(
    candidates: List<Video>, previous: List<Video>, watched: Set<String>, recent: Set<String>,
    knownChannels: Set<String>
): List<Video> {
    val ordered = candidates.sortedWith(compareBy<Video> { it.id in watched }.thenBy { it.id in recent }
        .thenBy { it.channelId in knownChannels }).toMutableList()
    val result = ArrayList<Video>(ordered.size)
    fun creator(video: Video) = video.channelId.ifBlank { video.channel.ifBlank { video.id } }
    val lastCreators = ArrayDeque(previous.takeLast(4).map(::creator))
    while (ordered.isNotEmpty()) {
        val index = ordered.indexOfFirst { creator(it) !in lastCreators }.takeIf { it >= 0 }
            ?: ordered.indexOfFirst { creator(it) != lastCreators.lastOrNull() }.coerceAtLeast(0)
        val video = ordered.removeAt(index)
        if (lastCreators.size == 4) lastCreators.removeFirst()
        lastCreators.addLast(creator(video))
        result.add(video)
    }
    return result
}

/** Répartit les découvertes entre les pages et espace les créateurs. */
internal fun arrangeShorts(
    ranked: List<Video>,
    previous: List<Video>,
    watched: Set<String>,
    recent: Set<String>,
    exploration: Set<String>,
    knownChannels: Set<String>,
    impressions: Map<String, Int>,
    discoveryPercent: Int = 10
): List<Video> {
    val ordered = ranked.sortedWith(compareBy<Video> { it.id in watched }.thenBy { it.id in recent }
        .thenBy { impressions[it.id] ?: 0 }).toMutableList()
    val result = ArrayList<Video>(ordered.size)
    val creators = HashMap<String, Int>()
    fun creator(video: Video) = video.channelId.ifBlank { video.channel.ifBlank { video.id } }
    fun newDiscovery(video: Video) = video.id in exploration && video.channelId !in knownChannels &&
        video.id !in recent && video.id !in watched
    val currentBlock = previous.takeLast(previous.size % 10)
    currentBlock.forEach { creators.merge(creator(it), 1, Int::plus) }
    var exposed = previous.size
    var discoveries = currentBlock.count(::newDiscovery)
    while (ordered.isNotEmpty()) {
        val slot = exposed % 10
        if (slot == 0) {
            creators.clear()
            discoveries = 0
        }
        val percent = discoveryPercent.coerceIn(0, 100)
        val blockStart = exposed - slot
        val target = ((exposed + 1) * percent + 50) / 100 - (blockStart * percent + 50) / 100
        val discoveryDue = discoveries < target
        val last = (result.lastOrNull() ?: previous.lastOrNull())?.let(::creator)
        fun available(v: Video) = (creators[creator(v)] ?: 0) < 2
        fun preferred(v: Video) = available(v) && newDiscovery(v) == discoveryDue
        val pick = ordered.indexOfFirst { preferred(it) && creator(it) != last }
            .takeIf { it >= 0 } ?: ordered.indexOfFirst { available(it) && creator(it) != last }
            .takeIf { it >= 0 } ?: ordered.indexOfFirst(::preferred).takeIf { it >= 0 }
            ?: ordered.indexOfFirst(::available).takeIf { it >= 0 }
            ?: ordered.indexOfFirst { creator(it) != last }.coerceAtLeast(0)
        val video = ordered.removeAt(pick)
        result.add(video)
        creators.merge(creator(video), 1, Int::plus)
        if (newDiscovery(video)) discoveries++
        exposed++
    }
    return result
}
