package fr.digtube

import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import androidx.core.graphics.ColorUtils
import androidx.core.widget.doAfterTextChanged
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

/** Rouvre la page Apparence après le redémarrage de l’activité qui applique le thème. */
internal var reopenAppearance = false

/** Rubriques des réglages, chacune sur sa propre page pour tout retrouver sans faire défiler. */
internal enum class SettingsPage(val title: String, val glyph: Glyph) {
    RECOMMENDATIONS("Mes recommandations", Glyph.SPARK),
    PLAYBACK("Lecture vidéo", Glyph.PLAY),
    AI("Assistant IA", Glyph.STUDIO),
    DATA("Historique et données", Glyph.HISTORY),
    STORAGE("Stockage et cache", Glyph.LIST),
    APPEARANCE("Apparence", Glyph.IMAGE),
    PERFORMANCE("Performances", Glyph.SPEED),
    UPDATES("Mises à jour", Glyph.DOWNLOAD),
    API("Clé YouTube Data API", Glyph.LINK),
    ERASE("Effacer mes J’aime", Glyph.TRASH)
}

internal data class KeyResult(val ok: Boolean, val title: String, val detail: String?)

/** Écran Réglages : menu, recherche et pages. */
internal class SettingsScreen(a: MainActivity) : Ui(a) {
    var settingsOrigin = Screen.HOME
    var settingsOffset = 0
    var settingsPage: SettingsPage? = null

    /** Ouvre les réglages sur leur menu ou directement sur une rubrique. */
    fun openSettings(page: SettingsPage? = null) {
        if (a.screen != Screen.SETTINGS) {
            settingsOrigin = a.screen.takeIf { it == Screen.CHANNELS || it == Screen.LIBRARY } ?: Screen.HOME
            settingsOffset = if (settingsOrigin == a.screen) a.pageScroll.readingOrigin?.scrollY ?: 0 else 0
        }
        settingsPage = page
        a.show(Screen.SETTINGS)
    }

    fun settings() {
        when (settingsPage) {
            null -> settingsMenu()
            SettingsPage.RECOMMENDATIONS -> settingsCard("Ajuste les suggestions et choisis ce qui apparaît dans ton fil.", ::tuningControls)
            SettingsPage.PLAYBACK -> settingsCard(null, ::playbackControls)
            SettingsPage.DATA -> settingsCard("Ces données sont enregistrées sur ce téléphone.", a.dataTransfer::dataControls)
            SettingsPage.STORAGE -> settingsCard("Tu peux vider les caches en gardant tes J’aime, tes abonnements et ton historique.", a.storageSettings::storageControls)
            SettingsPage.AI -> settingsCard("Choisis un modèle et les données qu’il peut utiliser pour te suggérer des vidéos et des chaînes.", a.aiSettings::aiControls)
            SettingsPage.APPEARANCE -> settingsCard(null, ::appearanceControls)
            SettingsPage.PERFORMANCE -> settingsCard(null) { box ->
                a.diagnosticsPanel.diagnosticControls(box)
                box.addView(label("Détail des écrans", 18, textColor, true).apply { setPadding(0, dp(22), 0, dp(4)) })
                val results = column()
                fun refresh() {
                    results.removeAllViews()
                    if (library.showTimings) a.diagnosticsPanel.storageTimingsBox(results)
                }
                box.addView(settingSwitch("Mesurer l’affichage des écrans", library.showTimings) {
                    library.showTimings = it
                    refresh()
                })
                box.addView(label("Une bulle indique le délai d’affichage de chaque écran. Reviens ici après quelques lectures pour consulter les temps d’accès à l’historique.", 14, muted)
                    .apply { setPadding(0, dp(4), 0, dp(12)) })
                box.addView(results)
                refresh()
            }
            SettingsPage.UPDATES -> {
                val updates = column()
                settingsCard(null) { box -> box.addView(updates) }
                a.updatePanel.attach(updates)
            }
            SettingsPage.API -> settingsCard("La clé sert à la recherche, aux tris, aux playlists et aux images des chaînes. Les liens vidéo directs fonctionnent sans clé.") { box ->
                val key = input("Clé API", library.apiKey)
                key.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                box.addView(key)
                val result = column()
                val actions = row()
                actions.addView(button("Enregistrer", true, Glyph.CHECK) {
                    val value = key.text.toString().trim()
                    library.apiKey = value
                    a.feedLoader.feedCache = null
                    a.home.discoveryCache = null
                    a.searchScreen.query = ""; a.searchScreen.shortQuery = ""
                    a.searchScreen.searchResults = Page(emptyList()); a.searchScreen.shortResults = Page(emptyList())
                    if (value.isBlank()) {
                        notice("Clé supprimée.")
                        showKeyResult(result, null)
                    } else {
                        testKey(value, result, saved = true)
                    }
                })
                actions.addView(button("Tester la clé", glyph = Glyph.SPARK) {
                    testKey(key.text.toString().trim(), result, saved = false)
                })
                box.addView(HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(actions) })
                box.addView(result)
                box.addView(button("Documentation", glyph = Glyph.EXTERNAL) {
                    a.openExternal(Uri.parse("https://developers.google.com/youtube/v3/getting-started"))
                })
                box.addView(label("Si ta clé est restreinte aux applications Android dans Google Cloud, autorise le paquet " +
                    "${a.packageName} avec l’empreinte SHA-1 ${signingSha1()?.chunked(2)?.joinToString(":") ?: "inconnue"}.", 12, muted).apply {
                    setPadding(dp(4), dp(6), dp(4), 0)
                    setTextIsSelectable(true)
                })
            }
            SettingsPage.ERASE -> settingsCard("Cette action retire les J’aime de toutes tes vidéos et chaînes sur ce téléphone.") { box ->
                box.addView(button("Effacer mes J’aime", glyph = Glyph.TRASH) {
                    confirmSheet(Glyph.TRASH, "Effacer tous tes J’aime ?",
                        "Pense à exporter tes données avant. Cette action ne peut pas être annulée.", "Effacer", danger = true) {
                        library.clearHistory()
                        a.worker.execute { a.feedLoader.channelIndex.rememberHead(emptyList()) }
                        a.feedLoader.feedCache = null
                        notice("J’aime effacés.")
                        openSettings()
                    }
                })
            }
        }
    }

    /** Teste la clé saisie avec une requête minimale et affiche un verdict compréhensible. */
    fun testKey(value: String, result: LinearLayout, saved: Boolean) {
        if (value.isBlank()) { showKeyResult(result, KeyResult(false, "Saisis une clé avant de la tester.", null)); return }
        result.removeAllViews()
        val waiting = row().apply { setPadding(dp(4), dp(10), 0, dp(4)) }
        waiting.addView(ProgressBar(a).apply {
            indeterminateTintList = ColorStateList.valueOf(accent)
        }, LinearLayout.LayoutParams(dp(22), dp(22)))
        waiting.addView(label(if (saved) "Clé enregistrée, test en cours…" else "Test en cours…", 14, muted).apply { setPadding(dp(10), 0, 0, 0) })
        result.addView(waiting)
        val catalog = Catalog(value)
        a.loadQuietly({ catalog.testKey() }, failed = { error -> showKeyResult(result, keyVerdict(error, saved)) }) {
            showKeyResult(result, KeyResult(true, if (saved) "Clé enregistrée et fonctionnelle." else "La clé fonctionne.",
                "YouTube Data API a répondu correctement."))
        }
    }

    private fun keyVerdict(error: Throwable, saved: Boolean): KeyResult {
        val prefix = if (saved) "Clé enregistrée, mais elle ne fonctionne pas : " else ""
        val failure = error as? GoogleHttpFailure
        val technical = failure?.let { listOfNotNull("HTTP ${it.status}", it.reason, it.detail).joinToString(" · ") }
            ?: "${error.javaClass.simpleName} : ${error.message ?: "sans message"}"
        val reason = failure?.reason.orEmpty()
        val message = failure?.detail.orEmpty()
        val title = when {
            failure == null -> "pas de connexion à YouTube. Vérifie le réseau et réessaie."
            reason == "keyInvalid" || message.contains("API key not valid", true) || reason == "API_KEY_INVALID" ->
                "la clé est invalide. Vérifie qu’elle est copiée en entier, sans espace."
            reason in setOf("accessNotConfigured", "SERVICE_DISABLED") ->
                "YouTube Data API v3 n’est pas activée dans le projet Google Cloud de cette clé."
            reason in setOf("quotaExceeded", "dailyLimitExceeded", "rateLimitExceeded", "RATE_LIMIT_EXCEEDED") ->
                "la clé est valide mais son quota du jour est épuisé. Il se renouvelle vers 9 h (minuit, heure du Pacifique)."
            reason == "API_KEY_ANDROID_APP_BLOCKED" ->
                "la clé est restreinte à d’autres applis Android. Ajoute DigTube avec le paquet et le SHA-1 indiqués ci-dessous."
            reason in setOf("ipRefererBlocked", "API_KEY_HTTP_REFERRER_BLOCKED", "API_KEY_IP_ADDRESS_BLOCKED") ->
                "la clé est restreinte aux sites web ou aux adresses IP. Choisis « Applications Android » ou « Aucune » dans ses restrictions."
            reason == "API_KEY_SERVICE_BLOCKED" ->
                "la clé n’autorise pas YouTube Data API v3. Ajoute cette API dans les restrictions de la clé."
            failure.status == 403 -> "Google refuse l’accès avec cette clé. Vérifie ses restrictions dans Google Cloud."
            else -> "YouTube a répondu avec une erreur inattendue."
        }
        return KeyResult(false, (prefix + title).replaceFirstChar { it.uppercase(Locale.FRENCH) }, technical)
    }

    fun showKeyResult(result: LinearLayout, verdict: KeyResult?) {
        result.removeAllViews()
        verdict ?: return
        val ink = if (verdict.ok) 0xff1e9e5a.toInt() else heart
        val box = row().apply {
            gravity = Gravity.TOP
            background = rounded(if (verdict.ok) 0x1f1e9e5a else 0x1ff0306b, 18)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        box.addView(icon(if (verdict.ok) Glyph.CHECK else Glyph.CLOSE, ink), LinearLayout.LayoutParams(dp(22), dp(22)))
        val copy = column().apply { setPadding(dp(10), 0, 0, 0) }
        copy.addView(label(verdict.title, 14, textColor, true))
        verdict.detail?.let {
            copy.addView(label(it, 12, muted).apply {
                typeface = Typeface.MONOSPACE
                setTextIsSelectable(true)
                setPadding(0, dp(4), 0, 0)
            })
        }
        box.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        result.addView(box, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(8), 0, dp(4)) })
        if (verdict.ok) a.motion.pop(box)
    }

    /** Empreinte SHA-1 du certificat de l’APK, en hexadécimal majuscule sans séparateur. */
    fun signingSha1(): String? = runCatching {
        val info = a.packageManager.getPackageInfo(a.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val signer = info.signingInfo?.apkContentsSigners?.firstOrNull() ?: return null
        MessageDigest.getInstance("SHA-1").digest(signer.toByteArray()).joinToString("") { "%02X".format(it) }
    }.getOrNull()

    fun settingTint(page: SettingsPage): Int = when (page) {
        SettingsPage.ERASE -> if (night) heart else 0xffba174d.toInt()
        SettingsPage.PLAYBACK, SettingsPage.STORAGE, SettingsPage.UPDATES ->
            if (night) 0xff66d9c4.toInt() else 0xff087766.toInt()
        SettingsPage.APPEARANCE, SettingsPage.AI -> if (night) accentEnd else 0xffb32c79.toInt()
        SettingsPage.DATA -> if (night) 0xff8fbfff.toInt() else 0xff295ec4.toInt()
        else -> accent
    }

    private fun illustratedSetting(page: SettingsPage, summary: String, art: Int, open: () -> Unit): View {
        val tint = settingTint(page)
        val base = if (night) accentSurface else card
        val compact = a.resources.configuration.screenWidthDp < 360 || a.resources.configuration.fontScale > 1.3f
        return row().apply {
            isFocusable = true
            contentDescription = "${page.title}, $summary"
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(
                ColorUtils.blendARGB(card, tint, if (night) .12f else .04f),
                ColorUtils.blendARGB(base, tint, if (night) .26f else .17f)
            )).apply { cornerRadius = dp(18).toFloat() }
            foreground = ripple(Color.TRANSPARENT, 18)
            setPadding(dp(16), dp(6), dp(10), dp(6))
            addView(column().apply {
                setPadding(0, dp(6), 0, dp(6))
                addView(label(page.title, 16, textColor, true))
                addView(label(summary, 13, if (night) 0xffdad6eb.toInt() else 0xff515268.toInt()).apply {
                    setPadding(0, dp(3), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(ImageView(context).apply {
                setImageResource(art)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(if (compact) 62 else 96), dp(68)))
            addView(icon(Glyph.CHEVRON, tint), LinearLayout.LayoutParams(dp(18), dp(18)))
            setOnClickListener { open() }
            a.motion.pressable(this, .98f)
        }
    }

    private fun settingsMenu() {
        val version = a.packageManager.getPackageInfo(a.packageName, 0).versionName
        val theme = when (library.appearance) { 1 -> "clair"; 2 -> "sombre"; else -> "automatique" }
        val playback = if (library.directPlayback) "Lecture directe · ${library.directQuality}p" else "Lecteur YouTube"
        val budget = MediaBudget.current(a)
        val summaries = mapOf(
            SettingsPage.RECOMMENDATIONS to "Accueil, Shorts et centres d’intérêt",
            SettingsPage.PLAYBACK to "$playback · cadrage des Shorts",
            SettingsPage.APPEARANCE to "Thème $theme · animations",
            SettingsPage.DATA to "Visionnages, sauvegarde et import",
            SettingsPage.STORAGE to "Limite du cache multimédia · ${budget.mb} Mo",
            SettingsPage.PERFORMANCE to if (Diagnostics.enabled) "Diagnostic actif" else "Diagnostic, fluidité et temps de lecture",
            SettingsPage.AI to library.ai.let { if (it.ready) "${it.providerName} · ${it.model}" else "Configurer un modèle et ses accès" },
            SettingsPage.API to if (library.apiKey.isBlank()) "Configurer la recherche YouTube" else "Clé enregistrée",
            SettingsPage.UPDATES to "Version installée · $version",
            SettingsPage.ERASE to "Vidéos et chaînes aimées"
        )
        val keywords = mapOf(
            SettingsPage.RECOMMENDATIONS to "fil algorithme découverte abonnements aperçus chaînes masquées durée shorts",
            SettingsPage.PLAYBACK to "shorts cadrage vidéo entière recadrage zoom remplir plein écran sponsorblock qualité capture captures image résolution pip miniature fenêtre flottante dossier",
            SettingsPage.APPEARANCE to "affichage clair lumineux sombre nuit couleurs largeur arrondis mouvement automatique auto",
            SettingsPage.DATA to "export restaurer favoris j’aime sauvegarder supprimer historique",
            SettingsPage.STORAGE to "espace mémoire vider nettoyage budget",
            SettingsPage.PERFORMANCE to "mesurer affichage écrans diagnostic lenteur historique sqlite ram réseau cache json rapport",
            SettingsPage.AI to "intelligence artificielle vision confidentialité modèle deepseek",
            SettingsPage.UPDATES to "apk téléchargement installer",
            SettingsPage.ERASE to "suppression supprimer likes favoris"
        )
        val illustrations = mapOf(
            SettingsPage.RECOMMENDATIONS to R.drawable.settings_picks,
            SettingsPage.PLAYBACK to R.drawable.settings_playback,
            SettingsPage.APPEARANCE to R.drawable.settings_appearance
        )
        val groups = listOf(
            "Ton expérience" to illustrations.keys.toList(),
            "Données et performances" to listOf(SettingsPage.DATA, SettingsPage.STORAGE, SettingsPage.PERFORMANCE),
            "Services et application" to listOf(SettingsPage.AI, SettingsPage.API, SettingsPage.UPDATES),
            "Suppression" to listOf(SettingsPage.ERASE)
        )
        val search = input("Rechercher un réglage").apply {
            background = rounded(card, 18)
            setCompoundDrawablesRelativeWithIntrinsicBounds(GlyphDrawable(Glyph.SEARCH, muted, dp(20)), null, null, null)
            compoundDrawablePadding = dp(10)
            imeOptions = EditorInfo.IME_ACTION_DONE
            setPadding(dp(16), dp(12), dp(48), dp(12))
        }
        val clear = iconButton(Glyph.CLOSE, "Effacer la recherche") { search.text.clear() }
        a.body.addView(FrameLayout(a).apply {
            addView(search, FrameLayout.LayoutParams(-1, -2))
            addView(clear, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.END or Gravity.CENTER_VERTICAL))
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        val results = column()
        a.body.addView(results)
        fun normalize(value: String) = Normalizer.normalize(value.lowercase(), Normalizer.Form.NFD)
            .filter { it.isLetterOrDigit() || it == ' ' }
        fun render(query: String) {
            clear.visibility = if (query.isEmpty()) View.GONE else View.VISIBLE
            results.removeAllViews()
            val terms = normalize(query).split(' ').filter(String::isNotEmpty)
            fun open(page: SettingsPage) {
                a.getSystemService(InputMethodManager::class.java)
                    .hideSoftInputFromWindow(search.windowToken, 0)
                openSettings(page)
            }
            groups.forEach { (heading, pages) ->
                val matches = pages.filter { page ->
                    val text = normalize("$heading ${page.title} ${summaries[page]} ${keywords[page].orEmpty()}")
                    terms.all { it in text }
                }
                if (matches.isEmpty()) return@forEach
                results.addView(label(heading, 14, muted, true).apply {
                    isAccessibilityHeading = true
                    setPadding(dp(8), dp(20), 0, dp(8))
                })
                if (query.isBlank() && pages.all { it in illustrations }) {
                    matches.forEachIndexed { index, page ->
                        val tile = illustratedSetting(page, summaries.getValue(page), illustrations.getValue(page)) { open(page) }
                        results.addView(tile, LinearLayout.LayoutParams(-1, -2).apply { if (index > 0) topMargin = dp(8) })
                    }
                    return@forEach
                }
                val group = column().apply {
                    background = rounded(card, 18)
                    clipToOutline = true
                }
                matches.forEachIndexed { index, page ->
                    if (index > 0) group.addView(View(a).apply { setBackgroundColor(line) },
                        LinearLayout.LayoutParams(-1, 1).apply { setMargins(dp(68), 0, dp(16), 0) })
                    val tint = settingTint(page)
                    val summary = summaries.getValue(page)
                    val item = row().apply {
                        setPadding(dp(14), dp(12), dp(12), dp(12))
                        background = ripple(Color.TRANSPARENT, 12)
                        isFocusable = true
                        contentDescription = "${page.title}, $summary"
                        setOnClickListener { open(page) }
                    }
                    item.addView(FrameLayout(a).apply {
                        val soft = ColorUtils.setAlphaComponent(tint, if (night) 67 else 43)
                        background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                            intArrayOf(soft, ColorUtils.setAlphaComponent(tint, 14)))
                            .apply { cornerRadius = dp(12).toFloat() }
                        addView(icon(page.glyph, tint), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
                    }, LinearLayout.LayoutParams(dp(40), dp(40)))
                    item.addView(column().apply {
                        setPadding(dp(14), 0, dp(6), 0)
                        addView(label(page.title, 16, if (page == SettingsPage.ERASE) tint else textColor, true))
                        addView(label(summary, 13, muted).apply { setPadding(0, dp(2), 0, 0) })
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    item.addView(icon(Glyph.CHEVRON, muted), LinearLayout.LayoutParams(dp(18), dp(18)))
                    group.addView(item)
                }
                results.addView(group)
            }
            if (results.childCount == 0) results.addView(label("Aucun réglage trouvé. Essaie un autre mot.", 14, muted)
                .apply { gravity = Gravity.CENTER; setPadding(dp(12), dp(24), dp(12), dp(24)) })
        }
        search.doAfterTextChanged { render(it.toString()) }
        render("")
    }

    /** Carte en relief avec la même scène dans les deux palettes. */
    private fun themeSample(mode: Int) = object : View(a) {
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
        private val landscape = requireNotNull(context.getDrawable(R.drawable.short_framing)).apply {
            setBounds(7, -15, 81, 84)
        }
        private val cover = Path().apply {
            addRoundRect(7f, 7f, 81f, 63f, 8f, 8f, Path.Direction.CW)
        }
        private val split = Path().apply {
            moveTo(54f, 0f)
            lineTo(88f, 0f)
            lineTo(88f, 90f)
            lineTo(34f, 90f)
            close()
        }
        private fun shade(top: Int, bottom: Int) = LinearGradient(
            20f, 0f, 68f, 90f, top, bottom, Shader.TileMode.CLAMP
        )
        private val lightFace = shade(Color.WHITE, 0xffecebf7.toInt())
        private val darkFace = shade(0xff39364d.toInt(), 0xff151321.toInt())
        private val rim = shade(0x99ffffff.toInt(), 0x210f0827)

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            background = rounded(if (mode == 2) 0xff100f19.toInt() else 0xffcac7db.toInt(), 12)
            clipToOutline = true
            elevation = dp(4).toFloat()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = resolveSize(dp(88), widthMeasureSpec)
            setMeasuredDimension(w, resolveSize(w * 90 / 88, heightMeasureSpec))
        }

        override fun onDraw(canvas: Canvas) {
            canvas.scale(width / 88f, height / 90f)
            fun palette(dark: Boolean) {
                ink.color = if (dark) 0xff100f19.toInt() else 0xffcac7db.toInt()
                canvas.drawPaint(ink)
                ink.shader = if (dark) darkFace else lightFace
                canvas.drawRoundRect(0f, 0f, 88f, 87f, 12f, 12f, ink)
                ink.shader = null
                ink.color = if (dark) 0xfff0effb.toInt() else 0xff302d46.toInt()
                canvas.drawRoundRect(9f, 69f, 75f, 73f, 2f, 2f, ink)
                ink.color = if (dark) 0xff8e89a6.toInt() else 0xffaaa6c1.toInt()
                canvas.drawRoundRect(9f, 77f, 53f, 80f, 1.5f, 1.5f, ink)
            }
            palette(mode == 2)
            if (mode == 0) {
                canvas.save()
                canvas.clipPath(split)
                palette(true)
                canvas.restore()
            }
            canvas.save()
            canvas.clipPath(cover)
            landscape.draw(canvas)
            canvas.restore()
            ink.style = Paint.Style.STROKE
            ink.strokeWidth = 1f
            ink.shader = rim
            canvas.drawRoundRect(.5f, .5f, 87.5f, 86.5f, 12f, 12f, ink)
            ink.shader = null
            ink.style = Paint.Style.FILL
        }
    }

    private fun appearanceControls(box: LinearLayout) {
        val choices = row().apply { setPadding(0, dp(4), 0, dp(4)); gravity = Gravity.TOP }
        listOf("Auto", "Clair", "Sombre").forEachIndexed { mode, name ->
            val selected = library.appearance == mode
            val tile = column().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(8), dp(10), dp(8), dp(10))
                background = choiceBackground(selected)
                isFocusable = true
                contentDescription = if (mode == 0) "Thème automatique du téléphone" else "Thème $name"
                setOnClickListener {
                    if (library.appearance == mode) return@setOnClickListener
                    library.appearance = mode
                    reopenAppearance = true
                    a.recreate()
                }
            }
            tile.addView(themeSample(mode), LinearLayout.LayoutParams(-2, -2))
            tile.isSelected = selected
            tile.addView(label(name, 16, if (selected) accent else textColor, true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(8), 0, 0)
            })
            choices.addView(tile, LinearLayout.LayoutParams(0, -1, 1f).apply { setMargins(dp(3), 0, dp(3), 0) })
        }
        box.addView(choices, LinearLayout.LayoutParams(-1, -2))
        box.addView(label("En mode Auto, DigTube suit le thème du téléphone.", 13, muted).apply { setPadding(dp(4), dp(4), dp(4), 0) })
        box.addView(label("Affichage", 16, textColor, true).apply { setPadding(0, dp(20), 0, dp(4)) })
        box.addView(settingSwitch("Vidéos en pleine largeur", library.wideVideos) { library.wideVideos = it })
        box.addView(label("Les vidéos du fil occupent toute la largeur, avec des coins droits.", 13, muted))
        box.addView(label("Animations", 16, textColor, true).apply { setPadding(0, dp(20), 0, dp(4)) })
        box.addView(settingSwitch("Forcer les animations", library.forceAnimations) {
            library.forceAnimations = it
            a.motion.applyAnimationChoice()
        })
        box.addView(label("Garde les animations dans DigTube même si Android les désactive.", 13, muted))
        box.addView(settingSwitch("Réduire les animations", library.reduceMotion) { library.reduceMotion = it })
        box.addView(label("Limite les mouvements des menus, des cartes et des transitions.", 13, muted))
    }

    private fun tuningControls(box: LinearLayout) {
        var tuning = library.tuning
        fun save(next: Tuning) { tuning = next; library.tuning = next }
        fun slider(title: String, help: String, value: Int, apply: (Int) -> Tuning) {
            val head = row().apply { setPadding(0, dp(12), 0, 0) }
            head.addView(label(title, 16, textColor, true), LinearLayout.LayoutParams(0, -2, 1f))
            val amount = label(level(value), 13, accent, true)
            head.addView(amount)
            box.addView(head)
            box.addView(label(help, 12, muted))
            box.addView(SeekBar(a).apply {
                max = 100
                progress = value
                contentDescription = title
                progressTintList = ColorStateList.valueOf(a.getColor(R.color.slider))
                thumbTintList = ColorStateList.valueOf(a.getColor(R.color.slider))
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                        amount.text = level(progress)
                    }
                    override fun onStartTrackingTouch(bar: SeekBar) = Unit
                    override fun onStopTrackingTouch(bar: SeekBar) { save(apply(bar.progress)) }
                })
            }, LinearLayout.LayoutParams(-1, dp(40)))
        }
        slider("Chaînes que j’aime", "Met en avant les chaînes marquées d’un ♥.", tuning.channelLikes) { tuning.copy(channelLikes = it) }
        slider("Vidéos que j’aime", "Favorise les chaînes dont tu as aimé des vidéos.", tuning.videoLikes) { tuning.copy(videoLikes = it) }
        slider("Chaînes suivies", "Poids des chaînes ajoutées à Mes chaînes.", tuning.follows) { tuning.copy(follows = it) }
        slider("Sujets", "Rapproche les titres des mots qui reviennent dans tes J’aime.", tuning.keywords) { tuning.copy(keywords = it) }
        slider("Nouveauté", "Fait remonter les vidéos récentes.", tuning.freshness) { tuning.copy(freshness = it) }
        slider("Historique de visionnage", "Favorise les chaînes que tu regardes souvent et les sujets des vidéos vues ; " +
            "les vidéos déjà vues laissent un peu la place aux nouveautés.", tuning.history) { tuning.copy(history = it) }
        slider("Pas pour moi 👎", "Réduit les recommandations de vidéos aux titres proches de celles que tu as écartées.", tuning.dislikes) { tuning.copy(dislikes = it) }
        slider("Vidéos liées", "Vidéos que YouTube associe à celles que tu aimes ou regardes (lues sur youtube.com). 0 = désactivé.",
            tuning.related) {
            a.home.relatedCache = null
            tuning.copy(related = it)
        }
        slider("Filtre des chaînes inconnues", "Écarte les vidéos de chaînes que tu ne suis pas quand leur sujet ne " +
            "correspond pas à tes centres d’intérêt (J’aime, historique). Plus c’est haut, plus c’est strict. 0 = aucun filtre.",
            tuning.relevance) {
            a.home.relatedCache = null
            a.home.discoveryCache = null
            tuning.copy(relevance = it)
        }
        slider("Découverte", "Part visée de nouvelles chaînes dans le fil et les Shorts Pour toi, selon les contenus disponibles.", tuning.discovery) {
            a.home.discoveryCache = null
            a.shortsScreen.shortSession = null
            a.shortsScreen.shortsTabResume = -1
            tuning.copy(discovery = it)
        }
        box.addView(label("Mémoire des J’aime", 16, textColor, true).apply { setPadding(0, dp(14), 0, 0) })
        box.addView(label("Au-delà de cette durée, un J’aime compte deux fois moins.", 12, muted))
        val memory = row().apply { setPadding(0, dp(6), 0, 0) }
        fun renderMemory() {
            memory.removeAllViews()
            Tuning.MEMORY_CHOICES.forEach { days ->
                val name = when (days) { 0 -> "Illimitée"; 7 -> "1 sem."; 30 -> "1 mois"; 90 -> "3 mois"; else -> "1 an" }
                memory.addView(chip(name, tuning.memoryDays == days) { save(tuning.copy(memoryDays = days)); renderMemory() })
            }
        }
        renderMemory()
        box.addView(HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(memory) })
        box.addView(label("Sur ton accueil", 18, textColor, true).apply { setPadding(0, dp(20), 0, dp(6)) })
        fun toggle(title: String, value: Boolean, apply: (Boolean) -> Tuning) {
            box.addView(settingSwitch(title, value) { save(apply(it)) })
        }
        toggle("Masquer les vidéos déjà aimées", tuning.hideLiked) { tuning.copy(hideLiked = it) }
        toggle("Afficher les Shorts dans l’accueil", tuning.shortsInHome) { tuning.copy(shortsInHome = it) }
        toggle("Lire les aperçus vidéo dans l’accueil", tuning.inlinePreviews) { tuning.copy(inlinePreviews = it) }
        toggle("Afficher mes chaînes en haut de l’accueil", library.homeChannels) { library.homeChannels = it; tuning }
        // Durée max d’un Short : de 0 (désactivé, seulement ce que YouTube signale) à 3 min, par pas de 15 s.
        fun shortLabel(seconds: Int) = when {
            seconds == 0 -> "Désactivé"
            seconds < 60 -> "$seconds s"
            seconds % 60 == 0 -> "${seconds / 60} min"
            else -> "${seconds / 60} min ${seconds % 60}"
        }
        val shortHead = row().apply { setPadding(0, dp(12), 0, 0) }
        shortHead.addView(label("Durée maximale d’un Short", 16, textColor, true), LinearLayout.LayoutParams(0, -2, 1f))
        val shortAmount = label(shortLabel(library.shortMaxSeconds), 13, accent, true)
        shortHead.addView(shortAmount)
        box.addView(shortHead)
        box.addView(label("Les vidéos de l’accueil plus courtes que ça (ou marquées #shorts) rejoignent les Shorts.", 12, muted))
        box.addView(SeekBar(a).apply {
            max = 12
            progress = library.shortMaxSeconds / 15
            contentDescription = "Durée maximale d’un Short"
            progressTintList = ColorStateList.valueOf(a.getColor(R.color.slider))
            thumbTintList = ColorStateList.valueOf(a.getColor(R.color.slider))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                    shortAmount.text = shortLabel(progress * 15)
                }
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) { library.shortMaxSeconds = bar.progress * 15 }
            })
        }, LinearLayout.LayoutParams(-1, dp(40)))
        val interests = library.recommender().topInterests(6)
        if (interests.isNotEmpty()) {
            box.addView(label("Tes sujets du moment : " + interests.joinToString(", "), 13, muted).apply { setPadding(0, dp(8), 0, 0) })
        }
        val hidden = library.hiddenChannels()
        if (hidden.isNotEmpty()) box.addView(button("Chaînes masquées · ${hidden.size}", glyph = Glyph.CLOSE) {
            optionSheet("Rétablir une chaîne masquée", hidden.map { channel ->
                Triple(Glyph.REFRESH, channel.name.ifBlank { channel.id }) {
                    a.videoCards.unhideChannel(channel)
                    a.show(Screen.SETTINGS, a.pageScroll.readingOrigin?.scrollY ?: 0)
                }
            })
        })
        box.addView(button("Valeurs par défaut", glyph = Glyph.HISTORY) { library.tuning = Tuning(); a.home.discoveryCache = null; a.show(Screen.SETTINGS, a.pageScroll.readingOrigin?.scrollY ?: 0) })
    }

    private fun shortFramingControls(box: LinearLayout) {
        box.addView(label("Cadrage des Shorts", 16, textColor, true))
        val choices = row().apply { gravity = Gravity.TOP }
        val tiles = listOf(false, true).associateWith { fill ->
            val name = if (fill) "Remplir l’écran" else "Vidéo entière"
            val hint = if (fill) "Les bords peuvent être coupés" else "Image centrée, sans recadrage"
            val tile = column().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(6), dp(12), dp(6), dp(12))
                isFocusable = true
                contentDescription = "$name. $hint"
            }
            val preview = FrameLayout(a)
            preview.addView(ImageView(a).apply {
                background = rounded(Color.BLACK, 12)
                clipToOutline = true
                scaleType = if (fill) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER
                setImageResource(R.drawable.short_framing)
            }, FrameLayout.LayoutParams(dp(60), dp(120), Gravity.CENTER))
            val check = icon(Glyph.CHECK, accent)
            preview.addView(check, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.TOP or Gravity.END))
            tile.addView(preview, LinearLayout.LayoutParams(-1, dp(120)))
            val title = label(name, 14, textColor, true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(8), 0, dp(3))
            }
            tile.addView(title)
            tile.addView(label(hint, 12, muted).apply { gravity = Gravity.CENTER })
            choices.addView(tile, LinearLayout.LayoutParams(0, -1, 1f).apply { setMargins(dp(3), 0, dp(3), 0) })
            tile to { selected: Boolean ->
                tile.isSelected = selected
                tile.background = choiceBackground(selected)
                check.visibility = if (selected) View.VISIBLE else View.INVISIBLE
                title.setTextColor(if (selected) accent else textColor)
            }
        }
        fun select(fill: Boolean) {
            tiles.forEach { (mode, choice) -> choice.second(fill == mode) }
        }
        tiles.forEach { (fill, choice) ->
            choice.first.setOnClickListener {
                if (library.shortsFillHeight == fill) return@setOnClickListener
                library.shortsFillHeight = fill
                select(fill)
            }
        }
        select(library.shortsFillHeight)
        box.addView(choices, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        box.addView(label("La lecture directe conserve les proportions dans les deux modes. Le lecteur YouTube intégré gère son propre cadrage.",
            12, muted).apply { setPadding(dp(4), dp(8), dp(4), dp(12)) })
    }

    private fun playbackControls(box: LinearLayout) {
        shortFramingControls(box)
        box.addView(settingSwitch("Lecture directe des fichiers vidéo (expérimental)", library.directPlayback) {
            library.directPlayback = it
            a.show(Screen.SETTINGS, a.pageScroll.readingOrigin?.scrollY ?: 0)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        box.addView(label("DigTube récupère lui-même les flux audio et vidéo (bibliothèque libre NewPipeExtractor) et les lit avec " +
            "son propre lecteur : choix de la qualité, picture-in-picture plus fiable, pas de publicité. Si YouTube refuse, l’appli " +
            "revient automatiquement au lecteur intégré.", 12, muted).apply { setPadding(dp(4), 0, dp(4), dp(4)) })
        box.addView(label("⚠️ Cette méthode contourne le lecteur officiel : elle est contraire aux conditions d’utilisation de " +
            "YouTube, peut cesser de fonctionner du jour au lendemain, et YouTube peut limiter temporairement ton adresse IP.", 12, heart)
            .apply { setPadding(dp(4), dp(2), dp(4), dp(6)) })
        if (library.directPlayback) {
            box.addView(label("Qualité maximale", 13, muted, true).apply { setPadding(dp(2), dp(8), 0, dp(2)) })
            val chips = row()
            fun renderChips() {
                chips.removeAllViews()
                listOf(360, 480, 720, 1080, 1440, 2160).forEach { height ->
                    chips.addView(chip(if (height == 2160) "4K" else "${height}p", library.directQuality == height) {
                        library.directQuality = height
                        renderChips()
                    })
                }
            }
            renderChips()
            box.addView(HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
            box.addView(label("Au-delà de 720p, la consommation de données et de batterie augmente nettement.", 12, muted)
                .apply { setPadding(dp(4), dp(2), dp(4), dp(4)) })
            box.addView(settingSwitch("Passer les passages sponsorisés (SponsorBlock)", library.sponsorBlock) {
                library.sponsorBlock = it
                a.show(Screen.SETTINGS, a.pageScroll.readingOrigin?.scrollY ?: 0)
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
            if (library.sponsorBlock) {
                box.addView(label("Pour les vidéos d’au moins", 13, muted, true).apply { setPadding(dp(2), dp(4), 0, dp(2)) })
                val minutes = row()
                fun renderMinutes() {
                    minutes.removeAllViews()
                    listOf(0, 5, 10, 15, 20, 30, 45).forEach { value ->
                        minutes.addView(chip(if (value == 0) "Toutes" else "$value min", library.sponsorMinMinutes == value) {
                            library.sponsorMinMinutes = value
                            renderMinutes()
                        })
                    }
                }
                renderMinutes()
                box.addView(HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(minutes) })
            }
            box.addView(label("Les passages sponsorisés signalés par la communauté SponsorBlock (sponsor.ajay.app, données sous " +
                "licence CC BY-NC-SA 4.0) sont sautés automatiquement et marqués en vert sur la barre de lecture ; « Revenir » " +
                "permet de les revoir. Seul un fragment anonymisé de l’identifiant de la vidéo est envoyé. Une vidéo que personne " +
                "n’a encore signalée n’a aucun passage marqué.", 12, muted).apply { setPadding(dp(4), dp(2), dp(4), dp(4)) })
        }
        box.addView(settingSwitch("Picture-in-picture en quittant l’appli", library.pictureInPicture) {
            library.pictureInPicture = it
            a.playback.updatePictureInPicture()
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        box.addView(label("Pendant la lecture d’une vidéo, revenir à l’écran d’accueil du téléphone la garde dans une petite fenêtre " +
            "déplaçable. Cette option fonctionne avec les deux lecteurs.", 12, muted)
            .apply { setPadding(dp(4), 0, dp(4), dp(4)) })
        // Dossier des captures d’image (bouton appareil photo du lecteur et des Shorts).
        box.addView(label("Dossier des captures", 16, textColor, true).apply { setPadding(0, dp(14), 0, dp(4)) })
        val folderChips = row()
        val current = label("", 12, muted).apply { setPadding(dp(4), dp(4), dp(4), dp(4)) }
        fun renderFolders() {
            folderChips.removeAllViews()
            val folder = library.captureFolder
            listOf("Pictures/DigTube" to "Images/DigTube", "DCIM/DigTube" to "Appareil photo (DCIM)",
                "Pictures/Screenshots" to "Captures d’écran").forEach { (path, name) ->
                folderChips.addView(chip(name, folder == path) { library.captureFolder = path; renderFolders() })
            }
            folderChips.addView(chip(if (folder.startsWith("tree:")) "📁 ${a.captureTools.captureFolderName()}" else "Autre dossier…", folder.startsWith("tree:")) {
                a.captureTools.captureFolderRefresh = ::renderFolders
                runCatching { a.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), Requests.CAPTURE_FOLDER) }
                    .onFailure { notice("Le sélecteur de dossiers n’est pas disponible.") }
            }.apply {
                // Un dossier déjà choisi se rechoisit d’un nouvel appui.
                if (folder.startsWith("tree:")) setOnClickListener {
                    a.captureTools.captureFolderRefresh = ::renderFolders
                    runCatching { a.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), Requests.CAPTURE_FOLDER) }
                }
            })
            current.text = "Les captures vont dans : ${a.captureTools.captureFolderName()}"
        }
        renderFolders()
        box.addView(HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(folderChips) })
        box.addView(current)
    }

    fun level(value: Int) = when {
        value == 0 -> "Ignoré"
        value < 35 -> "Faible"
        value < 70 -> "Moyen"
        else -> "Fort"
    } + " · $value"
}
