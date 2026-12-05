package fr.digtube

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.VideoView
import java.util.concurrent.Executors
import kotlin.math.roundToInt

internal class Studio(private val activity: MainActivity) {
    companion object { const val OPEN_VIDEO = 40 }

    private data class Clip(val uri: Uri, val frames: Int, val durationMs: Long, val timesUs: LongArray?)
    private val worker = Executors.newSingleThreadExecutor()
    private var generation = 0
    private var parent: LinearLayout? = null
    private var clip: Clip? = null
    private var index = 0
    private var bitmap: Bitmap? = null
    private var busy = false
    private var preview: VideoView? = null
    private var still: ImageView? = null
    private var position: TextView? = null
    private var slider: SeekBar? = null
    private var play: View? = null
    private var prev: View? = null
    private var next: View? = null
    private var save: View? = null
    private var speed = 1f
    private var playback: android.media.MediaPlayer? = null


    fun attach(container: LinearLayout) {
        detach()
        parent = container
        render()
    }

    private fun render() {
        val container = parent ?: return
        container.removeAllViews()
        activity.section(container, "Image par image", "Ouvre une vidéo locale pour parcourir ses images et exporter celle que tu choisis.")
        container.addView(activity.button("Ouvrir une vidéo locale", true) { picker() })
        activity.gap(container)
        val current = clip ?: return
        val canvas = FrameLayout(activity).apply { setBackgroundColor(android.graphics.Color.BLACK) }
        val picture = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Image sélectionnée de la vidéo"
        }
        val player = VideoView(activity).apply {
            visibility = View.INVISIBLE
            setOnPreparedListener {
                playback = it

                applySpeed()
                seekTo(timeMs(current, index).toInt())
            }
            setOnCompletionListener {
                if (visibility == View.VISIBLE) select(current.frames - 1)
            }
            setOnErrorListener { _, _, _ ->

                activity.notice("Cette vidéo ne peut pas être lue en continu. Essaie les commandes image par image.")
                true
            }
        }
        canvas.addView(player, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        canvas.addView(picture, FrameLayout.LayoutParams(-1, -1))
        container.addView(canvas, LinearLayout.LayoutParams(-1, activity.dp(220)))
        still = picture
        preview = player
        player.setVideoURI(current.uri)
        position = activity.label("", 15, activity.muted)
        container.addView(position)
        val seek = SeekBar(activity).apply {
            max = current.frames - 1
            progress = index
            contentDescription = "Choisir le numéro de l’image"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = select(bar.progress)
                override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                    if (fromUser) position?.text = "Image ${value + 1} / ${current.frames}"
                }
            })
            setOnKeyListener { _, _, event ->
                if (event.action == android.view.KeyEvent.ACTION_UP && progress != index) select(progress)
                false
            }
        }
        slider = seek
        container.addView(seek)
        val transport = activity.row()
        prev = activity.button("Image −1") { step(-1) }
        play = activity.button("Lire / Pause") { togglePlayback() }
        next = activity.button("Image +1") { step(1) }
        listOf(prev, play, next).forEach {
            transport.addView(it, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = activity.dp(4) })
        }
        container.addView(transport)
        val tools = activity.row()
        save = activity.button("Exporter en PNG", true) { export() }
        tools.addView(save)
        tools.addView(activity.button("Vitesse") {
            val rates = floatArrayOf(.25f, .5f, 1f, 1.5f, 2f)
            android.app.AlertDialog.Builder(activity).setTitle("Vitesse de lecture")
                .setSingleChoiceItems(arrayOf("0,25×", "0,5×", "1×", "1,5×", "2×"), rates.indexOfFirst { it == speed }) { dialog, selected ->
                    speed = rates[selected]
                    applySpeed()
                    dialog.dismiss()
                }.show()
        })
        container.addView(tools)
        select(index)
    }

    private fun picker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            type = "video/*"
            addCategory(Intent.CATEGORY_OPENABLE)
        }
        activity.startActivityForResult(intent, OPEN_VIDEO)
    }

    fun open(uri: Uri) {
        val ticket = ++generation
        busy = true
        controls()
        worker.execute {
            val result = runCatching {
                val (frames, duration) = retrieve(uri) { source ->
                    val count = source.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toIntOrNull() ?: 0
                    val length = source.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
                    check(count > 0) { "Android ne fournit pas le nombre d’images de cette vidéo." }
                    count to length
                }
                val times = runCatching { presentationTimes(uri, frames) }.getOrNull()
                Clip(uri, frames, duration, times)
            }
            activity.runOnUiThread {
                if (ticket != generation || activity.isDestroyed) return@runOnUiThread
                busy = false
                result.onSuccess {
                    releaseViews()
                    clip = it
                    index = 0
                    render()
                }.onFailure {
                    controls()
                    activity.notice(it.message ?: "Impossible d’ouvrir cette vidéo.")
                }
            }
        }
    }

    private fun presentationTimes(uri: Uri, expected: Int): LongArray? {
        if (expected > 1_000_000) return null
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(activity, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: return null
            extractor.selectTrack(track)
            val times = LongArray(expected)
            for (i in times.indices) {
                val time = extractor.sampleTime
                if (time < 0) return null
                times[i] = time
                extractor.advance()
            }
            if (extractor.sampleTime >= 0) return null
            times.sort()
            return times
        } finally {
            extractor.release()
        }
    }

    private fun timeMs(clip: Clip, i: Int): Long =
        clip.timesUs?.get(i)?.div(1000L) ?: (clip.durationMs * i / clip.frames)

    private fun frameAtPlayhead(clip: Clip, ms: Int): Int {
        val times = clip.timesUs
        if (times != null) {
            val match = times.binarySearch(ms * 1000L)
            return (if (match >= 0) match else -match - 2).coerceIn(0, clip.frames - 1)
        }
        if (clip.durationMs <= 0) return index
        return (ms.toDouble() * clip.frames / clip.durationMs).roundToInt().coerceIn(0, clip.frames - 1)
    }

    private fun step(delta: Int) {
        val current = clip ?: return
        val player = preview
        val from = if (player?.visibility == View.VISIBLE) frameAtPlayhead(current, player.currentPosition) else index
        select((from + delta).coerceIn(0, current.frames - 1))
    }

    private fun togglePlayback() {
        val player = preview ?: return
        val current = clip ?: return
        if (player.visibility == View.VISIBLE) {
            select(frameAtPlayhead(current, player.currentPosition))
        } else {
            still?.visibility = View.INVISIBLE
            player.visibility = View.VISIBLE
            player.seekTo(timeMs(current, index).toInt())
            player.start()
            position?.text = "Lecture en cours"
            controls()
        }
    }

    private fun applySpeed() {
        val player = playback ?: return
        runCatching {
            val wasPlaying = player.isPlaying
            player.playbackParams = player.playbackParams.setSpeed(speed)
            if (!wasPlaying) player.pause()
        }.onFailure { activity.notice("Vitesse non prise en charge par ce lecteur.") }
    }

    private fun select(frame: Int) {
        val current = clip ?: return
        if (busy) {
            slider?.progress = index
            return
        }
        preview?.pause()
        preview?.visibility = View.INVISIBLE
        still?.visibility = View.VISIBLE
        index = frame
        slider?.progress = frame
        position?.text = "Image ${frame + 1} / ${current.frames} · Décodage…"
        busy = true
        bitmap = null
        controls()
        val ticket = generation
        worker.execute {
            val result = runCatching {
                retrieve(current.uri) {
                    it.getFrameAtIndex(frame) ?: error("Cette image ne peut pas être décodée sur cet appareil.")
                }
            }
            activity.runOnUiThread {
                if (ticket != generation || activity.isDestroyed) return@runOnUiThread
                busy = false
                bitmap = result.getOrNull()
                still?.setImageBitmap(bitmap)
                position?.text = "Image ${frame + 1} / ${current.frames}" +
                    if (bitmap == null) " · Image indisponible" else ""
                controls()
            }
        }
    }

    private fun controls() {
        val current = clip ?: return
        prev?.isEnabled = !busy && (index > 0 || preview?.visibility == View.VISIBLE)
        next?.isEnabled = !busy && (index < current.frames - 1 || preview?.visibility == View.VISIBLE)
        play?.isEnabled = !busy
        slider?.isEnabled = !busy
        save?.isEnabled = !busy && bitmap != null && preview?.visibility != View.VISIBLE
    }

    private fun export() {
        if (preview?.visibility == View.VISIBLE) return
        val image = bitmap ?: return
        val frame = index + 1
        val ticket = generation
        busy = true
        controls()
        worker.execute {
            val result = runCatching {
                val resolver = activity.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "DigTube-image-$frame-${System.currentTimeMillis()}.png")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/DigTube")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val output = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: error("Le dossier Images est indisponible.")
                try {
                    val written = resolver.openOutputStream(output)?.use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    check(written == true)
                    check(resolver.update(output, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null) == 1)
                } catch (failure: Exception) {
                    resolver.delete(output, null, null)
                    throw failure
                }
            }
            activity.runOnUiThread {
                if (ticket != generation || activity.isDestroyed) return@runOnUiThread
                busy = false
                controls()
                activity.notice(if (result.isSuccess) "Image enregistrée dans Pictures/DigTube." else "Impossible d’enregistrer l’image.")
            }
        }
    }

    private fun <T> retrieve(uri: Uri, block: (MediaMetadataRetriever) -> T): T {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(activity, uri)
            return block(retriever)
        } finally {
            retriever.release()
        }
    }

    fun pause() {
        val player = preview ?: return
        val current = clip ?: return
        if (player.visibility == View.VISIBLE) select(frameAtPlayhead(current, player.currentPosition))
    }

    private fun releaseViews() {
        preview?.stopPlayback()
        preview = null
        playback = null

        still = null
        bitmap = null
        position = null
        slider = null
        play = null
        prev = null
        next = null
        save = null
    }

    fun detach() {
        generation++
        busy = false
        releaseViews()
        parent = null
    }

    fun close() {
        detach()
        worker.shutdownNow()
    }
}