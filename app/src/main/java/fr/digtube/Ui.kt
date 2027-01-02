package fr.digtube

import android.content.res.Configuration

/** Couleurs du thème et conversions communes. Les écrans en héritent ; les composants sont des extensions (Widgets.kt, Sheets.kt). */
internal open class Ui(val a: MainActivity) {
    val night get() =
        (a.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    val ground get() = a.getColor(R.color.ground)
    val surface get() = a.getColor(R.color.surface)
    val textColor get() = a.getColor(R.color.ink)
    val muted get() = a.getColor(R.color.muted)
    val accent get() = a.getColor(R.color.accent)
    val accentEnd get() = a.getColor(R.color.accent_end)
    val card get() = a.getColor(R.color.card)
    val heart get() = a.getColor(R.color.heart)
    val onAccent get() = a.getColor(R.color.on_accent)
    /**
     * Dégradé des fonds pleins qui portent un texte ou une icône blanche (capsule, boutons, pastilles, tuiles) :
     * plus soutenu que [accent] → [accentEnd], pour un contraste d’au moins 4,5:1 avec le blanc, en clair comme en sombre.
     * Les textes colorés, liserés et dégradés de texte gardent [accent] → [accentEnd].
     */
    val fillStart get() = a.getColor(R.color.fill_start)
    val fillEnd get() = a.getColor(R.color.fill_end)
    val accentSurface get() = a.getColor(R.color.accent_surface)
    val line get() = a.getColor(R.color.line)

    fun dp(value: Int) = (value * a.resources.displayMetrics.density + 0.5f).toInt()

    val library get() = a.library
}
