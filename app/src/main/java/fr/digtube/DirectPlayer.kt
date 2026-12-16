package fr.digtube

import android.view.View

import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import org.schabi.newpipe.extractor.stream.StreamInfo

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
    private val onPlayingChanged: (Boolean) -> Unit = {},
    private val shortPreload: ShortPreload? = null,
    private val prepared: DirectMedia? = null,
    private val selectedAt: Long? = null
) {
    enum class Mode { WATCH, SHORT, PREVIEW }

    private val mediaFactory = DirectMediaFactory(a.applicationContext, maxHeight)
    val exo: ExoPlayer = (shortPreload?.player() ?: ExoPlayer.Builder(a)
        .setLoadControl(directLoadControl(mode != Mode.PREVIEW)).build()).apply {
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
    // Le contenu Media3 comprend la surface et l’image mise en cache pendant la pause.
    val zoom = if (mode == Mode.PREVIEW) null else (view.videoSurfaceView?.parent as? View)?.let {
        FrameZoom(view, it)
    }
    private val frames = if (mode == Mode.PREVIEW) null else PausedFrames(exo, view)
    val position: Double get() = if (released) 0.0 else frames?.selectedPosition ?: (exo.currentPosition / 1000.0)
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
                val position = (this.position * 1000).toLong()
                val playing = exo.playWhenReady
                frames?.clearSelection()
                runCatching { exo.setMediaSource(mediaFactory.build(stream, withSubtitles = true).source, position); exo.prepare(); exo.playWhenReady = playing }
                // La reconstruction remet les sous-titres à « coupés » : on rétablit la demande.
                field = value
            }
            exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !value)
                .setPreferredTextLanguage(captionsLanguage)
                .build()
        }
    /** Le pas de lecture s’appuie sur les horodatages du décodeur. */
    /** Prêt pour un nouveau pas d’image (le précédent est affiché). */
    val stepIdle: Boolean get() = !released && frames?.idle == true
    fun endFrameGesture() { frames?.endGesture() }
    fun step(frames: Int) {
        if (released || frames == 0) return
        exo.pause()
        view.hideController()
        this.frames?.step(frames)
    }
    fun seekTo(seconds: Double) {
        if (released) return
        val ms = (seconds.coerceAtLeast(0.0) * 1000).toLong()
        if (frames != null) frames.seekPosition(ms) else {
            exo.setSeekParameters(androidx.media3.exoplayer.SeekParameters.EXACT)
            exo.seekTo(ms)
        }
    }
    /** Pendant un glissement sur la barre : saut rapide à l’image clé la plus proche, pour voir défiler la vidéo. */
    fun scrub(seconds: Double) {
        if (released) return
        frames?.clearSelection()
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
                onTick("$state|$position|${duration / 1000.0}|${exo.playbackParameters.speed}")
            }
            handler.postDelayed(this, 1000)
        }
    }

    init {
        frames?.let { window ->
            exo.setVideoFrameMetadataListener { timestampUs, releaseTimeNs, _, _ ->
                window.observeFrame(timestampUs, releaseTimeNs)
            }
        }
        exo.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                if (!released) Diagnostics.count("directErrors")
                fail("Lecture directe impossible (${error.errorCodeName}).")
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                a.updatePictureInPicture()
                if (!released) onPlayingChanged(isPlaying)
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady) frames?.paused() else zoom?.reset()
            }
            override fun onRenderedFirstFrame() {
                if (released) return
                frames?.frameRendered()
                if (!firstFrame) return
                firstFrame = false
                val elapsed = android.os.SystemClock.elapsedRealtime() - (selectedAt ?: startTime)
                Diagnostics.duration("firstFrame_${mode.name}", elapsed.toDouble())
                Diagnostics.duration("source_${mode.name}", (sourceReadyTime - startTime).toDouble())
                Diagnostics.duration("decoder_${mode.name}", (android.os.SystemClock.elapsedRealtime() - sourceReadyTime).toDouble())
                if (mode == Mode.SHORT) {
                    val state = when (prepared?.prebuffered) {
                        true -> "ready"
                        false -> "partial"
                        null -> "cold"
                    }
                    Diagnostics.duration("shortFirst_$state", elapsed.toDouble())
                    val now = android.os.SystemClock.elapsedRealtime()
                    android.util.Log.d("DigTubePlayback",
                        "Short staged=${prepared != null} buffered=${prepared?.prebuffered == true} " +
                            "source_ms=${sourceReadyTime - startTime} first_frame_ms=${now - (selectedAt ?: startTime)}")
                }
                onStarted()
                if (mode == Mode.SHORT) handler.post { if (!released) info?.let(::publishInfo) }
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state != Player.STATE_ENDED || released || (mode == Mode.SHORT && !exo.playWhenReady)) return
                // Le lecteur peut être remplacé avant le prochain relevé périodique.
                if (mode == Mode.SHORT && duration > 0) onTick("ENDED|$position|$duration|${exo.playbackParameters.speed}")
                onEnded()
            }
            override fun onVideoSizeChanged(size: VideoSize) {
                if (mode == Mode.SHORT && size.width > 0 && size.height > 0) {
                    val width = size.width * size.pixelWidthHeightRatio
                    val viewWidth = view.width.takeIf { it > 0 } ?: a.resources.displayMetrics.widthPixels
                    val viewHeight = view.height.takeIf { it > 0 } ?: a.resources.displayMetrics.heightPixels
                    view.resizeMode = if (shortFillsScreen(width, size.height.toFloat(), viewWidth, viewHeight, a.library.shortsFillHeight))
                        AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
                }
            }
        })
    }

    val isPlaying get() = !released && exo.isPlaying
    var removed = false
        private set
    val hasRenderedFrame get() = !released && !firstFrame
    val hasEnded get() = !released && exo.playbackState == Player.STATE_ENDED
    /** Lecture demandée, même si l’image n’avance pas encore (chargement) : base des boutons lecture / pause. */
    val wantsToPlay get() = !released && exo.playWhenReady && exo.playbackState != Player.STATE_ENDED
    fun preloadNext(id: String, quality: Int, second: String?) {
        if (released || firstFrame || !exo.isPlaying || exo.duration <= 0) return
        val current = exo.currentPosition
        shortPreload?.prepare(id, quality, exo.bufferedPosition - current, exo.duration - current, second)
    }

    fun setAutoAdvance(enabled: Boolean) {
        if (!released && mode == Mode.SHORT) exo.repeatMode = if (enabled) Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ONE
    }
    /** Chapitres de la vidéo (début en secondes, titre), vides s’il n’y en a pas. */
    var chapters: List<Pair<Double, String>> = emptyList()
    /** Mêmes chapitres, avec leur miniature (fenêtre « Chapitres »). */
    var chapterItems: List<Chapter> = emptyList()
        private set

    /** L’ouverture de la fiche garde les URL récentes, le lecteur principal choisit sa propre qualité. */
    fun openPreviewPosition(): Double {
        if (mode == Mode.PREVIEW && android.os.SystemClock.elapsedRealtime() - startTime < 45_000) {
            info?.let { Extraction.reusePreview(video.id, it) }
        }
        return position
    }

    private var startTime = 0L
    private var sourceReadyTime = 0L
    private var firstFrame = true

    fun start() {
        startTime = android.os.SystemClock.elapsedRealtime()
        if (prepared != null) {
            startMedia(prepared)
            return
        }
        Thread {
            val outcome = runCatching { mediaFactory.build(Extraction.stream(video.id), withSubtitles) }
            a.runOnUiThread {
                if (released) return@runOnUiThread
                outcome.onSuccess(::startMedia).onFailure {
                    removed = it is RemovedVideo
                    fail(if (removed) "Vidéo supprimée ou privée." else if (YouTubeGuard.isBotCheck(it)) YouTubeGuard.MESSAGE
                        else "YouTube n’a pas fourni les flux (${it.javaClass.simpleName}).")
                }
            }
        }.start()
    }

    private fun startMedia(media: DirectMedia) {
        sourceReadyTime = android.os.SystemClock.elapsedRealtime()
        info = media.info
        quality = media.quality
        captionsLanguage = media.captionLanguage
        captionsAvailable = captionsLanguage != null
        chapterItems = Extraction.chapters(media.info)
        chapters = chapterItems.map { it.start to it.title }
        if (mode != Mode.SHORT) publishInfo(media.info)
        if (startAt > 0) exo.setMediaSource(media.source, (startAt * 1000).toLong())
        else exo.setMediaSource(media.source)
        exo.prepare()
        exo.playWhenReady = true
        handler.post(ticker)
    }

    private fun publishInfo(stream: StreamInfo) {
        onRelated(Extraction.videos(stream.relatedItems))
        onInfo(stream)
    }

    fun pause() { if (!released) exo.pause() }
    fun play() {
        if (released) return
        if (frames == null) exo.play() else frames.whenSettled { ready ->
            if (ready && !released) {
                frames.clearSelection()
                exo.play()
            }
        }
    }

    fun whenCaptureReady(done: (Long?) -> Unit) {
        if (frames == null) done(if (released) null else 0L)
        else frames.whenSettled { ready -> done(if (ready && !released) frames.revision else null) }
    }

    fun isCaptureCurrent(revision: Long): Boolean =
        !released && (frames?.revision ?: 0L) == revision

    fun release() {
        if (released) return
        released = true
        handler.removeCallbacksAndMessages(null)
        frames?.close()
        view.player = null
        if (Diagnostics.enabled) {
            exo.videoDecoderCounters?.let { counters ->
                counters.ensureUpdated()
                Diagnostics.count("videoFramesDropped", counters.droppedBufferCount.toLong())
                Diagnostics.count("videoFramesRendered", counters.renderedOutputBufferCount.toLong())
            }
        }
        exo.release()
        prepared?.let { shortPreload?.release(it) }
    }

    private fun fail(message: String) {
        if (failed || released) return
        failed = true
        onFailure(message)
    }

}

/**
 * Cadrage d’un Short : plein écran rogné (comme YouTube) seulement si la vidéo est presque aussi haute que l’écran,
 * c’est-à-dire si au moins 80 % de sa largeur reste visible. Une vidéo carrée ou horizontale occupe toute la largeur,
 * sans zoom. [forceHeight] (réglage « Remplir l’écran en hauteur ») rogne toute vidéo carrée ou verticale.
 */
internal fun shortFillsScreen(videoWidth: Float, videoHeight: Float, viewWidth: Int, viewHeight: Int, forceHeight: Boolean): Boolean {
    if (videoWidth <= 0f || videoHeight <= 0f) return true
    if (forceHeight) return videoHeight >= videoWidth
    if (viewWidth <= 0 || viewHeight <= 0) return videoHeight / videoWidth >= 1.6f
    val video = videoHeight / videoWidth
    val screen = viewHeight.toFloat() / viewWidth
    return video >= screen || video / screen >= 0.8f
}
