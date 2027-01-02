package fr.digtube

import android.content.Context
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.text.Html
import android.util.Log
import android.util.LruCache
import android.util.Xml
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser

data class Video(
    val id: String,
    val title: String = "",
    val channel: String = "",
    val channelId: String = "",
    val thumbnail: String = "",
    val published: String = "",
    val seconds: Long? = null,
    val explicitShort: Boolean = false,
    val views: Long? = null,
    val description: String = ""
) {
    val label get() = title.ifBlank { "Vidéo YouTube · $id" }
    val publishedInstant get() = if (published.isBlank()) null else try {
        OffsetDateTime.parse(published).toInstant()
    } catch (_: DateTimeParseException) {
        null
    }
}

data class Channel(val id: String, val name: String)

internal fun avatarOf(snippet: JSONObject): String {
    val thumbs = snippet.optJSONObject("thumbnails") ?: return ""
    return (thumbs.optJSONObject("high") ?: thumbs.optJSONObject("medium") ?: thumbs.optJSONObject("default"))
        ?.optString("url")?.takeIf { it.startsWith("https://") }.orEmpty()
}

internal fun bannerOf(item: JSONObject): String {
    val url = item.optJSONObject("brandingSettings")?.optJSONObject("image")?.optString("bannerExternalUrl").orEmpty()
    return if (url.startsWith("https://")) "$url=w1280-fcrop64=1,00005a57ffffa5a8-k-c0xffffffff-no-nd-rj" else ""
}

internal fun channelsByLatestUpload(channels: List<Channel>, videos: Sequence<Video>): List<Channel> {
    val ids = channels.mapTo(HashSet(), Channel::id)
    val latest = HashMap<String, Instant>()
    for (video in videos) {
        if (video.channelId !in ids) continue
        val published = video.publishedInstant ?: continue
        latest.merge(video.channelId, published, ::maxOf)
    }
    return channels.sortedWith(compareByDescending<Channel> { latest[it.id] })
}

data class ChannelProfile(
    val id: String,
    val name: String,
    val handle: String = "",
    val description: String = "",
    val avatar: String = "",
    val banner: String = "",
    val subscribers: Long? = null,
    val videoCount: Long? = null
) {
    val channel get() = Channel(id, name.ifBlank { id })
}

/** Publication de l’onglet Posts d’une chaîne (texte, images numérotées, vidéo jointe). */
data class Post(
    val id: String,
    val author: String,
    val authorAvatar: String,
    val text: String,
    val published: String,
    val likes: String,
    val comments: String,
    val images: List<String>,
    val videoId: String?
)

/** Chaîne trouvée sur YouTube pour la découverte, avec ce qui l’a fait remonter. */
data class ChannelLead(val profile: ChannelProfile, val reason: String, val titles: List<String> = emptyList())

data class Playlist(val id: String, val title: String, val thumbnail: String, val count: Long?)

enum class ChannelSort(val label: String) { RECENT("Les plus récentes"), POPULAR("Populaires"), OLDEST("Les plus anciennes") }

data class LikedChannel(val id: String, val name: String, val avatar: String, val at: Long)

/** Une vidéo vue : dernier visionnage, premier visionnage et nombre de lectures. */
data class Watched(
    val video: Video, val short: Boolean, val at: Long, val first: Long, val count: Int,
    val engagement: Double = 0.0, val quickSkips: Double = 0.0,
    /** Captures d’écran faites depuis la vidéo et date de la dernière. */
    val captures: Int = 0, val capturedAt: Long = 0
)

/** Une action récente (J’aime, abonnement, lecture, export…) et ce sur quoi elle porte. */
data class ActivityEntry(val at: Long, val kind: String, val title: String, val target: String)
data class PublicComment(val author: String, val text: String, val likes: Long? = null, val date: String = "", val replies: Int = 0)
data class Page<T>(val items: List<T>, val next: String? = null)

object YouTubeLinks {
    private val videoId = Regex("[A-Za-z0-9_-]{11}")
    private val channelId = Regex("UC[A-Za-z0-9_-]{22}")

    fun isVideoId(value: String) = videoId.matches(value)
    fun isChannelId(value: String) = channelId.matches(value)

    private fun url(input: String): Uri {
        val text = input.trim()
        return Uri.parse(if (text.contains("://")) text else "https://$text")
    }

    private fun youtube(uri: Uri) =
        uri.scheme == "https" && uri.host in listOf("youtube.com", "www.youtube.com", "m.youtube.com")

    /** [bare] : accepter un identifiant seul (11 caractères). Désactivé pour la recherche, où « lineborrajo » est un mot. */
    fun video(input: String, bare: Boolean = true): Video? {
        val uri = url(input)
        val segments = uri.pathSegments
        val short = youtube(uri) && segments.firstOrNull() == "shorts"
        val id = when {
            bare && isVideoId(input.trim()) -> input.trim()
            uri.scheme == "https" && uri.host == "youtu.be" -> segments.firstOrNull()
            youtube(uri) && segments.firstOrNull() == "watch" -> uri.getQueryParameter("v")
            youtube(uri) && segments.firstOrNull() in listOf("shorts", "embed", "live") -> segments.getOrNull(1)
            else -> null
        }
        return id?.takeIf(::isVideoId)?.let { Video(it, explicitShort = short) }
    }

    fun channel(input: String): Pair<String, String>? {
        val value = input.trim()
        if (isChannelId(value)) return "id" to value
        if (value.startsWith("@")) return "forHandle" to value
        val uri = url(value)
        if (!youtube(uri)) return null
        val path = uri.pathSegments
        return when {
            path.firstOrNull()?.startsWith("@") == true -> "forHandle" to path.first()
            path.firstOrNull() == "channel" && isChannelId(path.getOrNull(1).orEmpty()) -> "id" to path[1]
            else -> null
        }
    }
}

class Library(context: Context) {
    private companion object {
        /** Données dont dépend le moteur de recommandation. */
        val RECOMMENDER_KEYS = listOf("liked", "liked_channels", "channels", "tuning", "disliked", "hidden_channels")
    }

    private val prefs = context.getSharedPreferences("library", Context.MODE_PRIVATE)
    private val appContext = context.applicationContext

    // ---------- Historique SQLite et fenêtre récente en mémoire

    private val historyDb = HistoryDatabase(appContext) { operation, block -> timed(operation) { block() } }
    private val historyMemory = HistoryMemory(historyDb, historyDb::archived)
    /** Chargement en arrière-plan, lancé à la fin de la construction (bloc init en bas de la classe). */
    private val historyLoad: Future<*>
    /**
     * Travail de l’historique que l’écran n’attend pas (suivi de lecture, complément d’une entrée, captures, journal
     * d’activité) : fait en arrière-plan, dans l’ordre d’arrivée. Seul l’ajout d’une lecture reste immédiat (l’appli
     * a besoin tout de suite de son numéro). Une ancienne fiche est relue à la demande.
     */
    private val historyTasks = Executors.newSingleThreadExecutor { task ->
        Thread(task, "digtube-history-tasks").apply { priority = Thread.NORM_PRIORITY - 1 }
    }
    private val activityLock = Any()

    /** Historique prêt à l’emploi : attend la fin du chargement s’il n’est pas encore terminé (rare). */
    private val history: HistoryMemory
        get() {
            if (!historyLoad.isDone) runCatching { historyLoad.get() }
            return historyMemory
        }

    private val seenCounts = linkedMapOf<String, Int>()
    @Volatile private var historyAvailable = false

    private fun loadHistory() {
        try {
            if (!prefs.getBoolean("history_in_db", false)) {
                // Anciennes données (texte JSON dans les préférences) : copiées une fois dans la base, puis effacées.
                val entries = parse(prefs.getString("watched", null)).mapNotNull { HistoryEntry.fromJson(it) }
                val started = System.currentTimeMillis()
                val positions = parse(prefs.getString("resume_local", null)).mapIndexedNotNull { index, json ->
                    json.optString("id").takeIf(YouTubeLinks::isVideoId)?.let { it to (json.optInt("seconds") to started - index) }
                }.toMap()
                timed("history_migration") { historyDb.migrateLegacy(entries, positions) }
                prefs.edit().remove("watched").remove("resume_local").putBoolean("history_in_db", true).commit()
            }
            runCatching {
                val legacy = prefs.getString("impressions", null)
                if (legacy != null) {
                    val json = JSONObject(legacy)
                    historyDb.applyImpressions(json.keys().asSequence().associateWith { json.getInt(it) })
                    prefs.edit().remove("impressions").apply()
                }
                seenCounts.putAll(historyDb.impressions())
            }
            timed("history_load") {
                val index = historyDb.summaries()
                val positions = historyDb.readResume()
                val ids = index.take(HistoryMemory.WINDOW).map { it.id } + positions.keys
                historyMemory.load(historyDb.readWatched(ids.distinct()), positions, index)
                historyAvailable = true
            }
        } catch (failure: Exception) {
            // Base indisponible : l’historique reste lisible depuis les anciennes données le temps de la session.
            Log.w("DigTubeHistory", "Base de l’historique indisponible", failure)
            if (!prefs.getBoolean("history_in_db", false)) {
                historyMemory.load(parse(prefs.getString("watched", null)).mapNotNull { HistoryEntry.fromJson(it) }, emptyMap())
            }
        }
    }

    private val historyMemos = HashMap<String, Pair<Long, Any?>>()

    /** Comme [memo], pour une valeur calculée à partir de l’historique : recalculée après chaque modification. */
    @Suppress("UNCHECKED_CAST")
    @Synchronized private fun <T> historyMemo(name: String, build: () -> T): T {
        val revision = history.revision
        historyMemos[name]?.takeIf { it.first == revision }?.let { return it.second as T }
        return build().also { historyMemos[name] = revision to it }
    }

    /** Apparence choisie : 0 = comme le téléphone, 1 = clair, 2 = sombre. */
    var appearance: Int
        get() = prefs.getInt("appearance", 0)
        set(value) { prefs.edit().putInt("appearance", value).commit() }

    /** Recherches récentes, la plus récente d’abord, uniquement sur ce téléphone. */
    var recentSearches: List<String>
        get() = runCatching { JSONArray(prefs.getString("recent_searches", "[]")) }.getOrNull()
            ?.let { array -> List(array.length()) { array.optString(it) }.filter(String::isNotBlank) }.orEmpty()
        set(value) { prefs.edit().putString("recent_searches", JSONArray(value.take(12)).toString()).apply() }

    fun rememberSearch(term: String) {
        recentSearches = listOf(term) + recentSearches.filterNot { it.equals(term, ignoreCase = true) }
    }

    /** Assistant IA (fournisseur, modèle, clé) : jamais exporté. */
    var ai: AiConfig
        get() = AiConfig.decode(prefs.getString("ai", null))
        set(value) { prefs.edit().putString("ai", value.encode().toString()).apply() }

    var apiKey: String
        get() = prefs.getString("youtube_key", "").orEmpty()
        set(value) { prefs.edit().putString("youtube_key", value.trim()).apply() }

    // Lectures gardées en mémoire (voir [memo]) : relues seulement quand la liste enregistrée a changé.
    fun channels(): List<Channel> = memo("channels", "channels") { parse(it).map { o -> Channel(o.getString("id"), o.getString("name")) } }
    fun isFollowed(id: String) = id in memo("channels", "channelIds") { parse(it).mapTo(HashSet()) { o -> o.optString("id") } }
    fun liked(): List<Video> = memo("liked", "liked") { parse(it).map(::decode) }
    fun shorts(): List<Video> = memo("shorts", "shorts") { parse(it).map(::decode) }
    fun isLiked(id: String) = id in memo("liked", "likedIds") { parse(it).mapTo(HashSet()) { o -> o.optString("id") } }

    /** Date du J’aime (millisecondes), 0 pour les J’aime enregistrés avant l’historique. */
    fun likedAt(): Map<String, Long> = memo("liked", "likedAt") { parse(it).associate { o -> o.optString("id") to o.optLong("at") } }

    fun likedChannels(): List<LikedChannel> = memo("liked_channels", "likedChannels") {
        parse(it).map { o -> LikedChannel(o.getString("id"), o.optString("name"), o.optString("avatar"), o.optLong("at")) }
    }

    fun isChannelLiked(id: String) = id in memo("liked_channels", "likedChannelIds") {
        parse(it).mapTo(HashSet()) { o -> o.optString("id") }
    }

    fun dismissedChannels(): List<Channel> = memo("dismissed_channels", "dismissed") {
        parse(it).map { o -> Channel(o.getString("id"), o.optString("name")) }
    }

    fun dismissChannelSuggestion(channel: Channel) {
        val entries = dismissedChannels()
        if (entries.any { it.id == channel.id }) return
        save("dismissed_channels", (listOf(channel) + entries).map(::encodeFollowedChannel))
    }

    fun restoreChannelSuggestion(id: String) {
        save("dismissed_channels", dismissedChannels().filterNot { it.id == id }.map(::encodeFollowedChannel))
    }

    fun toggleChannelLike(channel: Channel, avatar: String = ""): Boolean {
        val old = likedChannels()
        val add = old.none { it.id == channel.id }
        val next = if (add) listOf(LikedChannel(channel.id, channel.name, avatar, System.currentTimeMillis())) + old
            else old.filterNot { it.id == channel.id }
        save("liked_channels", next.map(::encodeChannel))
        note(if (add) "like_channel" else "unlike_channel", channel.name, channel.id)
        return add
    }

    /** Historique de visionnage, le plus récent d’abord. Les anciens compteurs restent lisibles. */
    internal fun watchIndex() = history.summaries()
    internal fun watchPage(rows: List<WatchSummary>) = history.entries(rows).map { it.watched }

    fun watched(): List<Watched> = historyMemo("watched") { timed("history_read") { history.recent().map { it.watched } } }

    /** Identifiants de l’historique (pour « déjà vue », « Nouveau »…), gardés en mémoire comme [watched]. */
    fun watchedIds(): Set<String> = historyMemo("watchedIds") { history.ids() }

    fun recordWatch(video: Video, short: Boolean): Int? = timed("history_add") { recordWatchNow(video, short) }

    private fun recordWatchNow(video: Video, short: Boolean): Int? {
        if (!YouTubeLinks.isVideoId(video.id)) return null
        val (old, entry) = history.record(video, short)
        // Une relecture dans la même demi-heure n’encombre pas le journal d’activité.
        if (old == null || entry.at - old.at > 30 * 60_000L) {
            val kind = if (entry.short) "watch_short" else "watch"
            historyTasks.execute { note(kind, entry.title, entry.id) }
        }
        return entry.count
    }

    internal fun recordPlayback(id: String, count: Int, result: PlaybackResult) {
        historyTasks.execute { timed("history_playback") { history.playback(id, count, result) } }
    }

    /** Complète une entrée de l’historique quand le titre et la chaîne sont connus après coup. */
    fun enrichWatch(video: Video) {
        historyTasks.execute { timed("history_enrich") { history.enrich(video) } }
    }

    /**
     * Capture d’écran enregistrée depuis [video] : compte comme un intérêt pour la vidéo et, plus légèrement, pour
     * sa chaîne (voir [Recommender]). Fait en arrière-plan.
     */
    fun recordCapture(video: Video) {
        if (!YouTubeLinks.isVideoId(video.id)) return
        historyTasks.execute {
            history.capture(video, video.explicitShort)
            note("capture", video.title, video.id)
        }
    }

    fun removeWatch(id: String) = timed("history_remove") { history.remove(id) }

    internal fun resumeVideos(): List<Pair<Video, Int>> {
        val positions = history.positions()
        if (positions.isEmpty()) return emptyList()

        return positions.mapNotNull { (id, seconds) ->
            history.get(id)?.takeUnless { it.short }?.takeIf { seconds >= 5 }?.let { it.video to seconds }
        }
    }

    internal fun saveResume(id: String, seconds: Int) = timed("resume_save") { history.saveResume(id, seconds) }

    fun clearWatched() {
        history.clear()
        clearImpressions()
        prefs.edit().remove("watched").remove("resume_local").apply()
        note("clear_watched", "Historique de visionnage", "")
    }

    /** Nombre de sessions où chaque vidéo a été montrée dans le fil, pour ne pas reproposer sans fin les mêmes. */
    @Synchronized fun impressions(): Map<String, Int> {
        if (!historyLoad.isDone) historyLoad.get()
        return seenCounts.toMap()
    }

    @Synchronized fun addImpressions(ids: Collection<String>) {
        if (ids.isEmpty()) return
        historyLoad.get()
        ids.forEach { id -> seenCounts[id] = (seenCounts.remove(id) ?: 0) + 1 }
        historyDb.saveImpressions(ids.associateWith { seenCounts.getValue(it) })
        while (seenCounts.size > 3000) seenCounts.remove(seenCounts.keys.first())
    }

    fun recentShorts(): Set<String> {
        val since = System.currentTimeMillis() - 3 * 24 * 60 * 60_000L
        return objects("short_exposures").filter { it.optLong("at") >= since }.mapTo(HashSet()) { it.optString("id") }
    }

    fun noteShortExposures(ids: Set<String>) {
        if (ids.isEmpty()) return
        val now = System.currentTimeMillis()
        val previous = objects("short_exposures").filterNot { it.optString("id") in ids }
        save("short_exposures", (ids.map { JSONObject().put("id", it).put("at", now) } + previous).take(1000))
    }

    @Synchronized fun clearImpressions() {
        historyLoad.get()
        seenCounts.clear()
        historyDb.clearImpressions()
        prefs.edit().remove("impressions").remove("short_exposures").apply()
    }

    /** Journal des dernières actions, la plus récente d’abord. */
    fun activity(): List<ActivityEntry> = objects("activity").map {
        ActivityEntry(it.optLong("at"), it.optString("kind"), it.optString("title"), it.optString("target"))
    }

    fun note(kind: String, title: String, target: String = "") {
        val entry = JSONObject().put("at", System.currentTimeMillis()).put("kind", kind).put("title", title).put("target", target)
        // Verrou : le journal est aussi complété en arrière-plan (lectures, captures), sans perdre de ligne.
        synchronized(activityLock) { save("activity", (listOf(entry) + objects("activity")).take(300)) }
    }

    fun removeChannelLike(id: String) = save("liked_channels", likedChannels().filterNot { it.id == id }.map(::encodeChannel))
    fun removeLike(id: String) = save("liked", objects("liked").filterNot { it.optString("id") == id })

    /** Vrai tant qu’aucune donnée personnelle n’est enregistrée (première installation ou réinstallation). */
    fun isEmpty() = objects("liked").isEmpty() && objects("liked_channels").isEmpty() &&
        objects("channels").isEmpty() && objects("dismissed_channels").isEmpty() &&
        objects("shorts").isEmpty() && history.size() == 0 && !prefs.contains("tuning")

    var restoreOffered: Boolean
        get() = prefs.getBoolean("restore_offered", false)
        set(value) { prefs.edit().putBoolean("restore_offered", value).apply() }

    var backupHash: Int
        get() = prefs.getInt("backup_hash", 0)
        set(value) { prefs.edit().putInt("backup_hash", value).apply() }

    /** Contenu sauvegardé, sans la date d’export, pour savoir si une nouvelle sauvegarde est utile. */
    fun canBackUp(): Boolean = historyLoad.isDone && historyAvailable

    fun backupSignature(): Int = listOf("liked", "liked_channels", "channels", "dismissed_channels", "shorts", "tuning", "disliked")
        .joinToString("|") { prefs.getString(it, "").orEmpty() }.hashCode() * 31 + history.signature()

    fun clearHistory() {
        prefs.edit().remove("liked").remove("liked_channels").apply()
        note("clear_likes", "Tous les J’aime", "")
    }

    var tuning: Tuning
        get() = memo("tuning", "tuning") { Tuning.decode(it) }
        set(value) { prefs.edit().putString("tuning", value.encode().toString()).apply() }

    /** Export lisible des données locales. La clé API n’est jamais exportée. */
    fun export(): String = JSONObject()
        .put("format", "digtube-export")
        .put("version", 1)
        .put("exportedAt", Instant.now().toString())
        .put("likedVideos", JSONArray(objects("liked").map { item ->
            JSONObject(item.toString()).also { if (it.optLong("at") > 0) it.put("likedAt", Instant.ofEpochMilli(it.optLong("at")).toString()) }
        }))
        .put("likedChannels", JSONArray(objects("liked_channels").map { item ->
            JSONObject(item.toString()).also { if (it.optLong("at") > 0) it.put("likedAt", Instant.ofEpochMilli(it.optLong("at")).toString()) }
        }))
        .put("followedChannels", JSONArray(objects("channels")))
        .put("dismissedChannels", JSONArray(objects("dismissed_channels")))
        .put("savedShorts", JSONArray(objects("shorts")))
        .put("dislikedVideos", JSONArray(objects("disliked")))
        .put("watchHistory", JSONArray(history.entries().map { item ->
            item.toJson().apply {
                remove("playback")
                put("watchedAt", Instant.ofEpochMilli(item.at).toString())
            }
        }))
        .put("recommendationSettings", tuning.encode())
        .toString(2)

    /** Historique des J’aime au format CSV (séparateur point-virgule, lisible par Excel en français). */
    fun exportCsv(): String {
        fun cell(value: String) = "\"" + value.replace("\"", "\"\"") + "\""
        fun date(at: Long) = if (at > 0) Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault())
            .toLocalDateTime().withNano(0).toString().replace('T', ' ') else ""
        val lines = mutableListOf("type;date;titre;chaine;lien")
        objects("liked").forEach {
            val short = it.optBoolean("short")
            val link = if (short) "https://www.youtube.com/shorts/${it.optString("id")}" else "https://www.youtube.com/watch?v=${it.optString("id")}"
            lines += listOf(if (short) "short" else "video", date(it.optLong("at")), it.optString("title"),
                it.optString("channel"), link).joinToString(";", transform = ::cell)
        }
        likedChannels().forEach {
            lines += listOf("chaine", date(it.at), it.name, it.name, "https://www.youtube.com/channel/${it.id}")
                .joinToString(";", transform = ::cell)
        }
        history.entries().forEach {
            val link = if (it.short) "https://www.youtube.com/shorts/${it.id}" else "https://www.youtube.com/watch?v=${it.id}"
            lines += listOf(if (it.short) "short vu" else "video vue", date(it.at), it.title, it.channel, link)
                .joinToString(";", transform = ::cell)
        }
        return lines.joinToString("\r\n")
    }

    /** Fusionne un export DigTube : ajoute ce qui manque, ne supprime rien. Retourne le nombre d’éléments ajoutés. */
    fun import(text: String): Int {
        val data = JSONObject(text)
        require(data.optString("format") == "digtube-export") { "Ce fichier n’est pas un export DigTube." }
        fun list(name: String) = data.optJSONArray(name)?.let { array -> List(array.length()) { array.optJSONObject(it) }.filterNotNull() }.orEmpty()
        var added = 0
        fun merge(key: String, incoming: List<JSONObject>, valid: (String) -> Boolean) {
            val current = objects(key)
            val known = current.map { it.optString("id") }.toMutableSet()
            val extra = incoming.filter { valid(it.optString("id")) && known.add(it.optString("id")) }
                .map { JSONObject(it.toString()).apply {
                    remove("likedAt")
                    remove("watchedAt")
                } }
            added += extra.size
            save(key, current + extra)
        }
        merge("liked", list("likedVideos"), YouTubeLinks::isVideoId)
        merge("liked_channels", list("likedChannels"), YouTubeLinks::isChannelId)
        merge("channels", list("followedChannels"), YouTubeLinks::isChannelId)
        merge("dismissed_channels", list("dismissedChannels"), YouTubeLinks::isChannelId)
        merge("shorts", list("savedShorts"), YouTubeLinks::isVideoId)
        // Historique : fusionné dans la base (sans le suivi de lecture de l’autre appareil).
        added += history.merge(list("watchHistory").mapNotNull { HistoryEntry.fromJson(it, keepPlayback = false) })
        merge("disliked", list("dislikedVideos"), YouTubeLinks::isVideoId)
        data.optJSONObject("recommendationSettings")?.let { tuning = Tuning.decode(it.toString()) }
        note("import", "$added éléments", "")
        return added
    }

    fun follow(channel: Channel) {
        if (!isFollowed(channel.id)) note("follow", channel.name, channel.id)
        saveChannels((channels() + channel).distinctBy(Channel::id))
        if (dismissedChannels().any { it.id == channel.id }) restoreChannelSuggestion(channel.id)
    }

    fun unfollow(id: String) {
        channels().firstOrNull { it.id == id }?.let { note("unfollow", it.name, it.id) }
        saveChannels(channels().filterNot { it.id == id })
    }

    private fun saveChannels(channels: List<Channel>) = save("channels", channels.map(::encodeFollowedChannel))

    private fun encodeFollowedChannel(channel: Channel) = JSONObject().put("id", channel.id).put("name", channel.name)

    fun toggleLike(video: Video): Boolean {
        val old = liked()
        val add = old.none { it.id == video.id }
        // Aimer une vidéo annule son « Pas pour moi ».
        if (add && isDisliked(video.id)) save("disliked", objects("disliked").filterNot { it.optString("id") == video.id })
        val entries = objects("liked")
        save("liked", if (add) listOf(encode(video).put("at", System.currentTimeMillis())) + entries
            else entries.filterNot { it.optString("id") == video.id })
        note(if (add) "like" else "unlike", video.title, video.id)
        return add
    }

    fun enrichLike(video: Video) {
        if (video.channelId.isBlank() && video.title.isBlank()) return
        val entries = objects("liked")
        val target = entries.firstOrNull { it.optString("id") == video.id } ?: return
        if (target.optString("channelId").isNotBlank() && target.optString("title").isNotBlank()) return
        save("liked", entries.map { if (it === target) encode(video).put("at", target.optLong("at")) else it })
    }

    fun saveShort(video: Video) {
        if (shorts().none { it.id == video.id }) note("save_short", video.title, video.id)
        save("shorts", (listOf(video) + shorts()).distinctBy(Video::id).map(::encode))
    }

    private var recommenderKey: List<String?>? = null
    private var recommenderAt = 0L
    private var recommenderCache: Recommender? = null
    private var recommenderHistory = -1L

    /**
     * Moteur de recommandation : reconstruit seulement si J’aime, chaînes, réglages, « Pas pour moi », historique ou
     * chaînes masquées ont changé, ou au bout d’une minute (le poids des J’aime et des vues dépend de leur âge).
     */
    @Synchronized fun recommender(): Recommender {
        val key = RECOMMENDER_KEYS.map { prefs.getString(it, null) }
        val revision = history.revision
        val now = System.currentTimeMillis()
        val cached = recommenderCache
        val previous = recommenderKey
        if (cached != null && previous != null && now - recommenderAt < 60_000 && revision == recommenderHistory &&
            key.indices.all { key[it] === previous[it] }) return cached
        // Les 1 000 vidéos les plus récentes, comme avant : un historique sans limite ne ralentit pas le calcul.
        return Recommender(liked(), likedAt(), likedChannels(), channels().map(Channel::id).toSet(), tuning,
            disliked(), watched(), hidden = hiddenChannels().mapTo(HashSet(), Channel::id)).also {
            recommenderCache = it
            recommenderKey = key
            recommenderHistory = revision
            recommenderAt = now
        }
    }

    /** Chaînes masquées depuis le menu d’une vidéo : plus jamais proposées dans le fil ni les suggestions. */
    fun hiddenChannels(): List<Channel> = memo("hidden_channels", "hidden") {
        parse(it).map { o -> Channel(o.getString("id"), o.optString("name")) }
    }

    fun hideChannel(channel: Channel) {
        val entries = hiddenChannels()
        if (entries.any { it.id == channel.id }) return
        save("hidden_channels", (listOf(channel) + entries).map(::encodeFollowedChannel))
        note("hide_channel", channel.name, channel.id)
    }

    fun unhideChannel(id: String) {
        save("hidden_channels", hiddenChannels().filterNot { it.id == id }.map(::encodeFollowedChannel))
    }

    /** Lecture directe des fichiers vidéo (expérimental) au lieu du lecteur YouTube intégré. */
    var autoAdvanceShorts: Boolean
        get() = prefs.getBoolean("auto_advance_shorts", false)
        set(value) { prefs.edit().putBoolean("auto_advance_shorts", value).apply() }

    var directPlayback: Boolean
        get() = prefs.getBoolean("direct_playback", false)
        set(value) { prefs.edit().putBoolean("direct_playback", value).apply() }

    internal var shortFeedMode: ShortFeedMode
        get() = ShortFeedMode.restore(prefs.getString("shorts_feed_mode", null),
            prefs.getBoolean("shorts_discovery_mode", false))
        set(value) { prefs.edit().putString("shorts_feed_mode", value.name).remove("shorts_discovery_mode").apply() }

    /** Cadrage des Shorts en lecture directe. La clé historique conserve le choix des versions précédentes. */
    var shortsFillHeight: Boolean
        get() = prefs.getBoolean("shorts_fill_height", false)
        set(value) { prefs.edit().putBoolean("shorts_fill_height", value).apply() }
    /** SponsorBlock : sauter les passages sponsorisés signalés par la communauté (lecteur direct, formats longs). */
    var sponsorBlock: Boolean
        get() = prefs.getBoolean("sponsor_block", true)
        set(value) { prefs.edit().putBoolean("sponsor_block", value).apply() }
    /** Durée minimale (minutes) d’une vidéo pour chercher ses passages sponsorisés (0 : toutes). */
    var sponsorMinMinutes: Int
        get() = prefs.getInt("sponsor_min_minutes", 15)
        set(value) { prefs.edit().putInt("sponsor_min_minutes", value).apply() }

    /** Hauteur maximale en lecture directe (360 à 2160). */
    var directQuality: Int
        get() = prefs.getInt("direct_quality", 720)
        set(value) { prefs.edit().putInt("direct_quality", value).apply() }

    /** Passage automatique en picture-in-picture quand on quitte l’appli pendant une lecture. */
    /** L’explication de « Masquer la chaîne » a déjà été vue et acceptée : on ne la redemande plus. */
    var hideChannelExplained: Boolean
        get() = prefs.getBoolean("hide_channel_explained", false)
        set(value) { prefs.edit().putBoolean("hide_channel_explained", value).apply() }
    /** Durée maximale (s) en dessous de laquelle une vidéo non signalée par YouTube est rangée avec les Shorts. */
    var shortMaxSeconds: Int
        get() = prefs.getInt("short_max_seconds", 60)
        set(value) { prefs.edit().putInt("short_max_seconds", value).apply() }
    /** Vidéos de l’accueil et de la recherche sur toute la largeur de l’écran, sans coins arrondis. */
    /** Animations réduites : transitions d’écran, barre du bas et feuilles sans mouvement. */
    var reduceMotion: Boolean
        get() = prefs.getBoolean("reduce_motion", false)
        set(value) { prefs.edit().putBoolean("reduce_motion", value).apply() }
    /** Bulle « construit en … ms, affiché en … ms » après chaque changement d’écran. */
    var showTimings: Boolean
        get() = prefs.getBoolean("show_timings", false)
        set(value) { prefs.edit().putBoolean("show_timings", value).apply() }

    // ---------- Mesure des lectures et écritures de l’historique (réglage « Mesurer… »)

    // Paresseux : peut servir dès le chargement de l’historique, lancé pendant la construction.
    private val timings by lazy { appContext.getSharedPreferences("storage_timings", Context.MODE_PRIVATE) }

    /** Chronomètre [block] quand la mesure est activée : nombre, durée totale et maximale, part sur le fil principal. */
    private inline fun <T> timed(operation: String, block: () -> T): T {
        val visible = showTimings
        if (!visible && !Diagnostics.enabled) return block()
        val started = System.nanoTime()
        try {
            return block()
        } finally {
            val elapsed = System.nanoTime() - started
            Diagnostics.duration(operation, elapsed / 1e6)
            if (visible) recordTiming(operation, elapsed / 1000)
        }
    }

    private val timingLock = Any()

    // Verrou propre (pas celui de Library) : le chargement de l’historique mesure ses étapes pendant qu’un appel
    // du fil principal peut attendre ce chargement en tenant le verrou de Library.
    private fun recordTiming(operation: String, micros: Long) {
        val main = Looper.myLooper() == Looper.getMainLooper()
        synchronized(timingLock) {
            val max = maxOf(micros, timings.getLong("$operation.max", 0))
            timings.edit()
                .putInt("$operation.count", timings.getInt("$operation.count", 0) + 1)
                .putLong("$operation.total", timings.getLong("$operation.total", 0) + micros)
                .putLong("$operation.max", max)
                .putInt("$operation.main", timings.getInt("$operation.main", 0) + if (main) 1 else 0)
                .apply()
        }
        if (micros >= 1000) Log.d("DigTubeTiming", "$operation : ${micros / 1000.0} ms${if (main) " (fil principal)" else ""}")
    }

    /** Mesures enregistrées, par opération (dans l’ordre de [StorageTiming.OPERATIONS]). */
    internal fun storageTimings(): List<StorageTiming> = StorageTiming.OPERATIONS.mapNotNull { (key, name) ->
        val count = timings.getInt("$key.count", 0).takeIf { it > 0 } ?: return@mapNotNull null
        StorageTiming(name, count, timings.getLong("$key.total", 0), timings.getLong("$key.max", 0), timings.getInt("$key.main", 0))
    }

    fun clearStorageTimings() = timings.edit().clear().apply()

    /** Historique enregistré : nombre de vidéos et taille de la base sur le téléphone (octets). */
    fun historySize(): Pair<Int, Long> = history.size() to historyDb.sizeOnDisk(appContext)
    var wideVideos: Boolean
        get() = prefs.getBoolean("wide_videos", false)
        set(value) { prefs.edit().putBoolean("wide_videos", value).apply() }
    /** Bande des chaînes (avatars) en haut de l’accueil. */
    var homeChannels: Boolean
        get() = prefs.getBoolean("home_channels", true)
        set(value) { prefs.edit().putBoolean("home_channels", value).apply() }
    /** Vidéos dont la miniature montre un format vertical (bandes noires latérales), mémorisées pour ne pas réanalyser. */
    fun verticalIds(): Set<String> = prefs.getStringSet("vertical_ids", emptySet()).orEmpty()
    fun addVertical(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val merged = (verticalIds() + ids).toList().takeLast(800).toSet()
        prefs.edit().putStringSet("vertical_ids", merged).apply()
    }
    /**
     * Dossier des captures d’image : un chemin MediaStore (« Pictures/DigTube », « DCIM/DigTube »…) ou « tree:<uri> »
     * pour un dossier choisi dans le sélecteur d’Android.
     */
    var captureFolder: String
        get() = prefs.getString("capture_folder", "Pictures/DigTube") ?: "Pictures/DigTube"
        set(value) { prefs.edit().putString("capture_folder", value).apply() }
    /** Animations de DigTube jouées même si Android les a réduites ou coupées (accessibilité, économie d’énergie). */
    var forceAnimations: Boolean
        get() = prefs.getBoolean("force_animations", true)
        set(value) { prefs.edit().putBoolean("force_animations", value).apply() }
    var pictureInPicture: Boolean
        get() = prefs.getBoolean("picture_in_picture", true)
        set(value) { prefs.edit().putBoolean("picture_in_picture", value).apply() }

    /** Vidéos marquées « Pas pour moi », avec leur date : masquées et utilisées comme signal négatif. */
    fun disliked(): List<Pair<Video, Long>> = memo("disliked", "disliked") { parse(it).map { o -> decode(o) to o.optLong("at") } }
    fun dislikedIds(): Set<String> = memo("disliked", "dislikedIds") { parse(it).mapTo(HashSet()) { o -> o.optString("id") } }
    fun isDisliked(id: String) = id in dislikedIds()

    fun toggleDislike(video: Video): Boolean {
        val entries = objects("disliked")
        val add = entries.none { it.optString("id") == video.id }
        save("disliked", if (add) listOf(encode(video).put("at", System.currentTimeMillis())) + entries
            else entries.filterNot { it.optString("id") == video.id })
        // Écarter une vidéo retire aussi son J’aime.
        if (add && isLiked(video.id)) save("liked", objects("liked").filterNot { it.optString("id") == video.id })
        note(if (add) "dislike" else "undislike", video.title, video.id)
        return add
    }

    fun rank(videos: List<Video>): List<Video> = recommender().rank(videos)

    private fun objects(key: String): List<JSONObject> = parse(prefs.getString(key, null))

    private fun parse(raw: String?): List<JSONObject> {
        val array = JSONArray(raw ?: "[]")
        return List(array.length()) { array.getJSONObject(it) }
    }

    /** Valeurs lues gardées en mémoire, avec le texte enregistré dont elles viennent. */
    private val memos = HashMap<String, Pair<String?, Any?>>()

    /**
     * Lecture gardée en mémoire : [build] ne relit le texte enregistré sous [key] que s’il a changé depuis la dernière
     * fois (Android rend le même objet texte tant que rien n’est réenregistré). Avant, chaque « vidéo aimée ? » ou
     * « chaîne suivie ? » relisait toute la liste, plusieurs fois par carte. Les valeurs rendues ne doivent pas être
     * modifiées : les écritures passent par [objects] et [save].
     */
    @Suppress("UNCHECKED_CAST")
    @Synchronized private fun <T> memo(key: String, name: String, build: (String?) -> T): T {
        val raw = prefs.getString(key, null)
        val known = memos[name]
        if (known != null && known.first === raw) return known.second as T
        val value = build(raw)
        memos[name] = raw to value
        return value
    }

    private fun save(key: String, entries: List<JSONObject>) {
        prefs.edit().putString(key, JSONArray(entries).toString()).apply()
    }

    // Le titre et la chaîne sont gardés pour l’historique, l’export et les recommandations locales.
    private fun encode(video: Video) = JSONObject().put("id", video.id)
        .put("channelId", video.channelId).put("short", video.explicitShort).put("views", video.views)
        .put("title", video.title).put("channel", video.channel).put("thumbnail", video.thumbnail)

    private fun decode(json: JSONObject) = Video(json.getString("id"), title = json.optString("title"),
        channel = json.optString("channel"), channelId = json.optString("channelId"),
        thumbnail = json.optString("thumbnail"), explicitShort = json.optBoolean("short"),
        views = json.optLong("views", -1L).takeIf { it >= 0 })

    private fun encodeChannel(channel: LikedChannel) = JSONObject().put("id", channel.id).put("name", channel.name)
        .put("avatar", channel.avatar).put("at", channel.at)

    init {
        // En dernier : tous les champs sont prêts quand le chargement (en arrière-plan) commence.
        historyLoad = historyDb.writer.submit { loadHistory() }
    }
}

class Catalog(private val key: String) {
    fun channel(input: String): Channel {
        val (filter, value) = YouTubeLinks.channel(input)
            ?: error("Entre un identifiant UC… ou un lien de chaîne YouTube.")
        if (filter == "id" && key.isBlank()) {
            val (name, _) = feed(value)
            return Channel(value, name.ifBlank { value })
        }
        if (filter == "forHandle" && key.isBlank()) {
            return publicHandleProfile(value)?.channel ?: error("Chaîne publique introuvable.")
        }
        val channel = items(api("channels", "part" to "snippet", filter to value)).firstOrNull()
            ?: error("Chaîne publique introuvable.")
        return Channel(channel.getString("id"), decodeEntities(channel.getJSONObject("snippet").getString("title")))
    }

    fun feed(id: String): Pair<String, List<Video>> {
        require(YouTubeLinks.isChannelId(id))
        return connect("https://www.youtube.com/feeds/videos.xml?channel_id=$id") { stream ->
            val parser = Xml.newPullParser()
            parser.setInput(stream, "UTF-8")
            var feedName = ""
            var entry = false
            var video = Video("")
            val videos = mutableListOf<Video>()
            while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                val name = parser.name?.substringAfter(':')
                if (parser.eventType == XmlPullParser.START_TAG) {
                    when (name) {
                        "entry" -> { entry = true; video = Video("") }
                        "videoId" -> if (entry) video = video.copy(id = parser.nextText())
                        "title" -> if (entry && video.title.isBlank()) video = video.copy(title = parser.nextText())
                        "name" -> if (entry) video = video.copy(channel = parser.nextText()) else feedName = parser.nextText()
                        "published" -> if (entry) video = video.copy(published = parser.nextText())
                        "link" -> if (entry && parser.getAttributeValue(null, "rel") == "alternate") {
                            val link = parser.getAttributeValue(null, "href").orEmpty()
                            if (YouTubeLinks.video(link)?.explicitShort == true) video = video.copy(explicitShort = true)
                        }
                        "statistics" -> if (entry) {
                            video = video.copy(views = parser.getAttributeValue(null, "views")?.toLongOrNull())
                        }
                        "thumbnail" -> if (entry && video.thumbnail.isBlank()) {
                            video = video.copy(thumbnail = parser.getAttributeValue(null, "url").orEmpty())
                        }
                    }
                } else if (parser.eventType == XmlPullParser.END_TAG && name == "entry") {
                    entry = false
                    if (YouTubeLinks.isVideoId(video.id)) videos.add(video.copy(channelId = id))
                }
                parser.next()
            }
            feedName to videos
        }
    }

    /** [published] : flux public déjà lu (vérification légère), pour ne pas le redemander. */
    fun uploads(id: String, published: List<Video>? = null): List<Video> {
        val publicFeed = if (published != null) Result.success(published) else runCatching { feed(id).second }
        if (key.isBlank()) return classifyUploads(id, publicFeed.getOrThrow())
        publicFeed.getOrNull()?.let { published ->
            val extras = runCatching { videos(published.map(Video::id)) }.getOrDefault(emptyList()).associateBy(Video::id)
            return classifyUploads(id, published.map { entry ->
                extras[entry.id]?.copy(explicitShort = entry.explicitShort) ?: entry
            })
        }
        val channel = items(api("channels", "part" to "contentDetails", "id" to id)).firstOrNull()
            ?: error("Chaîne publique introuvable.")
        val playlist = channel.getJSONObject("contentDetails").getJSONObject("relatedPlaylists").getString("uploads")
        val response = api("playlistItems", "part" to "contentDetails", "playlistId" to playlist, "maxResults" to "20")
        return classifyUploads(id, videos(items(response).map { it.getJSONObject("contentDetails").getString("videoId") }))
    }

    private fun classifyUploads(id: String, candidates: List<Video>): List<Video> {
        if (candidates.none { !it.explicitShort && (it.seconds == null || it.seconds <= 180) }) return candidates
        val marked = runCatching { publicChannelShorts(Channel(id, "")).mapTo(HashSet(), Video::id) }
            .getOrDefault(emptySet())
        return markShorts(candidates, marked)
    }

    private fun classifySearchVideos(candidates: List<Video>, query: String): List<Video> {
        if (candidates.none { it.seconds == null || it.seconds in 1L..180L }) return candidates
        val marked = candidates.mapNotNull { it.channelId.takeIf(YouTubeLinks::isChannelId) }.distinct()
            .flatMap { cachedChannelShorts(it).orEmpty() }.mapTo(HashSet(), Video::id)
        runCatching { discoverShorts(query) }.getOrNull()?.mapTo(marked, Video::id)
        return markShorts(candidates, marked)
    }

    fun search(query: String, short: Boolean, cursor: String?): Page<Video> {
        if (short) return Page(discoverShorts(query))
        val args = mutableListOf("part" to "snippet", "type" to "video", "q" to query,
            "videoEmbeddable" to "true", "maxResults" to "20")
        if (cursor != null) args += "pageToken" to cursor
        val found = api("search", *args.toTypedArray())
        val ids = items(found).map { it.getJSONObject("id").getString("videoId") }
        val candidates = videos(ids)
        return Page(classifySearchVideos(candidates, query), found.optString("nextPageToken").ifBlank { null })
    }

    fun details(video: Video): Video? {
        if (key.isNotBlank()) {
            runCatching { videos(listOf(video.id)).firstOrNull() }.getOrNull()?.let {
                return it.copy(explicitShort = video.explicitShort || it.explicitShort)
            }
        }
        val url = Uri.parse("https://www.youtube.com/oembed").buildUpon()
            .appendQueryParameter("format", "json")
            .appendQueryParameter("url", "https://www.youtube.com/watch?v=${video.id}")
            .build().toString()
        return connect(url) { stream ->
            val data = JSONObject(stream.bufferedReader().readText())
            val channel = YouTubeLinks.channel(data.optString("author_url"))
            val channelId = when (channel?.first) {
                "id" -> channel.second
                "forHandle" -> video.channelId.ifBlank {
                    runCatching { publicHandleProfile(channel.second)?.id }.getOrNull().orEmpty()
                }
                else -> video.channelId
            }
            video.copy(title = data.optString("title"), channel = data.optString("author_name"),
                channelId = channelId,
                thumbnail = data.optString("thumbnail_url").ifBlank { video.thumbnail })
        }
    }

    fun commentPreview(id: String): PublicComment? = publicComments(id, limit = 1).items.firstOrNull()

    fun publicComments(id: String, next: String? = null, limit: Int = 20): Page<PublicComment> {
        require(YouTubeLinks.isVideoId(id))
        val query = buildList {
            addAll(listOf("part" to "snippet", "videoId" to id, "maxResults" to limit.toString(),
                "order" to "relevance", "textFormat" to "plainText"))
            next?.let { add("pageToken" to it) }
        }
        val response = api("commentThreads", *query.toTypedArray())
        val comments = items(response).mapNotNull { item ->
            val snippet = item.optJSONObject("snippet")?.optJSONObject("topLevelComment")
                ?.optJSONObject("snippet") ?: return@mapNotNull null
            val text = snippet.optString("textDisplay").takeIf(String::isNotBlank) ?: return@mapNotNull null
            PublicComment(snippet.optString("authorDisplayName"), text)
        }
        return Page(comments, response.optString("nextPageToken").ifBlank { null })
    }

    fun videos(ids: List<String>): List<Video> {
        val valid = ids.filter(YouTubeLinks::isVideoId).distinct()
        val details = valid.chunked(50).flatMap { batch ->
            items(api("videos", "part" to "snippet,contentDetails,status,statistics", "id" to batch.joinToString(",")))
                .filter { it.optJSONObject("status")?.optBoolean("embeddable") == true }
                .map(::video)
        }.associateBy(Video::id)
        return valid.mapNotNull(details::get)
    }

    val hasKey get() = key.isNotBlank()

    /** Test de la clé : une requête minimale à YouTube Data API (1 unité de quota). */
    fun testKey() {
        check(key.isNotBlank()) { "Saisis une clé avant de la tester." }
        api("videos", "part" to "id", "id" to "jNQXAC9IVRw")
    }

    /** Profil complet avec la clé API ; sinon lecture des balises publiques de la page de la chaîne. */
    fun profile(id: String): ChannelProfile {
        require(YouTubeLinks.isChannelId(id))
        if (key.isNotBlank()) {
            val item = items(api("channels", "part" to "snippet,statistics,brandingSettings", "id" to id)).firstOrNull()
                ?: error("Chaîne publique introuvable.")
            val snippet = item.getJSONObject("snippet")
            val stats = item.optJSONObject("statistics")
            return ChannelProfile(
                id = id,
                name = decodeEntities(snippet.optString("title")),
                handle = snippet.optString("customUrl").let { if (it.isNotBlank() && !it.startsWith("@")) "@$it" else it },
                description = snippet.optString("description"),
                avatar = avatarOf(snippet),
                banner = bannerOf(item),
                subscribers = stats?.takeUnless { it.optBoolean("hiddenSubscriberCount") }?.optString("subscriberCount")?.toLongOrNull(),
                videoCount = stats?.optString("videoCount")?.toLongOrNull()
            )
        }
        val page = runCatching { publicPage("https://www.youtube.com/channel/$id") }.getOrNull().orEmpty()
        fun meta(name: String) = Regex("<meta (?:property|name)=\"$name\" content=\"([^\"]*)\"").find(page)
            ?.groupValues?.get(1)?.let(::decodeEntities).orEmpty()
        val name = meta("og:title").ifBlank { runCatching { feed(id).first }.getOrDefault("") }
        val banner = Regex("https://yt3\\.googleusercontent\\.com/[A-Za-z0-9_\\-]+=w\\d+-fcrop64[^\"\\\\]*").find(page)?.value.orEmpty()
        val handle = Regex("\"canonicalBaseUrl\":\"/(@[^\"]+)\"").find(page)?.groupValues?.get(1).orEmpty()
        return ChannelProfile(id, name.ifBlank { id }, handle = Uri.decode(handle), description = meta("og:description"),
            avatar = meta("og:image").takeIf { it.startsWith("https://") }.orEmpty(), banner = banner)
    }

    /** Images de profil par lots de 50 (1 unité de quota par lot). */
    fun avatars(ids: List<String>): Map<String, String> {
        val valid = ids.filter(YouTubeLinks::isChannelId).distinct()
        if (key.isBlank()) return valid.associateWith { runCatching { profile(it).avatar }.getOrDefault("") }.filterValues(String::isNotBlank)
        return valid.chunked(50).flatMap { batch ->
            items(api("channels", "part" to "snippet", "id" to batch.joinToString(","), "maxResults" to "50"))
                .map { it.getString("id") to avatarOf(it.getJSONObject("snippet")) }
        }.toMap().filterValues(String::isNotBlank)
    }

    fun channelVideos(id: String, sort: ChannelSort, cursor: String?): Page<Video> {
        require(YouTubeLinks.isChannelId(id))
        fun onlyVideos(page: Page<Video>) =
            page.copy(items = classifyUploads(id, page.items).filterNot(Video::explicitShort))
        if (key.isBlank()) {
            check(sort == ChannelSort.RECENT) { "Ajoute une clé YouTube Data API dans Réglages pour trier les vidéos." }
            return onlyVideos(Page(feed(id).second))
        }
        return when (sort) {
            // UULF = vidéos longues seulement (sans les Shorts) ; repli sur toutes les mises en ligne.
            ChannelSort.RECENT -> runCatching { playlistVideos("UULF" + id.substring(2), cursor) }
                .getOrElse { onlyVideos(playlistVideos("UU" + id.substring(2), cursor)) }
            ChannelSort.POPULAR -> onlyVideos(searchVideos(cursor, "channelId" to id, "order" to "viewCount"))
            ChannelSort.OLDEST -> {
                val ids = oldest.getOrPut(id) { uploadIds("UU" + id.substring(2), pages = 10).reversed() }
                val start = cursor?.toIntOrNull() ?: 0
                val slice = ids.drop(start).take(25)
                onlyVideos(Page(videos(slice), (start + 25).takeIf { it < ids.size }?.toString()))
            }
        }
    }

    /** Shorts issus des listes dédiées et des liens explicites de YouTube. */
    fun channelShorts(id: String, popular: Boolean, cursor: String?): Page<Video> {
        require(YouTubeLinks.isChannelId(id))
        if (key.isBlank()) {
            check(!popular) { "Ajoute une clé YouTube Data API dans Réglages pour trier les Shorts." }
            return Page(channelShortsWithoutApi(id))
        }
        val playlist = (if (popular) "UUPS" else "UUSH") + id.substring(2)
        return runCatching { playlistVideos(playlist, cursor) }.map { page ->
            page.copy(items = page.items.map { it.copy(explicitShort = true) })
        }.getOrElse { failure ->
            if (cursor != null || (failure as? GoogleHttpFailure)?.status !in listOf(400, 403, 404)) throw failure
            val shorts = channelShortsWithoutApi(id)
            Page(if (popular) shorts.sortedByDescending(Video::views) else shorts)
        }
    }

    private fun channelShortsWithoutApi(id: String): List<Video> {
        val public = runCatching { publicChannelShorts(Channel(id, "")) }
        val fromTab = public.getOrNull().orEmpty()
        if (fromTab.isNotEmpty()) return fromTab
        val failure = public.exceptionOrNull() as? GoogleHttpFailure
        if (failure?.status == 429) throw failure
        val fromFeed = runCatching { feed(id).second.filter(Video::explicitShort) }.getOrDefault(emptyList())
        return fromFeed.ifEmpty {
            if (failure?.status == 404) emptyList() else public.getOrThrow()
        }
    }

    private fun cachedChannelShorts(id: String): List<Video>? = shortTabs.get(id)?.let { (at, items) ->
        items.takeIf { SystemClock.elapsedRealtime() - at < 10 * 60_000L }
    }

    fun publicChannelShorts(channel: Channel): List<Video> {
        require(YouTubeLinks.isChannelId(channel.id))
        val items = cachedChannelShorts(channel.id) ?: run {
            publicShorts("https://www.youtube.com/channel/${channel.id}/shorts?hl=fr", Channel(channel.id, "")).also {
                shortTabs.put(channel.id, SystemClock.elapsedRealtime() to it)
            }
        }
        return if (channel.name.isBlank()) items else items.map { it.copy(channel = channel.name) }
    }

    fun discoverShorts(term: String): List<Video> {
        val url = Uri.parse("https://www.youtube.com/results").buildUpon()
            .appendQueryParameter("search_query", "$term Shorts").appendQueryParameter("hl", "fr").build()
        return publicShorts(url.toString(), null)
    }

    private fun publicShorts(url: String, channel: Channel?): List<Video> {
        val data = initialPageData(publicPage(url, limit = 4_000_000))
            ?: error("Les Shorts publics sont temporairement indisponibles.")
        val name = data.optJSONObject("metadata")?.optJSONObject("channelMetadataRenderer")?.optString("title")
        val owner = channel?.let { if (it.name.isBlank() && !name.isNullOrBlank()) it.copy(name = name) else it }
        return parseShortCards(data, owner)
    }

    fun channelLive(id: String): Pair<List<Video>, List<Video>> {
        require(YouTubeLinks.isChannelId(id))
        check(key.isNotBlank()) { "Ajoute une clé YouTube Data API dans Réglages pour voir les directs." }
        val now = runCatching { searchVideos(null, "channelId" to id, "eventType" to "live").items }.getOrDefault(emptyList())
        val past = searchVideos(null, "channelId" to id, "eventType" to "completed", "order" to "date").items
        return now to past
    }

    fun playlists(id: String, cursor: String?): Page<Playlist> {
        check(key.isNotBlank()) { "Ajoute une clé YouTube Data API dans Réglages pour voir les playlists." }
        val args = mutableListOf("part" to "snippet,contentDetails", "channelId" to id, "maxResults" to "25")
        if (cursor != null) args += "pageToken" to cursor
        val data = api("playlists", *args.toTypedArray())
        val lists = items(data).map { item ->
            val snippet = item.getJSONObject("snippet")
            val thumbs = snippet.optJSONObject("thumbnails")
            Playlist(item.getString("id"), decodeEntities(snippet.optString("title")),
                (thumbs?.optJSONObject("high") ?: thumbs?.optJSONObject("medium"))?.optString("url").orEmpty(),
                item.optJSONObject("contentDetails")?.optLong("itemCount"))
        }
        return Page(lists, data.optString("nextPageToken").ifBlank { null })
    }

    fun playlistVideos(playlist: String, cursor: String?): Page<Video> {
        val args = mutableListOf("part" to "contentDetails", "playlistId" to playlist, "maxResults" to "25")
        if (cursor != null) args += "pageToken" to cursor
        val data = api("playlistItems", *args.toTypedArray())
        val ids = items(data).mapNotNull { it.optJSONObject("contentDetails")?.optString("videoId") }
        return Page(videos(ids), data.optString("nextPageToken").ifBlank { null })
    }

    fun searchInChannel(id: String, query: String, cursor: String?): Page<Video> {
        check(key.isNotBlank()) { "Ajoute une clé YouTube Data API dans Réglages pour chercher dans la chaîne." }
        return searchVideos(cursor, "channelId" to id, "q" to query)
    }

    /** Vidéos proches de tes centres d’intérêt (100 unités de quota). */
    fun discover(interests: List<String>): List<Video> {
        if (key.isBlank() || interests.isEmpty()) return emptyList()
        val query = interests.joinToString("|")
        return classifySearchVideos(searchVideos(null, "q" to query, "order" to "relevance").items, query)
    }

    /** Chaînes proches de tes centres d’intérêt (100 unités de quota). */
    /**
     * Chaînes qui correspondent à une recherche. Un @pseudo, un lien ou un identifiant est résolu exactement
     * (1 unité de quota, ou la page publique sans clé). Avec une clé, une recherche de chaînes (100 unités)
     * ajoute les chaînes au nom proche, avec leur nombre d’abonnés (1 unité).
     */
    fun findChannels(term: String, similar: Boolean = true): List<ChannelProfile> {
        val clean = term.trim()
        if (clean.isEmpty()) return emptyList()
        val exact = mutableListOf<ChannelProfile>()
        val direct = YouTubeLinks.channel(clean)
            // Un seul mot sans @ peut aussi être un pseudo : on tente « @mot ».
            ?: clean.takeIf { it.matches(Regex("[\\p{L}\\p{N}._-]{3,30}")) }?.let { "forHandle" to "@$it" }
        if (direct != null) runCatching {
            val (filter, value) = direct
            if (key.isNotBlank()) {
                items(api("channels", "part" to "snippet,statistics", filter to value)).firstOrNull()?.let { exact += channelProfile(it) }
            } else if (filter == "id") {
                exact += profile(value)
            } else {
                publicHandleProfile(value)?.let(exact::add)
            }
        }
        if (key.isBlank() || !similar || (direct != null && direct.first == "id")) return exact
        val query = clean.removePrefix("@").substringAfterLast("/@")
        val ids = runCatching {
            items(api("search", "part" to "id", "type" to "channel", "q" to query, "maxResults" to "6"))
                .mapNotNull { it.optJSONObject("id")?.optString("channelId")?.takeIf(YouTubeLinks::isChannelId) }
        }.getOrDefault(emptyList()).filterNot { id -> exact.any { it.id == id } }
        val similar = if (ids.isEmpty()) emptyList() else runCatching {
            val byId = items(api("channels", "part" to "snippet,statistics", "id" to ids.joinToString(","))).map(::channelProfile).associateBy { it.id }
            ids.mapNotNull(byId::get)
        }.getOrDefault(emptyList())
        return exact + similar
    }

    private fun publicHandleProfile(handle: String): ChannelProfile? {
        val page = publicPage("https://www.youtube.com/${Uri.encode(handle, "@")}/about", limit = 4_000_000)
        val metadata = initialPageData(page)?.optJSONObject("metadata")?.optJSONObject("channelMetadataRenderer")
            ?: return null
        val id = metadata.optString("externalId").takeIf(YouTubeLinks::isChannelId) ?: return null
        val avatars = metadata.optJSONObject("avatar")?.optJSONArray("thumbnails")
        val avatar = avatars?.optJSONObject(avatars.length() - 1)?.optString("url").orEmpty()
        return ChannelProfile(id, metadata.optString("title"), handle, metadata.optString("description"),
            avatar = avatar.takeIf { it.startsWith("https://") }.orEmpty())
    }

    internal fun profiles(ids: List<String>): Map<String, ChannelProfile> {
        val valid = ids.filter(YouTubeLinks::isChannelId).distinct()
        if (!hasKey || valid.isEmpty()) return emptyMap()
        return valid.chunked(50).flatMap { batch ->
            items(api("channels", "part" to "snippet,statistics", "id" to batch.joinToString(","), "maxResults" to "50"))
        }.map(::channelProfile).associateBy { it.id }
    }

    private fun channelProfile(item: JSONObject): ChannelProfile {
        val snippet = item.getJSONObject("snippet")
        val stats = item.optJSONObject("statistics")
        return ChannelProfile(
            id = item.getString("id"),
            name = decodeEntities(snippet.optString("title")),
            handle = snippet.optString("customUrl").let { if (it.isNotBlank() && !it.startsWith("@")) "@$it" else it },
            description = snippet.optString("description"),
            avatar = avatarOf(snippet),
            subscribers = stats?.takeUnless { it.optBoolean("hiddenSubscriberCount") }?.optString("subscriberCount")?.toLongOrNull(),
            videoCount = stats?.optString("videoCount")?.toLongOrNull())
    }

    /**
     * Chaînes qui publient sur tes sujets : on cherche des vidéos (50 résultats) sur tes centres d’intérêt et on garde
     * les chaînes inconnues, de celle qui revient le plus à celle qui revient le moins (101 unités de quota).
     * Chercher des vidéos plutôt que des noms de chaînes donne des créateurs actifs sur le sujet, pas des homonymes.
     */
    fun discoverChannels(interests: List<String>, cursor: String?, exclude: Set<String> = emptySet()): Page<ChannelLead> {
        check(key.isNotBlank()) { "Ajoute une clé YouTube Data API dans Réglages pour découvrir des chaînes." }
        if (interests.isEmpty()) return Page(emptyList())
        val args = mutableListOf("part" to "snippet", "type" to "video", "q" to interests.joinToString("|"),
            "maxResults" to "50", "order" to "relevance")
        cursor?.let { args += "pageToken" to it }
        val data = api("search", *args.toTypedArray())
        val matches = LinkedHashMap<String, MutableList<String>>()
        items(data).forEach { item ->
            val snippet = item.optJSONObject("snippet") ?: return@forEach
            val id = snippet.optString("channelId")
            if (!YouTubeLinks.isChannelId(id) || id in exclude) return@forEach
            matches.getOrPut(id) { mutableListOf() } += decodeEntities(snippet.optString("title"))
        }
        val ranked = matches.entries.sortedByDescending { it.value.size }.take(20)
        if (ranked.isEmpty()) return Page(emptyList(), data.optString("nextPageToken").ifBlank { null })
        val profiles = profiles(ranked.map { it.key })
        val leads = ranked.mapNotNull { (id, titles) ->
            val profile = profiles[id] ?: return@mapNotNull null
            val example = titles.first().take(70)
            ChannelLead(profile, if (titles.size > 1) "${titles.size} vidéos sur tes sujets, dont « $example »" else "Vidéo sur tes sujets : « $example »",
                titles)
        }
        return Page(leads, data.optString("nextPageToken").ifBlank { null })
    }

    private fun searchVideos(cursor: String?, vararg filters: Pair<String, String>): Page<Video> {
        val args = mutableListOf("part" to "id", "type" to "video", "maxResults" to "25", "videoEmbeddable" to "true")
        args += filters
        if (cursor != null) args += "pageToken" to cursor
        val data = api("search", *args.toTypedArray())
        val ids = items(data).mapNotNull { it.optJSONObject("id")?.optString("videoId") }
        return Page(videos(ids), data.optString("nextPageToken").ifBlank { null })
    }

    private fun uploadIds(playlist: String, pages: Int): List<String> {
        val ids = mutableListOf<String>()
        var cursor: String? = null
        repeat(pages) {
            val args = mutableListOf("part" to "contentDetails", "playlistId" to playlist, "maxResults" to "50")
            cursor?.let { args += "pageToken" to it }
            val data = api("playlistItems", *args.toTypedArray())
            ids += items(data).mapNotNull { it.optJSONObject("contentDetails")?.optString("videoId") }
            cursor = data.optString("nextPageToken").ifBlank { null } ?: return ids
        }
        return ids
    }

    /**
     * Posts de la chaîne lus dans la page publique youtube.com/channel/…/posts.
     * L’API officielle ne les fournit pas : cette lecture peut cesser de fonctionner si YouTube modifie sa page.
     * Première page de publications ; la suite se lit avec [morePosts] (jeton gardé par [postCursor]).
     */
    fun posts(id: String): List<Post> {
        require(YouTubeLinks.isChannelId(id))
        // Lecture arrêtée dès la fin du bloc de données : le reste de la page (scripts) est inutile.
        val url = "https://www.youtube.com/channel/$id/posts?hl=fr"
        var page = publicPage(url, limit = 4_000_000, untilInitialData = true)
        val data = initialPageData(page)
            // Par sécurité, si la page a une forme inattendue : lecture complète.
            ?: initialPageData(publicPage(url, limit = 4_000_000).also { page = it })
            ?: error("Les posts de cette chaîne ne sont pas lisibles pour le moment.")
        val (found, token) = PostPages.read(data)
        val version = PostPages.version(page)
        postCursors.remove(id)
        if (token != null && version != null) postCursors[id] = PostCursor(version, token)
        return found.map(::post)
    }

    /**
     * Posts suivants de la chaîne (même requête que le défilement sur youtube.com). Rend les posts et le jeton de
     * la page d’après (null : plus rien).
     */
    internal fun morePosts(cursor: PostCursor): Pair<List<Post>, PostCursor?> {
        val data = JSONObject(publicPage("https://www.youtube.com/youtubei/v1/browse?prettyPrint=false",
            limit = 4_000_000, body = cursor.request()))
        val (found, token) = PostPages.read(data)
        return found.map(::post) to token?.takeUnless { it == cursor.token }?.let { cursor.copy(token = it) }
    }

    private fun post(item: JSONObject): Post {
        fun text(node: JSONObject?): String = node?.optString("simpleText")?.ifBlank { null }
            ?: node?.optJSONArray("runs")?.let { runs -> (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text").orEmpty() } }
            ?: ""
        fun best(node: JSONObject?): String {
            val thumbs = node?.optJSONArray("thumbnails") ?: return ""
            val url = thumbs.optJSONObject(thumbs.length() - 1)?.optString("url").orEmpty()
            return if (url.startsWith("//")) "https:$url" else url.takeIf { it.startsWith("https://") }.orEmpty()
        }
        val attachment = item.optJSONObject("backstageAttachment")
        val images = mutableListOf<String>()
        attachment?.optJSONObject("backstageImageRenderer")?.let { images += best(it.optJSONObject("image")) }
        attachment?.optJSONObject("postMultiImageRenderer")?.optJSONArray("images")?.let { list ->
            for (i in 0 until list.length()) {
                images += best(list.optJSONObject(i)?.optJSONObject("backstageImageRenderer")?.optJSONObject("image"))
            }
        }
        val comments = item.optJSONObject("actionButtons")?.optJSONObject("commentActionButtonsRenderer")
            ?.optJSONObject("replyButton")?.optJSONObject("buttonRenderer")
        return Post(
            id = item.optString("postId"),
            author = text(item.optJSONObject("authorText")),
            authorAvatar = best(item.optJSONObject("authorThumbnail")),
            text = text(item.optJSONObject("contentText")),
            published = text(item.optJSONObject("publishedTimeText")),
            likes = text(item.optJSONObject("voteCount")),
            comments = text(comments?.optJSONObject("text")),
            images = images.filter(String::isNotBlank),
            videoId = attachment?.optJSONObject("videoRenderer")?.optString("videoId")?.takeIf(YouTubeLinks::isVideoId)
        )
    }

    internal fun postComments(id: String, next: PostCursor?): Pair<List<PublicComment>, PostCursor?> {
        require(id.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        val cursor = next ?: PostComments.start(
            publicPage("https://www.youtube.com/post/$id?hl=fr&gl=FR", 4_000_000, untilInitialData = true)
        )
        val data = publicPage("https://www.youtube.com/youtubei/v1/browse?prettyPrint=false",
            limit = 4_000_000, body = cursor.request())
        return PostComments.parse(JSONObject(data), cursor)
    }

    private fun publicPage(url: String, limit: Int = 1_500_000, untilInitialData: Boolean = false, body: JSONObject? = null): String {
        YouTubeGuard.pace(url)
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 8_000
        connection.readTimeout = 10_000
        connection.setRequestProperty("Accept-Language", "fr-FR,fr;q=0.9")
        // Évite la page de consentement aux cookies, sans accepter de suivi.
        connection.setRequestProperty("Cookie", "SOCS=CAI")
        try {
            if (body != null) {
                connection.doOutput = true
                connection.requestMethod = "POST"
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val status = Diagnostics.response(connection)
            if (status !in 200..299) throw googleFailure(status, connection).also { YouTubeGuard.report(it) }
            // Lecture progressive (pas de tampon de [limit] octets alloué d’avance). Avec [untilInitialData], on
            // s’arrête au </script> qui suit ytInitialData : souvent la moitié de la page est ainsi évitée.
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val page = StringBuilder(256 * 1024)
                val chunk = CharArray(64 * 1024)
                var dataAt = -1
                while (page.length < limit) {
                    val count = reader.read(chunk, 0, minOf(chunk.size, limit - page.length))
                    if (count < 0) break
                    val from = maxOf(0, page.length - 64)
                    page.append(chunk, 0, count)
                    if (untilInitialData) {
                        if (dataAt < 0) dataAt = initialDataAssignment.find(page, from)?.range?.first ?: -1
                        if (dataAt >= 0 && page.indexOf("</script>", maxOf(dataAt, from)) >= 0) break
                    }
                }
                page.toString()
            }
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        /** Jeton de la page suivante des posts, par chaîne (lu avec la première page). */
        private val postCursors = ConcurrentHashMap<String, PostCursor>()

        internal fun postCursor(channelId: String): PostCursor? = postCursors[channelId]

        private val shortTabs = LruCache<String, Pair<Long, List<Video>>>(128)
        private val oldest = ConcurrentHashMap<String, List<String>>()

        /** Suggestions de saisie de YouTube (service public de Google, sans clé, non officiel). */
        fun suggest(term: String): List<String> {
            val url = Uri.parse("https://suggestqueries.google.com/complete/search").buildUpon()
                .appendQueryParameter("client", "firefox").appendQueryParameter("ds", "yt")
                .appendQueryParameter("hl", Locale.getDefault().language)
                .appendQueryParameter("ie", "utf-8").appendQueryParameter("oe", "utf-8")
                .appendQueryParameter("q", term).build().toString()
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = 4_000
            connection.readTimeout = 4_000
            try {
                if (Diagnostics.response(connection) !in 200..299) return emptyList()
                val charset = Regex("charset=([\\w-]+)").find(connection.contentType.orEmpty())?.groupValues?.get(1)
                val raw = connection.inputStream.use { it.readBytes() }
                val text = String(raw, runCatching { charset(charset ?: "UTF-8") }.getOrDefault(Charsets.UTF_8))
                val array = JSONArray(text.substring(text.indexOf('[').coerceAtLeast(0)))
                val list = array.optJSONArray(1) ?: return emptyList()
                return List(list.length()) { index ->
                    // Selon le client, une suggestion est une chaîne ou un tableau dont le premier élément est le texte.
                    list.optJSONArray(index)?.optString(0) ?: list.optString(index)
                }.filter(String::isNotBlank).take(8)
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun video(item: JSONObject): Video {
        val snippet = item.getJSONObject("snippet")
        val thumbs = snippet.optJSONObject("thumbnails")
        val image = (thumbs?.optJSONObject("high") ?: thumbs?.optJSONObject("medium"))?.optString("url").orEmpty()
        val duration = item.optJSONObject("contentDetails")?.optString("duration").orEmpty()
        return Video(item.getString("id"), decodeEntities(snippet.getString("title")),
            decodeEntities(snippet.optString("channelTitle")), snippet.optString("channelId"), image,
            snippet.optString("publishedAt"), runCatching { Duration.parse(duration).seconds }.getOrNull(),
            views = item.optJSONObject("statistics")?.optString("viewCount")?.toLongOrNull(),
            description = snippet.optString("description"))
    }

    private fun api(endpoint: String, vararg args: Pair<String, String>): JSONObject {
        check(key.isNotBlank()) { "Ajoute une clé YouTube Data API dans Réglages pour utiliser cette fonction." }
        val uri = Uri.parse("https://www.googleapis.com/youtube/v3/$endpoint").buildUpon()
        args.forEach { (name, value) -> uri.appendQueryParameter(name, value) }
        return connect(uri.build().toString(), key) { stream -> JSONObject(stream.bufferedReader().readText()) }
    }

    private fun items(json: JSONObject): List<JSONObject> = json.optJSONArray("items")?.let { array ->
        List(array.length()) { array.getJSONObject(it) }
    }.orEmpty()

    private fun decodeEntities(text: String): String =
        Html.fromHtml(text, Html.FROM_HTML_MODE_LEGACY).toString()
}

internal class GoogleHttpFailure(val status: Int, val reason: String? = null, val detail: String? = null,
                                 val retryAt: Long? = null) :
    IllegalStateException("YouTube a répondu avec le code $status.")

private fun googleFailure(status: Int, connection: HttpURLConnection): GoogleHttpFailure {
    val body = runCatching {
        connection.errorStream?.use { stream ->
            val buffer = ByteArray(8_192)
            var total = 0
            while (total < buffer.size) {
                val count = stream.read(buffer, total, buffer.size - total)
                if (count < 0) break
                total += count
            }
            String(buffer, 0, total, Charsets.UTF_8)
        }
    }.getOrNull()
    val error = runCatching { JSONObject(body.orEmpty()).optJSONObject("error") }.getOrNull()
    // Le nouveau format d’erreur Google place la raison précise dans details[].reason (ex. API_KEY_ANDROID_APP_BLOCKED).
    val details = error?.optJSONArray("details")
    val detailReason = details?.let { list ->
        (0 until list.length()).firstNotNullOfOrNull { list.optJSONObject(it)?.optString("reason")?.ifBlank { null } }
    }
    val reason = detailReason
        ?: error?.optJSONArray("errors")?.optJSONObject(0)?.optString("reason")?.ifBlank { null }
        ?: error?.optString("status")?.ifBlank { null }
    val message = error?.optString("message")?.ifBlank { null }
    val now = System.currentTimeMillis()
    val retry = if (status == 429) connection.getHeaderField("Retry-After")?.trim()?.let { value ->
        value.toLongOrNull()?.coerceIn(0, (Long.MAX_VALUE - now) / 1000)?.let { now + it * 1000 }
            ?: runCatching { ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME)
                .toInstant().toEpochMilli() }.getOrNull()
    } else null
    return GoogleHttpFailure(status, reason, message, retry)
}

/**
 * Identité Android envoyée avec la clé API : nécessaire quand la clé est restreinte
 * aux applications Android (paquet + empreinte SHA-1 du certificat) dans Google Cloud.
 */
object AndroidIdentity {
    @Volatile var packageName: String? = null
    @Volatile var certSha1: String? = null
}

fun <T> connect(url: String, key: String? = null, accessToken: String? = null,
                read: (InputStream) -> T): T {
    YouTubeGuard.pace(url)
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.connectTimeout = 8_000
    connection.readTimeout = 10_000
    connection.instanceFollowRedirects = key == null && accessToken == null
    if (key != null) {
        connection.setRequestProperty("X-Goog-Api-Key", key)
        AndroidIdentity.packageName?.let { connection.setRequestProperty("X-Android-Package", it) }
        AndroidIdentity.certSha1?.let { connection.setRequestProperty("X-Android-Cert", it) }
    }
    if (accessToken != null) connection.setRequestProperty("Authorization", "Bearer $accessToken")
    try {
        val status = Diagnostics.response(connection)
        if (status !in 200..299) throw googleFailure(status, connection).also { if (YouTubeGuard.isYouTube(url)) YouTubeGuard.report(it) }
        return connection.inputStream.use(read)
    } finally {
        connection.disconnect()
    }
}

/** Mesure d’une opération de stockage : [count] fois, durée totale et maximale en microsecondes. */
internal data class StorageTiming(val name: String, val count: Int, val totalMicros: Long, val maxMicros: Long, val onMain: Int) {
    val averageMs get() = totalMicros / 1000.0 / count
    val maxMs get() = maxMicros / 1000.0

    companion object {
        val OPERATIONS = listOf(
            "history_read" to "Relecture de l’historique",
            "history_add" to "Ajout à l’historique",
            "history_playback" to "Suivi de lecture",
            "history_enrich" to "Complément d’une entrée",
            "history_remove" to "Suppression d’une entrée",
            "resume_save" to "Position de reprise",
            "history_db" to "Écriture en base (arrière-plan)",
            "history_load" to "Chargement de la base (arrière-plan)",
            "history_migration" to "Conversion des anciennes données")
    }
}
