package fr.digtube

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import java.security.MessageDigest

@OptIn(UnstableApi::class)
internal object DirectMediaCache {
    const val DIRECTORY = "direct_media"
    private var cache: SimpleCache? = null
    private val eviction = ReplayEvictor()

    @Synchronized
    private fun get(context: Context): SimpleCache = cache ?: SimpleCache(
        File(context.cacheDir, DIRECTORY), eviction.apply { limit = MediaBudget.current(context).videoBytes },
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

    fun trim(context: Context) {
        val owned = get(context)
        synchronized(owned) {
            eviction.limit = MediaBudget.current(context).videoBytes
            eviction.trim(owned)
        }
    }

    fun clear(context: Context) {
        val owned = get(context)
        owned.keys.forEach(owned::removeResource)
    }
}

/** Les segments relus restent prioritaires deux minutes, sans augmenter le budget ni écrire de profil. */
@OptIn(UnstableApi::class)
internal class ReplayEvictor : CacheEvictor {
    private data class Segment(val span: CacheSpan, val priority: Long)
    private val oldest = sortedSetOf(compareBy<Segment>({ it.priority }, { it.span.key }, { it.span.position }))
    private val index = mutableMapOf<Pair<String, Long>, Segment>()
    private var bytes = 0L
    var limit = 0L

    override fun requiresCacheSpanTouches() = true
    override fun onCacheInitialized() = Unit

    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) =
        trim(cache, length.coerceAtLeast(0))

    override fun onSpanAdded(cache: Cache, span: CacheSpan) = add(cache, span, false)

    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
        onSpanRemoved(cache, oldSpan)
        add(cache, newSpan, true)
    }

    override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
        val segment = index.remove(span.key to span.position) ?: return
        oldest.remove(segment)
        bytes -= segment.span.length
    }

    private fun add(cache: Cache, span: CacheSpan, replay: Boolean) {
        val segment = Segment(span, span.lastTouchTimestamp + if (replay) 120_000L else 0L)
        index[span.key to span.position] = segment
        oldest.add(segment)
        bytes += span.length
        trim(cache)
    }

    fun trim(cache: Cache, incoming: Long = 0) {
        while (bytes > limit - incoming && oldest.isNotEmpty()) {
            val victim = oldest.first().span
            cache.removeSpan(victim)
            // Le rappel de SimpleCache est synchrone. Ne jamais boucler si le segment était déjà absent.
            if (oldest.isNotEmpty() && oldest.first().span === victim) break
        }
    }
}
