package fr.digtube

import org.junit.Assert.assertEquals
import org.junit.Test

class GalleryColumnsTest {
    @Test fun pinchChangesDensityWithinLimits() {
        assertEquals(5, galleryColumns(4, .75f))
        assertEquals(3, galleryColumns(4, 1.25f))
        assertEquals(4, galleryColumns(4, 1.05f))
        assertEquals(2, galleryColumns(2, 1.5f))
        assertEquals(7, galleryColumns(7, .7f))
    }
}
