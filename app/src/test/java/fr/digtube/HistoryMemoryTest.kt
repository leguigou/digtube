package fr.digtube

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HistoryMemoryTest {
    private class Sink : HistorySink {
        val log = mutableListOf<String>()
        override fun putWatch(entry: HistoryEntry) { log += "put:${entry.id}:${entry.count}" }
        override fun deleteWatch(id: String) { log += "delete:$id" }
        override fun putResume(id: String, seconds: Int, at: Long) { log += "resume:$id:$seconds" }
        override fun deleteResume(id: String) { log += "unresume:$id" }
        override fun clear() { log += "clear" }
    }

    private var clock = 1_000L
    private val sink = Sink()
    private val memory = HistoryMemory(sink) { clock }
    private fun id(n: Int) = "video%05d".format(n).take(11).padEnd(11, '0')

    @Test fun keepsNewestFirstAndCountsReplays() {
        memory.record(Video(id(1), title = "Un"), false)
        clock += 10
        memory.record(Video(id(2), title = "Deux"), false)
        clock += 10
        val (old, entry) = memory.record(Video(id(1)), false)
        assertEquals(1, old?.count)
        assertEquals(2, entry.count)
        assertEquals("Un", entry.title) // titre gardé si la vidéo revient sans titre
        assertEquals(listOf(id(1), id(2)), memory.entries().map { it.id })
        assertEquals(1_000L, entry.first)
        assertEquals("put:${id(1)}:2", sink.log.last())
    }

    @Test fun replayKeepsCaptureSignals() {
        val video = Video(id(1))
        memory.capture(video, false)
        clock++
        val replay = memory.record(video, false).second
        assertEquals(1, replay.captures)
        assertEquals(1000L, replay.capturedAt)
    }

    @Test fun archivedReplayAndExportKeepAllRows() {
        val older = HistoryEntry(id(1), at = 1, count = 8, captures = 3)
        val newer = HistoryEntry(id(2), at = 2)
        val store = HistoryMemory(sink, { ids -> listOf(older).filter { it.id in ids } }) { clock }
        store.load(listOf(newer), emptyMap(), listOf(WatchSummary(id(1), 1, false, 8, 3),
            WatchSummary(id(2), 2, false, 1, 0)))
        assertEquals(listOf(newer, older), store.entries())
        val revision = store.revision
        store.saveResume(id(2), 45)
        assertEquals(revision, store.revision)
        val replay = store.record(Video(id(1)), false).second
        assertEquals(9, replay.count)
        assertEquals(3, replay.captures)
    }

    @Test fun hasNoSizeLimit() {
        repeat(2_500) { clock++; memory.record(Video(id(it), title = "V$it"), false) }
        assertEquals(2_500, memory.size())
        assertEquals(id(2_499), memory.entries().first().id)
        assertTrue(sink.log.none { it.startsWith("delete") })
    }

    @Test fun playbackAndEnrichKeepTheOrder() {
        memory.record(Video(id(1)), false); clock += 10
        memory.record(Video(id(2)), false)
        memory.playback(id(1), 1, PlaybackResult(seconds = 60.0, duration = 100.0, coverage = .6, replays = 0))
        memory.enrich(Video(id(1), title = "Titre", channel = "Chaîne"))
        val first = memory.get(id(1))!!
        assertEquals("Titre", first.title)
        assertTrue(JSONObject(first.playback!!).optDouble("engagement") > 0)
        assertTrue(first.watched.engagement > 0)
        assertEquals(listOf(id(2), id(1)), memory.entries().map { it.id })
        // Lecture d’un autre numéro : ignorée.
        val before = memory.revision
        memory.playback(id(1), 5, PlaybackResult(10.0, 100.0, .1, 0))
        assertEquals(before, memory.revision)
    }

    @Test fun resumePositionsKeepTheTwentyMostRecent() {
        repeat(25) { clock++; memory.saveResume(id(it), 30 + it) }
        val positions = memory.positions()
        assertEquals(20, positions.size)
        assertEquals(id(24) to 54, positions.first())
        memory.saveResume(id(24), 0)
        assertFalse(memory.positions().any { it.first == id(24) })
    }

    @Test fun mergeAddsOnlyMissingVideos() {
        memory.record(Video(id(1)), false)
        val added = memory.merge(listOf(HistoryEntry(id(1), at = 5), HistoryEntry(id(2), at = 5_000), HistoryEntry(id(3), at = 1)))
        assertEquals(2, added)
        assertEquals(listOf(id(2), id(1), id(3)), memory.entries().map { it.id })
    }

    @Test fun removeAndClear() {
        memory.record(Video(id(1)), false)
        memory.saveResume(id(1), 40)
        memory.remove(id(1))
        assertEquals(0, memory.size())
        assertTrue(memory.positions().isEmpty())
        memory.record(Video(id(2)), false)
        memory.clear()
        assertEquals(0, memory.size())
        assertEquals("clear", sink.log.last())
    }

    @Test fun readsTheOldJsonFormat() {
        val json = JSONObject().put("id", id(7)).put("title", "T").put("at", 50L).put("count", 3)
            .put("playback", JSONObject().put("engagement", .5))
        val entry = HistoryEntry.fromJson(json)!!
        assertEquals(50L, entry.first)
        assertEquals(3, entry.count)
        assertEquals(.5, entry.watched.engagement, 1e-9)
        assertNull(HistoryEntry.fromJson(json, keepPlayback = false)!!.playback)
        assertNull(HistoryEntry.fromJson(JSONObject().put("id", "pas-un-id")))
    }
}
