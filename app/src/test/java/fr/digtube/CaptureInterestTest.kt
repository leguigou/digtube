package fr.digtube

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CaptureInterestTest {
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L
    private val channel = "UC" + "a".repeat(22)

    private fun video(id: String, title: String = "Rénovation du salon") =
        Video(id.padEnd(11, '0'), title = title, channel = "Atelier", channelId = channel)

    @Test fun captureIsKeptInHistoryAndItsExport() {
        val log = mutableListOf<String>()
        val memory = HistoryMemory(object : HistorySink {
            override fun putWatch(entry: HistoryEntry) { log += "put:${entry.captures}" }
            override fun deleteWatch(id: String) = Unit
            override fun putResume(id: String, seconds: Int, at: Long) = Unit
            override fun deleteResume(id: String) = Unit
            override fun clear() = Unit
        }) { now }
        // Vidéo absente de l’historique : ajoutée comme une lecture, avec sa capture.
        memory.capture(video("salon"), false)
        memory.capture(video("salon"), false)
        val entry = memory.get(video("salon").id)!!
        assertEquals(1, entry.count)
        assertEquals(2, entry.captures)
        assertEquals(now, entry.capturedAt)
        assertEquals(2, entry.watched.captures)
        assertEquals("put:2", log.last())
        val restored = HistoryEntry.fromJson(JSONObject(entry.toJson().toString()))!!
        assertEquals(2, restored.captures)
        assertEquals(now, restored.capturedAt)
        // Ancien format, sans captures.
        assertEquals(0, HistoryEntry.fromJson(JSONObject().put("id", video("vieux").id).put("at", now))!!.captures)
    }

    @Test fun capturesRaiseInterestInTheChannelGently() {
        val skimmed = Watched(video("vu"), short = false, at = now - day, first = now - day, count = 1)
        val plain = Recommender(emptyList(), emptyMap(), emptyList(), emptySet(), Tuning(), watched = listOf(skimmed), now = now)
        assertEquals(0.0, plain.channelScore(channel), 1e-9)
        assertFalse(plain.knows(channel))

        val once = Recommender(emptyList(), emptyMap(), emptyList(), emptySet(), Tuning(),
            watched = listOf(skimmed.copy(captures = 1, capturedAt = now - day)), now = now)
        // Une capture : la vidéo compte comme regardée avec intérêt (0,8) et la chaîne gagne du poids.
        assertTrue(once.channelScore(channel) > 0)

        val many = Recommender(emptyList(), emptyMap(), emptyList(), emptySet(), Tuning(),
            watched = listOf(skimmed.copy(captures = 7, capturedAt = now - day)), now = now)
        assertTrue(many.channelScore(channel) > once.channelScore(channel))
        assertTrue(many.knows(channel))
        // Les mots de la vidéo capturée deviennent des centres d’intérêt.
        assertTrue("salon" in once.interests)
    }
}
