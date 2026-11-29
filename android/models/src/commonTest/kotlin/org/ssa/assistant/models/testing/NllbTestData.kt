package org.ssa.assistant.models.testing

import org.ssa.assistant.core.json.Json
import org.ssa.assistant.core.json.JsonParser
import org.ssa.assistant.core.json.asBoolean
import org.ssa.assistant.core.json.asDouble
import org.ssa.assistant.core.json.asString
import org.ssa.assistant.models.nllb.NllbTokenizer
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.text.CharCategory
import kotlin.time.TimeSource

/**
 * The NLLB export's directory: `<repo>/android/models/third_party/nllb-200-distilled-600M/xenova`,
 * holding `onnx/encoder_model.onnx`, `onnx/decoder_model_merged.onnx` and their pinned siblings.
 * jvmTest fills in `NLLB_DIR`.
 */
fun nllbDir(): String =
    environmentVariable("NLLB_DIR")?.takeIf { it.isNotEmpty() }
        ?: throw IllegalStateException(
            "NLLB_DIR is not set: point it at <repo>/android/models/third_party/nllb-200-distilled-600M/xenova " +
                "(on iOS: SIMCTL_CHILD_NLLB_DIR=<abs>/android/models/third_party/nllb-200-distilled-600M/xenova; " +
                "on Android: the instrumentation argument NLLB_DIR, " +
                "-Pandroid.testInstrumentationRunnerArguments.NLLB_DIR=<the pushed folder on the device>)",
        )

/** `NLLB_GRAPH` (`fp32` or `q8`), else this runtime's `defaultMmsGraph` (Decision 1). */
fun nllbGraph(): String {
    val value = environmentVariable("NLLB_GRAPH")?.takeIf { it.isNotEmpty() } ?: defaultMmsGraph
    require(value == "fp32" || value == "q8") { "NLLB_GRAPH must be fp32 or q8, not $value" }
    return value
}

/** The FLORES line without its newline; the fixtures hold exactly 20 lines. */
fun floresLines(lang: String): List<String> {
    val lines = readTestBytes("fixtures/flores/$lang.health20.txt").decodeToString().split('\n')
    val content = if (lines.lastOrNull().isNullOrEmpty()) lines.dropLast(1) else lines
    require(content.size == 20) {
        "fixtures/flores/$lang.health20.txt has ${content.size} lines, expected 20"
    }
    return content
}

private val ASR_LETTER_CATEGORIES = setOf(
    CharCategory.NON_SPACING_MARK,
    CharCategory.COMBINING_SPACING_MARK,
    CharCategory.ENCLOSING_MARK,
    CharCategory.DECIMAL_DIGIT_NUMBER,
)

/** The golden's `asrForm.rule`, written out in Kotlin (Step 2.6, Decision 12). */
fun asrForm(s: String): String {
    val mapped = buildString(s.length) {
        for (c in s.lowercase()) {
            val kept = if (c.isLetter() || c.category in ASR_LETTER_CATEGORIES) c else ' '
            append(
                when (kept) {
                    'ɛ' -> 'e'
                    'ɔ' -> 'o'
                    else -> kept
                },
            )
        }
    }
    return mapped.replace(Regex(" +"), " ").trim()
}

data class NllbGoldenNfkcCase(val input: String, val nfkc: String)

data class NllbGoldenEncodeCase(val name: String, val text: String, val tokens: List<String>, val ids: List<Int>)

data class NllbGoldenDecodeCase(val name: String, val ids: List<Int>, val text: String)

data class NllbGoldenFeed(val type: String, val dims: List<Long>)

class NllbGoldenFeeds(
    val sentence: Int,
    val form: String,
    val encoder: Map<String, NllbGoldenFeed>,
    val decoderFirst: Map<String, NllbGoldenFeed>,
    val decoderSecond: Map<String, NllbGoldenFeed>,
)

data class NllbGoldenSession(val file: String, val inputNames: List<String>, val outputNames: List<String>)

data class NllbGoldenGraphFiles(val encoder: String, val decoder: String)

class NllbGoldenModelConfig(
    val dModel: Int,
    val encoderLayers: Int,
    val decoderLayers: Int,
    val encoderHeads: Int,
    val decoderHeads: Int,
    val vocabSize: Int,
    val maxPositionEmbeddings: Int,
    val scaleEmbedding: Boolean,
)

class NllbGoldenGenerationConfig(
    val decoderStartTokenId: Int,
    val bosTokenId: Int,
    val eosTokenId: Int,
    val padTokenId: Int,
    val maxLength: Int,
    val maxNewTokens: Int?,
    val minLength: Int,
    val minNewTokens: Int?,
    val numBeams: Int,
    val doSample: Boolean,
    val repetitionPenalty: Int,
    val noRepeatNgramSize: Int,
    val forcedBosTokenId: Int,
    val forcedEosTokenId: Int?,
)

class NllbGoldenTokenizer(
    val vocabSize: Int,
    val mergeCount: Int,
    val addedTokenCount: Int,
    val languageCodes: List<String>,
    val ids: Map<String, Int>,
    val unkTokenId: Int,
    val specialTokens: List<String>,
    val cleanUpTokenizationSpaces: Boolean,
)

class NllbGoldenModel(
    val files: Map<String, String>,
    val graphs: Map<String, NllbGoldenGraphFiles>,
    val sessions: Map<String, Map<String, NllbGoldenSession>>,
    val feeds: NllbGoldenFeeds,
    val logitsDim: Int,
    val config: NllbGoldenModelConfig,
    val generationConfig: NllbGoldenGenerationConfig,
    val tokenizer: NllbGoldenTokenizer,
) {
    fun graph(variant: String): NllbGoldenGraphFiles =
        graphs[variant] ?: throw IllegalArgumentException("nllb.json: model.graphs has no $variant")

    fun session(variant: String, name: String): NllbGoldenSession =
        sessions[variant]?.get(name)
            ?: throw IllegalArgumentException("nllb.json: model.sessions.$variant.$name is missing")
}

class NllbGoldenOutput(
    val ids: List<Int>,
    val text: String,
    val stoppedAt: String,
    /** Only the fp32 golden keeps the per-step top-one minus top-two gaps. */
    val gaps: FloatArray?,
)

data class NllbGoldenForm(
    val sha256: String,
    val sourceIds: List<Int>,
    val fp32: NllbGoldenOutput,
    val q8: NllbGoldenOutput,
)

data class NllbGoldenSentence(val line: Int, val forms: Map<String, NllbGoldenForm>) {
    fun form(name: String): NllbGoldenForm =
        forms[name] ?: throw IllegalArgumentException("nllb.json: sentence $line has no form $name")
}

/** The committed golden from `tools/golden/nllb.mjs`, read lazily, never edited by hand. */
object NllbGolden {
    private val root: Json.Obj by lazy {
        JsonParser.parse(readTestBytes("golden/nllb.json").decodeToString()) as? Json.Obj
            ?: throw IllegalArgumentException("nllb.json is not a JSON object")
    }

    val model: NllbGoldenModel by lazy {
        val m = obj(root["model"], "model")
        val files = obj(m["files"], "model.files").entries.mapValues { (path, value) ->
            value.asString() ?: throw IllegalArgumentException("nllb.json: model.files[$path] is not a string")
        }
        val graphs = obj(m["graphs"], "model.graphs").entries.mapValues { (variant, value) ->
            val g = obj(value, "model.graphs.$variant")
            NllbGoldenGraphFiles(string(g, "encoder"), string(g, "decoder"))
        }
        val sessions = obj(m["sessions"], "model.sessions").entries.mapValues { (variant, value) ->
            val variantObj = obj(value, "model.sessions.$variant")
            variantObj.entries.mapValues { (name, session) ->
                val s = obj(session, "model.sessions.$variant.$name")
                NllbGoldenSession(
                    string(s, "file"),
                    strings(s["inputNames"], "model.sessions.$variant.$name.inputNames"),
                    strings(s["outputNames"], "model.sessions.$variant.$name.outputNames"),
                )
            }
        }
        val f = obj(m["feeds"], "model.feeds")
        val config = obj(m["config"], "model.config")
        val decoding = obj(root["decoding"], "decoding")
        val generation = obj(decoding["generationConfig"], "decoding.generationConfig")
        val tokenizer = obj(m["tokenizer"], "model.tokenizer")
        NllbGoldenModel(
            files = files,
            graphs = graphs,
            sessions = sessions,
            feeds = NllbGoldenFeeds(
                sentence = int(f, "sentence"),
                form = string(f, "form"),
                encoder = feeds(f["encoder"], "model.feeds.encoder"),
                decoderFirst = feeds(f["decoderFirst"], "model.feeds.decoderFirst"),
                decoderSecond = feeds(f["decoderSecond"], "model.feeds.decoderSecond"),
            ),
            logitsDim = int(m, "logitsDim"),
            config = NllbGoldenModelConfig(
                dModel = int(config, "d_model"),
                encoderLayers = int(config, "encoder_layers"),
                decoderLayers = int(config, "decoder_layers"),
                encoderHeads = int(config, "encoder_attention_heads"),
                decoderHeads = int(config, "decoder_attention_heads"),
                vocabSize = int(config, "vocab_size"),
                maxPositionEmbeddings = int(config, "max_position_embeddings"),
                scaleEmbedding = bool(config, "scale_embedding"),
            ),
            generationConfig = NllbGoldenGenerationConfig(
                decoderStartTokenId = int(generation, "decoder_start_token_id"),
                bosTokenId = int(generation, "bos_token_id"),
                eosTokenId = int(generation, "eos_token_id"),
                padTokenId = int(generation, "pad_token_id"),
                maxLength = int(generation, "max_length"),
                maxNewTokens = nullableInt(generation, "max_new_tokens"),
                minLength = int(generation, "min_length"),
                minNewTokens = nullableInt(generation, "min_new_tokens"),
                numBeams = int(generation, "num_beams"),
                doSample = bool(generation, "do_sample"),
                repetitionPenalty = int(generation, "repetition_penalty"),
                noRepeatNgramSize = int(generation, "no_repeat_ngram_size"),
                forcedBosTokenId = int(generation, "forced_bos_token_id"),
                forcedEosTokenId = nullableInt(generation, "forced_eos_token_id"),
            ),
            tokenizer = NllbGoldenTokenizer(
                vocabSize = int(tokenizer, "vocabSize"),
                mergeCount = int(tokenizer, "mergeCount"),
                addedTokenCount = int(tokenizer, "addedTokenCount"),
                languageCodes = strings(tokenizer["languageCodes"], "model.tokenizer.languageCodes"),
                ids = obj(tokenizer["ids"], "model.tokenizer.ids").entries.mapValues { (code, id) ->
                    requireInt(id, "model.tokenizer.ids[$code]")
                },
                unkTokenId = int(tokenizer, "unkTokenId"),
                specialTokens = strings(tokenizer["specialTokens"], "model.tokenizer.specialTokens"),
                cleanUpTokenizationSpaces = bool(tokenizer, "cleanUpTokenizationSpaces"),
            ),
        )
    }

    val generationConfig: NllbGoldenGenerationConfig get() = model.generationConfig

    val nfkcCases: List<NllbGoldenNfkcCase> by lazy {
        array(root, "nfkcCases").map {
            val c = obj(it, "nfkcCases[]")
            NllbGoldenNfkcCase(string(c, "input"), string(c, "nfkc"))
        }
    }

    val encodeCases: List<NllbGoldenEncodeCase> by lazy {
        array(root, "encodeCases").map {
            val c = obj(it, "encodeCases[]")
            NllbGoldenEncodeCase(
                name = string(c, "name"),
                text = string(c, "text"),
                tokens = strings(c["tokens"], "encodeCases[].tokens"),
                ids = ints(c["ids"], "encodeCases[].ids"),
            )
        }
    }

    val decodeCases: List<NllbGoldenDecodeCase> by lazy {
        array(root, "decodeCases").map {
            val c = obj(it, "decodeCases[]")
            NllbGoldenDecodeCase(string(c, "name"), ints(c["ids"], "decodeCases[].ids"), string(c, "text"))
        }
    }

    val sentences: List<NllbGoldenSentence> by lazy {
        array(root, "sentences").map { item ->
            val entry = obj(item, "sentences[]")
            val formsObj = obj(entry["forms"], "sentences[].forms")
            val forms = linkedMapOf<String, NllbGoldenForm>()
            for (name in listOf("text", "asr")) {
                val where = "sentences[].forms.$name"
                val form = obj(formsObj[name], where)
                val fp32 = obj(form["fp32"], "$where.fp32")
                val q8 = obj(form["q8"], "$where.q8")
                forms[name] = NllbGoldenForm(
                    sha256 = string(form, "sha256"),
                    sourceIds = ints(form["sourceIds"], "$where.sourceIds"),
                    fp32 = NllbGoldenOutput(
                        ids = ints(fp32["ids"], "$where.fp32.ids"),
                        text = string(fp32, "text"),
                        stoppedAt = string(fp32, "stoppedAt"),
                        gaps = floats(fp32["gaps"], "$where.fp32.gaps"),
                    ),
                    q8 = NllbGoldenOutput(
                        ids = ints(q8["ids"], "$where.q8.ids"),
                        text = string(q8, "text"),
                        stoppedAt = string(q8, "stoppedAt"),
                        gaps = null,
                    ),
                )
            }
            NllbGoldenSentence(int(entry, "line"), forms)
        }
    }

    private fun feeds(value: Json?, what: String): Map<String, NllbGoldenFeed> =
        obj(value, what).entries.mapValues { (name, feed) ->
            val f = obj(feed, "$what.$name")
            NllbGoldenFeed(string(f, "type"), longs(f["dims"], "$what.$name.dims"))
        }

    private fun obj(value: Json?, what: String): Json.Obj =
        value as? Json.Obj ?: throw IllegalArgumentException("nllb.json: $what is not a JSON object")

    private fun array(parent: Json.Obj, key: String): List<Json> =
        (parent[key] as? Json.Arr ?: throw IllegalArgumentException("nllb.json: $key is not a JSON array")).items

    private fun string(parent: Json.Obj, key: String): String =
        parent[key]?.asString() ?: throw IllegalArgumentException("nllb.json: $key is not a JSON string")

    private fun bool(parent: Json.Obj, key: String): Boolean =
        parent[key]?.asBoolean() ?: throw IllegalArgumentException("nllb.json: $key is not a JSON boolean")

    private fun int(parent: Json.Obj, key: String): Int = requireInt(parent[key], key)

    private fun nullableInt(parent: Json.Obj, key: String): Int? = when (val value = parent[key]) {
        null, Json.Null -> null
        else -> requireInt(value, key)
    }

    private fun requireInt(value: Json?, what: String): Int {
        val number = value?.asDouble() ?: throw IllegalArgumentException("nllb.json: $what is not a JSON number")
        require(number == number.toInt().toDouble()) { "nllb.json: $what is not an integer: $number" }
        return number.toInt()
    }

    private fun ints(value: Json?, what: String): List<Int> =
        (value as? Json.Arr ?: throw IllegalArgumentException("nllb.json: $what is not a JSON array"))
            .items.map { requireInt(it, what) }

    private fun longs(value: Json?, what: String): List<Long> = ints(value, what).map { it.toLong() }

    private fun strings(value: Json?, what: String): List<String> =
        (value as? Json.Arr ?: throw IllegalArgumentException("nllb.json: $what is not a JSON array"))
            .items.map { it.asString() ?: throw IllegalArgumentException("nllb.json: $what holds a non-string") }

    /** A packed float32 array, as nllb.json packs the top-one minus top-two gaps. */
    @OptIn(ExperimentalEncodingApi::class)
    private fun floats(packed: Json?, what: String): FloatArray {
        val p = obj(packed, what)
        require(p["dtype"]?.asString() == "float32") { "nllb.json: $what is not a float32 packed array" }
        require(p["byteOrder"]?.asString() == "little-endian") { "nllb.json: $what is not little-endian" }
        val dims = ints(p["dims"], "$what.dims")
        val count = dims.fold(1L) { product, dim -> product * dim }
        val bytes = Base64.Default.decode(string(p, "base64"))
        require(count * 4 == bytes.size.toLong()) { "nllb.json: $what needs ${count * 4} bytes, has ${bytes.size}" }
        return FloatArray(count.toInt()) { i ->
            var bits = 0
            for (j in 0 until 4) bits = bits or ((bytes[4 * i + j].toInt() and 0xFF) shl (8 * j))
            Float.fromBits(bits)
        }
    }
}

private fun heapText(value: Long?): String = value?.toString() ?: "not measured"

/** The real tokenizer, opened once per test process after checking its pinned files. */
val nllbTokenizer: NllbTokenizer by lazy {
    val dir = nllbDir()
    for (name in listOf("tokenizer.json", "tokenizer_config.json")) {
        val pin = NllbGolden.model.files[name]
            ?: throw IllegalArgumentException("nllb.json: model.files has no $name")
        check(sha256File("$dir/$name") == pin) { "$dir/$name does not match the golden's SHA-256" }
    }
    val tokenizerJson = readFileBytes("$dir/tokenizer.json").decodeToString()
    val tokenizerConfigJson = readFileBytes("$dir/tokenizer_config.json").decodeToString()
    val before = heapUsedBytes()
    val start = TimeSource.Monotonic.markNow()
    val tokenizer = NllbTokenizer.fromJson(tokenizerJson, tokenizerConfigJson)
    val elapsed = start.elapsedNow().inWholeMilliseconds
    val after = heapUsedBytes()
    println(
        "NLLB[$runtimeName] tokenizer.json: parse $elapsed ms, " +
            "heap before/after ${heapText(before)}/${heapText(after)}",
    )
    tokenizer
}
