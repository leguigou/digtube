package fr.digtube

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.preload.BasePreloadManager
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager
import androidx.media3.exoplayer.source.preload.PreloadException
import java.util.concurrent.Executors
import java.util.concurrent.Future

@OptIn(UnstableApi::class)
internal fun directLoadControl(backBuffer: Boolean): DefaultLoadControl = DefaultLoadControl.Builder()
    .setBufferDurationsMs(15_000, 50_000, 1_000, 2_000)
    .apply { if (backBuffer) setBackBuffer(60_000, true) }
    .build()

/** Une source spéculative au plus. Les sources données au lecteur restent détenues jusqu'à sa fermeture. */
@OptIn(UnstableApi::class)
internal class ShortPreload(private val context: Context) {
    private data class Target(val id: String, val quality: Int)
    private data class Entry(val target: Target, val media: DirectMedia, var complete: Boolean = false)

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "digtube-short-preload").apply { isDaemon = true }
    }
    private val network = context.getSystemService(android.net.ConnectivityManager::class.java)
    @Volatile private var targetMs = 1_500
    private val builder = DefaultPreloadManager.Builder(context) {
        DefaultPreloadManager.Status(DefaultPreloadManager.Status.STAGE_LOADED_FOR_DURATION_MS, targetMs.toLong())
    }.setLoadControl(directLoadControl(true))
    private val manager = builder.build()
    private var requested: Target? = null
    private var queued: Future<*>? = null
    private var staged: Entry? = null
    private var generation = 0
    private var closed = false

    init {
        manager.addListener(object : BasePreloadManager.Listener {
            override fun onCompleted(mediaItem: MediaItem) {
                staged?.takeIf { it.media.source.mediaItem == mediaItem }?.complete = true
            }

            override fun onError(exception: PreloadException) {
                val failed = staged?.takeIf { it.media.source.mediaItem == exception.mediaItem } ?: return
                staged = null
                manager.remove(failed.media.source)
            }
        })
    }

    fun player(): ExoPlayer = builder.buildExoPlayer()

    fun prepare(id: String, quality: Int, bufferedMs: Long, remainingMs: Long) {
        val target = Target(id, quality)
        if (closed || requested == target || YouTubeGuard.blocked) return
        val duration = shortBufferTarget(bufferedMs, remainingMs, network?.isActiveNetworkMetered != false,
            network?.restrictBackgroundStatus == android.net.ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED)
        if (duration == 0) return
        discard()
        targetMs = duration
        requested = target
        Diagnostics.count("shortPreloadRequested")
        val request = generation
        queued = worker.submit {
            val result = runCatching { DirectMediaFactory(context, quality).build(Extraction.stream(id), false) }
            main.post {
                if (closed || request != generation) return@post
                queued = null
                val media = result.getOrNull()
                if (media == null || media.quality == "Direct" || YouTubeGuard.blocked) return@post
                manager.add(media.source, 1)
                val wrapper = manager.getMediaSource(media.source.mediaItem) ?: run {
                    manager.remove(media.source)
                    return@post
                }
                staged = Entry(target, media.copy(source = wrapper))
                manager.invalidate()
            }
        }
    }

    /** Un balayage ne bloque jamais sur la résolution spéculative d'une autre vidéo. */
    fun take(id: String, quality: Int, fromStart: Boolean): DirectMedia? {
        val match = staged?.takeIf { fromStart && it.target == Target(id, quality) }
        if (match != null) {
            Diagnostics.count(if (match.complete) "shortPreloadReady" else "shortPreloadPartial")
            staged = null
        }
        discard()
        return match?.let { it.media.copy(prebuffered = it.complete) }
    }

    fun release(media: DirectMedia) {
        manager.remove(media.source)
    }

    fun discard() {
        generation++
        // Une lecture ouverte peut partager la requête déjà en cours pour ce même Short.
        // On ignore son résultat spéculatif et on annule les tâches qui n’ont pas encore démarré.
        queued?.cancel(false)
        queued = null
        requested = null
        staged?.let { manager.remove(it.media.source) }
        staged = null
    }

    fun close() {
        if (closed) return
        closed = true
        discard()
        worker.shutdownNow()
        manager.release()
    }
}
