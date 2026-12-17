package fr.digtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FrameTimesTest {
    @Test fun reuseAlreadyDecodedTargetOnlyInTheRightDirection() {
        val frames = FrameTimes()
        assertEquals(true, frames.matchesTarget(7_007_000, 7007, 7_048_708, -1))
        assertEquals(false, frames.matchesTarget(7_048_708, 7007, 7_048_708, -1))
        assertEquals(false, frames.matchesTarget(7_007_000, 7007, 7_048_708, 1))
        assertEquals(false, frames.matchesTarget(-1, 0, 0, -1))
    }

    @Test fun reverseDoesNotCrossHolesOrAccelerateRetries() {
        val frames = FrameTimes()
        frames.observe(900_000)
        assertNull(frames.previous(1_000_000, 33_333))
        assertEquals(958L, frames.earlierMs(1_000_000, 966, 33_333, 0))
        assertNull(frames.earlierMs(1_000_000, 942, 33_333, 3))
        assertNull(frames.earlierMs(5_000, 0, 33_333, 0))
    }

    @Test
    fun captureKeepsVisibleFrameWhileDecoderPreloadsAnother() {
        val frames = FrameTimes()
        assertNull(frames.visibleUs(null, -1, false))
        frames.observe(6_756_750)
        assertEquals(6_756_750L, frames.visibleUs(null, 6_756_750, false))
        assertNull(frames.visibleUs(null, 6_756_750, true))
        frames.observe(6_798_458)
        assertEquals(6_756_750L, frames.visibleUs(6_756_750, 6_756_750, true))
        assertNull(frames.visibleUs(null, 6_756_750, false))
    }

    @Test
    fun usesActualTimesForVariableRateFrames() {
        val frames = FrameTimes()
        listOf(2_001_122L, 2_031_500L, 2_104_688L, 2_121_012L).forEach(frames::observe)

        assertEquals(2_104_688L, frames.previous(2_121_012, 33_333))
        assertEquals(2_031_500L, frames.previous(2_104_688, 33_333))
        assertEquals(2_105L, frames.afterMs(2_104_688))
        assertEquals(2_104L, frames.atMs(2_104_688))
    }

    @Test
    fun doesNotUseFarAwayFramesFromAnEarlierSeek() {
        val frames = FrameTimes()
        frames.observe(3_000_000)
        frames.observe(12_000_000)
        assertNull(frames.previous(12_000_000, 33_333))
    }

    @Test
    fun limitsRetainedTimestamps() {
        val frames = FrameTimes()
        repeat(250) { frames.observe(it * 33_333L) }
        assertNull(frames.previous(10 * 33_333L, 33_333))
        assertEquals(248L * 33_333, frames.previous(frames.latest, 33_333))
    }
}
