package fr.digtube

import org.junit.Assert.*
import org.junit.Test
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.PrivateContentException
import java.net.SocketTimeoutException

class ShortAvailabilityTest {
    private val request = """{"videoId":"abcdefghijk"}""".toByteArray()
    private val response = """{"playabilityStatus":{"status":"ERROR","reason":"Vidéo indisponible",
        "errorScreen":{"playerErrorMessageRenderer":{"subreason":{"runs":[
        {"text":"Cette vidéo a été supprimée "},{"text":"par l'utilisateur qui l'a mise en ligne."}]}}}}}"""
    private val unavailable = ContentNotAvailableException("Video unavailable")

    @Test fun subreasonOnlyAppliesToRequestedVideo() {
        val check = RemovalCheck("abcdefghijk")
        check.inspect(request, response)
        assertTrue(check.confirmed(unavailable))
        val other = RemovalCheck("other")
        other.inspect(request, response)
        assertFalse(other.confirmed(unavailable))
    }

    @Test fun transientFailuresDoNotRemoveVideos() {
        val check = RemovalCheck("abcdefghijk")
        check.inspect(request, response)
        assertFalse(check.confirmed(SocketTimeoutException()))
        assertFalse(check.confirmed(java.io.IOException("429")))
        assertFalse(check.confirmed(java.util.concurrent.CancellationException()))
    }

    @Test fun ambiguousAndMalformedResponsesAreIgnored() {
        val check = RemovalCheck("abcdefghijk")
        check.inspect(request, response.dropLast(12))
        check.inspect(request, response.replace("ERROR", "OK"))
        check.inspect(request, response.replace("supprimée", "bloquée"))
        assertFalse(check.confirmed(unavailable))
        assertFalse(check.confirmed(ContentNotAvailableException("Video unavailable in this country")))
        assertTrue(check.confirmed(PrivateContentException("Private")))
        assertTrue(check.confirmed(ContentNotAvailableException("""Got error ERROR: "This video has been removed by the uploader." """.trim())))
    }

    @Test fun skipConsecutiveRemovalsInEitherDirectionAndKeepSubscriptionFilter() {
        val queue = listOf("a", "b", "c", "d", "e").map { Video(it) }
        val missing = setOf("b", "c")
        assertEquals(3, adjacentShort(queue, 0, 1, missing))
        assertEquals(0, adjacentShort(queue, 3, -1, missing))
        assertEquals(4, adjacentShort(queue, 0, 1, missing) { it.id != "d" })
        assertEquals(5, adjacentShort(queue, 3, 1, setOf("e")))
        assertEquals(-1, adjacentShort(queue, 1, -1, setOf("a")))
        assertEquals(1, adjacentShort(queue, 0, 1, emptySet()))
    }
}
