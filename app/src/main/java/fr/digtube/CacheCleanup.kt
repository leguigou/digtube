package fr.digtube

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Ménage automatique des caches, une fois par jour au plus, en arrière-plan après le démarrage :
 * - APK de mise à jour déjà installés ou téléchargements de mise à jour interrompus ;
 * - téléchargements de vidéos interrompus (fichiers « .part » de plus de 24 h) ;
 * - posts des chaînes gardés depuis plus de 7 jours ;
 * - images au-delà de la limite de leur famille (miniatures, Shorts, avatars, images de posts).
 * Les morceaux de vidéos ont leur propre limite (40 % du budget, les plus anciens partent d’abord).
 */
internal object CacheCleanup {
    private const val DAY = 24 * 60 * 60_000L
    const val POSTS_MAX_AGE = 7 * DAY
    const val PARTIAL_MAX_AGE = DAY

    /** Fichiers de [directory] modifiés il y a plus de [maxAgeMs] (dates lues une seule fois). */
    fun expired(directory: File, now: Long, maxAgeMs: Long): List<File> =
        directory.listFiles().orEmpty().filter { it.isFile }
            .map { it to it.lastModified() }
            .filter { (_, modified) -> modified in 1..(now - maxAgeMs) }
            .map { it.first }

    fun staleImage(kind: ImageKind, temporary: Boolean, modified: Long, now: Long): Boolean {
        val lifetime = when {
            temporary -> DAY
            kind == ImageKind.AVATARS -> 60 * DAY
            kind == ImageKind.MEDIA -> 14 * DAY
            else -> 30 * DAY
        }
        return modified > 0 && now - modified >= lifetime
    }

    fun due(lastRun: Long, now: Long) = now - lastRun !in 0 until DAY

    /** Rend le nombre d’octets libérés. À appeler hors du fil principal. */
    fun run(context: Context, updates: AppUpdates?, posts: ChannelPostsCache, images: ImageStore): Long {
        val preferences = context.getSharedPreferences("cache_cleanup", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!due(preferences.getLong("at", 0), now)) return 0
        preferences.edit().putLong("at", now).apply()
        var freed = 0L
        freed += runCatching { updates?.cleanUp() ?: 0 }.getOrDefault(0)
        expired(context.cacheDir, now, PARTIAL_MAX_AGE).filter { it.name.endsWith(".part") }.forEach { file ->
            val length = file.length()
            if (file.delete()) freed += length
        }
        freed += runCatching { posts.prune(POSTS_MAX_AGE) }.getOrDefault(0)
        ImageKind.entries.forEach { kind ->
            freed += runCatching { images.prune(kind, now, true) }.getOrDefault(0)
        }
        if (freed > 0) Log.d("DigTubeCache", "Ménage : ${freed / 1024} Ko libérés")
        return freed
    }
}
