package org.ssa.assistant.models.nllb

import org.ssa.assistant.models.onnx.FloatTensor
import org.ssa.assistant.models.onnx.LongTensor
import org.ssa.assistant.models.onnx.OnnxSession
import org.ssa.assistant.models.onnx.Tensor
import org.ssa.assistant.models.testing.NllbGolden
import org.ssa.assistant.models.testing.ScriptedCall
import org.ssa.assistant.models.testing.ScriptedSession
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class NllbTranslatorTest {
    @Test
    fun forcesTheLanguageTokensAndWiresTheEncoderMask() {
        val f = fixture()
        val cases = listOf(
            Triple("a", "ln", "en"),
            Triple("b", "en", "en"),
            Triple("a", "ln", "fr"),
        )
        val sourceId = mapOf("ln" to 11L, "en" to 9L, "fr" to 10L)
        val targetId = mapOf("en" to 9L, "fr" to 10L)
        for ((text, from, to) in cases) {
            val encoderCallsBefore = f.encoder.calls.size
            val decoderCallsBefore = f.decoder.calls.size
            val result = f.translator.translateDetailed(text, from, to)
            assertEquals(sourceId[from], result.sourceIds.first(), "$from source language token")
            assertEquals(targetId[to], result.outputIds.getOrNull(1), "$to forced at the first generated position")
            assertEquals(2L, result.outputIds.last(), "the scripted decoder stops at eos")

            val encoderCall = f.encoder.calls[encoderCallsBefore]
            assertEquals(ENCODER_INPUT_NAMES, encoderCall.inputs.keys.toList(), "encoder feed names")
            val ids = encoderCall.inputs["input_ids"] as LongTensor
            val mask = encoderCall.inputs["attention_mask"] as LongTensor
            assertShape(ids, 1, result.sourceIds.size.toLong())
            assertShape(mask, 1, result.sourceIds.size.toLong())
            assertContentEquals(result.sourceIds, ids.data, "encoder input_ids")
            assertTrue(mask.data.all { it == 1L }, "attention_mask must be all ones")

            val calls = f.decoder.calls.drop(decoderCallsBefore)
            assertEquals(2, calls.size, "the scripted decoder generates one token then eos")
            val firstMask = calls[0].inputs["encoder_attention_mask"] as? LongTensor
                ?: throw AssertionError("the first decoder call has no encoder_attention_mask")
            assertShape(firstMask, 1, result.sourceIds.size.toLong())
            assertContentEquals(mask.data, firstMask.data, "the first decoder mask must be the encoder's mask")
            val secondMask = calls[1].inputs["encoder_attention_mask"] as? LongTensor
                ?: throw AssertionError("the second decoder call has no encoder_attention_mask")
            assertShape(secondMask, 1, result.sourceIds.size.toLong())
            assertContentEquals(mask.data, secondMask.data, "the second decoder mask must be the encoder's mask")
        }
        assertEquals(1, f.encoderOpens, "the encoder opens once over the translations")
        assertEquals(1, f.decoderOpens, "the decoder opens once over the translations")
    }

    @Test
    fun refusesUnsupportedLanguageCodes() {
        val f = fixture()
        for ((text, from, to) in listOf(
            Triple("a", "de", "en"),
            Triple("a", "", "en"),
            Triple("a", "ln", "de"),
            Triple("a", "lin_Latn", "en"),
        )) {
            assertFailsWith<IllegalArgumentException> { f.translator.translateDetailed(text, from, to) }
        }
        assertEquals(0, f.encoderOpens, "no session may open for a refused translation")
        assertEquals(0, f.decoderOpens, "no session may open for a refused translation")
        assertEquals(0, f.encoder.calls.size)
        assertEquals(0, f.decoder.calls.size)
    }

    @Test
    fun accepts1024IdsAndRefuses1025BeforeOpeningASession() {
        val ok = fixture()
        val result = ok.translator.translateDetailed(List(1022) { "a" }.joinToString(" "), "ln", "en")
        assertEquals(1024, result.sourceIds.size, "1022 words plus the source and eos ids")
        assertEquals(9L, result.outputIds[1])
        assertEquals(1, ok.encoderOpens)

        val tooLong = fixture()
        assertFailsWith<IllegalArgumentException> {
            tooLong.translator.translateDetailed(List(1023) { "a" }.joinToString(" "), "ln", "en")
        }
        assertEquals(0, tooLong.encoderOpens, "the source is checked before the encoder opens")
        assertEquals(0, tooLong.decoderOpens, "the source is checked before the decoder opens")
        assertEquals(0, tooLong.encoder.calls.size)
        assertEquals(0, tooLong.decoder.calls.size)
    }

    @Test
    fun closeClosesBothSessionsOnce() {
        val f = fixture()
        f.translator.translateDetailed("a", "ln", "en")
        f.translator.close()
        f.translator.close()
        assertEquals(1, f.encoder.closeCount)
        assertEquals(1, f.decoder.closeCount)
    }

    private class Fixture {
        var encoderOpens = 0
        var decoderOpens = 0
        lateinit var translator: NllbTranslator
        lateinit var encoder: ClosingSession
        lateinit var decoder: ClosingSession
        lateinit var encoderScript: ScriptedSession
        lateinit var decoderScript: ScriptedSession
    }

    private class ClosingSession(private val delegate: ScriptedSession) : OnnxSession {
        var closeCount = 0
        val calls: List<ScriptedCall> get() = delegate.calls
        override val inputNames: List<String> get() = delegate.inputNames
        override val outputNames: List<String> get() = delegate.outputNames
        override fun run(inputs: Map<String, Tensor>, outputs: List<String>): Map<String, Tensor> =
            delegate.run(inputs, outputs)
        override fun close() {
            closeCount++
            delegate.close()
        }
    }

    private fun fixture(): Fixture {
        val f = Fixture()
        val encoderNames = NllbGolden.model.session("fp32", "model")
        val decoderNames = NllbGolden.model.session("fp32", "decoder_model_merged")
        f.encoderScript = ScriptedSession(encoderNames.inputNames, encoderNames.outputNames) { _, _, outputs ->
            outputs.associateWith { FloatTensor(FloatArray(16), longArrayOf(1, 2, 8)) }
        }
        f.decoderScript = ScriptedSession(decoderNames.inputNames, decoderNames.outputNames) { call, inputs, outputs ->
            val sequence = (inputs["input_ids"] as LongTensor).data.size
            val logits = FloatArray(sequence * VOCAB)
            // The first step favours ▁b (5); ForcedBOS must still put the target id at position 1.
            if (call == 0) {
                logits[5] = 10f
            } else {
                logits[(sequence - 1) * VOCAB + EOS] = 1f
            }
            val result = LinkedHashMap<String, Tensor>()
            for (name in outputs) {
                result[name] = if (name == "logits") {
                    FloatTensor(logits, longArrayOf(1, sequence.toLong(), VOCAB.toLong()))
                } else {
                    FloatTensor(FloatArray(8), longArrayOf(1, 2, 1, 4))
                }
            }
            result
        }
        f.encoder = ClosingSession(f.encoderScript)
        f.decoder = ClosingSession(f.decoderScript)
        f.translator = NllbTranslator(
            openEncoder = { f.encoderOpens++; f.encoder },
            openDecoder = { f.decoderOpens++; f.decoder },
            tokenizer = tinyTokenizer(),
            config = tinyConfig(),
        )
        return f
    }

    private fun assertShape(tensor: Tensor, vararg dims: Long) {
        assertEquals(dims.toList(), tensor.shape.toList())
    }

    private fun tinyConfig(): NllbConfig = NllbConfig(
        dModel = 8,
        encoderLayers = 2,
        decoderLayers = 2,
        encoderHeads = 2,
        decoderHeads = 2,
        vocabSize = 12,
        maxPositionEmbeddings = 1024,
        decoderStartTokenId = 2,
        eosTokenId = 2,
        padTokenId = 1,
        maxLength = 200,
        forcedEosTokenId = null,
    )

    /** The tiny BPE tokenizer from Step 4.6, with real NLLB's JSON shapes. */
    private fun tinyTokenizer(): NllbTokenizer {
        val tokenizerJson = """
            {
              "model": {
                "type": "BPE",
                "unk_token": "<unk>",
                "vocab": {
                  "<s>": 0, "<pad>": 1, "</s>": 2, "<unk>": 3,
                  "▁a": 4, "▁b": 5, "▁": 6, "a": 7, "b": 8
                },
                "merges": [["▁", "a"], ["▁", "b"]]
              },
              "added_tokens": [
                { "id": 0, "content": "<s>", "special": true, "lstrip": false, "rstrip": false },
                { "id": 1, "content": "<pad>", "special": true, "lstrip": false, "rstrip": false },
                { "id": 2, "content": "</s>", "special": true, "lstrip": false, "rstrip": false },
                { "id": 3, "content": "<unk>", "special": true, "lstrip": false, "rstrip": false },
                { "id": 9, "content": "eng_Latn", "special": true, "lstrip": true, "rstrip": false },
                { "id": 10, "content": "fra_Latn", "special": true, "lstrip": true, "rstrip": false },
                { "id": 11, "content": "lin_Latn", "special": true, "lstrip": true, "rstrip": false }
              ],
              "normalizer": null,
              "pre_tokenizer": {
                "type": "Metaspace",
                "replacement": "▁",
                "str_rep": "▁",
                "prepend_scheme": "always",
                "split": false,
                "add_prefix_space": false
              },
              "post_processor": {
                "type": "TemplateProcessing",
                "single": [
                  { "SpecialToken": { "id": "eng_Latn", "special": true } },
                  { "Sequence": { "id": "A", "type": 0 } },
                  { "SpecialToken": { "id": "</s>", "special": true } }
                ],
                "pair": []
              },
              "decoder": { "type": "Metaspace", "replacement": "▁" }
            }
        """.trimIndent()
        val tokenizerConfigJson = """
            {
              "clean_up_tokenization_spaces": true,
              "remove_space": false,
              "additional_special_tokens": [
                "<s>", "<pad>", "</s>", "<unk>", "eng_Latn", "fra_Latn", "lin_Latn"
              ]
            }
        """.trimIndent()
        return NllbTokenizer.fromJson(tokenizerJson, tokenizerConfigJson)
    }

    private companion object {
        const val VOCAB = 12
        const val EOS = 2
        val ENCODER_INPUT_NAMES: List<String> = NllbGolden.model.session("fp32", "model").inputNames
    }
}
