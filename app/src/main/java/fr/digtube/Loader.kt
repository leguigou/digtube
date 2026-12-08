package fr.digtube

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Animation de chargement « DigTube qui danse » : le badge lecture rebondit en s’écrasant au sol, son ombre
 * respire, et une petite constellation l’entoure : les étoiles scintillent, tournent lentement et se relient une à
 * une par de fins traits qui s’effacent puis se redessinent. L’animation ne tourne que tant que la vue est à l’écran.
 */
internal class FunLoader(context: Context, private val palette: IntArray, private val shadow: Int, compact: Boolean = false) : View(context) {
    private val density = resources.displayMetrics.density
    private val scale = if (compact) .72f else 1f
    private var phase = 0f
    private var startedAt = 0L
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

    /** Étoiles : angle (degrés), distance au centre (dp), taille (dp). Disposées en anneau irrégulier autour du badge. */
    private val stars = listOf(
        Triple(-168f, 78f, 2.6f), Triple(-132f, 62f, 1.8f), Triple(-96f, 70f, 3.2f), Triple(-58f, 66f, 2f),
        Triple(-18f, 84f, 2.8f), Triple(22f, 72f, 1.7f), Triple(64f, 64f, 2.4f), Triple(112f, 70f, 1.9f),
        Triple(150f, 80f, 3f)
    )
    /** Traits de la constellation, tracés dans cet ordre : un anneau plus deux diagonales. */
    private val links = listOf(0 to 1, 1 to 2, 2 to 3, 3 to 4, 4 to 5, 5 to 6, 6 to 7, 7 to 8, 8 to 0, 2 to 4, 6 to 8)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val badge = RectF()
    private val play = Path()
    private val sparkle = Path().apply {
        moveTo(0f, -1f)
        quadTo(.16f, -.16f, 1f, 0f)
        quadTo(.16f, .16f, 0f, 1f)
        quadTo(-.16f, .16f, -1f, 0f)
        quadTo(-.16f, -.16f, 0f, -1f)
        close()
    }
    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 2400
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { phase = it.animatedValue as Float; invalidate() }
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startedAt = android.os.SystemClock.uptimeMillis()
        animator.start()
    }
    override fun onDetachedFromWindow() { animator.cancel(); super.onDetachedFromWindow() }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(resolveSize((210 * scale * density).toInt(), widthMeasureSpec),
            resolveSize((128 * scale * density).toInt(), heightMeasureSpec))
    }

    private fun dp(value: Float) = value * density * scale

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val ground = height - dp(16f)
        // Deux rebonds par tour : la hauteur suit |sin|, l’écrasement arrive au contact du sol.
        val bounce = abs(sin(phase * 2 * PI.toFloat() * 2))
        val lift = bounce * dp(26f)
        val squash = if (bounce < .22f) 1f - (.22f - bounce) / .22f * .22f else 1f
        val size = dp(46f)
        val cy = ground - lift - size / 2 * squash

        // Ombre qui rétrécit quand le badge est en l’air.
        fill.shader = null
        fill.color = shadow
        fill.alpha = (70 - 40 * bounce).toInt()
        val shadowWidth = size * (.95f - .35f * bounce)
        canvas.drawOval(cx - shadowWidth / 2, ground - dp(4f), cx + shadowWidth / 2, ground + dp(4f), fill)

        constellation(canvas, cx, ground - dp(46f))

        // Badge lecture en dégradé, légèrement écrasé au sol.
        val w = size * (2f - squash)
        val h = size * squash
        badge.set(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
        fill.shader = LinearGradient(badge.left, badge.top, badge.right, badge.bottom, palette[0], palette[1], Shader.TileMode.CLAMP)
        fill.alpha = 255
        canvas.save()
        canvas.rotate(sin(phase * 2 * PI.toFloat()) * 8f, cx, cy)
        canvas.drawRoundRect(badge, dp(14f), dp(14f), fill)
        fill.shader = null
        fill.color = 0xFFFFFFFF.toInt()
        play.reset()
        play.moveTo(cx - w * .14f, cy - h * .22f)
        play.lineTo(cx + w * .22f, cy)
        play.lineTo(cx - w * .14f, cy + h * .22f)
        play.close()
        canvas.drawPath(play, fill)
        // Petit éclat en haut à droite, comme sur l’icône de l’application.
        canvas.save()
        canvas.translate(badge.right - w * .2f, badge.top + h * .2f)
        canvas.scale(dp(4f) * (.8f + .4f * bounce), dp(4f) * (.8f + .4f * bounce))
        canvas.drawPath(sparkle, fill)
        canvas.restore()
        canvas.restore()
    }

    /**
     * Constellation : la figure tourne doucement (6°/s), chaque étoile scintille à son rythme avec un halo, et les traits
     * se dessinent l’un après l’autre sur un cycle de 5 s, puis s’estompent avant de recommencer.
     */
    private fun constellation(canvas: Canvas, cx: Float, cy: Float) {
        val t = (android.os.SystemClock.uptimeMillis() - startedAt) / 1000f
        val turn = t * 6f
        val points = stars.map { (angle, distance, _) ->
            val a = Math.toRadians((angle + turn).toDouble())
            // Ellipse aplatie : la constellation reste dans la hauteur de la vue.
            floatArrayOf(cx + cos(a).toFloat() * dp(distance), cy + sin(a).toFloat() * dp(distance) * .52f)
        }
        val cycle = 5f
        val progress = (t % cycle) / cycle
        val fade = if (progress > .8f) 1f - (progress - .8f) / .2f else 1f
        stroke.strokeWidth = dp(1f)
        fill.shader = null
        links.forEachIndexed { index, (from, to) ->
            // Les traits apparaissent pendant les 70 premiers pour cent du cycle.
            val reveal = (progress / .7f * links.size - index).coerceIn(0f, 1f)
            if (reveal <= 0f) return@forEachIndexed
            val a = points[from]
            val b = points[to]
            stroke.color = palette[index % 2]
            stroke.alpha = (110 * fade).toInt()
            canvas.drawLine(a[0], a[1], a[0] + (b[0] - a[0]) * reveal, a[1] + (b[1] - a[1]) * reveal, stroke)
        }
        stars.forEachIndexed { index, (_, _, size) ->
            val (x, y) = points[index].let { it[0] to it[1] }
            val twinkle = .5f + .5f * sin(t * (1.6f + index % 3 * .5f) + index * 1.7f)
            val radius = dp(size) * (.75f + .45f * twinkle)
            fill.color = palette[index % palette.size]
            fill.alpha = (45 * twinkle).toInt()
            canvas.drawCircle(x, y, radius * 2.6f, fill)
            fill.alpha = (150 + 105 * twinkle).toInt()
            if (size >= 2.4f) {
                // Les plus grosses étoiles brillent en forme d’éclat qui pivote lentement.
                canvas.save()
                canvas.translate(x, y)
                canvas.rotate(t * 40f * (if (index % 2 == 0) 1 else -1))
                canvas.scale(radius * 1.5f, radius * 1.5f)
                canvas.drawPath(sparkle, fill)
                canvas.restore()
            } else canvas.drawCircle(x, y, radius * .7f, fill)
        }
    }
}
