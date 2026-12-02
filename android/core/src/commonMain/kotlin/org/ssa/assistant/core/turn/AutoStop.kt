package org.ssa.assistant.core.turn

import kotlinx.coroutines.delay
import kotlin.time.TimeSource

// Mirrors src/audio.js watchLevels and its hard stop: arm once the level goes
// above SPEECH_RMS, end silenceMs after the last level above it, and end at
// maxMs whatever the level. The adapters measure the level (RMS, 0..1) and own
// the callback. The threshold is the web's; phones re-measure it (block B).
const val SPEECH_RMS = 0.045
const val AUTO_STOP_POLL_MS = 100L

private val origin = TimeSource.Monotonic.markNow()

/** Milliseconds since this process first asked: a monotonic clock for AutoStop. */
fun monotonicMs(): Long = origin.elapsedNow().inWholeMilliseconds

class AutoStop(
    private val silenceMs: Int,
    private val maxMs: Int,
    private val now: () -> Long = ::monotonicMs,
) {
    private val startedAt = now()
    private var armed = false
    private var quietSince = -1L

    /** Feed the current level; true when the capture should end now. */
    fun feed(rms: Double): Boolean {
        val t = now()
        if (t - startedAt >= maxMs) return true
        if (rms > SPEECH_RMS) { armed = true; quietSince = -1L; return false }
        if (!armed) return false
        if (quietSince < 0) quietSince = t
        return t - quietSince > silenceMs
    }
}

/**
 * Poll [level] every AUTO_STOP_POLL_MS while [isOpen]. Returns true when the
 * capture should end; false when it was closed some other way or autoStop is
 * off. It never calls onAutoStop itself: the adapter launches that in a fresh
 * coroutine, because stopRecording cancels the watcher job.
 */
suspend fun watchForAutoStop(
    options: CaptureOptions,
    level: () -> Double,
    isOpen: () -> Boolean,
    now: () -> Long = ::monotonicMs,
): Boolean {
    if (!options.autoStop) return false
    val gate = AutoStop(options.silenceMs, options.maxMs, now)
    while (isOpen()) {
        delay(AUTO_STOP_POLL_MS)
        if (!isOpen()) return false
        if (gate.feed(level())) return true
    }
    return false
}
