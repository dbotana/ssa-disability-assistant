package org.ssa.assistant.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The app's own speech wiring, inside the app process (the English pilot's
 * block A; block B, a voice answer on a phone, still needs a microphone):
 *
 * - Whisper as the app builds it: the APK's pinned assets copied to
 *   `noBackupFilesDir`, re-checked against SHA256SUMS, opened with ONNX
 *   Runtime, and run on two of the fixture WAVs from `tests/fixtures/speech`.
 * - TextToSpeech as the app sets it up: a voice is chosen, and it needs no
 *   network.
 */
@RunWith(AndroidJUnit4::class)
class AppModelsTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun wav(name: String): FloatArray {
        val bytes = AppModelsTest::class.java.classLoader!!.getResourceAsStream("fixtures/speech/$name")
            ?.use { it.readBytes() } ?: throw AssertionError("fixture $name is missing")
        return readWav16k(bytes)
    }

    @Test
    fun whisperFromTheApksPinnedAssetsTranscribesTheFixtures() = runBlocking {
        val transcriber = WhisperAssets.transcriber(context)
        val hospital = transcriber.transcribe(wav("text-hospital.wav"), "en").lowercase()
        assertTrue("text-hospital.wav: \"$hospital\"", "maine medical center" in hospital)
        val yes = transcriber.transcribe(wav("yes.wav"), "en").lowercase()
        assertTrue("yes.wav: \"$yes\"", "yes" in yes)
    }

    @Test
    fun theSpokenVoiceIsOffline() {
        lateinit var speech: AndroidSpeech
        InstrumentationRegistry.getInstrumentation().runOnMainSync { speech = AndroidSpeech(context) }
        try {
            val available = runBlocking { speech.isAvailable() }
            assertTrue("no offline English voice on this device", available)
            val voice = speech.selectedVoice()
            assertNotNull(voice)
            assertFalse("${voice!!.name} needs the network", voice.isNetworkConnectionRequired)
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { speech.shutdown() }
        }
    }
}

/** A 16 kHz mono 16-bit WAV, read as `:models`' test `readWav16k` reads the fixtures. */
private fun readWav16k(bytes: ByteArray): FloatArray {
    fun ascii(offset: Int, length: Int) = String(bytes, offset, length, Charsets.US_ASCII)
    fun u16(offset: Int) = (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
    fun u32(offset: Int) = u16(offset) or (u16(offset + 2) shl 16)
    require(ascii(0, 4) == "RIFF" && ascii(8, 4) == "WAVE") { "not a RIFF/WAVE file" }
    var offset = 12
    var rate = 0
    while (offset + 8 <= bytes.size) {
        val id = ascii(offset, 4)
        val size = u32(offset + 4)
        val body = offset + 8
        when (id) {
            "fmt " -> rate = u32(offset + 12)
            "data" -> {
                require(rate == 16000) { "WAV sample rate is $rate, expected 16000" }
                return FloatArray(size / 2) { i ->
                    val raw = u16(body + 2 * i)
                    ((if (raw >= 0x8000) raw - 0x10000 else raw) / 32768.0).toFloat()
                }
            }
        }
        offset = body + size + (size and 1)
    }
    throw IllegalArgumentException("WAV has no data chunk")
}
