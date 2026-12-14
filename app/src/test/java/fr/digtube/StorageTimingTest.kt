package fr.digtube

import org.junit.Assert.*
import org.junit.Test

class StorageTimingTest {
    @Test fun computesAverageAndMaximumInMilliseconds() {
        val stat = StorageTiming("Ajout à l’historique", 4, totalMicros = 10_000, maxMicros = 6_500, onMain = 3)
        assertEquals(2.5, stat.averageMs, 1e-9)
        assertEquals(6.5, stat.maxMs, 1e-9)
    }

    @Test fun everyOperationHasAFrenchName() {
        assertEquals(6, StorageTiming.OPERATIONS.size)
        assertTrue(StorageTiming.OPERATIONS.all { (key, name) -> key.isNotBlank() && name.isNotBlank() })
    }
}
