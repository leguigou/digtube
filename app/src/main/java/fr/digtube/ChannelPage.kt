package fr.digtube

import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout

/**
 * Page de détail d’une chaîne : bannière, image de profil, statistiques, description,
 * boutons Suivre et J’aime, puis onglets Accueil, Vidéos, Shorts, En direct, Playlists et Recherche.
 */
internal class ChannelPage(private val a: MainActivity) {
    private companion object {
        val TABS = listOf("Accueil", "Vidéos", "Shorts", "En direct", "Playlists", "Posts", "Recherche")
    }

    private var channel = Channel("", "")
    private var profile: ChannelProfile? = null
    private var profileFailed = false
    private var tab = 0
    private var sort = ChannelSort.RECENT
    private var popularShorts = false
    private var expanded = false
    private val pages = HashMap<String, Page<Video>>()
    private val errors = HashMap<String, String>()
    private val loading = HashSet<String>()
    private var playlists: Page<Playlist>? = null
    private var playlist: Playlist? = null
    private var live: Pair<List<Video>, List<Video>>? = null
    private var query = ""
    private var posts: List<Post>? = null
    /** Suite des posts : jeton de la page suivante, lecture en cours, fin atteinte, échec. */
    private var postsCursor: PostCursor? = null
    private var postsMoreLoading = false
    private var postsEnd = false
    private var postsMoreError: String? = null
    private var forcePostsRefresh = false
    private val openedPosts = HashSet<String>()

    private var header: LinearLayout? = null
    private var tabSlot: LinearLayout? = null
    private var content: LinearLayout? = null

    val title get() = profile?.name?.ifBlank { null } ?: channel.name.ifBlank { "Chaîne" }

    /** Onglet affiché à la prochaine ouverture (1 = Vidéos). */
    fun startOn(index: Int) {
        tab = index.coerceIn(0, TABS.lastIndex)
        playlist = null
    }

    fun open(next: Channel) {
        if (next.id == channel.id) return
        channel = next
        profile = null
        profileFailed = false
        tab = 0
        sort = ChannelSort.RECENT
        popularShorts = false
        expanded = false
        pages.clear()
        errors.clear()
        loading.clear()
        playlists = null
        playlist = null
        live = null
        query = ""
        posts = null
        resetMorePosts()
        forcePostsRefresh = false
        openedPosts.clear()
    }

    /** Tirer pour actualiser : recharge le profil et les onglets en gardant l’onglet ouvert. */
    fun refresh() {
        profile = null
        profileFailed = false
        pages.clear()
        errors.clear()
        loading.clear()
        playlists = null
        playlist = null
        live = null
        posts = null
        resetMorePosts()
        forcePostsRefresh = true
    }

    /** Nombre de pages d’onglets gardées en mémoire (pour Réglages › Stockage). */
    val cachedPages get() = pages.size + (posts?.size ?: 0) + (playlists?.items?.size ?: 0)

    fun share() = a.shareText("https://www.youtube.com/channel/${channel.id}")

    fun render(body: LinearLayout) {
        // Un nouvel affichage abandonne les chargements en cours : ils seront relancés.
        loading.clear()
        header = a.column().also(body::addView)
        tabSlot = a.column().also(body::addView)
        // Hauteur minimale d’un écran : changer d’onglet ne fait plus remonter la page pendant le chargement.
        content = a.column().also {
            it.minimumHeight = (a.resources.displayMetrics.heightPixels * .8f).toInt()
            body.addView(it, LinearLayout.LayoutParams(-1, -2))
        }
        renderHeader()
        renderTabs()
        renderContent()
        if (profile == null && !profileFailed) loadProfile()
    }

    private fun loadProfile() {
        val catalog = Catalog(a.library.apiKey)
        val id = channel.id
        a.loadQuietly({ catalog.profile(id) }, failed = {
            if (id != channel.id) return@loadQuietly
            profileFailed = true
            renderHeader()
        }) { found ->
            if (id != channel.id) return@loadQuietly
            profile = found
            if (found.avatar.isNotBlank()) a.rememberAvatar(found.id, found.avatar)
            renderHeader()
        }
    }

    // ---------- En-tête

    private fun renderHeader() {
        val box = header ?: return
        box.removeAllViews()
        val info = profile ?: ChannelProfile(channel.id, channel.name)
        if (info.banner.isNotBlank()) {
            val banner = a.MediaFrame(6.2f).apply {
                background = a.rounded(a.surface, 18)
                clipToOutline = true
            }
            banner.addView(a.image(info.banner), FrameLayout.LayoutParams(-1, -1))
            box.addView(banner, LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(6) })
        }
        val identity = a.row().apply { setPadding(0, a.dp(16), 0, a.dp(4)) }
        identity.addView(a.avatar(channel.id, info.name, 84, clickable = false), LinearLayout.LayoutParams(a.dp(84), a.dp(84)))
        val names = a.column().apply { setPadding(a.dp(16), 0, 0, 0) }
        names.addView(a.label(info.name.ifBlank { channel.name }, 20, a.textColor, true).apply {
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        if (info.handle.isNotBlank()) names.addView(a.label(info.handle, 14, a.textColor, true).apply { setPadding(0, a.dp(2), 0, 0) })
        val stats = listOfNotNull(
            info.subscribers?.let { a.countLabel(it, "abonné", "abonnés") },
            info.videoCount?.let { a.countLabel(it, "vidéo", "vidéos") }
        ).joinToString(" • ")
        if (stats.isNotBlank()) names.addView(a.label(stats, 13, a.muted).apply { setPadding(0, a.dp(2), 0, 0) })
        if (profile == null && !profileFailed) names.addView(a.label("Chargement de la chaîne…", 13, a.muted))
        identity.addView(names, LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(identity)

        if (info.description.isNotBlank()) {
            val about = a.label(info.description.trim(), 14, a.muted).apply {
                maxLines = if (expanded) 40 else 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, a.dp(8), 0, 0)
                setOnClickListener { expanded = !expanded; renderHeader() }
            }
            box.addView(about)
            box.addView(a.label(if (expanded) "moins" else "…plus", 14, a.textColor, true).apply {
                setPadding(0, a.dp(2), 0, a.dp(4))
                setOnClickListener { expanded = !expanded; renderHeader() }
            })
        }
        if (profileFailed && !a.library.apiKey.isNotBlank()) {
            box.addView(a.label("Ajoute une clé YouTube Data API dans Réglages pour afficher la bannière et les statistiques.", 12, a.muted)
                .apply { setPadding(0, a.dp(6), 0, 0) })
        }

        val actions = a.row().apply { setPadding(0, a.dp(10), 0, a.dp(6)) }
        actions.addView(a.followToggle(info.channel, wide = true) { renderHeader() })
        val heart = a.channelHeart(info.channel, 46).apply { background = a.ripple(a.surface, PILL) }
        actions.addView(heart, LinearLayout.LayoutParams(a.dp(46), a.dp(46)).apply { marginEnd = a.dp(6) })
        // Menu ⋮ : ouvrir sur YouTube, masquer la chaîne partout (ou la rétablir si elle l’est déjà).
        actions.addView(a.iconButton(Glyph.MORE, "Options de la chaîne") {
            val hidden = a.library.hiddenChannels().any { it.id == info.channel.id }
            a.optionSheet(info.channel.name.ifBlank { "Chaîne" }, listOf(
                Triple(Glyph.EXTERNAL, "Ouvrir sur YouTube") { a.browse(Uri.parse("https://www.youtube.com/channel/${channel.id}")) },
                if (hidden) Triple(Glyph.REFRESH, "Ne plus masquer la chaîne") { a.unhideChannel(info.channel); renderHeader() }
                else Triple(Glyph.CLOSE, "Masquer la chaîne") { a.hideChannelFromPage(info.channel) }))
        }.apply { background = a.ripple(a.surface, PILL); layoutParams = LinearLayout.LayoutParams(a.dp(46), a.dp(46)) })
        box.addView(actions)
    }

    private fun renderTabs() {
        val slot = tabSlot ?: return
        slot.removeAllViews()
        slot.addView(a.tabs(TABS, tab) { index ->
            tab = index
            playlist = null
            renderTabs()
            renderContent()
        })
    }

    // ---------- Contenu des onglets

    private fun renderContent() {
        val box = content ?: return
        box.removeAllViews()
        a.setNearBottom(null)
        shownMoreKey = null
        when (tab) {
            0 -> home(box)
            1 -> videos(box)
            2 -> shorts(box)
            3 -> lives(box)
            4 -> lists(box)
            5 -> posts(box)
            else -> search(box)
        }
    }

    private fun home(box: LinearLayout) {
        val recent = page("videos-RECENT") { channelVideos(channel.id, ChannelSort.RECENT, null) }
        val clips = page("shorts-false") { channelShorts(channel.id, false, null) }
        if (recent == null && clips == null) { status(box, "videos-RECENT"); return }
        val list = recent?.items.orEmpty()
        list.firstOrNull()?.let { a.card(box, it, MainActivity.Screen.CHANNEL) }
        if (list.size > 1) {
            a.sectionHeader(box, "Vidéos", null) { select(1) }
            list.drop(1).take(4).forEach { a.compactRow(box, it, MainActivity.Screen.CHANNEL) }
        }
        val shorts = clips?.items.orEmpty()
        if (shorts.isNotEmpty()) {
            a.sectionHeader(box, "Shorts", null) { select(2) }
            shortGrid(box, shorts, 4)
        }
        if (list.isEmpty() && shorts.isEmpty()) a.empty(box, Glyph.CHANNELS, "Aucune publication récente sur cette chaîne.")
    }

    private fun videos(box: LinearLayout) {
        box.addView(chips(ChannelSort.values().map { it.label }, sort.ordinal) {
            sort = ChannelSort.values()[it]
            renderContent()
        })
        val key = "videos-${sort.name}"
        val current = page(key) { channelVideos(channel.id, sort, null) } ?: return status(box, key)
        if (current.items.isEmpty()) a.empty(box, Glyph.CHANNELS, "Aucune vidéo à afficher.")
        current.items.forEach { a.compactRow(box, it, MainActivity.Screen.CHANNEL) }
        more(box, key, current) { cursor -> channelVideos(channel.id, sort, cursor) }
    }

    private fun shorts(box: LinearLayout) {
        box.addView(chips(listOf("Les plus récents", "Populaires"), if (popularShorts) 1 else 0) {
            popularShorts = it == 1
            renderContent()
        })
        val key = "shorts-$popularShorts"
        val current = page(key) { channelShorts(channel.id, popularShorts, null) } ?: return status(box, key)
        if (current.items.isEmpty()) a.empty(box, Glyph.SHORTS, "Aucun Short trouvé sur cette chaîne.")
        val popular = popularShorts
        val fetch: Catalog.(String) -> Page<Video> = { cursor -> channelShorts(channel.id, popular, cursor) }
        val id = channel.id
        // Dans le lecteur, la suite reste celle de la chaîne (pages suivantes chargées au fil du défilement)
        // et ne passe au fil Shorts recommandé qu’une fois tous les Shorts de la chaîne vus.
        val source = MainActivity.ShortSource(
            hasMore = { channel.id == id && pages[key]?.next != null && "$key+more" !in errors },
            load = { done -> if (channel.id == id) loadMore(key, fetch, done) else done(emptyList()) })
        a.shortGrid(box, current.items, null, MainActivity.Screen.CHANNEL, limit = current.items.size, onPlay = { index ->
            a.openShortFromShelf(current.items, index, MainActivity.Screen.CHANNEL, source)
        })
        more(box, key, current, fetch)
    }

    private fun lives(box: LinearLayout) {
        val data = live
        if (data == null) {
            val key = "live"
            if (errors[key] != null || !a.library.apiKey.isNotBlank()) {
                return keyNeeded(box, errors[key] ?: "Ajoute une clé YouTube Data API dans Réglages pour voir les directs.")
            }
            if (key !in loading) {
                loading += key
                val catalog = Catalog(a.library.apiKey)
                val id = channel.id
                a.loadQuietly({ catalog.channelLive(id) }, failed = { failure ->
                    loading -= key
                    errors[key] = failure.message ?: "Les directs n’ont pas pu être chargés."
                    if (id == channel.id && tab == 3) renderContent()
                }) { found ->
                    loading -= key
                    if (id != channel.id) return@loadQuietly
                    live = found
                    a.remember(found.first + found.second)
                    if (tab == 3) renderContent()
                }
            }
            return loadingLabel(box, "Chargement des directs…")
        }
        if (data.first.isNotEmpty()) {
            a.sectionHeader(box, "En direct maintenant", null, null)
            data.first.forEach { a.card(box, it, MainActivity.Screen.CHANNEL, "En direct") }
        }
        a.sectionHeader(box, "Diffusions passées", null, null)
        if (data.second.isEmpty()) a.empty(box, Glyph.LIVE, "Aucune diffusion passée.")
        data.second.forEach { a.compactRow(box, it, MainActivity.Screen.CHANNEL) }
    }

    private fun lists(box: LinearLayout) {
        val selected = playlist
        if (selected != null) {
            val back = a.row().apply {
                setPadding(0, a.dp(8), 0, a.dp(4))
                isFocusable = true
                setOnClickListener { playlist = null; renderContent() }
            }
            back.addView(a.icon(Glyph.BACK, a.textColor), LinearLayout.LayoutParams(a.dp(22), a.dp(22)))
            back.addView(a.label(selected.title, 18, a.textColor, true).apply {
                setPadding(a.dp(10), 0, 0, 0)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, -2, 1f))
            box.addView(back)
            val key = "playlist-${selected.id}"
            val current = page(key) { playlistVideos(selected.id, null) } ?: return status(box, key)
            if (current.items.isEmpty()) a.empty(box, Glyph.LIST, "Cette playlist ne contient pas de vidéo lisible ici.")
            current.items.forEach { a.compactRow(box, it, MainActivity.Screen.CHANNEL, showChannel = true) }
            more(box, key, current) { cursor -> playlistVideos(selected.id, cursor) }
            return
        }
        val data = playlists
        if (data == null) {
            val key = "playlists"
            if (errors[key] != null || !a.library.apiKey.isNotBlank()) {
                return keyNeeded(box, errors[key] ?: "Ajoute une clé YouTube Data API dans Réglages pour voir les playlists.")
            }
            if (key !in loading) {
                loading += key
                val catalog = Catalog(a.library.apiKey)
                val id = channel.id
                a.loadQuietly({ catalog.playlists(id, null) }, failed = { failure ->
                    loading -= key
                    errors[key] = failure.message ?: "Les playlists n’ont pas pu être chargées."
                    if (id == channel.id && tab == 4) renderContent()
                }) { found ->
                    loading -= key
                    if (id != channel.id) return@loadQuietly
                    playlists = found
                    if (tab == 4) renderContent()
                }
            }
            return loadingLabel(box, "Chargement des playlists…")
        }
        if (data.items.isEmpty()) a.empty(box, Glyph.LIST, "Cette chaîne n’a pas de playlist publique.")
        data.items.forEach { item -> playlistRow(box, item) }
        if (data.next != null) box.addView(a.button("Charger la suite") {
            val catalog = Catalog(a.library.apiKey)
            val id = channel.id
            a.load({ catalog.playlists(id, data.next) }) { found ->
                if (id != channel.id) return@load
                playlists = Page(data.items + found.items, found.next)
                renderContent()
            }
        })
    }

    private fun playlistRow(box: LinearLayout, item: Playlist) {
        val line = a.row().apply {
            gravity = Gravity.TOP
            setPadding(0, a.dp(6), 0, a.dp(6))
            background = a.ripple(Color.TRANSPARENT, 18)
            isFocusable = true
            contentDescription = item.title
            setOnClickListener { playlist = item; renderContent() }
        }
        val cover = a.MediaFrame(16f / 9f).apply {
            background = a.rounded(a.surface, 12)
            clipToOutline = true
        }
        cover.addView(a.image(item.thumbnail), FrameLayout.LayoutParams(-1, -1))
        val count = a.row().apply {
            background = a.rounded(0xcc0b0c12.toInt(), 6)
            setPadding(a.dp(6), a.dp(2), a.dp(8), a.dp(2))
        }
        count.addView(a.icon(Glyph.LIST, Color.WHITE), LinearLayout.LayoutParams(a.dp(14), a.dp(14)))
        count.addView(a.label(item.count?.toString() ?: "", 12, Color.WHITE, true).apply { setPadding(a.dp(4), 0, 0, 0) })
        cover.addView(count, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
            marginEnd = a.dp(7); bottomMargin = a.dp(7)
        })
        line.addView(cover, LinearLayout.LayoutParams(0, -2, .45f))
        val copy = a.column().apply { setPadding(a.dp(12), 0, 0, 0) }
        copy.addView(a.label(item.title, 16, a.textColor, true).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END })
        copy.addView(a.label("Voir la playlist", 12, a.accent, true).apply { setPadding(0, a.dp(4), 0, 0) })
        line.addView(copy, LinearLayout.LayoutParams(0, -2, .55f))
        box.addView(line, LinearLayout.LayoutParams(-1, -2))
    }

    private fun posts(box: LinearLayout) {
        val data = posts
        if (data == null) {
            val key = "posts"
            errors[key]?.let { error ->
                a.empty(box, Glyph.CLOSE, error)
                box.addView(a.button("Réessayer", glyph = Glyph.HISTORY) { errors.remove(key); renderContent() })
                return
            }
            if (key !in loading) {
                loading += key
                val id = channel.id
                val force = forcePostsRefresh
                forcePostsRefresh = false
                a.loadChannelPosts(id, force, cached = { cached ->
                    if (id == channel.id) {
                        posts = cached
                        if (tab == 5) renderContent()
                    }
                }) { result ->
                    if (id != channel.id) return@loadChannelPosts
                    loading -= key
                    result.onSuccess { found ->
                        if (posts != found) {
                            posts = found
                            resetMorePosts()
                            if (tab == 5) renderContent()
                        }
                    }.onFailure { failure ->
                        if (posts == null) {
                            errors[key] = if ((failure as? GoogleHttpFailure)?.status == 429)
                                "YouTube limite temporairement la lecture des posts. Réessaie dans un instant."
                            else failure.message?.takeIf { failure is IllegalStateException }
                                ?: "Les posts n’ont pas pu être chargés. Vérifie ta connexion."
                            if (tab == 5) renderContent()
                        }
                    }
                }
            }
            return loadingLabel(box, "Chargement des posts…")
        }
        if (data.isEmpty()) a.empty(box, Glyph.LIST, "Aucun post public sur cette chaîne.")
        data.forEach { postCard(box, it) }
        if (data.isNotEmpty()) morePostsFooter(box)
    }

    private fun resetMorePosts() {
        postsCursor = null
        postsMoreLoading = false
        postsEnd = false
        postsMoreError = null
    }

    /**
     * Bas de la liste des posts : la page suivante se lit dans l’appli en arrivant en bas de la liste (ou avec
     * « Charger plus de posts »), comme le défilement sur youtube.com. Le lien vers YouTube ne reste qu’en secours, si la suite n’est pas lisible.
     */
    private fun morePostsFooter(box: LinearLayout) {
        when {
            postsMoreLoading -> loadingLabel(box, "Chargement des posts suivants…")
            postsEnd -> box.addView(a.label("Tous les posts publics de la chaîne sont affichés.", 12, a.muted)
                .apply { setPadding(0, a.dp(8), 0, a.dp(8)) })
            else -> {
                postsMoreError?.let { box.addView(a.label(it, 12, a.muted).apply { setPadding(0, a.dp(8), 0, 0) }) }
                box.addView(a.button(if (postsMoreError == null) "Charger plus de posts" else "Réessayer", glyph = Glyph.HISTORY) { loadMorePosts() })
                // Comme les vidéos : la suite se charge seule en arrivant en bas (pas après un échec).
                if (postsMoreError == null) a.setNearBottom { loadMorePosts() }
                if (postsMoreError != null) box.addView(a.button("Voir les posts sur YouTube", glyph = Glyph.EXTERNAL) {
                    a.browse(Uri.parse("https://www.youtube.com/channel/${channel.id}/posts"))
                })
            }
        }
    }

    private fun loadMorePosts() {
        if (postsMoreLoading) return
        val id = channel.id
        postsMoreLoading = true
        postsMoreError = null
        if (tab == 5) renderContent()
        Thread {
            val result = runCatching {
                val catalog = Catalog("")
                // Posts affichés depuis le cache : le jeton de la suite est relu avec la première page.
                val cursor = postsCursor ?: Catalog.postCursor(id) ?: catalog.posts(id).let { Catalog.postCursor(id) }
                cursor?.let(catalog::morePosts) ?: (emptyList<Post>() to null)
            }
            a.runOnUiThread {
                if (a.isDestroyed || id != channel.id) return@runOnUiThread
                postsMoreLoading = false
                result.onSuccess { (found, next) ->
                    val known = posts.orEmpty()
                    val fresh = found.filter { post -> known.none { it.id == post.id } }
                    posts = known + fresh
                    postsCursor = next
                    postsEnd = next == null || fresh.isEmpty() && found.isNotEmpty()
                }.onFailure { failure ->
                    postsMoreError = if ((failure as? GoogleHttpFailure)?.status == 429)
                        "YouTube limite temporairement la lecture des posts. Réessaie dans un instant."
                        else "Les posts suivants n’ont pas pu être chargés."
                }
                if (tab == 5) renderContent()
            }
        }.start()
    }

    /** Carte d’un post ; aussi utilisée dans le fil de l’Accueil (avec la chaîne d’origine en paramètre). */
    internal fun postCard(box: LinearLayout, post: Post, owner: Channel = channel, from: MainActivity.Screen = MainActivity.Screen.CHANNEL,
                          divider: Boolean = true) {
        val title = owner.name
        val card = a.column().apply { setPadding(0, a.dp(14), 0, a.dp(10)) }
        val head = a.row()
        if (post.authorAvatar.isNotBlank()) a.rememberAvatar(owner.id, post.authorAvatar)
        head.addView(a.avatar(owner.id, post.author.ifBlank { title }, 42, clickable = from != MainActivity.Screen.CHANNEL), LinearLayout.LayoutParams(a.dp(42), a.dp(42)))
        val names = a.column().apply { setPadding(a.dp(12), 0, 0, 0) }
        names.addView(a.label(post.author.ifBlank { title }, 16, a.textColor, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        if (post.published.isNotBlank()) names.addView(a.label(post.published, 13, a.muted))
        head.addView(names, LinearLayout.LayoutParams(0, -2, 1f))
        val menu = a.iconButton(Glyph.MORE, "Options du post")
        val link = "https://www.youtube.com/post/${post.id}"
        menu.setOnClickListener {
            a.popup(menu, listOf("Partager" to { a.shareText(link) }, "Ouvrir sur YouTube" to { a.browse(Uri.parse(link)) }))
        }
        head.addView(menu)
        card.addView(head)
        if (post.text.isNotBlank()) {
            val open = post.id in openedPosts
            val text = a.label(post.text.trim(), 16, a.textColor).apply {
                maxLines = if (open) 200 else 3
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, a.dp(10), 0, 0)
                setLineSpacing(0f, 1.1f)
            }
            card.addView(text)
            if (post.text.length > 140 || post.text.count { it == '\n' } > 2) {
                card.addView(a.label(if (open) "Réduire" else "…Lire la suite", 14, a.textColor, true).apply {
                    setPadding(0, a.dp(2), 0, 0)
                    gravity = Gravity.END
                    setOnClickListener {
                        if (!openedPosts.add(post.id)) openedPosts.remove(post.id)
                        val opened = post.id in openedPosts
                        text.maxLines = if (opened) 200 else 3
                        this.text = if (opened) "Réduire" else "…Lire la suite"
                    }
                }, LinearLayout.LayoutParams(-1, -2))
            }
        }
        val gallery = if (post.images.isEmpty()) null else carousel(post.images, fullscreen = false).also {
            card.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(12) })
        }
        post.videoId?.let { id ->
            val video = Video(id)
            a.compactRow(card, video, from, showChannel = true)
        }
        val stats = a.row().apply { setPadding(0, a.dp(8), 0, 0) }
        if (post.likes.isNotBlank()) stats.addView(stat("👍 ${post.likes}"))
        if (post.comments.isNotBlank()) stats.addView(stat("💬 ${post.comments}").apply {
            background = a.ripple(android.graphics.Color.TRANSPARENT, 12)
            setPadding(a.dp(8), a.dp(8), a.dp(12), a.dp(8))
            isFocusable = true
            contentDescription = "${post.comments} commentaires : ouvrir la discussion du post"
            setOnClickListener { a.showPostComments(post) }
        })
        stats.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
        // Enregistrer l’image affichée (celle du carrousel visible à l’écran), à côté de Partager.
        if (gallery != null) {
            lateinit var save: View
            save = a.iconButton(Glyph.SAVE, "Enregistrer l’image affichée") {
                val index = currentPage(gallery)
                a.downloadImage(post.images[index], imageName(index), save, shownImage(gallery, index))
            }
            stats.addView(save)
        }
        stats.addView(a.iconButton(Glyph.SHARE, "Partager le post") { a.shareText(link) })
        card.addView(stats)
        box.addView(card)
        if (divider) box.addView(a.rule())
    }

    /** Image la plus centrée dans le carrousel : celle que tu regardes. */
    /** Image de la page [index] du carrousel (pour l’effet d’enregistrement). */
    private fun shownImage(gallery: View, index: Int): android.widget.ImageView? {
        val page = ((gallery as? android.view.ViewGroup)?.getChildAt(0) as? android.view.ViewGroup)?.getChildAt(index) ?: return null
        fun find(view: View): android.widget.ImageView? = when (view) {
            is android.widget.ImageView -> view.takeIf { it.drawable != null }
            is android.view.ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { find(view.getChildAt(it)) }
            else -> null
        }
        return find(page)
    }

    private fun currentPage(gallery: View): Int {
        val strip = (gallery as? android.view.ViewGroup)?.getChildAt(0) as? android.view.ViewGroup ?: return 0
        if (strip.childCount == 0) return 0
        val center = gallery.scrollX + gallery.width / 2
        return (0 until strip.childCount).minByOrNull { i ->
            val child = strip.getChildAt(i)
            kotlin.math.abs((child.left + child.right) / 2 - center)
        } ?: 0
    }

    private fun imageName(index: Int) = "DigTube-post-${channel.id.takeLast(6)}-${index + 1}-${System.currentTimeMillis()}"

    private fun stat(text: String) = a.label(text, 14, a.textColor, true).apply {
        setPadding(a.dp(4), 0, a.dp(18), 0)
    }

    /**
     * Images défilables une par une, avec le numéro « 1/10 » en bas à droite.
     * En mode carte, la suivante dépasse légèrement pour inviter à faire défiler ; un toucher ouvre le plein écran.
     */
    private fun carousel(images: List<String>, fullscreen: Boolean, start: Int = 0): View {
        val strip = a.row().apply { gravity = Gravity.CENTER_VERTICAL }
        val scroller = object : HorizontalScrollView(a) {
            var pageWidth = 0
            private var startPage = 0
            private var downX = 0f
            private var downY = 0f
            private var tracker: android.view.VelocityTracker? = null
            private val slop = android.view.ViewConfiguration.get(a).scaledTouchSlop
            private val flingSpeed = android.view.ViewConfiguration.get(a).scaledMinimumFlingVelocity * 3
            private fun pageAt() = ((scrollX + pageWidth / 2) / pageWidth).coerceIn(0, images.lastIndex)

            override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
                when (event.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        downX = event.x
                        downY = event.y
                        if (pageWidth > 0) startPage = pageAt()
                        tracker?.recycle()
                        tracker = android.view.VelocityTracker.obtain()
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        // Geste plutôt horizontal : le fil vertical ne doit plus voler le glissement.
                        val dx = kotlin.math.abs(event.x - downX)
                        val dy = kotlin.math.abs(event.y - downY)
                        if (dx > slop && dx > dy) parent?.requestDisallowInterceptTouchEvent(true)
                    }
                }
                tracker?.addMovement(event)
                return super.dispatchTouchEvent(event)
            }

            override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
                val handled = super.onTouchEvent(event)
                val action = event.actionMasked
                if (pageWidth > 0 && (action == android.view.MotionEvent.ACTION_UP || action == android.view.MotionEvent.ACTION_CANCEL)) {
                    tracker?.computeCurrentVelocity(1000)
                    val velocity = if (action == android.view.MotionEvent.ACTION_UP) tracker?.xVelocity ?: 0f else 0f
                    tracker?.recycle()
                    tracker = null
                    // Une image à la fois : un geste vif ou un glissement d’un quart de page suffit à changer d’image.
                    val dragged = scrollX - startPage * pageWidth
                    val target = when {
                        velocity < -flingSpeed -> startPage + 1
                        velocity > flingSpeed -> startPage - 1
                        dragged > pageWidth / 4 -> startPage + 1
                        dragged < -pageWidth / 4 -> startPage - 1
                        else -> startPage
                    }.coerceIn(0, images.lastIndex)
                    smoothScrollTo(target * pageWidth, 0)
                }
                return handled
            }

            // Charge l’image suivante et libère celles qui sont déjà loin.
            override fun onScrollChanged(x: Int, y: Int, oldX: Int, oldY: Int) {
                super.onScrollChanged(x, y, oldX, oldY)
                a.trimImages()
            }

            // L’élan libre ferait défiler plusieurs images : l’arrêt sur image est géré au lâcher.
            override fun fling(velocityX: Int) {
                if (pageWidth == 0) super.fling(velocityX)
            }
        }
        scroller.isHorizontalScrollBarEnabled = false
        scroller.overScrollMode = View.OVER_SCROLL_NEVER
        scroller.addView(strip)
        scroller.addOnLayoutChangeListener { view, left, _, right, _, oldLeft, _, oldRight, _ ->
            val width = right - left
            if (width == 0 || width == oldRight - oldLeft && strip.childCount == images.size) return@addOnLayoutChangeListener
            val gap = a.dp(10)
            val tile = if (fullscreen || images.size == 1) width else width - a.dp(36)
            scroller.pageWidth = tile + if (fullscreen || images.size == 1) 0 else gap
            view.post {
                strip.removeAllViews()
                images.forEachIndexed { index, url ->
                    val frame = FrameLayout(a).apply {
                        if (!fullscreen) {
                            background = a.rounded(a.surface, 18)
                            clipToOutline = true
                        }
                        isFocusable = true
                        contentDescription = "Image ${index + 1} sur ${images.size}"
                        if (!fullscreen) setOnClickListener { viewer(images, index) }
                    }
                    frame.addView(a.postImage(url, fullscreen), FrameLayout.LayoutParams(-1, -1))
                    // Plein écran : le numéro et « Enregistrer » sont fixes au-dessus des images (voir viewer).
                    if (images.size > 1 && !fullscreen) {
                        frame.addView(a.label("${index + 1}/${images.size}", 13, Color.WHITE, true).apply {
                            background = a.rounded(0xb30b0c12.toInt(), 12)
                            setPadding(a.dp(10), a.dp(4), a.dp(10), a.dp(4))
                            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
                            setMargins(0, 0, a.dp(12), a.dp(12))
                        })
                    }
                    val height = if (fullscreen) scroller.height else tile
                    strip.addView(frame, LinearLayout.LayoutParams(tile, height).apply {
                        if (!fullscreen && index < images.lastIndex) marginEnd = gap
                    })
                }
                if (start > 0) scroller.post { scroller.scrollTo(start * scroller.pageWidth, 0) }
            }
        }
        return scroller
    }

    /** Bouton rond sombre à liseré blanc de la visionneuse (Fermer, Enregistrer). */
    private fun roundButton(glyph: Glyph, name: String, action: (View) -> Unit) = FrameLayout(a).apply {
        background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(0xb30b0c12.toInt())
            setStroke(a.dp(2), 0x66ffffff)
        }
        elevation = a.dp(6).toFloat()
        foreground = a.ripple(Color.TRANSPARENT, 24)
        isFocusable = true
        contentDescription = name
        addView(a.icon(glyph, Color.WHITE), FrameLayout.LayoutParams(a.dp(24), a.dp(24), Gravity.CENTER))
        setOnClickListener { action(this) }
    }

    /** Visionneuse plein écran sur fond noir, images défilables. */
    private fun viewer(images: List<String>, index: Int) {
        val dialog = android.app.Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val root = FrameLayout(a).apply { setBackgroundColor(Color.BLACK) }
        val gallery = carousel(images, fullscreen = true, start = index)
        root.addView(gallery, FrameLayout.LayoutParams(-1, -1))
        // Fixes en haut, au-dessus des images : numéro au centre, « Enregistrer » à droite (enregistre l’image affichée).
        if (images.size > 1) {
            val counter = a.label("${index + 1}/${images.size}", 14, Color.WHITE, true).apply {
                background = a.rounded(0xb30b0c12.toInt(), 18)
                setPadding(a.dp(12), a.dp(6), a.dp(12), a.dp(6))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            root.addView(counter, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = a.dp(18) })
            gallery.setOnScrollChangeListener { _, _, _, _, _ -> counter.text = "${currentPage(gallery) + 1}/${images.size}" }
        }
        root.addView(roundButton(Glyph.SAVE, "Enregistrer l’image affichée") {
            val shown = currentPage(gallery)
            a.downloadImage(images[shown], imageName(shown), it, shownImage(gallery, shown), Color.WHITE)
        }, FrameLayout.LayoutParams(a.dp(48), a.dp(48), Gravity.TOP or Gravity.END).apply { setMargins(0, a.dp(8), a.dp(12), 0) })
        // Fermer : bouton rond de la même taille et à la même hauteur que « Enregistrer » (en haut à droite).
        root.addView(roundButton(Glyph.CLOSE, "Fermer") { dialog.dismiss() },
            FrameLayout.LayoutParams(a.dp(48), a.dp(48), Gravity.TOP or Gravity.START).apply { setMargins(a.dp(12), a.dp(8), 0, 0) })
        dialog.setContentView(root)
        dialog.show()
    }

    private fun search(box: LinearLayout) {
        if (!a.library.apiKey.isNotBlank()) {
            return keyNeeded(box, "Ajoute une clé YouTube Data API dans Réglages pour chercher dans la chaîne.")
        }
        val field = a.input("Rechercher dans ${title}", query).apply {
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        }
        box.addView(field)
        val go = a.button("Chercher", true, Glyph.SEARCH) {
            val term = field.text.toString().trim()
            if (term.isBlank()) return@button
            query = term
            pages.keys.removeAll { it.startsWith("search-") }
            errors.keys.removeAll { it.startsWith("search-") }
            renderContent()
        }
        field.setOnEditorActionListener { _, _, _ -> go.performClick(); true }
        box.addView(go)
        if (query.isBlank()) return
        val key = "search-$query"
        val term = query
        val current = page(key) { searchInChannel(channel.id, term, null) } ?: return status(box, key)
        if (current.items.isEmpty()) a.empty(box, Glyph.SEARCH, "Aucun résultat pour « $term ».")
        current.items.forEach { a.compactRow(box, it, MainActivity.Screen.CHANNEL) }
        more(box, key, current) { cursor -> searchInChannel(channel.id, term, cursor) }
    }

    // ---------- Outils

    private fun select(index: Int) {
        tab = index
        renderTabs()
        renderContent()
    }

    private fun shortGrid(box: LinearLayout, videos: List<Video>, limit: Int) {
        a.shortGrid(box, videos, null, MainActivity.Screen.CHANNEL, limit = limit)
    }

    private fun chips(names: List<String>, selected: Int, choose: (Int) -> Unit): View {
        val strip = a.row().apply { setPadding(0, a.dp(12), 0, a.dp(8)) }
        names.forEachIndexed { index, name -> strip.addView(a.chip(name, index == selected) { choose(index) }) }
        return HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(strip) }
    }

    /** Page en mémoire, sinon lance son chargement et retourne null. */
    private fun page(key: String, fetch: Catalog.() -> Page<Video>): Page<Video>? {
        pages[key]?.let { return it }
        if (key in loading || key in errors) return null
        loading += key
        val catalog = Catalog(a.library.apiKey)
        val id = channel.id
        a.loadQuietly({ catalog.fetch() }, failed = { failure ->
            loading -= key
            if (id != channel.id) return@loadQuietly
            errors[key] = failure.message?.takeIf { failure is IllegalStateException } ?: "Chargement impossible. Vérifie ta connexion."
            renderContent()
        }) { found ->
            loading -= key
            if (id != channel.id) return@loadQuietly
            pages[key] = found
            a.remember(found.items)
            renderContent()
        }
        return null
    }

    /** Suite d’une liste : chargée automatiquement en approchant du bas ; bouton « Réessayer » seulement après un échec. */
    private fun more(box: LinearLayout, key: String, current: Page<Video>, fetch: Catalog.(String) -> Page<Video>) {
        current.next ?: return
        val failure = errors["$key+more"]
        if (failure != null) {
            box.addView(a.label(failure, 14, a.muted).apply { setPadding(0, a.dp(12), 0, a.dp(4)) })
            box.addView(a.button("Réessayer", glyph = Glyph.HISTORY) {
                errors.remove("$key+more")
                renderContent()
            })
            return
        }
        loadingLabel(box, "Chargement de la suite…")
        shownMoreKey = key
        a.setNearBottom { loadMore(key, fetch) }
    }

    /** Liste dont la suite est affichée en bas de l’onglet courant (redessiner seulement si c’est encore elle). */
    private var shownMoreKey: String? = null

    private val moreWaiters = HashMap<String, MutableList<(List<Video>) -> Unit>>()

    /** Charge la page suivante de [key] une seule fois à la fois ; [done] reçoit les nouvelles vidéos (vide si échec ou fin). */
    private fun loadMore(key: String, fetch: Catalog.(String) -> Page<Video>, done: (List<Video>) -> Unit = {}) {
        val current = pages[key]
        val cursor = current?.next
        if (cursor == null || "$key+more" in errors) return done(emptyList())
        val id = channel.id
        // Clé propre à la chaîne : la suite d’une chaîne n’est jamais livrée à une autre.
        val slot = "$id|$key"
        val waiters = moreWaiters.getOrPut(slot) { mutableListOf() }
        waiters += done
        if (waiters.size > 1) return
        val catalog = Catalog(a.library.apiKey)
        fun finish(found: List<Video>) = moreWaiters.remove(slot)?.forEach { it(found) }
        fun redraw() { if (id == channel.id && shownMoreKey == key) renderContent() }
        // Chargement non lié à la navigation : la réponse arrive même si on a changé d’écran entre-temps
        // (sinon les demandes en attente restaient bloquées pour toujours).
        a.loadDetached({ catalog.fetch(cursor) }, failed = { failure ->
            if (id == channel.id) {
                errors["$key+more"] = failure.message?.takeIf { failure is IllegalStateException }
                    ?: "La suite n’a pas pu être chargée. Vérifie ta connexion."
            }
            finish(emptyList())
            redraw()
        }) { found ->
            val fresh = found.items.filter { video -> current.items.none { it.id == video.id } }
            a.remember(found.items)
            if (id == channel.id && pages[key] === current) {
                pages[key] = Page(current.items + fresh, found.next)
            }
            finish(fresh)
            redraw()
        }
    }

    private fun status(box: LinearLayout, key: String) {
        val error = errors[key]
        if (error == null) return loadingLabel(box, "Chargement…")
        if (!a.library.apiKey.isNotBlank() && error.contains("clé")) return keyNeeded(box, error)
        a.empty(box, Glyph.CLOSE, error)
        box.addView(a.button("Réessayer", glyph = Glyph.HISTORY) {
            errors.remove(key)
            renderContent()
        })
    }

    private fun keyNeeded(box: LinearLayout, message: String) {
        a.empty(box, Glyph.SEARCH, message)
        box.addView(a.button("Ouvrir les réglages", true, Glyph.SETTINGS) { a.openSettings(MainActivity.SettingsPage.API) })
    }

    private fun loadingLabel(box: LinearLayout, text: String) {
        box.addView(a.funLoader(listOf(text, "On fouille la chaîne…", "Presque prêt…"), compact = true), LinearLayout.LayoutParams(-1, -2))
    }
}
