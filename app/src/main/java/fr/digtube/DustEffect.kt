package fr.digtube

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import kotlin.math.sin
import kotlin.random.Random

/**
 * Effet « Masquer la chaîne » : la carte se désintègre en poussière. Une photo réduite de la vue donne la couleur de
 * chaque grain ; les grains se détachent de gauche à droite et s’envolent vers le haut à droite en ondulant, puis
 * s’estompent. Dessiné dans la surcouche de la fenêtre, sur l’horloge réelle (visible même avec les animations
 * Android coupées). Vue hors écran ou animations refusées : [onEnd] est appelé tout de suite.
 */
internal object DustEffect {
    private const val DURATION_MS = 1150L
    private const val MAX_GRAINS = 3600

    fun disintegrate(view: View, fallbackColors: IntArray, onEnd: () -> Unit) {
        val root = view.rootView.findViewById<ViewGroup>(android.R.id.content)
        if (root == null || !LikeEffect.animate() || !view.isAttachedToWindow || view.width == 0 || view.height == 0 ||
            !view.getGlobalVisibleRect(Rect())) { onEnd(); return }
        val density = view.resources.displayMetrics.density
        var cell = (4.5f * density).coerceAtLeast(3f)
        while ((view.width / cell).toInt() * (view.height / cell).toInt() > MAX_GRAINS) cell *= 1.25f
        val cols = (view.width / cell).toInt().coerceAtLeast(1)
        val rows = (view.height / cell).toInt().coerceAtLeast(1)
        // Photo réduite : un pixel = un grain. Une image matérielle refuse le dessin logiciel : couleurs de repli.
        val sample = runCatching {
            Bitmap.createBitmap(cols, rows, Bitmap.Config.ARGB_8888).also { bitmap ->
                val canvas = Canvas(bitmap)
                canvas.scale(cols / view.width.toFloat(), rows / view.height.toFloat())
                view.draw(canvas)
            }
        }.getOrNull()
        val origin = IntArray(2).also(view::getLocationInWindow)
        val rootOrigin = IntArray(2).also(root::getLocationInWindow)
        val left = (origin[0] - rootOrigin[0]).toFloat()
        val top = (origin[1] - rootOrigin[1]).toFloat()
        val grains = ArrayList<Grain>(cols * rows)
        val random = Random(view.hashCode())
        for (row in 0 until rows) for (col in 0 until cols) {
            val color = sample?.getPixel(col, row) ?: fallbackColors[random.nextInt(fallbackColors.size)]
            if ((color ushr 24) < 24) continue
            // Départ de gauche à droite, avec du désordre : le bord gauche s’effrite en premier.
            val delay = col / cols.toFloat() * .45f + random.nextFloat() * .18f
            grains += Grain(left + col * cell, top + row * cell, color, delay,
                vx = (40f + random.nextFloat() * 110f) * density, vy = -(50f + random.nextFloat() * 150f) * density,
                wobble = random.nextFloat() * 6.28f)
        }
        sample?.recycle()
        view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        val dust = Dust(view.context, grains, cell, density)
        dust.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        dust.elevation = 12f * density
        root.addView(dust, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // La vraie carte disparaît d’un coup : la poussière prend sa place au pixel près.
        view.alpha = 0f
        LikeEffect.runFrames(DURATION_MS, { dust.progress = it; dust.invalidate() }) {
            root.removeView(dust)
            onEnd()
        }
    }

    /**
     * Referme la place laissée par une vue (sa hauteur fond jusqu’à 0), puis la retire du fil (GONE).
     */
    fun collapse(view: View, onEnd: () -> Unit = {}) {
        val start = view.height
        if (!LikeEffect.animate() || start == 0 || !view.isAttachedToWindow) { view.visibility = View.GONE; onEnd(); return }
        val params = view.layoutParams
        val margins = params as? ViewGroup.MarginLayoutParams
        val top = margins?.topMargin ?: 0
        val bottom = margins?.bottomMargin ?: 0
        LikeEffect.runFrames(320, { t ->
            val eased = 1f - (1f - t) * (1f - t) * (1f - t)
            params.height = (start * (1f - eased)).toInt()
            margins?.topMargin = (top * (1f - eased)).toInt()
            margins?.bottomMargin = (bottom * (1f - eased)).toInt()
            view.layoutParams = params
        }) {
            view.visibility = View.GONE
            params.height = ViewGroup.LayoutParams.WRAP_CONTENT
            margins?.topMargin = top
            margins?.bottomMargin = bottom
            view.layoutParams = params
            onEnd()
        }
    }

    private class Grain(val x: Float, val y: Float, val color: Int, val delay: Float, val vx: Float, val vy: Float, val wobble: Float)

    private class Dust(context: Context, private val grains: List<Grain>, private val cell: Float, private val density: Float) : View(context) {
        var progress = 0f
        private val paint = Paint()
        private val life = .42f

        override fun onDraw(canvas: Canvas) {
            val t = progress
            for (grain in grains) {
                val local = ((t - grain.delay) / life).coerceIn(0f, 1f)
                if (local >= 1f) continue
                val alpha = if (local == 0f) 1f else (1f - local) * (1f - local * .3f)
                val x = grain.x + grain.vx * local + sin(grain.wobble + local * 9f) * 4f * density * local
                val y = grain.y + grain.vy * local * (0.6f + local * .4f)
                val size = cell * (1f - local * .55f)
                paint.color = grain.color
                paint.alpha = ((grain.color ushr 24) * alpha).toInt().coerceIn(0, 255)
                canvas.drawRect(x, y, x + size, y + size, paint)
            }
        }
    }
}
