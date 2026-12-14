package fr.digtube

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CacheCleanupTest {
    private val day = 24 * 60 * 60_000L

    @Test fun findsOnlyFilesOlderThanTheLimit() {
        val dir = Files.createTempDirectory("cache").toFile()
        val now = 100 * day
        val old = File(dir, "old.json").apply { writeText("x"); setLastModified(now - 8 * day) }
        File(dir, "recent.json").apply { writeText("x"); setLastModified(now - day) }
        File(dir, "sub").mkdirs()
        assertEquals(listOf(old), CacheCleanup.expired(dir, now, 7 * day))
        dir.deleteRecursively()
    }

    @Test fun runsAtMostOncePerDay() {
        val now = 100 * day
        assertTrue(CacheCleanup.due(0, now))
        assertFalse(CacheCleanup.due(now - day / 2, now))
        assertTrue(CacheCleanup.due(now - day - 1, now))
        assertTrue(CacheCleanup.due(now + 60_000, now)) // horloge du téléphone reculée
    }
}
