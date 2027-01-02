package fr.digtube

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.PI

/** Connexion internet perdue : fenêtre « Réessayer » et reprise automatique. */
internal class Offline(a: MainActivity) : Ui(a) {
    // ---------- Connexion internet perdue : fenêtre au centre avec « Réessayer »

    val connection by lazy { ConnectionWatch(a) { online -> if (online) connectionBack() else connectionLost() } }
    private var offlineSheet: View? = null

    private fun connectionLost() {
        if (a.isDestroyed || a.isInPictureInPictureMode || offlineSheet != null) return
        val root = a.findViewById<FrameLayout>(android.R.id.content) ?: return
        val shade = FrameLayout(a).apply {
            setBackgroundColor(0x99000000.toInt())
            isClickable = true // bloque les touchers derrière
            elevation = dp(20).toFloat()
        }
        val box = column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            background = rounded(card, 24)
            setPadding(dp(24), dp(26), dp(24), dp(20))
            elevation = dp(12).toFloat()
        }
        box.addView(FrameLayout(a).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(accentSurface) }
            addView(icon(Glyph.REFRESH, accent), FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER))
        }, LinearLayout.LayoutParams(dp(60), dp(60)))
        box.addView(label("Connexion internet interrompue", 18, textColor, true).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(14), 0, dp(6))
        })
        val detail = label("Vérifie le Wi-Fi ou les données mobiles. Ce qui est déjà chargé reste disponible.", 14, muted).apply {
            gravity = Gravity.CENTER
        }
        box.addView(detail)
        lateinit var retry: Button
        retry = button("Réessayer", primary = true, glyph = Glyph.REFRESH) {
            retry.isEnabled = false
            retry.text = "Vérification…"
            a.frame.postDelayed({
                if (connection.isOnline()) connectionBack()
                else {
                    retry.isEnabled = true
                    retry.text = "Réessayer"
                    detail.text = "Toujours pas de connexion. Réessaie dans un instant."
                    LikeEffect.runFrames(360, { t -> box.translationX = dp(8) * kotlin.math.sin(t * 6 * PI).toFloat() * (1 - t) })
                }
            }, 700)
        }
        box.addView(retry, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(18) })
        box.addView(label("Continuer hors ligne", 14, muted, true).apply {
            setPadding(dp(12), dp(12), dp(12), dp(4))
            isFocusable = true
            setOnClickListener { dismissOffline() }
        })
        shade.addView(box, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply { setMargins(dp(28), 0, dp(28), 0) })
        root.addView(shade, FrameLayout.LayoutParams(-1, -1))
        offlineSheet = shade
        shade.alpha = 0f
        LikeEffect.runFrames(220, { t -> shade.alpha = t; box.scaleX = .92f + .08f * t; box.scaleY = .92f + .08f * t })
    }

    private fun dismissOffline() {
        val sheet = offlineSheet ?: return
        offlineSheet = null
        LikeEffect.runFrames(180, { t -> sheet.alpha = 1f - t }) { (sheet.parent as? ViewGroup)?.removeView(sheet) }
    }

    /** La connexion est revenue : la fenêtre se ferme et l’écran courant se recharge s’il n’avait rien pu afficher. */
    private fun connectionBack() {
        val wasShown = offlineSheet != null
        dismissOffline()
        if (!wasShown || a.isDestroyed) return
        notice("Connexion rétablie.", short = true)
        when (a.screen) {
            Screen.HOME -> if (a.feedLoader.feedCache.isNullOrEmpty()) a.show(Screen.HOME)
            Screen.SHORTS, Screen.CHANNELS, Screen.CHANNEL, Screen.SEARCH -> a.show(a.screen, a.pageScroll.readingOrigin?.scrollY ?: 0)
            else -> Unit
        }
    }
}
