package fr.digtube

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

internal enum class Glyph { HOME, SHORTS, CHANNELS, LIBRARY, SEARCH, SETTINGS, BACK, MORE, HEART, HEART_FILLED, SHARE }

internal class GlyphDrawable(private val glyph: Glyph, private val ink: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ink
        strokeWidth = 1.65f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        style = Paint.Style.STROKE
    }

    override fun draw(canvas: Canvas) {
        canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
        fun path(vararg points: Float, fill: Boolean = false) {
            val shape = Path()
            shape.moveTo(points[0], points[1])
            for (i in 2 until points.size step 2) shape.lineTo(points[i], points[i + 1])
            if (fill) shape.close()
            paint.style = if (fill) Paint.Style.FILL else Paint.Style.STROKE
            canvas.drawPath(shape, paint)
            paint.style = Paint.Style.STROKE
        }
        when (glyph) {
            Glyph.HOME -> path(3f, 10.5f, 12f, 3f, 21f, 10.5f, 19.5f, 10.5f,
                19.5f, 20.5f, 14.5f, 20.5f, 14.5f, 14f, 9.5f, 14f, 9.5f, 20.5f, 4.5f, 20.5f, 4.5f, 10.5f, 3f, 10.5f)
            Glyph.SHORTS -> {
                canvas.drawRoundRect(6f, 2.5f, 18f, 21.5f, 3f, 3f, paint)
                path(10f, 8.5f, 15.5f, 12f, 10f, 15.5f, fill = true)
            }
            Glyph.CHANNELS -> {
                canvas.drawLine(7f, 4f, 17f, 4f, paint)
                canvas.drawLine(5f, 7f, 19f, 7f, paint)
                canvas.drawRoundRect(3f, 10f, 21f, 21f, 2f, 2f, paint)
                path(10.5f, 13f, 15f, 15.5f, 10.5f, 18f, fill = true)
            }
            Glyph.LIBRARY -> {
                canvas.drawRoundRect(4f, 3.5f, 20f, 20.5f, 3f, 3f, paint)
                path(9f, 3.5f, 9f, 13f, 12f, 11f, 15f, 13f, 15f, 3.5f)
            }
            Glyph.SEARCH -> {
                canvas.drawCircle(10.5f, 10.5f, 5.5f, paint)
                canvas.drawLine(15f, 15f, 20f, 20f, paint)
            }
            Glyph.SETTINGS -> {
                canvas.drawLine(4f, 7f, 20f, 7f, paint)
                canvas.drawLine(4f, 17f, 20f, 17f, paint)
                canvas.drawLine(9f, 4f, 9f, 10f, paint)
                canvas.drawLine(15f, 14f, 15f, 20f, paint)
            }
            Glyph.BACK -> path(13.5f, 5f, 6.5f, 12f, 13.5f, 19f, 6.5f, 12f, 20f, 12f)
            Glyph.HEART, Glyph.HEART_FILLED -> {
                val heart = Path().apply {
                    moveTo(12f, 20f)
                    cubicTo(8f, 17f, 3f, 13f, 3f, 8.5f)
                    cubicTo(3f, 4f, 8.7f, 2.7f, 12f, 7f)
                    cubicTo(15.3f, 2.7f, 21f, 4f, 21f, 8.5f)
                    cubicTo(21f, 13f, 16f, 17f, 12f, 20f)
                    close()
                }
                if (glyph == Glyph.HEART_FILLED) paint.style = Paint.Style.FILL
                canvas.drawPath(heart, paint)
                paint.style = Paint.Style.STROKE
            }
            Glyph.SHARE -> {
                path(20f, 9.5f, 13f, 3.5f, 13f, 7.5f)
                val arrow = Path().apply {
                    moveTo(13f, 7.5f)
                    cubicTo(6f, 7.5f, 4f, 12.5f, 4f, 19.5f)
                    cubicTo(6.5f, 15.5f, 9.5f, 13.5f, 13f, 13.5f)
                    lineTo(13f, 17.5f)
                    lineTo(20f, 9.5f)
                }
                canvas.drawPath(arrow, paint)
            }
            Glyph.MORE -> {
                paint.style = Paint.Style.FILL
                for (y in listOf(6f, 12f, 18f)) canvas.drawCircle(12f, y, 1.35f, paint)
                paint.style = Paint.Style.STROKE
            }
        }
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter; invalidateSelf() }
    @Deprecated("Opacity is inferred by Android")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}