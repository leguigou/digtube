package fr.digtube

import java.text.Normalizer

/** Index local des noms, indépendant du nombre de lignes déjà affichées. */
internal class SubscriptionIndex(private val ordered: List<Channel>) {
    private val marks = Regex("\\p{M}+")
    private fun key(text: String) = Normalizer.normalize(text.trim().removePrefix("@").lowercase(), Normalizer.Form.NFD)
        .replace(marks, "")

    private val entries = ordered.map { it to key(it.name) }

    fun matches(query: String): List<Channel> {
        val term = key(query)
        if (term.isEmpty()) return ordered
        val (prefix, other) = entries.filter { term in it.second }.partition { it.second.startsWith(term) }
        return (prefix + other).map { it.first }
    }
}
