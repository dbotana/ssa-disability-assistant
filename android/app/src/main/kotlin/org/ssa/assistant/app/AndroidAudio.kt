package org.ssa.assistant.app

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.ssa.assistant.core.app.CaptureBuffer
import org.ssa.assistant.core.turn.CaptureOptions
import org.ssa.assistant.core.turn.TurnController
import org.ssa.assistant.core.turn.watchForAutoStop
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * `TurnController.AudioPort` over [AudioRecord] at 16 kHz mono (mirror plan,
 * Step 5: "Capture: AudioRecord at 16 kHz"), the Android twin of
 * `IosAudioPort` and the Swift `CaptureAdapter`.
 *
 * - 16-bit PCM, which every device supports, converted to float in [-1, 1],
 *   the samples `:models`' `WhisperTranscriber` reads. The finished capture
 *   goes into [CaptureBuffer]; nothing is written to disk.
 * - The source is `VOICE_RECOGNITION`: tuned for recognition, with the
 *   device's own processing kept to a minimum.
 * - Half-duplex: speech is stopped before the microphone opens.
 * - The peak and the speech flag use `core`'s `QUIET_PEAK` (0.05), as the iOS
 *   adapter does. Hands-free end-of-speech uses `core`'s `AutoStop` gate on
 *   the RMS of each chunk. Both thresholds are the web's numbers, to be
 *   re-measured on real phones (the pilot's block B).
 *
 * Without the microphone permission, a Talk press asks for it and records
 * nothing, as before. A hands-free capture waits for the dialog's answer: if
 * it is allowed the capture opens, otherwise it throws so the turn can say
 * the microphone is unavailable.
 */
class AndroidAudio(
    private val speech: AndroidSpeech,
    private val buffer: CaptureBuffer,
    private val hasPermission: () -> Boolean,
    private val requestPermission: suspend (wait: Boolean) -> Boolean,
    private val scope: CoroutineScope,
) : TurnController.AudioPort {

    /**
     * One capture's state. The reader thread writes [chunks], [count], [peak]
     * and [level]; the main thread reads them only after joining that thread.
     * A cancelled capture's thread can never write into the next capture.
     */
    private class Capture(val record: AudioRecord, val startedAt: Long, val limit: Int) {
        val chunks = ArrayList<ShortArray>()
        var count = 0
        var peak = 0f
        @Volatile var level = 0.0
        @Volatile var running = true
        var reader: Thread? = null
    }

    private var current: Capture? = null
    private var watcher: Job? = null
    private var handsFreeLimit = 0

    private var lastDurationMs = 0
    private var lastHadSpeech = false
    private var lastPeak = 0.0

    override suspend fun startRecording(options: CaptureOptions) {
        if (speech.isSpeaking()) speech.cancel()
        buffer.clear()
        if (current != null) return
        if (!hasPermission()) {
            // Talk: unchanged, the press that asked records nothing.
            if (!options.autoStop) {
                requestPermission(false)
                return
            }
            // Hands-free waits for the dialog, as the web's getUserMedia does.
            if (!requestPermission(true) || !hasPermission()) {
                throw IllegalStateException("microphone not allowed")
            }
        }
        val opened = open()
            ?: if (options.autoStop) throw IllegalStateException("microphone unavailable") else return
        // A hands-free capture keeps at most maxMs of samples: Whisper's window
        // is 30 s and CaptureBuffer refuses anything over 480,000 samples.
        handsFreeLimit = if (options.autoStop) {
            minOf(MAX_SAMPLES, (options.maxMs.toLong() * RATE / 1000).toInt())
        } else 0
        val capture = Capture(opened, SystemClock.elapsedRealtime(), if (options.autoStop) handsFreeLimit else MAX_SAMPLES)
        try {
            opened.startRecording()
        } catch (e: IllegalStateException) {
            opened.release()
            if (options.autoStop) throw IllegalStateException("microphone unavailable", e)
            return
        }
        current = capture
        capture.reader = Thread({ readLoop(capture) }, "capture").apply { start() }
        if (options.autoStop) {
            watcher = scope.launch {
                if (watchForAutoStop(options, { capture.level }, { current === capture })) {
                    watcher = null
                    // A fresh coroutine: stopRecording() cancels `watcher`,
                    // never the callback it just launched.
                    scope.launch { options.onAutoStop?.invoke() }
                }
            }
        }
    }

    override suspend fun stopRecording(): TurnController.Blob {
        val capture = current ?: return TurnController.Blob(0, null).also { remember(0, false, 0.0) }
        watcher?.cancel()
        watcher = null
        current = null
        val elapsed = (SystemClock.elapsedRealtime() - capture.startedAt).toInt()
        capture.running = false
        withContext(Dispatchers.IO) { capture.reader?.join() }
        closeRecord(capture.record)

        val samples = FloatArray(capture.count)
        var i = 0
        for (chunk in capture.chunks) for (s in chunk) samples[i++] = s / 32768f
        val hadSpeech = capture.peak >= TurnController.QUIET_PEAK
        buffer.put(samples, hadSpeech, capture.peak.toDouble())
        remember(elapsed, hadSpeech, capture.peak.toDouble())
        // `sendAudio` rejects a blob under 800 *bytes*, as the web measures a
        // recording; these are float32 samples, four bytes each (IosAudioPort).
        return TurnController.Blob(buffer.size * 4, null)
    }

    override fun cancelRecording() {
        abandon()
        buffer.clear()
    }

    override fun isRecording(): Boolean = current != null
    override fun lastCaptureDurationMs(): Int = lastDurationMs
    override fun lastCaptureHadSpeech(): Boolean = lastHadSpeech
    override fun lastCapturePeak(): Double = lastPeak

    /**
     * Let go of the microphone. The last finished capture stays in [buffer]:
     * the turn may still be transcribing it, as with the iOS `releaseMic`.
     */
    override fun releaseMic() = abandon()

    /** Stop and release a capture in progress, if any, without keeping its samples. */
    private fun abandon() {
        watcher?.cancel()
        watcher = null
        val capture = current ?: return
        current = null
        capture.running = false
        // stop() ends a blocked read() and release() makes the next one fail,
        // which ends the reader thread; it is not joined on the main thread.
        closeRecord(capture.record)
    }
    override fun earcon(name: String) {}

    private fun remember(durationMs: Int, hadSpeech: Boolean, peak: Double) {
        lastDurationMs = durationMs
        lastHadSpeech = hadSpeech
        lastPeak = peak
    }

    @SuppressLint("MissingPermission") // checked by hasPermission() before this runs
    private fun open(): AudioRecord? {
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return null
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(min, RATE / 5 * 2), // at least 200 ms of 16-bit samples
            )
        } catch (e: Exception) {
            return null
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return null
        }
        return record
    }

    private fun readLoop(capture: Capture) {
        val chunk = ShortArray(RATE / 10) // 100 ms
        while (capture.running) {
            val n = try {
                capture.record.read(chunk, 0, chunk.size)
            } catch (e: Exception) {
                -1
            }
            if (n <= 0) {
                if (n < 0) break
                continue
            }
            if (capture.count + n > capture.limit) break
            var sum = 0.0
            for (j in 0 until n) {
                val sample = chunk[j] / 32768f
                val a = abs(sample)
                if (a > capture.peak) capture.peak = a
                sum += sample.toDouble() * sample
            }
            capture.level = sqrt(sum / n)
            capture.chunks.add(chunk.copyOf(n))
            capture.count += n
        }
    }

    private fun closeRecord(source: AudioRecord) {
        try {
            source.stop()
        } catch (e: IllegalStateException) {
            // never started, or already stopped
        }
        source.release()
    }

    companion object {
        const val RATE = 16_000

        /**
         * A bound on memory for a Talk capture: 65 s. Hands-free keeps at most
         * `maxMs` of samples (30 s at Whisper's window), which is exactly
         * `CaptureBuffer.maxSamples`; a longer Talk capture is refused there.
         */
        const val MAX_SAMPLES = RATE * 65
    }
}
