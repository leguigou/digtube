package fr.digtube

import android.graphics.Rect
import android.view.View
import android.widget.LinearLayout
import java.util.concurrent.Executors

internal class ShortSession(val source: ShortsFeed, seeds: List<Video>, val knownChannels: Set<String>,
                           val recent: Set<String>, val mode: ShortFeedMode) {
    val items = mutableListOf<Video>()
    val published = HashSet<String>()
    val pending = seeds.associateByTo(LinkedHashMap(), Video::id)
    val discoveryIds = HashSet<String>()
    var sourcesRead = 0
    val warmingUp get() = sourcesRead < 3
    var loading = false
    var hasMore = mode != ShortFeedMode.SUBSCRIPTIONS || knownChannels.isNotEmpty()
    var failure: Throwable? = null
    var retryAt = 0L
    /** Nouvelles tentatives automatiques après des échecs consécutifs (remis à zéro au premier succès). */
    var autoRetries = 0
    var retryScheduled = false
}

/** Onglet Shorts : session de lecture du fil, grille, relances automatiques et Shorts déjà montrés. */
internal class ShortsScreen(a: MainActivity) : Ui(a) {
    val shortWorker = Executors.newSingleThreadExecutor()
    var shortSearching = false
    var shortSession: ShortSession? = null

    /** Dernier Short regardé depuis l’onglet Shorts : le prochain toucher reprend juste après. */
    var shortsTabResume = -1
    /** Short regardé au moment de revenir du lecteur à la grille : la grille se replace sur lui. */
    var shortsReturnIndex = -1
    val SHORT_WINDOW = 20
    /** Onglet Shorts touché avant qu’un Short soit prêt : le premier qui arrive s’ouvre en grand. */
    var shortsAutoOpen = false
    var shortSessionChanged: (() -> Unit)? = null
    val shortExposedThisLaunch = HashSet<String>()
    val shortExposureViews = LinkedHashMap<View, String>()
    private var shortExposurePending = false
    var recentShortExposures: Set<String> = emptySet()

    /**
     * Connexion capricieuse : la suite des Shorts est redemandée toute seule (2 s, 5 s, 15 s, 30 s, puis 60 s ;
     * après une limite YouTube, à l’heure indiquée), tant que la grille ou le lecteur l’attend.
     */
    private fun scheduleShortRetry(session: ShortSession): Boolean {
        if (session.retryScheduled) return true
        if (session.autoRetries >= 6 || !session.hasMore) return false
        val wait = if ((session.failure as? GoogleHttpFailure)?.status == 429) {
            (session.retryAt - System.currentTimeMillis()).coerceAtLeast(1_000) + 500
        } else longArrayOf(2_000, 5_000, 15_000, 30_000, 60_000, 60_000)[session.autoRetries]
        session.autoRetries++
        session.retryScheduled = true
        a.frame.postDelayed({
            session.retryScheduled = false
            val active = a.screen == Screen.SHORTS && shortSession === session ||
                a.screen == Screen.SHORT_PLAYER && (a.shortPlayer.shortPlayerSession === session || a.shortPlayer.shortTail === session)
            if (active && session.failure != null && !session.loading) loadShortPage(session, retry = true, preferBuffered = true)
            else if (shortSession === session) shortSessionChanged?.invoke()
        }, wait)
        return true
    }

    /**
     * Onglet Shorts : le premier Short démarre tout de suite en grand (rien à attendre), la grille se charge derrière ;
     * le bouton retour mène à la grille. Sans Short encore prêt, la grille s’affiche et le premier arrivé s’ouvre.
     */
    fun openShortsTab() {
        if (shortSearching) return a.show(Screen.SHORTS)
        val session = ensureShortSession()
        if (session.items.isEmpty()) {
            a.show(Screen.SHORTS)
            shortsAutoOpen = true
            return
        }
        playShortsTab(session)
    }

    private fun playShortsTab(session: ShortSession) {
        shortsAutoOpen = false
        val index = (shortsTabResume + 1).takeIf { it in session.items.indices } ?: 0
        a.shortPlayer.openShorts(session.items.toList(), index, Screen.SHORTS)
        a.shortPlayer.shortPlayerSession = session
        a.playback.watchBackY = 0
        loadShortPage(session, preferBuffered = true)
    }

    /** Session du fil Shorts, créée au besoin et renouvelée si sa liste d’abonnements a changé. */
    fun ensureShortSession(): ShortSession {
        val mode = library.shortFeedMode
        val followed = a.channelsScreen.followedChannels()
        val subscriptionIds = if (mode == ShortFeedMode.SUBSCRIPTIONS) followed.mapTo(HashSet(), Channel::id) - a.videoCards.hiddenIds
            else emptySet()
        shortSession?.takeIf { it.mode == mode &&
            (mode != ShortFeedMode.SUBSCRIPTIONS || it.knownChannels == subscriptionIds) }?.let { session ->
            if (a.shortPlayer.shortPlayerSession == null && a.shortPlayer.unavailableShorts.isNotEmpty()) {
                fun adjusted(index: Int) = index - session.items.take(index + 1).count { it.id in a.shortPlayer.unavailableShorts }
                shortsTabResume = adjusted(shortsTabResume)
                shortsReturnIndex = adjusted(shortsReturnIndex)
                session.items.removeAll { it.id in a.shortPlayer.unavailableShorts }
            }
            return session
        }
        shortsTabResume = -1
        val discoveryOnly = mode == ShortFeedMode.DISCOVERY
        val channels: List<Channel>
        val related: List<String>
        val exploration: List<String>
        val seeds: List<Video>
        if (mode == ShortFeedMode.SUBSCRIPTIONS) {
            val indexed = a.feedLoader.channelIndex.ready()
            channels = followed.filter { it.id in subscriptionIds }
                .sortedByDescending { a.feedLoader.channelIndex.latest(it.id) }
            related = emptyList()
            exploration = emptyList()
            seeds = subscriptionShorts(indexed, subscriptionIds, a.videoCards.hiddenIds, library.dislikedIds())
        } else {
            val rec = library.recommender()
            val familiar = library.likedChannels().map { Channel(it.id, it.name) } +
                library.liked().map { Channel(it.channelId, it.channel) } +
                library.watched().filter { rec.tuning.history > 0 && it.engagement >= .4 }
                    .map { Channel(it.video.channelId, it.video.channel) }
            channels = (followed + familiar).filter { YouTubeLinks.isChannelId(it.id) }.distinctBy(Channel::id)
                .sortedByDescending { rec.channelScore(it.id) }
            val topics = if (!discoveryOnly && rec.tuning.discovery == 0) emptyList<String>() to emptyList()
                else shortTopics(rec.interests, Recommender.shuffleSeed, discoveryOnly)
            related = topics.first
            exploration = topics.second
            seeds = if (discoveryOnly) emptyList() else a.home.savedShorts(a.feedLoader.feedCache ?: a.feedLoader.channelIndex.ready())
        }
        return ShortSession(ShortsFeed(library.apiKey, if (discoveryOnly) emptyList() else channels,
            related, exploration, discoveryOnly), seeds, channels.mapTo(HashSet(), Channel::id), recentShortExposures,
            mode).also {
            shortSession = it
            if (it.pending.isNotEmpty()) publishShorts(it, shortOrder(it).invoke(), limit = 2)
        }
    }

    fun toggleShortSearch(open: Boolean) {
        shortSearching = open
        a.searchScreen.shortQuery = ""
        a.searchScreen.shortResults = Page(emptyList())
        a.show(Screen.SHORTS)
    }

    fun shorts() {
        if (shortSearching) return a.searchScreen.search(true)
        val session = ensureShortSession()
        val modes = ShortFeedMode.entries
        segmented(modes.map(ShortFeedMode::title), session.mode.ordinal, minTouchHeight = 48) {
            selectShortMode(modes[it])
        }
        if (session.mode == ShortFeedMode.DISCOVERY) {
            a.body.addView(button("Surprends-moi", glyph = Glyph.SPARK) {
                val blocked = library.dislikedIds()
                val available = session.items.filter { it.id !in blocked && it.channelId !in a.videoCards.hiddenIds }
                val seenIds = library.watchedIds()
                val pick = available.filter { it.id !in seenIds && it.id !in recentShortExposures }.randomOrNull()
                    ?: available.randomOrNull()
                if (pick == null) {
                    notice("Aucun Short disponible pour le moment.", short = true)
                    loadShortPage(session, retry = true)
                } else {
                    val index = session.items.indexOf(pick)
                    a.shortPlayer.openShorts(session.items.toList(), index, Screen.SHORTS)
                    a.shortPlayer.shortPlayerSession = session
                }
            })
        }
        val grid = column().also(a.body::addView)
        val placeholders = column().apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            visibility = View.GONE
        }.also(a.body::addView)
        val status = column().also(a.body::addView)
        var displayed = 0
        val columns = if (a.resources.configuration.screenWidthDp >= 720) 4 else 2
        repeat(4 / columns) {
            a.videoCards.addShortRow(placeholders, columns) {
                shimmer(MediaFrame(a, 9f / 16f).apply { background = rounded(surface, 18) })
            }
        }
        // Grille au fur et à mesure : 24 Shorts d’abord (plus ce qui a déjà été regardé), 24 de plus en approchant du bas.
        // Les Shorts déjà reçus mais pas encore affichés ne créent aucune vue : la page reste légère.
        val page = 12 * columns
        val returnTo = shortsReturnIndex
        var budget = maxOf(page, (maxOf(shortsTabResume, returnTo) + 1 + columns * 2) / columns * columns)
        val rows = ArrayList<View>()
        fun render() {
            // Seulement des rangées complètes tant que la suite peut arriver : le reste attend le lot suivant (plus de trou).
            val hidden = session.items.size > budget
            val waiting = session.items.take(budget).drop(displayed)
            val complete = hidden || session.failure == null && (session.loading || session.hasMore)
            val next = if (complete) waiting.take(waiting.size / columns * columns) else waiting
            val offset = displayed
            displayed += next.size
            if (next.isNotEmpty()) {
                val before = grid.childCount
                a.videoCards.shortGrid(grid, next, null, Screen.SHORTS, limit = next.size, onPlay = { index ->
                    a.shortPlayer.openShorts(session.items.toList(), offset + index, Screen.SHORTS)
                    a.shortPlayer.shortPlayerSession = session
                    shortsTabResume = offset + index
                    if (offset + index >= session.items.size - 4) loadShortPage(session)
                })
                for (i in before until grid.childCount) {
                    (grid.getChildAt(i) as? LinearLayout)?.takeIf { it.orientation == LinearLayout.HORIZONTAL }?.let(rows::add)
                }
            }
            val loading = !hidden && session.loading
            placeholders.visibility = if (loading) View.VISIBLE else View.GONE
            if (placeholders.childCount > 1) {
                placeholders.getChildAt(1).visibility = if (displayed == 0) View.VISIBLE else View.GONE
            }
            status.removeAllViews()
            when {
                hidden -> Unit
                session.loading -> status.addView(label("Recherche de Shorts…", 14, muted))
                session.failure != null && session.retryScheduled ->
                    status.addView(label("Connexion difficile : nouvelle tentative dans un instant…", 14, muted))
                session.failure != null -> {
                    val limited = (session.failure as? GoogleHttpFailure)?.status == 429
                    status.addView(label(if (limited) "YouTube limite temporairement les requêtes. Les Shorts chargés restent disponibles."
                        else "La suite des Shorts est momentanément indisponible.", 14, muted))
                    status.addView(button("Réessayer") { session.autoRetries = 0; loadShortPage(session, retry = true) })
                }
                session.hasMore -> status.addView(button("Charger la suite") { loadShortPage(session, preferBuffered = true) })
                session.items.isEmpty() -> {
                    if (session.mode != ShortFeedMode.SUBSCRIPTIONS) status.addView(label("Aucun Short disponible pour le moment.", 14, muted))
                    else if (session.knownChannels.isEmpty()) {
                        empty(status, Glyph.CHANNELS, "Suis des chaînes pour voir leurs Shorts ici.")
                        status.addView(button("Voir mes abonnements", glyph = Glyph.CHANNELS) { a.show(Screen.CHANNELS) })
                    } else empty(status, Glyph.SHORTS, "Aucun Short disponible parmi tes abonnements.")
                }
            }
        }
        shortSessionChanged = ::render
        a.pageScroll.onNearBottom = {
            if (session.items.size > budget) {
                budget += page
                render()
            } else loadShortPage(session, preferBuffered = true)
        }
        render()
        // Retour du lecteur : la grille s’ouvre sur la rangée du Short qu’on regardait, pas en haut de la liste.
        rows.getOrNull(returnTo / columns)?.takeIf { returnTo >= 0 }?.let { target ->
            a.pageScroll.restoreScrollY = 0
            val scroll = a.pageScroll.readingOrigin
            scroll?.post {
                scroll.post {
                    if (a.pageScroll.readingOrigin != scroll || !target.isAttachedToWindow) return@post
                    var y = 0
                    var view: View? = target
                    while (view != null && view.parent !== scroll) {
                        y += view.top
                        view = view.parent as? View
                    }
                    scroll.scrollTo(0, (y - dp(12)).coerceAtLeast(0))
                }
            }
        }
        if (session.items.size < 12) loadShortPage(session)
    }

    fun selectShortMode(mode: ShortFeedMode) {
        library.shortFeedMode = mode
        shortSession = null
        a.shortPlayer.shortTail = null
        shortsTabResume = -1
        a.searchScreen.shortQuery = ""
        a.searchScreen.shortResults = Page(emptyList())
        a.show(Screen.SHORTS)
    }

    fun noteShortExposures(ids: Set<String>) {
        library.noteShortExposures(ids.filter(shortExposedThisLaunch::add).toSet())
    }

    fun recordVisibleShorts() {
        if (shortExposureViews.isEmpty() || !a.inForeground) return
        val ids = HashSet<String>()
        val visible = Rect()
        val iterator = shortExposureViews.iterator()
        while (iterator.hasNext()) {
            val (tile, id) = iterator.next()
            if (id in shortExposedThisLaunch) {
                iterator.remove()
            } else if (tile.isShown && tile.height > 0 && tile.width > 0 && tile.getGlobalVisibleRect(visible) &&
                visible.height() * 2 >= tile.height && visible.width() * 2 >= tile.width) {
                ids.add(id)
                iterator.remove()
            }
        }
        noteShortExposures(ids)
    }

    fun scheduleShortExposures() {
        if (shortExposurePending) return
        shortExposurePending = true
        a.frame.post {
            shortExposurePending = false
            recordVisibleShorts()
        }
    }

    /** Capture les collections modifiables sur le fil principal avant de trier sur le worker. */
    private fun shortOrder(session: ShortSession): () -> List<Video> {
        val pending = session.pending.values.filterNot { it.id in a.shortPlayer.unavailableShorts }
        val hidden = a.videoCards.hiddenIds.toSet()
        val disliked = library.dislikedIds()
        if (session.mode == ShortFeedMode.SUBSCRIPTIONS) {
            val followed = a.channelsScreen.followedChannels().mapTo(HashSet(), Channel::id)
            return { subscriptionShorts(pending, followed, hidden, disliked) }
        }
        val previous = session.items.toList()
        val discovered = session.discoveryIds.toSet()
        val impressions = a.home.feedImpressions
        val savedIds = library.shorts().mapTo(HashSet(), Video::id)
        val rec = library.recommender()
        val watched = library.watchedIds()
        val discoveryOnly = session.mode == ShortFeedMode.DISCOVERY
        return {
            val candidates = pending.filter {
                !(discoveryOnly && (it.id in disliked || it.channelId in hidden)) &&
                    (it.id in savedIds || rec.shortFits(it, it.id in discovered || it.channelId in session.knownChannels))
            }
            if (discoveryOnly) arrangeDiscoveredShorts(candidates, previous, watched,
                session.recent, session.knownChannels)
            else arrangeShorts(rec.rank(candidates) { it.id !in savedIds }, previous, watched, session.recent,
                discovered, session.knownChannels, impressions, rec.tuning.discovery)
        }
    }

    private fun publishShorts(session: ShortSession, ordered: List<Video>, limit: Int?) {
        val available = ordered.filterNot { it.id in a.shortPlayer.unavailableShorts || it.channelId in a.videoCards.hiddenIds || library.isDisliked(it.id) }
        val next = if (limit == null) available else available.take(limit)
        session.items += next
        next.mapTo(session.published, Video::id)
        if (limit == null) session.pending.clear() else next.forEach { session.pending.remove(it.id) }
    }

    fun loadShortPage(session: ShortSession, retry: Boolean = false, preferBuffered: Boolean = false) {
        if (session.loading || !session.hasMore || (!retry && session.failure != null)) return
        // Fenêtre façon Instagram : dans le lecteur, pas plus d’une vingtaine de Shorts d’avance en mémoire.
        if (!retry && a.screen == Screen.SHORT_PLAYER && a.shortPlayer.shortPlayerSession === session &&
            session.items.size - a.shortPlayer.shortIndex > SHORT_WINDOW) return
        if (System.currentTimeMillis() < session.retryAt) {
            if (retry && !session.retryScheduled) notice("YouTube limite encore les requêtes. Réessaie dans un instant.")
            return
        }
        session.loading = true
        session.failure = null
        if (shortSession === session) shortSessionChanged?.invoke()
        val useBuffered = preferBuffered && !session.warmingUp && session.mode == ShortFeedMode.FOR_YOU
        shortWorker.execute {
            val result = session.source.load(useBuffered)
            a.runOnUiThread {
                if (a.isDestroyed) return@runOnUiThread
                session.failure = result.failure
                session.hasMore = result.hasMore
                val http = result.failure as? GoogleHttpFailure
                if (http?.status == 429) session.retryAt = http.retryAt ?: (System.currentTimeMillis() + 60_000)
                if (http?.status != 429) session.sourcesRead++
                result.videos.filterNot { it.id in session.published }.forEach { session.pending.putIfAbsent(it.id, it) }
                session.discoveryIds.addAll(result.exploration)
                val warmUp = session.warmingUp && session.hasMore && http?.status != 429
                val limit = if (warmUp) (2 - session.items.size).coerceAtLeast(0) else null
                if (limit == 0 || session.pending.isEmpty()) {
                    finishShortPage(session, warmUp)
                    return@runOnUiThread
                }
                val compute = shortOrder(session)
                a.home.rankingWorker.execute {
                    val ordered = compute()
                    a.runOnUiThread publish@{
                        if (a.isDestroyed) return@publish
                        publishShorts(session, ordered, limit)
                        finishShortPage(session, warmUp)
                    }
                }
            }
        }
    }

    private fun finishShortPage(session: ShortSession, warmUp: Boolean) {
        session.loading = false
        val retrying = session.failure != null && scheduleShortRetry(session)
        if (session.failure == null) session.autoRetries = 0
        if (shortSession === session) shortSessionChanged?.invoke()
        if (shortsAutoOpen && a.screen == Screen.SHORTS && shortSession === session && session.items.isNotEmpty()) {
            playShortsTab(session)
            return
        }
        val activeGrid = a.screen == Screen.SHORTS && shortSession === session && !shortSearching
        val activePlayer = a.screen == Screen.SHORT_PLAYER && (a.shortPlayer.shortPlayerSession === session || a.shortPlayer.shortTail === session)
        if (warmUp && (activeGrid || activePlayer)) {
            loadShortPage(session, retry = true)
            return
        }
        if (a.screen == Screen.SHORT_PLAYER && a.shortPlayer.shortPlayerSession == null && a.shortPlayer.shortTail === session) {
            a.shortPlayer.extendShortPlaylist()
            if (a.shortPlayer.pendingShortAdvance == a.shortPlayer.shortIndex && a.shortPlayer.shortIndex + 1 in a.shortPlayer.shortPlaylist.indices) {
                a.shortPlayer.pendingShortAdvance = null
                a.shortPlayer.moveShort(1)
            }
        }
        if (a.screen == Screen.SHORT_PLAYER && a.shortPlayer.shortPlayerSession === session && a.shortPlayer.pendingShortAdvance == a.shortPlayer.shortIndex) {
            a.shortPlayer.pendingShortAdvance = null
            if (a.shortPlayer.shortIndex + 1 in session.items.indices || session.hasMore && session.failure == null) a.shortPlayer.moveShort(1)
            else if (retrying) {
                // La nouvelle tentative avancera d’elle-même dès que la suite arrive.
                a.shortPlayer.pendingShortAdvance = a.shortPlayer.shortIndex
                notice("Connexion difficile, nouvelle tentative…", short = true)
            }
            else if (session.failure != null) notice("La suite des Shorts est momentanément indisponible.")
            else notice("Tu as atteint la fin des Shorts disponibles.")
        }
        if (a.screen == Screen.SHORTS && shortSession === session && session.failure == null) {
            a.pageScroll.readingOrigin?.post {
                if (shortSession === session && a.screen == Screen.SHORTS && !shortSearching) {
                    if (session.items.size < 20) loadShortPage(session, preferBuffered = true) else a.pageScroll.checkNearBottom()
                }
            }
        }
    }
}
