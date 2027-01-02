package fr.digtube

import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout

/** Connexion au compte YouTube et import des abonnements. */
internal class AccountPanel(a: MainActivity) : Ui(a) {
    lateinit var account: YouTubeAccount
    /** Prénom du compte Google connecté (nom de sa chaîne), pour saluer dans l’assistant. */
    val firstName: String?
        get() = if (::account.isInitialized) account.profile?.channels?.firstOrNull()?.name?.trim()
            ?.substringBefore(' ')?.takeIf { it.length in 2..20 } else null

    fun youtubeAccountPanel() {
        val panel = column().apply {
            background = rounded(card, 24)
            elevation = dp(2).toFloat()
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }
        val profile = account.profile
        val main = profile?.channels?.firstOrNull()
        // En-tête : bandeau aux quatre coins arrondis, avatar posé à cheval dessus (dessiné après le bandeau).
        val header = FrameLayout(a)
        header.addView(ImageView(a).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            val local = a.libraryScreen.profilePictures.banner
            if (local != null) setImageBitmap(local)
            else profile?.banner?.takeIf { it.isNotBlank() }?.let { a.imageLoader.loadImage(it, this) }
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(accent, accentEnd, (accentEnd and 0xFFFFFF) or 0x99000000.toInt())).apply { cornerRadius = dp(18).toFloat() }
        }, FrameLayout.LayoutParams(-1, dp(76)).apply { setMargins(dp(6), dp(6), dp(6), 0) })
        panel.addView(header, LinearLayout.LayoutParams(-1, dp(6 + 76 + 40)))
        val content = column().apply { setPadding(dp(18), 0, dp(18), dp(16)) }
        panel.addView(content)

        // Avatar à cheval sur le bandeau, cerclé de la couleur de la carte.
        val ring = FrameLayout(a).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(card) }
            setPadding(dp(4), dp(4), dp(4), dp(4))
            addView(a.libraryScreen.personalAvatar(main, 68, clickable = true), FrameLayout.LayoutParams(-1, -1))
        }
        ring.elevation = dp(3).toFloat()
        header.addView(ring, FrameLayout.LayoutParams(dp(80), dp(80), Gravity.START or Gravity.BOTTOM).apply { marginStart = dp(16) })

        header.addView(FrameLayout(a).apply {
            isEnabled = !account.loading || main != null
            contentDescription = "Modifier mon profil local"
            tooltipText = contentDescription
            isFocusable = true
            addView(FrameLayout(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(surface)
                    setStroke(dp(2), card)
                }
                elevation = dp(2).toFloat()
                addView(icon(Glyph.EDIT, textColor), FrameLayout.LayoutParams(dp(19), dp(19), Gravity.CENTER))
            }, FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER))
            setOnClickListener { a.libraryScreen.editProfilePictures() }
        }, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.END or Gravity.BOTTOM).apply {
            marginEnd = dp(12)
            bottomMargin = dp(12)
        })

        val name = when {
            profile != null -> profile.channels.joinToString(" · ", transform = Channel::name).ifBlank { "Compte YouTube" }
            else -> "Compte YouTube"
        }
        content.addView(label(name, 20, textColor, true).apply {
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(6), 0, 0)
        })
        val status = row().apply { setPadding(0, dp(4), 0, 0) }
        val (dot, statusText) = when {
            profile != null -> 0xFF22C55E.toInt() to "Connecté avec Google · lecture seule"
            account.loading -> 0xFFF5B400.toInt() to "Connexion à Google en cours…"
            else -> muted to "Non connecté · tes J’aime restent sur ce téléphone"
        }
        status.addView(View(a).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(dot) } },
            LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(8) })
        status.addView(label(statusText, 14, muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        content.addView(status)

        // Chiffres clés, tous stockés sur le téléphone.
        val stats = row().apply {
            background = rounded(surface, 18)
            setPadding(dp(4), dp(10), dp(4), dp(10))
        }
        listOf(
            library.liked().size to "J’aime",
            library.likedChannels().size to "Chaînes aimées",
            library.channels().size to "Suivies"
        ).forEachIndexed { index, (count, caption) ->
            if (index > 0) stats.addView(View(a).apply { setBackgroundColor(line) }, LinearLayout.LayoutParams(dp(1), dp(28)))
            val cell = column().apply { gravity = Gravity.CENTER_HORIZONTAL }
            cell.addView(gradientText(label("$count", 20, textColor, true)).apply {
                typeface = Typeface.create("sans-serif", Typeface.BOLD); gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, -2))
            cell.addView(label(caption, 12, muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(-1, -2))
            stats.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
        }
        content.addView(stats, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })

        val actions = row().apply { setPadding(0, dp(10), 0, 0) }
        if (profile == null) {
            actions.addView(button(if (account.loading) "Connexion…" else "Se connecter avec Google", true, Glyph.PLAY) {
                account.connect()
            }.apply { isEnabled = !account.loading }, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, dp(4), 0, dp(4)) })
            content.addView(actions)
            account.message?.let { content.addView(label(it, 14, muted).apply { setPadding(0, dp(6), 0, 0) }) }
            accountDetail(content)
        } else {
            actions.addView(button("Mes abonnements", true, Glyph.CHANNELS) { a.channelsScreen.channelsTab = ChannelsTab.YOUTUBE; a.show(Screen.CHANNELS) },
                LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, dp(4), dp(10), dp(4)) })
            // Déconnexion : bouton rond compact avec confirmation, pour ne pas casser la mise en page.
            actions.addView(FrameLayout(a).apply {
                background = RippleDrawable(ColorStateList.valueOf(0x263446a3),
                    GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(surface); setStroke(dp(1), line) }, null)
                contentDescription = "Se déconnecter"
                tooltipText = "Se déconnecter"
                isFocusable = true
                addView(icon(Glyph.LOGOUT, heart), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
                setOnClickListener {
                    confirmSheet(Glyph.LOGOUT, "Se déconnecter de YouTube ?",
                        "Tes J’aime, chaînes suivies et réglages restent sur ce téléphone.", "Se déconnecter") { account.disconnect() }
                }
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
            content.addView(actions)
        }
        a.body.addView(panel, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(1), dp(8), dp(1), dp(2)) })
        gap(a.body)
    }

    private fun accountDetail(parent: LinearLayout) {
        val detail = account.detail ?: return
        parent.addView(label("Détail technique", 13, muted, true).apply { setPadding(0, dp(8), 0, dp(2)) })
        parent.addView(label(detail, 12, textColor).apply {
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        })
        parent.addView(button("Copier le détail") {
            val clipboard = a.getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(ClipData.newPlainText("Détail connexion Google", detail))
            notice("Détail copié.")
        })
    }

    fun youtubeSubscriptions() {
        val profile = account.profile
        if (profile == null) {
            section(a.body, "Abonnements YouTube", "Connecte ton compte pour afficher tes abonnements.")
            a.body.addView(button("Compte YouTube") { a.show(Screen.LIBRARY) })
            gap(a.body)
            return
        }

        section(a.body, "Abonnements YouTube", null)
        val page = profile.subscriptions
        val followed = library.channels().map(Channel::id).toSet()
        page?.items.orEmpty().forEach { channel ->
            a.channelsScreen.channelRow(a.body, channel, if (channel.id in followed) null else "Abonné sur YouTube")
        }
        account.message?.let { a.body.addView(label(it, 14, muted)) }
        accountDetail(a.body)
        if (account.loading) {
            a.body.addView(funLoader(listOf("On récupère tes abonnements…", "On compte tes chaînes…"), compact = true))
        } else if (page == null) {
            a.body.addView(button("Réessayer") { account.moreSubscriptions() })
        } else if (page.next != null) {
            a.body.addView(button("Charger la suite") { account.moreSubscriptions() })
        } else if (page.items.isEmpty()) {
            a.body.addView(label("Aucun abonnement sur ce compte.", 14, muted))
        }
        gap(a.body)
    }
}
