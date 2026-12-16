package fr.digtube

import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewTreeObserver
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ScrollView
import kotlin.math.abs

/** Lecteur d’aperçu : lecteur YouTube intégré (WebView) ou flux direct (ExoPlayer). */
internal interface PreviewSurface {
    val view: View
    val captionsAvailable: Boolean
    fun load()
    fun position(done: (Double) -> Unit)
    fun mute(muted: Boolean, done: (Boolean) -> Unit)
    fun captions(enabled: Boolean, done: (Boolean) -> Unit)
    /** Position et durée en secondes (rien si inconnues). */
    fun progress(done: (Double, Double) -> Unit)
    fun seekTo(seconds: Double)
    fun destroy()
}

/** Aperçu par le lecteur YouTube intégré : commandes envoyées en JavaScript à la page du lecteur. */
internal class WebPreviewSurface(private val web: WebView, private val start: (WebView) -> Unit) : PreviewSurface {
    override val view: View get() = web
    override val captionsAvailable = true
    override fun load() = start(web)
    override fun position(done: (Double) -> Unit) =
        web.evaluateJavascript("window.digtubePreviewTime ? window.digtubePreviewTime() : 0") { value ->
            done(value?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0)
        }
    override fun mute(muted: Boolean, done: (Boolean) -> Unit) =
        web.evaluateJavascript("window.digtubePreviewMute && window.digtubePreviewMute($muted)") { done(it == "true") }
    override fun captions(enabled: Boolean, done: (Boolean) -> Unit) =
        web.evaluateJavascript("window.digtubeCaptions && window.digtubeCaptions($enabled)") { done(it == "true") }
    override fun progress(done: (Double, Double) -> Unit) =
        web.evaluateJavascript("window.digtubePreviewProgress ? window.digtubePreviewProgress() : ''") { value ->
            val parts = value.orEmpty().trim('"').split('|')
            val position = parts.getOrNull(0)?.toDoubleOrNull()
            val duration = parts.getOrNull(1)?.toDoubleOrNull()
            if (position != null && duration != null && duration > 0) done(position, duration)
        }
    override fun seekTo(seconds: Double) = web.evaluateJavascript("window.digtubePreviewSeekTo && window.digtubePreviewSeekTo($seconds)", null)
    override fun destroy() = web.destroy()
}

/** Aperçu en flux direct : image seule, sans titre ni logo YouTube par-dessus. */
internal class DirectPreviewSurface(private val player: DirectPlayer) : PreviewSurface {
    override val view: View get() = player.view
    override val captionsAvailable get() = player.captionsAvailable
    override fun load() = player.start()
    override fun position(done: (Double) -> Unit) = done(player.openPreviewPosition())
    override fun mute(muted: Boolean, done: (Boolean) -> Unit) { player.muted = muted; done(true) }
    override fun captions(enabled: Boolean, done: (Boolean) -> Unit) {
        if (player.captionsAvailable) player.captions = enabled
        done(player.captionsAvailable)
    }
    override fun progress(done: (Double, Double) -> Unit) { if (player.duration > 0) done(player.position, player.duration) }
    override fun seekTo(seconds: Double) = player.seekTo(seconds)
    override fun destroy() = player.release()
}

internal class FeedPreview(
    private val minimumSize: Int,
    private val warm: (Video, () -> Boolean) -> PreviewTask?,
    private val createSurface: (Video, PreviewTask?, (Boolean) -> Unit) -> PreviewSurface
) {
    data class Controls(val muted: Boolean = true, val captions: Boolean = false, val captionsAvailable: Boolean = true)

    private data class Candidate(val video: Video, val cover: FrameLayout, val renderControls: (Controls?) -> Unit,
                                 val renderProgress: (Double, Double) -> Unit)
    private data class Playback(
        val candidate: Candidate,
        val surface: PreviewSurface,
        val foreground: Drawable?,
        var started: Boolean = false,
        var controls: Controls = Controls()
    )

    private val handler = Handler(Looper.getMainLooper())
    private val candidates = linkedMapOf<FrameLayout, Candidate>()
    private var feed: ScrollView? = null
    private var header: View? = null
    private var resumed = false
    private var focused = false
    private var selected: Candidate? = null
    @Volatile private var playing: Playback? = null
    val diagnosticMode: String get() = when (playing?.surface) {
        is DirectPreviewSurface -> "_PREVIEW_DIRECT"
        is WebPreviewSurface -> "_PREVIEW_WEB"
        else -> ""
    }
    private var opening: Runnable? = null
    private val scrollListener = ViewTreeObserver.OnScrollChangedListener { update() }
    private val layoutListener = ViewTreeObserver.OnGlobalLayoutListener { update() }
    val attached get() = feed != null
    @Volatile private var selection = 0L
    private var warming: PreviewTask? = null
    private val prepare = Runnable {
        val candidate = selected ?: return@Runnable
        val ticket = selection
        if (opening == null && candidate == visibleCandidate()) {
            warming = warm(candidate.video) { selection == ticket }
        }
    }

    private fun cancelWarmup() {
        selection++
        handler.removeCallbacks(prepare)
        warming?.cancel(false)
        warming = null
    }

    private val start = Runnable {
        val candidate = selected ?: return@Runnable
        if (visibleCandidate() != candidate || opening != null) {
            update()
        } else {
            play(candidate)
        }
    }

    fun attach(scroll: ScrollView, bar: View?) {
        feed = scroll
        header = bar
        scroll.viewTreeObserver.addOnScrollChangedListener(scrollListener)
        scroll.viewTreeObserver.addOnGlobalLayoutListener(layoutListener)
    }

    fun register(cover: FrameLayout, video: Video, renderProgress: (Double, Double) -> Unit = { _, _ -> },
                 renderControls: (Controls?) -> Unit) {
        if (feed == null) return
        val candidate = Candidate(video, cover, renderControls, renderProgress)
        candidates[cover] = candidate
        // Une carte du fil peut être détachée puis reprise telle quelle au rendu suivant : elle redevient candidate.
        cover.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                if (feed == null) return
                candidates[cover] = candidate
                handler.post { update() }
            }

            override fun onViewDetachedFromWindow(view: View) {
                candidates.remove(cover)
                handler.post { update() }
            }
        })
    }

    fun resume(value: Boolean) {
        resumed = value
        update()
    }

    fun focus(value: Boolean) {
        focused = value
        update()
    }

    fun detach() {
        feed?.viewTreeObserver?.takeIf { it.isAlive }?.apply {
            removeOnScrollChangedListener(scrollListener)
            removeOnGlobalLayoutListener(layoutListener)
        }
        feed = null
        header = null
        cancelWarmup()
        candidates.clear()
        selected = null
        opening?.let(handler::removeCallbacks)
        opening = null
        handler.removeCallbacksAndMessages(null)
        stop()
    }

    fun open(video: Video, done: (Double) -> Unit) {
        if (opening != null) return
        val current = playing?.takeIf { it.candidate.video.id == video.id }
        if (current == null) {
            done(0.0)
            return
        }
        if (!current.started) {
            stop()
            done(0.0)
            return
        }
        fun finish(position: Double) {
            opening?.let(handler::removeCallbacks)
            opening = null
            stop()
            done(position)
        }
        val timeout = Runnable { finish(0.0) }
        opening = timeout
        handler.postDelayed(timeout, 500)
        current.surface.position { value -> if (opening == timeout) finish(value) }
    }

    /** Barre de progression : saut à [fraction] (0 à 1) de la vidéo en cours d’aperçu. */
    fun seek(cover: FrameLayout, fraction: Double) {
        val current = playing?.takeIf { it.candidate.cover === cover && it.started } ?: return
        current.surface.progress { _, duration -> if (playing === current) current.surface.seekTo(duration * fraction.coerceIn(0.0, 1.0)) }
    }

    /** Position de l’aperçu, deux fois par seconde, pour la barre rouge sous la vidéo. */
    private val ticker = object : Runnable {
        override fun run() {
            val current = playing ?: return
            if (current.started) current.surface.progress { position, duration ->
                if (playing === current) current.candidate.renderProgress(position, duration)
            }
            handler.postDelayed(this, 500)
        }
    }

    fun toggleSound(cover: FrameLayout) {
        val current = playing?.takeIf { it.candidate.cover === cover } ?: return
        val muted = !current.controls.muted
        current.surface.mute(muted) { done ->
            if (playing === current && done) {
                current.controls = current.controls.copy(muted = muted)
                current.candidate.renderControls(current.controls)
            }
        }
    }

    fun toggleCaptions(cover: FrameLayout, unavailable: () -> Unit) {
        val current = playing?.takeIf { it.candidate.cover === cover } ?: return
        val enabled = !current.controls.captions
        current.surface.captions(enabled) { done ->
            if (playing !== current) return@captions
            if (done) {
                current.controls = current.controls.copy(captions = enabled)
                current.candidate.renderControls(current.controls)
            } else {
                unavailable()
            }
        }
    }

    private fun update() {
        if (opening != null) {
            if (resumed && focused) return
            opening?.let(handler::removeCallbacks)
            opening = null
        }
        val next = visibleCandidate()
        if (next == selected) return
        cancelWarmup()
        selected = next
        handler.removeCallbacks(start)
        stop()
        // 1 s immobile sur une vidéo avant de lancer l’aperçu (évite de charger les vidéos qu’on fait défiler).
        if (next != null) {
            handler.postDelayed(prepare, 200)
            handler.postDelayed(start, 1_000)
        }
    }

    private fun visibleCandidate(): Candidate? {
        val scroll = feed ?: return null
        if (!resumed || !focused || candidates.isEmpty()) return null
        val view = Rect()
        if (!scroll.getGlobalVisibleRect(view)) return null
        val visible = Rect()
        if (header?.getGlobalVisibleRect(visible) == true && visible.top <= view.top) {
            view.top = maxOf(view.top, visible.bottom)
        }
        if (view.isEmpty) return null
        var best: Candidate? = null
        var distance = Int.MAX_VALUE
        candidates.values.forEach { candidate ->
            val cover = candidate.cover
            if (cover.isAttachedToWindow && cover.width >= minimumSize && cover.height >= minimumSize &&
                cover.getGlobalVisibleRect(visible) && visible.intersect(view) &&
                2L * visible.width() * visible.height() > cover.width.toLong() * cover.height
            ) {
                val offset = abs(visible.centerY() - view.centerY())
                if (offset < distance) {
                    best = candidate
                    distance = offset
                }
            }
        }
        return best
    }

    @Suppress("ClickableViewAccessibility")
    private fun play(candidate: Candidate) {
        val cover = candidate.cover
        lateinit var surface: PreviewSurface
        val preparation = warming
        warming = null
        surface = createSurface(candidate.video, preparation) { active ->
            handler.post {
                val current = playing?.takeIf { it.surface === surface } ?: return@post
                if (active && !current.started) {
                    current.started = true
                    cover.foreground = null
                    surface.view.alpha = 1f
                    // Flux direct : on ne sait qu’après lecture des infos si des sous-titres existent.
                    current.controls = current.controls.copy(captionsAvailable = surface.captionsAvailable)
                    handler.removeCallbacks(ticker)
                    handler.post(ticker)
                    candidate.renderControls(current.controls)
                } else if (!active && opening == null) {
                    stop()
                }
            }
        }
        val web = surface.view
        playing = Playback(candidate, surface, cover.foreground, controls = Controls(captionsAvailable = surface.captionsAvailable))
        // The thumbnail stays visible while the YouTube player loads underneath.
        web.alpha = 0f
        web.isFocusable = false
        web.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        // La vignette reste le point d’ouverture et le ScrollView peut encore intercepter le défilement.
        web.setOnTouchListener { _, event -> cover.onTouchEvent(event) }
        // Juste au-dessus de la vignette : la durée et les boutons son / sous-titres restent par-dessus la vidéo.
        cover.addView(web, minOf(1, cover.childCount), FrameLayout.LayoutParams(-1, -1))
        surface.load()
    }

    private fun stop() {
        val current = playing ?: return
        playing = null
        handler.removeCallbacks(ticker)
        current.candidate.renderControls(null)
        current.candidate.cover.removeView(current.surface.view)
        current.candidate.cover.foreground = current.foreground
        current.surface.destroy()
    }
}
