package fr.digtube

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout

private const val SPONSOR_PILL = "digtube_sponsor_pill"
internal const val PAID_BADGE = "digtube_paid_badge"

/** Lecteur direct : passages sponsorisés sautés et mention « promotion rémunérée ». */
internal class SponsorSkips(a: MainActivity) : Ui(a) {
    /**
     * SponsorBlock dans le lecteur direct : une fois la durée connue, et seulement pour les vidéos assez longues
     * (réglage, 15 min par défaut), les passages sponsorisés sont demandés puis sautés quand la lecture y entre.
     * Une pastille « Revenir » permet de revoir le passage ; un saut volontaire dans un passage est respecté.
     */
    fun sponsorBlock(player: DirectPlayer, video: Video) {
        if (!library.sponsorBlock || video.explicitShort || !YouTubeLinks.isVideoId(video.id)) return
        var segments: List<SkipSegment>? = null
        var requested = false
        var previous = -10.0
        var startedAt = 0.0
        var waits = 0
        val ignored = HashSet<SkipSegment>()
        val check = object : Runnable {
            override fun run() {
                if (a.playback.direct !== player) return
                val duration = player.duration
                // Direct (durée inconnue) : on abandonne au bout d’une minute au lieu de tourner toute la lecture.
                if (!requested && duration <= 0 && ++waits > 240) return
                if (!requested && duration > 0) {
                    requested = true
                    startedAt = player.position
                    if (duration < library.sponsorMinMinutes * 60.0) return
                    a.netPool.execute {
                        val found = runCatching { SponsorBlock.fetch(video.id) }.getOrDefault(emptyList())
                        a.runOnUiThread {
                            if (a.isDestroyed || a.playback.direct !== player) return@runOnUiThread
                            val usable = SponsorBlock.usable(found, duration)
                            segments = usable
                            // Réponse lente : un passage commencé depuis le début de la lecture reste à sauter.
                            previous = minOf(previous, startedAt)
                            a.playback.directControls?.skipSegments = usable
                        }
                    }
                }
                val list = segments
                if (list != null && list.isEmpty()) return
                val position = player.position
                if (list != null && player.wantsToPlay) {
                    SponsorBlock.toSkip(list, previous, position, ignored)?.let { segment ->
                        player.seekTo(segment.end)
                        previous = segment.end
                        sponsorSkipped(player, segment, ignored)
                        a.frame.postDelayed(this, 250)
                        return
                    }
                }
                previous = position
                a.frame.postDelayed(this, 250)
            }
        }
        a.frame.post(check)
    }

    /** Lecteur direct : la mention de promotion rémunérée s’affiche au début, comme sur YouTube (lue avec la vidéo). */
    fun showPaidPromotion(player: DirectPlayer, video: Video) {
        val check = object : Runnable {
            var tries = 0
            override fun run() {
                if (a.playback.direct !== player) return
                if (player.duration <= 0) { if (++tries < 60) a.frame.postDelayed(this, 250); return }
                val overlay = PaidPromotions.get(video.id) ?: return
                if (player.position < 15) paidBadge(player.view, overlay, small = false)
            }
        }
        a.frame.post(check)
    }

    /** Bandeau « Inclut une promotion rémunérée » en haut à gauche, retiré en fondu après la durée indiquée par YouTube. */
    fun paidBadge(host: FrameLayout, overlay: PaidOverlay, small: Boolean) {
        host.findViewWithTag<View>(PAID_BADGE)?.let(host::removeView)
        val badge = row().apply {
            tag = PAID_BADGE
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply { setColor(0xCC0B0C12.toInt()); cornerRadius = dp(12).toFloat() }
            setPadding(dp(if (small) 8 else 10), dp(if (small) 4 else 6), dp(if (small) 10 else 12), dp(if (small) 4 else 6))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = overlay.text
            // Liseré au dégradé de la marque, à la place du trait bleu de YouTube.
            addView(View(context).apply {
                background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(accent, accentEnd)).apply {
                    cornerRadius = dp(PILL).toFloat()
                }
            }, LinearLayout.LayoutParams(dp(3), dp(if (small) 14 else 18)).apply { marginEnd = dp(8) })
            addView(label(overlay.text, if (small) 12 else 14, Color.WHITE, true).apply { maxLines = 1 })
        }
        host.addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
            val margin = dp(if (small) 8 else 12)
            setMargins(margin, margin, margin, 0)
        })
        badge.alpha = 0f
        badge.animate().alpha(1f).setDuration(180).start()
        badge.postDelayed({
            badge.animate().alpha(0f).setDuration(300).withEndAction { (badge.parent as? ViewGroup)?.removeView(badge) }.start()
        }, overlay.durationMs)
    }

    private fun sponsorSkipped(player: DirectPlayer, segment: SkipSegment, ignored: MutableSet<SkipSegment>) {
        val host = player.view
        host.findViewWithTag<View>(SPONSOR_PILL)?.let(host::removeView)
        val seconds = (segment.end - segment.start).toLong()
        val pill = label("Sponsor passé (${a.videoCards.durationLabel(seconds)}) · Revenir", 13, Color.WHITE, true).apply {
            tag = SPONSOR_PILL
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(fillStart, fillEnd)).apply {
                cornerRadius = dp(18).toFloat()
            }
            setPadding(dp(14), dp(8), dp(14), dp(8))
            elevation = dp(4).toFloat()
            isFocusable = true
            contentDescription = "Passage sponsorisé passé. Revenir au passage"
            setOnClickListener {
                ignored += segment
                player.seekTo(segment.start)
                host.removeView(this)
            }
        }
        host.addView(pill, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
            setMargins(dp(12), 0, 0, dp(52))
        })
        pill.postDelayed({
            pill.animate().alpha(0f).setDuration(250).withEndAction { (pill.parent as? ViewGroup)?.removeView(pill) }.start()
        }, 5_000)
    }
}
