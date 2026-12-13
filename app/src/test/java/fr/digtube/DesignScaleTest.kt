package fr.digtube

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Les tailles de texte et les arrondis écrits dans le code restent dans les échelles de [Design]. */
class DesignScaleTest {
    private val sources = File("src/main/java/fr/digtube").listFiles { file -> file.extension == "kt" }.orEmpty()

    /** Arguments de chaque appel `name(...)` du texte, découpés au premier niveau de parenthèses. */
    private fun calls(source: String, name: String): List<Pair<Int, List<String>>> {
        val found = ArrayList<Pair<Int, List<String>>>()
        Regex("(?<![\\w])$name\\(").findAll(source).forEach { match ->
            var index = match.range.last + 1
            var depth = 1
            var start = index
            val args = ArrayList<String>()
            var inString = false
            while (depth > 0 && index < source.length) {
                val char = source[index]
                // Les virgules et parenthèses entre guillemets ne séparent pas les arguments.
                if (inString) {
                    if (char == '\\') index++ else if (char == '"') inString = false
                } else when (char) {
                    '"' -> inString = true
                    '(', '[', '{' -> depth++
                    ')', ']', '}' -> depth--
                }
                if (!inString && ((depth == 1 && char == ',') || depth == 0)) {
                    args += source.substring(start, index)
                    start = index + 1
                }
                index++
            }
            found += source.substring(0, match.range.first).count { it == '\n' } + 1 to args
        }
        return found
    }

    /** Nombres entiers d’une expression simple (« 12 », « if (small) 12 else 14 ») ; rien pour une expression calculée. */
    private fun literals(argument: String): List<Int> {
        if (!argument.matches(Regex("[\\s\\w().!=&|<>?:]*")) || argument.contains("Int")) return emptyList()
        return Regex("(?<![\\w.])\\d+(?![\\w.])").findAll(argument).map { it.value.toInt() }.toList()
    }

    @Test
    fun sourcesAreFound() = assertTrue("Sources introuvables depuis ${File(".").absolutePath}", sources.size > 5)

    @Test
    fun textSizesFollowTheScale() {
        val outside = ArrayList<String>()
        sources.forEach { file ->
            val source = file.readText()
            calls(source, "label").filter { it.second.size >= 3 }.forEach { (line, args) ->
                literals(args[1]).filter { it !in Design.TEXT_SIZES }.forEach { outside += "${file.name}:$line taille $it" }
            }
            Regex("textSize = (\\d+(?:\\.\\d+)?)f").findAll(source).forEach { match ->
                val size = match.groupValues[1].toFloat()
                if (size % 1f != 0f || size.toInt() !in Design.TEXT_SIZES) {
                    outside += "${file.name}:${source.substring(0, match.range.first).count { it == '\n' } + 1} taille $size"
                }
            }
        }
        assertTrue("Tailles hors échelle (${Design.TEXT_SIZES}) : $outside", outside.isEmpty())
    }

    @Test
    fun cornerRadiiFollowTheScale() {
        val outside = ArrayList<String>()
        sources.forEach { file ->
            val source = file.readText()
            listOf("rounded", "ripple").forEach { name ->
                calls(source, name).filter { it.second.size >= 2 }.forEach { (line, args) ->
                    literals(args.last()).filter { it !in Design.RADII }.forEach { outside += "${file.name}:$line arrondi $it" }
                }
            }
            Regex("cornerRadius = (?:\\w+\\.)?dp\\((\\d+)\\)").findAll(source).forEach { match ->
                val radius = match.groupValues[1].toInt()
                if (radius !in Design.RADII) {
                    outside += "${file.name}:${source.substring(0, match.range.first).count { it == '\n' } + 1} arrondi $radius"
                }
            }
        }
        assertTrue("Arrondis hors échelle (${Design.RADII} ou PILL) : $outside", outside.isEmpty())
    }
}
