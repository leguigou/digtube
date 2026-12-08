package fr.digtube

import android.graphics.Bitmap
import android.graphics.Color

/**
 * Les miniatures YouTube sont toujours en 16:9 (ou 4:3). Celle d’une vidéo filmée à la verticale est encadrée de
 * bandes noires à gauche et à droite : c’est ce qu’on détecte ici, sur l’image déjà téléchargée, sans requête de plus.
 */
internal object VerticalThumbs {
    /** Bandes latérales unies et sombres, centre réellement illustré. */
    fun isVertical(bitmap: Bitmap): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 40 || h < 30 || w <= h) return false
        // Lignes du milieu seulement : les miniatures 4:3 (hqdefault) ont aussi des bandes en haut et en bas.
        val top = (h * .3f).toInt()
        val bottom = (h * .7f).toInt()
        fun stats(fromX: Float, toX: Float): Pair<Double, Double> {
            var sum = 0.0
            var squares = 0.0
            var count = 0
            val x0 = (w * fromX).toInt()
            val x1 = (w * toX).toInt()
            val stepX = maxOf(1, (x1 - x0) / 12)
            val stepY = maxOf(1, (bottom - top) / 12)
            var y = top
            while (y < bottom) {
                var x = x0
                while (x < x1) {
                    val c = bitmap.getPixel(x, y)
                    val lum = .299 * Color.red(c) + .587 * Color.green(c) + .114 * Color.blue(c)
                    sum += lum
                    squares += lum * lum
                    count++
                    x += stepX
                }
                y += stepY
            }
            if (count == 0) return 0.0 to 0.0
            val mean = sum / count
            return mean to kotlin.math.sqrt((squares / count - mean * mean).coerceAtLeast(0.0))
        }
        val (leftMean, leftSpread) = stats(.04f, .2f)
        val (rightMean, rightSpread) = stats(.8f, .96f)
        val (centerMean, centerSpread) = stats(.4f, .6f)
        val sidesDark = leftMean < 22 && rightMean < 22 && leftSpread < 8 && rightSpread < 8
        val centerFilled = centerMean > 30 || centerSpread > 18
        return sidesDark && centerFilled
    }
}
