package fr.digtube

import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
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
    fun stream(id: String): StreamInfo {
        init()
        return StreamInfo.getInfo(ServiceList.YouTube, watchUrl(id))
    }

    /** Vidéos liées (colonne « À suivre » de YouTube), sans résoudre les flux de lecture. */
    fun related(id: String): List<Video> {
        init()
        val extractor = ServiceList.YouTube.getStreamExtractor(watchUrl(id))
        extractor.fetchPage()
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
}

/** Téléchargeur HTTP minimal exigé par NewPipeExtractor. */
private object HttpDownloader : Downloader() {
    private const val AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"

    override fun execute(request: Request): Response {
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
