package fr.digtube

import android.app.PictureInPictureParams
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.Rational
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Collections

/** Lecture des vidéos : lecteur direct ou YouTube, suivi du visionnage, plein écran et fenêtre flottante. */
internal class Player(a: MainActivity) : Ui(a) {
    @Volatile var player: WebView? = null
    /** Lecteur « flux direct » (ExoPlayer), utilisé à la place de la WebView quand l’option est activée. */
    @Volatile var direct: DirectPlayer? = null
    var directFullscreen = false
        private set
    /** Vue vidéo sortie de la page (plein écran direct ou picture-in-picture) et sa place d’origine. */
    private var lifted: Triple<View, ViewGroup, ViewGroup.LayoutParams>? = null
    var playbackWatch: PlaybackWatch? = null
    private var playbackVideo: Video? = null
    private var playbackEntry: Int? = null
    private var nextResumeCheckpoint = 0.0
    private var lastPlaybackState: PlaybackWatch.State? = null
    var fullscreen: View? = null
    private var chromeCallback: WebChromeClient.CustomViewCallback? = null
    var directControls: DirectControls? = null

    /** Vidéo pour laquelle le flux direct a échoué : on la relit avec le lecteur YouTube intégré. */
    private var directRefused: String? = null
    private val playerPage by lazy { a.assets.open("youtube_player.html").bufferedReader().use { it.readText() } }
    val feedPreview by lazy {
        FeedPreview(dp(200), warm = { video, valid ->
            val network = a.getSystemService(ConnectivityManager::class.java)
            if (!library.directPlayback || network?.isActiveNetworkMetered != false || YouTubeGuard.blocked) null
            else {
                val quality = minOf(library.directQuality, 480)
                PreviewTask {
                    runCatching {
                        check(valid() && !YouTubeGuard.blocked)
                        val info = Extraction.stream(video.id, valid)
                        check(valid())
                        DirectMediaFactory(a.applicationContext, quality).build(info, false)
                    }
                }.also { a.netPool.execute(it) }
            }
        }) { video, preparation, active ->
            if (library.directPlayback) {
                // Flux direct : la vidéo seule, sans titre, logo ni bandeau YouTube par-dessus.
                DirectPreviewSurface(DirectPlayer(a, video, 0.0, minOf(library.directQuality, 480),
                    onFailure = { active(false) }, onTick = {}, onRelated = { list -> RelatedFeed.remember(video.id, list); a.remember(list) },
                    mode = DirectPlayer.Mode.PREVIEW, previewTask = preparation, onStarted = { active(true) }, onEnded = { active(false) }))
            } else {
                val url = playerUrl(video.id, preview = true)
                WebPreviewSurface(createPlayer(url, active)) { web -> loadPlayer(web, url) }
            }
        }
    }
    var watchBack = Screen.HOME
    var watchBackY = 0

    /** Miniatures déjà analysées pendant cette session (verticales ou non). */
    val formatChecked = Collections.synchronizedSet(HashSet<String>())
    private var upNextRefresh: (() -> Unit)? = null

    /** « Picture-in-picture » du menu d’une vidéo : la lecture s’ouvre puis passe en mini-lecteur dès qu’elle démarre. */
    var pipWhenPlaying = false
    private var webDiagnosticStart: Long? = null
    var lastWebPosition: Double? = null
    private var webViewWarm = false

    private fun playerUrl(videoId: String, preview: Boolean = false, startAt: Double = 0.0): String =
        "https://${a.packageName}/player.html?video=$videoId" +
            (if (preview) "&preview=1" else if (startAt > 0) "&start=$startAt" else "")

    private fun createPlayer(pageUrl: String, onPreviewState: ((Boolean) -> Unit)? = null): WebView {
        val web = WebView(a)
        web.setBackgroundColor(Color.BLACK)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.useWideViewPort = true
        web.settings.allowFileAccess = false
        web.settings.allowContentAccess = false
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                val uri = request.url
                if (onPreviewState == null && request.hasGesture() && uri.scheme == "https") a.openExternal(uri)
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                if (message.sourceId() == pageUrl && onPreviewState != null) {
                    when (message.message()) {
                        "DigTubePlayback:previewStarted" -> onPreviewState(true)
                        "DigTubePlayback:unavailable", "DigTubePlayback:previewEnded" -> onPreviewState(false)
                    }
                    if (message.message().startsWith("DigTubePlayback:")) return true
                }
                if (player == web && message.sourceId() == pageUrl) {
                    val missing = message.message() == "DigTubePlayback:missing"
                    val signal = if (missing) "DigTubePlayback:unavailable" else message.message()
                    if (signal == "DigTubePlayback:unavailable") Diagnostics.count("webErrors")
                    if (signal.startsWith("DigTubeWatch:")) {
                        if (a.inForeground) acceptPlayback(signal.removePrefix("DigTubeWatch:"))
                        return true
                    }
                    val paused = when (signal) {
                        "DigTubePlayback:paused" -> true
                        "DigTubePlayback:other", "DigTubePlayback:playing", "DigTubePlayback:unavailable" -> false
                        else -> return super.onConsoleMessage(message)
                    }
                    a.gestures.playerPaused = paused
                    updatePictureInPicture()
                    // Un état transitoire après une erreur ne signifie pas que la vidéo est repartie.
                    when (signal) {
                        "DigTubePlayback:unavailable" -> {
                            a.shortPlayer.showShortError?.invoke(true)
                            if (missing && a.screen == Screen.SHORT_PLAYER) {
                                val id = playbackVideo?.id ?: return true
                                a.frame.post { if (player === web) a.shortPlayer.skipMissingShort(id) }
                            }
                        }
                        "DigTubePlayback:playing" -> a.shortPlayer.showShortError?.invoke(false)
                    }
                    return true
                }
                return super.onConsoleMessage(message)
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (onPreviewState != null || fullscreen != null) { callback.onCustomViewHidden(); return }
                a.frame.getChildAt(0).visibility = View.GONE
                fullscreen = view
                chromeCallback = callback
                a.frame.addView(view, FrameLayout.LayoutParams(-1, -1))
                applyPlayerSystemBars()
            }

            override fun onHideCustomView() {
                if (player == web) exitFullscreen()
            }
        }
        return web
    }

    private fun loadPlayer(web: WebView, pageUrl: String) =
        web.loadDataWithBaseURL(pageUrl, playerPage, "text/html", "UTF-8", null)

    private fun startPlayback(web: WebView, pageUrl: String) {
        web.post {
            if (player == web) loadPlayer(web, pageUrl)
        }
    }

    fun watch(video: Video, from: Screen, short: Boolean = false, startAt: Double = 0.0) {
        val selectedAt = SystemClock.elapsedRealtime()
        if (!short && video.explicitShort) {
            val playlist = (listOf(video) + a.home.savedShorts(a.feedLoader.feedCache.orEmpty())).distinctBy(Video::id)
            a.shortPlayer.openShorts(playlist, 0, from, startAt)
            return
        }
        if (a.screen != Screen.WATCH && a.screen != Screen.SHORT_PLAYER) watchBackY = a.pageScroll.readingOrigin?.scrollY ?: 0
        watchBack = from
        a.show(if (short) Screen.SHORT_PLAYER else Screen.WATCH)
        webDiagnosticStart = if (Diagnostics.enabled) selectedAt else null
        playbackVideo = video.copy(explicitShort = short || video.explicitShort)
        playbackWatch = PlaybackWatch()
        lastPlaybackState = null
        nextResumeCheckpoint = playbackTime() + 15
        if (short) a.shortsScreen.noteShortExposures(setOf(video.id))
        val pageUrl = playerUrl(video.id, startAt = startAt)
        if (short) {
            if (library.directPlayback && directRefused != video.id) {
                val preload = a.shortPlayer.shortPreload ?: ShortPreload(a.applicationContext) { a.shortPlayer.unavailableShorts.add(it) }.also { a.shortPlayer.shortPreload = it }
                val staged = preload.take(video.id, library.directQuality, fromStart = startAt <= 0.0)
                lateinit var shortPlayer: DirectPlayer
                shortPlayer = DirectPlayer(a, video, startAt, library.directQuality,
                    onFailure = { message ->
                        a.frame.post {
                            if (direct === shortPlayer && a.screen == Screen.SHORT_PLAYER) {
                                if (shortPlayer.removed && a.shortPlayer.skipMissingShort(video.id)) return@post
                                val resumeAt = shortPlayer.position.takeIf { shortPlayer.hasRenderedFrame } ?: startAt
                                directRefused = video.id
                                if (message == YouTubeGuard.MESSAGE) a.captureTools.retryBanner(message) {
                                    directRefused = null
                                    watch(video, watchBack, true, resumeAt)
                                } else notice("$message Retour au lecteur YouTube.", short = true)
                                watch(video, watchBack, true, resumeAt)
                            }
                        }
                    },
                    onTick = { signal ->
                        if (direct === shortPlayer) {
                            a.gestures.playerPaused = !signal.startsWith("PLAYING")
                            if (a.inForeground || a.isInPictureInPictureMode) acceptPlayback(signal)
                            a.shortPlayer.shortTick?.invoke(shortPlayer.position, shortPlayer.duration)
                            a.shortPlayer.prepareNextShort(video, shortPlayer)
                        }
                    },
                    onRelated = { list -> RelatedFeed.remember(video.id, list); a.remember(list) },
                    mode = DirectPlayer.Mode.SHORT,
                    // La première image du Short courant passe avant le chargement de la suite.
                    onStarted = { a.shortPlayer.prepareNextShort(video, shortPlayer) },
                    onEnded = { if (direct === shortPlayer) a.shortPlayer.advanceAtEnd() },
                    onInfo = { info -> if (direct === shortPlayer) a.shortPlayer.shortInfo?.invoke(info) },
                    onPlayingChanged = { playing -> if (direct === shortPlayer) { a.gestures.playerPaused = !playing; a.gestures.showFrameTools(playing) } },
                    shortPreload = preload, prepared = staged, selectedAt = selectedAt)
                direct = shortPlayer
                shortPlayer.setAutoAdvance(library.autoAdvanceShorts)
                a.shortPlayer.showShortPlayer(shortPlayer.view, null, video)
                // Short : la barre va dans le calque d’interface, au-dessus de la zone d’appui pause / lecture.
                a.gestures.showFrameTools = a.gestures.frameTools(shortPlayer, video, dp(72), a.shortPlayer.shortChrome as? FrameLayout ?: shortPlayer.view)
                shortPlayer.start()
                return
            }
            a.shortPlayer.shortPreload?.discard()
            val web = createPlayer(pageUrl)
            player = web
            a.shortPlayer.showShortPlayer(web, web, video)
            startPlayback(web, pageUrl)
            return
        }

        val viewport = MediaFrame(a, 16f / 9f, dp(200), dp(378))
        viewport.setBackgroundColor(Color.BLACK)
        a.body.addView(viewport, LinearLayout.LayoutParams(-1, -2))
        fun useWebPlayer(position: Double = startAt) {
            val url = playerUrl(video.id, startAt = position)
            val web = createPlayer(url)
            player = web
            viewport.addView(web, FrameLayout.LayoutParams(-1, -1))
            startPlayback(web, url)
            updatePictureInPicture()
        }
        if (library.directPlayback) {
            lateinit var directPlayer: DirectPlayer
            directPlayer = DirectPlayer(a, video, startAt, library.directQuality, selectedAt = selectedAt,
                onFailure = { message ->
                    if (direct === directPlayer) {
                        val resumeAt = directPlayer.position.takeIf { directPlayer.hasRenderedFrame } ?: startAt
                        if (directFullscreen) setDirectFullscreen(false)
                        dropVideo()
                        direct = null
                        viewport.removeView(directPlayer.view)
                        directPlayer.release()
                        if (message == YouTubeGuard.MESSAGE) a.captureTools.retryBanner(message) { watch(video, watchBack, false, resumeAt) }
                        else notice("$message Retour au lecteur YouTube.")
                        useWebPlayer(resumeAt)
                    }
                },
                onTick = { signal -> if (direct === directPlayer && (a.inForeground || a.isInPictureInPictureMode)) acceptPlayback(signal) },
                onRelated = { list -> RelatedFeed.remember(video.id, list); a.remember(list); if (direct === directPlayer) upNextRefresh?.invoke() },
                onPlayingChanged = { playing -> if (direct === directPlayer) {
                    a.gestures.playerPaused = !playing; a.gestures.showFrameTools(playing)
                    if (playing && pipWhenPlaying) { pipWhenPlaying = false; enterPictureInPictureNow() }
                } })
            direct = directPlayer
            // Commandes maison : icônes sur la vidéo, barre rouge par chapitres, pas de bandeau sombre.
            val controls = DirectControls(a, directPlayer,
                isFullscreen = { directFullscreen },
                onFullscreen = { setDirectFullscreen(!directFullscreen) },
                onPip = { enterPictureInPictureNow() },
                onCapture = { a.captureTools.captureShortFrame(directPlayer.view, video, a.motion.tapped) {} },
                onQuality = { height ->
                    library.directQuality = height
                    notice("Qualité maximale : ${if (height == 2160) "4K" else "${height}p"}.", short = true)
                    watch(video, watchBack, startAt = directPlayer.position)
                },
                onPortrait = {
                    // Vidéo verticale lue comme un Short, au même moment ; la suite vient du fil Shorts.
                    val at = directPlayer.position
                    if (directFullscreen) setDirectFullscreen(false)
                    a.shortPlayer.openShorts(listOf(video), 0, watchBack, startAt = at)
                },
                onVisibility = { if (direct === directPlayer) a.gestures.showFrameTools(!a.gestures.playerPaused) })
            directControls = controls
            // D’abord les commandes, puis la barre image par image par-dessus (sinon elle ne recevrait pas les touchers).
            controls.attach()
            a.gestures.showFrameTools = a.gestures.frameTools(directPlayer, video, dp(8), covered = { controls.visible })
            viewport.addView(directPlayer.view, FrameLayout.LayoutParams(-1, -1))
            directPlayer.start()
            a.sponsorSkips.sponsorBlock(directPlayer, video)
            a.sponsorSkips.showPaidPromotion(directPlayer, video)
            updatePictureInPicture()
        } else {
            useWebPlayer()
        }

        val panel = column().apply { setPadding(dp(16), dp(14), dp(16), dp(20)) }
        a.body.addView(panel)
        val heading = label(video.label, 20, textColor, true).apply { typeface = Typeface.create("sans-serif", Typeface.BOLD) }
        panel.addView(heading)
        // Comme sur YouTube : vues · date · hashtags puis « plus », qui ouvre la description complète.
        val attribution = label("", 13, muted).apply {
            setPadding(0, dp(4), 0, dp(12))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            isFocusable = true
            background = ripple(Color.TRANSPARENT, 6)
        }
        panel.addView(attribution)
        var current = video
        fun paintAttribution() {
            val about = Extraction.about(current.id)
            val tags = about?.let { a.videoDetails.hashtags(it) }.orEmpty().take(2).joinToString("  ")
            val likes = about?.likes?.takeIf { it >= 0 }?.let { a.shortPlayer.compactCount(it) + " J’aime" }.orEmpty()
            val text = SpannableStringBuilder(listOf(likes, a.videoCards.metadata(current, withChannel = false), tags)
                .filter(String::isNotBlank).joinToString("  "))
            val start = text.length
            text.append(if (text.isEmpty()) "Description" else "  plus")
            text.setSpan(StyleSpan(Typeface.BOLD), start, text.length, 0)
            text.setSpan(ForegroundColorSpan(textColor), start, text.length, 0)
            attribution.text = text
            attribution.contentDescription = "Afficher la description"
        }
        paintAttribution()
        attribution.setOnClickListener { a.videoDetails.showDescription(current) }
        // Lecteur direct : les infos arrivent avec la vidéo (même requête) ; on attend qu’elles soient là.
        var paintChapters: () -> Unit = {}
        if (direct != null) a.netPool.execute {
            Extraction.loadAbout(video.id)
            a.runOnUiThread { if (!a.isDestroyed && attribution.isAttachedToWindow) { paintAttribution(); paintChapters() } }
        }
        val creator = row()
        val creatorSlot = FrameLayout(a)
        fun creatorAvatar() {
            creatorSlot.removeAllViews()
            creatorSlot.addView(a.avatars.avatar(current.channelId, current.channel, 42), FrameLayout.LayoutParams(dp(42), dp(42)))
        }
        creatorAvatar()
        creator.addView(creatorSlot, LinearLayout.LayoutParams(dp(42), dp(42)))
        val name = label(video.channel.ifBlank { "YouTube" }, 16, textColor, true).apply {
            setPadding(dp(12), 0, dp(6), 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setOnClickListener {
                if (YouTubeLinks.isChannelId(current.channelId)) a.channelsScreen.openChannel(Channel(current.channelId, current.channel))
            }
        }
        creator.addView(name, LinearLayout.LayoutParams(0, -2, 1f))
        val followSlot = FrameLayout(a)
        fun followButton() {
            followSlot.removeAllViews()
            val id = current.channelId
            if (!YouTubeLinks.isChannelId(id)) return
            followSlot.addView(a.avatars.followToggle(Channel(id, current.channel.ifBlank { id })) { followButton() })
        }
        followButton()
        creator.addView(followSlot)
        panel.addView(creator)
        val actions = row().apply { setPadding(0, dp(10), 0, 0) }
        actions.addView(pillAction(if (library.isLiked(video.id)) Glyph.HEART_FILLED else Glyph.HEART, "J’aime",
            if (library.isLiked(video.id)) heart else textColor) { view ->
            val liked = library.toggleLike(current)
            a.feedLoader.feedCache = null
            updatePill(view, if (liked) Glyph.HEART_FILLED else Glyph.HEART, if (liked) "J’aime" else "J’aime", if (liked) heart else textColor)
            a.motion.likeBurst(view, liked)
        })
        actions.addView(pillAction(Glyph.DISLIKE, if (library.isDisliked(video.id)) "Écartée" else "Pas pour moi",
            if (library.isDisliked(video.id)) accent else textColor) { view ->
            val now = library.toggleDislike(current)
            updatePill(view, Glyph.DISLIKE, if (now) "Écartée" else "Pas pour moi", if (now) accent else textColor)
            a.motion.dislikeNudge(view, now)
            notice(if (now) "Noté : moins de vidéos comme celle-ci." else "Vidéo rétablie.", short = true)
        })
        // Questions à l’IA sur la vidéo (seulement si un modèle est configuré dans Réglages → Assistant IA).
        if (library.ai.ready) actions.addView(pillAction(Glyph.SPARK, "Demander à l’IA") {
            a.videoChat.open(current) { seconds -> a.gestures.seekWatch(seconds) }
        })
        actions.addView(pillAction(Glyph.SHARE, "Partager") { a.videoDetails.share(current) })
        actions.addView(pillAction(Glyph.SAVE, "Enregistrer") { a.libraryScreen.chooseLocalPlaylist(current) })
        actions.addView(pillAction(Glyph.DOWNLOAD, "Télécharger") { a.downloads.open(current) })
        if (a.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE))
            actions.addView(pillAction(Glyph.PIP, "Mini-lecteur") { enterPictureInPictureNow() })
        actions.addView(pillAction(Glyph.EXTERNAL, "YouTube") { a.openExternal(a.videoDetails.videoUri(current)) })
        panel.addView(HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(actions) })
        // Bouton « Chapitres » en tête des actions, seulement si la vidéo en a (YouTube ou description).
        var chapterPill: TextView? = null
        paintChapters = {
            val chapters = Extraction.about(current.id)?.chapters?.takeIf { it.size > 1 }
                ?: Chapters.fromDescription(current.description)
            if (chapters.size > 1) {
                val text = "Chapitres · ${chapters.size}"
                val pill = chapterPill ?: pillAction(Glyph.LIST, text) {}.also { pill ->
                    chapterPill = pill
                    actions.addView(pill, 0)
                    if (!a.motion.motionOff()) { pill.alpha = 0f; pill.animate().alpha(1f).setDuration(200).start() }
                }
                pill.text = text
                pill.contentDescription = "Chapitres de la vidéo (${chapters.size})"
                pill.setOnClickListener {
                    val playing = direct?.takeIf { a.screen == Screen.WATCH }
                    a.videoDetails.showChapters(chapters, playing?.position) { chapter -> a.gestures.seekWatch(chapter.start) }
                }
            }
        }
        paintChapters()
        a.videoDetails.resolveVideo(video) { details ->
            current = details
            heading.text = current.label
            name.text = current.channel.ifBlank { "YouTube" }
            paintAttribution()
            paintChapters()
            creatorAvatar()
            followButton()
        }
        a.videoDetails.comments(panel, video)
        val upNext = column()
        panel.addView(upNext)
        fun fillUpNext() {
            val picks = upNextPicks(video)
            upNext.removeAllViews()
            if (picks.isEmpty()) return
            gap(upNext)
            section(upNext, "À regarder ensuite", null)
            picks.forEach { a.videoCards.compactRow(upNext, it, from, showChannel = true) }
        }
        fillUpNext()
        // Les vidéos liées (autres créateurs) arrivent avec le flux direct : la liste est alors complétée.
        upNextRefresh = { if (upNext.isAttachedToWindow) { fillUpNext(); checkUpNextFormats(video) } }
        checkUpNextFormats(video)
    }

    /**
     * Analyse en arrière-plan les miniatures des vidéos proposées : une vidéo verticale (bandes noires sur les côtés)
     * est retirée de « À regarder ensuite » et remplacée par la suivante, analysée à son tour.
     */
    private fun checkUpNextFormats(video: Video) {
        val todo = upNextPicks(video).filter { it.id !in formatChecked }
        if (todo.isEmpty()) return
        a.imageLoader.images.execute {
            val found = todo.filter { candidate ->
                formatChecked.add(candidate.id)
                val url = candidate.thumbnail.takeIf { it.startsWith("https://") } ?: "https://i.ytimg.com/vi/${candidate.id}/hqdefault.jpg"
                val bitmap = a.imageLoader.thumbnails.get(url) ?: a.imageLoader.imageStore.read(ImageKind.VIDEOS, url)
                    ?: runCatching { connect(url) { it.readBytes() } }.getOrNull()?.let { bytes ->
                        a.imageLoader.imageStore.decode(ImageKind.VIDEOS, bytes)
                            ?.also { a.imageLoader.imageStore.write(ImageKind.VIDEOS, url, bytes); a.imageLoader.thumbnails.put(url, it) }
                    }
                bitmap != null && runCatching { VerticalThumbs.isVertical(bitmap) }.getOrDefault(false)
            }.map(Video::id)
            if (found.isEmpty()) return@execute
            library.addVertical(found)
            a.runOnUiThread { if (!a.isDestroyed) upNextRefresh?.invoke() }
        }
    }

    /**
     * « À regarder ensuite » varié : vidéos du fil, découvertes et vidéos liées (YouTube) mélangées, en excluant
     * celles déjà vues, écartées ou de chaînes masquées. Au plus 2 de la chaîne en cours et 1 par autre chaîne
     * (assoupli seulement s’il en manque), en privilégiant les vidéos récentes.
     */
    private fun upNextPicks(video: Video, count: Int = 10): List<Video> {
        val watched = library.watchedIds()
        val disliked = library.dislikedIds()
        val recentCutoff = System.currentTimeMillis() - 14L * 24 * 3600 * 1000
        val related = RelatedFeed.cached(video.id).orEmpty()
        // Formats longs uniquement : ni Short signalé, ni #shorts, ni vidéo plus courte que la durée maximale d’un Short
        // (réglage, 60 s au moins), ni Short gardé.
        val shortLimit = maxOf(library.shortMaxSeconds, 60).toLong()
        val savedShorts = library.shorts().mapTo(HashSet(), Video::id)
        val vertical = library.verticalIds()
        // Format vertical (repéré sur la miniature) : écarté aussi, quelle que soit sa durée.
        fun isShort(it: Video) = it.explicitShort || it.id in savedShorts || it.id in vertical ||
            (it.seconds?.let { s -> s in 1L..shortLimit } ?: false) || it.title.contains("#short", ignoreCase = true)
        val pool = library.rank(a.feedLoader.feedCache.orEmpty() + a.home.discoveryCache.orEmpty() + a.home.feedExtra + related + a.searchScreen.searchResults.items)
            .filter { it.id != video.id && !isShort(it) && it.id !in watched && it.id !in disliked && it.channelId !in a.videoCards.hiddenIds }
            .distinctBy(Video::id)
        // Les nouveautés (moins de 2 semaines) passent devant, l’ordre du classement est gardé à l’intérieur.
        val (fresh, older) = pool.partition { (it.publishedInstant?.toEpochMilli() ?: 0) >= recentCutoff }
        val ordered = fresh + older
        val result = ArrayList<Video>()
        val perChannel = HashMap<String, Int>()
        for (limit in 1..3) {
            for (candidate in ordered) {
                if (result.size >= count) break
                if (candidate in result) continue
                val key = candidate.channelId.ifBlank { candidate.channel }
                val cap = if (key == video.channelId) limit + 1 else limit
                if ((perChannel[key] ?: 0) >= cap) continue
                perChannel[key] = (perChannel[key] ?: 0) + 1
                result += candidate
            }
            if (result.size >= count) break
        }
        return result
    }

    fun exitFullscreen() {
        val view = fullscreen ?: return
        fullscreen = null
        a.frame.removeView(view)
        a.frame.getChildAt(0)?.visibility = View.VISIBLE
        applyPlayerSystemBars()
        chromeCallback?.onCustomViewHidden()
        chromeCallback = null
    }

    fun applyPlayerSystemBars() {
        // Android peut réserver la bande de la caméra même avec la barre d’état masquée.
        // La vidéo se centre sur la dalle entière, les boutons gardent leurs marges de sécurité.
        val cutout = if (a.screen == Screen.SHORT_PLAYER)
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
        val params = a.window.attributes
        if (params.layoutInDisplayCutoutMode != cutout) {
            params.layoutInDisplayCutoutMode = cutout
            a.window.attributes = params
        }
        val controller = a.window.insetsController ?: return
        val immersive = a.screen == Screen.SHORT_PLAYER || fullscreen != null || lifted != null
        val light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        val appearance = if (!immersive && a.resources.getBoolean(R.bool.light_bars)) light else 0
        controller.setSystemBarsAppearance(appearance, light)
        if (immersive) {
            controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsets.Type.systemBars())
        } else {
            controller.show(WindowInsets.Type.systemBars())
        }
    }

    fun playbackTime(): Double = SystemClock.elapsedRealtime() / 1000.0

    private fun acceptPlayback(signal: String) {
        val tracker = playbackWatch ?: return
        val video = playbackVideo ?: return
        val (kind, position, duration, rate) = signal.split('|', limit = 5).takeIf { it.size == 4 } ?: return
        val state = PlaybackWatch.State.entries.firstOrNull { it.name == kind } ?: return
        if (player != null) lastWebPosition = position.toDoubleOrNull()
        if (player != null && state == PlaybackWatch.State.PLAYING) {
            webDiagnosticStart?.let { start ->
                val key = if (a.screen == Screen.SHORT_PLAYER) "webPlaying_SHORT" else "webPlaying_WATCH"
                Diagnostics.duration(key, (SystemClock.elapsedRealtime() - start).toDouble())
            }
            webDiagnosticStart = null
        }
        val started = tracker.started
        val now = playbackTime()
        tracker.accept(state, now, position.toDoubleOrNull() ?: return,
            duration.toDoubleOrNull() ?: return, rate.toDoubleOrNull() ?: return)
        if (!started && tracker.started) {
            playbackEntry = library.recordWatch(a.knownVideos.get(video.id) ?: video, video.explicitShort)
        }
        if (state == PlaybackWatch.State.ENDED) {
            checkpointPlayback()
            if (player != null && lastPlaybackState != state) a.shortPlayer.advanceAtEnd()
        }
        else if (now >= nextResumeCheckpoint || (state == PlaybackWatch.State.STOP && lastPlaybackState != state)) {
            checkpointResume()
        }
        lastPlaybackState = state
    }

    fun checkpointPlayback() {
        val tracker = playbackWatch ?: return
        val video = playbackVideo ?: return
        val entry = playbackEntry ?: return
        library.recordPlayback(video.id, entry, tracker.result())
        checkpointResume()
    }

    private fun checkpointResume() {
        val video = playbackVideo?.takeUnless(Video::explicitShort) ?: return
        val tracker = playbackWatch ?: return
        nextResumeCheckpoint = playbackTime() + 15
        // Le lecteur direct peut être interrogé au moment de sortir, entre deux relevés de position.
        direct?.takeIf { it.hasRenderedFrame }?.let {
            tracker.updateResume(it.position, it.duration, it.hasEnded)
        }
        tracker.resumePosition?.let { library.saveResume(video.id, it) }
    }

    fun leavePlayer() {
        checkpointPlayback()
        if (directFullscreen) setDirectFullscreen(false)
        dropVideo()
        direct?.release()
        direct = null
        if (a.screen != Screen.SHORT_PLAYER) {
            a.shortPlayer.shortPreload?.close()
            a.shortPlayer.shortPreload = null
        }
        playbackWatch = null
        lastWebPosition = null
        playbackVideo = null
        playbackEntry = null
        exitFullscreen()
        player?.let {
            (it.parent as? ViewGroup)?.removeView(it)
            it.destroy()
        }
        player = null
        a.gestures.playerPaused = false
        a.shortPlayer.shortActions = null
        a.shortPlayer.shortChrome = null
        a.shortPlayer.showShortError = null
        a.shortPlayer.shortTick = null
        a.shortPlayer.shortInfo = null
        a.gestures.showFrameTools = {}
        upNextRefresh = null
        pipWhenPlaying = false
        directControls?.release()
        directControls = null
        a.gestures.playerGesture = false
        a.gestures.playerDrag = null
        updatePictureInPicture()
    }

    /** Sort la vue vidéo de la page pour l’afficher seule (plein écran direct ou picture-in-picture). */
    fun liftVideo(view: View) {
        if (lifted != null) return
        val parent = view.parent as? ViewGroup ?: return
        lifted = Triple(view, parent, view.layoutParams)
        parent.removeView(view)
        a.frame.getChildAt(0)?.visibility = View.GONE
        a.frame.addView(view, FrameLayout.LayoutParams(-1, -1))
        applyPlayerSystemBars()
    }

    fun dropVideo() {
        val (view, parent, params) = lifted ?: return
        lifted = null
        a.frame.removeView(view)
        parent.addView(view, params)
        a.frame.getChildAt(0)?.visibility = View.VISIBLE
        applyPlayerSystemBars()
    }

    fun setDirectFullscreen(on: Boolean) {
        val view = direct?.view ?: return
        if (on == directFullscreen) return
        directFullscreen = on
        if (on) {
            liftVideo(view)
            a.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            if (!a.isInPictureInPictureMode) dropVideo()
            a.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        applyPlayerSystemBars()
    }

    /** Une vidéo classique est en cours de lecture et l’option picture-in-picture est active. */
    fun pipEligible() = library.pictureInPicture && a.screen == Screen.WATCH &&
        (direct?.isPlaying == true || (direct == null && player != null && !a.gestures.playerPaused))

    fun pipParams() = PictureInPictureParams.Builder()
        .setAspectRatio(Rational(16, 9))
        .apply { if (Build.VERSION.SDK_INT >= 31) setAutoEnterEnabled(pipEligible()) }
        .build()

    /** Tient Android au courant : l’entrée automatique en picture-in-picture n’est permise que pendant une lecture. */
    fun updatePictureInPicture() {
        if (!a.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        runCatching { a.setPictureInPictureParams(pipParams()) }
    }

    /** Bouton « Mini-lecteur » : passe tout de suite en picture-in-picture, même si l’entrée automatique est coupée. */
    private fun enterPictureInPictureNow() {
        if (direct == null && player == null) return
        val params = PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build()
        val entered = runCatching { a.enterPictureInPictureMode(params) }.getOrDefault(false)
        if (!entered) notice("Picture-in-picture refusé par Android : autorise-le dans Paramètres › Applis › DigTube › Picture-in-picture.")
        else direct?.play()
    }

    /**
     * Le tout premier WebView de l’appli charge le moteur Chromium (souvent plus d’une demi-seconde). On le fait une
     * fois, peu après l’affichage de l’accueil, pour que le premier aperçu ne paie pas ce coût.
     */
    fun warmUpWebView() {
        if (webViewWarm || library.directPlayback) return
        webViewWarm = true
        a.frame.postDelayed({ if (!a.isDestroyed) runCatching { WebView(a).destroy() } }, 600)
    }
}
