package fr.digtube

import android.app.Activity
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity() {
    internal val worker = Executors.newSingleThreadExecutor()
    /** Appels réseau ponctuels (suite d’une chaîne, SponsorBlock, description) : séparés des miniatures. */
    internal val netPool = Executors.newFixedThreadPool(2)
    internal val knownVideos = LruCache<String, Video>(70)
    internal lateinit var library: Library
    internal val assistant = lazy { AiPanel(this) }
    internal val aiPanel by assistant
    internal val videoChat by lazy { VideoChat(this) }
    internal val downloads by lazy { Downloads(this) }
    internal lateinit var updatePanel: UpdatePanel
    internal lateinit var frame: FrameLayout
    internal lateinit var body: LinearLayout
    @Volatile internal var screen = Screen.HOME
    internal var generation = 0
    internal var inForeground = false
    internal lateinit var studio: Studio
    internal val captures by lazy { CaptureStore(applicationContext) }
    private var studioFromGallery = false
    internal val gallery by lazy {
        CaptureGallery(this, imageLoader.images) { source ->
            when {
                source.video != null -> playback.watch(source.video, Screen.CAPTURES, startAt = (source.positionMs ?: 0L) / 1000.0)
                source.local != null -> {
                    show(Screen.STUDIO)
                    studioFromGallery = true
                    studio.open(source.local, source.frameIndex ?: 0)
                }
            }
        }
    }

    private var activeJobs = 0

    internal val ui by lazy { Ui(this) }
    internal val motion by lazy { Motion(this) }
    internal val imageLoader by lazy { ImageLoader(this) }
    internal val avatars by lazy { Avatars(this) }
    internal val navigationBar by lazy { NavigationBar(this) }
    internal val pageScroll by lazy { PageScroll(this) }
    internal val homePosts by lazy { HomePosts(this) }
    internal val feedLoader by lazy { FeedLoader(this) }
    internal val home by lazy { HomeScreen(this) }
    internal val searchScreen by lazy { SearchScreen(this) }
    internal val shortsScreen by lazy { ShortsScreen(this) }
    internal val shortPlayer by lazy { ShortPlayer(this) }
    internal val gestures by lazy { PlayerGestures(this) }
    internal val playback by lazy { Player(this) }
    internal val offline by lazy { Offline(this) }
    internal val sponsorSkips by lazy { SponsorSkips(this) }
    internal val captureTools by lazy { Captures(this) }
    internal val videoDetails by lazy { VideoDetails(this) }
    internal val videoCards by lazy { VideoCards(this) }
    internal val libraryScreen by lazy { LibraryScreen(this) }
    internal val accountPanel by lazy { AccountPanel(this) }
    internal val channelsScreen by lazy { ChannelsScreen(this) }
    internal val settingsScreen by lazy { SettingsScreen(this) }
    internal val storageSettings by lazy { StorageSettings(this) }
    internal val aiSettings by lazy { AiSettings(this) }
    internal val diagnosticsPanel by lazy { DiagnosticsPanel(this) }
    internal val historyScreen by lazy { HistoryScreen(this) }
    internal val dataTransfer by lazy { DataTransfer(this) }
    internal val launch by lazy { LaunchArt(this) }
    internal val crashReports by lazy { CrashReports(this) }

    /** Applique l’apparence choisie (clair ou sombre forcé) avant que les ressources soient lues. */
    override fun attachBaseContext(base: Context) {
        val mode = base.getSharedPreferences("library", MODE_PRIVATE).getInt("appearance", 0)
        if (mode == 0) { super.attachBaseContext(base); return }
        val config = Configuration(base.resources.configuration)
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
            if (mode == 2) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        super.attachBaseContext(base.createConfigurationContext(config))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val createdAt = SystemClock.uptimeMillis()
        super.onCreate(savedInstanceState)
        Diagnostics.restore(applicationContext)
        crashReports.installCrashRecorder()
        library = Library(this)
        motion.applyAnimationChoice()
        // Ménage des caches (une fois par jour au plus), 20 s après le démarrage pour ne pas gêner le premier affichage.
        Handler(mainLooper).postDelayed({
            if (!isDestroyed) worker.execute {
                runCatching { CacheCleanup.run(applicationContext, runCatching { AppUpdates(applicationContext) }.getOrNull(),
                    homePosts.channelPosts, imageLoader.imageStore) }
            }
        }, 20_000)
        offline.connection.start()
        feedLoader.startFeedRotation()
        AndroidIdentity.packageName = packageName
        AndroidIdentity.certSha1 = settingsScreen.signingSha1()
        channelsScreen.channelPage = ChannelPage(this)
        avatars.loadAvatarCache()
        updatePanel = UpdatePanel(this)
        accountPanel.account = YouTubeAccount(this) {
            val channel = accountPanel.account.profile?.channels?.firstOrNull()
            val owner = channel?.id ?: "guest"
            if (owner != libraryScreen.profileOwner) {
                libraryScreen.profileOwner = owner
                libraryScreen.profilePictures = ProfilePictures()
                navigationBar.capsuleBar = null
                libraryScreen.loadProfilePictures()
            }
            accountPanel.account.profile?.avatar?.takeIf { it.isNotBlank() && channel != null }?.let {
                avatars.rememberAvatar(owner, it)
            }
            if (screen == Screen.LIBRARY || screen == Screen.CHANNELS) {
                show(screen, pageScroll.readingOrigin?.scrollY ?: 0)
            } else navigationBar.refreshRail()
        }
        studio = Studio(this)
        window.setDecorFitsSystemWindows(false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        frame = FrameLayout(this)
        frame.background = backdrop()
        frame.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val keyboard = insets.getInsets(WindowInsets.Type.ime())
            if (screen == Screen.SHORT_PLAYER) view.setPadding(0, 0, 0, keyboard.bottom)
            else view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard.bottom))
            insets
        }
        setContentView(frame)
        if (savedInstanceState == null) launch.showLaunchArt()
        val localVideo = intent.data?.takeIf { intent.action == Intent.ACTION_VIEW && it.scheme == "content" }
        libraryScreen.pickerOwner = savedInstanceState?.getString("profile_picker")
        libraryScreen.loadProfilePictures()
        val awaitingConsent = savedInstanceState?.getBoolean("youtube_consent_pending") == true
        val returningFromInstallPermission = updatePanel.consumePermissionReturn()
        show(when {
            localVideo != null -> Screen.STUDIO
            awaitingConsent || libraryScreen.pickerOwner != null -> Screen.LIBRARY
            returningFromInstallPermission -> Screen.SETTINGS.also { settingsScreen.settingsPage = SettingsPage.UPDATES }
            reopenAppearance -> Screen.SETTINGS.also { settingsScreen.settingsPage = SettingsPage.APPEARANCE; reopenAppearance = false }
            else -> Screen.HOME
        })
        if (Diagnostics.enabled && savedInstanceState == null) frame.postOnAnimation {
            frame.post { Diagnostics.duration("activityStart", (SystemClock.uptimeMillis() - createdAt).toDouble()) }
        }
        localVideo?.let(studio::open)
        accountPanel.account.restore(awaitingConsent)
        if (savedInstanceState == null && localVideo == null) frame.post { dataTransfer.offerRestore() }
        frame.postDelayed({ crashReports.offerCrashReport() }, 600)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (screen !in listOf(Screen.WATCH, Screen.SHORT_PLAYER, Screen.STUDIO)) show(screen)
    }

    internal fun show(next: Screen, scrollY: Int = 0) {
        val showStart = SystemClock.uptimeMillis()
        home.feedDiagnosticStart = if (next == Screen.HOME && Diagnostics.enabled) showStart else null
        // Ouverture directe d’un autre écran (lien partagé…) : l’image de lancement s’efface sans attendre le fil.
        if (next != Screen.HOME) launch.hideLaunchArt()
        generation++
        shortsScreen.shortsAutoOpen = false
        feedLoader.freshFeedPill?.let { (it.parent as? ViewGroup)?.removeView(it) }
        feedLoader.freshFeedPill = null
        feedLoader.pendingFreshFeed?.let { fresh ->
            feedLoader.pendingFreshFeed = null
            home.feedHead = emptyList()
            feedLoader.feedCache = fresh
        }
        home.homeChannelStrip = null
        feedLoader.homeFeedShelf = null
        home.rankingJob?.cancel(false)
        home.rankingJob = null
        home.homeCardsPrevious.clear()
        home.homePostBoxesPrevious.clear()
        if (next != Screen.HOME) {
            home.homeCards.clear()
            home.homePostBoxes.clear()
        }
        playback.feedPreview.detach()
        pageScroll.onNearBottom = null
        homePosts.homePostsChanged = null
        shortsScreen.shortSessionChanged = null
        shortsScreen.shortExposureViews.clear()
        shortsScreen.shortsReturnIndex = if (next == Screen.SHORTS && screen == Screen.SHORT_PLAYER &&
            shortPlayer.shortPlayerSession != null && shortPlayer.shortPlayerSession === shortsScreen.shortSession) shortPlayer.shortIndex else -1
        if (next != Screen.SHORT_PLAYER) {
            shortPlayer.cancelAutomaticAdvance()
            shortPlayer.shortPlayerSession = null
            shortPlayer.pendingShortAdvance = null
        }
        pageScroll.restoreScrollY = scrollY
        val previous = screen
        if (previous == Screen.CAPTURES) gallery.detach()
        if (next != Screen.STUDIO) studioFromGallery = false
        screen = next
        motion.cascadeShownAt = SystemClock.uptimeMillis()
        motion.cascadeIndex = 0
        playback.leavePlayer()
        updatePanel.detach()
        if (next != Screen.STUDIO) studio.detach()
        frame.removeAllViews()
        if (next == Screen.SHORT_PLAYER) frame.setBackgroundColor(Color.BLACK) else frame.background = backdrop()
        playback.applyPlayerSystemBars()
        frame.requestApplyInsets()
        if (next == Screen.SHORT_PLAYER) {
            pageScroll.readingOrigin = null
            navigationBar.tapStartedAt = 0L
            return
        }
        val shell = LinearLayout(this).apply {
            orientation = if (resources.configuration.screenWidthDp >= 600) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        }
        frame.addView(shell, FrameLayout.LayoutParams(-1, -1))
        val page = ui.column()
        val rail = navigationBar.navigation()
        navigationBar.currentRail = rail
        if (shell.orientation == LinearLayout.HORIZONTAL) shell.addView(rail, LinearLayout.LayoutParams(ui.dp(108), -1))
        shell.addView(page, if (shell.orientation == LinearLayout.HORIZONTAL) LinearLayout.LayoutParams(0, -1, 1f)
            else LinearLayout.LayoutParams(-1, 0, 1f))
        if (shell.orientation == LinearLayout.VERTICAL && next != Screen.WATCH) {
            shell.addView(rail, LinearLayout.LayoutParams(-1, -2))
        }
        val reading = next == Screen.WATCH
        var topBar: LinearLayout? = null
        if (!reading) {
            val header = ui.row().apply {
                setPadding(ui.dp(16), 0, ui.dp(8), 0)
                minimumHeight = ui.dp(HEADER_HEIGHT)
            }
            if (next == Screen.HOME) {
                header.addView(ImageView(this).apply {
                    setImageResource(R.drawable.brand_mark)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(ui.dp(34), ui.dp(34)))
                val title = ui.gradientText(ui.label("DigTube", 24, ui.textColor, true))
                title.typeface = Typeface.create("sans-serif", Typeface.BOLD)
                title.letterSpacing = -.03f
                title.setPadding(ui.dp(10), 0, 0, 0)
                header.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
                // Bouton rond de l’assistant IA, en dégradé.
                header.addView(FrameLayout(this).apply {
                    background = RippleDrawable(ColorStateList.valueOf(0x33ffffff),
                        GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(ui.fillStart, ui.fillEnd)).apply { shape = GradientDrawable.OVAL }, null)
                    elevation = ui.dp(3).toFloat()
                    contentDescription = "Assistant IA"
                    tooltipText = "Assistant IA"
                    isFocusable = true
                    addView(ui.icon(Glyph.SPARK, Color.WHITE), FrameLayout.LayoutParams(ui.dp(20), ui.dp(20), Gravity.CENTER))
                    setOnClickListener { aiPanel.open() }
                }, LinearLayout.LayoutParams(ui.dp(38), ui.dp(38)).apply { marginEnd = ui.dp(6) })
                header.addView(ui.iconButton(Glyph.SEARCH, "Rechercher") { show(Screen.SEARCH) })
                header.addView(ui.iconButton(Glyph.SETTINGS, "Réglages") { settingsScreen.openSettings() })
            } else {
                if (next in listOf(Screen.SEARCH, Screen.SETTINGS, Screen.STUDIO, Screen.CHANNEL, Screen.HISTORY,
                        Screen.CAPTURES, Screen.LOCAL_PLAYLISTS, Screen.LOCAL_PLAYLIST, Screen.CHANNEL_GROUPS, Screen.CHANNEL_GROUP)) {
                    header.addView(ui.iconButton(Glyph.BACK, "Retour") { onBackPressed() })
                }
                val title = when {
                    next == Screen.LIBRARY -> accountPanel.account.profile?.channels?.firstOrNull()?.name
                        ?.takeIf { it.isNotBlank() } ?: next.title
                    next == Screen.CHANNEL -> channelsScreen.channelPage.title
                    next == Screen.SETTINGS -> settingsScreen.settingsPage?.title ?: next.title
                    next == Screen.LOCAL_PLAYLIST -> libraryScreen.localPlaylists.get(libraryScreen.localPlaylistId)?.name ?: next.title
                    next == Screen.CHANNEL_GROUP -> channelsScreen.subscriptionGroups.get(channelsScreen.channelGroupId)?.name ?: next.title
                    else -> next.title
                }
                header.addView(ui.label(title, 20, ui.textColor, true).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    typeface = Typeface.create("sans-serif", Typeface.BOLD)
                }, LinearLayout.LayoutParams(0, -2, 1f))
                if (next == Screen.SETTINGS) settingsScreen.settingsPage?.let { page ->
                    header.addView(ui.icon(page.glyph, settingsScreen.settingTint(page)).apply {
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, LinearLayout.LayoutParams(ui.dp(22), ui.dp(22)).apply { setMargins(ui.dp(6), 0, ui.dp(12), 0) })
                }
                if (next == Screen.LIBRARY)
                    header.addView(ui.iconButton(Glyph.CAMERA, "Galerie des captures") { show(Screen.CAPTURES) })
                if (next == Screen.LIBRARY || next == Screen.CHANNELS)
                    header.addView(ui.iconButton(Glyph.SETTINGS, "Réglages") { settingsScreen.openSettings() })
                if (next == Screen.SHORTS) {
                    if (shortsScreen.shortSearching) header.addView(ui.iconButton(Glyph.CLOSE, "Fermer la recherche") { shortsScreen.toggleShortSearch(false) })
                    else header.addView(ui.iconButton(Glyph.SEARCH, "Rechercher des Shorts") { shortsScreen.toggleShortSearch(true) })
                }
                if (next == Screen.CHANNEL) {
                    // Loupe du haut : la page Recherche de l’appli (la recherche dans la chaîne reste dans son onglet).
                    header.addView(ui.iconButton(Glyph.SEARCH, "Rechercher") { show(Screen.SEARCH) })
                    header.addView(ui.iconButton(Glyph.SHARE, "Partager la chaîne") { channelsScreen.channelPage.share() })
                }
            }
            topBar = header
        }
        val scroll = ScrollView(this).apply { isFillViewport = true; clipToPadding = false }
        pageScroll.readingOrigin = scroll
        body = ui.column().apply {
            // La barre du haut flotte au-dessus du contenu : on réserve sa hauteur.
            if (!reading) setPadding(ui.dp(16), ui.dp(4) + ui.dp(HEADER_HEIGHT), ui.dp(16), ui.dp(24))
        }
        scroll.addView(body, FrameLayout.LayoutParams(-1, -2))
        val stack = FrameLayout(this)
        stack.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        topBar?.let { bar ->
            bar.background = if (ui.night) LayerDrawable(arrayOf(
                ColorDrawable(ui.ground),
                GradientDrawable().apply { setColor(Color.TRANSPARENT); setStroke(ui.dp(1), ui.line) })).apply {
                setLayerInset(1, -ui.dp(2), -ui.dp(2), -ui.dp(2), 0)
            } else ColorDrawable(ui.ground)
            stack.addView(bar, FrameLayout.LayoutParams(-1, ui.dp(HEADER_HEIGHT), Gravity.TOP))
            pageScroll.hideOnScroll(scroll, bar)
        }
        if (next in listOf(Screen.HOME, Screen.SHORTS, Screen.CHANNELS, Screen.CHANNEL)) pageScroll.pullToRefresh(scroll, stack) { refresh(next) }
        page.addView(stack, LinearLayout.LayoutParams(-1, 0, 1f))
        if (next in listOf(Screen.HOME, Screen.SHORTS, Screen.CHANNELS, Screen.LIBRARY)) {
            updatePanel.attachBanner(ui.column().also { body.addView(it, LinearLayout.LayoutParams(-1, -2)) })
        }
        when (next) {
            Screen.HOME -> {
                if (library.tuning.inlinePreviews) {
                    playback.feedPreview.attach(scroll, topBar)
                    playback.warmUpWebView()
                }
                home.home()
            }
            Screen.SEARCH -> searchScreen.search(false)
            Screen.SHORTS -> shortsScreen.shorts()
            Screen.CHANNELS -> channelsScreen.channels()
            Screen.LIBRARY -> libraryScreen.personal()
            Screen.SETTINGS -> settingsScreen.settings()
            Screen.STUDIO -> studio.attach(body)
            Screen.CAPTURES -> {
                stack.removeView(scroll)
                pageScroll.readingOrigin = null
                gallery.attach(stack, ui.dp(HEADER_HEIGHT))
            }
            Screen.CHANNEL -> channelsScreen.channelPage.render(body)
            Screen.HISTORY -> historyScreen.history()
            Screen.LOCAL_PLAYLISTS -> libraryScreen.localPlaylistIndex()
            Screen.LOCAL_PLAYLIST -> libraryScreen.localPlaylistDetails()
            Screen.CHANNEL_GROUPS -> channelsScreen.channelGroupIndex()
            Screen.CHANNEL_GROUP -> channelsScreen.channelGroupDetails()
            Screen.WATCH, Screen.SHORT_PLAYER -> Unit
        }
        pageScroll.restorePosition()
        motion.enterPage(page, previous, next)
        diagnosticsPanel.reportTiming(next, showStart)
    }

    /** Recharge les données de l’écran et renouvelle les recommandations. */
    internal fun refresh(target: Screen) {
        feedLoader.refreshRound++
        if (target == Screen.HOME) { home.homePostPicks.clear(); home.homeBlockKinds.clear() }
        feedLoader.startFeedRotation()
        val visibleFeed = feedLoader.homeFeedShelf?.takeIf { target == Screen.HOME && it.isAttachedToWindow && it.childCount > 0 }
        val previousFeed = feedLoader.feedCache
        feedLoader.feedCache = null
        home.discoveryCache = null
        home.relatedCache = null
        home.resetFeedStream()
        homePosts.forceHomePosts = target == Screen.HOME
        if (visibleFeed != null && !previousFeed.isNullOrEmpty()) {
            feedLoader.feedCache = previousFeed
            val round = feedLoader.refreshRound
            generation++
            feedLoader.freshFeedPill?.let { (it.parent as? ViewGroup)?.removeView(it) }
            feedLoader.freshFeedPill = null
            feedLoader.pendingFreshFeed = null
            pageScroll.onNearBottom = null
            homePosts.homePostsChanged = null
            feedLoader.fetchFeed(null) { fresh ->
                if (feedLoader.refreshRound == round && !isDestroyed) {
                    if (screen == Screen.HOME && visibleFeed.isAttachedToWindow) homePosts.loadFeedPosts()
                    feedLoader.offerFreshFeed(visibleFeed, fresh, manual = true)
                }
            }
            ui.notice("Nouvelles recommandations en cours de chargement…")
            return
        }
        if (target == Screen.SHORTS) { shortsScreen.shortSession = null; shortsScreen.shortsTabResume = -1 }
        if (target == Screen.CHANNEL) channelsScreen.channelPage.refresh()
        show(target)
        ui.notice(if (target == Screen.CHANNEL) "Chaîne actualisée." else "Nouvelles recommandations en cours de chargement…")
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        playback.feedPreview.focus(hasFocus)
        if (hasFocus && (screen == Screen.SHORT_PLAYER || playback.fullscreen != null)) playback.applyPlayerSystemBars()
    }

    override fun dispatchTouchEvent(event: MotionEvent) = gestures.onTouch(event) { super.dispatchTouchEvent(it) }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < 31 && playback.pipEligible()) runCatching { enterPictureInPictureMode(playback.pipParams()) }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        val view: View? = playback.direct?.view ?: playback.player
        playback.direct?.view?.useController = false
        playback.directControls?.pip(isInPictureInPictureMode)
        if (isInPictureInPictureMode) {
            if (playback.fullscreen == null && view != null) playback.liftVideo(view)
        } else if (!playback.directFullscreen) {
            playback.dropVideo()
        }
    }

    override fun onStop() {
        super.onStop()
        // Fenêtre picture-in-picture fermée (ou appli en arrière-plan) : on met en pause.
        if (!isInPictureInPictureMode) {
            playback.direct?.pause()
            playback.player?.evaluateJavascript("window.digtubePause && window.digtubePause()", null)
        }
    }

    /** Fond de l’application : en sombre, deux halos (violet en haut, framboise en bas) comme sur les visuels. */
    private fun backdrop(): Drawable {
        if (!ui.night) return ColorDrawable(ui.ground)
        fun halo(color: Int, x: Float, y: Float) = GradientDrawable().apply {
            gradientType = GradientDrawable.RADIAL_GRADIENT
            colors = intArrayOf((color and 0xFFFFFF) or 0x55000000, (color and 0xFFFFFF) or 0x18000000, Color.TRANSPARENT)
            gradientRadius = ui.dp(380).toFloat()
            setGradientCenter(x, y)
        }
        return LayerDrawable(arrayOf(ColorDrawable(ui.ground),
            halo(getColor(R.color.glow_top), 0f, .08f), halo(getColor(R.color.glow_bottom), 1f, 1f)))
    }

    /**
     * Lien qui sort de DigTube : une fenêtre au milieu de l’écran explique où il mène et demande confirmation
     * avant d’ouvrir l’application YouTube ou le navigateur.
     */
    internal fun openExternal(uri: Uri) {
        val host = uri.host.orEmpty().lowercase(Locale.ROOT).removePrefix("www.").removePrefix("m.")
        val youtube = host == "youtube.com" || host == "youtu.be" || host.endsWith(".youtube.com")
        val destination = if (youtube) "l’application YouTube (ou ton navigateur si elle n’est pas installée)" else "ton navigateur"
        val site = host.ifBlank { uri.scheme.orEmpty() }
        ui.confirmSheet(Glyph.EXTERNAL, "Quitter DigTube ?",
            "Ce lien s’ouvre en dehors de DigTube, dans $destination" + (if (site.isNotBlank()) " : $site." else ".") +
                "\n\nLà-bas, ce que tu regardes ou aimes peut être enregistré par ce site ou ton compte, " +
                "et plus seulement sur ton téléphone. Pour revenir, utilise le bouton retour du téléphone.",
            "Ouvrir", cancel = "Rester", centered = true) {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                .onFailure { ui.notice("Aucune application ne peut ouvrir ce lien.") }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            imageLoader.thumbnails.trimToSize(imageLoader.thumbnails.maxSize() / 4)
            Extraction.clearWarmups()
            home.homeCardsPrevious.clear()
            home.homePostBoxesPrevious.clear()
            shortPlayer.shortPreload?.discard()
        }
    }

    internal fun playFromChannel(video: Video) = playback.watch(video, Screen.CHANNEL)

    internal fun playShortsFromChannel(videos: List<Video>, index: Int) = shortPlayer.openShorts(videos, index, Screen.CHANNEL)

    internal fun rerenderChannel() = show(Screen.CHANNEL, pageScroll.readingOrigin?.scrollY ?: 0)

    internal fun remember(videos: List<Video>) = videos.forEach { knownVideos.put(it.id, it) }

    internal fun <T> load(block: () -> T, done: (T) -> Unit) = task(block, done = done)

    /** Comme [loadQuietly], mais la réponse est toujours livrée (même après un changement d’écran). */
    internal fun <T> loadDetached(block: () -> T, failed: (Throwable) -> Unit, done: (T) -> Unit) {
        netPool.execute {
            val result = runCatching(block)
            runOnUiThread { if (!isDestroyed) result.onSuccess(done).onFailure(failed) }
        }
    }

    internal fun <T> loadQuietly(block: () -> T, failed: (Throwable) -> Unit, done: (T) -> Unit) {
        val expected = generation
        worker.execute {
            val result = runCatching(block)
            runOnUiThread {
                if (expected != generation || isDestroyed) return@runOnUiThread
                result.onSuccess(done).onFailure(failed)
            }
        }
    }

    internal fun browse(uri: Uri) = openExternal(uri)

    internal fun <T> task(block: () -> T, reportError: Boolean = true, done: (T) -> Unit) {
        val expected = generation
        if (activeJobs >= 3) { ui.notice("Une recherche est déjà en cours."); return }
        activeJobs++
        worker.execute {
            val result = runCatching(block)
            runOnUiThread {
                activeJobs--
                if (expected == generation && !isDestroyed) {
                    result.onSuccess(done).onFailure {
                        if (reportError) ui.notice(
                            if (it is IllegalStateException) it.message ?: "Chargement impossible."
                            else "Connexion impossible. Réessaie dans un instant."
                        )
                    }
                }
            }
        }
    }

    override fun onBackPressed() {
        motion.navigatingBack = true
        try { goBack() } finally { motion.navigatingBack = false }
    }

    internal fun goBack() {
        when {
            playback.directFullscreen -> playback.setDirectFullscreen(false)
            playback.fullscreen != null -> playback.exitFullscreen()
            screen == Screen.WATCH || screen == Screen.SHORT_PLAYER -> show(playback.watchBack, playback.watchBackY)
            screen == Screen.STUDIO -> show(if (studioFromGallery) Screen.CAPTURES else Screen.LIBRARY)
            screen == Screen.CAPTURES -> show(Screen.LIBRARY)
            screen == Screen.CHANNEL -> show(channelsScreen.channelBack, channelsScreen.channelBackY)
            screen == Screen.SETTINGS && settingsScreen.settingsPage != null -> settingsScreen.openSettings()
            screen == Screen.SETTINGS -> show(settingsScreen.settingsOrigin, settingsScreen.settingsOffset)
            screen == Screen.SHORTS && shortsScreen.shortSearching -> shortsScreen.toggleShortSearch(false)
            screen == Screen.HISTORY -> show(historyScreen.historyBack).also { historyScreen.historyBack = Screen.LIBRARY }
            screen == Screen.LOCAL_PLAYLIST -> show(libraryScreen.localPlaylistBack)
            screen == Screen.LOCAL_PLAYLISTS -> show(Screen.LIBRARY)
            screen == Screen.CHANNEL_GROUP -> show(Screen.CHANNEL_GROUPS)
            screen == Screen.CHANNEL_GROUPS -> show(Screen.CHANNELS)
            screen != Screen.HOME -> show(Screen.HOME)
            else -> super.onBackPressed()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("profile_picker", libraryScreen.pickerOwner)
        outState.putBoolean("youtube_consent_pending", accountPanel.account.resolving)
        super.onSaveInstanceState(outState)
    }

    @Deprecated("Activity result is used for system authorization and the document provider")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        ProfileImage.entries.firstOrNull { it.request == requestCode }?.let { kind ->
            val owner = libraryScreen.pickerOwner
            libraryScreen.pickerOwner = null
            if (owner != null && resultCode == RESULT_OK) data?.data?.let { libraryScreen.changeProfileImage(owner, kind, it) }
            return
        }
        if (requestCode == Requests.AUTHORIZE) accountPanel.account.receive(resultCode, data)
        if (requestCode == Requests.OPEN_VIDEO && resultCode == RESULT_OK) data?.data?.let { studio.open(it) }
        if (resultCode == RESULT_OK) data?.data?.let { uri ->
            when (requestCode) {
                Requests.CAPTURE_FOLDER -> {
                    runCatching {
                        contentResolver.takePersistableUriPermission(uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                        library.captureFolder = "tree:$uri"
                        captureTools.captureFolderRefresh?.invoke()
                        ui.notice("Les captures iront dans ${captureTools.captureFolderName()}.", short = true)
                    }.onFailure { ui.notice("Ce dossier ne peut pas être utilisé.") }
                }
                Requests.EXPORT_DIAGNOSTIC -> diagnosticsPanel.writeDiagnostic(uri)
                Requests.EXPORT_JSON -> dataTransfer.writeExport(uri, json = true)
                Requests.EXPORT_CSV -> dataTransfer.writeExport(uri, json = false)
                Requests.IMPORT_DATA -> dataTransfer.readImport(uri)
                Requests.PICK_IMAGE -> aiPanel.receiveImage(uri)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        diagnosticsPanel.diagnosticMonitor.stop()
        playback.feedPreview.resume(false)
        inForeground = false
        shortPlayer.cancelAutomaticAdvance()
        shortPlayer.shortPreload?.discard()
        playback.playbackWatch?.interrupt()
        playback.checkpointPlayback()
        dataTransfer.backupIfChanged()
        // En picture-in-picture, la vidéo continue dans sa petite fenêtre.
        if (!isInPictureInPictureMode) {
            playback.player?.evaluateJavascript("window.digtubeWatchEnabled = false; window.digtubePause && window.digtubePause()", null)
            playback.player?.onPause()
            playback.direct?.pause()
        }
        studio.pause()
    }

    override fun onResume() {
        super.onResume()
        diagnosticsPanel.diagnosticMonitor.start()
        motion.applyAnimationChoice()
        playback.feedPreview.resume(true)
        inForeground = true
        shortsScreen.scheduleShortExposures()
        playback.player?.onResume()
        playback.player?.evaluateJavascript("window.digtubeWatchEnabled = true", null)
        if (screen == Screen.SETTINGS) updatePanel.consumePermissionReturn()
        if (screen == Screen.CAPTURES) gallery.reload()
    }

    override fun onDestroy() {
        offline.connection.stop()
        playback.feedPreview.detach()
        playback.leavePlayer()
        shortPlayer.shortPreload?.close()
        studio.close()
        if (assistant.isInitialized()) aiPanel.close()
        accountPanel.account.close()
        updatePanel.close()
        worker.shutdownNow()
        home.rankingWorker.shutdownNow()
        netPool.shutdownNow()
        feedLoader.feedPool.shutdown()
        shortsScreen.shortWorker.shutdownNow()
        homePosts.postReads.shutdownNow()
        homePosts.postWorker.shutdownNow()
        imageLoader.images.shutdownNow()
        super.onDestroy()
    }
}
