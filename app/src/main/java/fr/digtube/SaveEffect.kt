package fr.digtube

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Effets du bouton « Enregistrer l’image » (disquette) :
 * - [press] au toucher : la disquette s’enfonce comme un tampon puis rebondit, une onde au dégradé de la marque part
 *   du bouton ;
 * - [saved] une fois l’image enregistrée : la disquette devient une coche, une gerbe de points jaillit, puis l’icône
 *   revient ;
 * - [fly] : l’image enregistrée rétrécit et file vers la miniature de la bannière ;
 * - [failed] : le bouton tremble.
 * Dessinés dans la surcouche de la fenêtre du bouton (écran ou visionneuse plein écran), sur l’horloge réelle.
 */
internal object SaveEffect {
    fun press(button: View, palette: IntArray) {
        button.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        if (!LikeEffect.animate()) return
        val density = button.resources.displayMetrics.density
        LikeEffect.runFrames(380, { t ->
            val scale = when {
                t < .25f -> 1f - .25f * (t / .25f)
                t < .6f -> .75f + .35f * ((t - .25f) / .35f)
                else -> 1.1f - .1f * ((t - .6f) / .4f)
            }
            button.scaleX = scale
            button.scaleY = scale
            button.translationY = if (t < .25f) 3f * density * t / .25f else 3f * density * maxOf(0f, 1f - (t - .25f) / .35f)
        }) { button.scaleX = 1f; button.scaleY = 1f; button.translationY = 0f }
        overlay(button, 520) { Burst(button.context, it.first, it.second, density, palette, dots = false) }
    }

    fun saved(button: View, ink: Int, palette: IntArray) {
        button.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        val icon = (button as? ViewGroup)?.let { group -> (0 until group.childCount).map(group::getChildAt).firstOrNull { it is ImageView } }
            as? ImageView ?: return
        val original = icon.drawable
        icon.setImageDrawable(GlyphDrawable(Glyph.CHECK, ink))
        button.postDelayed({ if (icon.drawable !== original) icon.setImageDrawable(original) }, 1600)
        if (!LikeEffect.animate()) return
        LikeEffect.runFrames(420, { t ->
            val scale = if (t < .45f) .6f + .6f * (t / .45f) else 1.2f - .2f * ((t - .45f) / .55f)
            icon.scaleX = scale
            icon.scaleY = scale
        }) { icon.scaleX = 1f; icon.scaleY = 1f }
        overlay(button, 640) { Burst(button.context, it.first, it.second, button.resources.displayMetrics.density, palette, dots = true) }
    }

    fun failed(button: View) {
        button.performHapticFeedback(HapticFeedbackConstants.REJECT)
        if (!LikeEffect.animate()) return
        val density = button.resources.displayMetrics.density
        LikeEffect.runFrames(360, { t -> button.translationX = 6f * density * sin(t * 6 * PI.toFloat()) * (1f - t) }) {
            button.translationX = 0f
        }
    }

    /**
     * Copie de l’image [source] qui rétrécit et file jusqu’au rectangle ([x], [y], [width], [height]) de [root],
     * puis s’efface. [onEnd] est appelé à l’arrivée (ou tout de suite sans animation).
     */
    fun fly(source: ImageView, root: ViewGroup, x: Float, y: Float, width: Float, height: Float, onEnd: () -> Unit) {
        val drawable = source.drawable?.constantState?.newDrawable(source.resources)?.mutate()
        if (!LikeEffect.animate() || drawable == null || !source.isAttachedToWindow || source.width == 0 || source.height == 0) {
            onEnd(); return
        }
        val from = IntArray(2).also(source::getLocationInWindow)
        val rootOrigin = IntArray(2).also(root::getLocationInWindow)
        val startX = (from[0] - rootOrigin[0]).toFloat()
        val startY = (from[1] - rootOrigin[1]).toFloat()
        val ghost = ImageView(source.context).apply {
            setImageDrawable(drawable)
            scaleType = source.scaleType
            pivotX = 0f
            pivotY = 0f
            translationX = startX
            translationY = startY
            elevation = 16f * resources.displayMetrics.density
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            clipToOutline = true
        }
        root.addView(ghost, ViewGroup.LayoutParams(source.width, source.height))
        val endScaleX = width / source.width
        val endScaleY = height / source.height
        LikeEffect.runFrames(460, { t ->
            // Départ doux, arrivée freinée ; petite courbe vers le haut au début du trajet.
            val e = 1f - (1f - t) * (1f - t) * (1f - t)
            ghost.translationX = startX + (x - startX) * e
            ghost.translationY = startY + (y - startY) * e - 40f * sin(t * PI.toFloat()) * ghost.resources.displayMetrics.density
            ghost.scaleX = 1f + (endScaleX - 1f) * e
            ghost.scaleY = 1f + (endScaleY - 1f) * e
            ghost.alpha = if (t < .8f) 1f else 1f - (t - .8f) / .2f * .6f
        }) {
            root.removeView(ghost)
            onEnd()
        }
    }

    private fun overlay(anchor: View, durationMs: Long, make: (Pair<Float, Float>) -> Burst) {
        if (!anchor.isAttachedToWindow) return
        val root = anchor.rootView.findViewById<ViewGroup>(android.R.id.content) ?: return
        val origin = IntArray(2).also(anchor::getLocationInWindow)
        val rootOrigin = IntArray(2).also(root::getLocationInWindow)
        val burst = make((origin[0] - rootOrigin[0] + anchor.width / 2f) to (origin[1] - rootOrigin[1] + anchor.height / 2f))
        burst.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        burst.elevation = 14f * anchor.resources.displayMetrics.density
        root.addView(burst, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        LikeEffect.runFrames(durationMs, { burst.progress = it; burst.invalidate() }) { root.removeView(burst) }
    }

    /** Onde (anneau qui s’élargit) et, si [dots], gerbe de 10 points aux couleurs de [palette]. */
    private class Burst(context: Context, private val x: Float, private val y: Float, private val density: Float,
                        private val palette: IntArray, private val dots: Boolean) : View(context) {
        var progress = 0f
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }

        override fun onDraw(canvas: Canvas) {
            val p = progress
            val ease = 1f - (1f - p) * (1f - p) * (1f - p)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = (if (dots) 2f else 3f) * density * (1f - p)
            paint.color = palette.first()
            paint.alpha = (220 * (1f - p)).toInt()
            canvas.drawCircle(x, y, (18f + (if (dots) 30f else 22f) * ease) * density, paint)
            if (!dots) return
            paint.style = Paint.Style.FILL
            for (i in 0 until 10) {
                val angle = (i / 10f) * 2 * PI.toFloat() - PI.toFloat() / 2
                val distance = (16f + 34f * ease) * density
                paint.color = palette[i % palette.size]
                paint.alpha = (255 * (1f - p)).toInt()
                canvas.drawCircle(x + cos(angle) * distance, y + sin(angle) * distance, (3.2f - 2f * p) * density, paint)
            }
        }
    }
}
