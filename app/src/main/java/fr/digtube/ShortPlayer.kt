package fr.digtube

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.icu.text.CompactDecimalFormat
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale
import org.json.JSONArray
import org.schabi.newpipe.extractor.stream.StreamInfo

internal const val SHORT_TIMELINE_CLEARANCE_DP = 112

/** Suite de la liste d’origine (les Shorts d’une chaîne) : lue jusqu’au bout avant de passer au fil Shorts recommandé. */
internal class ShortSource(val hasMore: () -> Boolean, val load: ((List<Video>) -> Unit) -> Unit)

/** Lecteur de Shorts : liste de lecture, passage au suivant, préchargement et habillage de l’écran. */
internal class ShortPlayer(a: MainActivity) : Ui(a) {
    var shortPlayerSession: ShortSession? = null
    var pendingShortAdvance: Int? = null
    var shortPlaylist = emptyList<Video>()
    // Session de l’activité uniquement, sans modifier les favoris ni les préférences.
    val unavailableShorts = mutableSetOf<String>()
    var shortIndex = 0
    var shortActions: View? = null
    var shortChrome: View? = null
    var showShortError: ((Boolean) -> Unit)? = null
    /** Lecteur Short en flux direct : position/durée toutes les secondes et nombre de J’aime YouTube. */
    var shortTick: ((Double, Double) -> Unit)? = null
    var shortInfo: ((StreamInfo) -> Unit)? = null

    /**
     * Shorts ouverts depuis l’accueil, une chaîne ou une liste : la suite vient du fil Shorts recommandé, ajoutée bien
     * avant d’arriver au bout (8 Shorts d’avance). On fait défiler à l’infini, sans message « dernière vidéo ».
     */
    var shortTail: ShortSession? = null
    private var shortSource: ShortSource? = null
    private var shortSourceLoading = false
    private var automaticAdvancePending = false
    var shortPreload: ShortPreload? = null

    fun openShorts(videos: List<Video>, index: Int, from: Screen = a.screen, startAt: Double = 0.0,
                            source: ShortSource? = null) {
        shortPlayerSession = null
        pendingShortAdvance = null
        shortSource = source
        shortSourceLoading = false
        shortPlaylist = videos
        shortIndex = index
        shortTail = null
        a.playback.watch(videos[index], from, true, startAt)
        // Une liste courte se prolonge tout de suite avec le fil Shorts (le grid, lui, fixe sa session juste après).
        a.frame.postDelayed({ extendShortPlaylist() }, 1500)
    }

    fun extendShortPlaylist() {
        if (shortPlayerSession != null || a.screen != Screen.SHORT_PLAYER) return
        val source = shortSource
        if (source != null && source.hasMore()) {
            if (shortPlaylist.size - shortIndex <= 8 && !shortSourceLoading) {
                shortSourceLoading = true
                source.load { found ->
                    if (shortSource !== source) return@load
                    shortSourceLoading = false
                    if (shortPlayerSession != null || a.screen != Screen.SHORT_PLAYER) return@load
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
        val tail = shortTail ?: a.shortsScreen.ensureShortSession().also { shortTail = it }
        val present = shortPlaylist.mapTo(HashSet(), Video::id)
        val extra = tail.items.filter { it.id !in present && it.id !in unavailableShorts }
        if (extra.isNotEmpty()) shortPlaylist = shortPlaylist + extra
        if (shortPlaylist.size - shortIndex <= 8 && tail.hasMore) a.shortsScreen.loadShortPage(tail, preferBuffered = true)
    }

    fun advanceAtEnd() {
        if (a.screen != Screen.SHORT_PLAYER || !a.inForeground || !library.autoAdvanceShorts) return
        val expected = a.generation
        a.frame.post {
            if (a.generation == expected && a.screen == Screen.SHORT_PLAYER && a.inForeground &&
                a.hasWindowFocus() && library.autoAdvanceShorts && pendingShortAdvance == null) {
                automaticAdvancePending = true
                moveShort(1)
                if (pendingShortAdvance == null) automaticAdvancePending = false
            }
        }
    }

    fun cancelAutomaticAdvance() {
        if (automaticAdvancePending) pendingShortAdvance = null
        automaticAdvancePending = false
    }

    fun moveShort(delta: Int) {
        val session = shortPlayerSession
        if (session != null) shortPlaylist = session.items.toList()
        val next = if (session?.mode == ShortFeedMode.SUBSCRIPTIONS) {
            val followed = a.channelsScreen.followedChannels().mapTo(HashSet(), Channel::id)
            val disliked = library.dislikedIds()
            adjacentShort(shortPlaylist, shortIndex, delta, unavailableShorts) {
                it.channelId in followed && it.channelId !in a.videoCards.hiddenIds && it.id !in disliked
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
                    a.shortsScreen.loadShortPage(tail, retry = true, preferBuffered = true)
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
                a.shortsScreen.loadShortPage(session, retry = true, preferBuffered = true)
                return
            }
            return
        }
        cancelAutomaticAdvance()
        pendingShortAdvance = null
        shortIndex = next
        if (session != null && session === a.shortsScreen.shortSession) a.shortsScreen.shortsTabResume = maxOf(a.shortsScreen.shortsTabResume, next)
        if (session == null && shortIndex > a.shortsScreen.SHORT_WINDOW) {
            // Liste ouverte ailleurs : on ne garde qu’une vingtaine de Shorts derrière soi.
            val drop = shortIndex - a.shortsScreen.SHORT_WINDOW
            shortPlaylist = shortPlaylist.drop(drop)
            shortIndex -= drop
        }
        a.playback.watch(shortPlaylist[shortIndex], a.playback.watchBack, true)
        // La recherche de la suite attend un peu : la bande passante va d’abord au Short qui démarre.
        if (session != null && shortIndex >= shortPlaylist.size - 8) a.frame.postDelayed({ a.shortsScreen.loadShortPage(session, preferBuffered = true) }, 1500)
        if (session == null) a.frame.postDelayed({ extendShortPlaylist() }, 1500)
    }

    fun skipMissingShort(id: String): Boolean {
        if (a.screen != Screen.SHORT_PLAYER || shortPlaylist.getOrNull(shortIndex)?.id != id) return false
        unavailableShorts.add(id)
        if (!a.inForeground) return false
        val before = a.generation
        moveShort(1)
        return a.generation != before
    }

    fun prepareNextShort(current: Video, playing: DirectPlayer) {
        if (!a.inForeground || a.screen != Screen.SHORT_PLAYER || a.playback.direct !== playing) return
        val queue = shortPlayerSession?.items ?: shortPlaylist
        val disliked = library.dislikedIds()
        val ids = upcomingShorts(queue, shortIndex, current.id, unavailableShorts, a.videoCards.hiddenIds, disliked)
        playing.preloadNext(ids, library.directQuality)
    }

    /** La vidéo occupe toute la surface. Les commandes se superposent au-dessus de la barre de lecture. */
    /** [surface] : vue du lecteur ; [web] : la même vue quand c’est le lecteur YouTube intégré, null en flux direct. */
    fun showShortPlayer(surface: View, web: WebView?, video: Video) {
        val white = Color.WHITE
        val playback = FrameLayout(a).apply { setBackgroundColor(Color.BLACK) }
        a.frame.addView(playback, FrameLayout.LayoutParams(-1, -1))
        playback.addView(surface, FrameLayout.LayoutParams(-1, -1))
        val directPlayer = a.playback.direct.takeIf { web == null }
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
            val tapLayer = View(a)
            playback.addView(tapLayer, FrameLayout.LayoutParams(-1, -1))
            playback.addView(pauseBadge, FrameLayout.LayoutParams(dp(76), dp(76), Gravity.CENTER))
            tapLayer.setOnClickListener {
                if (a.playback.direct !== directPlayer) return@setOnClickListener
                if (directPlayer.wantsToPlay) directPlayer.pause() else directPlayer.play()
                val paused = !directPlayer.wantsToPlay
                a.gestures.playerPaused = paused
                // L’icône confirme la pause puis s’efface : elle ne reste pas au milieu de l’image.
                // La pause reste visible par la barre image par image en haut et le point de la barre de lecture.
                pauseBadge.removeCallbacks(fadePauseBadge)
                pauseBadge.animate().cancel()
                pauseBadge.alpha = 1f
                pauseBadge.visibility = if (paused) View.VISIBLE else View.GONE
                if (paused) {
                    a.motion.pop(pauseBadge)
                    pauseBadge.postDelayed(fadePauseBadge, 700)
                }
            }
        }
        val chrome = FrameLayout(a)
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
        header.addView(iconButton(Glyph.BACK, "Retour", white) { a.onBackPressed() }.apply {
            background = ripple(0x70000000, 24)
        })
        header.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
        val fallback = iconButton(Glyph.EXTERNAL, "Ouvrir sur YouTube", white) { a.openExternal(a.videoDetails.videoUri(current)) }
        fallback.visibility = View.GONE
        header.addView(fallback)
        val options = iconButton(Glyph.MORE, "Options du Short", white).apply { background = ripple(0x70000000, 24) }
        header.addView(options)
        chrome.addView(header, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        val rail = column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val controls = ScrollView(a).apply {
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
            val button = FrameLayout(a).apply {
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
            button.contentDescription = a.videoDetails.likeLabel(current.id)
        }
        val (likeButton, likeCaption) = railAction(Glyph.HEART, "J’aime") { button, caption ->
            // Stocké uniquement sur le téléphone : rien n’est envoyé à YouTube.
            val liked = library.toggleLike(current)
            a.feedLoader.feedCache = null
            paintLike(button, caption)
            a.motion.likeBurst(button, liked)
        }
        paintLike(likeButton, likeCaption)
        fun paintDislike(button: FrameLayout, caption: TextView) {
            val disliked = library.isDisliked(current.id)
            (button.getChildAt(0) as ImageView).setImageDrawable(GlyphDrawable(Glyph.DISLIKE, if (disliked) accent else white))
            caption.text = if (disliked) "Écarté" else "Pas pour moi"
        }
        val (dislikeButton, dislikeCaption) = railAction(Glyph.DISLIKE, "Pas pour moi") { button, caption ->
            val hidden = library.toggleDislike(current)
            a.feedLoader.feedCache = null
            paintDislike(button, caption)
            paintLike(likeButton, likeCaption)
            a.motion.dislikeNudge(caption, hidden)
            if (hidden) {
                // Proposition d’aller plus loin : masquer toute la chaîne (bandeau 6 s, au-dessus de la barre du Short).
                val disliked = current
                if (YouTubeLinks.isChannelId(disliked.channelId)) a.captureTools.actionBanner("Noté : moins de Shorts comme celui-ci.",
                    "Ou écarte toute la chaîne ${disliked.channel.ifBlank { "" }}".trim() + ".", "Masquer la chaîne", Glyph.CLOSE,
                    { hideShortChannel(disliked) }, bottom = 96, lifetime = 6_000)
                else notice("Noté : moins de Shorts comme celui-ci.", short = true)
                // Comme sur YouTube : on passe au Short suivant.
                val shown = current.id
                button.postDelayed({ if (a.screen == Screen.SHORT_PLAYER && current.id == shown) moveShort(1) }, 600)
            } else notice("Short rétabli.", short = true)
        }
        paintDislike(dislikeButton, dislikeCaption)
        railAction(Glyph.COMMENT, "Commentaires") { _, _ -> a.videoDetails.showComments(current) }
        railAction(Glyph.SHARE, "Partager") { _, _ -> a.videoDetails.share(current) }
        val channelSlot = FrameLayout(a).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(white) }
            setPadding(dp(2), dp(2), dp(2), dp(2))
        }
        // Avatar avec la pastille « + » dessous tant que la chaîne n’est pas suivie (comme TikTok).
        val channelHolder = FrameLayout(a).apply { clipChildren = false; clipToPadding = false }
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
                if (YouTubeLinks.isChannelId(current.channelId)) a.channelsScreen.openChannel(Channel(current.channelId, current.channel))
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
            val timeline = ScrubBar(a, ::dp, duration = { directPlayer.duration },
                onScrub = { seconds -> if (a.playback.direct === directPlayer) directPlayer.scrub(seconds) },
                onCommit = { seconds -> if (a.playback.direct === directPlayer) directPlayer.seekTo(seconds) },
                onDragging = { on ->
                    info.animate().alpha(if (on) 0f else 1f).setDuration(120).start()
                    // Pause pendant le glissement ; au relâcher, reprise seulement si la vidéo tournait.
                    if (a.playback.direct === directPlayer) {
                        if (on) { scrubbing = true; resumeAfterScrub = directPlayer.wantsToPlay; directPlayer.pause() }
                        else { scrubbing = false; if (resumeAfterScrub) directPlayer.play() }
                    }
                })
            shortTick = { position, duration ->
                timeline.update(position, duration)
                if (!a.gestures.playerPaused || scrubbing) pauseBadge.visibility = View.GONE
            }
            chrome.addView(timeline, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = dp(14) })
        }

        fun paintChannel() {
            val id = current.channelId
            val valid = YouTubeLinks.isChannelId(id)
            handle.text = current.channel.ifBlank { "YouTube" }.let { if (it.startsWith("@")) it else "@" + it.replace(" ", "") }
            channelSlot.removeAllViews()
            channelSlot.addView(a.avatars.avatar(id, current.channel, 44), FrameLayout.LayoutParams(-1, -1))
            for (i in channelHolder.childCount - 1 downTo 0) {
                if (channelHolder.getChildAt(i) !== channelSlot) channelHolder.removeViewAt(i)
            }
            a.avatars.followBadge(id, current.channel, glyphSize = 16) { paintChannel() }?.let { badge ->
                channelHolder.addView(badge, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
            }
            val followed = library.isFollowed(id)
            follow.visibility = if (valid) View.VISIBLE else View.GONE
            follow.text = if (followed) "Suivi ✓" else "Suivre"
            follow.setTextColor(if (followed) white else Color.BLACK)
            follow.background = ripple(if (followed) 0x66000000 else white, 18)
            follow.setOnClickListener {
                if (followed) library.unfollow(id) else library.follow(Channel(id, current.channel.ifBlank { id }))
                a.feedLoader.feedCache = null
                a.motion.followBurst(follow, !followed)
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
                a.knownVideos.put(current.id, current)
                paintChannel()
            }
        }

        var captions = false
        options.setOnClickListener {
            optionSheet("Options du Short", buildList {
                add(Triple(Glyph.SAVE, "Enregistrer dans une playlist") { a.libraryScreen.chooseLocalPlaylist(current) })
                if (a.playback.watchBack == Screen.SHORTS) add(Triple(Glyph.SHORTS, "Changer de fil Shorts") {
                    optionSheet("Fil Shorts", ShortFeedMode.entries.map { mode ->
                        Triple(if (mode == library.shortFeedMode) Glyph.CHECK else Glyph.SHORTS, mode.title) {
                            if (mode != library.shortFeedMode) a.shortsScreen.selectShortMode(mode)
                        }
                    })
                })
                add(Triple(Glyph.LIST, "Description") { a.videoDetails.showDescription(current) })
                if (current.title.isNotBlank()) add(Triple(Glyph.EXTERNAL, "Traduire le titre en français · Google") {
                    a.openExternal(Uri.parse("https://translate.google.com/").buildUpon()
                        .appendQueryParameter("sl", "auto")
                        .appendQueryParameter("tl", "fr")
                        .appendQueryParameter("text", current.title)
                        .appendQueryParameter("op", "translate").build())
                })
                if (YouTubeLinks.isChannelId(current.channelId)) add(Triple(Glyph.CLOSE,
                    "Masquer la chaîne ${current.channel.ifBlank { "" }}".trim()) { hideShortChannel(current) })
                add(Triple(Glyph.LIBRARY, "Garder dans mes Shorts") {
                    library.saveShort(current)
                    a.shortsScreen.shortSession = null; a.shortsScreen.shortsTabResume = -1
                    notice("Short enregistré sur ce téléphone.", short = true)
                })
                if (web == null && directPlayer != null) add(Triple(Glyph.CAPTIONS,
                    if (directPlayer.captions) "Désactiver les sous-titres" else "Activer les sous-titres") {
                    if (!directPlayer.captionsAvailable) notice("Sous-titres indisponibles pour ce Short.", short = true)
                    else directPlayer.captions = !directPlayer.captions
                })
                if (web != null) add(Triple(Glyph.CAPTIONS, if (captions) "Désactiver les sous-titres" else "Activer les sous-titres") {
                    web.evaluateJavascript("window.digtubeCaptions && window.digtubeCaptions(${!captions})") { value ->
                        if (a.playback.player == web) {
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
                                a.playback.watch(current, a.playback.watchBack, true, startAt = directPlayer.position)
                            }
                        }
                    })
                })
                if (a.gestures.playerPaused) {
                    if (web == null && directPlayer != null) {
                        add(Triple(Glyph.CHEVRON_LEFT, "Image précédente") { directPlayer.step(-1) })
                        add(Triple(Glyph.CHEVRON, "Image suivante") { directPlayer.step(1) })
                    } else {
                        add(Triple(Glyph.CHEVRON_LEFT, "Reculer de 0,25 s") { a.gestures.seekPausedVideo(-.25) })
                        add(Triple(Glyph.CHEVRON, "Avancer de 0,25 s") { a.gestures.seekPausedVideo(.25) })
                    }
                }
                if (library.ai.enabled) add(Triple(Glyph.SPARK, "Explorer avec l’IA") { a.aiPanel.explore(current) })
                add(Triple(Glyph.DOWNLOAD, "Télécharger le Short") { a.downloads.open(current) })
                add(Triple(Glyph.CAMERA, "Enregistrer une capture") { a.captureTools.captureShort(surface, current) })
                if (shortIndex > 0) add(Triple(Glyph.BACK, "Short précédent") { moveShort(-1) })
                if (shortIndex < shortPlaylist.lastIndex || shortPlayerSession?.hasMore == true) {
                    add(Triple(Glyph.FORWARD, "Short suivant") { moveShort(1) })
                }
                add(Triple(Glyph.EXTERNAL, "Ouvrir sur YouTube") { a.openExternal(a.videoDetails.videoUri(current)) })
            })
        }

        a.videoDetails.resolveVideo(video) { details ->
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
            Triple(if (active == rate) Glyph.CHECK else Glyph.PLAY, title) { if (a.playback.direct === player) player.speed = rate }
        })
    }

    fun compactCount(count: Long): String = CompactDecimalFormat.getInstance(Locale.FRENCH,
        CompactDecimalFormat.CompactStyle.SHORT).format(count)

    private fun shortPlaybackSpeed(web: WebView) {
        web.evaluateJavascript("window.digtubePlaybackRates && window.digtubePlaybackRates()") { values ->
            if (a.playback.player != web) return@evaluateJavascript
            val rates = runCatching { JSONArray(values.orEmpty()) }.getOrNull()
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
                    if (a.playback.player == web) web.evaluateJavascript("window.digtubeSetPlaybackRate($rate)", null)
                }
            })
        }
    }

    /** Shorts : masque la chaîne du Short affiché, retire ses Shorts à venir et passe au suivant. */
    private fun hideShortChannel(video: Video) {
        if (!YouTubeLinks.isChannelId(video.channelId)) return
        a.videoCards.askHideChannel(Channel(video.channelId, video.channel.ifBlank { video.channelId })) {
            val id = video.channelId
            shortPlayerSession?.items?.let { items ->
                val keep = items.filterIndexed { index, item -> index <= shortIndex || item.channelId != id }
                items.clear(); items.addAll(keep)
            }
            shortPlaylist = shortPlaylist.filterIndexed { index, item -> index <= shortIndex || item.channelId != id }
            a.shortsScreen.shortSession = null; a.shortsScreen.shortsTabResume = -1
            a.feedLoader.feedCache = null
            // Short affiché encore de cette chaîne (menu) : on passe au suivant ; sinon (bandeau après « Pas pour moi »,
            // déjà passé au suivant) on reste.
            if (a.screen == Screen.SHORT_PLAYER && shortPlaylist.getOrNull(shortIndex)?.channelId == id) moveShort(1)
        }
    }
}
