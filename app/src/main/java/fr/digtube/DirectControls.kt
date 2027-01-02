package fr.digtube

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.common.Player
import kotlin.math.abs

/**
 * Commandes du lecteur direct (vidéos classiques), sans gros bandeau sombre :
 * icônes en haut à droite, lecture au centre, temps / chapitre / plein écran au-dessus d’une barre rouge
 * découpée par chapitres, en bas. Un toucher sur la vidéo les affiche ou les masque.
 */
internal class DirectControls(
    private val a: MainActivity,
    private val player: DirectPlayer,
    private val isFullscreen: () -> Boolean,
    private val onFullscreen: () -> Unit,
    private val onPip: () -> Unit,
    private val onCapture: () -> Unit,
    private val onQuality: (Int) -> Unit,
    /** Vidéo filmée à la verticale : la lire en plein écran portrait, comme un Short (nul = bouton absent). */
    private val onPortrait: (() -> Unit)? = null,
    /** Les commandes apparaissent ou disparaissent (pour la barre image par image flottante). */
    private val onVisibility: (Boolean) -> Unit
) {
    private val red = 0xFFFF0033.toInt()
    private val handler = Handler(Looper.getMainLooper())
    var visible = false
        private set
    private var pip = false

    private val root = FrameLayout(a).apply {
        isClickable = true
        setOnClickListener { if (visible) hide() else show() }
    }
    private val layer = FrameLayout(a).apply {
        visibility = View.GONE
        // Voile léger (pas de bandeau) : juste assez pour lire les icônes blanches.
        setBackgroundColor(0x40000000)
    }
    private val top = a.ui.row().apply { setPadding(a.ui.dp(4), a.ui.dp(4), a.ui.dp(4), 0) }
    private val center = a.ui.row().apply { gravity = Gravity.CENTER }
    private val time = a.ui.label("", 14, Color.WHITE, true).apply { pill(this) }
    private val chapter = a.ui.label("", 14, Color.WHITE, true).apply {
        pill(this)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        isFocusable = true
        setOnClickListener { chapterList() }
    }
    private val fullscreen = round(Glyph.FULLSCREEN, "Plein écran", 44) { onFullscreen(); handler.post { render() } }
    private val portrait = round(Glyph.PORTRAIT, "Lire comme un Short, en plein écran vertical", 44) { onPortrait?.invoke() }.apply {
        visibility = View.GONE
    }
    private var dragging = false
    private var dragFraction = 0f
    /** Passages sponsorisés (SponsorBlock), dessinés en vert sur la barre. */
    var skipSegments: List<SkipSegment> = emptyList()
        set(value) { field = value; timeline.invalidate() }
    private var lastScrub = 0L
    private var resumeAfterDrag = false

    private val timeline = object : View(a) {
        private val base = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x4DFFFFFF }
        private val buffered = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x80FFFFFF.toInt() }
        private val played = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = red }
        private val sponsor = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE600D400.toInt() }

        override fun onDraw(canvas: Canvas) {
            val duration = player.duration
            if (duration <= 0) return
            val start = a.ui.dp(16).toFloat()
            val end = width - a.ui.dp(16).toFloat()
            val center = height - a.ui.dp(12).toFloat()
            val line = a.ui.dp(if (dragging) 9 else 3).toFloat()
            val fraction = if (dragging) dragFraction else (player.position / duration).toFloat().coerceIn(0f, 1f)
            val bufferedFraction = (player.exo.bufferedPosition / 1000.0 / duration).toFloat().coerceIn(0f, 1f)
            // Segments séparés par un petit vide à chaque début de chapitre.
            val cuts = (player.chapters.map { (it.first / duration).toFloat() }.filter { it > 0.002f && it < 0.998f } + 1f)
            val gap = if (cuts.size > 1) a.ui.dp(2).toFloat() else 0f
            var from = 0f
            cuts.forEach { cut ->
                val left = start + (end - start) * from
                val right = start + (end - start) * cut - if (cut < 1f) gap else 0f
                fun part(limit: Float, paint: Paint) {
                    val stop = minOf(right, start + (end - start) * limit)
                    if (stop > left) canvas.drawRoundRect(left, center - line / 2, stop, center + line / 2, line / 2, line / 2, paint)
                }
                part(1f, base)
                part(bufferedFraction, buffered)
                part(fraction, played)
                from = cut
            }
            skipSegments.forEach { segment ->
                val left = start + (end - start) * (segment.start / duration).toFloat().coerceIn(0f, 1f)
                val right = start + (end - start) * (segment.end / duration).toFloat().coerceIn(0f, 1f)
                if (right > left) canvas.drawRect(left, center - line / 2, maxOf(right, left + a.ui.dp(2)), center + line / 2, sponsor)
            }
            canvas.drawCircle(start + (end - start) * fraction, center, a.ui.dp(if (dragging) 14 else 7).toFloat(), played)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val duration = player.duration
            if (duration <= 0) return false
            fun at() {
                dragFraction = ((event.x - a.ui.dp(16)) / (width - a.ui.dp(32)).coerceAtLeast(1)).coerceIn(0f, 1f)
                time.text = "${clock(dragFraction * duration)} / ${clock(duration)}"
                chapter.text = chapterAt(dragFraction * duration)?.let { "$it ›" }
                invalidate()
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent?.requestDisallowInterceptTouchEvent(true); dragging = true; handler.removeCallbacks(autoHide)
                    // Pause tant que le doigt est sur la barre (sinon la lecture fait sauter l’image) ; reprise au relâcher si besoin.
                    resumeAfterDrag = player.wantsToPlay
                    player.pause()
                    at()
                    player.scrub(dragFraction * duration); lastScrub = event.eventTime
                }
                MotionEvent.ACTION_MOVE -> {
                    at()
                    // L’image suit le doigt (images clés, ~8 fois par seconde) ; recherche exacte au relâcher.
                    if (event.eventTime - lastScrub >= 120) { player.scrub(dragFraction * duration); lastScrub = event.eventTime }
                }
                MotionEvent.ACTION_UP -> {
                    at(); dragging = false; player.seekTo(dragFraction * duration)
                    if (resumeAfterDrag) player.play()
                    render(); scheduleHide()
                }
                MotionEvent.ACTION_CANCEL -> { dragging = false; if (resumeAfterDrag) player.play(); render() }
            }
            return true
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!visible) return
            render()
            handler.postDelayed(this, 250)
        }
    }
    private val autoHide = Runnable { if (player.wantsToPlay && !dragging) hide() }

    private fun pill(view: TextView) = view.apply {
        background = a.ui.rounded(0x66000000, 18)
        setPadding(a.ui.dp(12), a.ui.dp(6), a.ui.dp(12), a.ui.dp(6))
    }

    private fun round(glyph: Glyph, name: String, size: Int, fill: Int = 0x59000000, action: () -> Unit) = FrameLayout(a).apply {
        background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF),
            GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fill) }, null)
        contentDescription = name
        isFocusable = true
        addView(a.ui.icon(glyph, Color.WHITE), FrameLayout.LayoutParams(a.ui.dp(size * 11 / 20), a.ui.dp(size * 11 / 20), Gravity.CENTER))
        layoutParams = LinearLayout.LayoutParams(a.ui.dp(size), a.ui.dp(size))
        setOnClickListener { action(); scheduleHide() }
    }

    private fun flat(glyph: Glyph, name: String, tint: Int = Color.WHITE, action: () -> Unit) =
        a.ui.iconButton(glyph, name, tint) { action(); scheduleHide() }

    fun attach() {
        player.view.useController = false
        layer.addView(top, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
        layer.addView(center, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        buildButtons()
        val bottom = a.ui.row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(a.ui.dp(14), 0, a.ui.dp(10), 0) }
        bottom.addView(time)
        bottom.addView(chapter, LinearLayout.LayoutParams(-2, -2).apply { marginStart = a.ui.dp(8); weight = 0f })
        bottom.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
        bottom.addView(portrait)
        bottom.addView(fullscreen)
        layer.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = a.ui.dp(26) })
        layer.addView(timeline, FrameLayout.LayoutParams(-1, a.ui.dp(30), Gravity.BOTTOM))
        root.addView(layer, FrameLayout.LayoutParams(-1, -1))
        player.view.addView(root, FrameLayout.LayoutParams(-1, -1))
        player.exo.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (visible) { render(); scheduleHide() }
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (visible) { render(); scheduleHide() }
            }
            override fun onPlaybackStateChanged(state: Int) {
                // Fin de vidéo : on montre les commandes pour relancer.
                if (state == Player.STATE_ENDED && !pip) show()
            }
        })
    }

    fun show() {
        if (pip) return
        visible = true
        layer.visibility = View.VISIBLE
        layer.alpha = 0f
        layer.animate().alpha(1f).setDuration(150).start()
        render()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        scheduleHide()
        onVisibility(true)
    }

    fun hide() {
        if (!visible) return
        visible = false
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(autoHide)
        layer.animate().alpha(0f).setDuration(150).withEndAction { if (!visible) layer.visibility = View.GONE }.start()
        onVisibility(false)
    }

    fun pip(on: Boolean) {
        pip = on
        if (on) { hide(); layer.visibility = View.GONE }
    }

    fun release() {
        handler.removeCallbacksAndMessages(null)
    }

    private fun scheduleHide() {
        handler.removeCallbacks(autoHide)
        if (visible && player.wantsToPlay) handler.postDelayed(autoHide, 2000)
    }

    /** Reconstruit les icônes selon l’état (lecture / pause, sous-titres, chapitres, plein écran) et met le temps à jour. */
    // Boutons créés une seule fois (dans attach) : les reconstruire à chaque mise à jour du temps faisait
    // disparaître le bouton sous le doigt entre l’appui et le relâcher, d’où des touchers perdus.
    private lateinit var camera: FrameLayout
    private lateinit var captionsButton: FrameLayout
    private lateinit var left: FrameLayout
    private lateinit var toggle: FrameLayout
    private lateinit var right: FrameLayout

    private fun paint(button: FrameLayout, glyph: Glyph, name: String, tint: Int = Color.WHITE) {
        (button.getChildAt(0) as ImageView).setImageDrawable(GlyphDrawable(glyph, tint))
        button.contentDescription = name
    }

    private fun buildButtons() {
        camera = flat(Glyph.CAMERA, "Capturer cette image") { onCapture() }
        top.addView(camera)
        top.addView(flat(Glyph.PIP, "Mini-lecteur") { onPip() })
        top.addView(flat(Glyph.SPEED, "Vitesse de lecture") { speedSheet() })
        captionsButton = flat(Glyph.CAPTIONS, "Activer les sous-titres") { player.captions = !player.captions; render() }
        top.addView(captionsButton)
        top.addView(flat(Glyph.SETTINGS, "Réglages de lecture") { settingsSheet() })
        // L’état est lu au moment du toucher, pas au moment du dessin.
        left = round(Glyph.SKIP_BACK, "Reculer", 52) { if (player.wantsToPlay) previous() else { player.step(-1); render() } }
        toggle = round(Glyph.PAUSE, "Pause", 68, 0x66000000) {
            if (player.exo.playbackState == Player.STATE_ENDED) { player.seekTo(0.0); player.play() }
            else if (player.wantsToPlay) player.pause() else player.play()
            render()
        }.apply { (layoutParams as LinearLayout.LayoutParams).setMargins(a.ui.dp(28), 0, a.ui.dp(28), 0) }
        right = round(Glyph.SKIP_NEXT, "Avancer", 52) { if (player.wantsToPlay) next() else { player.step(1); render() } }
        center.addView(left)
        center.addView(toggle)
        center.addView(right)
    }

    /** Met à jour icônes, temps et chapitre (sans recréer les boutons). */
    private fun render() {
        val playing = player.wantsToPlay
        val duration = player.duration
        val position = player.position
        camera.visibility = if (playing) View.GONE else View.VISIBLE
        captionsButton.visibility = if (player.captionsAvailable) View.VISIBLE else View.GONE
        paint(captionsButton, Glyph.CAPTIONS, if (player.captions) "Désactiver les sous-titres" else "Activer les sous-titres",
            if (player.captions) a.ui.accent else Color.WHITE)
        val chapters = player.chapters.size > 1
        if (playing) {
            paint(left, Glyph.SKIP_BACK, if (chapters) "Chapitre précédent" else "Reculer de 10 secondes")
            paint(right, Glyph.SKIP_NEXT, if (chapters) "Chapitre suivant" else "Avancer de 10 secondes")
            paint(toggle, Glyph.PAUSE, "Pause")
        } else {
            // En pause : image précédente / suivante autour du bouton lecture.
            paint(left, Glyph.CHEVRON_LEFT, "Image précédente")
            paint(right, Glyph.CHEVRON, "Image suivante")
            paint(toggle, Glyph.PLAY, "Lecture")
        }

        if (!dragging) {
            time.text = if (duration > 0) "${clock(position)} / ${clock(duration)}" else clock(position)
            val title = chapterAt(position)
            chapter.text = title?.let { "$it ›" }
            chapter.visibility = if (title.isNullOrBlank()) View.GONE else View.VISIBLE
        }
        // Bouton « comme un Short » seulement pour une vidéo plus haute que large.
        val size = player.exo.videoSize
        portrait.visibility = if (onPortrait != null && size.height > size.width && size.width > 0) View.VISIBLE else View.GONE
        val full = isFullscreen()
        (fullscreen.getChildAt(0) as ImageView).setImageDrawable(GlyphDrawable(if (full) Glyph.FULLSCREEN_EXIT else Glyph.FULLSCREEN, Color.WHITE))
        fullscreen.contentDescription = if (full) "Quitter le plein écran" else "Plein écran"
        timeline.invalidate()
    }

    private fun chapterAt(seconds: Double): String? =
        player.chapters.lastOrNull { it.first <= seconds + 0.25 }?.second?.takeIf { player.chapters.size > 1 }

    private fun previous() {
        val position = player.position
        if (player.chapters.size > 1) {
            // Plus de 3 s dans le chapitre : retour à son début ; sinon chapitre précédent.
            val starts = player.chapters.map { it.first }
            val current = starts.lastOrNull { it <= position + 0.25 } ?: 0.0
            player.seekTo(if (position - current > 3) current else starts.lastOrNull { it < current - 0.25 } ?: 0.0)
        } else player.seekTo(maxOf(0.0, position - 10))
        render()
    }

    private fun next() {
        val position = player.position
        val target = if (player.chapters.size > 1) player.chapters.map { it.first }.firstOrNull { it > position + 0.5 }
            else position + 10
        if (target != null && (player.duration <= 0 || target < player.duration)) player.seekTo(target)
        render()
    }

    private fun chapterList() {
        handler.removeCallbacks(autoHide)
        a.videoDetails.showChapters(player.chapterItems, player.position) { chapter -> player.seekTo(chapter.start); render(); scheduleHide() }
    }

    private fun speedSheet() {
        handler.removeCallbacks(autoHide)
        val current = player.speed
        a.ui.optionSheet("Vitesse de lecture", listOf(.25f, .5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f).map { value ->
            val text = (if (value == 1f) "Normale" else "${value.toString().trimEnd('0').trimEnd('.')}×")
            Triple(if (abs(value - current) < .01f) Glyph.CHECK else Glyph.SPEED, text) { player.speed = value; render(); scheduleHide() }
        })
    }

    private fun settingsSheet() {
        handler.removeCallbacks(autoHide)
        val speed = player.speed
        val options = mutableListOf(
            Triple(Glyph.SETTINGS, "Qualité · ${player.quality.ifBlank { "auto" }} (max ${a.library.directQuality}p)") { qualitySheet() },
            Triple(Glyph.SPEED, "Vitesse · ${if (speed == 1f) "normale" else "${speed}×"}") { speedSheet() })
        if (player.captionsAvailable) options += Triple(Glyph.CAPTIONS, if (player.captions) "Sous-titres · activés" else "Sous-titres · désactivés") {
            player.captions = !player.captions; render()
        }
        if (player.chapters.size > 1) options += Triple(Glyph.LIST, "Chapitres (${player.chapters.size})") { chapterList() }
        a.ui.optionSheet("Lecture", options)
    }

    private fun qualitySheet() {
        val current = a.library.directQuality
        a.ui.optionSheet("Qualité maximale", listOf(2160, 1440, 1080, 720, 480, 360).map { height ->
            Triple(if (height == current) Glyph.CHECK else Glyph.PLAY, if (height == 2160) "4K" else "${height}p") {
                if (height != current) onQuality(height)
            }
        })
    }

    private fun clock(seconds: Double): String {
        val total = seconds.toLong().coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }
}
