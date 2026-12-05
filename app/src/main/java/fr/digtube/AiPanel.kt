package fr.digtube

import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.InputType
import android.text.TextUtils
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import java.io.ByteArrayOutputStream

/**
 * Assistant IA en mode discussion : tes messages à droite, les réponses de l’IA à gauche avec des cartes
 * de chaînes (S’abonner, Voir), des vidéos et des Shorts vérifiés sur YouTube. La discussion est gardée sur
 * le téléphone : on la retrouve en rouvrant l’assistant pour creuser une piste.
 */
internal class AiPanel(private val a: MainActivity) {
    companion object { const val PICK_IMAGE = 64 }

    private val store by lazy { ChatStore(a) }
    private val prefs by lazy { a.getSharedPreferences("ai_chat", android.content.Context.MODE_PRIVATE) }
    private var messages: MutableList<ChatMessage> = mutableListOf()
    private var loaded = false
    private var dialog: Dialog? = null
    private var thread: LinearLayout? = null
    private var scroll: ScrollView? = null
    private var composer: LinearLayout? = null
    private var draft = ""
    private var image: String? = null
    private var preview: Bitmap? = null
    private var sentPreview: Bitmap? = null
    private var busy = false
    private var useTastes: Boolean
        get() = prefs.getBoolean("tastes", true)
        set(value) { prefs.edit().putBoolean("tastes", value).apply() }

    fun open() {
        if (!loaded) { messages = store.load().toMutableList(); loaded = true }
        val window = Dialog(a).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setOnDismissListener { if (dialog === this) { dialog = null; thread = null; scroll = null; composer = null } }
        }
        dialog = window
        val sheet = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(a.card)
                val r = a.dp(28).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }
        sheet.addView(header())
        sheet.addView(a.rule())
        val list = a.column().apply { setPadding(a.dp(14), a.dp(14), a.dp(14), a.dp(12)) }
        val scroller = ScrollView(a).apply { addView(list); isFillViewport = true }
        sheet.addView(scroller, LinearLayout.LayoutParams(-1, 0, 1f))
        val bar = a.column()
        sheet.addView(bar, LinearLayout.LayoutParams(-1, -2))
        thread = list
        scroll = scroller
        composer = bar
        window.setContentView(sheet)
        window.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val metrics = a.resources.displayMetrics
            setLayout(metrics.widthPixels, (metrics.heightPixels * .92f).toInt())
            setGravity(Gravity.BOTTOM)
            setDimAmount(.55f)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            attributes = attributes.apply { windowAnimations = android.R.style.Animation_InputMethod }
        }
        renderThread(toBottom = true)
        renderComposer()
        window.show()
    }

    // ——— En-tête ———

    private fun header(): View {
        val config = a.library.ai
        val head = a.row().apply { setPadding(a.dp(16), a.dp(10), a.dp(6), a.dp(10)) }
        // Petite poignée pour suggérer la feuille.
        head.addView(spark(40), LinearLayout.LayoutParams(a.dp(40), a.dp(40)))
        val titles = a.column().apply { setPadding(a.dp(12), 0, a.dp(4), 0) }
        titles.addView(a.gradientText(a.label("Assistant IA", 19, a.textColor, true)).apply { typeface = Typeface.create("sans-serif", Typeface.BOLD) })
        titles.addView(a.row().apply {
            addView(View(a).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL
                setColor(if (config.ready) 0xFF1E9E5A.toInt() else a.muted) } }, LinearLayout.LayoutParams(a.dp(7), a.dp(7)))
            addView(a.label(if (config.ready) "${config.providerName} · ${config.model}" else "Non configuré", 12, a.muted).apply {
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(a.dp(6), 0, 0, 0) })
        })
        head.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(a.iconButton(Glyph.PLUS, "Nouvelle discussion", a.muted) { newChat() })
        head.addView(a.iconButton(Glyph.SETTINGS, "Réglages de l’assistant", a.muted) {
            dialog?.dismiss(); a.openSettings(MainActivity.SettingsPage.AI)
        })
        head.addView(a.iconButton(Glyph.CLOSE, "Fermer") { dialog?.dismiss() })
        return head
    }

    private fun spark(size: Int) = FrameLayout(a).apply {
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(a.accent, a.accentEnd)).apply { shape = GradientDrawable.OVAL }
        addView(a.icon(Glyph.SPARK, Color.WHITE), FrameLayout.LayoutParams(a.dp(size / 2), a.dp(size / 2), Gravity.CENTER))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun newChat() {
        if (messages.isEmpty() || busy) return
        android.app.AlertDialog.Builder(a).setTitle("Nouvelle discussion ?")
            .setMessage("La discussion actuelle sera effacée de ce téléphone.")
            .setNegativeButton("Annuler", null)
            .setPositiveButton("Effacer") { _, _ ->
                messages.clear(); store.clear(); renderThread(toBottom = false)
            }.show()
    }

    // ——— Fil de la discussion ———

    private fun renderThread(toBottom: Boolean) {
        val list = thread ?: return
        val keep = scroll?.scrollY ?: 0
        list.removeAllViews()
        val config = a.library.ai
        if (!config.ready) {
            assistantBubble(list, "Salut ! Branche l’IA de ton choix (DeepSeek, OpenAI, Mistral, Gemini, LM Studio sur ton PC…) " +
                "et je te recommanderai des chaînes, des vidéos et des Shorts, vérifiés sur YouTube.")
            list.addView(a.button("Configurer l’assistant", true, Glyph.SETTINGS) {
                dialog?.dismiss(); a.openSettings(MainActivity.SettingsPage.AI)
            }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(a.dp(36), a.dp(8), 0, 0) })
            return
        }
        if (messages.isEmpty()) welcome(list)
        messages.forEachIndexed { index, message ->
            if (index == 0 || message.at - messages[index - 1].at > 30 * 60_000) dayStamp(list, message.at)
            if (message.user) userBubble(list, message) else assistantMessage(list, message, index)
        }
        if (busy) {
            val row = a.row().apply { gravity = Gravity.TOP; setPadding(0, a.dp(6), 0, 0) }
            row.addView(spark(28), LinearLayout.LayoutParams(a.dp(28), a.dp(28)))
            row.addView(a.funLoader(listOf("Je réfléchis…", "Je cherche des pépites…", "Je vérifie sur YouTube…"), compact = true).apply {
                background = bubble(false); setPadding(a.dp(16), a.dp(4), a.dp(16), a.dp(8))
            }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = a.dp(8) })
            list.addView(row)
        }
        scroll?.post { scroll?.scrollTo(0, if (toBottom) list.height else keep) }
        if (toBottom) list.post { scroll?.smoothScrollTo(0, list.height) }
    }

    private fun welcome(list: LinearLayout) {
        assistantBubble(list, "Salut ! Dis-moi ce que tu as envie de regarder et je te propose des chaînes, des vidéos et des Shorts, " +
            "vérifiés sur YouTube. Tu peux t’abonner directement depuis mes réponses.")
        val ideas = listOf(
            "✨ Surprends-moi selon mes goûts",
            "Des chaînes de vulgarisation scientifique",
            "Des Shorts drôles pour ce soir",
            "Un sujet que je ne connais pas encore"
        )
        val box = a.column().apply { setPadding(a.dp(36), a.dp(6), 0, 0) }
        ideas.forEach { idea ->
            box.addView(a.label(idea, 14, a.accent, true).apply {
                background = a.ripple(a.accentSurface, 18)
                setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10))
                isFocusable = true
                setOnClickListener { send(idea.removePrefix("✨ ")) }
            }, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = a.dp(6) })
        }
        list.addView(box)
        list.addView(a.label("Voir ce qui est envoyé à l’IA", 12, a.muted, true).apply {
            setPadding(a.dp(36), a.dp(8), 0, 0)
            isFocusable = true
            setOnClickListener { showSentData() }
        })
    }

    private fun dayStamp(list: LinearLayout, at: Long) {
        val text = android.text.format.DateUtils.getRelativeTimeSpanString(at, System.currentTimeMillis(),
            android.text.format.DateUtils.MINUTE_IN_MILLIS).toString()
        list.addView(a.label(text, 11, a.muted).apply { gravity = Gravity.CENTER; setPadding(0, a.dp(8), 0, a.dp(4)) },
            LinearLayout.LayoutParams(-1, -2))
    }

    /** Bulle arrondie, avec un coin plus serré du côté de l’auteur. */
    private fun bubble(user: Boolean, tint: Int? = null): GradientDrawable {
        val big = a.dp(20).toFloat()
        val small = a.dp(6).toFloat()
        return (if (user && tint == null) GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(a.accent, a.accentEnd))
            else GradientDrawable().apply { setColor(tint ?: a.surface) }).apply {
            cornerRadii = if (user) floatArrayOf(big, big, big, big, small, small, big, big)
                else floatArrayOf(small, small, big, big, big, big, big, big)
        }
    }

    private fun userBubble(list: LinearLayout, message: ChatMessage) {
        val width = (a.resources.displayMetrics.widthPixels * .78f).toInt()
        val holder = a.column().apply { gravity = Gravity.END; setPadding(a.dp(48), a.dp(4), 0, a.dp(4)) }
        if (message.image) {
            val picture = sentPreview.takeIf { message === messages.lastOrNull { it.user && it.image } }
            holder.addView(if (picture != null) FrameLayout(a).apply {
                background = a.rounded(a.surface, 16)
                outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
                clipToOutline = true
                addView(ImageView(a).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setImageBitmap(picture) }, FrameLayout.LayoutParams(-1, -1))
            } else a.label("🖼  Image jointe", 13, a.muted, true).apply {
                background = a.rounded(a.surface, 14); setPadding(a.dp(12), a.dp(8), a.dp(12), a.dp(8))
            }, if (picture != null) LinearLayout.LayoutParams(a.dp(150), a.dp(150)).apply { bottomMargin = a.dp(4) }
                else LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = a.dp(4) })
        }
        if (message.text.isNotBlank()) holder.addView(a.label(message.text, 15, Color.WHITE).apply {
            background = bubble(true)
            setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10))
            maxWidth = width
            setTextIsSelectable(true)
        }, LinearLayout.LayoutParams(-2, -2))
        list.addView(holder, LinearLayout.LayoutParams(-1, -2))
    }

    private fun assistantBubble(list: LinearLayout, text: String, tint: Int? = null): LinearLayout {
        val row = a.row().apply { gravity = Gravity.TOP; setPadding(0, a.dp(4), a.dp(28), a.dp(4)) }
        row.addView(spark(28), LinearLayout.LayoutParams(a.dp(28), a.dp(28)))
        val box = a.column().apply { background = bubble(false, tint); setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10)) }
        box.addView(a.label(text, 15, a.textColor).apply { setLineSpacing(0f, 1.08f); setTextIsSelectable(true) })
        row.addView(box, LinearLayout.LayoutParams(-2, -2).apply { marginStart = a.dp(8) })
        list.addView(row)
        return box
    }

    private fun assistantMessage(list: LinearLayout, message: ChatMessage, index: Int) {
        message.error?.let { error ->
            val box = assistantBubble(list, error, 0x26F0306B)
            message.detail?.let { box.addView(a.label(it, 11, a.muted).apply { typeface = Typeface.MONOSPACE; setPadding(0, a.dp(6), 0, 0); setTextIsSelectable(true) }) }
            if (index == messages.lastIndex && !busy) box.addView(a.label("↻  Réessayer", 14, a.accent, true).apply {
                setPadding(0, a.dp(8), 0, 0); isFocusable = true
                setOnClickListener {
                    messages.removeAt(messages.lastIndex)
                    val question = messages.lastOrNull()?.takeIf { it.user } ?: return@setOnClickListener
                    messages.removeAt(messages.lastIndex)
                    send(question.text, retryImage = question.image)
                }
            })
            return
        }
        if (message.text.isNotBlank()) assistantBubble(list, message.text)
        val indent = a.dp(36)
        if (message.themes.isNotEmpty()) {
            val chips = a.row().apply { setPadding(indent, a.dp(4), a.dp(8), a.dp(2)) }
            message.themes.forEach { theme -> chips.addView(a.chip("# $theme", false) { send("Parle-moi de « $theme »") }) }
            list.addView(HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
        }
        if (message.channels.isNotEmpty()) {
            list.addView(caption("Chaînes", message.channels.size), LinearLayout.LayoutParams(-1, -2).apply { marginStart = indent })
            val strip = a.row().apply { gravity = Gravity.TOP; setPadding(indent, 0, a.dp(8), 0) }
            message.channels.forEach { strip.addView(channelCard(it), LinearLayout.LayoutParams(a.dp(212), -1).apply { marginEnd = a.dp(10) }) }
            list.addView(HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(strip) })
        }
        if (message.missing.isNotEmpty()) list.addView(a.label("Non retrouvées sur YouTube : ${message.missing.joinToString(", ")}", 12, a.muted)
            .apply { setPadding(indent, a.dp(4), 0, 0) })
        message.searches.forEach { search -> searchBlock(list, search, indent) }
    }

    private fun caption(text: String, count: Int?) = a.row().apply {
        setPadding(0, a.dp(12), 0, a.dp(6))
        addView(a.label(text, 13, a.textColor, true))
        count?.let { addView(a.label("  $it", 13, a.muted, true)) }
    }

    private fun channelCard(item: ChatChannel): View {
        val followed = a.library.channels().any { it.id == item.id }
        val card = a.column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            background = a.rounded(a.surface, 20)
            setPadding(a.dp(14), a.dp(16), a.dp(14), a.dp(12))
            isFocusable = true
            contentDescription = "Voir la chaîne ${item.name}"
            setOnClickListener { dialog?.dismiss(); a.openChannel(item.channel) }
        }
        card.addView(a.avatar(item.id, item.name, 64, clickable = false), LinearLayout.LayoutParams(a.dp(64), a.dp(64)))
        card.addView(a.label(item.name, 15, a.textColor, true).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER; setPadding(0, a.dp(8), 0, 0) },
            LinearLayout.LayoutParams(-1, -2))
        val details = listOfNotNull(item.handle.ifBlank { null }, item.subscribers?.let { a.countLabel(it, "abonné", "abonnés") }).joinToString(" · ")
        if (details.isNotBlank()) card.addView(a.label(details, 12, a.muted).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, -2))
        card.addView(a.label(item.reason, 13, a.textColor).apply {
            maxLines = 4; ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER; setPadding(0, a.dp(8), 0, a.dp(10))
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        val actions = a.row()
        actions.addView(pill(if (followed) "Abonné ✓" else "S’abonner", !followed) {
            if (followed) a.library.unfollow(item.id) else a.library.follow(item.channel)
            a.invalidateFeed()
            a.notice(if (followed) "Abonnement retiré : ${item.name}" else "Abonné à ${item.name}")
            renderThread(toBottom = false)
        }, LinearLayout.LayoutParams(0, a.dp(36), 1f))
        actions.addView(pill("Voir", false) { dialog?.dismiss(); a.openChannel(item.channel) },
            LinearLayout.LayoutParams(-2, a.dp(36)).apply { marginStart = a.dp(6) })
        card.addView(actions, LinearLayout.LayoutParams(-1, -2))
        return card
    }

    private fun pill(text: String, primary: Boolean, action: () -> Unit) = a.label(text, 13, if (primary) Color.WHITE else a.accent, true).apply {
        gravity = Gravity.CENTER
        setPadding(a.dp(14), 0, a.dp(14), 0)
        background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33FFFFFF),
            if (primary) GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(a.accent, a.accentEnd)).apply { cornerRadius = a.dp(18).toFloat() }
            else GradientDrawable().apply { setColor(a.card); cornerRadius = a.dp(18).toFloat(); setStroke(a.dp(1), a.line) }, null)
        isFocusable = true
        setOnClickListener { action() }
    }

    private fun searchBlock(list: LinearLayout, search: ChatSearch, indent: Int) {
        val head = a.row().apply { setPadding(indent, a.dp(12), a.dp(4), a.dp(4)) }
        val copy = a.column()
        copy.addView(a.label((if (search.short) "Shorts · " else "Vidéos · ") + search.query, 13, a.textColor, true))
        if (search.reason.isNotBlank()) copy.addView(a.label(search.reason, 12, a.muted).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
        head.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(pill("Tout voir", false) { dialog?.dismiss(); a.find(search.query, search.short, false) }, LinearLayout.LayoutParams(-2, a.dp(32)))
        list.addView(head)
        if (search.videos.isEmpty()) return
        val strip = a.row().apply { gravity = Gravity.TOP; setPadding(indent, 0, a.dp(8), 0) }
        search.videos.forEachIndexed { index, video ->
            if (search.short) {
                strip.addView(a.shortTile(video) { dialog?.dismiss(); a.openShorts(search.videos, index, MainActivity.Screen.HOME) },
                    LinearLayout.LayoutParams(a.dp(118), -2).apply { marginEnd = a.dp(8) })
            } else {
                val item = a.column().apply {
                    isFocusable = true
                    contentDescription = video.label
                    setOnClickListener { dialog?.dismiss(); a.watch(video, MainActivity.Screen.HOME) }
                }
                item.addView(FrameLayout(a).apply {
                    background = a.rounded(a.surface, 14)
                    outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
                    clipToOutline = true
                    addView(a.thumbnail(video), FrameLayout.LayoutParams(-1, -1))
                }, LinearLayout.LayoutParams(a.dp(188), a.dp(106)))
                item.addView(a.label(video.label, 13, a.textColor, true).apply {
                    maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(a.dp(2), a.dp(6), a.dp(2), 0)
                }, LinearLayout.LayoutParams(a.dp(188), -2))
                if (video.channel.isNotBlank()) item.addView(a.label(video.channel, 12, a.muted).apply {
                    maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(a.dp(2), 0, a.dp(2), 0)
                }, LinearLayout.LayoutParams(a.dp(188), -2))
                strip.addView(item, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = a.dp(10) })
            }
        }
        list.addView(HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(strip) })
    }

    // ——— Barre d’écriture ———

    private fun renderComposer() {
        val bar = composer ?: return
        bar.removeAllViews()
        val config = a.library.ai
        if (!config.ready) return
        bar.addView(a.rule())
        val tools = a.row().apply { setPadding(a.dp(12), a.dp(8), a.dp(12), 0) }
        // Interrupteur « Mes goûts » : sans lui, seule la liste des chaînes suivies part (pour ne pas les reproposer).
        val tastes = useTastes
        tools.addView(a.label(if (tastes) "♥ Mes goûts : oui" else "♡ Mes goûts : non", 12, if (tastes) a.accent else a.muted, true).apply {
            background = a.ripple(if (tastes) a.accentSurface else a.surface, 14)
            setPadding(a.dp(12), a.dp(6), a.dp(12), a.dp(6))
            isFocusable = true
            contentDescription = "Tenir compte de mes goûts"
            setOnClickListener {
                useTastes = !useTastes
                a.notice(if (useTastes) "L’IA tiendra compte de tes J’aime et abonnements (ta demande reste prioritaire)."
                    else "L’IA ne recevra plus tes goûts, seulement tes abonnements pour éviter les doublons.")
                renderComposer()
            }
        })
        val picture = preview
        if (picture != null) {
            tools.addView(FrameLayout(a).apply {
                background = a.rounded(a.surface, 10)
                outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
                clipToOutline = true
                addView(ImageView(a).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setImageBitmap(picture) }, FrameLayout.LayoutParams(-1, -1))
            }, LinearLayout.LayoutParams(a.dp(30), a.dp(30)).apply { marginStart = a.dp(10) })
            tools.addView(a.label("Image jointe  ✕", 12, a.muted, true).apply {
                setPadding(a.dp(8), a.dp(6), a.dp(8), a.dp(6)); isFocusable = true
                setOnClickListener { image = null; preview = null; renderComposer() }
            })
        }
        bar.addView(tools)

        val line = a.row().apply { gravity = Gravity.BOTTOM; setPadding(a.dp(10), a.dp(8), a.dp(10), a.dp(12)) }
        if (config.vision) line.addView(round(Glyph.IMAGE, "Joindre une image", false) { pickImage() },
            LinearLayout.LayoutParams(a.dp(46), a.dp(46)).apply { marginEnd = a.dp(8) })
        val field: EditText = a.input("Écris ta demande…", draft).apply {
            setSingleLine(false)
            maxLines = 5
            minHeight = a.dp(46)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            textSize = 15f
            background = a.fieldBackground(23)
            setPadding(a.dp(16), a.dp(11), a.dp(16), a.dp(11))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable?) { draft = s?.toString().orEmpty() }
            })
        }
        line.addView(field, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, 0, 0, 0) })
        line.addView(round(Glyph.SEND, "Envoyer", true) {
            if (draft.isBlank() && image == null) return@round
            send(draft.trim().ifBlank { "Que penses-tu de cette image ?" })
            field.setText("")
        }.apply { alpha = if (busy) .5f else 1f }, LinearLayout.LayoutParams(a.dp(46), a.dp(46)).apply { marginStart = a.dp(8) })
        bar.addView(line)
    }

    private fun round(glyph: Glyph, name: String, primary: Boolean, action: () -> Unit) = FrameLayout(a).apply {
        background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33FFFFFF),
            if (primary) GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(a.accent, a.accentEnd)).apply { shape = GradientDrawable.OVAL }
            else GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(a.surface) }, null)
        addView(a.icon(glyph, if (primary) Color.WHITE else a.accent), FrameLayout.LayoutParams(a.dp(22), a.dp(22), Gravity.CENTER))
        contentDescription = name
        isFocusable = true
        setOnClickListener { action() }
    }

    // ——— Envoi ———

    /** Profil envoyé à l’IA : goûts complets, ou seulement les chaînes suivies si « Mes goûts » est coupé. */
    private fun profile(): String {
        val config = a.library.ai
        return if (useTastes) "Profil de l’utilisateur (contexte secondaire, sa demande prime) :\n" +
            AiRecommendations.context(a.library, config.history, "")
        else {
            val known = (a.library.channels().map(Channel::name) + a.library.likedChannels().map(LikedChannel::name)).distinct()
            if (known.isEmpty()) "Aucune information sur ses goûts : réponds seulement à sa demande."
            else "Réponds seulement à sa demande. Chaînes qu’il suit déjà (à ne pas reproposer) : ${known.take(80).joinToString(", ")}"
        }
    }

    private fun showSentData() {
        val text = AiConversation.SYSTEM + "\n\n" + profile()
        val view = a.label(text, 11, a.textColor).apply {
            typeface = Typeface.MONOSPACE; setTextIsSelectable(true); setPadding(a.dp(20), a.dp(8), a.dp(20), a.dp(8))
        }
        android.app.AlertDialog.Builder(a).setTitle("Envoyé avec chaque message")
            .setView(ScrollView(a).apply { addView(view) })
            .setPositiveButton("Fermer", null).show()
    }

    private fun send(text: String, retryImage: Boolean = false) {
        if (busy) return
        val config = a.library.ai
        if (!config.ready) return
        val picture = image.takeIf { config.vision }
        val question = ChatMessage(user = true, text = text, image = picture != null || retryImage)
        messages += question
        store.save(messages)
        val turns = mutableListOf("system" to AiConversation.SYSTEM, "system" to profile())
        messages.takeLast(14).filter { it.error == null }.forEach { turns += (if (it.user) "user" else "assistant") to it.memory() }
        if (picture != null) sentPreview = preview
        image = null
        preview = null
        draft = ""
        busy = true
        renderThread(toBottom = true)
        renderComposer()
        val youtube = Catalog(a.library.apiKey)
        val hasKey = a.library.apiKey.isNotBlank()
        val known = (a.library.channels().map(Channel::id) + a.library.likedChannels().map(LikedChannel::id)).toSet()
        Thread {
            val outcome = runCatching {
                val reply = AiConversation.parse(AiClient(config).converse(turns, picture, maxTokens = 1600))
                // Vérifie chaque chaîne : pseudo exact d’abord (peu coûteux), sinon recherche par nom.
                val found = mutableListOf<ChatChannel>()
                val lost = mutableListOf<String>()
                reply.channels.forEach { idea ->
                    val match = runCatching {
                        idea.handle.takeIf(String::isNotBlank)?.let { youtube.findChannels(it, similar = false).firstOrNull() }
                            ?: idea.name.takeIf { it.isNotBlank() && hasKey }?.let { name ->
                                youtube.findChannels(name, similar = true).firstOrNull { close(it.name, name) }
                            }
                    }.getOrNull()
                    if (match == null) lost += idea.handle.ifBlank { idea.name }
                    else if (found.none { it.id == match.id }) found += ChatChannel(match.id, match.name, match.handle, match.avatar,
                        match.subscribers, idea.reason.ifBlank { if (match.id in known) "Tu la suis déjà." else "" })
                }
                val searches = reply.videos.map { idea ->
                    ChatSearch(idea.query, idea.reason, false,
                        if (hasKey) runCatching { youtube.search(idea.query, false, null).items.filterNot(Video::explicitShort).take(8) }
                            .getOrDefault(emptyList()) else emptyList())
                } + reply.shorts.map { idea ->
                    ChatSearch(idea.query, idea.reason, true,
                        if (hasKey) runCatching { youtube.search(idea.query, true, null).items.take(8).map { it.copy(explicitShort = true) } }
                            .getOrDefault(emptyList()) else emptyList())
                }
                ChatMessage(user = false, text = reply.text, themes = reply.themes, channels = found, searches = searches, missing = lost)
            }
            a.runOnUiThread {
                busy = false
                val answer = outcome.getOrElse { failure ->
                    ChatMessage(user = false, text = "", error = (failure as? AiFailure)?.message ?: "La réponse n’a pas pu être obtenue.",
                        detail = (failure as? AiFailure)?.detail ?: "${failure.javaClass.simpleName}: ${failure.message}")
                }
                answer.channels.forEach { if (it.avatar.isNotBlank()) a.rememberAvatar(it.id, it.avatar) }
                answer.searches.forEach { a.remember(it.videos) }
                messages += answer
                store.save(messages)
                renderThread(toBottom = true)
                renderComposer()
            }
        }.start()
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
                renderComposer()
            }
        }.start()
    }

    private fun pickImage() {
        val intent = android.content.Intent(android.content.Intent.ACTION_GET_CONTENT).apply {
            type = "image/*"
            addCategory(android.content.Intent.CATEGORY_OPENABLE)
        }
        runCatching { a.startActivityForResult(intent, PICK_IMAGE) }.onFailure { a.notice("Aucune application ne permet de choisir une image.") }
    }

    private fun close(found: String, wanted: String): Boolean {
        fun norm(text: String) = java.text.Normalizer.normalize(text.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("[^a-z0-9]"), "")
        val x = norm(found)
        val y = norm(wanted)
        return x.isNotEmpty() && y.isNotEmpty() && (x.contains(y) || y.contains(x))
    }
}
