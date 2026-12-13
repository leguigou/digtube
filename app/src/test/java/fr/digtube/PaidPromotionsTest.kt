package fr.digtube

import org.junit.Assert.*
import org.junit.Test

class PaidPromotionsTest {
    @Test fun readsTheDeclaredPaidPromotionFromAPlayerResponse() {
        val body = """{"responseContext":{},"videoDetails":{"videoId":"abcDEF12345","title":"Cozy {winter} \"day\""},
            "paidContentOverlay":{"paidContentOverlayRenderer":{"text":{"runs":[{"text":"Inclut une promotion rémunérée"}]},
            "durationMs":"10000","icon":{"iconType":"MONEY_HAND"},"trackingParams":"x}y"}},"other":{}}"""
        val (id, overlay) = PaidPromotions.parse(body)!!
        assertEquals("abcDEF12345", id)
        assertEquals("Inclut une promotion rémunérée", overlay.text)
        assertEquals(10_000L, overlay.durationMs)
    }

    @Test fun recordsOnlyPlayerResponsesThatDeclareAPromotion() {
        PaidPromotions.inspect("https://www.youtube.com/youtubei/v1/player?key=x",
            """{"videoDetails":{"videoId":"nopaid00000"}}""")
        assertNull(PaidPromotions.get("nopaid00000"))
        PaidPromotions.inspect("https://www.youtube.com/youtubei/v1/player?key=x",
            """{"videoDetails":{"videoId":"paid0000001"},"paidContentOverlay":{"paidContentOverlayRenderer":{"durationMs":4000}}}""")
        assertEquals(PaidOverlay("Inclut une promotion rémunérée", 4_000L), PaidPromotions.get("paid0000001"))
    }

    @Test fun alwaysShowsTheBannerInFrench() {
        val body = """{"videoDetails":{"videoId":"english0001"},"paidContentOverlay":{"paidContentOverlayRenderer":
            {"text":{"runs":[{"text":"Includes paid promotion"}]},"durationMs":"8000"}}}"""
        assertEquals(PaidOverlay("Inclut une promotion rémunérée", 8_000L), PaidPromotions.parse(body)!!.second)
    }
}
