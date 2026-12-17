package fr.digtube

import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.comments.CommentsInfo
import org.schabi.newpipe.extractor.comments.CommentsInfoItem
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.Description
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask

/**
 * Lecture des pages YouTube avec NewPipeExtractor (bibliothèque libre, GPL-3.0) : flux vidéo directs et vidéos liées.
 * Ce n’est pas une API officielle : YouTube peut la bloquer ou la casser à tout moment. L’appli retombe alors
 * sur le lecteur YouTube intégré.
 */
/** Ce que YouTube affiche sous une vidéo : description, J’aime, vues, date et mots-clés. */
internal data class VideoAbout(val description: String, val html: Boolean, val likes: Long, val views: Long,
                               val uploadedAt: Long?, val tags: List<String>, val chapters: List<Chapter> = emptyList())

internal object Extraction {
    @Volatile private var ready = false
    /** Infos des dernières vidéos chargées (lecteur, aperçu, Short) : la description s’affiche sans requête de plus. */
    private val abouts = android.util.LruCache<String, VideoAbout>(40)

    fun about(id: String): VideoAbout? = abouts.get(id)

    /** Infos d’une vidéo : déjà connues, sinon lues sur YouTube (appel réseau : hors fil principal). */
    fun loadAbout(id: String): VideoAbout? = about(id) ?: runCatching { stream(id) }.getOrNull()?.let { about(id) }

    private fun remember(id: String, info: StreamInfo) {
        val description = info.description
        abouts.put(id, VideoAbout(
            description = description?.content.orEmpty(),
            // YouTube renvoie une description HTML (liens, retours à la ligne) ; texte brut sinon.
            html = description?.type() == Description.Type.HTML,
            likes = info.likeCount,
            views = info.viewCount,
            uploadedAt = runCatching { info.uploadDate?.offsetDateTime()?.toInstant()?.toEpochMilli() }.getOrNull(),
            tags = info.tags.orEmpty(),
            chapters = chapters(info)))
    }

    /**
     * Chapitres fournis par YouTube (avec leur miniature), sinon ceux écrits dans la description. Quand YouTube
     * donne la même miniature à tous les chapitres, chacun reçoit l’image de son début, prise dans les planches
     * d’aperçu de la barre de lecture.
     */
    fun chapters(info: StreamInfo): List<Chapter> {
        val chapters = runCatching {
            info.streamSegments.orEmpty().map { Chapter(it.startTimeSeconds.toDouble(), it.title.orEmpty(), it.previewUrl) }
                .sortedBy { it.start }
        }.getOrDefault(emptyList()).takeIf { it.size > 1 } ?: Chapters.fromDescription(info.description?.content.orEmpty())
        if (chapters.size < 2) return chapters
        val boards = runCatching {
            info.previewFrames.orEmpty().map {
                // Toutes les planches ou aucune : en retirer une décalerait les suivantes.
                Storyboard(it.urls.orEmpty().takeIf { urls -> urls.all { url -> url.startsWith("https://") } }.orEmpty(),
                    it.frameWidth, it.frameHeight,
                    it.totalCount, it.durationPerFrame, it.framesPerPageX, it.framesPerPageY)
            }
        }.getOrDefault(emptyList())
        return Chapters.withFrames(chapters, boards, info.duration.takeIf { it > 0 }?.toDouble())
    }
    private val streamsInFlight = ConcurrentHashMap<String, FutureTask<StreamInfo>>()

    private fun init() {
        if (ready) return
        synchronized(this) {
            if (!ready) {
                // Pages demandées en français : sans cela, YouTube répond en anglais (descriptions traduites
                // automatiquement, « Includes paid promotion »…).
                NewPipe.init(HttpDownloader, Localization("fr"), ContentCountry("FR"))
                ready = true
            }
        }
    }

    private fun watchUrl(id: String) = "https://www.youtube.com/watch?v=$id"

    /** Informations complètes de lecture (flux audio et vidéo, direct, vidéos liées). Appel réseau : hors fil principal. */
    private val warmed = WarmSlots<StreamInfo>(capacity = 6) { android.os.SystemClock.elapsedRealtime() }
    fun clearWarmups() = warmed.clear()
    fun reuseStream(id: String, info: StreamInfo) = warmed.put(id, info)

    fun stream(id: String, warm: (() -> Boolean)? = null): StreamInfo {
        val cached = warmed.take(id)
        if (cached != null) {
            if (warm != null && warm()) warmed.put(id, cached)
            else Diagnostics.count("streamWarmHit")
            return cached
        }
        init()
        val request = FutureTask {
            val check = RemovalCheck(id)
            HttpDownloader.checking.set(check)
            try {
                StreamInfo.getInfo(frenchVideoExtractor(watchUrl(id))).also {
                    remember(id, it)
                    if (warm != null && warm()) warmed.put(id, it)
                }
            } catch (error: Exception) {
                if (!YouTubeGuard.report(error) && check.confirmed(error)) throw RemovedVideo(error)
                throw error
            } finally {
                HttpDownloader.checking.remove()
            }
        }
        val active = streamsInFlight.putIfAbsent(id, request) ?: request
        try {
            // Un Short sélectionné pendant son préchargement reprend la requête du même identifiant.
            if (active === request) request.run()
            else if (warm == null) Diagnostics.count("streamJoined")
            val result = active.get()
            if (warm == null && active !== request) warmed.take(id)
            return result
        } catch (failure: ExecutionException) {
            throw failure.cause ?: failure
        } finally {
            if (active === request) streamsInFlight.remove(id, request)
        }
    }

    /** Vidéos liées (colonne « À suivre » de YouTube), sans résoudre les flux de lecture. */
    fun searchVideos(query: String): List<Video> {
        init()
        val extractor = ServiceList.YouTube.getSearchExtractor(query)
        extractor.fetchPage()
        return videos(extractor.initialPage.items)
    }

    fun related(id: String): List<Video> {
        init()
        val extractor = ServiceList.YouTube.getStreamExtractor(watchUrl(id))
        runCatching { extractor.fetchPage() }.onFailure { YouTubeGuard.report(it) }.getOrThrow()
        return extractor.relatedItems?.items.orEmpty().filterIsInstance<StreamInfoItem>().mapNotNull(::video)
    }

    fun video(item: StreamInfoItem): Video? {
        val parsed = YouTubeLinks.video(item.url) ?: return null
        val channelId = item.uploaderUrl.orEmpty().substringAfter("/channel/", "").substringBefore('/').substringBefore('?')
        return Video(
            id = parsed.id,
            title = item.name.orEmpty(),
            channel = item.uploaderName.orEmpty(),
            channelId = channelId.takeIf(YouTubeLinks::isChannelId).orEmpty(),
            thumbnail = item.thumbnails.maxByOrNull { it.height }?.url.orEmpty(),
            published = (runCatching { item.uploadDate?.offsetDateTime() }.getOrNull()
                ?: frenchUploadDate(item.textualUploadDate))?.toString().orEmpty(),
            seconds = item.duration.takeIf { it > 0 },
            explicitShort = item.isShortFormContent || parsed.explicitShort,
            views = item.viewCount.takeIf { it >= 0 }
        )
    }

    fun videos(items: List<Any?>): List<Video> = items.filterIsInstance<StreamInfoItem>().mapNotNull(::video)

    /**
     * « J’ai de la chance » : cherche des vidéos sur YouTube (sans clé, sans quota, 2 pages au plus) et regroupe leurs
     * chaînes, de celle qui revient le plus à celle qui revient le moins. Les chaînes de [exclude] sont écartées.
     * Chercher des vidéos plutôt que des noms de chaînes donne des créateurs actifs sur le sujet.
     */
    fun channelsAbout(query: String, exclude: Set<String>): List<ChannelLead> {
        init()
        val service = ServiceList.YouTube
        val handler = service.searchQHFactory.fromQuery(query, listOf("videos"), "")
        val items = ArrayList<StreamInfoItem>()
        runCatching {
            val info = org.schabi.newpipe.extractor.search.SearchInfo.getInfo(service, handler)
            items += info.relatedItems.filterIsInstance<StreamInfoItem>()
            val next = info.nextPage
            if (items.size < 30 && next != null) runCatching {
                items += org.schabi.newpipe.extractor.search.SearchInfo.getMoreItems(service, handler, next)
                    .items.filterIsInstance<StreamInfoItem>()
            }
        }.onFailure { YouTubeGuard.report(it) }.getOrThrow()
        val byChannel = LinkedHashMap<String, MutableList<StreamInfoItem>>()
        items.forEach { item ->
            val id = item.uploaderUrl.orEmpty().substringAfter("/channel/", "").substringBefore('/').substringBefore('?')
            if (!YouTubeLinks.isChannelId(id) || id in exclude || item.isShortFormContent) return@forEach
            byChannel.getOrPut(id) { mutableListOf() } += item
        }
        return byChannel.entries.sortedByDescending { it.value.size }.take(12).map { (id, found) ->
            val first = found.first()
            val avatar = runCatching { first.uploaderAvatars.maxByOrNull { it.height }?.url }.getOrNull().orEmpty()
            val titles = found.map { it.name.orEmpty() }.filter(String::isNotBlank)
            val example = titles.firstOrNull().orEmpty().take(70)
            ChannelLead(ChannelProfile(id, first.uploaderName.orEmpty(), avatar = avatar.takeIf { it.startsWith("https://") }.orEmpty()),
                if (titles.size > 1) "${titles.size} vidéos sur « $query », dont « $example »" else "Vidéo sur « $query » : « $example »",
                titles)
        }
    }

    /**
     * Commentaires publics lus sur youtube.com, sans clé ni quota. [next] : page suivante renvoyée par l’appel précédent
     * (null pour la première). Lève [CommentsDisabled] si la vidéo n’accepte pas les commentaires.
     */
    fun comments(id: String, next: Any? = null): Pair<List<PublicComment>, Any?> {
        init()
        val url = watchUrl(id)
        val (items, page) = if (next is org.schabi.newpipe.extractor.Page) {
            val more = CommentsInfo.getMoreItems(ServiceList.YouTube, url, next)
            more.items to more.nextPage
        } else {
            val info = CommentsInfo.getInfo(ServiceList.YouTube, url)
            if (info.isCommentsDisabled) throw CommentsDisabled()
            info.relatedItems to info.nextPage
        }
        val comments = items.filterIsInstance<CommentsInfoItem>().mapNotNull { item ->
            val description = item.commentText
            val raw = description?.content().orEmpty()
            val text = (if (description?.type() == org.schabi.newpipe.extractor.stream.Description.Type.HTML)
                android.text.Html.fromHtml(raw, android.text.Html.FROM_HTML_MODE_LEGACY).toString() else raw).trim()
            if (text.isBlank()) null
            else PublicComment(item.uploaderName.orEmpty(), text, item.likeCount.toLong().takeIf { it > 0 },
                item.textualUploadDate.orEmpty(), item.replyCount.takeIf { it > 0 } ?: 0)
        }
        return comments to page?.takeIf { org.schabi.newpipe.extractor.Page.isValid(it) }
    }

    class CommentsDisabled : Exception("Commentaires désactivés")
}

/** Téléchargeur HTTP minimal exigé par NewPipeExtractor. */
private object HttpDownloader : Downloader() {
    val checking = ThreadLocal<RemovalCheck>()
    private const val AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"

    override fun execute(request: Request): Response {
        YouTubeGuard.pace(request.url())
        val connection = URL(request.url()).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        connection.requestMethod = request.httpMethod()
        connection.setRequestProperty("User-Agent", AGENT)
        request.headers().forEach { (name, values) ->
            connection.setRequestProperty(name, null)
            values.forEach { connection.addRequestProperty(name, it) }
        }
        try {
            request.dataToSend()?.let { data ->
                connection.doOutput = true
                connection.outputStream.use { it.write(data) }
            }
            val code = Diagnostics.response(connection)
            if (code == 429) throw ReCaptchaException("YouTube demande une vérification (code 429).", request.url())
            val body = (if (code in 200..399) connection.inputStream else connection.errorStream)
                ?.use { it.readBytes().toString(Charsets.UTF_8) }
            // Au passage, sans requête en plus : mention « Inclut une promotion rémunérée » du lecteur YouTube.
            if (code in 200..299) {
                PaidPromotions.inspect(request.url(), body)
                if (request.url().contains("/youtubei/v1/player")) checking.get()?.inspect(request.dataToSend(), body)
            }
            return Response(code, connection.responseMessage, connection.headerFields.entries.filter { it.key != null }.associate { it.key!! to it.value },
                body, connection.url.toString())
        } finally {
            connection.disconnect()
        }
    }
}
