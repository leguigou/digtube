package fr.digtube

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.pow

/** Le texte blanc posé sur les fonds pleins au dégradé de la marque reste lisible (au moins 4,5:1), en clair et en sombre. */
class ContrastTest {
    private fun colors(folder: String): Map<String, String> =
        Regex("<color name=\"(\\w+)\">#([0-9A-Fa-f]{6,8})</color>").findAll(File("src/main/res/$folder/colors.xml").readText())
            .associate { it.groupValues[1] to it.groupValues[2].takeLast(6) }

    private fun luminance(hex: String): Double {
        val (r, g, b) = listOf(0, 2, 4).map { index ->
            val channel = hex.substring(index, index + 2).toInt(16) / 255.0
            if (channel <= 0.04045) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    private fun contrast(first: String, second: String): Double {
        val (light, dark) = listOf(luminance(first), luminance(second)).sortedDescending()
        return (light + 0.05) / (dark + 0.05)
    }

    @Test
    fun whiteOnFillsIsReadable() {
        listOf("values", "values-night").forEach { folder ->
            val palette = colors("values") + colors(folder)
            listOf("fill_start", "fill_end").forEach { name ->
                val ratio = contrast(palette.getValue("on_accent"), palette.getValue(name))
                assertTrue("$folder/$name : contraste $ratio < 4,5", ratio >= 4.5)
            }
        }
    }
}
