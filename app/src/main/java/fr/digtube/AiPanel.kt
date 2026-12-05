package fr.digtube

import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.TextUtils
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.Window
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.ByteArrayOutputStream

/**
 * Grande fenêtre de l’assistant IA : analyse les goûts, propose des chaînes et des recherches,
 * puis vérifie chaque proposition sur YouTube avant de l’afficher.
 */
internal class AiPanel(private val a: MainActivity) {
    companion object { const val PICK_IMAGE = 64 }

    private var dialog: Dialog? = null
    private var request = ""
    private var image: String? = null
    private var preview: Bitmap? = null
    private var busy = false
    private var step = ""
    private var error: Pair<String, String?>? = null
    private var advice: AiAdvice? = null
    private var channels: List<Pair<ChannelProfile, String>> = emptyList()
    private var missing: List<AiChannelIdea> = emptyList()
    private val videos = HashMap<String, List<Video>>()
    private var showSent = false
    private var content: LinearLayout? = null

    fun open() {
        val window = Dialog(a).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setOnDismissListener { if (dialog === this) { dialog = null; content = null } }
        }
        dialog = window
        val card = FrameLayout(a).apply {
            background = a.rounded(a.card, 28)
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }
        val page = a.column()
        val scroll = ScrollView(a).apply { addView(page) }
        card.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        content = page
        window.setContentView(card)
        window.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val metrics = a.resources.displayMetrics
            setLayout((metrics.widthPixels * .94f).toInt(), (metrics.heightPixels * .88f).toInt())
            setDimAmount(.6f)
        }
        render()
        window.show()
    }

    fun receiveImage(uri: Uri) {
        Thread {
            val result = runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                a.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1024) sample *= 2
                val raw = a.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
                } ?: error("Image illisible")
                val scale = minOf(1f, 1024f / maxOf(raw.width, raw.height))
                val bitmap = if (scale < 1f) Bitmap.createScaledBitmap(raw, (raw.width * scale).toInt(), (raw.height * scale).toInt(), true) else raw
                val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 82, it) }.toByteArray()
                bitmap to "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
            }
            a.runOnUiThread {
                result.onSuccess { (bitmap, data) -> preview = bitmap; image = data }
                    .onFailure { a.notice("Impossible de lire cette image.") }
                render()
            }
        }.start()
    }

    private fun render() {
        val page = content ?: return
        page.removeAllViews()
        val config = a.library.ai
        page.setPadding(a.dp(18), a.dp(16), a.dp(18), a.dp(20))

        // En-tête : pastille dégradée, titre, fournisseur, fermeture.
        val head = a.row()
        head.addView(FrameLayout(a).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(a.accent, a.accentEnd)).apply { shape = GradientDrawable.OVAL }
            addView(a.icon(Glyph.SPARK, Color.WHITE), FrameLayout.LayoutParams(a.dp(22), a.dp(22), Gravity.CENTER))
        }, LinearLayout.LayoutParams(a.dp(44), a.dp(44)))
        val titles = a.column().apply { setPadding(a.dp(12), 0, a.dp(4), 0) }
        titles.addView(a.gradientText(a.label("Assistant IA", 21, a.textColor, true)).apply { typeface = Typeface.create("sans-serif", Typeface.BOLD) })
        titles.addView(a.label(if (config.ready) "${config.providerName} · ${config.model}" else "Non configuré", 12, a.muted).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        head.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(a.iconButton(Glyph.SETTINGS, "Réglages de l’assistant", a.muted) {
            dialog?.dismiss(); a.openSettings(MainActivity.SettingsPage.AI)
        })
        head.addView(a.iconButton(Glyph.CLOSE, "Fermer") { dialog?.dismiss() })
        page.addView(head)

        if (!config.ready) {
            page.addView(a.label("Branche l’IA de ton choix (DeepSeek, OpenAI, Mistral, Gemini, LM Studio sur ton PC…) pour " +
                "analyser tes goûts et te recommander des chaînes et des vidéos. Les suggestions sont vérifiées sur YouTube.", 14, a.muted)
                .apply { setPadding(a.dp(2), a.dp(14), a.dp(2), a.dp(10)) })
            page.addView(a.button("Configurer l’assistant", true, Glyph.SETTINGS) {
                dialog?.dismiss(); a.openSettings(MainActivity.SettingsPage.AI)
            }, LinearLayout.LayoutParams(-1, -2))
            return
        }

        // Demande libre et image facultative.
        var sentPreview: TextView? = null
        val field: EditText = a.input("Ta demande (facultatif) : ex. des chaînes comme Micode en plus court", request).apply {
            setSingleLine(false)
            maxLines = 4
            minLines = 2
            gravity = Gravity.TOP or Gravity.START
            textSize = 15f
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable?) {
                    request = s?.toString().orEmpty()
                    sentPreview?.text = dataPreview(config)
                }
            })
        }
        page.addView(field, LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(14) })
        if (config.vision) {
            val attach = a.row().apply { setPadding(0, a.dp(4), 0, 0) }
            val picture = preview
            if (picture != null) {
                attach.addView(FrameLayout(a).apply {
                    background = a.rounded(a.surface, 14)
                    outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
                    clipToOutline = true
                    addView(ImageView(a).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setImageBitmap(picture) }, FrameLayout.LayoutParams(-1, -1))
                }, LinearLayout.LayoutParams(a.dp(64), a.dp(64)))
                attach.addView(a.label("Image jointe", 13, a.muted).apply { setPadding(a.dp(12), 0, a.dp(4), 0) },
                    LinearLayout.LayoutParams(0, -2, 1f))
                attach.addView(a.iconButton(Glyph.CLOSE, "Retirer l’image", a.muted) { image = null; preview = null; render() })
            } else {
                attach.addView(a.button("Joindre une image", glyph = Glyph.UPLOAD) { pickImage() }, LinearLayout.LayoutParams(-1, -2))
            }
            page.addView(attach)
        }
        page.addView(a.button(if (busy) step.ifBlank { "Analyse en cours…" } else if (advice == null) "Chercher des recommandations" else "Relancer l’analyse",
            true, Glyph.SPARK) { analyse() }.apply { isEnabled = !busy }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(6) })

        // Transparence : ce qui part chez le fournisseur.
        val sent = a.label(if (showSent) "Masquer les données envoyées" else "Voir les données envoyées", 13, a.accent, true).apply {
            setPadding(a.dp(2), a.dp(10), a.dp(2), a.dp(6))
            isFocusable = true
            setOnClickListener { showSent = !showSent; render() }
        }
        page.addView(sent)
        if (showSent) {
            sentPreview = a.label(dataPreview(config), 11, a.textColor).apply {
                typeface = Typeface.MONOSPACE
                background = a.rounded(a.surface, 14)
                setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(10))
                setTextIsSelectable(true)
            }
            page.addView(sentPreview)
        }

        error?.let { (title, detail) ->
            val box = a.column().apply { background = a.rounded(0x1ff0306b, 16); setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12)) }
            box.addView(a.label(title, 14, a.textColor, true))
            detail?.let { box.addView(a.label(it, 12, a.muted).apply { typeface = Typeface.MONOSPACE; setTextIsSelectable(true); setPadding(0, a.dp(4), 0, 0) }) }
            page.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(8) })
        }

        val result = advice ?: return
        if (result.profile.isNotBlank() || result.image.isNotBlank()) {
            val box = a.column().apply { background = a.rounded(a.accentSurface, 18); setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12)) }
            box.addView(a.label("Ton profil", 13, a.accent, true))
            if (result.profile.isNotBlank()) box.addView(a.label(result.profile, 14, a.textColor).apply { setPadding(0, a.dp(4), 0, 0) })
            if (result.image.isNotBlank()) box.addView(a.label("Image : ${result.image}", 13, a.muted).apply { setPadding(0, a.dp(6), 0, 0) })
            page.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(10) })
        }
        if (result.themes.isNotEmpty()) {
            val chips = a.row().apply { setPadding(0, a.dp(8), 0, a.dp(2)) }
            result.themes.forEach { theme -> chips.addView(a.chip(theme, false) { search(theme) }) }
            page.addView(android.widget.HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
        }

        if (channels.isNotEmpty()) {
            a.sectionHeader(page, "Chaînes recommandées", "${channels.size}", null)
            channels.forEach { (profile, reason) -> channelCard(page, profile, reason) }
        } else if (!busy && result.channels.isNotEmpty() && missing.size == result.channels.size) {
            page.addView(a.label("Aucune des chaînes proposées n’a été retrouvée sur YouTube.", 13, a.muted).apply { setPadding(a.dp(2), a.dp(12), 0, 0) })
        }
        if (missing.isNotEmpty()) {
            page.addView(a.label("Non retrouvées sur YouTube : " + missing.joinToString(", ") { it.handle.ifBlank { it.name } }, 12, a.muted)
                .apply { setPadding(a.dp(2), a.dp(6), a.dp(2), 0) })
        }

        if (result.searches.isNotEmpty()) {
            a.sectionHeader(page, "À explorer", null, null)
            result.searches.forEach { idea -> searchCard(page, idea) }
        }
        page.addView(a.label("Suggestions de ${config.providerName}, vérifiées sur YouTube quand c’est possible. Une IA peut se tromper.",
            11, a.muted).apply { setPadding(a.dp(2), a.dp(14), a.dp(2), 0) })
    }

    private fun channelCard(page: LinearLayout, profile: ChannelProfile, reason: String) {
        val channel = profile.channel
        val box = a.row().apply {
            gravity = Gravity.TOP
            background = a.rounded(a.surface, 18)
            setPadding(a.dp(12), a.dp(12), a.dp(10), a.dp(12))
            isFocusable = true
            setOnClickListener { dialog?.dismiss(); a.openChannel(channel) }
        }
        box.addView(a.avatar(profile.id, profile.name, 48, clickable = false), LinearLayout.LayoutParams(a.dp(48), a.dp(48)))
        val copy = a.column().apply { setPadding(a.dp(12), 0, a.dp(8), 0) }
        copy.addView(a.label(profile.name, 15, a.textColor, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        val details = listOfNotNull(profile.handle.ifBlank { null }, profile.subscribers?.let { a.countLabel(it, "abonné", "abonnés") }).joinToString(" · ")
        if (details.isNotBlank()) copy.addView(a.label(details, 12, a.muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        if (reason.isNotBlank()) copy.addView(a.label("✨ $reason", 13, a.textColor).apply { setPadding(0, a.dp(4), 0, 0) })
        box.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        val followed = a.library.channels().any { it.id == channel.id }
        box.addView(a.button(if (followed) "Abonné" else "S’abonner", !followed, if (followed) Glyph.CHECK else Glyph.PLUS) {
            if (followed) a.library.unfollow(channel.id) else a.library.follow(channel)
            a.invalidateFeed()
            a.notice(if (followed) "Abonnement retiré : ${channel.name}" else "Abonné à ${channel.name}")
            render()
        }.apply { minHeight = a.dp(38); minimumHeight = a.dp(38); setPadding(a.dp(10), 0, a.dp(12), 0); textSize = 13f },
            LinearLayout.LayoutParams(-2, -2))
        page.addView(box, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, a.dp(4), 0, a.dp(4)) })
    }

    private fun searchCard(page: LinearLayout, idea: AiSearchIdea) {
        val box = a.column().apply { background = a.rounded(a.surface, 18); setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(12)) }
        val head = a.row()
        val copy = a.column()
        copy.addView(a.label(idea.query, 15, a.textColor, true))
        if (idea.reason.isNotBlank()) copy.addView(a.label(idea.reason, 12, a.muted))
        head.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(a.iconButton(Glyph.SEARCH, "Rechercher ${idea.query}", a.accent) { search(idea.query) })
        box.addView(head)
        videos[idea.query]?.takeIf { it.isNotEmpty() }?.let { list ->
            val strip = a.row().apply { gravity = Gravity.TOP; setPadding(0, a.dp(8), 0, 0) }
            list.forEach { video ->
                val item = a.column().apply {
                    isFocusable = true
                    contentDescription = video.title
                    setOnClickListener { dialog?.dismiss(); a.watch(video, MainActivity.Screen.HOME) }
                }
                item.addView(FrameLayout(a).apply {
                    background = a.rounded(a.card, 12)
                    outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
                    clipToOutline = true
                    addView(a.thumbnail(video), FrameLayout.LayoutParams(-1, -1))
                }, LinearLayout.LayoutParams(a.dp(150), a.dp(84)))
                item.addView(a.label(video.title, 12, a.textColor, true).apply {
                    maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(a.dp(2), a.dp(4), a.dp(2), 0)
                }, LinearLayout.LayoutParams(a.dp(150), -2))
                strip.addView(item, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = a.dp(10) })
            }
            box.addView(android.widget.HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(strip) })
        }
        page.addView(box, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, a.dp(4), 0, a.dp(4)) })
    }

    private fun search(term: String) {
        dialog?.dismiss()
        a.find(term, false, false)
    }

    private fun pickImage() {
        val intent = android.content.Intent(android.content.Intent.ACTION_GET_CONTENT).apply {
            type = "image/*"
            addCategory(android.content.Intent.CATEGORY_OPENABLE)
        }
        runCatching { a.startActivityForResult(intent, PICK_IMAGE) }.onFailure { a.notice("Aucune application ne permet de choisir une image.") }
    }

    private fun dataPreview(config: AiConfig): String =
        AiRecommendations.context(a.library, config, request) + if (config.vision && image != null) "\n+ 1 image jointe" else ""

    private fun analyse() {
        if (busy) return
        val config = a.library.ai
        val text = AiRecommendations.context(a.library, config, request)
        val picture = image.takeIf { config.vision }
        val youtube = Catalog(a.library.apiKey)
        val known = (a.library.channels().map(Channel::id) + a.library.likedChannels().map(LikedChannel::id)).toSet()
        busy = true
        error = null
        step = "L’IA analyse tes goûts…"
        render()
        Thread {
            val outcome = runCatching {
                val result = AiRecommendations.request(AiClient(config), text, picture)
                a.runOnUiThread { advice = result; channels = emptyList(); missing = emptyList(); videos.clear(); step = "Vérification sur YouTube…"; render() }
                // Vérifie chaque chaîne : pseudo exact d’abord (peu coûteux), sinon recherche par nom.
                val found = mutableListOf<Pair<ChannelProfile, String>>()
                val lost = mutableListOf<AiChannelIdea>()
                result.channels.forEach { idea ->
                    val match = runCatching {
                        val byHandle = idea.handle.takeIf(String::isNotBlank)?.let { youtube.findChannels(it, similar = false).firstOrNull() }
                        byHandle ?: idea.name.takeIf { it.isNotBlank() && a.library.apiKey.isNotBlank() }?.let { name ->
                            youtube.findChannels(name, similar = true).firstOrNull { close(it.name, name) }
                        }
                    }.getOrNull()
                    if (match == null) lost += idea
                    else if (match.id !in known && found.none { it.first.id == match.id }) found += match to idea.reason
                }
                val strips = HashMap<String, List<Video>>()
                if (a.library.apiKey.isNotBlank()) result.searches.take(2).forEach { idea ->
                    runCatching { youtube.search(idea.query, false, null).items.take(8) }.getOrNull()?.let { strips[idea.query] = it }
                }
                Triple(found, lost, strips)
            }
            a.runOnUiThread {
                busy = false
                step = ""
                outcome.onSuccess { (found, lost, strips) ->
                    found.forEach { (profile, _) -> if (profile.avatar.isNotBlank()) a.rememberAvatar(profile.id, profile.avatar) }
                    strips.values.forEach(a::remember)
                    channels = found; missing = lost; videos.putAll(strips)
                }.onFailure { failure ->
                    error = when (failure) {
                        is AiFailure -> failure.message.orEmpty() to failure.detail
                        else -> "L’analyse a échoué." to "${failure.javaClass.simpleName}: ${failure.message}"
                    }
                }
                render()
            }
        }.start()
    }

    private fun close(found: String, wanted: String): Boolean {
        fun norm(text: String) = java.text.Normalizer.normalize(text.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("[^a-z0-9]"), "")
        val x = norm(found)
        val y = norm(wanted)
        return x.isNotEmpty() && y.isNotEmpty() && (x.contains(y) || y.contains(x))
    }
}
