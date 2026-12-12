package fr.digtube

import org.junit.Assert.*
import org.junit.Test

class SponsorBlockTest {
    private val body = """
        [
          {"videoID": "autreVideo1", "segments": [{"segment": [10.0, 40.0], "category": "sponsor", "actionType": "skip"}]},
          {"videoID": "dQw4w9WgXcQ", "segments": [
            {"segment": [300.5, 360.0], "category": "sponsor", "actionType": "skip", "videoDuration": 1200.0},
            {"segment": [12.0, 45.0], "category": "sponsor", "actionType": "skip", "videoDuration": 1200.0},
            {"segment": [500.0, 500.4], "category": "sponsor", "actionType": "skip"},
            {"segment": [600.0, 660.0], "category": "sponsor", "actionType": "mute"}
          ]}
        ]
    """.trimIndent()

    @Test fun keepsOnlySkippableSegmentsOfTheRequestedVideoInOrder() {
        val segments = SponsorBlock.parse(body, "dQw4w9WgXcQ")
        assertEquals(listOf(12.0 to 45.0, 300.5 to 360.0), segments.map { it.start to it.end })
    }

    @Test fun hashPrefixIsFourHexCharactersAndOnlyThePrefixIsSent() {
        val prefix = SponsorBlock.hashPrefix("dQw4w9WgXcQ")
        assertTrue(prefix.matches(Regex("[0-9a-f]{4}")))
        val url = SponsorBlock.url("dQw4w9WgXcQ")
        assertTrue(url.contains("/api/skipSegments/$prefix?"))
        assertFalse(url.contains("dQw4w9WgXcQ"))
    }

    @Test fun dropsSegmentsReportedOnAnotherVersionOfTheVideo() {
        val segments = SponsorBlock.parse(body, "dQw4w9WgXcQ")
        assertEquals(2, SponsorBlock.usable(segments, 1201.0).size)
        assertTrue(SponsorBlock.usable(segments, 900.0).isEmpty())
    }

    @Test fun skipsOnlyWhenPlaybackEntersTheSegmentAndRespectsManualSeeksAndUndo() {
        val segment = SkipSegment(100.0, 160.0, "sponsor")
        val list = listOf(segment)
        assertEquals(segment, SponsorBlock.toSkip(list, 99.8, 100.1, emptySet()))
        assertNull(SponsorBlock.toSkip(list, 20.0, 130.0, emptySet()))
        assertNull(SponsorBlock.toSkip(list, 99.8, 100.1, setOf(segment)))
        assertNull(SponsorBlock.toSkip(list, 159.7, 159.8, emptySet()))
    }
}
