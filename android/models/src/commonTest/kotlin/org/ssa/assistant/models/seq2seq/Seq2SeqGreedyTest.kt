package org.ssa.assistant.models.seq2seq

import org.ssa.assistant.models.onnx.BoolTensor
import org.ssa.assistant.models.onnx.FloatTensor
import org.ssa.assistant.models.onnx.LongTensor
import org.ssa.assistant.models.onnx.OnnxSession
import org.ssa.assistant.models.onnx.Tensor
import org.ssa.assistant.models.testing.ScriptedSession
import org.ssa.assistant.models.testing.mergedDecoderNames
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class Seq2SeqGreedyTest {
    private val names = mergedDecoderNames(LAYERS)
    private val inputNames = names.first + "encoder_attention_mask"
    private val outputNames = names.second
    private val decoderPresents = outputNames.filter { ".decoder." in it }
    private val hidden = FloatTensor(FloatArray(D_MODEL), longArrayOf(1, 1, D_MODEL.toLong()))
    private val extra = FloatTensor(FloatArray(D_MODEL), longArrayOf(1, D_MODEL.toLong()))

    @Test
    fun wiresThePromptCacheAndExtraFeeds() {
        val tokens = listOf(9, 4, EOS)
        val session = scriptedSession(tokens)
        val lengths = mutableListOf<Int>()
        val firstScores = mutableListOf<Float>()
        val loop = loop(session)
        val ids = loop.generate(
            prompt = listOf(PROMPT),
            encoderHiddenStates = hidden,
            extraFeeds = mapOf("extra_feed" to extra),
            processScores = { length, scores ->
                lengths += length
                if (length == 1) {
                    firstScores.addAll(scores.toList())
                    scores.fill(Float.NEGATIVE_INFINITY)
                    scores[9] = 0f
                }
            },
        )
        assertEquals(listOf(PROMPT.toLong(), 9L, 4L, EOS.toLong()), ids.toList())
        assertEquals(listOf(1, 2, 3), lengths)
        assertEquals(3, session.calls.size)
        assertTrue(firstScores[5] > firstScores[9], "the raw logit must favour 5 before forcing")
        assertEquals(1f, firstScores[9])
        assertTrue(firstScores[5].isFinite(), "processScores must see the raw scores")

        val first = session.calls[0]
        val promptIds = first.inputs["input_ids"] as LongTensor
        assertShape(promptIds, 1, 1)
        assertEquals(listOf(PROMPT.toLong()), promptIds.data.toList())
        assertEquals(listOf(false), (first.inputs["use_cache_branch"] as BoolTensor).data.toList())
        assertSame(hidden, first.inputs["encoder_hidden_states"])
        assertSame(extra, first.inputs["extra_feed"])
        for (i in 0 until LAYERS) {
            for (part in listOf("decoder.key", "decoder.value", "encoder.key", "encoder.value")) {
                val past = first.inputs["past_key_values.$i.$part"] as FloatTensor
                assertShape(past, 1, 2, 0, 4)
                assertEquals(0, past.data.size)
            }
        }
        assertEquals(outputNames, first.outputs)

        for (callIndex in 1..2) {
            val call = session.calls[callIndex]
            val oneId = call.inputs["input_ids"] as LongTensor
            assertShape(oneId, 1, 1)
            assertEquals(listOf(tokens[callIndex - 1].toLong()), oneId.data.toList())
            assertEquals(listOf(true), (call.inputs["use_cache_branch"] as BoolTensor).data.toList())
            assertSame(hidden, call.inputs["encoder_hidden_states"])
            assertSame(extra, call.inputs["extra_feed"])
            assertEquals(listOf("logits") + decoderPresents, call.outputs)

            for (i in 0 until LAYERS) {
                for (part in listOf("decoder.key", "decoder.value")) {
                    val present = "present.$i.$part"
                    val past = "past_key_values.$i.$part"
                    assertSame(
                        session.calls[callIndex - 1].result[present],
                        call.inputs[past],
                        "$past must be the previous step's $present",
                    )
                }
                for (part in listOf("encoder.key", "encoder.value")) {
                    val present = "present.$i.$part"
                    val past = "past_key_values.$i.$part"
                    assertSame(
                        first.result[present],
                        call.inputs[past],
                        "$past must stay at the first step's $present",
                    )
                }
            }
        }
    }

    @Test
    fun stopsAtEosWithoutAnotherCall() {
        val session = scriptedSession(listOf(EOS))
        val ids = loop(session).generate(listOf(PROMPT), hidden)
        assertEquals(listOf(PROMPT.toLong(), EOS.toLong()), ids.toList())
        assertEquals(1, session.calls.size)
    }

    @Test
    fun stopsAtMaxLengthIncludingThePrompt() {
        val session = scriptedSession(List(MAX_LENGTH) { 11 })
        val ids = loop(session).generate(listOf(PROMPT), hidden)
        assertEquals(MAX_LENGTH, ids.size)
        assertEquals(11L, ids.last())
        assertEquals(MAX_LENGTH - 1, session.calls.size)
    }

    @Test
    fun tiesKeepTheLowestIndex() {
        val session = ScriptedSession(inputNames, outputNames) { call, inputs, outputs ->
            val sequence = (inputs["input_ids"] as LongTensor).data.size
            val logits = FloatArray(sequence * VOCAB)
            val offset = (sequence - 1) * VOCAB
            if (call == 0) {
                logits[offset + 1] = 2f
                logits[offset + 5] = 2f
            } else {
                logits[offset + EOS] = 3f
            }
            resultWithPresents(logits, sequence, outputs)
        }
        val ids = loop(session).generate(listOf(PROMPT), hidden)
        assertEquals(listOf(PROMPT.toLong(), 1L, EOS.toLong()), ids.toList())
    }

    @Test
    fun namesTheMissingInputAndModel() {
        val missingStandard = inputNames.filter { it != "past_key_values.1.encoder.value" }
        val error = assertFailsWith<IllegalArgumentException> {
            loop(ScriptedSession(missingStandard, outputNames) { _, _, _ -> emptyMap() })
        }
        assertTrue("past_key_values.1.encoder.value" in (error.message ?: ""), error.message ?: "no message")
        assertTrue("NLLB" in (error.message ?: ""), error.message ?: "no message")

        val missingRequired = inputNames.filter { it != "encoder_attention_mask" }
        val requiredError = assertFailsWith<IllegalArgumentException> {
            loop(
                ScriptedSession(missingRequired, outputNames) { _, _, _ -> emptyMap() },
                requiredInputs = listOf("encoder_attention_mask"),
            )
        }
        assertTrue("encoder_attention_mask" in (requiredError.message ?: ""), requiredError.message ?: "no message")
        assertTrue("NLLB" in (requiredError.message ?: ""), requiredError.message ?: "no message")
    }

    private fun loop(
        session: OnnxSession,
        requiredInputs: List<String> = emptyList(),
    ): Seq2SeqGreedy = Seq2SeqGreedy(
        session = session,
        layers = LAYERS,
        decoderHeads = 2,
        encoderHeads = 2,
        dModel = D_MODEL,
        eosTokenId = EOS,
        maxLength = MAX_LENGTH,
        modelName = "NLLB",
        requiredInputs = requiredInputs,
    )

    private fun scriptedSession(tokens: List<Int>): ScriptedSession =
        ScriptedSession(inputNames, outputNames) { call, inputs, outputs ->
            val sequence = (inputs["input_ids"] as LongTensor).data.size
            val logits = FloatArray(sequence * VOCAB)
            if (call == 0 && tokens.size > 1) logits[5] = 10f // processScores overrides this in the first test.
            logits[(sequence - 1) * VOCAB + tokens[call]] = 1f
            resultWithPresents(logits, sequence, outputs)
        }

    private fun resultWithPresents(
        logits: FloatArray,
        sequence: Int,
        outputs: List<String>,
    ): Map<String, Tensor> {
        val result = LinkedHashMap<String, Tensor>()
        for (name in outputs) {
            result[name] = if (name == "logits") {
                FloatTensor(logits, longArrayOf(1, sequence.toLong(), VOCAB.toLong()))
            } else {
                FloatTensor(FloatArray(8 * sequence), longArrayOf(1, 2, sequence.toLong(), 4))
            }
        }
        return result
    }

    private fun assertShape(tensor: Tensor, vararg dims: Long) {
        assertEquals(dims.toList(), tensor.shape.toList())
    }

    private companion object {
        const val LAYERS = 2
        const val D_MODEL = 8
        const val VOCAB = 16
        const val PROMPT = 2
        const val EOS = 3
        const val MAX_LENGTH = 5
    }
}
