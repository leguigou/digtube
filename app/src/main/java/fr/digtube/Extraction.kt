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
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.net.HttpURLConnection
import java.net.URL

/**
 * Lecture des pages YouTube avec NewPipeExtractor (bibliothèque libre, GPL-3.0) : flux vidéo directs et vidéos liées.
 * Ce n’est pas une API officielle : YouTube peut la bloquer ou la casser à tout moment. L’appli retombe alors
 * sur le lecteur YouTube intégré.
 */
internal object Extraction {
    @Volatile private var ready = false

    private fun init() {
        if (ready) return
        synchronized(this) {
            if (!ready) {
                NewPipe.init(HttpDownloader, Localization("fr", "FR"), ContentCountry("FR"))
                ready = true
            }
        }
    }

    private fun watchUrl(id: String) = "https://www.youtube.com/watch?v=$id"

    /** Informations complètes de lecture (flux audio et vidéo, direct, vidéos liées). Appel réseau : hors fil principal. */
    fun stream(id: String, cached: Boolean = false): StreamInfo {
        if (cached) prepared.remove(id)?.let { (at, task) ->
            // Préparé d’avance (Short suivant) : réutilisé s’il a moins de 40 min (les liens YouTube expirent après quelques heures).
            if (System.currentTimeMillis() - at < 40 * 60_000) runCatching { task.get() }.getOrNull()?.let { return it }
        }
        init()
        return runCatching { StreamInfo.getInfo(ServiceList.YouTube, watchUrl(id)) }
            .onFailure { YouTubeGuard.report(it) }.getOrThrow()
    }

    private val prepared = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, java.util.concurrent.Future<StreamInfo>>>()
    private val preparer = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
        Thread(task, "digtube-prefetch").apply { priority = Thread.MIN_PRIORITY; isDaemon = true }
    }

    /** Prépare en arrière-plan, une à la fois et en priorité basse, les liens de lecture des prochaines vidéos. */
    fun prefetch(ids: List<String>) {
        val now = System.currentTimeMillis()
        prepared.entries.removeIf { now - it.value.first > 40 * 60_000 }
        // YouTube vient de demander une vérification anti-robot : on ne prépare rien d’avance.
        if (YouTubeGuard.blocked) return
        ids.filter { !prepared.containsKey(it) }.forEach { id ->
            prepared[id] = now to preparer.submit(java.util.concurrent.Callable {
                init()
                runCatching { StreamInfo.getInfo(ServiceList.YouTube, watchUrl(id)) }.onFailure { YouTubeGuard.report(it) }.getOrThrow()
            })
        }
        // Au plus une dizaine en mémoire.
        if (prepared.size > 10) prepared.entries.sortedBy { it.value.first }.take(prepared.size - 10).forEach { prepared.remove(it.key) }
    }

    /** Vidéos liées (colonne « À suivre » de YouTube), sans résoudre les flux de lecture. */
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
            published = runCatching { item.uploadDate?.offsetDateTime()?.toString() }.getOrNull().orEmpty(),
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
            val code = connection.responseCode
            if (code == 429) throw ReCaptchaException("YouTube demande une vérification (code 429).", request.url())
            val body = (if (code in 200..399) connection.inputStream else connection.errorStream)
                ?.use { it.readBytes().toString(Charsets.UTF_8) }
            return Response(code, connection.responseMessage, connection.headerFields.entries.filter { it.key != null }.associate { it.key!! to it.value },
                body, connection.url.toString())
        } finally {
            connection.disconnect()
        }
    }
}
