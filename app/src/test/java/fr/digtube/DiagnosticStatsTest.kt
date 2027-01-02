package fr.digtube

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DiagnosticStatsTest {
    @Test fun timingAndCacheSurviveRestart() {
        val stats = DiagnosticStats()
        assertFalse(stats.snapshot().has("imageHitPercent"))
        stats.add("imageMemory", 2)
        stats.add("imageDisk")
        stats.add("imageMiss")
        stats.duration("ranking", 10.0)
        stats.duration("ranking", Double.NaN)
        val restored = DiagnosticStats(stats.snapshot())
        restored.duration("ranking", 30.0)
        val report = restored.snapshot()
        assertEquals(75.0, report.getDouble("imageHitPercent"), .01)
        val metric = report.getJSONObject("timingsMs").getJSONObject("ranking")
        assertEquals(2, metric.getInt("count"))
        assertEquals(20.0, metric.getDouble("mean"), .01)
        assertEquals(30.0, metric.getDouble("max"), .01)
    }

    @Test fun framesUseTheirOwnDeadlineAndIgnoreMissingMeasurements() {
        val stats = DiagnosticStats()
        stats.frame(-1, 16_000_000, 0, true)
        stats.frame(12_000_000, 16_000_000, 0, false)
        stats.frame(12_000_000, 8_000_000, 3, true)
        stats.frame(750_000_000, 16_000_000, 0, false)
        val counts = stats.snapshot().getJSONObject("counts")
        assertEquals(3, counts.getInt("uiFrames"))
        assertEquals(2, counts.getInt("slowUiFrames"))
        assertEquals(1, counts.getInt("slowScrollFrames"))
        assertEquals(1, counts.getInt("frozenUiFrames"))
        assertEquals(3, counts.getInt("missingFrameReports"))
    }

    @Test fun keepsFourteenDailySamplesAndPeakMemory() {
        val stats = DiagnosticStats()
        for (day in 10..25) stats.sample(day.toLong(), "2026-10-$day", JSONObject().put("images", day))
        stats.sample(5, "2026-10-25", JSONObject().put("images", 99))
        val report = stats.snapshot()
        val days = report.getJSONObject("storageBytes")
        assertEquals(14, days.length())
        assertFalse(days.has("2026-10-11"))
        assertEquals(99, days.getJSONObject("2026-10-25").getInt("images"))
        assertEquals(25, report.getJSONObject("counts").getInt("peakPssKiB"))
    }

    @Test fun updateStartsFromEmptyMeasures() {
        val saved = DiagnosticStats().apply { add("uiFrames", 5) }.snapshot().toString()
        fun frames(savedVersion: Long) = restoredStats(saved, savedVersion, 134).snapshot().getJSONObject("counts").optLong("uiFrames")
        assertEquals(5, frames(134))
        assertEquals(0, frames(133))
        // Mesures d’avant l’enregistrement du numéro de version.
        assertEquals(0, frames(0))
        assertEquals(0, restoredStats("illisible", 134, 134).snapshot().getJSONObject("counts").length())
    }
}
