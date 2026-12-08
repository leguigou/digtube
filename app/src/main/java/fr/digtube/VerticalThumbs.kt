package fr.digtube

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Les miniatures YouTube sont toujours en 16:9 (ou 4:3). Celle d’une vidéo filmée à la verticale est encadrée, à gauche
 * et à droite, de bandes UNIES : noires le plus souvent, mais aussi grises, beiges ou de la couleur du fond. C’est ce
 * qu’on détecte ici, sur l’image déjà téléchargée, sans requête de plus.
 */
internal object VerticalThumbs {
    private class Region(val red: Double, val green: Double, val blue: Double, val spread: Double) {
        val luminance get() = .299 * red + .587 * green + .114 * blue
        fun distance(other: Region) = abs(red - other.red) + abs(green - other.green) + abs(blue - other.blue)
    }

    /** Bandes latérales unies et de même couleur, centre réellement différent. */
    fun isVertical(bitmap: Bitmap): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 40 || h < 30 || w <= h) return false
        // Hauteur utile seulement : les miniatures 4:3 (hqdefault) ont des bandes noires en haut et en bas.
        val top = (h * .18f).toInt()
        val bottom = (h * .82f).toInt()
        fun region(fromX: Float, toX: Float): Region {
            var r = 0.0; var g = 0.0; var b = 0.0
            var lum = 0.0; var squares = 0.0
            var count = 0
            val x0 = (w * fromX).toInt()
            val x1 = (w * toX).toInt()
            val stepX = maxOf(1, (x1 - x0) / 12)
            val stepY = maxOf(1, (bottom - top) / 16)
            var y = top
            while (y < bottom) {
                var x = x0
                while (x < x1) {
                    val c = bitmap.getPixel(x, y)
                    val l = .299 * Color.red(c) + .587 * Color.green(c) + .114 * Color.blue(c)
                    r += Color.red(c); g += Color.green(c); b += Color.blue(c)
                    lum += l; squares += l * l
                    count++
                    x += stepX
                }
                y += stepY
            }
            if (count == 0) return Region(0.0, 0.0, 0.0, 0.0)
            val mean = lum / count
            return Region(r / count, g / count, b / count, sqrt((squares / count - mean * mean).coerceAtLeast(0.0)))
        }
        // Une vidéo 9:16 occupe le tiers central ; une 4:5, un peu moins de la moitié : les bandes vont au-delà de 22 %.
        val left = region(.04f, .22f)
        val right = region(.78f, .96f)
        val center = region(.42f, .58f)
        val dark = left.luminance < 25 && right.luminance < 25
        // Fond noir : tolérance plus large (bruit JPEG dans le noir). Fond coloré : bandes presque parfaitement unies.
        val limit = if (dark) 8.0 else 5.0
        val uniform = left.spread < limit && right.spread < limit
        val sameColor = left.distance(right) < 30
        val sides = Region((left.red + right.red) / 2, (left.green + right.green) / 2, (left.blue + right.blue) / 2, 0.0)
        val centerDiffers = center.spread > 18 || center.distance(sides) > 45
        return uniform && sameColor && centerDiffers
    }
}
