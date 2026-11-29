package org.ssa.assistant.models.nllb

import org.ssa.assistant.models.onnx.BoolTensor
import org.ssa.assistant.models.onnx.FloatTensor
import org.ssa.assistant.models.onnx.LongTensor
import org.ssa.assistant.models.onnx.OnnxSession
import org.ssa.assistant.models.onnx.Tensor
import org.ssa.assistant.models.onnx.openOnnxSession
import org.ssa.assistant.models.testing.NllbGolden
import org.ssa.assistant.models.testing.NllbGoldenFeed
import org.ssa.assistant.models.testing.asrForm
import org.ssa.assistant.models.testing.floresLines
import org.ssa.assistant.models.testing.nllbDir
import org.ssa.assistant.models.testing.nllbGraph
import org.ssa.assistant.models.testing.nllbTokenizer
import org.ssa.assistant.models.testing.parseSha256Sums
import org.ssa.assistant.models.testing.peakResidentBytes
import org.ssa.assistant.models.testing.readFileBytes
import org.ssa.assistant.models.testing.runtimeName
import org.ssa.assistant.models.testing.sha256File
import org.ssa.assistant.models.testing.strictTokenIds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/**
 * The real NLLB graphs on the 20 FLORES lines in both forms, one `@Test`: each
 * session stays open across the 40 translations and is closed in `finally`.
 * `NLLB_GRAPH` picks fp32 or q8 (Decision 1). Only the host JVM with fp32 must
 * match the golden exactly; elsewhere agreement is counted and printed.
 */
class NllbModelTest {
    @Test
    fun translatesAllGoldenSentences() {
        val dir = nllbDir()
        val variant = nllbGraph()
        val strict = strictTokenIds && variant == "fp32"
        val golden = NllbGolden.model

        val sums = parseSha256Sums(readFileBytes("$dir/SHA256SUMS").decodeToString())
        assertEquals(golden.files, sums, "$dir/SHA256SUMS against nllb.json model.files")

        val graph = golden.graph(variant)
        val needed = listOf(graph.encoder, graph.decoder) + listOf(
            "config.json",
            "generation_config.json",
            "tokenizer.json",
            "tokenizer_config.json",
        )
        val hashStart = TimeSource.Monotonic.markNow()
        for (name in needed) {
            val pin = golden.files[name] ?: throw AssertionError("nllb.json: model.files has no $name")
            assertEquals(pin, sha256File("$dir/$name"), "$dir/$name does not match its pin")
        }
        line("$variant: ${needed.size} files match their pins (hashed in ${hashStart.elapsedNow().inWholeMilliseconds} ms)")

        val generation = golden.generationConfig
        val config = NllbConfig.fromJson(
            readFileBytes("$dir/config.json").decodeToString(),
            readFileBytes("$dir/generation_config.json").decodeToString(),
        )
        assertEquals(
            NllbConfig(
                dModel = golden.config.dModel,
                encoderLayers = golden.config.encoderLayers,
                decoderLayers = golden.config.decoderLayers,
                encoderHeads = golden.config.encoderHeads,
                decoderHeads = golden.config.decoderHeads,
                vocabSize = golden.config.vocabSize,
                maxPositionEmbeddings = golden.config.maxPositionEmbeddings,
                decoderStartTokenId = generation.decoderStartTokenId,
                eosTokenId = generation.eosTokenId,
                padTokenId = generation.padTokenId,
                maxLength = generation.maxLength,
                forcedEosTokenId = generation.forcedEosTokenId,
            ),
            config,
            "NllbConfig.fromJson against nllb.json",
        )
        line("$variant config: d_model ${config.dModel}, layers ${config.encoderLayers}/${config.decoderLayers}, " +
            "heads ${config.encoderHeads}/${config.decoderHeads}, vocab ${config.vocabSize}, " +
            "max length ${config.maxLength}, forced eos ${config.forcedEosTokenId}")

        val rawEncoder = openTimed("$dir/${graph.encoder}", "encoder", variant)
        val rawDecoder = openTimed("$dir/${graph.decoder}", "decoder_model_merged", variant)
        val encoderSession = RecordingSession(rawEncoder)
        val decoderSession = RecordingSession(rawDecoder)
        line("$variant encoder inputs ${rawEncoder.inputNames.joinToString()}, outputs ${rawEncoder.outputNames.joinToString()}")
        line("$variant decoder inputs ${rawDecoder.inputNames.joinToString()}")
        line("$variant decoder outputs ${rawDecoder.outputNames.joinToString()}")
        assertEquals(
            golden.session(variant, "model").inputNames,
            rawEncoder.inputNames,
            "$variant encoder input names",
        )
        assertEquals(
            golden.session(variant, "model").outputNames,
            rawEncoder.outputNames,
            "$variant encoder output names",
        )
        assertEquals(
            golden.session(variant, "decoder_model_merged").inputNames,
            rawDecoder.inputNames,
            "$variant decoder input names",
        )
        assertEquals(
            golden.session(variant, "decoder_model_merged").outputNames,
            rawDecoder.outputNames,
            "$variant decoder output names",
        )

        val translator = NllbTranslator(
            openEncoder = { encoderSession },
            openDecoder = { decoderSession },
            tokenizer = nllbTokenizer,
            config = config,
        )
        val failures = mutableListOf<String>()
        val lines = floresLines("lin_Latn")
        val forms = linkedMapOf("text" to lines, "asr" to lines.map(::asrForm))
        val idMatchesFp32 = mutableMapOf("text" to 0, "asr" to 0)
        val textMatchesFp32 = mutableMapOf("text" to 0, "asr" to 0)
        val idMatchesQ8 = mutableMapOf("text" to 0, "asr" to 0)
        val timings = mutableMapOf<String, MutableList<Timing>>().withDefault { mutableListOf() }
        var feedsChecked = false
        try {
            for ((form, sentences) in forms) {
                for ((index, expected) in NllbGolden.sentences.withIndex()) {
                    val result = translator.translateDetailed(sentences[index], "ln", "en")
                    val ours = result.outputIds.toList()
                    val fp32 = expected.form(form).fp32.ids.map { it.toLong() }
                    val q8 = expected.form(form).q8.ids.map { it.toLong() }
                    val sourceMatch = result.sourceIds.toList() == expected.form(form).sourceIds.map { it.toLong() }
                    val fp32Match = ours == fp32
                    val textMatch = result.text == expected.form(form).fp32.text
                    val q8Match = ours == q8
                    if (fp32Match) idMatchesFp32[form] = idMatchesFp32.getValue(form) + 1
                    if (textMatch) textMatchesFp32[form] = textMatchesFp32.getValue(form) + 1
                    if (q8Match) idMatchesQ8[form] = idMatchesQ8.getValue(form) + 1
                    if (!sourceMatch) failures += "$variant $form ${expected.line}: source ids differ"
                    if (strict && (!fp32Match || !textMatch)) {
                        failures += "$variant $form ${expected.line}: fp32 ids/text differ from the golden"
                    }

                    if (!feedsChecked) {
                        checkFeeds("$variant encoder", golden.feeds.encoder, encoderSession.feeds.getOrNull(0), failures)
                        checkFeeds(
                            "$variant decoder first",
                            golden.feeds.decoderFirst,
                            decoderSession.feeds.getOrNull(0),
                            failures,
                        )
                        checkFeeds(
                            "$variant decoder second",
                            golden.feeds.decoderSecond,
                            decoderSession.feeds.getOrNull(1),
                            failures,
                        )
                        val logitsDims = decoderSession.logitsShapes.firstOrNull()
                        if (logitsDims == null || logitsDims.lastOrNull()?.toInt() != golden.logitsDim) {
                            failures += "$variant first decoder logits dims ${logitsDims}, want last dim ${golden.logitsDim}"
                        }
                        encoderSession.capture = false
                        decoderSession.capture = false
                        feedsChecked = true
                        line("$variant sentence ${expected.line} $form: recorded feeds " +
                            "(encoder ${encoderSession.feeds.size}, decoder ${decoderSession.feeds.size})")
                    }

                    val generated = maxOf(0, result.outputIds.size - 1)
                    val decoderSeconds = result.decoder.inWholeMilliseconds / 1000.0
                    val rate = if (decoderSeconds > 0.0) (generated / decoderSeconds).toString() else "n/a"
                    val detail = buildString {
                        if (!sourceMatch) append(" [source ids differ]")
                        append(idDetail("fp32 ids", ours, fp32, expected.form(form).fp32.gaps))
                        append(idDetail("q8 ids", ours, q8, null))
                        if (!textMatch) {
                            append(" [text: ours \"").append(result.text)
                                .append("\", golden \"").append(expected.form(form).fp32.text).append("\"]")
                        }
                    }
                    line(
                        "$variant $form ${expected.line}: tokenizer ${result.tokenizer.inWholeMilliseconds} ms, " +
                            "encoder ${result.encoder.inWholeMilliseconds} ms, " +
                            "decoder ${result.decoder.inWholeMilliseconds} ms, $generated generated ids, " +
                            "$rate tokens/s, source match $sourceMatch, fp32 ids match $fp32Match, " +
                            "q8 ids match $q8Match, fp32 text match $textMatch$detail",
                    )
                    timings.getOrPut(form) { mutableListOf() } += Timing(
                        result.tokenizer.inWholeMilliseconds,
                        result.encoder.inWholeMilliseconds,
                        result.decoder.inWholeMilliseconds,
                    )
                }
            }
            for (form in forms.keys) {
                val times = timings.getValue(form)
                val first = times.first()
                val rest = times.drop(1)
                line(
                    "$variant $form ($variant): output ids match fp32 ${idMatchesFp32.getValue(form)}/${times.size}, " +
                        "text match fp32 ${textMatchesFp32.getValue(form)}/${times.size}, " +
                        "output ids match q8 ${idMatchesQ8.getValue(form)}/${times.size}",
                )
                line(
                    "$variant $form first sentence: tokenizer ${first.tokenizer} ms, " +
                        "encoder ${first.encoder} ms, decoder ${first.decoder} ms; " +
                        "median of the other ${rest.size}: tokenizer ${median(rest.map { it.tokenizer })} ms, " +
                        "encoder ${median(rest.map { it.encoder })} ms, " +
                        "decoder ${median(rest.map { it.decoder })} ms",
                )
            }
            val peak = peakResidentBytes()
            line(
                "$variant peak resident memory: " +
                    (peak?.let { "$it bytes (${it / (1024 * 1024)} MiB)" } ?: "not measured on this runtime"),
            )
        } finally {
            translator.close()
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    private fun openTimed(path: String, label: String, variant: String): OnnxSession {
        val start = TimeSource.Monotonic.markNow()
        val session = openOnnxSession(path)
        line("$variant $label load: ${start.elapsedNow().inWholeMilliseconds} ms")
        return session
    }

    private fun checkFeeds(
        name: String,
        expected: Map<String, NllbGoldenFeed>,
        actual: Map<String, FeedInfo>?,
        failures: MutableList<String>,
    ) {
        if (actual == null) {
            failures += "$name: no recorded call"
            return
        }
        // Feed order is not part of ONNX semantics: the golden records JS's
        // order, the Kotlin loop adds extra feeds after use_cache_branch.
        val missing = expected.keys - actual.keys
        val extra = actual.keys - expected.keys
        if (missing.isNotEmpty() || extra.isNotEmpty()) {
            failures += "$name feed names differ: missing ${missing.toList()}, extra ${extra.toList()}"
            return
        }
        for ((feed, want) in expected) {
            val got = actual.getValue(feed)
            if (want.type != got.type || want.dims != got.dims) {
                failures += "$name $feed: type/dims ${got.type}/${got.dims}, golden ${want.type}/${want.dims}"
            }
        }
    }

    private fun idDetail(name: String, ours: List<Long>, golden: List<Long>, gaps: FloatArray?): String {
        if (ours == golden) return ""
        val sizes = minOf(ours.size, golden.size)
        var first = (0 until sizes).firstOrNull { ours[it] != golden[it] } ?: sizes
        if (first == sizes && ours.size == golden.size) first = -1
        if (first < 0) return " [$name ids differ only in length]"
        val gap = if (first > 0) gaps?.getOrNull(first - 1) else null
        return " [$name first differing id $first: ours ${ours.getOrNull(first)}, golden ${golden.getOrNull(first)}, " +
            "golden gap ${gap?.toString() ?: "n/a"}]"
    }

    private fun median(values: List<Long>): String {
        if (values.isEmpty()) return "n/a"
        val sorted = values.sorted()
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[middle].toString()
        } else {
            ((sorted[middle - 1] + sorted[middle]) / 2.0).toString()
        }
    }

    private fun line(text: String) {
        println("NLLB[$runtimeName] $text")
    }

    private data class Timing(val tokenizer: Long, val encoder: Long, val decoder: Long)

    private data class FeedInfo(val type: String, val dims: List<Long>)

    /** Keeps only the first three calls' feed metadata, never the tensors themselves. */
    private class RecordingSession(private val delegate: OnnxSession) : OnnxSession {
        var capture = true
        val feeds = mutableListOf<Map<String, FeedInfo>>()
        val logitsShapes = mutableListOf<List<Long>>()

        override val inputNames: List<String> get() = delegate.inputNames
        override val outputNames: List<String> get() = delegate.outputNames

        override fun run(inputs: Map<String, Tensor>, outputs: List<String>): Map<String, Tensor> {
            val result = delegate.run(inputs, outputs)
            if (capture && feeds.size < 3) {
                feeds += inputs.mapValues { (_, tensor) -> FeedInfo(tensor.typeName(), tensor.shape.toList()) }
                (result["logits"] as? FloatTensor)?.let { logitsShapes += it.shape.toList() }
            }
            return result
        }

        override fun close() = delegate.close()
    }
}

private fun Tensor.typeName(): String = when (this) {
    is FloatTensor -> "float32"
    is LongTensor -> "int64"
    is BoolTensor -> "bool"
}
