package fr.digtube

import org.junit.Assert.assertEquals
import org.junit.Test

class SubscriptionIndexTest {
    @Test fun searchesAllBatchesAndRanksPrefixesFirst() {
        val channels = List(55) { Channel("$it", "Chaîne $it") } +
            listOf(Channel("a", "Mon vélo"), Channel("b", "Vélo Paris"), Channel("c", "Velo Lyon"))
        val index = SubscriptionIndex(channels)
        assertEquals(channels, index.matches("  "))
        assertEquals(listOf("b", "c", "a"), index.matches(" @VELO ").map { it.id })
        assertEquals(listOf(channels[54]), index.matches("chaine 54"))
        assertEquals(emptyList<Channel>(), index.matches("introuvable"))
    }
}
