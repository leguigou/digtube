package fr.digtube

import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.Editable
import android.text.InputFilter
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView

/**
 * Fenêtre de confirmation au style DigTube (carte arrondie en bas d’écran, pastille d’icône, boutons arrondis),
 * à la place des boîtes de dialogue Android. [confirm] null : simple message avec un bouton [cancel].
 */
internal fun Ui.confirmSheet(glyph: Glyph, title: String, message: String, confirm: String?, cancel: String = "Annuler",
                          danger: Boolean = false, extra: View? = null, centered: Boolean = false,
                          onConfirm: () -> Unit = {}) {
    val dialog = Dialog(a)
    // [centered] : fenêtre au milieu de l’écran (confirmation importante) au lieu d’une feuille du bas.
    val shell = column().apply { if (centered) setPadding(dp(24), dp(24), dp(24), dp(24)) else setPadding(dp(8), 0, dp(8), dp(12)) }
    val sheet = column().apply {
        background = rounded(card, 24)
        setPadding(dp(20), dp(20), dp(20), dp(16))
        elevation = dp(6).toFloat()
    }
    val head = row()
    head.addView(FrameLayout(a).apply {
        background = if (danger) GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(heart) }
            else GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(fillStart, fillEnd)).apply { shape = GradientDrawable.OVAL }
        addView(icon(glyph, Color.WHITE), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
    }, LinearLayout.LayoutParams(dp(44), dp(44)))
    head.addView(label(title, 18, textColor, true).apply {
        setPadding(dp(14), 0, 0, 0)
        maxLines = 3
        ellipsize = TextUtils.TruncateAt.END
        isAccessibilityHeading = true
    }, LinearLayout.LayoutParams(0, -2, 1f))
    sheet.addView(head)
    if (message.isNotBlank()) {
        val text = label(message, 16, muted).apply { setLineSpacing(0f, 1.15f); setPadding(0, dp(12), 0, 0) }
        // Long texte (ex. description) : zone défilante pour garder les boutons visibles.
        if (message.length > 500) sheet.addView(ScrollView(a).apply { addView(text) },
            LinearLayout.LayoutParams(-1, (a.frame.height * .5f).toInt()))
        else sheet.addView(text)
    }
    extra?.let { sheet.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) }) }
    val actions = row().apply { gravity = Gravity.END; setPadding(0, dp(18), 0, 0) }
    actions.addView(button(cancel) { dialog.dismiss() })
    if (confirm != null) actions.addView(button(confirm, true) { dialog.dismiss(); onConfirm() },
        LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) })
    sheet.addView(actions, LinearLayout.LayoutParams(-1, -2))
    shell.addView(sheet)
    dialog.setContentView(shell)
    dialog.show()
    dialog.window?.apply {
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        setLayout(-1, -2)
        setGravity(if (centered) Gravity.CENTER else Gravity.BOTTOM)
        if (extra != null) setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
            WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    }
    if (centered) {
        dialog.window?.apply {
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(.55f)
        }
        // Apparition : léger zoom et fondu (pas de glissement depuis le bas).
        if (!a.motion.motionOff()) {
            sheet.alpha = 0f
            sheet.scaleX = .92f
            sheet.scaleY = .92f
            sheet.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(220)
                .setInterpolator(OvershootInterpolator(1.2f)).start()
        }
    } else a.motion.sheetMotion(dialog, shell)
    extra?.requestFocus()
}

internal fun Ui.optionSheet(title: String, options: List<Triple<Glyph, String, () -> Unit>>) {
    val dialog = Dialog(a)
    val shell = column().apply { setPadding(dp(8), 0, dp(8), dp(12)) }
    val sheet = column().apply {
        background = rounded(card, 24)
        setPadding(dp(12), dp(12), dp(12), dp(8))
        elevation = dp(6).toFloat()
    }
    sheet.addView(sheetHead(title, dialog), LinearLayout.LayoutParams(-1, -2))
    val list = column()
    options.forEach { (glyph, name, action) ->
        val item = row().apply {
            minimumHeight = dp(52)
            background = ripple(Color.TRANSPARENT, 12)
            setPadding(dp(12), dp(4), dp(12), dp(4))
            isFocusable = true
            setOnClickListener { dialog.dismiss(); action() }
        }
        item.addView(icon(glyph, accent), LinearLayout.LayoutParams(dp(23), dp(23)))
        item.addView(label(name, 16, textColor).apply { setPadding(dp(16), 0, 0, 0) })
        list.addView(item, LinearLayout.LayoutParams(-1, -2))
    }
    sheet.addView(ScrollView(a).apply { addView(list) },
        LinearLayout.LayoutParams(-1, minOf(dp(56) * options.size, (a.frame.height * .63f).toInt())))
    shell.addView(sheet)
    dialog.setContentView(shell)
    dialog.show()
    dialog.window?.apply {
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        setLayout(-1, -2)
        setGravity(Gravity.BOTTOM)
    }
    a.motion.sheetMotion(dialog, shell)
}

/** En-tête des feuilles du bas : titre et bouton fermer (croix dans un cercle) en haut à droite. */
internal fun Ui.sheetHead(title: String, dialog: Dialog) = row().apply {
    gravity = Gravity.CENTER_VERTICAL
    addView(label(title, 18, textColor, true).apply {
        setPadding(dp(12), dp(5), 0, dp(9))
        isAccessibilityHeading = true
    }, LinearLayout.LayoutParams(0, -2, 1f))
    addView(FrameLayout(a).apply {
        background = RippleDrawable(ColorStateList.valueOf(0x263446a3),
            GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(surface) }, null)
        contentDescription = "Fermer"
        isFocusable = true
        addView(icon(Glyph.CLOSE, textColor), FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
        setOnClickListener { dialog.dismiss() }
    }, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(4); bottomMargin = dp(4) })
}

internal fun Ui.popup(anchor: View, options: List<Pair<String, () -> Unit>>) {
    // Même feuille que les autres menus de l’appli (plus de menu Android natif).
    optionSheet("Options", options.map { (name, action) ->
        Triple(when {
            name.startsWith("Partager") -> Glyph.SHARE
            name.contains("YouTube") -> Glyph.EXTERNAL
            else -> Glyph.MORE
        }, name, action)
    })
}

/**
 * Feuille de choix qui monte du bas : titre, sous-titre, filtre instantané, lignes arrondies avec une
 * pastille d’initiale et une coche sur l’élément choisi, plus une action secondaire facultative.
 */
internal fun Ui.choiceSheet(title: String, subtitle: String?, items: List<String>, selected: String?, filterHint: String,
                         pick: (String) -> Unit, extra: Pair<String, () -> Unit>? = null) {
    val dialog = Dialog(a).apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }
    val sheet = column().apply {
        background = GradientDrawable().apply {
            setColor(card)
            val r = dp(28).toFloat()
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        setPadding(dp(18), dp(10), dp(18), dp(16))
    }
    sheet.addView(View(a).apply { background = rounded(line, PILL) },
        LinearLayout.LayoutParams(dp(40), dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(12) })
    val head = row()
    head.addView(FrameLayout(a).apply {
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(fillStart, fillEnd)).apply { shape = GradientDrawable.OVAL }
        addView(icon(Glyph.SPARK, Color.WHITE), FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
    }, LinearLayout.LayoutParams(dp(40), dp(40)))
    val titles = column().apply { setPadding(dp(12), 0, 0, 0) }
    titles.addView(label(title, 18, textColor, true))
    subtitle?.let { titles.addView(label(it, 13, muted)) }
    head.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
    head.addView(iconButton(Glyph.CLOSE, "Fermer") { dialog.dismiss() })
    sheet.addView(head)
    val list = column()
    fun fill(filter: String) {
        list.removeAllViews()
        val shown = items.filter { filter.isBlank() || it.contains(filter, ignoreCase = true) }
        if (shown.isEmpty()) list.addView(label("Aucun résultat pour « $filter ».", 14, muted).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(24), 0, dp(24)) }, LinearLayout.LayoutParams(-1, -2))
        shown.forEach { item ->
            val active = item == selected
            list.addView(row().apply {
                setPadding(dp(10), dp(10), dp(14), dp(10))
                background = ripple(if (active) accentSurface else Color.TRANSPARENT, 18)
                isFocusable = true
                contentDescription = item
                val initial = item.substringAfterLast('/').firstOrNull { it.isLetterOrDigit() }?.uppercaseChar() ?: '•'
                addView(label(initial.toString(), 16, if (active) Color.WHITE else accent, true).apply {
                    gravity = Gravity.CENTER
                    background = if (active) GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(fillStart, fillEnd))
                        .apply { shape = GradientDrawable.OVAL } else GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(accentSurface) }
                }, LinearLayout.LayoutParams(dp(36), dp(36)))
                val names = column().apply { setPadding(dp(12), 0, dp(8), 0) }
                names.addView(label(item.substringAfterLast('/'), 16, if (active) accent else textColor, true).apply {
                    maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE })
                if ('/' in item) names.addView(label(item.substringBeforeLast('/'), 12, muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                else if (active) names.addView(label("Modèle actuel", 12, accent))
                addView(names, LinearLayout.LayoutParams(0, -2, 1f))
                if (active) addView(icon(Glyph.CHECK, accent), LinearLayout.LayoutParams(dp(22), dp(22)))
                setOnClickListener { dialog.dismiss(); pick(item) }
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
        }
    }
    if (items.size > 6) sheet.addView(input(filterHint).apply {
        background = fieldBackground(22)
        setCompoundDrawablesRelativeWithIntrinsicBounds(GlyphDrawable(Glyph.SEARCH, muted, dp(20)), null, null, null)
        compoundDrawablePadding = dp(10)
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = fill(text?.toString().orEmpty())
            override fun afterTextChanged(text: Editable?) = Unit
        })
    }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(14), 0, dp(6)) })
    fill("")
    val maxHeight = (a.resources.displayMetrics.heightPixels * .55f).toInt()
    sheet.addView(ScrollView(a).apply { addView(list) },
        LinearLayout.LayoutParams(-1, minOf(maxHeight, items.size * dp(62) + dp(8))).apply { topMargin = dp(8) })
    extra?.let { (name, action) ->
        sheet.addView(button(name, glyph = Glyph.PLUS) { dialog.dismiss(); action() },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
    }
    dialog.setContentView(sheet)
    dialog.window?.apply {
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        setLayout(a.resources.displayMetrics.widthPixels, -2)
        setGravity(Gravity.BOTTOM)
        setDimAmount(.5f)
    }
    a.motion.sheetMotion(dialog, sheet)
    dialog.show()
}

internal fun Ui.ask(title: String, hint: String, limit: Int, done: (String) -> Unit) {
    val field = input(hint)
    field.filters = arrayOf(InputFilter.LengthFilter(limit))
    confirmSheet(Glyph.LINK, title, "", "Valider", extra = field) {
        field.text.toString().trim().takeIf(String::isNotBlank)?.let(done)
    }
}
