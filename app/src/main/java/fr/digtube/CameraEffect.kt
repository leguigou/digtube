package fr.digtube

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Effets de la capture d’image :
 * - [shutter] au toucher du bouton appareil photo : l’icône s’enfonce puis rebondit comme un déclencheur, un éclair
 *   blanc et jaune rayonne autour (anneau + rayons) ;
 * - [flash] une fois l’image copiée : un flash blanc couvre la vidéo et s’éteint, comme un vrai appareil photo.
 * Dessinés dans la surcouche de la fenêtre, sur l’horloge réelle (visibles même avec les animations Android coupées).
 */
internal object CameraEffect {
    fun shutter(button: View) {
        button.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        if (!LikeEffect.animate()) return
        LikeEffect.runFrames(420, { t ->
            val scale = when {
                t < .2f -> 1f - .3f * (t / .2f)
                t < .55f -> .7f + .5f * ((t - .2f) / .35f)
                else -> 1.2f - .2f * ((t - .55f) / .45f)
            }
            button.scaleX = scale
            button.scaleY = scale
            button.rotation = if (t < .55f) -10f * sin(t / .55f * PI.toFloat()) else 0f
        }) { button.scaleX = 1f; button.scaleY = 1f; button.rotation = 0f }
        val root = button.rootView.findViewById<ViewGroup>(android.R.id.content) ?: return
        if (!button.isAttachedToWindow) return
        val origin = IntArray(2).also(button::getLocationInWindow)
        val rootOrigin = IntArray(2).also(root::getLocationInWindow)
        val spark = Spark(button.context, origin[0] - rootOrigin[0] + button.width / 2f,
            origin[1] - rootOrigin[1] + button.height / 2f, button.resources.displayMetrics.density)
        spark.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        spark.elevation = 14f * button.resources.displayMetrics.density
        root.addView(spark, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        LikeEffect.runFrames(520, { spark.progress = it; spark.invalidate() }) { root.removeView(spark) }
    }

    /** Flash blanc sur la zone de la vidéo [area], qui s’éteint en 0,4 s. */
    fun flash(area: View) {
        if (!LikeEffect.animate() || !area.isAttachedToWindow) return
        val root = area.rootView.findViewById<ViewGroup>(android.R.id.content) ?: return
        val origin = IntArray(2).also(area::getLocationInWindow)
        val rootOrigin = IntArray(2).also(root::getLocationInWindow)
        val veil = View(area.context).apply {
            setBackgroundColor(Color.WHITE)
            alpha = 0f
            elevation = 13f * resources.displayMetrics.density
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        root.addView(veil, ViewGroup.MarginLayoutParams(area.width, area.height).apply {
            leftMargin = origin[0] - rootOrigin[0]
            topMargin = origin[1] - rootOrigin[1]
        })
        // Montée très brève, puis extinction douce.
        LikeEffect.runFrames(420, { t -> veil.alpha = if (t < .12f) .9f * t / .12f else .9f * (1f - (t - .12f) / .88f) }) {
            root.removeView(veil)
        }
    }

    private class Spark(context: Context, private val x: Float, private val y: Float, private val density: Float) : View(context) {
        var progress = 0f
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }

        override fun onDraw(canvas: Canvas) {
            val p = progress
            val ease = 1f - (1f - p) * (1f - p) * (1f - p)
            val fade = 1f - p
            // Éclair central.
            if (p < .35f) {
                paint.style = Paint.Style.FILL
                paint.color = Color.WHITE
                paint.alpha = (200 * (1f - p / .35f)).toInt()
                canvas.drawCircle(x, y, (10 + 16 * (p / .35f)) * density, paint)
            }
            // Anneau qui s’élargit.
            paint.style = Paint.Style.STROKE
            paint.color = Color.WHITE
            paint.alpha = (220 * fade).toInt()
            paint.strokeWidth = (3f * fade).coerceAtLeast(.5f) * density
            canvas.drawCircle(x, y, (16 + 26 * ease) * density, paint)
            // Huit rayons qui fusent, blancs et jaunes en alternance.
            repeat(8) { index ->
                val angle = index * PI.toFloat() / 4 + PI.toFloat() / 8
                val inner = (20 + 22 * ease) * density
                val outer = inner + 9 * density * fade
                paint.color = if (index % 2 == 0) Color.WHITE else 0xFFFFD54F.toInt()
                paint.alpha = (255 * fade).toInt()
                paint.strokeWidth = 2.4f * density
                canvas.drawLine(x + cos(angle) * inner, y + sin(angle) * inner, x + cos(angle) * outer, y + sin(angle) * outer, paint)
            }
        }
    }
}
