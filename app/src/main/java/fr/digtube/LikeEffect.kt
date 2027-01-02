package fr.digtube

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.SweepGradient
import android.os.SystemClock
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Un grand cœur rose se soulève au-dessus du bouton, accompagné d’une onde et de quelques étincelles.
 * Quand on retire le J’aime, le cœur se dégonfle et laisse échapper quelques poussières grises.
 * L’effet est dessiné dans la surcouche de la fenêtre : il déborde librement des cartes et des listes.
 */
internal object LikeEffect {
    /** Réglage « Forcer les animations » : sinon, l’effet respecte les animations coupées par Android. */
    @Volatile var force = true

    /** Les animations décoratives doivent-elles jouer ? Oui si Android les permet ou si l’utilisateur les force. */
    fun animate() = force || ValueAnimator.areAnimatorsEnabled()

    fun play(view: View, liked: Boolean, palette: IntArray, muted: Int) {
        view.performHapticFeedback(if (liked) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.CLOCK_TICK)
        if (!animate()) return
        // Pas de ValueAnimator : avec « Supprimer les animations », l’économie d’énergie ou une échelle d’animation à 0,
        // Android les termine instantanément et rien ne se voyait. L’effet suit l’horloge réelle, image par image.
        bounce(view, liked)
        val root = view.rootView.findViewById<ViewGroup>(android.R.id.content) ?: return
        if (!view.isAttachedToWindow || root.width == 0) return
        val origin = IntArray(2).also(view::getLocationInWindow)
        val rootOrigin = IntArray(2).also(root::getLocationInWindow)
        val burst = Burst(
            context = view.context,
            x = origin[0] - rootOrigin[0] + view.width / 2f,
            y = origin[1] - rootOrigin[1] + view.height / 2f,
            density = view.resources.displayMetrics.density,
            liked = liked,
            palette = palette,
            muted = muted
        )
        burst.decorative()
        burst.elevation = 12f * view.resources.displayMetrics.density
        root.addView(burst, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        runFrames(if (liked) 950 else 520, { burst.progress = it; burst.invalidate() }) { root.removeView(burst) }
    }

    /** Animation sur l’horloge réelle (Choreographer), insensible à l’échelle de durée des animations d’Android. */
    fun runFrames(durationMs: Long, onFrame: (Float) -> Unit, onEnd: () -> Unit = {}) {
        val start = SystemClock.uptimeMillis()
        val choreographer = Choreographer.getInstance()
        choreographer.postFrameCallback(object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                val t = ((SystemClock.uptimeMillis() - start) / durationMs.toFloat()).coerceIn(0f, 1f)
                onFrame(t)
                if (t < 1f) choreographer.postFrameCallback(this) else onEnd()
            }
        })
    }

    /** Rebond d’un bouton : écrasé à [low] à l’instant [down], gonflé à [high] à l’instant [up], puis taille normale. */
    fun squash(t: Float, down: Float, low: Float, up: Float, high: Float) = when {
        t < down -> 1f - (1f - low) * (t / down)
        t < up -> low + (high - low) * ((t - down) / (up - down))
        else -> high - (high - 1f) * ((t - up) / (1f - up))
    }

    /** Valeur à l’instant [t] d’une suite d’images clés également espacées, adoucie entre deux clés. */
    private fun keys(t: Float, values: FloatArray): Float {
        val position = t * (values.size - 1)
        val index = position.toInt().coerceAtMost(values.size - 2)
        val local = position - index
        val eased = local * local * (3 - 2 * local)
        return values[index] + (values[index + 1] - values[index]) * eased
    }

    /** Écrasement puis rebond élastique (J’aime) ou dégonflement (retrait). */
    private fun bounce(view: View, liked: Boolean) {
        view.animate().cancel()
        val drop = view.resources.displayMetrics.density * 3
        val scaleX = if (liked) floatArrayOf(1f, .72f, 1.38f, .9f, 1.07f, 1f) else floatArrayOf(1f, 1.12f, .7f, 1f)
        val scaleY = if (liked) floatArrayOf(1f, .62f, 1.3f, .95f, 1.04f, 1f) else floatArrayOf(1f, .9f, .7f, 1f)
        val rotation = if (liked) floatArrayOf(0f, -10f, 9f, -5f, 2f, 0f) else floatArrayOf(0f, 0f, 0f, 0f)
        val shift = if (liked) floatArrayOf(0f, 0f) else floatArrayOf(0f, 0f, drop, 0f)
        runFrames(if (liked) 680 else 420, { t ->
            view.scaleX = keys(t, scaleX)
            view.scaleY = keys(t, scaleY)
            view.rotation = keys(t, rotation)
            view.translationY = keys(t, shift)
        })
    }

    private class Particle(val angle: Float, val distance: Float, val size: Float, val color: Int,
                           val shape: Int, val spin: Float, val delay: Float)

    private class Burst(
        context: Context,
        private val x: Float,
        private val y: Float,
        private val density: Float,
        private val liked: Boolean,
        private val palette: IntArray,
        private val muted: Int
    ) : View(context) {
        var progress = 0f
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        private val wave = SweepGradient(x, y, palette + palette[0], null)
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
            val count = if (liked) 16 else 6
            List(count) { index ->
                val base = if (liked) index * 2 * PI.toFloat() / count else (PI.toFloat() * (.25f + .5f * index / (count - 1)))
                Particle(
                    angle = base + random.nextFloat() * .45f - .22f,
                    distance = (if (liked) 34 + random.nextInt(46) else 10 + random.nextInt(14)) * density,
                    size = (if (liked) 5.5f + random.nextFloat() * 4.5f else 2f + random.nextFloat() * 1.5f) * density,
                    color = if (liked) palette[index % palette.size] else muted,
                    shape = if (!liked) 2 else index % 3, // 0 cœur, 1 étincelle, 2 point
                    spin = (random.nextFloat() - .5f) * 540f,
                    delay = if (liked) random.nextFloat() * .12f else 0f
                )
            }
        }

        private fun easeOut(t: Float) = 1f - (1f - t) * (1f - t) * (1f - t)

        override fun onDraw(canvas: Canvas) {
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
                    stroke.shader = wave
                    stroke.strokeWidth = max(.5f, 7 * density * (1 - t))
                    stroke.alpha = (255 * (1 - t)).toInt()
                    canvas.drawCircle(x, y, (8 + 50 * easeOut(t)) * density, stroke)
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
            if (liked && p < .86f) drawHeart(canvas, p)
        }

        private fun drawHeart(canvas: Canvas, progress: Float) {
            val rise = easeOut((progress / .52f).coerceIn(0f, 1f))
            val pop = easeOut((progress / .23f).coerceIn(0f, 1f))
            val fade = ((progress - .52f) / .34f).coerceIn(0f, 1f)
            val insetX = min(42f * density, width / 2f)
            val insetY = min(42f * density, height / 2f)
            val endX = x.coerceIn(insetX, width - insetX)
            val endY = (y - 36f * density).coerceIn(insetY, height - insetY)
            val size = (11f + 25f * pop - 7f * fade) * density
            val alpha = (255 * (1f - fade)).toInt()

            canvas.save()
            canvas.translate(x + (endX - x) * rise, y + (endY - y) * rise)
            canvas.scale(size, size)
            fill.color = palette[2]
            fill.alpha = alpha
            canvas.drawPath(heart, fill)
            stroke.color = Color.WHITE
            stroke.alpha = alpha
            stroke.strokeWidth = .065f
            stroke.strokeJoin = Paint.Join.ROUND
            canvas.drawPath(heart, stroke)
            canvas.restore()
        }

    }

}
