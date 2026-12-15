package fr.digtube

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CacheCleanupTest {
    private val day = 24 * 60 * 60_000L

    @Test fun budgetIncludesAllImageFamiliesAndDirectPlayback() {
        MediaBudget.entries.forEach { budget ->
            val total = ImageKind.entries.sumOf { budget.cap(it) } + budget.videoBytes
            assertEquals(budget.bytes, total)
        }
    }

    @Test fun treatsManualRefreshAndRecentInterestAsPriorities() {
        fun minutes(manual: Boolean = false, favourite: Boolean = false, followed: Boolean = false,
                    views: Int = 0, date: String = "") =
            checkInterval(manual, favourite, followed, views, date, 200 * day) / 60_000
        assertEquals(5L, minutes(manual = true))
        assertEquals(15L, minutes(favourite = true, views = 3))
        assertEquals(30L, minutes(views = 2))
        assertEquals(120L, minutes(followed = true))
        assertEquals(360L, minutes())
        assertEquals(1440L, minutes(date = "1970-01-01T00:00:00Z"))
    }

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
