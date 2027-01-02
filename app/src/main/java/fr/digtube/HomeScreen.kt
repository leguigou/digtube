package fr.digtube

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import java.util.concurrent.Executors
import java.util.concurrent.Future

private const val BLOCK_SHORTS = 0
private const val BLOCK_POST = 1
private const val BLOCK_SHORTS_THEN_POST = 2
private const val FEED_PAGE = 20
private const val HOME_SHORT_GRID_SIZE = 4
private const val HOME_SHORT_CAROUSEL_SIZE = 15
private const val FEED_SOURCES = 10
private const val FEED_END = "\u0000fin"

/** Écran Accueil : chaînes préférées, fil classé, Shorts, posts et défilement infini. */
internal class HomeScreen(a: MainActivity) : Ui(a) {
    var discoveryCache: List<Video>? = null
    var homeChannelStrip: LinearLayout? = null
    // Défilement infini du fil : vidéos déjà affichées, vidéos chargées en plus et sources restantes.
    private var feedShown = FEED_PAGE
    val feedExtra = ArrayList<Video>()
    var feedSources = emptyList<String>()
    var feedSourceOffset = FEED_SOURCES
    private val feedOlder = HashMap<String, String>()
    private var feedSearches = 0
    var feedExhausted = false
    private val impressedThisSession = HashSet<String>()
    var feedImpressions: Map<String, Int> = emptyMap()
    /**
     * Premières vidéos affichées dans le fil : elles restent en tête quand la découverte ou les vidéos liées arrivent
     * après coup (sinon la première vidéo changeait sous les yeux quelques secondes après l’ouverture).
     */
    var feedHead: List<String> = emptyList()
    val rankingWorker = Executors.newSingleThreadExecutor()
    var rankingJob: Future<*>? = null
    private var rankingTicket = 0

    /** Vidéos liées à ce que tu as aimé ou regardé (une lecture par actualisation). */
    var relatedCache: List<RelatedPick>? = null

    /**
     * Fil infini : d’abord les vidéos jamais vues ni déjà proposées trois fois, puis, en approchant du bas,
     * d’autres chaînes suivies, des vidéos plus anciennes de tes chaînes et des recherches sur tes sujets
     * (ces deux dernières avec une clé YouTube). Les vidéos déjà vues ne reviennent qu’à la toute fin.
     */
    var feedDiagnosticStart: Long? = null

    /** Cartes de l’accueil par vidéo (rendu en cours / rendu précédent), avec ce qui les a produites. */
    var homeCards = HashMap<String, Pair<List<Any?>, View>>()
    var homeCardsPrevious = HashMap<String, Pair<List<Any?>, View>>()
    /** Posts de l’accueil par identifiant (rendu en cours / précédent) et post choisi pour chaque emplacement. */
    var homePostBoxes = HashMap<String, View>()
    var homePostBoxesPrevious = HashMap<String, View>()
    val homePostPicks = ArrayList<String>()
    /** Nature de chaque encart de l’accueil depuis la dernière actualisation (gardée d’un rendu à l’autre : rien ne bouge). */
    val homeBlockKinds = ArrayList<Int>()
    private var feedRenders = 0
    private var homePostBoxesBuilt = 0
    var feedCardsReused = 0
    var feedCardsBuilt = 0

    fun resetFeedStream() {
        feedHead = emptyList()
        feedShown = FEED_PAGE
        feedExtra.clear()
        feedSources = emptyList()
        feedSourceOffset = FEED_SOURCES
        feedOlder.clear()
        feedSearches = 0
        feedExhausted = false
        impressedThisSession.clear()
        a.homePosts.feedPosts = null
        a.homePosts.feedPostRequest++
        a.homePosts.feedPostsCollecting = false
    }

    fun home() {
        // Pas de titre : le fil commence directement par la bande des chaînes (tirer vers le bas pour actualiser).
        a.homePosts.loadFeedPosts()
        homeChannelStrip = if (library.homeChannels) column().also {
            a.body.addView(it)
            favouriteStrip(it, home = true)
        } else null
        a.libraryScreen.resumeShelf(Screen.HOME, 1)
        val shelf = column().also { a.feedLoader.homeFeedShelf = it }
        a.body.addView(shelf)
        val cached = a.feedLoader.feedCache
        if (cached != null) {
            renderFeed(shelf, cached)
        } else {
            val status = funLoader(listOf("On creuse ton fil…", "On fouille tes chaînes…", "On déniche des pépites…",
                "On secoue l’algorithme…", "Presque prêt…"), skeletons = 2)
            a.body.addView(status)
            if (a.feedLoader.refreshRound == 0 && !a.feedLoader.snapshotTried) {
                val expected = a.generation
                val round = a.feedLoader.refreshRound
                a.feedLoader.feedPool.execute {
                    val saved = a.feedLoader.channelIndex.preview()
                    a.runOnUiThread {
                        if (a.isDestroyed || expected != a.generation || round != a.feedLoader.refreshRound) return@runOnUiThread
                        a.feedLoader.snapshotTried = true
                        if (saved.isEmpty()) {
                            a.feedLoader.fetchFeed(status) { videos -> renderFeed(shelf, videos) }
                        } else {
                            a.body.removeView(status)
                            a.feedLoader.feedCache = saved
                            a.feedLoader.feedFromSnapshot = true
                            saved.forEach { a.knownVideos.put(it.id, it) }
                            renderFeed(shelf, saved)
                            a.pageScroll.restorePosition()
                            a.feedLoader.fetchFeed(null) { fresh -> if (a.feedLoader.refreshRound == round) a.feedLoader.offerFreshFeed(shelf, fresh) }
                        }
                    }
                }
            } else a.feedLoader.fetchFeed(status) { videos -> renderFeed(shelf, videos) }
        }
        loadDiscovery(shelf)
        loadRelated(shelf)
    }

    /** Va chercher les vidéos liées à tes J’aime et à ton historique (lecture de youtube.com, en arrière-plan). */
    private fun loadRelated(shelf: LinearLayout) {
        if (relatedCache != null || library.tuning.related == 0) return
        relatedCache = emptyList()
        val hidden = library.hiddenChannels().mapTo(HashSet(), Channel::id)
        val round = Recommender.shuffleSeed xor a.feedLoader.refreshRound.toLong()
        Thread {
            val picks = runCatching { RelatedFeed.build(library, round, hidden) }.getOrDefault(emptyList())
            a.runOnUiThread {
                if (a.isDestroyed || relatedCache?.isEmpty() != true) return@runOnUiThread
                relatedCache = picks
                picks.forEach { a.knownVideos.put(it.video.id, it.video) }
                if (picks.isNotEmpty() && a.screen == Screen.HOME && shelf.isAttachedToWindow &&
                    (a.pageScroll.readingOrigin?.scrollY ?: 0) == 0) a.feedLoader.feedCache?.let {
                    Log.d("DigTubeFeed", "déclencheur : vidéos liées (${picks.size})")
                    renderFeed(shelf, it)
                }
            }
        }.start()
    }

    /**
     * Ligne horizontale des chaînes aimées et suivies, avec leur image de profil, de la plus récente publication
     * (vidéo ou Short) à la plus ancienne. Accueil ([home]) : l’ordre n’est calculé qu’une fois le fil reçu, à partir
     * du fil lui-même ; en attendant, des pastilles grises gardent la place (plus de réordonnancement visible).
     */
    fun favouriteStrip(parent: LinearLayout, home: Boolean = false) {
        val liked = library.likedChannels().map { Channel(it.id, it.name) }
        val all = (liked + library.channels()).distinctBy(Channel::id)
        val feed = a.feedLoader.feedCache
        if (home && feed == null) {
            if (all.isNotEmpty() && parent.tag != "placeholder") {
                parent.tag = "placeholder"
                parent.removeAllViews()
                parent.addView(stripPlaceholder(minOf(all.size + 1, 8)))
            }
            return
        }
        val videos = if (home) feed.orEmpty().asSequence()
            else sequenceOf(a.feedLoader.feedCache.orEmpty(), feedExtra, discoveryCache.orEmpty(), a.knownVideos.snapshot().values).flatMap { it.asSequence() }
        val channels = channelsByLatestUpload(all, videos).take(30)
        if (parent.tag == channels) return
        parent.tag = channels
        val scrollX = (parent.getChildAt(0) as? HorizontalScrollView)?.scrollX ?: 0
        parent.removeAllViews()
        if (channels.isEmpty()) return
        val strip = row().apply { setPadding(0, dp(2), 0, dp(8)); gravity = Gravity.TOP }
        channels.forEach { channel ->
            val cell = column().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(4), 0, dp(4), 0)
                isFocusable = true
                contentDescription = "Ouvrir la chaîne ${channel.name}"
                background = ripple(Color.TRANSPARENT, 12)
                setOnClickListener { a.channelsScreen.openChannel(channel) }
            }
            val ring = FrameLayout(a).apply {
                background = if (library.isChannelLiked(channel.id)) GradientDrawable(
                    GradientDrawable.Orientation.TL_BR, intArrayOf(accent, accentEnd)).apply { shape = GradientDrawable.OVAL }
                    else GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(line) }
                setPadding(dp(2), dp(2), dp(2), dp(2))
            }
            ring.addView(a.avatars.avatar(channel.id, channel.name, 46, clickable = false), FrameLayout.LayoutParams(dp(46), dp(46)))
            cell.addView(ring, LinearLayout.LayoutParams(dp(50), dp(50)))
            cell.addView(label(channel.name, 12, textColor).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                setPadding(0, dp(3), 0, 0)
            }, LinearLayout.LayoutParams(dp(58), -2))
            strip.addView(cell)
        }
        // Dernière pastille : la liste complète des abonnements.
        strip.addView(column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(4), 0, dp(4), 0)
            isFocusable = true
            contentDescription = "Voir tous mes abonnements"
            background = ripple(Color.TRANSPARENT, 12)
            setOnClickListener { a.channelsScreen.channelsTab = ChannelsTab.FOLLOWED; a.show(Screen.CHANNELS) }
            addView(FrameLayout(context).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(accentSurface) }
                addView(icon(Glyph.CHEVRON, accent), FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
            }, LinearLayout.LayoutParams(dp(50), dp(50)))
            addView(label("Tout voir", 12, accent, true).apply { gravity = Gravity.CENTER; setPadding(0, dp(3), 0, 0) },
                LinearLayout.LayoutParams(dp(58), -2))
        })
        parent.addView(HorizontalScrollView(a).apply {
            isHorizontalScrollBarEnabled = false
            addView(strip)
            if (scrollX != 0) post { scrollTo(scrollX, 0) }
        }, LinearLayout.LayoutParams(-1, -2))
    }

    /** Avec une clé API et une part « découverte », cherche une fois par session des vidéos proches de tes goûts. */
    private fun loadDiscovery(shelf: LinearLayout) {
        if (discoveryCache != null || library.apiKey.isBlank()) return
        val recommender = library.recommender()
        // Après un « tirer pour actualiser », on pioche d’autres sujets parmi tes centres d’intérêt.
        val interests = if (a.feedLoader.refreshRound == 0) recommender.topInterests()
            else recommender.topInterests(8).shuffled(java.util.Random(a.feedLoader.refreshRound.toLong())).take(3)
        if (recommender.tuning.discovery == 0 || interests.isEmpty()) return
        discoveryCache = emptyList()
        val catalog = Catalog(library.apiKey)
        a.task({ catalog.discover(interests).filter(recommender::relevant) }, reportError = false) { found ->
            discoveryCache = found
            Log.d("DigTubeFeed", "déclencheur : découverte (${found.size} vidéos)")
            found.forEach { a.knownVideos.put(it.id, it) }
            if (shelf.isAttachedToWindow && (a.pageScroll.readingOrigin?.scrollY ?: 0) == 0) a.feedLoader.feedCache?.let { renderFeed(shelf, it) }
        }
    }

    private fun savedClips() = library.shorts().map { a.knownVideos.get(it.id)?.copy(explicitShort = true) ?: it }

    fun savedShorts(videos: List<Video>) =
        rankSavedShorts(library.recommender(), videos, savedClips(), a.shortPlayer.unavailableShorts)

    fun renderFeed(list: LinearLayout, source: List<Video>) {
        if (a.feedLoader.homeFeedShelf !== list || a.isDestroyed) return
        val ticket = ++rankingTicket
        val expected = a.generation
        val inputs = HomeRanking(library.recommender(), library.watchedIds(), feedImpressions,
            library.shortMaxSeconds.toLong(), library.verticalIds(), savedClips(), a.shortPlayer.unavailableShorts.toSet(),
            source.toList(), discoveryCache.orEmpty().toList(), feedExtra.toList(), relatedCache.orEmpty().toList(),
            feedHead, library.channels().mapTo(HashSet(), Channel::id), a.shortsScreen.recentShortExposures)
        rankingJob?.cancel(false)
        rankingJob = rankingWorker.submit {
            val order = inputs.compute()
            a.runOnUiThread {
                if (ticket != rankingTicket || a.generation != expected || a.isDestroyed || a.feedLoader.homeFeedShelf !== list) return@runOnUiThread
                if (feedExtra.size != inputs.feedExtra.size || inputs.recommender !== library.recommender()) {
                    renderFeed(list, source)
                    return@runOnUiThread
                }
                val first = list.childCount == 0
                a.pageScroll.onNearBottom = null
                displayFeed(list, source, order)
                homeCardsPrevious.clear()
                homePostBoxesPrevious.clear()
                if (first) a.pageScroll.restorePosition()
            }
        }
    }

    private fun displayFeed(list: LinearLayout, source: List<Video>, order: RankedHome) {
        if (source.isNotEmpty()) feedDiagnosticStart?.let { started ->
            feedDiagnosticStart = null
            list.postOnAnimation {
                if (list.isAttachedToWindow) Diagnostics.duration("feedCards",
                    (SystemClock.uptimeMillis() - started).toDouble())
            }
        }
        val round = a.feedLoader.refreshRound
        list.post { a.launch.hideLaunchArt() }
        homeChannelStrip?.let { favouriteStrip(it, home = true) }
        // Les cartes et posts déjà affichés sont détachés puis repris par identifiant (pas reconstruits).
        list.removeAllViews()
        homeCardsPrevious = homeCards
        homeCards = HashMap()
        val renderCards = homeCards
        homePostBoxesPrevious = homePostBoxes
        homePostBoxes = HashMap()
        feedRenders++
        feedCardsReused = 0
        feedCardsBuilt = 0
        // Journal (adb logcat -s DigTubeFeed) : combien de rendus, et combien de cartes reprises ou reconstruites.
        val render = feedRenders
        list.post {
            Log.d("DigTubeFeed", "rendu #$render : ${source.size} vidéos, cartes reprises $feedCardsReused, " +
                "reconstruites $feedCardsBuilt, posts reconstruits $homePostBoxesBuilt")
            homePostBoxesBuilt = 0
        }
        val (recommender, watchedIds, seen, shortIds, known, stream, later, clips, rediscovery, relatedReasons, headIds) = order
        feedHead = headIds
        fun why(video: Video) = relatedReasons[video.id]?.takeIf { !recommender.knows(video.channelId) || recommender.reason(video) == null }
            ?: recommender.reason(video)
        if (!a.feedLoader.feedFromSnapshot && (stream.isNotEmpty() || clips.isNotEmpty())) {
            val head = stream.take(14) + clips.take(6)
            val top = (head + stream.take(20) + clips.take(20)).distinctBy(Video::id).take(20)
            a.worker.execute { a.feedLoader.channelIndex.rememberHead(top) }
        }
        val clipIds = clips.mapTo(HashSet(), Video::id)
        // Enregistrement des seules impressions nouvelles de cette session.
        fun impress(items: List<Video>) {
            val ids = items.map(Video::id).filter(impressedThisSession::add)
            if (ids.isNotEmpty()) a.worker.execute { library.addImpressions(ids) }
        }

        val postSlots = ArrayList<LinearLayout>()
        val shownPostIds = HashSet<String>()
        val shownPostOwners = HashSet<String>()
        var previousOwner: String? = null
        // Tirage propre à chaque actualisation : ordre des posts et emplacements des encarts changent.
        val layoutSeed = Recommender.shuffleSeed xor (a.feedLoader.refreshRound.toLong() * 0x9E3779B97F4A7C15uL.toLong())
        val layoutRandom = java.util.Random(layoutSeed)
        fun fillPosts() {
            val pool = a.homePosts.feedPosts.orEmpty().filter { (owner, _) -> owner.id !in a.videoCards.hiddenIds }.sortedWith(compareBy<Pair<Channel, Post>> { (_, post) -> post.id in a.homePosts.recentPosts }
                .thenBy { (_, post) -> java.util.Random(post.id.hashCode().toLong() xor layoutSeed).nextDouble() })
            val scroll = a.pageScroll.readingOrigin
            val top = if (scroll != null && scroll.scrollY > 0) IntArray(2).also(scroll::getLocationInWindow)[1] else null
            postSlots.forEachIndexed { slotIndex, holder ->
                if (holder.childCount > 0) return@forEachIndexed
                // Ne pousse pas le contenu déjà visible quand une chaîne répond après un défilement.
                if (top != null && holder.isLaidOut && IntArray(2).also(holder::getLocationInWindow)[1] < top) return@forEachIndexed
                // Post déjà montré à cet emplacement depuis la dernière actualisation : il reste le même.
                val kept = homePostPicks.getOrNull(slotIndex)?.let { id ->
                    pool.firstOrNull { (_, post) -> post.id == id && post.id !in shownPostIds }
                }
                val candidate = kept ?: if (a.homePosts.feedPostsCollecting) {
                    pool.firstOrNull { (owner, post) -> owner.id !in shownPostOwners && post.id !in shownPostIds }
                } else {
                    pool.firstOrNull { (owner, post) -> owner.id != previousOwner && post.id !in shownPostIds }
                        ?: pool.firstOrNull { (_, post) -> post.id !in shownPostIds }
                } ?: return
                val (owner, post) = candidate
                if (slotIndex < homePostPicks.size) homePostPicks[slotIndex] = post.id
                else if (slotIndex == homePostPicks.size) homePostPicks += post.id
                shownPostIds += post.id
                a.homePosts.recentPosts.remove(post.id)
                a.homePosts.recentPosts += post.id
                while (a.homePosts.recentPosts.size > 80) a.homePosts.recentPosts.remove(a.homePosts.recentPosts.first())
                shownPostOwners += owner.id
                previousOwner = owner.id
                // Même post qu’au rendu précédent : sa carte est reprise (images déjà affichées, pas de saut).
                homePostBoxesPrevious.remove(post.id)?.let { box ->
                    (box.parent as? ViewGroup)?.removeView(box)
                    holder.addView(box)
                    homePostBoxes[post.id] = box
                    return@forEachIndexed
                }
                homePostBoxesBuilt++
                // Pas d’en-tête « Post · chaîne » : le nom et l’avatar de la chaîne sont déjà dans la carte.
                val box = column().apply { background = rounded(card, 18); setPadding(dp(14), dp(4), dp(14), dp(4)); elevation = dp(1).toFloat() }
                a.channelsScreen.channelPage.postCard(box, post, owner, Screen.HOME, divider = false)
                a.videoCards.trackChannel(box, owner.id)
                holder.addView(box, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(10), 0, dp(14)) })
                homePostBoxes[post.id] = box
            }
        }
        a.homePosts.homePostsChanged = ::fillPosts
        fun reservePost(target: LinearLayout) {
            if (a.homePosts.feedPostOwners.isEmpty()) return
            postSlots += column().also(target::addView)
            fillPosts()
        }

        // Chaque encart est choisi selon ce qui est réellement prêt : un post disponible passe avant une place vide,
        // Shorts et posts alternent quand les deux sont prêts. Les blocs Shorts alternent entre grille et carrousel.
        var clipCursor = 0
        var blockIndex = 0
        var lastKind = layoutRandom.nextInt(2)
        var gridNext = a.feedLoader.refreshRound % 2 == 0
        // Écart entre deux encarts : 4 à 8 vidéos, tiré au sort à chaque fois.
        var nextBlock = 4 + layoutRandom.nextInt(5)
        // Posts reçus et pas encore placés (les places vides réservées les prendront en premier).
        fun readyPosts(): Int {
            val waiting = postSlots.count { it.childCount == 0 }
            return a.homePosts.feedPosts.orEmpty().count { (owner, post) -> owner.id !in a.videoCards.hiddenIds && post.id !in shownPostIds } - waiting
        }
        fun block(target: LinearLayout) {
            val shortsOk = recommender.tuning.shortsInHome && clipCursor < clips.size
            val postsExpected = a.homePosts.feedPostOwners.isNotEmpty()
            val index = blockIndex++
            // Encart déjà décidé à un rendu précédent : même nature, pour ne pas déplacer ce qui est déjà lu.
            val kind = homeBlockKinds.getOrNull(index) ?: run {
                val postOk = postsExpected && readyPosts() > 0
                when {
                    postOk && shortsOk -> if (lastKind == BLOCK_POST) BLOCK_SHORTS else BLOCK_POST
                    postOk -> BLOCK_POST
                    // Shorts prêts, posts encore en route : les Shorts s’affichent tout de suite et une place vide
                    // (invisible) suit, prise par le premier post qui arrive si elle est encore sous ta lecture.
                    shortsOk -> if (postsExpected && a.homePosts.feedPostsCollecting) BLOCK_SHORTS_THEN_POST else BLOCK_SHORTS
                    else -> BLOCK_POST
                }.also { homeBlockKinds += it }
            }
            lastKind = if (kind == BLOCK_POST) BLOCK_POST else BLOCK_SHORTS
            if (kind == BLOCK_POST || !shortsOk) {
                reservePost(target)
            } else {
                val count = if (gridNext) HOME_SHORT_GRID_SIZE else HOME_SHORT_CAROUSEL_SIZE
                val end = minOf(clipCursor + count, clips.size)
                val chunk = clips.subList(clipCursor, end).filter { it.channelId !in a.videoCards.hiddenIds }
                if (clipCursor == 0) impress(chunk.take(HOME_SHORT_GRID_SIZE))
                if (gridNext) {
                    a.videoCards.shortGrid(target, chunk, "Shorts", Screen.HOME, columns = 2, more = { a.show(Screen.SHORTS) })
                } else {
                    a.videoCards.shortCarousel(target, chunk)
                }
                clipCursor = end
                gridNext = !gridNext
                if (kind == BLOCK_SHORTS_THEN_POST) reservePost(target)
            }
        }
        fun put(target: LinearLayout, index: Int, video: Video) {
            a.videoCards.card(target, video, Screen.HOME, why(video))
            if (index == 7 && rediscovery != null && rediscovery.id !in library.dislikedIds())
                a.videoCards.card(target, rediscovery, Screen.HOME, "À redécouvrir")
            if (index >= nextBlock) {
                block(target)
                nextBlock = index + 4 + layoutRandom.nextInt(5)
            }
        }
        stream.firstOrNull()?.let { a.videoCards.card(list, it, Screen.HOME, why(it)) }
        block(list)
        if (stream.isEmpty() && clips.isEmpty() && later.isEmpty()) {
            repeat(2) { reservePost(list) }
            section(list, "Ton fil", "Tu peux ajouter une chaîne ou ouvrir une vidéo YouTube directement.")
            list.addView(button("Ajouter une chaîne", true) { a.channelsScreen.addChannel() })
            list.addView(button("Ouvrir un lien") { a.searchScreen.openLink() })
            return
        }
        val cards = column()
        list.addView(cards)
        val footer = column()
        list.addView(footer)
        var rendered = minOf(feedShown, stream.size)
        stream.take(rendered).forEachIndexed { index, video -> if (index > 0) put(cards, index, video) }
        impress(stream.take(rendered))
        var loading = false
        var laterShown = false
        var tailPostsAdded = false

        fun end() {
            footer.removeAllViews()
            if (!tailPostsAdded) {
                tailPostsAdded = true
                if (recommender.tuning.shortsInHome && clipCursor < clips.size) block(cards)
                repeat(3) { reservePost(cards) }
            }
            val hidden = library.dislikedIds()
            val remaining = later.filterNot { it.id in hidden || it.id == rediscovery?.id }
            if (!laterShown && remaining.isNotEmpty()) {
                laterShown = true
                sectionHeader(cards, "Déjà vues", "${remaining.size}", null)
                remaining.take(20).forEach { a.videoCards.card(cards, it, Screen.HOME, "Déjà vue") }
            }
            footer.addView(column().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                background = rounded(surface, 18)
                setPadding(dp(16), dp(18), dp(16), dp(16))
                addView(label("Tu as fait le tour 🎉", 16, textColor, true))
                addView(label(if (library.apiKey.isBlank())
                    "Toutes les nouveautés de tes chaînes sont passées. Suis d’autres chaînes, ou ajoute une clé YouTube pour remonter " +
                        "plus loin dans leurs vidéos et découvrir de nouveaux sujets."
                    else "Tire la page vers le bas pour de nouvelles recommandations, ou suis d’autres chaînes.", 13, muted).apply {
                    gravity = Gravity.CENTER; setPadding(0, dp(6), 0, dp(10))
                })
                addView(button("Nouvelles recommandations", true, Glyph.REFRESH) { a.refresh(Screen.HOME) }, LinearLayout.LayoutParams(-1, -2))
                addView(button("Ajouter une chaîne", glyph = Glyph.CHANNELS) { a.channelsScreen.addChannel() }, LinearLayout.LayoutParams(-1, -2))
            }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(12), 0, dp(8)) })
        }

        fun more() {
            if (loading || !list.isAttachedToWindow) return
            if (rendered < stream.size) {
                val next = stream.subList(rendered, minOf(rendered + FEED_PAGE, stream.size)).toList()
                val hidden = library.dislikedIds()
                next.forEachIndexed { offset, video ->
                    if (video.id !in hidden) put(cards, rendered + offset, video)
                }
                rendered += next.size
                feedShown = maxOf(feedShown, rendered)
                impress(next.filterNot { it.id in hidden })
                return
            }
            if (feedExhausted) { end(); return }
            // Ce qu’on va chercher cette fois : d’autres chaînes, sinon (avec une clé) plus loin dans tes chaînes et tes sujets.
            val apiKey = library.apiKey
            val all = feedSources
            val rss = all.drop(feedSourceOffset).take(6)
            val older = if (rss.isEmpty() && apiKey.isNotBlank()) all.filter { feedOlder[it] != FEED_END }.take(3) else emptyList()
            val cursors = older.associateWith { feedOlder[it] }
            val topic = if (rss.isEmpty() && apiKey.isNotBlank() && feedSearches < 4 && (older.isEmpty() || feedOlder.size % 2 == 0))
                recommender.topInterests(8).let { list -> list.getOrNull(feedSearches % maxOf(list.size, 1)) } else null
            if (rss.isEmpty() && older.isEmpty() && topic == null) { feedExhausted = true; end(); return }
            loading = true
            footer.removeAllViews()
            footer.addView(funLoader(listOf("On cherche des vidéos que tu n’as pas vues…", "On creuse plus loin dans tes chaînes…",
                "On déniche d’autres pépites…"), compact = true))
            Thread {
                val catalog = Catalog(apiKey)
                val found = ArrayList<Video>()
                rss.forEach { id ->
                    runCatching { catalog.uploads(id) }.onSuccess { videos ->
                        found.addAll(videos)
                        a.feedLoader.channelIndex.mergeFull(id, videos)
                    }
                }
                if (rss.isNotEmpty()) a.feedLoader.channelIndex.save()
                val nextCursors = HashMap<String, String>()
                older.forEach { id ->
                    runCatching {
                        // La première page reprend les nouveautés déjà dans le fil : on passe directement à la suivante.
                        var page = catalog.channelVideos(id, ChannelSort.RECENT, cursors[id])
                        if (cursors[id] == null) { found += page.items; page.next?.let { page = catalog.channelVideos(id, ChannelSort.RECENT, it) } }
                        found += page.items
                        nextCursors[id] = page.next ?: FEED_END
                    }.onFailure { nextCursors[id] = FEED_END }
                }
                topic?.let { term -> runCatching { catalog.search(term, false, null).items }.onSuccess(found::addAll) }
                val incomingShorts = found.filter(Video::explicitShort)
                val incomingIds = incomingShorts.mapTo(HashSet(), Video::id)
                val rankedClips = library.rank(incomingShorts)
                val rankedVideos = library.rank(found.distinctBy(Video::id).filterNot {
                    it.id in watchedIds || it.id in incomingIds
                })
                a.runOnUiThread {
                    if (a.isDestroyed || round != a.feedLoader.refreshRound || homeCards !== renderCards || a.feedLoader.homeFeedShelf !== list) return@runOnUiThread
                    feedSourceOffset += rss.size
                    if (topic != null) feedSearches++
                    feedOlder.putAll(nextCursors)
                    found.filter(Video::explicitShort).mapTo(shortIds, Video::id)
                    val newClips = rankedClips.filter { clipIds.add(it.id) }
                    clips += rotateShorts(newClips, watchedIds, seen, a.shortsScreen.recentShortExposures)
                    val batch = rankedVideos.filter { it.id !in shortIds && it.id !in known }
                    a.remember(newClips)
                    batch.forEach { a.knownVideos.put(it.id, it); known += it.id }
                    feedExtra += batch
                    feedExtra += newClips
                    stream += spreadChannels(batch, before = stream)
                    loading = false
                    footer.removeAllViews()
                    more()
                }
            }.start()
        }
        a.pageScroll.onNearBottom = { more() }
        list.post { a.pageScroll.checkNearBottom() }
    }
}
