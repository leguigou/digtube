package fr.digtube

import org.junit.Assert.*
import org.junit.Test

class DiscoveryTest {
    private val first = Video("abcdefghijk", "Vivre en van", "Van", "UC" + "1".repeat(22), seconds = 55)
    private val other = first.copy(id = "12345678901")
    private val blocked = AiExclusions(emptySet(), emptySet(), emptySet(), emptySet(), emptySet())

    @Test fun explicitModeAndSearchBudgetWin() {
        val plan = DiscoveryProtocol.plan("""<think>...</think>{"mode":"CHANNELS","recherches":[" VAN ","van","https://test","b","c","d"]}""", AiMode.SHORTS)
        assertEquals(AiMode.SHORTS, plan.mode)
        assertEquals(listOf("VAN","b","c"), plan.queries)
    }

    @Test fun onlyIndicesFromRealResultsCanBeUsed() {
        val hits = DiscoveryProtocol.ranked("""{"choix":[{"n":0},{"n":2},{"n":2},{"n":-1},{"n":45}]}""", listOf(first, other))
        assertEquals(listOf(other), hits.map { it.video })
        assertThrows(AiOutputFailure::class.java) { DiscoveryProtocol.ranked("pas de JSON", listOf(first)) }
        assertTrue(DiscoveryProtocol.ranked("""{"choix":[]}""", listOf(first)).isEmpty())
    }

    @Test fun exclusionsAndModesApplyToEachNewPage() {
        assertFalse(blocked.copy(hidden = setOf(first.channelId)).permits(first, AiMode.AUTO))
        assertFalse(blocked.copy(disliked = setOf(first.id)).permits(first, AiMode.VIDEOS))
        assertFalse(blocked.copy(known = setOf(first.channelId)).permits(first, AiMode.CHANNELS))
        assertFalse(blocked.copy(previousChannels = setOf(first.channelId)).permits(first, AiMode.CHANNELS))
        assertFalse(blocked.copy(seen = setOf(first.id)).permits(first, AiMode.AUTO))
        assertFalse(blocked.permits(first, AiMode.SHORTS))
        assertTrue(blocked.permits(first.copy(explicitShort = true), AiMode.SHORTS))
        assertEquals(1, DiscoveryProtocol.diverse(listOf(AiHit(first, ""), AiHit(other, "")), AiMode.CHANNELS).size)
    }

    @Test fun hardLimitsRejectUnknownMetadata() {
        val plan = SearchPlan(AiMode.CHANNELS, "", listOf("van"), 60, 1000)
        val profile = ChannelProfile(first.channelId, first.channel, subscribers = 900)
        val videos = listOf(first, other.copy(seconds = null), other.copy(seconds = 61))
        assertEquals(listOf(first), DiscoveryProtocol.constrain(plan, videos, mapOf(first.channelId to profile)))
        assertTrue(DiscoveryProtocol.constrain(plan, videos, emptyMap()).isEmpty())
        assertTrue(DiscoveryProtocol.constrain(plan, videos, mapOf(first.channelId to profile.copy(subscribers = 1001))).isEmpty())
    }

    @Test fun archiveBoundedAndDoesNotPersistMetadataExtracts() {
        val turn = AiTurn("Été", SearchPlan(AiMode.AUTO, "Van", listOf("évasion")), listOf(AiHit(first, "Oui", 140)))
        val json = ConversationCodec.encode(List(12) { turn })
        assertEquals(List(8) { turn }, ConversationCodec.decode(json))
        assertFalse(ConversationCodec.encode(listOf(turn.copy(hits = listOf(AiHit(first.copy(description="secret"), ""))))).contains("secret"))
    }

    @Test fun cacheKeepsFormatsSeparate() {
        val cache = AiSearchCache()
        cache.search("van", false) { listOf(first) }
        assertEquals(first, cache.search("VAN", false) { error("cache") }.single())
        assertEquals(other, cache.search("van", true) { listOf(other) }.single())
    }

    @Test fun playlistSavedOnceInRankedOrder() {
        var writes = 0
        val playlists = LocalPlaylists({ null }, { writes++ })
        val result = playlists.createWithVideos("Voyages", listOf(other, first, other))
        assertEquals(listOf(other, first), result?.videos)
        assertEquals(1, writes)
    }
}
