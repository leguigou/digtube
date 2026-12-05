package fr.digtube

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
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
import java.util.concurrent.Executors
import kotlin.math.abs

class MainActivity : Activity() {
    internal val ground = 0xff111510.toInt()
    internal val surface = 0xff20261e.toInt()
    internal val textColor = 0xffeff2e7.toInt()
    internal val muted = 0xffbdc8b7.toInt()
    internal val accent = 0xffbdf37a.toInt()

    private val worker = Executors.newSingleThreadExecutor()
    private val images = Executors.newFixedThreadPool(3)
    private val thumbnails = android.util.LruCache<String, android.graphics.Bitmap>(20)
    private lateinit var library: Library
    private lateinit var frame: FrameLayout
    private lateinit var body: LinearLayout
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

    private enum class Screen(val title: String) {
        HOME("Pour toi"), SHORTS("Shorts"), CHANNELS("Chaînes"), STUDIO("Atelier"),
        SEARCH("Recherche"), SETTINGS("Réglages"), WATCH("Lecture"), SHORT_PLAYER("Shorts")
    }
    private var watchBack = Screen.HOME

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        library = Library(this)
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
        show(if (localVideo == null) Screen.HOME else Screen.STUDIO)
        localVideo?.let(studio::open)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (screen !in listOf(Screen.WATCH, Screen.SHORT_PLAYER, Screen.STUDIO)) show(screen)
    }

    private fun show(next: Screen) {
        generation++
        screen = next
        leavePlayer()
        if (next != Screen.STUDIO) studio.detach()
        frame.removeAllViews()
        val shell = LinearLayout(this).apply {
            orientation = if (resources.configuration.screenWidthDp >= 600) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        }
        frame.addView(shell, FrameLayout.LayoutParams(-1, -1))
        val page = column()
        val rail = navigation()
        if (shell.orientation == LinearLayout.HORIZONTAL) shell.addView(rail, LinearLayout.LayoutParams(dp(108), -1))
        shell.addView(page, if (shell.orientation == LinearLayout.HORIZONTAL) LinearLayout.LayoutParams(0, -1, 1f)
            else LinearLayout.LayoutParams(-1, 0, 1f))
        if (shell.orientation == LinearLayout.VERTICAL && next !in listOf(Screen.WATCH, Screen.SHORT_PLAYER)) {
            shell.addView(rail, LinearLayout.LayoutParams(-1, -2))
        }
        val header = row()
        header.gravity = Gravity.CENTER_VERTICAL
        header.setPadding(dp(20), dp(6), dp(14), dp(6))
        if (next == Screen.HOME) {
            header.addView(ImageView(this).apply { setImageResource(fr.digtube.R.drawable.logo) }, LinearLayout.LayoutParams(dp(36), dp(36)))
            val title = label("DigTube", 23, textColor, true)
            title.setPadding(dp(10), 0, 0, 0)
            header.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        } else {
            if (next in listOf(Screen.WATCH, Screen.SHORT_PLAYER, Screen.SEARCH, Screen.SETTINGS)) {
                header.addView(button("Retour") { onBackPressed() })
            }
            if (next in listOf(Screen.WATCH, Screen.SHORT_PLAYER, Screen.SEARCH, Screen.SETTINGS, Screen.STUDIO)) {
                header.addView(label(next.title, 22, textColor, true), LinearLayout.LayoutParams(0, -2, 1f))
            }
        }
        if (next == Screen.HOME) header.addView(button("Réglages") { show(Screen.SETTINGS) })
        page.addView(header)
        val scroll = ScrollView(this).apply { isFillViewport = true; clipToPadding = false }
        body = column().apply { setPadding(dp(20), dp(12), dp(20), dp(22)) }
        scroll.addView(body, FrameLayout.LayoutParams(-1, -2))
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        when (next) {
            Screen.HOME -> home()
            Screen.SEARCH -> search(false)
            Screen.SHORTS -> shorts()
            Screen.CHANNELS -> channels()
            Screen.SETTINGS -> settings()
            Screen.STUDIO -> studio.attach(body)
            Screen.WATCH, Screen.SHORT_PLAYER -> Unit
        }
    }

    private fun navigation(): LinearLayout {
        val compact = resources.configuration.screenWidthDp < 600
        val nav = if (compact) row() else column()
        nav.setBackgroundColor(surface)
        nav.setPadding(dp(4), dp(6), dp(4), dp(6))
        listOf(Screen.HOME, Screen.SHORTS, Screen.CHANNELS, Screen.STUDIO).forEach { destination ->
            val tab = button(destination.title, screen == destination) { show(destination) }
            tab.isSelected = screen == destination
            tab.setPadding(dp(2), 0, dp(2), 0)
            nav.addView(tab, if (compact) LinearLayout.LayoutParams(0, dp(52), 1f) else LinearLayout.LayoutParams(-1, dp(52)))
        }
        return nav
    }

    private fun home() {
        hero("Pour toi", "Tes chaînes et tes « J’aime » façonnent ce fil.")
        val actions = row()
        actions.addView(button("Rechercher", true) { show(Screen.SEARCH) })
        actions.addView(button("Ouvrir un lien") { openLink(false) })
        body.addView(actions)
        gap(body)
        val shelf = column()
        body.addView(shelf)
        val sources = (library.channels().map(Channel::id) + library.liked().map(Video::channelId))
            .filter(YouTubeLinks::isChannelId).distinct()
        when {
            sources.isEmpty() -> {
                section(shelf, "Ton fil commence ici", "Ajoute une chaîne pour retrouver ses publications ici.")
                shelf.addView(button("Ajouter une chaîne", true) { addChannel() })
            }
            feedCache != null -> renderFeed(shelf, feedCache.orEmpty())
            else -> {
                val status = label("Chargement des publications…", 15, muted)
                shelf.addView(status)
                val catalog = Catalog(library.apiKey)
                task({
                    val results = sources.take(8).map { runCatching { catalog.uploads(it) } }
                    if (results.all { it.isFailure }) throw results.first().exceptionOrNull()!!
                    results.flatMap { it.getOrDefault(emptyList()) } to results.count { it.isFailure }
                }) { (videos, failures) ->
                    feedCache = videos
                    shelf.removeAllViews()
                    if (failures > 0) shelf.addView(label("$failures chaîne(s) temporairement indisponible(s).", 14, muted))
                    renderFeed(shelf, videos)
                }
            }
        }
        gap(body)
        section(body, "J’aime", null)
        library.liked().take(20).forEach { video ->
            body.addView(button("Vidéo · ${video.id}") { watch(video, Screen.HOME) })
        }
        if (library.liked().isEmpty()) body.addView(label("Tes vidéos aimées apparaîtront ici.", 14, muted))
    }

    private fun renderFeed(list: LinearLayout, videos: List<Video>) {
        val ranked = library.rank(videos.sortedByDescending(Video::published))
        section(list, "Dernières publications", if (ranked.isEmpty()) "Aucune vidéo publique disponible." else "Source · YouTube")
        list.addView(button("Actualiser") { feedCache = null; show(Screen.HOME) })
        ranked.take(24).forEach { card(list, it, Screen.HOME) }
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
        ranked.forEachIndexed { index, video ->
            if (short) body.addView(button(video.label) { openShorts(ranked, index) })
            else card(body, video, Screen.SEARCH)
        }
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
        hero("Shorts", "Ouvre tes liens Shorts et passe d’une vidéo à l’autre d’un balayage vertical.")
        body.addView(button("Ajouter un lien Shorts", true) { openLink(true) })
        val saved = library.shorts()
        if (saved.isNotEmpty()) {
            section(body, "Mes Shorts", "Source · YouTube")
            saved.forEachIndexed { index, video -> body.addView(button(video.label) { openShorts(saved, index) }) }
        }
        gap(body)
        section(body, "Explorer les vidéos courtes", "Les résultats de durée courte peuvent inclure des vidéos classiques.")
        search(true)
    }

    private fun openShorts(videos: List<Video>, index: Int) {
        shortPlaylist = videos
        shortIndex = index
        watch(videos[index], Screen.SHORTS, true)
    }

    private fun moveShort(delta: Int) {
        val next = shortIndex + delta
        if (next !in shortPlaylist.indices) {
            notice(if (delta > 0) "Dernière vidéo de cette liste." else "Première vidéo de cette liste.")
            return
        }
        shortIndex = next
        watch(shortPlaylist[next], Screen.SHORTS, true)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (screen == Screen.SHORT_PLAYER && fullscreen == null) {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                touchX = event.x
                touchY = event.y
            }
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                val dy = event.y - touchY
                if (abs(dy) > dp(84) && abs(dy) > abs(event.x - touchX) * 2) {
                    val cancel = MotionEvent.obtain(event)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                    moveShort(if (dy < 0) 1 else -1)
                    return true
                }
            }
        }
        return super.dispatchTouchEvent(event)
    }

    private fun channels() {
        hero("Chaînes", "Tes abonnements restent dans DigTube.")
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

    private fun watch(video: Video, from: Screen, short: Boolean = false) {
        watchBack = from
        show(if (short) Screen.SHORT_PLAYER else Screen.WATCH)
        val web = WebView(this)
        player = web
        web.setBackgroundColor(android.graphics.Color.BLACK)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = false
        web.settings.allowContentAccess = false
        web.settings.mediaPlaybackRequiresUserGesture = true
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
                window.insetsController?.hide(WindowInsets.Type.systemBars())
            }

            override fun onHideCustomView() = exitFullscreen()
        }
        body.addView(web, LinearLayout.LayoutParams(-1, dp(if (short) 362 else 224)))
        val origin = "https://$packageName"
        web.loadUrl("https://www.youtube.com/embed/${video.id}?playsinline=1&rel=0",
            mapOf("Referer" to origin))
        gap(body)
        val heading = label(video.label, 23, textColor, true)
        body.addView(heading)
        val attribution = label(listOf(video.channel, "YouTube").filter(String::isNotBlank).joinToString(" · "), 14, muted)
        body.addView(attribution)
        var current = video
        val actions = row()
        val like = button(likeLabel(video.id), true) {
            library.toggleLike(current)
            feedCache = null
            (actions.getChildAt(0) as TextView).text = likeLabel(current.id)
        }
        actions.addView(like)
        actions.addView(button("Ouvrir sur YouTube") {
            val url = if (video.explicitShort) "https://www.youtube.com/shorts/${video.id}"
                else "https://www.youtube.com/watch?v=${video.id}"
            openExternal(Uri.parse(url))
        })
        body.addView(actions)
        if (video.channelId.isBlank() || video.title.isBlank()) {
            val catalog = Catalog(library.apiKey)
            task({ catalog.details(video) }, reportError = false) { details ->
                if (details != null) {
                    current = details.copy(explicitShort = video.explicitShort)
                    library.enrichLike(current)
                    feedCache = null
                    heading.text = current.label
                    attribution.text = "${current.channel} · YouTube"
                }
            }
        }
        if (short) {
            val row = row()
            row.addView(button("Précédent") { moveShort(-1) }.apply { isEnabled = shortIndex > 0 })
            row.addView(button("Suivant") { moveShort(1) }.apply { isEnabled = shortIndex < shortPlaylist.lastIndex })
            body.addView(row)
        }
    }

    private fun likeLabel(id: String) = if (library.isLiked(id)) "Aimée · retirer" else "J’aime"

    private fun exitFullscreen() {
        val view = fullscreen ?: return
        fullscreen = null
        frame.removeView(view)
        frame.getChildAt(0)?.visibility = View.VISIBLE
        window.insetsController?.show(WindowInsets.Type.systemBars())
        chromeCallback?.onCustomViewHidden()
        chromeCallback = null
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
        val card = column().apply {
            background = rounded(surface, 16)
            clipToOutline = true
        }
        val params = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
        if (video.thumbnail.startsWith("https://")) {
            val image = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(0xff303b2b.toInt())
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            card.addView(image, LinearLayout.LayoutParams(-1, dp(168)))
            val url = video.thumbnail
            val existing = thumbnails.get(url)
            if (existing != null) image.setImageBitmap(existing)
            else images.execute {
                runCatching { connect(url) { BitmapFactory.decodeStream(it) } }.getOrNull()?.let { bitmap ->
                    thumbnails.put(url, bitmap)
                    runOnUiThread { if (image.isAttachedToWindow) image.setImageBitmap(bitmap) }
                }
            }
        }
        val info = column()
        info.setPadding(dp(14), dp(12), dp(14), dp(12))
        info.addView(label(video.label, 17, textColor, true))
        info.addView(label(video.channel.ifBlank { "YouTube" }, 14, muted))
        card.addView(info)
        card.isFocusable = true
        card.setOnClickListener { watch(video, from) }
        list.addView(card, params)
    }

    private fun hero(title: String, detail: String) {
        val panel = column()
        panel.background = rounded(0xff263323.toInt(), 16)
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
            setTextColor(android.content.res.ColorStateList(states, intArrayOf(muted, if (primary) ground else textColor)))
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x33ffffff),
                rounded(color, 14), null
            )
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
            screen == Screen.WATCH || screen == Screen.SHORT_PLAYER -> show(watchBack)
            screen != Screen.HOME -> show(Screen.HOME)
            else -> super.onBackPressed()
        }
    }

    @Deprecated("Activity result is used for the native document provider")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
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
    }

    override fun onDestroy() {
        leavePlayer()
        studio.close()
        worker.shutdownNow()
        images.shutdownNow()
        super.onDestroy()
    }
}