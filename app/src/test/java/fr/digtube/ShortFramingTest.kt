package fr.digtube

import org.junit.Assert.*
import org.junit.Test

class ShortFramingTest {
    // Écran de téléphone 1080 × 2340 (rapport 2,17).
    private fun fills(w: Float, h: Float, force: Boolean = false) = shortFillsScreen(w, h, 1080, 2340, force)

    @Test fun verticalShortsFillTheScreen() {
        assertTrue(fills(1080f, 1920f))   // 9:16 : 82 % de la largeur visible
        assertTrue(fills(1080f, 2400f))   // plus haut que l’écran
    }

    @Test fun squareAndLandscapeShortsUseTheFullWidth() {
        assertFalse(fills(1080f, 1080f))
        assertFalse(fills(1080f, 1350f))  // 4:5
        assertFalse(fills(1920f, 1080f))
    }

    @Test fun settingFillsTheHeightForSquareOrVertical() {
        assertTrue(fills(1080f, 1080f, force = true))
        assertTrue(fills(1080f, 1350f, force = true))
        assertFalse(fills(1920f, 1080f, force = true))
    }
}
