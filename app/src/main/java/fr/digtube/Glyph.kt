package fr.digtube

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.drawable.Drawable

internal enum class Glyph {
    EDIT, HOME, SHORTS, CHANNELS, LIBRARY, SEARCH, SETTINGS, BACK, MORE, HEART, HEART_FILLED, SHARE,
    PLUS, CHECK, LINK, EXTERNAL, HISTORY, DOWNLOAD, UPLOAD, SPARK, STUDIO, CLOSE, PLAY, CHEVRON, LIVE, LIST, TRASH, REFRESH, LOGOUT, DISLIKE, SEND, IMAGE,
    COMMENT, SOUND, MUTED, CAPTIONS, PIP, CAMERA, PAUSE, AUTO_ON, AUTO_OFF, SKIP_BACK, SKIP_NEXT, FORWARD, FULLSCREEN, FULLSCREEN_EXIT, SPEED, PORTRAIT, LANDSCAPE, CHEVRON_LEFT, SAVE, WATCH_LATER
}

internal class GlyphDrawable(private val glyph: Glyph, private val ink: Int, private val size: Int = -1,
                             private val gradient: IntArray? = null) : Drawable() {
    override fun getIntrinsicWidth() = size
    override fun getIntrinsicHeight() = size

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ink
        strokeWidth = 1.8f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        style = Paint.Style.STROKE
    }

    override fun draw(canvas: Canvas) {
        canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
        // Dégradé facultatif (repère 24 × 24 de l’icône), en diagonale.
        if (gradient != null && paint.shader == null) paint.shader = LinearGradient(
            3f, 3f, 21f, 21f, gradient, null, Shader.TileMode.CLAMP)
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
            Glyph.EDIT -> {
                path(4f, 16f, 16.5f, 3.5f, 20.5f, 7.5f, 8f, 20f, 3f, 21f, 4f, 16f)
                canvas.drawLine(14f, 6f, 18f, 10f, paint)
            }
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
            Glyph.FORWARD -> path(10.5f, 5f, 17.5f, 12f, 10.5f, 19f, 17.5f, 12f, 4f, 12f)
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
            Glyph.PLUS -> { canvas.drawLine(12f, 5f, 12f, 19f, paint); canvas.drawLine(5f, 12f, 19f, 12f, paint) }
            Glyph.CHECK -> path(5f, 12.5f, 10f, 17.5f, 19f, 7f)
            Glyph.CLOSE -> { canvas.drawLine(6f, 6f, 18f, 18f, paint); canvas.drawLine(18f, 6f, 6f, 18f, paint) }
            Glyph.CHEVRON -> path(9f, 5f, 16f, 12f, 9f, 19f)
            Glyph.CHEVRON_LEFT -> path(15f, 5f, 8f, 12f, 15f, 19f)
            Glyph.SEND -> path(3.5f, 11.2f, 20.5f, 3.5f, 13.2f, 20.5f, 10.8f, 13.2f, fill = true)
            Glyph.IMAGE -> {
                paint.style = Paint.Style.STROKE
                canvas.drawRoundRect(3.5f, 5f, 20.5f, 19f, 3f, 3f, paint)
                path(4f, 16.5f, 9f, 11.5f, 13f, 15.5f, 15.5f, 13f, 20f, 17.5f)
                paint.style = Paint.Style.FILL
                canvas.drawCircle(15.5f, 9f, 1.6f, paint)
                paint.style = Paint.Style.STROKE
            }
            Glyph.REFRESH -> {
                // Cercle ouvert à droite (du bas-droite, par le bas et la gauche, jusqu’en haut), terminé en haut par
                // une pointe de flèche pleine tournée vers la droite : le sens de rotation se lit d’un coup d’œil.
                canvas.drawArc(5.5f, 6.5f, 19.5f, 20.5f, 12f, 258f, false, paint)
                path(12.4f, 3.4f, 17.6f, 6.5f, 12.4f, 9.6f, fill = true)
            }
            Glyph.PLAY -> path(8f, 5f, 19f, 12f, 8f, 19f, fill = true)
            Glyph.LINK -> {
                canvas.drawRoundRect(2.5f, 8f, 13.5f, 16f, 4f, 4f, paint)
                canvas.drawRoundRect(10.5f, 8f, 21.5f, 16f, 4f, 4f, paint)
            }
            Glyph.LOGOUT -> {
                path(10f, 4f, 5f, 4f, 5f, 20f, 10f, 20f)
                canvas.drawLine(9.5f, 12f, 20f, 12f, paint)
                path(16f, 8f, 20f, 12f, 16f, 16f)
            }
            Glyph.EXTERNAL -> {
                path(13f, 4f, 20f, 4f, 20f, 11f)
                canvas.drawLine(20f, 4f, 11f, 13f, paint)
                path(17f, 14f, 17f, 20f, 4f, 20f, 4f, 7f, 10f, 7f)
            }
            Glyph.HISTORY -> {
                canvas.drawArc(3.5f, 3.5f, 20.5f, 20.5f, 200f, 300f, false, paint)
                path(3f, 6f, 4.2f, 9.6f, 7.8f, 8.6f)
                path(12f, 7.5f, 12f, 12f, 15f, 14f)
            }
            Glyph.WATCH_LATER -> {
                // Horloge avec un + : « À regarder plus tard », distincte de l’Historique.
                canvas.drawCircle(10.5f, 10.5f, 7f, paint)
                path(10.5f, 6.8f, 10.5f, 10.5f, 13f, 12f)
                canvas.drawLine(18.5f, 14.5f, 18.5f, 21.5f, paint)
                canvas.drawLine(15f, 18f, 22f, 18f, paint)
            }
            Glyph.DOWNLOAD -> { path(12f, 4f, 12f, 15f); path(7f, 10.5f, 12f, 15.5f, 17f, 10.5f); path(5f, 20f, 19f, 20f) }
            Glyph.UPLOAD -> { path(12f, 16f, 12f, 4.5f); path(7f, 9f, 12f, 4f, 17f, 9f); path(5f, 20f, 19f, 20f) }
            Glyph.SPARK -> path(12f, 2.5f, 14.2f, 9.8f, 21.5f, 12f, 14.2f, 14.2f, 12f, 21.5f, 9.8f, 14.2f, 2.5f, 12f, 9.8f, 9.8f, fill = true)
            Glyph.STUDIO -> {
                canvas.drawRoundRect(3f, 5f, 21f, 19f, 2.5f, 2.5f, paint)
                canvas.drawLine(8f, 5f, 8f, 19f, paint)
                canvas.drawLine(16f, 5f, 16f, 19f, paint)
                canvas.drawLine(3f, 12f, 8f, 12f, paint)
                canvas.drawLine(16f, 12f, 21f, 12f, paint)
            }
            Glyph.LIVE -> {
                paint.style = Paint.Style.FILL
                canvas.drawCircle(12f, 12f, 2.4f, paint)
                paint.style = Paint.Style.STROKE
                canvas.drawArc(6.5f, 6.5f, 17.5f, 17.5f, 135f, 90f, false, paint)
                canvas.drawArc(6.5f, 6.5f, 17.5f, 17.5f, -45f, 90f, false, paint)
                canvas.drawArc(2.5f, 2.5f, 21.5f, 21.5f, 135f, 90f, false, paint)
                canvas.drawArc(2.5f, 2.5f, 21.5f, 21.5f, -45f, 90f, false, paint)
            }
            Glyph.LIST -> {
                for (y in listOf(6f, 12f, 18f)) canvas.drawLine(9f, y, 20f, y, paint)
                paint.style = Paint.Style.FILL
                for (y in listOf(6f, 12f, 18f)) canvas.drawCircle(4.5f, y, 1.3f, paint)
                paint.style = Paint.Style.STROKE
            }
            Glyph.DISLIKE -> {
                // Pouce vers le bas : manchette à gauche, main et pouce vers le bas.
                canvas.drawRoundRect(3f, 3.5f, 7f, 13.5f, 1.2f, 1.2f, paint)
                path(7f, 13.5f, 10.5f, 20.5f, 12.3f, 20.5f, 12.3f, 15.5f, 18.2f, 15.5f, 20.4f, 13.4f, 19.2f, 4.8f, 17.6f, 3.5f, 7f, 3.5f)
            }
            Glyph.TRASH -> {
                path(4f, 6.5f, 20f, 6.5f)
                path(9f, 6.5f, 9.5f, 3.5f, 14.5f, 3.5f, 15f, 6.5f)
                path(6f, 6.5f, 7f, 20.5f, 17f, 20.5f, 18f, 6.5f)
            }
            Glyph.SOUND, Glyph.MUTED -> {
                path(3f, 9f, 7f, 9f, 12f, 5f, 12f, 19f, 7f, 15f, 3f, 15f, 3f, 9f)
                if (glyph == Glyph.SOUND) {
                    canvas.drawArc(8.5f, 7f, 18.5f, 17f, -55f, 110f, false, paint)
                    canvas.drawArc(7f, 3.5f, 23f, 20.5f, -55f, 110f, false, paint)
                } else {
                    canvas.drawLine(16f, 9f, 21f, 15f, paint)
                    canvas.drawLine(21f, 9f, 16f, 15f, paint)
                }
            }
            Glyph.PAUSE -> {
                canvas.drawRoundRect(6.5f, 5f, 10f, 19f, 1f, 1f, paint.apply { style = Paint.Style.FILL })
                canvas.drawRoundRect(14f, 5f, 17.5f, 19f, 1f, 1f, paint)
                paint.style = Paint.Style.STROKE
            }
            Glyph.SKIP_BACK -> {
                path(18f, 5.5f, 8.5f, 12f, 18f, 18.5f, fill = true)
                canvas.drawLine(6.5f, 5.5f, 6.5f, 18.5f, paint)
            }
            Glyph.AUTO_ON, Glyph.AUTO_OFF -> {
                canvas.drawRoundRect(1.5f, 5f, 22.5f, 19f, 7f, 7f, paint)
                if (glyph == Glyph.AUTO_ON) {
                    path(12f, 8.5f, 17.5f, 12f, 12f, 15.5f, fill = true)
                } else {
                    path(7f, 9.5f, 7f, 14.5f)
                    path(10f, 9.5f, 10f, 14.5f)
                }
            }
            Glyph.SKIP_NEXT -> {
                path(6f, 5.5f, 15.5f, 12f, 6f, 18.5f, fill = true)
                canvas.drawLine(17.5f, 5.5f, 17.5f, 18.5f, paint)
            }
            Glyph.FULLSCREEN -> {
                path(4f, 9f, 4f, 4f, 9f, 4f); path(15f, 4f, 20f, 4f, 20f, 9f)
                path(20f, 15f, 20f, 20f, 15f, 20f); path(9f, 20f, 4f, 20f, 4f, 15f)
            }
            Glyph.FULLSCREEN_EXIT -> {
                path(4f, 9f, 9f, 9f, 9f, 4f); path(15f, 4f, 15f, 9f, 20f, 9f)
                path(20f, 15f, 15f, 15f, 15f, 20f); path(9f, 20f, 9f, 15f, 4f, 15f)
            }
            Glyph.PORTRAIT -> {
                // Plein écran vertical : coins d’un cadre haut et étroit (même style que FULLSCREEN), lecture au centre.
                path(6.5f, 7f, 6.5f, 2.5f, 11f, 2.5f); path(13f, 2.5f, 17.5f, 2.5f, 17.5f, 7f)
                path(17.5f, 17f, 17.5f, 21.5f, 13f, 21.5f); path(11f, 21.5f, 6.5f, 21.5f, 6.5f, 17f)
                path(10.2f, 8.8f, 15f, 12f, 10.2f, 15.2f, fill = true)
            }
            Glyph.LANDSCAPE -> {
                // Même dessin que PORTRAIT, couché : cadre large et bas.
                path(7f, 6.5f, 2.5f, 6.5f, 2.5f, 11f); path(17f, 6.5f, 21.5f, 6.5f, 21.5f, 11f)
                path(21.5f, 13f, 21.5f, 17.5f, 17f, 17.5f); path(7f, 17.5f, 2.5f, 17.5f, 2.5f, 13f)
                path(10.2f, 9f, 14.8f, 12f, 10.2f, 15f, fill = true)
            }
            Glyph.SAVE -> {
                // Disquette : coin coupé en haut à droite, volet en haut, étiquette en bas.
                path(4.5f, 3.5f, 16.5f, 3.5f, 20.5f, 7.5f, 20.5f, 20.5f, 3.5f, 20.5f, 3.5f, 3.5f, 4.5f, 3.5f)
                path(8f, 3.5f, 8f, 8.5f, 15f, 8.5f, 15f, 3.5f)
                canvas.drawRoundRect(7.5f, 13f, 16.5f, 20.5f, 1.2f, 1.2f, paint)
            }
            Glyph.SPEED -> {
                canvas.drawArc(3f, 5f, 21f, 23f, 160f, 220f, false, paint)
                canvas.drawLine(12f, 14f, 16.5f, 9.5f, paint)
                canvas.drawCircle(12f, 14f, 1.2f, paint)
            }
            Glyph.CAMERA -> {
                path(3f, 8f, 7.5f, 8f, 9f, 5.5f, 15f, 5.5f, 16.5f, 8f, 21f, 8f, 21f, 19f, 3f, 19f, 3f, 8f)
                canvas.drawCircle(12f, 13f, 3.6f, paint)
            }
            Glyph.CAPTIONS -> {
                canvas.drawRoundRect(2.5f, 5f, 21.5f, 19f, 2.5f, 2.5f, paint)
                canvas.drawArc(6f, 9.5f, 10.5f, 14.5f, 45f, 270f, false, paint)
                canvas.drawArc(13.5f, 9.5f, 18f, 14.5f, 45f, 270f, false, paint)
            }
            Glyph.PIP -> {
                canvas.drawRoundRect(2.5f, 4.5f, 21.5f, 19.5f, 2.5f, 2.5f, paint)
                paint.style = Paint.Style.FILL
                canvas.drawRoundRect(12f, 11.5f, 19f, 17f, 1.5f, 1.5f, paint)
                paint.style = Paint.Style.STROKE
            }
            Glyph.COMMENT -> {
                path(5f, 4f, 19f, 4f, 21f, 6f, 21f, 15f, 19f, 17f, 11f, 17f, 6f, 21f,
                    6f, 17f, 5f, 17f, 3f, 15f, 3f, 6f, 5f, 4f)
                canvas.drawLine(7f, 8.5f, 17f, 8.5f, paint)
                canvas.drawLine(7f, 12.5f, 14f, 12.5f, paint)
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
