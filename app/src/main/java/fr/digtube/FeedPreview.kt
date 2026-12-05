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

internal class FeedPreview(
    private val minimumSize: Int,
    private val createPlayer: (Video, (Boolean) -> Unit) -> WebView,
    private val loadPlayer: (WebView, Video) -> Unit
) {
    data class Controls(val muted: Boolean = true, val captions: Boolean = false)

    private data class Candidate(val video: Video, val cover: FrameLayout, val renderControls: (Controls?) -> Unit)
    private data class Playback(
        val candidate: Candidate,
        val web: WebView,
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
    private var playing: Playback? = null
    private var opening: Runnable? = null
    private val scrollListener = ViewTreeObserver.OnScrollChangedListener { update() }
    private val layoutListener = ViewTreeObserver.OnGlobalLayoutListener { update() }
    val attached get() = feed != null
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

    fun register(cover: FrameLayout, video: Video, renderControls: (Controls?) -> Unit) {
        if (feed == null) return
        candidates[cover] = Candidate(video, cover, renderControls)
        cover.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit

            override fun onViewDetachedFromWindow(view: View) {
                candidates.remove(cover)
                view.removeOnAttachStateChangeListener(this)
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
        current.web.evaluateJavascript("window.digtubePreviewTime ? window.digtubePreviewTime() : 0") { value ->
            if (opening == timeout) finish(value?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0)
        }
    }

    fun toggleSound(cover: FrameLayout) {
        val current = playing?.takeIf { it.candidate.cover === cover } ?: return
        val muted = !current.controls.muted
        current.web.evaluateJavascript("window.digtubePreviewMute && window.digtubePreviewMute($muted)") { value ->
            if (playing === current && value == "true") {
                current.controls = current.controls.copy(muted = muted)
                current.candidate.renderControls(current.controls)
            }
        }
    }

    fun toggleCaptions(cover: FrameLayout, unavailable: () -> Unit) {
        val current = playing?.takeIf { it.candidate.cover === cover } ?: return
        val enabled = !current.controls.captions
        current.web.evaluateJavascript("window.digtubePreviewCaptions && window.digtubePreviewCaptions($enabled)") { value ->
            if (playing !== current) return@evaluateJavascript
            if (value == "true") {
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
        selected = next
        handler.removeCallbacks(start)
        stop()
        if (next != null) handler.postDelayed(start, 2_000)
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
        lateinit var web: WebView
        web = createPlayer(candidate.video) { active ->
            handler.post {
                val current = playing?.takeIf { it.web === web } ?: return@post
                if (active && !current.started) {
                    current.started = true
                    cover.foreground = null
                    web.alpha = 1f
                    candidate.renderControls(current.controls)
                } else if (!active && opening == null) {
                    stop()
                }
            }
        }
        playing = Playback(candidate, web, cover.foreground)
        // The thumbnail stays visible while the YouTube player loads underneath.
        web.alpha = 0f
        web.isFocusable = false
        web.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        // La vignette reste le point d’ouverture et le ScrollView peut encore intercepter le défilement.
        web.setOnTouchListener { _, event -> cover.onTouchEvent(event) }
        cover.addView(web, FrameLayout.LayoutParams(-1, -1))
        loadPlayer(web, candidate.video)
    }

    private fun stop() {
        val current = playing ?: return
        playing = null
        current.candidate.renderControls(null)
        current.candidate.cover.removeView(current.web)
        current.candidate.cover.foreground = current.foreground
        current.web.destroy()
    }
}
