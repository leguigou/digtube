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

    private var field: EditText? = null
    private var attachRow: LinearLayout? = null
    private var send: FrameLayout? = null
    private var plus: View? = null
    private var subtitle: TextView? = null
    private var scroll: ScrollView? = null
    /** Dernière demande envoyée, affichée en bulle au-dessus des résultats. */
    private var sent: String? = null

    /** Couleur intermédiaire entre [from] et [to] (0 = from, 1 = to). */
    private fun blend(from: Int, to: Int, ratio: Float): Int {
        fun mix(shift: Int) = (((from shr shift) and 0xFF) * (1 - ratio) + ((to shr shift) and 0xFF) * ratio).toInt() shl shift
        return (0xFF shl 24) or mix(16) or mix(8) or mix(0)
    }

    fun open() {
        val window = Dialog(a).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setOnDismissListener {
                if (dialog === this) { dialog = null; content = null; field = null; attachRow = null; send = null; plus = null; subtitle = null; scroll = null }
            }
        }
        dialog = window
        // Plein écran : fond sombre qui s’éclaire vers le bas d’un halo aux couleurs de DigTube.
        val root = a.column().apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(a.ground, a.ground, blend(a.ground, a.accent, if (a.night) .30f else .14f)))
        }
        // En-tête discret : fermer, titre et modèle (touche pour les réglages), réglages.
        val head = a.row().apply { setPadding(a.dp(6), a.dp(8), a.dp(6), a.dp(4)) }
        head.addView(a.iconButton(Glyph.CLOSE, "Fermer") { dialog?.dismiss() })
        val titles = a.column().apply {
            setPadding(a.dp(8), a.dp(4), a.dp(8), a.dp(4))
            background = a.ripple(Color.TRANSPARENT, 12)
            isFocusable = true
            contentDescription = "Réglages de l’assistant"
            setOnClickListener { dialog?.dismiss(); a.openSettings(MainActivity.SettingsPage.AI) }
        }
        titles.addView(a.label("Assistant IA", 20, a.textColor, true).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
        subtitle = a.label("", 12, a.muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        titles.addView(subtitle)
        head.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(a.iconButton(Glyph.REFRESH, "Nouvelle demande", a.muted) {
            if (busy) return@iconButton
            advice = null; channels = emptyList(); missing = emptyList(); videos.clear(); error = null; sent = null
            render()
        })
        root.addView(head)

        val page = a.column()
        scroll = ScrollView(a).apply { isFillViewport = true; isVerticalScrollBarEnabled = false; addView(page, FrameLayout.LayoutParams(-1, -2)) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        content = page
        root.addView(composer())

        window.setContentView(root)
        window.window?.apply {
            setBackgroundDrawable(ColorDrawable(a.ground))
            setLayout(-1, -1)
            setDimAmount(0f)
            setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        render()
        window.show()
    }

    /** Barre de saisie en pilule, en bas : + (image), demande, envoi. Construite une fois pour garder le clavier. */
    private fun composer(): View {
        val box = a.column().apply { setPadding(a.dp(14), a.dp(6), a.dp(14), a.dp(10)) }
        attachRow = a.row().apply { setPadding(a.dp(8), 0, a.dp(8), a.dp(8)); visibility = View.GONE }
        box.addView(attachRow)
        val pill = a.row().apply {
            gravity = Gravity.CENTER_VERTICAL
            background = a.rounded(if (a.night) blend(a.card, Color.WHITE, .06f) else a.card, 24)
            elevation = a.dp(if (a.night) 0 else 3).toFloat()
            setPadding(a.dp(6), a.dp(6), a.dp(6), a.dp(6))
            minimumHeight = a.dp(64)
        }
        plus = a.iconButton(Glyph.PLUS, "Joindre une image", a.textColor) { pickImage() }
        pill.addView(plus)
        field = EditText(a).apply {
            hint = "Demande à l’IA…"
            setText(request)
            setTextColor(a.textColor)
            setHintTextColor(a.muted)
            textSize = 16f
            background = null
            maxLines = 5
            setPadding(a.dp(6), a.dp(10), a.dp(6), a.dp(10))
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable?) { request = s?.toString().orEmpty() }
            })
        }
        pill.addView(field, LinearLayout.LayoutParams(0, -2, 1f))
        send = FrameLayout(a).apply {
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33ffffff),
                GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(a.fillStart, a.fillEnd)).apply { shape = GradientDrawable.OVAL }, null)
            contentDescription = "Envoyer à l’IA"
            isFocusable = true
            addView(a.icon(Glyph.SEND, Color.WHITE), FrameLayout.LayoutParams(a.dp(22), a.dp(22), Gravity.CENTER))
            setOnClickListener { submit() }
        }
        pill.addView(send, LinearLayout.LayoutParams(a.dp(52), a.dp(52)))
        box.addView(pill, LinearLayout.LayoutParams(-1, -2))
        // Transparence : ce qui part chez le fournisseur, et rappel qu’une IA se trompe.
        box.addView(a.label("Une IA peut se tromper · Voir les données envoyées", 12, a.muted).apply {
            gravity = Gravity.CENTER
            setPadding(0, a.dp(8), 0, 0)
            isFocusable = true
            setOnClickListener { showSent = !showSent; render(); scroll?.post { scroll?.scrollTo(0, 0) } }
        }, LinearLayout.LayoutParams(-1, -2))
        return box
    }

    private fun submit(text: String? = null) {
        if (busy) return
        if (text != null) { request = text; field?.setText(text) }
        field?.let { view ->
            (a.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .hideSoftInputFromWindow(view.windowToken, 0)
            view.clearFocus()
        }
        sent = request.trim()
        analyse()
        // La demande part : le champ se vide comme dans une conversation.
        request = ""
        field?.setText("")
    }

    /** Met à jour le sous-titre, l’image jointe et l’état du bouton d’envoi. */
    private fun renderComposer(config: AiConfig) {
        subtitle?.text = if (config.ready) "${config.providerName} · ${config.model}" else "Non configuré"
        (send?.parent?.parent as? View)?.visibility = if (config.ready) View.VISIBLE else View.GONE
        plus?.visibility = if (config.vision) View.VISIBLE else View.GONE
        send?.alpha = if (busy) .45f else 1f
        send?.isEnabled = !busy
        val row = attachRow ?: return
        row.removeAllViews()
        val picture = preview.takeIf { config.vision }
        row.visibility = if (picture == null) View.GONE else View.VISIBLE
        if (picture != null) {
            row.addView(FrameLayout(a).apply {
                background = a.rounded(a.surface, 12)
                outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
                clipToOutline = true
                addView(ImageView(a).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setImageBitmap(picture) }, FrameLayout.LayoutParams(-1, -1))
            }, LinearLayout.LayoutParams(a.dp(48), a.dp(48)))
            row.addView(a.label("Image jointe", 13, a.muted).apply { setPadding(a.dp(10), 0, a.dp(4), 0) }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(a.iconButton(Glyph.CLOSE, "Retirer l’image", a.muted) { image = null; preview = null; render() })
        }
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
        renderComposer(config)
        page.setPadding(a.dp(18), a.dp(8), a.dp(18), a.dp(16))
        val result = advice
        // Accueil (et attente) : étoile en dégradé et salutation au centre de l’écran.
        val centered = !config.ready || (result == null && error == null && !showSent)
        page.gravity = if (centered) Gravity.CENTER else Gravity.TOP
        (page.layoutParams as? FrameLayout.LayoutParams)?.let { it.height = if (centered) -1 else -2; page.layoutParams = it }

        if (!config.ready) {
            hero("Configure ton assistant")
            page.addView(a.label("Branche l’IA de ton choix (DeepSeek, OpenAI, Mistral, Gemini, LM Studio sur ton PC…) pour " +
                "analyser tes goûts et te recommander des chaînes et des vidéos. Les suggestions sont vérifiées sur YouTube.", 14, a.muted)
                .apply { gravity = Gravity.CENTER; setPadding(a.dp(8), a.dp(14), a.dp(8), a.dp(16)) })
            page.addView(a.button("Configurer l’assistant", true, Glyph.SETTINGS) {
                dialog?.dismiss(); a.openSettings(MainActivity.SettingsPage.AI)
            }, LinearLayout.LayoutParams(-2, -2))
            return
        }

        if (showSent) {
            val head = a.row().apply { setPadding(a.dp(2), a.dp(4), 0, a.dp(4)) }
            head.addView(a.label("Données envoyées à ${config.providerName}", 13, a.accent, true), LinearLayout.LayoutParams(0, -2, 1f))
            head.addView(a.iconButton(Glyph.CLOSE, "Masquer", a.muted) { showSent = false; render() })
            page.addView(head)
            page.addView(a.label(dataPreview(config), 12, a.textColor).apply {
                typeface = Typeface.MONOSPACE
                background = a.rounded(a.surface, 18)
                setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(10))
                setTextIsSelectable(true)
            })
            return
        }

        if (sent != null && (busy || result != null || error != null)) {
            // La demande envoyée, en bulle à droite.
            val text = sent?.ifBlank { null } ?: "Recommande-moi des chaînes et des vidéos d’après mes goûts."
            page.addView(a.label(text, 16, a.textColor).apply {
                background = a.rounded(a.surface, 24)
                setPadding(a.dp(16), a.dp(10), a.dp(16), a.dp(10))
            }, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END; marginStart = a.dp(48); bottomMargin = a.dp(12) })
        }

        if (busy && result == null) {
            hero(null)
            page.addView(a.label(step.ifBlank { "Analyse en cours…" }, 16, a.muted).apply { gravity = Gravity.CENTER; setPadding(0, a.dp(14), 0, 0) })
            page.addView(android.widget.ProgressBar(a).apply {
                isIndeterminate = true
                indeterminateTintList = android.content.res.ColorStateList.valueOf(a.accent)
            }, LinearLayout.LayoutParams(a.dp(28), a.dp(28)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = a.dp(14) })
            return
        }

        if (result == null && error == null) {
            hero(a.firstName)
            // Idées de demandes, en pilules : un toucher les envoie.
            listOf("Des chaînes dans l’esprit de mes favorites", "Surprends-moi avec un nouveau thème",
                "Des formats courts pour apprendre quelque chose").forEach { idea ->
                page.addView(a.label(idea, 14, a.textColor).apply {
                    gravity = Gravity.CENTER
                    background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x263446a3),
                        GradientDrawable().apply { cornerRadius = a.dp(18).toFloat(); setStroke(a.dp(1), a.line) }, null)
                    setPadding(a.dp(16), a.dp(10), a.dp(16), a.dp(10))
                    isFocusable = true
                    setOnClickListener { submit(idea) }
                }, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = a.dp(8) })
            }
            return
        }

        error?.let { (title, detail) ->
            val box = a.column().apply { background = a.rounded(0x1ff0306b, 18); setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12)) }
            box.addView(a.label(title, 14, a.textColor, true))
            detail?.let { box.addView(a.label(it, 12, a.muted).apply { typeface = Typeface.MONOSPACE; setTextIsSelectable(true); setPadding(0, a.dp(4), 0, 0) }) }
            page.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(4) })
        }
        if (result == null) return

        // Réponse de l’IA : étoile en tête, comme une réponse de conversation.
        val answer = a.row().apply { gravity = Gravity.TOP }
        answer.addView(ImageView(a).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            setImageDrawable(GlyphDrawable(Glyph.SPARK, a.accent, gradient = intArrayOf(a.accent, a.accentEnd)))
        }, LinearLayout.LayoutParams(a.dp(26), a.dp(26)).apply { topMargin = a.dp(2) })
        val text = a.column().apply { setPadding(a.dp(12), 0, 0, 0) }
        if (result.profile.isNotBlank()) text.addView(a.label(result.profile, 16, a.textColor))
        if (result.image.isNotBlank()) text.addView(a.label("Image : ${result.image}", 13, a.muted).apply { setPadding(0, a.dp(6), 0, 0) })
        if (busy) text.addView(a.label(step, 13, a.muted).apply { setPadding(0, a.dp(6), 0, 0) })
        answer.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
        page.addView(answer)
        if (result.themes.isNotEmpty()) {
            val chips = a.row().apply { setPadding(a.dp(38), a.dp(10), 0, a.dp(2)) }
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
    }

    /** Étoile en dégradé et salutation centrées ; [name] null : étoile seule. */
    private fun hero(name: String?) {
        val page = content ?: return
        page.addView(ImageView(a).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            setImageDrawable(GlyphDrawable(Glyph.SPARK, a.accent, gradient = intArrayOf(a.accent, a.accentEnd)))
        }, LinearLayout.LayoutParams(a.dp(52), a.dp(52)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        if (name == null && busy) return
        val greeting = if (name == "Configure ton assistant") name
            else if (name != null) "Bonjour $name,\nque veux-tu découvrir ?" else "Que veux-tu\ndécouvrir ?"
        page.addView(a.label(greeting, 28, a.textColor).apply {
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            setLineSpacing(0f, 1.1f)
            setPadding(a.dp(8), a.dp(20), a.dp(8), a.dp(18))
        }, LinearLayout.LayoutParams(-1, -2))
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
        copy.addView(a.label(profile.name, 16, a.textColor, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        val details = listOfNotNull(profile.handle.ifBlank { null }, profile.subscribers?.let { a.countLabel(it, "abonné", "abonnés") }).joinToString(" · ")
        if (details.isNotBlank()) copy.addView(a.label(details, 12, a.muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        if (reason.isNotBlank()) copy.addView(a.label("✨ $reason", 13, a.textColor).apply { setPadding(0, a.dp(4), 0, 0) })
        box.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        val followed = a.library.channels().any { it.id == channel.id }
        box.addView(a.button(if (followed) "Abonné" else "S’abonner", !followed, if (followed) Glyph.CHECK else Glyph.PLUS) {
            if (followed) a.library.unfollow(channel.id) else a.library.follow(channel)
            a.followBurst(a.tapped, !followed)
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
        copy.addView(a.label(idea.query, 16, a.textColor, true))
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
