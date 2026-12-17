package fr.digtube

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.PlayerView

/** Copie indépendante du cache, détenue par la capture jusqu’à son enregistrement. */
internal data class FrozenFrame(val bitmap: Bitmap, val timeUs: Long, val useImmediately: Boolean)

/** Cache autour de la pause. Une recherche spéculative laisse l’image sélectionnée en surimpression. */
@OptIn(UnstableApi::class)
internal class PausedFrames(private val exo: ExoPlayer, private val view: PlayerView) {
    private data class Seek(val ms: Long, val originUs: Long, val direction: Int, val refinement: Int = 0,
                            var speculative: Boolean = false)

    private val times = FrameTimes()
    private val main = Handler(Looper.getMainLooper())
    private val bitmaps = LinkedHashMap<Long, Bitmap>(8, .75f, true)
    private val cacheBudget = (Runtime.getRuntime().maxMemory() / 24).coerceIn(4L shl 20, 12L shl 20)
    @Volatile private var renderDelayMs = 20L
    private fun updateRenderDelay() { renderDelayMs = (1000.0 / (view.display?.refreshRate ?: 60f)).toLong().coerceIn(8L, 34L) + 2 }
    private var overlay: ImageView? = null
    private var overlayUs: Long? = null
    private var selectedUs = -1L
    private var settledUs = -1L
    @Volatile private var seek: Seek? = null
    private var queuedSteps = 0
    private var waiter: ((Boolean) -> Unit)? = null
    private var closed = false
    private var snapshotPending: Long? = null
    private var allowWarm = true
    private var warmDirection = 1
    private var stepStarted = 0L
    private var speculativeBudget = 0

    private fun displayed() {
        if (stepStarted == 0L) return
        Diagnostics.duration("frameStep", (android.os.SystemClock.elapsedRealtime() - stepStarted).toDouble())
        stepStarted = 0L
    }
    var revision = 0L
        private set
    val selectedPosition: Double? get() = selectedUs.takeIf { it >= 0 }?.div(1_000_000.0)

    /** Aucun pas en attente : l’image demandée est affichée (sert au défilement continu, bouton maintenu). */
    val idle: Boolean get() = (seek == null || seek?.speculative == true) && queuedSteps == 0 && waiter == null && snapshotPending != revision

    fun endGesture(keepFirst: Boolean) {
        queuedSteps = 0
        main.removeCallbacks(warmNeighbor)
        // Le décodeur peut finir après le relâchement. Garder l’image visible et
        // traiter le résultat tardif comme un préchargement, sans avancer le curseur.
        val pending = seek ?: return
        if (keepFirst) return
        if (!pending.speculative && pending.direction != 0 && waiter == null && showCached(pending.originUs)) {
            selectedUs = pending.originUs
            pending.speculative = true
        }
    }

    fun step(count: Int) {
        if (closed || count == 0) return
        revision++
        allowWarm = true
        speculativeBudget = 2
        stepStarted = android.os.SystemClock.elapsedRealtime()
        warmDirection = count.compareTo(0)
        main.removeCallbacks(warmNeighbor)
        cancelWaiter()
        if (exo.playWhenReady) exo.pause()
        // Un changement de sens remplace immédiatement les pas encore en attente.
        if (queuedSteps.compareTo(0) != warmDirection) queuedSteps = 0
        queuedSteps = (queuedSteps + count).coerceIn(-2, 2)
        val pending = seek
        if (pending != null && pending.direction != 0) {
            if (pending.direction != warmDirection || (pending.speculative && pending.originUs != selectedUs)) {
                // Inverser depuis la dernière image visible, jamais depuis la cible en cours de décodage.
                main.removeCallbacks(timeout)
                seek = null
                if (selectedUs < 0) selectedUs = pending.originUs
                settledUs = -1
            } else if (pending.speculative) {
                pending.speculative = false
                queuedSteps -= warmDirection
                armTimeout(pending)
            }
        }
        drainSteps()
    }

    private fun drainSteps() {
        while (seek == null && queuedSteps != 0) {
            val direction = queuedSteps.compareTo(0)
            queuedSteps -= direction
            move(direction)
        }
    }

    private fun intervalUs(): Long {
        val rate = exo.videoFormat?.frameRate?.takeIf { it > 1f } ?: 30f
        return (1_000_000.0 / rate).toLong().coerceAtLeast(1)
    }

    private fun move(direction: Int) {
        val origin = selectedUs.takeIf { it >= 0 } ?: times.latest.takeIf { it >= 0 } ?: return
        val interval = intervalUs()
        val nearby = if (direction > 0) {
            times.next(origin, interval)
        } else {
            times.previous(origin, interval)
        }
        if (nearby != null && showCached(nearby)) {
            Diagnostics.count("frameCacheHits")
            selectedUs = nearby
            displayed()
            main.postDelayed(warmNeighbor, 120)
            return
        }
        val ms = if (direction > 0) times.afterMs(origin)
            else times.atMs(nearby ?: (origin - interval))
        if ((direction > 0 && exo.duration > 0 && ms >= exo.duration) || (direction < 0 && origin == 0L)) return
        Diagnostics.count("frameDecoderRequests")
        seekTo(Seek(ms, origin, direction))
    }

    private fun seekTo(request: Seek) {
        if (!request.speculative && request.direction != 0) showCached(request.originUs)
        updateRenderDelay()
        seek = request
        if (!request.speculative && request.direction != 0) {
            android.util.Log.d("DigTubePlayback", "Frame seek direction=${request.direction} from_us=${request.originUs} target_ms=${request.ms}")
        }
        // ExoPlayer ne signale pas de nouveau rendu si un préchargement l’a déjà
        // positionné sur la milliseconde demandée. Révéler cette image sous la surimpression.
        val current = times.latest
        if (exo.playbackState == Player.STATE_READY && exo.currentPosition == request.ms &&
            times.matchesTarget(current, request.ms, request.originUs, request.direction)) {
            armTimeout(request)
            main.postDelayed({ settle(request, current, firstAfterSeek = false) }, renderDelayMs)
            return
        }
        exo.setSeekParameters(SeekParameters.EXACT)
        exo.seekTo(request.ms)
        armTimeout(request)
        if (request.direction < 0 && request.refinement == 0) {
            main.postDelayed({
                if (seek !== request || closed || exo.playbackState != Player.STATE_READY) return@postDelayed
                val rendered = times.latest
                if (times.matchesTarget(rendered, request.ms, request.originUs, request.direction)) {
                    settle(request, rendered, firstAfterSeek = false)
                } else if (!request.speculative && request.ms > 0) {
                    // Forcer un déplacement distinct si la surface n’a produit aucun rappel.
                    seekTo(request.copy(ms = request.ms - 1, refinement = 1))
                }
            }, 320)
        }
    }

    private fun armTimeout(request: Seek) {
        main.removeCallbacks(timeout)
        main.postDelayed(timeout, when {
            request.speculative -> 2_500L
            request.direction == 0 -> 2_500L
            else -> 2_000L
        })
    }

    fun seekPosition(ms: Long) {
        clearSelection()
        if (!exo.playWhenReady && (exo.duration <= 0 || ms < exo.duration)) {
            seekTo(Seek(ms, -1, 0))
        } else {
            exo.setSeekParameters(SeekParameters.EXACT)
            exo.seekTo(ms)
        }
    }

    // Certains seeks dans le tampon redonnent un horodatage sans nouveau onRenderedFirstFrame.
    fun observeFrame(us: Long, releaseTimeNs: Long) {
        times.observe(us)
        val request = seek ?: return
        val releaseDelay = ((releaseTimeNs - System.nanoTime()) / 1_000_000).coerceIn(0, 250)
        main.postDelayed({ settle(request, us, firstAfterSeek = false) }, releaseDelay + renderDelayMs)
    }

    fun frameRendered() {
        val request = seek ?: return
        val us = times.latest.takeIf { it >= 0 } ?: return
        main.postDelayed({ settle(request, us, firstAfterSeek = true) }, renderDelayMs)
    }

    private fun settle(request: Seek, us: Long, firstAfterSeek: Boolean) {
        if (closed || seek !== request || us < 0) return
        if (request.direction == 0 && request.originUs >= 0 && kotlin.math.abs(us - request.originUs) > 1_000) return
        if (request.direction > 0 && us <= request.originUs) {
            // Le décodeur peut rendre la même image pour un déplacement de 1 ms.
            if (firstAfterSeek && request.refinement == 0 && !request.speculative) {
                val rate = exo.videoFormat?.frameRate?.takeIf { it > 1f } ?: 30f
                val next = times.atMs(request.originUs + (500_000 / rate).toLong())
                if (next > request.ms && next < exo.duration) seekTo(request.copy(ms = next, refinement = 1))
            }
            return
        }
        if (request.direction >= 0 && us + 1_000 < request.ms * 1_000) return
        if (request.direction < 0 && us >= request.originUs) {
            // Le rappel de métadonnées peut être le seul événement reçu. Laisser passer un
            // éventuel rendu tardif avant de retenter, uniquement pour la demande encore active.
            main.postDelayed({
                if (!closed && seek === request && !request.speculative && times.latest >= request.originUs) {
                    val earlier = times.earlierMs(request.originUs, request.ms, intervalUs(), request.refinement)
                    if (earlier != null) {
                        Diagnostics.count("frameBackRetries")
                        seekTo(request.copy(ms = earlier, refinement = request.refinement + 1))
                    } else {
                        main.removeCallbacks(timeout)
                        timeout.run()
                    }
                }
            }, 45)
            return
        }
        main.removeCallbacks(timeout)
        seek = null
        settledUs = us
        if (!request.speculative && request.direction != 0) {
            android.util.Log.d("DigTubePlayback", "Frame displayed pts_us=$us")
        }
        if (!request.speculative) {
            selectedUs = us
            if (request.direction != 0) displayed()
            hideCached()
        }
        snapshot(us, prepareNeighbor = request.direction != 0)
        drainSteps()
        if (seek == null) completeWaiter()
    }

    fun paused() {
        if (closed || seek != null || selectedUs >= 0) return
        allowWarm = true
        speculativeBudget = 2
        val us = times.latest.takeIf { it >= 0 } ?: return
        settledUs = us
        main.postDelayed({
            if (!closed && seek == null && !exo.playWhenReady && times.latest == us) snapshot(us, prepareNeighbor = true)
        }, 34)
    }

    fun whenSettled(hasBackup: Boolean = false, done: (Boolean) -> Unit) {
        allowWarm = false
        main.removeCallbacks(warmNeighbor)
        cancelWaiter()
        waiter = done
        // Une restauration lente ne doit bloquer ni le PNG ni une demande de lecture ultérieure.
        if (hasBackup) main.postDelayed({ if (waiter === done) cancelWaiter() }, 500)
        if (seek?.speculative == true && selectedUs >= 0) {
            seekTo(Seek(times.atMs(selectedUs), selectedUs, 0))
            return
        }
        if (seek == null) completeWaiter()
    }

    private fun completeWaiter() {
        if (waiter == null) return
        if (selectedUs >= 0 && selectedUs != settledUs) {
            seekTo(Seek(times.atMs(selectedUs), selectedUs, 0))
            return
        }
        val action = waiter
        waiter = null
        action?.invoke(!closed)
    }

    fun clearSelection() {
        revision++
        queuedSteps = 0
        seek = null
        selectedUs = -1
        stepStarted = 0L
        settledUs = -1
        main.removeCallbacks(warmNeighbor)
        main.removeCallbacks(timeout)
        hideCached()
        cancelWaiter()
    }

    private val timeout = Runnable {
        if (seek?.speculative == false) {
            Diagnostics.count("frameSeekTimeouts")
            android.util.Log.d("DigTubePlayback", "Frame seek timed out ms=${seek?.ms} latest_us=${times.latest} pos=${exo.currentPosition}")
        }
        val speculative = seek?.speculative == true
        seek = null
        settledUs = -1
        if (!speculative) {
            queuedSteps = 0
            if (selectedUs < 0 || !showCached(selectedUs)) {
                selectedUs = -1
                hideCached()
            }
        }
        cancelWaiter()
        if (speculative) drainSteps()
    }

    private val warmNeighbor = Runnable {
        if (closed || speculativeBudget <= 0 || !allowWarm || !view.hasWindowFocus() || exo.playWhenReady ||
            seek != null || waiter != null || queuedSteps != 0) return@Runnable
        val visible = selectedUs.takeIf { it >= 0 } ?: settledUs
        if (visible < 0 || exo.playbackState != Player.STATE_READY || visible !in bitmaps) return@Runnable
        val interval = intervalUs()
        // Deux voisins dans le sens du geste, sans déplacer l’image visible ni franchir un trou.
        var us = visible
        var distance = 0
        while (distance < 2) {
            val neighbor = if (warmDirection > 0) times.next(us, interval) else times.previous(us, interval)
            if (neighbor == null || neighbor !in bitmaps || kotlin.math.abs(neighbor - us) > interval * 3 / 2) break
            us = neighbor
            distance++
        }
        if (distance == 2) return@Runnable
        val nextMs = if (warmDirection > 0) times.afterMs(us) else {
            val previousUs = times.previous(us, interval) ?: return@Runnable
            if (us - previousUs > interval * 3 / 2) return@Runnable
            times.atMs(previousUs)
        }
        if (exo.duration <= nextMs || exo.bufferedPosition - nextMs < 350 || !showCached(visible)) return@Runnable
        selectedUs = visible
        speculativeBudget--
        revision++
        seekTo(Seek(nextMs, us, warmDirection, speculative = true))
    }

    private fun cancelWaiter() {
        val action = waiter
        waiter = null
        action?.invoke(false)
    }

    private fun showCached(us: Long): Boolean {
        val picture = bitmaps[us] ?: return false
        val surface = view.videoSurfaceView ?: return false
        val host = surface.parent as? FrameLayout ?: return false
        val still = overlay ?: ImageView(view.context).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            host.addView(this, host.indexOfChild(surface) + 1, FrameLayout.LayoutParams(-1, -1))
            this@PausedFrames.overlay = this
        }
        overlayUs = us
        still.setImageBitmap(picture)
        still.visibility = View.VISIBLE
        return true
    }

    /** Sur le fil principal, avant tout nouveau seek. Ne jamais emprunter la miniature d’une voisine. */
    fun freezeVisible(): FrozenFrame? {
        if (closed || exo.playWhenReady) return null
        val visible = times.visibleUs(overlayUs, settledUs, seeking = seek != null) ?: return null
        val picture = bitmaps[visible] ?: return null
        val copy = try {
            picture.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        } catch (_: OutOfMemoryError) {
            return null // La copie native reste possible.
        }
        val native = exo.videoSize
        val original = copy.width == native.width && copy.height == native.height
        val moving = queuedSteps != 0 || seek?.speculative == false
        return FrozenFrame(copy, visible, original || moving)
    }

    private fun hideCached() {
        overlayUs = null
        overlay?.visibility = View.GONE
        overlay?.setImageDrawable(null)
    }

    private fun snapshot(us: Long, prepareNeighbor: Boolean = false) {
        if (exo.playWhenReady) return
        fun scheduleNeighbor() {
            if (prepareNeighbor && allowWarm && seek == null && waiter == null && queuedSteps == 0) {
                main.removeCallbacks(warmNeighbor)
                main.postDelayed(warmNeighbor, 120)
            }
        }
        if (us in bitmaps) {
            scheduleNeighbor()
            return
        }
        val surface = view.videoSurfaceView as? SurfaceView ?: return
        val longest = maxOf(surface.width, surface.height)
        if (surface.width <= 0 || surface.height <= 0 || !surface.holder.surface.isValid) return
        // Les petits flux peuvent être conservés à leur définition native dans le même budget.
        val native = exo.videoSize
        val original = native.width > 0 && native.height > 0 &&
            native.width.toLong() * native.height * 4 <= cacheBudget / 4
        val scale = minOf(1.0, 960.0 / longest,
            kotlin.math.sqrt(cacheBudget / (4.0 * 6 * surface.width * surface.height)))
        val token = revision
        val width = if (original) native.width else (surface.width * scale).toInt().coerceAtLeast(1)
        val height = if (original) native.height else (surface.height * scale).toInt().coerceAtLeast(1)
        val bitmap = try {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        } catch (_: OutOfMemoryError) {
            return
        }
        snapshotPending = token
        runCatching {
            PixelCopy.request(surface, bitmap, { result ->
                if (snapshotPending == token) snapshotPending = null
                if (!closed && result == PixelCopy.SUCCESS && revision == token && times.latest == us && !exo.playWhenReady) {
                    if (bitmaps.putIfAbsent(us, bitmap) != null) bitmap.recycle()
                    while (bitmaps.size > 12 || bitmaps.values.sumOf { it.allocationByteCount.toLong() } > cacheBudget) {
                        val evict = bitmaps.keys.firstOrNull { it != selectedUs && it != us } ?: break
                        bitmaps.remove(evict)?.recycle()
                    }
                    scheduleNeighbor()
                } else bitmap.recycle()
            }, main)
        }.onFailure {
            snapshotPending = null
            bitmap.recycle()
        }
    }

    fun close() {
        closed = true
        clearSelection()
        bitmaps.values.forEach(Bitmap::recycle)
        bitmaps.clear()
    }
}
