package fr.digtube

import androidx.media3.ui.AspectRatioFrameLayout
import org.junit.Assert.assertEquals
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class ShortFramingTest {
    @Test fun wholeShortAlwaysFitsWithoutCropping() {
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FIT, videoResizeMode(DirectPlayer.Mode.SHORT, false))
    }

    @Test fun fillingUsesProportionalCropInsteadOfStretching() {
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_ZOOM, videoResizeMode(DirectPlayer.Mode.SHORT, true))
    }

    @Test fun shortChoiceDoesNotAffectVideosOrFeedPreviews() {
        for (fill in listOf(false, true)) {
            assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FIT, videoResizeMode(DirectPlayer.Mode.WATCH, fill))
            assertEquals(AspectRatioFrameLayout.RESIZE_MODE_ZOOM, videoResizeMode(DirectPlayer.Mode.PREVIEW, fill))
        }
    }
}
