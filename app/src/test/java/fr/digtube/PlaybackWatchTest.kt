package fr.digtube

import fr.digtube.PlaybackWatch.State
import org.junit.Assert.*
import org.junit.Test

class PlaybackWatchTest {
    @Test fun resumeKeepsPausedPositionAndClearsAtEnd() {
        val watch = PlaybackWatch()
        watch.accept(State.STOP, 0.0, 0.0, 120.0, 1.0)
        assertNull(watch.resumePosition)
        watch.accept(State.PLAYING, 1.0, 42.0, 120.0, 1.0)
        watch.accept(State.STOP, 1.5, 42.8, 120.0, 1.0)
        watch.interrupt()
        assertEquals(42, watch.resumePosition)
        watch.updateResume(Double.NaN, 120.0)
        assertEquals(42, watch.resumePosition)
        watch.accept(State.ENDED, 2.0, 119.5, 120.0, 1.0)
        watch.accept(State.STOP, 2.5, 119.5, 120.0, 1.0)
        assertEquals(0, watch.resumePosition)
        watch.accept(State.PLAYING, 3.0, 12.0, 120.0, 1.0)
        assertEquals(12, watch.resumePosition)
    }

    @Test fun skipsAndPausedTimeDoNotCountAsCoverage() {
        val watch = PlaybackWatch()
        watch.accept(State.PLAYING, 0.0, 0.0, 60.0, 1.0)
        watch.accept(State.SAMPLE, .5, .5, 60.0, 1.0)
        watch.accept(State.STOP, .6, .6, 60.0, 1.0)
        watch.accept(State.PLAYING, 25.0, 59.0, 60.0, 1.0)
        watch.accept(State.SAMPLE, 25.5, 59.5, 60.0, 1.0)
        watch.accept(State.ENDED, 26.0, 60.0, 60.0, 1.0)
        val result = watch.result()
        assertEquals(1.6, result.seconds, .001)
        assertEquals(1.6 / 60, result.coverage, .001)
        assertTrue(result.quickSkip)
    }

    @Test fun bufferingAndBackgroundBreakContinuity() {
        val watch = PlaybackWatch()
        watch.accept(State.STOP, 0.0, 0.0, 5.0, 1.0)
        assertFalse(watch.started)
        watch.accept(State.PLAYING, 1.0, 0.0, 5.0, 1.0)
        watch.accept(State.SAMPLE, 1.5, .5, 5.0, 1.0)
        watch.interrupt()
        watch.accept(State.SAMPLE, 2.0, 1.0, 5.0, 1.0)
        watch.accept(State.SAMPLE, 2.5, 1.5, 5.0, 1.0)
        assertEquals(1.0, watch.result().seconds, .001)
    }

    @Test fun repeatedCoverageIsCountedOnceAndOnlyATapMarksAReplay() {
        val watch = PlaybackWatch()
        fun lap(start: Double) {
            watch.accept(State.PLAYING, start, 0.0, 2.0, 2.0)
            watch.accept(State.SAMPLE, start + .5, 1.0, 2.0, 2.0)
            watch.accept(State.ENDED, start + 1, 2.0, 2.0, 2.0)
        }
        lap(0.0)
        lap(1.5)
        assertEquals(0, watch.result().replays)
        watch.touch(3.0)
        lap(3.1)
        assertEquals(1, watch.result().replays)
        assertEquals(1.0, watch.result().coverage, .001)
        assertEquals(3.0, watch.result().seconds, .001)
    }
}
