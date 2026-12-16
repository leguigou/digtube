package fr.digtube

import org.junit.Assert.*
import org.junit.Test
import java.time.OffsetDateTime
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request

class FrenchMetadataTest {
    private val now = OffsetDateTime.parse("2026-03-31T12:00:00Z")

    @Test fun frenchIsAppliedToTheVideoExtractor() {
        NewPipe.init(object : Downloader() {
            override fun execute(request: Request): Nothing = error("Unexpected network request")
        })
        val extractor = frenchVideoExtractor("https://www.youtube.com/watch?v=MUefDkgL5es")
        assertEquals("fr", extractor.extractorLocalization.localizationCode)
    }

    @Test fun localizedDatesPreserveRecommendationFreshness() {
        assertEquals(now.minusHours(13), frenchUploadDate("il y a 13h", now))
        assertEquals(now.minusDays(2), frenchUploadDate("il y a 2j", now))
        assertEquals(now.minusWeeks(2), frenchUploadDate("il y a 2 sem.", now))
        assertEquals(now.minusMonths(1), frenchUploadDate("il y a 1\u00a0m.", now))
        assertEquals(now.minusMinutes(8), frenchUploadDate("Il y a 8 min", now))
        assertNull(frenchUploadDate("en direct", now))
        assertNull(frenchUploadDate(null, now))
    }
}
