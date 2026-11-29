package org.ssa.assistant.models.nllb

import org.ssa.assistant.core.model.Translator
import org.ssa.assistant.models.onnx.FloatTensor
import org.ssa.assistant.models.onnx.LongTensor
import org.ssa.assistant.models.onnx.OnnxSession
import org.ssa.assistant.models.seq2seq.Seq2SeqGreedy
import kotlin.time.Duration
import kotlin.time.TimeSource

/** Timings and ids from one translation, for the deterministic model tests. */
data class NllbResult(
    val sourceIds: LongArray,
    val outputIds: LongArray,
    val text: String,
    val tokenizer: Duration,
    val encoder: Duration,
    val decoder: Duration,
)

/**
 * NLLB translation through the pinned fp32 or q8 ONNX graphs. Sessions are
 * opened once and reused across sentences; [openEncoder] and [openDecoder]
 * let the caller choose which graph and record load times.
 */
class NllbTranslator(
    private val openEncoder: () -> OnnxSession,
    private val openDecoder: () -> OnnxSession,
    private val tokenizer: NllbTokenizer,
    private val config: NllbConfig,
) : Translator {
    companion object {
        val LANGUAGES: Map<String, String> = mapOf(
            "ln" to "lin_Latn",
            "fr" to "fra_Latn",
            "en" to "eng_Latn",
        )
    }

    private var encoderSession: OnnxSession? = null
    private var decoderSession: OnnxSession? = null
    private var loop: Seq2SeqGreedy? = null

    override suspend fun translate(text: String, from: String, to: String): String =
        translateDetailed(text, from, to).text

    fun translateDetailed(
        text: String,
        from: String,
        to: String,
        onStep: ((Int, FloatArray) -> Unit)? = null,
    ): NllbResult {
        val src = LANGUAGES[from] ?: throw IllegalArgumentException(
            "NLLB translates ln, fr and en; not '$from'"
        )
        val tgt = LANGUAGES[to] ?: throw IllegalArgumentException(
            "NLLB translates ln, fr and en; not '$to'"
        )
        require(src in tokenizer.languageCodes) { "unsupported NLLB source language '$src'" }
        val targetId = tokenizer.idOf(tgt)
            ?: throw IllegalArgumentException("unsupported NLLB target language '$tgt'")

        val tokenStart = TimeSource.Monotonic.markNow()
        val ids = tokenizer.encode(text, src)
        val tokenTime = tokenStart.elapsedNow()
        require(ids.size <= config.maxPositionEmbeddings) {
            "the source is ${ids.size} ids; NLLB takes at most 1024. Split it at sentence ends first (plan 4.8)"
        }
        val sourceIds = LongArray(ids.size) { ids[it].toLong() }
        val attention = LongTensor(LongArray(ids.size) { 1L }, longArrayOf(1L, ids.size.toLong()))

        val encoderStart = TimeSource.Monotonic.markNow()
        val encoder = encoderSession ?: openEncoder().also { encoderSession = it }
        require("input_ids" in encoder.inputNames) { "the encoder is missing input input_ids" }
        val feeds = LinkedHashMap<String, org.ssa.assistant.models.onnx.Tensor>()
        feeds["input_ids"] = LongTensor(sourceIds, longArrayOf(1L, ids.size.toLong()))
        if ("attention_mask" in encoder.inputNames) feeds["attention_mask"] = attention
        require("last_hidden_state" in encoder.outputNames) {
            "the encoder is missing output last_hidden_state"
        }
        val encoderOutput = encoder.run(feeds, listOf("last_hidden_state"))
        val hidden = encoderOutput["last_hidden_state"] as? FloatTensor
            ?: throw IllegalStateException("the encoder produced no float32 last_hidden_state")
        val encoderTime = encoderStart.elapsedNow()

        val decoderStart = TimeSource.Monotonic.markNow()
        val decoder = decoderSession ?: openDecoder().also { session ->
            decoderSession = session
            val required = if ("encoder_attention_mask" in session.inputNames) {
                listOf("encoder_attention_mask")
            } else {
                emptyList()
            }
            loop = Seq2SeqGreedy(
                session,
                config.decoderLayers,
                config.decoderHeads,
                config.encoderHeads,
                config.dModel,
                config.eosTokenId,
                config.maxLength,
                "NLLB",
                required,
            )
        }
        val extraFeeds = if ("encoder_attention_mask" in decoder.inputNames) {
            mapOf("encoder_attention_mask" to attention)
        } else {
            emptyMap()
        }
        val outputIds = loop!!.generate(
            listOf(config.decoderStartTokenId),
            hidden,
            extraFeeds,
            { length, scores ->
                if (length == 1) {
                    scores.fill(Float.NEGATIVE_INFINITY)
                    scores[targetId] = 0f
                }
                if (config.forcedEosTokenId != null && length == config.maxLength - 1) {
                    scores.fill(Float.NEGATIVE_INFINITY)
                    scores[config.forcedEosTokenId] = 0f
                }
            },
            onStep,
        )
        val decoderTime = decoderStart.elapsedNow()

        return NllbResult(
            sourceIds = sourceIds,
            outputIds = outputIds,
            text = tokenizer.decode(outputIds.map { it.toInt() }),
            tokenizer = tokenTime,
            encoder = encoderTime,
            decoder = decoderTime,
        )
    }

    /** Releases both sessions; a second call is harmless. */
    fun close() {
        encoderSession?.close()
        decoderSession?.close()
        encoderSession = null
        decoderSession = null
        loop = null
    }
}
