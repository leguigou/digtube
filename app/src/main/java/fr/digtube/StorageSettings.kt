package fr.digtube

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.LinearLayout
import java.io.File

/** Une catégorie de cache : ce qu’elle contient, sa place, et comment la vider. */
private class CacheRow(val glyph: Glyph, val color: Int, val title: String, val detail: String,
                       val bytes: Long, val amount: String, val clear: (() -> Unit)?)

/** Réglages → Stockage : taille de chaque cache et nettoyage. */
internal class StorageSettings(a: MainActivity) : Ui(a) {
    private fun playerCacheDirs() = a.cacheDir.listFiles().orEmpty().filter {
        it.name !in setOf("images", "updates", "channel_posts", DirectMediaCache.DIRECTORY)
    }

    private fun playerCacheSize() = playerCacheDirs().sumOf(Space::size) +
        Space.size(File(a.cacheDir, DirectMediaCache.DIRECTORY))

    fun storageControls(box: LinearLayout) {
        box.addView(label("Cache des images et vidéos", 16, textColor, true))
        val current = MediaBudget.current(a)
        box.addView(chipRow(*MediaBudget.entries.map { budget ->
            chip("${budget.label} · ${budget.mb} Mo", current == budget) {
                if (budget != MediaBudget.current(a)) {
                    MediaBudget.choose(a, budget)
                    a.imageLoader.images.execute {
                        ImageKind.entries.forEach(a.imageLoader.imageStore::trim)
                        DirectMediaCache.trim(a.applicationContext)
                        a.runOnUiThread {
                            if (!a.isDestroyed && box.isAttachedToWindow) {
                                box.removeAllViews()
                                storageControls(box)
                            }
                        }
                    }
                }
            }
        }.toTypedArray()))
        box.addView(label("Nettoyage automatique des images inutilisées après 14 à 60 jours. La limite du lecteur direct change au prochain démarrage. Tes captures et téléchargements sont conservés.", 13, muted))
        val content = column()
        content.addView(label("Calcul de l’espace utilisé…", 14, muted).apply { setPadding(dp(2), dp(12), 0, dp(12)) })
        box.addView(content)
        // Les mesures disque se font en arrière-plan ; la mémoire vive se lit sur le fil principal.
        val ram = a.imageLoader.thumbnails.size().toLong()
        val results = (a.feedLoader.feedCache?.size ?: 0) + (a.home.discoveryCache?.size ?: 0) + a.searchScreen.searchResults.items.size + a.searchScreen.shortResults.items.size +
            a.searchScreen.channelResults.size + a.searchScreen.channelPreviews.values.sumOf { it.size } + a.knownVideos.size() + a.channelsScreen.suggestedChannels.size + a.channelsScreen.channelPage.cachedPages
        a.imageLoader.images.execute {
            val usage = ImageKind.values().associateWith(a.imageLoader.imageStore::usage)
            val player = playerCacheSize()
            val posts = a.homePosts.channelPosts.size()
            val catalogBytes = a.feedLoader.channelIndex.size()
            val updates = Space.size(File(a.cacheDir, "updates"))
            val avatarIndex = Space.size(File(a.dataDir, "shared_prefs/channel_art.xml"))
            val personal = Space.size(File(a.dataDir, "shared_prefs/library.xml"))
            a.runOnUiThread {
                if (a.isDestroyed || !content.isAttachedToWindow) return@runOnUiThread
                fun images(kind: ImageKind) = usage.getValue(kind).let { (bytes, count) ->
                    "$count image${if (count > 1) "s" else ""} · limite ${Space.label(a.imageLoader.imageStore.cap(kind))}" to bytes }
                val rows = listOf(
                    images(ImageKind.VIDEOS).let { (amount, bytes) -> CacheRow(Glyph.PLAY, accent, "Miniatures des vidéos",
                        "Aperçus affichés dans l’accueil, la recherche et les chaînes.", bytes, amount) { a.imageLoader.imageStore.clear(ImageKind.VIDEOS) } },
                    images(ImageKind.SHORTS).let { (amount, bytes) -> CacheRow(Glyph.SHORTS, accentEnd, "Miniatures des Shorts",
                        "Visuels verticaux des Shorts.", bytes, amount) { a.imageLoader.imageStore.clear(ImageKind.SHORTS) } },
                    images(ImageKind.AVATARS).let { (amount, bytes) -> CacheRow(Glyph.CHANNELS, 0xFF16B8A0.toInt(), "Images de profil des chaînes",
                        "Avatars et leurs adresses mémorisées (${a.avatars.avatarUrls.size}).", bytes + avatarIndex, amount) {
                        a.imageLoader.imageStore.clear(ImageKind.AVATARS)
                        a.avatars.avatarUrls.clear(); a.avatars.avatarTried.clear()
                        a.getSharedPreferences("channel_art", Context.MODE_PRIVATE).edit().clear().apply()
                    } },
                    images(ImageKind.MEDIA).let { (amount, bytes) -> CacheRow(Glyph.LIST, 0xFFF5A524.toInt(), "Bannières et images de posts",
                        "Bannières des chaînes, images des posts et des playlists.", bytes, amount) { a.imageLoader.imageStore.clear(ImageKind.MEDIA) } },
                    CacheRow(Glyph.COMMENT, accent, "Posts des chaînes", "Textes et références des posts affichés dans les chaînes et l’accueil.",
                        posts, "Cache des publications") {
                        a.homePosts.channelPosts.clear()
                        a.homePosts.feedPostAttempts.clear()
                        a.homePosts.feedPostRequest++
                        a.homePosts.feedPosts = null
                        a.homePosts.feedPostsCollecting = false
                        a.channelsScreen.channelPage.refresh()
                    },
                    CacheRow(Glyph.PLAY, 0xFF4F7DFF.toInt(), "Lecteur vidéo", "Données temporaires des lecteurs intégré et direct.",
                        player, "Cache du navigateur et des flux directs") {
                        runCatching { WebView(a).apply { clearCache(true); destroy() } }
                        playerCacheDirs().forEach { it.deleteRecursively() }
                        runCatching { DirectMediaCache.clear(a.applicationContext) }
                    },
                    CacheRow(Glyph.DOWNLOAD, 0xFF8A8FA3.toInt(), "Mises à jour téléchargées", "Fichiers d’installation de DigTube déjà utilisés.",
                        updates, if (updates > 0) "Fichier APK conservé" else "Aucun fichier") {
                        File(a.cacheDir, "updates").listFiles().orEmpty().forEach { it.deleteRecursively() }
                    },
                    CacheRow(Glyph.SEARCH, 0xFF9B6BFF.toInt(), "Résultats et flux en mémoire", "Fils, recherches, pages de chaînes et " +
                        "vidéos déjà chargés, et index des dernières vidéos de tes chaînes. Libérés aussi à la fermeture de l’appli (sauf l’index).", catalogBytes, "$results élément${if (results > 1) "s" else ""}") {
                        a.feedLoader.feedCache = null; a.home.discoveryCache = null
                        // L’index des dernières vidéos de tes chaînes est reconstruit au prochain chargement du fil.
                        a.feedLoader.channelIndex.clear()
                        a.searchScreen.searchResults = Page(emptyList()); a.searchScreen.shortResults = Page(emptyList())
                        a.searchScreen.channelResults = emptyList(); a.searchScreen.channelPreviews.clear(); a.searchScreen.expandedChannels.clear()
                        a.channelsScreen.suggestedChannels = emptyList(); a.knownVideos.evictAll(); a.channelsScreen.channelPage.refresh()
                    },
                    CacheRow(Glyph.SPARK, a.getColor(R.color.sparkle), "Images en mémoire vive", "Images prêtes à l’affichage, " +
                        "libérées automatiquement si le téléphone manque de mémoire.", 0, "${Space.label(ram)} sur 28 Mo") { a.imageLoader.thumbnails.evictAll() }
                )
                renderStorage(content, rows, personal)
            }
        }
    }

    private fun renderStorage(content: LinearLayout, all: List<CacheRow>, personal: Long) {
        content.removeAllViews()
        // Du plus gros au plus petit ; les caches en mémoire vive (sans taille disque) ferment la liste.
        val rows = all.sortedByDescending { it.bytes }
        val total = rows.sumOf { it.bytes }
        // En-tête : total en grand et barre segmentée aux couleurs de chaque catégorie.
        content.addView(label("Espace occupé par les caches", 13, muted, true).apply { setPadding(dp(2), dp(12), 0, 0) })
        content.addView(gradientText(label(Space.label(total), 28, textColor, true)).apply { typeface = Typeface.create("sans-serif", Typeface.BOLD) })
        val bar = row().apply {
            background = rounded(surface, PILL)
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }
        rows.filter { it.bytes > 0 }.forEach { item ->
            bar.addView(View(a).apply { setBackgroundColor(item.color) },
                LinearLayout.LayoutParams(0, -1, maxOf(item.bytes.toFloat() / maxOf(total, 1), .015f)))
        }
        content.addView(bar, LinearLayout.LayoutParams(-1, dp(14)).apply { setMargins(0, dp(8), 0, dp(10)) })

        rows.forEach { item ->
            val line = row().apply {
                gravity = Gravity.CENTER_VERTICAL
                background = rounded(surface, 18)
                setPadding(dp(12), dp(10), dp(8), dp(10))
            }
            line.addView(FrameLayout(a).apply {
                background = rounded((item.color and 0xFFFFFF) or 0x2E000000, 12)
                addView(icon(item.glyph, item.color), FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
            }, LinearLayout.LayoutParams(dp(38), dp(38)))
            val copy = column().apply { setPadding(dp(12), 0, dp(8), 0) }
            val titleRow = row()
            titleRow.addView(label(item.title, 16, textColor, true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END },
                LinearLayout.LayoutParams(0, -2, 1f))
            titleRow.addView(label(if (item.bytes > 0) Space.label(item.bytes) else "—", 14, item.color, true).apply { setPadding(dp(6), 0, 0, 0) })
            copy.addView(titleRow)
            copy.addView(label(item.detail, 12, muted))
            copy.addView(label(item.amount, 12, textColor).apply { setPadding(0, dp(2), 0, 0) })
            line.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
            item.clear?.let { clear ->
                line.addView(label("Vider", 13, item.color, true).apply {
                    gravity = Gravity.CENTER
                    minHeight = dp(36)
                    setPadding(dp(14), 0, dp(14), 0)
                    background = RippleDrawable(ColorStateList.valueOf(0x263446a3),
                        GradientDrawable().apply { setColor(card); cornerRadius = dp(18).toFloat(); setStroke(dp(1), (item.color and 0xFFFFFF) or 0x66000000) }, null)
                    isFocusable = true
                    contentDescription = "Vider : ${item.title}"
                    setOnClickListener {
                        clear()
                        notice(if (item.bytes > 0) "${item.title} : ${Space.label(item.bytes)} libérés." else "${item.title} : vidé.")
                        a.show(Screen.SETTINGS, a.pageScroll.readingOrigin?.scrollY ?: 0)
                    }
                })
            }
            content.addView(line, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(4), 0, dp(4)) })
        }

        content.addView(button("Tout vider", glyph = Glyph.TRASH) {
            confirmSheet(Glyph.TRASH, "Vider tous les caches ?",
                "${Space.label(total)} seront libérés. Les images et résultats se rechargeront au fil de la navigation.\n\n" +
                    "Tes J’aime, abonnements, historique, réglages et clés sont conservés.", "Tout vider") {
                rows.forEach { row -> row.clear?.invoke() }
                notice("Caches vidés : ${Space.label(total)} libérés.")
                a.show(Screen.SETTINGS)
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(10), 0, dp(4)) })

        // Rappel : les données personnelles ne sont pas un cache.
        val mine = row().apply {
            background = rounded(accentSurface, 18)
            setPadding(dp(12), dp(10), dp(6), dp(10))
            isFocusable = true
            setOnClickListener { a.settingsScreen.openSettings(SettingsPage.DATA) }
        }
        mine.addView(icon(Glyph.HEART_FILLED, accent), LinearLayout.LayoutParams(dp(20), dp(20)))
        val copy = column().apply { setPadding(dp(12), 0, dp(6), 0) }
        copy.addView(label("Tes données personnelles · ${Space.label(personal)}", 14, textColor, true))
        copy.addView(label("J’aime, abonnements, historique et réglages : jamais touchés ici. À gérer dans Historique et données.", 12, muted))
        mine.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        mine.addView(icon(Glyph.CHEVRON, accent), LinearLayout.LayoutParams(dp(18), dp(18)))
        content.addView(mine, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
    }
}
