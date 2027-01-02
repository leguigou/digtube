package fr.digtube

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import kotlin.math.abs

internal enum class PlayerDrag { SEEK, CHANGE_SHORT }

/** Gestes sur la vidéo : glissement image par image, changement de Short, pression longue. */
internal class PlayerGestures(a: MainActivity) : Ui(a) {
    private var touchX = 0f
    private var touchY = 0f
    var playerGesture = false
    private var seekGesture = false
    var playerDrag: PlayerDrag? = null
    var playerPaused = false

    /** Affiche (pause) ou cache (lecture) la barre image par image du lecteur direct. */
    var showFrameTools: (Boolean) -> Unit = {}
    /** Images déjà parcourues pendant le glissement en cours (lecteur direct). */
    private var frameOriginX = 0f
    private var frameGestureStart = 0.0

    /** Traite un toucher de l’activité ; [pass] le transmet aux vues. */
    fun onTouch(event: MotionEvent, pass: (MotionEvent) -> Boolean): Boolean {
        val active = a.playback.direct
        val zoom = if (a.screen == Screen.STUDIO) a.studio.zoom else active?.zoom
        if (zoom?.handle(event, if (a.screen == Screen.STUDIO) a.studio.canZoom
                else active != null && !active.wantsToPlay && active.hasRenderedFrame && !a.captureTools.capturePending) {
            if (playerDrag == PlayerDrag.SEEK) active?.endFrameGesture()
            playerDrag = null
            playerGesture = false
            val cancel = MotionEvent.obtain(event)
            cancel.action = MotionEvent.ACTION_CANCEL
            pass(cancel)
            cancel.recycle()
        } == true) return true
        val web: View? = active?.view ?: a.playback.player
        if (a.playback.fullscreen != null || web == null) return pass(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val position = IntArray(2)
                web.getLocationOnScreen(position)
                touchX = event.rawX
                touchY = event.rawY
                val x = touchX - position[0]
                val y = touchY - position[1]
                val onShortActions = a.shortPlayer.shortActions?.takeIf(View::isShown)?.let { actions ->
                    actions.getLocationOnScreen(position)
                    touchX >= position[0] && touchX < position[0] + actions.width &&
                        touchY >= position[1] && touchY < position[1] + actions.height
                } ?: false
                playerGesture = !onShortActions && x >= 0 && x < web.width && y >= 0 && y < web.height
                val timelineClearance = if (a.screen == Screen.SHORT_PLAYER) SHORT_TIMELINE_CLEARANCE_DP else 56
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
                        a.screen == Screen.SHORT_PLAYER && dy >= dp(24) && dy > 2 * dx -> PlayerDrag.CHANGE_SHORT
                        else -> null
                    }
                    if (playerDrag != null) {
                        val cancel = MotionEvent.obtain(event)
                        cancel.action = MotionEvent.ACTION_CANCEL
                        pass(cancel)
                        cancel.recycle()
                    }
                }
                // Repartir du dernier cran franchi pour inverser le sens sans repasser par le point de départ.
                val stepper = a.playback.direct
                if (playerDrag == PlayerDrag.SEEK && stepper != null) {
                    val delta = frameOriginX - event.rawX
                    if (abs(delta) >= dp(32)) {
                        stepper.step(if (delta > 0) 1 else -1)
                        frameOriginX = event.rawX
                        web.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                }
                if (playerDrag != null) return true
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                if (playerDrag == PlayerDrag.SEEK) a.playback.direct?.endFrameGesture()
                val consumed = playerDrag != null
                playerGesture = false
                playerDrag = null
                if (consumed) return true
            }
            MotionEvent.ACTION_UP -> {
                val drag = playerDrag
                if (drag == null && playerGesture && abs(event.rawX - touchX) < dp(16) &&
                    abs(event.rawY - touchY) < dp(16)) a.playback.playbackWatch?.touch(a.playback.playbackTime())
                playerGesture = false
                playerDrag = null
                when (drag) {
                    PlayerDrag.SEEK -> {
                        if (a.playback.direct != null) {
                            // Un glissement rapide doit au moins pouvoir afficher sa première image.
                            a.playback.direct?.let { it.endFrameGesture(keepFirst = it.position == frameGestureStart) }
                            return true
                        }
                        val dx = event.rawX - touchX
                        if (playerPaused && abs(dx) >= dp(38)) seekPausedVideo(if (dx < 0) .25 else -.25)
                        return true
                    }
                    PlayerDrag.CHANGE_SHORT -> {
                        val dy = event.rawY - touchY
                        if (abs(dy) >= dp(76)) {
                            a.shortPlayer.cancelAutomaticAdvance()
                            a.shortPlayer.moveShort(if (dy < 0) 1 else -1)
                        }
                        return true
                    }
                    null -> Unit
                }
            }
        }
        return pass(event)
    }

    /** Saut à [seconds] dans la vidéo de l’écran Lecture (lecteur direct ou lecteur YouTube), lecture relancée. */
    fun seekWatch(seconds: Double) {
        if (a.screen != Screen.WATCH) return
        a.playback.direct?.let { it.seekTo(seconds); it.play(); return }
        a.playback.player?.evaluateJavascript("window.digtubeSeekTo && window.digtubeSeekTo($seconds)", null)
    }

    fun seekPausedVideo(seconds: Double) {
        if (!playerPaused) return
        a.playback.direct?.let { it.seekTo(it.position + seconds); return }
        a.playback.player?.evaluateJavascript("window.digtubeSeek && window.digtubeSeek($seconds)", null)
    }

    /**
     * Barre « image par image » du lecteur direct, visible à la pause : image précédente, capture sans interface,
     * image suivante. Placée dans la vue du lecteur : elle suit le plein écran, en portrait comme en paysage.
     */
    fun frameTools(player: DirectPlayer, video: Video, top: Int, host: FrameLayout = player.view,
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
        bar.addView(tool(Glyph.CAMERA, "Capturer cette image") { a.captureTools.captureShortFrame(player.view, video, a.motion.tapped) {} })
        bar.addView(tool(Glyph.CHEVRON, "Image suivante", 1) { player.step(1) })
        host.addView(bar, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = top })
        return { playing ->
            // Masquée quand les commandes complètes sont affichées (elles ont déjà ‹ et ›).
            bar.visibility = if (playing || a.isInPictureInPictureMode || player.duration <= 0 || covered()) View.GONE else View.VISIBLE
        }
    }
}
