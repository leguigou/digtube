package fr.digtube

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.icu.text.CompactDecimalFormat
import android.icu.text.RelativeDateTimeFormatter
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale
import java.util.WeakHashMap
import kotlin.math.roundToInt

private const val NEW_BADGE = "digtube_new_badge"

/** Cartes de vidéos et de Shorts, menu ⋮, aperçus et masquage d’une chaîne. */
internal class VideoCards(a: MainActivity) : Ui(a) {
    /** Chaînes masquées (copie en mémoire) : le fil infini et les encarts les sautent sans recharger. */
    val hiddenIds: MutableSet<String> by lazy { library.hiddenChannels().mapTo(HashSet(), Channel::id) }
    /** Vues affichées, par chaîne : masquer une chaîne les retire sur place (second : garder la place dans une grille). */
    private val channelViews = WeakHashMap<View, Pair<String, Boolean>>()

    /**
     * Passe la carte d’aperçu en portrait (9:16, au plus 72 % de l’écran) ou la ramène à son format, en animant
     * sa hauteur. Le fil défile pour que la carte reste entière à l’écran : sinon l’aperçu, à moitié caché,
     * passerait à la vidéo suivante.
     */
    private val previewShapes = WeakHashMap<View, Animator>()

    // Formateurs « 12 k vues » et « il y a 2 jours » créés une fois (par fil d’exécution) au lieu d’une fois par carte.
    private val viewsFormat = ThreadLocal.withInitial {
        CompactDecimalFormat.getInstance(Locale.FRENCH, CompactDecimalFormat.CompactStyle.SHORT)
    }
    private val dateFormat = ThreadLocal.withInitial { RelativeDateTimeFormatter.getInstance(Locale.FRENCH) }

    fun card(list: LinearLayout, video: Video, from: Screen, reason: String? = null) {
        if (from == Screen.HOME && video.channelId in hiddenIds) return
        // Accueil : la carte du rendu précédent est reprise telle quelle si la vidéo n’a pas changé (images,
        // avatar et aperçu restent en place, rien ne clignote). Sinon elle est reconstruite.
        val signature = listOf(video, reason, library.wideVideos)
        if (from == Screen.HOME) {
            a.home.homeCardsPrevious.remove(video.id)?.takeIf { it.first == signature }?.second?.let { view ->
                (view.parent as? ViewGroup)?.removeView(view)
                list.addView(view)
                if (library.wideVideos) unclipParents(view)
                a.home.homeCards[video.id] = signature to view
                a.home.feedCardsReused++
                return
            }
            a.home.feedCardsBuilt++
        }
        val item = column()
        trackChannel(item, video.channelId)
        val previews = from == Screen.HOME && a.playback.feedPreview.attached && !video.explicitShort
        fun openVideo() {
            if (previews) a.playback.feedPreview.open(video) { seconds -> a.playback.watch(video, from, startAt = seconds) }
            else a.playback.watch(video, from)
        }
        // Option « toute la largeur » : la vignette déborde des marges de 16 dp de la page, angles droits.
        val wide = library.wideVideos && (from == Screen.HOME || from == Screen.SEARCH)
        val cover = MediaFrame(a, 16f / 9f, minHeight = if (previews) dp(200) else 0, maxHeight = dp(if (wide) 420 else 360)).apply {
            background = if (wide) ColorDrawable(surface) else rounded(surface, 18)
            clipToOutline = !wide
            isFocusable = true
            contentDescription = video.label
            foreground = ripple(Color.TRANSPARENT, 18)
            setOnClickListener { openVideo() }
            a.motion.pressable(this)
        }
        // Accueil : une miniature verticale (bandes noires sur les côtés) d’une vidéo de 3 min au plus ou de durée
        // inconnue trahit un Short que YouTube n’a pas signalé. La carte s’efface et la vidéo rejoindra les Shorts.
        val checkFormat = from == Screen.HOME && !video.explicitShort && (video.seconds ?: 0L) <= 180 && video.id !in a.playback.formatChecked
        cover.addView(a.imageLoader.thumbnail(video, if (!checkFormat) null else { bitmap ->
            if (a.playback.formatChecked.add(video.id) && runCatching { VerticalThumbs.isVertical(bitmap) }.getOrDefault(false)) {
                library.addVertical(listOf(video.id))
                a.feedLoader.feedCache = a.feedLoader.feedCache?.map { if (it.id == video.id) it.copy(explicitShort = true) else it }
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
        info.addView(a.avatars.FollowAvatar(video.channelId, video.channel, 38), LinearLayout.LayoutParams(dp(38), dp(38 + 10)).apply {
            marginEnd = dp(12); topMargin = dp(2)
        })
        val copy = column().apply {
            setOnClickListener { openVideo() }
            addView(label(video.label, 16, textColor, true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
            // La raison (« Pour toi »…) tient en fin de ligne d’infos, en couleur, au lieu d’une pastille sur sa propre ligne.
            val meta = SpannableStringBuilder(metadata(video))
            fun tag(text: String, color: Int) {
                if (meta.isNotEmpty()) meta.append(" · ")
                val start = meta.length
                meta.append(text)
                meta.setSpan(ForegroundColorSpan(color), start, meta.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                meta.setSpan(StyleSpan(Typeface.BOLD), start, meta.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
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
        info.addView(a.avatars.videoHeart(video))
        info.addView(videoMenu(video, item))
        item.addView(info)
        a.motion.cascade(item)
        list.addView(item, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(18); topMargin = dp(8) })
        if (from == Screen.HOME) a.home.homeCards[video.id] = signature to item
    }

    /** Jusqu’à la page comprise : ni rognage des enfants, ni rognage aux marges intérieures (vignettes pleine largeur). */
    private fun unclipParents(item: View) {
        item.post {
            var parent = item.parent
            while (parent is ViewGroup) {
                parent.clipChildren = false
                parent.clipToPadding = false
                if (parent === a.body) break
                parent = parent.parent
            }
        }
    }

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
        val sound = overlayButton(Glyph.MUTED, "Activer le son de l’aperçu") { a.playback.feedPreview.toggleSound(cover) }
        val captions = overlayButton(Glyph.CAPTIONS, "Activer les sous-titres de l’aperçu") {
            a.playback.feedPreview.toggleCaptions(cover) { notice("Sous-titres indisponibles pour cet aperçu.", short = true) }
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
        val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x8CFFFFFF.toInt() }
        val shade = Paint()
        val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x59000000 }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = red }
        val timeline = object : View(a) {
            private var shadedHeight = -1
            override fun onDraw(canvas: Canvas) {
                // Dégradé sombre en bas de l’image pour que le trait ressorte sur une vidéo claire.
                if (shadedHeight != height) shade.shader = LinearGradient(
                    0f, 0f, 0f, height.toFloat(), 0x00000000, 0x80000000.toInt(), Shader.TileMode.CLAMP)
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
            override fun onTouchEvent(event: MotionEvent): Boolean {
                fun at() { fraction = ((event.x - dp(14)) / (width - dp(28)).coerceAtLeast(1)).coerceIn(0f, 1f); invalidate() }
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { parent?.requestDisallowInterceptTouchEvent(true); dragging = true; at() }
                    MotionEvent.ACTION_MOVE -> at()
                    MotionEvent.ACTION_UP -> { at(); dragging = false; invalidate(); a.playback.feedPreview.seek(cover, fraction.toDouble()) }
                    MotionEvent.ACTION_CANCEL -> { dragging = false; invalidate() }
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
        a.playback.feedPreview.register(cover, video, renderProgress = showProgress) { state ->
            // Promotion rémunérée déclarée : bandeau en haut de la vignette dès que l’aperçu démarre, le temps indiqué par YouTube.
            // Une fois par lecture de l’aperçu (couper le son ou les sous-titres ne la refait pas apparaître).
            if (state == null) { paidShown = false; cover.findViewWithTag<View>(PAID_BADGE)?.let(cover::removeView) }
            else if (!paidShown) PaidPromotions.get(video.id)?.let { paidShown = true; a.sponsorSkips.paidBadge(cover, it, small = true) }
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

    private fun previewShape(cover: MediaFrame, portrait: Boolean) {
        val width = cover.width.takeIf { it > 0 } ?: return
        val from = cover.height
        val to = if (portrait) minOf(width * 16 / 9, (a.resources.displayMetrics.heightPixels * .72f).roundToInt())
            else cover.naturalHeight(width)
        val scroll = generateSequence(cover.parent) { it.parent }.firstOrNull { it is ScrollView } as? ScrollView
        previewShapes[cover]?.cancel()
        val animator = ValueAnimator.ofInt(from, to).apply {
            duration = if (LikeEffect.animate()) 240 else 1
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val height = it.animatedValue as Int
                cover.fixedHeight = height
                if (portrait && scroll != null) {
                    val place = Rect()
                    scroll.offsetDescendantRectToMyCoords(cover, place)
                    // Bas de la carte au-dessus de la barre de navigation flottante, sans cacher son haut.
                    val bottom = place.top + height + dp(110) - scroll.height
                    val top = maxOf(place.top - dp(72), scroll.scrollY)
                    val y = maxOf(scroll.scrollY, bottom).coerceAtMost(top)
                    if (y != scroll.scrollY) scroll.scrollTo(0, y)
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (previewShapes[cover] === animation) previewShapes.remove(cover)
                    if (!portrait) cover.fixedHeight = null
                }
            })
        }
        previewShapes[cover] = animator
        animator.start()
    }

    /** Vignette à gauche, texte à droite : liste compacte des vidéos d’une chaîne, de l’historique, etc. */
    fun compactRow(list: LinearLayout, video: Video, from: Screen, showChannel: Boolean = false,
                            note: String? = null, onPlay: () -> Unit = { a.playback.watch(video, from) },
                            onOptions: (() -> Unit)? = null) {
        val line = row().apply {
            gravity = Gravity.TOP
            setPadding(0, dp(6), 0, dp(6))
            background = ripple(Color.TRANSPARENT, 18)
            isFocusable = true
            contentDescription = listOfNotNull(video.label, note).joinToString(" · ")
            setOnClickListener { onPlay() }
            a.motion.pressable(this, .98f)
        }
        trackChannel(line, video.channelId)
        val cover = MediaFrame(a, 16f / 9f).apply {
            background = rounded(surface, 12)
            clipToOutline = true
        }
        cover.addView(a.imageLoader.thumbnail(video), FrameLayout.LayoutParams(-1, -1))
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
        side.addView(a.avatars.videoHeart(video))
        side.addView(if (onOptions == null) videoMenu(video, line)
            else iconButton(Glyph.MORE, "Options pour ${video.label}") { onOptions() })
        line.addView(side)
        a.motion.cascade(line)
        list.addView(line, LinearLayout.LayoutParams(-1, -2))
        if (video.title.isBlank()) {
            // Les anciens J’aime ne gardaient que l’identifiant : on complète le titre en arrière-plan.
            val catalog = Catalog(library.apiKey)
            a.imageLoader.images.execute {
                runCatching { catalog.details(video) }.getOrNull()?.let { details ->
                    a.runOnUiThread {
                        if (a.isDestroyed) return@runOnUiThread
                        val resolved = details.copy(explicitShort = video.explicitShort)
                        a.knownVideos.put(resolved.id, resolved)
                        library.enrichLike(resolved)
                        if (from == Screen.LOCAL_PLAYLIST) a.libraryScreen.localPlaylists.enrich(resolved)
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

    fun trackChannel(view: View, channelId: String, keepSpace: Boolean = false) {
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

    fun openShortFromShelf(videos: List<Video>, index: Int, from: Screen, source: ShortSource? = null) {
        val playlist = videos.map { candidate ->
            a.knownVideos.get(candidate.id)?.copy(explicitShort = candidate.explicitShort) ?: candidate
        }
        a.shortPlayer.openShorts(playlist, index, from, source = source)
    }

    fun shortCarousel(parent: LinearLayout, videos: List<Video>) {
        shortShelfHeader(parent, "Shorts") { a.show(Screen.SHORTS) }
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
        val carousel = object : HorizontalScrollView(a) {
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
        carousel.setOnScrollChangeListener { _, _, _, _, _ -> a.shortsScreen.recordVisibleShorts(); a.imageLoader.trimImages() }
        parent.addView(carousel, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        gap(parent)
    }

    fun shortGrid(parent: LinearLayout, videos: List<Video>, title: String?, from: Screen, limit: Int = 20,
                           columns: Int = if (a.resources.configuration.screenWidthDp >= 720) 4 else 2,
                           more: (() -> Unit)? = null, onPlay: ((Int) -> Unit)? = null) {
        if (videos.isEmpty()) return
        if (title != null) shortShelfHeader(parent, title, more)
        videos.take(limit).chunked(columns).forEachIndexed { rowIndex, entries ->
            addShortRow(parent, columns) { slot ->
                val video = entries.getOrNull(slot)
                if (video == null) View(a) else shortTile(video) {
                    val index = rowIndex * columns + slot
                    if (onPlay != null) onPlay(index) else openShortFromShelf(videos, index, from)
                }.also { trackChannel(it, video.channelId, keepSpace = true) }
            }
        }
        gap(parent)
    }

    fun addShortRow(parent: LinearLayout, columns: Int, tile: (Int) -> View) {
        val line = row().apply { gravity = Gravity.TOP }
        repeat(columns) { slot ->
            line.addView(tile(slot), LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (slot > 0) marginStart = dp(8)
            })
        }
        parent.addView(line, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
    }

    /** Même pied de vignette dans les grilles et les carrousels. */
    inner class ShortFooter(private var video: Video, private val title: TextView) : FrameLayout(a) {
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
            val views = info.views ?: a.knownVideos.get(info.id)?.views
            val badge = a.avatars.followBadge(info.channelId, info.channel, glyphSize = 18, shortTile = true)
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

    fun shortTile(video: Video, play: () -> Unit): View {
        val tile = MediaFrame(a, 9f / 16f).apply {
            // Fond sombre de la palette (celui des vidéos) en clair comme en sombre : le cœur et le titre blancs
            // restent lisibles avant l’arrivée de la miniature.
            background = rounded(0xFF1B1B24.toInt(), 18)
            foreground = ripple(Color.TRANSPARENT, 18)
            clipToOutline = true
            isFocusable = true
            contentDescription = video.label
            setOnClickListener { play() }
            a.motion.pressable(this)
        }
        a.motion.cascade(tile)
        if ((a.screen == Screen.HOME || a.screen == Screen.SHORTS) && video.id !in a.shortsScreen.shortExposedThisLaunch) {
            tile.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) {
                    if (video.id in a.shortsScreen.shortExposedThisLaunch) return
                    a.shortsScreen.shortExposureViews[view] = video.id
                    a.shortsScreen.scheduleShortExposures()
                }

                override fun onViewDetachedFromWindow(view: View) {
                    a.shortsScreen.shortExposureViews.remove(view)
                }
            })
        }
        tile.addView(a.imageLoader.thumbnail(video), FrameLayout.LayoutParams(-1, -1))
        val shade = View(a).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.TRANSPARENT, 0xE90B0C12.toInt()))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        tile.addView(shade, FrameLayout.LayoutParams(-1, dp(102), Gravity.BOTTOM))
        newBadge(tile, video)
        val title = label(video.label, 16, Color.WHITE, true).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val footer = ShortFooter(video, title)
        tile.addView(footer, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        tile.addView(FrameLayout(a).apply {
            val liked = library.isLiked(video.id)
            addView(icon(if (liked) Glyph.HEART_FILLED else Glyph.HEART, if (liked) heart else Color.WHITE),
                FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
            contentDescription = a.videoDetails.likeLabel(video.id)
            isFocusable = true
            setOnClickListener {
                val now = library.toggleLike(video)
                (getChildAt(0) as ImageView).setImageDrawable(GlyphDrawable(if (now) Glyph.HEART_FILLED else Glyph.HEART, if (now) heart else Color.WHITE))
                contentDescription = a.videoDetails.likeLabel(video.id)
                a.motion.likeBurst(this, now)
            }
        }, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END))
        if (video.title.isBlank()) {
            val catalog = Catalog(library.apiKey)
            a.imageLoader.images.execute {
                runCatching { catalog.details(video) }.getOrNull()?.let { info ->
                    a.knownVideos.put(info.id, info)
                    a.runOnUiThread {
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
        val parent = card.parent as? ViewGroup ?: return
        val scroll = a.pageScroll.readingOrigin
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
                Triple(Glyph.SAVE, "Enregistrer dans une playlist") { a.libraryScreen.chooseLocalPlaylist(video) },
                Triple(Glyph.HEART, if (library.isLiked(video.id)) "Retirer des J’aime" else "Ajouter aux J’aime") {
                    library.toggleLike(video)
                    a.feedLoader.feedCache = null
                },
                Triple(Glyph.DISLIKE, if (library.isDisliked(video.id)) "Rétablir cette vidéo" else "Pas pour moi") {
                    val now = library.toggleDislike(video)
                    if (now && a.screen != Screen.HISTORY && a.screen != Screen.LIBRARY) removeVideoCard(card)
                    notice(if (now) "Vidéo écartée. Annulable dans Historique › J’aime › Pas pour moi." else "Vidéo rétablie.", short = true)
                },
                Triple(Glyph.SHARE, "Partager") { a.videoDetails.share(video) },
                Triple(Glyph.DOWNLOAD, "Télécharger") { a.downloads.open(video) },
                Triple(Glyph.EXTERNAL, "Ouvrir sur YouTube") { a.openExternal(a.videoDetails.videoUri(video)) }
            ) + listOfNotNull(Triple<Glyph, String, () -> Unit>(Glyph.SPARK, "Explorer avec l’IA") {
                a.aiPanel.explore(video)
            }.takeIf { library.ai.enabled }) + listOfNotNull(Triple<Glyph, String, () -> Unit>(Glyph.PIP, "Picture-in-picture") {
                a.playback.watch(video, a.screen)
                a.playback.pipWhenPlaying = true
            }.takeIf {
                !video.explicitShort && a.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
            }) + listOfNotNull(Triple<Glyph, String, () -> Unit>(Glyph.PLUS, "Suivre la chaîne ${video.channel}".trim()) {
                // Chaîne ni suivie ni aimée : on peut s’y abonner (localement) sans quitter le fil.
                library.follow(Channel(video.channelId, video.channel.ifBlank { video.channelId }))
                a.avatars.refreshFollowBadges(video.channelId)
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
    fun hideChannelFromPage(channel: Channel) = askHideChannel(channel) {
        a.frame.postDelayed({
            if (a.isDestroyed || a.screen != Screen.CHANNEL) return@postDelayed
            a.motion.navigatingBack = true
            try { a.goBack() } finally { a.motion.navigatingBack = false }
        }, 400)
    }

    /** Rétablit une chaîne masquée : elle peut de nouveau apparaître dans le fil, les Shorts et les suggestions. */
    fun unhideChannel(channel: Channel) {
        library.unhideChannel(channel.id)
        hiddenIds -= channel.id
        a.feedLoader.feedCache = null
        a.home.relatedCache = null
        notice("${channel.name.ifBlank { "La chaîne" }} est rétablie.", short = true)
    }

    fun askHideChannel(channel: Channel, after: () -> Unit = {}) {
        fun hide() {
            library.hideChannel(channel)
            if (library.isFollowed(channel.id)) library.unfollow(channel.id)
            hiddenIds += channel.id
            // Pas de rechargement : les vidéos, Shorts et posts de la chaîne disparaissent sur place.
            removeChannelViews(channel.id)
            a.home.homeChannelStrip?.let { a.home.favouriteStrip(it, home = true) }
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

    private fun viewsLabel(count: Long): String {
        val formatter = CompactDecimalFormat.getInstance(Locale.FRENCH,
            CompactDecimalFormat.CompactStyle.SHORT)
        return if (count == 1L) "1 vue" else "${formatter.format(count)} vues"
    }

    fun metadata(video: Video, withChannel: Boolean = true): String {
        val published = video.publishedInstant?.toEpochMilli()
        val relative = published?.let(::relativeDate).orEmpty()
        val views = video.views?.let {
            if (it == 1L) "1 vue" else "${viewsFormat.get()!!.format(it)} vues"
        }.orEmpty()
        val channel = if (withChannel) video.channel.ifBlank { "YouTube" } else ""
        return listOf(channel, views, relative).filter(String::isNotBlank).joinToString(" · ")
    }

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

    fun durationLabel(seconds: Long): String = if (seconds >= 3600)
        String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    else String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}
