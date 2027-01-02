package fr.digtube

import android.app.DatePickerDialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import java.text.DateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

/** Écran Historique : visionnages, J’aime, vidéos écartées et activité. */
internal class HistoryScreen(a: MainActivity) : Ui(a) {
    var historyBack = Screen.LIBRARY

    // ---------- Historique des J’aime

    private var historyFilter = 0
    private var historyTab = 0
    private var watchFilter = 0
    private var watchSort = 0
    private var watchFrom: LocalDate? = null
    private var watchTo: LocalDate? = null

    /** Ajoute les lignes par lots, sans reconstruire les précédentes ni perdre les en-têtes de date. */
    private fun historyPages(size: Int, append: (LinearLayout, Int, Int) -> Unit) {
        val list = column()
        a.body.addView(list)
        val more = button("Afficher plus", glyph = Glyph.PLUS) {}
        a.body.addView(more)
        var count = 0
        fun load() {
            if (count >= size || a.screen != Screen.HISTORY) return
            val end = minOf(size, count + 16)
            append(list, count, end)
            count = end
            if (end == size) {
                more.visibility = View.GONE
                a.pageScroll.onNearBottom = null
            } else {
                more.text = "Afficher plus (${size - end})"
                a.pageScroll.onNearBottom = ::load
            }
        }
        more.setOnClickListener { load() }
        do { load() } while (count < size && count < a.pageScroll.restoreScrollY / dp(64))
    }

    /** Ouvre l’historique sur un onglet : 0 = visionnés, 1 = J’aime, 2 = activité. */
    fun openHistory(tab: Int, back: Screen = Screen.LIBRARY) {
        historyTab = tab
        historyBack = back
        a.show(Screen.HISTORY)
    }

    fun history() {
        val watched = library.watchIndex()
        segmented(listOf("Visionnés · ${watched.size}", "J’aime · ${library.liked().size + library.likedChannels().size}",
            "Activité"), historyTab) { historyTab = it; a.show(Screen.HISTORY) }
        when (historyTab) {
            0 -> watchHistory(watched)
            1 -> likesHistory()
            else -> activityHistory()
        }
    }

    fun watchHistory(all: List<WatchSummary>) {
        if (all.isEmpty()) {
            empty(a.body, Glyph.PLAY, "Les vidéos et Shorts que tu regardes apparaîtront ici, uniquement sur ce téléphone.")
            return
        }
        val zone = ZoneId.systemDefault()
        fun dayOf(at: Long) = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
        val shortCount = all.count(WatchSummary::short)
        a.body.addView(chipRow(
            chip("Tout · ${all.size}", watchFilter == 0) { watchFilter = 0; a.show(Screen.HISTORY) },
            chip("Vidéos · ${all.size - shortCount}", watchFilter == 1) { watchFilter = 1; a.show(Screen.HISTORY) },
            chip("Shorts · $shortCount", watchFilter == 2) { watchFilter = 2; a.show(Screen.HISTORY) }
        ))
        a.body.addView(chipRow(
            chip("Plus récents", watchSort == 0) { watchSort = 0; a.show(Screen.HISTORY) },
            chip("Plus anciens", watchSort == 1) { watchSort = 1; a.show(Screen.HISTORY) },
            chip("Plus regardés", watchSort == 2) { watchSort = 2; a.show(Screen.HISTORY) }
        ))
        // Plage de dates du dernier visionnage : début et fin facultatifs.
        val format = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.FRENCH)
        fun pick(current: LocalDate?, done: (LocalDate) -> Unit) {
            val base = current ?: LocalDate.now(zone)
            DatePickerDialog(a, { _, year, month, day -> done(LocalDate.of(year, month + 1, day)) },
                base.year, base.monthValue - 1, base.dayOfMonth).apply {
                datePicker.maxDate = System.currentTimeMillis()
            }.show()
        }
        val range = row().apply { setPadding(0, dp(2), 0, dp(4)) }
        fun rangeButton(text: String, set: Boolean, action: () -> Unit) = label(text, 14, if (set) accent else textColor, true).apply {
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(42)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(12), 0, dp(12), 0)
            background = RippleDrawable(ColorStateList.valueOf(0x263446a3),
                GradientDrawable().apply { setColor(if (set) accentSurface else surface); cornerRadius = dp(PILL).toFloat()
                    setStroke(dp(1), if (set) accent else line) }, null)
            setCompoundDrawablesRelativeWithIntrinsicBounds(GlyphDrawable(Glyph.HISTORY, if (set) accent else muted, dp(16)), null, null, null)
            compoundDrawablePadding = dp(6)
            isFocusable = true
            setOnClickListener { action() }
        }
        range.addView(rangeButton(watchFrom?.let { "Du ${it.format(format)}" } ?: "Date de début", watchFrom != null) {
            pick(watchFrom) { date -> watchFrom = date; if (watchTo?.isBefore(date) == true) watchTo = date; a.show(Screen.HISTORY) }
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        range.addView(rangeButton(watchTo?.let { "Au ${it.format(format)}" } ?: "Date de fin", watchTo != null) {
            pick(watchTo ?: watchFrom) { date -> watchTo = date; if (watchFrom?.isAfter(date) == true) watchFrom = date; a.show(Screen.HISTORY) }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (watchFrom != null || watchTo != null) {
            range.addView(iconButton(Glyph.CLOSE, "Effacer les dates", muted) { watchFrom = null; watchTo = null; a.show(Screen.HISTORY) },
                LinearLayout.LayoutParams(dp(42), dp(42)))
        }
        a.body.addView(range)

        val filtered = all.filter { entry ->
            val day = dayOf(entry.at)
            (watchFilter == 0 || (watchFilter == 2) == entry.short) &&
                (watchFrom == null || !day.isBefore(watchFrom)) && (watchTo == null || !day.isAfter(watchTo))
        }.let { list ->
            when (watchSort) {
                1 -> list.sortedBy(WatchSummary::at)
                2 -> list.sortedWith(compareByDescending<WatchSummary> { it.count }.thenByDescending { it.at })
                else -> list.sortedByDescending(WatchSummary::at)
            }
        }
        val plays = filtered.sumOf(WatchSummary::count)
        a.body.addView(label(when (filtered.size) {
            0 -> "Aucun visionnage pour ces filtres."
            1 -> "1 vidéo · $plays lecture${if (plays > 1) "s" else ""}"
            else -> "${filtered.size} vidéos · $plays lectures"
        }, 13, muted).apply { setPadding(dp(4), dp(6), 0, dp(2)) })

        val time = DateFormat.getTimeInstance(DateFormat.SHORT, Locale.FRENCH)
        var group = ""
        historyPages(filtered.size) { rows, start, end ->
            library.watchPage(filtered.subList(start, end)).forEach { entry ->
                if (watchSort != 2) {
                    val title = historyDay(entry.at)
                    if (title != group) {
                        group = title
                        rows.addView(label(title, 14, muted, true).apply { setPadding(dp(4), dp(14), 0, dp(4)) })
                    }
                }
                val video = (a.knownVideos.get(entry.video.id) ?: entry.video).let { if (entry.short) it.copy(explicitShort = true) else it }
                val note = buildString {
                    append(if (entry.short) "Short · " else "")
                    append(if (watchSort == 2) historyDay(entry.at).lowercase(Locale.FRENCH) + " à " else "Vu à ")
                    append(time.format(Date(entry.at)))
                    if (entry.count > 1) append(" · ${entry.count} fois")
                }
                a.videoCards.compactRow(rows, video, Screen.HISTORY, showChannel = true, note = note)
                rows.getChildAt(rows.childCount - 1).setOnLongClickListener {
                    confirmSheet(Glyph.HISTORY, "Retirer de l’historique ?", video.title.ifBlank { "Cette vidéo" }, "Retirer") {
                        library.removeWatch(entry.video.id); a.show(Screen.HISTORY, a.pageScroll.readingOrigin?.scrollY ?: 0)
                    }
                    true
                }
            }
        }
        gap(a.body)
        a.body.addView(label("Astuce : appui long sur une vidéo pour la retirer de l’historique.", 12, muted).apply { setPadding(dp(4), 0, 0, dp(4)) })
        a.body.addView(button("Effacer l’historique de visionnage", glyph = Glyph.TRASH) {
            confirmSheet(Glyph.TRASH, "Effacer tout l’historique de visionnage ?",
                "Tes J’aime et tes abonnements ne sont pas touchés. Cette action ne peut pas être annulée.", "Effacer", danger = true) {
                library.clearWatched()
                a.worker.execute { a.feedLoader.channelIndex.rememberHead(emptyList()) }
                a.shortsScreen.shortExposedThisLaunch.clear()
                a.shortsScreen.shortSession = null; a.shortsScreen.shortsTabResume = -1
                a.feedLoader.startFeedRotation()
                a.show(Screen.HISTORY)
            }
        })
    }

    /** Jour lisible : Aujourd’hui, Hier, sinon la date complète. */
    fun historyDay(at: Long): String {
        val zone = ZoneId.systemDefault()
        val day = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
        val today = LocalDate.now(zone)
        return when (day) {
            today -> "Aujourd’hui"
            today.minusDays(1) -> "Hier"
            else -> day.format(DateTimeFormatter.ofPattern(
                if (day.year == today.year) "EEEE d MMMM" else "EEEE d MMMM yyyy", Locale.FRENCH))
                .replaceFirstChar { it.titlecase(Locale.FRENCH) }
        }
    }

    private fun activityHistory() {
        val entries = library.activity()
        if (entries.isEmpty()) {
            empty(a.body, Glyph.HISTORY, "Tes prochaines actions (J’aime, abonnements, lectures, exports) apparaîtront ici.")
            return
        }
        var group = ""
        historyPages(entries.size) { rows, start, end ->
            entries.subList(start, end).forEach { entry ->
                val title = historyDay(entry.at)
                if (title != group) {
                    group = title
                    rows.addView(label(title, 14, muted, true).apply { setPadding(dp(4), dp(14), 0, dp(4)) })
                }
                activityRow(rows, entry)
            }
        }

    }

    private fun activityText(kind: String): Pair<Glyph, String> = when (kind) {
        "like" -> Glyph.HEART_FILLED to "Vidéo aimée"
        "unlike" -> Glyph.HEART to "J’aime retiré"
        "like_channel" -> Glyph.HEART_FILLED to "Chaîne aimée"
        "unlike_channel" -> Glyph.HEART to "Chaîne retirée des J’aime"
        "follow" -> Glyph.PLUS to "Chaîne suivie"
        "unfollow" -> Glyph.CLOSE to "Chaîne plus suivie"
        "watch" -> Glyph.PLAY to "Vidéo regardée"
        "watch_short" -> Glyph.SHORTS to "Short regardé"
        "save_short" -> Glyph.CHECK to "Short enregistré"
        "capture" -> Glyph.CAMERA to "Capture d’écran"
        "dislike" -> Glyph.DISLIKE to "Marquée « Pas pour moi »"
        "undislike" -> Glyph.DISLIKE to "Vidéo rétablie"
        "hide_channel" -> Glyph.CLOSE to "Chaîne masquée"
        "export_json", "export_csv" -> Glyph.DOWNLOAD to "Données exportées"
        "import" -> Glyph.UPLOAD to "Sauvegarde importée"
        "clear_watched", "clear_likes" -> Glyph.TRASH to "Historique effacé"
        else -> Glyph.HISTORY to "Action"
    }

    fun activityRow(parent: LinearLayout, entry: ActivityEntry) {
        val (glyph, action) = activityText(entry.kind)
        val video = YouTubeLinks.isVideoId(entry.target)
        val channel = YouTubeLinks.isChannelId(entry.target)
        val line = row().apply {
            setPadding(dp(4), dp(8), dp(4), dp(8))
            background = ripple(Color.TRANSPARENT, 12)
            if (video || channel) {
                isFocusable = true
                setOnClickListener {
                    if (video) a.playback.watch(a.knownVideos.get(entry.target) ?: Video(entry.target, title = entry.title,
                        explicitShort = entry.kind == "watch_short" || entry.kind == "save_short"), Screen.HISTORY)
                    else a.channelsScreen.openChannel(Channel(entry.target, entry.title.ifBlank { entry.target }))
                }
            }
        }
        val love = entry.kind == "like" || entry.kind == "like_channel"
        line.addView(FrameLayout(a).apply {
            background = rounded(if (love) 0x1ff0306b else accentSurface, 12)
            addView(icon(glyph, if (love) heart else accent), FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
        }, LinearLayout.LayoutParams(dp(36), dp(36)))
        val copy = column().apply { setPadding(dp(12), 0, dp(8), 0) }
        copy.addView(label(action, 14, textColor, true))
        if (entry.title.isNotBlank()) copy.addView(label(entry.title, 13, muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        line.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        line.addView(label(DateFormat.getTimeInstance(DateFormat.SHORT, Locale.FRENCH)
            .format(Date(entry.at)), 12, muted))
        parent.addView(line)
    }

    private fun likesHistory() {
        val chips = row().apply { setPadding(0, dp(6), 0, dp(6)) }
        listOf("Tout", "Vidéos", "Chaînes", "👎 Pas pour moi · ${library.disliked().size}").forEachIndexed { index, name ->
            chips.addView(chip(name, historyFilter == index) { historyFilter = index; a.show(Screen.HISTORY) })
        }
        a.body.addView(HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
        if (historyFilter == 3) { dislikedHistory(); return }
        data class Entry(val at: Long, val video: Video?, val channel: LikedChannel?)
        val at = library.likedAt()
        val entries = buildList {
            if (historyFilter != 2) library.liked().forEach { add(Entry(at[it.id] ?: 0, a.knownVideos.get(it.id) ?: it, null)) }
            if (historyFilter != 1) library.likedChannels().forEach { add(Entry(it.at, null, it)) }
        }.sortedByDescending(Entry::at)
        if (entries.isEmpty()) {
            empty(a.body, Glyph.HEART, "Rien pour l’instant. Touche ♥ sur une vidéo ou une chaîne pour l’ajouter à ton historique.")
            return
        }
        var group = ""
        historyPages(entries.size) { rows, start, end ->
            entries.subList(start, end).forEach { entry ->
                val title = historyGroup(entry.at)
                if (title != group) {
                    group = title
                    rows.addView(label(title, 14, muted, true).apply { setPadding(dp(4), dp(14), 0, dp(4)) })
                }
                val time = if (entry.at > 0) DateFormat.getTimeInstance(DateFormat.SHORT, Locale.FRENCH)
                    .format(Date(entry.at)) else null
                if (entry.video != null) {
                    a.videoCards.compactRow(rows, entry.video, Screen.HISTORY, showChannel = true, note = time?.let { "Aimée à $it" })
                } else if (entry.channel != null) {
                    a.channelsScreen.channelRow(rows, Channel(entry.channel.id, entry.channel.name), time?.let { "Aimée à $it" })
                }
            }
        }

    }

    /** Vidéos écartées : masquées partout et utilisées comme signal négatif. Appui long pour rétablir. */
    private fun dislikedHistory() {
        val entries = library.disliked()
        if (entries.isEmpty()) {
            empty(a.body, Glyph.DISLIKE, "Aucune vidéo écartée. Utilise « Pas pour moi » (menu ⋮, lecteur ou Shorts) pour voir moins de contenus comme celui-ci.")
            return
        }
        a.body.addView(label("Ces vidéos sont écartées des recommandations. Appui long pour rétablir.",
            12, muted).apply { setPadding(dp(4), dp(4), dp(4), dp(4)) })
        var group = ""
        historyPages(entries.size) { rows, start, end ->
            entries.subList(start, end).forEach { (video, at) ->
                val title = historyGroup(at)
                if (title != group) {
                    group = title
                    rows.addView(label(title, 14, muted, true).apply { setPadding(dp(4), dp(14), 0, dp(4)) })
                }
                val time = if (at > 0) DateFormat.getTimeInstance(DateFormat.SHORT, Locale.FRENCH).format(Date(at)) else null
                a.videoCards.compactRow(rows, a.knownVideos.get(video.id) ?: video, Screen.HISTORY, showChannel = true, note = time?.let { "Écartée à $it" })
                rows.getChildAt(rows.childCount - 1).setOnLongClickListener {
                    library.toggleDislike(video)
                    notice("Vidéo rétablie.")
                    a.show(Screen.HISTORY, a.pageScroll.readingOrigin?.scrollY ?: 0)
                    true
                }
            }
        }

    }

    private fun historyGroup(at: Long): String {
        if (at <= 0) return "Avant l’historique"
        val zone = ZoneId.systemDefault()
        val day = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
        val today = LocalDate.now(zone)
        return when {
            day == today -> "Aujourd’hui"
            day == today.minusDays(1) -> "Hier"
            day.isAfter(today.minusDays(7)) -> "Cette semaine"
            else -> day.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.FRENCH))
                .replaceFirstChar { it.titlecase(Locale.FRENCH) }
        }
    }
}
