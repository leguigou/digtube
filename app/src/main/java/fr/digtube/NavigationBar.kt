package fr.digtube

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.transition.ChangeBounds
import android.transition.Fade
import android.transition.TransitionManager
import android.transition.TransitionSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** Pièces d’un onglet de la barre capsule, gardées pour changer l’onglet actif sans rien reconstruire. */
private class CapsuleTab(val destination: Screen, val glyph: Glyph, val tab: LinearLayout, val icon: ImageView?,
                         val ring: FrameLayout?, val caption: TextView)

/** Barre de navigation : capsule en bas (téléphone) ou rail à gauche (tablette). */
internal class NavigationBar(a: MainActivity) : Ui(a) {
    /** Heure du toucher d’onglet en attente d’affichage (0 : aucun), pour mesurer « toucher → écran affiché ». */
    var tapStartedAt = 0L
    var currentRail: View? = null
    var capsuleBar: View? = null
    private var capsuleTabs: List<CapsuleTab> = emptyList()
    /** Compte dont l’avatar est dans la barre (null : icône) ; un autre compte reconstruit la barre. */
    private var capsuleAccount: String? = null
    private var capsuleAvatarRetry = 0L

    /** Onglet actuellement peint en capsule dégradée (null : barre pas encore peinte). */
    private var capsulePainted: Screen? = null

    /** Onglet touché dont la page n’est pas encore construite (un second toucher change seulement la cible). */
    private var pendingTab: Screen? = null

    /** Remplace la barre de navigation sans reconstruire la page (ex. avatar connu après la connexion). */
    fun refreshRail() {
        val old = currentRail ?: return
        val parent = old.parent as? LinearLayout ?: return
        val index = parent.indexOfChild(old)
        val params = old.layoutParams
        parent.removeViewAt(index)
        capsuleBar = null
        val next = navigation()
        parent.addView(next, index, params)
        currentRail = next
    }

    private fun navSelection(): Screen {
        val origin = when (a.screen) {
            Screen.WATCH, Screen.SHORT_PLAYER -> a.playback.watchBack
            else -> a.screen
        }
        val destination = if (origin == Screen.CHANNEL) a.channelsScreen.channelBack else origin
        return when (destination) {
            Screen.SETTINGS, Screen.STUDIO, Screen.CAPTURES, Screen.HISTORY, Screen.LOCAL_PLAYLISTS, Screen.LOCAL_PLAYLIST -> Screen.LIBRARY
            Screen.CHANNEL_GROUPS, Screen.CHANNEL_GROUP -> Screen.CHANNELS
            Screen.SEARCH -> Screen.HOME
            else -> destination
        }
    }

    /** Toucher d’un onglet : Shorts lance directement un Short en grand, les autres ouvrent leur page. */
    private fun openTab(destination: Screen) {
        if (a.screen == destination) return
        if (destination == Screen.SHORTS) a.shortsScreen.openShortsTab() else a.show(destination)
    }

    /**
     * Barre « capsule dynamique » (téléphone) : barre flottante arrondie, seul l’onglet actif montre son intitulé,
     * dans une capsule au dégradé de la marque (Vous compris).
     * La barre est construite une seule fois et réutilisée d’un écran à l’autre : l’avatar de l’onglet Vous n’est
     * plus rechargé (fini la lettre orange qui clignote avant la photo). Léger retour haptique au toucher.
     */
    private fun capsuleNavigation(): View {
        val me = a.accountPanel.account.profile?.channels?.firstOrNull()
        val existing = capsuleBar
        if (existing != null && capsuleAccount == me?.id) {
            (existing.parent as? ViewGroup)?.removeView(existing)
            updateCapsule()
            return existing
        }
        capsuleAccount = me?.id
        val tabs = listOf(Screen.HOME to Glyph.HOME, Screen.SHORTS to Glyph.SHORTS,
            Screen.CHANNELS to Glyph.CHANNELS, Screen.LIBRARY to Glyph.LIBRARY)
        val bar = row().apply {
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(card)
                cornerRadius = dp(PILL).toFloat()
                setStroke(dp(1), line)
            }
            elevation = dp(6).toFloat()
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        val parts = ArrayList<CapsuleTab>()
        for ((destination, glyph) in tabs) {
            val avatarTab = destination == Screen.LIBRARY && (me != null || a.libraryScreen.profilePictures.avatar != null)
            val tab = row().apply {
                gravity = Gravity.CENTER
                minimumHeight = dp(52)
                contentDescription = destination.title
                isFocusable = true
                setOnClickListener { tapTab(destination) }
            }
            var iconView: ImageView? = null
            var ring: FrameLayout? = null
            if (avatarTab) {
                ring = FrameLayout(a).apply {
                    setPadding(dp(2), dp(2), dp(2), dp(2))
                    addView(a.libraryScreen.personalAvatar(me, 28), FrameLayout.LayoutParams(-1, -1))
                }
                tab.addView(ring, LinearLayout.LayoutParams(dp(32), dp(32)))
            } else {
                val holder = FrameLayout(a)
                iconView = ImageView(a).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
                holder.addView(iconView, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
                tab.addView(holder, LinearLayout.LayoutParams(dp(26), dp(26)))
            }
            val caption = label(destination.title, 14, Color.WHITE, true).apply {
                maxLines = 1
                setPadding(dp(8), 0, dp(2), 0)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            tab.addView(caption)
            bar.addView(tab, LinearLayout.LayoutParams(0, dp(52), 1f).apply { if (tabs.first().first != destination) marginStart = dp(4) })
            parts += CapsuleTab(destination, glyph, tab, iconView, ring, caption)
        }
        val holder = column().apply {
            setPadding(dp(12), dp(6), dp(12), dp(10))
            clipToPadding = false
            addView(bar, LinearLayout.LayoutParams(-1, -2))
        }
        capsuleBar = holder
        capsuleTabs = parts
        capsulePainted = null
        updateCapsule()
        return holder
    }

    /**
     * La barre étant gardée, sa photo de profil ne se recharge plus en la reconstruisant : si elle manque encore
     * (adresse apprise depuis, ou première lecture ratée), on la reprend ici, au plus une fois par minute.
     */
    private fun refreshCapsuleAvatar(ring: FrameLayout) {
        if (a.libraryScreen.profilePictures.avatar != null) return
        val id = capsuleAccount ?: return
        val picture = ((ring.getChildAt(0) as? FrameLayout)?.getChildAt(1) as? ImageView) ?: return
        if (picture.drawable != null) return
        a.avatars.avatarUrls[id]?.let { a.imageLoader.loadImage(it, picture, ImageKind.AVATARS); return }
        val now = System.currentTimeMillis()
        if (now - capsuleAvatarRetry < 60_000) return
        capsuleAvatarRetry = now
        a.avatars.avatarTried.remove(id)
        a.avatars.avatarUrl(id) { url -> a.imageLoader.loadImage(url, picture, ImageKind.AVATARS) }
    }

    /**
     * Met l’onglet actif en capsule dégradée. Changement d’onglet : la capsule s’étire vers le nouvel onglet,
     * l’intitulé apparaît en fondu et l’icône fait un petit rebond.
     */
    private fun updateCapsule() {
        val selected = navSelection()
        val bar = (capsuleBar as? ViewGroup)?.getChildAt(0) as? ViewGroup
        val before = capsulePainted
        if (bar == null || before == null || before == selected || a.motion.motionOff()) { paintCapsule(selected); return }
        capsulePainted = selected
        bar.post { if (bar.isAttachedToWindow) moveCapsule(bar, navSelection()) else paintCapsule(navSelection()) }
    }

    /** La capsule s’étire vers l’onglet [selected], son intitulé apparaît en fondu, l’icône rebondit. */
    private fun moveCapsule(bar: ViewGroup, selected: Screen) {
        TransitionManager.beginDelayedTransition(bar,
            TransitionSet().addTransition(ChangeBounds())
                .addTransition(Fade()).setDuration(280)
                .setInterpolator(OvershootInterpolator(1f)))
        paintCapsule(selected)
        capsuleTabs.firstOrNull { it.destination == selected }?.let { part -> a.motion.pop(part.icon ?: part.ring ?: return@let) }
    }

    /**
     * Toucher d’un onglet : la capsule passe tout de suite sur l’onglet (retour immédiat), puis la page se construit
     * juste après l’affichage de cette image. Avant, rien ne bougeait tant que la page n’était pas prête.
     */
    private fun tapTab(destination: Screen) {
        if (a.screen == destination && pendingTab == null) return
        a.frame.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        val bar = (capsuleBar as? ViewGroup)?.getChildAt(0) as? ViewGroup
        if (bar == null || !bar.isAttachedToWindow) { openTab(destination); return }
        if (capsulePainted != destination) {
            if (a.motion.motionOff()) paintCapsule(destination) else moveCapsule(bar, destination)
        }
        val first = pendingTab == null
        if (first) tapStartedAt = SystemClock.uptimeMillis()
        pendingTab = destination
        if (!first) return
        // Image suivante dessinée (capsule déplacée), puis construction de la page.
        a.frame.postOnAnimation {
            a.frame.post {
                val target = pendingTab ?: return@post
                pendingTab = null
                // Retour sur l’onglet déjà affiché : rien à construire, pas de mesure en attente.
                if (target == a.screen) { tapStartedAt = 0L; return@post }
                if (!a.isDestroyed) openTab(target)
            }
        }
    }

    /** Peint la barre capsule : onglet actif en dégradé (intitulé, icône blanche, anneau blanc de l’avatar). */
    private fun paintCapsule(selected: Screen) {
        capsulePainted = selected
        capsuleTabs.forEach { part ->
            val active = part.destination == selected
            part.tab.isSelected = active
            part.tab.background = if (active) GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(fillStart, fillEnd))
                .apply { cornerRadius = dp(PILL).toFloat() } else ripple(Color.TRANSPARENT, PILL)
            part.icon?.setImageDrawable(GlyphDrawable(part.glyph, if (active) Color.WHITE else muted, dp(24)))
            part.ring?.let(::refreshCapsuleAvatar)
            part.ring?.background = if (active) GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) } else null
            part.caption.visibility = if (active) View.VISIBLE else View.GONE
            (part.tab.layoutParams as? LinearLayout.LayoutParams)?.let { it.weight = if (active) 2.3f else 1f; part.tab.layoutParams = it }
        }
    }

    fun navigation(): View {
        val compact = a.resources.configuration.screenWidthDp < 600
        if (compact) return capsuleNavigation()
        val nav = if (compact) row() else column()
        nav.setBackgroundColor(card)
        nav.setPadding(dp(4), dp(4), dp(4), dp(4))
        val tabs = listOf(Screen.HOME to Glyph.HOME, Screen.SHORTS to Glyph.SHORTS,
            Screen.CHANNELS to Glyph.CHANNELS, Screen.LIBRARY to Glyph.LIBRARY)
        val selected = navSelection()
        for ((destination, glyph) in tabs) {
            val active = selected == destination
            val ink = if (active) accent else muted
            val tab = column().apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(3), 0, dp(3))
                minimumHeight = dp(59)
                background = ripple(Color.TRANSPARENT, 12)
                contentDescription = destination.title
                isSelected = active
                isFocusable = true
                setOnClickListener { openTab(destination) }
            }
            val pill = FrameLayout(a).apply {
                if (active) background = rounded(accentSurface, 18)
                val me = if (destination == Screen.LIBRARY) a.accountPanel.account.profile?.channels?.firstOrNull() else null
                if (me != null || (destination == Screen.LIBRARY && a.libraryScreen.profilePictures.avatar != null)) {
                    addView(FrameLayout(context).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(Color.TRANSPARENT)
                            setStroke(dp(2), if (active) accent else Color.TRANSPARENT)
                        }
                        setPadding(dp(2), dp(2), dp(2), dp(2))
                        addView(a.libraryScreen.personalAvatar(me, 24), FrameLayout.LayoutParams(-1, -1))
                    }, FrameLayout.LayoutParams(dp(29), dp(29), Gravity.CENTER))
                } else addView(icon(glyph, ink), FrameLayout.LayoutParams(dp(23), dp(23), Gravity.CENTER))
            }
            tab.addView(pill, LinearLayout.LayoutParams(dp(55), dp(29)))
            tab.addView(label(destination.title, 12, ink, active).apply {
                gravity = Gravity.CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            nav.addView(tab, if (compact) LinearLayout.LayoutParams(0, -2, 1f) else LinearLayout.LayoutParams(-1, -2))
        }
        return if (compact) column().apply { addView(rule()); addView(nav) } else nav
    }
}
