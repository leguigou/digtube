package fr.digtube

import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

internal val initialDataAssignment =
    Regex("""(?:\bvar\s+ytInitialData|\bwindow\s*\[\s*["']ytInitialData["']\s*])\s*=\s*(?=[{'"])""")

internal fun initialPageData(page: String): JSONObject? {
    val start = initialDataAssignment.find(page)?.range?.last?.plus(1) ?: return null
    return try {
        if (page[start] == '{') JSONTokener(page.substring(start)).nextValue() as? JSONObject
        else {
            val literal = initialDataLiteral(page, start) ?: return null
            (JSONTokener(literal).nextValue() as? String)?.let(::JSONObject)
        }
    } catch (_: JSONException) {
        null
    }
}

/** Normalise les échappements JavaScript du JSON mobile en parcourant une seule fois son littéral. */
private fun initialDataLiteral(page: String, start: Int): String? {
    val quote = page[start]
    val literal = StringBuilder().append(quote)
    var index = start + 1
    while (index < page.length) {
        val character = page[index++]
        literal.append(character)
        if (character == quote) return literal.toString()
        if (character != '\\') continue
        if (index >= page.length) break
        val escape = page[index++]
        if (escape == 'x' && index + 1 < page.length &&
            page[index].digitToIntOrNull(16) != null && page[index + 1].digitToIntOrNull(16) != null) {
            literal.append("u00").append(page, index, index + 2)
            index += 2
        } else {
            literal.append(escape)
        }
    }
    return null
}
