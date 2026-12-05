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
 * respire, et une petite ronde de cœurs, d’étincelles et de bulles tourne autour en passant devant puis derrière.
 * L’animation ne tourne que tant que la vue est à l’écran.
 */
internal class FunLoader(context: Context, private val palette: IntArray, private val shadow: Int, compact: Boolean = false) : View(context) {
    private val density = resources.displayMetrics.density
    private val scale = if (compact) .72f else 1f
    private var phase = 0f
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val badge = RectF()
    private val play = Path()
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
    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 2400
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { phase = it.animatedValue as Float; invalidate() }
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); animator.start() }
    override fun onDetachedFromWindow() { animator.cancel(); super.onDetachedFromWindow() }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(resolveSize((150 * scale * density).toInt(), widthMeasureSpec),
            resolveSize((112 * scale * density).toInt(), heightMeasureSpec))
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

        orbit(canvas, cx, cy, behind = true)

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

        orbit(canvas, cx, cy, behind = false)
    }

    /** Ronde de petites formes sur une ellipse autour du badge ; celles du fond sont dessinées avant lui. */
    private fun orbit(canvas: Canvas, cx: Float, cy: Float, behind: Boolean) {
        val count = 5
        repeat(count) { index ->
            val angle = (phase + index / count.toFloat()) * 2 * PI.toFloat()
            val depth = sin(angle)
            if ((depth < 0) != behind) return@repeat
            val x = cx + cos(angle) * dp(54f)
            val y = cy + depth * dp(14f) - dp(4f)
            val size = dp(4.5f) * (1f + .35f * depth)
            fill.shader = null
            fill.color = palette[index % palette.size]
            fill.alpha = (255 * (.55f + .45f * (depth + 1) / 2)).toInt()
            when (index % 3) {
                2 -> canvas.drawCircle(x, y, size * .6f, fill)
                else -> {
                    canvas.save()
                    canvas.translate(x, y)
                    canvas.rotate(phase * 360f * (if (index % 2 == 0) 1 else -1))
                    canvas.scale(size, size)
                    canvas.drawPath(if (index % 3 == 0) heart else sparkle, fill)
                    canvas.restore()
                }
            }
        }
    }
}
