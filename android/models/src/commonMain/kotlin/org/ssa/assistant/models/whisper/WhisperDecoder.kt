package org.ssa.assistant.models.whisper

import org.ssa.assistant.models.onnx.FloatTensor
import org.ssa.assistant.models.onnx.OnnxSession
import org.ssa.assistant.models.seq2seq.Seq2SeqGreedy

/**
 * Greedy decoding of the merged Whisper decoder. The shared loop lives in
 * [Seq2SeqGreedy]; Whisper's only special case is `begin_suppress_tokens`,
 * applied at the first generated position. See the plan's Decision 5.
 */
class WhisperDecoder(
    private val session: OnnxSession,
    private val config: WhisperConfig,
) {
    private val loop = Seq2SeqGreedy(
        session,
        config.decoderLayers,
        config.decoderHeads,
        config.encoderHeads,
        config.dModel,
        config.eosTokenId,
        config.maxLength,
        "Whisper",
    )

    /**
     * Runs the greedy loop and returns the ids, prompt included. [onStep] sees
     * the sequence length before the token is appended and that step's scores.
     */
    fun generate(
        encoderHiddenStates: FloatTensor,
        onStep: ((position: Int, scores: FloatArray) -> Unit)? = null,
    ): LongArray = loop.generate(
        config.prompt,
        encoderHiddenStates,
        emptyMap(),
        { length, scores ->
            if (length == config.prompt.size) {
                for (token in config.beginSuppressTokens) {
                    if (token < scores.size) scores[token] = Float.NEGATIVE_INFINITY
                }
            }
        },
        onStep,
    )
}

/**
 * Kept so Whisper's existing tests can call the name where they always have.
 * The implementation now lives in `seq2seq/Argmax.kt`.
 */
internal fun argmaxFirst(values: FloatArray): Int =
    org.ssa.assistant.models.seq2seq.argmaxFirst(values)
