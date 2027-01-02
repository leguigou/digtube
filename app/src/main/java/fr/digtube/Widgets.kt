package fr.digtube

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.icu.text.CompactDecimalFormat
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import java.util.Locale
import kotlin.math.roundToInt

/** Forme d’une carte d’attente : un reflet lumineux la traverse en diagonale (rien si les animations sont réduites). */
internal fun <T : View> Ui.shimmer(view: T): T {
    if (a.motion.motionOff()) return view
    view.clipToOutline = true
    view.foreground = Shimmer(view, if (night) 0x24FFFFFF else 0x8CFFFFFF.toInt())
    return view
}

/** Pastilles grises de la taille exacte de la bande des chaînes, le temps de connaître l’ordre. */
internal fun Ui.stripPlaceholder(count: Int): View {
    val strip = row().apply { setPadding(0, dp(2), 0, dp(8)); gravity = Gravity.TOP }
    repeat(count) {
        strip.addView(column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(4), 0, dp(4), 0)
            addView(shimmer(View(context).apply {
                background = oval(surface)
            }), LinearLayout.LayoutParams(dp(50), dp(50)))
            addView(shimmer(View(context).apply { background = rounded(surface, PILL) }),
                LinearLayout.LayoutParams(dp(40), dp(9)).apply { topMargin = dp(6); bottomMargin = dp(2) })
        }, LinearLayout.LayoutParams(dp(66), -2))
    }
    return HorizontalScrollView(a).apply {
        isHorizontalScrollBarEnabled = false
        isEnabled = false
        contentDescription = "Chargement des chaînes"
        addView(strip)
        alpha = .7f
    }
}

/** Pastilles qui passent à la ligne, avec une icône. */
internal fun Ui.chipFlow(items: List<Pair<String, Glyph>>, action: (String) -> Unit): View {
    val width = a.resources.displayMetrics.widthPixels - dp(40)
    val wrap = column()
    var current = row().also { wrap.addView(it) }
    var used = 0
    val paint = Paint().apply { textSize = 14 * a.resources.displayMetrics.scaledDensity }
    items.forEach { (text, glyph) ->
        val shown = if (text.length > 28) text.take(27) + "…" else text
        val chip = label(shown, 14, textColor, true).apply {
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(40)
            setPadding(dp(12), 0, dp(14), 0)
            background = RippleDrawable(ColorStateList.valueOf(0x263446a3),
                GradientDrawable().apply { setColor(surface); cornerRadius = dp(18).toFloat(); setStroke(dp(1), line) }, null)
            startGlyph(GlyphDrawable(glyph, if (glyph == Glyph.SPARK) accent else muted, dp(16)), dp(6))
            onTap { action(text) }
        }
        val size = paint.measureText(shown).toInt() + dp(12 + 14 + 16 + 6 + 8)
        if (used > 0 && used + size > width) {
            current = row().also { wrap.addView(it) }
            used = 0
        }
        current.addView(chip, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, dp(4), dp(8), dp(4)) })
        used += size
    }
    return wrap
}

internal fun Ui.sectionLink(title: String, glyph: Glyph, detail: String? = null, open: () -> Unit) {
    val link = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(54)
        setPadding(dp(12), dp(6), dp(12), dp(6))
        background = ripple(surface, 12)
        contentDescription = listOfNotNull(title, detail).joinToString(" · ")
        onTap { open() }
    }
    link.addView(icon(glyph, accent), LinearLayout.LayoutParams(dp(23), dp(23)))
    link.addView(column().apply {
        setPadding(dp(12), 0, dp(8), 0)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(label(title, 16, textColor, true).apply { lines(2) })
        detail?.let { addView(label(it, 13, muted)) }
    }, LinearLayout.LayoutParams(0, -2, 1f))
    link.addView(icon(Glyph.CHEVRON, muted), LinearLayout.LayoutParams(dp(18), dp(18)))
    a.body.addView(link, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
}

internal fun Ui.settingsCard(detail: String?, content: (LinearLayout) -> Unit) {
    val box = column().apply {
        background = rounded(card, 24)
        setPadding(dp(18), dp(16), dp(18), dp(14))
    }
    if (detail != null) box.addView(label(detail, 14, muted).apply { setPadding(0, 0, 0, dp(12)) })
    content(box)
    a.body.addView(box, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(1), dp(8), dp(1), dp(8)) })
}

internal fun Ui.settingSwitch(title: String, value: Boolean, change: (Boolean) -> Unit) =
    Switch(a).apply {
        text = title
        textSize = 16f
        setTextColor(textColor)
        isChecked = value
        minHeight = dp(52)
        switchPadding = dp(12)
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        thumbTintList = ColorStateList(states, intArrayOf(accent, muted))
        trackTintList = ColorStateList(states, intArrayOf(
            ColorUtils.setAlphaComponent(accent, 92), line))
        setOnCheckedChangeListener { _, checked -> change(checked) }
    }

internal fun Ui.choiceBackground(selected: Boolean) = GradientDrawable().apply {
    setColor(if (selected) accentSurface else surface)
    cornerRadius = dp(18).toFloat()
    setStroke(dp(if (selected) 2 else 1), if (selected) accent else line)
}

/** Sélecteur en gélules de largeur égale, la gélule active en dégradé. */
internal fun Ui.segmented(names: List<String>, selected: Int, minTouchHeight: Int = 40, choose: (Int) -> Unit) {
    val bar = row().apply { background = rounded(surface, PILL); setPadding(dp(4), dp(4), dp(4), dp(4)) }
    names.forEachIndexed { index, name ->
        val active = index == selected
        bar.addView(label(name, 13, if (active) onAccent else textColor, true).apply {
            gravity = Gravity.CENTER
            lines(1)
            minHeight = dp(minTouchHeight)
            setPadding(dp(6), 0, dp(6), 0)
            background = if (active) brandRounded(PILL) else ripple(Color.TRANSPARENT, PILL)
            isFocusable = true
            isSelected = active
            setOnClickListener { if (!active) choose(index) }
        }, LinearLayout.LayoutParams(0, -2, 1f))
    }
    a.body.addView(bar, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(6), 0, dp(8)) })
}

internal fun Ui.chipRow(vararg chips: View): View {
    val line = row().apply { setPadding(0, dp(2), 0, dp(2)) }
    chips.forEach { line.addView(it) }
    return HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(line) }
}

internal fun Ui.countLabel(count: Long, one: String, many: String): String {
    val formatter = CompactDecimalFormat.getInstance(Locale.FRENCH,
        CompactDecimalFormat.CompactStyle.SHORT)
    return "${formatter.format(count)} ${if (count <= 1) one else many}"
}

internal fun Ui.pillAction(glyph: Glyph, text: String, ink: Int = textColor, action: (TextView) -> Unit): TextView =
    label(text, 14, textColor, true).apply {
        gravity = Gravity.CENTER
        minHeight = dp(40)
        setPadding(dp(14), 0, dp(16), 0)
        background = ripple(surface, 18)
        isFocusable = true
        startGlyph(GlyphDrawable(glyph, ink, dp(18)), dp(7))
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) }
        setOnClickListener { action(this) }
    }

internal fun Ui.updatePill(view: TextView, glyph: Glyph, text: String, ink: Int) {
    view.text = text
    view.setCompoundDrawablesRelativeWithIntrinsicBounds(GlyphDrawable(glyph, ink, dp(18)), null, null, null)
}

internal fun Ui.chip(text: String, selected: Boolean, action: () -> Unit): TextView = label(text, 14, if (selected) ground else textColor, true).apply {
    gravity = Gravity.CENTER
    minHeight = dp(36)
    setPadding(dp(16), 0, dp(16), 0)
    background = ripple(if (selected) textColor else surface, 12)
    isFocusable = true
    isSelected = selected
    layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) }
    setOnClickListener { if (!selected) action() }
}

/** Onglets horizontaux soulignés, comme sur une page de chaîne. */
internal fun Ui.tabs(names: List<String>, selected: Int, choose: (Int) -> Unit): View {
    val strip = row()
    names.forEachIndexed { index, name ->
        val active = index == selected
        val cell = column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            isFocusable = true
            isSelected = active
            background = ripple(Color.TRANSPARENT, 12)
            setPadding(dp(14), dp(12), dp(14), 0)
            setOnClickListener { if (!active) choose(index) }
        }
        cell.addView(label(name, 16, if (active) textColor else muted, active))
        cell.addView(View(a).apply {
            background = if (active) GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(accent, accentEnd)).apply {
                cornerRadius = dp(PILL).toFloat()
            } else null
        }, LinearLayout.LayoutParams(-1, dp(3)).apply { topMargin = dp(10) })
        strip.addView(cell)
    }
    val scroller = HorizontalScrollView(a).apply {
        isHorizontalScrollBarEnabled = false
        addView(strip)
    }
    // La barre est reconstruite à chaque changement d’onglet : on la replace sur l’onglet choisi avant le premier
    // affichage, sinon elle revenait sur « Accueil » (glissement visible).
    scroller.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            if (scroller.width == 0) return true
            scroller.viewTreeObserver.removeOnPreDrawListener(this)
            val cell = strip.getChildAt(selected) ?: return true
            val target = (cell.left - (scroller.width - cell.width) / 2).coerceIn(0, maxOf(0, strip.width - scroller.width))
            if (target != scroller.scrollX) { scroller.scrollTo(target, 0); return false }
            return true
        }
    })
    return column().apply {
        addView(scroller)
        addView(rule())
    }
}

internal fun Ui.tile(glyph: Glyph, name: String, action: () -> Unit) = column().apply {
    gravity = Gravity.CENTER
    background = ripple(card, 18)
    elevation = dp(1).toFloat()
    setPadding(dp(4), dp(14), dp(4), dp(12))
    isFocusable = true
    contentDescription = if (name == "Lien") "Ouvrir un lien YouTube" else name
    setOnClickListener { action() }
    a.motion.pressable(this)
    a.motion.cascade(this)
    addView(FrameLayout(context).apply {
        background = brandRounded(12, GradientDrawable.Orientation.TL_BR)
        addView(icon(glyph, Color.WHITE), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
    }, LinearLayout.LayoutParams(dp(42), dp(42)))
    addView(label(name, 13, textColor, true).apply {
        gravity = Gravity.CENTER
        lines(1)
        setPadding(0, dp(8), 0, 0)
        decorative()
    })
}

internal fun Ui.sectionHeader(parent: LinearLayout, title: String, count: String?, more: (() -> Unit)?) {
    val head = row().apply { setPadding(0, dp(8), 0, dp(4)) }
    head.addView(label(title, 18, textColor, true).apply { typeface = Typeface.create("sans-serif", Typeface.BOLD) })
    if (count != null) head.addView(label(count, 13, muted, true).apply { setPadding(dp(8), 0, 0, 0) })
    head.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
    if (more != null) head.addView(label("Tout voir", 14, accent, true).apply {
        setPadding(dp(10), dp(10), dp(4), dp(10))
        onTap { more() }
    })
    parent.addView(head)
}

internal fun Ui.empty(parent: LinearLayout, glyph: Glyph, text: String) {
    val box = row().apply {
        background = rounded(surface, 18)
        setPadding(dp(16), dp(14), dp(16), dp(14))
    }
    box.addView(icon(glyph, accent), LinearLayout.LayoutParams(dp(24), dp(24)))
    box.addView(label(text, 14, muted).apply { setPadding(dp(12), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
    parent.addView(box, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(6), 0, dp(6)) })
}

internal fun Ui.gradientText(view: TextView): TextView = view.apply {
    addOnLayoutChangeListener { v, left, _, right, _, _, _, _, _ ->
        (v as TextView).paint.shader = LinearGradient(0f, 0f, (right - left).toFloat(), 0f,
            accent, accentEnd, Shader.TileMode.CLAMP)
        v.invalidate()
    }
}

internal class MediaFrame(context: Context, private val ratio: Float, private val minHeight: Int = 0,
                               private val maxHeight: Int = Int.MAX_VALUE) : FrameLayout(context) {
    /** Hauteur imposée (aperçu passé en portrait, ou en cours d’animation) ; null : hauteur selon [ratio]. */
    var fixedHeight: Int? = null
        set(value) { if (field != value) { field = value; requestLayout() } }
    /** Hauteur au format d’origine pour une largeur donnée. */
    fun naturalHeight(width: Int) = (width / ratio).roundToInt().coerceIn(minHeight, maxHeight)
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val desired = fixedHeight ?: naturalHeight(width)
        val height = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY)
            MeasureSpec.getSize(heightMeasureSpec) else resolveSize(desired, heightMeasureSpec)
        super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
    }
}

internal fun Ui.icon(glyph: Glyph, ink: Int) = ImageView(a).apply {
    setImageDrawable(GlyphDrawable(glyph, ink))
    scaleType = ImageView.ScaleType.FIT_XY
    decorative()
}

internal fun Ui.iconButton(glyph: Glyph, name: String, ink: Int = textColor,
                       action: (() -> Unit)? = null) = FrameLayout(a).apply {
    layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
    addView(icon(glyph, ink), FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
    background = ripple(Color.TRANSPARENT, 12)
    contentDescription = name
    isFocusable = true
    action?.let { run -> setOnClickListener { view -> a.motion.tapped = view; run() } }
}

internal fun Ui.ripple(base: Int, radius: Int) = RippleDrawable(
    ColorStateList.valueOf(0x263446a3), rounded(base, radius), rounded(-1, radius)
)

internal fun Ui.rule() = View(a).apply {
    setBackgroundColor(a.getColor(R.color.line))
    layoutParams = LinearLayout.LayoutParams(-1, dp(1))
}

internal fun Ui.section(parent: LinearLayout, title: String, detail: String?) {
    parent.addView(label(title, 20, textColor, true).apply {
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        setPadding(0, dp(6), 0, 0)
    })
    if (detail != null) {
        val copy = label(detail, 16, muted)
        copy.setPadding(0, dp(4), 0, dp(8))
        parent.addView(copy)
    }
}

internal fun Ui.column() = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }

internal fun Ui.row() = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

internal fun Ui.gap(parent: LinearLayout) { parent.addView(View(a), LinearLayout.LayoutParams(1, dp(14))) }

/**
 * Bloc de chargement animé : le badge DigTube rebondit avec sa ronde de cœurs et d’étincelles, une phrase
 * change toutes les deux secondes, et des cartes fantômes traversées d’un reflet annoncent le contenu dessous.
 */
internal fun Ui.funLoader(messages: List<String>, skeletons: Int = 0, compact: Boolean = false): LinearLayout {
    val box = column().apply {
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(0, dp(if (compact) 6 else 18), 0, dp(8))
        contentDescription = messages.first()
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }
    box.addView(FunLoader(a, intArrayOf(accent, accentEnd, heart, 0xFFFFC94D.toInt(), a.getColor(R.color.sparkle)),
        textColor, compact))
    val caption = label(messages.first(), if (compact) 13 else 16, muted, true).apply { gravity = Gravity.CENTER }
    box.addView(caption, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(2) })
    var step = 0
    val rotate = object : Runnable {
        override fun run() {
            if (!box.isAttachedToWindow || messages.size < 2) return
            caption.animate().alpha(0f).translationY(-dp(6).toFloat()).setDuration(180).withEndAction {
                step = (step + 1) % messages.size
                caption.text = messages[step]
                caption.translationY = dp(6).toFloat()
                caption.animate().alpha(1f).translationY(0f).setDuration(220).start()
            }.start()
            box.postDelayed(this, 2000)
        }
    }
    box.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) { box.postDelayed(rotate, 2000) }
        override fun onViewDetachedFromWindow(view: View) { box.removeCallbacks(rotate) }
    })
    repeat(skeletons) { index ->
        val card = column().apply { setPadding(0, dp(if (index == 0) 18 else 14), 0, 0) }
        val tone = if (night) surface else line
        // Même gabarit qu’une vraie carte : image 16:9, puis avatar rond et deux lignes de texte.
        // Un reflet lumineux balaie toutes les formes ensemble, en diagonale.
        card.addView(shimmer(MediaFrame(a, 16f / 9f).apply { background = rounded(tone, 18) }), LinearLayout.LayoutParams(-1, -2))
        val meta = row().apply { gravity = Gravity.TOP; setPadding(0, dp(12), 0, 0) }
        meta.addView(shimmer(View(a).apply {
            background = oval(tone)
        }), LinearLayout.LayoutParams(dp(36), dp(36)))
        val lines = column().apply { setPadding(dp(12), dp(2), dp(40), 0) }
        lines.addView(shimmer(View(a).apply { background = rounded(tone, PILL) }), LinearLayout.LayoutParams(-1, dp(14)))
        lines.addView(shimmer(View(a).apply { background = rounded(tone, PILL) }),
            LinearLayout.LayoutParams(dp(150), dp(12)).apply { topMargin = dp(8) })
        meta.addView(lines, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(meta)
        box.addView(card, LinearLayout.LayoutParams(-1, -2))
    }
    return box
}

internal fun Ui.label(value: String, size: Int, ink: Int, bold: Boolean = false) = TextView(a).apply {
    text = value
    textSize = size.toFloat()
    setTextColor(ink)
    if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
}

/** Bouton pilule : dégradé pour l’action principale, teinte douce sinon, icône facultative. */
internal fun Ui.button(value: String, primary: Boolean = false, glyph: Glyph? = null, action: () -> Unit): Button =
    object : Button(a) {
        // Bouton désactivé (vérification en cours…) : tout le bouton s’estompe, le texte garde sa couleur.
        // Avant, seul le texte passait en gris et devenait illisible sur le dégradé violet-rose.
        override fun setEnabled(enabled: Boolean) {
            super.setEnabled(enabled)
            alpha = if (enabled) 1f else .55f
        }
    }.apply {
        text = value
        textSize = 14f
        isAllCaps = false
        letterSpacing = 0f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        gravity = Gravity.CENTER
        // Un libellé de bouton tient toujours sur une ligne (évite « Se déconne / cter »).
        lines(1)
        minHeight = dp(46)
        minimumHeight = dp(46)
        minWidth = dp(48)
        minimumWidth = dp(48)
        setPadding(dp(if (glyph != null) 16 else 20), 0, dp(20), 0)
        val ink = if (primary) onAccent else textColor
        setTextColor(ink)
        val base = if (primary) brandRounded(PILL) else rounded(surface, PILL)
        background = RippleDrawable(
            ColorStateList.valueOf(0x33ffffff), base, rounded(-1, PILL))
        if (glyph != null) {
            startGlyph(GlyphDrawable(glyph, ink, dp(18)), dp(8))
        }
        stateListAnimator = null
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(2), dp(5), dp(6), dp(5)) }
        setOnClickListener { a.motion.tapped = this; action() }
    }

internal fun Ui.input(hintText: String, value: String = "") = EditText(a).apply {
    hint = hintText
    setText(value)
    setSingleLine(true)
    setTextColor(textColor)
    setHintTextColor(muted)
    textSize = 16f
    minHeight = dp(52)
    background = fieldBackground(16)
    setPadding(dp(16), dp(14), dp(16), dp(14))
    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(6), 0, dp(6)) }
}

internal fun Ui.rounded(color: Int, radius: Int) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dp(radius).toFloat()
    // En sombre, les cartes se détachent du fond par un fin liseré plutôt que par une ombre.
    if (color == card && night) setStroke(dp(1), line)
}

/** Fond de champ : liseré discret, liseré violet quand le champ a le focus. */
internal fun Ui.fieldBackground(radius: Int) = StateListDrawable().apply {
    val focused = GradientDrawable().apply { setColor(surface); cornerRadius = dp(radius).toFloat(); setStroke(dp(2), accent) }
    addState(intArrayOf(android.R.attr.state_focused), focused)
    addState(intArrayOf(android.R.attr.state_activated), focused)
    addState(intArrayOf(), GradientDrawable().apply {
        setColor(surface); cornerRadius = dp(radius).toFloat(); setStroke(dp(1), line)
    })
}

internal fun Ui.notice(message: String, short: Boolean = false) =
    Toast.makeText(a, message, if (short) Toast.LENGTH_SHORT else Toast.LENGTH_LONG).show()

internal fun Ui.oval(color: Int) = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }

/** Dégradé de la marque (fonds pleins), du coin haut gauche au coin bas droit. */
private fun Ui.brandGradient(orientation: GradientDrawable.Orientation) = GradientDrawable(orientation, intArrayOf(fillStart, fillEnd))

internal fun Ui.brandOval() = brandGradient(GradientDrawable.Orientation.TL_BR).apply { shape = GradientDrawable.OVAL }

internal fun Ui.brandRounded(radius: Int, orientation: GradientDrawable.Orientation = GradientDrawable.Orientation.LEFT_RIGHT) =
    brandGradient(orientation).apply { cornerRadius = dp(radius).toFloat() }

/** [count] lignes au plus, puis « … ». */
internal fun TextView.lines(count: Int) { maxLines = count; ellipsize = TextUtils.TruncateAt.END }

internal fun TextView.startGlyph(glyph: GlyphDrawable, padding: Int) {
    setCompoundDrawablesRelativeWithIntrinsicBounds(glyph, null, null, null)
    compoundDrawablePadding = padding
}

/** Vue qui réagit à l’appui et que l’on atteint aussi au clavier. */
internal fun View.onTap(action: (View) -> Unit) { isFocusable = true; setOnClickListener(action) }

/** Décor : ignoré par le lecteur d’écran. */
internal fun View.decorative() { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }

/** Coupe le contenu à la forme du fond (coins arrondis). */
internal fun View.clipToBackground() { outlineProvider = ViewOutlineProvider.BACKGROUND; clipToOutline = true }

/** [moved] pendant le glissement, [released] avec la valeur choisie au relâchement. */
internal fun SeekBar.onSlide(moved: (Int) -> Unit, released: (Int) -> Unit) =
    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) = moved(progress)
        override fun onStartTrackingTouch(bar: SeekBar) = Unit
        override fun onStopTrackingTouch(bar: SeekBar) = released(bar.progress)
    })
