package fr.digtube

import org.junit.Assert.*
import org.junit.Test

class ShortRecommendationsTest {
    private fun clip(id: String, creator: String = id, title: String = id) =
        Video(id, title = title, channelId = creator, explicitShort = true)

    @Test fun startsWithDifferentCreatorsAndReservesOneDiscoveryPosition() {
        val repeated = (0..5).map { clip("same-$it", "familiar") }
        val fresh = (0..6).map { clip("fresh-$it") }
        val explore = listOf(clip("old-discovery"), clip("discover-1"), clip("discover-2"))
        val result = arrangeShorts(repeated + fresh + explore, emptyList(), emptySet(), setOf("old-discovery"),
            explore.mapTo(HashSet(), Video::id), setOf("familiar"), emptyMap())
        val top = result.take(10)
        assertEquals(2, top.count { it.channelId == "familiar" })
        // Une seule découverte par dizaine.
        assertEquals(1, top.count { it.id == "discover-1" || it.id == "discover-2" })
        assertFalse(top.any { it.id == "old-discovery" })
        assertEquals((repeated + fresh + explore).toSet(), result.toSet())
    }

    @Test fun upcomingBatchKeepsTheCreatorCapAtThePageBoundary() {
        val previous = listOf(clip("one", "regular"), clip("two", "regular"))
        val wave = listOf(clip("three", "regular"), clip("four"), clip("five"))
        val result = arrangeShorts(wave, previous, emptySet(), emptySet(), emptySet(), emptySet(), emptyMap())
        assertEquals(listOf("four", "five", "three"), result.map(Video::id))
    }

    @Test fun skipsPenalizeRecurrentSubjectsAndNotTheCreator() {
        val now = 1_000_000L
        val creator = "creator"
        val skips = listOf(
            Watched(clip("skip-one", creator, "sketches comedy"), true, now, now, 1, quickSkips = 1.0),
            Watched(clip("skip-two", creator, "sketches comedy encore"), true, now, now, 1, quickSkips = 1.0)
        )
        val sketch = clip("another-sketch", creator, "sketches comedy")
        val pottery = clip("ceramic", creator, "cours poterie")
        val recommender = Recommender(emptyList(), emptyMap(), emptyList(), setOf(creator), Tuning(), watched = skips, now = now)
        assertEquals(listOf(pottery, sketch), recommender.rank(listOf(sketch, pottery)))
        assertEquals(.4, recommender.channelScore(creator), .001)
    }

    @Test fun publicSearchUsesBroadTopicsChosenLocally() {
        val (related, exploration) = shortTopics(mapOf("poterie" to .8, "prénom-personnel" to 1.0), 2)
        assertEquals(listOf("poterie et céramique"), related)
        assertTrue(exploration.isNotEmpty())
        assertFalse(exploration.any(related::contains))
    }
}
