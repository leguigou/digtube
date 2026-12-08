package fr.digtube

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.security.MessageDigest

/** Familles d’images gardées sur le téléphone, chacune dans son dossier et avec sa propre limite. */
internal enum class ImageKind(val folder: String, val cap: Long) {
    VIDEOS("videos", 80L * 1024 * 1024),
    SHORTS("shorts", 50L * 1024 * 1024),
    AVATARS("avatars", 20L * 1024 * 1024),
    MEDIA("media", 40L * 1024 * 1024);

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
    private var writes = 0

    private fun dir(kind: ImageKind) = File(root, kind.folder).apply { mkdirs() }

    private fun name(url: String): String =
        MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }

    fun read(kind: ImageKind, url: String): Bitmap? {
        val file = File(dir(kind), name(url))
        if (!file.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        return BitmapFactory.decodeFile(file.path, decodeOptions(kind, bounds.outWidth, bounds.outHeight))
            ?.also { file.setLastModified(System.currentTimeMillis()) }
            ?: run { file.delete(); null }
    }

    /** Décode une image téléchargée en limitant sa taille (voir [decodeOptions]). */
    fun decode(kind: ImageKind, bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOptions(kind, bounds.outWidth, bounds.outHeight))
    }

    /**
     * Miniatures (JPEG, sans transparence) en 16 bits : deux fois moins de mémoire, différence invisible.
     * Toute image est réduite (par puissances de 2) à 2 048 px de côté et 4 Mpx au plus : une photo de post de
     * 49 Mpx occupait 195 Mo et Android refusait de la dessiner (plantage « trying to draw too large bitmap »).
     */
    fun decodeOptions(kind: ImageKind, width: Int = 0, height: Int = 0) = BitmapFactory.Options().apply {
        if (kind == ImageKind.VIDEOS || kind == ImageKind.SHORTS) inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
        var sample = 1
        if (width > 0 && height > 0) {
            while (maxOf(width, height) / sample > MAX_SIDE || (width.toLong() / sample) * (height / sample) > MAX_PIXELS) sample *= 2
        }
        inSampleSize = sample
    }

    fun write(kind: ImageKind, url: String, bytes: ByteArray) {
        runCatching {
            val target = File(dir(kind), name(url))
            val temporary = File(target.path + ".tmp")
            temporary.writeBytes(bytes)
            temporary.renameTo(target)
        }
        if (++writes % 25 == 0) trim(kind)
    }

    /** Supprime les images les moins récemment vues au-delà de la limite de la famille. */
    @Synchronized
    fun trim(kind: ImageKind) {
        // Date et taille lues UNE fois avant le tri : un autre fil peut toucher un fichier (setLastModified à la
        // relecture) pendant le tri, ce qui le rendait incohérent (« Comparison method violates its general contract »).
        val files = dir(kind).listFiles().orEmpty().filter(File::isFile)
            .map { Triple(it, it.lastModified(), it.length()) }
            .sortedByDescending { it.second }
        var total = 0L
        files.forEach { (file, _, length) ->
            total += length
            if (total > kind.cap) file.delete()
        }
    }

    fun usage(kind: ImageKind): Pair<Long, Int> {
        val files = dir(kind).listFiles().orEmpty().filter(File::isFile)
        return files.sumOf(File::length) to files.size
    }

    fun clear(kind: ImageKind) {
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
        bytes < 1024L * 1024 -> "%.0f Ko".format(java.util.Locale.FRENCH, bytes / 1024.0)
        bytes < 1024L * 1024 * 1024 -> "%.1f Mo".format(java.util.Locale.FRENCH, bytes / 1024.0 / 1024.0)
        else -> "%.2f Go".format(java.util.Locale.FRENCH, bytes / 1024.0 / 1024.0 / 1024.0)
    }
}
