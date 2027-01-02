package fr.digtube

import android.content.ContentValues
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Handler
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import java.net.HttpURLConnection
import java.net.URL

private const val CAPTURE_BANNER = "digtube_capture_banner"
internal const val CAPTURE_FOLDER = 63

/** Captures d’écran des vidéos et enregistrement d’images dans la galerie du téléphone. */
internal class Captures(a: MainActivity) : Ui(a) {
    var captureFolderRefresh: (() -> Unit)? = null
    var capturePending = false

    /** Capture la zone du lecteur dans Images/DigTube. */
    fun captureShort(web: View, video: Video) {
        val controls = a.shortPlayer.shortChrome ?: return
        if (controls.alpha == 0f) return
        controls.alpha = 0f
        // Laisser le calque disparaître à l’écran avant de copier le contenu de la fenêtre.
        web.postOnAnimation {
            web.postOnAnimation capture@{
                if ((a.playback.direct?.view ?: a.playback.player) !== web || a.playback.fullscreen != null) {
                    controls.alpha = 1f
                    return@capture
                }
                captureShortFrame(web, video) { controls.alpha = 1f }
            }
        }
    }

    @OptIn(markerClass = [UnstableApi::class])
    /** [trigger] : bouton appareil photo touché, animé comme un déclencheur (flash sur la vidéo une fois l’image prise). */
    fun captureShortFrame(web: View, video: Video, trigger: View? = null, restoreControls: () -> Unit) {
        if (capturePending) {
            restoreControls()
            return
        }
        capturePending = true
        val directPlayer = a.playback.direct?.takeIf { it.view === web }
        if (directPlayer == null) {
            copyVideoFrame(web, video, trigger, restoreControls) { a.playback.player === web && web.isAttachedToWindow }
            return
        }
        val crop = directPlayer.zoom?.crop()
        val frozen = directPlayer.freezeVisible()
        fun saveFrozen() {
            if (a.isDestroyed || a.playback.direct !== directPlayer || frozen == null) {
                frozen?.bitmap?.recycle()
                capturePending = false
                restoreControls()
                if (a.playback.direct === directPlayer && !a.isDestroyed) {
                    notice("Image indisponible. Mets la vidéo en pause et réessaie.", short = true)
                }
                return
            }
            Diagnostics.count(if (frozen.useImmediately) "captureFromCache" else "captureFallback")
            saveVideoFrame(web, video, frozen.bitmap, crop, frozen.timeUs / 1000, restoreControls)
        }
        trigger?.let(CameraEffect::shutter)
        if (frozen?.useImmediately == true) {
            saveFrozen()
            return
        }
        directPlayer.whenCaptureReady(frozen != null) { revision ->
            if (revision == null || a.playback.direct !== directPlayer || a.isDestroyed) {
                saveFrozen()
            } else {
                copyVideoFrame(web, video, null, restoreControls, crop, frozen, ::saveFrozen) {
                    a.playback.direct === directPlayer && directPlayer.isCaptureCurrent(revision)
                }
            }
        }
    }

    @OptIn(markerClass = [UnstableApi::class])
    private fun copyVideoFrame(web: View, video: Video, trigger: View?, restoreControls: () -> Unit,
                               crop: FrameCrop? = null, frozen: FrozenFrame? = null,
                               fallback: (() -> Unit)? = null, stillCurrent: () -> Boolean) {
        trigger?.let(CameraEffect::shutter)
        if (web.width == 0 || web.height == 0) {
            if (frozen != null && fallback != null) return fallback()
            capturePending = false
            notice("Attends que la vidéo soit visible avant de capturer.")
            restoreControls()
            return
        }
        val position = IntArray(2)
        web.getLocationInWindow(position)
        val area = Rect(position[0], position[1], position[0] + web.width, position[1] + web.height)
        // Flux direct : l’image vit dans une SurfaceView, qu’on copie directement (la fenêtre ne la contient pas).
        val videoSurface = (web as? PlayerView)?.videoSurfaceView as? SurfaceView
        // Flux direct : capture à la définition réelle de la vidéo (pas à la taille de l’écran).
        val native = (web as? PlayerView)?.player?.videoSize?.takeIf { it.width > 0 && it.height > 0 }
        val width = native?.width ?: videoSurface?.width?.takeIf { it > 0 } ?: web.width
        val height = native?.height ?: videoSurface?.height?.takeIf { it > 0 } ?: web.height
        // La surface affichée et le tampon décodé peuvent avoir des tailles différentes.
        // On cadre le PNG sur les pixels natifs comme dans l’atelier local.
        val bitmap = try {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        } catch (_: OutOfMemoryError) {
            if (frozen != null && fallback != null) return fallback()
            capturePending = false
            restoreControls()
            notice("Mémoire insuffisante pour capturer cette image.")
            return
        }
        val handler = Handler(a.mainLooper)
        fun fail(message: String) {
            bitmap.recycle()
            if (frozen != null && fallback != null) return fallback()
            capturePending = false
            restoreControls()
            if (!a.isDestroyed && web.isAttachedToWindow) notice(message)
        }
        fun copy(attempt: Int) {
            if (a.isDestroyed || !stillCurrent()) return fail("L’image a changé avant la capture.")
            val copied = PixelCopy.OnPixelCopyFinishedListener { result ->
                val success = result == PixelCopy.SUCCESS
                val blank = success && isBlank(bitmap)
                val temporary = result == PixelCopy.ERROR_SOURCE_NO_DATA ||
                    result == PixelCopy.ERROR_TIMEOUT || result == PixelCopy.ERROR_SOURCE_INVALID
                when {
                    a.isDestroyed || !stillCurrent() -> fail("L’image a changé avant la capture.")
                    (temporary || blank) && attempt < 2 -> handler.postDelayed({ copy(attempt + 1) }, 60L * (attempt + 1))
                    !success -> fail("Image indisponible (code $result). Réessaie une fois la vidéo stabilisée.")
                    blank && (videoSurface == null || frozen != null) -> fail("Image noire. La capture du lecteur intégré est indisponible.")
                    else -> {
                        frozen?.bitmap?.recycle()
                        val time = a.playback.direct?.takeIf { it.view === web }?.position ?: a.playback.lastWebPosition
                        saveVideoFrame(web, video, bitmap, crop, frozen?.timeUs?.div(1000) ?: time?.let { (it * 1000).toLong() }, restoreControls)
                    }
                }
            }
            try {
                if (videoSurface != null) PixelCopy.request(videoSurface, bitmap, copied, handler)
                else PixelCopy.request(a.window, area, bitmap, copied, handler)
            } catch (_: IllegalArgumentException) {
                copied.onPixelCopyFinished(PixelCopy.ERROR_SOURCE_INVALID)
            } catch (_: RuntimeException) {
                fail("La capture n’est pas disponible sur cet appareil.")
            }
        }
        copy(0)
    }

    private fun saveVideoFrame(web: View, video: Video, bitmap: Bitmap, crop: FrameCrop?,
                               timeMs: Long?, restoreControls: () -> Unit) {
        restoreControls()
        CameraEffect.flash(web)
        val source = CaptureSource(System.currentTimeMillis(), (a.knownVideos.get(video.id) ?: video)
            .copy(explicitShort = a.screen == Screen.SHORT_PLAYER || video.explicitShort), timeMs)
        a.imageLoader.images.execute {
            val framed = runCatching { crop?.extract(bitmap) ?: bitmap }
            if (framed.getOrNull() !== bitmap) bitmap.recycle()
            val saved = framed.mapCatching { savePicture(it, "DigTube-${video.id}-${source.created}.png", source) }
            val preview = saved.getOrNull()?.let {
                val picture = framed.getOrThrow()
                val height = dp(56)
                runCatching {
                    Bitmap.createScaledBitmap(picture, maxOf(1, picture.width * height / picture.height), height, true)
                }.getOrNull()
            }
            framed.getOrNull()?.takeUnless { it === preview }?.recycle()
            a.runOnUiThread {
                capturePending = false
                val uri = saved.getOrNull()
                if (uri != null) library.recordCapture(a.knownVideos.get(video.id) ?: video)
                if (a.isDestroyed) preview?.recycle()
                else if (uri != null && preview != null) captureBanner(preview, uri)
                else if (uri != null) notice("Capture enregistrée.")
                else notice("Enregistrement impossible. Vérifie le dossier et l’espace disponible.")
            }
        }
    }

    fun isBlank(bitmap: Bitmap): Boolean {
        var lit = 0
        for (x in 1..12) for (y in 1..12) {
            val pixel = bitmap.getPixel(bitmap.width * x / 13, bitmap.height * y / 13)
            if (Color.red(pixel) + Color.green(pixel) + Color.blue(pixel) > 60) lit++
        }
        return lit < 6
    }

    /** Télécharge une image (ex. photo d’un post) dans Images/DigTube, dans son format d’origine. */
    /**
     * Enregistre l’image [url] dans Images/DigTube. [button] (disquette touchée) : effet au toucher, coche à la fin.
     * [source] : image affichée, qui file vers la bannière de confirmation (miniature, Voir, Partager).
     * [ink] : couleur de l’icône du bouton (pour la coche).
     */
    fun downloadImage(url: String, name: String, button: View? = null, source: ImageView? = null, ink: Int = textColor) {
        val palette = intArrayOf(accent, accentEnd, a.getColor(R.color.sparkle))
        if (button != null) SaveEffect.press(button, palette) else notice("Téléchargement…", short = true)
        val resolver = a.contentResolver
        a.imageLoader.images.execute {
            var mimeType = "image/jpeg"
            val saved = runCatching {
                val connection = URL(url).openConnection() as HttpURLConnection
                connection.connectTimeout = 8_000
                connection.readTimeout = 15_000
                try {
                    check(connection.responseCode in 200..299)
                    val mime = connection.contentType?.substringBefore(';')?.takeIf { it.startsWith("image/") } ?: "image/jpeg"
                    mimeType = mime
                    val extension = when (mime) { "image/png" -> "png"; "image/webp" -> "webp"; "image/gif" -> "gif"; else -> "jpg" }
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, "$name.$extension")
                        put(MediaStore.Images.Media.MIME_TYPE, mime)
                        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/DigTube")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                    val output = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                        ?: error("Le dossier Images est indisponible.")
                    try {
                        resolver.openOutputStream(output)!!.use { out ->
                            connection.inputStream.use { input ->
                                val buffer = ByteArray(16_384)
                                var total = 0L
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    total += count
                                    check(total < 40_000_000)
                                    out.write(buffer, 0, count)
                                }
                            }
                        }
                        resolver.update(output, ContentValues().apply {
                            put(MediaStore.Images.Media.IS_PENDING, 0)
                        }, null, null)
                    } catch (failure: Exception) {
                        resolver.delete(output, null, null)
                        throw failure
                    }
                    output
                } finally {
                    connection.disconnect()
                }
            }
            // Aperçu réduit pour la bannière, relu depuis le fichier enregistré.
            val uri = saved.getOrNull()
            val preview = uri?.let { file ->
                runCatching {
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, file)) { decoder, info, _ ->
                        val height = dp(56)
                        decoder.setTargetSize(maxOf(1, info.size.width * height / maxOf(1, info.size.height)), height)
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                }.getOrNull()
            }
            a.runOnUiThread {
                if (a.isDestroyed) return@runOnUiThread
                if (uri == null) {
                    button?.let(SaveEffect::failed)
                    notice("L’image n’a pas pu être téléchargée.")
                    return@runOnUiThread
                }
                button?.let { SaveEffect.saved(it, ink, palette) }
                if (preview == null) { notice("Image enregistrée dans Images/DigTube."); return@runOnUiThread }
                val root = button?.takeIf { it.isAttachedToWindow }?.rootView?.findViewById<FrameLayout>(android.R.id.content)
                    ?: a.findViewById(android.R.id.content) ?: return@runOnUiThread
                fun banner() = captureBanner(preview, uri, "Image enregistrée", "Images/DigTube", mimeType, root)
                // L’image affichée file vers l’emplacement de la miniature dans la bannière, puis la bannière monte.
                if (source != null && root.height > 0) {
                    val height = dp(56).toFloat()
                    val width = minOf(preview.width, dp(100)).toFloat()
                    SaveEffect.fly(source, root, dp(20).toFloat(), root.height - dp(32) - height, width, height) { banner() }
                } else banner()
            }
        }
    }

    /** Nom lisible du dossier des captures, pour les messages et les réglages. */
    fun captureFolderName(folder: String = library.captureFolder): String = when {
        folder.startsWith("tree:") -> runCatching {
            val tree = Uri.parse(folder.removePrefix("tree:"))
            DocumentsContract.getTreeDocumentId(tree).substringAfter(':').ifBlank { "Dossier choisi" }
        }.getOrDefault("Dossier choisi")
        folder.startsWith("Pictures/") -> "Images/" + folder.removePrefix("Pictures/")
        else -> folder
    }

    /**
     * Bannière en bas de l’écran après une capture : miniature de l’image, message, boutons Voir et Partager.
     * Elle disparaît seule après 5 s ou d’un glissement.
     */
    private fun captureBanner(preview: Bitmap, uri: Uri, title: String = "Capture enregistrée",
                              folder: String = captureFolderName(), mime: String = "image/png",
                              host: FrameLayout? = null) {
        val root = host ?: a.findViewById<FrameLayout>(android.R.id.content) ?: return
        root.findViewWithTag<View>(CAPTURE_BANNER)?.let(root::removeView)
        val banner = row().apply {
            tag = CAPTURE_BANNER
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(if (night) 0xF0202028.toInt() else 0xF0FFFFFF.toInt(), 18)
            elevation = dp(10).toFloat()
            setPadding(dp(8), dp(8), dp(8), dp(8))
            isClickable = true
        }
        banner.addView(ImageView(a).apply {
            setImageBitmap(preview)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(surface, 12)
            clipToOutline = true
            contentDescription = "Aperçu de l’image enregistrée"
        }, LinearLayout.LayoutParams(minOf(preview.width, dp(100)), dp(56)))
        val copy = column().apply { setPadding(dp(12), 0, dp(4), 0) }
        copy.addView(label(title, 14, textColor, true))
        copy.addView(label(folder, 12, muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE })
        banner.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        fun dismiss() {
            banner.animate().translationY(dp(120).toFloat()).alpha(0f).setDuration(200).withEndAction { root.removeView(banner) }.start()
        }
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // Boutons ronds à icône : Voir (image) et Partager.
        fun round(glyph: Glyph, description: String, action: () -> Unit) = FrameLayout(a).apply {
            background = RippleDrawable(ColorStateList.valueOf(0x33ffffff),
                GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (night) 0x33FFFFFF else 0x14000000) }, null)
            contentDescription = description
            isFocusable = true
            addView(icon(glyph, accent), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
            setOnClickListener { action() }
        }
        banner.addView(round(Glyph.IMAGE, "Voir la capture") {
            dismiss(); runCatching { a.startActivity(view) }.onFailure { notice("Aucune appli pour ouvrir l’image.") }
        }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(8) })
        banner.addView(round(Glyph.SHARE, "Partager la capture") {
            dismiss()
            val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            runCatching { a.startActivity(Intent.createChooser(send, "Partager l’image")) }
        }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(4) })
        // Glisser vers le bas pour fermer.
        var downY = 0f
        banner.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> downY = event.rawY
                MotionEvent.ACTION_MOVE -> banner.translationY = (event.rawY - downY).coerceAtLeast(0f)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    if (banner.translationY > dp(30)) dismiss() else banner.animate().translationY(0f).setDuration(150).start()
            }
            true
        }
        root.addView(banner, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(12), 0, dp(12), dp(24)) })
        banner.translationY = dp(120).toFloat()
        banner.animate().translationY(0f).setDuration(240).setInterpolator(DecelerateInterpolator()).start()
        banner.postDelayed({ if (banner.isAttachedToWindow) dismiss() }, 5000)
    }

    /**
     * Bandeau en bas d’écran : YouTube limite les lectures depuis ta connexion. La vidéo continue avec le lecteur
     * YouTube ; « Réessayer » relance le lecteur DigTube. Disparaît seul après 10 s, ou en glissant vers le bas.
     */
    fun retryBanner(message: String, retry: () -> Unit) =
        actionBanner(message, "Lecture avec le lecteur YouTube en attendant.", "Réessayer", Glyph.REFRESH, retry)

    /** Bandeau en bas d’écran avec un bouton d’action ; disparaît seul, ou en glissant vers le bas. */
    fun actionBanner(message: String, detail: String, actionLabel: String, glyph: Glyph, action: () -> Unit,
                             bottom: Int = 24, lifetime: Long = 10_000) {
        val root = a.findViewById<FrameLayout>(android.R.id.content) ?: return
        root.findViewWithTag<View>("retry-banner")?.let(root::removeView)
        val banner = row().apply {
            tag = "retry-banner"
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(if (night) 0xF0202028.toInt() else 0xF0FFFFFF.toInt(), 18)
            elevation = dp(10).toFloat()
            setPadding(dp(16), dp(10), dp(8), dp(10))
            isClickable = true
        }
        val copy = column()
        copy.addView(label(message, 14, textColor, true))
        copy.addView(label(detail, 12, muted))
        banner.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        fun dismiss() {
            banner.animate().translationY(dp(140).toFloat()).alpha(0f).setDuration(200).withEndAction { root.removeView(banner) }.start()
        }
        banner.addView(button(actionLabel, glyph = glyph) { dismiss(); action() },
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        var downY = 0f
        banner.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> downY = event.rawY
                MotionEvent.ACTION_MOVE -> banner.translationY = (event.rawY - downY).coerceAtLeast(0f)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    if (banner.translationY > dp(30)) dismiss() else banner.animate().translationY(0f).setDuration(150).start()
            }
            true
        }
        root.addView(banner, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(12), 0, dp(12), dp(bottom)) })
        banner.translationY = dp(140).toFloat()
        banner.animate().translationY(0f).setDuration(240).setInterpolator(DecelerateInterpolator()).start()
        banner.postDelayed({ if (banner.isAttachedToWindow) dismiss() }, lifetime)
    }

    /** Enregistre la capture dans le dossier choisi (Réglages › Lecture vidéo) et renvoie son adresse. */
    fun savePicture(image: Bitmap, name: String, source: CaptureSource): Uri {
        val uri = writePicture(image, name)
        runCatching { a.captures.record(uri, source) }.onFailure {
            a.runOnUiThread { notice("Image enregistrée, lien vers la vidéo indisponible.") }
        }
        return uri
    }

    private fun writePicture(image: Bitmap, name: String): Uri {
        val folder = library.captureFolder
        if (folder.startsWith("tree:")) {
            // Dossier choisi avec le sélecteur d’Android. Si l’accès a été retiré, on retombe sur Images/DigTube.
            val saved = runCatching {
                val tree = Uri.parse(folder.removePrefix("tree:"))
                val parent = DocumentsContract.buildDocumentUriUsingTree(tree,
                    DocumentsContract.getTreeDocumentId(tree))
                val file = DocumentsContract.createDocument(a.contentResolver, parent, "image/png", name)
                    ?: error("Dossier indisponible.")
                try {
                    val written = a.contentResolver.openOutputStream(file)?.use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    check(written == true)
                } catch (failure: Exception) {
                    runCatching { DocumentsContract.deleteDocument(a.contentResolver, file) }
                    throw failure
                }
                file
            }
            saved.getOrNull()?.let { return it }
            a.runOnUiThread { notice("Le dossier choisi n’est plus accessible : nouvel essai dans Images/DigTube.") }
        }
        val resolver = a.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, folder.takeUnless { it.startsWith("tree:") } ?: "Pictures/DigTube")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val output = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("Le dossier Images est indisponible.")
        try {
            val written = resolver.openOutputStream(output)?.use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            check(written == true)
            resolver.update(output, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null)
        } catch (failure: Exception) {
            resolver.delete(output, null, null)
            throw failure
        }
        return output
    }
}
