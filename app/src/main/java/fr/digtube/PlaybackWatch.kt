package fr.digtube

import java.util.TreeMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

internal data class PlaybackResult(val seconds: Double, val duration: Double, val coverage: Double, val replays: Int) {
    val quickSkip: Boolean
        get() = duration >= 5 && seconds < min(3.0, duration * .2) && coverage < .25

    val interest: Double
        get() {
            if (quickSkip || duration <= 0) return 0.0
            val progress = if (duration <= 180) coverage else max(coverage, .6 * (seconds / 180).coerceAtMost(1.0))
            return (.8 * sqrt(progress) + .1 * replays.coerceAtMost(2)).coerceIn(0.0, 1.0)
        }
}

/** Compte les intervalles réellement lus, y compris si la lecture a repris au milieu de la vidéo. */
internal class PlaybackWatch {
    enum class State { PLAYING, SAMPLE, STOP, ENDED }

    private data class Point(val time: Double, val position: Double, val rate: Double)

    private val ranges = TreeMap<Double, Double>()
    private var covered = 0.0
    private var duration = 0.0
    private var seconds = 0.0
    private var last: Point? = null
    private var endedAt: Double? = null
    private var replayTapAt: Double? = null
    private var replayPending = false
    private var replays = 0
    var started = false
        private set
    var resumePosition: Int? = null
        private set
    private var resumeEnded = false

    fun touch(time: Double) {
        if (endedAt != null) replayTapAt = time
    }

    fun interrupt() {
        last = null
        endedAt = null
        replayTapAt = null
        replayPending = false
    }

    fun accept(state: State, time: Double, position: Double, length: Double, rate: Double) {
        if (!time.isFinite() || !length.isFinite() || length <= 0 || !position.isFinite() ||
            position !in 0.0..(length + .5) || !rate.isFinite() || rate !in .25..4.0) {
            interrupt()
            return
        }

        val point = Point(time, position.coerceAtMost(length), rate)
        if (state == State.PLAYING || state == State.SAMPLE) {
            started = true
            duration = if (duration == 0.0) length else max(duration, length)
        }
        if (!started) return
        if (state == State.PLAYING || state == State.SAMPLE) resumeEnded = false
        updateResume(position, length, state == State.ENDED)

        if (state == State.PLAYING) {
            val end = endedAt
            val tap = replayTapAt
            replayPending = point.position < 1.5 && end != null && tap != null && tap >= end && time - tap in 0.0..2.0
            endedAt = null
            replayTapAt = null
        }
        last?.let { previous ->
            val elapsed = point.time - previous.time
            val forward = point.position - previous.position
            val expected = elapsed * previous.rate
            // Une discontinuité de position est un saut. Une suspension de la page crée une nouvelle mesure.
            if (elapsed in 0.01..1.6 && forward > 0 && abs(forward - expected) <= .30 + expected * .22) {
                seconds += min(elapsed, forward / previous.rate)
                cover(previous.position, point.position)
                if (replayPending && point.position >= min(1.0, length * .2)) {
                    replays++
                    replayPending = false
                }
            } else if (forward < -.05 || forward > expected + .4) {
                replayPending = false
            }
        }
        last = when (state) {
            State.PLAYING, State.SAMPLE -> point
            State.STOP, State.ENDED -> null
        }
        if (state == State.ENDED && point.position >= length - 1.0) endedAt = time
    }

    fun result(): PlaybackResult =
        PlaybackResult(seconds, duration, if (duration > 0) (covered / duration).coerceIn(0.0, 1.0) else 0.0, replays)

    fun updateResume(position: Double, length: Double, ended: Boolean = false) {
        if (!started || !position.isFinite() || !length.isFinite() || length <= 0 ||
            position !in 0.0..(length + .5)) return
        // Zéro désigne un point à retirer. Avant le premier signal valide, null préserve la sauvegarde précédente.
        if (ended) resumeEnded = true
        resumePosition = if (resumeEnded || position < 5 || position >= length) 0 else position.toInt()
    }

    private fun cover(from: Double, to: Double) {
        var start = from
        var end = to
        val before = ranges.floorEntry(start)
        if (before != null && before.value >= start) {
            start = before.key
            end = max(end, before.value)
            covered -= before.value - before.key
            ranges.remove(before.key)
        }
        while (true) {
            val next = ranges.ceilingEntry(start) ?: break
            if (next.key > end) break
            end = max(end, next.value)
            covered -= next.value - next.key
            ranges.remove(next.key)
        }
        ranges[start] = end
        covered += end - start
    }
}
