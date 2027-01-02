package fr.digtube

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.preload.BasePreloadManager
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager
import androidx.media3.exoplayer.source.preload.PreloadException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import org.schabi.newpipe.extractor.stream.StreamInfo

@OptIn(UnstableApi::class)
internal fun directLoadControl(backBuffer: Boolean): DefaultLoadControl = DefaultLoadControl.Builder()
    .apply {
        if (backBuffer) {
            setBufferDurationsMs(12_000, 30_000, 750, 2_000)
            setBackBuffer(20_000, true)
        } else {
            // Les aperçus n’ont pas de navigation image par image.
            setBufferDurationsMs(3_000, 8_000, 400, 1_500)
        }
    }
    .build()

/** Deux sources spéculatives au plus sur Wi-Fi. Les sources données au lecteur restent détenues jusqu'à sa fermeture. */
@OptIn(UnstableApi::class)
internal class ShortPreload(private val context: Context, private val onRemoved: (String) -> Unit) {
    private data class Target(val id: String, val quality: Int)
    private data class Entry(val target: Target, val media: DirectMedia, var complete: Boolean = false)

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "digtube-short-preload").apply { isDaemon = true }
    }
    private val network = context.getSystemService(ConnectivityManager::class.java)
    private val durations = ConcurrentHashMap<Int, Long>()
    private val builder = DefaultPreloadManager.Builder(context) {
        DefaultPreloadManager.Status(DefaultPreloadManager.Status.STAGE_LOADED_FOR_DURATION_MS, durations[it] ?: 1_000L)
    }.setLoadControl(directLoadControl(true))
    private val manager = builder.build()
    private val staged = linkedMapOf<Target, Entry>()
    private val attempted = mutableSetOf<Target>()
    private val resolved = mutableSetOf<String>()
    // L’ancien lecteur est libéré avant take() : garder aussi celui qu’on vient de quitter
    // le temps de vérifier si le geste revient sur son prédécesseur.
    private val previous = WarmSlots<StreamInfo>(2) {
        SystemClock.elapsedRealtime()
    }
    private var lastSelection = 0L
    private var rapid = false
    private var nextRank = 0
    private var pending: Target? = null
    private var queued: Future<*>? = null
    @Volatile private var generation = 0
    @Volatile private var selected: String? = null
    private var closed = false

    init {
        manager.addListener(object : BasePreloadManager.Listener {
            override fun onCompleted(mediaItem: MediaItem) {
                staged.values.find { it.media.source.mediaItem == mediaItem }?.complete = true
            }

            override fun onError(exception: PreloadException) {
                val failed = staged.values.find { it.media.source.mediaItem == exception.mediaItem } ?: return
                staged.remove(failed.target)
                Diagnostics.count("shortPreloadError")
                release(failed.media)
            }
        })
    }

    fun player(): ExoPlayer = builder.buildExoPlayer()

    private fun wifi() = network?.getNetworkCapabilities(network.activeNetwork)
        ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true

    fun prepare(ids: List<String>, quality: Int, bufferedMs: Long, remainingMs: Long) {
        if (closed || pending != null || ids.isEmpty() || YouTubeGuard.blocked) return
        val metered = network?.isActiveNetworkMetered != false
        if (rapid && SystemClock.elapsedRealtime() - lastSelection >= 3_000) rapid = false
        val duration = shortBufferTarget(bufferedMs, remainingMs, metered,
            network?.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED, rapid)
        val unmeteredWifi = !metered && wifi()
        val extended = unmeteredWifi && canWarmSecond(metered, rapid, bufferedMs, remainingMs)
        val targets = ids.take(if (extended) 2 else 1).map { Target(it, quality) }
        // Une source déjà préparée pour le deuxième rang devient la première au balayage.
        for (old in staged.keys.toList()) {
            if (old !in targets && (old.id !in ids.take(2) || old.quality != quality || !unmeteredWifi)) {
                release(staged.remove(old)!!.media)
                attempted.remove(old)
            }
        }
        if (duration == 0) return
        val target = targets.firstOrNull { it !in staged && it !in attempted }
        val ticket = generation
        if (target == null) {
            if (!extended) return
            val id = ids.firstOrNull { it !in resolved && Target(it, quality) !in attempted && Target(it, quality) !in staged } ?: return
            resolved.add(id)
            pending = Target(id, quality)
            Diagnostics.count("shortMetadataRequested")
            queued = worker.submit {
                if (ticket != generation) return@submit
                val result = runCatching {
                    check(!YouTubeGuard.blocked && network?.isActiveNetworkMetered == false && wifi())
                    Extraction.stream(id) { ticket == generation || selected == id }
                }
                main.post {
                    if (ticket != generation) return@post
                    pending = null
                    if (result.exceptionOrNull() is RemovedVideo) onRemoved(id)
                    else if (result.isFailure) Diagnostics.count("shortMetadataError")
                }
            }
            return
        }
        val second = target != targets.first()
        if (second && staged[targets.first()]?.complete == false) return
        attempted.add(target)
        pending = target
        Diagnostics.count("shortPreloadRequested")
        if (second) Diagnostics.count("shortSecondRequested")
        queued = worker.submit {
            if (ticket != generation) return@submit
            val result = runCatching {
                check(!YouTubeGuard.blocked && (!second || (network?.isActiveNetworkMetered == false && wifi())))
                val info = Extraction.stream(target.id) { ticket == generation || selected == target.id }
                if (ticket != generation) return@submit
                DirectMediaFactory(context, quality).build(info, false)
            }
            main.post {
                if (closed || ticket != generation) return@post
                pending = null
                if (result.exceptionOrNull() is RemovedVideo) {
                    onRemoved(target.id)
                    return@post
                }
                val media = result.getOrNull()
                if (media == null || media.quality == "Direct" || YouTubeGuard.blocked || (second && (network?.isActiveNetworkMetered != false || !wifi()))) {
                    Diagnostics.count("shortPreloadError")
                    return@post
                }
                val rank = ++nextRank
                durations[rank] = if (second) 1_000L else duration.toLong()
                manager.add(media.source, rank)
                val wrapper = manager.getMediaSource(media.source.mediaItem) ?: run {
                    durations.remove(rank)
                    manager.remove(media.source)
                    Diagnostics.count("shortPreloadError")
                    return@post
                }
                staged[target] = Entry(target, media.copy(source = wrapper, preloadRank = rank))
                manager.invalidate()
            }
        }
    }

    fun rememberPrevious(id: String, info: StreamInfo) {
        if (!closed) previous.put(id, info)
    }

    fun take(id: String, quality: Int, fromStart: Boolean): DirectMedia? {
        val now = SystemClock.elapsedRealtime()
        rapid = lastSelection != 0L && now - lastSelection < 1_500
        val first = lastSelection == 0L
        lastSelection = now
        val key = Target(id, quality)
        val match = if (fromStart) staged.remove(key) else null
        val back = previous.take(id)
        if (match != null) {
            Diagnostics.count(if (match.complete) "shortPreloadReady" else "shortPreloadPartial")
        } else {
            if (back != null) Extraction.reuseStream(id, back)
            val reason = when {
                first -> "First"
                !fromStart -> "Resume"
                back != null -> "Back"
                pending == key -> "InFlight"
                key in attempted -> "Failed"
                YouTubeGuard.blocked -> "Blocked"
                rapid -> "Rapid"
                else -> "NotPrepared"
            }
            Diagnostics.count("shortMiss$reason")
        }
        selected = id
        cancelPending()
        if (match == null) clearStaged()
        return match?.let { it.media.copy(prebuffered = it.complete) }
    }

    fun release(media: DirectMedia) {
        media.preloadRank?.let { durations.remove(it) }
        manager.remove(media.source)
    }

    private fun cancelPending() {
        generation++
        queued?.cancel(false)
        queued = null
        pending = null
        attempted.clear()
        resolved.clear()
    }

    private fun clearStaged() {
        staged.values.forEach { release(it.media) }
        staged.clear()
    }

    fun discard() {
        selected = null
        cancelPending()
        clearStaged()
        previous.clear()
    }

    fun close() {
        if (closed) return
        closed = true
        discard()
        worker.shutdown()
        manager.release()
    }
}
