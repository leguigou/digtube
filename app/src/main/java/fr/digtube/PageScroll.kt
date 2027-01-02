package fr.digtube

import android.annotation.SuppressLint
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ScrollView

internal const val HEADER_HEIGHT = 60

/** Défilement d’une page : tirer pour actualiser, barre du haut qui s’efface, suite chargée en bas, position restaurée. */
internal class PageScroll(a: MainActivity) : Ui(a) {
    var readingOrigin: ScrollView? = null
    var restoreScrollY = 0
    var onNearBottom: (() -> Unit)? = null

    /**
     * Tirer vers le bas quand on est déjà tout en haut : une pastille ronde descend avec le doigt,
     * sa flèche tourne, et au-delà du seuil le relâchement actualise la page.
     */
    @SuppressLint("ClickableViewAccessibility")
    fun pullToRefresh(scroll: ScrollView, stack: FrameLayout, action: () -> Unit) {
        val size = dp(44)
        val threshold = dp(90).toFloat()
        val rest = dp(HEADER_HEIGHT).toFloat() - size
        val arrow = icon(Glyph.REFRESH, accent)
        val bubble = FrameLayout(a).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(card); if (night) setStroke(dp(1), line) }
            elevation = dp(6).toFloat()
            addView(arrow, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
            translationY = rest
            alpha = 0f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        stack.addView(bubble, FrameLayout.LayoutParams(size, size, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        var startY = 0f
        var pulling = false
        var distance = 0f
        scroll.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { startY = event.rawY; pulling = false; distance = 0f; false }
                MotionEvent.ACTION_MOVE -> {
                    val dy = event.rawY - startY
                    if (!pulling && scroll.scrollY == 0 && dy > dp(8)) { pulling = true; startY = event.rawY }
                    if (!pulling) return@setOnTouchListener false
                    // Résistance : la pastille descend de moins en moins vite.
                    distance = ((event.rawY - startY) * .5f).coerceIn(0f, threshold * 1.4f)
                    if (distance <= 0f && event.rawY < startY) { pulling = false; bubble.alpha = 0f; return@setOnTouchListener false }
                    bubble.translationY = rest + distance + dp(8)
                    // Pastille vite opaque (elle ne laisse plus voir le texte dessous) ; elle grossit jusqu’au seuil.
                    val progress = (distance / threshold).coerceAtMost(1f)
                    bubble.alpha = (distance / dp(14)).coerceAtMost(1f)
                    bubble.scaleX = .6f + .4f * progress
                    bubble.scaleY = .6f + .4f * progress
                    arrow.rotation = progress * 300f
                    arrow.alpha = if (distance >= threshold) 1f else .7f
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!pulling) return@setOnTouchListener false
                    pulling = false
                    // Animations sur l’horloge réelle : avec les animations Android coupées, view.animate() finissait
                    // instantanément et la pastille restait parfois figée à l’écran.
                    val from = bubble.translationY
                    fun hide() {
                        val start = bubble.translationY
                        LikeEffect.runFrames(200, { t ->
                            bubble.translationY = start + (rest - start) * t
                            bubble.alpha = 1f - t
                        }) { bubble.alpha = 0f; bubble.translationY = rest; bubble.scaleX = 1f; bubble.scaleY = 1f }
                    }
                    if (distance >= threshold && event.actionMasked == MotionEvent.ACTION_UP) {
                        scroll.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                        val target = rest + threshold * .7f
                        val turn = arrow.rotation
                        bubble.alpha = 1f
                        arrow.alpha = 1f
                        // Un tour complet de la flèche, puis l’actualisation part et la pastille s’en va.
                        LikeEffect.runFrames(520, { t ->
                            bubble.translationY = from + (target - from) * minOf(1f, t * 3f)
                            arrow.rotation = turn + 360f * t
                        }) { action(); hide() }
                    } else hide()
                    true
                }
                else -> false
            }
        }
    }

    /** Cache la barre du haut quand on descend, la fait réapparaître dès qu’on remonte. */
    fun hideOnScroll(scroll: ScrollView, bar: View) {
        var hidden = false
        fun place(hide: Boolean) {
            if (hide == hidden) return
            hidden = hide
            bar.animate().cancel()
            bar.animate().translationY(if (hide) -dp(HEADER_HEIGHT).toFloat() else 0f)
                .setDuration(200).setInterpolator(DecelerateInterpolator()).start()
        }
        scroll.setOnScrollChangeListener { _, _, y, _, oldY ->
            val dy = y - oldY
            if (dy != 0) Diagnostics.scrolled()
            a.shortsScreen.recordVisibleShorts()
            a.imageLoader.trimImages()
            if (dy > 0) checkNearBottom()
            bar.elevation = if (y > dp(4)) dp(3).toFloat() else 0f
            when {
                y < dp(HEADER_HEIGHT) -> place(false)
                dy > dp(3) -> place(true)
                dy < -dp(3) -> place(false)
            }
        }
    }

    /** Près du bas de la page (moins d’environ deux écrans), on demande la suite du fil. */
    fun checkNearBottom() {
        val scroll = readingOrigin ?: return
        val action = onNearBottom ?: return
        val content = scroll.getChildAt(0) ?: return
        if (content.height - (scroll.scrollY + scroll.height) < scroll.height * 2) action()
    }

    fun restorePosition() {
        val position = restoreScrollY
        if (position == 0) return
        val scroll = readingOrigin ?: return
        scroll.post { if (readingOrigin == scroll) scroll.scrollTo(0, position) }
    }

    /** Près du bas de la page, [action] charge la suite (null : rien). Vérifié tout de suite si la page est courte. */
    fun setNearBottom(action: (() -> Unit)?) {
        if (a.screen != Screen.CHANNEL) return
        onNearBottom = action
        if (action != null) readingOrigin?.post { if (onNearBottom === action) checkNearBottom() }
    }
}
