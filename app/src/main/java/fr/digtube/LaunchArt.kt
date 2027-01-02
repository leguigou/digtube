package fr.digtube

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView

/** Image de marque affichée au démarrage à froid. */
internal class LaunchArt(a: MainActivity) : Ui(a) {
    // ---------- Écran de lancement (image de marque plein écran, au démarrage à froid)

    private var launchArt: View? = null
    private var launchShownAt = 0L

    /**
     * Après l’écran de démarrage du système (icône sur fond lavande), l’image de marque couvre l’appli avec un
     * léger zoom, jusqu’au premier affichage du fil (0,8 s au moins, 3 s au plus), puis s’efface en fondu.
     */
    fun showLaunchArt() {
        val root = a.findViewById<FrameLayout>(android.R.id.content) ?: return
        val art = ImageView(a).apply {
            setImageResource(R.drawable.launch_art)
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(0xFFF1E7FC.toInt())
            isClickable = true
            contentDescription = "DigTube"
            elevation = dp(30).toFloat()
        }
        root.addView(art, FrameLayout.LayoutParams(-1, -1))
        launchArt = art
        launchShownAt = SystemClock.uptimeMillis()
        LikeEffect.runFrames(3000, { t -> if (launchArt === art) { art.scaleX = 1f + .04f * t; art.scaleY = art.scaleX } })
        art.postDelayed({ hideLaunchArt() }, 3000)
    }

    fun hideLaunchArt() {
        val art = launchArt ?: return
        val wait = 800 - (SystemClock.uptimeMillis() - launchShownAt)
        if (wait > 0) { art.postDelayed({ hideLaunchArt() }, wait); return }
        launchArt = null
        val scale = art.scaleX
        LikeEffect.runFrames(if (LikeEffect.animate()) 320 else 1, { t ->
            art.alpha = 1f - t
            art.scaleX = scale + .06f * t; art.scaleY = art.scaleX
        }) { (art.parent as? ViewGroup)?.removeView(art) }
    }
}
