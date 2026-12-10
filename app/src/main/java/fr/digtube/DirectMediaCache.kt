package fr.digtube

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import java.security.MessageDigest

@OptIn(UnstableApi::class)
internal object DirectMediaCache {
    const val DIRECTORY = "direct_media"
    private const val MAX_BYTES = 96L * 1024 * 1024
    private var cache: SimpleCache? = null

    @Synchronized
    private fun get(context: Context): SimpleCache = cache ?: SimpleCache(
        File(context.cacheDir, DIRECTORY), LeastRecentlyUsedCacheEvictor(MAX_BYTES),
        StandaloneDatabaseProvider(context)
    ).also { cache = it }

    fun factory(context: Context, upstream: DataSource.Factory): DataSource.Factory =
        runCatching {
            CacheDataSource.Factory().setCache(get(context)).setUpstreamDataSourceFactory(upstream)
                .setCacheKeyFactory { spec ->
                    val bytes = MessageDigest.getInstance("SHA-256")
                        .digest((spec.key ?: spec.uri.toString()).toByteArray(Charsets.UTF_8))
                    android.util.Base64.encodeToString(bytes, android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP)
                }
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        }.getOrDefault(upstream)

    fun clear(context: Context) {
        val owned = get(context)
        owned.keys.forEach(owned::removeResource)
    }
}
