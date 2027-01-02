package fr.digtube

import org.junit.Assert.*
import org.junit.Test

class ImageWindowTest {
    private val width = 1080
    private val height = 2400

    private fun range(x: Int, y: Int, w: Int, h: Int, carousel: Boolean) =
        imageRange(offscreen(y, h, height), offscreen(x, w, width), height, width, carousel)

    /** Carte de post : marge de 42 px, images de 902 px séparées de 26 px, comme dans le carrousel. */
    private fun carousel(shown: Int) = (0 until 10).map { range(42 + (it - shown) * 928, 300, 902, 902, true) }

    @Test fun carouselLoadsOnlyTheShownImageAndItsNeighbours() {
        assertEquals(listOf(0, 1), carousel(0).indices.filter { carousel(0)[it] == ImageRange.NEAR })
        assertEquals(listOf(3, 4, 5), carousel(4).indices.filter { carousel(4)[it] == ImageRange.NEAR })
        assertTrue(carousel(4).filterIndexed { i, _ -> i !in 2..6 }.all { it == ImageRange.FAR })
    }

    @Test fun postsFarBelowAreNotLoaded() {
        assertEquals(ImageRange.NEAR, range(42, 2 * height, 902, 902, true))
        assertEquals(ImageRange.KEEP, range(42, 2 * height + 1, 902, 902, true))
        assertEquals(ImageRange.FAR, range(42, height * 5 / 2 + 1, 902, 902, true))
        assertEquals(ImageRange.FAR, range(42, -902 - height * 3 / 2 - 1, 902, 902, true))
    }

    @Test fun feedThumbnailsKeepTheirWiderWindow() {
        assertEquals(ImageRange.NEAR, range(2 * width, 0, 400, 700, false))
        assertEquals(ImageRange.KEEP, range(2 * width + 1, 0, 400, 700, false))
        assertEquals(ImageRange.FAR, range(width * 5 / 2 + 1, 0, 400, 700, false))
    }
}
