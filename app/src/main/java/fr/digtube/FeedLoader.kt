package fr.digtube

import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors

/** Chaînes vérifiées (flux public, une petite requête chacune) à chaque chargement du fil. */
private const val LIGHT_SOURCES = 80
/** Chaînes chargées en entier (durées, vues, Shorts) par chargement : celles qui ont du nouveau. */
private const val FULL_SOURCES = 16

/** Chargement du fil : 3 chaînes à la fois (ménage youtube.com), sur leur propre file. */
private data class FeedCheck(val channel: String, val result: Result<Pair<String, List<Video>>>)

/** Lecture des chaînes suivies et aimées pour le fil : vérification légère, puis chargement complet de celles qui ont du nouveau. */
internal class FeedLoader(a: MainActivity) : Ui(a) {
    var refreshRound = 0
    var feedCache: List<Video>? = null
    val feedPool = Executors.newFixedThreadPool(3)
    /** Tour d’actualisation déjà servi par une vérification : un nouveau « tirer pour actualiser » raccourcit le délai. */
    private var feedRoundChecked = -1
    val channelIndex by lazy { ChannelIndex(a) }
    private val feedHandler by lazy { Handler(a.mainLooper) }
    /** Fil frais en attente derrière la pastille « Nouvelles vidéos » : adopté si tu quittes l’accueil sans la toucher. */
    var pendingFreshFeed: List<Video>? = null

    /** Fil du lancement précédent affiché, fil frais reçu en arrière-plan mais pas encore montré. */
    var feedFromSnapshot = false
    var snapshotTried = false
    var freshFeedPill: View? = null
    var homeFeedShelf: LinearLayout? = null

    fun startFeedRotation() {
        Recommender.shuffleSeed = System.nanoTime()
        a.home.feedImpressions = library.impressions()
        a.shortsScreen.recentShortExposures = library.recentShorts()
    }

    fun sources(): List<String> {
        // Les chaînes les mieux notées par l’algorithme passent en premier dans la limite des flux chargés.
        val recommender = library.recommender()
        return (library.channels().map(Channel::id) + library.likedChannels().map(LikedChannel::id) +
            library.liked().map(Video::channelId))
            .filter(YouTubeLinks::isChannelId).distinct()
            .sortedByDescending(recommender::channelScore)
    }

    /** Trois requêtes en vol. Une chaîne prête peut alimenter le fil pendant les autres vérifications. */
    fun fetchFeed(status: View?, done: (List<Video>) -> Unit) {
        val catalog = Catalog(library.apiKey)
        val all = sources().ifEmpty { listOf("UCLA_DiR1FfKNvjuUpBHmylQ", "UC_x5XG1OV2P6uZZ5FSM9Ttw") }
        // Une actualisation manuelle réduit le délai de vérification à cinq minutes.
        val manual = refreshRound > 0 && refreshRound != feedRoundChecked
        feedRoundChecked = refreshRound
        val favourites = library.likedChannels().mapTo(HashSet(), LikedChannel::id)
        val followed = library.channels().mapTo(HashSet(), Channel::id)
        val now = System.currentTimeMillis()
        val views = library.watched().filter { now - it.at < 30L * 86_400_000 && it.quickSkips < .6 }
            .groupingBy { it.video.channelId }.eachCount()
        val ids = all.take(LIGHT_SOURCES)
        val background = status == null
        val expected = a.generation
        val index = channelIndex
        val round = refreshRound
        val restoreCatalog = background && feedFromSnapshot
        var restoredOnly = false
        var targets = 0
        var later = emptyList<String>()
        var lightDone = false
        var arrived = 0
        var fullOk = 0
        var shown = false
        var waited = false
        var renderPending = false
        fun current() = expected == a.generation && !a.isDestroyed
        fun adoptSources() {
            // Suite du fil (en approchant du bas) : les chaînes encore à charger en entier.
            val complete = ids.filter(index::isComplete)
            val ordered = complete + later + all.filter { it !in complete && it !in later }
            if (a.home.feedSources != ordered) {
                a.home.feedSources = ordered
                a.home.feedSourceOffset = complete.size
                a.home.feedExhausted = false
            }
        }
        fun publish() {
            val videos = index.ready()
            Log.d("DigTubeFeed", "déclencheur : fil chargé (${videos.size} vidéos)")
            feedCache = videos
            videos.forEach { a.knownVideos.put(it.id, it) }
            done(videos)
        }
        fun firstShow(failed: Boolean) {
            shown = true
            if (!failed) adoptSources()
            // L’animation laisse la place au fil, ou à un message si rien n’a pu être chargé.
            (status?.parent as? ViewGroup)?.let { parent ->
                val position = parent.indexOfChild(status)
                parent.removeView(status)
                if (failed) parent.addView(column().also { holder ->
                    empty(holder, Glyph.REFRESH, "Fil indisponible pour le moment. Tire la page vers le bas pour réessayer.")
                }, position)
            }
            if (failed) done(emptyList()) else publish()
            a.pageScroll.restorePosition()
        }
        fun finished() = lightDone && arrived == targets
        fun maybeShow() {
            if (shown || background || !current()) return
            val ready = !index.isEmpty()
            when {
                finished() -> firstShow(failed = !ready)
                ready && (fullOk >= 3 || waited || (lightDone && arrived == 0)) -> firstShow(false)
            }
        }
        fun wrapUp() {
            if (a.isDestroyed) return
            a.imageLoader.images.execute { index.save() }
            if (round != refreshRound) return
            if (background) {
                adoptSources()
                val complete = index.ready()
                if (restoredOnly && current()) {
                    feedFromSnapshot = false
                    feedCache = complete
                    complete.forEach { a.knownVideos.put(it.id, it) }
                    homeFeedShelf?.let { a.home.renderFeed(it, complete) }
                } else done(complete)
                return
            }
            if (!current()) {
                // Écran quitté entre-temps : le fil sert quand même au retour sur l’accueil.
                if (feedCache == null && !index.isEmpty()) { adoptSources(); feedCache = index.ready() }
                return
            }
            if (!shown) { maybeShow(); return }
            adoptSources()
            if (!renderPending) { renderPending = true; feedHandler.post { renderPending = false; if (current()) publish() } }
        }
        fun onFull() {
            if (a.isDestroyed) return
            arrived++
            if (finished()) { wrapUp(); return }
            if (background || !current()) return
            if (!shown) { maybeShow(); return }
            if (!renderPending) {
                renderPending = true
                feedHandler.postDelayed({ renderPending = false; if (current()) publish() }, 600L)
            }
        }
        Thread {
            // Chaînes plus suivies ni aimées : retirées de l’index avec leurs vidéos.
            index.retain(all)
            // YouTube vient de demander une vérification anti-robot : rien n’est redemandé, le fil vient de l’index.
            val toCheck = if (YouTubeGuard.blocked) emptyList() else ids.filterNot { id ->
                val interval = checkInterval(manual, id in favourites, id in followed, views[id] ?: 0, index.latest(id), now)
                index.checkedWithin(id, interval)
            }
            if (restoreCatalog && toCheck.isNotEmpty()) {
                val restored = index.ready()
                a.runOnUiThread {
                    if (current() && feedFromSnapshot && restored.isNotEmpty()) {
                        feedCache = restored
                        restored.forEach { a.knownVideos.put(it.id, it) }
                        homeFeedShelf?.let { a.home.renderFeed(it, restored) }
                    }
                }
            }
            val checks = ExecutorCompletionService<FeedCheck>(feedPool)
            val remaining = toCheck.iterator()
            var pending = 0
            fun submitNext() {
                if (!remaining.hasNext() || YouTubeGuard.blocked || a.isDestroyed) return
                val id = remaining.next()
                checks.submit { FeedCheck(id, runCatching { catalog.feed(id) }) }
                pending++
            }
            repeat(3) { submitNext() }
            val deferred = mutableListOf<String>()
            var scheduled = 0
            while (pending > 0) {
                val (id, result) = checks.take().get()
                pending--
                val needsFull = result.fold({ (name, videos) -> index.mergeLight(id, name, videos) },
                    { !index.isComplete(id) })
                if (needsFull && !YouTubeGuard.blocked && !a.isDestroyed) {
                    if (scheduled < FULL_SOURCES) {
                        scheduled++
                        a.runOnUiThread { targets++ }
                        feedPool.execute {
                            val loaded = !YouTubeGuard.blocked && runCatching {
                                index.mergeFull(id, catalog.uploads(id, result.getOrNull()?.second))
                            }.isSuccess
                            a.runOnUiThread {
                                if (loaded) fullOk++
                                onFull()
                            }
                        }
                    } else deferred += id
                }
                submitNext()
            }
            a.runOnUiThread {
                restoredOnly = restoreCatalog && toCheck.isEmpty()
                later = deferred.sortedByDescending(index::latest)
                lightDone = true
                if (finished()) wrapUp() else maybeShow()
            }
        }.start()
        if (!background) feedHandler.postDelayed({ waited = true; maybeShow() }, 1500)
    }

    /**
     * Le fil frais est arrivé alors que l’accueil montrait celui du lancement précédent : s’il apporte des nouveautés,
     * une pastille « Nouvelles vidéos » attend ton toucher, même en haut de page (rien ne bouge tout seul) ; sinon le
     * fil est mis à jour en gardant les premières cartes à leur place.
     */
    fun offerFreshFeed(shelf: LinearLayout, fresh: List<Video>, manual: Boolean = false) {
        feedFromSnapshot = false
        val available = fresh.ifEmpty { feedCache.orEmpty() }
        available.forEach { a.knownVideos.put(it.id, it) }
        val shownIds = feedCache.orEmpty().mapTo(HashSet(), Video::id)
        val added = available.count { it.id !in shownIds && !it.explicitShort }
        // keepHead : rien de nouveau, les cartes du haut restent où elles sont (pas de vidéos qui changent sous tes yeux).
        fun apply(keepHead: Boolean = false) {
            freshFeedPill?.let { (it.parent as? ViewGroup)?.removeView(it) }
            freshFeedPill = null
            pendingFreshFeed = null
            if (!keepHead) a.home.feedHead = emptyList()
            Log.d("DigTubeFeed", "déclencheur : fil frais après le fil gardé (${available.size} vidéos, en-tête gardé : $keepHead)")
            feedCache = available
            if (a.screen == Screen.HOME && shelf.isAttachedToWindow) a.home.renderFeed(shelf, available)
        }
        // Sur l’accueil, les nouveautés attendent toujours ton toucher sur la pastille, même en haut de page :
        // le fil affiché ne se réordonne jamais tout seul.
        val scrolled = (a.pageScroll.readingOrigin?.scrollY ?: 0) > 0
        if (a.screen != Screen.HOME || !shelf.isAttachedToWindow || (added == 0 && !scrolled)) {
            apply(keepHead = added == 0 && !manual)
            return
        }
        val root = a.findViewById<FrameLayout>(android.R.id.content) ?: return apply()
        val caption = if (added == 0) "Afficher le fil actualisé"
            else "↑  $added nouvelle${if (added > 1) "s" else ""} vidéo${if (added > 1) "s" else ""}"
        val pill = label(caption, 14, onAccent, true).apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(fillStart, fillEnd)).apply {
                cornerRadius = dp(18).toFloat()
            }
            setPadding(dp(18), dp(10), dp(18), dp(10))
            elevation = dp(8).toFloat()
            isFocusable = true
            setOnClickListener {
                apply()
                a.pageScroll.readingOrigin?.smoothScrollTo(0, 0)
            }
        }
        freshFeedPill?.let { (it.parent as? ViewGroup)?.removeView(it) }
        freshFeedPill = pill
        pendingFreshFeed = available
        root.addView(pill, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(HEADER_HEIGHT + 14)
        })
        pill.translationY = -dp(40).toFloat()
        pill.alpha = 0f
        LikeEffect.runFrames(260, { t -> pill.translationY = -dp(40) * (1 - t); pill.alpha = t })
    }

    fun invalidateFeed() { feedCache = null }
}
