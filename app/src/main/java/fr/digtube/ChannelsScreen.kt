package fr.digtube

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.SystemClock
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import java.util.Locale

internal enum class ChannelsTab(val title: String) {
    FOLLOWED("Suivies"), LIKED("Aimées"), SUGGESTED("Pour toi"), YOUTUBE("YouTube")
}

private data class GroupFeed(val at: Long, val videos: List<Video>)

/** Écran Abonnements : chaînes suivies, groupes et suggestions de chaînes. */
internal class ChannelsScreen(a: MainActivity) : Ui(a) {
    val subscriptionGroups by lazy {
        val prefs = a.getSharedPreferences("subscription_groups", Context.MODE_PRIVATE)
        SubscriptionGroups({ prefs.getString("groups", null) }, { prefs.edit().putString("groups", it).apply() })
    }
    var channelGroupId = ""
    lateinit var channelPage: ChannelPage
    var channelBack = Screen.CHANNELS
    var channelBackY = 0
    var suggestedChannels: List<ChannelLead> = emptyList()
    var channelsTab = ChannelsTab.FOLLOWED
    private var channelsSort = 0
    private var channelDiscoveryTopics = emptyList<String>()
    private var channelDiscoveryCursor: String? = null
    private var channelDiscoveryDone = false
    private var channelDiscoveryBusy = false
    private var channelDiscoveryRetryAt = 0L
    private var channelSuggestionsShown = 8
    private val groupFeeds = HashMap<String, GroupFeed>()
    private val groupFeedRequests = HashMap<String, MutableList<(Boolean) -> Unit>>()
    private var subscriptionFilter = ""

    fun followedChannels(): List<Channel> =
        (library.channels() + a.accountPanel.account.profile?.subscriptions?.items.orEmpty())
            .filter { YouTubeLinks.isChannelId(it.id) }.distinctBy(Channel::id)

    /** Abonnements : onglets Mes abonnements / Chaînes aimées / YouTube, tri, filtre et désabonnement direct. */
    fun channels() {
        val followed = library.channels()
        val loved = library.likedChannels()
        val tabs = ChannelsTab.entries.filter { it != ChannelsTab.YOUTUBE || a.accountPanel.account.profile != null }
        if (channelsTab !in tabs) channelsTab = ChannelsTab.FOLLOWED
        segmented(tabs.map(ChannelsTab::title), tabs.indexOf(channelsTab)) { channelsTab = tabs[it]; a.show(Screen.CHANNELS) }
        if (channelsTab == ChannelsTab.FOLLOWED) sectionLink("Groupes", Glyph.CHANNELS) { a.show(Screen.CHANNEL_GROUPS) }
        when (channelsTab) {
            ChannelsTab.FOLLOWED -> subscriptions(followed)
            ChannelsTab.LIKED -> {
                if (loved.isEmpty()) empty(a.body, Glyph.HEART, "Touche ♥ sur une chaîne pour la retrouver ici.")
                loved.forEach { channelRow(a.body, Channel(it.id, it.name)) }
            }
            ChannelsTab.SUGGESTED -> suggestions()
            ChannelsTab.YOUTUBE -> a.accountPanel.youtubeSubscriptions()
        }
    }

    fun channelGroupIndex() {
        a.body.addView(button("Nouveau groupe", primary = true, glyph = Glyph.PLUS) {
            a.libraryScreen.editCollectionName(Glyph.CHANNELS, "Nouveau groupe", "Nom du groupe", "Créer") { name ->
                val group = subscriptionGroups.create(name) ?: return@editCollectionName false
                channelGroupId = group.id
                a.show(Screen.CHANNEL_GROUP)
                chooseGroupMembers(group)
                true
            }
        })
        gap(a.body)
        val groups = subscriptionGroups.all()
        val followed = followedChannels()
        if (groups.isEmpty()) empty(a.body, Glyph.CHANNELS, "Crée un groupe pour réunir les chaînes qui parlent d’un même sujet.")
        groups.forEach { group ->
            val count = group.channels(followed).size
            sectionLink(group.name, Glyph.CHANNELS, if (count == 1) "1 chaîne" else "$count chaînes") {
                channelGroupId = group.id
                a.show(Screen.CHANNEL_GROUP)
            }
        }
    }

    private fun chooseGroupMembers(group: SubscriptionGroup) {
        val followed = followedChannels().sortedBy { it.name.lowercase(Locale.FRENCH) }
        if (followed.isEmpty()) {
            confirmSheet(Glyph.CHANNELS, "Aucune chaîne suivie",
                "Suis une chaîne depuis Abonnements pour pouvoir l’ajouter à ce groupe.", null, cancel = "Fermer")
            return
        }
        val selected = group.channelIds.toMutableSet()
        val checklist = column()
        val options = followed.map { channel ->
            val name = channel.name.ifBlank { channel.id }
            val check = CheckBox(a).apply {
                text = name
                setTextColor(textColor)
                textSize = 16f
                minimumHeight = dp(48)
                isChecked = channel.id in selected
                buttonTintList = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(accent, muted))
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selected.add(channel.id) else selected.remove(channel.id)
                }
            }
            checklist.addView(check, LinearLayout.LayoutParams(-1, -2))
            name.lowercase(Locale.FRENCH) to check
        }
        val picker = column()
        if (followed.size > 8) picker.addView(input("Filtrer mes chaînes").apply {
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    val filter = s?.toString()?.trim()?.lowercase(Locale.FRENCH).orEmpty()
                    options.forEach { (name, check) -> check.visibility = if (filter in name) View.VISIBLE else View.GONE }
                }
            })
        })
        picker.addView(ScrollView(a).apply { addView(checklist) },
            LinearLayout.LayoutParams(-1, minOf(dp(56) * followed.size, (a.frame.height * .38f).toInt())))
        confirmSheet(Glyph.CHANNELS, "Chaînes du groupe", "", "Enregistrer", extra = picker) {
            subscriptionGroups.setVisibleMembers(group.id, followed.mapTo(HashSet(), Channel::id), selected)
            a.show(Screen.CHANNEL_GROUP)
        }
    }

    private fun requestGroupFeed(channel: Channel, completed: (Boolean) -> Unit) {
        val inFlight = groupFeedRequests[channel.id]
        if (inFlight != null) {
            inFlight += completed
            return
        }
        groupFeedRequests[channel.id] = mutableListOf(completed)
        a.feedLoader.feedPool.execute {
            val result = runCatching { Catalog("").feed(channel.id).second }
            a.runOnUiThread {
                val callbacks = groupFeedRequests.remove(channel.id) ?: return@runOnUiThread
                if (a.isDestroyed) return@runOnUiThread
                result.onSuccess { groupFeeds[channel.id] = GroupFeed(SystemClock.elapsedRealtime(), it) }
                callbacks.forEach { it(result.isSuccess) }
            }
        }
    }

    fun channelGroupDetails() {
        val group = subscriptionGroups.get(channelGroupId) ?: return
        val members = group.channels(followedChannels()).filterNot { it.id in a.videoCards.hiddenIds }
        val ids = members.mapTo(HashSet(), Channel::id)
        val buttons = row()
        buttons.addView(button("Chaînes (${members.size})", glyph = Glyph.CHANNELS) { chooseGroupMembers(group) },
            LinearLayout.LayoutParams(0, -2, 1f))
        buttons.addView(button("Modifier", glyph = Glyph.MORE) {
            optionSheet("Options du groupe", listOf(
                Triple(Glyph.LIST, "Renommer") {
                    a.libraryScreen.editCollectionName(Glyph.CHANNELS, "Renommer le groupe", "Nom du groupe", "Enregistrer", group.name) { name ->
                        subscriptionGroups.rename(group.id, name).also { if (it) a.show(Screen.CHANNEL_GROUP) }
                    }
                },
                Triple(Glyph.TRASH, "Supprimer le groupe") {
                    confirmSheet(Glyph.TRASH, "Supprimer ce groupe ?",
                        "Tes chaînes resteront dans Abonnements.", "Supprimer", danger = true) {
                        subscriptionGroups.delete(group.id)
                        a.show(Screen.CHANNEL_GROUPS)
                    }
                }
            ))
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
        a.body.addView(buttons)
        gap(a.body)
        if (members.isEmpty()) {
            empty(a.body, Glyph.CHANNELS, "Ajoute des chaînes suivies au groupe pour voir leurs dernières publications.")
            return
        }
        val currentIndex = a.feedLoader.channelIndex.ready()
        val avatars = row()
        channelsByLatestUpload(members, currentIndex.asSequence()).forEach { channel ->
            avatars.addView(a.avatars.avatar(channel.id, channel.name, 40), LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(8) })
        }
        a.body.addView(HorizontalScrollView(a).apply {
            isHorizontalScrollBarEnabled = false
            addView(avatars)
        })
        gap(a.body)
        section(a.body, "Dernières publications", null)
        val items = column().also(a.body::addView)
        val status = column().also(a.body::addView)
        val expected = a.generation
        var visible = 30
        var displayed = emptyList<Video>()
        fun render() {
            val videos = newestGroupVideos(ids, a.feedLoader.channelIndex.ready(), members.flatMap { groupFeeds[it.id]?.videos.orEmpty() })
            if (videos == displayed && items.childCount > 0) return
            displayed = videos
            items.removeAllViews()
            val clips = videos.filter(Video::explicitShort)
            videos.take(visible).forEach { video ->
                a.videoCards.compactRow(items, video, Screen.CHANNEL_GROUP, showChannel = true, onPlay = {
                    if (video.explicitShort) a.shortPlayer.openShorts(clips, clips.indexOf(video), Screen.CHANNEL_GROUP)
                    else a.playback.watch(video, Screen.CHANNEL_GROUP)
                })
            }
            if (videos.size > visible) items.addView(button("Afficher plus") {
                visible += 30
                displayed = emptyList()
                render()
            })
        }
        render()
        val now = SystemClock.elapsedRealtime()
        val stale = members.filterNot {
            a.feedLoader.channelIndex.checkedWithin(it.id, 5 * 60_000L) || groupFeeds[it.id]?.let { feed -> now - feed.at < 5 * 60_000L } == true
        }
        if (stale.isEmpty()) {
            if (displayed.isEmpty()) status.addView(label("Aucune publication récente.", 14, muted))
            return
        }
        status.addView(label("Actualisation des publications…", 14, muted))
        var pending = stale.size
        var failed = false
        stale.forEach { channel ->
            requestGroupFeed(channel) { success ->
                if (a.generation != expected) return@requestGroupFeed
                if (!success) failed = true
                if (--pending == 0) {
                    status.removeAllViews()
                    render()
                    if (failed) {
                        status.addView(label("Certaines chaînes sont temporairement indisponibles.", 14, muted))
                        status.addView(button("Réessayer") { a.show(Screen.CHANNEL_GROUP, a.pageScroll.readingOrigin?.scrollY ?: 0) })
                    } else if (displayed.isEmpty()) status.addView(label("Aucune publication récente.", 14, muted))
                }
            }
        }
    }

    fun subscriptions(followed: List<Channel>) {
        val head = row().apply { setPadding(0, dp(2), 0, dp(2)) }
        head.addView(chip("Récents", channelsSort == 0) { channelsSort = 0; a.show(Screen.CHANNELS) })
        head.addView(chip("A → Z", channelsSort == 1) { channelsSort = 1; a.show(Screen.CHANNELS) })
        head.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
        head.addView(button("Ajouter", true, Glyph.PLUS) { addChannel() }.apply { minHeight = dp(40); minimumHeight = dp(40) })
        a.body.addView(head)
        if (followed.isEmpty()) {
            empty(a.body, Glyph.CHANNELS, "Tu n’es abonné à aucune chaîne dans DigTube. Ajoute-en une, ou cherche un @pseudo et touche S’abonner.")
        } else {
            val ordered = if (channelsSort == 1) followed.sortedBy { it.name.lowercase(Locale.FRENCH) } else followed.reversed()
            val index = SubscriptionIndex(ordered)
            val hint = if (ordered.size == 1) "Rechercher un abonnement" else "Rechercher parmi mes ${ordered.size} abonnements"
            val filter = input(hint, subscriptionFilter)
            a.body.addView(filter)
            val rows = column().also(a.body::addView)
            fun append(channel: Channel) {
                val line = row().apply {
                    setPadding(dp(4), dp(5), 0, dp(5))
                    background = ripple(Color.TRANSPARENT, 18)
                    isFocusable = true
                    setOnClickListener { openChannel(channel) }
                }
                line.addView(a.avatars.avatar(channel.id, channel.name, 40, clickable = false), LinearLayout.LayoutParams(dp(40), dp(40)))
                val copy = column().apply { setPadding(dp(12), 0, dp(6), 0) }
                copy.addView(label(channel.name, 16, textColor, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                if (library.isChannelLiked(channel.id)) copy.addView(label("♥ Aimée", 12, heart))
                line.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
                line.addView(label("Abonné ✓", 13, textColor, true).apply {
                    gravity = Gravity.CENTER
                    minHeight = dp(34)
                    setPadding(dp(12), 0, dp(12), 0)
                    background = ripple(surface, PILL)
                    isFocusable = true
                    contentDescription = "Se désabonner de ${channel.name}"
                    setOnClickListener {
                        confirmSheet(Glyph.CHANNELS, "Se désabonner de ${channel.name} ?",
                            "La chaîne ne sera plus dans ton fil. Tu pourras t’y réabonner depuis sa page ou la recherche.",
                            "Se désabonner", danger = true) {
                            library.unfollow(channel.id)
                            a.feedLoader.feedCache = null
                            notice("Désabonné de ${channel.name}.")
                            a.show(Screen.CHANNELS, a.pageScroll.readingOrigin?.scrollY ?: 0)
                        }
                    }
                })
                if (subscriptionFilter.isNotBlank() && subscriptionFilter != channel.name) {
                    line.addView(iconButton(Glyph.EXTERNAL, "Compléter avec ${channel.name}") {
                        filter.setText(channel.name)
                        filter.setSelection(channel.name.length)
                    }.apply { rotationY = 180f })
                }
                rows.addView(line, LinearLayout.LayoutParams(-1, -2))
            }
            fun renderMatches(offset: Int) {
                rows.removeAllViews()
                val matches = index.matches(subscriptionFilter)
                if (matches.isEmpty()) rows.addView(label("Aucun abonnement trouvé.", 16, muted))
                var shown = 0
                fun loadBatch(count: Int) {
                    val end = minOf(matches.size, shown + count)
                    while (shown < end) append(matches[shown++])
                    if (shown == matches.size) a.pageScroll.onNearBottom = null
                }
                a.pageScroll.onNearBottom = { loadBatch(20) }
                loadBatch(20 + offset / dp(50).coerceAtLeast(1))
                rows.post { if (rows.isAttachedToWindow) a.pageScroll.checkNearBottom() }
            }
            renderMatches(a.pageScroll.restoreScrollY)
            filter.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    subscriptionFilter = s.toString()
                    renderMatches(0)
                }
            })
        }
        gap(a.body)
        a.body.addView(button("Voir mes recommandations", glyph = Glyph.SPARK) {
            channelsTab = ChannelsTab.SUGGESTED
            a.show(Screen.CHANNELS)
        })
    }

    /** Ligne de chaîne : image de profil et nom cliquables, cœur et bouton Suivre. */
    fun channelRow(parent: LinearLayout, channel: Channel, subtitle: String? = null) {
        val line = row().apply {
            setPadding(dp(4), dp(6), 0, dp(6))
            background = ripple(Color.TRANSPARENT, 18)
            isFocusable = true
            setOnClickListener { openChannel(channel) }
        }
        line.addView(a.avatars.avatar(channel.id, channel.name, 40, clickable = false), LinearLayout.LayoutParams(dp(40), dp(40)))
        val copy = column().apply { setPadding(dp(12), 0, dp(4), 0) }
        copy.addView(label(channel.name, 16, textColor, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        val state = listOfNotNull(
            "♥ Aimée".takeIf { library.isChannelLiked(channel.id) },
            "Suivie".takeIf { library.isFollowed(channel.id) },
            subtitle
        ).joinToString(" · ")
        if (state.isNotBlank()) copy.addView(label(state, 13, muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        line.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        line.addView(a.avatars.channelHeart(channel))
        line.addView(iconButton(Glyph.CHEVRON, "Ouvrir", muted) { openChannel(channel) })
        parent.addView(line, LinearLayout.LayoutParams(-1, -2))
    }

    fun suggestions() {
        val recommender = library.recommender()
        val pool = a.feedLoader.feedCache.orEmpty() + a.home.discoveryCache.orEmpty() + a.searchScreen.searchResults.items + a.knownVideos.snapshot().values +
            a.shortsScreen.shortSession?.items.orEmpty()
        val dismissed = library.dismissedChannels()
        val excluded = (dismissed + a.accountPanel.account.profile?.subscriptions?.items.orEmpty()).mapTo(HashSet(), Channel::id)
        excluded += library.channels().map(Channel::id)
        excluded += library.likedChannels().map(LikedChannel::id)
        // Chaînes trouvées sur YouTube : affichées à part, en tête, pour ne pas se perdre au fond de la liste.
        val leads = suggestedChannels.filter { it.profile.id !in excluded }
        val suggested = recommender.suggestChannels(pool, emptyList(), excluded + leads.map { it.profile.id })
        val interests = recommender.topInterests()
        if (channelDiscoveryTopics != interests && !channelDiscoveryBusy) {
            channelDiscoveryTopics = interests
            channelDiscoveryCursor = null
            channelDiscoveryDone = false
        }
        if (leads.isNotEmpty()) {
            sectionHeader(a.body, "Trouvées sur YouTube", "${leads.size}", null)
            a.body.addView(label("Créateurs qui publient sur tes sujets : ${channelDiscoveryTopics.joinToString(" · ")}.", 13, muted).apply {
                setPadding(0, 0, 0, dp(8))
            })
            leads.forEach { lead ->
                suggestionCard(a.body, ChannelSuggestion(lead.profile.channel, ChannelSuggestionReason.YOUTUBE),
                    listOfNotNull(lead.profile.subscribers?.let { countLabel(it, "abonné", "abonnés") }, lead.reason).joinToString(" · "))
            }
            gap(a.body)
        }
        sectionHeader(a.body, "Chaînes recommandées", null, null)
        a.body.addView(label("Selon ce que tu regardes et ce que tu aimes dans DigTube.", 13, muted).apply {
            setPadding(0, 0, 0, dp(8))
        })
        if (suggested.isEmpty()) {
            empty(a.body, Glyph.SPARK, "Regarde ou aime des vidéos pour recevoir des suggestions de chaînes.")
        }
        // Chaque suggestion se déplie sur ses dernières vidéos et Shorts, comme dans la recherche.
        suggested.take(channelSuggestionsShown).forEach {
            suggestionCard(a.body, it, preview = ChannelProfile(it.channel.id, it.channel.name))
        }
        if (dismissed.isNotEmpty()) a.body.addView(button("Chaînes écartées") {
            optionSheet("Rétablir une chaîne", dismissed.map { channel ->
                Triple(Glyph.REFRESH, channel.name.ifBlank { channel.id }) {
                    library.restoreChannelSuggestion(channel.id)
                    a.show(Screen.CHANNELS, a.pageScroll.readingOrigin?.scrollY ?: 0)
                    notice("Chaîne rétablie dans les suggestions.", short = true)
                }
            })
        })
        val online = library.apiKey.isNotBlank() && interests.isNotEmpty() && !channelDiscoveryDone
        if (channelDiscoveryRetryAt > System.currentTimeMillis()) a.body.addView(label(
            "YouTube limite temporairement la découverte. Tes suggestions restent disponibles.", 14, muted))
        if (suggested.size > channelSuggestionsShown) a.body.addView(button("Plus de suggestions", glyph = Glyph.PLUS) {
            channelSuggestionsShown += 8
            a.show(Screen.CHANNELS, a.pageScroll.readingOrigin?.scrollY ?: 0)
        })
        gap(a.body)
        when {
            library.apiKey.isBlank() -> {
                empty(a.body, Glyph.SEARCH, "Ajoute une clé YouTube pour découvrir de nouvelles chaînes qui publient sur tes sujets.")
                a.body.addView(button("Configurer la clé", glyph = Glyph.SETTINGS) { a.settingsScreen.openSettings(SettingsPage.API) })
                return
            }
            interests.isEmpty() -> {
                empty(a.body, Glyph.HEART, "Aime quelques vidéos : leurs sujets serviront à chercher de nouvelles chaînes sur YouTube.")
                return
            }
            channelDiscoveryDone -> {
                a.body.addView(label("Plus d’autres chaînes sur ces sujets pour le moment. Aime d’autres vidéos pour élargir la recherche.",
                    13, muted))
                return
            }
        }
        a.body.addView(label("Sujets recherchés : ${interests.joinToString(" · ")}", 13, muted).apply { setPadding(dp(2), 0, 0, dp(4)) })
        a.body.addView(button(if (channelDiscoveryBusy) "Recherche sur YouTube…" else if (leads.isEmpty()) "Découvrir sur YouTube"
            else "Trouver d’autres chaînes sur YouTube", true, Glyph.SPARK) {
            if (channelDiscoveryRetryAt > System.currentTimeMillis()) {
                notice("YouTube limite encore les requêtes. Réessaie dans un instant.")
                return@button
            }
            if (!online || channelDiscoveryBusy) return@button
            channelDiscoveryBusy = true
            val catalog = Catalog(library.apiKey)
            val cursor = channelDiscoveryCursor
            val skip = HashSet(excluded).apply { addAll(suggestedChannels.map { it.profile.id }) }
            a.show(Screen.CHANNELS, a.pageScroll.readingOrigin?.scrollY ?: 0)
            a.worker.execute {
                val profile = library.recommender()
                val result = runCatching {
                    // Même filtre que le fil : au moins une vidéo trouvée doit correspondre à tes centres d’intérêt.
                    catalog.discoverChannels(interests, cursor, skip).let { page ->
                        page.copy(items = page.items.filter { lead ->
                            lead.titles.isEmpty() || lead.titles.any { title ->
                                profile.relevant(Video(id = "", title = title, channel = lead.profile.name, channelId = lead.profile.id))
                            }
                        })
                    }
                }
                a.runOnUiThread {
                    if (a.isDestroyed) return@runOnUiThread
                    channelDiscoveryBusy = false
                    val relevant = a.screen == Screen.CHANNELS && channelsTab == ChannelsTab.SUGGESTED
                    result.onSuccess { page ->
                        page.items.forEach { if (it.profile.avatar.isNotBlank()) a.avatars.rememberAvatar(it.profile.id, it.profile.avatar) }
                        suggestedChannels = (suggestedChannels + page.items).distinctBy { it.profile.id }
                        channelDiscoveryCursor = page.next?.takeIf { it != cursor }
                        channelDiscoveryDone = channelDiscoveryCursor == null
                        if (relevant) notice(if (page.items.isEmpty()) "Aucune nouvelle chaîne sur cette page de résultats."
                            else "${page.items.size} chaîne${if (page.items.size > 1) "s" else ""} trouvée${if (page.items.size > 1) "s" else ""} sur YouTube.")
                    }.onFailure { error ->
                        val http = error as? GoogleHttpFailure
                        if (http?.status == 429) channelDiscoveryRetryAt = http.retryAt ?: (System.currentTimeMillis() + 60_000)
                        else if (relevant) notice("Impossible de charger d’autres chaînes pour le moment.")
                    }
                    if (relevant) a.show(Screen.CHANNELS, a.pageScroll.readingOrigin?.scrollY ?: 0)
                }
            }
        })
    }

    fun suggestionCard(parent: LinearLayout, suggestion: ChannelSuggestion, detail: String? = null,
                               preview: ChannelProfile? = null) {
        val channel = suggestion.channel
        val box = column().apply {
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = rounded(card, 18)
        }
        val head = row().apply {
            background = ripple(Color.TRANSPARENT, 12)
            isFocusable = true
            setOnClickListener { openChannel(channel) }
        }
        head.addView(a.avatars.avatar(channel.id, channel.name, 40, clickable = false), LinearLayout.LayoutParams(dp(40), dp(40)))
        val copy = column().apply { setPadding(dp(10), 0, dp(4), 0) }
        copy.addView(label(channel.name, 16, textColor, true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
        copy.addView(label(detail ?: suggestion.reason.label, 13, muted).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END })
        head.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(head)

        fun applyChoice(message: String, action: () -> Unit) {
            action()
            // Même écran qu’avant (Abonnements ou Recherche « J’ai de la chance »), à la même hauteur.
            a.show(if (a.screen == Screen.SEARCH) Screen.SEARCH else Screen.CHANNELS, a.pageScroll.readingOrigin?.scrollY ?: 0)
            notice(message, short = true)
        }

        val actions = row().apply { setPadding(0, dp(8), 0, 0) }
        val subscribe = button("S’abonner", true) {
            applyChoice("Chaîne suivie dans DigTube.") {
                a.motion.followBurst(a.motion.tapped, true)
                library.follow(channel)
                a.feedLoader.feedCache = null
                a.shortsScreen.shortSession = null; a.shortsScreen.shortsTabResume = -1
            }
        }
        val interested = button("Intéressé") {
            applyChoice("Ajoutée à tes chaînes aimées.") {
                if (!library.isChannelLiked(channel.id)) library.toggleChannelLike(channel, a.avatars.avatarUrls[channel.id].orEmpty())
                a.feedLoader.feedCache = null
            }
        }
        val dismiss = button("Pas pour moi") {
            library.dismissChannelSuggestion(channel)
            // La carte part en poussière, la liste se referme, puis l’écran est redessiné.
            DustEffect.disintegrate(box, intArrayOf(accent, accentEnd, muted, surface)) {
                DustEffect.collapse(box) { applyChoice("Chaîne écartée des suggestions.") {} }
            }
        }
        listOf(subscribe, interested, dismiss).forEachIndexed { index, action ->
            action.textSize = 13f
            action.maxLines = 2
            action.setPadding(dp(4), dp(2), dp(4), dp(2))
            actions.addView(action, LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (index > 0) marginStart = dp(6)
            })
        }
        box.addView(actions)
        // Aperçu dépliant (dernières vidéos et Shorts), comme dans les résultats de recherche.
        if (preview != null) a.searchScreen.channelPreview(box, preview)
        parent.addView(box, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
    }

    fun addChannel() {
        ask("Ajouter une chaîne", "Identifiant UC…, lien ou @nom", limit = 250) { input ->
            val catalog = Catalog(library.apiKey)
            a.task({ catalog.channel(input) }) { channel ->
                library.follow(channel)
                a.feedLoader.feedCache = null
                a.show(Screen.CHANNELS)
            }
        }
    }

    // ---------- Navigation vers une chaîne

    fun openChannel(channel: Channel, tab: Int? = null) {
        if (!YouTubeLinks.isChannelId(channel.id)) return
        if (a.screen != Screen.CHANNEL) {
            channelBack = if (a.screen == Screen.WATCH || a.screen == Screen.SHORT_PLAYER) a.playback.watchBack else a.screen
            channelBackY = if (a.screen == Screen.WATCH || a.screen == Screen.SHORT_PLAYER) a.playback.watchBackY else a.pageScroll.readingOrigin?.scrollY ?: 0
            if (channelBack == Screen.CHANNEL) { channelBack = Screen.CHANNELS; channelBackY = 0 }
        }
        channelPage.open(channel)
        tab?.let(channelPage::startOn)
        a.show(Screen.CHANNEL)
    }
}
