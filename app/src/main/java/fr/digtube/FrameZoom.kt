package fr.digtube

import android.graphics.Bitmap
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Coordonnées normalisées dans l'image source, sans les bandes noires. */
internal data class FrameCrop(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun pixels(width: Int, height: Int): Rect {
        val x = (left * width).roundToInt().coerceIn(0, width - 1)
        val y = (top * height).roundToInt().coerceIn(0, height - 1)
        return Rect(x, y, (right * width).roundToInt().coerceIn(x + 1, width),
            (bottom * height).roundToInt().coerceIn(y + 1, height))
    }

    fun extract(source: Bitmap): Bitmap {
        val rect = pixels(source.width, source.height)
        return Bitmap.createBitmap(source, rect.left, rect.top, rect.width(), rect.height())
    }
}

internal data class ZoomTransform(val scale: Float = 1f, val dx: Float = 0f, val dy: Float = 0f) {
    // Le point sous les deux doigts reste sous leur centre pendant le déplacement.
    fun move(factor: Float, oldX: Float, oldY: Float, newX: Float, newY: Float,
             width: Float, height: Float, viewportWidth: Int, viewportHeight: Int): ZoomTransform {
        val next = (scale * factor).coerceIn(1f, 6f)
        if (next <= 1.01f) return ZoomTransform()
        fun offset(delta: Float, old: Float, new: Float, size: Float, viewport: Int): Float {
            val limit = ((size * next - viewport) / 2f).coerceAtLeast(0f)
            return (new - (old - delta) * next / scale).coerceIn(-limit, limit)
        }
        return ZoomTransform(next, offset(dx, oldX, newX, width, viewportWidth),
            offset(dy, oldY, newY, height, viewportHeight))
    }

    fun crop(width: Float, height: Float, viewportWidth: Int, viewportHeight: Int): FrameCrop? {
        if (scale == 1f || width <= 0 || height <= 0 || viewportWidth <= 0 || viewportHeight <= 0) return null
        fun edge(p: Float, delta: Float, size: Float) = (.5f + (p - delta) / (size * scale)).coerceIn(0f, 1f)
        return FrameCrop(edge(-viewportWidth / 2f, dx, width), edge(-viewportHeight / 2f, dy, height),
            edge(viewportWidth / 2f, dx, width), edge(viewportHeight / 2f, dy, height))
    }
}

/** La transformation porte sur la vidéo seule. Les boutons conservent leurs zones tactiles. */
internal class FrameZoom(private val viewport: View, private val content: View,
                         private val fittedBitmap: (() -> Bitmap?)? = null) {
    private var transform = ZoomTransform()
    private var previousSpan = 0f
    private var x = 0f
    private var y = 0f
    private var active = false
    private val point = IntArray(2)

    init {
        viewport.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) reset()
        }
    }

    private fun size(): Pair<Float, Float> {
        val image = fittedBitmap?.invoke() ?: return content.width.toFloat() to content.height.toFloat()
        val fit = minOf(viewport.width.toFloat() / image.width, viewport.height.toFloat() / image.height)
        return image.width * fit to image.height * fit
    }

    fun crop(): FrameCrop? {
        val (w, h) = size()
        return transform.crop(w, h, viewport.width, viewport.height)
    }

    fun reset() {
        active = false
        if (transform.scale != 1f) apply(ZoomTransform())
    }

    private fun apply(value: ZoomTransform) {
        transform = value
        content.scaleX = value.scale
        content.scaleY = value.scale
        content.translationX = value.dx
        content.translationY = value.dy
    }

    fun handle(event: MotionEvent, enabled: Boolean, cancel: () -> Unit): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) active = false
        if (!active && enabled && event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && event.pointerCount == 2) {
            val rect = Rect()
            if (!viewport.getGlobalVisibleRect(rect)) return false
            viewport.getLocationOnScreen(point)
            val bounds = IntArray(2)
            viewport.rootView.getLocationOnScreen(bounds)
            rect.offset(bounds[0], bounds[1])
            if ((0..1).any { !rect.contains(event.getRawX(it).toInt(), event.getRawY(it).toInt()) }) return false
            cancel()
            previousSpan = 0f
            active = true
        }
        if (!active) return false
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            active = false
            return true
        }
        if (event.pointerCount != 2 || event.actionMasked == MotionEvent.ACTION_POINTER_UP) {
            previousSpan = 0f
            return true
        }
        val cx = (event.getRawX(0) + event.getRawX(1) - viewport.width) / 2 - point[0]
        val cy = (event.getRawY(0) + event.getRawY(1) - viewport.height) / 2 - point[1]
        val span = hypot(event.getRawX(0) - event.getRawX(1), event.getRawY(0) - event.getRawY(1))
        if (previousSpan > 1f && span > 1f) {
            val (w, h) = size()
            apply(transform.move(span / previousSpan, x, y, cx, cy, w, h, viewport.width, viewport.height))
        }
        x = cx
        y = cy
        previousSpan = span
        return true
    }
}
