package fr.digtube

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.app.Dialog
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import androidx.media3.ui.PlayerView

/** Animations communes : arrivée des pages et des cartes, pression, effets J’aime et Suivre. */
internal class Motion(a: MainActivity) : Ui(a) {
    var cascadeShownAt = 0L
    var cascadeIndex = 0
    private var cascadeResetPending = false

    /** Vrai pendant un retour arrière : la page suivante arrive alors par la gauche. */
    var navigatingBack = false

    /** Effet visuel du J’aime : rebond du cœur, onde en dégradé et pluie de petits cœurs et d’étincelles. */
    /** Dernier bouton touché : point de départ des effets (Suivre…) déclenchés depuis son action. */
    var tapped: View? = null

    /**
     * Arrivée en cascade des cartes au premier affichage d’un écran : fondu et petit glissement vers le haut,
     * décalés de 30 ms d’une carte à l’autre. Seulement dans les 2,5 s qui suivent l’ouverture de l’écran
     * (pas pendant le défilement, ni quand le fil se met à jour plus tard) et pour les 10 premières cartes d’un lot.
     */
    fun cascade(view: View) {
        if (motionOff() || SystemClock.uptimeMillis() - cascadeShownAt > 2500) return
        if (!cascadeResetPending) {
            cascadeResetPending = true
            a.frame.post { cascadeIndex = 0; cascadeResetPending = false }
        }
        val index = cascadeIndex++
        if (index >= 10) return
        view.alpha = 0f
        view.translationY = dp(14).toFloat()
        // ObjectAnimator plutôt que view.animate() : son délai ne resterait pas collé aux animations suivantes.
        ObjectAnimator.ofPropertyValuesHolder(view,
            PropertyValuesHolder.ofFloat(View.ALPHA, 0f, 1f),
            PropertyValuesHolder.ofFloat(View.TRANSLATION_Y, dp(14).toFloat(), 0f)).apply {
            startDelay = index * 30L
            duration = 260
            interpolator = DecelerateInterpolator(2f)
            start()
        }
    }

    /**
     * Animations réduites : réglage « Réduire les animations », ou animations coupées par Android
     * quand « Forcer les animations » est désactivé.
     */
    fun motionOff(): Boolean = library.reduceMotion ||
        (!library.forceAnimations && !ValueAnimator.areAnimatorsEnabled())

    /**
     * Arrivée d’un écran : fondu avec léger glissement (vers la gauche en avançant, vers la droite en revenant),
     * simple fondu montant d’un onglet à l’autre. Pas sur le lecteur : sa vidéo (SurfaceView) ne suit pas l’opacité.
     */
    fun enterPage(page: View, previous: Screen, next: Screen) {
        if (motionOff() || previous == next || next == Screen.WATCH || previous == Screen.SHORT_PLAYER && next == Screen.SHORTS) return
        val tabs = setOf(Screen.HOME, Screen.SHORTS, Screen.CHANNELS, Screen.LIBRARY)
        page.alpha = 0f
        if (previous in tabs && next in tabs) page.translationY = dp(12).toFloat()
        else page.translationX = (if (navigatingBack) -dp(28) else dp(28)).toFloat()
        page.animate().alpha(1f).translationX(0f).translationY(0f).setDuration(250)
            .setInterpolator(DecelerateInterpolator(2f)).withLayer().start()
    }

    /**
     * Feuille du bas : monte avec un léger rebond, fond assombri, et se ferme en la tirant vers le bas
     * (depuis une zone sans bouton : poignée, en-tête, marges).
     */
    @Suppress("ClickableViewAccessibility")
    fun sheetMotion(dialog: Dialog, root: View) {
        dialog.window?.apply {
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(.55f)
            attributes = attributes.apply { windowAnimations = if (motionOff()) 0 else R.style.SheetMotion }
        }
        var startY = 0f
        var dragging = false
        root.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { startY = event.rawY; dragging = true; view.animate().cancel(); true }
                MotionEvent.ACTION_MOVE -> {
                    if (dragging) view.translationY = (event.rawY - startY).coerceAtLeast(0f)
                    dragging
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!dragging) return@setOnTouchListener false
                    dragging = false
                    val pulled = view.translationY
                    if (event.actionMasked == MotionEvent.ACTION_UP && pulled > view.height * .25f) {
                        view.animate().translationY(view.height.toFloat()).setDuration(160)
                            .setInterpolator(AccelerateInterpolator())
                            .withEndAction { runCatching { dialog.dismiss() } }.start()
                    } else if (pulled > 0f) {
                        view.animate().translationY(0f).setDuration(260)
                            .setInterpolator(OvershootInterpolator(1.6f)).start()
                    }
                    true
                }
                else -> false
            }
        }
    }

    /**
     * Carte ou tuile touchée : elle se tasse légèrement (96 %) puis rebondit au relâchement. Ne consomme pas le
     * toucher (le clic suit son cours) ; ignorée si un aperçu vidéo joue dedans (la SurfaceView ne suivrait pas).
     */
    @Suppress("ClickableViewAccessibility")
    fun pressable(view: View, scale: Float = .96f) {
        fun playing(target: View): Boolean = target is PlayerView ||
            (target is ViewGroup && (0 until target.childCount).any { playing(target.getChildAt(it)) })
        view.setOnTouchListener { target, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> if (!motionOff() && !playing(target)) {
                    target.animate().scaleX(scale).scaleY(scale).setDuration(110)
                        .setInterpolator(DecelerateInterpolator()).start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (target.scaleX != 1f) {
                    target.animate().scaleX(1f).scaleY(1f).setDuration(220)
                        .setInterpolator(OvershootInterpolator(2.2f)).start()
                }
            }
            false
        }
    }

    /** Effet de l’abonnement : pastille ✓, onde et confettis ; petit nuage gris au désabonnement. */
    fun followBurst(view: View?, followed: Boolean) {
        if (view == null) return
        FollowEffect.play(view, followed, intArrayOf(accent, accentEnd, heart, 0xFFFFC94D.toInt(), a.getColor(R.color.sparkle)), muted)
    }

    fun likeBurst(view: View, liked: Boolean) =
        LikeEffect.play(view, liked, intArrayOf(accent, accentEnd, heart, 0xFFFFC94D.toInt(), a.getColor(R.color.sparkle)), muted)

    /** Petit hochement « non » du pouce quand on écarte une vidéo, simple rebond quand on la rétablit. */
    fun dislikeNudge(view: View, disliked: Boolean) {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        if (!disliked) { pop(view); return }
        view.animate().cancel()
        ObjectAnimator.ofFloat(view, "translationX", 0f, -dp(6).toFloat(), dp(6).toFloat(),
            -dp(4).toFloat(), dp(3).toFloat(), 0f).setDuration(380).start()
    }

    /**
     * « Forcer les animations » : rétablit, pour DigTube seulement, l’échelle de durée normale des animations.
     * Passe par une méthode interne d’Android (ValueAnimator.setDurationScale) : si le téléphone la refuse, seules
     * les animations qui suivent l’horloge réelle (J’aime, chargement) restent forcées.
     */
    fun applyAnimationChoice() {
        val force = library.forceAnimations
        LikeEffect.force = force
        if (!force) return
        runCatching {
            ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType)
                .invoke(null, 1f)
        }
    }

    fun pop(view: View) {
        view.animate().cancel()
        view.scaleX = .75f
        view.scaleY = .75f
        view.animate().scaleX(1f).scaleY(1f).setDuration(260)
            .setInterpolator(OvershootInterpolator(3f)).start()
    }
}
