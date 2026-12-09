package fr.digtube

import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleExtractor
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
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

/**
 * Lecteur « flux direct » : récupère les fichiers audio et vidéo de YouTube avec NewPipeExtractor et les lit
 * avec ExoPlayer (Media3). Permet le picture-in-picture et le choix de la qualité. En cas d’échec (YouTube bloque,
 * format illisible…), [onFailure] est appelé et l’appli revient au lecteur YouTube intégré.
 */
@OptIn(UnstableApi::class)
internal class DirectPlayer(
    private val a: MainActivity,
    private val video: Video,
    private val startAt: Double,
    private val maxHeight: Int,
    private val onFailure: (String) -> Unit,
    /** Position de lecture toutes les secondes, au format attendu par le suivi de visionnage. */
    private val onTick: (String) -> Unit,
    private val onRelated: (List<Video>) -> Unit,
    /** Lecture classique (commandes ExoPlayer), Short (plein écran, en boucle, sans commandes) ou aperçu du fil (muet). */
    private val mode: Mode = Mode.WATCH,
    /** Première image affichée. */
    private val onStarted: () -> Unit = {},
    private val onInfo: (StreamInfo) -> Unit = {},
    private val onEnded: () -> Unit = {},
    /** Lecture ou pause (outils image par image, geste de glissement). */
    private val onPlayingChanged: (Boolean) -> Unit = {}
) {
    enum class Mode { WATCH, SHORT, PREVIEW }

    val exo: ExoPlayer = ExoPlayer.Builder(a).apply {
        // On garde 60 s déjà lues en mémoire : reculer image par image ne recharge pas la vidéo depuis le réseau.
        // Démarrage dès 1 s de vidéo chargée (2,5 s par défaut) : passage d’un Short à l’autre plus rapide.
        setLoadControl(androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 50_000, 1_000, 2_000)
            .apply { if (mode != Mode.PREVIEW) setBackBuffer(60_000, true) }
            .build())
    }.build().apply {
        if (mode == Mode.SHORT) repeatMode = Player.REPEAT_MODE_ONE
        if (mode == Mode.PREVIEW) volume = 0f
    }
    val view: PlayerView = PlayerView(a).apply {
        player = exo
        setShowNextButton(false)
        setShowPreviousButton(false)
        keepScreenOn = mode != Mode.PREVIEW
        // Pas d’apparition automatique des commandes (et du voile noir) à chaque recherche image par image.
        controllerAutoShow = false
        setBackgroundColor(android.graphics.Color.BLACK)
        if (mode != Mode.WATCH) {
            useController = false
            setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        }
        if (mode == Mode.PREVIEW) setBackgroundColor(android.graphics.Color.TRANSPARENT)
    }
    var muted: Boolean
        get() = exo.volume == 0f
        set(value) { if (!released) exo.volume = if (value) 0f else 1f }
    val position: Double get() = if (released) 0.0 else exo.currentPosition / 1000.0
    val duration: Double get() = if (released || exo.duration <= 0) 0.0 else exo.duration / 1000.0
    var speed: Float
        get() = exo.playbackParameters.speed
        set(value) { if (!released) exo.setPlaybackSpeed(value) }
    /** Sous-titres YouTube trouvés (manuels de préférence, en français si possible, sinon automatiques). */
    var captionsAvailable = false
        private set
    private var captionsLanguage: String? = null
    private var info: StreamInfo? = null
    /** Piste de sous-titres jointe à la lecture : d’emblée pour les vidéos, à la demande ailleurs (elle retarde le démarrage). */
    private var withSubtitles = mode == Mode.WATCH
    var captions: Boolean = false
        set(value) {
            field = value
            if (released) return
            // Shorts et aperçus : le fichier de sous-titres n’est téléchargé qu’à la première demande.
            val stream = info
            if (value && !withSubtitles && captionsAvailable && stream != null) {
                withSubtitles = true
                val position = exo.currentPosition
                val playing = exo.playWhenReady
                runCatching { exo.setMediaSource(source(stream), position); exo.prepare(); exo.playWhenReady = playing }
                // La reconstruction remet les sous-titres à « coupés » : on rétablit la demande.
                field = value
            }
            exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !value)
                .setPreferredTextLanguage(captionsLanguage)
                .build()
        }
    /** Image par image : met en pause et avance (ou recule) d’autant d’images, au plus juste (recherche exacte). */
    fun step(frames: Int) {
        if (released || frames == 0) return
        exo.pause()
        view.hideController()
        exo.setSeekParameters(androidx.media3.exoplayer.SeekParameters.EXACT)
        val fps = (exo.videoFormat?.frameRate?.takeIf { it > 1f } ?: 30f).toDouble()
        // Calé sur la grille des images (pas de dérive d’arrondi) : on vise le début exact de l’image voulue.
        val index = Math.round(exo.currentPosition * fps / 1000.0) + frames
        val target = Math.ceil(index * 1000.0 / fps).toLong()
        exo.seekTo(target.coerceIn(0L, maxOf(0L, exo.duration)))
    }
    fun seekTo(seconds: Double) {
        if (released) return
        exo.setSeekParameters(androidx.media3.exoplayer.SeekParameters.EXACT)
        exo.seekTo((seconds.coerceAtLeast(0.0) * 1000).toLong())
    }
    /** Pendant un glissement sur la barre : saut rapide à l’image clé la plus proche, pour voir défiler la vidéo. */
    fun scrub(seconds: Double) {
        if (released) return
        exo.setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC)
        exo.seekTo((seconds.coerceAtLeast(0.0) * 1000).toLong())
    }
    private val handler = Handler(Looper.getMainLooper())
    private var released = false
    private var failed = false
    var quality: String = ""
        private set

    private val ticker = object : Runnable {
        override fun run() {
            if (released) return
            val duration = exo.duration
            if (duration > 0) {
                val state = when {
                    exo.playbackState == Player.STATE_ENDED -> "ENDED"
                    exo.isPlaying -> "PLAYING"
                    else -> "STOP"
                }
                onTick("$state|${exo.currentPosition / 1000.0}|${duration / 1000.0}|${exo.playbackParameters.speed}")
            }
            handler.postDelayed(this, 1000)
        }
    }

    init {
        exo.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) = fail("Lecture directe impossible (${error.errorCodeName}).")
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                a.updatePictureInPicture()
                if (!released) onPlayingChanged(isPlaying)
            }
            override fun onRenderedFirstFrame() { if (!released) onStarted() }
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED && !released) onEnded() }
            override fun onVideoSizeChanged(size: VideoSize) {
                // Short vertical : plein écran rogné comme sur YouTube ; vidéo horizontale : image entière.
                if (mode == Mode.SHORT) view.resizeMode = if (size.height >= size.width) AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    else AspectRatioFrameLayout.RESIZE_MODE_FIT
            }
        })
    }

    val isPlaying get() = !released && exo.isPlaying
    /** Lecture demandée, même si l’image n’avance pas encore (chargement) : base des boutons lecture / pause. */
    val wantsToPlay get() = !released && exo.playWhenReady && exo.playbackState != Player.STATE_ENDED
    /** Chapitres de la vidéo (début en secondes, titre), vides s’il n’y en a pas. */
    var chapters: List<Pair<Double, String>> = emptyList()
        private set

    fun start() {
        Thread {
            val outcome = runCatching { Extraction.stream(video.id, cached = true) }
            a.runOnUiThread {
                if (released) return@runOnUiThread
                outcome.onSuccess { info ->
                    chapters = runCatching { info.streamSegments.orEmpty()
                        .map { it.startTimeSeconds.toDouble() to it.title.orEmpty() }.sortedBy { it.first } }.getOrDefault(emptyList())
                    onRelated(Extraction.videos(info.relatedItems))
                    onInfo(info)
                    val source = runCatching { source(info) }.getOrElse { fail(it.message ?: "Aucun flux lisible."); return@runOnUiThread }
                    exo.setMediaSource(source)
                    exo.prepare()
                    if (startAt > 0) exo.seekTo((startAt * 1000).toLong())
                    exo.playWhenReady = true
                    handler.post(ticker)
                }.onFailure { fail(if (YouTubeGuard.isBotCheck(it)) YouTubeGuard.MESSAGE
                    else "YouTube n’a pas fourni les flux (${it.javaClass.simpleName}).") }
            }
        }.start()
    }

    fun pause() { if (!released) exo.pause() }
    fun play() { if (!released) exo.play() }

    fun release() {
        if (released) return
        released = true
        handler.removeCallbacksAndMessages(null)
        view.player = null
        exo.release()
    }

    private fun fail(message: String) {
        if (failed || released) return
        failed = true
        onFailure(message)
    }

    private fun factory(url: String) = DefaultHttpDataSource.Factory()
        .setAllowCrossProtocolRedirects(true)
        .setUserAgent(if (YoutubeParsingHelper.isVisionOsStreamingUrl(url)) YoutubeParsingHelper.getVisionOsUserAgent(null)
            else "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0")

    private fun source(info: StreamInfo): MediaSource {
        // Direct en cours : flux HLS.
        if ((info.streamType == StreamType.LIVE_STREAM || info.streamType == StreamType.AUDIO_LIVE_STREAM) && !info.hlsUrl.isNullOrBlank()) {
            quality = "Direct"
            return HlsMediaSource.Factory(factory(info.hlsUrl)).createMediaSource(MediaItem.fromUri(info.hlsUrl))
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
        this.info = info
        val subtitles = runCatching { subtitles(info) }.getOrNull()?.takeIf { withSubtitles }
        if (picture != null && audio != null) {
            quality = picture.resolution
            return MergingMediaSource(true, *listOfNotNull(piece(picture, duration), piece(audio, duration), subtitles).toTypedArray())
        }
        // Repli : flux combiné audio + vidéo (souvent 360p).
        val muxed = info.videoStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .maxByOrNull { it.height } ?: error("Aucun flux lisible pour cette vidéo.")
        quality = muxed.resolution
        return if (subtitles != null) MergingMediaSource(true, piece(muxed, duration), subtitles) else piece(muxed, duration)
    }

    /** Piste de sous-titres WebVTT ajoutée à la lecture (désactivée tant qu’on ne la demande pas, sauf via les commandes). */
    private fun subtitles(info: StreamInfo): MediaSource? {
        val pick = info.subtitles.filter { it.isUrl && it.format == MediaFormat.VTT && it.content.isNotBlank() }
            .sortedWith(compareBy({ it.isAutoGenerated }, { !it.languageTag.startsWith("fr") }))
            .firstOrNull() ?: return null
        val format = Format.Builder().setSampleMimeType(MimeTypes.TEXT_VTT).setLanguage(pick.languageTag)
            .setLabel(pick.displayLanguageName).build()
        val parsers = DefaultSubtitleParserFactory()
        if (!parsers.supportsFormat(format)) return null
        val extractors = ExtractorsFactory { arrayOf(SubtitleExtractor(parsers.create(format), format)) }
        captionsLanguage = pick.languageTag
        captionsAvailable = true
        if (mode != Mode.WATCH) captions = false
        return ProgressiveMediaSource.Factory(factory(pick.content), extractors).createMediaSource(MediaItem.fromUri(pick.content))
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
