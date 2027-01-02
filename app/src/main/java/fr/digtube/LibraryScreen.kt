package fr.digtube

import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.InputFilter
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout

/** Écran Vous : reprise, J’aime, playlists locales et images du profil. */
internal class LibraryScreen(a: MainActivity) : Ui(a) {
    val localPlaylists by lazy {
        val prefs = a.getSharedPreferences("local_playlists", Context.MODE_PRIVATE)
        LocalPlaylists({ prefs.getString("lists", null) }, { prefs.edit().putString("lists", it).apply() })
    }
    var localPlaylistId = LocalPlaylists.WATCH_LATER
    var localPlaylistBack = Screen.LIBRARY
    private val profileStorage by lazy { ProfileStorage(a) }
    var profileOwner = "guest"
    var profilePictures = ProfilePictures()
    var pickerOwner: String? = null

    fun personal() {
        a.accountPanel.youtubeAccountPanel()
        val tiles = row().apply { gravity = Gravity.TOP }
        listOf(
            Triple<Glyph, String, () -> Unit>(Glyph.HISTORY, "Historique", { a.historyScreen.openHistory(0) }),
            Triple<Glyph, String, () -> Unit>(Glyph.STUDIO, "Atelier", { a.show(Screen.STUDIO) }),
            Triple<Glyph, String, () -> Unit>(Glyph.LINK, "Lien", { a.searchScreen.openLink() })
        ).forEachIndexed { index, (glyph, name, action) ->
            tiles.addView(tile(glyph, name, action), LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (index > 0) marginStart = dp(8)
            })
        }
        a.body.addView(tiles)
        gap(a.body)
        // « À regarder plus tard » et les playlists du téléphone tiennent sur une seule rangée de tuiles.
        val lists = row().apply { gravity = Gravity.TOP }
        lists.addView(tile(Glyph.WATCH_LATER, "À regarder plus tard") { openLocalPlaylist(LocalPlaylists.WATCH_LATER) },
            LinearLayout.LayoutParams(0, -2, 1f))
        lists.addView(tile(Glyph.LIST, "Playlists") { a.show(Screen.LOCAL_PLAYLISTS) },
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
        a.body.addView(lists, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        gap(a.body)
        sectionLink("Captures", Glyph.CAMERA) { a.show(Screen.CAPTURES) }
        resumeShelf(Screen.LIBRARY, 3)
        val channels = library.likedChannels()
        if (channels.isNotEmpty()) {
            sectionHeader(a.body, "Chaînes que j’aime", "${channels.size}") { a.historyScreen.openHistory(1) }
            // Le rafraîchissement ne doit vider que la rangée, jamais la page entière.
            val favourites = column()
            a.body.addView(favourites)
            a.home.favouriteStrip(favourites)
        }
        val liked = library.liked()
        sectionHeader(a.body, "Vidéos que j’aime", if (liked.isEmpty()) null else "${liked.size}") { a.historyScreen.openHistory(1) }
        if (liked.isEmpty()) empty(a.body, Glyph.HEART, "Touche ♥ sur une vidéo pour la retrouver ici et affiner tes recommandations.")
        liked.take(12).forEach {
            val video = a.knownVideos.get(it.id) ?: it
            a.videoCards.compactRow(a.body, video, Screen.LIBRARY, showChannel = true)
        }
        if (liked.size > 12) a.body.addView(button("Tous mes J’aime", glyph = Glyph.HEART) { a.historyScreen.openHistory(1) })
    }

    private fun openLocalPlaylist(id: String) {
        localPlaylistId = id
        localPlaylistBack = a.screen.takeIf { it == Screen.LOCAL_PLAYLISTS } ?: Screen.LIBRARY
        a.show(Screen.LOCAL_PLAYLIST)
    }

    fun localPlaylistIndex() {
        a.body.addView(button("Nouvelle playlist", primary = true, glyph = Glyph.PLUS) {
            editLocalPlaylistName { name -> localPlaylists.create(name)?.let { openLocalPlaylist(it.id); true } ?: false }
        })
        gap(a.body)
        val lists = localPlaylists.all()
        lists.forEach { playlist ->
            val count = playlist.videos.size
            sectionLink(playlist.name, if (playlist.watchLater) Glyph.WATCH_LATER else Glyph.LIST,
                if (count == 1) "1 vidéo" else "$count vidéos") { openLocalPlaylist(playlist.id) }
        }
    }

    fun localPlaylistDetails() {
        val playlist = localPlaylists.get(localPlaylistId) ?: return
        val actions = row()
        actions.addView(button("Ajouter un lien", glyph = Glyph.PLUS) {
            ask("Ajouter une vidéo", "Lien YouTube", limit = 500) { input ->
                val video = YouTubeLinks.video(input)
                if (video == null) notice("Lien vidéo YouTube invalide.")
                else {
                    val known = a.knownVideos.get(video.id) ?: video
                    localPlaylists.add(playlist.id, known.copy(explicitShort = video.explicitShort || known.explicitShort))
                    a.show(Screen.LOCAL_PLAYLIST, a.pageScroll.readingOrigin?.scrollY ?: 0)
                }
            }
        }, LinearLayout.LayoutParams(if (playlist.watchLater) -2 else 0, -2, if (playlist.watchLater) 0f else 1f))
        if (!playlist.watchLater) actions.addView(button("Modifier", glyph = Glyph.MORE) {
            optionSheet("Options de la playlist", listOf(
                Triple(Glyph.LIST, "Renommer") {
                    editLocalPlaylistName(playlist.name) { name ->
                        localPlaylists.rename(playlist.id, name).also { if (it) a.show(Screen.LOCAL_PLAYLIST) }
                    }
                },
                Triple(Glyph.TRASH, "Supprimer la playlist") {
                    confirmSheet(Glyph.TRASH, "Supprimer cette playlist ?",
                        "Cette action retire la playlist « ${playlist.name} » de ce téléphone.", "Supprimer", danger = true) {
                        localPlaylists.delete(playlist.id)
                        a.show(localPlaylistBack)
                    }
                }
            ))
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
        a.body.addView(actions)
        gap(a.body)
        if (playlist.videos.isEmpty()) {
            empty(a.body, Glyph.SAVE, "Ajoute un lien ou utilise le bouton Enregistrer sur une vidéo.")
            return
        }
        val videos = playlist.videos.map { saved ->
            (a.knownVideos.get(saved.id) ?: saved).let { video -> video.copy(explicitShort = saved.explicitShort || video.explicitShort) }
        }
        videos.forEachIndexed { index, video ->
            a.videoCards.compactRow(a.body, video, Screen.LOCAL_PLAYLIST, showChannel = true, onPlay = {
                if (video.explicitShort) {
                    val clips = videos.filter(Video::explicitShort)
                    a.shortPlayer.openShorts(clips, clips.indexOf(video), Screen.LOCAL_PLAYLIST)
                } else a.playback.watch(video, Screen.LOCAL_PLAYLIST)
            }, onOptions = {
                fun refreshList() = a.show(Screen.LOCAL_PLAYLIST, a.pageScroll.readingOrigin?.scrollY ?: 0)
                optionSheet(video.label, buildList {
                    add(Triple(Glyph.SAVE, "Enregistrer dans une autre playlist") { chooseLocalPlaylist(video, playlist.id) })
                    if (index > 0) add(Triple(Glyph.BACK, "Remonter d’une place") {
                        localPlaylists.move(playlist.id, video.id, -1); refreshList()
                    })
                    if (index < videos.lastIndex) add(Triple(Glyph.FORWARD, "Descendre d’une place") {
                        localPlaylists.move(playlist.id, video.id, 1); refreshList()
                    })
                    add(Triple(Glyph.TRASH, "Retirer de la playlist") {
                        localPlaylists.remove(playlist.id, video.id)
                        refreshList()
                    })
                })
            })
        }
    }

    fun saveDiscovery(videos: List<Video>) {
        editLocalPlaylistName { name ->
            localPlaylists.createWithVideos(name, videos)?.let {
                notice("Playlist créée · ${it.videos.size} éléments")
                true
            } ?: false
        }
    }

    fun watchDiscovery(video: Video, results: List<Video>) {
        if (video.explicitShort) {
            val shorts = results.filter { it.explicitShort }
            a.shortPlayer.openShorts(shorts, shorts.indexOfFirst { it.id == video.id }.coerceAtLeast(0))
        } else a.playback.watch(video, a.screen)
    }

    private fun editLocalPlaylistName(previous: String = "", submit: (String) -> Boolean) {
        editCollectionName(Glyph.LIST, if (previous.isBlank()) "Nouvelle playlist" else "Renommer la playlist",
            "Nom de la playlist", if (previous.isBlank()) "Créer" else "Enregistrer", previous, submit)
    }

    fun editCollectionName(glyph: Glyph, title: String, hint: String, action: String, typed: String = "",
                                   submit: (String) -> Boolean) {
        val field = input(hint).apply {
            filters = arrayOf(InputFilter.LengthFilter(64))
            setText(typed)
            setSelection(length())
        }
        confirmSheet(glyph, title, "", action, extra = field) {
            val name = field.text.toString().trim()
            if (name.isBlank() || !submit(name)) {
                editCollectionName(glyph, title, hint, action, name, submit)
                notice(if (name.isBlank()) "Saisis un nom." else "Ce nom est déjà utilisé.")
            }
        }
    }

    fun chooseLocalPlaylist(video: Video, except: String? = null) {
        optionSheet("Enregistrer dans…", buildList {
            localPlaylists.all().filterNot { it.id == except }.forEach { playlist ->
                val saved = playlist.videos.any { it.id == video.id }
                add(Triple(if (saved) Glyph.CHECK else Glyph.SAVE,
                    if (saved) "Retirer de ${playlist.name}" else playlist.name) {
                    if (saved) localPlaylists.remove(playlist.id, video.id) else localPlaylists.add(playlist.id, video)
                    notice(if (saved) "Vidéo retirée de la liste." else "Vidéo enregistrée.", short = true)
                })
            }
            add(Triple(Glyph.PLUS, "Nouvelle playlist") {
                editLocalPlaylistName { title ->
                    localPlaylists.create(title, video)?.let { notice("Vidéo enregistrée.", short = true); true } ?: false
                }
            })
        })
    }

    fun resumeShelf(from: Screen, limit: Int) {
        val entries = library.resumeVideos()
        if (entries.isEmpty()) return
        val shelf = column().also(a.body::addView)
        section(shelf, "Reprendre la lecture", null)
        fun addEntry(entry: Pair<Video, Int>) {
            val (saved, position) = entry
            val video = (a.knownVideos.get(saved.id) ?: saved).copy(explicitShort = false)
            a.videoCards.compactRow(shelf, video, from, showChannel = true, note = "Reprendre à ${a.videoCards.durationLabel(position.toLong())}",
                onPlay = { a.playback.watch(video, from, startAt = position.toDouble()) })
        }
        entries.take(limit).forEach(::addEntry)
        if (entries.size > limit) {
            // Accueil : uniquement la dernière vidéo commencée, les autres restent dans Vous.
            if (from != Screen.HOME) {
                val more = button("Voir toutes les vidéos à reprendre") {
                    shelf.removeViewAt(shelf.childCount - 1)
                    entries.drop(limit).forEach(::addEntry)
                }
                shelf.addView(more)
            }
        }
        gap(a.body)
    }

    /** Carte profil : bandeau dégradé, avatar, statut de connexion, chiffres clés et actions. */
    fun loadProfilePictures() {
        val owner = profileOwner
        profileStorage.load(owner) { pictures ->
            a.runOnUiThread {
                if (a.isDestroyed || owner != profileOwner || pictures == profilePictures) return@runOnUiThread
                profilePictures = pictures
                a.navigationBar.capsuleBar = null
                if (a.screen == Screen.LIBRARY) a.show(a.screen, a.pageScroll.readingOrigin?.scrollY ?: 0) else a.navigationBar.refreshRail()
            }
        }
    }

    fun changeProfileImage(owner: String, kind: ProfileImage, uri: Uri?) {
        profileStorage.change(owner, kind, uri) { success ->
            a.runOnUiThread {
                if (a.isDestroyed) return@runOnUiThread
                if (!success) notice("Modification impossible. Réessaie avec une autre image.")
                else if (owner == profileOwner) {
                    loadProfilePictures()
                    notice(if (uri == null) "Image par défaut rétablie." else "Image enregistrée uniquement dans DigTube.", true)
                }
            }
        }
    }

    fun editProfilePictures() {
        val owner = profileOwner
        fun pick(kind: ProfileImage) {
            pickerOwner = owner
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
            }
            runCatching { a.startActivityForResult(intent, kind.request) }.onFailure {
                pickerOwner = null
                notice("Impossible d’ouvrir le sélecteur d’images.")
            }
        }
        val origin = if (owner == "guest") "par défaut" else "YouTube"
        optionSheet("Profil local · DigTube", buildList {
            add(Triple(Glyph.PORTRAIT, "Choisir mon avatar") { pick(ProfileImage.AVATAR) })
            add(Triple(Glyph.IMAGE, "Choisir mon arrière-plan") { pick(ProfileImage.BANNER) })
            if (profilePictures.avatar != null) add(Triple(Glyph.REFRESH, "Rétablir l’avatar $origin") {
                changeProfileImage(owner, ProfileImage.AVATAR, null)
            })
            if (profilePictures.banner != null) add(Triple(Glyph.REFRESH, "Rétablir l’arrière-plan $origin") {
                changeProfileImage(owner, ProfileImage.BANNER, null)
            })
        })
    }

    fun personalAvatar(channel: Channel?, size: Int, clickable: Boolean = false): View {
        val local = profilePictures.avatar
        if (local != null) return ImageView(a).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(surface) }
            clipToOutline = true
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageBitmap(local)
            if (clickable && channel != null) {
                contentDescription = "Ouvrir la chaîne ${channel.name}"
                setOnClickListener { a.channelsScreen.openChannel(channel) }
            }
        }
        if (channel != null) return a.avatars.avatar(channel.id, channel.name, size, clickable)
        return FrameLayout(a).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(surface, accentSurface))
                .apply { shape = GradientDrawable.OVAL }
            addView(icon(Glyph.LIBRARY, muted), FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER))
        }
    }
}
