package fr.digtube

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleExtractor
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeProgressiveDashManifestCreator
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.Stream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream

internal data class DirectMedia(val source: MediaSource, val quality: String, val captionLanguage: String?,
                                val info: StreamInfo, val prebuffered: Boolean = false, val preloadRank: Int? = null)

@OptIn(UnstableApi::class)
internal class DirectMediaFactory(private val context: Context, private val maxHeight: Int) {
    private fun factory(url: String, cache: Boolean = true): DataSource.Factory {
        val agent = if (YoutubeParsingHelper.isVisionOsStreamingUrl(url)) YoutubeParsingHelper.getVisionOsUserAgent(null)
            else "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"
        val upstream = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true).setUserAgent(agent)
        return if (cache) DirectMediaCache.factory(context, upstream) else upstream
    }

    fun build(info: StreamInfo, withSubtitles: Boolean): DirectMedia {
        // Direct en cours : flux HLS.
        if ((info.streamType == StreamType.LIVE_STREAM || info.streamType == StreamType.AUDIO_LIVE_STREAM) && !info.hlsUrl.isNullOrBlank()) {
            val live = HlsMediaSource.Factory(factory(info.hlsUrl, cache = false)).createMediaSource(MediaItem.fromUri(info.hlsUrl))
            return DirectMedia(live, "Direct", null, info)
        }
        val duration = info.duration
        val audio = info.audioStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .filter { it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL }
            .sortedWith(compareByDescending<AudioStream> { it.format == MediaFormat.M4A }.thenByDescending { it.averageBitrate })
            .firstOrNull()
        val candidates = info.videoOnlyStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.height > 0 }
        // « 720p » = petit côté de l’image (un Short vertical 720×1280 est en 720p).
        fun side(stream: VideoStream) = if (stream.width > 0) minOf(stream.width, stream.height) else stream.height
        // Meilleure définition sous la limite ; à définition égale, le MP4 (H.264) est le plus largement décodé.
        val picture = candidates.filter { side(it) <= maxHeight }
            .sortedWith(compareByDescending<VideoStream> { side(it) }.thenByDescending { it.format == MediaFormat.MPEG_4 }.thenByDescending { it.fps })
            .firstOrNull() ?: candidates.minByOrNull { side(it) }
        val captions = runCatching { subtitles(info) }.getOrNull()
        val subtitles = captions?.second?.takeIf { withSubtitles }
        if (picture != null && audio != null) {
            val merged = MergingMediaSource(true, *listOfNotNull(piece(picture, duration), piece(audio, duration), subtitles).toTypedArray())
            return DirectMedia(merged, picture.resolution, captions?.first, info)
        }
        // Repli : flux combiné audio + vidéo (souvent 360p).
        val muxed = info.videoStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .maxByOrNull { it.height } ?: error("Aucun flux lisible pour cette vidéo.")
        val media = piece(muxed, duration)
        val merged = if (subtitles != null) MergingMediaSource(true, media, subtitles) else media
        return DirectMedia(merged, muxed.resolution, captions?.first, info)
    }

    /** Piste de sous-titres WebVTT ajoutée à la lecture (désactivée tant qu’on ne la demande pas, sauf via les commandes). */
    private fun subtitles(info: StreamInfo): Pair<String, MediaSource>? {
        val pick = info.subtitles.filter { it.isUrl && it.format == MediaFormat.VTT && it.content.isNotBlank() }
            .sortedWith(compareBy({ it.isAutoGenerated }, { !it.languageTag.startsWith("fr") }))
            .firstOrNull() ?: return null
        val format = Format.Builder().setSampleMimeType(MimeTypes.TEXT_VTT).setLanguage(pick.languageTag)
            .setLabel(pick.displayLanguageName).build()
        val parsers = DefaultSubtitleParserFactory()
        if (!parsers.supportsFormat(format)) return null
        val extractors = ExtractorsFactory { arrayOf(SubtitleExtractor(parsers.create(format), format)) }
        val source = ProgressiveMediaSource.Factory(factory(pick.content), extractors)
            .createMediaSource(MediaItem.fromUri(pick.content))
        return pick.languageTag to source
    }

    /**
     * Un flux progressif est décrit par un petit manifeste DASH (créé par l’extracteur) : ExoPlayer le lit alors
     * par morceaux, comme le fait NewPipe, ce qui évite les coupures des gros téléchargements d’un seul tenant.
     */
    private fun piece(stream: Stream, duration: Long): MediaSource {
        val url = stream.content
        val itag = when (stream) {
            is VideoStream -> stream.itagItem
            is AudioStream -> stream.itagItem
            else -> null
        }
        if (itag != null) {
            val manifest = runCatching {
                val mpd = YoutubeProgressiveDashManifestCreator.fromProgressiveStreamingUrl(url, itag, duration)
                DashManifestParser().parse(Uri.parse(url), mpd.byteInputStream())
            }.getOrNull()
            if (manifest != null) return DashMediaSource.Factory(factory(url)).createMediaSource(manifest, MediaItem.fromUri(url))
        }
        return ProgressiveMediaSource.Factory(factory(url)).createMediaSource(MediaItem.fromUri(url))
    }
}
