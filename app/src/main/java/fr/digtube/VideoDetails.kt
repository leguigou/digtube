package fr.digtube

import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.Html
import android.text.SpannableStringBuilder
import android.text.TextPaint
import android.text.TextUtils
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.URLSpan
import android.text.util.Linkify
import android.view.Gravity
import android.view.View
import android.view.Window
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Informations d’une vidéo : description, commentaires, chapitres et partage. */
internal class VideoDetails(a: MainActivity) : Ui(a) {
    fun resolveVideo(video: Video, update: (Video) -> Unit) {
        if (video.channelId.isNotBlank() && video.title.isNotBlank() && video.channel.isNotBlank()) return
        val catalog = Catalog(library.apiKey)
        a.task({ catalog.details(video) }, reportError = false) { details ->
            if (details != null) {
                val resolved = details.copy(explicitShort = video.explicitShort)
                a.knownVideos.put(resolved.id, resolved)
                library.enrichLike(resolved)
                library.enrichWatch(resolved)
                a.libraryScreen.localPlaylists.enrich(resolved)
                update(resolved)
            }
        }
    }

    /** Hashtags de la description (#visual7…), dans leur ordre d’apparition. */
    fun hashtags(about: VideoAbout): List<String> {
        val plain = if (about.html) Html.fromHtml(about.description, Html.FROM_HTML_MODE_LEGACY).toString()
            else about.description
        return Regex("(?<![\\p{L}\\p{N}_&/])#[\\p{L}\\p{N}_]+").findAll(plain).map { it.value }.distinct().toList()
    }

    /**
     * Description complète, comme la feuille de YouTube : titre, chaîne, J’aime / vues / ancienneté, puis le texte
     * replié sur quelques lignes avec « Voir plus ». Liens actifs : horodatages (saut dans la vidéo en lecture directe),
     * hashtags (recherche dans DigTube), vidéos YouTube (ouvertes dans DigTube), autres sites (navigateur).
     */
    fun showDescription(video: Video) {
        val dialog = Dialog(a).apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }
        val sheet = column().apply {
            background = rounded(card, 24)
            setPadding(dp(18), dp(8), dp(18), dp(16))
        }
        sheet.addView(View(a).apply { background = rounded(muted, PILL); alpha = .5f },
            LinearLayout.LayoutParams(dp(40), dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(8) })
        val content = column()
        val scroll = ScrollView(a).apply { addView(content); isVerticalScrollBarEnabled = false }
        sheet.addView(scroll, LinearLayout.LayoutParams(-1, -2))
        val head = row().apply { gravity = Gravity.TOP }
        head.addView(label(video.label, 20, textColor, true).apply { setPadding(0, dp(6), dp(8), 0) }, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(iconButton(Glyph.CLOSE, "Fermer") { dialog.dismiss() })
        content.addView(head)
        // La chaîne n’apparaît qu’une fois, dans le bloc sous la description (avatar, nom, Vidéos / Voir la chaîne).
        // Sans identifiant de chaîne (pas de page à ouvrir), seul son nom est rappelé sous le titre.
        if (!YouTubeLinks.isChannelId(video.channelId) && video.channel.isNotBlank()) {
            content.addView(label(video.channel, 16, muted).apply { setPadding(0, dp(8), 0, 0) })
        }
        val stats = row().apply { setPadding(0, dp(14), 0, dp(14)) }
        content.addView(stats)
        val box = column().apply {
            background = rounded(surface, 18)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        content.addView(box, LinearLayout.LayoutParams(-1, -2))
        val extra = column()
        content.addView(extra)
        val status = label("Chargement de la description…", 14, muted)
        box.addView(status)

        fun stat(value: String, caption: String) = column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            addView(label(value, 20, textColor, true))
            addView(label(caption, 13, muted))
        }
        // Bloc chaîne sous la description : avatar, nom, puis Vidéos / Voir la chaîne.
        fun channelBlock() {
            extra.removeAllViews()
            if (!YouTubeLinks.isChannelId(video.channelId)) return
            val channel = Channel(video.channelId, video.channel.ifBlank { "YouTube" })
            val owner = row().apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(18), 0, dp(10))
                background = ripple(Color.TRANSPARENT, 12)
                isFocusable = true
                setOnClickListener { dialog.dismiss(); a.channelsScreen.openChannel(channel) }
            }
            owner.addView(a.avatars.avatar(channel.id, channel.name, 48, clickable = false), LinearLayout.LayoutParams(dp(48), dp(48)))
            owner.addView(label(channel.name, 18, textColor, true).apply { setPadding(dp(14), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
            extra.addView(owner)
            val links = row()
            links.addView(button("Vidéos", glyph = Glyph.PLAY) { dialog.dismiss(); a.channelsScreen.openChannel(channel, tab = 1) })
            links.addView(button("Voir la chaîne", glyph = Glyph.CHANNELS) { dialog.dismiss(); a.channelsScreen.openChannel(channel) },
                LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
            extra.addView(links)
        }
        fun fill(about: VideoAbout?) {
            stats.removeAllViews()
            channelBlock()
            val likes = about?.likes?.takeIf { it >= 0 }
            val views = about?.views?.takeIf { it >= 0 } ?: video.views
            val published = about?.uploadedAt ?: video.publishedInstant?.toEpochMilli()
            val items = buildList {
                likes?.let { add(stat(a.shortPlayer.compactCount(it), "J’aime")) }
                views?.let { add(stat(a.shortPlayer.compactCount(it), "Vues")) }
                published?.let { at ->
                    val hours = (System.currentTimeMillis() - at).coerceAtLeast(0) / 3_600_000
                    val date = Date(at)
                    // Moins d’un jour : « 4 h depuis la publication » ; sinon la date, l’année en dessous (« 13 déc. » / « 2026 »).
                    add(if (hours < 24) stat("${maxOf(hours, 1)} h", "depuis la publication")
                        else stat(SimpleDateFormat("d MMM", Locale.FRENCH).format(date),
                            SimpleDateFormat("yyyy", Locale.FRENCH).format(date)))
                }
            }
            items.forEach { stats.addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
            stats.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
            box.removeAllViews()
            val raw = about?.description?.takeIf { it.isNotBlank() } ?: video.description
            if (raw.isBlank()) {
                box.addView(label(if (about == null) "Description indisponible pour le moment." else "Aucune description.", 14, muted))
                return
            }
            val text = descriptionText(raw, about?.html == true && about.description.isNotBlank(), video) { dialog.dismiss() }
            val body = label("", 16, textColor).apply {
                setText(text)
                setLineSpacing(0f, 1.15f)
                movementMethod = LinkMovementMethod.getInstance()
                setLinkTextColor(accent)
                maxLines = 6
                ellipsize = TextUtils.TruncateAt.END
            }
            // « …afficher plus » posé sur la fin du texte replié (comme YouTube) ; « Réduire » une fois déplié.
            val holder = FrameLayout(a)
            holder.addView(body, FrameLayout.LayoutParams(-1, -2))
            val more = label("…afficher plus", 16, textColor, true).apply {
                setPadding(dp(18), 0, 0, 0)
                background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(surface and 0x00FFFFFF, surface, surface))
                visibility = View.GONE
            }
            holder.addView(more, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END))
            box.addView(holder)
            val less = label("Réduire", 16, textColor, true).apply { setPadding(0, dp(10), 0, 0); visibility = View.GONE }
            box.addView(less)
            if (library.ai.ready) a.aiPanel.descriptionTools(box, text.toString(), about?.chapters.orEmpty())
            fun expand(open: Boolean) {
                body.maxLines = if (open) Int.MAX_VALUE else 6
                more.visibility = if (open) View.GONE else View.VISIBLE
                less.visibility = if (open) View.VISIBLE else View.GONE
            }
            more.setOnClickListener { expand(true) }
            less.setOnClickListener { expand(false) }
            body.post {
                val layout = body.layout ?: return@post
                if (layout.lineCount == 0 || layout.getEllipsisCount(layout.lineCount - 1) == 0) return@post
                more.visibility = View.VISIBLE
                // Toucher le texte replié le déplie aussi.
                val unfold = View.OnClickListener { if (body.maxLines != Int.MAX_VALUE) expand(true) }
                box.setOnClickListener(unfold)
                body.setOnClickListener(unfold)
            }
        }
        val known = Extraction.about(video.id)
        if (known != null) fill(known) else {
            fill(null)
            box.removeAllViews(); box.addView(status)
            a.netPool.execute {
                val about = Extraction.loadAbout(video.id)
                a.runOnUiThread { if (dialog.isShowing && !a.isDestroyed) fill(about) }
            }
        }
        dialog.setContentView(sheet)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(-1, -2)
            setGravity(Gravity.BOTTOM)
        }
        a.motion.sheetMotion(dialog, sheet)
        // La feuille ne dépasse pas 80 % de l’écran ; le texte défile à l’intérieur.
        scroll.layoutParams = LinearLayout.LayoutParams(-1, -2)
        scroll.viewTreeObserver.addOnGlobalLayoutListener {
            val limit = (a.resources.displayMetrics.heightPixels * .8f).toInt()
            if (scroll.height > limit) scroll.layoutParams = LinearLayout.LayoutParams(-1, limit)
        }
        dialog.show()
    }

    /** Texte de la description avec des liens qui restent dans DigTube quand c’est possible. */
    private fun descriptionText(raw: String, html: Boolean, video: Video, close: () -> Unit): CharSequence {
        val text = SpannableStringBuilder(
            if (html) Html.fromHtml(raw, Html.FROM_HTML_MODE_LEGACY).trimEnd() else raw.trim())
        if (!html) Linkify.addLinks(text, Linkify.WEB_URLS)
        // Hashtags en texte simple : liens vers la recherche.
        Regex("(?<![\\p{L}\\p{N}_&/])#[\\p{L}\\p{N}_]+").findAll(text).forEach { match ->
            if (text.getSpans(match.range.first, match.range.last + 1, URLSpan::class.java).isEmpty()) {
                text.setSpan(URLSpan("digtube-tag:" + match.value), match.range.first, match.range.last + 1, 0)
            }
        }
        text.getSpans(0, text.length, URLSpan::class.java).forEach { span ->
            val url = span.url
            val start = text.getSpanStart(span)
            val end = text.getSpanEnd(span)
            val flags = text.getSpanFlags(span)
            text.removeSpan(span)
            text.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) = openDescriptionLink(url, text.substring(start, end), video, close)
                override fun updateDrawState(ds: TextPaint) {
                    ds.color = accent
                    ds.isUnderlineText = false
                }
            }, start, end, flags)
        }
        return text
    }

    private fun openDescriptionLink(url: String, shown: String, video: Video, close: () -> Unit) {
        val uri = Uri.parse(url)
        val tag = when {
            url.startsWith("digtube-tag:") -> url.removePrefix("digtube-tag:")
            uri.path?.startsWith("/hashtag/") == true -> "#" + uri.lastPathSegment.orEmpty()
            shown.startsWith("#") -> shown
            else -> null
        }
        if (tag != null) { close(); a.searchScreen.find(tag, false, false); return }
        val target = YouTubeLinks.video(url, bare = false)
        val seconds = uri.getQueryParameter("t")?.removeSuffix("s")?.toDoubleOrNull()
        if (target != null && target.id == video.id && seconds != null) {
            // Horodatage de la description : saut dans la vidéo en cours (lecture directe).
            val player = a.playback.direct
            if (player != null && a.screen == Screen.WATCH) { close(); player.seekTo(seconds); player.play(); return }
        }
        if (target != null) {
            close()
            // Depuis le lecteur, le retour garde l’écran d’origine (pas un lecteur vide).
            a.playback.watch(target, if (a.screen == Screen.WATCH || a.screen == Screen.SHORT_PLAYER) a.playback.watchBack else a.screen)
            return
        }
        a.openExternal(uri)
    }

    private fun commentsDisabled(error: Throwable) =
        (error as? GoogleHttpFailure)?.reason == "commentsDisabled" || error is Extraction.CommentsDisabled

    fun showPostComments(post: Post) {
        val catalog = Catalog("")
        commentsSheet<PostCursor>("ce post") { next -> catalog.postComments(post.id, next) }
    }

    /**
     * Feuille des commentaires (Shorts et vidéos). Avec une clé : API officielle YouTube Data. Sans clé (ou si l’API
     * échoue) : lecture de youtube.com par NewPipeExtractor, non officielle, sans quota.
     */
    fun showComments(video: Video) {
        var official = library.apiKey.isNotBlank()
        val catalog = Catalog(library.apiKey)
        val kind = if (video.explicitShort) "ce Short" else "cette vidéo"

        fun fetch(next: Any?): Pair<List<PublicComment>, Any?> =
            if (official) catalog.publicComments(video.id, next as? String).let { it.items to it.next }
            else Extraction.comments(video.id, next)

        commentsSheet<Any>(kind, { a.openExternal(videoUri(video)) }) { next ->
            try {
                fetch(next)
            } catch (error: Exception) {
                if (!official || next != null || commentsDisabled(error)) throw error
                official = false
                fetch(null)
            }
        }
    }

    private fun <T : Any> commentsSheet(
        kind: String,
        external: (() -> Unit)? = null,
        fetch: (T?) -> Pair<List<PublicComment>, T?>
    ) {
        val dialog = Dialog(a).apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }
        val sheet = column().apply {
            background = rounded(card, 24)
            setPadding(dp(18), dp(10), dp(18), dp(14))
        }
        val head = row()
        head.addView(label("Commentaires", 20, textColor, true), LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(iconButton(Glyph.CLOSE, "Fermer") { dialog.dismiss() })
        sheet.addView(head)
        val status = label("", 14, muted).apply { setPadding(0, dp(6), 0, dp(8)) }
        sheet.addView(status)
        val list = column()
        val scroll = ScrollView(a).apply {
            visibility = View.GONE
            addView(list)
        }
        sheet.addView(scroll, LinearLayout.LayoutParams(-1, (a.frame.height * .55f).toInt()))
        val more = button("Charger la suite") {}.apply { visibility = View.GONE }
        sheet.addView(more)
        fun load(next: T?) {
            status.text = "Chargement des commentaires…"
            status.visibility = View.VISIBLE
            more.visibility = View.GONE
            a.worker.execute {
                val result = runCatching { fetch(next) }
                a.runOnUiThread {
                    if (!dialog.isShowing || a.isDestroyed) return@runOnUiThread
                    result.onSuccess { (items, cursor) ->
                        items.forEach { comment ->
                            val entry = column().apply { setPadding(0, dp(10), 0, dp(10)) }
                            val top = row()
                            if (comment.author.isNotBlank()) top.addView(label(comment.author, 14, textColor, true).apply {
                                maxLines = 1
                                ellipsize = TextUtils.TruncateAt.END
                            }, LinearLayout.LayoutParams(0, -2, 1f))
                            if (comment.date.isNotBlank()) top.addView(label(comment.date, 12, muted).apply { setPadding(dp(8), 0, 0, 0) })
                            entry.addView(top)
                            entry.addView(label(comment.text, 16, textColor).apply { setPadding(0, dp(3), 0, 0) })
                            val extras = listOfNotNull(comment.likes?.let { "♥ ${a.shortPlayer.compactCount(it)}" },
                                comment.replies.takeIf { it > 0 }?.let { countLabel(it.toLong(), "réponse", "réponses") })
                            if (extras.isNotEmpty()) entry.addView(label(extras.joinToString("   "), 12, muted).apply { setPadding(0, dp(4), 0, 0) })
                            list.addView(entry)
                            list.addView(rule())
                        }
                        val hasComments = list.childCount > 0
                        scroll.visibility = if (hasComments) View.VISIBLE else View.GONE
                        status.visibility = if (hasComments || cursor != null) View.GONE else View.VISIBLE
                        status.text = "Aucun commentaire public."
                        if (cursor != null && cursor != next) {
                            more.text = "Charger la suite"
                            more.visibility = View.VISIBLE
                            more.setOnClickListener { load(cursor) }
                        }
                    }.onFailure { error ->
                        val off = commentsDisabled(error)
                        status.text = if (off) "Les commentaires sont désactivés pour $kind."
                            else "Impossible de charger les commentaires. Vérifie la connexion ou réessaie plus tard."
                        if (!off) {
                            more.text = "Réessayer"
                            more.visibility = View.VISIBLE
                            more.setOnClickListener { load(next) }
                        }
                    }
                }
            }
        }
        dialog.setOnShowListener { load(null) }
        if (external != null) sheet.addView(button("Ouvrir sur YouTube", glyph = Glyph.EXTERNAL) { external() })
        dialog.setContentView(sheet)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(-1, -2)
            setGravity(Gravity.BOTTOM)
        }
        a.motion.sheetMotion(dialog, sheet)
        dialog.show()
    }

    fun comments(parent: LinearLayout, video: Video) {
        val box = column().apply {
            background = ripple(surface, 12)
            isFocusable = true
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setOnClickListener { showComments(video) }
        }
        box.addView(label("Commentaires", 16, textColor, true))
        val preview = label("Toucher pour lire les commentaires", 14, muted).apply {
            setPadding(0, dp(4), 0, 0)
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
        }
        box.addView(preview)
        parent.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        val key = library.apiKey
        a.task({
            (if (key.isNotBlank()) runCatching { Catalog(key).commentPreview(video.id) }.getOrNull() else null)
                ?: Extraction.comments(video.id).first.firstOrNull()
        }, reportError = false) { comment ->
            if (comment != null) preview.text = listOf(comment.author, comment.text)
                .filter(String::isNotBlank).joinToString(" · ")
        }
    }

    fun videoUri(video: Video): Uri = Uri.parse(
        if (video.explicitShort) "https://www.youtube.com/shorts/${video.id}"
        else "https://www.youtube.com/watch?v=${video.id}"
    )

    fun share(video: Video) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, videoUri(video).toString())
        }
        a.startActivity(Intent.createChooser(intent, null))
    }

    fun likeLabel(id: String) = if (library.isLiked(id)) "Retirer des J’aime" else "J’aime"

    fun shareText(text: String) {
        a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }, null))
    }

    /**
     * Fenêtre « Chapitres » : miniature (si YouTube en fournit), début et titre de chaque chapitre. Le chapitre en
     * cours ([position], en secondes, si connue) est surligné et visible à l’ouverture. Toucher un chapitre y saute.
     */
    fun showChapters(chapters: List<Chapter>, position: Double?, onPick: (Chapter) -> Unit) {
        if (chapters.isEmpty()) return
        val dialog = Dialog(a)
        val shell = column().apply { setPadding(dp(8), 0, dp(8), dp(12)) }
        val sheet = column().apply {
            background = rounded(card, 24)
            setPadding(dp(12), dp(12), dp(12), dp(8))
            elevation = dp(6).toFloat()
        }
        sheet.addView(sheetHead("Chapitres · ${chapters.size}", dialog), LinearLayout.LayoutParams(-1, -2))
        val current = position?.let { Chapters.indexAt(chapters, it) }
        val thumbnails = chapters.any { !it.thumbnail.isNullOrBlank() || it.frame != null }
        val list = column()
        var currentRow: View? = null
        chapters.forEachIndexed { index, chapter ->
            val active = index == current
            val item = row().apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(56)
                background = ripple(if (active) surface else Color.TRANSPARENT, 12)
                setPadding(dp(8), dp(6), dp(12), dp(6))
                isFocusable = true
                contentDescription = "${chapter.title}, à ${Chapters.clock(chapter.start)}${if (active) ", en cours" else ""}"
                setOnClickListener { dialog.dismiss(); onPick(chapter) }
            }
            if (thumbnails) {
                val frameView = FrameLayout(a).apply {
                    background = rounded(surface, 12)
                    clipToOutline = true
                }
                val picture = chapter.frame?.let { a.imageLoader.frameImage(it, chapter.thumbnail) }
                    ?: chapter.thumbnail?.takeIf { it.isNotBlank() }?.let { a.imageLoader.image(it) }
                picture?.let { frameView.addView(it, FrameLayout.LayoutParams(-1, -1)) }
                item.addView(frameView, LinearLayout.LayoutParams(dp(112), dp(63)).apply { marginEnd = dp(12) })
            } else {
                item.addView(icon(if (active) Glyph.PLAY else Glyph.LIST, if (active) accent else muted),
                    LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginStart = dp(4); marginEnd = dp(14) })
            }
            val text = column()
            text.addView(label(chapter.title, 16, textColor, active).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
            text.addView(label(Chapters.clock(chapter.start) + if (active) " · en cours" else "", 13, accent, true)
                .apply { setPadding(0, dp(2), 0, 0) })
            item.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
            list.addView(item, LinearLayout.LayoutParams(-1, -2))
            if (active) currentRow = item
        }
        val scroll = ScrollView(a).apply { addView(list) }
        val rowHeight = dp(if (thumbnails) 76 else 58)
        sheet.addView(scroll, LinearLayout.LayoutParams(-1, minOf(rowHeight * chapters.size, (a.frame.height * .63f).toInt())))
        shell.addView(sheet)
        dialog.setContentView(shell)
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(-1, -2)
            setGravity(Gravity.BOTTOM)
        }
        // Le chapitre en cours visible à l’ouverture (un peu de la ligne précédente au-dessus).
        currentRow?.let { target -> scroll.post { scroll.scrollTo(0, maxOf(0, target.top - dp(24))) } }
        a.motion.sheetMotion(dialog, shell)
    }
}
