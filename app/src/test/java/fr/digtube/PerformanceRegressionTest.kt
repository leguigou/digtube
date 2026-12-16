package fr.digtube

import org.junit.Assert.*
import org.junit.Test

class PerformanceRegressionTest {
    @Test fun upcomingShortsKeepFiveDistinctEligibleIdsInOrder() {
        val videos = (0..10).map { Video(it.toString().padStart(11, '0'), channelId = "c$it") }
        val queue = videos.take(3) + videos[2] + Video("bad") + videos.drop(3)
        val actual = upcomingShorts(queue, 0, videos.first().id, setOf(videos[1].id),
            setOf("c3"), setOf(videos[4].id))
        assertEquals(listOf(2, 5, 6, 7, 8).map { videos[it].id }, actual)
        assertTrue(upcomingShorts(queue, queue.lastIndex, "", emptySet(), emptySet(), emptySet()).isEmpty())
    }

    @Test fun rapidSwipesStartEarlierOnlyOnUnmeteredLinks() {
        assertEquals(750, shortBufferTarget(800, 12_000, false, false, true))
        assertEquals(0, shortBufferTarget(800, 12_000, true, false, true))
        assertEquals(0, shortBufferTarget(800, 12_000, false, false, false))
    }

    @Test fun releaseBeforeSelectionKeepsPreviousShortAndDropsOlderOnes() {
        var clock = 0L
        val previous = WarmSlots<Int>(2) { clock }
        previous.put("a", 1)
        previous.put("b", 2)
        previous.put("c", 3)
        assertNull(previous.take("a"))
        assertEquals(2, previous.take("b"))
        clock = 45_001
        assertNull(previous.take("c"))
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun replayProtectionIsTemporaryAndAlwaysRespectsTheLimit() {
        val eviction = ReplayEvictor().apply { limit = 20 }
        val removed = mutableListOf<String>()
        val type = androidx.media3.datasource.cache.Cache::class.java
        val cache = java.lang.reflect.Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { proxy, method, args ->
            check(method.name == "removeSpan")
            val span = args[0] as androidx.media3.datasource.cache.CacheSpan
            removed.add(span.key)
            eviction.onSpanRemoved(requireNotNull(type.cast(proxy)), span)
        } as androidx.media3.datasource.cache.Cache
        fun span(name: String, time: Long) = androidx.media3.datasource.cache.CacheSpan(name, 0, 10, time, null)
        eviction.onSpanAdded(cache, span("a", 1))
        eviction.onSpanTouched(cache, span("a", 1), span("a", 2))
        eviction.onSpanAdded(cache, span("b", 3))
        eviction.onSpanAdded(cache, span("c", 130_000))
        assertEquals(listOf("b"), removed)
        eviction.onStartFile(cache, "d", 0, 10)
        assertEquals(listOf("b", "a"), removed)
        eviction.limit = 5
        eviction.trim(cache)
        assertEquals(listOf("b", "a", "c"), removed)
    }

    @Test fun rapidSwipesAndMeteredNetworksLimitPreloading() {
        assertEquals(750, shortBufferTarget(6_000, 10_000, false, false, true))
        assertEquals(0, shortBufferTarget(400, 10_000, false, false, true))
        assertEquals(0, shortBufferTarget(6_000, 10_000, true, true, true))
        assertTrue(canWarmSecond(false, false, 5_000, 10_000))
        assertFalse(canWarmSecond(false, false, 4_999, 10_000))
        assertFalse(canWarmSecond(true, false, 8_000, 10_000))
        assertFalse(canWarmSecond(false, true, 8_000, 10_000))
        assertFalse(canWarmSecond(false, false, 1_000, 1_000))
    }

    @Test fun warmupsAreBoundedExpiringAndConsumedOnce() {
        var time = 0L
        val slots = WarmSlots<Int> { time }
        slots.put("a", 1)
        slots.put("b", 2)
        slots.put("c", 3)
        assertNull(slots.take("a"))
        assertEquals(2, slots.take("b"))
        assertNull(slots.take("b"))
        time += 45_001
        assertNull(slots.take("c"))
        slots.put("d", 4)
        slots.clear()
        assertNull(slots.take("d"))
    }

    @Test fun homeKeepsPinnedOrderAndSeparatesWatchedRemovedAndShortVideos() {
        val rec = Recommender(emptyList(), emptyMap(), emptyList(), setOf("followed"), Tuning())
        val videos = listOf(Video("a", channelId = "followed"), Video("b"), Video("seen"),
            Video("vertical", seconds = 100L), Video("short", seconds = 12L),
            Video("deleted", explicitShort = true))
        val input = HomeRanking(rec, setOf("seen"), emptyMap(), 60, setOf("vertical"),
            emptyList(), setOf("deleted"), videos, emptyList(), listOf(videos.first()), emptyList(),
            listOf("b", "a"), setOf("followed"), emptySet())
        val result = input.compute()
        assertEquals(listOf("b", "a"), result.stream.map(Video::id))
        assertEquals(listOf("seen"), result.later.map(Video::id))
        assertEquals(setOf("short", "vertical"), result.clips.map(Video::id).toSet())
        assertEquals("a", input.copy(feedHead = emptyList()).compute().stream.first().id)
    }

    @Test fun diagnosticsKeepCategoriesWithoutPathsAndSeparatePlayerPeaks() {
        assertEquals("image", requestFamily("i.ytimg.com", "/vi/personal-id/image.jpg"))
        assertEquals("player", requestFamily("www.youtube.com", "/youtubei/v1/player"))
        assertEquals("rss", requestFamily("www.youtube.com", "/feeds/videos.xml"))
        assertEquals("api", requestFamily("www.googleapis.com", "/youtube/v3/videos"))
        assertEquals("page", requestFamily("www.youtube.com", "/@channel"))
        val stats = DiagnosticStats()
        stats.sample(18, "2026-12-16", null, "SHORT_PLAYER_DIRECT")
        stats.sample(14, "2026-12-16", null, "SHORT_PLAYER_DIRECT")
        stats.sample(24, "2026-12-16", null, "SHORT_PLAYER_WEB")
        val data = stats.snapshot().getJSONObject("counts")
        assertEquals(18, data.getInt("peakPssKiB_SHORT_PLAYER_DIRECT"))
        assertEquals(2, data.getInt("memorySamples_SHORT_PLAYER_DIRECT"))
        assertEquals(24, data.getInt("peakPssKiB_SHORT_PLAYER_WEB"))
        assertEquals(24, data.getInt("peakPssKiB"))
    }
}
