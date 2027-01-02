package fr.digtube

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import java.util.Locale
import kotlin.math.roundToInt

/** Images de profil des chaînes et boutons Suivre / J’aime qui leur sont associés. */
internal class Avatars(a: MainActivity) : Ui(a) {
    // ---------- Images de profil des chaînes (mémorisées sur le téléphone)

    val avatarUrls = HashMap<String, String>()
    private val avatarWaiting = HashMap<String, MutableList<(String) -> Unit>>()
    val avatarTried = HashSet<String>()
    private val avatarQueue = LinkedHashSet<String>()
    private var avatarFlushPlanned = false

    fun loadAvatarCache() {
        val saved = a.getSharedPreferences("channel_art", Context.MODE_PRIVATE).all
        saved.forEach { (id, url) -> if (url is String) avatarUrls[id] = url }
    }

    fun rememberAvatar(id: String, url: String) {
        if (!YouTubeLinks.isChannelId(id) || !url.startsWith("https://") || avatarUrls[id] == url) return
        avatarUrls[id] = url
        a.getSharedPreferences("channel_art", Context.MODE_PRIVATE).edit().putString(id, url).apply()
        avatarWaiting.remove(id)?.forEach { it(url) }
    }

    fun avatarUrl(id: String, done: (String) -> Unit) {
        avatarUrls[id]?.let { done(it); return }
        if (!YouTubeLinks.isChannelId(id) || id in avatarTried) return
        avatarWaiting.getOrPut(id) { mutableListOf() }.add(done)
        avatarQueue += id
        if (avatarFlushPlanned) return
        avatarFlushPlanned = true
        a.frame.postDelayed({
            avatarFlushPlanned = false
            val batch = avatarQueue.take(if (library.apiKey.isBlank()) 6 else 50)
            avatarQueue.removeAll(batch.toSet())
            avatarTried += batch
            val catalog = Catalog(library.apiKey)
            a.imageLoader.images.execute {
                val found = runCatching { catalog.avatars(batch) }.getOrDefault(emptyMap())
                a.runOnUiThread {
                    if (a.isDestroyed) return@runOnUiThread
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
    fun avatar(channelId: String, name: String, size: Int, clickable: Boolean = true): FrameLayout {
        val palette = listOf(0xff6c4cff to 0xffff4f8b, 0xff00a6a6 to 0xff4f7dff, 0xffff8a3d to 0xffff3d71,
            0xff3dbf6a to 0xff00a3d9, 0xffa64dff to 0xff4f7dff, 0xfff5b400 to 0xffff6a3d)
        val (start, end) = palette[Math.floorMod((channelId.ifBlank { name }).hashCode(), palette.size)]
        val frame = FrameLayout(a).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(start.toInt(), end.toInt())).apply {
                shape = GradientDrawable.OVAL
            }
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }
        frame.addView(label(name.trim().take(1).uppercase(Locale.FRENCH).ifBlank { "▶" }, (size * .42f / 1.3f).roundToInt().coerceAtLeast(11),
            Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(-1, -1))
        val picture = ImageView(a).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        frame.addView(picture, FrameLayout.LayoutParams(-1, -1))
        if (YouTubeLinks.isChannelId(channelId)) {
            // L’URL peut être déjà connue (réponse immédiate, vue pas encore attachée) : on charge dans tous les cas.
            avatarUrl(channelId) { url -> a.imageLoader.loadImage(url, picture, ImageKind.AVATARS) }
            if (clickable) {
                frame.isFocusable = true
                frame.contentDescription = "Ouvrir la chaîne ${name.ifBlank { "YouTube" }}"
                frame.foreground = ripple(Color.TRANSPARENT, size)
                frame.setOnClickListener { a.channelsScreen.openChannel(Channel(channelId, name.ifBlank { channelId })) }
            }
        }
        return frame
    }

    /**
     * Avatar avec, comme sur TikTok, une pastille « + » en dessous tant que tu ne suis pas la chaîne. Un appui sur
     * le « + » suit la chaîne : il tourne et devient une coche avec une gerbe de confettis, puis s’efface (sur toutes
     * les cartes de la chaîne affichées). Le reste de l’avatar ouvre toujours la chaîne.
     */
    inner class FollowAvatar(private val idChannel: String, private val name: String, size: Int) :
        FrameLayout(a) {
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
    fun followBadge(channelId: String, name: String, glyphSize: Int,
                            shortTile: Boolean = false, feedAvatar: Boolean = false, onFollowed: () -> Unit = {}): FrameLayout? {
        if (!YouTubeLinks.isChannelId(channelId) || library.isFollowed(channelId)) return null
        val badge = FrameLayout(a).apply {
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
        val glyph = ImageView(a).apply {
            setImageDrawable(GlyphDrawable(Glyph.PLUS, Color.WHITE, dp(glyphSize)))
        }
        badge.addView(glyph, FrameLayout.LayoutParams(dp(glyphSize), dp(glyphSize), Gravity.CENTER))
        badge.setOnClickListener {
            if (library.isFollowed(channelId)) return@setOnClickListener
            library.follow(Channel(channelId, name.ifBlank { channelId }))
            badge.isClickable = false
            a.motion.followBurst(badge, true)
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
                if (undoable && visible && library.isFollowed(channelId) && !a.isDestroyed) {
                    a.captureTools.actionBanner("Abonnement ajouté", name.ifBlank { "Chaîne suivie" }, "Annuler", Glyph.BACK, {
                        library.unfollow(channelId)
                        refreshFollowBadges(channelId)
                    }, bottom = 88 + (a.frame.paddingBottom / a.resources.displayMetrics.density).roundToInt(), lifetime = 5000)
                }
            }
        }
        return badge
    }

    /** Synchronise toutes les vignettes de la chaîne sans reconstruire le fil. */
    fun refreshFollowBadges(channelId: String) {
        val followed = library.isFollowed(channelId)
        val wanted = "follow-badge:$channelId"
        fun walk(view: View) {
            if (view is FollowAvatar) { view.refresh(channelId); return }
            if (view is VideoCards.ShortFooter) { view.refresh(channelId); return }
            if (view.tag == wanted) {
                view.visibility = if (followed) View.GONE else View.VISIBLE
                return
            }
            if (view is ViewGroup) for (i in view.childCount - 1 downTo 0) walk(view.getChildAt(i))
        }
        a.findViewById<View>(android.R.id.content)?.let(::walk)
    }

    // ---------- Composants

    fun videoHeart(video: Video): View {
        val view = iconButton(Glyph.HEART, a.videoDetails.likeLabel(video.id))
        fun paint() {
            val liked = library.isLiked(video.id)
            (view.getChildAt(0) as ImageView).setImageDrawable(GlyphDrawable(if (liked) Glyph.HEART_FILLED else Glyph.HEART,
                if (liked) heart else muted))
            view.contentDescription = a.videoDetails.likeLabel(video.id)
        }
        paint()
        view.setOnClickListener {
            val liked = library.toggleLike(a.knownVideos.get(video.id) ?: video)
            paint()
            a.motion.likeBurst(view, liked)
            notice(if (liked) "Ajoutée à tes J’aime ♥" else "Retirée de tes J’aime", short = true)
        }
        return view
    }

    fun channelHeart(channel: Channel, size: Int = 48): View {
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
            a.feedLoader.feedCache = null
            paint()
            a.motion.likeBurst(view, liked)
            notice(if (liked) "${channel.name} ajoutée à tes chaînes aimées ♥" else "${channel.name} retirée de tes chaînes aimées", short = true)
        }
        return view
    }

    /** Bouton Suivre (dégradé) / Suivie (discret avec coche). */
    fun followToggle(channel: Channel, wide: Boolean = false, changed: () -> Unit): View {
        val followed = library.isFollowed(channel.id)
        return button(if (followed) "Suivie" else "Suivre", !followed, if (followed) Glyph.CHECK else Glyph.PLUS) {
            if (followed) library.unfollow(channel.id) else library.follow(channel)
            a.motion.followBurst(a.motion.tapped, !followed)
            a.feedLoader.feedCache = null
            changed()
        }.apply { if (wide) layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(2), dp(4), dp(4), dp(4)) } }
    }
}
