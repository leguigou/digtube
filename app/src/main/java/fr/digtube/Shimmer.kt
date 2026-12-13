package fr.digtube

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View

/**
 * Reflet des cartes d’attente : une bande lumineuse traverse la forme en diagonale, en boucle.
 * La bande suit les coordonnées de la fenêtre : toutes les formes d’une même carte (image, avatar, lignes)
 * sont balayées par le même reflet, au même moment. Se pose en premier plan (foreground) de la forme ;
 * la vue rogne le reflet à son contour arrondi. Ne se redessine que tant que la vue est affichée.
 */
internal class Shimmer(private val host: View, glow: Int) : Drawable() {
    private val band = host.resources.displayMetrics.widthPixels * .55f
    private val dx = Math.cos(Math.toRadians(ANGLE)).toFloat()
    private val dy = Math.sin(Math.toRadians(ANGLE)).toFloat()
    private val shader = LinearGradient(0f, 0f, dx * band, dy * band,
        intArrayOf(glow and 0x00FFFFFF, glow, glow and 0x00FFFFFF), floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = this@Shimmer.shader }
    private val matrix = Matrix()
    private val spot = IntArray(2)

    override fun draw(canvas: Canvas) {
        val root = host.rootView
        val span = root.width * dx + root.height * dy
        if (span <= 0f) return
        val phase = (SystemClock.uptimeMillis() % CYCLE) / CYCLE.toFloat()
        // Position de la bande le long de l’axe diagonal, en coordonnées de fenêtre, ramenée à la vue.
        val start = -band + phase * (span + band) * 1.15f
        host.getLocationInWindow(spot)
        val offset = start - (spot[0] * dx + spot[1] * dy)
        matrix.setTranslate(dx * offset, dy * offset)
        shader.setLocalMatrix(matrix)
        canvas.drawRect(bounds, paint)
        if (host.isAttachedToWindow && host.isShown) invalidateSelf()
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
        const val ANGLE = 20.0
        const val CYCLE = 1600L
    }
}
