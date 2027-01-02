package fr.digtube

/** Plus grand côté, en pixels, d’une image de post affichée dans une carte. */
internal const val POST_IMAGE_EDGE = 1280

/** NEAR : à charger. KEEP : ne rien changer (évite les allers-retours à la limite). FAR : à libérer. */
internal enum class ImageRange { NEAR, KEEP, FAR }

/** Distance en pixels entre une vue et l’écran sur un axe (0 si elle est au moins en partie visible). */
internal fun offscreen(start: Int, size: Int, screen: Int): Int = maxOf(0, -start - size, start - screen)

/**
 * Fenêtre autour de l’écran : un écran avant et après, libération au-delà d’un écran et demi. Dans un [carousel] de
 * post, où une image remplit presque la largeur, seules l’image affichée et ses voisines directes sont chargées.
 */
internal fun imageRange(vertical: Int, horizontal: Int, height: Int, width: Int, carousel: Boolean): ImageRange = when {
    vertical > height * 3 / 2 || horizontal > (if (carousel) width * 3 / 4 else width * 3 / 2) -> ImageRange.FAR
    vertical <= height && horizontal <= (if (carousel) width / 2 else width) -> ImageRange.NEAR
    else -> ImageRange.KEEP
}
