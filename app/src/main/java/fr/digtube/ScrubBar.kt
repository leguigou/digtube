package fr.digtube

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View

/**
 * Barre de temps rouge, fine au repos ; au toucher elle s’épaissit, le point grossit et une bulle
 * affiche le temps visé. [onScrub] est appelé pendant le glissement (aperçu en direct), [onCommit] au relâcher.
 */
internal class ScrubBar(
    context: Context,
    private val dp: (Int) -> Int,
    private val duration: () -> Double,
    private val onScrub: (Double) -> Unit,
    private val onCommit: (Double) -> Unit,
    private val onDragging: (Boolean) -> Unit = {}
) : View(context) {
    private val red = 0xFFFF0033.toInt()
    private val base = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x59FFFFFF }
    private val played = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = red }
    private val bubble = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC000000.toInt() }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textAlign = Paint.Align.CENTER
        textSize = dp(15).toFloat()
        typeface = Typeface.DEFAULT_BOLD
    }
    var fraction = 0f
        private set
    var dragging = false
        private set
    private var lastScrub = 0L

    init {
        contentDescription = "Position dans la vidéo"
    }

    /** Position de lecture (ignorée pendant un glissement). */
    fun update(position: Double, total: Double) {
        if (dragging || total <= 0) return
        fraction = (position / total).toFloat().coerceIn(0f, 1f)
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), dp(64))

    override fun onDraw(canvas: Canvas) {
        val start = dp(16).toFloat()
        val end = width - dp(16).toFloat()
        val center = height - dp(14).toFloat()
        val line = dp(if (dragging) 9 else 3).toFloat()
        val x = start + (end - start) * fraction
        canvas.drawRoundRect(start, center - line / 2, end, center + line / 2, line / 2, line / 2, base)
        canvas.drawRoundRect(start, center - line / 2, maxOf(x, start + line), center + line / 2, line / 2, line / 2, played)
        canvas.drawCircle(x, center, dp(if (dragging) 14 else 6).toFloat(), played)
        val total = duration()
        if (dragging && total > 0) {
            val label = "${clock(fraction * total)} / ${clock(total)}"
            val w = text.measureText(label) + dp(24)
            val left = (x - w / 2).coerceIn(start, end - w)
            val rect = RectF(left, center - dp(52), left + w, center - dp(20))
            canvas.drawRoundRect(rect, dp(16).toFloat(), dp(16).toFloat(), bubble)
            canvas.drawText(label, rect.centerX(), rect.centerY() - (text.descent() + text.ascent()) / 2, text)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val total = duration()
        if (total <= 0) return false
        fun at() {
            fraction = ((event.x - dp(16)) / (width - dp(32)).coerceAtLeast(1)).coerceIn(0f, 1f)
            invalidate()
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true
                onDragging(true)
                at()
                onScrub(fraction * total)
                lastScrub = event.eventTime
            }
            MotionEvent.ACTION_MOVE -> {
                at()
                // Aperçu en direct, limité à ~8 recherches par seconde pour rester fluide.
                if (event.eventTime - lastScrub >= 120) { onScrub(fraction * total); lastScrub = event.eventTime }
            }
            MotionEvent.ACTION_UP -> { at(); dragging = false; onCommit(fraction * total); onDragging(false); invalidate() }
            MotionEvent.ACTION_CANCEL -> { dragging = false; onDragging(false); invalidate() }
        }
        return true
    }

    private fun clock(seconds: Double): String {
        val total = seconds.toLong().coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }
}
