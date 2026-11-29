package org.ssa.assistant.models.nllb

import org.ssa.assistant.models.testing.NllbGolden
import org.ssa.assistant.models.testing.asrForm
import org.ssa.assistant.models.testing.floresLines
import org.ssa.assistant.models.testing.nllbTokenizer
import org.ssa.assistant.models.testing.sha256Hex
import kotlin.test.Test
import kotlin.test.assertEquals

class NllbTokenizerGoldenTest {
    @Test
    fun matchesEveryNfkcCase() {
        for (case in NllbGolden.nfkcCases) {
            assertEquals(case.nfkc, nfkc(case.input), "nfkc '${case.input}'")
        }
    }

    @Test
    fun matchesEveryEncodeCase() {
        for (case in NllbGolden.encodeCases) {
            val tokens = nllbTokenizer.tokens(case.text, "lin_Latn")
            assertTokens("${case.name} tokens", case.tokens, tokens)
            val ids = nllbTokenizer.encode(case.text, "lin_Latn").toList()
            assertFirstDifference("${case.name} ids", case.ids, ids)
            assertEquals(case.ids, ids, "${case.name} ids")
        }
    }

    @Test
    fun matchesEveryDecodeCase() {
        for (case in NllbGolden.decodeCases) {
            assertEquals(case.text, nllbTokenizer.decode(case.ids), "${case.name} decode")
        }
    }

    @Test
    fun matchesTheGoldenTokenLists() {
        assertEquals(
            NllbGolden.model.tokenizer.languageCodes,
            nllbTokenizer.languageCodes,
            "model.tokenizer.languageCodes",
        )
        assertEquals(
            NllbGolden.model.tokenizer.specialTokens,
            nllbTokenizer.specialTokens,
            "model.tokenizer.specialTokens",
        )
    }

    @Test
    fun matchesAllTwentySentencesInBothForms() {
        val lines = floresLines("lin_Latn")
        val asrLines = lines.map(::asrForm)
        for ((index, sentence) in NllbGolden.sentences.withIndex()) {
            val text = sentence.form("text")
            val asr = sentence.form("asr")
            assertEquals(sentence.line, index + 1, "sentence $index line number")
            assertEquals(text.sha256, sha256Hex(lines[index].encodeToByteArray()), "sentence $index text SHA-256")
            assertEquals(asr.sha256, sha256Hex(asrLines[index].encodeToByteArray()), "sentence $index asr SHA-256")

            val textIds = nllbTokenizer.encode(lines[index], "lin_Latn").toList()
            assertFirstDifference("sentence $index text ids", text.sourceIds, textIds)
            assertEquals(text.sourceIds, textIds, "sentence $index text sourceIds")

            val asrIds = nllbTokenizer.encode(asrLines[index], "lin_Latn").toList()
            assertFirstDifference("sentence $index asr ids", asr.sourceIds, asrIds)
            assertEquals(asr.sourceIds, asrIds, "sentence $index asr sourceIds")
        }
    }
}

/** Names the case and the first differing entry, as Step 4.6 requires. */
private fun assertFirstDifference(name: String, expected: List<Int>, actual: List<Int>): Int {
    val first = firstDifference(expected, actual)
    if (first >= 0) {
        assertEquals(
            expected.getOrNull(first),
            actual.getOrNull(first),
            "$name: first differing id at $first (lengths ${expected.size}/${actual.size})",
        )
    }
    return first
}

private fun assertTokens(name: String, expected: List<String>, actual: List<String>) {
    val first = firstDifference(expected, actual)
    if (first >= 0) {
        assertEquals(
            expected.getOrNull(first),
            actual.getOrNull(first),
            "$name: first differing token at $first: want '${expected.getOrNull(first)}', got '${actual.getOrNull(first)}'",
        )
    }
    assertEquals(expected, actual, "$name: full token list")
}

private fun firstDifference(expected: List<*>, actual: List<*>): Int {
    for (i in 0 until minOf(expected.size, actual.size)) {
        if (expected[i] != actual[i]) return i
    }
    return if (expected.size == actual.size) -1 else minOf(expected.size, actual.size)
}
