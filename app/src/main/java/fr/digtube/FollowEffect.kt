package fr.digtube

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/**
 * Effet « Suivre une chaîne » : une pastille ronde en dégradé jaillit au-dessus du bouton et une coche s’y dessine,
 * une onde s’élargit et une gerbe de confettis (rubans et étoiles) retombe en tournoyant.
 * Ne plus suivre : petit nuage gris (même effet que le retrait d’un J’aime).
 * Dessiné dans la surcouche de la fenêtre, sur l’horloge réelle (visible même avec les animations Android coupées).
 */
internal object FollowEffect {
    fun play(view: View, followed: Boolean, palette: IntArray, muted: Int) {
        if (!followed) { LikeEffect.play(view, false, palette, muted); return }
        view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        if (!LikeEffect.animate()) return
        val root = view.rootView.findViewById<ViewGroup>(android.R.id.content) ?: return
        if (!view.isAttachedToWindow || root.width == 0) return
        val origin = IntArray(2).also(view::getLocationInWindow)
        val rootOrigin = IntArray(2).also(root::getLocationInWindow)
        val density = view.resources.displayMetrics.density
        val burst = Burst(view.context, origin[0] - rootOrigin[0] + view.width / 2f, origin[1] - rootOrigin[1] + view.height / 2f,
            density, palette)
        burst.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        burst.elevation = 12f * density
        root.addView(burst, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // Petit saut du bouton.
        LikeEffect.runFrames(520, { t ->
            val s = when {
                t < .25f -> 1f - .12f * (t / .25f)
                t < .6f -> .88f + .22f * ((t - .25f) / .35f)
                else -> 1.1f - .1f * ((t - .6f) / .4f)
            }
            view.scaleX = s; view.scaleY = s
        }) { view.scaleX = 1f; view.scaleY = 1f }
        LikeEffect.runFrames(1300, { burst.progress = it; burst.invalidate() }) { root.removeView(burst) }
    }

    private class Confetti(val angle: Float, val speed: Float, val width: Float, val height: Float, val color: Int,
                           val star: Boolean, val spin: Float, val flutter: Float, val delay: Float)

    private class Burst(context: Context, private val x: Float, private val y: Float, private val density: Float,
                        private val palette: IntArray) : View(context) {
        var progress = 0f
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        private val wave = SweepGradient(x, y, palette + palette[0], null)
        private val rect = RectF()
        private val check = Path()
        private val star = Path().apply {
            repeat(10) { index ->
                val radius = if (index % 2 == 0) 1f else .45f
                val angle = -PI / 2 + index * PI / 5
                val px = (cos(angle) * radius).toFloat()
                val py = (sin(angle) * radius).toFloat()
                if (index == 0) moveTo(px, py) else lineTo(px, py)
            }
            close()
        }
        private val confetti = run {
            val random = Random(System.nanoTime())
            List(26) { index ->
                // Gerbe vers le haut, de -160° à -20°.
                val angle = (-160f + 140f * random.nextFloat()) * PI.toFloat() / 180f
                Confetti(angle, (90 + random.nextInt(110)) * density, (3f + random.nextFloat() * 2.5f) * density,
                    (6f + random.nextFloat() * 5f) * density, palette[index % palette.size], index % 5 == 0,
                    (random.nextFloat() - .5f) * 900f, 4f + random.nextFloat() * 6f, random.nextFloat() * .1f)
            }
        }

        private fun easeOut(t: Float) = 1f - (1f - t) * (1f - t) * (1f - t)

        override fun onDraw(canvas: Canvas) {
            val p = progress
            // Onde en dégradé.
            if (p < .45f) {
                val t = p / .45f
                stroke.shader = wave
                stroke.strokeWidth = max(.5f, 6 * density * (1 - t))
                stroke.alpha = (230 * (1 - t)).toInt()
                canvas.drawCircle(x, y, (14 + 60 * easeOut(t)) * density, stroke)
                stroke.shader = null
            }
            // Confettis : départ rapide, freinage, gravité, et un battement qui imite la rotation d’un ruban.
            confetti.forEach { piece ->
                val t = ((p - piece.delay) / (1 - piece.delay)).coerceIn(0f, 1f)
                if (t <= 0f) return@forEach
                val travel = easeOut(minOf(1f, t * 1.6f))
                val px = x + cos(piece.angle) * piece.speed * travel + sin(t * piece.flutter) * 6 * density
                val py = y + sin(piece.angle) * piece.speed * travel + 140 * density * t * t
                val alpha = 1f - max(0f, (t - .65f) / .35f)
                fill.color = piece.color
                fill.alpha = (255 * alpha).toInt()
                canvas.save()
                canvas.translate(px, py)
                canvas.rotate(piece.spin * t)
                if (piece.star) {
                    val size = piece.height * .7f
                    canvas.scale(size, size)
                    canvas.drawPath(star, fill)
                } else {
                    val w = piece.width * kotlin.math.abs(cos(t * piece.flutter * 2)).coerceAtLeast(.2f)
                    rect.set(-w / 2, -piece.height / 2, w / 2, piece.height / 2)
                    canvas.drawRoundRect(rect, w / 3, w / 3, fill)
                }
                canvas.restore()
            }
            // Pastille avec coche, qui monte au-dessus du bouton puis s’efface.
            if (p < .92f) {
                val pop = (p / .22f).coerceIn(0f, 1f)
                // Rebond élastique de la pastille.
                val scale = if (pop < 1f) easeOut(pop) * 1.18f else 1.18f - .18f * ((p - .22f) / .2f).coerceIn(0f, 1f)
                val fade = ((p - .7f) / .22f).coerceIn(0f, 1f)
                val rise = easeOut((p / .4f).coerceIn(0f, 1f))
                val cy = (y - 46 * density * rise).coerceAtLeast(30 * density)
                val radius = 19 * density * scale
                val alpha = (255 * (1 - fade)).toInt()
                fill.shader = LinearGradient(x - radius, cy - radius, x + radius, cy + radius,
                    palette[0], palette[1], Shader.TileMode.CLAMP)
                fill.alpha = alpha
                canvas.drawCircle(x, cy, radius, fill)
                fill.shader = null
                // La coche se trace de 15 % à 45 % de l’animation.
                val draw = ((p - .15f) / .3f).coerceIn(0f, 1f)
                if (draw > 0f) {
                    val ax = x - radius * .42f; val ay = cy + radius * .02f
                    val bx = x - radius * .1f; val by = cy + radius * .34f
                    val cx = x + radius * .45f; val cyEnd = cy - radius * .3f
                    check.reset()
                    check.moveTo(ax, ay)
                    if (draw < .4f) {
                        val k = draw / .4f
                        check.lineTo(ax + (bx - ax) * k, ay + (by - ay) * k)
                    } else {
                        val k = (draw - .4f) / .6f
                        check.lineTo(bx, by)
                        check.lineTo(bx + (cx - bx) * k, by + (cyEnd - by) * k)
                    }
                    stroke.color = Color.WHITE
                    stroke.alpha = alpha
                    stroke.strokeWidth = 3.2f * density * scale
                    canvas.drawPath(check, stroke)
                }
            }
        }
    }
}
