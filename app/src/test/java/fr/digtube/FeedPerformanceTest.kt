package fr.digtube

import org.junit.Assert.*
import org.junit.Test

class FeedPerformanceTest {
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L
    private fun clip(name: String) = Video(name, title = name, channelId = name, explicitShort = true)

    @Test fun preloadRespectsCurrentBufferAndMeteredDataSaver() {
        assertEquals(0, shortBufferTarget(450, 15_000, false, false))
        assertEquals(0, shortBufferTarget(5_000, 15_000, true, true))
        assertEquals(1_000, shortBufferTarget(5_000, 15_000, true, false))
        assertEquals(2_000, shortBufferTarget(2_000, 15_000, false, false))
        assertEquals(3_500, shortBufferTarget(500, 500, false, false))
        assertEquals(0, shortBufferTarget(500, 0, false, false))
    }

    @Test fun movingForwardUsesClosestKnownFrameAndRejectsLargeGaps() {
        val times = FrameTimes()
        listOf(42_000L, 15_000L, 1_000_000L).forEach(times::observe)
        assertEquals(15_000L, times.next(0, 33_333))
        assertEquals(42_000L, times.next(15_000, 33_333))
        assertNull(times.next(42_000, 33_333))
    }

    @Test fun maintenanceOnlyExpiresUnusedImages() {
        assertTrue(CacheCleanup.staleImage(ImageKind.VIDEOS, true, now - day, now))
        assertFalse(CacheCleanup.staleImage(ImageKind.MEDIA, false, now - 13 * day, now))
        assertTrue(CacheCleanup.staleImage(ImageKind.MEDIA, false, now - 14 * day, now))
        assertTrue(CacheCleanup.staleImage(ImageKind.SHORTS, false, now - 30 * day, now))
        assertFalse(CacheCleanup.staleImage(ImageKind.AVATARS, false, now - 30 * day, now))
        assertFalse(CacheCleanup.staleImage(ImageKind.VIDEOS, false, 0, now))
    }

    @Test fun recentTopicsFadeAndRespectHistorySetting() {
        fun engine(at: Long, history: Int) = Recommender(emptyList(), emptyMap(), emptyList(), emptySet(),
            Tuning(history = history, memoryDays = 0), watched = listOf(
                Watched(clip("poterie"), true, at, at, 2, engagement = .95)), now = now)
        val fresh = engine(now, 60)
        assertTrue(fresh.keywordScore("poterie") > engine(now - 3 * day, 60).keywordScore("poterie"))
        assertTrue(engine(now, 0).interests.isEmpty())
    }

    @Test fun hiddenOrRecentlyWatchedLikesStayOutOfRediscovery() {
        val video = Video("old", channelId = "studio")
        fun engine(hide: Boolean = false, history: List<Watched> = emptyList()) =
            Recommender(listOf(video), mapOf(video.id to now - 100 * day), emptyList(), emptySet(),
                Tuning(hideLiked = hide), watched = history, now = now)
        assertEquals(video, engine().rediscover(emptySet()))
        assertNull(engine(true).rediscover(emptySet()))
        assertNull(engine().rediscover(setOf(video.id)))
        assertNull(engine(history = listOf(Watched(video, false, now, now, 1))).rediscover(emptySet()))
    }

    @Test fun discoveryShareAndCreatorSpacingSurvivePagination() {
        val known = (1..25).map { clip("known$it") }
        val fresh = (1..25).map { clip("new$it") }
        val newIds = fresh.mapTo(HashSet(), Video::id)
        fun arrange(previous: List<Video>) = arrangeShorts((known + fresh) - previous.toSet(), previous,
            emptySet(), emptySet(), newIds, known.mapTo(HashSet(), Video::channelId), emptyMap(), 35)
        val page = arrange(emptyList()).take(6)
        assertEquals(7, (page + arrange(page).take(14)).count { it.id in newIds })
        val repeated = known.first().copy(id = "again")
        assertEquals(known[1], arrangeShorts(listOf(repeated, known[1]), known.take(1),
            emptySet(), emptySet(), emptySet(), emptySet(), emptyMap()).first())
    }
}
