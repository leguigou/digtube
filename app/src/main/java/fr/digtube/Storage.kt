package fr.digtube

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.system.Os
import android.util.Base64
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Locale

internal enum class MediaBudget(val label: String, val mb: Int) {
    ECO("Économique", 100), BALANCED("Équilibré", 200), LARGE("Performance", 500);

    val bytes get() = mb * 1024L * 1024
    val videoBytes get() = bytes * 40 / 100
    fun cap(kind: ImageKind) = bytes * kind.percent / 100

    companion object {
        private fun preferences(context: Context) = context.getSharedPreferences("media_budget", Context.MODE_PRIVATE)
        fun current(context: Context): MediaBudget {
            val value = preferences(context).getInt("mb", BALANCED.mb)
            return entries.firstOrNull { it.mb == value } ?: BALANCED
        }
        fun choose(context: Context, budget: MediaBudget) {
            preferences(context).edit().putInt("mb", budget.mb).apply()
        }
    }
}

internal enum class ImageKind(val folder: String, val percent: Int) {
    VIDEOS("videos", 25),
    SHORTS("shorts", 15),
    AVATARS("avatars", 10),
    MEDIA("media", 10);

    companion object {
        /** Devine la famille d’après l’adresse quand l’appelant ne la précise pas. */
        fun of(url: String): ImageKind = when {
            "i.ytimg.com" in url -> VIDEOS
            else -> MEDIA
        }
    }
}

/**
 * Cache disque des images (miniatures, avatars, bannières, images de posts). Une image déjà téléchargée
 * se recharge instantanément, même hors ligne, et chaque famille se vide séparément.
 */
internal class ImageStore(context: Context) {
    private companion object {
        const val MAX_SIDE = 2048
        const val MAX_PIXELS = 4_200_000L
    }

    private val root = File(context.cacheDir, "images")
    private val app = context.applicationContext
    private val sizes = mutableMapOf<ImageKind, Long>()
    fun cap(kind: ImageKind) = MediaBudget.current(app).cap(kind)

    private fun dir(kind: ImageKind) = File(root, kind.folder).apply { mkdirs() }

    private fun name(url: String): String =
        MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }

    fun read(kind: ImageKind, url: String, edge: Int = MAX_SIDE): Bitmap? {
        val key = name(url)
        val local = File(dir(kind), key)
        val file = if (local.isFile) local else {
            val alternate = when (kind) {
                ImageKind.SHORTS -> ImageKind.VIDEOS
                ImageKind.VIDEOS -> ImageKind.SHORTS
                else -> return null
            }
            File(dir(alternate), key).takeIf { it.isFile } ?: return null
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        return BitmapFactory.decodeFile(file.path, decodeOptions(kind, bounds.outWidth, bounds.outHeight, edge))
            ?.also { file.setLastModified(System.currentTimeMillis()) }
            ?.let { fit(it, edge) }
    }

    /** Les requêtes simultanées pour la même ressource partagent la lecture et le téléchargement. */
    private val locks = Array(32) { Any() }
    private val identical = LruCache<String, File>(512)

    fun cached(kind: ImageKind, url: String, edge: Int, memory: LruCache<String, Bitmap>): Bitmap? {
        memory.get("${kind.folder}/$edge/$url")?.let { return it }
        if (kind == ImageKind.VIDEOS || kind == ImageKind.SHORTS) {
            if (edge < 768) memory.get("${kind.folder}/768/$url")?.let { return it }
            if (edge < 1280) memory.get("${kind.folder}/1280/$url")?.let { return it }
        }
        return null
    }

    fun load(kind: ImageKind, url: String, edge: Int, memory: LruCache<String, Bitmap>,
             fetch: () -> ByteArray?): Bitmap? = synchronized(locks[url.hashCode() and 31]) {
        val key = "${kind.folder}/$edge/$url"
        cached(kind, url, edge, memory)?.let { Diagnostics.count("imageMemory"); return it }
        val bitmap = read(kind, url, edge)?.also { Diagnostics.count("imageDisk") } ?: run {
            Diagnostics.count("imageMiss")
            val bytes = fetch() ?: return null
            val diskEdge = when (kind) {
                ImageKind.AVATARS -> 128
                // Fichier d’origine gardé tel quel : décoder directement à la taille demandée.
                ImageKind.MEDIA -> edge
                else -> maxOf(edge, 1280)
            }
            val decoded = decode(kind, bytes, diskEdge) ?: return null
            // Seules les miniatures sont réduites sur disque. Originaux des posts et planches conservés.
            val stored = if (kind != ImageKind.MEDIA && diskEdge < MAX_SIDE && bytes.size > 24 * 1024) {
                val buffer = ByteArrayOutputStream()
                if (decoded.compress(Bitmap.CompressFormat.WEBP_LOSSY, 88, buffer) && buffer.size() < bytes.size)
                    buffer.toByteArray() else bytes
            } else bytes
            write(kind, url, stored)
            fit(decoded, edge)
        }
        memory.put(key, bitmap)
        bitmap
    }

    /** Décode une image téléchargée en limitant sa taille (voir [decodeOptions]). */
    fun decode(kind: ImageKind, bytes: ByteArray, edge: Int = MAX_SIDE): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val image = BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            decodeOptions(kind, bounds.outWidth, bounds.outHeight, edge)) ?: return null
        return fit(image, edge)
    }

    /** Libère [image] tout de suite quand une version réduite la remplace. */
    private fun fit(image: Bitmap, edge: Int): Bitmap {
        val longest = maxOf(image.width, image.height)
        if (longest <= edge) return image
        return Bitmap.createScaledBitmap(image, maxOf(1, image.width * edge / longest),
            maxOf(1, image.height * edge / longest), true).also { if (it !== image) image.recycle() }
    }

    /**
     * Miniatures (JPEG, sans transparence) en 16 bits : deux fois moins de mémoire, différence invisible.
     * Toute image est réduite (par puissances de 2) à 2 048 px de côté et 4 Mpx au plus : une photo de post de
     * 49 Mpx occupait 195 Mo et Android refusait de la dessiner (plantage « trying to draw too large bitmap »).
     */
    fun decodeOptions(kind: ImageKind, width: Int = 0, height: Int = 0, edge: Int = MAX_SIDE) = BitmapFactory.Options().apply {
        if (kind == ImageKind.VIDEOS || kind == ImageKind.SHORTS) inPreferredConfig = Bitmap.Config.RGB_565
        var sample = 1
        if (width > 0 && height > 0) {
            while (maxOf(width, height) / sample > MAX_SIDE || (width.toLong() / sample) * (height / sample) > MAX_PIXELS) sample *= 2
        }
        while (maxOf(width, height) / sample >= 2 * edge) sample *= 2
        inSampleSize = sample
    }

    @Synchronized fun write(kind: ImageKind, url: String, bytes: ByteArray) {
        runCatching {
            val target = File(dir(kind), name(url))
            val previous = target.length()
            val temporary = File(target.path + ".tmp")
            val digest = Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes),
                Base64.NO_WRAP)
            val same = identical.get(digest)
            if (same != null && same.isFile && same != target && same.length() == bytes.size.toLong() &&
                same.readBytes().contentEquals(bytes)) {
                // Les deux chemins restent indépendants lors des évictions.
                runCatching { Os.link(same.path, temporary.path) }
                    .getOrElse { temporary.delete(); temporary.writeBytes(bytes) }
            } else {
                temporary.delete()
                temporary.writeBytes(bytes)
            }
            if (!temporary.renameTo(target)) {
                temporary.delete()
                return
            }
            identical.put(digest, target)
            val total = sizes[kind]?.let { it - previous + bytes.size } ?: usage(kind).first
            sizes[kind] = total
            if (total > cap(kind)) trim(kind)
        }
    }

    /** Supprime les images les moins récemment vues au-delà de la limite de la famille. */
    @Synchronized
    fun trim(kind: ImageKind) { prune(kind, System.currentTimeMillis(), false) }

    @Synchronized
    fun prune(kind: ImageKind, now: Long, maintenance: Boolean): Long {
        // Date et taille lues UNE fois avant le tri : un autre fil peut toucher un fichier (setLastModified à la
        // relecture) pendant le tri, ce qui le rendait incohérent (« Comparison method violates its general contract »).
        val files = dir(kind).listFiles().orEmpty().filter(File::isFile)
            .map { Triple(it, it.lastModified(), it.length()) }
            .sortedByDescending { it.second }
        var total = 0L
        val before = files.sumOf { it.third }
        val limit = cap(kind)
        val target = if (before > limit) limit * 95 / 100 else limit
        files.forEach { (file, modified, length) ->
            total += length
            val stale = maintenance && CacheCleanup.staleImage(kind, file.extension == "tmp", modified, now)
            if ((stale || total > target) && file.delete()) total -= length
        }
        sizes[kind] = total
        return before - total
    }

    fun usage(kind: ImageKind): Pair<Long, Int> {
        val files = dir(kind).listFiles().orEmpty().filter(File::isFile)
        return files.sumOf(File::length) to files.size
    }

    @Synchronized fun clear(kind: ImageKind) {
        sizes.remove(kind)
        dir(kind).listFiles().orEmpty().forEach { it.deleteRecursively() }
    }
}

/** Outils de mesure de l’espace occupé. */
internal object Space {
    fun size(file: File?): Long = when {
        file == null || !file.exists() -> 0L
        file.isFile -> file.length()
        else -> file.listFiles().orEmpty().sumOf(::size)
    }

    fun label(bytes: Long): String = when {
        bytes < 1024 -> "$bytes o"
        bytes < 1024L * 1024 -> "%.0f Ko".format(Locale.FRENCH, bytes / 1024.0)
        bytes < 1024L * 1024 * 1024 -> "%.1f Mo".format(Locale.FRENCH, bytes / 1024.0 / 1024.0)
        else -> "%.2f Go".format(Locale.FRENCH, bytes / 1024.0 / 1024.0 / 1024.0)
    }
}
