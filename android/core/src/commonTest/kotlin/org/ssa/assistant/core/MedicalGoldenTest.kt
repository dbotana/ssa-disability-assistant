package org.ssa.assistant.core

import kotlin.test.Test
import kotlin.test.assertEquals
import org.ssa.assistant.core.golden.Golden
import org.ssa.assistant.core.json.Json
import org.ssa.assistant.core.json.asArray
import org.ssa.assistant.core.json.asObject
import org.ssa.assistant.core.json.asString
import org.ssa.assistant.core.json.treeEquals
import org.ssa.assistant.core.json.writeJson
import org.ssa.assistant.core.schema.SchemaLoader

/**
 * The `medmatch` golden: src/medical.js over a fixed table of transcripts.
 * The Kotlin matcher must give the same offer (including its UTF-16 offsets)
 * and the same applied, kept and spelled values for every case, and must load
 * exactly the same dictionary from tools/schema.json (`medicalTerms`).
 */
class MedicalGoldenTest {
    private val golden = Golden.load("medmatch").asObject()!!
    private val schema = SchemaLoader.load()
    private val terms = schema.medicalTerms

    private fun strOf(j: Json?): String? = (j as? Json.Str)?.value

    private fun offerJson(m: MedicalMatch?): Json =
        if (m == null) Json.Null
        else Json.Obj().also {
            it["heard"] = Json.Str(m.heard)
            it["term"] = Json.Str(m.term)
            it["start"] = Json.Num(m.start.toDouble())
            it["end"] = Json.Num(m.end.toDouble())
            it["distance"] = Json.Num(m.distance.toDouble())
        }

    @Test
    fun theDictionaryIsThePinnedOne() {
        assertEquals((golden["termCount"] as Json.Num).value.toInt(), terms.size,
            "tools/schema.json medicalTerms is not the pinned dictionary")
        // The golden spells out the eval drugs; the schema must still carry them.
        for (drug in listOf("baclofen", "gabapentin", "levetiracetam", "methylphenidate")) {
            assertEquals(true, terms.any { it.term == drug && it.kind == "drug" }, drug)
        }
    }

    @Test
    fun theSoundKeyMatchesTheGolden() {
        val wrong = mutableListOf<String>()
        for (entry in golden["soundKeys"]!!.asArray()!!.items.map { it.asObject()!! }) {
            val word = entry["word"]!!.asString()!!
            val want = entry["key"]!!.asString()!!
            val got = soundKey(word)
            if (got != want) wrong.add("$word: $got, want $want")
        }
        assertEquals(emptyList<String>(), wrong.take(10), "${wrong.size} sound key(s) differ")
    }

    @Test
    fun everyCaseMatchesTheGolden() {
        val cases = golden["cases"]!!.asArray()!!.items.map { it.asObject()!! }
        val wrong = mutableListOf<String>()
        for ((i, c) in cases.withIndex()) {
            val kind = c["kind"]!!.asString()!!
            val input = strOf(c["input"])
            val got = if (input != null) matchMedical(input, kind, terms) else null
            val gotJson = offerJson(got)
            val wantJson = c["offer"]!!
            if (!gotJson.treeEquals(wantJson)) {
                wrong.add("cases[$i] ${c["input"]!!.writeJson().take(80)}: offer ${gotJson.writeJson()}, want ${wantJson.writeJson()}")
            }
            val applied = if (got != null && input != null) applyMatch(input, got) else null
            if (applied != strOf(c["applied"])) wrong.add("cases[$i]: applied ${applied ?: "null"}, want ${c["applied"]!!.writeJson()}")
            // `kept` is what the ordinary read-back spells; the turn spells the
            // whole term when there is an offer, else the kept word.
            val kept = keptWord(input)
            if (kept != strOf(c["kept"])) wrong.add("cases[$i]: kept ${kept ?: "null"}, want ${c["kept"]!!.writeJson()}")
            val spelled = got?.term ?: kept
            val speech = if (spelled != null) spellWord(spelled, "speech") else null
            if (speech != strOf(c["spelledSpeech"])) wrong.add("cases[$i]: spelledSpeech ${speech ?: "null"}, want ${c["spelledSpeech"]!!.writeJson()}")
            val screen = if (spelled != null) spellWord(spelled, "screen") else null
            if (screen != strOf(c["spelledScreen"])) wrong.add("cases[$i]: spelledScreen ${screen ?: "null"}, want ${c["spelledScreen"]!!.writeJson()}")
        }
        assertEquals(emptyList<String>(), wrong.take(10), "${wrong.size} case(s) differ from the JS reference")
    }
}
