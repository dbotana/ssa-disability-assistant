package org.ssa.assistant.app

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.ssa.assistant.core.app.CaptureBuffer
import org.ssa.assistant.core.json.Json
import org.ssa.assistant.core.turn.TurnController
import kotlin.math.abs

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
 *   adapter does. The plan keeps thresholds as per-platform data, to be
 *   re-measured on real phones (the pilot's block B).
 *
 * Without the microphone permission, [startRecording] asks for it through
 * [requestPermission] and records nothing: the turn hears an empty capture.
 */
class AndroidAudio(
    private val speech: AndroidSpeech,
    private val buffer: CaptureBuffer,
    private val hasPermission: () -> Boolean,
    private val requestPermission: suspend () -> Unit,
) : TurnController.AudioPort {

    /**
     * One capture's state. The reader thread writes [chunks], [count] and
     * [peak]; the main thread reads them only after joining that thread. A
     * cancelled capture's thread can never write into the next capture.
     */
    private class Capture(val record: AudioRecord, val startedAt: Long) {
        val chunks = ArrayList<ShortArray>()
        var count = 0
        var peak = 0f
        @Volatile var running = true
        var reader: Thread? = null
    }

    private var current: Capture? = null

    private var lastDurationMs = 0
    private var lastHadSpeech = false
    private var lastPeak = 0.0

    override suspend fun startRecording(options: Json.Obj) {
        if (speech.isSpeaking()) speech.cancel()
        buffer.clear()
        if (current != null) return
        if (!hasPermission()) {
            requestPermission()
            return
        }
        val opened = open() ?: return
        val capture = Capture(opened, SystemClock.elapsedRealtime())
        try {
            opened.startRecording()
        } catch (e: IllegalStateException) {
            opened.release()
            return
        }
        current = capture
        capture.reader = Thread({ readLoop(capture) }, "capture").apply { start() }
    }

    override suspend fun stopRecording(): TurnController.Blob {
        val capture = current ?: return TurnController.Blob(0, null).also { remember(0, false, 0.0) }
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
            if (capture.count + n > MAX_SAMPLES) break
            for (j in 0 until n) {
                val a = abs(chunk[j] / 32768f)
                if (a > capture.peak) capture.peak = a
            }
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
         * A bound on memory, not on the answer: 65 s, just over the digit
         * mode's 60 s cap (`TurnController.DIGIT_MAX_CAPTURE_MS`). Whisper
         * itself takes 30 s; `CaptureBuffer` refuses longer captures.
         */
        const val MAX_SAMPLES = RATE * 65
    }
}
