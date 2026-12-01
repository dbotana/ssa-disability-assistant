package org.ssa.assistant.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.ssa.assistant.core.app.BufferedStt
import org.ssa.assistant.core.app.CaptureBuffer
import org.ssa.assistant.core.golden.runTestBlocking
import org.ssa.assistant.core.model.Transcriber
import org.ssa.assistant.core.schema.SchemaLoader
import org.ssa.assistant.core.turn.TurnController

/**
 * The Talk button's half of the Galaxy S22 follow-ups: a press core refuses
 * must not look like recording (`onTalkDown` says whether a capture began), a
 * backgrounded app records nothing, and a capture over 30 s gets the
 * "shorter parts" line instead of a generic error.
 */
class TalkDownTest {

    private class Noop : Transcriber {
        override suspend fun transcribe(samples: FloatArray, lang: String): String = ""
    }

    @Test
    fun talkDownSaysWhetherACaptureBegan() = runTestBlocking {
        val harness = TurnHarness(SchemaLoader.load(), this)
        val turn = harness.turn
        turn.start(TurnController.StartOptions(mode = "voice"))

        assertTrue(turn.onTalkDown(), "the first press begins a capture")
        assertTrue(harness.recording)
        assertFalse(turn.onTalkDown(), "a second press while recording is refused")

        turn.onTalkUp()
        assertFalse(harness.recording)
        turn.disableVoice()
        assertFalse(turn.onTalkDown(), "a disabled voice lane refuses the press")
    }

    @Test
    fun aBackgroundedAppRecordsAndSpeaksNothing() = runTestBlocking {
        val harness = TurnHarness(SchemaLoader.load(), this)
        val turn = harness.turn
        turn.start(TurnController.StartOptions(mode = "voice"))
        val before = harness.recordSpoken.size

        turn.onBackground()
        assertFalse(turn.onTalkDown(), "nothing is recorded while the app is away")
        assertEquals(before, harness.recordSpoken.size, "nothing is spoken while the app is away")
    }

    @Test
    fun aCaptureOverThirtySecondsGetsTheShorterPartsLine() = runTestBlocking {
        val buffer = CaptureBuffer()
        buffer.put(FloatArray(buffer.maxSamples + 1) { 0f }, hadSpeech = true, peak = 0.1)
        val error = assertFailsWith<TurnController.SttError> {
            BufferedStt(buffer, Noop()).transcribe(TurnController.Blob(1000, null))
        }
        assertEquals("too_long", error.kind)
    }
}
