package fr.digtube

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.LruCache
import android.view.View
import android.widget.ImageView
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

// Le rappel éventuel appartient à la vue. Il peut référencer la carte qui la contient.
// [carousel] : image d’un carrousel de post, avec sa propre définition et une fenêtre horizontale plus étroite.
private class FeedThumbnail(context: Context, val carousel: Boolean = false, val edge: Int = 0) : ImageView(context) {
    var deferred: (() -> Unit)? = null
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (deferred != null) (context as? MainActivity)?.imageLoader?.trimImages()
    }
}

/** Chargement des images : mémoire, disque puis réseau. Seules les images proches de l’écran gardent leur bitmap. */
internal class ImageLoader(a: MainActivity) : Ui(a) {
    val images = Executors.newFixedThreadPool(3)
    // Le cache disque prend le relais au-delà du budget bitmap.
    val thumbnails = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 8).coerceIn(16L * 1024 * 1024, 56L * 1024 * 1024).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    /** Dernière adresse de miniature affichée pour chaque vidéo. */
    // Une URL signée peut expirer. Pendant cinq minutes, utiliser le repli déjà en cache.
    private val missingThumbs = LruCache<String, Long>(128)
    private val lastThumbs = LruCache<String, String>(400)
    val imageStore by lazy { ImageStore(a) }

    /** Un verrou par planche d’aperçu : deux chapitres de la même planche ne la téléchargent pas deux fois. */
    private val frameSheets = ConcurrentHashMap<String, Any>()

    // ---------- Fenêtre d’images : seules les images proches de l’écran gardent leur bitmap

    /** Toutes les images chargées (références faibles) avec leur adresse, pour pouvoir les vider puis les recharger. */
    private val imageWindow = WeakHashMap<ImageView, Pair<String, ImageKind>>()
    private val releasedImages = WeakHashMap<ImageView, Boolean>()
    private var trimScheduled = false

    fun thumbnail(video: Video, onBitmap: ((Bitmap) -> Unit)? = null): ImageView {
        val url = video.thumbnail.takeIf { it.startsWith("https://") }
            ?: "https://i.ytimg.com/vi/${video.id}/hqdefault.jpg"
        val image = FeedThumbnail(a).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        // L’adresse de la miniature d’une même vidéo peut changer d’une source à l’autre (flux public, API, page
        // YouTube) : l’image déjà affichée pour cette vidéo sert de remplaçant, la nouvelle la remplace sans fondu.
        lastThumbs.get(video.id)?.let(thumbnails::get)?.let(image::setImageBitmap)
        // Les miniatures de Shorts fournies par YouTube sont des adresses signées qui expirent (fil gardé d’un
        // lancement à l’autre) : si elle ne répond plus, la miniature standard de la vidéo prend le relais.
        val fallback = "https://i.ytimg.com/vi/${video.id}/hqdefault.jpg".takeIf { it != url && YouTubeLinks.isVideoId(video.id) }
        val kind = if (video.explicitShort) ImageKind.SHORTS else ImageKind.VIDEOS
        fun request() {
            lastThumbs.put(video.id, "${kind.folder}/${imageEdge(kind, image)}/$url")
            loadImage(url, image, kind, onBitmap, fallback)
        }
        if (a.screen == Screen.HOME || a.screen == Screen.SHORTS || a.screen == Screen.HISTORY) {
            deferImage(image, url, kind, ::request)
        } else request()
        return image
    }

    /** Charge l’image seulement quand elle approche de l’écran ; [updateImageWindow] la libère ensuite. */
    private fun deferImage(image: FeedThumbnail, url: String, kind: ImageKind, request: () -> Unit) {
        imageWindow[image] = url to kind
        image.deferred = request
        image.post {
            if (image.isAttachedToWindow) {
                if (image.height > 0) updateImageWindow(image, url to kind, IntArray(2))
                else trimImages()
            }
        }
    }

    /**
     * Image d’un carrousel de post. Une page de posts en contient des dizaines : seules celles proches de l’écran
     * sont en mémoire, à la taille de la carte ([fullscreen] : pleine définition, sur l’image de la carte en attendant).
     */
    fun postImage(url: String, fullscreen: Boolean): ImageView {
        val image = FeedThumbnail(a, carousel = true, edge = if (fullscreen) 2048 else POST_IMAGE_EDGE).apply {
            scaleType = if (fullscreen) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        if (!url.startsWith("https://")) return image
        val kind = ImageKind.of(url)
        if (fullscreen) imageStore.cached(kind, url, POST_IMAGE_EDGE, thumbnails)?.let(image::setImageBitmap)
        deferImage(image, url, kind) { loadImage(url, image, kind) }
        return image
    }

    fun image(url: String, kind: ImageKind = ImageKind.of(url), onBitmap: ((Bitmap) -> Unit)? = null): ImageView {
        val image = ImageView(a).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        loadImage(url, image, kind, onBitmap)
        return image
    }

    /**
     * Image d’une planche d’aperçu (chapitres). La planche est gardée dans le cache disque des miniatures, puis
     * découpée ; seule l’image découpée reste en mémoire vive. Si la planche manque, [fallback] est affichée.
     */
    fun frameImage(frame: ChapterFrame, fallback: String?): ImageView {
        val image = ImageView(a).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val key = "${frame.url}#${frame.left},${frame.top}"
        thumbnails.get(key)?.let { image.setImageBitmap(it); return image }
        images.execute {
            if (frameSheets.size > 200) frameSheets.clear()
            val sheet = synchronized(frameSheets.getOrPut(frame.url) { Any() }) {
                imageStore.read(ImageKind.VIDEOS, frame.url) ?: runCatching { connect(frame.url) { it.readBytes() } }
                    .getOrNull()?.let { bytes ->
                        imageStore.decode(ImageKind.VIDEOS, bytes)?.also { imageStore.write(ImageKind.VIDEOS, frame.url, bytes) }
                    }
            }
            val cut = sheet?.takeIf { frame.left + frame.width <= it.width && frame.top + frame.height <= it.height }
                ?.let { runCatching { Bitmap.createBitmap(it, frame.left, frame.top, frame.width, frame.height) }.getOrNull() }
            if (cut != null) thumbnails.put(key, cut)
            a.runOnUiThread {
                if (a.isDestroyed) return@runOnUiThread
                if (cut == null) {
                    fallback?.takeIf { it.isNotBlank() }?.let { loadImage(it, image) }
                    return@runOnUiThread
                }
                image.setImageBitmap(cut)
                image.alpha = 0f
                image.animate().alpha(1f).setDuration(180).start()
            }
        }
        return image
    }

    /** [onBitmap] : appelé sur le fil principal une fois l’image affichée (analyse du format, par exemple). */
    private fun imageEdge(kind: ImageKind, image: ImageView): Int = (image as? FeedThumbnail)?.edge?.takeIf { it > 0 } ?: when (kind) {
        ImageKind.AVATARS -> 128
        ImageKind.MEDIA -> 2048
        else -> {
            val target = maxOf(image.width, image.height).takeIf { it > 0 } ?: a.resources.displayMetrics.widthPixels
            when {
                target <= 480 -> 480
                target <= 768 -> 768
                else -> 1280
            }
        }
    }

    fun loadImage(url: String, image: ImageView, kind: ImageKind = ImageKind.of(url),
                           onBitmap: ((Bitmap) -> Unit)? = null, fallback: String? = null) {
        if (!url.startsWith("https://")) return
        if (fallback != null && missingThumbs.get(url)?.let { SystemClock.elapsedRealtime() < it } == true) {
            loadImage(fallback, image, kind, onBitmap)
            return
        }
        imageWindow[image] = url to kind
        if (image is FeedThumbnail) image.deferred = null
        releasedImages.remove(image)
        val edge = imageEdge(kind, image)
        val existing = imageStore.cached(kind, url, edge, thumbnails)
        if (existing != null) {
            Diagnostics.count("imageMemory")
            image.setImageBitmap(existing)
            onBitmap?.invoke(existing)
            return
        }
        images.execute {
            val bitmap = imageStore.load(kind, url, edge, thumbnails) {
                runCatching { connect(url) { it.readBytes() } }.onFailure { error ->
                    if (fallback != null && error is GoogleHttpFailure && error.status in setOf(403, 404, 410)) {
                        missingThumbs.put(url, SystemClock.elapsedRealtime() + 300_000)
                    }
                }.getOrNull()
            }
            if (bitmap == null && fallback != null) {
                a.runOnUiThread {
                    // L’image a pu être réutilisée pour une autre adresse entre-temps.
                    if (!a.isDestroyed && imageWindow[image]?.first == url) loadImage(fallback, image, kind, onBitmap)
                }
                return@execute
            }
            bitmap?.let { bitmap ->
                a.runOnUiThread {
                    if (!a.isDestroyed && imageWindow[image]?.first == url) {
                        if (image is FeedThumbnail && !image.isAttachedToWindow) {
                            image.deferred = { loadImage(url, image, kind, onBitmap, fallback) }
                            return@runOnUiThread
                        }
                        // Post déjà dépassé pendant le téléchargement : ne pas garder son image.
                        if (image is FeedThumbnail && image.carousel && imageRange(image, IntArray(2)) == ImageRange.FAR) {
                            releasedImages[image] = true
                            return@runOnUiThread
                        }
                        // Fondu seulement si la case était vide : une image qui en remplace une autre ne clignote pas.
                        val replacing = image.drawable != null
                        image.setImageBitmap(bitmap)
                        if (!replacing) {
                            image.alpha = 0f
                            image.animate().alpha(1f).setDuration(180).start()
                        }
                        onBitmap?.invoke(bitmap)
                    }
                }
            }
        }
    }

    /** Regroupe les événements de défilement, y compris le dernier avant l’arrêt. */
    fun trimImages() {
        if (trimScheduled) return
        trimScheduled = true
        a.window.decorView.postDelayed({
            trimScheduled = false
            if (a.isDestroyed) return@postDelayed
            val position = IntArray(2)
            imageWindow.entries.toList().forEach { (image, source) ->
                if (image.isAttachedToWindow) updateImageWindow(image, source, position)
            }
        }, 64L)
    }

    private fun updateImageWindow(image: ImageView, source: Pair<String, ImageKind>, position: IntArray) {
        if (image.height == 0) return
        val range = imageRange(image, position)
        if (range == ImageRange.NEAR) {
            val request = (image as? FeedThumbnail)?.deferred
            if (request != null) request()
            else if (releasedImages.remove(image) == true) loadImage(source.first, image, source.second)
        } else if (range == ImageRange.FAR && image.drawable != null) {
            image.animate().cancel()
            image.setImageDrawable(null)
            image.alpha = 1f
            releasedImages[image] = true
        }
    }

    fun imageRange(image: ImageView, position: IntArray): ImageRange {
        image.getLocationOnScreen(position)
        val metrics = a.resources.displayMetrics
        return imageRange(
            vertical = offscreen(position[1], image.height, metrics.heightPixels),
            horizontal = if (image is FeedThumbnail) offscreen(position[0], image.width, metrics.widthPixels) else 0,
            height = metrics.heightPixels, width = metrics.widthPixels, carousel = image is FeedThumbnail && image.carousel)
    }
}
