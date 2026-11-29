package org.ssa.assistant.models.nllb

import org.ssa.assistant.core.json.Json
import org.ssa.assistant.core.json.JsonParser
import org.ssa.assistant.core.json.asBoolean
import org.ssa.assistant.core.json.asDouble
import org.ssa.assistant.core.json.asString

/**
 * A port of transformers.js 3.8.1's NLLB tokenizer path, not of SentencePiece.
 *
 * The pipeline is the one in `tokenizers.js`: added-token splitting
 * (`_encode_text`, 2955-3007, and `DictionarySplitter` in
 * utils/data-structures.js:455-521), Precompiled/NFKC normalization
 * (`tokenizers.js:2366-2410`), Metaspace pre-tokenization (`2281-2327`), BPE
 * (`691-948`), and Metaspace decoding (`2333-2356`). The translation template
 * used by the pipeline is `_build_translation_inputs` (3501-3541).
 */
class NllbTokenizer private constructor(
    private val tokensToIds: HashMap<String, Int>,
    private val vocab: Array<String?>,
    private val unkToken: String,
    private val unkTokenId: Int,
    private val fuseUnk: Boolean,
    private val ignoreMerges: Boolean,
    private val bpeRanks: HashMap<String, Int>,
    private val addedTokens: List<AddedToken>,
    private val normalizers: List<Normalizer>,
    private val preTokenizer: PreTokenizer,
    private val postTemplate: List<TemplateItem>,
    private val decoderReplacement: String,
    private val cleanUpTokenizationSpaces: Boolean,
    private val removeSpace: Boolean,
    specialTokensInput: List<String>,
) {
    /** Special tokens matching the NLLB language-code pattern, in JSON order. */
    val languageCodes: List<String>

    /** Special token strings, deduplicated in order (tokenizers.js:2629-2638). */
    val specialTokens: List<String>

    private val specialTokenSet: Set<String>

    init {
        val specials = LinkedHashSet<String>(specialTokensInput)
        specialTokens = specials.toList()
        specialTokenSet = specials
        languageCodes = specialTokens.filter { LANGUAGE_REGEX.matches(it) }
    }

    /** The id of [token], or null when it is not in the vocabulary. */
    fun idOf(token: String): Int? = tokensToIds[token]

    /**
     * Tokenizes [text] with the source language's template token first and
     * `</s>` last, as `_build_translation_inputs` (tokenizers.js:3501-3541).
     */
    fun tokens(text: String, srcLang: String): List<String> {
        require(srcLang in languageCodes) {
            "unsupported source language '$srcLang'; NLLB expects a code such as lin_Latn"
        }

        val sections = splitAddedTokens(text)
        for (i in sections.indices) {
            val added = sections[i].second ?: continue
            if (added.lstrip && i > 0) sections[i - 1] = sections[i - 1].first.jsTrimEnd() to sections[i - 1].second
            if (added.rstrip && i < sections.lastIndex) {
                sections[i + 1] = sections[i + 1].first.jsTrimStart() to sections[i + 1].second
            }
        }

        val body = mutableListOf<String>()
        for ((sectionIndex, section) in sections.withIndex()) {
            val raw = section.first
            if (raw.isEmpty()) continue
            if (section.second != null) {
                body += raw
                continue
            }

            var x = raw
            if (removeSpace) x = jsCollapseSpaces(jsTrim(x))
            for (normalizer in normalizers) x = normalizer.normalize(x)
            if (x.isEmpty()) continue

            val preTokenized = preTokenizer.preTokenize(x, sectionIndex)
            val pieces = mutableListOf<String>()
            for (piece in preTokenized) {
                for (part in bpe(piece)) {
                    pieces += if (tokensToIds.containsKey(part)) part else unkToken
                }
            }
            if (fuseUnk) body += fuseUnknown(pieces) else body += pieces
        }

        val result = mutableListOf<String>()
        var replacedLanguage = false
        for (item in postTemplate) {
            when (item) {
                is TemplateItem.Special -> {
                    if (!replacedLanguage && LANGUAGE_REGEX.matches(item.id)) {
                        result += srcLang
                        replacedLanguage = true
                    } else {
                        result += item.id
                    }
                }
                TemplateItem.SequenceA -> result.addAll(body)
            }
        }
        return result
    }

    /** Maps [tokens]' tokens to ids, using the unknown id for anything absent. */
    fun encode(text: String, srcLang: String): IntArray =
        tokens(text, srcLang).map { tokensToIds[it] ?: unkTokenId }.toIntArray()

    /**
     * Decodes ids with special tokens skipped, Metaspace replacement and
     * `clean_up_tokenization_spaces`, as `decode_single` (tokenizers.js:3145-3175).
     */
    fun decode(ids: List<Int>): String {
        val kept = ids.map { vocab.getOrNull(it) ?: unkToken }
            .filterNot { it in specialTokenSet }
        var decoded = kept.mapIndexed { index, token ->
            var normalized = token.replace(decoderReplacement, " ")
            if (index == 0 && normalized.startsWith(' ')) normalized = normalized.substring(1)
            normalized
        }.joinToString("")
        if (cleanUpTokenizationSpaces) {
            decoded = decoded.replace(" .", ".")
                .replace(" ?", "?")
                .replace(" !", "!")
                .replace(" ,", ",")
                .replace(" ' ", "'")
                .replace(" n't", "n't")
                .replace(" 'm", "'m")
                .replace(" 's", "'s")
                .replace(" 've", "'ve")
                .replace(" 're", "'re")
        }
        return decoded
    }

    /**
     * Longest added-token match at each UTF-16 index, as `DictionarySplitter.split`
     * (utils/data-structures.js:486-520). The pair's second value is the matched
     * added token, or null for an ordinary text section.
     */
    private fun splitAddedTokens(text: String): MutableList<Pair<String, AddedToken?>> {
        val result = mutableListOf<Pair<String, AddedToken?>>()
        val n = text.length
        var start = 0
        var i = 0
        while (i < n) {
            var match: AddedToken? = null
            for (added in addedTokens) {
                val t = added.content
                if (t.length >= (match?.content?.length ?: 0) && text.startsWith(t, i)) match = added
            }
            if (match != null) {
                if (i > start) result += text.substring(start, i) to null
                result += match.content to match
                i += match.content.length
                start = i
            } else {
                i++
            }
        }
        if (start < n) result += text.substring(start) to null
        return result
    }

    /**
     * BPE over code points, choosing the lowest-ranked adjacent pair with the
     * leftmost pair winning ties. This is the linked-list + priority-queue loop
     * in `BPE.bpe` (tokenizers.js:766-890) with its `i / word.length` bias
     * replaced by the equivalent strict `<` scan.
     */
    private fun bpe(token: String): List<String> {
        if (token.isEmpty()) return emptyList()
        if (ignoreMerges && tokensToIds.containsKey(token)) return listOf(token)
        val word = token.jsCodePoints().toMutableList()
        if (word.size == 1) return word
        while (true) {
            var bestIndex = -1
            var bestRank = Int.MAX_VALUE
            for (i in 0 until word.size - 1) {
                val rank = bpeRanks[rankKey(word[i], word[i + 1])] ?: continue
                if (rank < bestRank) {
                    bestRank = rank
                    bestIndex = i
                }
            }
            if (bestIndex < 0) return word
            word[bestIndex] = word[bestIndex] + word[bestIndex + 1]
            word.removeAt(bestIndex + 1)
        }
    }

    /** `fuse_unk` from tokenizers.js:246-264, including dropping later unknown pieces. */
    private fun fuseUnknown(arr: List<String>): List<String> {
        val fused = mutableListOf<String>()
        var i = 0
        while (i < arr.size) {
            fused += arr[i]
            if (idOf(arr[i]) != unkTokenId) {
                i++
                continue
            }
            while (++i < arr.size && idOf(arr[i]) == unkTokenId) {
                if (idOf(fused.last()) != unkTokenId) {
                    fused[fused.lastIndex] += arr[i]
                }
            }
        }
        return fused
    }

    private fun rankKey(a: String, b: String): String {
        require('\u0000' !in a && '\u0000' !in b) { "a BPE merge part contains U+0000" }
        return a + '\u0000' + b
    }

    private sealed class Normalizer {
        abstract fun normalize(text: String): String

        /** `Precompiled.normalize` (tokenizers.js:2382-2410). */
        object Precompiled : Normalizer() {
            override fun normalize(text: String): String {
                val sb = StringBuilder()
                for (c in text) {
                    val code = c.code
                    if (code in 0x01..0x08 || code == 0x0B || code in 0x0E..0x1F ||
                        code == 0x7F || code == 0x8F || code == 0x9F
                    ) continue
                    sb.append(if (code in SPACE_TO_ASCII) ' ' else c)
                }
                val cleaned = sb.toString()
                return if ('\uFF5E' in cleaned) {
                    cleaned.split('\uFF5E').joinToString("\uFF5E") { nfkc(it) }
                } else {
                    nfkc(cleaned)
                }
            }
        }

        /** `Replace.normalize` (tokenizers.js:1072-1120). */
        class Replace(private val regex: Regex?, private val literal: String?, private val content: String) :
            Normalizer() {
            override fun normalize(text: String): String = when {
                regex != null -> regex.replace(text, content)
                literal != null -> text.replace(literal, content)
                else -> text
            }
        }
    }

    /** `MetaspacePreTokenizer.pre_tokenize_text` (tokenizers.js:2304-2326). */
    private class PreTokenizer(
        private val replacement: String,
        private val strRep: String,
        private val prependScheme: String,
    ) {
        fun preTokenize(text: String, sectionIndex: Int): List<String> {
            var normalized = text.replace(" ", strRep)
            if (!normalized.startsWith(replacement) &&
                (prependScheme == "always" || (prependScheme == "first" && sectionIndex == 0))
            ) {
                normalized = strRep + normalized
            }
            return listOf(normalized)
        }
    }

    private sealed class TemplateItem {
        data class Special(val id: String) : TemplateItem()
        object SequenceA : TemplateItem()
    }

    private data class AddedToken(
        val content: String,
        val id: Int,
        val special: Boolean,
        val lstrip: Boolean,
        val rstrip: Boolean,
    )

    companion object {
        private val LANGUAGE_REGEX = Regex("^[a-z]{3}_[A-Z][a-z]{3}$")
        private val SPACE_TO_ASCII = setOf(
            0x09, 0x0A, 0x0C, 0x0D, 0xA0, 0x1680,
            0x2000, 0x2001, 0x2002, 0x2003, 0x2004, 0x2005, 0x2006, 0x2007,
            0x2008, 0x2009, 0x200A, 0x200B, 0x200C, 0x200D, 0x200E, 0x200F,
            0x2028, 0x2029, 0x202F, 0x205F, 0x2581, 0x3000, 0xFEFF, 0xFFFD,
        )
        private val JS_WHITESPACE = setOf(
            0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x20, 0xA0, 0x1680,
            0x2000, 0x2001, 0x2002, 0x2003, 0x2004, 0x2005, 0x2006, 0x2007,
            0x2008, 0x2009, 0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000, 0xFEFF,
        )

        /**
         * Loads the BPE vocabulary, added tokens, normalizer, Metaspace settings
         * and translation template from the pinned tokenizer files.
         */
        fun fromJson(tokenizerJson: String, tokenizerConfigJson: String): NllbTokenizer {
            val root = JsonParser.parse(tokenizerJson).asObj("tokenizer")
            val configRoot = JsonParser.parse(tokenizerConfigJson).asObj("tokenizer_config")
            val model = root["model"].asObj("tokenizer.model")
            require(model.str("type") == "BPE") {
                "unsupported tokenizer model type ${model.str("type")}; NLLB needs BPE"
            }

            val tokensToIds = HashMap<String, Int>()
            val vocabEntries = model["vocab"].asObj("tokenizer.model.vocab").entries
            var maxId = -1
            for ((token, idJson) in vocabEntries) {
                val id = idJson.asDouble()?.toInt()
                    ?: throw IllegalArgumentException("tokenizer.model.vocab.$token is not a number")
                tokensToIds[token] = id
                if (id > maxId) maxId = id
            }
            var vocab = arrayOfNulls<String>(maxId + 1)
            for ((token, idJson) in vocabEntries) {
                val id = idJson.asDouble()!!.toInt()
                vocab[id] = token
            }

            val unkToken = model.str("unk_token")
            val unkTokenId = tokensToIds[unkToken]
                ?: throw IllegalArgumentException("tokenizer.model.unk_token '$unkToken' is not in the vocab")
            val fuseUnk = model.boolOrNull("fuse_unk") ?: false
            val ignoreMerges = model.boolOrNull("ignore_merges") ?: false
            require(model.boolOrNull("byte_fallback") != true) {
                "unsupported tokenizer.model.byte_fallback; NLLB does not use it"
            }
            require(model["end_of_word_suffix"] == null || model["end_of_word_suffix"] === Json.Null) {
                "unsupported tokenizer.model.end_of_word_suffix"
            }
            require(model["continuing_subword_suffix"] == null || model["continuing_subword_suffix"] === Json.Null) {
                "unsupported tokenizer.model.continuing_subword_suffix"
            }

            val merges = model["merges"].asArr("tokenizer.model.merges").items
            val bpeRanks = HashMap<String, Int>()
            for ((index, mergeJson) in merges.withIndex()) {
                val parts = when (mergeJson) {
                    is Json.Arr -> listOf(
                        mergeJson.items.getOrNull(0)?.asString() ?: throw IllegalArgumentException("merge $index has no first part"),
                        mergeJson.items.getOrNull(1)?.asString() ?: throw IllegalArgumentException("merge $index has no second part"),
                    )
                    is Json.Str -> splitFirstTwo(mergeJson.value)
                    else -> throw IllegalArgumentException("unsupported merge $index")
                }
                require(parts.size == 2) { "unsupported merge $index: expected two parts" }
                val key = parts[0] + '\u0000' + parts[1]
                require('\u0000' !in parts[0] && '\u0000' !in parts[1]) {
                    "unsupported merge $index: a part contains U+0000"
                }
                bpeRanks[key] = index
            }

            val addedTokens = mutableListOf<AddedToken>()
            for ((index, addedJson) in root["added_tokens"].asArr("tokenizer.added_tokens").items.withIndex()) {
                val added = addedJson.asObj("tokenizer.added_tokens[$index]")
                val content = added.str("content")
                val id = added.int("id")
                val token = AddedToken(
                    content = content,
                    id = id,
                    special = added.boolOrNull("special") ?: false,
                    lstrip = added.boolOrNull("lstrip") ?: false,
                    rstrip = added.boolOrNull("rstrip") ?: false,
                )
                addedTokens += token
                tokensToIds[content] = id
                if (id >= vocab.size) {
                    val grown = arrayOfNulls<String>(id + 1)
                    vocab.copyInto(grown)
                    vocab = grown
                }
                vocab[id] = content
            }
            val specials = LinkedHashSet<String>()
            for (token in addedTokens) if (token.special) specials += token.content
            val additional = configRoot["additional_special_tokens"]
            if (additional is Json.Arr) {
                for (item in additional.items) if (item is Json.Str) specials += item.value
            }
            val specialTokens = specials.toList()

            val normalizers = when (val normalizer = root["normalizer"]) {
                null, Json.Null -> emptyList()
                is Json.Obj -> parseNormalizers(normalizer)
                else -> throw IllegalArgumentException("unsupported tokenizer.normalizer")
            }

            val preJson = root["pre_tokenizer"].asObj("tokenizer.pre_tokenizer")
            require(preJson.str("type") == "Metaspace") {
                "unsupported tokenizer.pre_tokenizer type ${preJson.str("type")}; NLLB needs Metaspace"
            }
            val replacement = preJson.str("replacement")
            val strRep = preJson.strOrNull("str_rep") ?: replacement
            val prependScheme = preJson.strOrNull("prepend_scheme") ?: "always"
            require(prependScheme in setOf("always", "first", "never")) {
                "unsupported tokenizer.pre_tokenizer.prepend_scheme '$prependScheme'"
            }
            val preTokenizer = PreTokenizer(replacement, strRep, prependScheme)

            val postJson = root["post_processor"].asObj("tokenizer.post_processor")
            require(postJson.str("type") == "TemplateProcessing") {
                "unsupported tokenizer.post_processor type ${postJson.str("type")}"
            }
            val postTemplate = mutableListOf<TemplateItem>()
            for ((index, itemJson) in postJson["single"].asArr("single").items.withIndex()) {
                val item = itemJson.asObj("single[$index]")
                val special = item["SpecialToken"] as? Json.Obj
                val sequence = item["Sequence"] as? Json.Obj
                when {
                    special != null -> postTemplate += TemplateItem.Special(special.str("id"))
                    sequence?.str("id") == "A" -> postTemplate += TemplateItem.SequenceA
                    else -> throw IllegalArgumentException("unsupported tokenizer.post_processor.single[$index]")
                }
            }

            val decoderJson = root["decoder"].asObj("tokenizer.decoder")
            require(decoderJson.str("type") == "Metaspace") {
                "unsupported tokenizer.decoder type ${decoderJson.str("type")}; NLLB needs Metaspace"
            }
            val decoderReplacement = decoderJson.str("replacement")

            val cleanUp = configRoot.boolOrNull("clean_up_tokenization_spaces") ?: true
            val removeSpace = configRoot.boolOrNull("remove_space") == true
            require(configRoot.boolOrNull("do_lowercase_and_remove_accent") != true) {
                "unsupported tokenizer_config.do_lowercase_and_remove_accent"
            }

            return NllbTokenizer(
                tokensToIds = tokensToIds,
                vocab = vocab,
                unkToken = unkToken,
                unkTokenId = unkTokenId,
                fuseUnk = fuseUnk,
                ignoreMerges = ignoreMerges,
                bpeRanks = bpeRanks,
                addedTokens = addedTokens,
                normalizers = normalizers,
                preTokenizer = preTokenizer,
                postTemplate = postTemplate,
                decoderReplacement = decoderReplacement,
                cleanUpTokenizationSpaces = cleanUp,
                removeSpace = removeSpace,
                specialTokensInput = specialTokens,
            )
        }

        private fun parseNormalizers(json: Json.Obj): List<Normalizer> = when (json.str("type")) {
            "Sequence" -> json["normalizers"].asArr("normalizers").items.mapIndexed { index, item ->
                parseNormalizer(item.asObj("normalizers[$index]"))
            }
            "Precompiled", "Replace" -> listOf(parseNormalizer(json))
            else -> throw IllegalArgumentException("unsupported tokenizer.normalizer type ${json.str("type")}")
        }

        private fun parseNormalizer(json: Json.Obj): Normalizer = when (json.str("type")) {
            "Precompiled" -> Normalizer.Precompiled
            "Replace" -> {
                val content = json.str("content")
                require('$' !in content) { "unsupported tokenizer.normalizer Replace content with \$" }
                val pattern = json["pattern"].asObj("pattern")
                val regex = pattern.strOrNull("Regex")?.let { Regex(it) }
                val literal = pattern.strOrNull("String")
                require(regex != null || literal != null) { "unsupported tokenizer.normalizer Replace pattern" }
                Normalizer.Replace(regex, literal, content)
            }
            else -> throw IllegalArgumentException("unsupported tokenizer.normalizer type ${json.str("type")}")
        }

        private fun splitFirstTwo(value: String): List<String> {
            val first = value.indexOf(' ')
            if (first < 0) return listOf(value)
            val second = value.indexOf(' ', first + 1)
            return if (second < 0) listOf(value.substring(0, first), value.substring(first + 1))
            else listOf(value.substring(0, first), value.substring(first + 1, second))
        }

        /** `Array.from(token)`: code points stay whole, lone surrogates stay alone. */
        private fun String.jsCodePoints(): List<String> {
            val result = mutableListOf<String>()
            var i = 0
            while (i < length) {
                if (length - i >= 2) {
                    val c = this[i]
                    val next = this[i + 1]
                    if (c.code in 0xD800..0xDBFF && next.code in 0xDC00..0xDFFF) {
                        result += substring(i, i + 2)
                        i += 2
                        continue
                    }
                }
                result += substring(i, i + 1)
                i++
            }
            return result
        }

        private fun jsTrim(s: String): String = s.jsTrimStart().jsTrimEnd()

        private fun String.jsTrimStart(): String {
            var i = 0
            while (i < length && this[i].code in JS_WHITESPACE) i++
            return substring(i)
        }

        private fun String.jsTrimEnd(): String {
            var i = length
            while (i > 0 && this[i - 1].code in JS_WHITESPACE) i--
            return substring(0, i)
        }

        private fun jsCollapseSpaces(s: String): String {
            val sb = StringBuilder()
            var inSpace = false
            for (c in s) {
                if (c.code in JS_WHITESPACE) {
                    if (!inSpace) sb.append(' ')
                    inSpace = true
                } else {
                    sb.append(c)
                    inSpace = false
                }
            }
            return sb.toString()
        }

        private fun Json?.asObj(what: String): Json.Obj =
            this as? Json.Obj ?: throw IllegalArgumentException("$what must be a JSON object")

        private fun Json?.asArr(what: String): Json.Arr =
            this as? Json.Arr ?: throw IllegalArgumentException("$what must be a JSON array")

        private fun Json.Obj.str(key: String): String =
            this[key]?.asString() ?: throw IllegalArgumentException("$key is missing or not a string")

        private fun Json.Obj.strOrNull(key: String): String? = this[key]?.asString()

        private fun Json.Obj.int(key: String): Int =
            (this[key]?.asDouble() ?: throw IllegalArgumentException("$key is missing or not a number")).toInt()

        private fun Json.Obj.boolOrNull(key: String): Boolean? = this[key]?.asBoolean()
    }
}
