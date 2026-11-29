package org.ssa.assistant.models.seq2seq

import org.ssa.assistant.models.onnx.BoolTensor
import org.ssa.assistant.models.onnx.FloatTensor
import org.ssa.assistant.models.onnx.LongTensor
import org.ssa.assistant.models.onnx.OnnxSession
import org.ssa.assistant.models.onnx.Tensor

/**
 * Greedy decoding of a merged encoder-decoder ONNX model, with the KV cache
 * wired the way transformers.js 3.8.1 wires it (models.js:932-941, 1878,
 * 1953-1982, 2012-2027, 537-556):
 *
 * - step 1 feeds the whole prompt, `use_cache_branch = [false]` and empty pasts;
 * - later steps feed one token, `use_cache_branch = [true]`, the previous step's
 *   decoder presents and the *first* step's encoder presents;
 * - scores are the last position's logits, and the caller decides which scores
 *   to suppress through [processScores];
 * - the returned ids include the prompt.
 *
 * Whisper (Decision 5) and NLLB share this loop so their cache handling stays
 * identical.
 */
class Seq2SeqGreedy(
    private val session: OnnxSession,
    private val layers: Int,
    private val decoderHeads: Int,
    private val encoderHeads: Int,
    private val dModel: Int,
    private val eosTokenId: Int,
    private val maxLength: Int,
    modelName: String,
    requiredInputs: List<String> = emptyList(),
) {
    private val decoderOutputNames = buildList {
        add("logits")
        for (i in 0 until layers) {
            add("present.$i.decoder.key")
            add("present.$i.decoder.value")
        }
    }

    init {
        val inputs = session.inputNames.toSet()
        val outputs = session.outputNames.toSet()
        val missing = mutableListOf<String>()
        for (name in listOf("input_ids", "encoder_hidden_states", "use_cache_branch") + requiredInputs) {
            if (name !in inputs) missing += "input $name"
        }
        for (i in 0 until layers) {
            for (kind in listOf("decoder", "encoder")) {
                for (part in listOf("key", "value")) {
                    val name = "past_key_values.$i.$kind.$part"
                    if (name !in inputs) missing += "input $name"
                }
            }
        }
        if ("logits" !in outputs) missing += "output logits"
        for (i in 0 until layers) {
            for (kind in listOf("decoder", "encoder")) {
                for (part in listOf("key", "value")) {
                    val name = "present.$i.$kind.$part"
                    if (name !in outputs) missing += "output $name"
                }
            }
        }
        require(missing.isEmpty()) {
            "the session is missing ${missing.joinToString()}; a merged $modelName decoder is required"
        }
    }

    /**
     * Runs the greedy loop and returns the ids, prompt included. [processScores]
     * can modify the last position's scores before [onStep] sees them and before
     * the token is chosen; [onStep] sees the sequence length before the token is
     * appended.
     */
    fun generate(
        prompt: List<Int>,
        encoderHiddenStates: FloatTensor,
        extraFeeds: Map<String, Tensor> = emptyMap(),
        processScores: ((length: Int, scores: FloatArray) -> Unit)? = null,
        onStep: ((position: Int, scores: FloatArray) -> Unit)? = null,
    ): LongArray {
        val ids = prompt.toMutableList()
        var past: Map<String, Tensor>? = null

        while (true) {
            val useCache = past != null
            val feeds = LinkedHashMap<String, Tensor>()
            feeds["input_ids"] = if (useCache) {
                LongTensor(longArrayOf(ids.last().toLong()), longArrayOf(1, 1))
            } else {
                LongTensor(prompt.map { it.toLong() }.toLongArray(), longArrayOf(1, prompt.size.toLong()))
            }
            feeds["encoder_hidden_states"] = encoderHiddenStates
            feeds["use_cache_branch"] = BoolTensor(booleanArrayOf(useCache), longArrayOf(1))
            feeds.putAll(extraFeeds)

            if (useCache) {
                feeds.putAll(past!!)
            } else {
                for (i in 0 until layers) {
                    val headSize = dModel / decoderHeads
                    val encoderHeadSize = dModel / encoderHeads
                    feeds["past_key_values.$i.decoder.key"] = emptyPast(decoderHeads, headSize)
                    feeds["past_key_values.$i.decoder.value"] = emptyPast(decoderHeads, headSize)
                    feeds["past_key_values.$i.encoder.key"] = emptyPast(encoderHeads, encoderHeadSize)
                    feeds["past_key_values.$i.encoder.value"] = emptyPast(encoderHeads, encoderHeadSize)
                }
            }

            val requested = if (useCache) decoderOutputNames else session.outputNames
            val result = session.run(feeds, requested)
            val logits = result["logits"] as? FloatTensor
                ?: throw IllegalStateException("the decoder produced no float32 logits")
            val shape = logits.shape
            require(shape.size == 3) { "logits must be [1, sequence, vocabulary], got ${shape.contentToString()}" }
            val sequence = shape[1].toInt()
            val vocabulary = shape[2].toInt()
            require(logits.data.size == sequence * vocabulary) {
                "logits has ${logits.data.size} values for shape ${shape.contentToString()}"
            }
            val scores = logits.data.copyOfRange((sequence - 1) * vocabulary, sequence * vocabulary)
            processScores?.invoke(ids.size, scores)
            onStep?.invoke(ids.size, scores)

            val next = argmaxFirst(scores)
            ids += next
            if (next == eosTokenId || ids.size >= maxLength) break

            val nextPast = LinkedHashMap<String, Tensor>()
            for (i in 0 until layers) {
                for (part in listOf("key", "value")) {
                    nextPast["past_key_values.$i.decoder.$part"] =
                        result["present.$i.decoder.$part"]
                            ?: throw IllegalStateException("the decoder produced no present.$i.decoder.$part")
                }
                for (part in listOf("key", "value")) {
                    val inputName = "past_key_values.$i.encoder.$part"
                    nextPast[inputName] = past?.get(inputName)
                        ?: result["present.$i.encoder.$part"]
                        ?: throw IllegalStateException("the decoder produced no present.$i.encoder.$part")
                }
            }
            past = nextPast
        }
        return LongArray(ids.size) { ids[it].toLong() }
    }

    private fun emptyPast(heads: Int, headSize: Int): FloatTensor =
        FloatTensor(FloatArray(0), longArrayOf(1, heads.toLong(), 0L, headSize.toLong()))
}
