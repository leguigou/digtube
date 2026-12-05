package fr.digtube

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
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
import android.widget.PopupMenu
import android.text.TextUtils
import android.icu.text.RelativeDateTimeFormatter
import java.time.OffsetDateTime
import java.util.Locale
import kotlin.math.roundToInt
import java.util.concurrent.Executors
import kotlin.math.abs

class MainActivity : Activity() {
    internal val ground get() = getColor(R.color.ground)
    internal val surface get() = getColor(R.color.surface)
    internal val textColor get() = getColor(R.color.ink)
    internal val muted get() = getColor(R.color.muted)
    internal val accent get() = getColor(R.color.accent)
    private val onAccent get() = getColor(R.color.on_accent)
    private val accentSurface get() = getColor(R.color.accent_surface)

    private val worker = Executors.newSingleThreadExecutor()
    private val images = Executors.newFixedThreadPool(3)
    private val thumbnails = android.util.LruCache<String, android.graphics.Bitmap>(20)
    private val knownVideos = android.util.LruCache<String, Video>(70)
    private lateinit var library: Library
    private lateinit var account: YouTubeAccount
    private lateinit var updatePanel: UpdatePanel
    private lateinit var frame: FrameLayout
    private lateinit var body: LinearLayout
    private var readingOrigin: ScrollView? = null
    private var restoreScrollY = 0
    private var screen = Screen.HOME
    private var generation = 0
    private var feedCache: List<Video>? = null
    private var searchResults = Page<Video>(emptyList())
    private var query = ""
    private var shortResults = Page<Video>(emptyList())
    private var shortQuery = ""
    private var shortPlaylist = emptyList<Video>()
    private var shortIndex = 0
    private var player: WebView? = null
    private var fullscreen: View? = null
    private var chromeCallback: WebChromeClient.CustomViewCallback? = null
    private lateinit var studio: Studio
    private var touchX = 0f
    private var touchY = 0f
    private var shortGesture = false
    private var shortDragging = false

    private enum class Screen(val title: String) {
        HOME("Accueil"), SHORTS("Shorts"), CHANNELS("Abonnements"), LIBRARY("Vous"), STUDIO("Atelier"),
        SEARCH("Recherche"), SETTINGS("Réglages"), WATCH("Lecture"), SHORT_PLAYER("Shorts")
    }
    private var watchBack = Screen.HOME
    private var watchBackY = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        library = Library(this)
        updatePanel = UpdatePanel(this)
        account = YouTubeAccount(this) {
            if (screen == Screen.LIBRARY || screen == Screen.CHANNELS) {
                show(screen, readingOrigin?.scrollY ?: 0)
            }
        }
        studio = Studio(this)
        window.setDecorFitsSystemWindows(false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        frame = FrameLayout(this)
        frame.setBackgroundColor(ground)
        frame.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val keyboard = insets.getInsets(WindowInsets.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard.bottom))
            insets
        }
        setContentView(frame)
        val localVideo = intent.data?.takeIf { intent.action == Intent.ACTION_VIEW && it.scheme == "content" }
        val awaitingConsent = savedInstanceState?.getBoolean("youtube_consent_pending") == true
        val returningFromInstallPermission = updatePanel.consumePermissionReturn()
        show(when {
            localVideo != null -> Screen.STUDIO
            awaitingConsent -> Screen.LIBRARY
            returningFromInstallPermission -> Screen.SETTINGS
            else -> Screen.HOME
        })
        localVideo?.let(studio::open)
        account.restore(awaitingConsent)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (screen !in listOf(Screen.WATCH, Screen.SHORT_PLAYER, Screen.STUDIO)) show(screen)
    }

    private fun show(next: Screen, scrollY: Int = 0) {
        generation++
        restoreScrollY = scrollY
        screen = next
        leavePlayer()
        updatePanel.detach()
        if (next != Screen.STUDIO) studio.detach()
        frame.removeAllViews()
        frame.setBackgroundColor(if (next == Screen.SHORT_PLAYER) Color.BLACK else ground)
        applyPlayerSystemBars()
        if (next == Screen.SHORT_PLAYER) {
            readingOrigin = null
            return
        }
        val shell = LinearLayout(this).apply {
            orientation = if (resources.configuration.screenWidthDp >= 600) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        }
        frame.addView(shell, FrameLayout.LayoutParams(-1, -1))
        val page = column()
        val rail = navigation()
        if (shell.orientation == LinearLayout.HORIZONTAL) shell.addView(rail, LinearLayout.LayoutParams(dp(108), -1))
        shell.addView(page, if (shell.orientation == LinearLayout.HORIZONTAL) LinearLayout.LayoutParams(0, -1, 1f)
            else LinearLayout.LayoutParams(-1, 0, 1f))
        if (shell.orientation == LinearLayout.VERTICAL && next != Screen.WATCH) {
            shell.addView(rail, LinearLayout.LayoutParams(-1, -2))
        }
        val reading = next == Screen.WATCH
        if (!reading) {
            val header = row().apply {
                setPadding(dp(16), 0, dp(8), 0)
                minimumHeight = dp(58)
            }
            if (next == Screen.HOME) {
                header.addView(ImageView(this).apply { setImageResource(R.drawable.logo) }, LinearLayout.LayoutParams(dp(32), dp(32)))
                val title = label("DigTube", 25, textColor, true)
                title.letterSpacing = -.035f
                title.setPadding(dp(8), 0, 0, 0)
                header.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
                header.addView(iconButton(Glyph.SEARCH, "Rechercher") { show(Screen.SEARCH) })
                header.addView(iconButton(Glyph.SETTINGS, "Réglages") { show(Screen.SETTINGS) })
            } else {
                if (next in listOf(Screen.SEARCH, Screen.SETTINGS, Screen.STUDIO)) {
                    header.addView(iconButton(Glyph.BACK, "Retour") { onBackPressed() })
                }
                header.addView(label(next.title, 22, textColor, true), LinearLayout.LayoutParams(0, -2, 1f))
            }
            page.addView(header)
            page.addView(rule())
        }
        val scroll = ScrollView(this).apply { isFillViewport = true; clipToPadding = false }
        readingOrigin = scroll
        body = column().apply {
            if (!reading) setPadding(dp(16), dp(12), dp(16), dp(20))
        }
        scroll.addView(body, FrameLayout.LayoutParams(-1, -2))
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        when (next) {
            Screen.HOME -> home()
            Screen.SEARCH -> search(false)
            Screen.SHORTS -> shorts()
            Screen.CHANNELS -> channels()
            Screen.LIBRARY -> personal()
            Screen.SETTINGS -> settings()
            Screen.STUDIO -> studio.attach(body)
            Screen.WATCH, Screen.SHORT_PLAYER -> Unit
        }
        restorePosition()
    }

    private fun restorePosition() {
        val position = restoreScrollY
        if (position == 0) return
        val scroll = readingOrigin ?: return
        scroll.post { if (readingOrigin == scroll) scroll.scrollTo(0, position) }
    }

    private fun navigation(): View {
        val compact = resources.configuration.screenWidthDp < 600
        val nav = if (compact) row() else column()
        nav.setBackgroundColor(ground)
        nav.setPadding(dp(4), dp(4), dp(4), dp(4))
        val tabs = listOf(Screen.HOME to Glyph.HOME, Screen.SHORTS to Glyph.SHORTS,
            Screen.CHANNELS to Glyph.CHANNELS, Screen.LIBRARY to Glyph.LIBRARY)
        val selected = when (screen) {
            Screen.WATCH, Screen.SHORT_PLAYER -> watchBack
            Screen.SETTINGS, Screen.STUDIO -> Screen.LIBRARY
            Screen.SEARCH -> Screen.HOME
            else -> screen
        }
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
                setOnClickListener { if (screen != destination) show(destination) }
            }
            val pill = FrameLayout(this).apply {
                if (active) background = rounded(accentSurface, 16)
                addView(icon(glyph, ink), FrameLayout.LayoutParams(dp(23), dp(23), Gravity.CENTER))
            }
            tab.addView(pill, LinearLayout.LayoutParams(dp(55), dp(29)))
            tab.addView(label(destination.title, 11, ink, active).apply {
                gravity = Gravity.CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            nav.addView(tab, if (compact) LinearLayout.LayoutParams(0, -2, 1f) else LinearLayout.LayoutParams(-1, -2))
        }
        return if (compact) column().apply { addView(rule()); addView(nav) } else nav
    }

    private fun sources(): List<String> =
        (library.channels().map(Channel::id) + library.liked().map(Video::channelId))
            .filter(YouTubeLinks::isChannelId).distinct()

    private fun fetchFeed(status: TextView, done: (List<Video>) -> Unit) {
        val catalog = Catalog(library.apiKey)
        val ids = sources().ifEmpty { listOf("UCLA_DiR1FfKNvjuUpBHmylQ", "UC_x5XG1OV2P6uZZ5FSM9Ttw") }
        task({
            ids.take(8).map { runCatching { catalog.uploads(it) } }
        }, reportError = false) { results ->
            val videos = results.flatMap { it.getOrDefault(emptyList()) }
            if (results.any { it.isSuccess }) {
                feedCache = videos
                videos.forEach { knownVideos.put(it.id, it) }
            }
            status.text = if (results.all { it.isFailure }) "Fil indisponible. Réessaie avec Actualiser." else ""
            status.visibility = if (status.text.isEmpty()) View.GONE else View.VISIBLE
            done(videos)
            restorePosition()
        }
    }

    private fun home() {
        val heading = row()
        heading.addView(label(if (sources().isEmpty()) "À découvrir" else "Pour toi", 26, textColor, true),
            LinearLayout.LayoutParams(0, -2, 1f))
        val more = iconButton(Glyph.MORE, "Options du fil")
        more.setOnClickListener {
            popup(more, listOf("Ouvrir un lien" to { openLink(false) }, "Ajouter une chaîne" to { addChannel() },
                "Actualiser" to { feedCache = null; show(Screen.HOME) }))
        }
        heading.addView(more)
        body.addView(heading)
        body.addView(label("Vidéos et Shorts · Source YouTube", 13, muted).apply {
            setPadding(0, 0, 0, dp(10))
        })
        val shelf = column()
        body.addView(shelf)
        val cached = feedCache
        if (cached != null) {
            renderFeed(shelf, cached)
        } else {
            val status = label("Chargement du fil…", 15, muted)
            body.addView(status)
            fetchFeed(status) { videos -> renderFeed(shelf, videos) }
        }
    }

    private fun savedShorts(videos: List<Video>): List<Video> {
        val saved = library.shorts().map { knownVideos.get(it.id)?.copy(explicitShort = true) ?: it }
        return library.rank(videos.filter(Video::explicitShort) + saved)
    }

    private fun renderFeed(list: LinearLayout, videos: List<Video>) {
        val ranked = library.rank(videos.sortedByDescending(Video::published)).filterNot(Video::explicitShort)
        ranked.firstOrNull()?.let { card(list, it, Screen.HOME) }
        val clips = savedShorts(videos)
        if (clips.isNotEmpty()) shortGrid(list, clips, "Shorts", Screen.HOME, limit = 4) { show(Screen.SHORTS) }
        ranked.drop(1).take(23).forEach { card(list, it, Screen.HOME) }
        if (ranked.isEmpty() && clips.isEmpty()) {
            section(list, "Ton fil", "Tu peux ajouter une chaîne ou ouvrir une vidéo YouTube directement.")
            list.addView(button("Ajouter une chaîne", true) { addChannel() })
            list.addView(button("Ouvrir un lien") { openLink(false) })
        }
    }

    private fun search(short: Boolean) {
        val currentQuery = if (short) shortQuery else query
        val currentResults = if (short) shortResults else searchResults
        val field = input(if (short) "Sujet ou mot-clé" else "Rechercher sur YouTube", currentQuery)
        body.addView(field)
        val find = button("Chercher", true) { find(field.text.toString(), short, false) }
        body.addView(find)
        field.setSingleLine(true)
        field.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        field.setOnEditorActionListener { _, _, _ -> find.performClick(); true }
        if (library.apiKey.isBlank()) {
            section(body, "Recherche YouTube", "Une clé YouTube Data API est requise pour la recherche. Les liens directs fonctionnent sans clé.")
            body.addView(button("Configurer la clé") { show(Screen.SETTINGS) })
            return
        }
        if (currentQuery.isBlank()) return
        section(body, if (short) "Vidéos courtes" else "Résultats", "Source · YouTube")
        if (currentResults.items.isEmpty()) body.addView(label("Aucun résultat sur cette page.", 15, muted))
        val ranked = library.rank(currentResults.items)
        if (short) shortGrid(body, ranked, null, Screen.SHORTS)
        else ranked.forEach { card(body, it, Screen.SEARCH) }
        if (currentResults.next != null) body.addView(button("Charger la suite") { find(currentQuery, short, true) })
    }

    private fun find(raw: String, short: Boolean, more: Boolean) {
        val term = raw.trim()
        if (term.isBlank()) return
        if (!short) YouTubeLinks.video(term)?.let { watch(it, Screen.SEARCH); return }
        val old = if (short) shortResults else searchResults
        val catalog = Catalog(library.apiKey)
        task({ catalog.search(term, short, if (more) old.next else null) }) { page ->
            val result = Page((if (more) old.items + page.items else page.items).distinctBy(Video::id), page.next)
            if (short) { shortQuery = term; shortResults = result } else { query = term; searchResults = result }
            show(if (short) Screen.SHORTS else Screen.SEARCH)
        }
    }

    private fun shorts() {
        val grid = column()
        body.addView(grid)
        fun render(videos: List<Video>) {
            grid.removeAllViews()
            val clips = savedShorts(videos)
            if (clips.isEmpty()) section(grid, "Mes Shorts", "Ajoute un lien ou suis une chaîne qui publie des Shorts.")
            else shortGrid(grid, clips, "Shorts", Screen.SHORTS, limit = 20)
        }
        render(feedCache.orEmpty())
        if (feedCache == null) {
            val loading = label("Chargement des Shorts…", 14, muted)
            body.addView(loading)
            fetchFeed(loading, ::render)
        }
        body.addView(button("Ajouter un lien Shorts", true) { openLink(true) })
        gap(body)
        section(body, "Explorer les vidéos courtes", "Les résultats peuvent inclure des vidéos classiques de trois minutes ou moins.")
        search(true)
    }

    private fun personal() {
        youtubeAccountPanel()
        body.addView(button("Atelier image par image", true) { show(Screen.STUDIO) })
        body.addView(button("Ouvrir un lien") { openLink(false) })
        body.addView(button("Réglages") { show(Screen.SETTINGS) })
        gap(body)
        section(body, "J’aime", null)
        val liked = library.liked().take(20)
        if (liked.isEmpty()) body.addView(label("Tes vidéos aimées apparaîtront ici.", 14, muted))
        liked.forEach {
            val video = knownVideos.get(it.id) ?: it
            if (video.title.isBlank()) body.addView(button(video.label) { watch(video, Screen.LIBRARY) })
            else card(body, video, Screen.LIBRARY)
        }
    }

    private fun youtubeAccountPanel() {
        val panel = column().apply {
            background = rounded(surface, 16)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val profile = account.profile
        val title = profile?.channels?.joinToString(" · ", transform = Channel::name).orEmpty()
        section(panel, "Compte YouTube", when {
            profile != null -> title.ifBlank { "Connecté à YouTube" }
            account.loading -> "Connexion à Google en cours…"
            else -> "Retrouve ta chaîne et tes abonnements YouTube."
        })
        if (profile == null) {
            panel.addView(button("Se connecter avec Google", true) { account.connect() }.apply {
                isEnabled = !account.loading
            })
            account.message?.let { panel.addView(label(it, 14, muted)) }
            accountDetail(panel)
        } else {
            panel.addView(button("Voir mes abonnements") { show(Screen.CHANNELS) })
            panel.addView(button("Se déconnecter") { account.disconnect() })
        }
        body.addView(panel)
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

    private fun openShorts(videos: List<Video>, index: Int, from: Screen = screen) {
        shortPlaylist = videos
        shortIndex = index
        watch(videos[index], from, true)
    }

    private fun moveShort(delta: Int) {
        val next = shortIndex + delta
        if (next !in shortPlaylist.indices) {
            notice(if (delta > 0) "Dernière vidéo de cette liste." else "Première vidéo de cette liste.")
            return
        }
        shortIndex = next
        watch(shortPlaylist[next], watchBack, true)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val web = player
        if (screen != Screen.SHORT_PLAYER || fullscreen != null || web == null) {
            return super.dispatchTouchEvent(event)
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val position = IntArray(2)
                web.getLocationOnScreen(position)
                touchX = event.rawX
                touchY = event.rawY
                shortGesture = touchX >= position[0] && touchX < position[0] + web.width &&
                    touchY >= position[1] && touchY < position[1] + web.height
                shortDragging = false
            }
            MotionEvent.ACTION_MOVE -> if (shortGesture) {
                val dy = event.rawY - touchY
                if (!shortDragging && abs(dy) >= dp(24) && abs(dy) > abs(event.rawX - touchX) * 2) {
                    val cancel = MotionEvent.obtain(event)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                    shortDragging = true
                }
                if (shortDragging) return true
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                val consumed = shortDragging
                shortGesture = false
                shortDragging = false
                if (consumed) return true
            }
            MotionEvent.ACTION_UP -> {
                val wasDragging = shortDragging
                val dy = event.rawY - touchY
                shortGesture = false
                shortDragging = false
                if (wasDragging) {
                    if (abs(dy) >= dp(76)) moveShort(if (dy < 0) 1 else -1)
                    return true
                }
            }
        }
        return super.dispatchTouchEvent(event)
    }

    private fun channels() {
        youtubeSubscriptions()
        section(body, "Chaînes suivies dans DigTube", null)
        body.addView(button("Ajouter une chaîne", true) { addChannel() })
        gap(body)
        library.channels().forEach { channel ->
            val line = row()
            val name = label(channel.name, 17, textColor, true).apply { gravity = Gravity.CENTER_VERTICAL; minHeight = dp(52) }
            line.addView(name, LinearLayout.LayoutParams(0, -2, 1f))
            line.addView(button("Retirer") {
                library.unfollow(channel.id)
                feedCache = null
                show(Screen.CHANNELS)
            })
            body.addView(line)
        }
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
            val line = row()
            val name = label(channel.name, 16, textColor, true).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
            }
            line.addView(name, LinearLayout.LayoutParams(0, -2, 1f))
            line.addView(button(if (channel.id in followed) "Suivie" else "Suivre") {
                library.follow(channel)
                feedCache = null
                show(Screen.CHANNELS, readingOrigin?.scrollY ?: 0)
            }.apply { isEnabled = channel.id !in followed })
            body.addView(line)
        }
        account.message?.let { body.addView(label(it, 14, muted)) }
        accountDetail(body)
        if (account.loading) {
            body.addView(label("Chargement des abonnements…", 14, muted))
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

    private fun openLink(short: Boolean) {
        ask(if (short) "Ajouter un Short" else "Ouvrir une vidéo", "Lien YouTube", limit = 500) { input ->
            val parsed = YouTubeLinks.video(input)
            if (parsed == null || (short && !parsed.explicitShort)) {
                notice(if (short) "Colle un lien youtube.com/shorts/…" else "Lien vidéo YouTube invalide.")
                return@ask
            }
            if (short) {
                library.saveShort(parsed)
                openShorts(library.shorts(), 0)
            } else {
                watch(parsed, screen)
            }
        }
    }

    private fun createPlayer(): WebView {
        val web = WebView(this)
        player = web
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
                if (request.hasGesture() && uri.scheme == "https") openExternal(uri)
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (fullscreen != null) { callback.onCustomViewHidden(); return }
                frame.getChildAt(0).visibility = View.GONE
                fullscreen = view
                chromeCallback = callback
                frame.addView(view, FrameLayout.LayoutParams(-1, -1))
                applyPlayerSystemBars()
            }

            override fun onHideCustomView() = exitFullscreen()
        }
        return web
    }

    private fun startPlayback(web: WebView, video: Video) {
        web.post {
            if (player == web) {
                web.loadUrl("https://www.youtube.com/embed/${video.id}?playsinline=1&rel=0&autoplay=1",
                    mapOf("Referer" to "https://$packageName"))
            }
        }
    }

    private fun watch(video: Video, from: Screen, short: Boolean = false) {
        if (!short && video.explicitShort) {
            val playlist = (listOf(video) + savedShorts(feedCache.orEmpty())).distinctBy(Video::id)
            openShorts(playlist, 0, from)
            return
        }
        if (screen != Screen.WATCH && screen != Screen.SHORT_PLAYER) watchBackY = readingOrigin?.scrollY ?: 0
        watchBack = from
        show(if (short) Screen.SHORT_PLAYER else Screen.WATCH)
        val web = createPlayer()
        if (short) {
            showShortPlayer(web, video)
            startPlayback(web, video)
            return
        }

        val viewport = MediaFrame(16f / 9f, dp(200), dp(378))
        viewport.setBackgroundColor(Color.BLACK)
        viewport.addView(web, FrameLayout.LayoutParams(-1, -1))
        body.addView(viewport, LinearLayout.LayoutParams(-1, -2))
        startPlayback(web, video)

        val panel = column().apply { setPadding(dp(16), dp(14), dp(16), dp(20)) }
        body.addView(panel)
        val heading = label(video.label, 23, textColor, true)
        panel.addView(heading)
        val attribution = label(metadata(video), 14, muted).apply { setPadding(0, dp(4), 0, dp(10)) }
        panel.addView(attribution)
        var current = video
        val creator = row()
        val name = label(video.channel.ifBlank { "YouTube" }, 15, textColor, true)
        creator.addView(name, LinearLayout.LayoutParams(0, -2, 1f))
        val actions = row()
        val like = button(likeLabel(video.id), true) {
            library.toggleLike(current)
            feedCache = null
            (actions.getChildAt(0) as TextView).text = likeLabel(current.id)
        }
        val follow = button("Suivre") {
            val id = current.channelId
            if (library.channels().any { it.id == id }) library.unfollow(id)
            else library.follow(Channel(id, current.channel.ifBlank { id }))
            feedCache = null
            (creator.getChildAt(1) as TextView).text = followLabel(id)
        }
        follow.text = followLabel(video.channelId)
        follow.visibility = if (YouTubeLinks.isChannelId(video.channelId)) View.VISIBLE else View.GONE
        creator.addView(follow)
        panel.addView(creator)
        actions.addView(like)
        actions.addView(button("Partager") { share(current) })
        val options = iconButton(Glyph.MORE, "Options de lecture")
        options.setOnClickListener {
            popup(options, listOf("Ouvrir sur YouTube" to { openExternal(videoUri(current)) }))
        }
        actions.addView(options)
        panel.addView(actions)
        resolveVideo(video) { details ->
            current = details
            heading.text = current.label
            name.text = current.channel.ifBlank { "YouTube" }
            attribution.text = metadata(current)
            follow.visibility = if (YouTubeLinks.isChannelId(current.channelId)) View.VISIBLE else View.GONE
            follow.text = followLabel(current.channelId)
        }
        comments(panel, video)
        val moreVideos = library.rank(feedCache.orEmpty() + searchResults.items)
            .filter { it.id != video.id && !it.explicitShort }.take(8)
        if (moreVideos.isNotEmpty()) {
            gap(panel)
            section(panel, "À regarder ensuite", null)
            moreVideos.forEach { card(panel, it, from) }
        }
    }

    private fun showShortPlayer(web: WebView, video: Video) {
        val background = 0xff101217.toInt()
        val foreground = Color.WHITE
        val secondary = 0xffc7c9d2.toInt()
        val chrome = column().apply { setBackgroundColor(background) }
        frame.addView(chrome, FrameLayout.LayoutParams(-1, -1))

        val header = row().apply { setPadding(dp(6), 0, dp(6), 0) }
        header.addView(iconButton(Glyph.BACK, "Retour", foreground) { onBackPressed() })
        val creator = label(video.channel.ifBlank { "YouTube" }, 14, secondary, true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(4), 0, dp(4), 0)
        }
        header.addView(creator, LinearLayout.LayoutParams(0, -2, 1f))
        val options = iconButton(Glyph.MORE, "Options du Short", foreground)
        header.addView(options)
        chrome.addView(header)
        chrome.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))

        val footer = row().apply { setPadding(dp(14), dp(3), dp(6), dp(3)) }
        val title = label(video.label, 14, foreground, true).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, dp(6), 0)
        }
        footer.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        val like = iconButton(Glyph.HEART, likeLabel(video.id), foreground)
        val likeImage = like.getChildAt(0) as ImageView
        fun updateLike() {
            val liked = library.isLiked(video.id)
            like.isSelected = liked
            like.contentDescription = likeLabel(video.id)
            likeImage.setImageDrawable(GlyphDrawable(if (liked) Glyph.HEART_FILLED else Glyph.HEART,
                if (liked) 0xffbac6ff.toInt() else foreground))
        }

        var current = video
        like.setOnClickListener {
            library.toggleLike(current)
            feedCache = null
            updateLike()
        }
        updateLike()
        footer.addView(like)
        footer.addView(iconButton(Glyph.SHARE, "Partager", foreground) { share(current) })
        chrome.addView(footer)

        options.setOnClickListener {
            val actions = buildList<Pair<String, () -> Unit>> {
                if (shortIndex > 0) add("Short précédent" to { moveShort(-1) })
                if (shortIndex < shortPlaylist.lastIndex) add("Short suivant" to { moveShort(1) })
                if (YouTubeLinks.isChannelId(current.channelId)) {
                    val channel = Channel(current.channelId, current.channel.ifBlank { current.channelId })
                    val isFollowed = library.channels().any { it.id == channel.id }
                    add((if (isFollowed) "Se désabonner dans DigTube" else "Suivre dans DigTube") to {
                        if (isFollowed) library.unfollow(channel.id) else library.follow(channel)
                        feedCache = null
                    })
                }
                add("Ouvrir sur YouTube" to { openExternal(videoUri(current)) })
            }
            popup(options, actions)
        }

        resolveVideo(video) { details ->
            current = details
            creator.text = current.channel.ifBlank { "YouTube" }
            title.text = current.label
        }
    }

    private fun resolveVideo(video: Video, update: (Video) -> Unit) {
        if (video.channelId.isNotBlank() && video.title.isNotBlank()) return
        val catalog = Catalog(library.apiKey)
        task({ catalog.details(video) }, reportError = false) { details ->
            if (details != null) {
                val resolved = details.copy(explicitShort = video.explicitShort)
                knownVideos.put(resolved.id, resolved)
                library.enrichLike(resolved)
                update(resolved)
            }
        }
    }

    private fun followLabel(id: String) = if (library.channels().any { it.id == id }) "Suivi" else "Suivre"

    private fun comments(parent: LinearLayout, video: Video) {
        val box = column().apply {
            background = ripple(surface, 14)
            isFocusable = true
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setOnClickListener { openExternal(videoUri(video)) }
        }
        box.addView(label("Commentaires", 16, textColor, true))
        val preview = label("Voir sur YouTube", 14, muted).apply {
            setPadding(0, dp(4), 0, 0)
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
        }
        box.addView(preview)
        parent.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        if (library.apiKey.isNotBlank()) {
            val catalog = Catalog(library.apiKey)
            task({ catalog.commentPreview(video.id) }, reportError = false) { comment ->
                if (comment != null) preview.text = listOf(comment.author, comment.text)
                    .filter(String::isNotBlank).joinToString(" · ")
            }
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

    private fun likeLabel(id: String) = if (library.isLiked(id)) "Aimée · retirer" else "J’aime"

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
        val controller = window.insetsController ?: return
        val immersive = screen == Screen.SHORT_PLAYER || fullscreen != null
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
        if (hasFocus && (screen == Screen.SHORT_PLAYER || fullscreen != null)) applyPlayerSystemBars()
    }

    private fun leavePlayer() {
        exitFullscreen()
        player?.let {
            (it.parent as? android.view.ViewGroup)?.removeView(it)
            it.destroy()
        }
        player = null
    }

    private fun settings() {
        val updates = column()
        body.addView(updates)
        updatePanel.attach(updates)
        body.addView(rule())
        gap(body)
        hero("YouTube Data API", "La clé sert à rechercher et à ajouter des chaînes par @nom. Les liens vidéo directs fonctionnent sans clé.")
        val key = input("Clé API", library.apiKey)
        key.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        body.addView(key)
        body.addView(button("Enregistrer", true) {
            library.apiKey = key.text.toString()
            feedCache = null
            query = ""; shortQuery = ""
            searchResults = Page(emptyList()); shortResults = Page(emptyList())
            show(Screen.HOME)
        })
        body.addView(button("Documentation YouTube") {
            openExternal(Uri.parse("https://developers.google.com/youtube/v3/getting-started"))
        })
    }

    private fun openExternal(uri: Uri) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
            .onFailure { notice("Aucune application ne peut ouvrir ce lien.") }
    }

    private fun card(list: LinearLayout, video: Video, from: Screen) {
        val item = column()
        val cover = MediaFrame(16f / 9f, maxHeight = dp(360)).apply {
            background = rounded(surface, 16)
            clipToOutline = true
            isFocusable = true
            contentDescription = video.label
            setOnClickListener { watch(video, from) }
        }
        cover.addView(thumbnail(video), FrameLayout.LayoutParams(-1, -1))
        video.seconds?.takeIf { it > 0 }?.let { seconds ->
            val duration = label(durationLabel(seconds), 12, android.graphics.Color.WHITE, true).apply {
                background = rounded(0xd91b1d25.toInt(), 6)
                setPadding(dp(6), dp(3), dp(6), dp(3))
            }
            cover.addView(duration, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
                marginEnd = dp(8)
                bottomMargin = dp(8)
            })
        }
        item.addView(cover, LinearLayout.LayoutParams(-1, -2))
        val info = row().apply {
            gravity = Gravity.TOP
            setPadding(0, dp(9), 0, dp(2))
        }
        val mark = label(video.channel.trim().take(1).uppercase(Locale.ROOT).ifBlank { "Y" }, 14, accent, true).apply {
            gravity = Gravity.CENTER
            background = rounded(accentSurface, 18)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        info.addView(mark, LinearLayout.LayoutParams(dp(35), dp(35)).apply { marginEnd = dp(10); topMargin = dp(2) })
        val copy = column().apply {
            setOnClickListener { watch(video, from) }
            addView(label(video.label, 17, textColor, true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
            addView(label(metadata(video), 13, muted).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
        }
        info.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        info.addView(videoMenu(video))
        item.addView(info)
        list.addView(item, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16); topMargin = dp(8) })
    }

    private fun shortGrid(parent: LinearLayout, videos: List<Video>, title: String?, from: Screen,
                          limit: Int = 20, more: (() -> Unit)? = null) {
        if (videos.isEmpty()) return
        if (title != null) {
            val head = row()
            head.addView(icon(Glyph.SHORTS, accent), LinearLayout.LayoutParams(dp(26), dp(26)))
            head.addView(label(title, 24, textColor, true).apply { setPadding(dp(8), 0, 0, 0) },
                LinearLayout.LayoutParams(0, -2, 1f))
            if (more != null) head.addView(button("Voir tout", action = more))
            parent.addView(head)
        }
        val columns = if (resources.configuration.screenWidthDp >= 720) 4 else 2
        videos.take(limit).chunked(columns).forEachIndexed { rowIndex, entries ->
            val line = row().apply { gravity = Gravity.TOP }
            for (slot in 0 until columns) {
                val video = entries.getOrNull(slot)
                val cell = if (video == null) View(this) else shortTile(video) {
                    val playlist = videos.map { candidate ->
                        knownVideos.get(candidate.id)?.copy(explicitShort = candidate.explicitShort) ?: candidate
                    }
                    openShorts(playlist, rowIndex * columns + slot, from)
                }
                line.addView(cell, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (slot > 0) marginStart = dp(8)
                })
            }
            parent.addView(line, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        gap(parent)
    }

    private fun shortTile(video: Video, play: () -> Unit): View {
        val tile = MediaFrame(2f / 3f).apply {
            background = rounded(0xff30384f.toInt(), 15)
            clipToOutline = true
            isFocusable = true
            contentDescription = video.label
            setOnClickListener { play() }
        }
        tile.addView(thumbnail(video), FrameLayout.LayoutParams(-1, -1))
        val shade = View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(android.graphics.Color.TRANSPARENT, 0xe9181b26.toInt()))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        tile.addView(shade, FrameLayout.LayoutParams(-1, dp(102), Gravity.BOTTOM))
        val title = label(video.label, 15, android.graphics.Color.WHITE, true).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        tile.addView(title, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            setMargins(dp(10), 0, dp(10), dp(11))
        })
        if (video.title.isBlank()) {
            val catalog = Catalog(library.apiKey)
            images.execute {
                runCatching { catalog.details(video) }.getOrNull()?.let { info ->
                    knownVideos.put(info.id, info)
                    runOnUiThread {
                        if (tile.isAttachedToWindow) {
                            title.text = info.label
                            tile.contentDescription = info.label
                        }
                    }
                }
            }
        }
        return tile
    }

    private fun videoMenu(video: Video): View {
        val menu = iconButton(Glyph.MORE, "Options pour ${video.label}")
        menu.setOnClickListener {
            popup(menu, listOf(
                (if (library.isLiked(video.id)) "Retirer des J’aime" else "Ajouter aux J’aime") to {
                    library.toggleLike(video)
                    feedCache = null
                },
                "Partager" to { share(video) },
                "Ouvrir sur YouTube" to { openExternal(videoUri(video)) }
            ))
        }
        return menu
    }

    private fun metadata(video: Video): String {
        val published = runCatching { OffsetDateTime.parse(video.published).toInstant().toEpochMilli() }.getOrNull()
        val relative = published?.let(::relativeDate).orEmpty()
        val views = video.views?.let {
            val formatter = android.icu.text.CompactDecimalFormat.getInstance(Locale.FRENCH,
                android.icu.text.CompactDecimalFormat.CompactStyle.SHORT)
            if (it == 1L) "1 vue" else "${formatter.format(it)} vues"
        }.orEmpty()
        return listOf(video.channel.ifBlank { "YouTube" }, views, relative).filter(String::isNotBlank).joinToString(" · ")
    }

    private fun relativeDate(publishedAt: Long): String {
        val elapsed = (System.currentTimeMillis() - publishedAt).coerceAtLeast(0) / 60_000
        val formatter = RelativeDateTimeFormatter.getInstance(Locale.FRENCH)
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

    private fun thumbnail(video: Video): ImageView {
        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val url = video.thumbnail.takeIf { it.startsWith("https://") }
            ?: "https://i.ytimg.com/vi/${video.id}/hqdefault.jpg"
        val existing = thumbnails.get(url)
        if (existing != null) image.setImageBitmap(existing)
        else images.execute {
            runCatching { connect(url) { BitmapFactory.decodeStream(it) } }.getOrNull()?.let { bitmap ->
                thumbnails.put(url, bitmap)
                runOnUiThread { if (image.isAttachedToWindow) image.setImageBitmap(bitmap) }
            }
        }
        return image
    }

    private inner class MediaFrame(private val ratio: Float, private val minHeight: Int = 0,
                                   private val maxHeight: Int = Int.MAX_VALUE) : FrameLayout(this) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val desired = (width / ratio).roundToInt().coerceIn(minHeight, maxHeight)
            val height = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY)
                MeasureSpec.getSize(heightMeasureSpec) else resolveSize(desired, heightMeasureSpec)
            super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        }
    }

    private fun popup(anchor: View, options: List<Pair<String, () -> Unit>>) {
        val menu = PopupMenu(this, anchor)
        options.forEachIndexed { index, option -> menu.menu.add(0, index, index, option.first) }
        menu.setOnMenuItemClickListener { item -> options[item.itemId].second(); true }
        menu.show()
    }

    private fun icon(glyph: Glyph, ink: Int) = ImageView(this).apply {
        setImageDrawable(GlyphDrawable(glyph, ink))
        scaleType = ImageView.ScaleType.FIT_XY
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun iconButton(glyph: Glyph, name: String, ink: Int = textColor,
                           action: (() -> Unit)? = null) = FrameLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        addView(icon(glyph, ink), FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        background = ripple(android.graphics.Color.TRANSPARENT, 14)
        contentDescription = name
        isFocusable = true
        action?.let { setOnClickListener { it() } }
    }

    private fun ripple(base: Int, radius: Int) = android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(0x263446a3), rounded(base, radius), rounded(-1, radius)
    )

    private fun rule() = View(this).apply {
        setBackgroundColor(getColor(R.color.line))
        layoutParams = LinearLayout.LayoutParams(-1, dp(1))
    }

    private fun hero(title: String, detail: String) {
        val panel = column()
        panel.background = rounded(accentSurface, 16)
        panel.setPadding(dp(18), dp(18), dp(18), dp(18))
        panel.addView(label(title, 34, accent, true))
        val copy = label(detail, 16, textColor)
        copy.setPadding(0, dp(5), 0, 0)
        panel.addView(copy)
        body.addView(panel)
        gap(body)
    }

    internal fun section(parent: LinearLayout, title: String, detail: String?) {
        parent.addView(label(title, 21, textColor, true))
        if (detail != null) {
            val copy = label(detail, 15, muted)
            copy.setPadding(0, dp(4), 0, dp(8))
            parent.addView(copy)
        }
    }

    internal fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
    internal fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    internal fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    internal fun gap(parent: LinearLayout) { parent.addView(View(this), LinearLayout.LayoutParams(1, dp(14))) }
    internal fun label(value: String, size: Int, ink: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(ink)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    internal fun button(value: String, primary: Boolean = false, action: () -> Unit) =
        android.widget.Button(this).apply {
            text = value
            textSize = 14f
            isAllCaps = false
            gravity = Gravity.CENTER
            minHeight = dp(48)
            minimumWidth = dp(48)
            setPadding(dp(10), 0, dp(10), 0)
            val color = if (primary) accent else surface
            val states = arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf())
            setTextColor(android.content.res.ColorStateList(states, intArrayOf(muted, if (primary) onAccent else textColor)))
            background = ripple(color, 14)
            stateListAnimator = null
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(2), dp(4), dp(4), dp(4)) }
            setOnClickListener { action() }
        }

    private fun input(hintText: String, value: String = "") = EditText(this).apply {
        hint = hintText
        setText(value)
        setSingleLine(true)
        setTextColor(textColor)
        setHintTextColor(muted)
        minHeight = dp(52)
    }

    private fun ask(title: String, hint: String, limit: Int, done: (String) -> Unit) {
        val field = input(hint)
        field.filters = arrayOf(android.text.InputFilter.LengthFilter(limit))
        val box = column().apply { setPadding(dp(22), dp(10), dp(22), 0); addView(field) }
        AlertDialog.Builder(this).setTitle(title).setView(box).setNegativeButton("Annuler", null)
            .setPositiveButton("Valider") { _, _ ->
                field.text.toString().trim().takeIf(String::isNotBlank)?.let(done)
            }.show()
    }

    internal fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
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

    internal fun notice(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    override fun onBackPressed() {
        when {
            fullscreen != null -> exitFullscreen()
            screen == Screen.WATCH || screen == Screen.SHORT_PLAYER -> show(watchBack, watchBackY)
            screen == Screen.STUDIO -> show(Screen.LIBRARY)
            screen != Screen.HOME -> show(Screen.HOME)
            else -> super.onBackPressed()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("youtube_consent_pending", account.resolving)
        super.onSaveInstanceState(outState)
    }

    @Deprecated("Activity result is used for system authorization and the document provider")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == YouTubeAccount.AUTHORIZE) account.receive(resultCode, data)
        if (requestCode == Studio.OPEN_VIDEO && resultCode == RESULT_OK) data?.data?.let(studio::open)
    }

    override fun onPause() {
        super.onPause()
        player?.onPause()
        studio.pause()
    }

    override fun onResume() {
        super.onResume()
        player?.onResume()
        if (screen == Screen.SETTINGS) updatePanel.consumePermissionReturn()
    }

    override fun onDestroy() {
        leavePlayer()
        studio.close()
        account.close()
        updatePanel.close()
        worker.shutdownNow()
        images.shutdownNow()
        super.onDestroy()
    }
}