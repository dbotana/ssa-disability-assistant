package org.ssa.assistant.core

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import org.ssa.assistant.core.golden.runTestBlocking
import org.ssa.assistant.core.turn.AutoStop
import org.ssa.assistant.core.turn.CaptureOptions
import org.ssa.assistant.core.turn.watchForAutoStop

/**
 * The phone adapters' shared end-of-speech gate: a port of `watchLevels`' arm,
 * silence and hard stop from `src/audio.js`. The adapters measure the level;
 * these tests drive the gate directly with a fake clock.
 */
class AutoStopTest {

    @Test
    fun silenceNeverArmsAndTheHardStopEndsIt() {
        var t = 0L
        val gate = AutoStop(1_200, 30_000) { t }
        for (ms in 0 until 30_000 step 100) {
            t = ms.toLong()
            assertFalse(gate.feed(0.0), "no speech at $t ms")
        }
        t = 30_000L
        assertTrue(gate.feed(0.0), "hard stop at maxMs")
    }

    @Test
    fun theDefaultWindowStartsAtTheFirstQuietFeed() {
        var t = 0L
        val gate = AutoStop(1_200, 30_000) { t }
        t = 0L
        assertFalse(gate.feed(0.5))
        t = 100L
        assertFalse(gate.feed(0.0))
        t = 1_200L
        assertFalse(gate.feed(0.0), "only 1100 ms of quiet so far")
        t = 1_300L
        assertFalse(gate.feed(0.0), "1200 ms is not more than the window")
        t = 1_301L
        assertTrue(gate.feed(0.0), "1201 ms of quiet")
    }

    @Test
    fun digitWindowSurvivesAPauseBetweenGroups() {
        var t = 0L
        val gate = AutoStop(3_000, 30_000) { t }
        t = 0L
        assertFalse(gate.feed(0.5))
        t = 100L
        assertFalse(gate.feed(0.0))
        t = 3_000L
        assertFalse(gate.feed(0.0), "2900 ms of quiet")
        t = 3_101L
        assertTrue(gate.feed(0.0), "3001 ms of quiet")
    }

    @Test
    fun aSlowDigitSpeakerResetsTheQuietClockOnEachGroup() {
        var t = 0L
        val gate = AutoStop(3_000, 30_000) { t }
        t = 0L
        assertFalse(gate.feed(0.5))
        for (ms in 100..2_500 step 100) {
            t = ms.toLong()
            assertFalse(gate.feed(0.0), "first group's pause at $t ms")
        }
        t = 2_600L
        assertFalse(gate.feed(0.5))
        for (ms in 2_700..5_400 step 100) {
            t = ms.toLong()
            assertFalse(gate.feed(0.0), "second group's pause at $t ms")
        }
        t = 5_500L
        assertFalse(gate.feed(0.5))
        t = 8_500L
        assertFalse(gate.feed(0.0), "the quiet clock starts at this feed")
        t = 11_500L
        assertFalse(gate.feed(0.0), "3000 ms is not more than the window")
        t = 11_501L
        assertTrue(gate.feed(0.0), "the last group really ended")
    }

    @Test
    fun continuousSpeechStillStopsAtMaxMs() {
        var t = 0L
        val gate = AutoStop(1_200, 30_000) { t }
        for (ms in 0 until 30_000 step 100) {
            t = ms.toLong()
            assertFalse(gate.feed(0.5), "speech at $t ms")
        }
        t = 30_000L
        assertTrue(gate.feed(0.5), "maxMs wins over speech")
    }

    @Test
    fun theWatcherNeedsAutoStopAndAnOpenCapture() = runTestBlocking {
        assertFalse(
            watchForAutoStop(CaptureOptions(autoStop = false), { 0.0 }, { true }),
            "no watcher when autoStop is off"
        )
        assertFalse(
            watchForAutoStop(CaptureOptions(autoStop = true), { 0.0 }, { false }),
            "a closed capture never auto-stops"
        )
    }

    @Test
    fun theWatcherEndsAfterSustainedSilence() = runTestBlocking {
        var polls = 0
        val ended = watchForAutoStop(
            CaptureOptions(autoStop = true, silenceMs = 200, maxMs = 1_000),
            level = { if (polls++ < 2) 0.5 else 0.0 },
            isOpen = { true },
        )
        assertTrue(ended, "two loud polls then quiet must end the capture")
    }
}
