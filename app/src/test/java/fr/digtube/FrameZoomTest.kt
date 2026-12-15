package fr.digtube

import org.junit.Assert.*
import org.junit.Test

class FrameZoomTest {
    @Test fun fullResolutionUntilPinchedThenCropAtFocus() {
        val base = ZoomTransform()
        assertNull(base.crop(100f, 100f, 100, 100))
        val zoom = base.move(2f, 25f, 0f, 25f, 0f, 100f, 100f, 100, 100)
        assertEquals(FrameCrop(.375f, .25f, .875f, .75f), zoom.crop(100f, 100f, 100, 100))
        assertEquals(base, zoom.move(.4f, 0f, 0f, 0f, 0f, 100f, 100f, 100, 100))
    }

    @Test fun fittedLetterboxIsExcludedAndPanStopsAtEdge() {
        val zoom = ZoomTransform().move(2f, 0f, 0f, 500f, 500f, 200f, 50f, 200, 200)
        assertEquals(FrameCrop(0f, 0f, .5f, 1f), zoom.crop(200f, 50f, 200, 200))
    }

    @Test fun preCroppedShortUsesVisibleWindow() {
        val zoom = ZoomTransform().move(2f, 0f, 0f, 0f, 0f, 200f, 100f, 100, 100)
        assertEquals(FrameCrop(.375f, .25f, .625f, .75f), zoom.crop(200f, 100f, 100, 100))
    }

    @Test fun legacyFileNamesOnlyProvideKnownFacts() {
        val youtube = CaptureSource.legacy("DigTube--TdPrW_yVek-1797367384046.png")!!
        assertEquals("-TdPrW_yVek", youtube.video!!.id)
        assertNull(youtube.positionMs)
        val local = CaptureSource.legacy("DigTube-image-23-1797367384046.png")!!
        assertEquals(22, local.frameIndex)
        assertNull(local.local)
        assertNull(CaptureSource.legacy("DigTube-image-0-1797367384046.png"))
        assertNull(CaptureSource.legacy("photo.png"))
    }
}
