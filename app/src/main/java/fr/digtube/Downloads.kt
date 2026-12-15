package fr.digtube

import android.app.Dialog
import android.content.ContentValues
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaMuxer
import android.net.Uri
import android.provider.MediaStore
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.Stream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.VideoStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Téléchargement d’une vidéo (choix de la définition) ou du son seul, dans Films/DigTube ou Musique/DigTube.
 * Les flux viennent de NewPipeExtractor ; YouTube fournit l’image et le son séparément au-delà de 360p :
 * ils sont téléchargés puis assemblés sur le téléphone (MediaMuxer), sans réencodage.
 */
internal class Downloads(private val a: MainActivity) {

    /** Un choix proposé : image (+ son à assembler), ou flux déjà combiné, ou son seul. */
    private class Choice(
        val label: String,
        val detail: String,
        val video: Stream?,
        val audio: AudioStream?,
        val audioOnly: Boolean,
        val webm: Boolean,
        val bytes: Long
    )

    private var running: Thread? = null

    fun open(video: Video) {
        if (running?.isAlive == true) { a.notice("Un téléchargement est déjà en cours."); return }
        val dialog = Dialog(a)
        val shell = a.column().apply { setPadding(a.dp(8), 0, a.dp(8), a.dp(12)) }
        val sheet = a.column().apply {
            background = a.rounded(a.card, 24)
            setPadding(a.dp(18), a.dp(16), a.dp(18), a.dp(16))
            elevation = a.dp(6).toFloat()
        }
        shell.addView(sheet)

        // En-tête : miniature, titre, chaîne et durée, fermer.
        val head = a.row().apply { gravity = Gravity.TOP }
        head.addView(FrameLayout(a).apply {
            background = a.rounded(a.surface, 12)
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            addView(a.thumbnail(video), FrameLayout.LayoutParams(-1, -1))
        }, LinearLayout.LayoutParams(a.dp(112), a.dp(63)))
        val copy = a.column().apply { setPadding(a.dp(12), 0, a.dp(4), 0) }
        copy.addView(a.label(video.label, 16, a.textColor, true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
        val meta = a.label(listOfNotNull(video.channel.ifBlank { null }, video.seconds?.takeIf { it > 0 }?.let(::clock)).joinToString(" · "), 12, a.muted)
        copy.addView(meta)
        head.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(a.iconButton(Glyph.CLOSE, "Fermer", a.muted) { dialog.dismiss() })
        sheet.addView(head)

        sheet.addView(a.label("Télécharger", 18, a.textColor, true).apply { setPadding(0, a.dp(14), 0, a.dp(6)) })
        val options = a.column()
        sheet.addView(options)
        val status = a.label("Recherche des formats disponibles…", 13, a.muted).apply { setPadding(0, a.dp(8), 0, a.dp(4)) }
        sheet.addView(status)
        val progress = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            isIndeterminate = true
            progressTintList = android.content.res.ColorStateList.valueOf(0xFFFF0033.toInt())
            indeterminateTintList = android.content.res.ColorStateList.valueOf(a.accent)
            visibility = View.VISIBLE
        }
        sheet.addView(progress, LinearLayout.LayoutParams(-1, a.dp(8)).apply { topMargin = a.dp(4) })
        val actions = a.row().apply { gravity = Gravity.END; setPadding(0, a.dp(12), 0, 0) }
        sheet.addView(actions)
        sheet.addView(a.label("Pour un usage personnel uniquement. Le téléchargement est contraire aux conditions de YouTube " +
            "(hors YouTube Premium) et les vidéos restent protégées par le droit d’auteur.", 12, a.muted).apply { setPadding(0, a.dp(12), 0, 0) })

        dialog.setContentView(shell)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(-1, -2)
            setGravity(Gravity.BOTTOM)
        }
        a.sheetMotion(dialog, shell)
        dialog.show()

        Thread {
            val info = runCatching { Extraction.stream(video.id) }
            a.runOnUiThread {
                if (a.isDestroyed) return@runOnUiThread
                progress.isIndeterminate = false
                progress.visibility = View.GONE
                info.onFailure { status.text = if (YouTubeGuard.isBotCheck(it)) YouTubeGuard.MESSAGE
                    else "YouTube n’a pas fourni les flux de cette vidéo (${it.javaClass.simpleName})." }
                info.onSuccess { stream ->
                    val choices = choices(stream)
                    if (choices.isEmpty()) { status.text = "Aucun format téléchargeable pour cette vidéo."; return@onSuccess }
                    status.text = "Choisis un format."
                    var selected = choices.first()
                    val rows = ArrayList<Pair<Choice, View>>()
                    fun paint() = rows.forEach { (choice, row) ->
                        row.background = a.rounded(if (choice === selected) a.accentSurface else a.surface, 12)
                    }
                    choices.forEach { choice ->
                        val row = a.row().apply {
                            setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10))
                            isFocusable = true
                            setOnClickListener { selected = choice; paint() }
                        }
                        row.addView(a.icon(if (choice.audioOnly) Glyph.SOUND else Glyph.PLAY, a.accent), LinearLayout.LayoutParams(a.dp(20), a.dp(20)))
                        row.addView(a.label(choice.label, 16, a.textColor, true).apply { setPadding(a.dp(12), 0, 0, 0) },
                            LinearLayout.LayoutParams(0, -2, 1f))
                        row.addView(a.label(choice.detail, 13, a.muted))
                        options.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(6) })
                        rows += choice to row
                    }
                    paint()
                    val cancel = AtomicBoolean(false)
                    lateinit var start: TextView
                    start = a.button("Télécharger", true, Glyph.DOWNLOAD) {
                        if (running?.isAlive == true) {
                            // Le même bouton sert à annuler pendant le téléchargement.
                            cancel.set(true); return@button
                        }
                        options.isEnabled = false
                        rows.forEach { (choice, row) -> row.isEnabled = false; row.alpha = if (choice === selected) 1f else .4f }
                        progress.visibility = View.VISIBLE
                        progress.progress = 0
                        start.text = "Annuler"
                        cancel.set(false)
                        download(video, selected, cancel, onProgress = { done, total, speed ->
                            if (total > 0) progress.progress = (done * 1000 / total).toInt()
                            status.text = "${size(done)}${if (total > 0) " / ${size(total)}" else ""} · ${size(speed)}/s"
                        }, onStep = { text -> status.text = text; progress.isIndeterminate = true }) { result ->
                            progress.isIndeterminate = false
                            start.text = "Télécharger"
                            rows.forEach { (_, row) -> row.isEnabled = true; row.alpha = 1f }
                            result.onSuccess { (uri, place) ->
                                progress.progress = 1000
                                status.text = "Enregistré dans $place."
                                a.notice("Téléchargé dans $place.", short = true)
                                actions.removeAllViews()
                                actions.addView(a.button("Ouvrir", false, Glyph.PLAY) {
                                    runCatching {
                                        a.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                                            setDataAndType(uri, a.contentResolver.getType(uri))
                                            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        })
                                    }.onFailure { a.notice("Aucune application ne peut ouvrir ce fichier.") }
                                })
                                actions.addView(start, LinearLayout.LayoutParams(-2, -2).apply { marginStart = a.dp(8) })
                            }.onFailure { failure ->
                                progress.visibility = View.GONE
                                status.text = if (failure is InterruptedException) "Téléchargement annulé."
                                    else "Échec du téléchargement : ${failure.message ?: failure.javaClass.simpleName}"
                            }
                        }
                    }
                    actions.addView(start)
                }
            }
        }.start()
    }

    /** Formats proposés : une ligne par définition (MP4 en priorité, WebM au-delà), puis un flux combiné, puis le son seul. */
    private fun choices(info: StreamInfo): List<Choice> {
        val seconds = info.duration.coerceAtLeast(0)
        fun bytes(stream: Stream?, bitrate: Int): Long {
            val known = (stream as? VideoStream)?.itagItem?.contentLength ?: (stream as? AudioStream)?.itagItem?.contentLength ?: -1L
            return if (known > 0) known else bitrate.toLong().coerceAtLeast(0) * seconds / 8
        }
        val audios = info.audioStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .filter { it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL }
        val m4a = audios.filter { it.format == MediaFormat.M4A }.maxByOrNull { it.averageBitrate }
        val opus = audios.filter { it.format == MediaFormat.WEBMA_OPUS || it.format == MediaFormat.WEBMA }.maxByOrNull { it.averageBitrate }
        fun side(stream: VideoStream) = if (stream.width > 0) minOf(stream.width, stream.height) else stream.height
        val result = ArrayList<Choice>()
        info.videoOnlyStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.height > 0 }
            .filter { (it.format == MediaFormat.MPEG_4 && m4a != null) || (it.format == MediaFormat.WEBM && opus != null) }
            .groupBy(::side)
            .toSortedMap(compareByDescending { it })
            .forEach { (height, streams) ->
                val best = streams.sortedWith(compareByDescending<VideoStream> { it.format == MediaFormat.MPEG_4 }.thenByDescending { it.fps }).first()
                val webm = best.format == MediaFormat.WEBM
                val audio = if (webm) opus else m4a
                val total = bytes(best, best.bitrate) + bytes(audio, audio?.averageBitrate?.times(1000) ?: 0)
                val fps = if (best.fps > 30) " ${best.fps} i/s" else ""
                result += Choice("${if (height >= 2160) "4K" else "${height}p"}$fps", "${if (webm) "WebM" else "MP4"} · ~${size(total)}",
                    best, audio, false, webm, total)
            }
        if (result.isEmpty()) info.videoStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.format == MediaFormat.MPEG_4 }
            .maxByOrNull { it.height }?.let { muxed ->
                result += Choice("${muxed.height}p", "MP4 · ~${size(bytes(muxed, muxed.bitrate))}", muxed, null, false, false, bytes(muxed, muxed.bitrate))
            }
        (m4a ?: opus)?.let { audio ->
            val total = bytes(audio, audio.averageBitrate * 1000)
            result += Choice("Audio seul", "${if (audio.format == MediaFormat.M4A) "M4A" else "WebM"} · ${audio.averageBitrate} kb/s · ~${size(total)}",
                null, audio, true, audio.format != MediaFormat.M4A, total)
        }
        return result
    }

    private fun download(video: Video, choice: Choice, cancel: AtomicBoolean,
                         onProgress: (Long, Long, Long) -> Unit, onStep: (String) -> Unit,
                         done: (Result<Pair<Uri, String>>) -> Unit) {
        running = Thread {
            val temporary = ArrayList<File>()
            val outcome = runCatching {
                val parts = listOfNotNull(choice.video, choice.audio)
                val sizes = parts.map { stream -> length(stream.content).takeIf { it > 0 } ?: 0L }.toMutableList()
                val total = sizes.sum().takeIf { it > 0 } ?: choice.bytes
                var before = 0L
                var lastUi = 0L
                var windowStart = System.currentTimeMillis()
                var windowBytes = 0L
                var speed = 0L
                val files = parts.mapIndexed { index, stream ->
                    val file = File.createTempFile("digtube-$index-", ".part", a.cacheDir).also(temporary::add)
                    fetch(stream.content, file, cancel) { got ->
                        val now = System.currentTimeMillis()
                        windowBytes += got
                        if (now - windowStart >= 1000) { speed = windowBytes * 1000 / (now - windowStart); windowStart = now; windowBytes = 0 }
                        before += got
                        if (now - lastUi >= 200) {
                            lastUi = now
                            val done = before
                            a.runOnUiThread { onProgress(done, total, speed) }
                        }
                    }
                    file
                }
                if (cancel.get()) throw InterruptedException()
                val title = video.title.ifBlank { video.id }.replace(Regex("[\\\\/:*?\"<>|]"), " ").trim().take(80)
                if (choice.audioOnly) {
                    val extension = if (choice.webm) "webm" else "m4a"
                    val uri = store("$title.$extension", if (choice.webm) "audio/webm" else "audio/mp4", audio = true)
                    a.contentResolver.openOutputStream(uri)!!.use { out -> files[0].inputStream().use { it.copyTo(out) } }
                    publish(uri)
                    uri to "Musique/DigTube"
                } else if (files.size == 1) {
                    val uri = store("$title.mp4", "video/mp4", audio = false)
                    a.contentResolver.openOutputStream(uri)!!.use { out -> files[0].inputStream().use { it.copyTo(out) } }
                    publish(uri)
                    uri to "Films/DigTube"
                } else {
                    a.runOnUiThread { onStep("Assemblage de l’image et du son…") }
                    val extension = if (choice.webm) "webm" else "mp4"
                    val uri = store("$title.$extension", if (choice.webm) "video/webm" else "video/mp4", audio = false)
                    runCatching {
                        a.contentResolver.openFileDescriptor(uri, "rw")!!.use { descriptor ->
                            mux(files, descriptor.fileDescriptor, if (choice.webm) MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
                                else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                        }
                    }.onFailure { a.contentResolver.delete(uri, null, null); throw it }
                    publish(uri)
                    uri to "Films/DigTube"
                }
            }
            temporary.forEach { it.delete() }
            a.runOnUiThread { if (!a.isDestroyed) done(outcome) }
        }.also { it.start() }
    }

    private fun agent(url: String) = if (YoutubeParsingHelper.isVisionOsStreamingUrl(url)) YoutubeParsingHelper.getVisionOsUserAgent(null)
        else "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"

    private fun open(url: String, range: String?): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000
        readTimeout = 30_000
        setRequestProperty("User-Agent", agent(url))
        if (range != null) setRequestProperty("Range", range)
    }

    /** Taille du flux (en-tête Content-Range d’une requête d’un octet). */
    private fun length(url: String): Long = runCatching {
        val connection = open(url, "bytes=0-0")
        try {
            connection.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: connection.contentLengthLong
        } finally { connection.disconnect() }
    }.getOrDefault(-1L)

    /** Téléchargement par morceaux de 4 Mo (YouTube ralentit fortement les requêtes d’un seul tenant). */
    private fun fetch(url: String, file: File, cancel: AtomicBoolean, progress: (Long) -> Unit) {
        val chunk = 4L * 1024 * 1024
        var offset = 0L
        file.outputStream().use { out ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                if (cancel.get()) throw InterruptedException()
                val connection = open(url, "bytes=$offset-${offset + chunk - 1}")
                var read = 0L
                try {
                    val code = Diagnostics.response(connection)
                    if (code == 416) break
                    if (code !in 200..299) error("HTTP $code")
                    connection.inputStream.use { input ->
                        while (true) {
                            if (cancel.get()) throw InterruptedException()
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            read += n
                            progress(n.toLong())
                        }
                    }
                    val total = connection.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull()
                    offset += read
                    // Réponse complète (200) ou dernier morceau : fini.
                    if (code == 200 || read < chunk || (total != null && offset >= total)) break
                } finally { connection.disconnect() }
            }
        }
    }

    /** Assemble image et son sans réencodage, en entrelaçant les échantillons par horodatage. */
    private fun mux(files: List<File>, target: java.io.FileDescriptor, format: Int) {
        val muxer = MediaMuxer(target, format)
        val extractors = files.map { file -> MediaExtractor().apply { setDataSource(file.path); selectTrack(0) } }
        try {
            val tracks = extractors.map { muxer.addTrack(it.getTrackFormat(0)) }
            muxer.start()
            val buffer = ByteBuffer.allocateDirect(4 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            val finished = BooleanArray(extractors.size)
            while (!finished.all { it }) {
                // Échantillon le plus ancien parmi les pistes restantes.
                val index = extractors.indices.filter { !finished[it] }.minByOrNull { extractors[it].sampleTime } ?: break
                val extractor = extractors[index]
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) { finished[index] = true; continue }
                info.set(0, size, extractor.sampleTime,
                    if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                muxer.writeSampleData(tracks[index], buffer, info)
                if (!extractor.advance()) finished[index] = true
            }
            muxer.stop()
        } finally {
            extractors.forEach { it.release() }
            runCatching { muxer.release() }
        }
    }

    /** Fichier en attente dans Films/DigTube ou Musique/DigTube (pas de permission nécessaire). */
    private fun store(name: String, mime: String, audio: Boolean): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, if (audio) "Music/DigTube" else "Movies/DigTube")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = if (audio) MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        return a.contentResolver.insert(collection, values) ?: error("Stockage du téléphone indisponible.")
    }

    private fun publish(uri: Uri) {
        a.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    }

    private fun size(bytes: Long): String = when {
        bytes >= 1024L * 1024 * 1024 -> "%.1f Go".format(java.util.Locale.FRENCH, bytes / 1024.0 / 1024 / 1024)
        bytes >= 1024L * 1024 -> "%.1f Mo".format(java.util.Locale.FRENCH, bytes / 1024.0 / 1024)
        else -> "${bytes / 1024} ko"
    }

    private fun clock(seconds: Long): String {
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }
}
