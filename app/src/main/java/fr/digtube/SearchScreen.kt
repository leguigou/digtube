package fr.digtube

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Handler
import android.text.Editable
import android.text.SpannableString
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import java.util.Locale

/** Écran Recherche : barre et suggestions, résultats, chaînes trouvées et « J’ai de la chance ». */
internal class SearchScreen(a: MainActivity) : Ui(a) {
    var searchResults = Page<Video>(emptyList())
    var query = ""
    var shortResults = Page<Video>(emptyList())
    var shortQuery = ""

    // ---------- « J’ai de la chance » : chaînes que tu ne suis pas, trouvées avec des mots-clés tirés de tes goûts

    private var luckyBusy = false
    var luckyKeywords: List<String> = emptyList()
    private var luckyLeads: List<ChannelLead> = emptyList()
    private val luckyRandom = java.util.Random()
    var channelResults: List<ChannelProfile> = emptyList()
    private var channelQuery = ""
    val channelPreviews = HashMap<String, List<Video>>()
    val expandedChannels = HashSet<String>()
    private val suggestHandler by lazy { Handler(a.mainLooper) }
    private var suggestToken = 0

    fun search(short: Boolean) {
        val currentQuery = if (short) shortQuery else query
        val currentResults = if (short) shortResults else searchResults
        if (!short && currentQuery.isBlank()) searchHero()
        val field = searchBar(a.body, if (short) "Shorts, sujet ou #tag" else "Rechercher sur YouTube", currentQuery,
            autofocus = currentQuery.isBlank(), onCleared = if (short) ({
                if (a.screen == Screen.SHORTS && a.shortsScreen.shortSearching) a.shortsScreen.toggleShortSearch(true)
            }) else ({
                if (a.screen == Screen.SEARCH && query.isNotBlank()) {
                    query = ""
                    searchResults = Page(emptyList())
                    channelResults = emptyList()
                    channelQuery = ""
                    a.show(Screen.SEARCH)
                }
            })) { term -> find(term, short, false) }
        if (!short && currentQuery.isBlank()) luckyChannels()
        if (!short && currentQuery.isBlank()) searchIdeas(field)
        if (!short && currentQuery.isNotBlank() && channelQuery == currentQuery && channelResults.isNotEmpty()) channelMatches(currentQuery)
        if (!short && library.apiKey.isBlank()) {
            section(a.body, "Recherche YouTube", "La recherche de vidéos par mots-clés demande une clé YouTube Data API. " +
                "Les @pseudos de chaînes et les liens directs fonctionnent sans clé.")
            a.body.addView(button("Configurer la clé", true, Glyph.SETTINGS) { a.settingsScreen.openSettings(SettingsPage.API) })
            return
        }
        if (currentQuery.isBlank()) return
        section(a.body, if (short) "Shorts trouvés" else "Résultats", "Source · YouTube")
        if (currentResults.items.isEmpty()) a.body.addView(label("Aucun résultat sur cette page.", 16, muted))
        val ranked = library.recommender().rank(currentResults.items) { false }
        if (short) a.videoCards.shortGrid(a.body, ranked, null, Screen.SHORTS, limit = ranked.size)
        else {
            val (clips, videos) = ranked.partition(Video::explicitShort)
            if (clips.isNotEmpty()) a.videoCards.shortGrid(a.body, clips, "Shorts", Screen.SEARCH, limit = clips.size)
            videos.forEach { a.videoCards.card(a.body, it, Screen.SEARCH) }
        }
        if (currentResults.next != null) a.body.addView(button("Charger la suite") { find(currentQuery, short, true) })
    }

    /** Chaînes à ne jamais proposer : suivies, aimées, abonnements du compte, masquées ou écartées. */
    private fun knownChannelIds(): HashSet<String> {
        val ids = (library.channels() + library.dismissedChannels() + library.hiddenChannels() +
            a.accountPanel.account.profile?.subscriptions?.items.orEmpty()).mapTo(HashSet(), Channel::id)
        ids += library.likedChannels().map(LikedChannel::id)
        return ids
    }

    /** Encart de la page Recherche : bouton « J’ai de la chance », mots-clés tirés et chaînes trouvées. */
    private fun luckyChannels() {
        val box = column().apply {
            background = rounded(card, 18)
            elevation = dp(1).toFloat()
            setPadding(dp(14), dp(12), dp(14), dp(14))
        }
        val head = row().apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(icon(Glyph.SPARK, accent), LinearLayout.LayoutParams(dp(24), dp(24)))
        val copy = column().apply { setPadding(dp(10), 0, 0, 0) }
        copy.addView(label("Chaînes à découvrir", 16, textColor, true))
        copy.addView(label("Mots-clés tirés au sort dans ce que tu aimes et regardes. Uniquement des chaînes que tu ne suis pas.",
            13, muted))
        head.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(head)
        box.addView(button(when {
            luckyBusy -> "Recherche sur YouTube…"
            luckyKeywords.isEmpty() -> "J’ai de la chance"
            else -> "Relancer avec d’autres mots-clés"
        }, true, Glyph.SPARK) { runLucky() }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        a.body.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
        if (luckyKeywords.isEmpty()) return
        a.body.addView(label("Mots-clés : ${luckyKeywords.joinToString(" · ")}", 13, muted).apply { setPadding(dp(4), dp(10), 0, dp(4)) })
        val known = knownChannelIds()
        val leads = luckyLeads.filter { it.profile.id !in known }
        if (leads.isEmpty()) a.body.addView(label("Aucune nouvelle chaîne pour ces mots-clés. Relance pour en tirer d’autres.", 14, muted)
            .apply { setPadding(dp(4), 0, 0, dp(4)) })
        leads.forEach { lead ->
            a.channelsScreen.suggestionCard(a.body, ChannelSuggestion(lead.profile.channel, ChannelSuggestionReason.YOUTUBE), lead.reason, lead.profile)
            a.body.addView(View(a), LinearLayout.LayoutParams(-1, dp(8)))
        }
    }

    /**
     * Tire 2 mots-clés, cherche des vidéos sur YouTube en arrière-plan (sans clé ni quota) et garde leurs chaînes
     * inconnues dont au moins une vidéo correspond à tes goûts. Jusqu’à 3 tirages si un tirage ne donne rien.
     * Tu peux continuer à naviguer pendant la recherche : une notification courte annonce le résultat.
     */
    private fun runLucky() {
        if (luckyBusy) return
        val recommender = library.recommender()
        if (recommender.interests.isEmpty()) {
            notice("Aime ou regarde quelques vidéos : leurs mots-clés serviront à chercher de nouvelles chaînes.")
            return
        }
        luckyBusy = true
        val excluded = knownChannelIds()
        val random = java.util.Random(luckyRandom.nextLong())
        if (a.screen == Screen.SEARCH) a.show(Screen.SEARCH, a.pageScroll.readingOrigin?.scrollY ?: 0)
        Thread {
            var keywords = emptyList<String>()
            var leads = emptyList<ChannelLead>()
            var failure: Throwable? = null
            for (attempt in 0 until 3) {
                keywords = recommender.luckyKeywords(random)
                if (keywords.isEmpty()) break
                val found = runCatching { Extraction.channelsAbout(keywords.joinToString(" "), excluded) }
                    .onFailure { failure = it }.getOrNull() ?: break
                leads = found.filter { lead ->
                    lead.titles.any { title -> recommender.relevant(Video(id = "", title = title, channel = lead.profile.name, channelId = lead.profile.id)) }
                }
                if (leads.isNotEmpty()) break
            }
            a.runOnUiThread {
                if (a.isDestroyed) return@runOnUiThread
                luckyBusy = false
                val error = failure
                if (error != null && leads.isEmpty()) {
                    notice(if (YouTubeGuard.isBotCheck(error)) YouTubeGuard.MESSAGE else "Recherche impossible pour le moment. Réessaie dans un instant.")
                } else {
                    luckyKeywords = keywords
                    luckyLeads = leads
                    leads.forEach { if (it.profile.avatar.isNotBlank()) a.avatars.rememberAvatar(it.profile.id, it.profile.avatar) }
                    // Elles rejoignent aussi les suggestions de l’onglet Abonnements.
                    a.channelsScreen.suggestedChannels = (a.channelsScreen.suggestedChannels + leads).distinctBy { it.profile.id }
                    notice(if (leads.isEmpty()) "Aucune nouvelle chaîne trouvée. Relance pour d’autres mots-clés."
                        else "${leads.size} chaîne${if (leads.size > 1) "s" else ""} à découvrir (${keywords.joinToString(" · ")}).", short = true)
                }
                if (a.screen == Screen.SEARCH && query.isBlank()) a.show(Screen.SEARCH, a.pageScroll.readingOrigin?.scrollY ?: 0)
            }
        }.start()
    }

    fun find(raw: String, short: Boolean, more: Boolean) {
        val term = raw.trim()
        if (term.isBlank()) return
        if (!short) YouTubeLinks.video(term, bare = false)?.let { a.playback.watch(it, Screen.SEARCH); return }
        val old = if (short) shortResults else searchResults
        val catalog = Catalog(library.apiKey)
        if (!short && !more) {
            // Recherche principale : chaînes correspondantes (avec bouton S’abonner) puis vidéos.
            val handleOnly = YouTubeLinks.channel(term) != null
            a.task({
                val channels = runCatching { catalog.findChannels(term) }.getOrDefault(emptyList())
                val videos = if (library.apiKey.isBlank() || handleOnly) Page(emptyList())
                    else catalog.search(term, false, null)
                channels to videos
            }) { (channels, page) ->
                channels.forEach { if (it.avatar.isNotBlank()) a.avatars.rememberAvatar(it.id, it.avatar) }
                library.rememberSearch(term)
                channelResults = channels
                channelQuery = term
                expandedChannels.clear()
                // La correspondance exacte s’ouvre d’emblée avec ses dernières vidéos.
                channels.firstOrNull()?.let { first ->
                    val wanted = term.removePrefix("@").substringAfterLast("/@").lowercase(Locale.FRENCH)
                    if (first.handle.removePrefix("@").lowercase(Locale.FRENCH) == wanted || first.id == term) expandedChannels += first.id
                }
                query = term
                searchResults = Page(page.items.distinctBy(Video::id), page.next)
                if (channels.isEmpty() && library.apiKey.isBlank()) notice("Aucune chaîne trouvée pour « $term ».")
                a.show(Screen.SEARCH)
            }
            return
        }
        a.task({ catalog.search(term, short, if (more) old.next else null) }) { page ->
            val result = Page((if (more) old.items + page.items else page.items).distinctBy(Video::id), page.next)
            if (!more) library.rememberSearch(term)
            if (short) { a.shortsScreen.shortSearching = true; shortQuery = term; shortResults = result } else { query = term; searchResults = result }
            a.show(if (short) Screen.SHORTS else Screen.SEARCH)
        }
    }

    /** Chaînes trouvées par la recherche, avec un bouton S’abonner direct. */
    private fun channelMatches(term: String) {
        val wanted = term.trim().removePrefix("@").substringAfterLast("/@").lowercase(Locale.FRENCH)
        sectionHeader(a.body, if (channelResults.size == 1) "Chaîne" else "Chaînes", "${channelResults.size}", null)
        channelResults.forEach { profile ->
            val channel = profile.channel
            val exact = profile.handle.removePrefix("@").lowercase(Locale.FRENCH) == wanted ||
                profile.name.lowercase(Locale.FRENCH) == wanted || profile.id == term.trim()
            val box = column().apply {
                background = rounded(card, 18)
                elevation = dp(1).toFloat()
            }
            val tile = row().apply {
                setPadding(dp(12), dp(12), dp(4), dp(8))
                background = ripple(Color.TRANSPARENT, 18)
                isFocusable = true
                setOnClickListener { a.channelsScreen.openChannel(channel) }
            }
            box.addView(tile)
            tile.addView(a.avatars.avatar(profile.id, profile.name, 44, clickable = false), LinearLayout.LayoutParams(dp(44), dp(44)))
            val copy = column().apply { setPadding(dp(12), 0, dp(8), 0) }
            copy.addView(label(profile.name, 16, textColor, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            val details = listOfNotNull(profile.handle.ifBlank { null },
                profile.subscribers?.let { countLabel(it, "abonné", "abonnés") }).joinToString(" · ")
            if (details.isNotBlank()) copy.addView(label(details, 13, muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            if (exact) copy.addView(label("✓ Correspondance exacte", 12, accent, true).apply { setPadding(0, dp(2), 0, 0) })
            else if (profile.description.isNotBlank()) copy.addView(label(profile.description.replace('\n', ' '), 12, muted).apply {
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            tile.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
            val followed = library.isFollowed(channel.id)
            tile.addView(button(if (followed) "Abonné" else "S’abonner", !followed, if (followed) Glyph.CHECK else Glyph.PLUS) {
                if (followed) library.unfollow(channel.id) else library.follow(channel)
                a.motion.followBurst(a.motion.tapped, !followed)
                a.feedLoader.feedCache = null
                notice(if (followed) "Abonnement retiré : ${channel.name}" else "Abonné à ${channel.name}")
                a.show(Screen.SEARCH, a.pageScroll.readingOrigin?.scrollY ?: 0)
            }.apply { minHeight = dp(40); minimumHeight = dp(40); setPadding(dp(12), 0, dp(14), 0) },
                LinearLayout.LayoutParams(-2, -2))
            channelPreview(box, profile)
            a.body.addView(box, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(1), dp(5), dp(1), dp(5)) })
        }
        gap(a.body)
    }

    /**
     * Petit menu dépliant sous une chaîne (résultats de recherche, « J’ai de la chance ») : description, nombre de
     * vidéos et dernières vidéos et Shorts en miniatures (flux public, sans clé), puis « Voir la chaîne ».
     */
    fun channelPreview(box: LinearLayout, profile: ChannelProfile) {
        val channel = profile.channel
        // Petit bouton déplier : charge les dernières vidéos de la chaîne en miniatures.
        val open = profile.id in expandedChannels
        val more = column().apply { setPadding(dp(12), 0, dp(12), dp(10)) }
        val toggle = row().apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(2), 0, dp(6))
            background = ripple(Color.TRANSPARENT, 12)
            isFocusable = true
            contentDescription = if (open) "Replier" else "Voir les dernières vidéos et Shorts"
        }
        val toggleText = label(if (open) "Replier" else "Dernières vidéos et Shorts", 13, accent, true)
        val chevron = icon(Glyph.CHEVRON, accent).apply { rotation = if (open) -90f else 90f }
        toggle.addView(toggleText)
        toggle.addView(chevron, LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginStart = dp(4) })
        fun fill() {
            more.removeAllViews()
            if (profile.description.isNotBlank()) more.addView(label(profile.description.trim(), 13, muted).apply {
                maxLines = 3; ellipsize = TextUtils.TruncateAt.END; setPadding(dp(2), 0, dp(2), dp(8)) })
            profile.videoCount?.let { more.addView(label(countLabel(it, "vidéo publiée", "vidéos publiées"), 12, muted, true)
                .apply { setPadding(dp(2), 0, 0, dp(6)) }) }
            val videos = channelPreviews[profile.id]
            when {
                videos == null -> {
                    more.addView(label("Chargement des vidéos…", 13, muted).apply { setPadding(dp(2), dp(4), 0, dp(4)) })
                    val catalog = Catalog(library.apiKey)
                    a.imageLoader.images.execute {
                        val found = runCatching { catalog.feed(profile.id).second }.getOrDefault(emptyList())
                        a.runOnUiThread {
                            if (a.isDestroyed) return@runOnUiThread
                            channelPreviews[profile.id] = found.take(12)
                            a.remember(found)
                            if (more.isAttachedToWindow && profile.id in expandedChannels) fill()
                        }
                    }
                }
                videos.isEmpty() -> more.addView(label("Aucune vidéo récente disponible.", 13, muted).apply { setPadding(dp(2), dp(4), 0, dp(4)) })
                else -> {
                    val strip = row().apply { gravity = Gravity.TOP }
                    videos.forEach { video ->
                        val shortClip = video.explicitShort
                        val item = column().apply {
                            background = ripple(Color.TRANSPARENT, 12)
                            isFocusable = true
                            contentDescription = video.title
                            // Retour vers l’écran d’où l’aperçu a été ouvert (Recherche ou Abonnements).
                            setOnClickListener { a.playback.watch(video, a.screen) }
                        }
                        val width = if (shortClip) dp(96) else dp(168)
                        val height = if (shortClip) dp(150) else dp(94)
                        item.addView(FrameLayout(a).apply {
                            background = rounded(surface, 12)
                            outlineProvider = ViewOutlineProvider.BACKGROUND
                            clipToOutline = true
                            addView(a.imageLoader.thumbnail(video), FrameLayout.LayoutParams(-1, -1))
                            if (shortClip) addView(label("Short", 12, Color.WHITE, true).apply {
                                background = rounded(0xAA000000.toInt(), 6); setPadding(dp(5), dp(1), dp(5), dp(1))
                            }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(5), 0, 0, dp(5)) })
                        }, LinearLayout.LayoutParams(width, height))
                        item.addView(label(video.title, 12, textColor, true).apply {
                            maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(dp(2), dp(5), dp(2), 0)
                        }, LinearLayout.LayoutParams(width, -2))
                        strip.addView(item, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(10) })
                    }
                    more.addView(HorizontalScrollView(a).apply {
                        isHorizontalScrollBarEnabled = false; addView(strip) })
                    more.addView(button("Voir la chaîne", glyph = Glyph.CHEVRON) { a.channelsScreen.openChannel(channel) },
                        LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
                }
            }
        }
        more.visibility = if (open) View.VISIBLE else View.GONE
        if (open) fill()
        toggle.setOnClickListener {
            val opening = profile.id !in expandedChannels
            if (opening) expandedChannels += profile.id else expandedChannels -= profile.id
            toggleText.text = if (opening) "Replier" else "Dernières vidéos et Shorts"
            chevron.animate().rotation(if (opening) -90f else 90f).setDuration(160).start()
            more.visibility = if (opening) View.VISIBLE else View.GONE
            if (opening) fill()
        }
        box.addView(more)
        box.addView(toggle, LinearLayout.LayoutParams(-1, -2))
    }

    private fun searchHero() {
        a.body.addView(label("RECHERCHE", 12, muted, true).apply { letterSpacing = .18f; setPadding(dp(4), dp(10), 0, 0) })
        a.body.addView(gradientText(label("Que veux-tu regarder ?", 28, textColor, true)).apply {
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            letterSpacing = -.02f
            setPadding(dp(2), dp(4), 0, dp(10))
        })
    }

    /**
     * Grande barre de recherche : icône, champ, effacement et bouton dégradé, avec des suggestions
     * qui s’affichent pendant la frappe (recherches récentes, puis suggestions YouTube).
     */
    private fun searchBar(parent: LinearLayout, hintText: String, value: String, autofocus: Boolean,
                          onCleared: (() -> Unit)? = null, submit: (String) -> Unit): EditText {
        val bar = row().apply {
            background = fieldBackground(30)
            setPadding(dp(16), 0, dp(6), 0)
            elevation = dp(2).toFloat()
        }
        bar.addView(icon(Glyph.SEARCH, muted), LinearLayout.LayoutParams(dp(22), dp(22)))
        val field = EditText(a).apply {
            hint = hintText
            setText(value)
            setSingleLine(true)
            setTextColor(textColor)
            setHintTextColor(muted)
            textSize = 16f
            background = null
            setPadding(dp(12), 0, dp(4), 0)
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            // Le liseré de focus est porté par la barre entière.
            setOnFocusChangeListener { _, focused -> bar.isActivated = focused; bar.refreshDrawableState() }
        }
        bar.addView(field, LinearLayout.LayoutParams(0, dp(60), 1f))
        val clear = iconButton(Glyph.CLOSE, "Effacer la saisie") { field.setText(""); field.requestFocus() }
        clear.visibility = if (value.isEmpty()) View.GONE else View.VISIBLE
        bar.addView(clear, LinearLayout.LayoutParams(dp(40), dp(40)))
        val go = FrameLayout(a).apply {
            background = RippleDrawable(ColorStateList.valueOf(0x33ffffff),
                GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(fillStart, fillEnd)).apply { shape = GradientDrawable.OVAL },
                null)
            elevation = dp(3).toFloat()
            contentDescription = "Chercher"
            isFocusable = true
            addView(icon(Glyph.SEARCH, onAccent), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
        }
        bar.addView(go, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(4) })
        parent.addView(bar, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(6), 0, dp(4)) })

        val panel = column().apply {
            background = rounded(card, 18)
            elevation = dp(6).toFloat()
            setPadding(dp(4), dp(6), dp(4), dp(6))
            visibility = View.GONE
        }
        parent.addView(panel, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(2), dp(4), dp(2), dp(8)) })

        fun send(term: String) {
            val clean = term.trim()
            if (clean.isEmpty()) return
            suggestToken++
            panel.visibility = View.GONE
            (a.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .hideSoftInputFromWindow(field.windowToken, 0)
            submit(clean)
        }

        fun render(term: String, items: List<String>) {
            panel.removeAllViews()
            val recent = library.recentSearches.toSet()
            items.forEach { text ->
                val line = row().apply {
                    setPadding(dp(12), dp(4), dp(2), dp(4))
                    minimumHeight = dp(48)
                    background = ripple(Color.TRANSPARENT, 12)
                    isFocusable = true
                    setOnClickListener { send(text) }
                }
                line.addView(icon(if (text in recent) Glyph.HISTORY else Glyph.SEARCH, muted), LinearLayout.LayoutParams(dp(20), dp(20)))
                // La partie déjà tapée reste normale, la complétion proposée est en gras.
                val shown = SpannableString(text)
                val start = if (text.startsWith(term, ignoreCase = true)) term.length else 0
                if (start < text.length) shown.setSpan(StyleSpan(Typeface.BOLD), start, text.length, 0)
                line.addView(label("", 16, textColor).apply {
                    setText(shown)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(dp(14), 0, dp(8), 0)
                }, LinearLayout.LayoutParams(0, -2, 1f))
                // Flèche « compléter » : recopie la suggestion dans le champ sans lancer la recherche.
                line.addView(iconButton(Glyph.EXTERNAL, "Compléter avec $text") {
                    field.setText("$text ")
                    field.setSelection(field.text.length)
                }.apply { rotationY = 180f }, LinearLayout.LayoutParams(dp(40), dp(40)))
                panel.addView(line)
            }
            panel.visibility = if (items.isEmpty() || !field.hasFocus()) View.GONE else View.VISIBLE
        }

        fun local(term: String): List<String> {
            val lower = term.lowercase()
            return library.recentSearches.filter { it.lowercase().startsWith(lower) && !it.equals(term, true) }.take(3)
        }

        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val term = s?.toString().orEmpty()
                clear.visibility = if (term.isEmpty()) View.GONE else View.VISIBLE
                // Champ vidé : on revient à l’accueil de la recherche (« J’ai de la chance », idées).
                if (term.isEmpty() && value.isNotEmpty()) { suggestHandler.removeCallbacksAndMessages(null); field.post { onCleared?.invoke() }; return }
                val token = ++suggestToken
                suggestHandler.removeCallbacksAndMessages(null)
                if (term.isBlank() || YouTubeLinks.video(term, bare = false) != null) { panel.visibility = View.GONE; return }
                render(term, local(term))
                // Petit délai pour ne pas interroger le service à chaque lettre.
                suggestHandler.postDelayed({
                    a.imageLoader.images.execute {
                        val remote = runCatching { Catalog.suggest(term.trim()) }.getOrDefault(emptyList())
                        a.runOnUiThread {
                            if (token != suggestToken || a.isDestroyed) return@runOnUiThread
                            val merged = (local(term) + remote).distinctBy { it.lowercase() }
                                .filterNot { it.equals(term.trim(), true) }.take(8)
                            render(term, merged)
                        }
                    }
                }, 220)
            }
        })
        field.setOnEditorActionListener { _, _, _ -> send(field.text.toString()); true }
        go.setOnClickListener { send(field.text.toString()) }
        if (autofocus) field.post {
            field.requestFocus()
            (a.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
        }
        return field
    }

    /** Idées quand le champ est vide : recherches récentes et sujets tirés de tes J’aime. */
    private fun searchIdeas(field: EditText) {
        val recent = library.recentSearches
        if (recent.isNotEmpty()) {
            val head = row().apply { setPadding(dp(4), dp(14), 0, dp(2)) }
            head.addView(label("Recherches récentes", 16, textColor, true), LinearLayout.LayoutParams(0, -2, 1f))
            head.addView(label("Effacer", 14, accent, true).apply {
                setPadding(dp(12), dp(8), dp(8), dp(8))
                background = ripple(Color.TRANSPARENT, 12)
                setOnClickListener { library.recentSearches = emptyList(); a.show(Screen.SEARCH) }
            })
            a.body.addView(head)
            a.body.addView(chipFlow(recent.take(8).map { it to Glyph.HISTORY }) { find(it, false, false) })
        }
        val ideas = library.recommender().topInterests(8).filterNot { idea -> recent.any { it.equals(idea, true) } }
        if (ideas.isNotEmpty()) {
            a.body.addView(label("Inspiré de tes J’aime", 16, textColor, true).apply { setPadding(dp(4), dp(16), 0, dp(2)) })
            a.body.addView(chipFlow(ideas.map { it to Glyph.SPARK }) { find(it, false, false) })
        }
        if (recent.isEmpty() && ideas.isEmpty()) {
            a.body.addView(label("Astuce : colle un lien YouTube pour ouvrir la vidéo directement. Tes recherches récentes " +
                "s’afficheront ici, uniquement sur ce téléphone.", 14, muted).apply { setPadding(dp(4), dp(14), dp(4), 0) })
        }
    }

    fun openLink() {
        ask("Ouvrir une vidéo", "Lien YouTube", limit = 500) { input ->
            val parsed = YouTubeLinks.video(input)
            if (parsed == null) notice("Lien vidéo YouTube invalide.")
            else a.playback.watch(parsed, a.screen)
        }
    }
}
