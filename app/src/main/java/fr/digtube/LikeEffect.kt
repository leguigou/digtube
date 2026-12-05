package fr.digtube

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.Keyframe
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.SweepGradient
import android.graphics.drawable.Drawable
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Effet « constellation » du J’aime : le cœur s’écrase puis rebondit, une onde en dégradé violet → rose
 * se propage et une pluie de petits cœurs et d’étincelles jaillit en arc avant de retomber.
 * Quand on retire le J’aime, le cœur se dégonfle et laisse échapper quelques poussières grises.
 * L’effet est dessiné dans la surcouche de la fenêtre : il déborde librement des cartes et des listes.
 */
internal object LikeEffect {
    fun play(view: View, liked: Boolean, palette: IntArray, muted: Int) {
        bounce(view, liked)
        view.performHapticFeedback(if (liked) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.CLOCK_TICK)
        val root = view.rootView as? ViewGroup ?: return
        if (!view.isAttachedToWindow || root.width == 0) return
        val origin = IntArray(2).also(view::getLocationInWindow)
        val rootOrigin = IntArray(2).also(root::getLocationInWindow)
        val burst = Burst(
            x = origin[0] - rootOrigin[0] + view.width / 2f,
            y = origin[1] - rootOrigin[1] + view.height / 2f,
            density = view.resources.displayMetrics.density,
            liked = liked,
            palette = palette,
            muted = muted
        )
        burst.setBounds(0, 0, root.width, root.height)
        root.overlay.add(burst)
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (liked) 950 else 520
            interpolator = LinearInterpolator()
            addUpdateListener { burst.progress = it.animatedValue as Float; burst.invalidateSelf() }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) { root.overlay.remove(burst) }
            })
            start()
        }
    }

    /** Écrasement puis rebond élastique (J’aime) ou dégonflement (retrait). */
    private fun bounce(view: View, liked: Boolean) {
        view.animate().cancel()
        fun frames(name: String, vararg values: Float) = PropertyValuesHolder.ofKeyframe(name,
            *values.mapIndexed { index, value -> Keyframe.ofFloat(index / (values.size - 1f), value) }.toTypedArray())
        val animator = if (liked) ObjectAnimator.ofPropertyValuesHolder(view,
            frames("scaleX", 1f, .72f, 1.38f, .9f, 1.07f, 1f),
            frames("scaleY", 1f, .62f, 1.3f, .95f, 1.04f, 1f),
            frames("rotation", 0f, -10f, 9f, -5f, 2f, 0f)
        ).setDuration(680) else ObjectAnimator.ofPropertyValuesHolder(view,
            frames("scaleX", 1f, 1.12f, .7f, 1f),
            frames("scaleY", 1f, .9f, .7f, 1f),
            frames("translationY", 0f, 0f, view.resources.displayMetrics.density * 3, 0f)
        ).setDuration(420)
        animator.start()
    }

    private class Particle(val angle: Float, val distance: Float, val size: Float, val color: Int,
                           val shape: Int, val spin: Float, val delay: Float)

    private class Burst(
        private val x: Float,
        private val y: Float,
        private val density: Float,
        private val liked: Boolean,
        private val palette: IntArray,
        private val muted: Int
    ) : Drawable() {
        var progress = 0f
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        private val heart = Path().apply {
            moveTo(0f, .9f)
            cubicTo(-1.25f, .05f, -.62f, -1f, 0f, -.36f)
            cubicTo(.62f, -1f, 1.25f, .05f, 0f, .9f)
            close()
        }
        private val sparkle = Path().apply {
            moveTo(0f, -1f)
            quadTo(.16f, -.16f, 1f, 0f)
            quadTo(.16f, .16f, 0f, 1f)
            quadTo(-.16f, .16f, -1f, 0f)
            quadTo(-.16f, -.16f, 0f, -1f)
            close()
        }
        private val particles: List<Particle> = run {
            val random = Random(System.nanoTime())
            val count = if (liked) 14 else 6
            List(count) { index ->
                val base = if (liked) index * 2 * PI.toFloat() / count else (PI.toFloat() * (.25f + .5f * index / (count - 1)))
                Particle(
                    angle = base + random.nextFloat() * .45f - .22f,
                    distance = (if (liked) 30 + random.nextInt(38) else 10 + random.nextInt(14)) * density,
                    size = (if (liked) 4.5f + random.nextFloat() * 4.5f else 2f + random.nextFloat() * 1.5f) * density,
                    color = if (liked) palette[index % palette.size] else muted,
                    shape = if (!liked) 2 else index % 3, // 0 cœur, 1 étincelle, 2 point
                    spin = (random.nextFloat() - .5f) * 540f,
                    delay = if (liked) random.nextFloat() * .12f else 0f
                )
            }
        }

        private fun easeOut(t: Float) = 1f - (1f - t) * (1f - t) * (1f - t)

        override fun draw(canvas: Canvas) {
            val p = progress
            if (liked) {
                // Éclair central.
                if (p < .3f) {
                    val t = p / .3f
                    fill.shader = null
                    fill.color = palette[1]
                    fill.alpha = (90 * (1 - t)).toInt()
                    canvas.drawCircle(x, y, 20 * density * easeOut(t), fill)
                }
                // Onde en dégradé qui s’élargit et s’affine.
                if (p < .5f) {
                    val t = p / .5f
                    stroke.shader = SweepGradient(x, y, palette + palette[0], null)
                    stroke.strokeWidth = max(.5f, 7 * density * (1 - t))
                    stroke.alpha = (255 * (1 - t)).toInt()
                    canvas.drawCircle(x, y, (8 + 42 * easeOut(t)) * density, stroke)
                    stroke.shader = null
                }
            } else if (p < .6f) {
                val t = p / .6f
                stroke.shader = null
                stroke.color = muted
                stroke.strokeWidth = 2 * density
                stroke.alpha = (140 * (1 - t)).toInt()
                canvas.drawCircle(x, y, (22 - 10 * t) * density, stroke)
            }
            particles.forEach { particle ->
                val t = ((p - particle.delay) / (1 - particle.delay)).coerceIn(0f, 1f)
                if (t <= 0f) return@forEach
                val travel = easeOut(t)
                val gravity = (if (liked) 26f else 18f) * density * t * t
                val px = x + cos(particle.angle) * particle.distance * travel
                val py = y + sin(particle.angle) * particle.distance * travel + gravity
                val grow = if (t < .18f) t / .18f else 1f - (t - .18f) / .82f * .65f
                val alpha = 1f - max(0f, (t - .55f) / .45f)
                fill.shader = null
                fill.color = particle.color
                fill.alpha = (255 * alpha).toInt()
                val size = particle.size * grow
                if (particle.shape == 2) {
                    canvas.drawCircle(px, py, size * .55f, fill)
                    return@forEach
                }
                canvas.save()
                canvas.translate(px, py)
                canvas.rotate(particle.spin * t)
                canvas.scale(size, size)
                canvas.drawPath(if (particle.shape == 0) heart else sparkle, fill)
                canvas.restore()
            }
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    @Suppress("unused")
    private fun clamp(value: Float) = min(1f, max(0f, value))
}
