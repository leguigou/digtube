package fr.digtube

import java.time.OffsetDateTime
import java.util.concurrent.Executors

/** Posts des chaînes : lecture, cache et choix de ceux glissés dans l’Accueil. */
internal class HomePosts(a: MainActivity) : Ui(a) {
    val postReads = Executors.newSingleThreadExecutor()
    val postWorker = Executors.newFixedThreadPool(2)
    val channelPosts by lazy { ChannelPostsCache(a.applicationContext) }
    var feedPosts: List<Pair<Channel, Post>>? = null
    var feedPostOwners = emptyList<Channel>()
    val feedPostAttempts = HashMap<String, Long>()
    var feedPostRequest = 0
    var feedPostsCollecting = false
    /** Posts déjà montrés dans l’accueil pendant cette ouverture de l’appli : ils passent après les autres. */
    val recentPosts = LinkedHashSet<String>()
    var forceHomePosts = false
    var homePostsChanged: (() -> Unit)? = null

    fun loadFeedPosts() {
        val owners = (library.likedChannels().map { Channel(it.id, it.name) } + library.channels() +
            library.liked().map { Channel(it.channelId, it.channel) })
            .filter { it.name.isNotBlank() && YouTubeLinks.isChannelId(it.id) }.distinctBy(Channel::id)
        if (feedPosts != null && feedPostOwners == owners) return
        val request = ++feedPostRequest
        val force = forceHomePosts
        forceHomePosts = false
        feedPostOwners = owners
        feedPosts = emptyList()
        feedPostsCollecting = owners.isNotEmpty()
        if (owners.isEmpty()) return
        val attempts = feedPostAttempts.toMap()
        postReads.execute {
            val cached = owners.mapNotNull { owner -> channelPosts.cached(owner.id)?.let { owner.id to it } }.toMap()
            val now = System.currentTimeMillis()
            // Une chaîne qui a publié une vidéo depuis la dernière lecture de ses posts a plus de chances d’avoir posté
            // aussi : elle passe en premier (la plus récente d’abord), puis les posts les plus anciens.
            fun lastUpload(id: String) = runCatching { OffsetDateTime.parse(a.feedLoader.channelIndex.latest(id)).toInstant().toEpochMilli() }
                .getOrDefault(0L)
            fun read(id: String) = maxOf(cached[id]?.fetchedAt ?: 0L, attempts[id] ?: 0L)
            // Au plus 3 chaînes relues par chargement, aucune si YouTube vient de demander une vérification.
            val refresh = if (YouTubeGuard.blocked) emptyList() else owners.filter { force || cached[it.id]?.fresh(now, relaxed = true) != true }
                .sortedWith(compareByDescending<Channel> { lastUpload(it.id) > read(it.id) }
                    .thenByDescending { if (lastUpload(it.id) > read(it.id)) lastUpload(it.id) else 0L }
                    .thenBy { read(it.id) })
                .take(3)
            a.runOnUiThread {
                if (a.isDestroyed || request != feedPostRequest) return@runOnUiThread
                val entries = cached.toMutableMap()
                fun publish() {
                    feedPosts = mixChannelPosts(owners, entries)
                    homePostsChanged?.invoke()
                }
                val queue = refresh.iterator()
                var active = 0
                var throttled = false
                fun schedule() {
                    if (throttled || !queue.hasNext()) return
                    val owner = queue.next()
                    feedPostAttempts[owner.id] = System.currentTimeMillis()
                    active++
                    postWorker.execute {
                        val result = runCatching { channelPosts.load(owner.id, force, relaxed = true) }
                        a.runOnUiThread update@{
                            if (a.isDestroyed || request != feedPostRequest) return@update
                            active--
                            result.getOrNull()?.let { entries[owner.id] = it }
                            if ((result.exceptionOrNull() as? GoogleHttpFailure)?.status == 429 || YouTubeGuard.blocked) throttled = true
                            schedule()
                            feedPostsCollecting = active > 0
                            publish()
                        }
                    }
                }
                repeat(2) { schedule() }
                feedPostsCollecting = active > 0
                publish()
            }
        }
    }

    fun loadChannelPosts(id: String, force: Boolean, cached: (List<Post>) -> Unit, done: (Result<List<Post>>) -> Unit) {
        val expected = a.generation
        postReads.execute {
            val entry = channelPosts.cached(id)
            a.runOnUiThread {
                if (a.isDestroyed || a.generation != expected) return@runOnUiThread
                if (entry != null) cached(entry.posts)
                // Lecture récente (moins de 30 min) : déjà affichée, pas de nouvel appel réseau.
                if (!force && entry != null && entry.fresh(System.currentTimeMillis())) {
                    done(Result.success(entry.posts))
                    return@runOnUiThread
                }
                postWorker.execute {
                    val result = runCatching { channelPosts.load(id, force).posts }
                    a.runOnUiThread {
                        if (!a.isDestroyed && a.generation == expected) done(result)
                    }
                }
            }
        }
    }
}
