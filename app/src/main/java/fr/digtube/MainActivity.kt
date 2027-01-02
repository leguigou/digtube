package fr.digtube

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.widget.doAfterTextChanged
import android.text.TextUtils
import android.icu.text.RelativeDateTimeFormatter
import java.util.Locale
import org.json.JSONObject
import kotlin.math.roundToInt
import java.util.concurrent.Executors
import kotlin.math.abs

class MainActivity : Activity() {
    private companion object {
        const val NEW_BADGE = "digtube_new_badge"
        const val BLOCK_SHORTS = 0
        const val BLOCK_POST = 1
        const val BLOCK_SHORTS_THEN_POST = 2
        const val SPONSOR_PILL = "digtube_sponsor_pill"
        const val PAID_BADGE = "digtube_paid_badge"
        const val CAPTURE_BANNER = "digtube_capture_banner"
        private val backupWriter = Executors.newSingleThreadExecutor()
        private const val FEED_PAGE = 20
        private const val HOME_SHORT_GRID_SIZE = 4
        private const val HOME_SHORT_CAROUSEL_SIZE = 15
        private const val FEED_SOURCES = 10
        /** Chaînes vérifiées (flux public, une petite requête chacune) à chaque chargement du fil. */
        private const val LIGHT_SOURCES = 80
        /** Chaînes chargées en entier (durées, vues, Shorts) par chargement : celles qui ont du nouveau. */
        private const val FULL_SOURCES = 16
        private const val FEED_END = "\u0000fin"
        private const val SHORT_TIMELINE_CLEARANCE_DP = 112
        const val EXPORT_DIAGNOSTIC = 64
        const val EXPORT_JSON = 61
        const val EXPORT_CSV = 62
        const val CAPTURE_FOLDER = 63
        const val IMPORT_DATA = 63
        const val HEADER_HEIGHT = 60
        const val BACKUP_NAME = "digtube-sauvegarde.json"
        /** Rouvre la page Apparence après le redémarrage de l’activité qui applique le thème. */
        var reopenAppearance = false
    }

    /** Applique l’apparence choisie (clair ou sombre forcé) avant que les ressources soient lues. */
    override fun attachBaseContext(base: android.content.Context) {
        val mode = base.getSharedPreferences("library", MODE_PRIVATE).getInt("appearance", 0)
        if (mode == 0) { super.attachBaseContext(base); return }
        val config = Configuration(base.resources.configuration)
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
            if (mode == 2) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        super.attachBaseContext(base.createConfigurationContext(config))
    }

    internal val night get() =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    internal val ground get() = getColor(R.color.ground)
    internal val surface get() = getColor(R.color.surface)
    internal val textColor get() = getColor(R.color.ink)
    internal val muted get() = getColor(R.color.muted)
    internal val accent get() = getColor(R.color.accent)
    internal val accentEnd get() = getColor(R.color.accent_end)
    internal val card get() = getColor(R.color.card)
    internal val heart get() = getColor(R.color.heart)
    internal val onAccent get() = getColor(R.color.on_accent)
    /**
     * Dégradé des fonds pleins qui portent un texte ou une icône blanche (capsule, boutons, pastilles, tuiles) :
     * plus soutenu que [accent] → [accentEnd], pour un contraste d’au moins 4,5:1 avec le blanc, en clair comme en sombre.
     * Les textes colorés, liserés et dégradés de texte gardent [accent] → [accentEnd].
     */
    internal val fillStart get() = getColor(R.color.fill_start)
    internal val fillEnd get() = getColor(R.color.fill_end)
    internal val accentSurface get() = getColor(R.color.accent_surface)
    internal val line get() = getColor(R.color.line)
    /** Prénom du compte Google connecté (nom de sa chaîne), pour saluer dans l’assistant. */
    internal val firstName: String?
        get() = if (::account.isInitialized) account.profile?.channels?.firstOrNull()?.name?.trim()
            ?.substringBefore(' ')?.takeIf { it.length in 2..20 } else null

    private val worker = Executors.newSingleThreadExecutor()
    /** Appels réseau ponctuels (suite d’une chaîne, SponsorBlock, description) : séparés des miniatures. */
    private val netPool = Executors.newFixedThreadPool(2)
    private val shortWorker = Executors.newSingleThreadExecutor()
    private val postReads = Executors.newSingleThreadExecutor()
    private val postWorker = Executors.newFixedThreadPool(2)
    private val channelPosts by lazy { ChannelPostsCache(applicationContext) }
    private val images = Executors.newFixedThreadPool(3)
    // Le cache disque prend le relais au-delà du budget bitmap.
    private val thumbnails = object : android.util.LruCache<String, android.graphics.Bitmap>(
        (Runtime.getRuntime().maxMemory() / 8).coerceIn(16L * 1024 * 1024, 56L * 1024 * 1024).toInt()) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap) = value.byteCount
    }
    private val knownVideos = android.util.LruCache<String, Video>(70)
    internal lateinit var library: Library
    private val localPlaylists by lazy {
        val prefs = getSharedPreferences("local_playlists", MODE_PRIVATE)
        LocalPlaylists({ prefs.getString("lists", null) }, { prefs.edit().putString("lists", it).apply() })
    }
    private var localPlaylistId = LocalPlaylists.WATCH_LATER
    private var localPlaylistBack = Screen.LIBRARY
    private val subscriptionGroups by lazy {
        val prefs = getSharedPreferences("subscription_groups", MODE_PRIVATE)
        SubscriptionGroups({ prefs.getString("groups", null) }, { prefs.edit().putString("groups", it).apply() })
    }
    private var channelGroupId = ""
    private lateinit var channelPage: ChannelPage
    private val assistant = lazy { AiPanel(this) }
    internal val aiPanel by assistant
    private val videoChat by lazy { VideoChat(this) }
    private val downloads by lazy { Downloads(this) }
    private var channelBack = Screen.CHANNELS
    private var channelBackY = 0
    private var discoveryCache: List<Video>? = null
    private var refreshRound = 0
    private var suggestedChannels: List<ChannelLead> = emptyList()
    private lateinit var account: YouTubeAccount
    private val profileStorage by lazy { ProfileStorage(this) }
    private var profileOwner = "guest"
    private var profilePictures = ProfilePictures()
    private var pickerOwner: String? = null
    private lateinit var updatePanel: UpdatePanel
    private lateinit var frame: FrameLayout
    private lateinit var body: LinearLayout
    private var readingOrigin: ScrollView? = null
    private var restoreScrollY = 0
    @Volatile private var screen = Screen.HOME
    private var generation = 0
    private var feedCache: List<Video>? = null
    private var homeChannelStrip: LinearLayout? = null
    // Défilement infini du fil : vidéos déjà affichées, vidéos chargées en plus et sources restantes.
    private var feedShown = FEED_PAGE
    private val feedExtra = ArrayList<Video>()
    private var feedSources = emptyList<String>()
    private var feedSourceOffset = FEED_SOURCES
    private val feedOlder = HashMap<String, String>()
    private var feedSearches = 0
    private var feedExhausted = false
    private val impressedThisSession = HashSet<String>()
    private var feedImpressions: Map<String, Int> = emptyMap()
    /**
     * Premières vidéos affichées dans le fil : elles restent en tête quand la découverte ou les vidéos liées arrivent
     * après coup (sinon la première vidéo changeait sous les yeux quelques secondes après l’ouverture).
     */
    private var feedHead: List<String> = emptyList()
    private val rankingWorker = Executors.newSingleThreadExecutor()
    private var rankingJob: java.util.concurrent.Future<*>? = null
    private var rankingTicket = 0
    private var onNearBottom: (() -> Unit)? = null
    private var feedPosts: List<Pair<Channel, Post>>? = null
    private var feedPostOwners = emptyList<Channel>()
    private val feedPostAttempts = HashMap<String, Long>()
    private var feedPostRequest = 0
    private var feedPostsCollecting = false
    /** Posts déjà montrés dans l’accueil pendant cette ouverture de l’appli : ils passent après les autres. */
    private val recentPosts = LinkedHashSet<String>()
    private var forceHomePosts = false
    private var homePostsChanged: (() -> Unit)? = null
    private var searchResults = Page<Video>(emptyList())
    private var query = ""
    private var shortResults = Page<Video>(emptyList())
    private var shortQuery = ""
    private var shortSearching = false
    private var settingsOrigin = Screen.HOME
    private var settingsOffset = 0
    private class ShortSession(val source: ShortsFeed, seeds: List<Video>, val knownChannels: Set<String>,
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
    private var shortSession: ShortSession? = null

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
        frame.postDelayed({
            session.retryScheduled = false
            val active = screen == Screen.SHORTS && shortSession === session ||
                screen == Screen.SHORT_PLAYER && (shortPlayerSession === session || shortTail === session)
            if (active && session.failure != null && !session.loading) loadShortPage(session, retry = true, preferBuffered = true)
            else if (shortSession === session) shortSessionChanged?.invoke()
        }, wait)
        return true
    }
    /** Dernier Short regardé depuis l’onglet Shorts : le prochain toucher reprend juste après. */
    private var shortsTabResume = -1
    /** Short regardé au moment de revenir du lecteur à la grille : la grille se replace sur lui. */
    private var shortsReturnIndex = -1
    private val SHORT_WINDOW = 20
    /** Onglet Shorts touché avant qu’un Short soit prêt : le premier qui arrive s’ouvre en grand. */
    private var shortsAutoOpen = false
    private var shortSessionChanged: (() -> Unit)? = null
    private val shortExposedThisLaunch = HashSet<String>()
    private val shortExposureViews = LinkedHashMap<View, String>()
    private var shortExposurePending = false
    private var recentShortExposures: Set<String> = emptySet()
    private var shortPlayerSession: ShortSession? = null
    private var pendingShortAdvance: Int? = null
    private var shortPlaylist = emptyList<Video>()
    // Session de l’activité uniquement, sans modifier les favoris ni les préférences.
    private val unavailableShorts = mutableSetOf<String>()
    private var shortIndex = 0
    @Volatile private var player: WebView? = null
    /** Lecteur « flux direct » (ExoPlayer), utilisé à la place de la WebView quand l’option est activée. */
    @Volatile private var direct: DirectPlayer? = null
    private var directFullscreen = false
    /** Vue vidéo sortie de la page (plein écran direct ou picture-in-picture) et sa place d’origine. */
    private var lifted: Triple<View, android.view.ViewGroup, android.view.ViewGroup.LayoutParams>? = null
    /** Vidéos liées à ce que tu as aimé ou regardé (une lecture par actualisation). */
    private var relatedCache: List<RelatedPick>? = null
    /** Chaînes masquées (copie en mémoire) : le fil infini et les encarts les sautent sans recharger. */
    private val hiddenIds: MutableSet<String> by lazy { library.hiddenChannels().mapTo(HashSet(), Channel::id) }
    /** Vues affichées, par chaîne : masquer une chaîne les retire sur place (second : garder la place dans une grille). */
    private val channelViews = java.util.WeakHashMap<View, Pair<String, Boolean>>()
    private var playbackWatch: PlaybackWatch? = null
    private var playbackVideo: Video? = null
    private var playbackEntry: Int? = null
    private var nextResumeCheckpoint = 0.0
    private var lastPlaybackState: PlaybackWatch.State? = null
    private var inForeground = false
    private var fullscreen: View? = null
    private var chromeCallback: WebChromeClient.CustomViewCallback? = null
    private lateinit var studio: Studio
    internal val captures by lazy { CaptureStore(applicationContext) }
    private var studioFromGallery = false
    private val gallery by lazy {
        CaptureGallery(this, images) { source ->
            when {
                source.video != null -> watch(source.video, Screen.CAPTURES, startAt = (source.positionMs ?: 0L) / 1000.0)
                source.local != null -> {
                    show(Screen.STUDIO)
                    studioFromGallery = true
                    studio.open(source.local, source.frameIndex ?: 0)
                }
            }
        }
    }
    private var touchX = 0f
    private var touchY = 0f
    private enum class PlayerDrag { SEEK, CHANGE_SHORT }
    private var playerGesture = false
    private var seekGesture = false
    private var playerDrag: PlayerDrag? = null
    private var playerPaused = false
    private var shortActions: View? = null
    private var shortChrome: View? = null
    private var showShortError: ((Boolean) -> Unit)? = null
    /** Lecteur Short en flux direct : position/durée toutes les secondes et nombre de J’aime YouTube. */
    private var shortTick: ((Double, Double) -> Unit)? = null
    /** Affiche (pause) ou cache (lecture) la barre image par image du lecteur direct. */
    private var showFrameTools: (Boolean) -> Unit = {}
    /** Images déjà parcourues pendant le glissement en cours (lecteur direct). */
    private var frameOriginX = 0f
    private var frameGestureStart = 0.0
    private var directControls: DirectControls? = null
    private var shortInfo: ((org.schabi.newpipe.extractor.stream.StreamInfo) -> Unit)? = null
    /** Vidéo pour laquelle le flux direct a échoué : on la relit avec le lecteur YouTube intégré. */
    private var directRefused: String? = null
    private val playerPage by lazy { assets.open("youtube_player.html").bufferedReader().use { it.readText() } }

    private fun playerUrl(videoId: String, preview: Boolean = false, startAt: Double = 0.0): String =
        "https://$packageName/player.html?video=$videoId" +
            (if (preview) "&preview=1" else if (startAt > 0) "&start=$startAt" else "")

    private val feedPreview by lazy {
        FeedPreview(dp(200), warm = { video, valid ->
            val network = getSystemService(android.net.ConnectivityManager::class.java)
            if (!library.directPlayback || network?.isActiveNetworkMetered != false || YouTubeGuard.blocked) null
            else {
                val quality = minOf(library.directQuality, 480)
                PreviewTask {
                    runCatching {
                        check(valid() && !YouTubeGuard.blocked)
                        val info = Extraction.stream(video.id, valid)
                        check(valid())
                        DirectMediaFactory(applicationContext, quality).build(info, false)
                    }
                }.also { netPool.execute(it) }
            }
        }) { video, preparation, active ->
            if (library.directPlayback) {
                // Flux direct : la vidéo seule, sans titre, logo ni bandeau YouTube par-dessus.
                DirectPreviewSurface(DirectPlayer(this, video, 0.0, minOf(library.directQuality, 480),
                    onFailure = { active(false) }, onTick = {}, onRelated = { list -> RelatedFeed.remember(video.id, list); remember(list) },
                    mode = DirectPlayer.Mode.PREVIEW, previewTask = preparation, onStarted = { active(true) }, onEnded = { active(false) }))
            } else {
                val url = playerUrl(video.id, preview = true)
                WebPreviewSurface(createPlayer(url, active)) { web -> loadPlayer(web, url) }
            }
        }
    }

    internal enum class Screen(val title: String) {
        HOME("Accueil"), CAPTURES("Captures"), SHORTS("Shorts"), CHANNELS("Abonnements"), LIBRARY("Vous"), STUDIO("Atelier"),
        SEARCH("Recherche"), SETTINGS("Réglages"), WATCH("Lecture"), SHORT_PLAYER("Shorts"),
        CHANNEL("Chaîne"), HISTORY("Historique"), LOCAL_PLAYLISTS("Playlists locales"), LOCAL_PLAYLIST("Playlist"),
        CHANNEL_GROUPS("Groupes d’abonnements"), CHANNEL_GROUP("Groupe")
    }
    private var watchBack = Screen.HOME
    private var watchBackY = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        val createdAt = android.os.SystemClock.uptimeMillis()
        super.onCreate(savedInstanceState)
        Diagnostics.restore(applicationContext)
        installCrashRecorder()
        library = Library(this)
        applyAnimationChoice()
        // Ménage des caches (une fois par jour au plus), 20 s après le démarrage pour ne pas gêner le premier affichage.
        android.os.Handler(mainLooper).postDelayed({
            if (!isDestroyed) worker.execute {
                runCatching { CacheCleanup.run(applicationContext, runCatching { AppUpdates(applicationContext) }.getOrNull(),
                    channelPosts, imageStore) }
            }
        }, 20_000)
        connection.start()
        startFeedRotation()
        AndroidIdentity.packageName = packageName
        AndroidIdentity.certSha1 = signingSha1()
        channelPage = ChannelPage(this)
        loadAvatarCache()
        updatePanel = UpdatePanel(this)
        account = YouTubeAccount(this) {
            val channel = account.profile?.channels?.firstOrNull()
            val owner = channel?.id ?: "guest"
            if (owner != profileOwner) {
                profileOwner = owner
                profilePictures = ProfilePictures()
                capsuleBar = null
                loadProfilePictures()
            }
            account.profile?.avatar?.takeIf { it.isNotBlank() && channel != null }?.let {
                rememberAvatar(owner, it)
            }
            if (screen == Screen.LIBRARY || screen == Screen.CHANNELS) {
                show(screen, readingOrigin?.scrollY ?: 0)
            } else refreshRail()
        }
        studio = Studio(this)
        window.setDecorFitsSystemWindows(false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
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
        if (savedInstanceState == null) showLaunchArt()
        val localVideo = intent.data?.takeIf { intent.action == Intent.ACTION_VIEW && it.scheme == "content" }
        pickerOwner = savedInstanceState?.getString("profile_picker")
        loadProfilePictures()
        val awaitingConsent = savedInstanceState?.getBoolean("youtube_consent_pending") == true
        val returningFromInstallPermission = updatePanel.consumePermissionReturn()
        show(when {
            localVideo != null -> Screen.STUDIO
            awaitingConsent || pickerOwner != null -> Screen.LIBRARY
            returningFromInstallPermission -> Screen.SETTINGS.also { settingsPage = SettingsPage.UPDATES }
            reopenAppearance -> Screen.SETTINGS.also { settingsPage = SettingsPage.APPEARANCE; reopenAppearance = false }
            else -> Screen.HOME
        })
        if (Diagnostics.enabled && savedInstanceState == null) frame.postOnAnimation {
            frame.post { Diagnostics.duration("activityStart", (android.os.SystemClock.uptimeMillis() - createdAt).toDouble()) }
        }
        localVideo?.let(studio::open)
        account.restore(awaitingConsent)
        if (savedInstanceState == null && localVideo == null) frame.post { offerRestore() }
        frame.postDelayed({ offerCrashReport() }, 600)
    }

    // ---------- Rapport de plantage : enregistré sur le téléphone, proposé au lancement suivant

    private val crashFile get() = java.io.File(filesDir, "last_crash.txt")

    /** Garde la trace de l’erreur (version, appareil, pile d’appels) avant qu’Android ferme l’appli. */
    private fun installCrashRecorder() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        if (previous is CrashRecorder) return
        Thread.setDefaultUncaughtExceptionHandler(CrashRecorder(crashFile, previous, runCatching {
            "DigTube ${packageManager.getPackageInfo(packageName, 0).versionName} · Android ${Build.VERSION.RELEASE} · ${Build.MANUFACTURER} ${Build.MODEL}"
        }.getOrDefault("DigTube")))
    }

    private class CrashRecorder(private val file: java.io.File, private val previous: Thread.UncaughtExceptionHandler?,
                                private val header: String) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(thread: Thread, error: Throwable) {
            runCatching {
                val trace = java.io.StringWriter().also { error.printStackTrace(java.io.PrintWriter(it)) }.toString()
                file.writeText("$header\n${java.time.ZonedDateTime.now()}\nFil : ${thread.name}\n\n${trace.take(20_000)}")
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** Après un plantage : propose de copier le rapport (pour le transmettre), puis l’efface. */
    private fun offerCrashReport() {
        val file = crashFile
        if (!file.isFile || isDestroyed) return
        val report = runCatching { file.readText() }.getOrDefault("")
        file.delete()
        if (report.isBlank()) return
        val first = report.lineSequence().drop(4).firstOrNull { it.isNotBlank() }.orEmpty().take(160)
        confirmSheet(Glyph.CLOSE, "DigTube s’est fermé suite à un bug",
            "Le rapport technique a été enregistré (version, modèle du téléphone, erreur ; aucune donnée personnelle).\n\n$first",
            "Copier le rapport", cancel = "Ignorer") {
            val clipboard = getSystemService(android.content.ClipboardManager::class.java)
            clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Rapport DigTube", report))
            notice("Rapport copié : colle-le dans la conversation.", short = true)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (screen !in listOf(Screen.WATCH, Screen.SHORT_PLAYER, Screen.STUDIO)) show(screen)
    }

    private fun show(next: Screen, scrollY: Int = 0) {
        val showStart = android.os.SystemClock.uptimeMillis()
        feedDiagnosticStart = if (next == Screen.HOME && Diagnostics.enabled) showStart else null
        // Ouverture directe d’un autre écran (lien partagé…) : l’image de lancement s’efface sans attendre le fil.
        if (next != Screen.HOME) hideLaunchArt()
        generation++
        shortsAutoOpen = false
        freshFeedPill?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
        freshFeedPill = null
        pendingFreshFeed?.let { fresh ->
            pendingFreshFeed = null
            feedHead = emptyList()
            feedCache = fresh
        }
        homeChannelStrip = null
        homeFeedShelf = null
        rankingJob?.cancel(false)
        rankingJob = null
        homeCardsPrevious.clear()
        homePostBoxesPrevious.clear()
        if (next != Screen.HOME) {
            homeCards.clear()
            homePostBoxes.clear()
        }
        feedPreview.detach()
        onNearBottom = null
        homePostsChanged = null
        shortSessionChanged = null
        shortExposureViews.clear()
        shortsReturnIndex = if (next == Screen.SHORTS && screen == Screen.SHORT_PLAYER &&
            shortPlayerSession != null && shortPlayerSession === shortSession) shortIndex else -1
        if (next != Screen.SHORT_PLAYER) {
            cancelAutomaticAdvance()
            shortPlayerSession = null
            pendingShortAdvance = null
        }
        restoreScrollY = scrollY
        val previous = screen
        if (previous == Screen.CAPTURES) gallery.detach()
        if (next != Screen.STUDIO) studioFromGallery = false
        screen = next
        cascadeShownAt = android.os.SystemClock.uptimeMillis()
        cascadeIndex = 0
        leavePlayer()
        updatePanel.detach()
        if (next != Screen.STUDIO) studio.detach()
        frame.removeAllViews()
        if (next == Screen.SHORT_PLAYER) frame.setBackgroundColor(Color.BLACK) else frame.background = backdrop()
        applyPlayerSystemBars()
        frame.requestApplyInsets()
        if (next == Screen.SHORT_PLAYER) {
            readingOrigin = null
            tapStartedAt = 0L
            return
        }
        val shell = LinearLayout(this).apply {
            orientation = if (resources.configuration.screenWidthDp >= 600) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        }
        frame.addView(shell, FrameLayout.LayoutParams(-1, -1))
        val page = column()
        val rail = navigation()
        currentRail = rail
        if (shell.orientation == LinearLayout.HORIZONTAL) shell.addView(rail, LinearLayout.LayoutParams(dp(108), -1))
        shell.addView(page, if (shell.orientation == LinearLayout.HORIZONTAL) LinearLayout.LayoutParams(0, -1, 1f)
            else LinearLayout.LayoutParams(-1, 0, 1f))
        if (shell.orientation == LinearLayout.VERTICAL && next != Screen.WATCH) {
            shell.addView(rail, LinearLayout.LayoutParams(-1, -2))
        }
        val reading = next == Screen.WATCH
        var topBar: LinearLayout? = null
        if (!reading) {
            val header = row().apply {
                setPadding(dp(16), 0, dp(8), 0)
                minimumHeight = dp(HEADER_HEIGHT)
            }
            if (next == Screen.HOME) {
                header.addView(ImageView(this).apply {
                    setImageResource(R.drawable.brand_mark)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(dp(34), dp(34)))
                val title = gradientText(label("DigTube", 24, textColor, true))
                title.typeface = Typeface.create("sans-serif", Typeface.BOLD)
                title.letterSpacing = -.03f
                title.setPadding(dp(10), 0, 0, 0)
                header.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
                // Bouton rond de l’assistant IA, en dégradé.
                header.addView(FrameLayout(this).apply {
                    background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33ffffff),
                        GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(fillStart, fillEnd)).apply { shape = GradientDrawable.OVAL }, null)
                    elevation = dp(3).toFloat()
                    contentDescription = "Assistant IA"
                    tooltipText = "Assistant IA"
                    isFocusable = true
                    addView(icon(Glyph.SPARK, Color.WHITE), FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
                    setOnClickListener { aiPanel.open() }
                }, LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(6) })
                header.addView(iconButton(Glyph.SEARCH, "Rechercher") { show(Screen.SEARCH) })
                header.addView(iconButton(Glyph.SETTINGS, "Réglages") { openSettings() })
            } else {
                if (next in listOf(Screen.SEARCH, Screen.SETTINGS, Screen.STUDIO, Screen.CHANNEL, Screen.HISTORY,
                        Screen.CAPTURES, Screen.LOCAL_PLAYLISTS, Screen.LOCAL_PLAYLIST, Screen.CHANNEL_GROUPS, Screen.CHANNEL_GROUP)) {
                    header.addView(iconButton(Glyph.BACK, "Retour") { onBackPressed() })
                }
                val title = when {
                    next == Screen.LIBRARY -> account.profile?.channels?.firstOrNull()?.name
                        ?.takeIf { it.isNotBlank() } ?: next.title
                    next == Screen.CHANNEL -> channelPage.title
                    next == Screen.SETTINGS -> settingsPage?.title ?: next.title
                    next == Screen.LOCAL_PLAYLIST -> localPlaylists.get(localPlaylistId)?.name ?: next.title
                    next == Screen.CHANNEL_GROUP -> subscriptionGroups.get(channelGroupId)?.name ?: next.title
                    else -> next.title
                }
                header.addView(label(title, 20, textColor, true).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    typeface = Typeface.create("sans-serif", Typeface.BOLD)
                }, LinearLayout.LayoutParams(0, -2, 1f))
                if (next == Screen.SETTINGS) settingsPage?.let { page ->
                    header.addView(icon(page.glyph, settingTint(page)).apply {
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, LinearLayout.LayoutParams(dp(22), dp(22)).apply { setMargins(dp(6), 0, dp(12), 0) })
                }
                if (next == Screen.LIBRARY)
                    header.addView(iconButton(Glyph.CAMERA, "Galerie des captures") { show(Screen.CAPTURES) })
                if (next == Screen.LIBRARY || next == Screen.CHANNELS)
                    header.addView(iconButton(Glyph.SETTINGS, "Réglages") { openSettings() })
                if (next == Screen.SHORTS) {
                    if (shortSearching) header.addView(iconButton(Glyph.CLOSE, "Fermer la recherche") { toggleShortSearch(false) })
                    else header.addView(iconButton(Glyph.SEARCH, "Rechercher des Shorts") { toggleShortSearch(true) })
                }
                if (next == Screen.CHANNEL) {
                    // Loupe du haut : la page Recherche de l’appli (la recherche dans la chaîne reste dans son onglet).
                    header.addView(iconButton(Glyph.SEARCH, "Rechercher") { show(Screen.SEARCH) })
                    header.addView(iconButton(Glyph.SHARE, "Partager la chaîne") { channelPage.share() })
                }
            }
            topBar = header
        }
        val scroll = ScrollView(this).apply { isFillViewport = true; clipToPadding = false }
        readingOrigin = scroll
        body = column().apply {
            // La barre du haut flotte au-dessus du contenu : on réserve sa hauteur.
            if (!reading) setPadding(dp(16), dp(4) + dp(HEADER_HEIGHT), dp(16), dp(24))
        }
        scroll.addView(body, FrameLayout.LayoutParams(-1, -2))
        val stack = FrameLayout(this)
        stack.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        topBar?.let { bar ->
            bar.background = if (night) android.graphics.drawable.LayerDrawable(arrayOf(
                android.graphics.drawable.ColorDrawable(ground),
                GradientDrawable().apply { setColor(Color.TRANSPARENT); setStroke(dp(1), line) })).apply {
                setLayerInset(1, -dp(2), -dp(2), -dp(2), 0)
            } else android.graphics.drawable.ColorDrawable(ground)
            stack.addView(bar, FrameLayout.LayoutParams(-1, dp(HEADER_HEIGHT), Gravity.TOP))
            hideOnScroll(scroll, bar)
        }
        if (next in listOf(Screen.HOME, Screen.SHORTS, Screen.CHANNELS, Screen.CHANNEL)) pullToRefresh(scroll, stack) { refresh(next) }
        page.addView(stack, LinearLayout.LayoutParams(-1, 0, 1f))
        if (next in listOf(Screen.HOME, Screen.SHORTS, Screen.CHANNELS, Screen.LIBRARY)) {
            updatePanel.attachBanner(column().also { body.addView(it, LinearLayout.LayoutParams(-1, -2)) })
        }
        when (next) {
            Screen.HOME -> {
                if (library.tuning.inlinePreviews) {
                    feedPreview.attach(scroll, topBar)
                    warmUpWebView()
                }
                home()
            }
            Screen.SEARCH -> search(false)
            Screen.SHORTS -> shorts()
            Screen.CHANNELS -> channels()
            Screen.LIBRARY -> personal()
            Screen.SETTINGS -> settings()
            Screen.STUDIO -> studio.attach(body)
            Screen.CAPTURES -> {
                stack.removeView(scroll)
                readingOrigin = null
                gallery.attach(stack, dp(HEADER_HEIGHT))
            }
            Screen.CHANNEL -> channelPage.render(body)
            Screen.HISTORY -> history()
            Screen.LOCAL_PLAYLISTS -> localPlaylistIndex()
            Screen.LOCAL_PLAYLIST -> localPlaylistDetails()
            Screen.CHANNEL_GROUPS -> channelGroupIndex()
            Screen.CHANNEL_GROUP -> channelGroupDetails()
            Screen.WATCH, Screen.SHORT_PLAYER -> Unit
        }
        restorePosition()
        enterPage(page, previous, next)
        reportTiming(next, showStart)
    }

    /** Heure du toucher d’onglet en attente d’affichage (0 : aucun), pour mesurer « toucher → écran affiché ». */
    private var tapStartedAt = 0L

    /**
     * Réglage « Mesurer l’affichage des écrans » : après chaque changement d’écran, une bulle donne le temps de
     * construction de la page et le temps jusqu’à son affichage (depuis le toucher de l’onglet s’il y en a un).
     */
    private fun reportTiming(next: Screen, showStart: Long) {
        val tapped = tapStartedAt.also { tapStartedAt = 0L }
        if (!library.showTimings && !Diagnostics.enabled) return
        val built = android.os.SystemClock.uptimeMillis() - showStart
        val start = if (tapped > 0) tapped else showStart
        frame.postOnAnimation {
            frame.post {
                val shown = android.os.SystemClock.uptimeMillis() - start
                Diagnostics.duration("screen_${next.name}", shown.toDouble())
                if (!library.showTimings) return@post
                android.util.Log.d("DigTubeTiming", "${next.title} : construit en $built ms, affiché en $shown ms")
                notice("${next.title} : construit en $built ms, affiché en $shown ms${if (tapped > 0) " après le toucher" else ""}", short = true)
            }
        }
    }

    private var cascadeShownAt = 0L
    private var cascadeIndex = 0
    private var cascadeResetPending = false

    /**
     * Arrivée en cascade des cartes au premier affichage d’un écran : fondu et petit glissement vers le haut,
     * décalés de 30 ms d’une carte à l’autre. Seulement dans les 2,5 s qui suivent l’ouverture de l’écran
     * (pas pendant le défilement, ni quand le fil se met à jour plus tard) et pour les 10 premières cartes d’un lot.
     */
    internal fun cascade(view: View) {
        if (motionOff() || android.os.SystemClock.uptimeMillis() - cascadeShownAt > 2500) return
        if (!cascadeResetPending) {
            cascadeResetPending = true
            frame.post { cascadeIndex = 0; cascadeResetPending = false }
        }
        val index = cascadeIndex++
        if (index >= 10) return
        view.alpha = 0f
        view.translationY = dp(14).toFloat()
        // ObjectAnimator plutôt que view.animate() : son délai ne resterait pas collé aux animations suivantes.
        android.animation.ObjectAnimator.ofPropertyValuesHolder(view,
            android.animation.PropertyValuesHolder.ofFloat(View.ALPHA, 0f, 1f),
            android.animation.PropertyValuesHolder.ofFloat(View.TRANSLATION_Y, dp(14).toFloat(), 0f)).apply {
            startDelay = index * 30L
            duration = 260
            interpolator = android.view.animation.DecelerateInterpolator(2f)
            start()
        }
    }

    /** Forme d’une carte d’attente : un reflet lumineux la traverse en diagonale (rien si les animations sont réduites). */
    internal fun <T : View> shimmer(view: T): T {
        if (motionOff()) return view
        view.clipToOutline = true
        view.foreground = Shimmer(view, if (night) 0x24FFFFFF else 0x8CFFFFFF.toInt())
        return view
    }

    /** Vrai pendant un retour arrière : la page suivante arrive alors par la gauche. */
    private var navigatingBack = false

    /**
     * Animations réduites : réglage « Réduire les animations », ou animations coupées par Android
     * quand « Forcer les animations » est désactivé.
     */
    internal fun motionOff(): Boolean = library.reduceMotion ||
        (!library.forceAnimations && !android.animation.ValueAnimator.areAnimatorsEnabled())

    /**
     * Arrivée d’un écran : fondu avec léger glissement (vers la gauche en avançant, vers la droite en revenant),
     * simple fondu montant d’un onglet à l’autre. Pas sur le lecteur : sa vidéo (SurfaceView) ne suit pas l’opacité.
     */
    private fun enterPage(page: View, previous: Screen, next: Screen) {
        if (motionOff() || previous == next || next == Screen.WATCH || previous == Screen.SHORT_PLAYER && next == Screen.SHORTS) return
        val tabs = setOf(Screen.HOME, Screen.SHORTS, Screen.CHANNELS, Screen.LIBRARY)
        page.alpha = 0f
        if (previous in tabs && next in tabs) page.translationY = dp(12).toFloat()
        else page.translationX = (if (navigatingBack) -dp(28) else dp(28)).toFloat()
        page.animate().alpha(1f).translationX(0f).translationY(0f).setDuration(250)
            .setInterpolator(android.view.animation.DecelerateInterpolator(2f)).withLayer().start()
    }

    /**
     * Feuille du bas : monte avec un léger rebond, fond assombri, et se ferme en la tirant vers le bas
     * (depuis une zone sans bouton : poignée, en-tête, marges).
     */
    @Suppress("ClickableViewAccessibility")
    internal fun sheetMotion(dialog: android.app.Dialog, root: View) {
        dialog.window?.apply {
            addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(.55f)
            attributes = attributes.apply { windowAnimations = if (motionOff()) 0 else R.style.SheetMotion }
        }
        var startY = 0f
        var dragging = false
        root.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { startY = event.rawY; dragging = true; view.animate().cancel(); true }
                MotionEvent.ACTION_MOVE -> {
                    if (dragging) view.translationY = (event.rawY - startY).coerceAtLeast(0f)
                    dragging
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!dragging) return@setOnTouchListener false
                    dragging = false
                    val pulled = view.translationY
                    if (event.actionMasked == MotionEvent.ACTION_UP && pulled > view.height * .25f) {
                        view.animate().translationY(view.height.toFloat()).setDuration(160)
                            .setInterpolator(android.view.animation.AccelerateInterpolator())
                            .withEndAction { runCatching { dialog.dismiss() } }.start()
                    } else if (pulled > 0f) {
                        view.animate().translationY(0f).setDuration(260)
                            .setInterpolator(android.view.animation.OvershootInterpolator(1.6f)).start()
                    }
                    true
                }
                else -> false
            }
        }
    }

    /**
     * Carte ou tuile touchée : elle se tasse légèrement (96 %) puis rebondit au relâchement. Ne consomme pas le
     * toucher (le clic suit son cours) ; ignorée si un aperçu vidéo joue dedans (la SurfaceView ne suivrait pas).
     */
    @Suppress("ClickableViewAccessibility")
    internal fun pressable(view: View, scale: Float = .96f) {
        fun playing(target: View): Boolean = target is androidx.media3.ui.PlayerView ||
            (target is android.view.ViewGroup && (0 until target.childCount).any { playing(target.getChildAt(it)) })
        view.setOnTouchListener { target, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> if (!motionOff() && !playing(target)) {
                    target.animate().scaleX(scale).scaleY(scale).setDuration(110)
                        .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (target.scaleX != 1f) {
                    target.animate().scaleX(1f).scaleY(1f).setDuration(220)
                        .setInterpolator(android.view.animation.OvershootInterpolator(2.2f)).start()
                }
            }
            false
        }
    }

    /** Recharge les données de l’écran et renouvelle les recommandations. */
    private fun refresh(target: Screen) {
        refreshRound++
        if (target == Screen.HOME) { homePostPicks.clear(); homeBlockKinds.clear() }
        startFeedRotation()
        val visibleFeed = homeFeedShelf?.takeIf { target == Screen.HOME && it.isAttachedToWindow && it.childCount > 0 }
        val previousFeed = feedCache
        feedCache = null
        discoveryCache = null
        relatedCache = null
        resetFeedStream()
        forceHomePosts = target == Screen.HOME
        if (visibleFeed != null && !previousFeed.isNullOrEmpty()) {
            feedCache = previousFeed
            val round = refreshRound
            generation++
            freshFeedPill?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
            freshFeedPill = null
            pendingFreshFeed = null
            onNearBottom = null
            homePostsChanged = null
            fetchFeed(null) { fresh ->
                if (refreshRound == round && !isDestroyed) {
                    if (screen == Screen.HOME && visibleFeed.isAttachedToWindow) loadFeedPosts()
                    offerFreshFeed(visibleFeed, fresh, manual = true)
                }
            }
            notice("Nouvelles recommandations en cours de chargement…")
            return
        }
        if (target == Screen.SHORTS) { shortSession = null; shortsTabResume = -1 }
        if (target == Screen.CHANNEL) channelPage.refresh()
        show(target)
        notice(if (target == Screen.CHANNEL) "Chaîne actualisée." else "Nouvelles recommandations en cours de chargement…")
    }

    private fun startFeedRotation() {
        Recommender.shuffleSeed = System.nanoTime()
        feedImpressions = library.impressions()
        recentShortExposures = library.recentShorts()
    }

    /**
     * Tirer vers le bas quand on est déjà tout en haut : une pastille ronde descend avec le doigt,
     * sa flèche tourne, et au-delà du seuil le relâchement actualise la page.
     */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun pullToRefresh(scroll: ScrollView, stack: FrameLayout, action: () -> Unit) {
        val size = dp(44)
        val threshold = dp(90).toFloat()
        val rest = dp(HEADER_HEIGHT).toFloat() - size
        val arrow = icon(Glyph.REFRESH, accent)
        val bubble = FrameLayout(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(card); if (night) setStroke(dp(1), line) }
            elevation = dp(6).toFloat()
            addView(arrow, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
            translationY = rest
            alpha = 0f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        stack.addView(bubble, FrameLayout.LayoutParams(size, size, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        var startY = 0f
        var pulling = false
        var distance = 0f
        scroll.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { startY = event.rawY; pulling = false; distance = 0f; false }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dy = event.rawY - startY
                    if (!pulling && scroll.scrollY == 0 && dy > dp(8)) { pulling = true; startY = event.rawY }
                    if (!pulling) return@setOnTouchListener false
                    // Résistance : la pastille descend de moins en moins vite.
                    distance = ((event.rawY - startY) * .5f).coerceIn(0f, threshold * 1.4f)
                    if (distance <= 0f && event.rawY < startY) { pulling = false; bubble.alpha = 0f; return@setOnTouchListener false }
                    bubble.translationY = rest + distance + dp(8)
                    // Pastille vite opaque (elle ne laisse plus voir le texte dessous) ; elle grossit jusqu’au seuil.
                    val progress = (distance / threshold).coerceAtMost(1f)
                    bubble.alpha = (distance / dp(14)).coerceAtMost(1f)
                    bubble.scaleX = .6f + .4f * progress
                    bubble.scaleY = .6f + .4f * progress
                    arrow.rotation = progress * 300f
                    arrow.alpha = if (distance >= threshold) 1f else .7f
                    true
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    if (!pulling) return@setOnTouchListener false
                    pulling = false
                    // Animations sur l’horloge réelle : avec les animations Android coupées, view.animate() finissait
                    // instantanément et la pastille restait parfois figée à l’écran.
                    val from = bubble.translationY
                    fun hide() {
                        val start = bubble.translationY
                        LikeEffect.runFrames(200, { t ->
                            bubble.translationY = start + (rest - start) * t
                            bubble.alpha = 1f - t
                        }) { bubble.alpha = 0f; bubble.translationY = rest; bubble.scaleX = 1f; bubble.scaleY = 1f }
                    }
                    if (distance >= threshold && event.actionMasked == android.view.MotionEvent.ACTION_UP) {
                        scroll.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
                        val target = rest + threshold * .7f
                        val turn = arrow.rotation
                        bubble.alpha = 1f
                        arrow.alpha = 1f
                        // Un tour complet de la flèche, puis l’actualisation part et la pastille s’en va.
                        LikeEffect.runFrames(520, { t ->
                            bubble.translationY = from + (target - from) * minOf(1f, t * 3f)
                            arrow.rotation = turn + 360f * t
                        }) { action(); hide() }
                    } else hide()
                    true
                }
                else -> false
            }
        }
    }

    /** Cache la barre du haut quand on descend, la fait réapparaître dès qu’on remonte. */
    private fun hideOnScroll(scroll: ScrollView, bar: View) {
        var hidden = false
        fun place(hide: Boolean) {
            if (hide == hidden) return
            hidden = hide
            bar.animate().cancel()
            bar.animate().translationY(if (hide) -dp(HEADER_HEIGHT).toFloat() else 0f)
                .setDuration(200).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        }
        scroll.setOnScrollChangeListener { _, _, y, _, oldY ->
            val dy = y - oldY
            if (dy != 0) Diagnostics.scrolled()
            recordVisibleShorts()
            trimImages()
            if (dy > 0) checkNearBottom()
            bar.elevation = if (y > dp(4)) dp(3).toFloat() else 0f
            when {
                y < dp(HEADER_HEIGHT) -> place(false)
                dy > dp(3) -> place(true)
                dy < -dp(3) -> place(false)
            }
        }
    }

    /** Près du bas de la page (moins d’environ deux écrans), on demande la suite du fil. */
    private fun checkNearBottom() {
        val scroll = readingOrigin ?: return
        val action = onNearBottom ?: return
        val content = scroll.getChildAt(0) ?: return
        if (content.height - (scroll.scrollY + scroll.height) < scroll.height * 2) action()
    }

    private fun resetFeedStream() {
        feedHead = emptyList()
        feedShown = FEED_PAGE
        feedExtra.clear()
        feedSources = emptyList()
        feedSourceOffset = FEED_SOURCES
        feedOlder.clear()
        feedSearches = 0
        feedExhausted = false
        impressedThisSession.clear()
        feedPosts = null
        feedPostRequest++
        feedPostsCollecting = false
    }

    private fun loadFeedPosts() {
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
            fun lastUpload(id: String) = runCatching { java.time.OffsetDateTime.parse(channelIndex.latest(id)).toInstant().toEpochMilli() }
                .getOrDefault(0L)
            fun read(id: String) = maxOf(cached[id]?.fetchedAt ?: 0L, attempts[id] ?: 0L)
            // Au plus 3 chaînes relues par chargement, aucune si YouTube vient de demander une vérification.
            val refresh = if (YouTubeGuard.blocked) emptyList() else owners.filter { force || cached[it.id]?.fresh(now, relaxed = true) != true }
                .sortedWith(compareByDescending<Channel> { lastUpload(it.id) > read(it.id) }
                    .thenByDescending { if (lastUpload(it.id) > read(it.id)) lastUpload(it.id) else 0L }
                    .thenBy { read(it.id) })
                .take(3)
            runOnUiThread {
                if (isDestroyed || request != feedPostRequest) return@runOnUiThread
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
                        runOnUiThread update@{
                            if (isDestroyed || request != feedPostRequest) return@update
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

    internal fun loadChannelPosts(id: String, force: Boolean, cached: (List<Post>) -> Unit, done: (Result<List<Post>>) -> Unit) {
        val expected = generation
        postReads.execute {
            val entry = channelPosts.cached(id)
            runOnUiThread {
                if (isDestroyed || generation != expected) return@runOnUiThread
                if (entry != null) cached(entry.posts)
                // Lecture récente (moins de 30 min) : déjà affichée, pas de nouvel appel réseau.
                if (!force && entry != null && entry.fresh(System.currentTimeMillis())) {
                    done(Result.success(entry.posts))
                    return@runOnUiThread
                }
                postWorker.execute {
                    val result = runCatching { channelPosts.load(id, force).posts }
                    runOnUiThread {
                        if (!isDestroyed && generation == expected) done(result)
                    }
                }
            }
        }
    }

    private fun restorePosition() {
        val position = restoreScrollY
        if (position == 0) return
        val scroll = readingOrigin ?: return
        scroll.post { if (readingOrigin == scroll) scroll.scrollTo(0, position) }
    }

    private var currentRail: View? = null

    /** Remplace la barre de navigation sans reconstruire la page (ex. avatar connu après la connexion). */
    private fun refreshRail() {
        val old = currentRail ?: return
        val parent = old.parent as? LinearLayout ?: return
        val index = parent.indexOfChild(old)
        val params = old.layoutParams
        parent.removeViewAt(index)
        capsuleBar = null
        val next = navigation()
        parent.addView(next, index, params)
        currentRail = next
    }

    private fun navSelection(): Screen {
        val origin = when (screen) {
            Screen.WATCH, Screen.SHORT_PLAYER -> watchBack
            else -> screen
        }
        val destination = if (origin == Screen.CHANNEL) channelBack else origin
        return when (destination) {
            Screen.SETTINGS, Screen.STUDIO, Screen.CAPTURES, Screen.HISTORY, Screen.LOCAL_PLAYLISTS, Screen.LOCAL_PLAYLIST -> Screen.LIBRARY
            Screen.CHANNEL_GROUPS, Screen.CHANNEL_GROUP -> Screen.CHANNELS
            Screen.SEARCH -> Screen.HOME
            else -> destination
        }
    }

    /** Toucher d’un onglet : Shorts lance directement un Short en grand, les autres ouvrent leur page. */
    private fun openTab(destination: Screen) {
        if (screen == destination) return
        if (destination == Screen.SHORTS) openShortsTab() else show(destination)
    }

    /**
     * Onglet Shorts : le premier Short démarre tout de suite en grand (rien à attendre), la grille se charge derrière ;
     * le bouton retour mène à la grille. Sans Short encore prêt, la grille s’affiche et le premier arrivé s’ouvre.
     */
    private fun openShortsTab() {
        if (shortSearching) return show(Screen.SHORTS)
        val session = ensureShortSession()
        if (session.items.isEmpty()) {
            show(Screen.SHORTS)
            shortsAutoOpen = true
            return
        }
        playShortsTab(session)
    }

    private fun playShortsTab(session: ShortSession) {
        shortsAutoOpen = false
        val index = (shortsTabResume + 1).takeIf { it in session.items.indices } ?: 0
        openShorts(session.items.toList(), index, Screen.SHORTS)
        shortPlayerSession = session
        watchBackY = 0
        loadShortPage(session, preferBuffered = true)
    }

    /** Pièces d’un onglet de la barre capsule, gardées pour changer l’onglet actif sans rien reconstruire. */
    private class CapsuleTab(val destination: Screen, val glyph: Glyph, val tab: LinearLayout, val icon: ImageView?,
                             val ring: FrameLayout?, val caption: TextView)

    private var capsuleBar: View? = null
    private var capsuleTabs: List<CapsuleTab> = emptyList()
    /** Compte dont l’avatar est dans la barre (null : icône) ; un autre compte reconstruit la barre. */
    private var capsuleAccount: String? = null
    private var capsuleAvatarRetry = 0L

    /**
     * Barre « capsule dynamique » (téléphone) : barre flottante arrondie, seul l’onglet actif montre son intitulé,
     * dans une capsule au dégradé de la marque (Vous compris).
     * La barre est construite une seule fois et réutilisée d’un écran à l’autre : l’avatar de l’onglet Vous n’est
     * plus rechargé (fini la lettre orange qui clignote avant la photo). Léger retour haptique au toucher.
     */
    private fun capsuleNavigation(): View {
        val me = account.profile?.channels?.firstOrNull()
        val existing = capsuleBar
        if (existing != null && capsuleAccount == me?.id) {
            (existing.parent as? android.view.ViewGroup)?.removeView(existing)
            updateCapsule()
            return existing
        }
        capsuleAccount = me?.id
        val tabs = listOf(Screen.HOME to Glyph.HOME, Screen.SHORTS to Glyph.SHORTS,
            Screen.CHANNELS to Glyph.CHANNELS, Screen.LIBRARY to Glyph.LIBRARY)
        val bar = row().apply {
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(card)
                cornerRadius = dp(PILL).toFloat()
                setStroke(dp(1), line)
            }
            elevation = dp(6).toFloat()
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        val parts = ArrayList<CapsuleTab>()
        for ((destination, glyph) in tabs) {
            val avatarTab = destination == Screen.LIBRARY && (me != null || profilePictures.avatar != null)
            val tab = row().apply {
                gravity = Gravity.CENTER
                minimumHeight = dp(52)
                contentDescription = destination.title
                isFocusable = true
                setOnClickListener { tapTab(destination) }
            }
            var iconView: ImageView? = null
            var ring: FrameLayout? = null
            if (avatarTab) {
                ring = FrameLayout(this).apply {
                    setPadding(dp(2), dp(2), dp(2), dp(2))
                    addView(personalAvatar(me, 28), FrameLayout.LayoutParams(-1, -1))
                }
                tab.addView(ring, LinearLayout.LayoutParams(dp(32), dp(32)))
            } else {
                val holder = FrameLayout(this)
                iconView = ImageView(this).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
                holder.addView(iconView, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
                tab.addView(holder, LinearLayout.LayoutParams(dp(26), dp(26)))
            }
            val caption = label(destination.title, 14, Color.WHITE, true).apply {
                maxLines = 1
                setPadding(dp(8), 0, dp(2), 0)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            tab.addView(caption)
            bar.addView(tab, LinearLayout.LayoutParams(0, dp(52), 1f).apply { if (tabs.first().first != destination) marginStart = dp(4) })
            parts += CapsuleTab(destination, glyph, tab, iconView, ring, caption)
        }
        val holder = column().apply {
            setPadding(dp(12), dp(6), dp(12), dp(10))
            clipToPadding = false
            addView(bar, LinearLayout.LayoutParams(-1, -2))
        }
        capsuleBar = holder
        capsuleTabs = parts
        capsulePainted = null
        updateCapsule()
        return holder
    }

    /**
     * La barre étant gardée, sa photo de profil ne se recharge plus en la reconstruisant : si elle manque encore
     * (adresse apprise depuis, ou première lecture ratée), on la reprend ici, au plus une fois par minute.
     */
    private fun refreshCapsuleAvatar(ring: FrameLayout) {
        if (profilePictures.avatar != null) return
        val id = capsuleAccount ?: return
        val picture = ((ring.getChildAt(0) as? FrameLayout)?.getChildAt(1) as? ImageView) ?: return
        if (picture.drawable != null) return
        avatarUrls[id]?.let { loadImage(it, picture, ImageKind.AVATARS); return }
        val now = System.currentTimeMillis()
        if (now - capsuleAvatarRetry < 60_000) return
        capsuleAvatarRetry = now
        avatarTried.remove(id)
        avatarUrl(id) { url -> loadImage(url, picture, ImageKind.AVATARS) }
    }

    /** Onglet actuellement peint en capsule dégradée (null : barre pas encore peinte). */
    private var capsulePainted: Screen? = null

    /**
     * Met l’onglet actif en capsule dégradée. Changement d’onglet : la capsule s’étire vers le nouvel onglet,
     * l’intitulé apparaît en fondu et l’icône fait un petit rebond.
     */
    private fun updateCapsule() {
        val selected = navSelection()
        val bar = (capsuleBar as? android.view.ViewGroup)?.getChildAt(0) as? android.view.ViewGroup
        val before = capsulePainted
        if (bar == null || before == null || before == selected || motionOff()) { paintCapsule(selected); return }
        capsulePainted = selected
        bar.post { if (bar.isAttachedToWindow) moveCapsule(bar, navSelection()) else paintCapsule(navSelection()) }
    }

    /** La capsule s’étire vers l’onglet [selected], son intitulé apparaît en fondu, l’icône rebondit. */
    private fun moveCapsule(bar: android.view.ViewGroup, selected: Screen) {
        android.transition.TransitionManager.beginDelayedTransition(bar,
            android.transition.TransitionSet().addTransition(android.transition.ChangeBounds())
                .addTransition(android.transition.Fade()).setDuration(280)
                .setInterpolator(android.view.animation.OvershootInterpolator(1f)))
        paintCapsule(selected)
        capsuleTabs.firstOrNull { it.destination == selected }?.let { part -> pop(part.icon ?: part.ring ?: return@let) }
    }

    /** Onglet touché dont la page n’est pas encore construite (un second toucher change seulement la cible). */
    private var pendingTab: Screen? = null

    /**
     * Toucher d’un onglet : la capsule passe tout de suite sur l’onglet (retour immédiat), puis la page se construit
     * juste après l’affichage de cette image. Avant, rien ne bougeait tant que la page n’était pas prête.
     */
    private fun tapTab(destination: Screen) {
        if (screen == destination && pendingTab == null) return
        frame.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        val bar = (capsuleBar as? android.view.ViewGroup)?.getChildAt(0) as? android.view.ViewGroup
        if (bar == null || !bar.isAttachedToWindow) { openTab(destination); return }
        if (capsulePainted != destination) {
            if (motionOff()) paintCapsule(destination) else moveCapsule(bar, destination)
        }
        val first = pendingTab == null
        if (first) tapStartedAt = android.os.SystemClock.uptimeMillis()
        pendingTab = destination
        if (!first) return
        // Image suivante dessinée (capsule déplacée), puis construction de la page.
        frame.postOnAnimation {
            frame.post {
                val target = pendingTab ?: return@post
                pendingTab = null
                // Retour sur l’onglet déjà affiché : rien à construire, pas de mesure en attente.
                if (target == screen) { tapStartedAt = 0L; return@post }
                if (!isDestroyed) openTab(target)
            }
        }
    }

    /** Peint la barre capsule : onglet actif en dégradé (intitulé, icône blanche, anneau blanc de l’avatar). */
    private fun paintCapsule(selected: Screen) {
        capsulePainted = selected
        capsuleTabs.forEach { part ->
            val active = part.destination == selected
            part.tab.isSelected = active
            part.tab.background = if (active) GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(fillStart, fillEnd))
                .apply { cornerRadius = dp(PILL).toFloat() } else ripple(Color.TRANSPARENT, PILL)
            part.icon?.setImageDrawable(GlyphDrawable(part.glyph, if (active) Color.WHITE else muted, dp(24)))
            part.ring?.let(::refreshCapsuleAvatar)
            part.ring?.background = if (active) GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) } else null
            part.caption.visibility = if (active) View.VISIBLE else View.GONE
            (part.tab.layoutParams as? LinearLayout.LayoutParams)?.let { it.weight = if (active) 2.3f else 1f; part.tab.layoutParams = it }
        }
    }

    private fun navigation(): View {
        val compact = resources.configuration.screenWidthDp < 600
        if (compact) return capsuleNavigation()
        val nav = if (compact) row() else column()
        nav.setBackgroundColor(card)
        nav.setPadding(dp(4), dp(4), dp(4), dp(4))
        val tabs = listOf(Screen.HOME to Glyph.HOME, Screen.SHORTS to Glyph.SHORTS,
            Screen.CHANNELS to Glyph.CHANNELS, Screen.LIBRARY to Glyph.LIBRARY)
        val selected = navSelection()
        for ((destination, glyph) in tabs) {
            val active = selected == destination
            val ink = if (active) accent else muted
            val tab = column().apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(3), 0, dp(3))
                minimumHeight = dp(59)
                background = ripple(android.graphics.Color.TRANSPARENT, 12)
                contentDescription = destination.title
                isSelected = active
                isFocusable = true
                setOnClickListener { openTab(destination) }
            }
            val pill = FrameLayout(this).apply {
                if (active) background = rounded(accentSurface, 18)
                val me = if (destination == Screen.LIBRARY) account.profile?.channels?.firstOrNull() else null
                if (me != null || (destination == Screen.LIBRARY && profilePictures.avatar != null)) {
                    addView(FrameLayout(context).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(Color.TRANSPARENT)
                            setStroke(dp(2), if (active) accent else Color.TRANSPARENT)
                        }
                        setPadding(dp(2), dp(2), dp(2), dp(2))
                        addView(personalAvatar(me, 24), FrameLayout.LayoutParams(-1, -1))
                    }, FrameLayout.LayoutParams(dp(29), dp(29), Gravity.CENTER))
                } else addView(icon(glyph, ink), FrameLayout.LayoutParams(dp(23), dp(23), Gravity.CENTER))
            }
            tab.addView(pill, LinearLayout.LayoutParams(dp(55), dp(29)))
            tab.addView(label(destination.title, 12, ink, active).apply {
                gravity = Gravity.CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            nav.addView(tab, if (compact) LinearLayout.LayoutParams(0, -2, 1f) else LinearLayout.LayoutParams(-1, -2))
        }
        return if (compact) column().apply { addView(rule()); addView(nav) } else nav
    }

    private fun sources(): List<String> {
        // Les chaînes les mieux notées par l’algorithme passent en premier dans la limite des flux chargés.
        val recommender = library.recommender()
        return (library.channels().map(Channel::id) + library.likedChannels().map(LikedChannel::id) +
            library.liked().map(Video::channelId))
            .filter(YouTubeLinks::isChannelId).distinct()
            .sortedByDescending(recommender::channelScore)
    }

    /** Chargement du fil : 3 chaînes à la fois (ménage youtube.com), sur leur propre file. */
    private data class FeedCheck(val channel: String, val result: Result<Pair<String, List<Video>>>)

    private val feedPool = Executors.newFixedThreadPool(3)
    /** Tour d’actualisation déjà servi par une vérification : un nouveau « tirer pour actualiser » raccourcit le délai. */
    private var feedRoundChecked = -1

    internal val channelIndex by lazy { ChannelIndex(this) }

    /** Trois requêtes en vol. Une chaîne prête peut alimenter le fil pendant les autres vérifications. */
    private fun fetchFeed(status: View?, done: (List<Video>) -> Unit) {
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
        val expected = generation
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
        fun current() = expected == generation && !isDestroyed
        fun adoptSources() {
            // Suite du fil (en approchant du bas) : les chaînes encore à charger en entier.
            val complete = ids.filter(index::isComplete)
            val ordered = complete + later + all.filter { it !in complete && it !in later }
            if (feedSources != ordered) {
                feedSources = ordered
                feedSourceOffset = complete.size
                feedExhausted = false
            }
        }
        fun publish() {
            val videos = index.ready()
            android.util.Log.d("DigTubeFeed", "déclencheur : fil chargé (${videos.size} vidéos)")
            feedCache = videos
            videos.forEach { knownVideos.put(it.id, it) }
            done(videos)
        }
        fun firstShow(failed: Boolean) {
            shown = true
            if (!failed) adoptSources()
            // L’animation laisse la place au fil, ou à un message si rien n’a pu être chargé.
            (status?.parent as? android.view.ViewGroup)?.let { parent ->
                val position = parent.indexOfChild(status)
                parent.removeView(status)
                if (failed) parent.addView(column().also { holder ->
                    empty(holder, Glyph.REFRESH, "Fil indisponible pour le moment. Tire la page vers le bas pour réessayer.")
                }, position)
            }
            if (failed) done(emptyList()) else publish()
            restorePosition()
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
            if (isDestroyed) return
            images.execute { index.save() }
            if (round != refreshRound) return
            if (background) {
                adoptSources()
                val complete = index.ready()
                if (restoredOnly && current()) {
                    feedFromSnapshot = false
                    feedCache = complete
                    complete.forEach { knownVideos.put(it.id, it) }
                    homeFeedShelf?.let { renderFeed(it, complete) }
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
            if (isDestroyed) return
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
                runOnUiThread {
                    if (current() && feedFromSnapshot && restored.isNotEmpty()) {
                        feedCache = restored
                        restored.forEach { knownVideos.put(it.id, it) }
                        homeFeedShelf?.let { renderFeed(it, restored) }
                    }
                }
            }
            val checks = java.util.concurrent.ExecutorCompletionService<FeedCheck>(feedPool)
            val remaining = toCheck.iterator()
            var pending = 0
            fun submitNext() {
                if (!remaining.hasNext() || YouTubeGuard.blocked || isDestroyed) return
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
                if (needsFull && !YouTubeGuard.blocked && !isDestroyed) {
                    if (scheduled < FULL_SOURCES) {
                        scheduled++
                        runOnUiThread { targets++ }
                        feedPool.execute {
                            val loaded = !YouTubeGuard.blocked && runCatching {
                                index.mergeFull(id, catalog.uploads(id, result.getOrNull()?.second))
                            }.isSuccess
                            runOnUiThread {
                                if (loaded) fullOk++
                                onFull()
                            }
                        }
                    } else deferred += id
                }
                submitNext()
            }
            runOnUiThread {
                restoredOnly = restoreCatalog && toCheck.isEmpty()
                later = deferred.sortedByDescending(index::latest)
                lightDone = true
                if (finished()) wrapUp() else maybeShow()
            }
        }.start()
        if (!background) feedHandler.postDelayed({ waited = true; maybeShow() }, 1500)
    }

    private val feedHandler by lazy { android.os.Handler(mainLooper) }
    /** Fil frais en attente derrière la pastille « Nouvelles vidéos » : adopté si tu quittes l’accueil sans la toucher. */
    private var pendingFreshFeed: List<Video>? = null

    /** Fil du lancement précédent affiché, fil frais reçu en arrière-plan mais pas encore montré. */
    private var feedFromSnapshot = false
    private var snapshotTried = false
    private var freshFeedPill: View? = null
    private var homeFeedShelf: LinearLayout? = null

    /**
     * Le fil frais est arrivé alors que l’accueil montrait celui du lancement précédent : s’il apporte des nouveautés,
     * une pastille « Nouvelles vidéos » attend ton toucher, même en haut de page (rien ne bouge tout seul) ; sinon le
     * fil est mis à jour en gardant les premières cartes à leur place.
     */
    private fun offerFreshFeed(shelf: LinearLayout, fresh: List<Video>, manual: Boolean = false) {
        feedFromSnapshot = false
        val available = fresh.ifEmpty { feedCache.orEmpty() }
        available.forEach { knownVideos.put(it.id, it) }
        val shownIds = feedCache.orEmpty().mapTo(HashSet(), Video::id)
        val added = available.count { it.id !in shownIds && !it.explicitShort }
        // keepHead : rien de nouveau, les cartes du haut restent où elles sont (pas de vidéos qui changent sous tes yeux).
        fun apply(keepHead: Boolean = false) {
            freshFeedPill?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
            freshFeedPill = null
            pendingFreshFeed = null
            if (!keepHead) feedHead = emptyList()
            android.util.Log.d("DigTubeFeed", "déclencheur : fil frais après le fil gardé (${available.size} vidéos, en-tête gardé : $keepHead)")
            feedCache = available
            if (screen == Screen.HOME && shelf.isAttachedToWindow) renderFeed(shelf, available)
        }
        // Sur l’accueil, les nouveautés attendent toujours ton toucher sur la pastille, même en haut de page :
        // le fil affiché ne se réordonne jamais tout seul.
        val scrolled = (readingOrigin?.scrollY ?: 0) > 0
        if (screen != Screen.HOME || !shelf.isAttachedToWindow || (added == 0 && !scrolled)) {
            apply(keepHead = added == 0 && !manual)
            return
        }
        val root = findViewById<FrameLayout>(android.R.id.content) ?: return apply()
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
                readingOrigin?.smoothScrollTo(0, 0)
            }
        }
        freshFeedPill?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
        freshFeedPill = pill
        pendingFreshFeed = available
        root.addView(pill, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(HEADER_HEIGHT + 14)
        })
        pill.translationY = -dp(40).toFloat()
        pill.alpha = 0f
        LikeEffect.runFrames(260, { t -> pill.translationY = -dp(40) * (1 - t); pill.alpha = t })
    }

    private fun home() {
        // Pas de titre : le fil commence directement par la bande des chaînes (tirer vers le bas pour actualiser).
        loadFeedPosts()
        homeChannelStrip = if (library.homeChannels) column().also {
            body.addView(it)
            favouriteStrip(it, home = true)
        } else null
        resumeShelf(Screen.HOME, 1)
        val shelf = column().also { homeFeedShelf = it }
        body.addView(shelf)
        val cached = feedCache
        if (cached != null) {
            renderFeed(shelf, cached)
        } else {
            val status = funLoader(listOf("On creuse ton fil…", "On fouille tes chaînes…", "On déniche des pépites…",
                "On secoue l’algorithme…", "Presque prêt…"), skeletons = 2)
            body.addView(status)
            if (refreshRound == 0 && !snapshotTried) {
                val expected = generation
                val round = refreshRound
                feedPool.execute {
                    val saved = channelIndex.preview()
                    runOnUiThread {
                        if (isDestroyed || expected != generation || round != refreshRound) return@runOnUiThread
                        snapshotTried = true
                        if (saved.isEmpty()) {
                            fetchFeed(status) { videos -> renderFeed(shelf, videos) }
                        } else {
                            body.removeView(status)
                            feedCache = saved
                            feedFromSnapshot = true
                            saved.forEach { knownVideos.put(it.id, it) }
                            renderFeed(shelf, saved)
                            restorePosition()
                            fetchFeed(null) { fresh -> if (refreshRound == round) offerFreshFeed(shelf, fresh) }
                        }
                    }
                }
            } else fetchFeed(status) { videos -> renderFeed(shelf, videos) }
        }
        loadDiscovery(shelf)
        loadRelated(shelf)
    }

    /** Pastilles grises de la taille exacte de la bande des chaînes, le temps de connaître l’ordre. */
    private fun stripPlaceholder(count: Int): View {
        val strip = row().apply { setPadding(0, dp(2), 0, dp(8)); gravity = Gravity.TOP }
        repeat(count) {
            strip.addView(column().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(4), 0, dp(4), 0)
                addView(shimmer(View(context).apply {
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(surface) }
                }), LinearLayout.LayoutParams(dp(50), dp(50)))
                addView(shimmer(View(context).apply { background = rounded(surface, PILL) }),
                    LinearLayout.LayoutParams(dp(40), dp(9)).apply { topMargin = dp(6); bottomMargin = dp(2) })
            }, LinearLayout.LayoutParams(dp(66), -2))
        }
        return android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isEnabled = false
            contentDescription = "Chargement des chaînes"
            addView(strip)
            alpha = .7f
        }
    }

    /** Va chercher les vidéos liées à tes J’aime et à ton historique (lecture de youtube.com, en arrière-plan). */
    private fun loadRelated(shelf: LinearLayout) {
        if (relatedCache != null || library.tuning.related == 0) return
        relatedCache = emptyList()
        val hidden = library.hiddenChannels().mapTo(HashSet(), Channel::id)
        val round = Recommender.shuffleSeed xor refreshRound.toLong()
        Thread {
            val picks = runCatching { RelatedFeed.build(library, round, hidden) }.getOrDefault(emptyList())
            runOnUiThread {
                if (isDestroyed || relatedCache?.isEmpty() != true) return@runOnUiThread
                relatedCache = picks
                picks.forEach { knownVideos.put(it.video.id, it.video) }
                if (picks.isNotEmpty() && screen == Screen.HOME && shelf.isAttachedToWindow &&
                    (readingOrigin?.scrollY ?: 0) == 0) feedCache?.let {
                    android.util.Log.d("DigTubeFeed", "déclencheur : vidéos liées (${picks.size})")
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
    private fun favouriteStrip(parent: LinearLayout, home: Boolean = false) {
        val liked = library.likedChannels().map { Channel(it.id, it.name) }
        val all = (liked + library.channels()).distinctBy(Channel::id)
        val feed = feedCache
        if (home && feed == null) {
            if (all.isNotEmpty() && parent.tag != "placeholder") {
                parent.tag = "placeholder"
                parent.removeAllViews()
                parent.addView(stripPlaceholder(minOf(all.size + 1, 8)))
            }
            return
        }
        val videos = if (home) feed.orEmpty().asSequence()
            else sequenceOf(feedCache.orEmpty(), feedExtra, discoveryCache.orEmpty(), knownVideos.snapshot().values).flatMap { it.asSequence() }
        val channels = channelsByLatestUpload(all, videos).take(30)
        if (parent.tag == channels) return
        parent.tag = channels
        val scrollX = (parent.getChildAt(0) as? android.widget.HorizontalScrollView)?.scrollX ?: 0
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
                setOnClickListener { openChannel(channel) }
            }
            val ring = FrameLayout(this).apply {
                background = if (library.isChannelLiked(channel.id)) GradientDrawable(
                    GradientDrawable.Orientation.TL_BR, intArrayOf(accent, accentEnd)).apply { shape = GradientDrawable.OVAL }
                    else GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(getColor(R.color.line)) }
                setPadding(dp(2), dp(2), dp(2), dp(2))
            }
            ring.addView(avatar(channel.id, channel.name, 46, clickable = false), FrameLayout.LayoutParams(dp(46), dp(46)))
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
            setOnClickListener { channelsTab = ChannelsTab.FOLLOWED; show(Screen.CHANNELS) }
            addView(FrameLayout(context).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(accentSurface) }
                addView(icon(Glyph.CHEVRON, accent), FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
            }, LinearLayout.LayoutParams(dp(50), dp(50)))
            addView(label("Tout voir", 12, accent, true).apply { gravity = Gravity.CENTER; setPadding(0, dp(3), 0, 0) },
                LinearLayout.LayoutParams(dp(58), -2))
        })
        parent.addView(android.widget.HorizontalScrollView(this).apply {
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
        val interests = if (refreshRound == 0) recommender.topInterests()
            else recommender.topInterests(8).shuffled(java.util.Random(refreshRound.toLong())).take(3)
        if (recommender.tuning.discovery == 0 || interests.isEmpty()) return
        discoveryCache = emptyList()
        val catalog = Catalog(library.apiKey)
        task({ catalog.discover(interests).filter(recommender::relevant) }, reportError = false) { found ->
            discoveryCache = found
            android.util.Log.d("DigTubeFeed", "déclencheur : découverte (${found.size} vidéos)")
            found.forEach { knownVideos.put(it.id, it) }
            if (shelf.isAttachedToWindow && (readingOrigin?.scrollY ?: 0) == 0) feedCache?.let { renderFeed(shelf, it) }
        }
    }

    private fun savedClips() = library.shorts().map { knownVideos.get(it.id)?.copy(explicitShort = true) ?: it }

    private fun savedShorts(videos: List<Video>) =
        rankSavedShorts(library.recommender(), videos, savedClips(), unavailableShorts)

    /**
     * Fil infini : d’abord les vidéos jamais vues ni déjà proposées trois fois, puis, en approchant du bas,
     * d’autres chaînes suivies, des vidéos plus anciennes de tes chaînes et des recherches sur tes sujets
     * (ces deux dernières avec une clé YouTube). Les vidéos déjà vues ne reviennent qu’à la toute fin.
     */
    private var feedDiagnosticStart: Long? = null

    private fun renderFeed(list: LinearLayout, source: List<Video>) {
        if (homeFeedShelf !== list || isDestroyed) return
        val ticket = ++rankingTicket
        val expected = generation
        val inputs = HomeRanking(library.recommender(), library.watchedIds(), feedImpressions,
            library.shortMaxSeconds.toLong(), library.verticalIds(), savedClips(), unavailableShorts.toSet(),
            source.toList(), discoveryCache.orEmpty().toList(), feedExtra.toList(), relatedCache.orEmpty().toList(),
            feedHead, library.channels().mapTo(HashSet(), Channel::id), recentShortExposures)
        rankingJob?.cancel(false)
        rankingJob = rankingWorker.submit {
            val order = inputs.compute()
            runOnUiThread {
                if (ticket != rankingTicket || generation != expected || isDestroyed || homeFeedShelf !== list) return@runOnUiThread
                if (feedExtra.size != inputs.feedExtra.size || inputs.recommender !== library.recommender()) {
                    renderFeed(list, source)
                    return@runOnUiThread
                }
                val first = list.childCount == 0
                onNearBottom = null
                displayFeed(list, source, order)
                homeCardsPrevious.clear()
                homePostBoxesPrevious.clear()
                if (first) restorePosition()
            }
        }
    }

    private fun displayFeed(list: LinearLayout, source: List<Video>, order: RankedHome) {
        if (source.isNotEmpty()) feedDiagnosticStart?.let { started ->
            feedDiagnosticStart = null
            list.postOnAnimation {
                if (list.isAttachedToWindow) Diagnostics.duration("feedCards",
                    (android.os.SystemClock.uptimeMillis() - started).toDouble())
            }
        }
        val round = refreshRound
        list.post { hideLaunchArt() }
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
            android.util.Log.d("DigTubeFeed", "rendu #$render : ${source.size} vidéos, cartes reprises $feedCardsReused, " +
                "reconstruites $feedCardsBuilt, posts reconstruits $homePostBoxesBuilt")
            homePostBoxesBuilt = 0
        }
        val (recommender, watchedIds, seen, shortIds, known, stream, later, clips, rediscovery, relatedReasons, headIds) = order
        feedHead = headIds
        fun why(video: Video) = relatedReasons[video.id]?.takeIf { !recommender.knows(video.channelId) || recommender.reason(video) == null }
            ?: recommender.reason(video)
        if (!feedFromSnapshot && (stream.isNotEmpty() || clips.isNotEmpty())) {
            val head = stream.take(14) + clips.take(6)
            val top = (head + stream.take(20) + clips.take(20)).distinctBy(Video::id).take(20)
            worker.execute { channelIndex.rememberHead(top) }
        }
        val clipIds = clips.mapTo(HashSet(), Video::id)
        // Enregistrement des seules impressions nouvelles de cette session.
        fun impress(items: List<Video>) {
            val ids = items.map(Video::id).filter(impressedThisSession::add)
            if (ids.isNotEmpty()) worker.execute { library.addImpressions(ids) }
        }

        val postSlots = ArrayList<LinearLayout>()
        val shownPostIds = HashSet<String>()
        val shownPostOwners = HashSet<String>()
        var previousOwner: String? = null
        // Tirage propre à chaque actualisation : ordre des posts et emplacements des encarts changent.
        val layoutSeed = Recommender.shuffleSeed xor (refreshRound.toLong() * 0x9E3779B97F4A7C15uL.toLong())
        val layoutRandom = java.util.Random(layoutSeed)
        fun fillPosts() {
            val pool = feedPosts.orEmpty().filter { (owner, _) -> owner.id !in hiddenIds }.sortedWith(compareBy<Pair<Channel, Post>> { (_, post) -> post.id in recentPosts }
                .thenBy { (_, post) -> java.util.Random(post.id.hashCode().toLong() xor layoutSeed).nextDouble() })
            val scroll = readingOrigin
            val top = if (scroll != null && scroll.scrollY > 0) IntArray(2).also(scroll::getLocationInWindow)[1] else null
            postSlots.forEachIndexed { slotIndex, holder ->
                if (holder.childCount > 0) return@forEachIndexed
                // Ne pousse pas le contenu déjà visible quand une chaîne répond après un défilement.
                if (top != null && holder.isLaidOut && IntArray(2).also(holder::getLocationInWindow)[1] < top) return@forEachIndexed
                // Post déjà montré à cet emplacement depuis la dernière actualisation : il reste le même.
                val kept = homePostPicks.getOrNull(slotIndex)?.let { id ->
                    pool.firstOrNull { (_, post) -> post.id == id && post.id !in shownPostIds }
                }
                val candidate = kept ?: if (feedPostsCollecting) {
                    pool.firstOrNull { (owner, post) -> owner.id !in shownPostOwners && post.id !in shownPostIds }
                } else {
                    pool.firstOrNull { (owner, post) -> owner.id != previousOwner && post.id !in shownPostIds }
                        ?: pool.firstOrNull { (_, post) -> post.id !in shownPostIds }
                } ?: return
                val (owner, post) = candidate
                if (slotIndex < homePostPicks.size) homePostPicks[slotIndex] = post.id
                else if (slotIndex == homePostPicks.size) homePostPicks += post.id
                shownPostIds += post.id
                recentPosts.remove(post.id)
                recentPosts += post.id
                while (recentPosts.size > 80) recentPosts.remove(recentPosts.first())
                shownPostOwners += owner.id
                previousOwner = owner.id
                // Même post qu’au rendu précédent : sa carte est reprise (images déjà affichées, pas de saut).
                homePostBoxesPrevious.remove(post.id)?.let { box ->
                    (box.parent as? android.view.ViewGroup)?.removeView(box)
                    holder.addView(box)
                    homePostBoxes[post.id] = box
                    return@forEachIndexed
                }
                homePostBoxesBuilt++
                // Pas d’en-tête « Post · chaîne » : le nom et l’avatar de la chaîne sont déjà dans la carte.
                val box = column().apply { background = rounded(card, 18); setPadding(dp(14), dp(4), dp(14), dp(4)); elevation = dp(1).toFloat() }
                channelPage.postCard(box, post, owner, Screen.HOME, divider = false)
                trackChannel(box, owner.id)
                holder.addView(box, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(10), 0, dp(14)) })
                homePostBoxes[post.id] = box
            }
        }
        homePostsChanged = ::fillPosts
        fun reservePost(target: LinearLayout) {
            if (feedPostOwners.isEmpty()) return
            postSlots += column().also(target::addView)
            fillPosts()
        }

        // Chaque encart est choisi selon ce qui est réellement prêt : un post disponible passe avant une place vide,
        // Shorts et posts alternent quand les deux sont prêts. Les blocs Shorts alternent entre grille et carrousel.
        var clipCursor = 0
        var blockIndex = 0
        var lastKind = layoutRandom.nextInt(2)
        var gridNext = refreshRound % 2 == 0
        // Écart entre deux encarts : 4 à 8 vidéos, tiré au sort à chaque fois.
        var nextBlock = 4 + layoutRandom.nextInt(5)
        // Posts reçus et pas encore placés (les places vides réservées les prendront en premier).
        fun readyPosts(): Int {
            val waiting = postSlots.count { it.childCount == 0 }
            return feedPosts.orEmpty().count { (owner, post) -> owner.id !in hiddenIds && post.id !in shownPostIds } - waiting
        }
        fun block(target: LinearLayout) {
            val shortsOk = recommender.tuning.shortsInHome && clipCursor < clips.size
            val postsExpected = feedPostOwners.isNotEmpty()
            val index = blockIndex++
            // Encart déjà décidé à un rendu précédent : même nature, pour ne pas déplacer ce qui est déjà lu.
            val kind = homeBlockKinds.getOrNull(index) ?: run {
                val postOk = postsExpected && readyPosts() > 0
                when {
                    postOk && shortsOk -> if (lastKind == BLOCK_POST) BLOCK_SHORTS else BLOCK_POST
                    postOk -> BLOCK_POST
                    // Shorts prêts, posts encore en route : les Shorts s’affichent tout de suite et une place vide
                    // (invisible) suit, prise par le premier post qui arrive si elle est encore sous ta lecture.
                    shortsOk -> if (postsExpected && feedPostsCollecting) BLOCK_SHORTS_THEN_POST else BLOCK_SHORTS
                    else -> BLOCK_POST
                }.also { homeBlockKinds += it }
            }
            lastKind = if (kind == BLOCK_POST) BLOCK_POST else BLOCK_SHORTS
            if (kind == BLOCK_POST || !shortsOk) {
                reservePost(target)
            } else {
                val count = if (gridNext) HOME_SHORT_GRID_SIZE else HOME_SHORT_CAROUSEL_SIZE
                val end = minOf(clipCursor + count, clips.size)
                val chunk = clips.subList(clipCursor, end).filter { it.channelId !in hiddenIds }
                if (clipCursor == 0) impress(chunk.take(HOME_SHORT_GRID_SIZE))
                if (gridNext) {
                    shortGrid(target, chunk, "Shorts", Screen.HOME, columns = 2, more = { show(Screen.SHORTS) })
                } else {
                    shortCarousel(target, chunk)
                }
                clipCursor = end
                gridNext = !gridNext
                if (kind == BLOCK_SHORTS_THEN_POST) reservePost(target)
            }
        }
        fun put(target: LinearLayout, index: Int, video: Video) {
            card(target, video, Screen.HOME, why(video))
            if (index == 7 && rediscovery != null && rediscovery.id !in library.dislikedIds())
                card(target, rediscovery, Screen.HOME, "À redécouvrir")
            if (index >= nextBlock) {
                block(target)
                nextBlock = index + 4 + layoutRandom.nextInt(5)
            }
        }
        stream.firstOrNull()?.let { card(list, it, Screen.HOME, why(it)) }
        block(list)
        if (stream.isEmpty() && clips.isEmpty() && later.isEmpty()) {
            repeat(2) { reservePost(list) }
            section(list, "Ton fil", "Tu peux ajouter une chaîne ou ouvrir une vidéo YouTube directement.")
            list.addView(button("Ajouter une chaîne", true) { addChannel() })
            list.addView(button("Ouvrir un lien") { openLink() })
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
                remaining.take(20).forEach { card(cards, it, Screen.HOME, "Déjà vue") }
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
                addView(button("Nouvelles recommandations", true, Glyph.REFRESH) { refresh(Screen.HOME) }, LinearLayout.LayoutParams(-1, -2))
                addView(button("Ajouter une chaîne", glyph = Glyph.CHANNELS) { addChannel() }, LinearLayout.LayoutParams(-1, -2))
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
                        channelIndex.mergeFull(id, videos)
                    }
                }
                if (rss.isNotEmpty()) channelIndex.save()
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
                runOnUiThread {
                    if (isDestroyed || round != refreshRound || homeCards !== renderCards || homeFeedShelf !== list) return@runOnUiThread
                    feedSourceOffset += rss.size
                    if (topic != null) feedSearches++
                    feedOlder.putAll(nextCursors)
                    found.filter(Video::explicitShort).mapTo(shortIds, Video::id)
                    val newClips = rankedClips.filter { clipIds.add(it.id) }
                    clips += rotateShorts(newClips, watchedIds, seen, recentShortExposures)
                    val batch = rankedVideos.filter { it.id !in shortIds && it.id !in known }
                    remember(newClips)
                    batch.forEach { knownVideos.put(it.id, it); known += it.id }
                    feedExtra += batch
                    feedExtra += newClips
                    stream += spreadChannels(batch, before = stream)
                    loading = false
                    footer.removeAllViews()
                    more()
                }
            }.start()
        }
        onNearBottom = { more() }
        list.post { checkNearBottom() }
    }

    private fun search(short: Boolean) {
        val currentQuery = if (short) shortQuery else query
        val currentResults = if (short) shortResults else searchResults
        if (!short && currentQuery.isBlank()) searchHero()
        val field = searchBar(body, if (short) "Shorts, sujet ou #tag" else "Rechercher sur YouTube", currentQuery,
            autofocus = currentQuery.isBlank(), onCleared = if (short) ({
                if (screen == Screen.SHORTS && shortSearching) toggleShortSearch(true)
            }) else ({
                if (screen == Screen.SEARCH && query.isNotBlank()) {
                    query = ""
                    searchResults = Page(emptyList())
                    channelResults = emptyList()
                    channelQuery = ""
                    show(Screen.SEARCH)
                }
            })) { term -> find(term, short, false) }
        if (!short && currentQuery.isBlank()) luckyChannels()
        if (!short && currentQuery.isBlank()) searchIdeas(field)
        if (!short && currentQuery.isNotBlank() && channelQuery == currentQuery && channelResults.isNotEmpty()) channelMatches(currentQuery)
        if (!short && library.apiKey.isBlank()) {
            section(body, "Recherche YouTube", "La recherche de vidéos par mots-clés demande une clé YouTube Data API. " +
                "Les @pseudos de chaînes et les liens directs fonctionnent sans clé.")
            body.addView(button("Configurer la clé", true, Glyph.SETTINGS) { openSettings(SettingsPage.API) })
            return
        }
        if (currentQuery.isBlank()) return
        section(body, if (short) "Shorts trouvés" else "Résultats", "Source · YouTube")
        if (currentResults.items.isEmpty()) body.addView(label("Aucun résultat sur cette page.", 16, muted))
        val ranked = library.recommender().rank(currentResults.items) { false }
        if (short) shortGrid(body, ranked, null, Screen.SHORTS, limit = ranked.size)
        else {
            val (clips, videos) = ranked.partition(Video::explicitShort)
            if (clips.isNotEmpty()) shortGrid(body, clips, "Shorts", Screen.SEARCH, limit = clips.size)
            videos.forEach { card(body, it, Screen.SEARCH) }
        }
        if (currentResults.next != null) body.addView(button("Charger la suite") { find(currentQuery, short, true) })
    }

    // ---------- « J’ai de la chance » : chaînes que tu ne suis pas, trouvées avec des mots-clés tirés de tes goûts

    private var luckyBusy = false
    private var luckyKeywords: List<String> = emptyList()
    private var luckyLeads: List<ChannelLead> = emptyList()
    private val luckyRandom = java.util.Random()

    /** Chaînes à ne jamais proposer : suivies, aimées, abonnements du compte, masquées ou écartées. */
    private fun knownChannelIds(): HashSet<String> {
        val ids = (library.channels() + library.dismissedChannels() + library.hiddenChannels() +
            account.profile?.subscriptions?.items.orEmpty()).mapTo(HashSet(), Channel::id)
        ids += library.likedChannels().map(LikedChannel::id)
        return ids
    }

    /** Encart de la page Recherche : bouton « J’ai de la chance », mots-clés tirés et chaînes trouvées. */
    private fun luckyChannels() {
        val box = column().apply {
            background = rounded(card, 18)
            elevation = dp(1).toFloat()
            setPadding(dp(14), dp(12), dp(14), dp(14))
        }
        val head = row().apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(icon(Glyph.SPARK, accent), LinearLayout.LayoutParams(dp(24), dp(24)))
        val copy = column().apply { setPadding(dp(10), 0, 0, 0) }
        copy.addView(label("Chaînes à découvrir", 16, textColor, true))
        copy.addView(label("Mots-clés tirés au sort dans ce que tu aimes et regardes. Uniquement des chaînes que tu ne suis pas.",
            13, muted))
        head.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(head)
        box.addView(button(when {
            luckyBusy -> "Recherche sur YouTube…"
            luckyKeywords.isEmpty() -> "J’ai de la chance"
            else -> "Relancer avec d’autres mots-clés"
        }, true, Glyph.SPARK) { runLucky() }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        body.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
        if (luckyKeywords.isEmpty()) return
        body.addView(label("Mots-clés : ${luckyKeywords.joinToString(" · ")}", 13, muted).apply { setPadding(dp(4), dp(10), 0, dp(4)) })
        val known = knownChannelIds()
        val leads = luckyLeads.filter { it.profile.id !in known }
        if (leads.isEmpty()) body.addView(label("Aucune nouvelle chaîne pour ces mots-clés. Relance pour en tirer d’autres.", 14, muted)
            .apply { setPadding(dp(4), 0, 0, dp(4)) })
        leads.forEach { lead ->
            suggestionCard(body, ChannelSuggestion(lead.profile.channel, ChannelSuggestionReason.YOUTUBE), lead.reason, lead.profile)
            body.addView(View(this), LinearLayout.LayoutParams(-1, dp(8)))
        }
    }

    /**
     * Tire 2 mots-clés, cherche des vidéos sur YouTube en arrière-plan (sans clé ni quota) et garde leurs chaînes
     * inconnues dont au moins une vidéo correspond à tes goûts. Jusqu’à 3 tirages si un tirage ne donne rien.
     * Tu peux continuer à naviguer pendant la recherche : une notification courte annonce le résultat.
     */
    private fun runLucky() {
        if (luckyBusy) return
        val recommender = library.recommender()
        if (recommender.interests.isEmpty()) {
            notice("Aime ou regarde quelques vidéos : leurs mots-clés serviront à chercher de nouvelles chaînes.")
            return
        }
        luckyBusy = true
        val excluded = knownChannelIds()
        val random = java.util.Random(luckyRandom.nextLong())
        if (screen == Screen.SEARCH) show(Screen.SEARCH, readingOrigin?.scrollY ?: 0)
        Thread {
            var keywords = emptyList<String>()
            var leads = emptyList<ChannelLead>()
            var failure: Throwable? = null
            for (attempt in 0 until 3) {
                keywords = recommender.luckyKeywords(random)
                if (keywords.isEmpty()) break
                val found = runCatching { Extraction.channelsAbout(keywords.joinToString(" "), excluded) }
                    .onFailure { failure = it }.getOrNull() ?: break
                leads = found.filter { lead ->
                    lead.titles.any { title -> recommender.relevant(Video(id = "", title = title, channel = lead.profile.name, channelId = lead.profile.id)) }
                }
                if (leads.isNotEmpty()) break
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                luckyBusy = false
                val error = failure
                if (error != null && leads.isEmpty()) {
                    notice(if (YouTubeGuard.isBotCheck(error)) YouTubeGuard.MESSAGE else "Recherche impossible pour le moment. Réessaie dans un instant.")
                } else {
                    luckyKeywords = keywords
                    luckyLeads = leads
                    leads.forEach { if (it.profile.avatar.isNotBlank()) rememberAvatar(it.profile.id, it.profile.avatar) }
                    // Elles rejoignent aussi les suggestions de l’onglet Abonnements.
                    suggestedChannels = (suggestedChannels + leads).distinctBy { it.profile.id }
                    notice(if (leads.isEmpty()) "Aucune nouvelle chaîne trouvée. Relance pour d’autres mots-clés."
                        else "${leads.size} chaîne${if (leads.size > 1) "s" else ""} à découvrir (${keywords.joinToString(" · ")}).", short = true)
                }
                if (screen == Screen.SEARCH && query.isBlank()) show(Screen.SEARCH, readingOrigin?.scrollY ?: 0)
            }
        }.start()
    }

    private var channelResults: List<ChannelProfile> = emptyList()
    private var channelQuery = ""
    private val channelPreviews = HashMap<String, List<Video>>()
    private val expandedChannels = HashSet<String>()

    internal fun find(raw: String, short: Boolean, more: Boolean) {
        val term = raw.trim()
        if (term.isBlank()) return
        if (!short) YouTubeLinks.video(term, bare = false)?.let { watch(it, Screen.SEARCH); return }
        val old = if (short) shortResults else searchResults
        val catalog = Catalog(library.apiKey)
        if (!short && !more) {
            // Recherche principale : chaînes correspondantes (avec bouton S’abonner) puis vidéos.
            val handleOnly = YouTubeLinks.channel(term) != null
            task({
                val channels = runCatching { catalog.findChannels(term) }.getOrDefault(emptyList())
                val videos = if (library.apiKey.isBlank() || handleOnly) Page(emptyList())
                    else catalog.search(term, false, null)
                channels to videos
            }) { (channels, page) ->
                channels.forEach { if (it.avatar.isNotBlank()) rememberAvatar(it.id, it.avatar) }
                library.rememberSearch(term)
                channelResults = channels
                channelQuery = term
                expandedChannels.clear()
                // La correspondance exacte s’ouvre d’emblée avec ses dernières vidéos.
                channels.firstOrNull()?.let { first ->
                    val wanted = term.removePrefix("@").substringAfterLast("/@").lowercase(Locale.FRENCH)
                    if (first.handle.removePrefix("@").lowercase(Locale.FRENCH) == wanted || first.id == term) expandedChannels += first.id
                }
                query = term
                searchResults = Page(page.items.distinctBy(Video::id), page.next)
                if (channels.isEmpty() && library.apiKey.isBlank()) notice("Aucune chaîne trouvée pour « $term ».")
                show(Screen.SEARCH)
            }
            return
        }
        task({ catalog.search(term, short, if (more) old.next else null) }) { page ->
            val result = Page((if (more) old.items + page.items else page.items).distinctBy(Video::id), page.next)
            if (!more) library.rememberSearch(term)
            if (short) { shortSearching = true; shortQuery = term; shortResults = result } else { query = term; searchResults = result }
            show(if (short) Screen.SHORTS else Screen.SEARCH)
        }
    }

    /** Chaînes trouvées par la recherche, avec un bouton S’abonner direct. */
    private fun channelMatches(term: String) {
        val wanted = term.trim().removePrefix("@").substringAfterLast("/@").lowercase(Locale.FRENCH)
        sectionHeader(body, if (channelResults.size == 1) "Chaîne" else "Chaînes", "${channelResults.size}", null)
        channelResults.forEach { profile ->
            val channel = profile.channel
            val exact = profile.handle.removePrefix("@").lowercase(Locale.FRENCH) == wanted ||
                profile.name.lowercase(Locale.FRENCH) == wanted || profile.id == term.trim()
            val box = column().apply {
                background = rounded(card, 18)
                elevation = dp(1).toFloat()
            }
            val tile = row().apply {
                setPadding(dp(12), dp(12), dp(4), dp(8))
                background = ripple(Color.TRANSPARENT, 18)
                isFocusable = true
                setOnClickListener { openChannel(channel) }
            }
            box.addView(tile)
            tile.addView(avatar(profile.id, profile.name, 44, clickable = false), LinearLayout.LayoutParams(dp(44), dp(44)))
            val copy = column().apply { setPadding(dp(12), 0, dp(8), 0) }
            copy.addView(label(profile.name, 16, textColor, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            val details = listOfNotNull(profile.handle.ifBlank { null },
                profile.subscribers?.let { countLabel(it, "abonné", "abonnés") }).joinToString(" · ")
            if (details.isNotBlank()) copy.addView(label(details, 13, muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            if (exact) copy.addView(label("✓ Correspondance exacte", 12, accent, true).apply { setPadding(0, dp(2), 0, 0) })
            else if (profile.description.isNotBlank()) copy.addView(label(profile.description.replace('\n', ' '), 12, muted).apply {
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            tile.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
            val followed = library.isFollowed(channel.id)
            tile.addView(button(if (followed) "Abonné" else "S’abonner", !followed, if (followed) Glyph.CHECK else Glyph.PLUS) {
                if (followed) library.unfollow(channel.id) else library.follow(channel)
                followBurst(tapped, !followed)
                feedCache = null
                notice(if (followed) "Abonnement retiré : ${channel.name}" else "Abonné à ${channel.name}")
                show(Screen.SEARCH, readingOrigin?.scrollY ?: 0)
            }.apply { minHeight = dp(40); minimumHeight = dp(40); setPadding(dp(12), 0, dp(14), 0) },
                LinearLayout.LayoutParams(-2, -2))
            channelPreview(box, profile)
            body.addView(box, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(1), dp(5), dp(1), dp(5)) })
        }
        gap(body)
    }

    /**
     * Petit menu dépliant sous une chaîne (résultats de recherche, « J’ai de la chance ») : description, nombre de
     * vidéos et dernières vidéos et Shorts en miniatures (flux public, sans clé), puis « Voir la chaîne ».
     */
    private fun channelPreview(box: LinearLayout, profile: ChannelProfile) {
        val channel = profile.channel
        // Petit bouton déplier : charge les dernières vidéos de la chaîne en miniatures.
        val open = profile.id in expandedChannels
        val more = column().apply { setPadding(dp(12), 0, dp(12), dp(10)) }
        val toggle = row().apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(2), 0, dp(6))
            background = ripple(Color.TRANSPARENT, 12)
            isFocusable = true
            contentDescription = if (open) "Replier" else "Voir les dernières vidéos et Shorts"
        }
        val toggleText = label(if (open) "Replier" else "Dernières vidéos et Shorts", 13, accent, true)
        val chevron = icon(Glyph.CHEVRON, accent).apply { rotation = if (open) -90f else 90f }
        toggle.addView(toggleText)
        toggle.addView(chevron, LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginStart = dp(4) })
        fun fill() {
            more.removeAllViews()
            if (profile.description.isNotBlank()) more.addView(label(profile.description.trim(), 13, muted).apply {
                maxLines = 3; ellipsize = TextUtils.TruncateAt.END; setPadding(dp(2), 0, dp(2), dp(8)) })
            profile.videoCount?.let { more.addView(label(countLabel(it, "vidéo publiée", "vidéos publiées"), 12, muted, true)
                .apply { setPadding(dp(2), 0, 0, dp(6)) }) }
            val videos = channelPreviews[profile.id]
            when {
                videos == null -> {
                    more.addView(label("Chargement des vidéos…", 13, muted).apply { setPadding(dp(2), dp(4), 0, dp(4)) })
                    val catalog = Catalog(library.apiKey)
                    images.execute {
                        val found = runCatching { catalog.feed(profile.id).second }.getOrDefault(emptyList())
                        runOnUiThread {
                            if (isDestroyed) return@runOnUiThread
                            channelPreviews[profile.id] = found.take(12)
                            remember(found)
                            if (more.isAttachedToWindow && profile.id in expandedChannels) fill()
                        }
                    }
                }
                videos.isEmpty() -> more.addView(label("Aucune vidéo récente disponible.", 13, muted).apply { setPadding(dp(2), dp(4), 0, dp(4)) })
                else -> {
                    val strip = row().apply { gravity = Gravity.TOP }
                    videos.forEach { video ->
                        val shortClip = video.explicitShort
                        val item = column().apply {
                            background = ripple(Color.TRANSPARENT, 12)
                            isFocusable = true
                            contentDescription = video.title
                            // Retour vers l’écran d’où l’aperçu a été ouvert (Recherche ou Abonnements).
                            setOnClickListener { watch(video, screen) }
                        }
                        val width = if (shortClip) dp(96) else dp(168)
                        val height = if (shortClip) dp(150) else dp(94)
                        item.addView(FrameLayout(this).apply {
                            background = rounded(surface, 12)
                            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
                            clipToOutline = true
                            addView(thumbnail(video), FrameLayout.LayoutParams(-1, -1))
                            if (shortClip) addView(label("Short", 12, Color.WHITE, true).apply {
                                background = rounded(0xAA000000.toInt(), 6); setPadding(dp(5), dp(1), dp(5), dp(1))
                            }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(5), 0, 0, dp(5)) })
                        }, LinearLayout.LayoutParams(width, height))
                        item.addView(label(video.title, 12, textColor, true).apply {
                            maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(dp(2), dp(5), dp(2), 0)
                        }, LinearLayout.LayoutParams(width, -2))
                        strip.addView(item, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(10) })
                    }
                    more.addView(android.widget.HorizontalScrollView(this).apply {
                        isHorizontalScrollBarEnabled = false; addView(strip) })
                    more.addView(button("Voir la chaîne", glyph = Glyph.CHEVRON) { openChannel(channel) },
                        LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
                }
            }
        }
        more.visibility = if (open) View.VISIBLE else View.GONE
        if (open) fill()
        toggle.setOnClickListener {
            val opening = profile.id !in expandedChannels
            if (opening) expandedChannels += profile.id else expandedChannels -= profile.id
            toggleText.text = if (opening) "Replier" else "Dernières vidéos et Shorts"
            chevron.animate().rotation(if (opening) -90f else 90f).setDuration(160).start()
            more.visibility = if (opening) View.VISIBLE else View.GONE
            if (opening) fill()
        }
        box.addView(more)
        box.addView(toggle, LinearLayout.LayoutParams(-1, -2))
    }

    private fun searchHero() {
        body.addView(label("RECHERCHE", 12, muted, true).apply { letterSpacing = .18f; setPadding(dp(4), dp(10), 0, 0) })
        body.addView(gradientText(label("Que veux-tu regarder ?", 28, textColor, true)).apply {
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            letterSpacing = -.02f
            setPadding(dp(2), dp(4), 0, dp(10))
        })
    }

    private val suggestHandler by lazy { android.os.Handler(mainLooper) }
    private var suggestToken = 0

    /**
     * Grande barre de recherche : icône, champ, effacement et bouton dégradé, avec des suggestions
     * qui s’affichent pendant la frappe (recherches récentes, puis suggestions YouTube).
     */
    private fun searchBar(parent: LinearLayout, hintText: String, value: String, autofocus: Boolean,
                          onCleared: (() -> Unit)? = null, submit: (String) -> Unit): EditText {
        val bar = row().apply {
            background = fieldBackground(30)
            setPadding(dp(16), 0, dp(6), 0)
            elevation = dp(2).toFloat()
        }
        bar.addView(icon(Glyph.SEARCH, muted), LinearLayout.LayoutParams(dp(22), dp(22)))
        val field = EditText(this).apply {
            hint = hintText
            setText(value)
            setSingleLine(true)
            setTextColor(textColor)
            setHintTextColor(muted)
            textSize = 16f
            background = null
            setPadding(dp(12), 0, dp(4), 0)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            // Le liseré de focus est porté par la barre entière.
            setOnFocusChangeListener { _, focused -> bar.isActivated = focused; bar.refreshDrawableState() }
        }
        bar.addView(field, LinearLayout.LayoutParams(0, dp(60), 1f))
        val clear = iconButton(Glyph.CLOSE, "Effacer la saisie") { field.setText(""); field.requestFocus() }
        clear.visibility = if (value.isEmpty()) View.GONE else View.VISIBLE
        bar.addView(clear, LinearLayout.LayoutParams(dp(40), dp(40)))
        val go = FrameLayout(this).apply {
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33ffffff),
                GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(fillStart, fillEnd)).apply { shape = GradientDrawable.OVAL },
                null)
            elevation = dp(3).toFloat()
            contentDescription = "Chercher"
            isFocusable = true
            addView(icon(Glyph.SEARCH, onAccent), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
        }
        bar.addView(go, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(4) })
        parent.addView(bar, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(6), 0, dp(4)) })

        val panel = column().apply {
            background = rounded(card, 18)
            elevation = dp(6).toFloat()
            setPadding(dp(4), dp(6), dp(4), dp(6))
            visibility = View.GONE
        }
        parent.addView(panel, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(2), dp(4), dp(2), dp(8)) })

        fun send(term: String) {
            val clean = term.trim()
            if (clean.isEmpty()) return
            suggestToken++
            panel.visibility = View.GONE
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .hideSoftInputFromWindow(field.windowToken, 0)
            submit(clean)
        }

        fun render(term: String, items: List<String>) {
            panel.removeAllViews()
            val recent = library.recentSearches.toSet()
            items.forEach { text ->
                val line = row().apply {
                    setPadding(dp(12), dp(4), dp(2), dp(4))
                    minimumHeight = dp(48)
                    background = ripple(Color.TRANSPARENT, 12)
                    isFocusable = true
                    setOnClickListener { send(text) }
                }
                line.addView(icon(if (text in recent) Glyph.HISTORY else Glyph.SEARCH, muted), LinearLayout.LayoutParams(dp(20), dp(20)))
                // La partie déjà tapée reste normale, la complétion proposée est en gras.
                val shown = android.text.SpannableString(text)
                val start = if (text.startsWith(term, ignoreCase = true)) term.length else 0
                if (start < text.length) shown.setSpan(android.text.style.StyleSpan(Typeface.BOLD), start, text.length, 0)
                line.addView(label("", 16, textColor).apply {
                    setText(shown)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(dp(14), 0, dp(8), 0)
                }, LinearLayout.LayoutParams(0, -2, 1f))
                // Flèche « compléter » : recopie la suggestion dans le champ sans lancer la recherche.
                line.addView(iconButton(Glyph.EXTERNAL, "Compléter avec $text") {
                    field.setText("$text ")
                    field.setSelection(field.text.length)
                }.apply { rotationY = 180f }, LinearLayout.LayoutParams(dp(40), dp(40)))
                panel.addView(line)
            }
            panel.visibility = if (items.isEmpty() || !field.hasFocus()) View.GONE else View.VISIBLE
        }

        fun local(term: String): List<String> {
            val lower = term.lowercase()
            return library.recentSearches.filter { it.lowercase().startsWith(lower) && !it.equals(term, true) }.take(3)
        }

        field.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) {
                val term = s?.toString().orEmpty()
                clear.visibility = if (term.isEmpty()) View.GONE else View.VISIBLE
                // Champ vidé : on revient à l’accueil de la recherche (« J’ai de la chance », idées).
                if (term.isEmpty() && value.isNotEmpty()) { suggestHandler.removeCallbacksAndMessages(null); field.post { onCleared?.invoke() }; return }
                val token = ++suggestToken
                suggestHandler.removeCallbacksAndMessages(null)
                if (term.isBlank() || YouTubeLinks.video(term, bare = false) != null) { panel.visibility = View.GONE; return }
                render(term, local(term))
                // Petit délai pour ne pas interroger le service à chaque lettre.
                suggestHandler.postDelayed({
                    images.execute {
                        val remote = runCatching { Catalog.suggest(term.trim()) }.getOrDefault(emptyList())
                        runOnUiThread {
                            if (token != suggestToken || isDestroyed) return@runOnUiThread
                            val merged = (local(term) + remote).distinctBy { it.lowercase() }
                                .filterNot { it.equals(term.trim(), true) }.take(8)
                            render(term, merged)
                        }
                    }
                }, 220)
            }
        })
        field.setOnEditorActionListener { _, _, _ -> send(field.text.toString()); true }
        go.setOnClickListener { send(field.text.toString()) }
        if (autofocus) field.post {
            field.requestFocus()
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .showSoftInput(field, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
        return field
    }

    /** Idées quand le champ est vide : recherches récentes et sujets tirés de tes J’aime. */
    private fun searchIdeas(field: EditText) {
        val recent = library.recentSearches
        if (recent.isNotEmpty()) {
            val head = row().apply { setPadding(dp(4), dp(14), 0, dp(2)) }
            head.addView(label("Recherches récentes", 16, textColor, true), LinearLayout.LayoutParams(0, -2, 1f))
            head.addView(label("Effacer", 14, accent, true).apply {
                setPadding(dp(12), dp(8), dp(8), dp(8))
                background = ripple(Color.TRANSPARENT, 12)
                setOnClickListener { library.recentSearches = emptyList(); show(Screen.SEARCH) }
            })
            body.addView(head)
            body.addView(chipFlow(recent.take(8).map { it to Glyph.HISTORY }) { find(it, false, false) })
        }
        val ideas = library.recommender().topInterests(8).filterNot { idea -> recent.any { it.equals(idea, true) } }
        if (ideas.isNotEmpty()) {
            body.addView(label("Inspiré de tes J’aime", 16, textColor, true).apply { setPadding(dp(4), dp(16), 0, dp(2)) })
            body.addView(chipFlow(ideas.map { it to Glyph.SPARK }) { find(it, false, false) })
        }
        if (recent.isEmpty() && ideas.isEmpty()) {
            body.addView(label("Astuce : colle un lien YouTube pour ouvrir la vidéo directement. Tes recherches récentes " +
                "s’afficheront ici, uniquement sur ce téléphone.", 14, muted).apply { setPadding(dp(4), dp(14), dp(4), 0) })
        }
    }

    /** Pastilles qui passent à la ligne, avec une icône. */
    private fun chipFlow(items: List<Pair<String, Glyph>>, action: (String) -> Unit): View {
        val width = resources.displayMetrics.widthPixels - dp(40)
        val wrap = column()
        var current = row().also { wrap.addView(it) }
        var used = 0
        val paint = android.graphics.Paint().apply { textSize = 14 * resources.displayMetrics.scaledDensity }
        items.forEach { (text, glyph) ->
            val shown = if (text.length > 28) text.take(27) + "…" else text
            val chip = label(shown, 14, textColor, true).apply {
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(40)
                setPadding(dp(12), 0, dp(14), 0)
                background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x263446a3),
                    GradientDrawable().apply { setColor(surface); cornerRadius = dp(18).toFloat(); setStroke(dp(1), line) }, null)
                setCompoundDrawablesRelativeWithIntrinsicBounds(GlyphDrawable(glyph, if (glyph == Glyph.SPARK) accent else muted, dp(16)), null, null, null)
                compoundDrawablePadding = dp(6)
                isFocusable = true
                setOnClickListener { action(text) }
            }
            val size = paint.measureText(shown).toInt() + dp(12 + 14 + 16 + 6 + 8)
            if (used > 0 && used + size > width) {
                current = row().also { wrap.addView(it) }
                used = 0
            }
            current.addView(chip, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, dp(4), dp(8), dp(4)) })
            used += size
        }
        return wrap
    }

    internal fun followedChannels(): List<Channel> =
        (library.channels() + account.profile?.subscriptions?.items.orEmpty())
            .filter { YouTubeLinks.isChannelId(it.id) }.distinctBy(Channel::id)

    /** Session du fil Shorts, créée au besoin et renouvelée si sa liste d’abonnements a changé. */
    private fun ensureShortSession(): ShortSession {
        val mode = library.shortFeedMode
        val followed = followedChannels()
        val subscriptionIds = if (mode == ShortFeedMode.SUBSCRIPTIONS) followed.mapTo(HashSet(), Channel::id) - hiddenIds
            else emptySet()
        shortSession?.takeIf { it.mode == mode &&
            (mode != ShortFeedMode.SUBSCRIPTIONS || it.knownChannels == subscriptionIds) }?.let { session ->
            if (shortPlayerSession == null && unavailableShorts.isNotEmpty()) {
                fun adjusted(index: Int) = index - session.items.take(index + 1).count { it.id in unavailableShorts }
                shortsTabResume = adjusted(shortsTabResume)
                shortsReturnIndex = adjusted(shortsReturnIndex)
                session.items.removeAll { it.id in unavailableShorts }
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
            val indexed = channelIndex.ready()
            channels = followed.filter { it.id in subscriptionIds }
                .sortedByDescending { channelIndex.latest(it.id) }
            related = emptyList()
            exploration = emptyList()
            seeds = subscriptionShorts(indexed, subscriptionIds, hiddenIds, library.dislikedIds())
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
            seeds = if (discoveryOnly) emptyList() else savedShorts(feedCache ?: channelIndex.ready())
        }
        return ShortSession(ShortsFeed(library.apiKey, if (discoveryOnly) emptyList() else channels,
            related, exploration, discoveryOnly), seeds, channels.mapTo(HashSet(), Channel::id), recentShortExposures,
            mode).also {
            shortSession = it
            if (it.pending.isNotEmpty()) publishShorts(it, shortOrder(it).invoke(), limit = 2)
        }
    }

    private fun toggleShortSearch(open: Boolean) {
        shortSearching = open
        shortQuery = ""
        shortResults = Page(emptyList())
        show(Screen.SHORTS)
    }

    private fun shorts() {
        if (shortSearching) return search(true)
        val session = ensureShortSession()
        val modes = ShortFeedMode.entries
        segmented(modes.map(ShortFeedMode::title), session.mode.ordinal, minTouchHeight = 48) {
            selectShortMode(modes[it])
        }
        if (session.mode == ShortFeedMode.DISCOVERY) {
            body.addView(button("Surprends-moi", glyph = Glyph.SPARK) {
                val blocked = library.dislikedIds()
                val available = session.items.filter { it.id !in blocked && it.channelId !in hiddenIds }
                val seenIds = library.watchedIds()
                val pick = available.filter { it.id !in seenIds && it.id !in recentShortExposures }.randomOrNull()
                    ?: available.randomOrNull()
                if (pick == null) {
                    notice("Aucun Short disponible pour le moment.", short = true)
                    loadShortPage(session, retry = true)
                } else {
                    val index = session.items.indexOf(pick)
                    openShorts(session.items.toList(), index, Screen.SHORTS)
                    shortPlayerSession = session
                }
            })
        }
        val grid = column().also(body::addView)
        val placeholders = column().apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            visibility = View.GONE
        }.also(body::addView)
        val status = column().also(body::addView)
        var displayed = 0
        val columns = if (resources.configuration.screenWidthDp >= 720) 4 else 2
        repeat(4 / columns) {
            addShortRow(placeholders, columns) {
                shimmer(MediaFrame(9f / 16f).apply { background = rounded(surface, 18) })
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
                shortGrid(grid, next, null, Screen.SHORTS, limit = next.size, onPlay = { index ->
                    openShorts(session.items.toList(), offset + index, Screen.SHORTS)
                    shortPlayerSession = session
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
                        status.addView(button("Voir mes abonnements", glyph = Glyph.CHANNELS) { show(Screen.CHANNELS) })
                    } else empty(status, Glyph.SHORTS, "Aucun Short disponible parmi tes abonnements.")
                }
            }
        }
        shortSessionChanged = ::render
        onNearBottom = {
            if (session.items.size > budget) {
                budget += page
                render()
            } else loadShortPage(session, preferBuffered = true)
        }
        render()
        // Retour du lecteur : la grille s’ouvre sur la rangée du Short qu’on regardait, pas en haut de la liste.
        rows.getOrNull(returnTo / columns)?.takeIf { returnTo >= 0 }?.let { target ->
            restoreScrollY = 0
            val scroll = readingOrigin
            scroll?.post {
                scroll.post {
                    if (readingOrigin != scroll || !target.isAttachedToWindow) return@post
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

    private fun selectShortMode(mode: ShortFeedMode) {
        library.shortFeedMode = mode
        shortSession = null
        shortTail = null
        shortsTabResume = -1
        shortQuery = ""
        shortResults = Page(emptyList())
        show(Screen.SHORTS)
    }

    private fun noteShortExposures(ids: Set<String>) {
        library.noteShortExposures(ids.filter(shortExposedThisLaunch::add).toSet())
    }

    private fun recordVisibleShorts() {
        if (shortExposureViews.isEmpty() || !inForeground) return
        val ids = HashSet<String>()
        val visible = android.graphics.Rect()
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

    private fun scheduleShortExposures() {
        if (shortExposurePending) return
        shortExposurePending = true
        frame.post {
            shortExposurePending = false
            recordVisibleShorts()
        }
    }

    /** Capture les collections modifiables sur le fil principal avant de trier sur le worker. */
    private fun shortOrder(session: ShortSession): () -> List<Video> {
        val pending = session.pending.values.filterNot { it.id in unavailableShorts }
        val hidden = hiddenIds.toSet()
        val disliked = library.dislikedIds()
        if (session.mode == ShortFeedMode.SUBSCRIPTIONS) {
            val followed = followedChannels().mapTo(HashSet(), Channel::id)
            return { subscriptionShorts(pending, followed, hidden, disliked) }
        }
        val previous = session.items.toList()
        val discovered = session.discoveryIds.toSet()
        val impressions = feedImpressions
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
        val available = ordered.filterNot { it.id in unavailableShorts || it.channelId in hiddenIds || library.isDisliked(it.id) }
        val next = if (limit == null) available else available.take(limit)
        session.items += next
        next.mapTo(session.published, Video::id)
        if (limit == null) session.pending.clear() else next.forEach { session.pending.remove(it.id) }
    }

    private fun loadShortPage(session: ShortSession, retry: Boolean = false, preferBuffered: Boolean = false) {
        if (session.loading || !session.hasMore || (!retry && session.failure != null)) return
        // Fenêtre façon Instagram : dans le lecteur, pas plus d’une vingtaine de Shorts d’avance en mémoire.
        if (!retry && screen == Screen.SHORT_PLAYER && shortPlayerSession === session &&
            session.items.size - shortIndex > SHORT_WINDOW) return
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
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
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
                rankingWorker.execute {
                    val ordered = compute()
                    runOnUiThread publish@{
                        if (isDestroyed) return@publish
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
        if (shortsAutoOpen && screen == Screen.SHORTS && shortSession === session && session.items.isNotEmpty()) {
            playShortsTab(session)
            return
        }
        val activeGrid = screen == Screen.SHORTS && shortSession === session && !shortSearching
        val activePlayer = screen == Screen.SHORT_PLAYER && (shortPlayerSession === session || shortTail === session)
        if (warmUp && (activeGrid || activePlayer)) {
            loadShortPage(session, retry = true)
            return
        }
        if (screen == Screen.SHORT_PLAYER && shortPlayerSession == null && shortTail === session) {
            extendShortPlaylist()
            if (pendingShortAdvance == shortIndex && shortIndex + 1 in shortPlaylist.indices) {
                pendingShortAdvance = null
                moveShort(1)
            }
        }
        if (screen == Screen.SHORT_PLAYER && shortPlayerSession === session && pendingShortAdvance == shortIndex) {
            pendingShortAdvance = null
            if (shortIndex + 1 in session.items.indices || session.hasMore && session.failure == null) moveShort(1)
            else if (retrying) {
                // La nouvelle tentative avancera d’elle-même dès que la suite arrive.
                pendingShortAdvance = shortIndex
                notice("Connexion difficile, nouvelle tentative…", short = true)
            }
            else if (session.failure != null) notice("La suite des Shorts est momentanément indisponible.")
            else notice("Tu as atteint la fin des Shorts disponibles.")
        }
        if (screen == Screen.SHORTS && shortSession === session && session.failure == null) {
            readingOrigin?.post {
                if (shortSession === session && screen == Screen.SHORTS && !shortSearching) {
                    if (session.items.size < 20) loadShortPage(session, preferBuffered = true) else checkNearBottom()
                }
            }
        }
    }

    private fun personal() {
        youtubeAccountPanel()
        val tiles = row().apply { gravity = Gravity.TOP }
        listOf(
            Triple<Glyph, String, () -> Unit>(Glyph.HISTORY, "Historique", { openHistory(0) }),
            Triple<Glyph, String, () -> Unit>(Glyph.STUDIO, "Atelier", { show(Screen.STUDIO) }),
            Triple<Glyph, String, () -> Unit>(Glyph.LINK, "Lien", { openLink() })
        ).forEachIndexed { index, (glyph, name, action) ->
            tiles.addView(tile(glyph, name, action), LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (index > 0) marginStart = dp(8)
            })
        }
        body.addView(tiles)
        gap(body)
        // « À regarder plus tard » et les playlists du téléphone tiennent sur une seule rangée de tuiles.
        val lists = row().apply { gravity = Gravity.TOP }
        lists.addView(tile(Glyph.WATCH_LATER, "À regarder plus tard") { openLocalPlaylist(LocalPlaylists.WATCH_LATER) },
            LinearLayout.LayoutParams(0, -2, 1f))
        lists.addView(tile(Glyph.LIST, "Playlists") { show(Screen.LOCAL_PLAYLISTS) },
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
        body.addView(lists, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        gap(body)
        sectionLink("Captures", Glyph.CAMERA) { show(Screen.CAPTURES) }
        resumeShelf(Screen.LIBRARY, 3)
        val channels = library.likedChannels()
        if (channels.isNotEmpty()) {
            sectionHeader(body, "Chaînes que j’aime", "${channels.size}") { openHistory(1) }
            // Le rafraîchissement ne doit vider que la rangée, jamais la page entière.
            val favourites = column()
            body.addView(favourites)
            favouriteStrip(favourites)
        }
        val liked = library.liked()
        sectionHeader(body, "Vidéos que j’aime", if (liked.isEmpty()) null else "${liked.size}") { openHistory(1) }
        if (liked.isEmpty()) empty(body, Glyph.HEART, "Touche ♥ sur une vidéo pour la retrouver ici et affiner tes recommandations.")
        liked.take(12).forEach {
            val video = knownVideos.get(it.id) ?: it
            compactRow(body, video, Screen.LIBRARY, showChannel = true)
        }
        if (liked.size > 12) body.addView(button("Tous mes J’aime", glyph = Glyph.HEART) { openHistory(1) })
    }

    private fun sectionLink(title: String, glyph: Glyph, detail: String? = null, open: () -> Unit) {
        val link = row().apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(54)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = ripple(surface, 12)
            contentDescription = listOfNotNull(title, detail).joinToString(" · ")
            isFocusable = true
            setOnClickListener { open() }
        }
        link.addView(icon(glyph, accent), LinearLayout.LayoutParams(dp(23), dp(23)))
        link.addView(column().apply {
            setPadding(dp(12), 0, dp(8), 0)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(label(title, 16, textColor, true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
            detail?.let { addView(label(it, 13, muted)) }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        link.addView(icon(Glyph.CHEVRON, muted), LinearLayout.LayoutParams(dp(18), dp(18)))
        body.addView(link, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
    }

    private fun openLocalPlaylist(id: String) {
        localPlaylistId = id
        localPlaylistBack = screen.takeIf { it == Screen.LOCAL_PLAYLISTS } ?: Screen.LIBRARY
        show(Screen.LOCAL_PLAYLIST)
    }

    private fun localPlaylistIndex() {
        body.addView(button("Nouvelle playlist", primary = true, glyph = Glyph.PLUS) {
            editLocalPlaylistName { name -> localPlaylists.create(name)?.let { openLocalPlaylist(it.id); true } ?: false }
        })
        gap(body)
        val lists = localPlaylists.all()
        lists.forEach { playlist ->
            val count = playlist.videos.size
            sectionLink(playlist.name, if (playlist.watchLater) Glyph.WATCH_LATER else Glyph.LIST,
                if (count == 1) "1 vidéo" else "$count vidéos") { openLocalPlaylist(playlist.id) }
        }
    }

    private fun localPlaylistDetails() {
        val playlist = localPlaylists.get(localPlaylistId) ?: return
        val actions = row()
        actions.addView(button("Ajouter un lien", glyph = Glyph.PLUS) {
            ask("Ajouter une vidéo", "Lien YouTube", limit = 500) { input ->
                val video = YouTubeLinks.video(input)
                if (video == null) notice("Lien vidéo YouTube invalide.")
                else {
                    val known = knownVideos.get(video.id) ?: video
                    localPlaylists.add(playlist.id, known.copy(explicitShort = video.explicitShort || known.explicitShort))
                    show(Screen.LOCAL_PLAYLIST, readingOrigin?.scrollY ?: 0)
                }
            }
        }, LinearLayout.LayoutParams(if (playlist.watchLater) -2 else 0, -2, if (playlist.watchLater) 0f else 1f))
        if (!playlist.watchLater) actions.addView(button("Modifier", glyph = Glyph.MORE) {
            optionSheet("Options de la playlist", listOf(
                Triple(Glyph.LIST, "Renommer") {
                    editLocalPlaylistName(playlist.name) { name ->
                        localPlaylists.rename(playlist.id, name).also { if (it) show(Screen.LOCAL_PLAYLIST) }
                    }
                },
                Triple(Glyph.TRASH, "Supprimer la playlist") {
                    confirmSheet(Glyph.TRASH, "Supprimer cette playlist ?",
                        "Cette action retire la playlist « ${playlist.name} » de ce téléphone.", "Supprimer", danger = true) {
                        localPlaylists.delete(playlist.id)
                        show(localPlaylistBack)
                    }
                }
            ))
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
        body.addView(actions)
        gap(body)
        if (playlist.videos.isEmpty()) {
            empty(body, Glyph.SAVE, "Ajoute un lien ou utilise le bouton Enregistrer sur une vidéo.")
            return
        }
        val videos = playlist.videos.map { saved ->
            (knownVideos.get(saved.id) ?: saved).let { video -> video.copy(explicitShort = saved.explicitShort || video.explicitShort) }
        }
        videos.forEachIndexed { index, video ->
            compactRow(body, video, Screen.LOCAL_PLAYLIST, showChannel = true, onPlay = {
                if (video.explicitShort) {
                    val clips = videos.filter(Video::explicitShort)
                    openShorts(clips, clips.indexOf(video), Screen.LOCAL_PLAYLIST)
                } else watch(video, Screen.LOCAL_PLAYLIST)
            }, onOptions = {
                fun refreshList() = show(Screen.LOCAL_PLAYLIST, readingOrigin?.scrollY ?: 0)
                optionSheet(video.label, buildList {
                    add(Triple(Glyph.SAVE, "Enregistrer dans une autre playlist") { chooseLocalPlaylist(video, playlist.id) })
                    if (index > 0) add(Triple(Glyph.BACK, "Remonter d’une place") {
                        localPlaylists.move(playlist.id, video.id, -1); refreshList()
                    })
                    if (index < videos.lastIndex) add(Triple(Glyph.FORWARD, "Descendre d’une place") {
                        localPlaylists.move(playlist.id, video.id, 1); refreshList()
                    })
                    add(Triple(Glyph.TRASH, "Retirer de la playlist") {
                        localPlaylists.remove(playlist.id, video.id)
                        refreshList()
                    })
                })
            })
        }
    }

    internal fun saveDiscovery(videos: List<Video>) {
        editLocalPlaylistName { name ->
            localPlaylists.createWithVideos(name, videos)?.let {
                notice("Playlist créée · ${it.videos.size} éléments")
                true
            } ?: false
        }
    }

    internal fun watchDiscovery(video: Video, results: List<Video>) {
        if (video.explicitShort) {
            val shorts = results.filter { it.explicitShort }
            openShorts(shorts, shorts.indexOfFirst { it.id == video.id }.coerceAtLeast(0))
        } else watch(video, screen)
    }

    private fun editLocalPlaylistName(previous: String = "", submit: (String) -> Boolean) {
        editCollectionName(Glyph.LIST, if (previous.isBlank()) "Nouvelle playlist" else "Renommer la playlist",
            "Nom de la playlist", if (previous.isBlank()) "Créer" else "Enregistrer", previous, submit)
    }

    private fun editCollectionName(glyph: Glyph, title: String, hint: String, action: String, typed: String = "",
                                   submit: (String) -> Boolean) {
        val field = input(hint).apply {
            filters = arrayOf(android.text.InputFilter.LengthFilter(64))
            setText(typed)
            setSelection(length())
        }
        confirmSheet(glyph, title, "", action, extra = field) {
            val name = field.text.toString().trim()
            if (name.isBlank() || !submit(name)) {
                editCollectionName(glyph, title, hint, action, name, submit)
                notice(if (name.isBlank()) "Saisis un nom." else "Ce nom est déjà utilisé.")
            }
        }
    }

    private fun chooseLocalPlaylist(video: Video, except: String? = null) {
        optionSheet("Enregistrer dans…", buildList {
            localPlaylists.all().filterNot { it.id == except }.forEach { playlist ->
                val saved = playlist.videos.any { it.id == video.id }
                add(Triple(if (saved) Glyph.CHECK else Glyph.SAVE,
                    if (saved) "Retirer de ${playlist.name}" else playlist.name) {
                    if (saved) localPlaylists.remove(playlist.id, video.id) else localPlaylists.add(playlist.id, video)
                    notice(if (saved) "Vidéo retirée de la liste." else "Vidéo enregistrée.", short = true)
                })
            }
            add(Triple(Glyph.PLUS, "Nouvelle playlist") {
                editLocalPlaylistName { title ->
                    localPlaylists.create(title, video)?.let { notice("Vidéo enregistrée.", short = true); true } ?: false
                }
            })
        })
    }

    private fun resumeShelf(from: Screen, limit: Int) {
        val entries = library.resumeVideos()
        if (entries.isEmpty()) return
        val shelf = column().also(body::addView)
        section(shelf, "Reprendre la lecture", null)
        fun addEntry(entry: Pair<Video, Int>) {
            val (saved, position) = entry
            val video = (knownVideos.get(saved.id) ?: saved).copy(explicitShort = false)
            compactRow(shelf, video, from, showChannel = true, note = "Reprendre à ${durationLabel(position.toLong())}",
                onPlay = { watch(video, from, startAt = position.toDouble()) })
        }
        entries.take(limit).forEach(::addEntry)
        if (entries.size > limit) {
            // Accueil : uniquement la dernière vidéo commencée, les autres restent dans Vous.
            if (from != Screen.HOME) {
                val more = button("Voir toutes les vidéos à reprendre") {
                    shelf.removeViewAt(shelf.childCount - 1)
                    entries.drop(limit).forEach(::addEntry)
                }
                shelf.addView(more)
            }
        }
        gap(body)
    }

    /** Carte profil : bandeau dégradé, avatar, statut de connexion, chiffres clés et actions. */
    private fun loadProfilePictures() {
        val owner = profileOwner
        profileStorage.load(owner) { pictures ->
            runOnUiThread {
                if (isDestroyed || owner != profileOwner || pictures == profilePictures) return@runOnUiThread
                profilePictures = pictures
                capsuleBar = null
                if (screen == Screen.LIBRARY) show(screen, readingOrigin?.scrollY ?: 0) else refreshRail()
            }
        }
    }

    private fun changeProfileImage(owner: String, kind: ProfileImage, uri: Uri?) {
        profileStorage.change(owner, kind, uri) { success ->
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (!success) notice("Modification impossible. Réessaie avec une autre image.")
                else if (owner == profileOwner) {
                    loadProfilePictures()
                    notice(if (uri == null) "Image par défaut rétablie." else "Image enregistrée uniquement dans DigTube.", true)
                }
            }
        }
    }

    private fun editProfilePictures() {
        val owner = profileOwner
        fun pick(kind: ProfileImage) {
            pickerOwner = owner
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
            }
            runCatching { startActivityForResult(intent, kind.request) }.onFailure {
                pickerOwner = null
                notice("Impossible d’ouvrir le sélecteur d’images.")
            }
        }
        val origin = if (owner == "guest") "par défaut" else "YouTube"
        optionSheet("Profil local · DigTube", buildList {
            add(Triple(Glyph.PORTRAIT, "Choisir mon avatar") { pick(ProfileImage.AVATAR) })
            add(Triple(Glyph.IMAGE, "Choisir mon arrière-plan") { pick(ProfileImage.BANNER) })
            if (profilePictures.avatar != null) add(Triple(Glyph.REFRESH, "Rétablir l’avatar $origin") {
                changeProfileImage(owner, ProfileImage.AVATAR, null)
            })
            if (profilePictures.banner != null) add(Triple(Glyph.REFRESH, "Rétablir l’arrière-plan $origin") {
                changeProfileImage(owner, ProfileImage.BANNER, null)
            })
        })
    }

    private fun personalAvatar(channel: Channel?, size: Int, clickable: Boolean = false): View {
        val local = profilePictures.avatar
        if (local != null) return ImageView(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(surface) }
            clipToOutline = true
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageBitmap(local)
            if (clickable && channel != null) {
                contentDescription = "Ouvrir la chaîne ${channel.name}"
                setOnClickListener { openChannel(channel) }
            }
        }
        if (channel != null) return avatar(channel.id, channel.name, size, clickable)
        return FrameLayout(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(surface, accentSurface))
                .apply { shape = GradientDrawable.OVAL }
            addView(icon(Glyph.LIBRARY, muted), FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER))
        }
    }

    private fun youtubeAccountPanel() {
        val panel = column().apply {
            background = rounded(card, 24)
            elevation = dp(2).toFloat()
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }
        val profile = account.profile
        val main = profile?.channels?.firstOrNull()
        // En-tête : bandeau aux quatre coins arrondis, avatar posé à cheval dessus (dessiné après le bandeau).
        val header = FrameLayout(this)
        header.addView(ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            val local = profilePictures.banner
            if (local != null) setImageBitmap(local)
            else profile?.banner?.takeIf { it.isNotBlank() }?.let { loadImage(it, this) }
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(accent, accentEnd, (accentEnd and 0xFFFFFF) or 0x99000000.toInt())).apply { cornerRadius = dp(18).toFloat() }
        }, FrameLayout.LayoutParams(-1, dp(76)).apply { setMargins(dp(6), dp(6), dp(6), 0) })
        panel.addView(header, LinearLayout.LayoutParams(-1, dp(6 + 76 + 40)))
        val content = column().apply { setPadding(dp(18), 0, dp(18), dp(16)) }
        panel.addView(content)

        // Avatar à cheval sur le bandeau, cerclé de la couleur de la carte.
        val ring = FrameLayout(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(card) }
            setPadding(dp(4), dp(4), dp(4), dp(4))
            addView(personalAvatar(main, 68, clickable = true), FrameLayout.LayoutParams(-1, -1))
        }
        ring.elevation = dp(3).toFloat()
        header.addView(ring, FrameLayout.LayoutParams(dp(80), dp(80), Gravity.START or Gravity.BOTTOM).apply { marginStart = dp(16) })

        header.addView(FrameLayout(this).apply {
            isEnabled = !account.loading || main != null
            contentDescription = "Modifier mon profil local"
            tooltipText = contentDescription
            isFocusable = true
            addView(FrameLayout(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(surface)
                    setStroke(dp(2), card)
                }
                elevation = dp(2).toFloat()
                addView(icon(Glyph.EDIT, textColor), FrameLayout.LayoutParams(dp(19), dp(19), Gravity.CENTER))
            }, FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER))
            setOnClickListener { editProfilePictures() }
        }, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.END or Gravity.BOTTOM).apply {
            marginEnd = dp(12)
            bottomMargin = dp(12)
        })

        val name = when {
            profile != null -> profile.channels.joinToString(" · ", transform = Channel::name).ifBlank { "Compte YouTube" }
            else -> "Compte YouTube"
        }
        content.addView(label(name, 20, textColor, true).apply {
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(6), 0, 0)
        })
        val status = row().apply { setPadding(0, dp(4), 0, 0) }
        val (dot, statusText) = when {
            profile != null -> 0xFF22C55E.toInt() to "Connecté avec Google · lecture seule"
            account.loading -> 0xFFF5B400.toInt() to "Connexion à Google en cours…"
            else -> muted to "Non connecté · tes J’aime restent sur ce téléphone"
        }
        status.addView(View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(dot) } },
            LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(8) })
        status.addView(label(statusText, 14, muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        content.addView(status)

        // Chiffres clés, tous stockés sur le téléphone.
        val stats = row().apply {
            background = rounded(surface, 18)
            setPadding(dp(4), dp(10), dp(4), dp(10))
        }
        listOf(
            library.liked().size to "J’aime",
            library.likedChannels().size to "Chaînes aimées",
            library.channels().size to "Suivies"
        ).forEachIndexed { index, (count, caption) ->
            if (index > 0) stats.addView(View(this).apply { setBackgroundColor(line) }, LinearLayout.LayoutParams(dp(1), dp(28)))
            val cell = column().apply { gravity = Gravity.CENTER_HORIZONTAL }
            cell.addView(gradientText(label("$count", 20, textColor, true)).apply {
                typeface = Typeface.create("sans-serif", Typeface.BOLD); gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, -2))
            cell.addView(label(caption, 12, muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(-1, -2))
            stats.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
        }
        content.addView(stats, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })

        val actions = row().apply { setPadding(0, dp(10), 0, 0) }
        if (profile == null) {
            actions.addView(button(if (account.loading) "Connexion…" else "Se connecter avec Google", true, Glyph.PLAY) {
                account.connect()
            }.apply { isEnabled = !account.loading }, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, dp(4), 0, dp(4)) })
            content.addView(actions)
            account.message?.let { content.addView(label(it, 14, muted).apply { setPadding(0, dp(6), 0, 0) }) }
            accountDetail(content)
        } else {
            actions.addView(button("Mes abonnements", true, Glyph.CHANNELS) { channelsTab = ChannelsTab.YOUTUBE; show(Screen.CHANNELS) },
                LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, dp(4), dp(10), dp(4)) })
            // Déconnexion : bouton rond compact avec confirmation, pour ne pas casser la mise en page.
            actions.addView(FrameLayout(this).apply {
                background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x263446a3),
                    GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(surface); setStroke(dp(1), line) }, null)
                contentDescription = "Se déconnecter"
                tooltipText = "Se déconnecter"
                isFocusable = true
                addView(icon(Glyph.LOGOUT, heart), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
                setOnClickListener {
                    confirmSheet(Glyph.LOGOUT, "Se déconnecter de YouTube ?",
                        "Tes J’aime, chaînes suivies et réglages restent sur ce téléphone.", "Se déconnecter") { account.disconnect() }
                }
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
            content.addView(actions)
        }
        body.addView(panel, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(1), dp(8), dp(1), dp(2)) })
        gap(body)
    }

    private fun accountDetail(parent: LinearLayout) {
        val detail = account.detail ?: return
        parent.addView(label("Détail technique", 13, muted, true).apply { setPadding(0, dp(8), 0, dp(2)) })
        parent.addView(label(detail, 12, textColor).apply {
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        })
        parent.addView(button("Copier le détail") {
            val clipboard = getSystemService(android.content.ClipboardManager::class.java)
            clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Détail connexion Google", detail))
            notice("Détail copié.")
        })
    }

    internal fun openShorts(videos: List<Video>, index: Int, from: Screen = screen, startAt: Double = 0.0,
                            source: ShortSource? = null) {
        shortPlayerSession = null
        pendingShortAdvance = null
        shortSource = source
        shortSourceLoading = false
        shortPlaylist = videos
        shortIndex = index
        shortTail = null
        watch(videos[index], from, true, startAt)
        // Une liste courte se prolonge tout de suite avec le fil Shorts (le grid, lui, fixe sa session juste après).
        frame.postDelayed({ extendShortPlaylist() }, 1500)
    }

    /**
     * Shorts ouverts depuis l’accueil, une chaîne ou une liste : la suite vient du fil Shorts recommandé, ajoutée bien
     * avant d’arriver au bout (8 Shorts d’avance). On fait défiler à l’infini, sans message « dernière vidéo ».
     */
    private var shortTail: ShortSession? = null

    /** Suite de la liste d’origine (les Shorts d’une chaîne) : lue jusqu’au bout avant de passer au fil Shorts recommandé. */
    internal class ShortSource(val hasMore: () -> Boolean, val load: ((List<Video>) -> Unit) -> Unit)

    private var shortSource: ShortSource? = null
    private var shortSourceLoading = false

    /** Près du bas de la page, [action] charge la suite (null : rien). Vérifié tout de suite si la page est courte. */
    internal fun setNearBottom(action: (() -> Unit)?) {
        if (screen != Screen.CHANNEL) return
        onNearBottom = action
        if (action != null) readingOrigin?.post { if (onNearBottom === action) checkNearBottom() }
    }

    private fun extendShortPlaylist() {
        if (shortPlayerSession != null || screen != Screen.SHORT_PLAYER) return
        val source = shortSource
        if (source != null && source.hasMore()) {
            if (shortPlaylist.size - shortIndex <= 8 && !shortSourceLoading) {
                shortSourceLoading = true
                source.load { found ->
                    if (shortSource !== source) return@load
                    shortSourceLoading = false
                    if (shortPlayerSession != null || screen != Screen.SHORT_PLAYER) return@load
                    val present = shortPlaylist.mapTo(HashSet(), Video::id)
                    val extra = found.filter { it.id !in present && it.id !in unavailableShorts }
                    if (extra.isNotEmpty()) shortPlaylist = shortPlaylist + extra
                    if (pendingShortAdvance == shortIndex) {
                        pendingShortAdvance = null
                        moveShort(1)
                    } else if (extra.isEmpty()) extendShortPlaylist()
                }
            }
            return
        }
        val tail = shortTail ?: ensureShortSession().also { shortTail = it }
        val present = shortPlaylist.mapTo(HashSet(), Video::id)
        val extra = tail.items.filter { it.id !in present && it.id !in unavailableShorts }
        if (extra.isNotEmpty()) shortPlaylist = shortPlaylist + extra
        if (shortPlaylist.size - shortIndex <= 8 && tail.hasMore) loadShortPage(tail, preferBuffered = true)
    }

    private var automaticAdvancePending = false

    private fun advanceAtEnd() {
        if (screen != Screen.SHORT_PLAYER || !inForeground || !library.autoAdvanceShorts) return
        val expected = generation
        frame.post {
            if (generation == expected && screen == Screen.SHORT_PLAYER && inForeground &&
                hasWindowFocus() && library.autoAdvanceShorts && pendingShortAdvance == null) {
                automaticAdvancePending = true
                moveShort(1)
                if (pendingShortAdvance == null) automaticAdvancePending = false
            }
        }
    }

    private fun cancelAutomaticAdvance() {
        if (automaticAdvancePending) pendingShortAdvance = null
        automaticAdvancePending = false
    }

    private fun moveShort(delta: Int) {
        val session = shortPlayerSession
        if (session != null) shortPlaylist = session.items.toList()
        val next = if (session?.mode == ShortFeedMode.SUBSCRIPTIONS) {
            val followed = followedChannels().mapTo(HashSet(), Channel::id)
            val disliked = library.dislikedIds()
            adjacentShort(shortPlaylist, shortIndex, delta, unavailableShorts) {
                it.channelId in followed && it.channelId !in hiddenIds && it.id !in disliked
            }
        } else adjacentShort(shortPlaylist, shortIndex, delta, unavailableShorts)
        if (next !in shortPlaylist.indices) {
            if (delta < 0) return
            if (session == null) {
                // Liste ouverte ailleurs : on enchaîne sur le fil Shorts (chargé si besoin), sans message.
                extendShortPlaylist()
                if (next in shortPlaylist.indices) { moveShort(delta); return }
                if (shortSourceLoading) {
                    // Les Shorts suivants de la chaîne arrivent : on avance dès qu’ils sont là.
                    if (pendingShortAdvance != shortIndex) notice("Chargement des Shorts suivants…", short = true)
                    pendingShortAdvance = shortIndex
                    return
                }
                val tail = shortTail
                if (tail != null && tail.hasMore) {
                    pendingShortAdvance = shortIndex
                    loadShortPage(tail, retry = true, preferBuffered = true)
                }
                return
            }
            if (delta > 0 && session?.hasMore == true) {
                if (System.currentTimeMillis() < session.retryAt) {
                    notice("YouTube limite temporairement les requêtes.")
                    return
                }
                if (pendingShortAdvance != shortIndex) notice("Recherche du Short suivant…", short = true)
                pendingShortAdvance = shortIndex
                loadShortPage(session, retry = true, preferBuffered = true)
                return
            }
            return
        }
        cancelAutomaticAdvance()
        pendingShortAdvance = null
        shortIndex = next
        if (session != null && session === shortSession) shortsTabResume = maxOf(shortsTabResume, next)
        if (session == null && shortIndex > SHORT_WINDOW) {
            // Liste ouverte ailleurs : on ne garde qu’une vingtaine de Shorts derrière soi.
            val drop = shortIndex - SHORT_WINDOW
            shortPlaylist = shortPlaylist.drop(drop)
            shortIndex -= drop
        }
        watch(shortPlaylist[shortIndex], watchBack, true)
        // La recherche de la suite attend un peu : la bande passante va d’abord au Short qui démarre.
        if (session != null && shortIndex >= shortPlaylist.size - 8) frame.postDelayed({ loadShortPage(session, preferBuffered = true) }, 1500)
        if (session == null) frame.postDelayed({ extendShortPlaylist() }, 1500)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val active = direct
        val zoom = if (screen == Screen.STUDIO) studio.zoom else active?.zoom
        if (zoom?.handle(event, if (screen == Screen.STUDIO) studio.canZoom
                else active != null && !active.wantsToPlay && active.hasRenderedFrame && !capturePending) {
            if (playerDrag == PlayerDrag.SEEK) active?.endFrameGesture()
            playerDrag = null
            playerGesture = false
            val cancel = MotionEvent.obtain(event)
            cancel.action = MotionEvent.ACTION_CANCEL
            super.dispatchTouchEvent(cancel)
            cancel.recycle()
        } == true) return true
        val web: View? = active?.view ?: player
        if (fullscreen != null || web == null) return super.dispatchTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val position = IntArray(2)
                web.getLocationOnScreen(position)
                touchX = event.rawX
                touchY = event.rawY
                val x = touchX - position[0]
                val y = touchY - position[1]
                val onShortActions = shortActions?.takeIf(View::isShown)?.let { actions ->
                    actions.getLocationOnScreen(position)
                    touchX >= position[0] && touchX < position[0] + actions.width &&
                        touchY >= position[1] && touchY < position[1] + actions.height
                } ?: false
                playerGesture = !onShortActions && x >= 0 && x < web.width && y >= 0 && y < web.height
                val timelineClearance = if (screen == Screen.SHORT_PLAYER) SHORT_TIMELINE_CLEARANCE_DP else 56
                seekGesture = playerGesture && playerPaused && x >= dp(24) &&
                    x <= web.width - dp(24) && y < web.height - dp(timelineClearance)
                playerDrag = null
                frameOriginX = touchX
                frameGestureStart = active?.position ?: 0.0
            }
            MotionEvent.ACTION_MOVE -> if (playerGesture) {
                val dx = abs(event.rawX - touchX)
                val dy = abs(event.rawY - touchY)
                if (playerDrag == null) {
                    playerDrag = when {
                        seekGesture && dx >= dp(24) && dx > 2 * dy -> PlayerDrag.SEEK
                        screen == Screen.SHORT_PLAYER && dy >= dp(24) && dy > 2 * dx -> PlayerDrag.CHANGE_SHORT
                        else -> null
                    }
                    if (playerDrag != null) {
                        val cancel = MotionEvent.obtain(event)
                        cancel.action = MotionEvent.ACTION_CANCEL
                        super.dispatchTouchEvent(cancel)
                        cancel.recycle()
                    }
                }
                // Repartir du dernier cran franchi pour inverser le sens sans repasser par le point de départ.
                val stepper = direct
                if (playerDrag == PlayerDrag.SEEK && stepper != null) {
                    val delta = frameOriginX - event.rawX
                    if (abs(delta) >= dp(32)) {
                        stepper.step(if (delta > 0) 1 else -1)
                        frameOriginX = event.rawX
                        web.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                    }
                }
                if (playerDrag != null) return true
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                if (playerDrag == PlayerDrag.SEEK) direct?.endFrameGesture()
                val consumed = playerDrag != null
                playerGesture = false
                playerDrag = null
                if (consumed) return true
            }
            MotionEvent.ACTION_UP -> {
                val drag = playerDrag
                if (drag == null && playerGesture && abs(event.rawX - touchX) < dp(16) &&
                    abs(event.rawY - touchY) < dp(16)) playbackWatch?.touch(playbackTime())
                playerGesture = false
                playerDrag = null
                when (drag) {
                    PlayerDrag.SEEK -> {
                        if (direct != null) {
                            // Un glissement rapide doit au moins pouvoir afficher sa première image.
                            direct?.let { it.endFrameGesture(keepFirst = it.position == frameGestureStart) }
                            return true
                        }
                        val dx = event.rawX - touchX
                        if (playerPaused && abs(dx) >= dp(38)) seekPausedVideo(if (dx < 0) .25 else -.25)
                        return true
                    }
                    PlayerDrag.CHANGE_SHORT -> {
                        val dy = event.rawY - touchY
                        if (abs(dy) >= dp(76)) {
                            cancelAutomaticAdvance()
                            moveShort(if (dy < 0) 1 else -1)
                        }
                        return true
                    }
                    null -> Unit
                }
            }
        }
        return super.dispatchTouchEvent(event)
    }

    private fun diagnosticStorage(): JSONObject {
        val (entries, size) = library.historySize()
        return JSONObject().put("historyDb", size).put("historyRows", entries)
            .put("catalogDb", channelIndex.size()).put("postsDb", channelPosts.size())
            .put("images", Space.size(java.io.File(cacheDir, "images")))
            .put("directMedia", Space.size(java.io.File(cacheDir, DirectMediaCache.DIRECTORY)))
    }

    private fun diagnosticLocation(): String {
        val page = screen
        val mode = when (page) {
            Screen.WATCH, Screen.SHORT_PLAYER -> when {
                direct != null -> "_DIRECT"
                player != null -> "_WEB"
                else -> ""
            }
            Screen.HOME -> feedPreview.diagnosticMode
            else -> ""
        }
        return page.name + mode
    }
    private val diagnosticMonitor by lazy { DiagnosticMonitor(window, ::diagnosticStorage, ::diagnosticLocation) }

    private fun diagnosticControls(box: LinearLayout) {
        val panel = column()
        fun refresh() {
            panel.removeAllViews()
            val snapshot = Diagnostics.snapshot()
            if (!Diagnostics.enabled && snapshot.getJSONObject("counts").length() == 0 &&
                snapshot.getJSONObject("timingsMs").length() == 0) return
            panel.addView(button("Exporter le diagnostic", true, Glyph.DOWNLOAD) {
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/json"
                    putExtra(Intent.EXTRA_TITLE, "digtube-diagnostic-${java.time.LocalDate.now()}.json")
                }
                runCatching { startActivityForResult(intent, EXPORT_DIAGNOSTIC) }
                    .onFailure { notice("Impossible de choisir un dossier.") }
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
            panel.addView(diagnosticSummary(snapshot))
            if (Diagnostics.enabled) panel.addView(button("Actualiser", glyph = Glyph.REFRESH) {
                images.execute {
                    Diagnostics.sample(applicationContext, ::diagnosticStorage)
                    runOnUiThread { if (panel.isAttachedToWindow) refresh() }
                }
            })
            panel.addView(button("Effacer les mesures", glyph = Glyph.TRASH) {
                confirmSheet(Glyph.TRASH, "Effacer les mesures ?", "Seul le rapport de diagnostic local sera remis à zéro.",
                    "Effacer", danger = true) {
                    Diagnostics.reset(applicationContext)
                    refresh()
                }
            })
        }
        box.addView(settingSwitch("Mode diagnostic", Diagnostics.enabled) { enabled ->
            if (!enabled) diagnosticMonitor.stop()
            Diagnostics.enable(applicationContext, enabled)
            if (enabled) diagnosticMonitor.start()
            refresh()
        })
        box.addView(label("Active le mode, utilise DigTube puis reviens ici pour exporter le rapport. Les mesures restent sur ton téléphone et repartent de zéro à chaque mise à jour. Le fichier contient des statistiques anonymes et les versions d’Android et de DigTube.", 14, muted)
            .apply { setPadding(0, dp(4), 0, dp(14)) })
        box.addView(panel)
        refresh()
    }

    private fun writeDiagnostic(uri: Uri) {
        backupWriter.execute {
            val result = runCatching {
                Diagnostics.sample(applicationContext, ::diagnosticStorage)
                val report = Diagnostics.report(applicationContext).toString(2)
                contentResolver.openOutputStream(uri, "wt")!!.bufferedWriter().use { it.write(report) }
            }
            runOnUiThread {
                if (!isDestroyed) notice(if (result.isSuccess) "Diagnostic enregistré." else "Échec de l’export du diagnostic.")
            }
        }
    }

    /** Résultats de la mesure du stockage : taille de l’historique puis, par opération, nombre, moyenne et maximum. */
    private fun storageTimingsBox(parent: LinearLayout) {
        val box = column().apply {
            background = rounded(surface, 12)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        box.addView(label("Mesures de l’historique", 16, textColor, true))
        val status = label("Calcul…", 13, muted).apply { setPadding(0, dp(4), 0, 0) }
        box.addView(status)
        val lines = column()
        box.addView(lines)
        fun format(ms: Double) = if (ms < 10) String.format(Locale.FRENCH, "%.1f ms", ms) else "${ms.roundToInt()} ms"
        var show: (Pair<Int, Long>, List<StorageTiming>) -> Unit = { _, _ -> }
        fun fill() {
            worker.execute {
                val size = library.historySize()
                val stats = library.storageTimings()
                runOnUiThread { if (!isDestroyed && box.isAttachedToWindow) show(size, stats) }
            }
        }
        show = { size, stats ->
            lines.removeAllViews()
            status.text = "${size.first} vidéos dans l’historique · ${(size.second + 512) / 1024} Ko"
            if (stats.isEmpty()) {
                lines.addView(label("Aucune mesure pour l’instant : regarde quelques vidéos puis reviens ici.", 13, muted)
                    .apply { setPadding(0, dp(8), 0, 0) })
            } else {
                stats.forEach { stat ->
                    lines.addView(label(stat.name, 14, textColor, true).apply { setPadding(0, dp(10), 0, 0) })
                    val onScreen = if (stat.onMain > 0) " · ${stat.onMain} pendant l’affichage" else ""
                    lines.addView(label("${stat.count} fois · moyenne ${format(stat.averageMs)} · max ${format(stat.maxMs)}$onScreen",
                        13, muted))
                }
                lines.addView(label("« Pendant l’affichage » : opérations faites par la partie de l’appli qui dessine l’écran ; " +
                    "longues, elles peuvent le figer un instant. Chaque opération de plus de 1 ms est aussi notée dans " +
                    "adb logcat -s DigTubeTiming.", 12, muted).apply { setPadding(0, dp(10), 0, 0) })
                lines.addView(button("Remettre à zéro", glyph = Glyph.REFRESH) { library.clearStorageTimings(); fill() },
                    LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8) })
            }
        }
        box.post { fill() }
        parent.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6); bottomMargin = dp(6) })
    }

    /** Saut à [seconds] dans la vidéo de l’écran Lecture (lecteur direct ou lecteur YouTube), lecture relancée. */
    private fun seekWatch(seconds: Double) {
        if (screen != Screen.WATCH) return
        direct?.let { it.seekTo(seconds); it.play(); return }
        player?.evaluateJavascript("window.digtubeSeekTo && window.digtubeSeekTo($seconds)", null)
    }

    private fun seekPausedVideo(seconds: Double) {
        if (!playerPaused) return
        direct?.let { it.seekTo(it.position + seconds); return }
        player?.evaluateJavascript("window.digtubeSeek && window.digtubeSeek($seconds)", null)
    }

    private enum class ChannelsTab(val title: String) {
        FOLLOWED("Suivies"), LIKED("Aimées"), SUGGESTED("Pour toi"), YOUTUBE("YouTube")
    }

    private var channelsTab = ChannelsTab.FOLLOWED
    private var channelsSort = 0
    private var channelDiscoveryTopics = emptyList<String>()
    private var channelDiscoveryCursor: String? = null
    private var channelDiscoveryDone = false
    private var channelDiscoveryBusy = false
    private var channelDiscoveryRetryAt = 0L
    private var channelSuggestionsShown = 8

    /** Abonnements : onglets Mes abonnements / Chaînes aimées / YouTube, tri, filtre et désabonnement direct. */
    private fun channels() {
        val followed = library.channels()
        val loved = library.likedChannels()
        val tabs = ChannelsTab.entries.filter { it != ChannelsTab.YOUTUBE || account.profile != null }
        if (channelsTab !in tabs) channelsTab = ChannelsTab.FOLLOWED
        segmented(tabs.map(ChannelsTab::title), tabs.indexOf(channelsTab)) { channelsTab = tabs[it]; show(Screen.CHANNELS) }
        if (channelsTab == ChannelsTab.FOLLOWED) sectionLink("Groupes", Glyph.CHANNELS) { show(Screen.CHANNEL_GROUPS) }
        when (channelsTab) {
            ChannelsTab.FOLLOWED -> subscriptions(followed)
            ChannelsTab.LIKED -> {
                if (loved.isEmpty()) empty(body, Glyph.HEART, "Touche ♥ sur une chaîne pour la retrouver ici.")
                loved.forEach { channelRow(body, Channel(it.id, it.name)) }
            }
            ChannelsTab.SUGGESTED -> suggestions()
            ChannelsTab.YOUTUBE -> youtubeSubscriptions()
        }
    }

    private fun channelGroupIndex() {
        body.addView(button("Nouveau groupe", primary = true, glyph = Glyph.PLUS) {
            editCollectionName(Glyph.CHANNELS, "Nouveau groupe", "Nom du groupe", "Créer") { name ->
                val group = subscriptionGroups.create(name) ?: return@editCollectionName false
                channelGroupId = group.id
                show(Screen.CHANNEL_GROUP)
                chooseGroupMembers(group)
                true
            }
        })
        gap(body)
        val groups = subscriptionGroups.all()
        val followed = followedChannels()
        if (groups.isEmpty()) empty(body, Glyph.CHANNELS, "Crée un groupe pour réunir les chaînes qui parlent d’un même sujet.")
        groups.forEach { group ->
            val count = group.channels(followed).size
            sectionLink(group.name, Glyph.CHANNELS, if (count == 1) "1 chaîne" else "$count chaînes") {
                channelGroupId = group.id
                show(Screen.CHANNEL_GROUP)
            }
        }
    }

    private fun chooseGroupMembers(group: SubscriptionGroup) {
        val followed = followedChannels().sortedBy { it.name.lowercase(Locale.FRENCH) }
        if (followed.isEmpty()) {
            confirmSheet(Glyph.CHANNELS, "Aucune chaîne suivie",
                "Suis une chaîne depuis Abonnements pour pouvoir l’ajouter à ce groupe.", null, cancel = "Fermer")
            return
        }
        val selected = group.channelIds.toMutableSet()
        val checklist = column()
        val options = followed.map { channel ->
            val name = channel.name.ifBlank { channel.id }
            val check = android.widget.CheckBox(this).apply {
                text = name
                setTextColor(textColor)
                textSize = 16f
                minimumHeight = dp(48)
                isChecked = channel.id in selected
                buttonTintList = android.content.res.ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(accent, muted))
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selected.add(channel.id) else selected.remove(channel.id)
                }
            }
            checklist.addView(check, LinearLayout.LayoutParams(-1, -2))
            name.lowercase(Locale.FRENCH) to check
        }
        val picker = column()
        if (followed.size > 8) picker.addView(input("Filtrer mes chaînes").apply {
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable?) {
                    val filter = s?.toString()?.trim()?.lowercase(Locale.FRENCH).orEmpty()
                    options.forEach { (name, check) -> check.visibility = if (filter in name) View.VISIBLE else View.GONE }
                }
            })
        })
        picker.addView(ScrollView(this).apply { addView(checklist) },
            LinearLayout.LayoutParams(-1, minOf(dp(56) * followed.size, (frame.height * .38f).toInt())))
        confirmSheet(Glyph.CHANNELS, "Chaînes du groupe", "", "Enregistrer", extra = picker) {
            subscriptionGroups.setVisibleMembers(group.id, followed.mapTo(HashSet(), Channel::id), selected)
            show(Screen.CHANNEL_GROUP)
        }
    }

    private data class GroupFeed(val at: Long, val videos: List<Video>)
    private val groupFeeds = HashMap<String, GroupFeed>()
    private val groupFeedRequests = HashMap<String, MutableList<(Boolean) -> Unit>>()

    private fun requestGroupFeed(channel: Channel, completed: (Boolean) -> Unit) {
        val inFlight = groupFeedRequests[channel.id]
        if (inFlight != null) {
            inFlight += completed
            return
        }
        groupFeedRequests[channel.id] = mutableListOf(completed)
        feedPool.execute {
            val result = runCatching { Catalog("").feed(channel.id).second }
            runOnUiThread {
                val callbacks = groupFeedRequests.remove(channel.id) ?: return@runOnUiThread
                if (isDestroyed) return@runOnUiThread
                result.onSuccess { groupFeeds[channel.id] = GroupFeed(android.os.SystemClock.elapsedRealtime(), it) }
                callbacks.forEach { it(result.isSuccess) }
            }
        }
    }

    private fun channelGroupDetails() {
        val group = subscriptionGroups.get(channelGroupId) ?: return
        val members = group.channels(followedChannels()).filterNot { it.id in hiddenIds }
        val ids = members.mapTo(HashSet(), Channel::id)
        val buttons = row()
        buttons.addView(button("Chaînes (${members.size})", glyph = Glyph.CHANNELS) { chooseGroupMembers(group) },
            LinearLayout.LayoutParams(0, -2, 1f))
        buttons.addView(button("Modifier", glyph = Glyph.MORE) {
            optionSheet("Options du groupe", listOf(
                Triple(Glyph.LIST, "Renommer") {
                    editCollectionName(Glyph.CHANNELS, "Renommer le groupe", "Nom du groupe", "Enregistrer", group.name) { name ->
                        subscriptionGroups.rename(group.id, name).also { if (it) show(Screen.CHANNEL_GROUP) }
                    }
                },
                Triple(Glyph.TRASH, "Supprimer le groupe") {
                    confirmSheet(Glyph.TRASH, "Supprimer ce groupe ?",
                        "Tes chaînes resteront dans Abonnements.", "Supprimer", danger = true) {
                        subscriptionGroups.delete(group.id)
                        show(Screen.CHANNEL_GROUPS)
                    }
                }
            ))
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
        body.addView(buttons)
        gap(body)
        if (members.isEmpty()) {
            empty(body, Glyph.CHANNELS, "Ajoute des chaînes suivies au groupe pour voir leurs dernières publications.")
            return
        }
        val currentIndex = channelIndex.ready()
        val avatars = row()
        channelsByLatestUpload(members, currentIndex.asSequence()).forEach { channel ->
            avatars.addView(avatar(channel.id, channel.name, 40), LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(8) })
        }
        body.addView(android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(avatars)
        })
        gap(body)
        section(body, "Dernières publications", null)
        val items = column().also(body::addView)
        val status = column().also(body::addView)
        val expected = generation
        var visible = 30
        var displayed = emptyList<Video>()
        fun render() {
            val videos = newestGroupVideos(ids, channelIndex.ready(), members.flatMap { groupFeeds[it.id]?.videos.orEmpty() })
            if (videos == displayed && items.childCount > 0) return
            displayed = videos
            items.removeAllViews()
            val clips = videos.filter(Video::explicitShort)
            videos.take(visible).forEach { video ->
                compactRow(items, video, Screen.CHANNEL_GROUP, showChannel = true, onPlay = {
                    if (video.explicitShort) openShorts(clips, clips.indexOf(video), Screen.CHANNEL_GROUP)
                    else watch(video, Screen.CHANNEL_GROUP)
                })
            }
            if (videos.size > visible) items.addView(button("Afficher plus") {
                visible += 30
                displayed = emptyList()
                render()
            })
        }
        render()
        val now = android.os.SystemClock.elapsedRealtime()
        val stale = members.filterNot {
            channelIndex.checkedWithin(it.id, 5 * 60_000L) || groupFeeds[it.id]?.let { feed -> now - feed.at < 5 * 60_000L } == true
        }
        if (stale.isEmpty()) {
            if (displayed.isEmpty()) status.addView(label("Aucune publication récente.", 14, muted))
            return
        }
        status.addView(label("Actualisation des publications…", 14, muted))
        var pending = stale.size
        var failed = false
        stale.forEach { channel ->
            requestGroupFeed(channel) { success ->
                if (generation != expected) return@requestGroupFeed
                if (!success) failed = true
                if (--pending == 0) {
                    status.removeAllViews()
                    render()
                    if (failed) {
                        status.addView(label("Certaines chaînes sont temporairement indisponibles.", 14, muted))
                        status.addView(button("Réessayer") { show(Screen.CHANNEL_GROUP, readingOrigin?.scrollY ?: 0) })
                    } else if (displayed.isEmpty()) status.addView(label("Aucune publication récente.", 14, muted))
                }
            }
        }
    }

    private var subscriptionFilter = ""

    private fun subscriptions(followed: List<Channel>) {
        val head = row().apply { setPadding(0, dp(2), 0, dp(2)) }
        head.addView(chip("Récents", channelsSort == 0) { channelsSort = 0; show(Screen.CHANNELS) })
        head.addView(chip("A → Z", channelsSort == 1) { channelsSort = 1; show(Screen.CHANNELS) })
        head.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        head.addView(button("Ajouter", true, Glyph.PLUS) { addChannel() }.apply { minHeight = dp(40); minimumHeight = dp(40) })
        body.addView(head)
        if (followed.isEmpty()) {
            empty(body, Glyph.CHANNELS, "Tu n’es abonné à aucune chaîne dans DigTube. Ajoute-en une, ou cherche un @pseudo et touche S’abonner.")
        } else {
            val ordered = if (channelsSort == 1) followed.sortedBy { it.name.lowercase(Locale.FRENCH) } else followed.reversed()
            val index = SubscriptionIndex(ordered)
            val hint = if (ordered.size == 1) "Rechercher un abonnement" else "Rechercher parmi mes ${ordered.size} abonnements"
            val filter = input(hint, subscriptionFilter)
            body.addView(filter)
            val rows = column().also(body::addView)
            fun append(channel: Channel) {
                val line = row().apply {
                    setPadding(dp(4), dp(5), 0, dp(5))
                    background = ripple(Color.TRANSPARENT, 18)
                    isFocusable = true
                    setOnClickListener { openChannel(channel) }
                }
                line.addView(avatar(channel.id, channel.name, 40, clickable = false), LinearLayout.LayoutParams(dp(40), dp(40)))
                val copy = column().apply { setPadding(dp(12), 0, dp(6), 0) }
                copy.addView(label(channel.name, 16, textColor, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                if (library.isChannelLiked(channel.id)) copy.addView(label("♥ Aimée", 12, heart))
                line.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
                line.addView(label("Abonné ✓", 13, textColor, true).apply {
                    gravity = Gravity.CENTER
                    minHeight = dp(34)
                    setPadding(dp(12), 0, dp(12), 0)
                    background = ripple(surface, PILL)
                    isFocusable = true
                    contentDescription = "Se désabonner de ${channel.name}"
                    setOnClickListener {
                        confirmSheet(Glyph.CHANNELS, "Se désabonner de ${channel.name} ?",
                            "La chaîne ne sera plus dans ton fil. Tu pourras t’y réabonner depuis sa page ou la recherche.",
                            "Se désabonner", danger = true) {
                            library.unfollow(channel.id)
                            feedCache = null
                            notice("Désabonné de ${channel.name}.")
                            show(Screen.CHANNELS, readingOrigin?.scrollY ?: 0)
                        }
                    }
                })
                if (subscriptionFilter.isNotBlank() && subscriptionFilter != channel.name) {
                    line.addView(iconButton(Glyph.EXTERNAL, "Compléter avec ${channel.name}") {
                        filter.setText(channel.name)
                        filter.setSelection(channel.name.length)
                    }.apply { rotationY = 180f })
                }
                rows.addView(line, LinearLayout.LayoutParams(-1, -2))
            }
            fun renderMatches(offset: Int) {
                rows.removeAllViews()
                val matches = index.matches(subscriptionFilter)
                if (matches.isEmpty()) rows.addView(label("Aucun abonnement trouvé.", 16, muted))
                var shown = 0
                fun loadBatch(count: Int) {
                    val end = minOf(matches.size, shown + count)
                    while (shown < end) append(matches[shown++])
                    if (shown == matches.size) onNearBottom = null
                }
                onNearBottom = { loadBatch(20) }
                loadBatch(20 + offset / dp(50).coerceAtLeast(1))
                rows.post { if (rows.isAttachedToWindow) checkNearBottom() }
            }
            renderMatches(restoreScrollY)
            filter.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable?) {
                    subscriptionFilter = s.toString()
                    renderMatches(0)
                }
            })
        }
        gap(body)
        body.addView(button("Voir mes recommandations", glyph = Glyph.SPARK) {
            channelsTab = ChannelsTab.SUGGESTED
            show(Screen.CHANNELS)
        })
    }

    /** Ligne de chaîne : image de profil et nom cliquables, cœur et bouton Suivre. */
    internal fun channelRow(parent: LinearLayout, channel: Channel, subtitle: String? = null) {
        val line = row().apply {
            setPadding(dp(4), dp(6), 0, dp(6))
            background = ripple(Color.TRANSPARENT, 18)
            isFocusable = true
            setOnClickListener { openChannel(channel) }
        }
        line.addView(avatar(channel.id, channel.name, 40, clickable = false), LinearLayout.LayoutParams(dp(40), dp(40)))
        val copy = column().apply { setPadding(dp(12), 0, dp(4), 0) }
        copy.addView(label(channel.name, 16, textColor, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        val state = listOfNotNull(
            "♥ Aimée".takeIf { library.isChannelLiked(channel.id) },
            "Suivie".takeIf { library.isFollowed(channel.id) },
            subtitle
        ).joinToString(" · ")
        if (state.isNotBlank()) copy.addView(label(state, 13, muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        line.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        line.addView(channelHeart(channel))
        line.addView(iconButton(Glyph.CHEVRON, "Ouvrir", muted) { openChannel(channel) })
        parent.addView(line, LinearLayout.LayoutParams(-1, -2))
    }

    private fun suggestions() {
        val recommender = library.recommender()
        val pool = feedCache.orEmpty() + discoveryCache.orEmpty() + searchResults.items + knownVideos.snapshot().values +
            shortSession?.items.orEmpty()
        val dismissed = library.dismissedChannels()
        val excluded = (dismissed + account.profile?.subscriptions?.items.orEmpty()).mapTo(HashSet(), Channel::id)
        excluded += library.channels().map(Channel::id)
        excluded += library.likedChannels().map(LikedChannel::id)
        // Chaînes trouvées sur YouTube : affichées à part, en tête, pour ne pas se perdre au fond de la liste.
        val leads = suggestedChannels.filter { it.profile.id !in excluded }
        val suggested = recommender.suggestChannels(pool, emptyList(), excluded + leads.map { it.profile.id })
        val interests = recommender.topInterests()
        if (channelDiscoveryTopics != interests && !channelDiscoveryBusy) {
            channelDiscoveryTopics = interests
            channelDiscoveryCursor = null
            channelDiscoveryDone = false
        }
        if (leads.isNotEmpty()) {
            sectionHeader(body, "Trouvées sur YouTube", "${leads.size}", null)
            body.addView(label("Créateurs qui publient sur tes sujets : ${channelDiscoveryTopics.joinToString(" · ")}.", 13, muted).apply {
                setPadding(0, 0, 0, dp(8))
            })
            leads.forEach { lead ->
                suggestionCard(body, ChannelSuggestion(lead.profile.channel, ChannelSuggestionReason.YOUTUBE),
                    listOfNotNull(lead.profile.subscribers?.let { countLabel(it, "abonné", "abonnés") }, lead.reason).joinToString(" · "))
            }
            gap(body)
        }
        sectionHeader(body, "Chaînes recommandées", null, null)
        body.addView(label("Selon ce que tu regardes et ce que tu aimes dans DigTube.", 13, muted).apply {
            setPadding(0, 0, 0, dp(8))
        })
        if (suggested.isEmpty()) {
            empty(body, Glyph.SPARK, "Regarde ou aime des vidéos pour recevoir des suggestions de chaînes.")
        }
        // Chaque suggestion se déplie sur ses dernières vidéos et Shorts, comme dans la recherche.
        suggested.take(channelSuggestionsShown).forEach {
            suggestionCard(body, it, preview = ChannelProfile(it.channel.id, it.channel.name))
        }
        if (dismissed.isNotEmpty()) body.addView(button("Chaînes écartées") {
            optionSheet("Rétablir une chaîne", dismissed.map { channel ->
                Triple(Glyph.REFRESH, channel.name.ifBlank { channel.id }) {
                    library.restoreChannelSuggestion(channel.id)
                    show(Screen.CHANNELS, readingOrigin?.scrollY ?: 0)
                    notice("Chaîne rétablie dans les suggestions.", short = true)
                }
            })
        })
        val online = library.apiKey.isNotBlank() && interests.isNotEmpty() && !channelDiscoveryDone
        if (channelDiscoveryRetryAt > System.currentTimeMillis()) body.addView(label(
            "YouTube limite temporairement la découverte. Tes suggestions restent disponibles.", 14, muted))
        if (suggested.size > channelSuggestionsShown) body.addView(button("Plus de suggestions", glyph = Glyph.PLUS) {
            channelSuggestionsShown += 8
            show(Screen.CHANNELS, readingOrigin?.scrollY ?: 0)
        })
        gap(body)
        when {
            library.apiKey.isBlank() -> {
                empty(body, Glyph.SEARCH, "Ajoute une clé YouTube pour découvrir de nouvelles chaînes qui publient sur tes sujets.")
                body.addView(button("Configurer la clé", glyph = Glyph.SETTINGS) { openSettings(SettingsPage.API) })
                return
            }
            interests.isEmpty() -> {
                empty(body, Glyph.HEART, "Aime quelques vidéos : leurs sujets serviront à chercher de nouvelles chaînes sur YouTube.")
                return
            }
            channelDiscoveryDone -> {
                body.addView(label("Plus d’autres chaînes sur ces sujets pour le moment. Aime d’autres vidéos pour élargir la recherche.",
                    13, muted))
                return
            }
        }
        body.addView(label("Sujets recherchés : ${interests.joinToString(" · ")}", 13, muted).apply { setPadding(dp(2), 0, 0, dp(4)) })
        body.addView(button(if (channelDiscoveryBusy) "Recherche sur YouTube…" else if (leads.isEmpty()) "Découvrir sur YouTube"
            else "Trouver d’autres chaînes sur YouTube", true, Glyph.SPARK) {
            if (channelDiscoveryRetryAt > System.currentTimeMillis()) {
                notice("YouTube limite encore les requêtes. Réessaie dans un instant.")
                return@button
            }
            if (!online || channelDiscoveryBusy) return@button
            channelDiscoveryBusy = true
            val catalog = Catalog(library.apiKey)
            val cursor = channelDiscoveryCursor
            val skip = HashSet(excluded).apply { addAll(suggestedChannels.map { it.profile.id }) }
            show(Screen.CHANNELS, readingOrigin?.scrollY ?: 0)
            worker.execute {
                val profile = library.recommender()
                val result = runCatching {
                    // Même filtre que le fil : au moins une vidéo trouvée doit correspondre à tes centres d’intérêt.
                    catalog.discoverChannels(interests, cursor, skip).let { page ->
                        page.copy(items = page.items.filter { lead ->
                            lead.titles.isEmpty() || lead.titles.any { title ->
                                profile.relevant(Video(id = "", title = title, channel = lead.profile.name, channelId = lead.profile.id))
                            }
                        })
                    }
                }
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    channelDiscoveryBusy = false
                    val relevant = screen == Screen.CHANNELS && channelsTab == ChannelsTab.SUGGESTED
                    result.onSuccess { page ->
                        page.items.forEach { if (it.profile.avatar.isNotBlank()) rememberAvatar(it.profile.id, it.profile.avatar) }
                        suggestedChannels = (suggestedChannels + page.items).distinctBy { it.profile.id }
                        channelDiscoveryCursor = page.next?.takeIf { it != cursor }
                        channelDiscoveryDone = channelDiscoveryCursor == null
                        if (relevant) notice(if (page.items.isEmpty()) "Aucune nouvelle chaîne sur cette page de résultats."
                            else "${page.items.size} chaîne${if (page.items.size > 1) "s" else ""} trouvée${if (page.items.size > 1) "s" else ""} sur YouTube.")
                    }.onFailure { error ->
                        val http = error as? GoogleHttpFailure
                        if (http?.status == 429) channelDiscoveryRetryAt = http.retryAt ?: (System.currentTimeMillis() + 60_000)
                        else if (relevant) notice("Impossible de charger d’autres chaînes pour le moment.")
                    }
                    if (relevant) show(Screen.CHANNELS, readingOrigin?.scrollY ?: 0)
                }
            }
        })
    }

    private fun suggestionCard(parent: LinearLayout, suggestion: ChannelSuggestion, detail: String? = null,
                               preview: ChannelProfile? = null) {
        val channel = suggestion.channel
        val box = column().apply {
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = rounded(card, 18)
        }
        val head = row().apply {
            background = ripple(Color.TRANSPARENT, 12)
            isFocusable = true
            setOnClickListener { openChannel(channel) }
        }
        head.addView(avatar(channel.id, channel.name, 40, clickable = false), LinearLayout.LayoutParams(dp(40), dp(40)))
        val copy = column().apply { setPadding(dp(10), 0, dp(4), 0) }
        copy.addView(label(channel.name, 16, textColor, true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
        copy.addView(label(detail ?: suggestion.reason.label, 13, muted).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END })
        head.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(head)

        fun applyChoice(message: String, action: () -> Unit) {
            action()
            // Même écran qu’avant (Abonnements ou Recherche « J’ai de la chance »), à la même hauteur.
            show(if (screen == Screen.SEARCH) Screen.SEARCH else Screen.CHANNELS, readingOrigin?.scrollY ?: 0)
            notice(message, short = true)
        }

        val actions = row().apply { setPadding(0, dp(8), 0, 0) }
        val subscribe = button("S’abonner", true) {
            applyChoice("Chaîne suivie dans DigTube.") {
                followBurst(tapped, true)
                library.follow(channel)
                feedCache = null
                shortSession = null; shortsTabResume = -1
            }
        }
        val interested = button("Intéressé") {
            applyChoice("Ajoutée à tes chaînes aimées.") {
                if (!library.isChannelLiked(channel.id)) library.toggleChannelLike(channel, avatarUrls[channel.id].orEmpty())
                feedCache = null
            }
        }
        val dismiss = button("Pas pour moi") {
            library.dismissChannelSuggestion(channel)
            // La carte part en poussière, la liste se referme, puis l’écran est redessiné.
            DustEffect.disintegrate(box, intArrayOf(accent, accentEnd, muted, surface)) {
                DustEffect.collapse(box) { applyChoice("Chaîne écartée des suggestions.") {} }
            }
        }
        listOf(subscribe, interested, dismiss).forEachIndexed { index, action ->
            action.textSize = 13f
            action.maxLines = 2
            action.setPadding(dp(4), dp(2), dp(4), dp(2))
            actions.addView(action, LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (index > 0) marginStart = dp(6)
            })
        }
        box.addView(actions)
        // Aperçu dépliant (dernières vidéos et Shorts), comme dans les résultats de recherche.
        if (preview != null) channelPreview(box, preview)
        parent.addView(box, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
    }

    private fun youtubeSubscriptions() {
        val profile = account.profile
        if (profile == null) {
            section(body, "Abonnements YouTube", "Connecte ton compte pour afficher tes abonnements.")
            body.addView(button("Compte YouTube") { show(Screen.LIBRARY) })
            gap(body)
            return
        }

        section(body, "Abonnements YouTube", null)
        val page = profile.subscriptions
        val followed = library.channels().map(Channel::id).toSet()
        page?.items.orEmpty().forEach { channel ->
            channelRow(body, channel, if (channel.id in followed) null else "Abonné sur YouTube")
        }
        account.message?.let { body.addView(label(it, 14, muted)) }
        accountDetail(body)
        if (account.loading) {
            body.addView(funLoader(listOf("On récupère tes abonnements…", "On compte tes chaînes…"), compact = true))
        } else if (page == null) {
            body.addView(button("Réessayer") { account.moreSubscriptions() })
        } else if (page.next != null) {
            body.addView(button("Charger la suite") { account.moreSubscriptions() })
        } else if (page.items.isEmpty()) {
            body.addView(label("Aucun abonnement sur ce compte.", 14, muted))
        }
        gap(body)
    }

    private fun addChannel() {
        ask("Ajouter une chaîne", "Identifiant UC…, lien ou @nom", limit = 250) { input ->
            val catalog = Catalog(library.apiKey)
            task({ catalog.channel(input) }) { channel ->
                library.follow(channel)
                feedCache = null
                show(Screen.CHANNELS)
            }
        }
    }

    private fun openLink() {
        ask("Ouvrir une vidéo", "Lien YouTube", limit = 500) { input ->
            val parsed = YouTubeLinks.video(input)
            if (parsed == null) notice("Lien vidéo YouTube invalide.")
            else watch(parsed, screen)
        }
    }

    private fun createPlayer(pageUrl: String, onPreviewState: ((Boolean) -> Unit)? = null): WebView {
        val web = WebView(this)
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
                if (onPreviewState == null && request.hasGesture() && uri.scheme == "https") openExternal(uri)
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
                        if (inForeground) acceptPlayback(signal.removePrefix("DigTubeWatch:"))
                        return true
                    }
                    val paused = when (signal) {
                        "DigTubePlayback:paused" -> true
                        "DigTubePlayback:other", "DigTubePlayback:playing", "DigTubePlayback:unavailable" -> false
                        else -> return super.onConsoleMessage(message)
                    }
                    playerPaused = paused
                    updatePictureInPicture()
                    // Un état transitoire après une erreur ne signifie pas que la vidéo est repartie.
                    when (signal) {
                        "DigTubePlayback:unavailable" -> {
                            showShortError?.invoke(true)
                            if (missing && screen == Screen.SHORT_PLAYER) {
                                val id = playbackVideo?.id ?: return true
                                frame.post { if (player === web) skipMissingShort(id) }
                            }
                        }
                        "DigTubePlayback:playing" -> showShortError?.invoke(false)
                    }
                    return true
                }
                return super.onConsoleMessage(message)
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (onPreviewState != null || fullscreen != null) { callback.onCustomViewHidden(); return }
                frame.getChildAt(0).visibility = View.GONE
                fullscreen = view
                chromeCallback = callback
                frame.addView(view, FrameLayout.LayoutParams(-1, -1))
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

    private var shortPreload: ShortPreload? = null

    private fun skipMissingShort(id: String): Boolean {
        if (screen != Screen.SHORT_PLAYER || shortPlaylist.getOrNull(shortIndex)?.id != id) return false
        unavailableShorts.add(id)
        if (!inForeground) return false
        val before = generation
        moveShort(1)
        return generation != before
    }

    private fun prepareNextShort(current: Video, playing: DirectPlayer) {
        if (!inForeground || screen != Screen.SHORT_PLAYER || direct !== playing) return
        val queue = shortPlayerSession?.items ?: shortPlaylist
        val disliked = library.dislikedIds()
        val ids = upcomingShorts(queue, shortIndex, current.id, unavailableShorts, hiddenIds, disliked)
        playing.preloadNext(ids, library.directQuality)
    }

    internal fun watch(video: Video, from: Screen, short: Boolean = false, startAt: Double = 0.0) {
        val selectedAt = android.os.SystemClock.elapsedRealtime()
        if (!short && video.explicitShort) {
            val playlist = (listOf(video) + savedShorts(feedCache.orEmpty())).distinctBy(Video::id)
            openShorts(playlist, 0, from, startAt)
            return
        }
        if (screen != Screen.WATCH && screen != Screen.SHORT_PLAYER) watchBackY = readingOrigin?.scrollY ?: 0
        watchBack = from
        show(if (short) Screen.SHORT_PLAYER else Screen.WATCH)
        webDiagnosticStart = if (Diagnostics.enabled) selectedAt else null
        playbackVideo = video.copy(explicitShort = short || video.explicitShort)
        playbackWatch = PlaybackWatch()
        lastPlaybackState = null
        nextResumeCheckpoint = playbackTime() + 15
        if (short) noteShortExposures(setOf(video.id))
        val pageUrl = playerUrl(video.id, startAt = startAt)
        if (short) {
            if (library.directPlayback && directRefused != video.id) {
                val preload = shortPreload ?: ShortPreload(applicationContext) { unavailableShorts.add(it) }.also { shortPreload = it }
                val staged = preload.take(video.id, library.directQuality, fromStart = startAt <= 0.0)
                lateinit var shortPlayer: DirectPlayer
                shortPlayer = DirectPlayer(this, video, startAt, library.directQuality,
                    onFailure = { message ->
                        frame.post {
                            if (direct === shortPlayer && screen == Screen.SHORT_PLAYER) {
                                if (shortPlayer.removed && skipMissingShort(video.id)) return@post
                                val resumeAt = shortPlayer.position.takeIf { shortPlayer.hasRenderedFrame } ?: startAt
                                directRefused = video.id
                                if (message == YouTubeGuard.MESSAGE) retryBanner(message) {
                                    directRefused = null
                                    watch(video, watchBack, true, resumeAt)
                                } else notice("$message Retour au lecteur YouTube.", short = true)
                                watch(video, watchBack, true, resumeAt)
                            }
                        }
                    },
                    onTick = { signal ->
                        if (direct === shortPlayer) {
                            playerPaused = !signal.startsWith("PLAYING")
                            if (inForeground || isInPictureInPictureMode) acceptPlayback(signal)
                            shortTick?.invoke(shortPlayer.position, shortPlayer.duration)
                            prepareNextShort(video, shortPlayer)
                        }
                    },
                    onRelated = { list -> RelatedFeed.remember(video.id, list); remember(list) },
                    mode = DirectPlayer.Mode.SHORT,
                    // La première image du Short courant passe avant le chargement de la suite.
                    onStarted = { prepareNextShort(video, shortPlayer) },
                    onEnded = { if (direct === shortPlayer) advanceAtEnd() },
                    onInfo = { info -> if (direct === shortPlayer) shortInfo?.invoke(info) },
                    onPlayingChanged = { playing -> if (direct === shortPlayer) { playerPaused = !playing; showFrameTools(playing) } },
                    shortPreload = preload, prepared = staged, selectedAt = selectedAt)
                direct = shortPlayer
                shortPlayer.setAutoAdvance(library.autoAdvanceShorts)
                showShortPlayer(shortPlayer.view, null, video)
                // Short : la barre va dans le calque d’interface, au-dessus de la zone d’appui pause / lecture.
                showFrameTools = frameTools(shortPlayer, video, dp(72), shortChrome as? FrameLayout ?: shortPlayer.view)
                shortPlayer.start()
                return
            }
            shortPreload?.discard()
            val web = createPlayer(pageUrl)
            player = web
            showShortPlayer(web, web, video)
            startPlayback(web, pageUrl)
            return
        }

        val viewport = MediaFrame(16f / 9f, dp(200), dp(378))
        viewport.setBackgroundColor(Color.BLACK)
        body.addView(viewport, LinearLayout.LayoutParams(-1, -2))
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
            directPlayer = DirectPlayer(this, video, startAt, library.directQuality, selectedAt = selectedAt,
                onFailure = { message ->
                    if (direct === directPlayer) {
                        val resumeAt = directPlayer.position.takeIf { directPlayer.hasRenderedFrame } ?: startAt
                        if (directFullscreen) setDirectFullscreen(false)
                        dropVideo()
                        direct = null
                        viewport.removeView(directPlayer.view)
                        directPlayer.release()
                        if (message == YouTubeGuard.MESSAGE) retryBanner(message) { watch(video, watchBack, false, resumeAt) }
                        else notice("$message Retour au lecteur YouTube.")
                        useWebPlayer(resumeAt)
                    }
                },
                onTick = { signal -> if (direct === directPlayer && (inForeground || isInPictureInPictureMode)) acceptPlayback(signal) },
                onRelated = { list -> RelatedFeed.remember(video.id, list); remember(list); if (direct === directPlayer) upNextRefresh?.invoke() },
                onPlayingChanged = { playing -> if (direct === directPlayer) {
                    playerPaused = !playing; showFrameTools(playing)
                    if (playing && pipWhenPlaying) { pipWhenPlaying = false; enterPictureInPictureNow() }
                } })
            direct = directPlayer
            // Commandes maison : icônes sur la vidéo, barre rouge par chapitres, pas de bandeau sombre.
            val controls = DirectControls(this, directPlayer,
                isFullscreen = { directFullscreen },
                onFullscreen = { setDirectFullscreen(!directFullscreen) },
                onPip = { enterPictureInPictureNow() },
                onCapture = { captureShortFrame(directPlayer.view, video, tapped) {} },
                onQuality = { height ->
                    library.directQuality = height
                    notice("Qualité maximale : ${if (height == 2160) "4K" else "${height}p"}.", short = true)
                    watch(video, watchBack, startAt = directPlayer.position)
                },
                onPortrait = {
                    // Vidéo verticale lue comme un Short, au même moment ; la suite vient du fil Shorts.
                    val at = directPlayer.position
                    if (directFullscreen) setDirectFullscreen(false)
                    openShorts(listOf(video), 0, watchBack, startAt = at)
                },
                onVisibility = { if (direct === directPlayer) showFrameTools(!playerPaused) })
            directControls = controls
            // D’abord les commandes, puis la barre image par image par-dessus (sinon elle ne recevrait pas les touchers).
            controls.attach()
            showFrameTools = frameTools(directPlayer, video, dp(8), covered = { controls.visible })
            viewport.addView(directPlayer.view, FrameLayout.LayoutParams(-1, -1))
            directPlayer.start()
            sponsorBlock(directPlayer, video)
            showPaidPromotion(directPlayer, video)
            updatePictureInPicture()
        } else {
            useWebPlayer()
        }

        val panel = column().apply { setPadding(dp(16), dp(14), dp(16), dp(20)) }
        body.addView(panel)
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
            val tags = about?.let { hashtags(it) }.orEmpty().take(2).joinToString("  ")
            val likes = about?.likes?.takeIf { it >= 0 }?.let { compactCount(it) + " J’aime" }.orEmpty()
            val text = android.text.SpannableStringBuilder(listOf(likes, metadata(current, withChannel = false), tags)
                .filter(String::isNotBlank).joinToString("  "))
            val start = text.length
            text.append(if (text.isEmpty()) "Description" else "  plus")
            text.setSpan(android.text.style.StyleSpan(Typeface.BOLD), start, text.length, 0)
            text.setSpan(android.text.style.ForegroundColorSpan(textColor), start, text.length, 0)
            attribution.text = text
            attribution.contentDescription = "Afficher la description"
        }
        paintAttribution()
        attribution.setOnClickListener { showDescription(current) }
        // Lecteur direct : les infos arrivent avec la vidéo (même requête) ; on attend qu’elles soient là.
        var paintChapters: () -> Unit = {}
        if (direct != null) netPool.execute {
            Extraction.loadAbout(video.id)
            runOnUiThread { if (!isDestroyed && attribution.isAttachedToWindow) { paintAttribution(); paintChapters() } }
        }
        val creator = row()
        val creatorSlot = FrameLayout(this)
        fun creatorAvatar() {
            creatorSlot.removeAllViews()
            creatorSlot.addView(avatar(current.channelId, current.channel, 42), FrameLayout.LayoutParams(dp(42), dp(42)))
        }
        creatorAvatar()
        creator.addView(creatorSlot, LinearLayout.LayoutParams(dp(42), dp(42)))
        val name = label(video.channel.ifBlank { "YouTube" }, 16, textColor, true).apply {
            setPadding(dp(12), 0, dp(6), 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setOnClickListener {
                if (YouTubeLinks.isChannelId(current.channelId)) openChannel(Channel(current.channelId, current.channel))
            }
        }
        creator.addView(name, LinearLayout.LayoutParams(0, -2, 1f))
        val followSlot = FrameLayout(this)
        fun followButton() {
            followSlot.removeAllViews()
            val id = current.channelId
            if (!YouTubeLinks.isChannelId(id)) return
            followSlot.addView(followToggle(Channel(id, current.channel.ifBlank { id })) { followButton() })
        }
        followButton()
        creator.addView(followSlot)
        panel.addView(creator)
        val actions = row().apply { setPadding(0, dp(10), 0, 0) }
        actions.addView(pillAction(if (library.isLiked(video.id)) Glyph.HEART_FILLED else Glyph.HEART, "J’aime",
            if (library.isLiked(video.id)) heart else textColor) { view ->
            val liked = library.toggleLike(current)
            feedCache = null
            updatePill(view, if (liked) Glyph.HEART_FILLED else Glyph.HEART, if (liked) "J’aime" else "J’aime", if (liked) heart else textColor)
            likeBurst(view, liked)
        })
        actions.addView(pillAction(Glyph.DISLIKE, if (library.isDisliked(video.id)) "Écartée" else "Pas pour moi",
            if (library.isDisliked(video.id)) accent else textColor) { view ->
            val now = library.toggleDislike(current)
            updatePill(view, Glyph.DISLIKE, if (now) "Écartée" else "Pas pour moi", if (now) accent else textColor)
            dislikeNudge(view, now)
            notice(if (now) "Noté : moins de vidéos comme celle-ci." else "Vidéo rétablie.", short = true)
        })
        // Questions à l’IA sur la vidéo (seulement si un modèle est configuré dans Réglages → Assistant IA).
        if (library.ai.ready) actions.addView(pillAction(Glyph.SPARK, "Demander à l’IA") {
            videoChat.open(current) { seconds -> seekWatch(seconds) }
        })
        actions.addView(pillAction(Glyph.SHARE, "Partager") { share(current) })
        actions.addView(pillAction(Glyph.SAVE, "Enregistrer") { chooseLocalPlaylist(current) })
        actions.addView(pillAction(Glyph.DOWNLOAD, "Télécharger") { downloads.open(current) })
        if (packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE))
            actions.addView(pillAction(Glyph.PIP, "Mini-lecteur") { enterPictureInPictureNow() })
        actions.addView(pillAction(Glyph.EXTERNAL, "YouTube") { openExternal(videoUri(current)) })
        panel.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(actions) })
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
                    if (!motionOff()) { pill.alpha = 0f; pill.animate().alpha(1f).setDuration(200).start() }
                }
                pill.text = text
                pill.contentDescription = "Chapitres de la vidéo (${chapters.size})"
                pill.setOnClickListener {
                    val playing = direct?.takeIf { screen == Screen.WATCH }
                    showChapters(chapters, playing?.position) { chapter -> seekWatch(chapter.start) }
                }
            }
        }
        paintChapters()
        resolveVideo(video) { details ->
            current = details
            heading.text = current.label
            name.text = current.channel.ifBlank { "YouTube" }
            paintAttribution()
            paintChapters()
            creatorAvatar()
            followButton()
        }
        comments(panel, video)
        val upNext = column()
        panel.addView(upNext)
        fun fillUpNext() {
            val picks = upNextPicks(video)
            upNext.removeAllViews()
            if (picks.isEmpty()) return
            gap(upNext)
            section(upNext, "À regarder ensuite", null)
            picks.forEach { compactRow(upNext, it, from, showChannel = true) }
        }
        fillUpNext()
        // Les vidéos liées (autres créateurs) arrivent avec le flux direct : la liste est alors complétée.
        upNextRefresh = { if (upNext.isAttachedToWindow) { fillUpNext(); checkUpNextFormats(video) } }
        checkUpNextFormats(video)
    }

    /** Miniatures déjà analysées pendant cette session (verticales ou non). */
    private val formatChecked = java.util.Collections.synchronizedSet(HashSet<String>())

    /**
     * Analyse en arrière-plan les miniatures des vidéos proposées : une vidéo verticale (bandes noires sur les côtés)
     * est retirée de « À regarder ensuite » et remplacée par la suivante, analysée à son tour.
     */
    private fun checkUpNextFormats(video: Video) {
        val todo = upNextPicks(video).filter { it.id !in formatChecked }
        if (todo.isEmpty()) return
        images.execute {
            val found = todo.filter { candidate ->
                formatChecked.add(candidate.id)
                val url = candidate.thumbnail.takeIf { it.startsWith("https://") } ?: "https://i.ytimg.com/vi/${candidate.id}/hqdefault.jpg"
                val bitmap = thumbnails.get(url) ?: imageStore.read(ImageKind.VIDEOS, url)
                    ?: runCatching { connect(url) { it.readBytes() } }.getOrNull()?.let { bytes ->
                        imageStore.decode(ImageKind.VIDEOS, bytes)
                            ?.also { imageStore.write(ImageKind.VIDEOS, url, bytes); thumbnails.put(url, it) }
                    }
                bitmap != null && runCatching { VerticalThumbs.isVertical(bitmap) }.getOrDefault(false)
            }.map(Video::id)
            if (found.isEmpty()) return@execute
            library.addVertical(found)
            runOnUiThread { if (!isDestroyed) upNextRefresh?.invoke() }
        }
    }

    private var upNextRefresh: (() -> Unit)? = null

    // ---------- Connexion internet perdue : fenêtre au centre avec « Réessayer »

    private val connection by lazy { ConnectionWatch(this) { online -> if (online) connectionBack() else connectionLost() } }
    private var offlineSheet: View? = null

    private fun connectionLost() {
        if (isDestroyed || isInPictureInPictureMode || offlineSheet != null) return
        val root = findViewById<FrameLayout>(android.R.id.content) ?: return
        val shade = FrameLayout(this).apply {
            setBackgroundColor(0x99000000.toInt())
            isClickable = true // bloque les touchers derrière
            elevation = dp(20).toFloat()
        }
        val box = column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            background = rounded(card, 24)
            setPadding(dp(24), dp(26), dp(24), dp(20))
            elevation = dp(12).toFloat()
        }
        box.addView(FrameLayout(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(accentSurface) }
            addView(icon(Glyph.REFRESH, accent), FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER))
        }, LinearLayout.LayoutParams(dp(60), dp(60)))
        box.addView(label("Connexion internet interrompue", 18, textColor, true).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(14), 0, dp(6))
        })
        val detail = label("Vérifie le Wi-Fi ou les données mobiles. Ce qui est déjà chargé reste disponible.", 14, muted).apply {
            gravity = Gravity.CENTER
        }
        box.addView(detail)
        lateinit var retry: android.widget.Button
        retry = button("Réessayer", primary = true, glyph = Glyph.REFRESH) {
            retry.isEnabled = false
            retry.text = "Vérification…"
            frame.postDelayed({
                if (connection.isOnline()) connectionBack()
                else {
                    retry.isEnabled = true
                    retry.text = "Réessayer"
                    detail.text = "Toujours pas de connexion. Réessaie dans un instant."
                    LikeEffect.runFrames(360, { t -> box.translationX = dp(8) * kotlin.math.sin(t * 6 * kotlin.math.PI).toFloat() * (1 - t) })
                }
            }, 700)
        }
        box.addView(retry, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(18) })
        box.addView(label("Continuer hors ligne", 14, muted, true).apply {
            setPadding(dp(12), dp(12), dp(12), dp(4))
            isFocusable = true
            setOnClickListener { dismissOffline() }
        })
        shade.addView(box, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply { setMargins(dp(28), 0, dp(28), 0) })
        root.addView(shade, FrameLayout.LayoutParams(-1, -1))
        offlineSheet = shade
        shade.alpha = 0f
        LikeEffect.runFrames(220, { t -> shade.alpha = t; box.scaleX = .92f + .08f * t; box.scaleY = .92f + .08f * t })
    }

    private fun dismissOffline() {
        val sheet = offlineSheet ?: return
        offlineSheet = null
        LikeEffect.runFrames(180, { t -> sheet.alpha = 1f - t }) { (sheet.parent as? android.view.ViewGroup)?.removeView(sheet) }
    }

    /** La connexion est revenue : la fenêtre se ferme et l’écran courant se recharge s’il n’avait rien pu afficher. */
    private fun connectionBack() {
        val wasShown = offlineSheet != null
        dismissOffline()
        if (!wasShown || isDestroyed) return
        notice("Connexion rétablie.", short = true)
        when (screen) {
            Screen.HOME -> if (feedCache.isNullOrEmpty()) show(Screen.HOME)
            Screen.SHORTS, Screen.CHANNELS, Screen.CHANNEL, Screen.SEARCH -> show(screen, readingOrigin?.scrollY ?: 0)
            else -> Unit
        }
    }
    private var captureFolderRefresh: (() -> Unit)? = null
    /** « Picture-in-picture » du menu d’une vidéo : la lecture s’ouvre puis passe en mini-lecteur dès qu’elle démarre. */
    private var pipWhenPlaying = false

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
        val pool = library.rank(feedCache.orEmpty() + discoveryCache.orEmpty() + feedExtra + related + searchResults.items)
            .filter { it.id != video.id && !isShort(it) && it.id !in watched && it.id !in disliked && it.channelId !in hiddenIds }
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

    /** La vidéo occupe toute la surface. Les commandes se superposent au-dessus de la barre de lecture. */
    /** [surface] : vue du lecteur ; [web] : la même vue quand c’est le lecteur YouTube intégré, null en flux direct. */
    private fun showShortPlayer(surface: View, web: WebView?, video: Video) {
        val white = Color.WHITE
        val playback = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        frame.addView(playback, FrameLayout.LayoutParams(-1, -1))
        playback.addView(surface, FrameLayout.LayoutParams(-1, -1))
        val directPlayer = direct.takeIf { web == null }
        // Flux direct : appui = pause / lecture, avec une icône au centre.
        val pauseBadge = icon(Glyph.PLAY, white).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x66000000) }
            setPadding(dp(18), dp(18), dp(18), dp(18))
            visibility = View.GONE
        }
        val fadePauseBadge = Runnable {
            pauseBadge.animate().alpha(0f).setDuration(220).withEndAction {
                pauseBadge.visibility = View.GONE
                pauseBadge.alpha = 1f
            }.start()
        }
        if (directPlayer != null) {
            // PlayerView sans commandes ignore les appuis : un calque transparent les reçoit.
            val tapLayer = View(this)
            playback.addView(tapLayer, FrameLayout.LayoutParams(-1, -1))
            playback.addView(pauseBadge, FrameLayout.LayoutParams(dp(76), dp(76), Gravity.CENTER))
            tapLayer.setOnClickListener {
                if (direct !== directPlayer) return@setOnClickListener
                if (directPlayer.wantsToPlay) directPlayer.pause() else directPlayer.play()
                val paused = !directPlayer.wantsToPlay
                playerPaused = paused
                // L’icône confirme la pause puis s’efface : elle ne reste pas au milieu de l’image.
                // La pause reste visible par la barre image par image en haut et le point de la barre de lecture.
                pauseBadge.removeCallbacks(fadePauseBadge)
                pauseBadge.animate().cancel()
                pauseBadge.alpha = 1f
                pauseBadge.visibility = if (paused) View.VISIBLE else View.GONE
                if (paused) {
                    pop(pauseBadge)
                    pauseBadge.postDelayed(fadePauseBadge, 700)
                }
            }
        }
        val chrome = FrameLayout(this)
        playback.addView(chrome, FrameLayout.LayoutParams(-1, -1))
        shortChrome = chrome

        var current = video
        val header = row().apply {
            setPadding(dp(10), dp(8), dp(10), 0)
            setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.displayCutout() or WindowInsets.Type.systemBars())
                view.setPadding(safe.left + dp(10), safe.top + dp(8), safe.right + dp(10), 0)
                insets
            }
        }
        header.addView(iconButton(Glyph.BACK, "Retour", white) { onBackPressed() }.apply {
            background = ripple(0x70000000, 24)
        })
        header.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        val fallback = iconButton(Glyph.EXTERNAL, "Ouvrir sur YouTube", white) { openExternal(videoUri(current)) }
        fallback.visibility = View.GONE
        header.addView(fallback)
        val options = iconButton(Glyph.MORE, "Options du Short", white).apply { background = ripple(0x70000000, 24) }
        header.addView(options)
        chrome.addView(header, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        val rail = column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val controls = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(rail, FrameLayout.LayoutParams(-1, -2))
        }
        shortActions = controls
        val actionsWidth = dp(88)
        chrome.addView(controls, FrameLayout.LayoutParams(actionsWidth, -2, Gravity.END or Gravity.BOTTOM).apply {
            marginEnd = dp(8)
            topMargin = dp(58)
            bottomMargin = dp(SHORT_TIMELINE_CLEARANCE_DP)
        })
        fun railAction(glyph: Glyph, text: String, ink: Int = white, action: (FrameLayout, TextView) -> Unit): Pair<FrameLayout, TextView> {
            val button = FrameLayout(this).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x40000000) }
                foreground = ripple(Color.TRANSPARENT, PILL)
                isFocusable = true
                contentDescription = text
                addView(icon(glyph, ink), FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER))
            }
            val caption = label(text, 12, white, true).apply {
                gravity = Gravity.CENTER
                setShadowLayer(dp(3).toFloat(), 0f, 0f, 0x99000000.toInt())
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            button.setOnClickListener { action(button, caption) }
            rail.addView(button, LinearLayout.LayoutParams(dp(48), dp(48)).apply { topMargin = dp(14) })
            // Pas de texte sous les icônes : le nom reste lu par TalkBack (contentDescription).
            caption.visibility = View.GONE
            rail.addView(caption, LinearLayout.LayoutParams(-1, -2))
            return button to caption
        }
        fun paintAuto(button: FrameLayout) {
            val enabled = library.autoAdvanceShorts
            button.contentDescription = if (enabled) "Désactiver le passage automatique au Short suivant"
                else "Activer le passage automatique au Short suivant"
            button.stateDescription = if (enabled) "Activé" else "Désactivé"
            (button.getChildAt(0) as ImageView).setImageDrawable(
                GlyphDrawable(if (enabled) Glyph.AUTO_ON else Glyph.AUTO_OFF, white))
            button.background = if (enabled) GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(fillStart, fillEnd)).apply { shape = GradientDrawable.OVAL }
                else GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x40000000) }
        }
        val auto = railAction(Glyph.AUTO_OFF, "Enchaîner les Shorts") { button, _ ->
            val enabled = !library.autoAdvanceShorts
            library.autoAdvanceShorts = enabled
            directPlayer?.setAutoAdvance(enabled)
            if (!enabled) cancelAutomaticAdvance()
            paintAuto(button)
            notice(if (enabled) "Défilement automatique activé" else "Défilement automatique désactivé", short = true)
        }
        paintAuto(auto.first)
        var youtubeLikes = 0L
        fun paintLike(button: FrameLayout, caption: TextView) {
            val liked = library.isLiked(current.id)
            (button.getChildAt(0) as ImageView).setImageDrawable(GlyphDrawable(if (liked) Glyph.HEART_FILLED else Glyph.HEART,
                if (liked) heart else white))
            caption.text = if (youtubeLikes > 0) compactCount(youtubeLikes) else if (liked) "Aimé" else "J’aime"
            button.contentDescription = likeLabel(current.id)
        }
        val (likeButton, likeCaption) = railAction(Glyph.HEART, "J’aime") { button, caption ->
            // Stocké uniquement sur le téléphone : rien n’est envoyé à YouTube.
            val liked = library.toggleLike(current)
            feedCache = null
            paintLike(button, caption)
            likeBurst(button, liked)
        }
        paintLike(likeButton, likeCaption)
        fun paintDislike(button: FrameLayout, caption: TextView) {
            val disliked = library.isDisliked(current.id)
            (button.getChildAt(0) as ImageView).setImageDrawable(GlyphDrawable(Glyph.DISLIKE, if (disliked) accent else white))
            caption.text = if (disliked) "Écarté" else "Pas pour moi"
        }
        val (dislikeButton, dislikeCaption) = railAction(Glyph.DISLIKE, "Pas pour moi") { button, caption ->
            val hidden = library.toggleDislike(current)
            feedCache = null
            paintDislike(button, caption)
            paintLike(likeButton, likeCaption)
            dislikeNudge(caption, hidden)
            if (hidden) {
                // Proposition d’aller plus loin : masquer toute la chaîne (bandeau 6 s, au-dessus de la barre du Short).
                val disliked = current
                if (YouTubeLinks.isChannelId(disliked.channelId)) actionBanner("Noté : moins de Shorts comme celui-ci.",
                    "Ou écarte toute la chaîne ${disliked.channel.ifBlank { "" }}".trim() + ".", "Masquer la chaîne", Glyph.CLOSE,
                    { hideShortChannel(disliked) }, bottom = 96, lifetime = 6_000)
                else notice("Noté : moins de Shorts comme celui-ci.", short = true)
                // Comme sur YouTube : on passe au Short suivant.
                val shown = current.id
                button.postDelayed({ if (screen == Screen.SHORT_PLAYER && current.id == shown) moveShort(1) }, 600)
            } else notice("Short rétabli.", short = true)
        }
        paintDislike(dislikeButton, dislikeCaption)
        railAction(Glyph.COMMENT, "Commentaires") { _, _ -> showComments(current) }
        railAction(Glyph.SHARE, "Partager") { _, _ -> share(current) }
        val channelSlot = FrameLayout(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(white) }
            setPadding(dp(2), dp(2), dp(2), dp(2))
        }
        // Avatar avec la pastille « + » dessous tant que la chaîne n’est pas suivie (comme TikTok).
        val channelHolder = FrameLayout(this).apply { clipChildren = false; clipToPadding = false }
        channelHolder.addView(channelSlot, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        rail.addView(channelHolder, LinearLayout.LayoutParams(dp(48), dp(66)).apply { topMargin = dp(18) })
        val info = column().apply { setPadding(dp(16), dp(4), dp(8), dp(8)) }
        val creator = row()
        val handle = label("", 16, white, true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(10), 0, dp(10), 0)
            setShadowLayer(dp(3).toFloat(), 0f, 0f, 0x99000000.toInt())
            setOnClickListener {
                if (YouTubeLinks.isChannelId(current.channelId)) openChannel(Channel(current.channelId, current.channel))
            }
        }
        creator.addView(handle, LinearLayout.LayoutParams(-2, -2, 1f).apply { width = 0 })
        val follow = label("", 14, Color.BLACK, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(36)
            setPadding(dp(16), 0, dp(16), 0)
            isFocusable = true
        }
        creator.addView(follow)
        info.addView(creator)
        val title = label(video.label, 16, white).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(10), 0, 0)
            setShadowLayer(dp(3).toFloat(), 0f, 0f, 0x99000000.toInt())
        }
        info.addView(title)
        chrome.addView(info, FrameLayout.LayoutParams(-1, -2, Gravity.START or Gravity.BOTTOM).apply {
            marginEnd = actionsWidth + dp(8)
            bottomMargin = dp(72)
        })
        if (web != null) {
            showShortError = { failed ->
                fallback.visibility = if (failed) View.VISIBLE else View.GONE
                info.visibility = if (failed) View.GONE else View.VISIBLE
                controls.visibility = info.visibility
            }
        }
        if (directPlayer != null) {
            var scrubbing = false
            var resumeAfterScrub = false
            // Barre de progression du flux direct (le lecteur YouTube affiche la sienne).
            // Barre rouge (comme les aperçus du fil) : plus épaisse au toucher, temps affiché, image qui suit le doigt.
            val timeline = ScrubBar(this, ::dp, duration = { directPlayer.duration },
                onScrub = { seconds -> if (direct === directPlayer) directPlayer.scrub(seconds) },
                onCommit = { seconds -> if (direct === directPlayer) directPlayer.seekTo(seconds) },
                onDragging = { on ->
                    info.animate().alpha(if (on) 0f else 1f).setDuration(120).start()
                    // Pause pendant le glissement ; au relâcher, reprise seulement si la vidéo tournait.
                    if (direct === directPlayer) {
                        if (on) { scrubbing = true; resumeAfterScrub = directPlayer.wantsToPlay; directPlayer.pause() }
                        else { scrubbing = false; if (resumeAfterScrub) directPlayer.play() }
                    }
                })
            shortTick = { position, duration ->
                timeline.update(position, duration)
                if (!playerPaused || scrubbing) pauseBadge.visibility = View.GONE
            }
            chrome.addView(timeline, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = dp(14) })
        }

        fun paintChannel() {
            val id = current.channelId
            val valid = YouTubeLinks.isChannelId(id)
            handle.text = current.channel.ifBlank { "YouTube" }.let { if (it.startsWith("@")) it else "@" + it.replace(" ", "") }
            channelSlot.removeAllViews()
            channelSlot.addView(avatar(id, current.channel, 44), FrameLayout.LayoutParams(-1, -1))
            for (i in channelHolder.childCount - 1 downTo 0) {
                if (channelHolder.getChildAt(i) !== channelSlot) channelHolder.removeViewAt(i)
            }
            followBadge(id, current.channel, glyphSize = 16) { paintChannel() }?.let { badge ->
                channelHolder.addView(badge, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
            }
            val followed = library.isFollowed(id)
            follow.visibility = if (valid) View.VISIBLE else View.GONE
            follow.text = if (followed) "Suivi ✓" else "Suivre"
            follow.setTextColor(if (followed) white else Color.BLACK)
            follow.background = ripple(if (followed) 0x66000000 else white, 18)
            follow.setOnClickListener {
                if (followed) library.unfollow(id) else library.follow(Channel(id, current.channel.ifBlank { id }))
                feedCache = null
                followBurst(follow, !followed)
                paintChannel()
            }
        }
        paintChannel()
        // Flux direct : la page YouTube donne aussi la chaîne (nom, identifiant) quand on ne la connaissait pas (« @YouTube »).
        shortInfo = { info ->
            youtubeLikes = info.likeCount
            paintLike(likeButton, likeCaption)
            val name = info.uploaderName.orEmpty().trim()
            val id = info.uploaderUrl.orEmpty().substringAfter("/channel/", "").substringBefore('/').substringBefore('?')
            if (name.isNotBlank() && (current.channel.isBlank() || !YouTubeLinks.isChannelId(current.channelId))) {
                current = current.copy(channel = name, channelId = id.takeIf(YouTubeLinks::isChannelId) ?: current.channelId)
                knownVideos.put(current.id, current)
                paintChannel()
            }
        }

        var captions = false
        options.setOnClickListener {
            optionSheet("Options du Short", buildList {
                add(Triple(Glyph.SAVE, "Enregistrer dans une playlist") { chooseLocalPlaylist(current) })
                if (watchBack == Screen.SHORTS) add(Triple(Glyph.SHORTS, "Changer de fil Shorts") {
                    optionSheet("Fil Shorts", ShortFeedMode.entries.map { mode ->
                        Triple(if (mode == library.shortFeedMode) Glyph.CHECK else Glyph.SHORTS, mode.title) {
                            if (mode != library.shortFeedMode) selectShortMode(mode)
                        }
                    })
                })
                add(Triple(Glyph.LIST, "Description") { showDescription(current) })
                if (current.title.isNotBlank()) add(Triple(Glyph.EXTERNAL, "Traduire le titre en français · Google") {
                    openExternal(Uri.parse("https://translate.google.com/").buildUpon()
                        .appendQueryParameter("sl", "auto")
                        .appendQueryParameter("tl", "fr")
                        .appendQueryParameter("text", current.title)
                        .appendQueryParameter("op", "translate").build())
                })
                if (YouTubeLinks.isChannelId(current.channelId)) add(Triple(Glyph.CLOSE,
                    "Masquer la chaîne ${current.channel.ifBlank { "" }}".trim()) { hideShortChannel(current) })
                add(Triple(Glyph.LIBRARY, "Garder dans mes Shorts") {
                    library.saveShort(current)
                    shortSession = null; shortsTabResume = -1
                    notice("Short enregistré sur ce téléphone.", short = true)
                })
                if (web == null && directPlayer != null) add(Triple(Glyph.CAPTIONS,
                    if (directPlayer.captions) "Désactiver les sous-titres" else "Activer les sous-titres") {
                    if (!directPlayer.captionsAvailable) notice("Sous-titres indisponibles pour ce Short.", short = true)
                    else directPlayer.captions = !directPlayer.captions
                })
                if (web != null) add(Triple(Glyph.CAPTIONS, if (captions) "Désactiver les sous-titres" else "Activer les sous-titres") {
                    web.evaluateJavascript("window.digtubeCaptions && window.digtubeCaptions(${!captions})") { value ->
                        if (player == web) {
                            if (value == "true") captions = !captions
                            else notice("Sous-titres indisponibles pour ce Short.", short = true)
                        }
                    }
                })
                add(Triple(Glyph.SPEED, "Vitesse de lecture") {
                    if (web != null) shortPlaybackSpeed(web) else directPlayer?.let(::directPlaybackSpeed)
                })
                // Définition réellement lue (flux direct) et plafond réglable sans quitter le Short.
                if (web == null && directPlayer != null) add(Triple(Glyph.SETTINGS,
                    "Qualité · ${directPlayer.quality.ifBlank { "…" }} (max ${if (library.directQuality == 2160) "4K" else "${library.directQuality}p"})") {
                    optionSheet("Qualité maximale", listOf(2160, 1440, 1080, 720, 480, 360).map { height ->
                        Triple(if (height == library.directQuality) Glyph.CHECK else Glyph.PLAY, if (height == 2160) "4K" else "${height}p") {
                            if (height != library.directQuality) {
                                library.directQuality = height
                                watch(current, watchBack, true, startAt = directPlayer.position)
                            }
                        }
                    })
                })
                if (playerPaused) {
                    if (web == null && directPlayer != null) {
                        add(Triple(Glyph.CHEVRON_LEFT, "Image précédente") { directPlayer.step(-1) })
                        add(Triple(Glyph.CHEVRON, "Image suivante") { directPlayer.step(1) })
                    } else {
                        add(Triple(Glyph.CHEVRON_LEFT, "Reculer de 0,25 s") { seekPausedVideo(-.25) })
                        add(Triple(Glyph.CHEVRON, "Avancer de 0,25 s") { seekPausedVideo(.25) })
                    }
                }
                if (library.ai.enabled) add(Triple(Glyph.SPARK, "Explorer avec l’IA") { aiPanel.explore(current) })
                add(Triple(Glyph.DOWNLOAD, "Télécharger le Short") { downloads.open(current) })
                add(Triple(Glyph.CAMERA, "Enregistrer une capture") { captureShort(surface, current) })
                if (shortIndex > 0) add(Triple(Glyph.BACK, "Short précédent") { moveShort(-1) })
                if (shortIndex < shortPlaylist.lastIndex || shortPlayerSession?.hasMore == true) {
                    add(Triple(Glyph.FORWARD, "Short suivant") { moveShort(1) })
                }
                add(Triple(Glyph.EXTERNAL, "Ouvrir sur YouTube") { openExternal(videoUri(current)) })
            })
        }

        resolveVideo(video) { details ->
            current = details
            title.text = current.label
            paintLike(likeButton, likeCaption)
            paintDislike(dislikeButton, dislikeCaption)
            paintChannel()
        }
    }

    private fun directPlaybackSpeed(player: DirectPlayer) {
        val active = player.speed
        optionSheet("Vitesse de lecture", listOf(.25f, .5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f).map { rate ->
            val title = if (rate == 1f) "Normale" else "${rate.toString().removeSuffix(".0").replace('.', ',')}×"
            Triple(if (active == rate) Glyph.CHECK else Glyph.PLAY, title) { if (direct === player) player.speed = rate }
        })
    }

    private fun compactCount(count: Long): String = android.icu.text.CompactDecimalFormat.getInstance(Locale.FRENCH,
        android.icu.text.CompactDecimalFormat.CompactStyle.SHORT).format(count)

    private fun shortPlaybackSpeed(web: WebView) {
        web.evaluateJavascript("window.digtubePlaybackRates && window.digtubePlaybackRates()") { values ->
            if (player != web) return@evaluateJavascript
            val rates = runCatching { org.json.JSONArray(values.orEmpty()) }.getOrNull()
            if (rates == null || rates.length() < 2) {
                notice("Vitesse de lecture indisponible pour ce Short.", short = true)
                return@evaluateJavascript
            }
            val active = rates.optDouble(0)
            optionSheet("Vitesse de lecture", (1 until rates.length()).mapNotNull { index ->
                val rate = rates.optDouble(index)
                if (!rate.isFinite() || rate !in .1..4.0) return@mapNotNull null
                val title = if (rate == 1.0) "Normale" else "${rate.toString().replace('.', ',')}×"
                Triple(if (active == rate) Glyph.CHECK else Glyph.PLAY, title) {
                    if (player == web) web.evaluateJavascript("window.digtubeSetPlaybackRate($rate)", null)
                }
            })
        }
    }

    private var capturePending = false

    /** Capture la zone du lecteur dans Images/DigTube. */
    private fun captureShort(web: View, video: Video) {
        val controls = shortChrome ?: return
        if (controls.alpha == 0f) return
        controls.alpha = 0f
        // Laisser le calque disparaître à l’écran avant de copier le contenu de la fenêtre.
        web.postOnAnimation {
            web.postOnAnimation capture@{
                if ((direct?.view ?: player) !== web || fullscreen != null) {
                    controls.alpha = 1f
                    return@capture
                }
                captureShortFrame(web, video) { controls.alpha = 1f }
            }
        }
    }

    @androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
    /** [trigger] : bouton appareil photo touché, animé comme un déclencheur (flash sur la vidéo une fois l’image prise). */
    private fun captureShortFrame(web: View, video: Video, trigger: View? = null, restoreControls: () -> Unit) {
        if (capturePending) {
            restoreControls()
            return
        }
        capturePending = true
        val directPlayer = direct?.takeIf { it.view === web }
        if (directPlayer == null) {
            copyVideoFrame(web, video, trigger, restoreControls) { player === web && web.isAttachedToWindow }
            return
        }
        val crop = directPlayer.zoom?.crop()
        val frozen = directPlayer.freezeVisible()
        fun saveFrozen() {
            if (isDestroyed || direct !== directPlayer || frozen == null) {
                frozen?.bitmap?.recycle()
                capturePending = false
                restoreControls()
                if (direct === directPlayer && !isDestroyed) {
                    notice("Image indisponible. Mets la vidéo en pause et réessaie.", short = true)
                }
                return
            }
            Diagnostics.count(if (frozen.useImmediately) "captureFromCache" else "captureFallback")
            saveVideoFrame(web, video, frozen.bitmap, crop, frozen.timeUs / 1000, restoreControls)
        }
        trigger?.let(CameraEffect::shutter)
        if (frozen?.useImmediately == true) {
            saveFrozen()
            return
        }
        directPlayer.whenCaptureReady(frozen != null) { revision ->
            if (revision == null || direct !== directPlayer || isDestroyed) {
                saveFrozen()
            } else {
                copyVideoFrame(web, video, null, restoreControls, crop, frozen, ::saveFrozen) {
                    direct === directPlayer && directPlayer.isCaptureCurrent(revision)
                }
            }
        }
    }

    @androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
    private fun copyVideoFrame(web: View, video: Video, trigger: View?, restoreControls: () -> Unit,
                               crop: FrameCrop? = null, frozen: FrozenFrame? = null,
                               fallback: (() -> Unit)? = null, stillCurrent: () -> Boolean) {
        trigger?.let(CameraEffect::shutter)
        if (web.width == 0 || web.height == 0) {
            if (frozen != null && fallback != null) return fallback()
            capturePending = false
            notice("Attends que la vidéo soit visible avant de capturer.")
            restoreControls()
            return
        }
        val position = IntArray(2)
        web.getLocationInWindow(position)
        val area = android.graphics.Rect(position[0], position[1], position[0] + web.width, position[1] + web.height)
        // Flux direct : l’image vit dans une SurfaceView, qu’on copie directement (la fenêtre ne la contient pas).
        val videoSurface = (web as? androidx.media3.ui.PlayerView)?.videoSurfaceView as? android.view.SurfaceView
        // Flux direct : capture à la définition réelle de la vidéo (pas à la taille de l’écran).
        val native = (web as? androidx.media3.ui.PlayerView)?.player?.videoSize?.takeIf { it.width > 0 && it.height > 0 }
        val width = native?.width ?: videoSurface?.width?.takeIf { it > 0 } ?: web.width
        val height = native?.height ?: videoSurface?.height?.takeIf { it > 0 } ?: web.height
        // La surface affichée et le tampon décodé peuvent avoir des tailles différentes.
        // On cadre le PNG sur les pixels natifs comme dans l’atelier local.
        val bitmap = try {
            android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
        } catch (_: OutOfMemoryError) {
            if (frozen != null && fallback != null) return fallback()
            capturePending = false
            restoreControls()
            notice("Mémoire insuffisante pour capturer cette image.")
            return
        }
        val handler = android.os.Handler(mainLooper)
        fun fail(message: String) {
            bitmap.recycle()
            if (frozen != null && fallback != null) return fallback()
            capturePending = false
            restoreControls()
            if (!isDestroyed && web.isAttachedToWindow) notice(message)
        }
        fun copy(attempt: Int) {
            if (isDestroyed || !stillCurrent()) return fail("L’image a changé avant la capture.")
            val copied = android.view.PixelCopy.OnPixelCopyFinishedListener { result ->
                val success = result == android.view.PixelCopy.SUCCESS
                val blank = success && isBlank(bitmap)
                val temporary = result == android.view.PixelCopy.ERROR_SOURCE_NO_DATA ||
                    result == android.view.PixelCopy.ERROR_TIMEOUT || result == android.view.PixelCopy.ERROR_SOURCE_INVALID
                when {
                    isDestroyed || !stillCurrent() -> fail("L’image a changé avant la capture.")
                    (temporary || blank) && attempt < 2 -> handler.postDelayed({ copy(attempt + 1) }, 60L * (attempt + 1))
                    !success -> fail("Image indisponible (code $result). Réessaie une fois la vidéo stabilisée.")
                    blank && (videoSurface == null || frozen != null) -> fail("Image noire. La capture du lecteur intégré est indisponible.")
                    else -> {
                        frozen?.bitmap?.recycle()
                        val time = direct?.takeIf { it.view === web }?.position ?: lastWebPosition
                        saveVideoFrame(web, video, bitmap, crop, frozen?.timeUs?.div(1000) ?: time?.let { (it * 1000).toLong() }, restoreControls)
                    }
                }
            }
            try {
                if (videoSurface != null) android.view.PixelCopy.request(videoSurface, bitmap, copied, handler)
                else android.view.PixelCopy.request(window, area, bitmap, copied, handler)
            } catch (_: IllegalArgumentException) {
                copied.onPixelCopyFinished(android.view.PixelCopy.ERROR_SOURCE_INVALID)
            } catch (_: RuntimeException) {
                fail("La capture n’est pas disponible sur cet appareil.")
            }
        }
        copy(0)
    }

    private fun saveVideoFrame(web: View, video: Video, bitmap: android.graphics.Bitmap, crop: FrameCrop?,
                               timeMs: Long?, restoreControls: () -> Unit) {
        restoreControls()
        CameraEffect.flash(web)
        val source = CaptureSource(System.currentTimeMillis(), (knownVideos.get(video.id) ?: video)
            .copy(explicitShort = screen == Screen.SHORT_PLAYER || video.explicitShort), timeMs)
        images.execute {
            val framed = runCatching { crop?.extract(bitmap) ?: bitmap }
            if (framed.getOrNull() !== bitmap) bitmap.recycle()
            val saved = framed.mapCatching { savePicture(it, "DigTube-${video.id}-${source.created}.png", source) }
            val preview = saved.getOrNull()?.let {
                val picture = framed.getOrThrow()
                val height = dp(56)
                runCatching {
                    android.graphics.Bitmap.createScaledBitmap(picture, maxOf(1, picture.width * height / picture.height), height, true)
                }.getOrNull()
            }
            framed.getOrNull()?.takeUnless { it === preview }?.recycle()
            runOnUiThread {
                capturePending = false
                val uri = saved.getOrNull()
                if (uri != null) library.recordCapture(knownVideos.get(video.id) ?: video)
                if (isDestroyed) preview?.recycle()
                else if (uri != null && preview != null) captureBanner(preview, uri)
                else if (uri != null) notice("Capture enregistrée.")
                else notice("Enregistrement impossible. Vérifie le dossier et l’espace disponible.")
            }
        }
    }

    private fun isBlank(bitmap: android.graphics.Bitmap): Boolean {
        var lit = 0
        for (x in 1..12) for (y in 1..12) {
            val pixel = bitmap.getPixel(bitmap.width * x / 13, bitmap.height * y / 13)
            if (Color.red(pixel) + Color.green(pixel) + Color.blue(pixel) > 60) lit++
        }
        return lit < 6
    }

    /** Télécharge une image (ex. photo d’un post) dans Images/DigTube, dans son format d’origine. */
    /**
     * Enregistre l’image [url] dans Images/DigTube. [button] (disquette touchée) : effet au toucher, coche à la fin.
     * [source] : image affichée, qui file vers la bannière de confirmation (miniature, Voir, Partager).
     * [ink] : couleur de l’icône du bouton (pour la coche).
     */
    internal fun downloadImage(url: String, name: String, button: View? = null, source: ImageView? = null, ink: Int = textColor) {
        val palette = intArrayOf(accent, accentEnd, getColor(R.color.sparkle))
        if (button != null) SaveEffect.press(button, palette) else notice("Téléchargement…", short = true)
        val resolver = contentResolver
        images.execute {
            var mimeType = "image/jpeg"
            val saved = runCatching {
                val connection = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                connection.connectTimeout = 8_000
                connection.readTimeout = 15_000
                try {
                    check(connection.responseCode in 200..299)
                    val mime = connection.contentType?.substringBefore(';')?.takeIf { it.startsWith("image/") } ?: "image/jpeg"
                    mimeType = mime
                    val extension = when (mime) { "image/png" -> "png"; "image/webp" -> "webp"; "image/gif" -> "gif"; else -> "jpg" }
                    val values = android.content.ContentValues().apply {
                        put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "$name.$extension")
                        put(android.provider.MediaStore.Images.Media.MIME_TYPE, mime)
                        put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/DigTube")
                        put(android.provider.MediaStore.Images.Media.IS_PENDING, 1)
                    }
                    val output = resolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                        ?: error("Le dossier Images est indisponible.")
                    try {
                        resolver.openOutputStream(output)!!.use { out ->
                            connection.inputStream.use { input ->
                                val buffer = ByteArray(16_384)
                                var total = 0L
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    total += count
                                    check(total < 40_000_000)
                                    out.write(buffer, 0, count)
                                }
                            }
                        }
                        resolver.update(output, android.content.ContentValues().apply {
                            put(android.provider.MediaStore.Images.Media.IS_PENDING, 0)
                        }, null, null)
                    } catch (failure: Exception) {
                        resolver.delete(output, null, null)
                        throw failure
                    }
                    output
                } finally {
                    connection.disconnect()
                }
            }
            // Aperçu réduit pour la bannière, relu depuis le fichier enregistré.
            val uri = saved.getOrNull()
            val preview = uri?.let { file ->
                runCatching {
                    android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(resolver, file)) { decoder, info, _ ->
                        val height = dp(56)
                        decoder.setTargetSize(maxOf(1, info.size.width * height / maxOf(1, info.size.height)), height)
                        decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                }.getOrNull()
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (uri == null) {
                    button?.let(SaveEffect::failed)
                    notice("L’image n’a pas pu être téléchargée.")
                    return@runOnUiThread
                }
                button?.let { SaveEffect.saved(it, ink, palette) }
                if (preview == null) { notice("Image enregistrée dans Images/DigTube."); return@runOnUiThread }
                val root = button?.takeIf { it.isAttachedToWindow }?.rootView?.findViewById<FrameLayout>(android.R.id.content)
                    ?: findViewById(android.R.id.content) ?: return@runOnUiThread
                fun banner() = captureBanner(preview, uri, "Image enregistrée", "Images/DigTube", mimeType, root)
                // L’image affichée file vers l’emplacement de la miniature dans la bannière, puis la bannière monte.
                if (source != null && root.height > 0) {
                    val height = dp(56).toFloat()
                    val width = minOf(preview.width, dp(100)).toFloat()
                    SaveEffect.fly(source, root, dp(20).toFloat(), root.height - dp(32) - height, width, height) { banner() }
                } else banner()
            }
        }
    }

    /** Nom lisible du dossier des captures, pour les messages et les réglages. */
    private fun captureFolderName(folder: String = library.captureFolder): String = when {
        folder.startsWith("tree:") -> runCatching {
            val tree = Uri.parse(folder.removePrefix("tree:"))
            android.provider.DocumentsContract.getTreeDocumentId(tree).substringAfter(':').ifBlank { "Dossier choisi" }
        }.getOrDefault("Dossier choisi")
        folder.startsWith("Pictures/") -> "Images/" + folder.removePrefix("Pictures/")
        else -> folder
    }

    /**
     * Bannière en bas de l’écran après une capture : miniature de l’image, message, boutons Voir et Partager.
     * Elle disparaît seule après 5 s ou d’un glissement.
     */
    private fun captureBanner(preview: android.graphics.Bitmap, uri: Uri, title: String = "Capture enregistrée",
                              folder: String = captureFolderName(), mime: String = "image/png",
                              host: FrameLayout? = null) {
        val root = host ?: findViewById<FrameLayout>(android.R.id.content) ?: return
        root.findViewWithTag<View>(CAPTURE_BANNER)?.let(root::removeView)
        val banner = row().apply {
            tag = CAPTURE_BANNER
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(if (night) 0xF0202028.toInt() else 0xF0FFFFFF.toInt(), 18)
            elevation = dp(10).toFloat()
            setPadding(dp(8), dp(8), dp(8), dp(8))
            isClickable = true
        }
        banner.addView(ImageView(this).apply {
            setImageBitmap(preview)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(surface, 12)
            clipToOutline = true
            contentDescription = "Aperçu de l’image enregistrée"
        }, LinearLayout.LayoutParams(minOf(preview.width, dp(100)), dp(56)))
        val copy = column().apply { setPadding(dp(12), 0, dp(4), 0) }
        copy.addView(label(title, 14, textColor, true))
        copy.addView(label(folder, 12, muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE })
        banner.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        fun dismiss() {
            banner.animate().translationY(dp(120).toFloat()).alpha(0f).setDuration(200).withEndAction { root.removeView(banner) }.start()
        }
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // Boutons ronds à icône : Voir (image) et Partager.
        fun round(glyph: Glyph, description: String, action: () -> Unit) = FrameLayout(this).apply {
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33ffffff),
                GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (night) 0x33FFFFFF else 0x14000000) }, null)
            contentDescription = description
            isFocusable = true
            addView(icon(glyph, accent), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
            setOnClickListener { action() }
        }
        banner.addView(round(Glyph.IMAGE, "Voir la capture") {
            dismiss(); runCatching { startActivity(view) }.onFailure { notice("Aucune appli pour ouvrir l’image.") }
        }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(8) })
        banner.addView(round(Glyph.SHARE, "Partager la capture") {
            dismiss()
            val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            runCatching { startActivity(Intent.createChooser(send, "Partager l’image")) }
        }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(4) })
        // Glisser vers le bas pour fermer.
        var downY = 0f
        banner.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> downY = event.rawY
                MotionEvent.ACTION_MOVE -> banner.translationY = (event.rawY - downY).coerceAtLeast(0f)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    if (banner.translationY > dp(30)) dismiss() else banner.animate().translationY(0f).setDuration(150).start()
            }
            true
        }
        root.addView(banner, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(12), 0, dp(12), dp(24)) })
        banner.translationY = dp(120).toFloat()
        banner.animate().translationY(0f).setDuration(240).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        banner.postDelayed({ if (banner.isAttachedToWindow) dismiss() }, 5000)
    }

    /**
     * Bandeau en bas d’écran : YouTube limite les lectures depuis ta connexion. La vidéo continue avec le lecteur
     * YouTube ; « Réessayer » relance le lecteur DigTube. Disparaît seul après 10 s, ou en glissant vers le bas.
     */
    private fun retryBanner(message: String, retry: () -> Unit) =
        actionBanner(message, "Lecture avec le lecteur YouTube en attendant.", "Réessayer", Glyph.REFRESH, retry)

    /** Bandeau en bas d’écran avec un bouton d’action ; disparaît seul, ou en glissant vers le bas. */
    private fun actionBanner(message: String, detail: String, actionLabel: String, glyph: Glyph, action: () -> Unit,
                             bottom: Int = 24, lifetime: Long = 10_000) {
        val root = findViewById<FrameLayout>(android.R.id.content) ?: return
        root.findViewWithTag<View>("retry-banner")?.let(root::removeView)
        val banner = row().apply {
            tag = "retry-banner"
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(if (night) 0xF0202028.toInt() else 0xF0FFFFFF.toInt(), 18)
            elevation = dp(10).toFloat()
            setPadding(dp(16), dp(10), dp(8), dp(10))
            isClickable = true
        }
        val copy = column()
        copy.addView(label(message, 14, textColor, true))
        copy.addView(label(detail, 12, muted))
        banner.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        fun dismiss() {
            banner.animate().translationY(dp(140).toFloat()).alpha(0f).setDuration(200).withEndAction { root.removeView(banner) }.start()
        }
        banner.addView(button(actionLabel, glyph = glyph) { dismiss(); action() },
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        var downY = 0f
        banner.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> downY = event.rawY
                MotionEvent.ACTION_MOVE -> banner.translationY = (event.rawY - downY).coerceAtLeast(0f)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    if (banner.translationY > dp(30)) dismiss() else banner.animate().translationY(0f).setDuration(150).start()
            }
            true
        }
        root.addView(banner, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(12), 0, dp(12), dp(bottom)) })
        banner.translationY = dp(140).toFloat()
        banner.animate().translationY(0f).setDuration(240).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        banner.postDelayed({ if (banner.isAttachedToWindow) dismiss() }, lifetime)
    }

    /** Enregistre la capture dans le dossier choisi (Réglages › Lecture vidéo) et renvoie son adresse. */
    internal fun savePicture(image: android.graphics.Bitmap, name: String, source: CaptureSource): Uri {
        val uri = writePicture(image, name)
        runCatching { captures.record(uri, source) }.onFailure {
            runOnUiThread { notice("Image enregistrée, lien vers la vidéo indisponible.") }
        }
        return uri
    }

    private fun writePicture(image: android.graphics.Bitmap, name: String): Uri {
        val folder = library.captureFolder
        if (folder.startsWith("tree:")) {
            // Dossier choisi avec le sélecteur d’Android. Si l’accès a été retiré, on retombe sur Images/DigTube.
            val saved = runCatching {
                val tree = Uri.parse(folder.removePrefix("tree:"))
                val parent = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree,
                    android.provider.DocumentsContract.getTreeDocumentId(tree))
                val file = android.provider.DocumentsContract.createDocument(contentResolver, parent, "image/png", name)
                    ?: error("Dossier indisponible.")
                try {
                    val written = contentResolver.openOutputStream(file)?.use { image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                    check(written == true)
                } catch (failure: Exception) {
                    runCatching { android.provider.DocumentsContract.deleteDocument(contentResolver, file) }
                    throw failure
                }
                file
            }
            saved.getOrNull()?.let { return it }
            runOnUiThread { notice("Le dossier choisi n’est plus accessible : nouvel essai dans Images/DigTube.") }
        }
        val resolver = contentResolver
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name)
            put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, folder.takeUnless { it.startsWith("tree:") } ?: "Pictures/DigTube")
            put(android.provider.MediaStore.Images.Media.IS_PENDING, 1)
        }
        val output = resolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("Le dossier Images est indisponible.")
        try {
            val written = resolver.openOutputStream(output)?.use { image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            check(written == true)
            resolver.update(output, android.content.ContentValues().apply {
                put(android.provider.MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null)
        } catch (failure: Exception) {
            resolver.delete(output, null, null)
            throw failure
        }
        return output
    }

    private fun resolveVideo(video: Video, update: (Video) -> Unit) {
        if (video.channelId.isNotBlank() && video.title.isNotBlank() && video.channel.isNotBlank()) return
        val catalog = Catalog(library.apiKey)
        task({ catalog.details(video) }, reportError = false) { details ->
            if (details != null) {
                val resolved = details.copy(explicitShort = video.explicitShort)
                knownVideos.put(resolved.id, resolved)
                library.enrichLike(resolved)
                library.enrichWatch(resolved)
                localPlaylists.enrich(resolved)
                update(resolved)
            }
        }
    }


    /** Hashtags de la description (#visual7…), dans leur ordre d’apparition. */
    private fun hashtags(about: VideoAbout): List<String> {
        val plain = if (about.html) android.text.Html.fromHtml(about.description, android.text.Html.FROM_HTML_MODE_LEGACY).toString()
            else about.description
        return Regex("(?<![\\p{L}\\p{N}_&/])#[\\p{L}\\p{N}_]+").findAll(plain).map { it.value }.distinct().toList()
    }

    /**
     * Description complète, comme la feuille de YouTube : titre, chaîne, J’aime / vues / ancienneté, puis le texte
     * replié sur quelques lignes avec « Voir plus ». Liens actifs : horodatages (saut dans la vidéo en lecture directe),
     * hashtags (recherche dans DigTube), vidéos YouTube (ouvertes dans DigTube), autres sites (navigateur).
     */
    private fun showDescription(video: Video) {
        val dialog = android.app.Dialog(this).apply { requestWindowFeature(android.view.Window.FEATURE_NO_TITLE) }
        val sheet = column().apply {
            background = rounded(card, 24)
            setPadding(dp(18), dp(8), dp(18), dp(16))
        }
        sheet.addView(View(this).apply { background = rounded(muted, PILL); alpha = .5f },
            LinearLayout.LayoutParams(dp(40), dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(8) })
        val content = column()
        val scroll = ScrollView(this).apply { addView(content); isVerticalScrollBarEnabled = false }
        sheet.addView(scroll, LinearLayout.LayoutParams(-1, -2))
        val head = row().apply { gravity = Gravity.TOP }
        head.addView(label(video.label, 20, textColor, true).apply { setPadding(0, dp(6), dp(8), 0) }, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(iconButton(Glyph.CLOSE, "Fermer") { dialog.dismiss() })
        content.addView(head)
        // La chaîne n’apparaît qu’une fois, dans le bloc sous la description (avatar, nom, Vidéos / Voir la chaîne).
        // Sans identifiant de chaîne (pas de page à ouvrir), seul son nom est rappelé sous le titre.
        if (!YouTubeLinks.isChannelId(video.channelId) && video.channel.isNotBlank()) {
            content.addView(label(video.channel, 16, muted).apply { setPadding(0, dp(8), 0, 0) })
        }
        val stats = row().apply { setPadding(0, dp(14), 0, dp(14)) }
        content.addView(stats)
        val box = column().apply {
            background = rounded(surface, 18)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        content.addView(box, LinearLayout.LayoutParams(-1, -2))
        val extra = column()
        content.addView(extra)
        val status = label("Chargement de la description…", 14, muted)
        box.addView(status)

        fun stat(value: String, caption: String) = column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            addView(label(value, 20, textColor, true))
            addView(label(caption, 13, muted))
        }
        // Bloc chaîne sous la description : avatar, nom, puis Vidéos / Voir la chaîne.
        fun channelBlock() {
            extra.removeAllViews()
            if (!YouTubeLinks.isChannelId(video.channelId)) return
            val channel = Channel(video.channelId, video.channel.ifBlank { "YouTube" })
            val owner = row().apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(18), 0, dp(10))
                background = ripple(Color.TRANSPARENT, 12)
                isFocusable = true
                setOnClickListener { dialog.dismiss(); openChannel(channel) }
            }
            owner.addView(avatar(channel.id, channel.name, 48, clickable = false), LinearLayout.LayoutParams(dp(48), dp(48)))
            owner.addView(label(channel.name, 18, textColor, true).apply { setPadding(dp(14), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
            extra.addView(owner)
            val links = row()
            links.addView(button("Vidéos", glyph = Glyph.PLAY) { dialog.dismiss(); openChannel(channel, tab = 1) })
            links.addView(button("Voir la chaîne", glyph = Glyph.CHANNELS) { dialog.dismiss(); openChannel(channel) },
                LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
            extra.addView(links)
        }
        fun fill(about: VideoAbout?) {
            stats.removeAllViews()
            channelBlock()
            val likes = about?.likes?.takeIf { it >= 0 }
            val views = about?.views?.takeIf { it >= 0 } ?: video.views
            val published = about?.uploadedAt ?: video.publishedInstant?.toEpochMilli()
            val items = buildList {
                likes?.let { add(stat(compactCount(it), "J’aime")) }
                views?.let { add(stat(compactCount(it), "Vues")) }
                published?.let { at ->
                    val hours = (System.currentTimeMillis() - at).coerceAtLeast(0) / 3_600_000
                    val date = java.util.Date(at)
                    // Moins d’un jour : « 4 h depuis la publication » ; sinon la date, l’année en dessous (« 13 déc. » / « 2026 »).
                    add(if (hours < 24) stat("${maxOf(hours, 1)} h", "depuis la publication")
                        else stat(java.text.SimpleDateFormat("d MMM", Locale.FRENCH).format(date),
                            java.text.SimpleDateFormat("yyyy", Locale.FRENCH).format(date)))
                }
            }
            items.forEach { stats.addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
            stats.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
            box.removeAllViews()
            val raw = about?.description?.takeIf { it.isNotBlank() } ?: video.description
            if (raw.isBlank()) {
                box.addView(label(if (about == null) "Description indisponible pour le moment." else "Aucune description.", 14, muted))
                return
            }
            val text = descriptionText(raw, about?.html == true && about.description.isNotBlank(), video) { dialog.dismiss() }
            val body = label("", 16, textColor).apply {
                setText(text)
                setLineSpacing(0f, 1.15f)
                movementMethod = android.text.method.LinkMovementMethod.getInstance()
                setLinkTextColor(accent)
                maxLines = 6
                ellipsize = TextUtils.TruncateAt.END
            }
            // « …afficher plus » posé sur la fin du texte replié (comme YouTube) ; « Réduire » une fois déplié.
            val holder = FrameLayout(this)
            holder.addView(body, FrameLayout.LayoutParams(-1, -2))
            val more = label("…afficher plus", 16, textColor, true).apply {
                setPadding(dp(18), 0, 0, 0)
                background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(surface and 0x00FFFFFF, surface, surface))
                visibility = View.GONE
            }
            holder.addView(more, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END))
            box.addView(holder)
            val less = label("Réduire", 16, textColor, true).apply { setPadding(0, dp(10), 0, 0); visibility = View.GONE }
            box.addView(less)
            if (library.ai.ready) aiPanel.descriptionTools(box, text.toString(), about?.chapters.orEmpty())
            fun expand(open: Boolean) {
                body.maxLines = if (open) Int.MAX_VALUE else 6
                more.visibility = if (open) View.GONE else View.VISIBLE
                less.visibility = if (open) View.VISIBLE else View.GONE
            }
            more.setOnClickListener { expand(true) }
            less.setOnClickListener { expand(false) }
            body.post {
                val layout = body.layout ?: return@post
                if (layout.lineCount == 0 || layout.getEllipsisCount(layout.lineCount - 1) == 0) return@post
                more.visibility = View.VISIBLE
                // Toucher le texte replié le déplie aussi.
                val unfold = View.OnClickListener { if (body.maxLines != Int.MAX_VALUE) expand(true) }
                box.setOnClickListener(unfold)
                body.setOnClickListener(unfold)
            }
        }
        val known = Extraction.about(video.id)
        if (known != null) fill(known) else {
            fill(null)
            box.removeAllViews(); box.addView(status)
            netPool.execute {
                val about = Extraction.loadAbout(video.id)
                runOnUiThread { if (dialog.isShowing && !isDestroyed) fill(about) }
            }
        }
        dialog.setContentView(sheet)
        dialog.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            setLayout(-1, -2)
            setGravity(Gravity.BOTTOM)
        }
        sheetMotion(dialog, sheet)
        // La feuille ne dépasse pas 80 % de l’écran ; le texte défile à l’intérieur.
        scroll.layoutParams = LinearLayout.LayoutParams(-1, -2)
        scroll.viewTreeObserver.addOnGlobalLayoutListener {
            val limit = (resources.displayMetrics.heightPixels * .8f).toInt()
            if (scroll.height > limit) scroll.layoutParams = LinearLayout.LayoutParams(-1, limit)
        }
        dialog.show()
    }

    /** Texte de la description avec des liens qui restent dans DigTube quand c’est possible. */
    private fun descriptionText(raw: String, html: Boolean, video: Video, close: () -> Unit): CharSequence {
        val text = android.text.SpannableStringBuilder(
            if (html) android.text.Html.fromHtml(raw, android.text.Html.FROM_HTML_MODE_LEGACY).trimEnd() else raw.trim())
        if (!html) android.text.util.Linkify.addLinks(text, android.text.util.Linkify.WEB_URLS)
        // Hashtags en texte simple : liens vers la recherche.
        Regex("(?<![\\p{L}\\p{N}_&/])#[\\p{L}\\p{N}_]+").findAll(text).forEach { match ->
            if (text.getSpans(match.range.first, match.range.last + 1, android.text.style.URLSpan::class.java).isEmpty()) {
                text.setSpan(android.text.style.URLSpan("digtube-tag:" + match.value), match.range.first, match.range.last + 1, 0)
            }
        }
        text.getSpans(0, text.length, android.text.style.URLSpan::class.java).forEach { span ->
            val url = span.url
            val start = text.getSpanStart(span)
            val end = text.getSpanEnd(span)
            val flags = text.getSpanFlags(span)
            text.removeSpan(span)
            text.setSpan(object : android.text.style.ClickableSpan() {
                override fun onClick(widget: View) = openDescriptionLink(url, text.substring(start, end), video, close)
                override fun updateDrawState(ds: android.text.TextPaint) {
                    ds.color = accent
                    ds.isUnderlineText = false
                }
            }, start, end, flags)
        }
        return text
    }

    private fun openDescriptionLink(url: String, shown: String, video: Video, close: () -> Unit) {
        val uri = Uri.parse(url)
        val tag = when {
            url.startsWith("digtube-tag:") -> url.removePrefix("digtube-tag:")
            uri.path?.startsWith("/hashtag/") == true -> "#" + uri.lastPathSegment.orEmpty()
            shown.startsWith("#") -> shown
            else -> null
        }
        if (tag != null) { close(); find(tag, false, false); return }
        val target = YouTubeLinks.video(url, bare = false)
        val seconds = uri.getQueryParameter("t")?.removeSuffix("s")?.toDoubleOrNull()
        if (target != null && target.id == video.id && seconds != null) {
            // Horodatage de la description : saut dans la vidéo en cours (lecture directe).
            val player = direct
            if (player != null && screen == Screen.WATCH) { close(); player.seekTo(seconds); player.play(); return }
        }
        if (target != null) {
            close()
            // Depuis le lecteur, le retour garde l’écran d’origine (pas un lecteur vide).
            watch(target, if (screen == Screen.WATCH || screen == Screen.SHORT_PLAYER) watchBack else screen)
            return
        }
        openExternal(uri)
    }

    private fun commentsDisabled(error: Throwable) =
        (error as? GoogleHttpFailure)?.reason == "commentsDisabled" || error is Extraction.CommentsDisabled

    internal fun showPostComments(post: Post) {
        val catalog = Catalog("")
        commentsSheet<PostCursor>("ce post") { next -> catalog.postComments(post.id, next) }
    }

    /**
     * Feuille des commentaires (Shorts et vidéos). Avec une clé : API officielle YouTube Data. Sans clé (ou si l’API
     * échoue) : lecture de youtube.com par NewPipeExtractor, non officielle, sans quota.
     */
    private fun showComments(video: Video) {
        var official = library.apiKey.isNotBlank()
        val catalog = Catalog(library.apiKey)
        val kind = if (video.explicitShort) "ce Short" else "cette vidéo"

        fun fetch(next: Any?): Pair<List<PublicComment>, Any?> =
            if (official) catalog.publicComments(video.id, next as? String).let { it.items to it.next }
            else Extraction.comments(video.id, next)

        commentsSheet<Any>(kind, { openExternal(videoUri(video)) }) { next ->
            try {
                fetch(next)
            } catch (error: Exception) {
                if (!official || next != null || commentsDisabled(error)) throw error
                official = false
                fetch(null)
            }
        }
    }

    private fun <T : Any> commentsSheet(
        kind: String,
        external: (() -> Unit)? = null,
        fetch: (T?) -> Pair<List<PublicComment>, T?>
    ) {
        val dialog = android.app.Dialog(this).apply { requestWindowFeature(android.view.Window.FEATURE_NO_TITLE) }
        val sheet = column().apply {
            background = rounded(card, 24)
            setPadding(dp(18), dp(10), dp(18), dp(14))
        }
        val head = row()
        head.addView(label("Commentaires", 20, textColor, true), LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(iconButton(Glyph.CLOSE, "Fermer") { dialog.dismiss() })
        sheet.addView(head)
        val status = label("", 14, muted).apply { setPadding(0, dp(6), 0, dp(8)) }
        sheet.addView(status)
        val list = column()
        val scroll = ScrollView(this).apply {
            visibility = View.GONE
            addView(list)
        }
        sheet.addView(scroll, LinearLayout.LayoutParams(-1, (frame.height * .55f).toInt()))
        val more = button("Charger la suite") {}.apply { visibility = View.GONE }
        sheet.addView(more)
        fun load(next: T?) {
            status.text = "Chargement des commentaires…"
            status.visibility = View.VISIBLE
            more.visibility = View.GONE
            worker.execute {
                val result = runCatching { fetch(next) }
                runOnUiThread {
                    if (!dialog.isShowing || isDestroyed) return@runOnUiThread
                    result.onSuccess { (items, cursor) ->
                        items.forEach { comment ->
                            val entry = column().apply { setPadding(0, dp(10), 0, dp(10)) }
                            val top = row()
                            if (comment.author.isNotBlank()) top.addView(label(comment.author, 14, textColor, true).apply {
                                maxLines = 1
                                ellipsize = TextUtils.TruncateAt.END
                            }, LinearLayout.LayoutParams(0, -2, 1f))
                            if (comment.date.isNotBlank()) top.addView(label(comment.date, 12, muted).apply { setPadding(dp(8), 0, 0, 0) })
                            entry.addView(top)
                            entry.addView(label(comment.text, 16, textColor).apply { setPadding(0, dp(3), 0, 0) })
                            val extras = listOfNotNull(comment.likes?.let { "♥ ${compactCount(it)}" },
                                comment.replies.takeIf { it > 0 }?.let { countLabel(it.toLong(), "réponse", "réponses") })
                            if (extras.isNotEmpty()) entry.addView(label(extras.joinToString("   "), 12, muted).apply { setPadding(0, dp(4), 0, 0) })
                            list.addView(entry)
                            list.addView(rule())
                        }
                        val hasComments = list.childCount > 0
                        scroll.visibility = if (hasComments) View.VISIBLE else View.GONE
                        status.visibility = if (hasComments || cursor != null) View.GONE else View.VISIBLE
                        status.text = "Aucun commentaire public."
                        if (cursor != null && cursor != next) {
                            more.text = "Charger la suite"
                            more.visibility = View.VISIBLE
                            more.setOnClickListener { load(cursor) }
                        }
                    }.onFailure { error ->
                        val off = commentsDisabled(error)
                        status.text = if (off) "Les commentaires sont désactivés pour $kind."
                            else "Impossible de charger les commentaires. Vérifie la connexion ou réessaie plus tard."
                        if (!off) {
                            more.text = "Réessayer"
                            more.visibility = View.VISIBLE
                            more.setOnClickListener { load(next) }
                        }
                    }
                }
            }
        }
        dialog.setOnShowListener { load(null) }
        if (external != null) sheet.addView(button("Ouvrir sur YouTube", glyph = Glyph.EXTERNAL) { external() })
        dialog.setContentView(sheet)
        dialog.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            setLayout(-1, -2)
            setGravity(Gravity.BOTTOM)
        }
        sheetMotion(dialog, sheet)
        dialog.show()
    }

    private fun comments(parent: LinearLayout, video: Video) {
        val box = column().apply {
            background = ripple(surface, 12)
            isFocusable = true
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setOnClickListener { showComments(video) }
        }
        box.addView(label("Commentaires", 16, textColor, true))
        val preview = label("Toucher pour lire les commentaires", 14, muted).apply {
            setPadding(0, dp(4), 0, 0)
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
        }
        box.addView(preview)
        parent.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        val key = library.apiKey
        task({
            (if (key.isNotBlank()) runCatching { Catalog(key).commentPreview(video.id) }.getOrNull() else null)
                ?: Extraction.comments(video.id).first.firstOrNull()
        }, reportError = false) { comment ->
            if (comment != null) preview.text = listOf(comment.author, comment.text)
                .filter(String::isNotBlank).joinToString(" · ")
        }
    }

    private fun videoUri(video: Video): Uri = Uri.parse(
        if (video.explicitShort) "https://www.youtube.com/shorts/${video.id}"
        else "https://www.youtube.com/watch?v=${video.id}"
    )

    private fun share(video: Video) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, videoUri(video).toString())
        }
        startActivity(Intent.createChooser(intent, null))
    }

    private fun likeLabel(id: String) = if (library.isLiked(id)) "Retirer des J’aime" else "J’aime"

    private fun exitFullscreen() {
        val view = fullscreen ?: return
        fullscreen = null
        frame.removeView(view)
        frame.getChildAt(0)?.visibility = View.VISIBLE
        applyPlayerSystemBars()
        chromeCallback?.onCustomViewHidden()
        chromeCallback = null
    }

    private fun applyPlayerSystemBars() {
        // Android peut réserver la bande de la caméra même avec la barre d’état masquée.
        // La vidéo se centre sur la dalle entière, les boutons gardent leurs marges de sécurité.
        val cutout = if (screen == Screen.SHORT_PLAYER)
            android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        else android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
        val params = window.attributes
        if (params.layoutInDisplayCutoutMode != cutout) {
            params.layoutInDisplayCutoutMode = cutout
            window.attributes = params
        }
        val controller = window.insetsController ?: return
        val immersive = screen == Screen.SHORT_PLAYER || fullscreen != null || lifted != null
        val light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        val appearance = if (!immersive && resources.getBoolean(R.bool.light_bars)) light else 0
        controller.setSystemBarsAppearance(appearance, light)
        if (immersive) {
            controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsets.Type.systemBars())
        } else {
            controller.show(WindowInsets.Type.systemBars())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        feedPreview.focus(hasFocus)
        if (hasFocus && (screen == Screen.SHORT_PLAYER || fullscreen != null)) applyPlayerSystemBars()
    }

    private fun playbackTime(): Double = android.os.SystemClock.elapsedRealtime() / 1000.0

    private var webDiagnosticStart: Long? = null
    private var lastWebPosition: Double? = null

    private fun acceptPlayback(signal: String) {
        val tracker = playbackWatch ?: return
        val video = playbackVideo ?: return
        val (kind, position, duration, rate) = signal.split('|', limit = 5).takeIf { it.size == 4 } ?: return
        val state = PlaybackWatch.State.entries.firstOrNull { it.name == kind } ?: return
        if (player != null) lastWebPosition = position.toDoubleOrNull()
        if (player != null && state == PlaybackWatch.State.PLAYING) {
            webDiagnosticStart?.let { start ->
                val key = if (screen == Screen.SHORT_PLAYER) "webPlaying_SHORT" else "webPlaying_WATCH"
                Diagnostics.duration(key, (android.os.SystemClock.elapsedRealtime() - start).toDouble())
            }
            webDiagnosticStart = null
        }
        val started = tracker.started
        val now = playbackTime()
        tracker.accept(state, now, position.toDoubleOrNull() ?: return,
            duration.toDoubleOrNull() ?: return, rate.toDoubleOrNull() ?: return)
        if (!started && tracker.started) {
            playbackEntry = library.recordWatch(knownVideos.get(video.id) ?: video, video.explicitShort)
        }
        if (state == PlaybackWatch.State.ENDED) {
            checkpointPlayback()
            if (player != null && lastPlaybackState != state) advanceAtEnd()
        }
        else if (now >= nextResumeCheckpoint || (state == PlaybackWatch.State.STOP && lastPlaybackState != state)) {
            checkpointResume()
        }
        lastPlaybackState = state
    }

    private fun checkpointPlayback() {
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

    private fun leavePlayer() {
        checkpointPlayback()
        if (directFullscreen) setDirectFullscreen(false)
        dropVideo()
        direct?.release()
        direct = null
        if (screen != Screen.SHORT_PLAYER) {
            shortPreload?.close()
            shortPreload = null
        }
        playbackWatch = null
        lastWebPosition = null
        playbackVideo = null
        playbackEntry = null
        exitFullscreen()
        player?.let {
            (it.parent as? android.view.ViewGroup)?.removeView(it)
            it.destroy()
        }
        player = null
        playerPaused = false
        shortActions = null
        shortChrome = null
        showShortError = null
        shortTick = null
        shortInfo = null
        showFrameTools = {}
        upNextRefresh = null
        pipWhenPlaying = false
        directControls?.release()
        directControls = null
        playerGesture = false
        playerDrag = null
        updatePictureInPicture()
    }

    /** Sort la vue vidéo de la page pour l’afficher seule (plein écran direct ou picture-in-picture). */
    private fun liftVideo(view: View) {
        if (lifted != null) return
        val parent = view.parent as? android.view.ViewGroup ?: return
        lifted = Triple(view, parent, view.layoutParams)
        parent.removeView(view)
        frame.getChildAt(0)?.visibility = View.GONE
        frame.addView(view, FrameLayout.LayoutParams(-1, -1))
        applyPlayerSystemBars()
    }

    private fun dropVideo() {
        val (view, parent, params) = lifted ?: return
        lifted = null
        frame.removeView(view)
        parent.addView(view, params)
        frame.getChildAt(0)?.visibility = View.VISIBLE
        applyPlayerSystemBars()
    }

    private fun setDirectFullscreen(on: Boolean) {
        val view = direct?.view ?: return
        if (on == directFullscreen) return
        directFullscreen = on
        if (on) {
            liftVideo(view)
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            if (!isInPictureInPictureMode) dropVideo()
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        applyPlayerSystemBars()
    }

    /** Une vidéo classique est en cours de lecture et l’option picture-in-picture est active. */
    private fun pipEligible() = library.pictureInPicture && screen == Screen.WATCH &&
        (direct?.isPlaying == true || (direct == null && player != null && !playerPaused))

    private fun pipParams() = android.app.PictureInPictureParams.Builder()
        .setAspectRatio(android.util.Rational(16, 9))
        .apply { if (Build.VERSION.SDK_INT >= 31) setAutoEnterEnabled(pipEligible()) }
        .build()

    /** Tient Android au courant : l’entrée automatique en picture-in-picture n’est permise que pendant une lecture. */
    internal fun updatePictureInPicture() {
        if (!packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        runCatching { setPictureInPictureParams(pipParams()) }
    }

    /** Bouton « Mini-lecteur » : passe tout de suite en picture-in-picture, même si l’entrée automatique est coupée. */
    private fun enterPictureInPictureNow() {
        if (direct == null && player == null) return
        val params = android.app.PictureInPictureParams.Builder().setAspectRatio(android.util.Rational(16, 9)).build()
        val entered = runCatching { enterPictureInPictureMode(params) }.getOrDefault(false)
        if (!entered) notice("Picture-in-picture refusé par Android : autorise-le dans Paramètres › Applis › DigTube › Picture-in-picture.")
        else direct?.play()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < 31 && pipEligible()) runCatching { enterPictureInPictureMode(pipParams()) }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        val view: View? = direct?.view ?: player
        direct?.view?.useController = false
        directControls?.pip(isInPictureInPictureMode)
        if (isInPictureInPictureMode) {
            if (fullscreen == null && view != null) liftVideo(view)
        } else if (!directFullscreen) {
            dropVideo()
        }
    }

    override fun onStop() {
        super.onStop()
        // Fenêtre picture-in-picture fermée (ou appli en arrière-plan) : on met en pause.
        if (!isInPictureInPictureMode) {
            direct?.pause()
            player?.evaluateJavascript("window.digtubePause && window.digtubePause()", null)
        }
    }

    /** Rubriques des réglages, chacune sur sa propre page pour tout retrouver sans faire défiler. */
    internal enum class SettingsPage(val title: String, val glyph: Glyph) {
        RECOMMENDATIONS("Mes recommandations", Glyph.SPARK),
        PLAYBACK("Lecture vidéo", Glyph.PLAY),
        AI("Assistant IA", Glyph.STUDIO),
        DATA("Historique et données", Glyph.HISTORY),
        STORAGE("Stockage et cache", Glyph.LIST),
        APPEARANCE("Apparence", Glyph.IMAGE),
        PERFORMANCE("Performances", Glyph.SPEED),
        UPDATES("Mises à jour", Glyph.DOWNLOAD),
        API("Clé YouTube Data API", Glyph.LINK),
        ERASE("Effacer mes J’aime", Glyph.TRASH)
    }

    private var settingsPage: SettingsPage? = null
    private var historyBack = Screen.LIBRARY

    /** Ouvre les réglages sur leur menu ou directement sur une rubrique. */
    internal fun openSettings(page: SettingsPage? = null) {
        if (screen != Screen.SETTINGS) {
            settingsOrigin = screen.takeIf { it == Screen.CHANNELS || it == Screen.LIBRARY } ?: Screen.HOME
            settingsOffset = if (settingsOrigin == screen) readingOrigin?.scrollY ?: 0 else 0
        }
        settingsPage = page
        show(Screen.SETTINGS)
    }

    private fun settings() {
        when (settingsPage) {
            null -> settingsMenu()
            SettingsPage.RECOMMENDATIONS -> settingsCard("Ajuste les suggestions et choisis ce qui apparaît dans ton fil.", ::tuningControls)
            SettingsPage.PLAYBACK -> settingsCard(null, ::playbackControls)
            SettingsPage.DATA -> settingsCard("Ces données sont enregistrées sur ce téléphone.", ::dataControls)
            SettingsPage.STORAGE -> settingsCard("Tu peux vider les caches en gardant tes J’aime, tes abonnements et ton historique.", ::storageControls)
            SettingsPage.AI -> settingsCard("Choisis un modèle et les données qu’il peut utiliser pour te suggérer des vidéos et des chaînes.", ::aiControls)
            SettingsPage.APPEARANCE -> settingsCard(null, ::appearanceControls)
            SettingsPage.PERFORMANCE -> settingsCard(null) { box ->
                diagnosticControls(box)
                box.addView(label("Détail des écrans", 18, textColor, true).apply { setPadding(0, dp(22), 0, dp(4)) })
                val results = column()
                fun refresh() {
                    results.removeAllViews()
                    if (library.showTimings) storageTimingsBox(results)
                }
                box.addView(settingSwitch("Mesurer l’affichage des écrans", library.showTimings) {
                    library.showTimings = it
                    refresh()
                })
                box.addView(label("Une bulle indique le délai d’affichage de chaque écran. Reviens ici après quelques lectures pour consulter les temps d’accès à l’historique.", 14, muted)
                    .apply { setPadding(0, dp(4), 0, dp(12)) })
                box.addView(results)
                refresh()
            }
            SettingsPage.UPDATES -> {
                val updates = column()
                settingsCard(null) { box -> box.addView(updates) }
                updatePanel.attach(updates)
            }
            SettingsPage.API -> settingsCard("La clé sert à la recherche, aux tris, aux playlists et aux images des chaînes. Les liens vidéo directs fonctionnent sans clé.") { box ->
                val key = input("Clé API", library.apiKey)
                key.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                box.addView(key)
                val result = column()
                val actions = row()
                actions.addView(button("Enregistrer", true, Glyph.CHECK) {
                    val value = key.text.toString().trim()
                    library.apiKey = value
                    feedCache = null
                    discoveryCache = null
                    query = ""; shortQuery = ""
                    searchResults = Page(emptyList()); shortResults = Page(emptyList())
                    if (value.isBlank()) {
                        notice("Clé supprimée.")
                        showKeyResult(result, null)
                    } else {
                        testKey(value, result, saved = true)
                    }
                })
                actions.addView(button("Tester la clé", glyph = Glyph.SPARK) {
                    testKey(key.text.toString().trim(), result, saved = false)
                })
                box.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(actions) })
                box.addView(result)
                box.addView(button("Documentation", glyph = Glyph.EXTERNAL) {
                    openExternal(Uri.parse("https://developers.google.com/youtube/v3/getting-started"))
                })
                box.addView(label("Si ta clé est restreinte aux applications Android dans Google Cloud, autorise le paquet " +
                    "$packageName avec l’empreinte SHA-1 ${signingSha1()?.chunked(2)?.joinToString(":") ?: "inconnue"}.", 12, muted).apply {
                    setPadding(dp(4), dp(6), dp(4), 0)
                    setTextIsSelectable(true)
                })
            }
            SettingsPage.ERASE -> settingsCard("Cette action retire les J’aime de toutes tes vidéos et chaînes sur ce téléphone.") { box ->
                box.addView(button("Effacer mes J’aime", glyph = Glyph.TRASH) {
                    confirmSheet(Glyph.TRASH, "Effacer tous tes J’aime ?",
                        "Pense à exporter tes données avant. Cette action ne peut pas être annulée.", "Effacer", danger = true) {
                        library.clearHistory()
                        worker.execute { channelIndex.rememberHead(emptyList()) }
                        feedCache = null
                        notice("J’aime effacés.")
                        openSettings()
                    }
                })
            }
        }
    }

    private data class KeyResult(val ok: Boolean, val title: String, val detail: String?)

    /** Teste la clé saisie avec une requête minimale et affiche un verdict compréhensible. */
    private fun testKey(value: String, result: LinearLayout, saved: Boolean) {
        if (value.isBlank()) { showKeyResult(result, KeyResult(false, "Saisis une clé avant de la tester.", null)); return }
        result.removeAllViews()
        val waiting = row().apply { setPadding(dp(4), dp(10), 0, dp(4)) }
        waiting.addView(android.widget.ProgressBar(this).apply {
            indeterminateTintList = android.content.res.ColorStateList.valueOf(accent)
        }, LinearLayout.LayoutParams(dp(22), dp(22)))
        waiting.addView(label(if (saved) "Clé enregistrée, test en cours…" else "Test en cours…", 14, muted).apply { setPadding(dp(10), 0, 0, 0) })
        result.addView(waiting)
        val catalog = Catalog(value)
        loadQuietly({ catalog.testKey() }, failed = { error -> showKeyResult(result, keyVerdict(error, saved)) }) {
            showKeyResult(result, KeyResult(true, if (saved) "Clé enregistrée et fonctionnelle." else "La clé fonctionne.",
                "YouTube Data API a répondu correctement."))
        }
    }

    private fun keyVerdict(error: Throwable, saved: Boolean): KeyResult {
        val prefix = if (saved) "Clé enregistrée, mais elle ne fonctionne pas : " else ""
        val failure = error as? GoogleHttpFailure
        val technical = failure?.let { listOfNotNull("HTTP ${it.status}", it.reason, it.detail).joinToString(" · ") }
            ?: "${error.javaClass.simpleName} : ${error.message ?: "sans message"}"
        val reason = failure?.reason.orEmpty()
        val message = failure?.detail.orEmpty()
        val title = when {
            failure == null -> "pas de connexion à YouTube. Vérifie le réseau et réessaie."
            reason == "keyInvalid" || message.contains("API key not valid", true) || reason == "API_KEY_INVALID" ->
                "la clé est invalide. Vérifie qu’elle est copiée en entier, sans espace."
            reason in setOf("accessNotConfigured", "SERVICE_DISABLED") ->
                "YouTube Data API v3 n’est pas activée dans le projet Google Cloud de cette clé."
            reason in setOf("quotaExceeded", "dailyLimitExceeded", "rateLimitExceeded", "RATE_LIMIT_EXCEEDED") ->
                "la clé est valide mais son quota du jour est épuisé. Il se renouvelle vers 9 h (minuit, heure du Pacifique)."
            reason == "API_KEY_ANDROID_APP_BLOCKED" ->
                "la clé est restreinte à d’autres applis Android. Ajoute DigTube avec le paquet et le SHA-1 indiqués ci-dessous."
            reason in setOf("ipRefererBlocked", "API_KEY_HTTP_REFERRER_BLOCKED", "API_KEY_IP_ADDRESS_BLOCKED") ->
                "la clé est restreinte aux sites web ou aux adresses IP. Choisis « Applications Android » ou « Aucune » dans ses restrictions."
            reason == "API_KEY_SERVICE_BLOCKED" ->
                "la clé n’autorise pas YouTube Data API v3. Ajoute cette API dans les restrictions de la clé."
            failure.status == 403 -> "Google refuse l’accès avec cette clé. Vérifie ses restrictions dans Google Cloud."
            else -> "YouTube a répondu avec une erreur inattendue."
        }
        return KeyResult(false, (prefix + title).replaceFirstChar { it.uppercase(Locale.FRENCH) }, technical)
    }

    private fun showKeyResult(result: LinearLayout, verdict: KeyResult?) {
        result.removeAllViews()
        verdict ?: return
        val ink = if (verdict.ok) 0xff1e9e5a.toInt() else heart
        val box = row().apply {
            gravity = Gravity.TOP
            background = rounded(if (verdict.ok) 0x1f1e9e5a else 0x1ff0306b, 18)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        box.addView(icon(if (verdict.ok) Glyph.CHECK else Glyph.CLOSE, ink), LinearLayout.LayoutParams(dp(22), dp(22)))
        val copy = column().apply { setPadding(dp(10), 0, 0, 0) }
        copy.addView(label(verdict.title, 14, textColor, true))
        verdict.detail?.let {
            copy.addView(label(it, 12, muted).apply {
                typeface = Typeface.MONOSPACE
                setTextIsSelectable(true)
                setPadding(0, dp(4), 0, 0)
            })
        }
        box.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        result.addView(box, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(8), 0, dp(4)) })
        if (verdict.ok) pop(box)
    }

    /** Empreinte SHA-1 du certificat de l’APK, en hexadécimal majuscule sans séparateur. */
    private fun signingSha1(): String? = runCatching {
        val info = packageManager.getPackageInfo(packageName, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
        val signer = info.signingInfo?.apkContentsSigners?.firstOrNull() ?: return null
        java.security.MessageDigest.getInstance("SHA-1").digest(signer.toByteArray()).joinToString("") { "%02X".format(it) }
    }.getOrNull()

    private fun settingTint(page: SettingsPage): Int = when (page) {
        SettingsPage.ERASE -> if (night) heart else 0xffba174d.toInt()
        SettingsPage.PLAYBACK, SettingsPage.STORAGE, SettingsPage.UPDATES ->
            if (night) 0xff66d9c4.toInt() else 0xff087766.toInt()
        SettingsPage.APPEARANCE, SettingsPage.AI -> if (night) accentEnd else 0xffb32c79.toInt()
        SettingsPage.DATA -> if (night) 0xff8fbfff.toInt() else 0xff295ec4.toInt()
        else -> accent
    }

    private fun illustratedSetting(page: SettingsPage, summary: String, art: Int, open: () -> Unit): View {
        val tint = settingTint(page)
        val base = if (night) accentSurface else card
        val compact = resources.configuration.screenWidthDp < 360 || resources.configuration.fontScale > 1.3f
        return row().apply {
            isFocusable = true
            contentDescription = "${page.title}, $summary"
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(
                androidx.core.graphics.ColorUtils.blendARGB(card, tint, if (night) .12f else .04f),
                androidx.core.graphics.ColorUtils.blendARGB(base, tint, if (night) .26f else .17f)
            )).apply { cornerRadius = dp(18).toFloat() }
            foreground = ripple(Color.TRANSPARENT, 18)
            setPadding(dp(16), dp(6), dp(10), dp(6))
            addView(column().apply {
                setPadding(0, dp(6), 0, dp(6))
                addView(label(page.title, 16, textColor, true))
                addView(label(summary, 13, if (night) 0xffdad6eb.toInt() else 0xff515268.toInt()).apply {
                    setPadding(0, dp(3), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(ImageView(context).apply {
                setImageResource(art)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(if (compact) 62 else 96), dp(68)))
            addView(icon(Glyph.CHEVRON, tint), LinearLayout.LayoutParams(dp(18), dp(18)))
            setOnClickListener { open() }
            pressable(this, .98f)
        }
    }

    private fun settingsMenu() {
        val version = packageManager.getPackageInfo(packageName, 0).versionName
        val theme = when (library.appearance) { 1 -> "clair"; 2 -> "sombre"; else -> "automatique" }
        val playback = if (library.directPlayback) "Lecture directe · ${library.directQuality}p" else "Lecteur YouTube"
        val budget = MediaBudget.current(this)
        val summaries = mapOf(
            SettingsPage.RECOMMENDATIONS to "Accueil, Shorts et centres d’intérêt",
            SettingsPage.PLAYBACK to "$playback · cadrage des Shorts",
            SettingsPage.APPEARANCE to "Thème $theme · animations",
            SettingsPage.DATA to "Visionnages, sauvegarde et import",
            SettingsPage.STORAGE to "Limite du cache multimédia · ${budget.mb} Mo",
            SettingsPage.PERFORMANCE to if (Diagnostics.enabled) "Diagnostic actif" else "Diagnostic, fluidité et temps de lecture",
            SettingsPage.AI to library.ai.let { if (it.ready) "${it.providerName} · ${it.model}" else "Configurer un modèle et ses accès" },
            SettingsPage.API to if (library.apiKey.isBlank()) "Configurer la recherche YouTube" else "Clé enregistrée",
            SettingsPage.UPDATES to "Version installée · $version",
            SettingsPage.ERASE to "Vidéos et chaînes aimées"
        )
        val keywords = mapOf(
            SettingsPage.RECOMMENDATIONS to "fil algorithme découverte abonnements aperçus chaînes masquées durée shorts",
            SettingsPage.PLAYBACK to "shorts cadrage vidéo entière recadrage zoom remplir plein écran sponsorblock qualité capture captures image résolution pip miniature fenêtre flottante dossier",
            SettingsPage.APPEARANCE to "affichage clair lumineux sombre nuit couleurs largeur arrondis mouvement automatique auto",
            SettingsPage.DATA to "export restaurer favoris j’aime sauvegarder supprimer historique",
            SettingsPage.STORAGE to "espace mémoire vider nettoyage budget",
            SettingsPage.PERFORMANCE to "mesurer affichage écrans diagnostic lenteur historique sqlite ram réseau cache json rapport",
            SettingsPage.AI to "intelligence artificielle vision confidentialité modèle deepseek",
            SettingsPage.UPDATES to "apk téléchargement installer",
            SettingsPage.ERASE to "suppression supprimer likes favoris"
        )
        val illustrations = mapOf(
            SettingsPage.RECOMMENDATIONS to R.drawable.settings_picks,
            SettingsPage.PLAYBACK to R.drawable.settings_playback,
            SettingsPage.APPEARANCE to R.drawable.settings_appearance
        )
        val groups = listOf(
            "Ton expérience" to illustrations.keys.toList(),
            "Données et performances" to listOf(SettingsPage.DATA, SettingsPage.STORAGE, SettingsPage.PERFORMANCE),
            "Services et application" to listOf(SettingsPage.AI, SettingsPage.API, SettingsPage.UPDATES),
            "Suppression" to listOf(SettingsPage.ERASE)
        )
        val search = input("Rechercher un réglage").apply {
            background = rounded(card, 18)
            setCompoundDrawablesRelativeWithIntrinsicBounds(GlyphDrawable(Glyph.SEARCH, muted, dp(20)), null, null, null)
            compoundDrawablePadding = dp(10)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            setPadding(dp(16), dp(12), dp(48), dp(12))
        }
        val clear = iconButton(Glyph.CLOSE, "Effacer la recherche") { search.text.clear() }
        body.addView(FrameLayout(this).apply {
            addView(search, FrameLayout.LayoutParams(-1, -2))
            addView(clear, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.END or Gravity.CENTER_VERTICAL))
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        val results = column()
        body.addView(results)
        fun normalize(value: String) = java.text.Normalizer.normalize(value.lowercase(), java.text.Normalizer.Form.NFD)
            .filter { it.isLetterOrDigit() || it == ' ' }
        fun render(query: String) {
            clear.visibility = if (query.isEmpty()) View.GONE else View.VISIBLE
            results.removeAllViews()
            val terms = normalize(query).split(' ').filter(String::isNotEmpty)
            fun open(page: SettingsPage) {
                getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                    .hideSoftInputFromWindow(search.windowToken, 0)
                openSettings(page)
            }
            groups.forEach { (heading, pages) ->
                val matches = pages.filter { page ->
                    val text = normalize("$heading ${page.title} ${summaries[page]} ${keywords[page].orEmpty()}")
                    terms.all { it in text }
                }
                if (matches.isEmpty()) return@forEach
                results.addView(label(heading, 14, muted, true).apply {
                    isAccessibilityHeading = true
                    setPadding(dp(8), dp(20), 0, dp(8))
                })
                if (query.isBlank() && pages.all { it in illustrations }) {
                    matches.forEachIndexed { index, page ->
                        val tile = illustratedSetting(page, summaries.getValue(page), illustrations.getValue(page)) { open(page) }
                        results.addView(tile, LinearLayout.LayoutParams(-1, -2).apply { if (index > 0) topMargin = dp(8) })
                    }
                    return@forEach
                }
                val group = column().apply {
                    background = rounded(card, 18)
                    clipToOutline = true
                }
                matches.forEachIndexed { index, page ->
                    if (index > 0) group.addView(View(this).apply { setBackgroundColor(line) },
                        LinearLayout.LayoutParams(-1, 1).apply { setMargins(dp(68), 0, dp(16), 0) })
                    val tint = settingTint(page)
                    val summary = summaries.getValue(page)
                    val item = row().apply {
                        setPadding(dp(14), dp(12), dp(12), dp(12))
                        background = ripple(Color.TRANSPARENT, 12)
                        isFocusable = true
                        contentDescription = "${page.title}, $summary"
                        setOnClickListener { open(page) }
                    }
                    item.addView(FrameLayout(this).apply {
                        val soft = androidx.core.graphics.ColorUtils.setAlphaComponent(tint, if (night) 67 else 43)
                        background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                            intArrayOf(soft, androidx.core.graphics.ColorUtils.setAlphaComponent(tint, 14)))
                            .apply { cornerRadius = dp(12).toFloat() }
                        addView(icon(page.glyph, tint), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
                    }, LinearLayout.LayoutParams(dp(40), dp(40)))
                    item.addView(column().apply {
                        setPadding(dp(14), 0, dp(6), 0)
                        addView(label(page.title, 16, if (page == SettingsPage.ERASE) tint else textColor, true))
                        addView(label(summary, 13, muted).apply { setPadding(0, dp(2), 0, 0) })
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    item.addView(icon(Glyph.CHEVRON, muted), LinearLayout.LayoutParams(dp(18), dp(18)))
                    group.addView(item)
                }
                results.addView(group)
            }
            if (results.childCount == 0) results.addView(label("Aucun réglage trouvé. Essaie un autre mot.", 14, muted)
                .apply { gravity = Gravity.CENTER; setPadding(dp(12), dp(24), dp(12), dp(24)) })
        }
        search.doAfterTextChanged { render(it.toString()) }
        render("")
    }

    private fun settingsCard(detail: String?, content: (LinearLayout) -> Unit) {
        val box = column().apply {
            background = rounded(card, 24)
            setPadding(dp(18), dp(16), dp(18), dp(14))
        }
        if (detail != null) box.addView(label(detail, 14, muted).apply { setPadding(0, 0, 0, dp(12)) })
        content(box)
        body.addView(box, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(1), dp(8), dp(1), dp(8)) })
    }

    /** Une catégorie de cache : ce qu’elle contient, sa place, et comment la vider. */
    private class CacheRow(val glyph: Glyph, val color: Int, val title: String, val detail: String,
                           val bytes: Long, val amount: String, val clear: (() -> Unit)?)

    private fun playerCacheDirs() = cacheDir.listFiles().orEmpty().filter {
        it.name !in setOf("images", "updates", "channel_posts", DirectMediaCache.DIRECTORY)
    }

    private fun playerCacheSize() = playerCacheDirs().sumOf(Space::size) +
        Space.size(java.io.File(cacheDir, DirectMediaCache.DIRECTORY))

    private fun storageControls(box: LinearLayout) {
        box.addView(label("Cache des images et vidéos", 16, textColor, true))
        val current = MediaBudget.current(this)
        box.addView(chipRow(*MediaBudget.entries.map { budget ->
            chip("${budget.label} · ${budget.mb} Mo", current == budget) {
                if (budget != MediaBudget.current(this)) {
                    MediaBudget.choose(this, budget)
                    images.execute {
                        ImageKind.entries.forEach(imageStore::trim)
                        DirectMediaCache.trim(applicationContext)
                        runOnUiThread {
                            if (!isDestroyed && box.isAttachedToWindow) {
                                box.removeAllViews()
                                storageControls(box)
                            }
                        }
                    }
                }
            }
        }.toTypedArray()))
        box.addView(label("Nettoyage automatique des images inutilisées après 14 à 60 jours. La limite du lecteur direct change au prochain démarrage. Tes captures et téléchargements sont conservés.", 13, muted))
        val content = column()
        content.addView(label("Calcul de l’espace utilisé…", 14, muted).apply { setPadding(dp(2), dp(12), 0, dp(12)) })
        box.addView(content)
        // Les mesures disque se font en arrière-plan ; la mémoire vive se lit sur le fil principal.
        val ram = thumbnails.size().toLong()
        val results = (feedCache?.size ?: 0) + (discoveryCache?.size ?: 0) + searchResults.items.size + shortResults.items.size +
            channelResults.size + channelPreviews.values.sumOf { it.size } + knownVideos.size() + suggestedChannels.size + channelPage.cachedPages
        images.execute {
            val usage = ImageKind.values().associateWith(imageStore::usage)
            val player = playerCacheSize()
            val posts = channelPosts.size()
            val catalogBytes = channelIndex.size()
            val updates = Space.size(java.io.File(cacheDir, "updates"))
            val avatarIndex = Space.size(java.io.File(dataDir, "shared_prefs/channel_art.xml"))
            val personal = Space.size(java.io.File(dataDir, "shared_prefs/library.xml"))
            runOnUiThread {
                if (isDestroyed || !content.isAttachedToWindow) return@runOnUiThread
                fun images(kind: ImageKind) = usage.getValue(kind).let { (bytes, count) ->
                    "$count image${if (count > 1) "s" else ""} · limite ${Space.label(imageStore.cap(kind))}" to bytes }
                val rows = listOf(
                    images(ImageKind.VIDEOS).let { (amount, bytes) -> CacheRow(Glyph.PLAY, accent, "Miniatures des vidéos",
                        "Aperçus affichés dans l’accueil, la recherche et les chaînes.", bytes, amount) { imageStore.clear(ImageKind.VIDEOS) } },
                    images(ImageKind.SHORTS).let { (amount, bytes) -> CacheRow(Glyph.SHORTS, accentEnd, "Miniatures des Shorts",
                        "Visuels verticaux des Shorts.", bytes, amount) { imageStore.clear(ImageKind.SHORTS) } },
                    images(ImageKind.AVATARS).let { (amount, bytes) -> CacheRow(Glyph.CHANNELS, 0xFF16B8A0.toInt(), "Images de profil des chaînes",
                        "Avatars et leurs adresses mémorisées (${avatarUrls.size}).", bytes + avatarIndex, amount) {
                        imageStore.clear(ImageKind.AVATARS)
                        avatarUrls.clear(); avatarTried.clear()
                        getSharedPreferences("channel_art", MODE_PRIVATE).edit().clear().apply()
                    } },
                    images(ImageKind.MEDIA).let { (amount, bytes) -> CacheRow(Glyph.LIST, 0xFFF5A524.toInt(), "Bannières et images de posts",
                        "Bannières des chaînes, images des posts et des playlists.", bytes, amount) { imageStore.clear(ImageKind.MEDIA) } },
                    CacheRow(Glyph.COMMENT, accent, "Posts des chaînes", "Textes et références des posts affichés dans les chaînes et l’accueil.",
                        posts, "Cache des publications") {
                        channelPosts.clear()
                        feedPostAttempts.clear()
                        feedPostRequest++
                        feedPosts = null
                        feedPostsCollecting = false
                        channelPage.refresh()
                    },
                    CacheRow(Glyph.PLAY, 0xFF4F7DFF.toInt(), "Lecteur vidéo", "Données temporaires des lecteurs intégré et direct.",
                        player, "Cache du navigateur et des flux directs") {
                        runCatching { android.webkit.WebView(this).apply { clearCache(true); destroy() } }
                        playerCacheDirs().forEach { it.deleteRecursively() }
                        runCatching { DirectMediaCache.clear(applicationContext) }
                    },
                    CacheRow(Glyph.DOWNLOAD, 0xFF8A8FA3.toInt(), "Mises à jour téléchargées", "Fichiers d’installation de DigTube déjà utilisés.",
                        updates, if (updates > 0) "Fichier APK conservé" else "Aucun fichier") {
                        java.io.File(cacheDir, "updates").listFiles().orEmpty().forEach { it.deleteRecursively() }
                    },
                    CacheRow(Glyph.SEARCH, 0xFF9B6BFF.toInt(), "Résultats et flux en mémoire", "Fils, recherches, pages de chaînes et " +
                        "vidéos déjà chargés, et index des dernières vidéos de tes chaînes. Libérés aussi à la fermeture de l’appli (sauf l’index).", catalogBytes, "$results élément${if (results > 1) "s" else ""}") {
                        feedCache = null; discoveryCache = null
                        // L’index des dernières vidéos de tes chaînes est reconstruit au prochain chargement du fil.
                        channelIndex.clear()
                        searchResults = Page(emptyList()); shortResults = Page(emptyList())
                        channelResults = emptyList(); channelPreviews.clear(); expandedChannels.clear()
                        suggestedChannels = emptyList(); knownVideos.evictAll(); channelPage.refresh()
                    },
                    CacheRow(Glyph.SPARK, getColor(R.color.sparkle), "Images en mémoire vive", "Images prêtes à l’affichage, " +
                        "libérées automatiquement si le téléphone manque de mémoire.", 0, "${Space.label(ram)} sur 28 Mo") { thumbnails.evictAll() }
                )
                renderStorage(content, rows, personal)
            }
        }
    }

    private fun renderStorage(content: LinearLayout, all: List<CacheRow>, personal: Long) {
        content.removeAllViews()
        // Du plus gros au plus petit ; les caches en mémoire vive (sans taille disque) ferment la liste.
        val rows = all.sortedByDescending { it.bytes }
        val total = rows.sumOf { it.bytes }
        // En-tête : total en grand et barre segmentée aux couleurs de chaque catégorie.
        content.addView(label("Espace occupé par les caches", 13, muted, true).apply { setPadding(dp(2), dp(12), 0, 0) })
        content.addView(gradientText(label(Space.label(total), 28, textColor, true)).apply { typeface = Typeface.create("sans-serif", Typeface.BOLD) })
        val bar = row().apply {
            background = rounded(surface, PILL)
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }
        rows.filter { it.bytes > 0 }.forEach { item ->
            bar.addView(View(this).apply { setBackgroundColor(item.color) },
                LinearLayout.LayoutParams(0, -1, maxOf(item.bytes.toFloat() / maxOf(total, 1), .015f)))
        }
        content.addView(bar, LinearLayout.LayoutParams(-1, dp(14)).apply { setMargins(0, dp(8), 0, dp(10)) })

        rows.forEach { item ->
            val line = row().apply {
                gravity = Gravity.CENTER_VERTICAL
                background = rounded(surface, 18)
                setPadding(dp(12), dp(10), dp(8), dp(10))
            }
            line.addView(FrameLayout(this).apply {
                background = rounded((item.color and 0xFFFFFF) or 0x2E000000, 12)
                addView(icon(item.glyph, item.color), FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
            }, LinearLayout.LayoutParams(dp(38), dp(38)))
            val copy = column().apply { setPadding(dp(12), 0, dp(8), 0) }
            val titleRow = row()
            titleRow.addView(label(item.title, 16, textColor, true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END },
                LinearLayout.LayoutParams(0, -2, 1f))
            titleRow.addView(label(if (item.bytes > 0) Space.label(item.bytes) else "—", 14, item.color, true).apply { setPadding(dp(6), 0, 0, 0) })
            copy.addView(titleRow)
            copy.addView(label(item.detail, 12, muted))
            copy.addView(label(item.amount, 12, textColor).apply { setPadding(0, dp(2), 0, 0) })
            line.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
            item.clear?.let { clear ->
                line.addView(label("Vider", 13, item.color, true).apply {
                    gravity = Gravity.CENTER
                    minHeight = dp(36)
                    setPadding(dp(14), 0, dp(14), 0)
                    background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x263446a3),
                        GradientDrawable().apply { setColor(card); cornerRadius = dp(18).toFloat(); setStroke(dp(1), (item.color and 0xFFFFFF) or 0x66000000) }, null)
                    isFocusable = true
                    contentDescription = "Vider : ${item.title}"
                    setOnClickListener {
                        clear()
                        notice(if (item.bytes > 0) "${item.title} : ${Space.label(item.bytes)} libérés." else "${item.title} : vidé.")
                        show(Screen.SETTINGS, readingOrigin?.scrollY ?: 0)
                    }
                })
            }
            content.addView(line, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(4), 0, dp(4)) })
        }

        content.addView(button("Tout vider", glyph = Glyph.TRASH) {
            confirmSheet(Glyph.TRASH, "Vider tous les caches ?",
                "${Space.label(total)} seront libérés. Les images et résultats se rechargeront au fil de la navigation.\n\n" +
                    "Tes J’aime, abonnements, historique, réglages et clés sont conservés.", "Tout vider") {
                rows.forEach { row -> row.clear?.invoke() }
                notice("Caches vidés : ${Space.label(total)} libérés.")
                show(Screen.SETTINGS)
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(10), 0, dp(4)) })

        // Rappel : les données personnelles ne sont pas un cache.
        val mine = row().apply {
            background = rounded(accentSurface, 18)
            setPadding(dp(12), dp(10), dp(6), dp(10))
            isFocusable = true
            setOnClickListener { openSettings(SettingsPage.DATA) }
        }
        mine.addView(icon(Glyph.HEART_FILLED, accent), LinearLayout.LayoutParams(dp(20), dp(20)))
        val copy = column().apply { setPadding(dp(12), 0, dp(6), 0) }
        copy.addView(label("Tes données personnelles · ${Space.label(personal)}", 14, textColor, true))
        copy.addView(label("J’aime, abonnements, historique et réglages : jamais touchés ici. À gérer dans Historique et données.", 12, muted))
        mine.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        mine.addView(icon(Glyph.CHEVRON, accent), LinearLayout.LayoutParams(dp(18), dp(18)))
        content.addView(mine, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
    }

    private fun settingSwitch(title: String, value: Boolean, change: (Boolean) -> Unit) =
        android.widget.Switch(this).apply {
            text = title
            textSize = 16f
            setTextColor(textColor)
            isChecked = value
            minHeight = dp(52)
            switchPadding = dp(12)
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            thumbTintList = android.content.res.ColorStateList(states, intArrayOf(accent, muted))
            trackTintList = android.content.res.ColorStateList(states, intArrayOf(
                androidx.core.graphics.ColorUtils.setAlphaComponent(accent, 92), line))
            setOnCheckedChangeListener { _, checked -> change(checked) }
        }

    private fun aiControls(box: LinearLayout) {
        var config = library.ai
        box.addView(settingSwitch("Activer l’assistant IA", config.enabled) { config = config.copy(enabled = it); library.ai = config },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })

        box.addView(label("1 · Fournisseur", 13, muted, true).apply { setPadding(dp(2), dp(10), 0, dp(2)) })
        val url = input("URL de base (…/v1)", config.url).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI }
        val key = input("Clé API", config.key).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        val tip = label("", 12, muted).apply { setPadding(dp(4), dp(2), dp(4), dp(4)) }
        val providers = row()
        // Modèle choisi et liste renvoyée par le fournisseur lors du dernier test de connexion.
        var chosen = config.model
        var available: List<String> = emptyList()
        val connection = column()
        val pickerValue = label("", 16, textColor)
        val pickerHint = label("", 12, muted)
        fun renderPicker() {
            pickerValue.text = chosen.ifBlank { "Choisir un modèle" }
            pickerValue.setTextColor(if (chosen.isBlank()) muted else textColor)
            pickerHint.text = when {
                available.isNotEmpty() -> "${available.size} modèles disponibles · touche pour changer"
                chosen.isBlank() -> "Teste d’abord la connexion pour charger la liste"
                else -> "Teste la connexion pour voir les autres modèles"
            }
        }
        fun renderTip() {
            tip.text = when (config.provider) {
                "lmstudio" -> "LM Studio : onglet Developer › Start Server, active « Serve on Local Network », charge un modèle, " +
                    "puis remplace l’IP par celle de ton PC (même Wi-Fi). Aucune clé n’est nécessaire et rien ne sort de chez toi."
                "ollama" -> "Ollama : lance-le avec OLLAMA_HOST=0.0.0.0 pour qu’il soit joignable depuis le téléphone, puis mets l’IP de ton PC."
                "deepseek" -> "DeepSeek : clé sur platform.deepseek.com. À ma connaissance, son API n’accepte pas les images."
                "claude" -> "Claude : clé sur console.anthropic.com (point d’accès compatible OpenAI)."
                "custom" -> "Tout service compatible OpenAI : indique l’URL qui se termine par /v1."
                else -> "Mets ta clé puis « Tester la connexion » : la liste des modèles de ton fournisseur s’affiche."
            }
        }
        fun renderProviders() {
            providers.removeAllViews()
            AI_PROVIDERS.forEach { provider ->
                providers.addView(chip(provider.name, config.provider == provider.id) {
                    if (config.provider == provider.id) return@chip
                    config = config.copy(provider = provider.id, url = provider.url.ifBlank { url.text.toString() })
                    url.setText(config.url)
                    // Nouveau fournisseur : l’ancienne liste et l’ancien modèle ne valent plus.
                    chosen = provider.model
                    available = emptyList()
                    showKeyResult(connection, null)
                    renderProviders()
                    renderTip()
                    renderPicker()
                })
            }
        }
        renderProviders()
        renderTip()
        box.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(providers) })
        box.addView(tip)
        box.addView(url)
        box.addView(label("2 · Clé API", 13, muted, true).apply { setPadding(dp(2), dp(10), 0, dp(2)) })
        box.addView(key)
        box.addView(label("Facultative pour LM Studio et Ollama.", 12, muted).apply { setPadding(dp(4), 0, 0, dp(4)) })

        fun current() = config.copy(url = url.text.toString().trim(), model = chosen.trim(), key = key.text.toString().trim())
        fun pick(id: String) {
            chosen = id
            config = current(); library.ai = config
            renderPicker()
            notice("Modèle choisi : $id")
        }
        fun manualEntry() = ask("Nom du modèle", "ex. deepseek-chat", 120) { pick(it) }
        fun openModels() {
            if (available.isEmpty()) {
                confirmSheet(Glyph.SPARK, "Aucune liste pour l’instant",
                    "Appuie sur « Tester la connexion » : DigTube vérifie ta clé et récupère les modèles de ton fournisseur. " +
                        "Tu peux aussi saisir le nom à la main.", "Saisir à la main", cancel = "Fermer") { manualEntry() }
                return
            }
            choiceSheet("Choisir un modèle", "${config.providerName} · ${available.size} modèle${if (available.size > 1) "s" else ""}",
                available, chosen, "Filtrer (ex. chat, mini, vision…)", ::pick, "Saisir un autre nom" to { manualEntry() })
        }

        box.addView(button("Tester la connexion", true, Glyph.SPARK) {
            val probe = current()
            if (!probe.url.startsWith("http")) {
                showKeyResult(connection, KeyResult(false, "Indique une URL qui commence par http:// ou https://.", null)); return@button
            }
            connection.removeAllViews()
            connection.addView(funLoader(listOf("On frappe à la porte de ${probe.url.substringAfter("://").substringBefore('/')}…",
                "On vérifie ta clé…", "On récupère la liste des modèles…"), compact = true))
            Thread {
                val outcome = runCatching { AiClient(probe).models() }
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    outcome.onSuccess { list ->
                        available = list
                        config = current(); library.ai = config
                        if (list.isEmpty()) {
                            showKeyResult(connection, KeyResult(true, "Connexion réussie, mais le fournisseur ne liste aucun modèle.",
                                "Saisis le nom du modèle à la main."))
                        } else {
                            showKeyResult(connection, KeyResult(true, "Connexion réussie · ${list.size} modèle${if (list.size > 1) "s" else ""}",
                                if (chosen in list) "Modèle actuel : $chosen" else "Choisis maintenant ton modèle dans la liste."))
                            if (chosen !in list) { chosen = ""; openModels() }
                        }
                        renderPicker()
                    }.onFailure {
                        showKeyResult(connection, KeyResult(false, (it as? AiFailure)?.message ?: "Connexion impossible.",
                            (it as? AiFailure)?.detail ?: "${it.javaClass.simpleName}: ${it.message}"))
                    }
                }
            }.start()
        }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(8), 0, dp(2)) })
        box.addView(connection)

        box.addView(label("3 · Modèle", 13, muted, true).apply { setPadding(dp(2), dp(12), 0, dp(2)) })
        box.addView(row().apply {
            background = fieldBackground(16)
            setPadding(dp(16), dp(10), dp(14), dp(10))
            minimumHeight = dp(56)
            isFocusable = true
            isClickable = true
            contentDescription = "Choisir le modèle"
            val texts = column()
            texts.addView(pickerValue.apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE })
            texts.addView(pickerHint)
            addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            addView(icon(Glyph.CHEVRON, accent).apply { rotation = 90f }, LinearLayout.LayoutParams(dp(20), dp(20)))
            setOnClickListener { openModels() }
        }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(4), 0, dp(6)) })
        renderPicker()

        box.addView(settingSwitch("Vision : joindre une photo ou une image à analyser", config.vision) {
            config = current().copy(vision = it); library.ai = config
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        box.addView(label("Le modèle doit accepter les images (ex. gpt-4o-mini, Gemini, Claude, Pixtral, ou Gemma 3 / Qwen2.5-VL dans LM Studio).",
            12, muted).apply { setPadding(dp(4), 0, dp(4), dp(4)) })
        box.addView(settingSwitch("Envoyer mes goûts et mes abonnements", config.sharePreferences) {
            config = current().copy(sharePreferences = it); library.ai = config
        })
        box.addView(settingSwitch("Envoyer mon historique de visionnage", config.history) {
            config = current().copy(history = it); library.ai = config
        })

        val result = column()
        val actions = row()
        fun pair(first: View, second: View) {
            actions.addView(first, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, dp(4), dp(4), dp(4)) })
            actions.addView(second, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(4), dp(4), 0, dp(4)) })
        }
        val save = button("Enregistrer", true, Glyph.CHECK) {
            config = current(); library.ai = config
            notice(when {
                config.model.isBlank() -> "Réglages enregistrés. Choisis encore un modèle."
                config.ready -> "Assistant enregistré."
                else -> "Réglages enregistrés. Active l’assistant pour l’utiliser."
            })
        }
        // Essai réel : un petit message envoyé au modèle choisi, pour vérifier qu’il répond.
        val tryModel = button("Essayer", glyph = Glyph.PLAY) {
            val probe = current()
            if (!probe.url.startsWith("http") || probe.model.isBlank()) {
                showKeyResult(result, KeyResult(false, "Teste la connexion puis choisis un modèle.", null)); return@button
            }
            result.removeAllViews()
            result.addView(funLoader(listOf("On dit bonjour à ${probe.model}…", "Le modèle réfléchit…"), compact = true))
            Thread {
                val started = System.currentTimeMillis()
                val outcome = runCatching { AiClient(probe).chat("Tu réponds en un mot.", "Réponds simplement : OK", maxTokens = 20) }
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    showKeyResult(result, outcome.fold(
                        { KeyResult(true, "Le modèle répond (${(System.currentTimeMillis() - started) / 100 / 10.0} s).", it.trim().take(120)) },
                        { KeyResult(false, (it as? AiFailure)?.message ?: "Échec de l’essai.",
                            (it as? AiFailure)?.detail ?: "${it.javaClass.simpleName}: ${it.message}") }))
                }
            }.start()
        }
        pair(save, tryModel)
        box.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        box.addView(result)
        box.addView(label("DigTube transmet ta demande, les cinq dernières questions de cette discussion et l’image jointe au fournisseur choisi. " +
            "Les requêtes générées sont recherchées sur YouTube. Le fournisseur reçoit les métadonnées publiques des résultats pour les classer. " +
            "Les J’aime, les « Pas pour moi » et les abonnements sont transmis si tu actives le partage des goûts. " +
            "Le partage des visionnages et de leur fréquence dépend du réglage d’historique. La clé de connexion n’est jamais exportée. " +
            "Les adresses http:// permettent de joindre un serveur local.", 12, muted).apply { setPadding(dp(4), dp(10), dp(4), 0) })
    }

    private fun choiceBackground(selected: Boolean) = GradientDrawable().apply {
        setColor(if (selected) accentSurface else surface)
        cornerRadius = dp(18).toFloat()
        setStroke(dp(if (selected) 2 else 1), if (selected) accent else line)
    }

    /** Carte en relief avec la même scène dans les deux palettes. */
    private fun themeSample(mode: Int) = object : View(this@MainActivity) {
        private val ink = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private val landscape = requireNotNull(context.getDrawable(R.drawable.short_framing)).apply {
            setBounds(7, -15, 81, 84)
        }
        private val cover = android.graphics.Path().apply {
            addRoundRect(7f, 7f, 81f, 63f, 8f, 8f, android.graphics.Path.Direction.CW)
        }
        private val split = android.graphics.Path().apply {
            moveTo(54f, 0f)
            lineTo(88f, 0f)
            lineTo(88f, 90f)
            lineTo(34f, 90f)
            close()
        }
        private fun shade(top: Int, bottom: Int) = android.graphics.LinearGradient(
            20f, 0f, 68f, 90f, top, bottom, android.graphics.Shader.TileMode.CLAMP
        )
        private val lightFace = shade(Color.WHITE, 0xffecebf7.toInt())
        private val darkFace = shade(0xff39364d.toInt(), 0xff151321.toInt())
        private val rim = shade(0x99ffffff.toInt(), 0x210f0827)

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            background = rounded(if (mode == 2) 0xff100f19.toInt() else 0xffcac7db.toInt(), 12)
            clipToOutline = true
            elevation = dp(4).toFloat()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = resolveSize(dp(88), widthMeasureSpec)
            setMeasuredDimension(w, resolveSize(w * 90 / 88, heightMeasureSpec))
        }

        override fun onDraw(canvas: android.graphics.Canvas) {
            canvas.scale(width / 88f, height / 90f)
            fun palette(dark: Boolean) {
                ink.color = if (dark) 0xff100f19.toInt() else 0xffcac7db.toInt()
                canvas.drawPaint(ink)
                ink.shader = if (dark) darkFace else lightFace
                canvas.drawRoundRect(0f, 0f, 88f, 87f, 12f, 12f, ink)
                ink.shader = null
                ink.color = if (dark) 0xfff0effb.toInt() else 0xff302d46.toInt()
                canvas.drawRoundRect(9f, 69f, 75f, 73f, 2f, 2f, ink)
                ink.color = if (dark) 0xff8e89a6.toInt() else 0xffaaa6c1.toInt()
                canvas.drawRoundRect(9f, 77f, 53f, 80f, 1.5f, 1.5f, ink)
            }
            palette(mode == 2)
            if (mode == 0) {
                canvas.save()
                canvas.clipPath(split)
                palette(true)
                canvas.restore()
            }
            canvas.save()
            canvas.clipPath(cover)
            landscape.draw(canvas)
            canvas.restore()
            ink.style = android.graphics.Paint.Style.STROKE
            ink.strokeWidth = 1f
            ink.shader = rim
            canvas.drawRoundRect(.5f, .5f, 87.5f, 86.5f, 12f, 12f, ink)
            ink.shader = null
            ink.style = android.graphics.Paint.Style.FILL
        }
    }

    private fun appearanceControls(box: LinearLayout) {
        val choices = row().apply { setPadding(0, dp(4), 0, dp(4)); gravity = Gravity.TOP }
        listOf("Auto", "Clair", "Sombre").forEachIndexed { mode, name ->
            val selected = library.appearance == mode
            val tile = column().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(8), dp(10), dp(8), dp(10))
                background = choiceBackground(selected)
                isFocusable = true
                contentDescription = if (mode == 0) "Thème automatique du téléphone" else "Thème $name"
                setOnClickListener {
                    if (library.appearance == mode) return@setOnClickListener
                    library.appearance = mode
                    reopenAppearance = true
                    recreate()
                }
            }
            tile.addView(themeSample(mode), LinearLayout.LayoutParams(-2, -2))
            tile.isSelected = selected
            tile.addView(label(name, 16, if (selected) accent else textColor, true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(8), 0, 0)
            })
            choices.addView(tile, LinearLayout.LayoutParams(0, -1, 1f).apply { setMargins(dp(3), 0, dp(3), 0) })
        }
        box.addView(choices, LinearLayout.LayoutParams(-1, -2))
        box.addView(label("En mode Auto, DigTube suit le thème du téléphone.", 13, muted).apply { setPadding(dp(4), dp(4), dp(4), 0) })
        box.addView(label("Affichage", 16, textColor, true).apply { setPadding(0, dp(20), 0, dp(4)) })
        box.addView(settingSwitch("Vidéos en pleine largeur", library.wideVideos) { library.wideVideos = it })
        box.addView(label("Les vidéos du fil occupent toute la largeur, avec des coins droits.", 13, muted))
        box.addView(label("Animations", 16, textColor, true).apply { setPadding(0, dp(20), 0, dp(4)) })
        box.addView(settingSwitch("Forcer les animations", library.forceAnimations) {
            library.forceAnimations = it
            applyAnimationChoice()
        })
        box.addView(label("Garde les animations dans DigTube même si Android les désactive.", 13, muted))
        box.addView(settingSwitch("Réduire les animations", library.reduceMotion) { library.reduceMotion = it })
        box.addView(label("Limite les mouvements des menus, des cartes et des transitions.", 13, muted))
    }

    /** Fond de l’application : en sombre, deux halos (violet en haut, framboise en bas) comme sur les visuels. */
    private fun backdrop(): android.graphics.drawable.Drawable {
        if (!night) return android.graphics.drawable.ColorDrawable(ground)
        fun halo(color: Int, x: Float, y: Float) = GradientDrawable().apply {
            gradientType = GradientDrawable.RADIAL_GRADIENT
            colors = intArrayOf((color and 0xFFFFFF) or 0x55000000, (color and 0xFFFFFF) or 0x18000000, Color.TRANSPARENT)
            gradientRadius = dp(380).toFloat()
            setGradientCenter(x, y)
        }
        return android.graphics.drawable.LayerDrawable(arrayOf(android.graphics.drawable.ColorDrawable(ground),
            halo(getColor(R.color.glow_top), 0f, .08f), halo(getColor(R.color.glow_bottom), 1f, 1f)))
    }

    private fun tuningControls(box: LinearLayout) {
        var tuning = library.tuning
        fun save(next: Tuning) { tuning = next; library.tuning = next }
        fun slider(title: String, help: String, value: Int, apply: (Int) -> Tuning) {
            val head = row().apply { setPadding(0, dp(12), 0, 0) }
            head.addView(label(title, 16, textColor, true), LinearLayout.LayoutParams(0, -2, 1f))
            val amount = label(level(value), 13, accent, true)
            head.addView(amount)
            box.addView(head)
            box.addView(label(help, 12, muted))
            box.addView(android.widget.SeekBar(this).apply {
                max = 100
                progress = value
                contentDescription = title
                progressTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.slider))
                thumbTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.slider))
                setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: android.widget.SeekBar, progress: Int, fromUser: Boolean) {
                        amount.text = level(progress)
                    }
                    override fun onStartTrackingTouch(bar: android.widget.SeekBar) = Unit
                    override fun onStopTrackingTouch(bar: android.widget.SeekBar) { save(apply(bar.progress)) }
                })
            }, LinearLayout.LayoutParams(-1, dp(40)))
        }
        slider("Chaînes que j’aime", "Met en avant les chaînes marquées d’un ♥.", tuning.channelLikes) { tuning.copy(channelLikes = it) }
        slider("Vidéos que j’aime", "Favorise les chaînes dont tu as aimé des vidéos.", tuning.videoLikes) { tuning.copy(videoLikes = it) }
        slider("Chaînes suivies", "Poids des chaînes ajoutées à Mes chaînes.", tuning.follows) { tuning.copy(follows = it) }
        slider("Sujets", "Rapproche les titres des mots qui reviennent dans tes J’aime.", tuning.keywords) { tuning.copy(keywords = it) }
        slider("Nouveauté", "Fait remonter les vidéos récentes.", tuning.freshness) { tuning.copy(freshness = it) }
        slider("Historique de visionnage", "Favorise les chaînes que tu regardes souvent et les sujets des vidéos vues ; " +
            "les vidéos déjà vues laissent un peu la place aux nouveautés.", tuning.history) { tuning.copy(history = it) }
        slider("Pas pour moi 👎", "Réduit les recommandations de vidéos aux titres proches de celles que tu as écartées.", tuning.dislikes) { tuning.copy(dislikes = it) }
        slider("Vidéos liées", "Vidéos que YouTube associe à celles que tu aimes ou regardes (lues sur youtube.com). 0 = désactivé.",
            tuning.related) {
            relatedCache = null
            tuning.copy(related = it)
        }
        slider("Filtre des chaînes inconnues", "Écarte les vidéos de chaînes que tu ne suis pas quand leur sujet ne " +
            "correspond pas à tes centres d’intérêt (J’aime, historique). Plus c’est haut, plus c’est strict. 0 = aucun filtre.",
            tuning.relevance) {
            relatedCache = null
            discoveryCache = null
            tuning.copy(relevance = it)
        }
        slider("Découverte", "Part visée de nouvelles chaînes dans le fil et les Shorts Pour toi, selon les contenus disponibles.", tuning.discovery) {
            discoveryCache = null
            shortSession = null
            shortsTabResume = -1
            tuning.copy(discovery = it)
        }
        box.addView(label("Mémoire des J’aime", 16, textColor, true).apply { setPadding(0, dp(14), 0, 0) })
        box.addView(label("Au-delà de cette durée, un J’aime compte deux fois moins.", 12, muted))
        val memory = row().apply { setPadding(0, dp(6), 0, 0) }
        fun renderMemory() {
            memory.removeAllViews()
            Tuning.MEMORY_CHOICES.forEach { days ->
                val name = when (days) { 0 -> "Illimitée"; 7 -> "1 sem."; 30 -> "1 mois"; 90 -> "3 mois"; else -> "1 an" }
                memory.addView(chip(name, tuning.memoryDays == days) { save(tuning.copy(memoryDays = days)); renderMemory() })
            }
        }
        renderMemory()
        box.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(memory) })
        box.addView(label("Sur ton accueil", 18, textColor, true).apply { setPadding(0, dp(20), 0, dp(6)) })
        fun toggle(title: String, value: Boolean, apply: (Boolean) -> Tuning) {
            box.addView(settingSwitch(title, value) { save(apply(it)) })
        }
        toggle("Masquer les vidéos déjà aimées", tuning.hideLiked) { tuning.copy(hideLiked = it) }
        toggle("Afficher les Shorts dans l’accueil", tuning.shortsInHome) { tuning.copy(shortsInHome = it) }
        toggle("Lire les aperçus vidéo dans l’accueil", tuning.inlinePreviews) { tuning.copy(inlinePreviews = it) }
        toggle("Afficher mes chaînes en haut de l’accueil", library.homeChannels) { library.homeChannels = it; tuning }
        // Durée max d’un Short : de 0 (désactivé, seulement ce que YouTube signale) à 3 min, par pas de 15 s.
        fun shortLabel(seconds: Int) = when {
            seconds == 0 -> "Désactivé"
            seconds < 60 -> "$seconds s"
            seconds % 60 == 0 -> "${seconds / 60} min"
            else -> "${seconds / 60} min ${seconds % 60}"
        }
        val shortHead = row().apply { setPadding(0, dp(12), 0, 0) }
        shortHead.addView(label("Durée maximale d’un Short", 16, textColor, true), LinearLayout.LayoutParams(0, -2, 1f))
        val shortAmount = label(shortLabel(library.shortMaxSeconds), 13, accent, true)
        shortHead.addView(shortAmount)
        box.addView(shortHead)
        box.addView(label("Les vidéos de l’accueil plus courtes que ça (ou marquées #shorts) rejoignent les Shorts.", 12, muted))
        box.addView(android.widget.SeekBar(this).apply {
            max = 12
            progress = library.shortMaxSeconds / 15
            contentDescription = "Durée maximale d’un Short"
            progressTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.slider))
            thumbTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.slider))
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: android.widget.SeekBar, progress: Int, fromUser: Boolean) {
                    shortAmount.text = shortLabel(progress * 15)
                }
                override fun onStartTrackingTouch(bar: android.widget.SeekBar) = Unit
                override fun onStopTrackingTouch(bar: android.widget.SeekBar) { library.shortMaxSeconds = bar.progress * 15 }
            })
        }, LinearLayout.LayoutParams(-1, dp(40)))
        val interests = library.recommender().topInterests(6)
        if (interests.isNotEmpty()) {
            box.addView(label("Tes sujets du moment : " + interests.joinToString(", "), 13, muted).apply { setPadding(0, dp(8), 0, 0) })
        }
        val hidden = library.hiddenChannels()
        if (hidden.isNotEmpty()) box.addView(button("Chaînes masquées · ${hidden.size}", glyph = Glyph.CLOSE) {
            optionSheet("Rétablir une chaîne masquée", hidden.map { channel ->
                Triple(Glyph.REFRESH, channel.name.ifBlank { channel.id }) {
                    unhideChannel(channel)
                    show(Screen.SETTINGS, readingOrigin?.scrollY ?: 0)
                }
            })
        })
        box.addView(button("Valeurs par défaut", glyph = Glyph.HISTORY) { library.tuning = Tuning(); discoveryCache = null; show(Screen.SETTINGS, readingOrigin?.scrollY ?: 0) })
    }

    /**
     * SponsorBlock dans le lecteur direct : une fois la durée connue, et seulement pour les vidéos assez longues
     * (réglage, 15 min par défaut), les passages sponsorisés sont demandés puis sautés quand la lecture y entre.
     * Une pastille « Revenir » permet de revoir le passage ; un saut volontaire dans un passage est respecté.
     */
    private fun sponsorBlock(player: DirectPlayer, video: Video) {
        if (!library.sponsorBlock || video.explicitShort || !YouTubeLinks.isVideoId(video.id)) return
        var segments: List<SkipSegment>? = null
        var requested = false
        var previous = -10.0
        var startedAt = 0.0
        var waits = 0
        val ignored = HashSet<SkipSegment>()
        val check = object : Runnable {
            override fun run() {
                if (direct !== player) return
                val duration = player.duration
                // Direct (durée inconnue) : on abandonne au bout d’une minute au lieu de tourner toute la lecture.
                if (!requested && duration <= 0 && ++waits > 240) return
                if (!requested && duration > 0) {
                    requested = true
                    startedAt = player.position
                    if (duration < library.sponsorMinMinutes * 60.0) return
                    netPool.execute {
                        val found = runCatching { SponsorBlock.fetch(video.id) }.getOrDefault(emptyList())
                        runOnUiThread {
                            if (isDestroyed || direct !== player) return@runOnUiThread
                            val usable = SponsorBlock.usable(found, duration)
                            segments = usable
                            // Réponse lente : un passage commencé depuis le début de la lecture reste à sauter.
                            previous = minOf(previous, startedAt)
                            directControls?.skipSegments = usable
                        }
                    }
                }
                val list = segments
                if (list != null && list.isEmpty()) return
                val position = player.position
                if (list != null && player.wantsToPlay) {
                    SponsorBlock.toSkip(list, previous, position, ignored)?.let { segment ->
                        player.seekTo(segment.end)
                        previous = segment.end
                        sponsorSkipped(player, segment, ignored)
                        frame.postDelayed(this, 250)
                        return
                    }
                }
                previous = position
                frame.postDelayed(this, 250)
            }
        }
        frame.post(check)
    }

    /** Lecteur direct : la mention de promotion rémunérée s’affiche au début, comme sur YouTube (lue avec la vidéo). */
    private fun showPaidPromotion(player: DirectPlayer, video: Video) {
        val check = object : Runnable {
            var tries = 0
            override fun run() {
                if (direct !== player) return
                if (player.duration <= 0) { if (++tries < 60) frame.postDelayed(this, 250); return }
                val overlay = PaidPromotions.get(video.id) ?: return
                if (player.position < 15) paidBadge(player.view, overlay, small = false)
            }
        }
        frame.post(check)
    }

    /** Bandeau « Inclut une promotion rémunérée » en haut à gauche, retiré en fondu après la durée indiquée par YouTube. */
    private fun paidBadge(host: FrameLayout, overlay: PaidOverlay, small: Boolean) {
        host.findViewWithTag<View>(PAID_BADGE)?.let(host::removeView)
        val badge = row().apply {
            tag = PAID_BADGE
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply { setColor(0xCC0B0C12.toInt()); cornerRadius = dp(12).toFloat() }
            setPadding(dp(if (small) 8 else 10), dp(if (small) 4 else 6), dp(if (small) 10 else 12), dp(if (small) 4 else 6))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = overlay.text
            // Liseré au dégradé de la marque, à la place du trait bleu de YouTube.
            addView(View(context).apply {
                background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(accent, accentEnd)).apply {
                    cornerRadius = dp(PILL).toFloat()
                }
            }, LinearLayout.LayoutParams(dp(3), dp(if (small) 14 else 18)).apply { marginEnd = dp(8) })
            addView(label(overlay.text, if (small) 12 else 14, Color.WHITE, true).apply { maxLines = 1 })
        }
        host.addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
            val margin = dp(if (small) 8 else 12)
            setMargins(margin, margin, margin, 0)
        })
        badge.alpha = 0f
        badge.animate().alpha(1f).setDuration(180).start()
        badge.postDelayed({
            badge.animate().alpha(0f).setDuration(300).withEndAction { (badge.parent as? android.view.ViewGroup)?.removeView(badge) }.start()
        }, overlay.durationMs)
    }

    private fun sponsorSkipped(player: DirectPlayer, segment: SkipSegment, ignored: MutableSet<SkipSegment>) {
        val host = player.view
        host.findViewWithTag<View>(SPONSOR_PILL)?.let(host::removeView)
        val seconds = (segment.end - segment.start).toLong()
        val pill = label("Sponsor passé (${durationLabel(seconds)}) · Revenir", 13, Color.WHITE, true).apply {
            tag = SPONSOR_PILL
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(fillStart, fillEnd)).apply {
                cornerRadius = dp(18).toFloat()
            }
            setPadding(dp(14), dp(8), dp(14), dp(8))
            elevation = dp(4).toFloat()
            isFocusable = true
            contentDescription = "Passage sponsorisé passé. Revenir au passage"
            setOnClickListener {
                ignored += segment
                player.seekTo(segment.start)
                host.removeView(this)
            }
        }
        host.addView(pill, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
            setMargins(dp(12), 0, 0, dp(52))
        })
        pill.postDelayed({
            pill.animate().alpha(0f).setDuration(250).withEndAction { (pill.parent as? android.view.ViewGroup)?.removeView(pill) }.start()
        }, 5_000)
    }

    private fun shortFramingControls(box: LinearLayout) {
        box.addView(label("Cadrage des Shorts", 16, textColor, true))
        val choices = row().apply { gravity = Gravity.TOP }
        val tiles = listOf(false, true).associateWith { fill ->
            val name = if (fill) "Remplir l’écran" else "Vidéo entière"
            val hint = if (fill) "Les bords peuvent être coupés" else "Image centrée, sans recadrage"
            val tile = column().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(6), dp(12), dp(6), dp(12))
                isFocusable = true
                contentDescription = "$name. $hint"
            }
            val preview = FrameLayout(this)
            preview.addView(ImageView(this).apply {
                background = rounded(Color.BLACK, 12)
                clipToOutline = true
                scaleType = if (fill) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER
                setImageResource(R.drawable.short_framing)
            }, FrameLayout.LayoutParams(dp(60), dp(120), Gravity.CENTER))
            val check = icon(Glyph.CHECK, accent)
            preview.addView(check, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.TOP or Gravity.END))
            tile.addView(preview, LinearLayout.LayoutParams(-1, dp(120)))
            val title = label(name, 14, textColor, true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(8), 0, dp(3))
            }
            tile.addView(title)
            tile.addView(label(hint, 12, muted).apply { gravity = Gravity.CENTER })
            choices.addView(tile, LinearLayout.LayoutParams(0, -1, 1f).apply { setMargins(dp(3), 0, dp(3), 0) })
            tile to { selected: Boolean ->
                tile.isSelected = selected
                tile.background = choiceBackground(selected)
                check.visibility = if (selected) View.VISIBLE else View.INVISIBLE
                title.setTextColor(if (selected) accent else textColor)
            }
        }
        fun select(fill: Boolean) {
            tiles.forEach { (mode, choice) -> choice.second(fill == mode) }
        }
        tiles.forEach { (fill, choice) ->
            choice.first.setOnClickListener {
                if (library.shortsFillHeight == fill) return@setOnClickListener
                library.shortsFillHeight = fill
                select(fill)
            }
        }
        select(library.shortsFillHeight)
        box.addView(choices, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        box.addView(label("La lecture directe conserve les proportions dans les deux modes. Le lecteur YouTube intégré gère son propre cadrage.",
            12, muted).apply { setPadding(dp(4), dp(8), dp(4), dp(12)) })
    }

    private fun playbackControls(box: LinearLayout) {
        shortFramingControls(box)
        box.addView(settingSwitch("Lecture directe des fichiers vidéo (expérimental)", library.directPlayback) {
            library.directPlayback = it
            show(Screen.SETTINGS, readingOrigin?.scrollY ?: 0)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        box.addView(label("DigTube récupère lui-même les flux audio et vidéo (bibliothèque libre NewPipeExtractor) et les lit avec " +
            "son propre lecteur : choix de la qualité, picture-in-picture plus fiable, pas de publicité. Si YouTube refuse, l’appli " +
            "revient automatiquement au lecteur intégré.", 12, muted).apply { setPadding(dp(4), 0, dp(4), dp(4)) })
        box.addView(label("⚠️ Cette méthode contourne le lecteur officiel : elle est contraire aux conditions d’utilisation de " +
            "YouTube, peut cesser de fonctionner du jour au lendemain, et YouTube peut limiter temporairement ton adresse IP.", 12, heart)
            .apply { setPadding(dp(4), dp(2), dp(4), dp(6)) })
        if (library.directPlayback) {
            box.addView(label("Qualité maximale", 13, muted, true).apply { setPadding(dp(2), dp(8), 0, dp(2)) })
            val chips = row()
            fun renderChips() {
                chips.removeAllViews()
                listOf(360, 480, 720, 1080, 1440, 2160).forEach { height ->
                    chips.addView(chip(if (height == 2160) "4K" else "${height}p", library.directQuality == height) {
                        library.directQuality = height
                        renderChips()
                    })
                }
            }
            renderChips()
            box.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
            box.addView(label("Au-delà de 720p, la consommation de données et de batterie augmente nettement.", 12, muted)
                .apply { setPadding(dp(4), dp(2), dp(4), dp(4)) })
            box.addView(settingSwitch("Passer les passages sponsorisés (SponsorBlock)", library.sponsorBlock) {
                library.sponsorBlock = it
                show(Screen.SETTINGS, readingOrigin?.scrollY ?: 0)
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
            if (library.sponsorBlock) {
                box.addView(label("Pour les vidéos d’au moins", 13, muted, true).apply { setPadding(dp(2), dp(4), 0, dp(2)) })
                val minutes = row()
                fun renderMinutes() {
                    minutes.removeAllViews()
                    listOf(0, 5, 10, 15, 20, 30, 45).forEach { value ->
                        minutes.addView(chip(if (value == 0) "Toutes" else "$value min", library.sponsorMinMinutes == value) {
                            library.sponsorMinMinutes = value
                            renderMinutes()
                        })
                    }
                }
                renderMinutes()
                box.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(minutes) })
            }
            box.addView(label("Les passages sponsorisés signalés par la communauté SponsorBlock (sponsor.ajay.app, données sous " +
                "licence CC BY-NC-SA 4.0) sont sautés automatiquement et marqués en vert sur la barre de lecture ; « Revenir » " +
                "permet de les revoir. Seul un fragment anonymisé de l’identifiant de la vidéo est envoyé. Une vidéo que personne " +
                "n’a encore signalée n’a aucun passage marqué.", 12, muted).apply { setPadding(dp(4), dp(2), dp(4), dp(4)) })
        }
        box.addView(settingSwitch("Picture-in-picture en quittant l’appli", library.pictureInPicture) {
            library.pictureInPicture = it
            updatePictureInPicture()
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        box.addView(label("Pendant la lecture d’une vidéo, revenir à l’écran d’accueil du téléphone la garde dans une petite fenêtre " +
            "déplaçable. Cette option fonctionne avec les deux lecteurs.", 12, muted)
            .apply { setPadding(dp(4), 0, dp(4), dp(4)) })
        // Dossier des captures d’image (bouton appareil photo du lecteur et des Shorts).
        box.addView(label("Dossier des captures", 16, textColor, true).apply { setPadding(0, dp(14), 0, dp(4)) })
        val folderChips = row()
        val current = label("", 12, muted).apply { setPadding(dp(4), dp(4), dp(4), dp(4)) }
        fun renderFolders() {
            folderChips.removeAllViews()
            val folder = library.captureFolder
            listOf("Pictures/DigTube" to "Images/DigTube", "DCIM/DigTube" to "Appareil photo (DCIM)",
                "Pictures/Screenshots" to "Captures d’écran").forEach { (path, name) ->
                folderChips.addView(chip(name, folder == path) { library.captureFolder = path; renderFolders() })
            }
            folderChips.addView(chip(if (folder.startsWith("tree:")) "📁 ${captureFolderName()}" else "Autre dossier…", folder.startsWith("tree:")) {
                captureFolderRefresh = ::renderFolders
                runCatching { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), CAPTURE_FOLDER) }
                    .onFailure { notice("Le sélecteur de dossiers n’est pas disponible.") }
            }.apply {
                // Un dossier déjà choisi se rechoisit d’un nouvel appui.
                if (folder.startsWith("tree:")) setOnClickListener {
                    captureFolderRefresh = ::renderFolders
                    runCatching { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), CAPTURE_FOLDER) }
                }
            })
            current.text = "Les captures vont dans : ${captureFolderName()}"
        }
        renderFolders()
        box.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(folderChips) })
        box.addView(current)
    }

    private fun level(value: Int) = when {
        value == 0 -> "Ignoré"
        value < 35 -> "Faible"
        value < 70 -> "Moyen"
        else -> "Fort"
    } + " · $value"

    // ---------- Historique des J’aime

    private var historyFilter = 0
    private var historyTab = 0
    private var watchFilter = 0
    private var watchSort = 0
    private var watchFrom: java.time.LocalDate? = null
    private var watchTo: java.time.LocalDate? = null
    /** Ajoute les lignes par lots, sans reconstruire les précédentes ni perdre les en-têtes de date. */
    private fun historyPages(size: Int, append: (LinearLayout, Int, Int) -> Unit) {
        val list = column()
        body.addView(list)
        val more = button("Afficher plus", glyph = Glyph.PLUS) {}
        body.addView(more)
        var count = 0
        fun load() {
            if (count >= size || screen != Screen.HISTORY) return
            val end = minOf(size, count + 16)
            append(list, count, end)
            count = end
            if (end == size) {
                more.visibility = View.GONE
                onNearBottom = null
            } else {
                more.text = "Afficher plus (${size - end})"
                onNearBottom = ::load
            }
        }
        more.setOnClickListener { load() }
        do { load() } while (count < size && count < restoreScrollY / dp(64))
    }

    /** Ouvre l’historique sur un onglet : 0 = visionnés, 1 = J’aime, 2 = activité. */
    private fun openHistory(tab: Int, back: Screen = Screen.LIBRARY) {
        historyTab = tab
        historyBack = back
        show(Screen.HISTORY)
    }

    private fun history() {
        val watched = library.watchIndex()
        segmented(listOf("Visionnés · ${watched.size}", "J’aime · ${library.liked().size + library.likedChannels().size}",
            "Activité"), historyTab) { historyTab = it; show(Screen.HISTORY) }
        when (historyTab) {
            0 -> watchHistory(watched)
            1 -> likesHistory()
            else -> activityHistory()
        }
    }

    /** Sélecteur en gélules de largeur égale, la gélule active en dégradé. */
    private fun segmented(names: List<String>, selected: Int, minTouchHeight: Int = 40, choose: (Int) -> Unit) {
        val bar = row().apply { background = rounded(surface, PILL); setPadding(dp(4), dp(4), dp(4), dp(4)) }
        names.forEachIndexed { index, name ->
            val active = index == selected
            bar.addView(label(name, 13, if (active) onAccent else textColor, true).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                minHeight = dp(minTouchHeight)
                setPadding(dp(6), 0, dp(6), 0)
                background = if (active) GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(fillStart, fillEnd))
                    .apply { cornerRadius = dp(PILL).toFloat() } else ripple(Color.TRANSPARENT, PILL)
                isFocusable = true
                isSelected = active
                setOnClickListener { if (!active) choose(index) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        body.addView(bar, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(6), 0, dp(8)) })
    }

    private fun chipRow(vararg chips: View): View {
        val line = row().apply { setPadding(0, dp(2), 0, dp(2)) }
        chips.forEach { line.addView(it) }
        return android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(line) }
    }

    private fun watchHistory(all: List<WatchSummary>) {
        if (all.isEmpty()) {
            empty(body, Glyph.PLAY, "Les vidéos et Shorts que tu regardes apparaîtront ici, uniquement sur ce téléphone.")
            return
        }
        val zone = java.time.ZoneId.systemDefault()
        fun dayOf(at: Long) = java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
        val shortCount = all.count(WatchSummary::short)
        body.addView(chipRow(
            chip("Tout · ${all.size}", watchFilter == 0) { watchFilter = 0; show(Screen.HISTORY) },
            chip("Vidéos · ${all.size - shortCount}", watchFilter == 1) { watchFilter = 1; show(Screen.HISTORY) },
            chip("Shorts · $shortCount", watchFilter == 2) { watchFilter = 2; show(Screen.HISTORY) }
        ))
        body.addView(chipRow(
            chip("Plus récents", watchSort == 0) { watchSort = 0; show(Screen.HISTORY) },
            chip("Plus anciens", watchSort == 1) { watchSort = 1; show(Screen.HISTORY) },
            chip("Plus regardés", watchSort == 2) { watchSort = 2; show(Screen.HISTORY) }
        ))
        // Plage de dates du dernier visionnage : début et fin facultatifs.
        val format = java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", Locale.FRENCH)
        fun pick(current: java.time.LocalDate?, done: (java.time.LocalDate) -> Unit) {
            val base = current ?: java.time.LocalDate.now(zone)
            android.app.DatePickerDialog(this, { _, year, month, day -> done(java.time.LocalDate.of(year, month + 1, day)) },
                base.year, base.monthValue - 1, base.dayOfMonth).apply {
                datePicker.maxDate = System.currentTimeMillis()
            }.show()
        }
        val range = row().apply { setPadding(0, dp(2), 0, dp(4)) }
        fun rangeButton(text: String, set: Boolean, action: () -> Unit) = label(text, 14, if (set) accent else textColor, true).apply {
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(42)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(12), 0, dp(12), 0)
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x263446a3),
                GradientDrawable().apply { setColor(if (set) accentSurface else surface); cornerRadius = dp(PILL).toFloat()
                    setStroke(dp(1), if (set) accent else line) }, null)
            setCompoundDrawablesRelativeWithIntrinsicBounds(GlyphDrawable(Glyph.HISTORY, if (set) accent else muted, dp(16)), null, null, null)
            compoundDrawablePadding = dp(6)
            isFocusable = true
            setOnClickListener { action() }
        }
        range.addView(rangeButton(watchFrom?.let { "Du ${it.format(format)}" } ?: "Date de début", watchFrom != null) {
            pick(watchFrom) { date -> watchFrom = date; if (watchTo?.isBefore(date) == true) watchTo = date; show(Screen.HISTORY) }
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        range.addView(rangeButton(watchTo?.let { "Au ${it.format(format)}" } ?: "Date de fin", watchTo != null) {
            pick(watchTo ?: watchFrom) { date -> watchTo = date; if (watchFrom?.isAfter(date) == true) watchFrom = date; show(Screen.HISTORY) }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (watchFrom != null || watchTo != null) {
            range.addView(iconButton(Glyph.CLOSE, "Effacer les dates", muted) { watchFrom = null; watchTo = null; show(Screen.HISTORY) },
                LinearLayout.LayoutParams(dp(42), dp(42)))
        }
        body.addView(range)

        val filtered = all.filter { entry ->
            val day = dayOf(entry.at)
            (watchFilter == 0 || (watchFilter == 2) == entry.short) &&
                (watchFrom == null || !day.isBefore(watchFrom)) && (watchTo == null || !day.isAfter(watchTo))
        }.let { list ->
            when (watchSort) {
                1 -> list.sortedBy(WatchSummary::at)
                2 -> list.sortedWith(compareByDescending<WatchSummary> { it.count }.thenByDescending { it.at })
                else -> list.sortedByDescending(WatchSummary::at)
            }
        }
        val plays = filtered.sumOf(WatchSummary::count)
        body.addView(label(when (filtered.size) {
            0 -> "Aucun visionnage pour ces filtres."
            1 -> "1 vidéo · $plays lecture${if (plays > 1) "s" else ""}"
            else -> "${filtered.size} vidéos · $plays lectures"
        }, 13, muted).apply { setPadding(dp(4), dp(6), 0, dp(2)) })

        val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT, Locale.FRENCH)
        var group = ""
        historyPages(filtered.size) { rows, start, end ->
            library.watchPage(filtered.subList(start, end)).forEach { entry ->
                if (watchSort != 2) {
                    val title = historyDay(entry.at)
                    if (title != group) {
                        group = title
                        rows.addView(label(title, 14, muted, true).apply { setPadding(dp(4), dp(14), 0, dp(4)) })
                    }
                }
                val video = (knownVideos.get(entry.video.id) ?: entry.video).let { if (entry.short) it.copy(explicitShort = true) else it }
                val note = buildString {
                    append(if (entry.short) "Short · " else "")
                    append(if (watchSort == 2) historyDay(entry.at).lowercase(Locale.FRENCH) + " à " else "Vu à ")
                    append(time.format(java.util.Date(entry.at)))
                    if (entry.count > 1) append(" · ${entry.count} fois")
                }
                compactRow(rows, video, Screen.HISTORY, showChannel = true, note = note)
                rows.getChildAt(rows.childCount - 1).setOnLongClickListener {
                    confirmSheet(Glyph.HISTORY, "Retirer de l’historique ?", video.title.ifBlank { "Cette vidéo" }, "Retirer") {
                        library.removeWatch(entry.video.id); show(Screen.HISTORY, readingOrigin?.scrollY ?: 0)
                    }
                    true
                }
            }
        }
        gap(body)
        body.addView(label("Astuce : appui long sur une vidéo pour la retirer de l’historique.", 12, muted).apply { setPadding(dp(4), 0, 0, dp(4)) })
        body.addView(button("Effacer l’historique de visionnage", glyph = Glyph.TRASH) {
            confirmSheet(Glyph.TRASH, "Effacer tout l’historique de visionnage ?",
                "Tes J’aime et tes abonnements ne sont pas touchés. Cette action ne peut pas être annulée.", "Effacer", danger = true) {
                library.clearWatched()
                worker.execute { channelIndex.rememberHead(emptyList()) }
                shortExposedThisLaunch.clear()
                shortSession = null; shortsTabResume = -1
                startFeedRotation()
                show(Screen.HISTORY)
            }
        })
    }

    /** Jour lisible : Aujourd’hui, Hier, sinon la date complète. */
    private fun historyDay(at: Long): String {
        val zone = java.time.ZoneId.systemDefault()
        val day = java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
        val today = java.time.LocalDate.now(zone)
        return when (day) {
            today -> "Aujourd’hui"
            today.minusDays(1) -> "Hier"
            else -> day.format(java.time.format.DateTimeFormatter.ofPattern(
                if (day.year == today.year) "EEEE d MMMM" else "EEEE d MMMM yyyy", Locale.FRENCH))
                .replaceFirstChar { it.titlecase(Locale.FRENCH) }
        }
    }

    private fun activityHistory() {
        val entries = library.activity()
        if (entries.isEmpty()) {
            empty(body, Glyph.HISTORY, "Tes prochaines actions (J’aime, abonnements, lectures, exports) apparaîtront ici.")
            return
        }
        var group = ""
        historyPages(entries.size) { rows, start, end ->
            entries.subList(start, end).forEach { entry ->
                val title = historyDay(entry.at)
                if (title != group) {
                    group = title
                    rows.addView(label(title, 14, muted, true).apply { setPadding(dp(4), dp(14), 0, dp(4)) })
                }
                activityRow(rows, entry)
            }
        }

    }

    private fun activityText(kind: String): Pair<Glyph, String> = when (kind) {
        "like" -> Glyph.HEART_FILLED to "Vidéo aimée"
        "unlike" -> Glyph.HEART to "J’aime retiré"
        "like_channel" -> Glyph.HEART_FILLED to "Chaîne aimée"
        "unlike_channel" -> Glyph.HEART to "Chaîne retirée des J’aime"
        "follow" -> Glyph.PLUS to "Chaîne suivie"
        "unfollow" -> Glyph.CLOSE to "Chaîne plus suivie"
        "watch" -> Glyph.PLAY to "Vidéo regardée"
        "watch_short" -> Glyph.SHORTS to "Short regardé"
        "save_short" -> Glyph.CHECK to "Short enregistré"
        "capture" -> Glyph.CAMERA to "Capture d’écran"
        "dislike" -> Glyph.DISLIKE to "Marquée « Pas pour moi »"
        "undislike" -> Glyph.DISLIKE to "Vidéo rétablie"
        "hide_channel" -> Glyph.CLOSE to "Chaîne masquée"
        "export_json", "export_csv" -> Glyph.DOWNLOAD to "Données exportées"
        "import" -> Glyph.UPLOAD to "Sauvegarde importée"
        "clear_watched", "clear_likes" -> Glyph.TRASH to "Historique effacé"
        else -> Glyph.HISTORY to "Action"
    }

    private fun activityRow(parent: LinearLayout, entry: ActivityEntry) {
        val (glyph, action) = activityText(entry.kind)
        val video = YouTubeLinks.isVideoId(entry.target)
        val channel = YouTubeLinks.isChannelId(entry.target)
        val line = row().apply {
            setPadding(dp(4), dp(8), dp(4), dp(8))
            background = ripple(Color.TRANSPARENT, 12)
            if (video || channel) {
                isFocusable = true
                setOnClickListener {
                    if (video) watch(knownVideos.get(entry.target) ?: Video(entry.target, title = entry.title,
                        explicitShort = entry.kind == "watch_short" || entry.kind == "save_short"), Screen.HISTORY)
                    else openChannel(Channel(entry.target, entry.title.ifBlank { entry.target }))
                }
            }
        }
        val love = entry.kind == "like" || entry.kind == "like_channel"
        line.addView(FrameLayout(this).apply {
            background = rounded(if (love) 0x1ff0306b else accentSurface, 12)
            addView(icon(glyph, if (love) heart else accent), FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
        }, LinearLayout.LayoutParams(dp(36), dp(36)))
        val copy = column().apply { setPadding(dp(12), 0, dp(8), 0) }
        copy.addView(label(action, 14, textColor, true))
        if (entry.title.isNotBlank()) copy.addView(label(entry.title, 13, muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        line.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        line.addView(label(java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT, Locale.FRENCH)
            .format(java.util.Date(entry.at)), 12, muted))
        parent.addView(line)
    }

    /** Page Réglages › Historique et données : chiffres, boutons alignés, dernières actions. */
    private fun dataControls(box: LinearLayout) {
        val watched = library.watchIndex()
        val shortsSeen = watched.count(WatchSummary::short)
        val stats = listOf(
            watched.size - shortsSeen to "Vidéos vues", shortsSeen to "Shorts vus", library.liked().size to "Vidéos aimées",
            library.likedChannels().size to "Chaînes aimées", library.channels().size to "Chaînes suivies",
            library.shorts().size to "Shorts gardés")
        stats.chunked(3).forEach { chunk ->
            val line = row().apply { setPadding(0, dp(4), 0, dp(4)) }
            chunk.forEachIndexed { index, (count, caption) ->
                val cell = column().apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    background = rounded(surface, 18)
                    setPadding(dp(4), dp(10), dp(4), dp(10))
                }
                cell.addView(gradientText(label("$count", 20, textColor, true)).apply { typeface = Typeface.create("sans-serif", Typeface.BOLD) })
                cell.addView(label(caption, 12, muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                line.addView(cell, LinearLayout.LayoutParams(0, -2, 1f).apply { if (index > 0) marginStart = dp(8) })
            }
            box.addView(line)
        }
        fun pair(first: android.widget.Button, second: android.widget.Button) {
            val line = row()
            line.addView(first, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, dp(4), dp(4), dp(4)) })
            line.addView(second, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(4), dp(4), 0, dp(4)) })
            box.addView(line)
        }
        box.addView(button("Historique de visionnage", true, Glyph.PLAY) { openHistory(0, Screen.SETTINGS) },
            LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(10), 0, dp(4)) })
        pair(button("Mes J’aime", glyph = Glyph.HEART) { openHistory(1, Screen.SETTINGS) },
            button("Activité", glyph = Glyph.HISTORY) { openHistory(2, Screen.SETTINGS) })
        pair(button("Export JSON", glyph = Glyph.DOWNLOAD) { exportData(json = true) },
            button("Export CSV", glyph = Glyph.DOWNLOAD) { exportData(json = false) })
        box.addView(button("Importer une sauvegarde", glyph = Glyph.UPLOAD) { importData() },
            LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(4), 0, dp(4)) })

        val recent = library.activity().take(5)
        val head = row().apply { setPadding(dp(2), dp(14), 0, dp(2)) }
        head.addView(label("Dernières actions", 16, textColor, true), LinearLayout.LayoutParams(0, -2, 1f))
        if (recent.isNotEmpty()) head.addView(label("Tout voir", 14, accent, true).apply {
            setPadding(dp(10), dp(8), dp(4), dp(8))
            isFocusable = true
            setOnClickListener { openHistory(2, Screen.SETTINGS) }
        })
        box.addView(head)
        if (recent.isEmpty()) box.addView(label("Aucune action enregistrée pour l’instant.", 13, muted).apply { setPadding(dp(2), dp(4), 0, dp(4)) })
        recent.forEach { entry ->
            activityRow(box, entry)
            (box.getChildAt(box.childCount - 1) as LinearLayout).let { line ->
                // Dans ce résumé, l’heure est remplacée par le jour quand l’action n’est pas d’aujourd’hui.
                val day = historyDay(entry.at)
                if (day != "Aujourd’hui") (line.getChildAt(line.childCount - 1) as TextView).text = day.substringBefore(' ').let {
                    if (day == "Hier") "Hier" else java.time.Instant.ofEpochMilli(entry.at).atZone(java.time.ZoneId.systemDefault())
                        .toLocalDate().format(java.time.format.DateTimeFormatter.ofPattern("d MMM", Locale.FRENCH))
                }
            }
        }

        val saved = row().apply { setPadding(dp(12), dp(10), dp(12), dp(10)); background = rounded(accentSurface, 12) }
        saved.addView(icon(Glyph.CHECK, accent), LinearLayout.LayoutParams(dp(18), dp(18)))
        saved.addView(label("Sauvegarde automatique : Téléchargements › DigTube › $BACKUP_NAME", 12, textColor).apply {
            setPadding(dp(10), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(saved, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        box.addView(label("L’export contient tes J’aime (avec leur date), ton historique de visionnage, tes chaînes suivies, " +
            "tes Shorts enregistrés et tes réglages. La clé API n’est jamais exportée. Le JSON se réimporte, le CSV s’ouvre dans un tableur.",
            12, muted).apply { setPadding(dp(4), dp(8), dp(4), 0) })
    }

    private fun likesHistory() {
        val chips = row().apply { setPadding(0, dp(6), 0, dp(6)) }
        listOf("Tout", "Vidéos", "Chaînes", "👎 Pas pour moi · ${library.disliked().size}").forEachIndexed { index, name ->
            chips.addView(chip(name, historyFilter == index) { historyFilter = index; show(Screen.HISTORY) })
        }
        body.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
        if (historyFilter == 3) { dislikedHistory(); return }
        data class Entry(val at: Long, val video: Video?, val channel: LikedChannel?)
        val at = library.likedAt()
        val entries = buildList {
            if (historyFilter != 2) library.liked().forEach { add(Entry(at[it.id] ?: 0, knownVideos.get(it.id) ?: it, null)) }
            if (historyFilter != 1) library.likedChannels().forEach { add(Entry(it.at, null, it)) }
        }.sortedByDescending(Entry::at)
        if (entries.isEmpty()) {
            empty(body, Glyph.HEART, "Rien pour l’instant. Touche ♥ sur une vidéo ou une chaîne pour l’ajouter à ton historique.")
            return
        }
        var group = ""
        historyPages(entries.size) { rows, start, end ->
            entries.subList(start, end).forEach { entry ->
                val title = historyGroup(entry.at)
                if (title != group) {
                    group = title
                    rows.addView(label(title, 14, muted, true).apply { setPadding(dp(4), dp(14), 0, dp(4)) })
                }
                val time = if (entry.at > 0) java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT, Locale.FRENCH)
                    .format(java.util.Date(entry.at)) else null
                if (entry.video != null) {
                    compactRow(rows, entry.video, Screen.HISTORY, showChannel = true, note = time?.let { "Aimée à $it" })
                } else if (entry.channel != null) {
                    channelRow(rows, Channel(entry.channel.id, entry.channel.name), time?.let { "Aimée à $it" })
                }
            }
        }

    }

    /** Vidéos écartées : masquées partout et utilisées comme signal négatif. Appui long pour rétablir. */
    private fun dislikedHistory() {
        val entries = library.disliked()
        if (entries.isEmpty()) {
            empty(body, Glyph.DISLIKE, "Aucune vidéo écartée. Utilise « Pas pour moi » (menu ⋮, lecteur ou Shorts) pour voir moins de contenus comme celui-ci.")
            return
        }
        body.addView(label("Ces vidéos sont écartées des recommandations. Appui long pour rétablir.",
            12, muted).apply { setPadding(dp(4), dp(4), dp(4), dp(4)) })
        var group = ""
        historyPages(entries.size) { rows, start, end ->
            entries.subList(start, end).forEach { (video, at) ->
                val title = historyGroup(at)
                if (title != group) {
                    group = title
                    rows.addView(label(title, 14, muted, true).apply { setPadding(dp(4), dp(14), 0, dp(4)) })
                }
                val time = if (at > 0) java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT, Locale.FRENCH).format(java.util.Date(at)) else null
                compactRow(rows, knownVideos.get(video.id) ?: video, Screen.HISTORY, showChannel = true, note = time?.let { "Écartée à $it" })
                rows.getChildAt(rows.childCount - 1).setOnLongClickListener {
                    library.toggleDislike(video)
                    notice("Vidéo rétablie.")
                    show(Screen.HISTORY, readingOrigin?.scrollY ?: 0)
                    true
                }
            }
        }

    }

    private fun historyGroup(at: Long): String {
        if (at <= 0) return "Avant l’historique"
        val zone = java.time.ZoneId.systemDefault()
        val day = java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
        val today = java.time.LocalDate.now(zone)
        return when {
            day == today -> "Aujourd’hui"
            day == today.minusDays(1) -> "Hier"
            day.isAfter(today.minusDays(7)) -> "Cette semaine"
            else -> day.format(java.time.format.DateTimeFormatter.ofPattern("MMMM yyyy", Locale.FRENCH))
                .replaceFirstChar { it.titlecase(Locale.FRENCH) }
        }
    }

    /**
     * Sauvegarde automatique dans Téléchargements/DigTube à chaque sortie de l’appli si les données ont changé.
     * Ce fichier reste sur le téléphone même si DigTube est désinstallé.
     */
    private fun backupIfChanged() {
        val resolver = contentResolver
        backupWriter.execute {
            if (!library.canBackUp() || library.isEmpty()) return@execute
            val signature = library.backupSignature()
            if (signature == library.backupHash) return@execute
            val saved = runCatching {
                val content = library.export()
                val collection = android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
                val folder = "${android.os.Environment.DIRECTORY_DOWNLOADS}/DigTube/"
                val existing = resolver.query(collection, arrayOf(android.provider.MediaStore.MediaColumns._ID),
                    "${android.provider.MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${android.provider.MediaStore.MediaColumns.RELATIVE_PATH}=?",
                    arrayOf(BACKUP_NAME, folder), null)?.use { cursor ->
                    if (cursor.moveToFirst()) android.content.ContentUris.withAppendedId(collection, cursor.getLong(0)) else null
                }
                val target = existing ?: resolver.insert(collection, android.content.ContentValues().apply {
                    put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, BACKUP_NAME)
                    put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "application/json")
                    put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, folder)
                }) ?: error("Téléchargements indisponible")
                resolver.openOutputStream(target, "wt")!!.use { it.write(content.toByteArray(Charsets.UTF_8)) }
            }
            if (saved.isSuccess) library.backupHash = signature
        }
    }

    /** Après une réinstallation, propose une fois de récupérer la sauvegarde automatique. */
    private fun offerRestore() {
        if (!library.isEmpty() || library.restoreOffered) return
        library.restoreOffered = true
        confirmSheet(Glyph.UPLOAD, "Récupérer tes données ?",
            "Si tu avais déjà utilisé DigTube, choisis le fichier « $BACKUP_NAME » dans Téléchargements › DigTube " +
                "pour retrouver tes J’aime, tes chaînes et tes réglages.", "Choisir le fichier", cancel = "Plus tard") { importData() }
    }

    private fun exportData(json: Boolean) {
        val date = java.time.LocalDate.now()
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = if (json) "application/json" else "text/csv"
            putExtra(Intent.EXTRA_TITLE, if (json) "digtube-donnees-$date.json" else "digtube-jaime-$date.csv")
        }
        runCatching { startActivityForResult(intent, if (json) EXPORT_JSON else EXPORT_CSV) }
            .onFailure { notice("Aucune application ne permet d’enregistrer le fichier.") }
    }

    private fun importData() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain", "application/octet-stream"))
        }
        runCatching { startActivityForResult(intent, IMPORT_DATA) }
            .onFailure { notice("Aucune application ne permet d’ouvrir un fichier.") }
    }

    private fun writeExport(uri: Uri, json: Boolean) {
        backupWriter.execute {
            val result = runCatching {
                check(library.canBackUp())
                val content = if (json) library.export() else "\uFEFF" + library.exportCsv()
                contentResolver.openOutputStream(uri, "wt")!!.use { it.write(content.toByteArray(Charsets.UTF_8)) }
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (result.isSuccess) {
                    library.note(if (json) "export_json" else "export_csv", "Export ${if (json) "JSON" else "CSV"}")
                    notice("Données exportées.")
                } else notice("L’export a échoué.")
            }
        }
    }

    private fun readImport(uri: Uri) {
        runCatching {
            val text = contentResolver.openInputStream(uri)!!.use { stream ->
                val bytes = stream.readBytes()
                require(bytes.size < 5_000_000) { "Fichier trop volumineux." }
                String(bytes, Charsets.UTF_8)
            }
            library.import(text)
        }.onSuccess { added ->
            feedCache = null
            notice(if (added == 0) "Rien de nouveau à importer." else "$added éléments importés.")
            show(screen, readingOrigin?.scrollY ?: 0)
        }.onFailure { notice(it.message?.takeIf { _ -> it is IllegalArgumentException } ?: "Ce fichier ne peut pas être importé.") }
    }

    /**
     * Lien qui sort de DigTube : une fenêtre au milieu de l’écran explique où il mène et demande confirmation
     * avant d’ouvrir l’application YouTube ou le navigateur.
     */
    private fun openExternal(uri: Uri) {
        val host = uri.host.orEmpty().lowercase(Locale.ROOT).removePrefix("www.").removePrefix("m.")
        val youtube = host == "youtube.com" || host == "youtu.be" || host.endsWith(".youtube.com")
        val destination = if (youtube) "l’application YouTube (ou ton navigateur si elle n’est pas installée)" else "ton navigateur"
        val site = host.ifBlank { uri.scheme.orEmpty() }
        confirmSheet(Glyph.EXTERNAL, "Quitter DigTube ?",
            "Ce lien s’ouvre en dehors de DigTube, dans $destination" + (if (site.isNotBlank()) " : $site." else ".") +
                "\n\nLà-bas, ce que tu regardes ou aimes peut être enregistré par ce site ou ton compte, " +
                "et plus seulement sur ton téléphone. Pour revenir, utilise le bouton retour du téléphone.",
            "Ouvrir", cancel = "Rester", centered = true) {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                .onFailure { notice("Aucune application ne peut ouvrir ce lien.") }
        }
    }

    internal fun card(list: LinearLayout, video: Video, from: Screen, reason: String? = null) {
        if (from == Screen.HOME && video.channelId in hiddenIds) return
        // Accueil : la carte du rendu précédent est reprise telle quelle si la vidéo n’a pas changé (images,
        // avatar et aperçu restent en place, rien ne clignote). Sinon elle est reconstruite.
        val signature = listOf(video, reason, library.wideVideos)
        if (from == Screen.HOME) {
            homeCardsPrevious.remove(video.id)?.takeIf { it.first == signature }?.second?.let { view ->
                (view.parent as? android.view.ViewGroup)?.removeView(view)
                list.addView(view)
                if (library.wideVideos) unclipParents(view)
                homeCards[video.id] = signature to view
                feedCardsReused++
                return
            }
            feedCardsBuilt++
        }
        val item = column()
        trackChannel(item, video.channelId)
        val previews = from == Screen.HOME && feedPreview.attached && !video.explicitShort
        fun openVideo() {
            if (previews) feedPreview.open(video) { seconds -> watch(video, from, startAt = seconds) }
            else watch(video, from)
        }
        // Option « toute la largeur » : la vignette déborde des marges de 16 dp de la page, angles droits.
        val wide = library.wideVideos && (from == Screen.HOME || from == Screen.SEARCH)
        val cover = MediaFrame(16f / 9f, minHeight = if (previews) dp(200) else 0, maxHeight = dp(if (wide) 420 else 360)).apply {
            background = if (wide) android.graphics.drawable.ColorDrawable(surface) else rounded(surface, 18)
            clipToOutline = !wide
            isFocusable = true
            contentDescription = video.label
            foreground = ripple(Color.TRANSPARENT, 18)
            setOnClickListener { openVideo() }
            pressable(this)
        }
        // Accueil : une miniature verticale (bandes noires sur les côtés) d’une vidéo de 3 min au plus ou de durée
        // inconnue trahit un Short que YouTube n’a pas signalé. La carte s’efface et la vidéo rejoindra les Shorts.
        val checkFormat = from == Screen.HOME && !video.explicitShort && (video.seconds ?: 0L) <= 180 && video.id !in formatChecked
        cover.addView(thumbnail(video, if (!checkFormat) null else { bitmap ->
            if (formatChecked.add(video.id) && runCatching { VerticalThumbs.isVertical(bitmap) }.getOrDefault(false)) {
                library.addVertical(listOf(video.id))
                feedCache = feedCache?.map { if (it.id == video.id) it.copy(explicitShort = true) else it }
                item.animate().alpha(0f).setDuration(200).withEndAction { removeVideoCard(item) }.start()
            }
        }), FrameLayout.LayoutParams(-1, -1))
        durationBadge(cover, video)
        newBadge(cover, video)
        item.addView(cover, LinearLayout.LayoutParams(-1, -2).apply { if (wide) { leftMargin = -dp(16); rightMargin = -dp(16) } })
        if (wide) {
            // Les conteneurs entre la carte et la page ne doivent pas rogner le débord.
            item.clipChildren = false
            unclipParents(item)
        }
        if (previews) previewControls(cover, video)
        val info = row().apply {
            gravity = Gravity.TOP
            setPadding(0, dp(10), 0, dp(2))
        }
        info.addView(FollowAvatar(video.channelId, video.channel, 38), LinearLayout.LayoutParams(dp(38), dp(38 + 10)).apply {
            marginEnd = dp(12); topMargin = dp(2)
        })
        val copy = column().apply {
            setOnClickListener { openVideo() }
            addView(label(video.label, 16, textColor, true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
            // La raison (« Pour toi »…) tient en fin de ligne d’infos, en couleur, au lieu d’une pastille sur sa propre ligne.
            val meta = android.text.SpannableStringBuilder(metadata(video))
            fun tag(text: String, color: Int) {
                if (meta.isNotEmpty()) meta.append(" · ")
                val start = meta.length
                meta.append(text)
                meta.setSpan(android.text.style.ForegroundColorSpan(color), start, meta.length, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                meta.setSpan(android.text.style.StyleSpan(Typeface.BOLD), start, meta.length, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            // Chaîne aimée : étiquette « ♥ Chaîne aimée » (couleur du cœur), puis la raison si elle dit autre chose.
            val channelLiked = YouTubeLinks.isChannelId(video.channelId) && library.isChannelLiked(video.channelId)
            if (channelLiked) tag("♥ Chaîne aimée", heart)
            val short = reason?.let(::shortReason)
            if (short != null && !(channelLiked && short == "Chaîne aimée")) tag("✦ $short", accent)
            addView(label("", 13, muted).apply {
                text = meta
                maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(2), 0, 0)
                if (reason != null) {
                    // Le détail (« Parce que tu as aimé … ») reste accessible d’un appui.
                    contentDescription = "$meta. $reason"
                    setOnClickListener { notice(reason, short = true) }
                }
            })
        }
        info.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        info.addView(videoHeart(video))
        info.addView(videoMenu(video, item))
        item.addView(info)
        cascade(item)
        list.addView(item, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(18); topMargin = dp(8) })
        if (from == Screen.HOME) homeCards[video.id] = signature to item
    }

    // ---------- Écran de lancement (image de marque plein écran, au démarrage à froid)

    private var launchArt: View? = null
    private var launchShownAt = 0L

    /**
     * Après l’écran de démarrage du système (icône sur fond lavande), l’image de marque couvre l’appli avec un
     * léger zoom, jusqu’au premier affichage du fil (0,8 s au moins, 3 s au plus), puis s’efface en fondu.
     */
    private fun showLaunchArt() {
        val root = findViewById<FrameLayout>(android.R.id.content) ?: return
        val art = ImageView(this).apply {
            setImageResource(R.drawable.launch_art)
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(0xFFF1E7FC.toInt())
            isClickable = true
            contentDescription = "DigTube"
            elevation = dp(30).toFloat()
        }
        root.addView(art, FrameLayout.LayoutParams(-1, -1))
        launchArt = art
        launchShownAt = android.os.SystemClock.uptimeMillis()
        LikeEffect.runFrames(3000, { t -> if (launchArt === art) { art.scaleX = 1f + .04f * t; art.scaleY = art.scaleX } })
        art.postDelayed({ hideLaunchArt() }, 3000)
    }

    private fun hideLaunchArt() {
        val art = launchArt ?: return
        val wait = 800 - (android.os.SystemClock.uptimeMillis() - launchShownAt)
        if (wait > 0) { art.postDelayed({ hideLaunchArt() }, wait); return }
        launchArt = null
        val scale = art.scaleX
        LikeEffect.runFrames(if (LikeEffect.animate()) 320 else 1, { t ->
            art.alpha = 1f - t
            art.scaleX = scale + .06f * t; art.scaleY = art.scaleX
        }) { (art.parent as? android.view.ViewGroup)?.removeView(art) }
    }

    /** Jusqu’à la page comprise : ni rognage des enfants, ni rognage aux marges intérieures (vignettes pleine largeur). */
    private fun unclipParents(item: View) {
        item.post {
            var parent = item.parent
            while (parent is android.view.ViewGroup) {
                parent.clipChildren = false
                parent.clipToPadding = false
                if (parent === body) break
                parent = parent.parent
            }
        }
    }

    /** Cartes de l’accueil par vidéo (rendu en cours / rendu précédent), avec ce qui les a produites. */
    private var homeCards = HashMap<String, Pair<List<Any?>, View>>()
    private var homeCardsPrevious = HashMap<String, Pair<List<Any?>, View>>()
    /** Posts de l’accueil par identifiant (rendu en cours / précédent) et post choisi pour chaque emplacement. */
    private var homePostBoxes = HashMap<String, View>()
    private var homePostBoxesPrevious = HashMap<String, View>()
    private val homePostPicks = ArrayList<String>()
    /** Nature de chaque encart de l’accueil depuis la dernière actualisation (gardée d’un rendu à l’autre : rien ne bouge). */
    private val homeBlockKinds = ArrayList<Int>()
    private var feedRenders = 0
    private var homePostBoxesBuilt = 0
    private var feedCardsReused = 0
    private var feedCardsBuilt = 0

    /** Son et sous-titres de l’aperçu, en surimpression en haut à droite de la vidéo (pas de ligne en plus). */
    private fun previewControls(cover: MediaFrame, video: Video) {
        val controls = column().apply {
            visibility = View.GONE
            setPadding(0, dp(6), dp(6), 0)
        }
        fun overlayButton(glyph: Glyph, text: String, action: () -> Unit) = iconButton(glyph, text, Color.WHITE) { action() }.apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x73000000) }
            foreground = ripple(Color.TRANSPARENT, PILL)
        }
        val sound = overlayButton(Glyph.MUTED, "Activer le son de l’aperçu") { feedPreview.toggleSound(cover) }
        val captions = overlayButton(Glyph.CAPTIONS, "Activer les sous-titres de l’aperçu") {
            feedPreview.toggleCaptions(cover) { notice("Sous-titres indisponibles pour cet aperçu.", short = true) }
        }
        // Paysage ⇄ portrait : la carte s’allonge en 9:16 (au plus 72 % de l’écran) et la vidéo la remplit.
        var portrait = false
        lateinit var shape: FrameLayout
        fun showShape() {
            shape.contentDescription = if (portrait) "Afficher l’aperçu en paysage" else "Afficher l’aperçu en portrait"
            (shape.getChildAt(0) as ImageView).setImageDrawable(GlyphDrawable(if (portrait) Glyph.LANDSCAPE else Glyph.PORTRAIT, Color.WHITE))
        }
        shape = overlayButton(Glyph.PORTRAIT, "Afficher l’aperçu en portrait") {
            portrait = !portrait
            showShape()
            previewShape(cover, portrait)
        }
        controls.addView(sound, LinearLayout.LayoutParams(dp(40), dp(40)))
        controls.addView(shape, LinearLayout.LayoutParams(dp(40), dp(40)).apply { topMargin = dp(6) })
        controls.addView(captions, LinearLayout.LayoutParams(dp(40), dp(40)).apply { topMargin = dp(6) })
        cover.addView(controls, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
        // Barre de progression rouge dessinée à la main dans le bas de la vidéo (pas de SeekBar :
        // son rendu dépend du thème et pouvait rester invisible). Zone tactile plus haute que le trait.
        val red = 0xFFFF0033.toInt()
        var dragging = false
        var fraction = 0f
        val track = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0x8CFFFFFF.toInt() }
        val shade = android.graphics.Paint()
        val halo = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0x59000000 }
        val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = red }
        val timeline = object : View(this) {
            private var shadedHeight = -1
            override fun onDraw(canvas: android.graphics.Canvas) {
                // Dégradé sombre en bas de l’image pour que le trait ressorte sur une vidéo claire.
                if (shadedHeight != height) shade.shader = android.graphics.LinearGradient(
                    0f, 0f, 0f, height.toFloat(), 0x00000000, 0x80000000.toInt(), android.graphics.Shader.TileMode.CLAMP)
                shadedHeight = height
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), shade)
                // Trait en retrait des coins arrondis et remonté : le point n’est plus coupé.
                val line = dp(if (dragging) 6 else 4).toFloat()
                val center = height - dp(12).toFloat()
                val start = dp(14).toFloat()
                val end = width - dp(14).toFloat()
                val half = line / 2f
                canvas.drawRoundRect(start, center - half, end, center + half, half, half, track)
                val x = start + (end - start) * fraction
                canvas.drawRoundRect(start, center - half, x.coerceAtLeast(start + line), center + half, half, half, fill)
                val radius = dp(if (dragging) 9 else 7).toFloat()
                canvas.drawCircle(x, center, radius + dp(1), halo)
                canvas.drawCircle(x, center, radius, fill)
            }
            override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
                fun at() { fraction = ((event.x - dp(14)) / (width - dp(28)).coerceAtLeast(1)).coerceIn(0f, 1f); invalidate() }
                when (event.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> { parent?.requestDisallowInterceptTouchEvent(true); dragging = true; at() }
                    android.view.MotionEvent.ACTION_MOVE -> at()
                    android.view.MotionEvent.ACTION_UP -> { at(); dragging = false; invalidate(); feedPreview.seek(cover, fraction.toDouble()) }
                    android.view.MotionEvent.ACTION_CANCEL -> { dragging = false; invalidate() }
                }
                return true
            }
        }.apply {
            visibility = View.GONE
            contentDescription = "Position dans l’aperçu"
        }
        cover.addView(timeline, FrameLayout.LayoutParams(-1, dp(36), Gravity.BOTTOM))
        // Badge de durée remonté au-dessus de la barre pendant l’aperçu ; l’étiquette « Nouveau » est masquée pendant la lecture.
        val badge = (0 until cover.childCount).map(cover::getChildAt).lastOrNull { it is TextView && it.tag != NEW_BADGE }
        val newLabel = cover.findViewWithTag<View>(NEW_BADGE)
        val showProgress = { position: Double, duration: Double ->
            if (!dragging) { fraction = (position / duration).toFloat().coerceIn(0f, 1f); timeline.invalidate() }
        }
        var paidShown = false
        feedPreview.register(cover, video, renderProgress = showProgress) { state ->
            // Promotion rémunérée déclarée : bandeau en haut de la vignette dès que l’aperçu démarre, le temps indiqué par YouTube.
            // Une fois par lecture de l’aperçu (couper le son ou les sous-titres ne la refait pas apparaître).
            if (state == null) { paidShown = false; cover.findViewWithTag<View>(PAID_BADGE)?.let(cover::removeView) }
            else if (!paidShown) PaidPromotions.get(video.id)?.let { paidShown = true; paidBadge(cover, it, small = true) }
            controls.visibility = if (state == null) View.GONE else View.VISIBLE
            timeline.visibility = if (state == null) View.GONE else View.VISIBLE
            if (state == null) fraction = 0f
            badge?.animate()?.translationY(if (state == null) 0f else -dp(20).toFloat())?.setDuration(160)?.start()
            newLabel?.animate()?.alpha(if (state == null) 1f else 0f)?.setDuration(160)?.start()
            timeline.bringToFront()
            if (state != null) {
                sound.contentDescription = if (state.muted) "Activer le son de l’aperçu" else "Couper le son de l’aperçu"
                (sound.getChildAt(0) as ImageView)
                    .setImageDrawable(GlyphDrawable(if (state.muted) Glyph.MUTED else Glyph.SOUND, Color.WHITE))
                captions.visibility = if (state.captionsAvailable) View.VISIBLE else View.GONE
                captions.contentDescription = if (state.captions) "Désactiver les sous-titres de l’aperçu" else "Activer les sous-titres de l’aperçu"
                (captions.getChildAt(0) as ImageView).setImageDrawable(GlyphDrawable(Glyph.CAPTIONS, if (state.captions) accent else Color.WHITE))
            }
        }
    }

    /**
     * Passe la carte d’aperçu en portrait (9:16, au plus 72 % de l’écran) ou la ramène à son format, en animant
     * sa hauteur. Le fil défile pour que la carte reste entière à l’écran : sinon l’aperçu, à moitié caché,
     * passerait à la vidéo suivante.
     */
    private val previewShapes = java.util.WeakHashMap<View, android.animation.Animator>()

    private fun previewShape(cover: MediaFrame, portrait: Boolean) {
        val width = cover.width.takeIf { it > 0 } ?: return
        val from = cover.height
        val to = if (portrait) minOf(width * 16 / 9, (resources.displayMetrics.heightPixels * .72f).roundToInt())
            else cover.naturalHeight(width)
        val scroll = generateSequence(cover.parent) { it.parent }.firstOrNull { it is ScrollView } as? ScrollView
        previewShapes[cover]?.cancel()
        val animator = android.animation.ValueAnimator.ofInt(from, to).apply {
            duration = if (LikeEffect.animate()) 240 else 1
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener {
                val height = it.animatedValue as Int
                cover.fixedHeight = height
                if (portrait && scroll != null) {
                    val place = android.graphics.Rect()
                    scroll.offsetDescendantRectToMyCoords(cover, place)
                    // Bas de la carte au-dessus de la barre de navigation flottante, sans cacher son haut.
                    val bottom = place.top + height + dp(110) - scroll.height
                    val top = maxOf(place.top - dp(72), scroll.scrollY)
                    val y = maxOf(scroll.scrollY, bottom).coerceAtMost(top)
                    if (y != scroll.scrollY) scroll.scrollTo(0, y)
                }
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (previewShapes[cover] === animation) previewShapes.remove(cover)
                    if (!portrait) cover.fixedHeight = null
                }
            })
        }
        previewShapes[cover] = animator
        animator.start()
    }

    /** Vignette à gauche, texte à droite : liste compacte des vidéos d’une chaîne, de l’historique, etc. */
    internal fun compactRow(list: LinearLayout, video: Video, from: Screen, showChannel: Boolean = false,
                            note: String? = null, onPlay: () -> Unit = { watch(video, from) },
                            onOptions: (() -> Unit)? = null) {
        val line = row().apply {
            gravity = Gravity.TOP
            setPadding(0, dp(6), 0, dp(6))
            background = ripple(Color.TRANSPARENT, 18)
            isFocusable = true
            contentDescription = listOfNotNull(video.label, note).joinToString(" · ")
            setOnClickListener { onPlay() }
            pressable(this, .98f)
        }
        trackChannel(line, video.channelId)
        val cover = MediaFrame(16f / 9f).apply {
            background = rounded(surface, 12)
            clipToOutline = true
        }
        cover.addView(thumbnail(video), FrameLayout.LayoutParams(-1, -1))
        durationBadge(cover, video)
        newBadge(cover, video, small = true)
        line.addView(cover, LinearLayout.LayoutParams(0, -2, .45f))
        val copy = column().apply { setPadding(dp(12), 0, 0, 0) }
        copy.addView(label(video.label, 16, textColor, true).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END })
        val meta = metadata(video, withChannel = showChannel)
        if (meta.isNotBlank()) copy.addView(label(meta, 12, muted).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(3), 0, 0) })
        if (note != null) copy.addView(label(note, 12, accent, true).apply { setPadding(0, dp(3), 0, 0) })
        line.addView(copy, LinearLayout.LayoutParams(0, -2, .55f))
        val side = column().apply { gravity = Gravity.CENTER_HORIZONTAL }
        side.addView(videoHeart(video))
        side.addView(if (onOptions == null) videoMenu(video, line)
            else iconButton(Glyph.MORE, "Options pour ${video.label}") { onOptions() })
        line.addView(side)
        cascade(line)
        list.addView(line, LinearLayout.LayoutParams(-1, -2))
        if (video.title.isBlank()) {
            // Les anciens J’aime ne gardaient que l’identifiant : on complète le titre en arrière-plan.
            val catalog = Catalog(library.apiKey)
            images.execute {
                runCatching { catalog.details(video) }.getOrNull()?.let { details ->
                    runOnUiThread {
                        if (isDestroyed) return@runOnUiThread
                        val resolved = details.copy(explicitShort = video.explicitShort)
                        knownVideos.put(resolved.id, resolved)
                        library.enrichLike(resolved)
                        if (from == Screen.LOCAL_PLAYLIST) localPlaylists.enrich(resolved)
                        (copy.getChildAt(0) as TextView).text = resolved.label
                        line.contentDescription = resolved.label
                    }
                }
            }
        }
    }


    /** Nouveauté : publiée il y a moins de 48 h et jamais regardée. */
    private fun isNew(video: Video): Boolean {
        val published = video.publishedInstant?.toEpochMilli() ?: return false
        val now = System.currentTimeMillis()
        if (now - published !in 0L until 48L * 3600 * 1000) return false
        // Historique gardé en mémoire par la bibliothèque : relu seulement après un changement.
        return video.id !in library.watchedIds()
    }

    /** Petite étiquette « Nouveau » en haut à gauche de la miniature. */
    private fun newBadge(cover: FrameLayout, video: Video, small: Boolean = false) {
        if (!isNew(video)) return
        cover.addView(label("Nouveau", if (small) 12 else 13, Color.WHITE, true).apply {
            tag = NEW_BADGE
            background = rounded(0xcc0b0c12.toInt(), 6)
            setPadding(dp(if (small) 6 else 9), dp(if (small) 1 else 3), dp(if (small) 6 else 9), dp(if (small) 1 else 3))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
            val margin = dp(if (small) 6 else 9)
            setMargins(margin, margin, 0, 0)
        })
    }

    private fun durationBadge(cover: FrameLayout, video: Video) {
        val seconds = video.seconds?.takeIf { it > 0 } ?: return
        val duration = label(durationLabel(seconds), 12, Color.WHITE, true).apply {
            background = rounded(0xcc0b0c12.toInt(), 6)
            setPadding(dp(6), dp(2), dp(6), dp(2))
        }
        cover.addView(duration, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
            marginEnd = dp(7)
            bottomMargin = dp(7)
        })
    }

    private fun trackChannel(view: View, channelId: String, keepSpace: Boolean = false) {
        if (channelId.isNotBlank()) channelViews[view] = channelId to keepSpace
    }

    /** Désintègre toutes les vues affichées d’une chaîne ; dans une grille de Shorts, la case reste vide. */
    private fun removeChannelViews(channelId: String) {
        channelViews.entries.filter { it.value.first == channelId }.map { it.key to it.value.second }.forEach { (view, keep) ->
            channelViews.remove(view)
            // La carte se désintègre en poussière, puis le fil se referme (une case de grille de Shorts reste vide).
            DustEffect.disintegrate(view, intArrayOf(accent, accentEnd, muted, surface)) {
                if (keep) { view.visibility = View.INVISIBLE; view.alpha = 1f }
                else DustEffect.collapse(view) { view.alpha = 1f }
            }
        }
    }

    private var webViewWarm = false

    /**
     * Le tout premier WebView de l’appli charge le moteur Chromium (souvent plus d’une demi-seconde). On le fait une
     * fois, peu après l’affichage de l’accueil, pour que le premier aperçu ne paie pas ce coût.
     */
    private fun warmUpWebView() {
        if (webViewWarm || library.directPlayback) return
        webViewWarm = true
        frame.postDelayed({ if (!isDestroyed) runCatching { WebView(this).destroy() } }, 600)
    }

    /**
     * Barre « image par image » du lecteur direct, visible à la pause : image précédente, capture sans interface,
     * image suivante. Placée dans la vue du lecteur : elle suit le plein écran, en portrait comme en paysage.
     */
    private fun frameTools(player: DirectPlayer, video: Video, top: Int, host: FrameLayout = player.view,
                           covered: () -> Boolean = { false }): (Boolean) -> Unit {
        val bar = row().apply {
            background = rounded(0x99000000.toInt(), PILL)
            setPadding(dp(4), dp(2), dp(4), dp(2))
            visibility = View.GONE
        }
        fun tool(glyph: Glyph, text: String, direction: Int = 0, action: () -> Unit) = iconButton(glyph, text, Color.WHITE) { action() }.apply {
            // Flèche maintenue : image par image en continu, au rythme où le lecteur affiche chaque image.
            var tracking = false
            var held = false
            val repeat = object : Runnable {
                override fun run() {
                    if (!tracking || !isShown || !hasWindowFocus() || player.wantsToPlay) return
                    if (player.stepIdle) {
                        held = true
                        player.step(direction)
                    }
                    postDelayed(this, if (held) 100L else 40L)
                }
            }
            // Au toucher, une pastille au dégradé de la marque (violet → rose) s’allume derrière l’icône.
            background = null
            val glow = View(context).apply {
                background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(fillStart, fillEnd)).apply {
                    shape = GradientDrawable.OVAL
                }
                alpha = 0f
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            addView(glow, 0, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER))
            fun stop() {
                if (!tracking) return
                tracking = false
                removeCallbacks(repeat)
                if (held) player.endFrameGesture()
                glow.animate().alpha(0f).setStartDelay(100).setDuration(160).start()
            }
            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) = stop()
            })
            setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        tracking = true
                        held = false
                        if (direction != 0) postDelayed(repeat, 350)
                        glow.animate().cancel()
                        glow.scaleX = .7f; glow.scaleY = .7f
                        glow.animate().setStartDelay(0).alpha(1f).scaleX(1f).scaleY(1f).setDuration(90).start()
                    }
                    MotionEvent.ACTION_MOVE -> if (event.x < 0 || event.y < 0 || event.x >= width || event.y >= height) stop()
                    MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> stop()
                    MotionEvent.ACTION_UP -> {
                        val tap = tracking && !held
                        stop()
                        if (tap) performClick()
                    }
                }
                true
            }
        }
        bar.addView(tool(Glyph.CHEVRON_LEFT, "Image précédente", -1) { player.step(-1) })
        bar.addView(tool(Glyph.CAMERA, "Capturer cette image") { captureShortFrame(player.view, video, tapped) {} })
        bar.addView(tool(Glyph.CHEVRON, "Image suivante", 1) { player.step(1) })
        host.addView(bar, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = top })
        return { playing ->
            // Masquée quand les commandes complètes sont affichées (elles ont déjà ‹ et ›).
            bar.visibility = if (playing || isInPictureInPictureMode || player.duration <= 0 || covered()) View.GONE else View.VISIBLE
        }
    }

    /** Étiquette courte d’une recommandation ; la raison complète s’affiche d’un appui sur l’étiquette. */
    private fun shortReason(reason: String): String = when {
        reason == "Découverte" || reason.startsWith("Trouvée") -> "Découverte"
        reason.startsWith("Chaîne que tu aimes") -> "Chaîne aimée"
        reason.startsWith("Tu as aimé") -> "Vidéos aimées"
        reason.startsWith("Chaîne que tu regardes") -> "Tu regardes souvent"
        reason.startsWith("Sujet") -> "Pour toi"
        else -> "Recommandé"
    }


    private fun shortShelfHeader(parent: LinearLayout, title: String, more: (() -> Unit)? = null) {
        val head = row()
        head.addView(icon(Glyph.SHORTS, accent), LinearLayout.LayoutParams(dp(26), dp(26)))
        head.addView(label(title, 20, textColor, true).apply { setPadding(dp(8), 0, 0, 0) },
            LinearLayout.LayoutParams(0, -2, 1f))
        if (more != null) head.addView(button("Voir tout", action = more))
        parent.addView(head)
    }

    internal fun openShortFromShelf(videos: List<Video>, index: Int, from: Screen, source: ShortSource? = null) {
        val playlist = videos.map { candidate ->
            knownVideos.get(candidate.id)?.copy(explicitShort = candidate.explicitShort) ?: candidate
        }
        openShorts(playlist, index, from, source = source)
    }

    private fun shortCarousel(parent: LinearLayout, videos: List<Video>) {
        shortShelfHeader(parent, "Shorts") { show(Screen.SHORTS) }
        val spacing = dp(8)
        val line = row().apply { gravity = Gravity.TOP }
        val tiles = videos.mapIndexed { index, video ->
            shortTile(video) { openShortFromShelf(videos, index, Screen.HOME) }.also { tile ->
                trackChannel(tile, video.channelId)
                line.addView(tile, LinearLayout.LayoutParams(dp(120), -2).apply {
                    if (index > 0) marginStart = spacing
                })
            }
        }
        val carousel = object : android.widget.HorizontalScrollView(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val width = MeasureSpec.getSize(widthMeasureSpec)
                // Une vignette partielle invite à faire glisser la rangée sur téléphone.
                val visibleTiles = if (width >= dp(600)) 3.35f else 2.3f
                val tileWidth = ((width - (visibleTiles - 1) * spacing) / visibleTiles)
                    .toInt().coerceIn(dp(96), dp(220))
                tiles.forEach { it.layoutParams.width = tileWidth }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            isHorizontalScrollBarEnabled = false
            addView(line, FrameLayout.LayoutParams(-2, -2))
        }
        carousel.setOnScrollChangeListener { _, _, _, _, _ -> recordVisibleShorts(); trimImages() }
        parent.addView(carousel, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        gap(parent)
    }

    internal fun shortGrid(parent: LinearLayout, videos: List<Video>, title: String?, from: Screen, limit: Int = 20,
                           columns: Int = if (resources.configuration.screenWidthDp >= 720) 4 else 2,
                           more: (() -> Unit)? = null, onPlay: ((Int) -> Unit)? = null) {
        if (videos.isEmpty()) return
        if (title != null) shortShelfHeader(parent, title, more)
        videos.take(limit).chunked(columns).forEachIndexed { rowIndex, entries ->
            addShortRow(parent, columns) { slot ->
                val video = entries.getOrNull(slot)
                if (video == null) View(this) else shortTile(video) {
                    val index = rowIndex * columns + slot
                    if (onPlay != null) onPlay(index) else openShortFromShelf(videos, index, from)
                }.also { trackChannel(it, video.channelId, keepSpace = true) }
            }
        }
        gap(parent)
    }

    private fun addShortRow(parent: LinearLayout, columns: Int, tile: (Int) -> View) {
        val line = row().apply { gravity = Gravity.TOP }
        repeat(columns) { slot ->
            line.addView(tile(slot), LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (slot > 0) marginStart = dp(8)
            })
        }
        parent.addView(line, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
    }

    /** Même pied de vignette dans les grilles et les carrousels. */
    private inner class ShortFooter(private var video: Video, private val title: TextView) : FrameLayout(this@MainActivity) {
        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            bind(video)
        }

        fun refresh(channelId: String) {
            if (video.channelId == channelId) bind(video)
        }

        fun bind(info: Video) {
            video = info
            removeAllViews()
            val views = info.views ?: knownVideos.get(info.id)?.views
            val badge = followBadge(info.channelId, info.channel, glyphSize = 18, shortTile = true)
            title.text = info.label
            addView(title, LayoutParams(-1, -2, Gravity.BOTTOM).apply {
                val bottom = if (badge != null) 38 else if (views != null) 30 else 11
                setMargins(dp(10), 0, dp(10), dp(bottom))
            })
            views?.let { count ->
                addView(label(viewsLabel(count), 13, Color.WHITE, true).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LayoutParams(-1, -2, Gravity.BOTTOM).apply {
                    marginStart = dp(10)
                    marginEnd = dp(if (badge != null) 44 else 10)
                    bottomMargin = dp(if (badge != null) 13 else 9)
                })
            }
            badge?.let { addView(it, LayoutParams(dp(44), dp(44), Gravity.BOTTOM or Gravity.END)) }
        }
    }

    internal fun shortTile(video: Video, play: () -> Unit): View {
        val tile = MediaFrame(9f / 16f).apply {
            // Fond sombre de la palette (celui des vidéos) en clair comme en sombre : le cœur et le titre blancs
            // restent lisibles avant l’arrivée de la miniature.
            background = rounded(0xFF1B1B24.toInt(), 18)
            foreground = ripple(Color.TRANSPARENT, 18)
            clipToOutline = true
            isFocusable = true
            contentDescription = video.label
            setOnClickListener { play() }
            pressable(this)
        }
        cascade(tile)
        if ((screen == Screen.HOME || screen == Screen.SHORTS) && video.id !in shortExposedThisLaunch) {
            tile.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) {
                    if (video.id in shortExposedThisLaunch) return
                    shortExposureViews[view] = video.id
                    scheduleShortExposures()
                }

                override fun onViewDetachedFromWindow(view: View) {
                    shortExposureViews.remove(view)
                }
            })
        }
        tile.addView(thumbnail(video), FrameLayout.LayoutParams(-1, -1))
        val shade = View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(android.graphics.Color.TRANSPARENT, 0xE90B0C12.toInt()))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        tile.addView(shade, FrameLayout.LayoutParams(-1, dp(102), Gravity.BOTTOM))
        newBadge(tile, video)
        val title = label(video.label, 16, android.graphics.Color.WHITE, true).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val footer = ShortFooter(video, title)
        tile.addView(footer, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        tile.addView(FrameLayout(this).apply {
            val liked = library.isLiked(video.id)
            addView(icon(if (liked) Glyph.HEART_FILLED else Glyph.HEART, if (liked) heart else Color.WHITE),
                FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
            contentDescription = likeLabel(video.id)
            isFocusable = true
            setOnClickListener {
                val now = library.toggleLike(video)
                (getChildAt(0) as ImageView).setImageDrawable(GlyphDrawable(if (now) Glyph.HEART_FILLED else Glyph.HEART, if (now) heart else Color.WHITE))
                contentDescription = likeLabel(video.id)
                likeBurst(this, now)
            }
        }, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END))
        if (video.title.isBlank()) {
            val catalog = Catalog(library.apiKey)
            images.execute {
                runCatching { catalog.details(video) }.getOrNull()?.let { info ->
                    knownVideos.put(info.id, info)
                    runOnUiThread {
                        if (tile.isAttachedToWindow) {
                            footer.bind(info)
                            tile.contentDescription = info.label
                        }
                    }
                }
            }
        }
        return tile
    }

    private fun removeVideoCard(card: View) {
        val parent = card.parent as? android.view.ViewGroup ?: return
        val scroll = readingOrigin
        val position = IntArray(2)
        card.getLocationInWindow(position)
        val cardTop = position[1]
        scroll?.getLocationInWindow(position)
        val clipped = if (scroll != null) (position[1] - cardTop).coerceIn(0, card.height) else 0
        parent.removeView(card)
        if (scroll != null && clipped > 0) scroll.scrollTo(0, (scroll.scrollY - clipped).coerceAtLeast(0))
    }

    private fun videoMenu(video: Video, card: View): View {
        val menu = iconButton(Glyph.MORE, "Options pour ${video.label}")
        menu.setOnClickListener {
            optionSheet("Options de la vidéo", listOf(
                Triple(Glyph.SAVE, "Enregistrer dans une playlist") { chooseLocalPlaylist(video) },
                Triple(Glyph.HEART, if (library.isLiked(video.id)) "Retirer des J’aime" else "Ajouter aux J’aime") {
                    library.toggleLike(video)
                    feedCache = null
                },
                Triple(Glyph.DISLIKE, if (library.isDisliked(video.id)) "Rétablir cette vidéo" else "Pas pour moi") {
                    val now = library.toggleDislike(video)
                    if (now && screen != Screen.HISTORY && screen != Screen.LIBRARY) removeVideoCard(card)
                    notice(if (now) "Vidéo écartée. Annulable dans Historique › J’aime › Pas pour moi." else "Vidéo rétablie.", short = true)
                },
                Triple(Glyph.SHARE, "Partager") { share(video) },
                Triple(Glyph.DOWNLOAD, "Télécharger") { downloads.open(video) },
                Triple(Glyph.EXTERNAL, "Ouvrir sur YouTube") { openExternal(videoUri(video)) }
            ) + listOfNotNull(Triple<Glyph, String, () -> Unit>(Glyph.SPARK, "Explorer avec l’IA") {
                aiPanel.explore(video)
            }.takeIf { library.ai.enabled }) + listOfNotNull(Triple<Glyph, String, () -> Unit>(Glyph.PIP, "Picture-in-picture") {
                watch(video, screen)
                pipWhenPlaying = true
            }.takeIf {
                !video.explicitShort && packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)
            }) + listOfNotNull(Triple<Glyph, String, () -> Unit>(Glyph.PLUS, "Suivre la chaîne ${video.channel}".trim()) {
                // Chaîne ni suivie ni aimée : on peut s’y abonner (localement) sans quitter le fil.
                library.follow(Channel(video.channelId, video.channel.ifBlank { video.channelId }))
                refreshFollowBadges(video.channelId)
                notice("Tu suis maintenant ${video.channel.ifBlank { "cette chaîne" }}.", short = true)
            }.takeIf {
                YouTubeLinks.isChannelId(video.channelId) && !library.isFollowed(video.channelId) &&
                    !library.isChannelLiked(video.channelId)
            }) + listOfNotNull(Triple<Glyph, String, () -> Unit>(Glyph.CLOSE, "Masquer la chaîne ${video.channel.ifBlank { "" }}".trim()) {
                askHideChannel(Channel(video.channelId, video.channel.ifBlank { video.channelId }))
            }.takeIf { YouTubeLinks.isChannelId(video.channelId) }))
        }
        return menu
    }

    /**
     * Masque une chaîne partout (fil, Shorts, suggestions, posts) : ses vues affichées se désintègrent sur place.
     * La première fois, une explication est demandée ; ensuite c’est direct. [after] : suite (Short suivant…).
     */
    /** Page d’une chaîne, menu ⋮ : masquer la chaîne puis revenir à l’écran précédent. */
    internal fun hideChannelFromPage(channel: Channel) = askHideChannel(channel) {
        frame.postDelayed({
            if (isDestroyed || screen != Screen.CHANNEL) return@postDelayed
            navigatingBack = true
            try { goBack() } finally { navigatingBack = false }
        }, 400)
    }

    /** Rétablit une chaîne masquée : elle peut de nouveau apparaître dans le fil, les Shorts et les suggestions. */
    internal fun unhideChannel(channel: Channel) {
        library.unhideChannel(channel.id)
        hiddenIds -= channel.id
        feedCache = null
        relatedCache = null
        notice("${channel.name.ifBlank { "La chaîne" }} est rétablie.", short = true)
    }

    private fun askHideChannel(channel: Channel, after: () -> Unit = {}) {
        fun hide() {
            library.hideChannel(channel)
            if (library.isFollowed(channel.id)) library.unfollow(channel.id)
            hiddenIds += channel.id
            // Pas de rechargement : les vidéos, Shorts et posts de la chaîne disparaissent sur place.
            removeChannelViews(channel.id)
            homeChannelStrip?.let { favouriteStrip(it, home = true) }
            notice("${channel.name} est masquée. Rétablir : Réglages › Mes recommandations.", short = true)
            after()
        }
        // Explication montrée une seule fois : ensuite, la chaîne est masquée directement.
        if (library.hideChannelExplained) hide()
        else confirmSheet(Glyph.CLOSE, "Masquer ${channel.name} ?",
            "Ses vidéos et Shorts ne seront plus proposés dans ton fil, les Shorts ni les suggestions. " +
                "Tu pourras la rétablir dans Réglages › Mes recommandations.\n\n" +
                "Les prochaines fois, la chaîne sera masquée sans cette question.", "Masquer", danger = true) {
            library.hideChannelExplained = true
            hide()
        }
    }

    /** Shorts : masque la chaîne du Short affiché, retire ses Shorts à venir et passe au suivant. */
    private fun hideShortChannel(video: Video) {
        if (!YouTubeLinks.isChannelId(video.channelId)) return
        askHideChannel(Channel(video.channelId, video.channel.ifBlank { video.channelId })) {
            val id = video.channelId
            shortPlayerSession?.items?.let { items ->
                val keep = items.filterIndexed { index, item -> index <= shortIndex || item.channelId != id }
                items.clear(); items.addAll(keep)
            }
            shortPlaylist = shortPlaylist.filterIndexed { index, item -> index <= shortIndex || item.channelId != id }
            shortSession = null; shortsTabResume = -1
            feedCache = null
            // Short affiché encore de cette chaîne (menu) : on passe au suivant ; sinon (bandeau après « Pas pour moi »,
            // déjà passé au suivant) on reste.
            if (screen == Screen.SHORT_PLAYER && shortPlaylist.getOrNull(shortIndex)?.channelId == id) moveShort(1)
        }
    }

    private fun viewsLabel(count: Long): String {
        val formatter = android.icu.text.CompactDecimalFormat.getInstance(Locale.FRENCH,
            android.icu.text.CompactDecimalFormat.CompactStyle.SHORT)
        return if (count == 1L) "1 vue" else "${formatter.format(count)} vues"
    }

    internal fun countLabel(count: Long, one: String, many: String): String {
        val formatter = android.icu.text.CompactDecimalFormat.getInstance(Locale.FRENCH,
            android.icu.text.CompactDecimalFormat.CompactStyle.SHORT)
        return "${formatter.format(count)} ${if (count <= 1) one else many}"
    }

    internal fun metadata(video: Video, withChannel: Boolean = true): String {
        val published = video.publishedInstant?.toEpochMilli()
        val relative = published?.let(::relativeDate).orEmpty()
        val views = video.views?.let {
            if (it == 1L) "1 vue" else "${viewsFormat.get()!!.format(it)} vues"
        }.orEmpty()
        val channel = if (withChannel) video.channel.ifBlank { "YouTube" } else ""
        return listOf(channel, views, relative).filter(String::isNotBlank).joinToString(" · ")
    }

    // Formateurs « 12 k vues » et « il y a 2 jours » créés une fois (par fil d’exécution) au lieu d’une fois par carte.
    private val viewsFormat = ThreadLocal.withInitial {
        android.icu.text.CompactDecimalFormat.getInstance(Locale.FRENCH, android.icu.text.CompactDecimalFormat.CompactStyle.SHORT)
    }
    private val dateFormat = ThreadLocal.withInitial { RelativeDateTimeFormatter.getInstance(Locale.FRENCH) }

    private fun relativeDate(publishedAt: Long): String {
        val elapsed = (System.currentTimeMillis() - publishedAt).coerceAtLeast(0) / 60_000
        val formatter = dateFormat.get()!!
        val (amount, unit) = when {
            elapsed >= 525_600 -> elapsed / 525_600 to RelativeDateTimeFormatter.RelativeDateTimeUnit.YEAR
            elapsed >= 43_200 -> elapsed / 43_200 to RelativeDateTimeFormatter.RelativeDateTimeUnit.MONTH
            elapsed >= 1_440 -> elapsed / 1_440 to RelativeDateTimeFormatter.RelativeDateTimeUnit.DAY
            elapsed >= 60 -> elapsed / 60 to RelativeDateTimeFormatter.RelativeDateTimeUnit.HOUR
            else -> elapsed to RelativeDateTimeFormatter.RelativeDateTimeUnit.MINUTE
        }
        return formatter.formatNumeric(-amount.toDouble(), unit)
    }

    private fun durationLabel(seconds: Long): String = if (seconds >= 3600)
        String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    else String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)

    // Le rappel éventuel appartient à la vue. Il peut référencer la carte qui la contient.
    // [carousel] : image d’un carrousel de post, avec sa propre définition et une fenêtre horizontale plus étroite.
    private class FeedThumbnail(context: android.content.Context, val carousel: Boolean = false, val edge: Int = 0) : ImageView(context) {
        var deferred: (() -> Unit)? = null
        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (deferred != null) (context as? MainActivity)?.trimImages()
        }
    }

    internal fun thumbnail(video: Video, onBitmap: ((android.graphics.Bitmap) -> Unit)? = null): ImageView {
        val url = video.thumbnail.takeIf { it.startsWith("https://") }
            ?: "https://i.ytimg.com/vi/${video.id}/hqdefault.jpg"
        val image = FeedThumbnail(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        // L’adresse de la miniature d’une même vidéo peut changer d’une source à l’autre (flux public, API, page
        // YouTube) : l’image déjà affichée pour cette vidéo sert de remplaçant, la nouvelle la remplace sans fondu.
        lastThumbs.get(video.id)?.let(thumbnails::get)?.let(image::setImageBitmap)
        // Les miniatures de Shorts fournies par YouTube sont des adresses signées qui expirent (fil gardé d’un
        // lancement à l’autre) : si elle ne répond plus, la miniature standard de la vidéo prend le relais.
        val fallback = "https://i.ytimg.com/vi/${video.id}/hqdefault.jpg".takeIf { it != url && YouTubeLinks.isVideoId(video.id) }
        val kind = if (video.explicitShort) ImageKind.SHORTS else ImageKind.VIDEOS
        fun request() {
            lastThumbs.put(video.id, "${kind.folder}/${imageEdge(kind, image)}/$url")
            loadImage(url, image, kind, onBitmap, fallback)
        }
        if (screen == Screen.HOME || screen == Screen.SHORTS || screen == Screen.HISTORY) {
            deferImage(image, url, kind, ::request)
        } else request()
        return image
    }

    /** Charge l’image seulement quand elle approche de l’écran ; [updateImageWindow] la libère ensuite. */
    private fun deferImage(image: FeedThumbnail, url: String, kind: ImageKind, request: () -> Unit) {
        imageWindow[image] = url to kind
        image.deferred = request
        image.post {
            if (image.isAttachedToWindow) {
                if (image.height > 0) updateImageWindow(image, url to kind, IntArray(2))
                else trimImages()
            }
        }
    }

    /**
     * Image d’un carrousel de post. Une page de posts en contient des dizaines : seules celles proches de l’écran
     * sont en mémoire, à la taille de la carte ([fullscreen] : pleine définition, sur l’image de la carte en attendant).
     */
    internal fun postImage(url: String, fullscreen: Boolean): ImageView {
        val image = FeedThumbnail(this, carousel = true, edge = if (fullscreen) 2048 else POST_IMAGE_EDGE).apply {
            scaleType = if (fullscreen) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        if (!url.startsWith("https://")) return image
        val kind = ImageKind.of(url)
        if (fullscreen) imageStore.cached(kind, url, POST_IMAGE_EDGE, thumbnails)?.let(image::setImageBitmap)
        deferImage(image, url, kind) { loadImage(url, image, kind) }
        return image
    }

    /** Dernière adresse de miniature affichée pour chaque vidéo. */
    // Une URL signée peut expirer. Pendant cinq minutes, utiliser le repli déjà en cache.
    private val missingThumbs = android.util.LruCache<String, Long>(128)
    private val lastThumbs = android.util.LruCache<String, String>(400)

    internal fun image(url: String, kind: ImageKind = ImageKind.of(url), onBitmap: ((android.graphics.Bitmap) -> Unit)? = null): ImageView {
        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        loadImage(url, image, kind, onBitmap)
        return image
    }

    internal val imageStore by lazy { ImageStore(this) }

    /** Un verrou par planche d’aperçu : deux chapitres de la même planche ne la téléchargent pas deux fois. */
    private val frameSheets = java.util.concurrent.ConcurrentHashMap<String, Any>()

    /**
     * Image d’une planche d’aperçu (chapitres). La planche est gardée dans le cache disque des miniatures, puis
     * découpée ; seule l’image découpée reste en mémoire vive. Si la planche manque, [fallback] est affichée.
     */
    internal fun frameImage(frame: ChapterFrame, fallback: String?): ImageView {
        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val key = "${frame.url}#${frame.left},${frame.top}"
        thumbnails.get(key)?.let { image.setImageBitmap(it); return image }
        images.execute {
            if (frameSheets.size > 200) frameSheets.clear()
            val sheet = synchronized(frameSheets.getOrPut(frame.url) { Any() }) {
                imageStore.read(ImageKind.VIDEOS, frame.url) ?: runCatching { connect(frame.url) { it.readBytes() } }
                    .getOrNull()?.let { bytes ->
                        imageStore.decode(ImageKind.VIDEOS, bytes)?.also { imageStore.write(ImageKind.VIDEOS, frame.url, bytes) }
                    }
            }
            val cut = sheet?.takeIf { frame.left + frame.width <= it.width && frame.top + frame.height <= it.height }
                ?.let { runCatching { android.graphics.Bitmap.createBitmap(it, frame.left, frame.top, frame.width, frame.height) }.getOrNull() }
            if (cut != null) thumbnails.put(key, cut)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (cut == null) {
                    fallback?.takeIf { it.isNotBlank() }?.let { loadImage(it, image) }
                    return@runOnUiThread
                }
                image.setImageBitmap(cut)
                image.alpha = 0f
                image.animate().alpha(1f).setDuration(180).start()
            }
        }
        return image
    }

    /** [onBitmap] : appelé sur le fil principal une fois l’image affichée (analyse du format, par exemple). */
    private fun imageEdge(kind: ImageKind, image: ImageView): Int = (image as? FeedThumbnail)?.edge?.takeIf { it > 0 } ?: when (kind) {
        ImageKind.AVATARS -> 128
        ImageKind.MEDIA -> 2048
        else -> {
            val target = maxOf(image.width, image.height).takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
            when {
                target <= 480 -> 480
                target <= 768 -> 768
                else -> 1280
            }
        }
    }

    internal fun loadImage(url: String, image: ImageView, kind: ImageKind = ImageKind.of(url),
                           onBitmap: ((android.graphics.Bitmap) -> Unit)? = null, fallback: String? = null) {
        if (!url.startsWith("https://")) return
        if (fallback != null && missingThumbs.get(url)?.let { android.os.SystemClock.elapsedRealtime() < it } == true) {
            loadImage(fallback, image, kind, onBitmap)
            return
        }
        imageWindow[image] = url to kind
        if (image is FeedThumbnail) image.deferred = null
        releasedImages.remove(image)
        val edge = imageEdge(kind, image)
        val existing = imageStore.cached(kind, url, edge, thumbnails)
        if (existing != null) {
            Diagnostics.count("imageMemory")
            image.setImageBitmap(existing)
            onBitmap?.invoke(existing)
            return
        }
        images.execute {
            val bitmap = imageStore.load(kind, url, edge, thumbnails) {
                runCatching { connect(url) { it.readBytes() } }.onFailure { error ->
                    if (fallback != null && error is GoogleHttpFailure && error.status in setOf(403, 404, 410)) {
                        missingThumbs.put(url, android.os.SystemClock.elapsedRealtime() + 300_000)
                    }
                }.getOrNull()
            }
            if (bitmap == null && fallback != null) {
                runOnUiThread {
                    // L’image a pu être réutilisée pour une autre adresse entre-temps.
                    if (!isDestroyed && imageWindow[image]?.first == url) loadImage(fallback, image, kind, onBitmap)
                }
                return@execute
            }
            bitmap?.let { bitmap ->
                runOnUiThread {
                    if (!isDestroyed && imageWindow[image]?.first == url) {
                        if (image is FeedThumbnail && !image.isAttachedToWindow) {
                            image.deferred = { loadImage(url, image, kind, onBitmap, fallback) }
                            return@runOnUiThread
                        }
                        // Post déjà dépassé pendant le téléchargement : ne pas garder son image.
                        if (image is FeedThumbnail && image.carousel && imageRange(image, IntArray(2)) == ImageRange.FAR) {
                            releasedImages[image] = true
                            return@runOnUiThread
                        }
                        // Fondu seulement si la case était vide : une image qui en remplace une autre ne clignote pas.
                        val replacing = image.drawable != null
                        image.setImageBitmap(bitmap)
                        if (!replacing) {
                            image.alpha = 0f
                            image.animate().alpha(1f).setDuration(180).start()
                        }
                        onBitmap?.invoke(bitmap)
                    }
                }
            }
        }
    }

    // ---------- Fenêtre d’images : seules les images proches de l’écran gardent leur bitmap

    /** Toutes les images chargées (références faibles) avec leur adresse, pour pouvoir les vider puis les recharger. */
    private val imageWindow = java.util.WeakHashMap<ImageView, Pair<String, ImageKind>>()
    private val releasedImages = java.util.WeakHashMap<ImageView, Boolean>()
    private var trimScheduled = false

    /** Regroupe les événements de défilement, y compris le dernier avant l’arrêt. */
    internal fun trimImages() {
        if (trimScheduled) return
        trimScheduled = true
        window.decorView.postDelayed({
            trimScheduled = false
            if (isDestroyed) return@postDelayed
            val position = IntArray(2)
            imageWindow.entries.toList().forEach { (image, source) ->
                if (image.isAttachedToWindow) updateImageWindow(image, source, position)
            }
        }, 64L)
    }

    private fun updateImageWindow(image: ImageView, source: Pair<String, ImageKind>, position: IntArray) {
        if (image.height == 0) return
        val range = imageRange(image, position)
        if (range == ImageRange.NEAR) {
            val request = (image as? FeedThumbnail)?.deferred
            if (request != null) request()
            else if (releasedImages.remove(image) == true) loadImage(source.first, image, source.second)
        } else if (range == ImageRange.FAR && image.drawable != null) {
            image.animate().cancel()
            image.setImageDrawable(null)
            image.alpha = 1f
            releasedImages[image] = true
        }
    }

    private fun imageRange(image: ImageView, position: IntArray): ImageRange {
        image.getLocationOnScreen(position)
        val metrics = resources.displayMetrics
        return imageRange(
            vertical = offscreen(position[1], image.height, metrics.heightPixels),
            horizontal = if (image is FeedThumbnail) offscreen(position[0], image.width, metrics.widthPixels) else 0,
            height = metrics.heightPixels, width = metrics.widthPixels, carousel = image is FeedThumbnail && image.carousel)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            thumbnails.trimToSize(thumbnails.maxSize() / 4)
            Extraction.clearWarmups()
            homeCardsPrevious.clear()
            homePostBoxesPrevious.clear()
            shortPreload?.discard()
        }
    }

    // ---------- Images de profil des chaînes (mémorisées sur le téléphone)

    private val avatarUrls = HashMap<String, String>()
    private val avatarWaiting = HashMap<String, MutableList<(String) -> Unit>>()
    private val avatarTried = HashSet<String>()
    private val avatarQueue = LinkedHashSet<String>()
    private var avatarFlushPlanned = false

    private fun loadAvatarCache() {
        val saved = getSharedPreferences("channel_art", MODE_PRIVATE).all
        saved.forEach { (id, url) -> if (url is String) avatarUrls[id] = url }
    }

    internal fun rememberAvatar(id: String, url: String) {
        if (!YouTubeLinks.isChannelId(id) || !url.startsWith("https://") || avatarUrls[id] == url) return
        avatarUrls[id] = url
        getSharedPreferences("channel_art", MODE_PRIVATE).edit().putString(id, url).apply()
        avatarWaiting.remove(id)?.forEach { it(url) }
    }

    internal fun avatarUrl(id: String, done: (String) -> Unit) {
        avatarUrls[id]?.let { done(it); return }
        if (!YouTubeLinks.isChannelId(id) || id in avatarTried) return
        avatarWaiting.getOrPut(id) { mutableListOf() }.add(done)
        avatarQueue += id
        if (avatarFlushPlanned) return
        avatarFlushPlanned = true
        frame.postDelayed({
            avatarFlushPlanned = false
            val batch = avatarQueue.take(if (library.apiKey.isBlank()) 6 else 50)
            avatarQueue.removeAll(batch.toSet())
            avatarTried += batch
            val catalog = Catalog(library.apiKey)
            images.execute {
                val found = runCatching { catalog.avatars(batch) }.getOrDefault(emptyMap())
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    found.forEach { (id, url) -> rememberAvatar(id, url) }
                    batch.filterNot(found::containsKey).forEach { avatarWaiting.remove(it) }
                    if (avatarQueue.isNotEmpty()) avatarQueue.firstOrNull()?.let { next ->
                        val waiting = avatarWaiting.remove(next).orEmpty()
                        avatarQueue.remove(next)
                        waiting.forEach { avatarUrl(next, it) }
                    }
                }
            }
        }, 80)
    }

    /** Image de profil ronde ; lettre sur dégradé en attendant l’image. Ouvre la chaîne au toucher. */
    internal fun avatar(channelId: String, name: String, size: Int, clickable: Boolean = true): FrameLayout {
        val palette = listOf(0xff6c4cff to 0xffff4f8b, 0xff00a6a6 to 0xff4f7dff, 0xffff8a3d to 0xffff3d71,
            0xff3dbf6a to 0xff00a3d9, 0xffa64dff to 0xff4f7dff, 0xfff5b400 to 0xffff6a3d)
        val (start, end) = palette[Math.floorMod((channelId.ifBlank { name }).hashCode(), palette.size)]
        val frame = FrameLayout(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(start.toInt(), end.toInt())).apply {
                shape = GradientDrawable.OVAL
            }
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }
        frame.addView(label(name.trim().take(1).uppercase(Locale.FRENCH).ifBlank { "▶" }, (size * .42f / 1.3f).roundToInt().coerceAtLeast(11),
            Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(-1, -1))
        val picture = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        frame.addView(picture, FrameLayout.LayoutParams(-1, -1))
        if (YouTubeLinks.isChannelId(channelId)) {
            // L’URL peut être déjà connue (réponse immédiate, vue pas encore attachée) : on charge dans tous les cas.
            avatarUrl(channelId) { url -> loadImage(url, picture, ImageKind.AVATARS) }
            if (clickable) {
                frame.isFocusable = true
                frame.contentDescription = "Ouvrir la chaîne ${name.ifBlank { "YouTube" }}"
                frame.foreground = ripple(Color.TRANSPARENT, size)
                frame.setOnClickListener { openChannel(Channel(channelId, name.ifBlank { channelId })) }
            }
        }
        return frame
    }

    /**
     * Avatar avec, comme sur TikTok, une pastille « + » en dessous tant que tu ne suis pas la chaîne. Un appui sur
     * le « + » suit la chaîne : il tourne et devient une coche avec une gerbe de confettis, puis s’efface (sur toutes
     * les cartes de la chaîne affichées). Le reste de l’avatar ouvre toujours la chaîne.
     */
    private inner class FollowAvatar(private val idChannel: String, private val name: String, size: Int) :
        FrameLayout(this@MainActivity) {
        init {
            clipChildren = false
            clipToPadding = false
            addView(avatar(idChannel, name, size), LayoutParams(dp(size), dp(size)))
            refresh(idChannel)
        }

        fun refresh(channelId: String) {
            if (channelId != idChannel) return
            if (childCount > 1) removeViewAt(1)
            followBadge(channelId, name, glyphSize = 14, feedAvatar = true)?.let {
                addView(it, LayoutParams(dp(20), dp(20), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
            }
        }
    }

    /**
     * Pastille « + » d’une chaîne pas encore suivie (nulle si elle l’est déjà). Un appui suit la chaîne avec l’effet ;
     * [onFollowed] est appelé une fois la pastille effacée.
     */
    private fun followBadge(channelId: String, name: String, glyphSize: Int,
                            shortTile: Boolean = false, feedAvatar: Boolean = false, onFollowed: () -> Unit = {}): FrameLayout? {
        if (!YouTubeLinks.isChannelId(channelId) || library.isFollowed(channelId)) return null
        val badge = FrameLayout(this).apply {
            tag = "follow-badge:$channelId"
            val circle = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (shortTile) Color.TRANSPARENT else heart)
                setStroke(dp(2), if (feedAvatar) card else Color.WHITE)
            }
            val diameter = dp(when {
                shortTile -> 25
                feedAvatar -> 20
                else -> 22
            })
            addView(View(context).apply { background = circle },
                FrameLayout.LayoutParams(diameter, diameter, Gravity.CENTER))
            isFocusable = true
            contentDescription = "Suivre ${name.ifBlank { "la chaîne" }}"
        }
        val glyph = ImageView(this).apply {
            setImageDrawable(GlyphDrawable(Glyph.PLUS, Color.WHITE, dp(glyphSize)))
        }
        badge.addView(glyph, FrameLayout.LayoutParams(dp(glyphSize), dp(glyphSize), Gravity.CENTER))
        badge.setOnClickListener {
            if (library.isFollowed(channelId)) return@setOnClickListener
            library.follow(Channel(channelId, name.ifBlank { channelId }))
            badge.isClickable = false
            followBurst(badge, true)
            val undoable = shortTile || feedAvatar
            if (!undoable) notice("Tu suis maintenant ${name.ifBlank { "cette chaîne" }}.", short = true)
            var swapped = false
            LikeEffect.runFrames(if (LikeEffect.animate()) 1100 else 1, { t ->
                when {
                    // 1. Le « + » tourne d’un quart de tour en gonflant…
                    t < .3f -> { val k = t / .3f; badge.rotation = 90f * k; badge.scaleX = 1f + .35f * k; badge.scaleY = badge.scaleX }
                    // 2. …devient une coche et revient à sa taille…
                    t < .6f -> {
                        if (!swapped) {
                            swapped = true
                            glyph.setImageDrawable(GlyphDrawable(Glyph.CHECK, Color.WHITE, dp(glyphSize)))
                        }
                        val k = (t - .3f) / .3f
                        badge.rotation = 90f * (1f - k); badge.scaleX = 1.35f - .35f * k; badge.scaleY = badge.scaleX
                    }
                    t < .8f -> Unit
                    // 3. …puis s’efface.
                    else -> { val k = (t - .8f) / .2f; badge.alpha = 1f - k; badge.scaleX = 1f - .6f * k; badge.scaleY = badge.scaleX }
                }
            }) {
                val visible = badge.isAttachedToWindow
                refreshFollowBadges(channelId)
                onFollowed()
                if (undoable && visible && library.isFollowed(channelId) && !isDestroyed) {
                    actionBanner("Abonnement ajouté", name.ifBlank { "Chaîne suivie" }, "Annuler", Glyph.BACK, {
                        library.unfollow(channelId)
                        refreshFollowBadges(channelId)
                    }, bottom = 88 + (frame.paddingBottom / resources.displayMetrics.density).roundToInt(), lifetime = 5000)
                }
            }
        }
        return badge
    }

    /** Synchronise toutes les vignettes de la chaîne sans reconstruire le fil. */
    private fun refreshFollowBadges(channelId: String) {
        val followed = library.isFollowed(channelId)
        val wanted = "follow-badge:$channelId"
        fun walk(view: View) {
            if (view is FollowAvatar) { view.refresh(channelId); return }
            if (view is ShortFooter) { view.refresh(channelId); return }
            if (view.tag == wanted) {
                view.visibility = if (followed) View.GONE else View.VISIBLE
                return
            }
            if (view is android.view.ViewGroup) for (i in view.childCount - 1 downTo 0) walk(view.getChildAt(i))
        }
        findViewById<View>(android.R.id.content)?.let(::walk)
    }

    // ---------- Navigation vers une chaîne

    internal fun openChannel(channel: Channel, tab: Int? = null) {
        if (!YouTubeLinks.isChannelId(channel.id)) return
        if (screen != Screen.CHANNEL) {
            channelBack = if (screen == Screen.WATCH || screen == Screen.SHORT_PLAYER) watchBack else screen
            channelBackY = if (screen == Screen.WATCH || screen == Screen.SHORT_PLAYER) watchBackY else readingOrigin?.scrollY ?: 0
            if (channelBack == Screen.CHANNEL) { channelBack = Screen.CHANNELS; channelBackY = 0 }
        }
        channelPage.open(channel)
        tab?.let(channelPage::startOn)
        show(Screen.CHANNEL)
    }

    internal fun playFromChannel(video: Video) = watch(video, Screen.CHANNEL)
    internal fun playShortsFromChannel(videos: List<Video>, index: Int) = openShorts(videos, index, Screen.CHANNEL)
    internal fun rerenderChannel() = show(Screen.CHANNEL, readingOrigin?.scrollY ?: 0)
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
    internal fun shareText(text: String) {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }, null))
    }
    internal fun invalidateFeed() { feedCache = null }

    // ---------- Composants

    internal fun videoHeart(video: Video): View {
        val view = iconButton(Glyph.HEART, likeLabel(video.id))
        fun paint() {
            val liked = library.isLiked(video.id)
            (view.getChildAt(0) as ImageView).setImageDrawable(GlyphDrawable(if (liked) Glyph.HEART_FILLED else Glyph.HEART,
                if (liked) heart else muted))
            view.contentDescription = likeLabel(video.id)
        }
        paint()
        view.setOnClickListener {
            val liked = library.toggleLike(knownVideos.get(video.id) ?: video)
            paint()
            likeBurst(view, liked)
            notice(if (liked) "Ajoutée à tes J’aime ♥" else "Retirée de tes J’aime", short = true)
        }
        return view
    }

    internal fun channelHeart(channel: Channel, size: Int = 48): View {
        val view = iconButton(Glyph.HEART, "")
        view.layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
        fun paint() {
            val liked = library.isChannelLiked(channel.id)
            (view.getChildAt(0) as ImageView).setImageDrawable(GlyphDrawable(if (liked) Glyph.HEART_FILLED else Glyph.HEART,
                if (liked) heart else muted))
            view.contentDescription = if (liked) "Ne plus aimer ${channel.name}" else "J’aime la chaîne ${channel.name}"
        }
        paint()
        view.setOnClickListener {
            val liked = library.toggleChannelLike(channel, avatarUrls[channel.id].orEmpty())
            feedCache = null
            paint()
            likeBurst(view, liked)
            notice(if (liked) "${channel.name} ajoutée à tes chaînes aimées ♥" else "${channel.name} retirée de tes chaînes aimées", short = true)
        }
        return view
    }

    /** Bouton Suivre (dégradé) / Suivie (discret avec coche). */
    internal fun followToggle(channel: Channel, wide: Boolean = false, changed: () -> Unit): View {
        val followed = library.isFollowed(channel.id)
        return button(if (followed) "Suivie" else "Suivre", !followed, if (followed) Glyph.CHECK else Glyph.PLUS) {
            if (followed) library.unfollow(channel.id) else library.follow(channel)
            followBurst(tapped, !followed)
            feedCache = null
            changed()
        }.apply { if (wide) layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(2), dp(4), dp(4), dp(4)) } }
    }

    internal fun pillAction(glyph: Glyph, text: String, ink: Int = textColor, action: (TextView) -> Unit): TextView =
        label(text, 14, textColor, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(40)
            setPadding(dp(14), 0, dp(16), 0)
            background = ripple(surface, 18)
            isFocusable = true
            setCompoundDrawablesRelativeWithIntrinsicBounds(GlyphDrawable(glyph, ink, dp(18)), null, null, null)
            compoundDrawablePadding = dp(7)
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) }
            setOnClickListener { action(this) }
        }

    internal fun updatePill(view: TextView, glyph: Glyph, text: String, ink: Int) {
        view.text = text
        view.setCompoundDrawablesRelativeWithIntrinsicBounds(GlyphDrawable(glyph, ink, dp(18)), null, null, null)
    }

    /** Effet visuel du J’aime : rebond du cœur, onde en dégradé et pluie de petits cœurs et d’étincelles. */
    /** Dernier bouton touché : point de départ des effets (Suivre…) déclenchés depuis son action. */
    internal var tapped: View? = null

    /** Effet de l’abonnement : pastille ✓, onde et confettis ; petit nuage gris au désabonnement. */
    internal fun followBurst(view: View?, followed: Boolean) {
        if (view == null) return
        FollowEffect.play(view, followed, intArrayOf(accent, accentEnd, heart, 0xFFFFC94D.toInt(), getColor(R.color.sparkle)), muted)
    }

    internal fun likeBurst(view: View, liked: Boolean) =
        LikeEffect.play(view, liked, intArrayOf(accent, accentEnd, heart, 0xFFFFC94D.toInt(), getColor(R.color.sparkle)), muted)

    /** Petit hochement « non » du pouce quand on écarte une vidéo, simple rebond quand on la rétablit. */
    private fun dislikeNudge(view: View, disliked: Boolean) {
        view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        if (!disliked) { pop(view); return }
        view.animate().cancel()
        android.animation.ObjectAnimator.ofFloat(view, "translationX", 0f, -dp(6).toFloat(), dp(6).toFloat(),
            -dp(4).toFloat(), dp(3).toFloat(), 0f).setDuration(380).start()
    }

    /**
     * « Forcer les animations » : rétablit, pour DigTube seulement, l’échelle de durée normale des animations.
     * Passe par une méthode interne d’Android (ValueAnimator.setDurationScale) : si le téléphone la refuse, seules
     * les animations qui suivent l’horloge réelle (J’aime, chargement) restent forcées.
     */
    private fun applyAnimationChoice() {
        val force = library.forceAnimations
        LikeEffect.force = force
        if (!force) return
        runCatching {
            android.animation.ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType)
                .invoke(null, 1f)
        }
    }

    internal fun pop(view: View) {
        view.animate().cancel()
        view.scaleX = .75f
        view.scaleY = .75f
        view.animate().scaleX(1f).scaleY(1f).setDuration(260)
            .setInterpolator(android.view.animation.OvershootInterpolator(3f)).start()
    }

    internal fun chip(text: String, selected: Boolean, action: () -> Unit): TextView = label(text, 14, if (selected) ground else textColor, true).apply {
        gravity = Gravity.CENTER
        minHeight = dp(36)
        setPadding(dp(16), 0, dp(16), 0)
        background = ripple(if (selected) textColor else surface, 12)
        isFocusable = true
        isSelected = selected
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) }
        setOnClickListener { if (!selected) action() }
    }

    /** Onglets horizontaux soulignés, comme sur une page de chaîne. */
    internal fun tabs(names: List<String>, selected: Int, choose: (Int) -> Unit): View {
        val strip = row()
        names.forEachIndexed { index, name ->
            val active = index == selected
            val cell = column().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                isFocusable = true
                isSelected = active
                background = ripple(Color.TRANSPARENT, 12)
                setPadding(dp(14), dp(12), dp(14), 0)
                setOnClickListener { if (!active) choose(index) }
            }
            cell.addView(label(name, 16, if (active) textColor else muted, active))
            cell.addView(View(this).apply {
                background = if (active) GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(accent, accentEnd)).apply {
                    cornerRadius = dp(PILL).toFloat()
                } else null
            }, LinearLayout.LayoutParams(-1, dp(3)).apply { topMargin = dp(10) })
            strip.addView(cell)
        }
        val scroller = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(strip)
        }
        // La barre est reconstruite à chaque changement d’onglet : on la replace sur l’onglet choisi avant le premier
        // affichage, sinon elle revenait sur « Accueil » (glissement visible).
        scroller.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (scroller.width == 0) return true
                scroller.viewTreeObserver.removeOnPreDrawListener(this)
                val cell = strip.getChildAt(selected) ?: return true
                val target = (cell.left - (scroller.width - cell.width) / 2).coerceIn(0, maxOf(0, strip.width - scroller.width))
                if (target != scroller.scrollX) { scroller.scrollTo(target, 0); return false }
                return true
            }
        })
        return column().apply {
            addView(scroller)
            addView(rule())
        }
    }

    private fun tile(glyph: Glyph, name: String, action: () -> Unit) = column().apply {
        gravity = Gravity.CENTER
        background = ripple(card, 18)
        elevation = dp(1).toFloat()
        setPadding(dp(4), dp(14), dp(4), dp(12))
        isFocusable = true
        contentDescription = if (name == "Lien") "Ouvrir un lien YouTube" else name
        setOnClickListener { action() }
        pressable(this)
        cascade(this)
        addView(FrameLayout(context).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(fillStart, fillEnd)).apply { cornerRadius = dp(12).toFloat() }
            addView(icon(glyph, Color.WHITE), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
        }, LinearLayout.LayoutParams(dp(42), dp(42)))
        addView(label(name, 13, textColor, true).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(8), 0, 0)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
    }

    internal fun sectionHeader(parent: LinearLayout, title: String, count: String?, more: (() -> Unit)?) {
        val head = row().apply { setPadding(0, dp(8), 0, dp(4)) }
        head.addView(label(title, 18, textColor, true).apply { typeface = Typeface.create("sans-serif", Typeface.BOLD) })
        if (count != null) head.addView(label(count, 13, muted, true).apply { setPadding(dp(8), 0, 0, 0) })
        head.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        if (more != null) head.addView(label("Tout voir", 14, accent, true).apply {
            setPadding(dp(10), dp(10), dp(4), dp(10))
            isFocusable = true
            setOnClickListener { more() }
        })
        parent.addView(head)
    }

    internal fun empty(parent: LinearLayout, glyph: Glyph, text: String) {
        val box = row().apply {
            background = rounded(surface, 18)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        box.addView(icon(glyph, accent), LinearLayout.LayoutParams(dp(24), dp(24)))
        box.addView(label(text, 14, muted).apply { setPadding(dp(12), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
        parent.addView(box, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(6), 0, dp(6)) })
    }

    internal fun gradientText(view: TextView): TextView = view.apply {
        addOnLayoutChangeListener { v, left, _, right, _, _, _, _, _ ->
            (v as TextView).paint.shader = android.graphics.LinearGradient(0f, 0f, (right - left).toFloat(), 0f,
                accent, accentEnd, android.graphics.Shader.TileMode.CLAMP)
            v.invalidate()
        }
    }


    internal inner class MediaFrame(private val ratio: Float, private val minHeight: Int = 0,
                                   private val maxHeight: Int = Int.MAX_VALUE) : FrameLayout(this) {
        /** Hauteur imposée (aperçu passé en portrait, ou en cours d’animation) ; null : hauteur selon [ratio]. */
        var fixedHeight: Int? = null
            set(value) { if (field != value) { field = value; requestLayout() } }
        /** Hauteur au format d’origine pour une largeur donnée. */
        fun naturalHeight(width: Int) = (width / ratio).roundToInt().coerceIn(minHeight, maxHeight)
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val desired = fixedHeight ?: naturalHeight(width)
            val height = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY)
                MeasureSpec.getSize(heightMeasureSpec) else resolveSize(desired, heightMeasureSpec)
            super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        }
    }

    /**
     * Fenêtre de confirmation au style DigTube (carte arrondie en bas d’écran, pastille d’icône, boutons arrondis),
     * à la place des boîtes de dialogue Android. [confirm] null : simple message avec un bouton [cancel].
     */
    internal fun confirmSheet(glyph: Glyph, title: String, message: String, confirm: String?, cancel: String = "Annuler",
                              danger: Boolean = false, extra: View? = null, centered: Boolean = false,
                              onConfirm: () -> Unit = {}) {
        val dialog = android.app.Dialog(this)
        // [centered] : fenêtre au milieu de l’écran (confirmation importante) au lieu d’une feuille du bas.
        val shell = column().apply { if (centered) setPadding(dp(24), dp(24), dp(24), dp(24)) else setPadding(dp(8), 0, dp(8), dp(12)) }
        val sheet = column().apply {
            background = rounded(card, 24)
            setPadding(dp(20), dp(20), dp(20), dp(16))
            elevation = dp(6).toFloat()
        }
        val head = row()
        head.addView(FrameLayout(this).apply {
            background = if (danger) GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(heart) }
                else GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(fillStart, fillEnd)).apply { shape = GradientDrawable.OVAL }
            addView(icon(glyph, Color.WHITE), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        head.addView(label(title, 18, textColor, true).apply {
            setPadding(dp(14), 0, 0, 0)
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            isAccessibilityHeading = true
        }, LinearLayout.LayoutParams(0, -2, 1f))
        sheet.addView(head)
        if (message.isNotBlank()) {
            val text = label(message, 16, muted).apply { setLineSpacing(0f, 1.15f); setPadding(0, dp(12), 0, 0) }
            // Long texte (ex. description) : zone défilante pour garder les boutons visibles.
            if (message.length > 500) sheet.addView(ScrollView(this).apply { addView(text) },
                LinearLayout.LayoutParams(-1, (frame.height * .5f).toInt()))
            else sheet.addView(text)
        }
        extra?.let { sheet.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) }) }
        val actions = row().apply { gravity = Gravity.END; setPadding(0, dp(18), 0, 0) }
        actions.addView(button(cancel) { dialog.dismiss() })
        if (confirm != null) actions.addView(button(confirm, true) { dialog.dismiss(); onConfirm() },
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) })
        sheet.addView(actions, LinearLayout.LayoutParams(-1, -2))
        shell.addView(sheet)
        dialog.setContentView(shell)
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            setLayout(-1, -2)
            setGravity(if (centered) Gravity.CENTER else Gravity.BOTTOM)
            if (extra != null) setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        }
        if (centered) {
            dialog.window?.apply {
                addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                setDimAmount(.55f)
            }
            // Apparition : léger zoom et fondu (pas de glissement depuis le bas).
            if (!motionOff()) {
                sheet.alpha = 0f
                sheet.scaleX = .92f
                sheet.scaleY = .92f
                sheet.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(220)
                    .setInterpolator(android.view.animation.OvershootInterpolator(1.2f)).start()
            }
        } else sheetMotion(dialog, shell)
        extra?.requestFocus()
    }

    internal fun optionSheet(title: String, options: List<Triple<Glyph, String, () -> Unit>>) {
        val dialog = android.app.Dialog(this)
        val shell = column().apply { setPadding(dp(8), 0, dp(8), dp(12)) }
        val sheet = column().apply {
            background = rounded(card, 24)
            setPadding(dp(12), dp(12), dp(12), dp(8))
            elevation = dp(6).toFloat()
        }
        sheet.addView(sheetHead(title, dialog), LinearLayout.LayoutParams(-1, -2))
        val list = column()
        options.forEach { (glyph, name, action) ->
            val item = row().apply {
                minimumHeight = dp(52)
                background = ripple(Color.TRANSPARENT, 12)
                setPadding(dp(12), dp(4), dp(12), dp(4))
                isFocusable = true
                setOnClickListener { dialog.dismiss(); action() }
            }
            item.addView(icon(glyph, accent), LinearLayout.LayoutParams(dp(23), dp(23)))
            item.addView(label(name, 16, textColor).apply { setPadding(dp(16), 0, 0, 0) })
            list.addView(item, LinearLayout.LayoutParams(-1, -2))
        }
        sheet.addView(ScrollView(this).apply { addView(list) },
            LinearLayout.LayoutParams(-1, minOf(dp(56) * options.size, (frame.height * .63f).toInt())))
        shell.addView(sheet)
        dialog.setContentView(shell)
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            setLayout(-1, -2)
            setGravity(Gravity.BOTTOM)
        }
        sheetMotion(dialog, shell)
    }

    /** En-tête des feuilles du bas : titre et bouton fermer (croix dans un cercle) en haut à droite. */
    internal fun sheetHead(title: String, dialog: android.app.Dialog) = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(label(title, 18, textColor, true).apply {
            setPadding(dp(12), dp(5), 0, dp(9))
            isAccessibilityHeading = true
        }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(FrameLayout(this@MainActivity).apply {
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x263446a3),
                GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(surface) }, null)
            contentDescription = "Fermer"
            isFocusable = true
            addView(icon(Glyph.CLOSE, textColor), FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(4); bottomMargin = dp(4) })
    }

    /**
     * Fenêtre « Chapitres » : miniature (si YouTube en fournit), début et titre de chaque chapitre. Le chapitre en
     * cours ([position], en secondes, si connue) est surligné et visible à l’ouverture. Toucher un chapitre y saute.
     */
    internal fun showChapters(chapters: List<Chapter>, position: Double?, onPick: (Chapter) -> Unit) {
        if (chapters.isEmpty()) return
        val dialog = android.app.Dialog(this)
        val shell = column().apply { setPadding(dp(8), 0, dp(8), dp(12)) }
        val sheet = column().apply {
            background = rounded(card, 24)
            setPadding(dp(12), dp(12), dp(12), dp(8))
            elevation = dp(6).toFloat()
        }
        sheet.addView(sheetHead("Chapitres · ${chapters.size}", dialog), LinearLayout.LayoutParams(-1, -2))
        val current = position?.let { Chapters.indexAt(chapters, it) }
        val thumbnails = chapters.any { !it.thumbnail.isNullOrBlank() || it.frame != null }
        val list = column()
        var currentRow: View? = null
        chapters.forEachIndexed { index, chapter ->
            val active = index == current
            val item = row().apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(56)
                background = ripple(if (active) surface else Color.TRANSPARENT, 12)
                setPadding(dp(8), dp(6), dp(12), dp(6))
                isFocusable = true
                contentDescription = "${chapter.title}, à ${Chapters.clock(chapter.start)}${if (active) ", en cours" else ""}"
                setOnClickListener { dialog.dismiss(); onPick(chapter) }
            }
            if (thumbnails) {
                val frameView = FrameLayout(this).apply {
                    background = rounded(surface, 12)
                    clipToOutline = true
                }
                val picture = chapter.frame?.let { frameImage(it, chapter.thumbnail) }
                    ?: chapter.thumbnail?.takeIf { it.isNotBlank() }?.let { image(it) }
                picture?.let { frameView.addView(it, FrameLayout.LayoutParams(-1, -1)) }
                item.addView(frameView, LinearLayout.LayoutParams(dp(112), dp(63)).apply { marginEnd = dp(12) })
            } else {
                item.addView(icon(if (active) Glyph.PLAY else Glyph.LIST, if (active) accent else muted),
                    LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginStart = dp(4); marginEnd = dp(14) })
            }
            val text = column()
            text.addView(label(chapter.title, 16, textColor, active).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
            text.addView(label(Chapters.clock(chapter.start) + if (active) " · en cours" else "", 13, accent, true)
                .apply { setPadding(0, dp(2), 0, 0) })
            item.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
            list.addView(item, LinearLayout.LayoutParams(-1, -2))
            if (active) currentRow = item
        }
        val scroll = ScrollView(this).apply { addView(list) }
        val rowHeight = dp(if (thumbnails) 76 else 58)
        sheet.addView(scroll, LinearLayout.LayoutParams(-1, minOf(rowHeight * chapters.size, (frame.height * .63f).toInt())))
        shell.addView(sheet)
        dialog.setContentView(shell)
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            setLayout(-1, -2)
            setGravity(Gravity.BOTTOM)
        }
        // Le chapitre en cours visible à l’ouverture (un peu de la ligne précédente au-dessus).
        currentRow?.let { target -> scroll.post { scroll.scrollTo(0, maxOf(0, target.top - dp(24))) } }
        sheetMotion(dialog, shell)
    }

    internal fun popup(anchor: View, options: List<Pair<String, () -> Unit>>) {
        // Même feuille que les autres menus de l’appli (plus de menu Android natif).
        optionSheet("Options", options.map { (name, action) ->
            Triple(when {
                name.startsWith("Partager") -> Glyph.SHARE
                name.contains("YouTube") -> Glyph.EXTERNAL
                else -> Glyph.MORE
            }, name, action)
        })
    }

    internal fun icon(glyph: Glyph, ink: Int) = ImageView(this).apply {
        setImageDrawable(GlyphDrawable(glyph, ink))
        scaleType = ImageView.ScaleType.FIT_XY
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    internal fun iconButton(glyph: Glyph, name: String, ink: Int = textColor,
                           action: (() -> Unit)? = null) = FrameLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        addView(icon(glyph, ink), FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        background = ripple(android.graphics.Color.TRANSPARENT, 12)
        contentDescription = name
        isFocusable = true
        action?.let { run -> setOnClickListener { view -> tapped = view; run() } }
    }

    internal fun ripple(base: Int, radius: Int) = android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(0x263446a3), rounded(base, radius), rounded(-1, radius)
    )

    internal fun rule() = View(this).apply {
        setBackgroundColor(getColor(R.color.line))
        layoutParams = LinearLayout.LayoutParams(-1, dp(1))
    }

    internal fun section(parent: LinearLayout, title: String, detail: String?) {
        parent.addView(label(title, 20, textColor, true).apply {
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setPadding(0, dp(6), 0, 0)
        })
        if (detail != null) {
            val copy = label(detail, 16, muted)
            copy.setPadding(0, dp(4), 0, dp(8))
            parent.addView(copy)
        }
    }

    internal fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
    internal fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    internal fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    internal fun gap(parent: LinearLayout) { parent.addView(View(this), LinearLayout.LayoutParams(1, dp(14))) }
    /**
     * Bloc de chargement animé : le badge DigTube rebondit avec sa ronde de cœurs et d’étincelles, une phrase
     * change toutes les deux secondes, et des cartes fantômes traversées d’un reflet annoncent le contenu dessous.
     */
    internal fun funLoader(messages: List<String>, skeletons: Int = 0, compact: Boolean = false): LinearLayout {
        val box = column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(if (compact) 6 else 18), 0, dp(8))
            contentDescription = messages.first()
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        box.addView(FunLoader(this, intArrayOf(accent, accentEnd, heart, 0xFFFFC94D.toInt(), getColor(R.color.sparkle)),
            textColor, compact))
        val caption = label(messages.first(), if (compact) 13 else 16, muted, true).apply { gravity = Gravity.CENTER }
        box.addView(caption, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(2) })
        var step = 0
        val rotate = object : Runnable {
            override fun run() {
                if (!box.isAttachedToWindow || messages.size < 2) return
                caption.animate().alpha(0f).translationY(-dp(6).toFloat()).setDuration(180).withEndAction {
                    step = (step + 1) % messages.size
                    caption.text = messages[step]
                    caption.translationY = dp(6).toFloat()
                    caption.animate().alpha(1f).translationY(0f).setDuration(220).start()
                }.start()
                box.postDelayed(this, 2000)
            }
        }
        box.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) { box.postDelayed(rotate, 2000) }
            override fun onViewDetachedFromWindow(view: View) { box.removeCallbacks(rotate) }
        })
        repeat(skeletons) { index ->
            val card = column().apply { setPadding(0, dp(if (index == 0) 18 else 14), 0, 0) }
            val tone = if (night) surface else line
            // Même gabarit qu’une vraie carte : image 16:9, puis avatar rond et deux lignes de texte.
            // Un reflet lumineux balaie toutes les formes ensemble, en diagonale.
            card.addView(shimmer(MediaFrame(16f / 9f).apply { background = rounded(tone, 18) }), LinearLayout.LayoutParams(-1, -2))
            val meta = row().apply { gravity = Gravity.TOP; setPadding(0, dp(12), 0, 0) }
            meta.addView(shimmer(View(this).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(tone) }
            }), LinearLayout.LayoutParams(dp(36), dp(36)))
            val lines = column().apply { setPadding(dp(12), dp(2), dp(40), 0) }
            lines.addView(shimmer(View(this).apply { background = rounded(tone, PILL) }), LinearLayout.LayoutParams(-1, dp(14)))
            lines.addView(shimmer(View(this).apply { background = rounded(tone, PILL) }),
                LinearLayout.LayoutParams(dp(150), dp(12)).apply { topMargin = dp(8) })
            meta.addView(lines, LinearLayout.LayoutParams(0, -2, 1f))
            card.addView(meta)
            box.addView(card, LinearLayout.LayoutParams(-1, -2))
        }
        return box
    }

    /**
     * Feuille de choix qui monte du bas : titre, sous-titre, filtre instantané, lignes arrondies avec une
     * pastille d’initiale et une coche sur l’élément choisi, plus une action secondaire facultative.
     */
    internal fun choiceSheet(title: String, subtitle: String?, items: List<String>, selected: String?, filterHint: String,
                             pick: (String) -> Unit, extra: Pair<String, () -> Unit>? = null) {
        val dialog = android.app.Dialog(this).apply { requestWindowFeature(android.view.Window.FEATURE_NO_TITLE) }
        val sheet = column().apply {
            background = GradientDrawable().apply {
                setColor(card)
                val r = dp(28).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            setPadding(dp(18), dp(10), dp(18), dp(16))
        }
        sheet.addView(View(this).apply { background = rounded(line, PILL) },
            LinearLayout.LayoutParams(dp(40), dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(12) })
        val head = row()
        head.addView(FrameLayout(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(fillStart, fillEnd)).apply { shape = GradientDrawable.OVAL }
            addView(icon(Glyph.SPARK, Color.WHITE), FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
        }, LinearLayout.LayoutParams(dp(40), dp(40)))
        val titles = column().apply { setPadding(dp(12), 0, 0, 0) }
        titles.addView(label(title, 18, textColor, true))
        subtitle?.let { titles.addView(label(it, 13, muted)) }
        head.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(iconButton(Glyph.CLOSE, "Fermer") { dialog.dismiss() })
        sheet.addView(head)
        val list = column()
        fun fill(filter: String) {
            list.removeAllViews()
            val shown = items.filter { filter.isBlank() || it.contains(filter, ignoreCase = true) }
            if (shown.isEmpty()) list.addView(label("Aucun résultat pour « $filter ».", 14, muted).apply {
                gravity = Gravity.CENTER; setPadding(0, dp(24), 0, dp(24)) }, LinearLayout.LayoutParams(-1, -2))
            shown.forEach { item ->
                val active = item == selected
                list.addView(row().apply {
                    setPadding(dp(10), dp(10), dp(14), dp(10))
                    background = ripple(if (active) accentSurface else Color.TRANSPARENT, 18)
                    isFocusable = true
                    contentDescription = item
                    val initial = item.substringAfterLast('/').firstOrNull { it.isLetterOrDigit() }?.uppercaseChar() ?: '•'
                    addView(label(initial.toString(), 16, if (active) Color.WHITE else accent, true).apply {
                        gravity = Gravity.CENTER
                        background = if (active) GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(fillStart, fillEnd))
                            .apply { shape = GradientDrawable.OVAL } else GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(accentSurface) }
                    }, LinearLayout.LayoutParams(dp(36), dp(36)))
                    val names = column().apply { setPadding(dp(12), 0, dp(8), 0) }
                    names.addView(label(item.substringAfterLast('/'), 16, if (active) accent else textColor, true).apply {
                        maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE })
                    if ('/' in item) names.addView(label(item.substringBeforeLast('/'), 12, muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                    else if (active) names.addView(label("Modèle actuel", 12, accent))
                    addView(names, LinearLayout.LayoutParams(0, -2, 1f))
                    if (active) addView(icon(Glyph.CHECK, accent), LinearLayout.LayoutParams(dp(22), dp(22)))
                    setOnClickListener { dialog.dismiss(); pick(item) }
                }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
            }
        }
        if (items.size > 6) sheet.addView(input(filterHint).apply {
            background = fieldBackground(22)
            setCompoundDrawablesRelativeWithIntrinsicBounds(GlyphDrawable(Glyph.SEARCH, muted, dp(20)), null, null, null)
            compoundDrawablePadding = dp(10)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = fill(text?.toString().orEmpty())
                override fun afterTextChanged(text: android.text.Editable?) = Unit
            })
        }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(14), 0, dp(6)) })
        fill("")
        val maxHeight = (resources.displayMetrics.heightPixels * .55f).toInt()
        sheet.addView(ScrollView(this).apply { addView(list) },
            LinearLayout.LayoutParams(-1, minOf(maxHeight, items.size * dp(62) + dp(8))).apply { topMargin = dp(8) })
        extra?.let { (name, action) ->
            sheet.addView(button(name, glyph = Glyph.PLUS) { dialog.dismiss(); action() },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        dialog.setContentView(sheet)
        dialog.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            setLayout(resources.displayMetrics.widthPixels, -2)
            setGravity(Gravity.BOTTOM)
            setDimAmount(.5f)
        }
        sheetMotion(dialog, sheet)
        dialog.show()
    }

    internal fun label(value: String, size: Int, ink: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(ink)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    /** Bouton pilule : dégradé pour l’action principale, teinte douce sinon, icône facultative. */
    internal fun button(value: String, primary: Boolean = false, glyph: Glyph? = null, action: () -> Unit): android.widget.Button =
        object : android.widget.Button(this) {
            // Bouton désactivé (vérification en cours…) : tout le bouton s’estompe, le texte garde sa couleur.
            // Avant, seul le texte passait en gris et devenait illisible sur le dégradé violet-rose.
            override fun setEnabled(enabled: Boolean) {
                super.setEnabled(enabled)
                alpha = if (enabled) 1f else .55f
            }
        }.apply {
            text = value
            textSize = 14f
            isAllCaps = false
            letterSpacing = 0f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            // Un libellé de bouton tient toujours sur une ligne (évite « Se déconne / cter »).
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minHeight = dp(46)
            minimumHeight = dp(46)
            minWidth = dp(48)
            minimumWidth = dp(48)
            setPadding(dp(if (glyph != null) 16 else 20), 0, dp(20), 0)
            val ink = if (primary) onAccent else textColor
            setTextColor(ink)
            val base = if (primary) GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(fillStart, fillEnd))
                .apply { cornerRadius = dp(PILL).toFloat() } else rounded(surface, PILL)
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x33ffffff), base, rounded(-1, PILL))
            if (glyph != null) {
                setCompoundDrawablesRelativeWithIntrinsicBounds(GlyphDrawable(glyph, ink, dp(18)), null, null, null)
                compoundDrawablePadding = dp(8)
            }
            stateListAnimator = null
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(2), dp(5), dp(6), dp(5)) }
            setOnClickListener { tapped = this; action() }
        }

    internal fun input(hintText: String, value: String = "") = EditText(this).apply {
        hint = hintText
        setText(value)
        setSingleLine(true)
        setTextColor(textColor)
        setHintTextColor(muted)
        textSize = 16f
        minHeight = dp(52)
        background = fieldBackground(16)
        setPadding(dp(16), dp(14), dp(16), dp(14))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(6), 0, dp(6)) }
    }

    private fun ask(title: String, hint: String, limit: Int, done: (String) -> Unit) {
        val field = input(hint)
        field.filters = arrayOf(android.text.InputFilter.LengthFilter(limit))
        confirmSheet(Glyph.LINK, title, "", "Valider", extra = field) {
            field.text.toString().trim().takeIf(String::isNotBlank)?.let(done)
        }
    }

    internal fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        // En sombre, les cartes se détachent du fond par un fin liseré plutôt que par une ombre.
        if (color == card && night) setStroke(dp(1), line)
    }

    /** Fond de champ : liseré discret, liseré violet quand le champ a le focus. */
    internal fun fieldBackground(radius: Int) = android.graphics.drawable.StateListDrawable().apply {
        val focused = GradientDrawable().apply { setColor(surface); cornerRadius = dp(radius).toFloat(); setStroke(dp(2), accent) }
        addState(intArrayOf(android.R.attr.state_focused), focused)
        addState(intArrayOf(android.R.attr.state_activated), focused)
        addState(intArrayOf(), GradientDrawable().apply {
            setColor(surface); cornerRadius = dp(radius).toFloat(); setStroke(dp(1), line)
        })
    }

    private var activeJobs = 0
    private fun <T> task(block: () -> T, reportError: Boolean = true, done: (T) -> Unit) {
        val expected = generation
        if (activeJobs >= 3) { notice("Une recherche est déjà en cours."); return }
        activeJobs++
        worker.execute {
            val result = runCatching(block)
            runOnUiThread {
                activeJobs--
                if (expected == generation && !isDestroyed) {
                    result.onSuccess(done).onFailure {
                        if (reportError) notice(
                            if (it is IllegalStateException) it.message ?: "Chargement impossible."
                            else "Connexion impossible. Réessaie dans un instant."
                        )
                    }
                }
            }
        }
    }

    internal fun notice(message: String, short: Boolean = false) =
        Toast.makeText(this, message, if (short) Toast.LENGTH_SHORT else Toast.LENGTH_LONG).show()

    override fun onBackPressed() {
        navigatingBack = true
        try { goBack() } finally { navigatingBack = false }
    }

    private fun goBack() {
        when {
            directFullscreen -> setDirectFullscreen(false)
            fullscreen != null -> exitFullscreen()
            screen == Screen.WATCH || screen == Screen.SHORT_PLAYER -> show(watchBack, watchBackY)
            screen == Screen.STUDIO -> show(if (studioFromGallery) Screen.CAPTURES else Screen.LIBRARY)
            screen == Screen.CAPTURES -> show(Screen.LIBRARY)
            screen == Screen.CHANNEL -> show(channelBack, channelBackY)
            screen == Screen.SETTINGS && settingsPage != null -> openSettings()
            screen == Screen.SETTINGS -> show(settingsOrigin, settingsOffset)
            screen == Screen.SHORTS && shortSearching -> toggleShortSearch(false)
            screen == Screen.HISTORY -> show(historyBack).also { historyBack = Screen.LIBRARY }
            screen == Screen.LOCAL_PLAYLIST -> show(localPlaylistBack)
            screen == Screen.LOCAL_PLAYLISTS -> show(Screen.LIBRARY)
            screen == Screen.CHANNEL_GROUP -> show(Screen.CHANNEL_GROUPS)
            screen == Screen.CHANNEL_GROUPS -> show(Screen.CHANNELS)
            screen != Screen.HOME -> show(Screen.HOME)
            else -> super.onBackPressed()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("profile_picker", pickerOwner)
        outState.putBoolean("youtube_consent_pending", account.resolving)
        super.onSaveInstanceState(outState)
    }

    @Deprecated("Activity result is used for system authorization and the document provider")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        ProfileImage.entries.firstOrNull { it.request == requestCode }?.let { kind ->
            val owner = pickerOwner
            pickerOwner = null
            if (owner != null && resultCode == RESULT_OK) data?.data?.let { changeProfileImage(owner, kind, it) }
            return
        }
        if (requestCode == YouTubeAccount.AUTHORIZE) account.receive(resultCode, data)
        if (requestCode == Studio.OPEN_VIDEO && resultCode == RESULT_OK) data?.data?.let { studio.open(it) }
        if (resultCode == RESULT_OK) data?.data?.let { uri ->
            when (requestCode) {
                CAPTURE_FOLDER -> {
                    runCatching {
                        contentResolver.takePersistableUriPermission(uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                        library.captureFolder = "tree:$uri"
                        captureFolderRefresh?.invoke()
                        notice("Les captures iront dans ${captureFolderName()}.", short = true)
                    }.onFailure { notice("Ce dossier ne peut pas être utilisé.") }
                }
                EXPORT_DIAGNOSTIC -> writeDiagnostic(uri)
                EXPORT_JSON -> writeExport(uri, json = true)
                EXPORT_CSV -> writeExport(uri, json = false)
                IMPORT_DATA -> readImport(uri)
                AiPanel.PICK_IMAGE -> aiPanel.receiveImage(uri)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        diagnosticMonitor.stop()
        feedPreview.resume(false)
        inForeground = false
        cancelAutomaticAdvance()
        shortPreload?.discard()
        playbackWatch?.interrupt()
        checkpointPlayback()
        backupIfChanged()
        // En picture-in-picture, la vidéo continue dans sa petite fenêtre.
        if (!isInPictureInPictureMode) {
            player?.evaluateJavascript("window.digtubeWatchEnabled = false; window.digtubePause && window.digtubePause()", null)
            player?.onPause()
            direct?.pause()
        }
        studio.pause()
    }

    override fun onResume() {
        super.onResume()
        diagnosticMonitor.start()
        applyAnimationChoice()
        feedPreview.resume(true)
        inForeground = true
        scheduleShortExposures()
        player?.onResume()
        player?.evaluateJavascript("window.digtubeWatchEnabled = true", null)
        if (screen == Screen.SETTINGS) updatePanel.consumePermissionReturn()
        if (screen == Screen.CAPTURES) gallery.reload()
    }

    override fun onDestroy() {
        connection.stop()
        feedPreview.detach()
        leavePlayer()
        shortPreload?.close()
        studio.close()
        if (assistant.isInitialized()) aiPanel.close()
        account.close()
        updatePanel.close()
        worker.shutdownNow()
        rankingWorker.shutdownNow()
        netPool.shutdownNow()
        feedPool.shutdown()
        shortWorker.shutdownNow()
        postReads.shutdownNow()
        postWorker.shutdownNow()
        images.shutdownNow()
        super.onDestroy()
    }
}
